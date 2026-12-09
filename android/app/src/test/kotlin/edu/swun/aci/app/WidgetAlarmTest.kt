package edu.swun.aci.app

import edu.swun.aci.app.probe.ScheduleAlarmPlanner
import edu.swun.aci.app.widget.WidgetAlarm
import edu.swun.aci.app.widget.WidgetAlarmCodes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 组件心跳的 requestCode 必须离开可签时段闹钟占用的那一段。
 *
 * 若 [overlapsReserved] 永远返回 false，第二条会红；
 * 若心跳号被改回 2101，第一条会红。
 */
class WidgetAlarmTest {

    @Test
    fun `组件心跳不占用可签时段闹钟的号`() {
        assertEquals(2301, WidgetAlarm.REQUEST_CODE)
        assertEquals(WidgetAlarmCodes.REQUEST_CODE, WidgetAlarm.REQUEST_CODE)
        assertFalse(WidgetAlarmCodes.overlapsReserved(WidgetAlarm.REQUEST_CODE))
        assertFalse(WidgetAlarmCodes.windowCodes().contains(WidgetAlarm.REQUEST_CODE))
        assertTrue(WidgetAlarmCodes.REQUEST_CODE > ScheduleAlarmPlanner.REQUEST_CODE_WINDOW_BASE + ScheduleAlarmPlanner.MAX_WINDOW_ALARMS)
    }

    @Test
    fun `可签时段的起点自己会被判成冲突`() {
        assertTrue(WidgetAlarmCodes.overlapsReserved(ScheduleAlarmPlanner.REQUEST_CODE_WINDOW_BASE))
        assertTrue(WidgetAlarmCodes.overlapsReserved(ScheduleAlarmPlanner.REQUEST_CODE_MORNING_SYNC))
        assertTrue(
            WidgetAlarmCodes.overlapsReserved(
                ScheduleAlarmPlanner.requestCodeForWindow(ScheduleAlarmPlanner.MAX_WINDOW_ALARMS - 1),
            ),
        )
        assertEquals(32, WidgetAlarmCodes.windowCodes().count())
    }
}
