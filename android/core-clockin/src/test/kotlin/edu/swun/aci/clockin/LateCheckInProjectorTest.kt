package edu.swun.aci.clockin

import edu.swun.aci.clockin.home.ClockInStatus
import edu.swun.aci.clockin.home.ClockInStatusMapper
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class LateCheckInProjectorTest {

    private val date: LocalDate = LocalDate.of(2026, 12, 8)
    private val window = ClockInWindow(LocalTime.of(21, 30), LocalTime.of(23, 25))
    private val before = LocalDateTime.of(date, LocalTime.of(20, 0))
    private val inside = LocalDateTime.of(date, LocalTime.of(21, 40))
    private val after = LocalDateTime.of(date, LocalTime.of(23, 40))
    private val point = ClockInPoint.DEFAULT

    @Test
    @DisplayName("未到时段：NOT_YET，副文案给出开始时刻")
    fun 未到时段() {
        val card = LateCheckInProjector.project(
            now = before,
            plan = ClockInPlan.Ready(date, window, LocalDateTime.of(date, LocalTime.of(21, 35)), point),
        )
        assertEquals(LateCheckInUiState.NOT_YET, card.state)
        assertEquals("未到时段", card.title)
        assertEquals("21:30 后可打卡", card.subtitle)
        assertEquals("校园安全中心点", card.pointName)
    }

    @Test
    @DisplayName("可以打卡：READY")
    fun 可以打卡() {
        val card = LateCheckInProjector.project(
            now = inside,
            plan = ClockInPlan.Ready(date, window, LocalDateTime.of(date, LocalTime.of(21, 35)), point),
        )
        assertEquals(LateCheckInUiState.READY, card.state)
        assertEquals("立即打卡", card.actionLabel)
    }

    @Test
    @DisplayName("已过时段：CLOSED，并给官方入口")
    fun 已截止() {
        val card = LateCheckInProjector.project(
            now = after,
            plan = ClockInPlan.Ready(date, window, LocalDateTime.of(date, LocalTime.of(21, 35)), point),
        )
        assertEquals(LateCheckInUiState.CLOSED, card.state)
        assertEquals("官方入口", card.actionLabel)
    }

    @Test
    @DisplayName("已核验：DONE")
    fun 已打卡() {
        val ledger = ClockInLedgerEntry(
            date = date,
            attemptAt = LocalDateTime.of(date, LocalTime.of(21, 35)),
            point = point,
            phase = ClockInPhase.VERIFIED,
            result = ClockInResult.SUCCESS,
            verifiedAt = LocalDateTime.of(date, LocalTime.of(21, 36)),
        )
        val card = LateCheckInProjector.project(inside, plan = null, ledger = ledger)
        assertEquals(LateCheckInUiState.DONE, card.state)
    }

    @Test
    @DisplayName("回包成功但未核验：VERIFY_REQUIRED，绝不映射成 DONE")
    fun 未核验不冒充成功() {
        val card = LateCheckInProjector.project(
            now = inside,
            plan = null,
            lastOutcome = ClockInOutcome.SubmittedUnverified("核验不到记录"),
        )
        assertEquals(LateCheckInUiState.VERIFY_REQUIRED, card.state)
        assertNotEquals(LateCheckInUiState.DONE, card.state)
        assertEquals("已提交，待核对", card.title)
    }

    @Test
    @DisplayName("会话失效：VERIFY_REQUIRED，动作是去验证")
    fun 需验证() {
        val card = LateCheckInProjector.project(
            now = inside,
            plan = ClockInPlan.Unavailable(ClockInUnavailable.SESSION_UNAVAILABLE),
        )
        assertEquals(LateCheckInUiState.VERIFY_REQUIRED, card.state)
        assertEquals("需验证", card.title)
        assertEquals("去验证", card.actionLabel)
    }

    @Test
    @DisplayName("周末 / 节假日无时段：今日无晚打卡时段")
    fun 今日无时段() {
        val card = LateCheckInProjector.project(
            now = inside,
            plan = ClockInPlan.Unavailable(ClockInUnavailable.WINDOW_ABSENT),
        )
        assertEquals(LateCheckInUiState.NOT_YET, card.state)
        assertEquals("今日无晚打卡时段", card.title)
    }

    @Test
    @DisplayName("时段查询失败：时段未取到，并可重试")
    fun 时段未取到() {
        val card = LateCheckInProjector.project(
            now = inside,
            plan = ClockInPlan.Unavailable(ClockInUnavailable.WINDOW_NOT_PUBLISHED),
        )
        assertEquals("时段未取到", card.title)
        assertEquals("重试", card.actionLabel)
    }

    @Test
    @DisplayName("今日无需打卡：不冒充已完成")
    fun 今日无需打卡() {
        val card = LateCheckInProjector.project(
            now = inside,
            plan = ClockInPlan.Unavailable(ClockInUnavailable.NOT_NEEDED),
        )
        assertEquals(LateCheckInUiState.NOT_YET, card.state)
        assertEquals("今日无需打卡", card.title)
    }

    @Test
    @DisplayName("后台轮询进行中：复用可打卡态，副标题写正在轮询打卡")
    fun 轮询中副标题() {
        val card = LateCheckInProjector.project(
            now = inside,
            plan = ClockInPlan.Ready(date, window, LocalDateTime.of(date, LocalTime.of(21, 30)), point),
            pollingActive = true,
        )
        assertEquals(LateCheckInUiState.READY, card.state)
        assertEquals("正在轮询打卡…", card.subtitle)
        // 轮询中仍可手动打卡：入口保留。
        assertEquals("立即打卡", card.actionLabel)
    }

    @Test
    @DisplayName("21:30 之前开着开关且无时段缓存：不再误显示时段未取到")
    fun 未到时段给2130自动开始() {
        val card = LateCheckInProjector.project(
            now = LocalDateTime.of(date, LocalTime.of(20, 0)),
            plan = null,
            enabled = true,
        )
        assertEquals(LateCheckInUiState.NOT_YET, card.state)
        assertEquals("未到时段", card.title)
        assertEquals("21:30 自动开始", card.subtitle)
    }

    @Test
    @DisplayName("开关关闭时无时段缓存：仍如实写时段未取到")
    fun 关闭态无时段仍如实() {
        val card = LateCheckInProjector.project(
            now = LocalDateTime.of(date, LocalTime.of(20, 0)),
            plan = null,
            enabled = false,
        )
        assertEquals("时段未取到", card.title)
        assertEquals("重试", card.actionLabel)
    }

    @Test
    @DisplayName("详情投影与首页五态对同一输入结论一致（含 OutsideWindow）")
    fun 两处投影结论一致() {
        val plan = ClockInPlan.Ready(
            date,
            window,
            LocalDateTime.of(date, LocalTime.of(21, 35)),
            point,
        )
        val inputs = listOf(
            Triple(before, plan, null),
            Triple(inside, plan, null),
            Triple(after, plan, null),
            Triple(inside, ClockInPlan.Unavailable(ClockInUnavailable.SESSION_UNAVAILABLE), null),
            Triple(inside, ClockInPlan.Unavailable(ClockInUnavailable.WINDOW_ABSENT), null),
            Triple(inside, ClockInPlan.Unavailable(ClockInUnavailable.WINDOW_CLOSED), null),
            Triple(inside, plan, ClockInOutcome.OutsideWindow),
            Triple(inside, null, ClockInOutcome.NotNeeded),
            Triple(inside, null, ClockInOutcome.SubmittedUnverified("核验不到")),
        )
        inputs.forEach { (now, planInput, outcome) ->
            val card = LateCheckInProjector.project(now = now, plan = planInput, lastOutcome = outcome)
            val status = ClockInStatusMapper.of(lastOutcome = outcome, plan = planInput, now = now)
            assertEquals(
                ClockInStatusMapper.uiState(status),
                card.state,
                "同一份事实在详情与首页投影出不同结论：now=$now plan=$planInput outcome=$outcome",
            )
        }
        // OutsideWindow 两处都必须是「已截止」，不能一边说可以打卡。
        val outside = LateCheckInProjector.project(
            now = inside,
            plan = plan,
            lastOutcome = ClockInOutcome.OutsideWindow,
        )
        assertEquals(LateCheckInUiState.CLOSED, outside.state)
        assertEquals(
            ClockInStatus.CLOSED,
            ClockInStatusMapper.of(plan = plan, lastOutcome = ClockInOutcome.OutsideWindow, now = inside),
        )
    }
}
