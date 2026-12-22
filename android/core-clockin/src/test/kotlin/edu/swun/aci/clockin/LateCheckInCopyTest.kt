package edu.swun.aci.clockin

import edu.swun.aci.clockin.home.HomeDutyBoard
import edu.swun.aci.clockin.home.HomeDutyFacts
import edu.swun.aci.clockin.home.ClassroomDutyFacts
import edu.swun.aci.clockin.home.ClassroomStatus
import edu.swun.aci.clockin.home.ClockInFacts
import edu.swun.aci.clockin.home.ClockInStatus
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** 首页半卡与详情弹层对「无时段」给同一句结论词，不再一边未公布、一边时段未取到。 */
class LateCheckInCopyTest {

    private val date = LocalDateTime.of(2026, 12, 8, 20, 0).toLocalDate()
    private val before = LocalDateTime.of(date, LocalTime.of(20, 0))
    private val after = LocalDateTime.of(date, LocalTime.of(21, 35))

    private fun homeCard(enabled: Boolean, now: LocalDateTime) = HomeDutyBoard.project(
        HomeDutyFacts(
            classroom = ClassroomDutyFacts(enabled = true, status = ClassroomStatus.WAITING),
            clockIn = ClockInFacts(enabled = enabled, status = ClockInStatus.NOT_YET),
            now = now,
        ),
    ).clockIn

    @Test
    @DisplayName("21:30 前开启值守：首页底行与详情副标题都说 21:30 自动开始")
    fun `21点半前一致`() {
        val home = homeCard(enabled = true, now = before)
        val detail = LateCheckInProjector.project(now = before, plan = null, enabled = true)
        assertEquals("未到时段", detail.title)
        assertEquals("21:30 自动开始", detail.subtitle)
        assertEquals("21:30 自动开始", home.bottomLine)
        assertEquals(LateCheckInCopy.waitingStartText(), home.bottomLine)
    }

    @Test
    @DisplayName("21:30 后无时段：首页与详情都如实说时段未取到")
    fun `21点半后一致`() {
        val home = homeCard(enabled = true, now = after)
        val detail = LateCheckInProjector.project(now = after, plan = null, enabled = true)
        assertEquals("时段未取到", detail.title)
        assertEquals("时段未取到", home.statusLabel)
        assertEquals("点一下重试", home.bottomLine)
    }

    @Test
    @DisplayName("开关关闭且无时段：首页与详情都说时段未取到")
    fun 关闭态一致() {
        val home = homeCard(enabled = false, now = before)
        val detail = LateCheckInProjector.project(now = before, plan = null, enabled = false)
        assertEquals("时段未取到", home.bottomLine)
        assertEquals("时段未取到", detail.title)
        assertEquals("已关闭", home.statusLabel)
    }

    @Test
    @DisplayName("自动值守与精确闹钟提示里的 21:30 来自同一来源")
    fun 文案时刻同源() {
        assertEquals(
            "开启后每天 21:30 自动开始打卡；关闭只保留手动入口",
            LateCheckInCopy.autoDutyHint(),
        )
        assertEquals(
            "已排定但未授精确闹钟权限，21:30 自动开始可能延迟；请到系统设置允许精确闹钟",
            LateCheckInCopy.exactAlarmHint(),
        )
    }
}
