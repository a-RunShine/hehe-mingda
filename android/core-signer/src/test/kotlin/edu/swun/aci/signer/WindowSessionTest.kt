package edu.swun.aci.signer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 窗口值守会话的整窗测试（#213）。
 *
 * 用假时钟、假睡眠器、假 duty、假账本 / 唤醒锁 / 日志 / 通知 / 组件 / 预热 / 开关
 * 把一整个窗口跑完，断言端口调用顺序、睡眠时长、账本写入与返回结果。
 * 不依赖 Robolectric，也不碰 WebView。
 */
class WindowSessionTest {

    // ------------------------------------------------------------------ 夹具

    private val start: LocalDateTime = START

    private fun course(
        name: String = "线性代数Ⅰ",
        kssj: String = "18:00",
        jssj: String = "18:45",
        jasmc: String = "BS-241",
    ) = CourseScheduleItem(
        kcm = name,
        kbid = "KB1",
        jxbid = "JX1",
        kssj = kssj,
        jssj = jssj,
        jasmc = jasmc,
        skxq = 4,
    )

    private fun plan(
        week: Int = 13,
        courses: List<CourseScheduleItem> = listOf(course()),
        stopAt: LocalDateTime = start.plusMinutes(30),
        wakeAt: LocalDateTime? = null,
        spanKey: String? = null,
    ) = WindowStartPlan.Ready(
        week = week,
        courses = courses,
        stopAt = stopAt,
        wakeAt = wakeAt,
        spanKey = spanKey,
    )

    private fun config(
        wakeLeadMinutes: Int = 5,
        pollIntervalMillis: Long = 8_000L,
        pollJitterMillis: Long = 3_000L,
    ) = SignerConfig(
        wakeLeadMinutes = wakeLeadMinutes,
        pollIntervalMillis = pollIntervalMillis,
        pollJitterMillis = pollJitterMillis,
    )

    /** 记录 sleep 并推进假时钟。 */
    private class RecordingSleeper(private val clock: FakeClock) : Sleeper {
        val sleeps: MutableList<Long> = mutableListOf()
        override suspend fun sleep(millis: Long) {
            sleeps += millis
            clock.advanceMillis(millis)
        }
    }

    private class ScriptedStep(
        val step: DutyStep,
        val serverSigned: Set<String> = emptySet(),
        /** 本轮服务端事实；默认 null 模拟「这一轮没选中活动」。 */
        val serverSignStatus: ServerSignStatus? = null,
        val activityEndsAtEpochMillis: Long? = null,
    )

    /**
     * 脚本化 duty：按队列逐轮下发 [DutyStep]。
     *
     * 语义尽量贴近真实 `WindowDuty`：`serverSignedIds` 只增不减，终结态
     * （SessionLost / RushiBlocked / PersistFailed）会把自己关掉。
     *
     * 刻意简化：真实 duty 只在终结态或 `close()` 后才 `isClosed`，这里**脚本耗尽**也置
     * `closed = true`，免得每条用例都跑到 stopAt。依赖这一点的用例测的是节拍，不是关闭语义。
     */
    private class FakeDuty(
        private val clock: FakeClock,
        script: List<ScriptedStep> = emptyList(),
        private val endless: DutyStep? = null,
        var closeResult: WindowDutyResult = WindowDutyResult(emptyList(), emptyList()),
    ) : WindowDutyPort {

        private val queue = ArrayDeque(script)
        val stepTimes: MutableList<LocalDateTime> = mutableListOf()
        var stepCalls: Int = 0
        var closeCalls: Int = 0
        var serverSignStatus: ServerSignStatus? = null
        var activityEndsAtEpochMillis: Long? = null
        private var signed: Set<String> = emptySet()
        private var closed: Boolean = false

        override val isClosed: Boolean get() = closed
        override val serverSignedIds: Set<String> get() = signed
        override val lastServerSignStatus: ServerSignStatus? get() = serverSignStatus
        override val lastActivityEndsAtEpochMillis: Long? get() = activityEndsAtEpochMillis

        override suspend fun step(): DutyStep {
            stepCalls += 1
            stepTimes += clock.currentLocalDateTime()
            if (endless != null) {
                if (endless.shouldHaltWindow) closed = true
                return endless
            }
            val next = if (queue.isEmpty()) ScriptedStep(DutyStep.Idle()) else queue.removeFirst()
            signed = signed + next.serverSigned
            // 每轮事实随脚本走：null 必须真的把上一轮的旧事实覆盖掉。
            serverSignStatus = next.serverSignStatus
            activityEndsAtEpochMillis = next.activityEndsAtEpochMillis
            if (next.step.shouldHaltWindow || queue.isEmpty()) closed = true
            return next.step
        }

        override suspend fun close(): WindowDutyResult {
            closeCalls += 1
            closed = true
            return closeResult
        }
    }

    private class RecordingLedger : WindowLedger {
        data class Start(
            val plannedSpanKey: String?,
            val startedAt: LocalDateTime,
            val stopAt: LocalDateTime,
            val courseName: String?,
            val roomName: String?,
            val nowEpochMillis: Long,
        )

        data class Step(
            val nowEpochMillis: Long,
            val courseName: String?,
            val roomName: String?,
            val healthWire: String?,
            val signedCountInWindow: Int,
            val serverSignStatus: ServerSignStatus?,
            val activityEndsAtEpochMillis: Long?,
        )

        data class SessionLoss(
            val detail: String,
            val reason: String?,
            val nowEpochMillis: Long,
            val today: LocalDate,
        )

        data class Rushi(val nowEpochMillis: Long, val today: LocalDate)

        val starts: MutableList<Start> = mutableListOf()
        val steps: MutableList<Step> = mutableListOf()
        val stops: MutableList<Long> = mutableListOf()
        val sessionLosses: MutableList<SessionLoss> = mutableListOf()
        val rushiBlocks: MutableList<Rushi> = mutableListOf()

        override suspend fun onWindowStarted(
            plannedSpanKey: String?,
            startedAt: LocalDateTime,
            stopAt: LocalDateTime,
            courseName: String?,
            roomName: String?,
            nowEpochMillis: Long,
        ) {
            starts += Start(plannedSpanKey, startedAt, stopAt, courseName, roomName, nowEpochMillis)
        }

        override suspend fun onWindowStep(
            nowEpochMillis: Long,
            courseName: String?,
            roomName: String?,
            healthWire: String?,
            signedCountInWindow: Int,
            serverSignStatus: ServerSignStatus?,
            activityEndsAtEpochMillis: Long?,
        ) {
            steps += Step(
                nowEpochMillis,
                courseName,
                roomName,
                healthWire,
                signedCountInWindow,
                serverSignStatus,
                activityEndsAtEpochMillis,
            )
        }

        override suspend fun onWindowStopped(nowEpochMillis: Long) {
            stops += nowEpochMillis
        }

        override suspend fun onSessionLost(
            detail: String,
            sessionLossReason: String?,
            nowEpochMillis: Long,
            today: LocalDate,
        ) {
            sessionLosses += SessionLoss(detail, sessionLossReason, nowEpochMillis, today)
        }

        override suspend fun onRushiBlocked(nowEpochMillis: Long, today: LocalDate) {
            rushiBlocks += Rushi(nowEpochMillis, today)
        }
    }

    private class RecordingWakeLock : WakeLock {
        val acquires: MutableList<Long> = mutableListOf()
        override fun acquire(timeoutMillis: Long) {
            acquires += timeoutMillis
        }
    }

    private class RecordingRunLog : RunLog {
        val entries: MutableList<String> = mutableListOf()
        override fun append(text: String) {
            entries += text
        }

        fun contains(fragment: String): Boolean = entries.any { it.contains(fragment) }
    }

    private class RecordingWindowNotifier : WindowNotifier {
        data class ForegroundStatus(val courseName: String, val roomName: String?, val lastPollAt: String)
        data class Closing(val signedCount: Int, val stoppedAt: LocalDateTime)

        val foregroundStatuses: MutableList<ForegroundStatus> = mutableListOf()
        val foregroundTexts: MutableList<String> = mutableListOf()
        val phases: MutableList<String> = mutableListOf()
        var resetCount: Int = 0
        var missedAlertCount: Int = 0
        val closingSummaries: MutableList<Closing> = mutableListOf()

        override fun updateForegroundStatus(courseName: String, roomName: String?, lastPollAt: String) {
            foregroundStatuses += ForegroundStatus(courseName, roomName, lastPollAt)
        }

        override fun updateForegroundText(text: String) {
            foregroundTexts += text
        }

        override fun publishPhase(phase: String) {
            phases += phase
        }

        override fun resetNotifyContext() {
            resetCount += 1
        }

        override fun postMissedSignAlert() {
            missedAlertCount += 1
        }

        override fun postClosingSummary(signedCount: Int, stoppedAt: LocalDateTime) {
            closingSummaries += Closing(signedCount, stoppedAt)
        }
    }

    private class RecordingWidgetRefresh : WidgetRefresh {
        val requests: MutableList<WindowWidgetReason> = mutableListOf()
        override fun request(reason: WindowWidgetReason) {
            requests += reason
        }
    }

    private class RecordingWarmUp(
        var result: HealthResult = HealthResult(HealthState.OK),
    ) : WindowWarmUp {
        var calls: Int = 0
        override suspend fun warmUp(): HealthResult {
            calls += 1
            return result
        }
    }

    private class FakeAutoDutyGate(var enabled: Boolean = true) : AutoDutyGate {
        var checks: Int = 0
        override suspend fun isEnabled(): Boolean {
            checks += 1
            return enabled
        }
    }

    /** 一整套替身 + 被测会话。 */
    private inner class Harness(
        val clock: FakeClock = FakeClock(),
        val plan: WindowStartPlan.Ready,
        script: List<ScriptedStep> = emptyList(),
        endless: DutyStep? = null,
        autoEnabled: Boolean = true,
        val config: SignerConfig = config(),
        randomUnit: RandomUnit = RandomUnit { 0.5 },
    ) {
        val sleeper = RecordingSleeper(clock)
        val ledger = RecordingLedger()
        val wakeLock = RecordingWakeLock()
        val runLog = RecordingRunLog()
        val notifier = RecordingWindowNotifier()
        val widgets = RecordingWidgetRefresh()
        val warmUp = RecordingWarmUp()
        val autoDuty = FakeAutoDutyGate(autoEnabled)
        val duty = FakeDuty(clock, script, endless)
        val session = WindowSession(
            clock = clock,
            sleeper = sleeper,
            ledger = ledger,
            wakeLock = wakeLock,
            runLog = runLog,
            notifier = notifier,
            widgets = widgets,
            warmUp = warmUp,
            autoDuty = autoDuty,
            randomUnit = randomUnit,
        )

        suspend fun run(manual: Boolean = false): WindowSessionResult =
            session.run(plan, duty, config, manual)
    }

    // ------------------------------------------------------------------ 预热

    @Test
    @DisplayName("预热心跳按 min(预热剩余, 30s) 写账本，轮询在 wakeAt + lead 才开始探测")
    fun warmUpHeartbeatAndPollingStart() = runBlocking {
        val h = Harness(
            plan = plan(wakeAt = start.plusMinutes(5).plusSeconds(25), stopAt = start.plusMinutes(30)),
            script = listOf(ScriptedStep(DutyStep.Idle()), ScriptedStep(DutyStep.Idle())),
        )

        val result = h.run()

        // 预热 10 分 25 秒：20 个整 30 秒 + 最后一个 25 秒。
        assertEquals(30_000L, h.sleeper.sleeps.first())
        assertEquals(25_000L, h.sleeper.sleeps[20])
        assertEquals(21, h.ledger.steps.count { it.nowEpochMillis < POLLING_START_EPOCH })
        assertTrue(
            h.ledger.steps.take(21).all { it.healthWire == HealthState.OK.wire && it.signedCountInWindow == 0 },
            "预热心跳必须写 OK 与 0：" + h.ledger.steps.take(21),
        )
        assertEquals(start.plusMinutes(10).plusSeconds(25), h.duty.stepTimes.first())
        assertTrue(h.runLog.contains("进入窗口预热期：预热就绪，等待正式轮询 18:10"))
        assertTrue(h.notifier.foregroundTexts.contains("窗口预热：等待 18:10 开始轮询"))
        assertTrue(h.runLog.contains("窗口预热 ok"))
        assertEquals(1, h.warmUp.calls)
        assertEquals(1, h.duty.closeCalls)
        assertNull(result.haltReason)
    }

    @Test
    @DisplayName("预热期到达 stopAt：不再调 step，收口仍执行")
    fun warmUpReachesStopAt() = runBlocking {
        val h = Harness(
            plan = plan(wakeAt = start.plusMinutes(5), stopAt = start.plusMinutes(5)),
            endless = DutyStep.Idle(),
        )

        h.run()

        assertEquals(0, h.duty.stepCalls)
        assertEquals(1, h.duty.closeCalls)
        assertEquals(1, h.ledger.stops.size)
        assertEquals(10, h.ledger.steps.size, "预热到 18:05 应写 10 次心跳")
        assertTrue(h.sleeper.sleeps.all { it == 30_000L }, "预热睡眠不得跨过 stopAt：" + h.sleeper.sleeps)
    }

    @Test
    @DisplayName("轮询期到达 stopAt：不再调 step，收口仍执行")
    fun pollingReachesStopAt() = runBlocking {
        val stopAt = start.plusMinutes(1)
        val h = Harness(
            plan = plan(stopAt = stopAt),
            endless = DutyStep.Idle(),
        )

        h.run()

        assertEquals(1, h.duty.closeCalls)
        assertTrue(h.duty.stepCalls > 0)
        assertTrue(h.duty.stepTimes.all { it.isBefore(stopAt) }, "stopAt 之后不得再探测：" + h.duty.stepTimes)
        assertTrue(h.sleeper.sleeps.all { it <= 60_000L })
    }

    // ------------------------------------------------------------------ 服务端可签状态（#296）

    @Test
    @DisplayName("每轮账本带上服务端事实；上一轮有事实、这一轮没活动时两个字段都被 null 覆盖")
    fun ledgerReceivesServerSignFactsAndClearsThem() = runBlocking {
        val endsAt = 540_000L
        val h = Harness(
            plan = plan(stopAt = start.plusMinutes(3)),
            script = listOf(
                ScriptedStep(
                    DutyStep.Idle(),
                    serverSignStatus = ServerSignStatus.NOT_IN_TIME,
                    activityEndsAtEpochMillis = endsAt,
                ),
                // 第二轮没选中活动：事实必须是 null，而不是沿用上一轮。
                ScriptedStep(DutyStep.Idle()),
            ),
        )

        h.run()

        assertEquals(2, h.ledger.steps.size, "两轮探测各写一次账本：" + h.ledger.steps)
        assertEquals(ServerSignStatus.NOT_IN_TIME, h.ledger.steps[0].serverSignStatus)
        assertEquals(endsAt, h.ledger.steps[0].activityEndsAtEpochMillis ?: Long.MIN_VALUE)
        assertNull(h.ledger.steps[1].serverSignStatus, "没活动的轮次必须清掉服务端状态")
        assertNull(h.ledger.steps[1].activityEndsAtEpochMillis, "没活动的轮次必须清掉活动到期时刻")
    }

    @Test
    @DisplayName("服务端说不在时间不改变轮询节奏、不提前收口（ADR-0010）")
    fun serverNotInTimeDoesNotChangeCadence() = runBlocking {
        fun harnessWith(status: ServerSignStatus?): Harness =
            Harness(plan = plan(stopAt = start.plusMinutes(5)), endless = DutyStep.Idle()).also {
                it.duty.serverSignStatus = status
            }
        val allowed = harnessWith(ServerSignStatus.ALLOW)
        val notInTime = harnessWith(ServerSignStatus.NOT_IN_TIME)

        allowed.run()
        notInTime.run()

        assertEquals(allowed.duty.stepCalls, notInTime.duty.stepCalls, "探测轮数必须一致")
        assertEquals(allowed.sleeper.sleeps, notInTime.sleeper.sleeps, "轮询间隔必须一致")
        assertEquals(allowed.duty.closeCalls, notInTime.duty.closeCalls)
        assertEquals(allowed.ledger.stops.size, notInTime.ledger.stops.size, "收口时点必须一致")
    }

    // ------------------------------------------------------------------ 整窗模拟

    @Test
    @DisplayName("整窗模拟：18:00 进窗预热 → 18:05 轮询签到 → 18:06 收口")
    fun fullWindowWarmUpPollingSignClose() = runBlocking {
        val pollingStart = start.plusMinutes(5)
        val spanKey = "2026-11-26T18:00:00~2026-11-26T18:06:00"
        val h = Harness(
            plan = plan(wakeAt = start, stopAt = start.plusMinutes(6), spanKey = spanKey),
            script = listOf(
                ScriptedStep(DutyStep.Idle()),
                ScriptedStep(DutyStep.Signed("act-1")),
            ),
        )
        h.duty.closeResult = WindowDutyResult(
            signedActivityIds = listOf("act-1"),
            skippedReasons = emptyList(),
            activityDiscovered = true,
            signedSuccess = true,
        )

        val result = h.run()

        // 1) 进窗：先写「窗口开始」账本，时段标识取计划值。
        assertEquals(1, h.ledger.starts.size)
        assertEquals(spanKey, h.ledger.starts.single().plannedSpanKey)

        // 2) 预热：18:00~18:04:30 共 10 个心跳，全部 OK / 已签 0。
        val warmSteps = h.ledger.steps.take(10)
        assertEquals(10, warmSteps.size, "预热 5 分钟应写 10 次心跳：" + h.ledger.steps)
        assertTrue(
            warmSteps.all { it.healthWire == HealthState.OK.wire && it.signedCountInWindow == 0 },
            "预热心跳必须是 OK / 0：" + warmSteps,
        )
        // 首个探测不早于轮询起点（18:05），预热期不调 step。
        assertEquals(pollingStart, h.duty.stepTimes.first())
        assertFalse(h.duty.stepTimes.first().isBefore(pollingStart))

        // 3) 轮询：Idle 之后 Signed，账本里的已签数跟着 +1。
        assertEquals(12, h.ledger.steps.size)
        assertEquals(listOf(0, 1), h.ledger.steps.drop(10).map { it.signedCountInWindow })
        assertEquals(listOf(WindowWidgetReason.SIGNED), h.widgets.requests)

        // 4) 收口：窗口停止账本 → duty.close() → 收口摘要（摘要由 notifier 端口发出，
        //    宿主 adapter 再把它写成屏内「收口：…」那行）。
        assertEquals(1, h.ledger.stops.size)
        assertEquals(1, h.duty.closeCalls)
        val closing = h.notifier.closingSummaries.single()
        assertEquals(1, closing.signedCount)
        assertEquals(result.stoppedAt, closing.stoppedAt)

        // 屏内日志四类行：进窗 / 预热 / 签到 / （收口由上面的 closingSummaries 断言）。
        assertTrue(h.runLog.contains("进入可签时段值守：第 13 周，1 节课，收口 18:06"))
        assertTrue(h.runLog.contains("进入窗口预热期：预热就绪，等待正式轮询 18:05"))
        assertTrue(h.runLog.contains("窗口预热 ok"))
        assertTrue(h.runLog.contains("签到了：act-1（本窗口第 1 次）"))

        assertEquals(1, result.signedCount)
        assertFalse(result.missedSignShouldAlert)
        assertNull(result.haltReason)
        assertEquals(spanKey, result.plannedSpanKey)
    }

    // ------------------------------------------------------------------ 自动值守开关

    @Test
    @DisplayName("自动值守关闭：预热期退出，收口仍执行")
    fun autoDutyOffDuringWarmUp() = runBlocking {
        val h = Harness(
            plan = plan(wakeAt = start.plusMinutes(5), stopAt = start.plusMinutes(30)),
            autoEnabled = false,
        )

        h.run()

        assertTrue(h.runLog.contains("自动值守已关闭，预热期直接结束本次窗口值守"))
        assertEquals(0, h.duty.stepCalls)
        assertEquals(1, h.duty.closeCalls)
        assertEquals(1, h.ledger.stops.size)
    }

    @Test
    @DisplayName("自动值守关闭：轮询期立即退出，收口仍执行")
    fun autoDutyOffDuringPolling() = runBlocking {
        val h = Harness(
            plan = plan(stopAt = start.plusMinutes(30)),
            endless = DutyStep.Idle(),
            autoEnabled = false,
        )

        h.run()

        assertTrue(h.runLog.contains("自动值守已关闭，立即结束本次窗口值守"))
        assertEquals(0, h.duty.stepCalls)
        assertEquals(1, h.duty.closeCalls)
        assertEquals(1, h.ledger.stops.size)
    }

    @Test
    @DisplayName("manual = true 绕过自动值守开关")
    fun manualBypassesAutoDutySwitch() = runBlocking {
        val h = Harness(
            plan = plan(stopAt = start.plusMinutes(30)),
            script = listOf(ScriptedStep(DutyStep.Idle())),
            autoEnabled = false,
        )

        h.run(manual = true)

        assertEquals(1, h.duty.stepCalls)
        assertFalse(h.runLog.contains("自动值守已关闭"))
        assertEquals(1, h.duty.closeCalls)
    }

    // ------------------------------------------------------------------ 每轮结局

    @Test
    @DisplayName("签到 / 跳过 / 空闲：日志与账本计数正确，Signed 先自增")
    fun signedSkippedIdleLedgerCounts() = runBlocking {
        val h = Harness(
            plan = plan(stopAt = start.plusMinutes(30)),
            script = listOf(
                ScriptedStep(DutyStep.Signed("a1")),
                ScriptedStep(DutyStep.Skipped("a2", "教室未确认")),
                ScriptedStep(DutyStep.Idle()),
            ),
        )
        h.duty.closeResult = WindowDutyResult(
            signedActivityIds = listOf("a1"),
            skippedReasons = listOf("教室未确认"),
            activityDiscovered = true,
            signedSuccess = true,
        )

        val result = h.run()

        assertEquals(listOf(1, 1, 1), h.ledger.steps.map { it.signedCountInWindow })
        assertEquals(List(3) { HealthState.OK.wire }, h.ledger.steps.map { it.healthWire })
        assertTrue(h.runLog.contains("签到了：a1（本窗口第 1 次）"))
        assertTrue(h.runLog.contains("跳过 a2：教室未确认"))
        assertTrue(h.runLog.contains("第 3 轮探测（线性代数Ⅰ）：暂无待签活动 · 健康 ok"))
        assertEquals(listOf(WindowWidgetReason.SIGNED), h.widgets.requests)
        assertEquals(1, result.signedCount)
    }

    @Test
    @DisplayName("服务端已签变多时请求刷新组件")
    fun serverSignedGrewRequestsWidgetRefresh() = runBlocking {
        val h = Harness(
            plan = plan(stopAt = start.plusMinutes(30)),
            script = listOf(
                ScriptedStep(DutyStep.Idle(), serverSigned = emptySet()),
                ScriptedStep(DutyStep.Idle(), serverSigned = setOf("s1")),
            ),
        )

        h.run()

        assertEquals(listOf(WindowWidgetReason.SERVER_SIGNED_GREW), h.widgets.requests)
    }

    // ------------------------------------------------------------------ 中止

    @Test
    @DisplayName("会话失效：中止、写带原因的账本、收口摘要正确")
    fun sessionLostHaltsAndRecordsReason() = runBlocking {
        val h = Harness(
            plan = plan(stopAt = start.plusMinutes(30)),
            script = listOf(
                ScriptedStep(
                    DutyStep.SessionLost("凭据已失效", SessionLossReason.AUTO_RELOGIN_OFF),
                ),
            ),
        )
        h.duty.closeResult = WindowDutyResult(
            signedActivityIds = emptyList(),
            skippedReasons = emptyList(),
            activityDiscovered = true,
            signedSuccess = false,
        )

        val result = h.run()

        assertEquals("凭据已失效", result.haltReason)
        assertEquals(listOf(HealthState.SESSION_EXPIRED.wire), h.ledger.steps.map { it.healthWire })
        val loss = h.ledger.sessionLosses.single()
        assertEquals("凭据已失效", loss.detail)
        assertEquals("auto_relogin_off", loss.reason)
        assertEquals(DAY, loss.today)
        assertTrue(h.runLog.contains("值守中止：业务会话失效 · 凭据已失效"))
        assertEquals(listOf(Notifier.PHASE_PAUSED), h.notifier.phases)
        val fg = h.notifier.foregroundStatuses.single()
        assertEquals("线性代数Ⅰ", fg.courseName)
        assertEquals("BS-241", fg.roomName)
        assertEquals("18:00:00", fg.lastPollAt)
        assertEquals(1, h.ledger.stops.size)
        assertEquals(1, h.duty.closeCalls)
        val closing = h.notifier.closingSummaries.single()
        assertEquals(0, closing.signedCount)
        assertEquals(result.stoppedAt, closing.stoppedAt)
        assertFalse(result.missedSignShouldAlert, "中止的窗口不报漏签")
        assertEquals(0, h.notifier.missedAlertCount)
    }

    @Test
    @DisplayName("落盘失败：中止并写 API_ERROR 心跳")
    fun persistFailedHalts() = runBlocking {
        val h = Harness(
            plan = plan(stopAt = start.plusMinutes(30)),
            script = listOf(ScriptedStep(DutyStep.PersistFailed("本地写入失败"))),
        )

        val result = h.run()

        assertEquals("本地写入失败", result.haltReason)
        assertEquals(listOf(HealthState.API_ERROR.wire), h.ledger.steps.map { it.healthWire })
        assertTrue(h.runLog.contains("值守中止：已签状态写不进本地 · 本地写入失败"))
        assertTrue(h.ledger.sessionLosses.isEmpty())
        assertEquals(1, h.duty.closeCalls)
    }

    @Test
    @DisplayName("瑞数拦截：中止并写早间同步失败账本")
    fun rushiBlockedHalts() = runBlocking {
        val h = Harness(
            plan = plan(stopAt = start.plusMinutes(30)),
            script = listOf(ScriptedStep(DutyStep.RushiBlocked)),
        )

        val result = h.run()

        assertEquals("瑞数拦截未通过", result.haltReason)
        assertEquals(listOf(HealthState.RUSHI_BLOCKED.wire), h.ledger.steps.map { it.healthWire })
        assertTrue(h.runLog.contains("值守中止：瑞数拦截未通过"))
        assertEquals(DAY, h.ledger.rushiBlocks.single().today)
        assertEquals(1, h.duty.closeCalls)
    }

    // ------------------------------------------------------------------ 计时边界

    @Test
    @DisplayName("剩余不足轮询下限：不进循环、不睡过收口时刻")
    fun remainingBelowPollFloor() = runBlocking {
        val h = Harness(
            plan = plan(stopAt = start.plusNanos(500_000_000)),
            endless = DutyStep.Idle(),
        )

        h.run()

        assertEquals(0, h.duty.stepCalls)
        assertTrue(h.sleeper.sleeps.isEmpty(), "剩余不足 1 秒时不得再睡：" + h.sleeper.sleeps)
        assertEquals(1, h.duty.closeCalls)
        assertEquals(1, h.ledger.stops.size)
    }

    @Test
    @DisplayName("抖动间隔被剩余时间夹住")
    fun jitterClampedToRemaining() = runBlocking {
        val h = Harness(
            plan = plan(stopAt = start.plusNanos(5_500_000_000L)),
            endless = DutyStep.Idle(),
        )

        h.run()

        assertEquals(listOf(5_500L), h.sleeper.sleeps, "8 秒的基础间隔必须被夹到剩余 5.5 秒")
        assertEquals(1, h.duty.stepCalls)
        assertEquals(1, h.duty.closeCalls)
    }

    @Test
    @DisplayName("抖动真的取注入的随机源：0.0 → base - jitter，1.0 → base + jitter")
    fun jitterUsesInjectedRandomSource() = runBlocking {
        // 基础 8 秒、抖动 3 秒：随机 0.0 应睡 5 秒，1.0 应睡 11 秒。
        // 若 module 把 0.5 写死，这两条都会是 8 秒。
        val lowest = Harness(
            plan = plan(stopAt = start.plusMinutes(1)),
            endless = DutyStep.Idle(),
            randomUnit = RandomUnit { 0.0 },
        )
        lowest.run()
        assertEquals(5_000L, lowest.sleeper.sleeps.first())

        val highest = Harness(
            plan = plan(stopAt = start.plusMinutes(1)),
            endless = DutyStep.Idle(),
            randomUnit = RandomUnit { 1.0 },
        )
        highest.run()
        assertEquals(11_000L, highest.sleeper.sleeps.first())
    }

    @Test
    @DisplayName("短窗口只 acquire 一次唤醒锁；长窗口按剩余时间续期")
    fun wakeLockRenewal() = runBlocking {
        val short = Harness(
            plan = plan(stopAt = start.plusMinutes(5)),
            script = listOf(ScriptedStep(DutyStep.Idle())),
        )
        short.run()
        assertEquals(listOf(WindowTiming.MIN_WAKE_LOCK_MILLIS), short.wakeLock.acquires)

        val long = Harness(
            plan = plan(stopAt = start.plusMinutes(20)),
            script = listOf(ScriptedStep(DutyStep.Idle()), ScriptedStep(DutyStep.Idle())),
        )
        long.run()
        assertEquals(2, long.wakeLock.acquires.size, "长窗口应在首轮之后续期一次")
        assertEquals(21 * 60_000L, long.wakeLock.acquires[0])
        assertEquals(21 * 60_000L, long.wakeLock.acquires[1])
    }

    // ------------------------------------------------------------------ 取消

    @Test
    @DisplayName("取消：窗口停止账本与 duty.close 仍然发生，且不吞 CancellationException")
    fun cancellationStillCloses() {
        val clock = FakeClock()
        val ledger = RecordingLedger()
        val notifier = RecordingWindowNotifier()
        val duty = FakeDuty(clock, endless = DutyStep.Idle())
        val session = WindowSession(
            clock = clock,
            sleeper = Sleeper { millis ->
                clock.advanceMillis(millis)
                throw CancellationException("用户停止")
            },
            ledger = ledger,
            wakeLock = RecordingWakeLock(),
            runLog = RecordingRunLog(),
            notifier = notifier,
            widgets = RecordingWidgetRefresh(),
            warmUp = RecordingWarmUp(),
            autoDuty = FakeAutoDutyGate(true),
            randomUnit = RandomUnit { 0.5 },
        )

        val thrown = assertThrows<CancellationException> {
            runBlocking {
                session.run(
                    plan(stopAt = start.plusMinutes(30)),
                    duty,
                    config(),
                    manual = false,
                )
            }
        }

        assertEquals("用户停止", thrown.message)
        assertEquals(1, ledger.stops.size)
        assertEquals(1, duty.closeCalls)
        assertEquals(1, notifier.closingSummaries.size)
    }

    @Test
    @DisplayName("真实 Job 取消：收口仍执行，CancellationException 不被吞")
    fun realJobCancellationStillCloses() = runBlocking {
        val clock = FakeClock()
        val ledger = RecordingLedger()
        val notifier = RecordingWindowNotifier()
        val duty = FakeDuty(clock, endless = DutyStep.Idle())
        val sleeping = CompletableDeferred<Unit>()
        val session = WindowSession(
            clock = clock,
            sleeper = Sleeper { millis ->
                clock.advanceMillis(millis)
                sleeping.complete(Unit)
                // 真等到 Job 被取消，而不是假 sleeper 自己抛 CancellationException。
                awaitCancellation()
            },
            ledger = ledger,
            wakeLock = RecordingWakeLock(),
            runLog = RecordingRunLog(),
            notifier = notifier,
            widgets = RecordingWidgetRefresh(),
            warmUp = RecordingWarmUp(),
            autoDuty = FakeAutoDutyGate(true),
            randomUnit = RandomUnit { 0.5 },
        )

        var completionCause: Throwable? = null
        val job = launch {
            session.run(plan(stopAt = start.plusMinutes(30)), duty, config(), manual = false)
        }
        job.invokeOnCompletion { completionCause = it }
        sleeping.await()
        job.cancelAndJoin()

        assertTrue(job.isCancelled, "Job 必须真的被取消")
        assertTrue(
            completionCause is CancellationException,
            "取消异常必须一路传出去（被吞掉时 job 会正常结束）：" + completionCause,
        )
        assertEquals(1, ledger.stops.size)
        assertEquals(1, duty.closeCalls)
        assertEquals(1, notifier.closingSummaries.size)
    }

    // ------------------------------------------------------------------ 漏签策略

    @Test
    @DisplayName("发现活动但未签且无中止：收口告警")
    fun missedSignAlertsWhenDiscoveredButUnsigned() = runBlocking {
        val h = Harness(
            plan = plan(stopAt = start.plusMinutes(30)),
            script = listOf(ScriptedStep(DutyStep.Idle())),
        )
        h.duty.closeResult = WindowDutyResult(
            signedActivityIds = emptyList(),
            skippedReasons = emptyList(),
            activityDiscovered = true,
            signedSuccess = false,
        )

        val result = h.run()

        assertTrue(result.missedSignShouldAlert)
        assertEquals(1, h.notifier.missedAlertCount)
    }

    @Test
    @DisplayName("已签成功：不告警")
    fun noMissedSignAlertWhenSigned() = runBlocking {
        val h = Harness(
            plan = plan(stopAt = start.plusMinutes(30)),
            script = listOf(ScriptedStep(DutyStep.Idle())),
        )
        h.duty.closeResult = WindowDutyResult(
            signedActivityIds = listOf("a1"),
            skippedReasons = emptyList(),
            activityDiscovered = true,
            signedSuccess = true,
        )

        val result = h.run()

        assertFalse(result.missedSignShouldAlert)
        assertEquals(0, h.notifier.missedAlertCount)
    }

    @Test
    @DisplayName("窗口被中止：不告警")
    fun noMissedSignAlertWhenHalted() = runBlocking {
        val h = Harness(
            plan = plan(stopAt = start.plusMinutes(30)),
            script = listOf(ScriptedStep(DutyStep.SessionLost("会话没了"))),
        )
        h.duty.closeResult = WindowDutyResult(
            signedActivityIds = emptyList(),
            skippedReasons = emptyList(),
            activityDiscovered = true,
            signedSuccess = false,
        )

        val result = h.run()

        assertFalse(result.missedSignShouldAlert)
        assertEquals(0, h.notifier.missedAlertCount)
    }

    // ------------------------------------------------------------------ 计划时段标识

    @Test
    @DisplayName("plannedSpanKey 优先取 plan.spanKey")
    fun plannedSpanKeyFromPlan() = runBlocking {
        val key = "2026-11-26T18:00:00~2026-11-26T18:30:00"
        val h = Harness(
            plan = plan(stopAt = start.plusMinutes(30), spanKey = key),
            script = listOf(ScriptedStep(DutyStep.Idle())),
        )

        val result = h.run()

        assertEquals(key, h.ledger.starts.single().plannedSpanKey)
        assertEquals(key, result.plannedSpanKey)
        assertFalse(h.runLog.contains("计划起点未知"))
    }

    @Test
    @DisplayName("plannedSpanKey 缺失时由 wakeAt 反推")
    fun plannedSpanKeyFromWakeAt() = runBlocking {
        val wakeAt = start.plusMinutes(5)
        val stopAt = start.plusMinutes(30)
        val h = Harness(
            plan = plan(stopAt = stopAt, wakeAt = wakeAt),
            script = listOf(ScriptedStep(DutyStep.Idle())),
        )

        val result = h.run()

        assertEquals(WindowSpan.spanKeyOf(wakeAt, stopAt), h.ledger.starts.single().plannedSpanKey)
        assertEquals(WindowSpan.spanKeyOf(wakeAt, stopAt), result.plannedSpanKey)
    }

    @Test
    @DisplayName("计划起点未知：写现有日志并留空时段标识")
    fun plannedSpanKeyUnknown() = runBlocking {
        val h = Harness(
            plan = plan(stopAt = start.plusMinutes(30)),
            script = listOf(ScriptedStep(DutyStep.Idle())),
        )

        val result = h.run()

        assertNull(h.ledger.starts.single().plannedSpanKey)
        assertNull(result.plannedSpanKey)
        assertTrue(
            h.runLog.contains("进入值守：计划起点未知（时段标识留空），按收口 18:30 判定"),
            h.runLog.entries.toString(),
        )
    }

    @Test
    @DisplayName("开场日志与收口复位：module 只在收口复位通知上下文")
    fun openingLogAndClosingReset() = runBlocking {
        val h = Harness(
            plan = plan(week = 13, stopAt = start.plusMinutes(30)),
            script = listOf(ScriptedStep(DutyStep.Idle())),
        )

        h.run()

        assertTrue(h.runLog.contains("进入可签时段值守：第 13 周，1 节课，收口 18:30"))
        // 进窗那次复位由宿主在 beginWindow 之前完成（beginWindow 会写入本节课程/教室事实），
        // module 再复位一次会把刚写入的事实清空。module 全程只许在收口复位。
        assertEquals(1, h.notifier.resetCount, "module 只在收口复位一次通知上下文")
        assertEquals("线性代数Ⅰ", h.ledger.starts.single().courseName)
        assertEquals("BS-241", h.ledger.starts.single().roomName)
        assertEquals(start, h.ledger.starts.single().startedAt)
    }

    @Test
    @DisplayName("空闲轮降噪：30 个连续 Idle 只保留第一行，收口汇总总数（#22）")
    fun idleNoiseReductionKeepsFirstIdleAndClosingSummary() = runBlocking {
        val script = List(30) { ScriptedStep(DutyStep.Idle()) }
        val h = Harness(
            plan = plan(stopAt = start.plusMinutes(30)),
            script = script,
        )

        h.run()

        // 写路径降噪：30 个 Idle 只留第一行 + 收口汇总行。
        val idleRows = h.runLog.entries.filter { it.contains("暂无待签活动 · 健康") }
        assertEquals(1, idleRows.size, "连续 Idle 只保留第一行：" + h.runLog.entries)
        assertTrue(idleRows.single().startsWith("第 1 轮探测"), idleRows.toString())
        assertTrue(
            h.runLog.contains("本窗口值守会话共探测 30 轮，其中暂无待签活动 30 轮"),
            h.runLog.entries.toString(),
        )
        // 账本心跳不受影响：每轮都写。
        assertEquals(30, h.ledger.steps.size)
        // 进窗行仍在。
        assertTrue(h.runLog.contains("进入可签时段值守"))
    }

    @Test
    @DisplayName("空闲轮降噪：非空闲轮打断连续段后，下一个 Idle 重新保留（#22）")
    fun idleStreakResetsAfterNonIdle() = runBlocking {
        val h = Harness(
            plan = plan(stopAt = start.plusMinutes(30)),
            script = listOf(
                ScriptedStep(DutyStep.Idle()),
                ScriptedStep(DutyStep.Idle()),
                ScriptedStep(DutyStep.Signed("a1")),
                ScriptedStep(DutyStep.Idle()),
                ScriptedStep(DutyStep.Idle()),
            ),
        )
        h.duty.closeResult = WindowDutyResult(
            signedActivityIds = listOf("a1"),
            skippedReasons = emptyList(),
            activityDiscovered = true,
            signedSuccess = true,
        )

        h.run()

        val idleRows = h.runLog.entries.filter { it.contains("暂无待签活动 · 健康") }
        assertEquals(2, idleRows.size, "两段连续 Idle 各保留第一行：" + h.runLog.entries)
        assertTrue(idleRows[0].startsWith("第 1 轮探测"), idleRows.toString())
        assertTrue(idleRows[1].startsWith("第 4 轮探测"), idleRows.toString())
        // 底线行：签到行与收口汇总行都在。
        assertTrue(h.runLog.contains("签到了：a1（本窗口第 1 次）"))
        assertTrue(
            h.runLog.contains("本窗口值守会话共探测 5 轮，其中暂无待签活动 4 轮"),
            h.runLog.entries.toString(),
        )
        assertEquals(5, h.ledger.steps.size)
    }

    @Test
    @DisplayName("空闲轮降噪：健康变化打破静默（ok→异常→ok 各追加一行）")
    fun idleHealthChangeBreaksSilence() = runBlocking {
        // 注：脚本化的 Idle 自带健康线，只为检验静默规则；
        // 生产里异常健康走中止分支（本窗口直接收口），不经过这里。
        val h = Harness(
            plan = plan(stopAt = start.plusMinutes(30)),
            script = listOf(
                ScriptedStep(DutyStep.Idle(HealthState.OK)),
                ScriptedStep(DutyStep.Idle(HealthState.OK)),
                ScriptedStep(DutyStep.Idle(HealthState.SESSION_EXPIRED)),
                ScriptedStep(DutyStep.Idle(HealthState.SESSION_EXPIRED)),
                ScriptedStep(DutyStep.Idle(HealthState.OK)),
            ),
        )

        h.run()

        val idleRows = h.runLog.entries.filter { it.contains("暂无待签活动 · 健康") }
        assertEquals(3, idleRows.size, "首行 + 两次健康变化各一行：" + h.runLog.entries)
        assertTrue(idleRows[0].startsWith("第 1 轮探测"), idleRows.toString())
        assertTrue(idleRows[0].contains("健康 ok"), idleRows.toString())
        assertTrue(idleRows[1].startsWith("第 3 轮探测"), idleRows.toString())
        assertTrue(idleRows[1].contains("健康 session_expired"), idleRows.toString())
        assertTrue(idleRows[2].startsWith("第 5 轮探测"), idleRows.toString())
        assertTrue(idleRows[2].contains("健康 ok"), idleRows.toString())
        // 收口汇总仍在，账本心跳每轮都写且健康与本轮一致。
        assertTrue(
            h.runLog.contains("本窗口值守会话共探测 5 轮，其中暂无待签活动 5 轮"),
            h.runLog.entries.toString(),
        )
        assertEquals(
            listOf(
                HealthState.OK.wire,
                HealthState.OK.wire,
                HealthState.SESSION_EXPIRED.wire,
                HealthState.SESSION_EXPIRED.wire,
                HealthState.OK.wire,
            ),
            h.ledger.steps.map { it.healthWire },
        )
    }

    private companion object {
        val DAY: LocalDate = LocalDate.of(2026, 11, 26)
        val START: LocalDateTime = LocalDateTime.of(2026, 11, 26, 18, 0)

        /** 预热测试里轮询起点的 epoch（18:10:25）。 */
        val POLLING_START_EPOCH: Long =
            LocalDateTime.of(2026, 11, 26, 18, 10, 25)
                .atZone(FakeClock.CST).toInstant().toEpochMilli()
    }
}
