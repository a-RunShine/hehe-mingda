package edu.swun.aci.app.widget

import edu.swun.aci.app.notify.NotificationDeepLinks
import edu.swun.aci.app.probe.ProbeForegroundService
import edu.swun.aci.app.probe.ProbeScheduler
import edu.swun.aci.app.probe.ScheduleAlarmPlanner

/**
 * 组件心跳的 PendingIntent requestCode。
 *
 * 可签时段闹钟占 2101 起连续 [ScheduleAlarmPlanner.MAX_WINDOW_ALARMS] 个号。
 * 心跳如果复用其中任何一个，后注册的会把先注册的顶掉，用户只会在漏签之后才发现。
 * 所以心跳单独放在 2300 段。
 */
object WidgetAlarmCodes {

    const val REQUEST_CODE: Int = 2301
    const val INTERVAL_MS: Long = 15L * 60L * 1000L

    fun windowCodes(): IntRange =
        ScheduleAlarmPlanner.REQUEST_CODE_WINDOW_BASE until
            (ScheduleAlarmPlanner.REQUEST_CODE_WINDOW_BASE + ScheduleAlarmPlanner.MAX_WINDOW_ALARMS)

    /** 这个号是否已经分给探活、早间同步、可签时段或通知深链。 */
    fun overlapsReserved(code: Int): Boolean {
        if (code == ScheduleAlarmPlanner.REQUEST_CODE_MORNING_SYNC) return true
        if (code == ScheduleAlarmPlanner.REQUEST_CODE_WINDOW_WATCHDOG) return true
        if (code in windowCodes()) return true
        if (code == ProbeScheduler.requestCodeFor(ProbeForegroundService.MODE_PROBE)) return true
        if (code == ProbeScheduler.requestCodeFor(ProbeForegroundService.MODE_RELOGIN)) return true
        if (code == NotificationDeepLinks.REQUEST_CODE_TODAY) return true
        if (code == NotificationDeepLinks.REQUEST_CODE_SETTINGS) return true
        if (code == NotificationDeepLinks.REQUEST_CODE_REGION_PICKER) return true
        return false
    }
}
