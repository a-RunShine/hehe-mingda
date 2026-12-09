package edu.swun.aci.app.ui.campus.calendar

import edu.swun.aci.app.ui.app.MainTab
import edu.swun.aci.campus.calendar.CalendarDayDetail
import edu.swun.aci.campus.calendar.CalendarScheduleTarget

/**
 * 「去课表查看第 X 周」的导航意图与状态（#354）。
 *
 * 为什么单独成文件：课表页在同批票（#351 / #356）里还会动，校历直接改课表页
 * 会把两边的改动缠在一起。这里只描述**结果状态**——校历关闭、Tab 切到课表、
 * 周次与学期已定位——由 #356 或 merger 把 [CalendarNavigationState] 接到真实的
 * 课表页参数上。
 *
 * 可观察断言在 `CalendarNavigationTest`：调用 [goToSchedule] 后
 * `calendarVisible=false`、`tab=SCHEDULE`、`scheduleWeek` 与 `scheduleTermId`
 * 都等于目标值。
 */
data class CalendarNavigationState(
    val calendarVisible: Boolean = true,
    val tab: MainTab = MainTab.HOME,
    /** 课表应定位到的周次；null 表示没有待处理的跳转。 */
    val scheduleWeek: Int? = null,
    /** 课表应定位到的学期 id（教务学期代号）。 */
    val scheduleTermId: String? = null,
    /** 课表标题要显示的学期名。 */
    val scheduleTermName: String? = null,
) {

    /** 待处理的跳转；接线方消费后把它置空。 */
    val pendingScheduleTarget: CalendarScheduleTarget?
        get() = scheduleWeek?.let { week ->
            CalendarScheduleTarget(
                week = week,
                termId = scheduleTermId.orEmpty(),
                termName = scheduleTermName.orEmpty(),
            )
        }

    fun goToSchedule(target: CalendarScheduleTarget): CalendarNavigationState = copy(
        calendarVisible = false,
        tab = MainTab.SCHEDULE,
        scheduleWeek = target.week,
        scheduleTermId = target.termId,
        scheduleTermName = target.termName,
    )

    /** 只关闭校历，不发起课表跳转。 */
    fun dismiss(): CalendarNavigationState = copy(calendarVisible = false)

    /** 接线方定位完课表后清掉跳转参数，避免再次进入课表时重复定位。 */
    fun consumeScheduleTarget(): CalendarNavigationState = copy(
        scheduleWeek = null,
        scheduleTermId = null,
        scheduleTermName = null,
    )
}

object CalendarNavigation {

    /** 只有详情里有周次（学期内）才给得出跳转目标。 */
    fun targetOf(detail: CalendarDayDetail): CalendarScheduleTarget? = detail.scheduleTarget
}
