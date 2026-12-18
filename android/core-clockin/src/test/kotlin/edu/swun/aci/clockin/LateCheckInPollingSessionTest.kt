package edu.swun.aci.clockin

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 晚打卡轮询会话的纯 JVM 测试（ADR-0018）。
 *
 * 假时钟 + 前进式假休眠器：不靠真实等待即可覆盖「等到开窗」「断网恢复后补提」
 * 「待核对只核验」「截止收工」等跨多轮行为。
 */
class LateCheckInPollingSessionTest {

    private val date: LocalDate = LocalDate.of(2026, 12, 8)
    private val window = ClockInWindow(LocalTime.of(21, 30), LocalTime.of(23, 25))
    private val deadline: LocalDateTime = LocalDateTime.of(date, LocalTime.of(23, 25))

    private fun session(
        gateway: ScriptedClockInGateway,
        store: InMemoryClockInStore,
        clock: MutableClock,
        sleeper: AdvancingSleeper,
    ): LateCheckInPollingSession = LateCheckInPollingSession(
        duty = DefaultLateCheckInDuty(
            gateway = gateway,
            store = store,
            clock = clock,
            runLog = RecordingRunLog(),
        ),
        clock = clock,
        sleeper = sleeper,
        runLog = RecordingRunLog(),
    )

    private fun run(
        gateway: ScriptedClockInGateway = ScriptedClockInGateway(),
        store: InMemoryClockInStore = InMemoryClockInStore(),
        start: LocalDateTime = LocalDateTime.of(date, LocalTime.of(21, 30)),
        deadlineAt: LocalDateTime = deadline,
        intervalMillis: Long = 60_000L,
    ): Triple<LateCheckInPollingSession.PollResult, ScriptedClockInGateway, AdvancingSleeper> {
        val clock = MutableClock(start)
        val sleeper = AdvancingSleeper(clock)
        val result = runBlocking {
            session(gateway, store, clock, sleeper).runPolling(date, deadlineAt, intervalMillis)
        }
        return Triple(result, gateway, sleeper)
    }

    @Test
    @DisplayName("顺利时第一轮提交并核验成功，当轮退出，不再休眠")
    fun 首轮成功即收工() {
        val (result, gateway, sleeper) = run()
        assertTrue(result.outcome is ClockInOutcome.Submitted, "应提交成功：${result.outcome}")
        assertEquals(1, result.rounds)
        assertEquals(0, sleeper.sleeps, "首轮成功后不得再休眠等待")
        assertEquals(1, gateway.triggerCalls)
    }

    @Test
    @DisplayName("服务端已显示打过：首轮即收工，不提交")
    fun 已打过首轮收工() {
        val gateway = ScriptedClockInGateway().apply {
            status = ClockInStatusFacts(isNeedClock = true, isClock = true)
        }
        val (result, _, sleeper) = run(gateway = gateway)
        assertEquals(ClockInOutcome.AlreadyDone, result.outcome)
        assertEquals(1, result.rounds)
        assertEquals(0, sleeper.sleeps)
        assertEquals(0, gateway.triggerCalls)
    }

    @Test
    @DisplayName("今日无需打卡 / 无时段：首轮即收工，不提交")
    fun 无需打卡首轮收工() {
        val gateway = ScriptedClockInGateway().apply {
            status = ClockInStatusFacts(isNeedClock = false, isClock = false)
        }
        val (result, _, _) = run(gateway = gateway)
        assertEquals(ClockInOutcome.NotNeeded, result.outcome)
        assertEquals(0, gateway.triggerCalls)

        val absent = ScriptedClockInGateway().apply { window = null }
        val (absentResult, _, _) = run(gateway = absent)
        assertEquals(ClockInOutcome.NotNeeded, absentResult.outcome)
        assertEquals(0, absent.triggerCalls)
    }

    @Test
    @DisplayName("21:30 前启动：等到开窗才提交，不提前放弃")
    fun 早于开窗持续等待() {
        val start = LocalDateTime.of(date, LocalTime.of(21, 15))
        val (result, gateway, sleeper) = run(start = start)
        assertTrue(result.outcome is ClockInOutcome.Submitted, "等到开窗后应提交：${result.outcome}")
        // 21:15 → 21:30 共 15 分钟，每分钟一轮：第 16 轮开窗提交。
        assertEquals(16, result.rounds)
        assertEquals(15, sleeper.sleeps)
        assertEquals(1, gateway.triggerCalls, "只提交一次")
    }

    @Test
    @DisplayName("时段查询前 3 次失败：第 4 轮恢复后提交，不提前放弃")
    fun 查询失败恢复后提交() {
        val gateway = ScriptedClockInGateway().apply { windowFailFirstCalls = 3 }
        val (result, _, sleeper) = run(gateway = gateway)
        assertTrue(result.outcome is ClockInOutcome.Submitted, "恢复后应提交：${result.outcome}")
        assertEquals(4, result.rounds)
        assertEquals(3, sleeper.sleeps)
    }

    @Test
    @DisplayName("提交传输失败：下一轮先核验再补提，不设 3 次上限")
    fun 传输失败无限次补提() {
        // 前 4 次提交都传输失败且服务端未打卡，第 5 次成功：第 5 轮必须仍在补提。
        val gateway = ScriptedClockInGateway().apply {
            verifyRecordValue = null
            triggerResult = ClockInTriggerResult.TransportFailed("timeout")
            onTrigger = {
                if (triggerCalls >= 5) {
                    triggerResult = ClockInTriggerResult.Accepted
                    verifyRecordValue = ClockInRecord(
                        clockAt = LocalDateTime.of(date, LocalTime.of(21, 36)),
                        pointName = "校园安全中心点",
                    )
                }
            }
        }
        val (result, _, _) = run(gateway = gateway)
        assertTrue(result.outcome is ClockInOutcome.Submitted, "第 5 轮应补提成功：${result.outcome}")
        assertEquals(5, result.rounds, "前 4 轮失败、第 5 轮成功，不设 3 次上限")
        assertEquals(5, gateway.triggerCalls)
    }

    @Test
    @DisplayName("已回包待核对：后续轮只核验，绝不重复提交，到达截止收口")
    fun 待核对只核验不重提() {
        val gateway = ScriptedClockInGateway().apply {
            // 首轮回包成功但整晚核验不到记录。
            verifyRecordValue = null
        }
        val (result, _, _) = run(gateway = gateway)
        // 整晚核验不到 → 到达截止收口，期间只提交过首轮那 1 次。
        assertEquals(1, gateway.triggerCalls, "已回包成功绝不重复提交")
        assertTrue(result.rounds > 1, "应持续轮询核验而不是首轮放弃")
    }

    @Test
    @DisplayName("业务明确拒绝：立刻停止，不补提也不补异常")
    fun 业务拒绝立刻停止() {
        val gateway = ScriptedClockInGateway().apply {
            triggerResult = ClockInTriggerResult.BusinessRejected(500, "签到失败")
        }
        val (result, _, sleeper) = run(gateway = gateway)
        assertTrue(result.outcome is ClockInOutcome.NeedsHuman, "应转人工：${result.outcome}")
        assertEquals(1, result.rounds, "业务拒绝不得进入下一轮")
        assertEquals(0, sleeper.sleeps)
        assertEquals(1, gateway.triggerCalls)
    }

    @Test
    @DisplayName("账本损坏且核验不到：立刻停止，不提交")
    fun 账本损坏立刻停止() {
        val store = InMemoryClockInStore().apply { corruptLedger = true }
        val gateway = ScriptedClockInGateway().apply { verifyRecordValue = null }
        val (result, _, sleeper) = run(gateway = gateway, store = store)
        assertTrue(result.outcome is ClockInOutcome.NeedsHuman, "应转人工：${result.outcome}")
        assertEquals(ClockInHumanReason.LEDGER_CORRUPT, (result.outcome as ClockInOutcome.NeedsHuman).reason)
        assertEquals(0, gateway.triggerCalls, "账本损坏绝不提交")
        assertEquals(0, sleeper.sleeps)
    }

    @Test
    @DisplayName("到达时段截止仍未打上：停止轮询，不再提交")
    fun 到达截止停止() {
        val gateway = ScriptedClockInGateway().apply {
            triggerResult = ClockInTriggerResult.TransportFailed("timeout")
            verifyRecordValue = null
        }
        val short = window.copy(end = LocalTime.of(21, 40))
        gateway.window = short
        val shortDeadline = LocalDateTime.of(date, short.end)
        val (result, _, _) = run(
            gateway = gateway,
            start = LocalDateTime.of(date, LocalTime.of(21, 35)),
            deadlineAt = shortDeadline,
        )
        assertTrue(result.outcome is ClockInOutcome.Failed, "截止未打上应为失败收口：${result.outcome}")
        assertTrue(result.rounds in 1..6, "21:35 起每分钟一轮，最多 5 轮：${result.rounds}")
    }

    @Test
    @DisplayName("查不到截止时刻：按 23:50 兜底收工，不半夜空转")
    fun 兜底2350收工() {
        val fallbackDeadline = LateCheckInPollingSession.resolveDeadline(null, date)
        assertEquals(LocalDateTime.of(date, LocalTime.of(23, 50)), fallbackDeadline)
        val gateway = ScriptedClockInGateway().apply {
            windowFailFirstCalls = 10_000 // 整晚查不到时段
        }
        val (result, _, _) = run(
            gateway = gateway,
            start = LocalDateTime.of(date, LocalTime.of(23, 48)),
            deadlineAt = fallbackDeadline,
        )
        assertEquals(2, result.rounds, "23:48 起两轮后到达 23:50 兜底：${result.rounds}")
        assertEquals(0, gateway.triggerCalls, "查不到时段绝不提交")
    }

    @Test
    @DisplayName("resolveDeadline：有时段用时段结束，无时段用 23:50")
    fun 截止解析规则() {
        assertEquals(
            LocalDateTime.of(date, LocalTime.of(23, 25)),
            LateCheckInPollingSession.resolveDeadline(window, date),
        )
        assertEquals(
            LocalDateTime.of(date, LocalTime.of(23, 50)),
            LateCheckInPollingSession.resolveDeadline(null, date),
        )
    }

    @Test
    @DisplayName("首轮复用调用方已查到的计划：不重复查询时段，立刻提交")
    fun 首轮复用预查计划() {
        val gateway = ScriptedClockInGateway()
        val store = InMemoryClockInStore()
        val clock = MutableClock(LocalDateTime.of(date, LocalTime.of(21, 30)))
        val sleeper = AdvancingSleeper(clock)
        val session = session(gateway, store, clock, sleeper)
        val precomputed = ClockInPlan.Ready(
            date = date,
            window = window,
            targetAt = LocalDateTime.of(date, LocalTime.of(21, 30)),
            point = ClockInPoint.DEFAULT,
        )
        val result = runBlocking {
            session.runPolling(date, deadline, initialPlan = precomputed)
        }
        assertTrue(result.outcome is ClockInOutcome.Submitted, "应首轮提交：${result.outcome}")
        assertEquals(1, result.rounds)
        assertEquals(0, sleeper.sleeps, "首轮成功后不得再休眠")
        // 只走 duty.run 内部的一次重新校验（ADR-0018：plan 不是提交授权）；
        // 轮询入口不再为同一轮额外查一遍 plan。
        assertEquals(1, gateway.windowCalls, "时段查询次数应为 1（run 内校验），不是 2")
    }

    @Test
    @DisplayName("预查计划失败：首轮按失败继续重试，恢复后提交")
    fun 预查失败继续重试() {
        val gateway = ScriptedClockInGateway().apply { windowFailFirstCalls = 1 }
        val store = InMemoryClockInStore()
        val clock = MutableClock(LocalDateTime.of(date, LocalTime.of(21, 30)))
        val sleeper = AdvancingSleeper(clock)
        val session = session(gateway, store, clock, sleeper)
        val precomputed = ClockInPlan.Unavailable(ClockInUnavailable.WINDOW_NOT_PUBLISHED)
        val result = runBlocking {
            session.runPolling(date, deadline, initialPlan = precomputed)
        }
        // 第 1 轮消费预查失败结果继续等；第 2 轮查询失败继续等；第 3 轮恢复并提交。
        assertTrue(result.outcome is ClockInOutcome.Submitted, "第 3 轮恢复后应提交：${result.outcome}")
        assertEquals(3, result.rounds)
    }
}
