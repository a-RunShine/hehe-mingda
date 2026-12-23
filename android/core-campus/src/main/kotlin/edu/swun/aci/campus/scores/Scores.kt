package edu.swun.aci.campus.scores

/**
 * 成绩查询的学期。`id` 与课表 / 校历的学期标识一致（如 `2026-2027-1`），
 * `name` 只用于 chip 文案。
 */
data class ScoreTerm(val id: String, val name: String)

/**
 * 一门课的原始成绩。
 *
 * - [score] 是百分制数字成绩，`null` 表示没有数字成绩；
 * - [grade] 是五级制 / 两级制 / 字母等级的文字成绩（如「优」「合格」「A」）；
 * - 两者都为 `null` 才是还没出分——它是正常状态，**不是 0 分**。
 *
 * 等级成绩算「已出分」，但不强行折算成数字参与加权平均。
 */
data class ScoreCourse(
    val name: String,
    val category: String,
    val credits: Double,
    val score: Double?,
    val grade: String? = null,
    /** 正方课程代码 `kch`；去重优先按它，没有才退回规范化课程名。 */
    val courseCode: String = "",
    /** 绩点 `jd`（没有就是 null，不造 0）。 */
    val gpa: Double? = null,
    /** 成绩/考试性质 `ksxz`（正常考试 / 补考 / 重修等）。 */
    val examNature: String? = null,
    /** 是否作废（`sfzf` / `cjzf`）：作废记录不参与通过判定与学分汇总。 */
    val invalidated: Boolean = false,
    /** 成绩所属学期（正方 `xnmmc` + `xqmmc` 归一化后的 `YYYY-YYYY-N`，未知为空串）。 */
    val termId: String = "",
    /** 成绩所属学期的展示名（如 `2024-2025 第1学期`，未知为空串）。 */
    val termName: String = "",
) {
    /** 是否已经出分：有数字成绩或文字等级都算。 */
    val isScored: Boolean get() = score != null || !grade.isNullOrBlank()
}

/**
 * 一个学期的成绩 board：原始课程 + 只从已公布课程算出的概览。
 *
 * 概览不放 0 占位：没有已公布课程时 [average] 是 `null`，由页面决定显示
 * 「尚未公布」还是「没有数据」。这样「未出分」不会被画成 0 分。
 *
 * 计算只看 [publishedCourses]：
 * - 整学期 `published = false` 时一门都不算；
 * - `score == null` 的课程不参与均分、学分与 90 分以上统计。
 */
data class ScoreBoard(
    val term: ScoreTerm,
    val published: Boolean,
    val courses: List<ScoreCourse>,
) {

    /** 已公布的课程；整学期未公布时为空。等级成绩也算已公布。 */
    val publishedCourses: List<ScoreCourse>
        get() = if (!published) emptyList() else courses.filter { it.isScored }

    /** 还没出分的课程。整学期未公布时整张表都还没出分。 */
    val pendingCourses: List<ScoreCourse>
        get() = if (!published) courses else courses.filter { !it.isScored }

    val pendingCount: Int get() = pendingCourses.size

    /**
     * 加权平均分（按学分加权）；没有数字成绩时为 `null`。
     * 只有等级成绩的课程不强行当 0 分参与均分。
     */
    val average: Double?
        get() {
            val scored = publishedCourses.filter { it.score != null }
            if (scored.isEmpty()) return null
            val credits = scored.sumOf { it.credits }
            if (credits > 0.0) {
                return scored.sumOf { it.score!! * it.credits } / credits
            }
            // 全是 0 学分课程（讲座一类）时退回简单平均，避免除零。
            return scored.map { it.score!! }.average()
        }

    /** 已公布课程的总学分（含等级成绩课程）。 */
    val totalCredits: Double get() = publishedCourses.sumOf { it.credits }

    /** 已公布课程中数字成绩 90 分以上（含 90）的门数。 */
    val above90: Int get() = publishedCourses.count { it.score != null && it.score >= 90.0 }

    companion object {
        fun of(term: ScoreTerm, published: Boolean, courses: List<ScoreCourse>): ScoreBoard =
            ScoreBoard(term = term, published = published, courses = courses)
    }
}

/** 一次成绩查询。`nowEpochMillis` 由调用方传入：board 与新鲜度都不读墙钟。 */
data class ScoreQuery(
    val term: ScoreTerm,
    val nowEpochMillis: Long,
)
