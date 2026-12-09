package edu.swun.aci.signer

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 课表请求体。早间同步和整学期同步共用这一份，避免两处各写一套键。
 */
internal object SchedulePayloads {

    /** `querySchedule` 的周请求：只要学期代号和周次。 */
    fun weekQuery(term: String, week: Int): String = buildJsonObject {
        put("xnxqdm", term)
        put("skzc", week)
    }.toString()

    /**
     * `queryScheduleDetail` 的请求体只有 `jxbid`、`kbid`、`jxblx`、`wid`。
     *
     * `wid` 传空串。`jxblx` 只在空白时补 `"1"`：抓包里这个键必须在，
     * 已有非空值原样带上，不把别的教学班类型改成 1。
     */
    fun detailQuery(item: CourseScheduleItem): String = buildJsonObject {
        put("jxbid", item.jxbid)
        put("kbid", item.kbid)
        put("jxblx", item.jxblx?.takeIf { it.isNotBlank() } ?: "1")
        put("wid", "")
    }.toString()
}

/**
 * 按教学班补教师姓名。空姓名是「问到了但没有教师」，不是失败；
 * 连续请求失败达到 [MAX_CONSECUTIVE_FAILURES] 就停，避免拖住早间同步。
 */
object TeacherEnrichment {

    const val MAX_CONSECUTIVE_FAILURES: Int = 3

    data class Result(
        val schedule: SemesterSchedule,
        val filled: Int,
        val failed: Int,
    )

    /**
     * @param lookup 返回 null 表示这次请求失败；返回字符串（含空串）表示问到了响应。
     * 已经有姓名的课块、没有教学班编号的课块、以及 [memo] 里问过的教学班都会跳过。
     */
    suspend fun apply(
        schedule: SemesterSchedule,
        maxLookups: Int,
        memo: MutableMap<String, String>,
        maxConsecutiveFailures: Int = MAX_CONSECUTIVE_FAILURES,
        lookup: suspend (CourseScheduleItem) -> String?,
    ): Result {
        val targets = LinkedHashMap<String, CourseScheduleItem>()
        for (item in schedule.items()) {
            if (item.jsxm.isNotBlank()) continue
            if (item.jxbid.isBlank()) continue
            targets.putIfAbsent(item.jxbid, item)
        }
        val todo = targets.filterKeys { it !in memo }.keys.take(maxLookups)
        var failed = 0
        var consecutiveFailures = 0
        for (jxbid in todo) {
            val name = lookup(targets.getValue(jxbid))
            if (name == null) {
                failed += 1
                consecutiveFailures += 1
                if (consecutiveFailures >= maxConsecutiveFailures) break
                continue
            }
            consecutiveFailures = 0
            memo[jxbid] = name
        }
        val filled = schedule.items().count { item ->
            item.jsxm.isBlank() && memo[item.jxbid].orEmpty().isNotBlank()
        }
        if (filled == 0) return Result(schedule, filled, failed)
        fun withTeacher(item: CourseScheduleItem): CourseScheduleItem {
            if (item.jsxm.isNotBlank()) return item
            val name = memo[item.jxbid].orEmpty()
            return if (name.isBlank()) item else item.copy(jsxm = name)
        }
        return Result(
            schedule = SemesterSchedule(
                theorySchedule = schedule.theorySchedule.map { withTeacher(it) },
                changeSchedule = schedule.changeSchedule.map { withTeacher(it) },
            ),
            filled = filled,
            failed = failed,
        )
    }
}
