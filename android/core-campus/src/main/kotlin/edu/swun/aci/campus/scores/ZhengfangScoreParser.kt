package edu.swun.aci.campus.scores

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 正方个人成绩查询载荷解析（`/jwglxt/cjcx/cjcx_cxXsgrcj.html?doType=query&gnmkdm=N305005`）。
 *
 * 真实字段口径：
 * - `kch` 课程代码 / `kcmc` 课程名称 / `kcxzmc` 课程性质；
 * - `xf` 学分 / `cj` 成绩 / `jd` 绩点 / `ksxz` 考试性质；
 * - `sfzf`、`cjzf` 是否作废；
 * - `xnmmc`、`xqmmc` 学年与学期。
 *
 * 语义与 [ScorePayloadParser] 一致：解析不出成绩列表是 [ZhengfangScoreFetch.NoData]；
 * 列表存在但为空是正常的「没有成绩」；成绩缺失/`-`/空串是 `null`，不是 0。
 */
sealed class ZhengfangScoreFetch {
    data class Ok(val courses: List<ScoreCourse>) : ZhengfangScoreFetch()

    data object NoData : ZhengfangScoreFetch()

    data class SessionExpired(val detail: String) : ZhengfangScoreFetch()

    data class TransportFailed(val detail: String) : ZhengfangScoreFetch()
}

object ZhengfangScoreParser {

    fun parse(payload: JsonObject?): ZhengfangScoreFetch {
        if (payload == null) return ZhengfangScoreFetch.NoData
        val items = findItems(payload) ?: return ZhengfangScoreFetch.NoData
        val courses = items.mapNotNull { element ->
            parseCourse(element as? JsonObject ?: return@mapNotNull null)
        }
        if (items.isNotEmpty() && courses.isEmpty()) return ZhengfangScoreFetch.NoData
        return ZhengfangScoreFetch.Ok(courses)
    }

    private fun findItems(payload: JsonObject): JsonArray? {
        val direct = (payload["items"] as? JsonArray) ?: (payload["list"] as? JsonArray)
        if (direct != null) return direct
        val data = payload["data"] as? JsonObject ?: return null
        return (data["items"] as? JsonArray) ?: (data["list"] as? JsonArray)
    }

    private fun parseCourse(obj: JsonObject): ScoreCourse? {
        val name = text(obj, "kcmc", "courseName", "name").orEmpty()
        if (name.isBlank()) return null
        val category = text(obj, "kcxzmc", "courseType", "kclb", "kcxz", "type").orEmpty()
        val credits = number(obj["xf"] ?: obj["credit"]) ?: 0.0
        val rawScore = text(obj, "cj", "score")
        val numeric = rawScore?.let(::scoreNumber)
        val grade = if (numeric == null) rawScore?.takeIf { !isPending(it) } else null
        val invalidated = isTruthy(obj["sfzf"]) ||
            isTruthy(obj["cjzf"]) ||
            rawScore?.contains("作废") == true
        val (termId, termName) = parseTerm(obj)
        return ScoreCourse(
            name = name.trim(),
            category = category.trim(),
            credits = credits,
            score = numeric,
            grade = grade,
            courseCode = text(obj, "kch", "courseCode").orEmpty().trim(),
            gpa = number(obj["jd"] ?: obj["gpa"]),
            examNature = text(obj, "ksxz", "examNature")?.trim(),
            invalidated = invalidated,
            termId = termId,
            termName = termName,
        )
    }

    private fun parseTerm(obj: JsonObject): Pair<String, String> {
        val xnRaw = text(obj, "xnmmc", "xn")?.trim().orEmpty()
        val xqRaw = text(obj, "xqmmc", "xq")?.trim().orEmpty()
        val year = Regex("""(\d{4})\s*[-—~至]\s*(\d{4})""")
            .find(xnRaw)?.let { it.groupValues[1] + "-" + it.groupValues[2] }
            ?: xnRaw.takeIf { Regex("""^\d{4}-\d{4}$""").matches(it) }
        val term = normalizeTermNumber(xqRaw)
        if (year == null || term == null) return "" to ""
        val id = "$year-$term"
        return id to "$year 第${term}学期"
    }

    private fun normalizeTermNumber(raw: String): Int? {
        if (raw.isEmpty()) return null
        raw.toIntOrNull()?.let { if (it in 1..3) return it }
        return when {
            raw.contains("一") || raw.contains("1") -> 1
            raw.contains("二") || raw.contains("2") -> 2
            raw.contains("三") || raw.contains("3") -> 3
            else -> null
        }
    }

    private fun text(obj: JsonObject, vararg keys: String): String? =
        keys.firstNotNullOfOrNull { key ->
            (obj[key] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
        }

    private fun number(element: JsonElement?): Double? {
        val raw = (element as? JsonPrimitive)?.content?.trim() ?: return null
        if (raw.isEmpty() || raw == "-" || raw == "—" || raw == "null") return null
        return raw.toDoubleOrNull()
    }

    private fun scoreNumber(raw: String): Double? {
        val text = raw.trim()
        if (isPending(text)) return null
        return text.toDoubleOrNull()
    }

    private fun isPending(text: String): Boolean {
        val t = text.trim()
        return t.isEmpty() || t == "-" || t == "—" || t == "未出分" || t == "暂无" || t == "null"
    }

    private fun isTruthy(element: JsonElement?): Boolean {
        val raw = (element as? JsonPrimitive)?.content?.trim()?.lowercase() ?: return false
        return raw == "1" || raw == "true" || raw == "是" || raw == "y" || raw == "yes"
    }
}

/**
 * 最低毕业学分要求（教学执行计划查看 `jxzxjhck_cxJxzxjhckIndex.html`）。
 *
 * 只接受 `> 0` 的要求：缺失、解析失败、`0` 一律是 `null`，绝不造假数。
 */
data class GraduationRequirement(
    val minTotalCredits: Double? = null,
    val categoryMinCredits: Map<String, Double> = emptyMap(),
)

object ZhengfangRequirementParser {

    fun parse(payload: JsonObject?): GraduationRequirement {
        if (payload == null) return GraduationRequirement()
        val totals = mutableListOf<Double>()
        val categories = linkedMapOf<String, Double>()
        walk(payload, totals, categories)
        val minTotal = totals.filter { it > 0.0 }.maxOrNull()
        return GraduationRequirement(
            minTotalCredits = minTotal,
            categoryMinCredits = categories.filterValues { it > 0.0 },
        )
    }

    private fun walk(
        element: JsonElement,
        totals: MutableList<Double>,
        categories: MutableMap<String, Double>,
    ) {
        when (element) {
            is JsonObject -> {
                val total = positiveNumber(element["zdbyxf"])
                if (total != null) totals.add(total)
                val category = (element["kcxzmc"] as? JsonPrimitive)?.content?.trim()
                    ?: (element["kclbmc"] as? JsonPrimitive)?.content?.trim()
                    ?: (element["kclb"] as? JsonPrimitive)?.content?.trim()
                val categoryMin = positiveNumber(element["zdxf"])
                    ?: positiveNumber(element["minCredit"])
                if (!category.isNullOrEmpty() && categoryMin != null) {
                    categories[category] = maxOf(categories[category] ?: 0.0, categoryMin)
                }
                element.values.forEach { walk(it, totals, categories) }
            }
            is JsonArray -> element.forEach { walk(it, totals, categories) }
            else -> Unit
        }
    }

    private fun positiveNumber(element: JsonElement?): Double? {
        val raw = (element as? JsonPrimitive)?.content?.trim() ?: return null
        if (raw.isEmpty() || raw == "null") return null
        return raw.toDoubleOrNull()?.takeIf { it > 0.0 }
    }
}
