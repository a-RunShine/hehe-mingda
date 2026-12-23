package edu.swun.aci.campus.scores

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.SerializationException
import java.util.Locale

/** 顶层三大类（另加兜底「其他」）：总览三栏与分类分节都按它归组。 */
enum class CreditTopGroup(val label: String) {
    REQUIRED("必修"),
    ELECTIVE("选修"),
    PRACTICE("实践"),
    OTHER("其他"),
}

/** 通过判定与归类规则（纯函数，全站唯一实现）。 */
object CreditRules {

    private val FAILING_GRADE_TOKENS = listOf("不及格", "不合格", "未通过", "不通过", "缺考", "缓考", "取消")

    /**
     * 一门课是否通过：
     * - 作废记录一律不算；
     * - 有数字成绩时 `>= 60.0` 算通过；
     * - 只有等级文字成绩时排除不及格 / 不合格 / 未通过 / F / 缺考 / 缓考 / 取消后算通过；
     * - 尚未出分不算通过。
     */
    fun isPassed(course: ScoreCourse): Boolean {
        if (course.invalidated) return false
        val score = course.score
        if (score != null) return score >= 60.0
        val grade = course.grade?.trim().orEmpty()
        if (grade.isEmpty()) return false
        if (grade.equals("F", ignoreCase = true)) return false
        return FAILING_GRADE_TOKENS.none { grade.contains(it) }
    }

    /** 按 `kcxzmc` 关键词归入顶层三大类：实践优先，其次选修，再次必修，其余归「其他」。 */
    fun topGroupOf(category: String): CreditTopGroup {
        val text = category.trim()
        return when {
            PRACTICE_KEYWORDS.any { text.contains(it) } -> CreditTopGroup.PRACTICE
            text.contains("选") -> CreditTopGroup.ELECTIVE
            REQUIRED_KEYWORDS.any { text.contains(it) } -> CreditTopGroup.REQUIRED
            else -> CreditTopGroup.OTHER
        }
    }

    /** 去重键：优先非空 `kch`，否则规范化课程名（去空白、忽略大小写）。 */
    fun courseKey(course: ScoreCourse): String {
        val code = course.courseCode.trim()
        if (code.isNotEmpty()) return "kch:$code"
        return "name:" + course.name.trim().lowercase(Locale.ROOT).replace(Regex("""\s+"""), "")
    }

    private val PRACTICE_KEYWORDS = listOf("实践", "实验", "实习", "设计")
    private val REQUIRED_KEYWORDS = listOf("必", "基础", "学位")
}

/** 分类明细里展示的一门已通过课程。 */
data class CreditCourseDetail(
    val name: String,
    val term: String,
    val credits: Double,
    val score: Double?,
    val grade: String?,
    val gpa: Double?,
    val category: String,
    val examNature: String? = null,
) {
    /** 成绩展示文本：数字不拖尾零，等级原样，都没有用 `—`。 */
    val scoreText: String
        get() = when {
            score != null -> if (score % 1.0 == 0.0) score.toInt().toString() else String.format(Locale.US, "%.1f", score)
            !grade.isNullOrBlank() -> grade.trim()
            else -> "—"
        }
}

/** 学校返回的 `kcxzmc` 原文分组 + 已修学分 + 学校要求 + 用户自设目标 + 明细。 */
data class CreditCategoryGroup(
    val name: String,
    val topGroup: CreditTopGroup,
    val earnedCredits: Double,
    val schoolRequiredCredits: Double? = null,
    val customTargetCredits: Double? = null,
    val courses: List<CreditCourseDetail> = emptyList(),
) {
    /** 生效目标：自设目标优先，其次学校要求；都无效就是 null。 */
    val targetCredits: Double?
        get() = customTargetCredits?.takeIf { it > 0.0 }
            ?: schoolRequiredCredits?.takeIf { it > 0.0 }

    /** 目标是否达成；没有目标时为 null（界面用轻灰占比条）。 */
    val targetMet: Boolean?
        get() = targetCredits?.let { earnedCredits + EPSILON >= it }

    /** 进度条占比：有目标按目标算，无目标按本组已修占全部已修的比例给一段轻灰。 */
    fun progressFraction(totalEarned: Double): Float {
        val target = targetCredits
        if (target != null && target > 0.0) return (earnedCredits / target).coerceIn(0.0, 1.0).toFloat()
        if (totalEarned <= 0.0) return 0f
        return (earnedCredits / totalEarned).coerceIn(0.0, 1.0).toFloat()
    }

    companion object {
        private const val EPSILON = 1e-6
    }
}

/** 学分汇总快照：总览 + 顶层三类小计 + 分类分组。 */
data class CreditSummary(
    val totalEarnedCredits: Double,
    val minGraduationCredits: Double? = null,
    val topTotals: Map<CreditTopGroup, Double> = emptyMap(),
    val groups: List<CreditCategoryGroup> = emptyList(),
    val passedCourseCount: Int = 0,
) {
    /** 已修 / 最低毕业学分；没有有效最低要求时为 null。 */
    val graduationFraction: Double?
        get() {
            val min = minGraduationCredits?.takeIf { it > 0.0 } ?: return null
            return (totalEarnedCredits / min).coerceAtLeast(0.0)
        }

    /** 最低毕业学分完成百分比（向下取整；没有要求为 null）。 */
    val graduationPercent: Int?
        get() = graduationFraction?.let { (it * 100.0).toInt() }

    fun groupsOf(topGroup: CreditTopGroup): List<CreditCategoryGroup> =
        groups.filter { it.topGroup == topGroup }

    fun topTotal(topGroup: CreditTopGroup): Double = topTotals[topGroup] ?: 0.0

    fun topTarget(topGroup: CreditTopGroup): Double? {
        val targets = groupsOf(topGroup).mapNotNull { it.targetCredits }
        if (targets.isEmpty()) return null
        return targets.sum()
    }
}

/** 学分汇总计算器：通过判定 → 去重 → 分组归类。全部纯函数。 */
object CreditSummaryCalculator {

    fun summarize(
        courses: List<ScoreCourse>,
        schoolCategoryRequirements: Map<String, Double> = emptyMap(),
        customTargets: Map<String, Double> = emptyMap(),
        minGraduationCredits: Double? = null,
    ): CreditSummary {
        // 1) 只留通过记录，并按课程去重（补考 / 重修只计一次，取最高 / 更新记录展示）。
        val bestByKey = LinkedHashMap<String, ScoreCourse>()
        for (course in courses) {
            if (!CreditRules.isPassed(course)) continue
            val key = CreditRules.courseKey(course)
            val existing = bestByKey[key]
            if (existing == null || isBetter(course, existing)) {
                bestByKey[key] = course
            }
        }

        // 2) 按学校返回的 kcxzmc 原文分组。
        val byCategory = LinkedHashMap<String, MutableList<ScoreCourse>>()
        for (course in bestByKey.values) {
            val category = course.category.trim().ifEmpty { "未分类" }
            byCategory.getOrPut(category) { mutableListOf() }.add(course)
        }

        val groups = byCategory.map { (category, list) ->
            val credits = round2(list.sumOf { it.credits })
            CreditCategoryGroup(
                name = category,
                topGroup = CreditRules.topGroupOf(category),
                earnedCredits = credits,
                schoolRequiredCredits = schoolCategoryRequirements[category]?.takeIf { it > 0.0 },
                customTargetCredits = customTargets[category]?.takeIf { it > 0.0 },
                courses = list
                    .sortedWith(compareByDescending<ScoreCourse> { termSortKey(it) }.thenBy { it.name })
                    .map { course ->
                        CreditCourseDetail(
                            name = course.name,
                            term = course.termName.ifBlank { course.termId }.ifBlank { "—" },
                            credits = course.credits,
                            score = course.score,
                            grade = course.grade,
                            gpa = course.gpa,
                            category = category,
                            examNature = course.examNature,
                        )
                    },
            )
        }.sortedWith(
            compareBy<CreditCategoryGroup> { it.topGroup.ordinal }.thenBy { it.name },
        )

        val totals = CreditTopGroup.entries.associateWith { group ->
            round2(groups.filter { it.topGroup == group }.sumOf { it.earnedCredits })
        }
        val total = round2(totals.values.sum())
        return CreditSummary(
            totalEarnedCredits = total,
            minGraduationCredits = minGraduationCredits?.takeIf { it > 0.0 },
            topTotals = totals,
            groups = groups,
            passedCourseCount = bestByKey.size,
        )
    }

    private fun isBetter(candidate: ScoreCourse, current: ScoreCourse): Boolean {
        val cScore = candidate.score
        val oScore = current.score
        if (cScore != null && oScore != null && cScore != oScore) return cScore > oScore
        if (cScore != null && oScore == null) return true
        if (cScore == null && oScore != null) return false
        if (cScore == null && oScore == null) {
            val cRank = gradeRank(candidate.grade)
            val oRank = gradeRank(current.grade)
            if (cRank != oRank) return cRank > oRank
        }
        return termSortKey(candidate) >= termSortKey(current)
    }

    private fun gradeRank(grade: String?): Int = when (grade?.trim().orEmpty()) {
        "优", "优秀", "A", "A+", "A-" -> 5
        "良", "良好", "B", "B+", "B-" -> 4
        "中", "中等", "C", "C+", "C-" -> 3
        "及格", "合格", "D" -> 2
        else -> 1
    }

    private fun termSortKey(course: ScoreCourse): String = course.termId.ifBlank { course.termName }

    private fun round2(value: Double): Double = Math.round(value * 100.0) / 100.0
}

/** 自设分类目标的本地持久化格式：`{"专业必修课":30,"专业选修课":20}`。 */
object CreditTargetsCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(targets: Map<String, Double>): String {
        val clean = targets.filter { it.key.isNotBlank() && it.value.isFinite() && it.value > 0.0 }
        if (clean.isEmpty()) return ""
        return clean.entries.sortedBy { it.key }.joinToString(prefix = "{", postfix = "}") { (k, v) ->
            "\"" + escape(k) + "\":" + format(v)
        }
    }

    fun decode(raw: String?): Map<String, Double> {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return emptyMap()
        return try {
            val obj = json.parseToJsonElement(text).jsonObject
            obj.mapNotNull { (key, element) ->
                val value = (element as? JsonPrimitive)?.content?.trim()?.toDoubleOrNull()
                    ?: return@mapNotNull null
                if (key.isBlank() || !value.isFinite() || value <= 0.0) return@mapNotNull null
                key to value
            }.toMap()
        } catch (_: SerializationException) {
            emptyMap()
        } catch (_: IllegalArgumentException) {
            emptyMap()
        }
    }

    private fun escape(text: String): String =
        text.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun format(value: Double): String =
        if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()
}
