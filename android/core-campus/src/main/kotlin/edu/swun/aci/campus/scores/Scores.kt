package edu.swun.aci.campus.scores

/**
 * 成绩查询的学期。`id` 与课表 / 校历的学期标识一致（如 `2026-2027-1`），
 * `name` 只用于 chip 文案。
 */
data class ScoreTerm(val id: String, val name: String)

/**
 * 一门课的原始成绩。[score] 为 `null` 表示还没出分——它是正常状态，**不是 0 分**。
 */
data class ScoreCourse(
    val name: String,
    val category: String,
    val credits: Double,
    val score: Double?,
)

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

    /** 已公布的课程；整学期未公布时为空。 */
    val publishedCourses: List<ScoreCourse>
        get() = if (!published) emptyList() else courses.filter { it.score != null }

    /** 还没出分的课程。整学期未公布时整张表都还没出分。 */
    val pendingCourses: List<ScoreCourse>
        get() = if (!published) courses else courses.filter { it.score == null }

    val pendingCount: Int get() = pendingCourses.size

    /** 加权平均分（按学分加权）；没有已公布课程时为 `null`。 */
    val average: Double?
        get() {
            val scored = publishedCourses
            if (scored.isEmpty()) return null
            val credits = scored.sumOf { it.credits }
            if (credits > 0.0) {
                return scored.sumOf { it.score!! * it.credits } / credits
            }
            // 全是 0 学分课程（讲座一类）时退回简单平均，避免除零。
            return scored.map { it.score!! }.average()
        }

    /** 已公布课程的总学分。 */
    val totalCredits: Double get() = publishedCourses.sumOf { it.credits }

    /** 已公布课程中 90 分以上（含 90）的门数。 */
    val above90: Int get() = publishedCourses.count { it.score!! >= 90.0 }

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
