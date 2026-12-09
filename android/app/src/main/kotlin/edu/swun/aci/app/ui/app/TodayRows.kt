package edu.swun.aci.app.ui.app

import edu.swun.aci.signer.InsightEngine
import edu.swun.aci.signer.SemesterSchedule

/**
 * 今日课表行的组装（纯函数，供 JVM 单测）。
 *
 * 三条规则都在这里：只取当前周、只取当天、按起始节排序；
 * 节次解析不出来或超出节次表时**跳过该条**（不猜时间），而不是显示一个假时刻。
 */
fun buildTodayRows(
    schedule: SemesterSchedule?,
    week: Int,
    todayIndex: Int,
): List<TodayCourse> {
    if (schedule == null) return emptyList()
    return InsightEngine.weekCourses(schedule, week)
        .filter { it.skxq == todayIndex }
        .mapNotNull { item ->
            val start = InsightEngine.sectionOf(item.ksjc) ?: return@mapNotNull null
            val end = InsightEngine.sectionOf(item.jsjc) ?: return@mapNotNull null
            val startMin = InsightEngine.periodStart(start) ?: return@mapNotNull null
            val endMin = InsightEngine.periodEnd(end) ?: return@mapNotNull null
            TodayCourse(
                name = item.kcm,
                room = item.jasmc,
                // 教师来自 queryScheduleDetail 回填的 jsxm；空串不画。
                teacher = item.jsxm,
                startSection = start,
                endSection = end,
                startTime = InsightEngine.fmtClock(startMin),
                endTime = InsightEngine.fmtClock(endMin),
            )
        }
        .sortedBy { it.startSection }
}
