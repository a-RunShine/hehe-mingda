package edu.swun.aci.app.ui.campus.calendar

import edu.swun.aci.campus.calendar.CalendarCourse
import edu.swun.aci.campus.calendar.CalendarCourseSource
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.SemesterSchedule
import edu.swun.aci.signer.WeekResolver
import java.time.LocalDate

/**
 * 把课表缓存接到校历的「有课日 / 当天课程」上（#354）。
 *
 * 周次解析只走 [WeekResolver]（与课表页同一份 `zcmc` / `skzc` 规则），校历不另写
 * 「第几周上不上」的判断。调课表与理论表一起看：调课表里出现的条目，在本周就是有课。
 *
 * 这个适配器放在 `:app`，因为 `:core-campus` 只允许依赖 `WeekResolver` 这类白名单
 * 类型，不直接认识整份课表缓存。
 */
class SemesterCalendarCourses(
    schedule: SemesterSchedule,
    private val termId: String,
) : CalendarCourseSource {

    override fun hasScheduleForTerm(termId: String): Boolean =
        this.termId.isNotBlank() && this.termId.trim() == termId.trim()

    private val resolved: List<ResolvedCourse> = schedule.items().mapNotNull { item ->
        if (item.skxq !in 1..7 || item.kcm.isBlank()) return@mapNotNull null
        val weeks = WeekResolver.resolve(item).weeks
        if (weeks.isEmpty()) return@mapNotNull null
        ResolvedCourse(
            item = item,
            weeks = weeks,
            sectionStart = item.ksjc.trim().toIntOrNull() ?: Int.MAX_VALUE,
        )
    }

    override fun coursesOn(date: LocalDate, week: Int): List<CalendarCourse> =
        resolved
            .asSequence()
            .filter { it.item.skxq == date.dayOfWeek.value && week in it.weeks }
            .sortedWith(compareBy({ it.sectionStart }, { it.item.kcm }))
            .map { it.toCourse() }
            .distinctBy { listOf(it.name, it.section, it.time, it.room) }
            .toList()

    private data class ResolvedCourse(
        val item: CourseScheduleItem,
        val weeks: Set<Int>,
        val sectionStart: Int,
    ) {
        fun toCourse(): CalendarCourse = CalendarCourse(
            name = item.kcm.trim(),
            room = item.jasmc.trim(),
            section = sectionLabel(item.ksjc, item.jsjc),
            time = timeLabel(item.kssj),
        )
    }

    private companion object {

        fun sectionLabel(ksjc: String, jsjc: String): String {
            val start = ksjc.trim().toIntOrNull()
            val end = jsjc.trim().toIntOrNull()
            return when {
                start != null && end != null && end > start -> "$start–$end 节"
                start != null -> "$start 节"
                else -> ksjc.trim()
            }
        }

        fun timeLabel(raw: String): String {
            val trimmed = raw.trim()
            return if (trimmed.length >= 5) trimmed.substring(0, 5) else trimmed
        }
    }
}
