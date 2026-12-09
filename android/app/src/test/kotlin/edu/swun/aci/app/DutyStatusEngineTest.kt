package edu.swun.aci.app

import edu.swun.aci.app.data.AlarmSyncState
import edu.swun.aci.app.data.DutyBlockerKind
import edu.swun.aci.app.data.DutyRuntimeLedger
import edu.swun.aci.app.data.PlannedWindowRecord
import edu.swun.aci.app.data.SyncFailure
import edu.swun.aci.app.data.SyncState
import edu.swun.aci.app.data.WindowRuntimeState
import edu.swun.aci.app.data.dutyBlocker
import edu.swun.aci.app.probe.DutyInput
import edu.swun.aci.app.probe.DutyRemediationAction
import edu.swun.aci.app.probe.DutyStatus
import edu.swun.aci.app.probe.DutyStatusEngine
import edu.swun.aci.app.probe.DutyWarningKind
import edu.swun.aci.app.probe.ForegroundEntryAction
import edu.swun.aci.app.probe.ScheduleReconciler
import edu.swun.aci.app.probe.SemesterCacheExpiryNotice
import edu.swun.aci.app.probe.ServiceRuntimeLogic
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.DailyScheduleSnapshot
import edu.swun.aci.signer.FallbackRule
import edu.swun.aci.signer.RoomRule
import edu.swun.aci.signer.ServerSignStatus
import edu.swun.aci.signer.SignerConfig
import edu.swun.aci.signer.SpanCourse
import edu.swun.aci.signer.WindowSpan
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 值守状态判定与「回到前台该做什么」的 JVM 契约。
 *
 * 这里钉的全是**边界**：心跳差 1 毫秒、补同步冷却 30 秒的两侧、07:30 之后、
 * 同一时刻既有瑞数拦截又有会话失效时的优先级。这些边界在真机上几乎撞不到，
 * 而它们的错误形态都很贵 —— 界面显示「一切正常」或「永远在轮询中」。
 *
 * 名字里带的反例（「红证明」）是刻意的：每条正向断言都要能证明自己不是恒真。
 */
class DutyStatusEngineTest {

    private val cst: ZoneId = ZoneId.of("Asia/Shanghai")

    private val day: LocalDate = LocalDate.of(2026, 11, 26)

    private fun at(hour: Int, minute: Int, second: Int = 0): LocalDateTime =
        LocalDateTime.of(day, LocalTime.of(hour, minute, second))

    private fun millis(moment: LocalDateTime): Long = moment.atZone(cst).toInstant().toEpochMilli()

    private fun config(dutyEnabled: Boolean = true): SignerConfig = SignerConfig(
        dutyEnabled = dutyEnabled,
        pollIntervalMillis = 8_000L,
        pollJitterMillis = 3_000L,
        morningSyncLocalTime = "07:30",
        allowFallback = false,
        fallback = FallbackRule(enabled = false),
    )

    private fun course(
        name: String = "线性代数Ⅰ",
        room: String = "BS-241",
        jxbid: String = "JX1",
        kssj: String = "08:00",
        jssj: String = "09:35",
    ): CourseScheduleItem = CourseScheduleItem(
        kcm = name, kbid = "KB1", jxbid = jxbid, kssj = kssj, jssj = jssj,
        jasmc = room, skxq = 4, ksjc = "0102", jsjc = "0304", kch = "MATH1", kxh = "01",
    )

    private fun snapshot(
        courses: List<CourseScheduleItem> = listOf(course()),
        spans: List<WindowSpan> = listOf(
            WindowSpan(
                wakeAt = at(7, 45),
                stopAt = at(9, 45),
                courses = listOf(
                    SpanCourse(
                        kcm = "线性代数Ⅰ", kbid = "KB1", jxbid = "JX1",
                        kssj = "08:00", jssj = "09:35", jasmc = "BS-241", room = "BS",
                    ),
                ),
            ),
        ),
    ): DailyScheduleSnapshot = DailyScheduleSnapshot(
        date = day,
        term = "2026-2027-1",
        week = 13,
        todayCourses = courses,
        spans = spans,
    )

    private fun input(
        cfg: SignerConfig = config(),
        snap: DailyScheduleSnapshot? = snapshot(),
        runtime: DutyRuntimeLedger = DutyRuntimeLedger.coldStart(),
        exactAlarmGranted: Boolean = true,
        notifications: Boolean = true,
        batteryIgnored: Boolean = true,
        serviceLive: Boolean = false,
        now: LocalDateTime = at(8, 0),
        cacheExpiry: SemesterCacheExpiryNotice? = null,
    ): DutyInput = DutyInput(
        config = cfg,
        snapshot = snap,
        runtime = runtime,
        exactAlarmGranted = exactAlarmGranted,
        notificationPermissionGranted = notifications,
        batteryOptimizationIgnored = batteryIgnored,
        isServiceLiveInProcess = serviceLive,
        now = now,
        nowEpochMillis = millis(now),
        semesterCacheExpiry = cacheExpiry,
    )

    private fun blocker(
        kind: DutyBlockerKind,
        reason: String? = null,
        at: LocalDateTime = at(7, 0),
    ) = dutyBlocker(
        kind = kind,
        detail = "测试用详情",
        atEpochMillis = millis(at),
        snapshotDate = day.toString(),
        sessionLossReason = reason,
    )

    /** 已经「排好且受理」的账本：等待窗口需要它才成立。 */
    private fun scheduledLedger(
        plannedWindows: List<PlannedWindowRecord> = listOf(
            PlannedWindowRecord(
                wakeAtIso = at(7, 45).toString(),
                stopAtIso = at(9, 45).toString(),
                triggerAtMillis = millis(at(7, 45)),
                courseNames = listOf("线性代数Ⅰ"),
            ),
        ),
    ) = DutyRuntimeLedger(
        alarmSync = AlarmSyncState(
            scheduledDate = day.toString(),
            scheduledAtEpochMillis = millis(at(6, 0)),
            morningSyncAtMillis = millis(at(7, 30)),
            morningSyncScheduled = true,
            exactAlarmGranted = true,
            failedWindowAlarms = 0,
            plannedWindows = plannedWindows,
        ),
    )

    // ------------------------------------------------------------------
    // 五种状态
    // ------------------------------------------------------------------

    @Test
    fun 总开关关闭时是Disabled_哪怕有阻塞项() {
        val runtime = DutyRuntimeLedger.coldStart().withBlocker(blocker(DutyBlockerKind.SYNC_FAILED))
        assertEquals(
            DutyStatus.Disabled,
            DutyStatusEngine.evaluate(input(cfg = config(dutyEnabled = false), runtime = runtime)),
        )
        // 红证明：把开关打开，同一个账本必须变成 Blocked（说明不是恒返回 Disabled）。
        assertTrue(DutyStatusEngine.evaluate(input(runtime = runtime)) is DutyStatus.Blocked)
    }

    @Test
    fun 同步中优先于等待窗口与轮询中() {
        val runtime = scheduledLedger().copy(sync = SyncState(syncInProgress = true))
        assertEquals(
            DutyStatus.Syncing,
            DutyStatusEngine.evaluate(input(runtime = runtime, serviceLive = true)),
        )
    }

    @Test
    fun 同步中不掩盖状态损坏_损坏优先级最高() {
        val runtime = DutyRuntimeLedger(sync = SyncState(syncInProgress = true))
            .withBlocker(blocker(DutyBlockerKind.CORRUPT_STATE))
        val status = DutyStatusEngine.evaluate(input(runtime = runtime))
        assertTrue(status is DutyStatus.Blocked)
        assertEquals(
            DutyBlockerKind.CORRUPT_STATE,
            (status as DutyStatus.Blocked).primary.blocker.kind,
        )
    }

    @Test
    fun 窗口内且进程内有服务时是轮询中并带上课程与教室() {
        val runtime = scheduledLedger().copy(
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                windowStartedAtIso = at(7, 45).toString(),
                windowStopAtIso = at(9, 45).toString(),
                currentCourseName = "线性代数Ⅰ",
                currentRoomName = "BS",
                lastPollAtText = "08:00:05",
                lastHealthWire = "ok",
                signedCountInWindow = 0,
                lastHeartbeatEpochMillis = millis(at(8, 0)),
            ),
        )
        val status = DutyStatusEngine.evaluate(input(runtime = runtime, serviceLive = true))
        assertTrue(status is DutyStatus.Polling)
        val polling = status as DutyStatus.Polling
        assertEquals("线性代数Ⅰ", polling.courseName)
        assertEquals("BS", polling.roomName)
        assertEquals("08:00:05", polling.lastPollAtText)
        assertEquals("ok", polling.lastHealthWire)
        assertEquals(0, polling.signedCountInWindow)
        assertNull("没签过时不许说「已签 N 次」", DutyStatusEngine.signedCountLabel(0))
    }

    @Test
    fun 签过一次后轮询中带出防二次点名的提示() {
        val runtime = scheduledLedger().copy(
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                windowStartedAtIso = at(7, 45).toString(),
                windowStopAtIso = at(9, 45).toString(),
                signedCountInWindow = 2,
                lastHeartbeatEpochMillis = millis(at(8, 0)),
            ),
        )
        val polling = DutyStatusEngine.evaluate(
            input(runtime = runtime, serviceLive = true),
        ) as DutyStatus.Polling
        assertEquals("本节已签 2 次，继续防二次点名", DutyStatusEngine.signedCountLabel(polling.signedCountInWindow))
        // 红证明：0 次时不能出现这句话（否则用户以为已经签完了）。
        assertNull(DutyStatusEngine.signedCountLabel(0))
        assertNotNull(DutyStatusEngine.signedCountLabel(1))
    }

    @Test
    fun 只靠新鲜心跳也算轮询中_心跳过期即判为服务中断() {
        val fresh = scheduledLedger().copy(
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                windowStartedAtIso = at(7, 45).toString(),
                windowStopAtIso = at(9, 45).toString(),
                lastHeartbeatEpochMillis = millis(at(8, 0)) - 30_000L,
            ),
        )
        assertTrue(DutyStatusEngine.evaluate(input(runtime = fresh)) is DutyStatus.Polling)
        val stale = fresh.copy(
            windowRuntime = fresh.windowRuntime.copy(
                lastHeartbeatEpochMillis = millis(at(8, 0)) - 10 * 60_000L,
            ),
        )
        val status = DutyStatusEngine.evaluate(input(runtime = stale))
        assertTrue(status is DutyStatus.Blocked)
        assertEquals(
            DutyBlockerKind.SERVICE_INTERRUPTED,
            (status as DutyStatus.Blocked).primary.blocker.kind,
        )
    }

    // ------------------------------------------------------------------
    // #153：预热就绪 ≠ 轮询中
    // ------------------------------------------------------------------

    /** 08:00 上课的课：预热 07:45（wakeAt）/ 轮询 07:50（= wakeAt + 5 分钟）。 */
    private fun warmUpSnapshot(): DailyScheduleSnapshot = snapshot(
        spans = listOf(
            WindowSpan(
                wakeAt = at(7, 45),
                stopAt = at(9, 45),
                courses = listOf(
                    SpanCourse(
                        kcm = "线性代数Ⅰ", kbid = "KB1", jxbid = "JX1",
                        kssj = "08:00", jssj = "09:35", jasmc = "BS-241", room = "BS",
                    ),
                ),
            ),
        ),
    )

    private fun warmUpLedger(heartbeatAt: LocalDateTime = at(7, 47)): DutyRuntimeLedger =
        scheduledLedger().copy(
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                windowStartedAtIso = at(7, 45).toString(),
                windowStopAtIso = at(9, 45).toString(),
                plannedSpanKey = warmUpSnapshot().spans.single().spanKey,
                currentCourseName = "线性代数Ⅰ",
                lastPollAtText = "07:45:30",
                signedCountInWindow = 0,
                lastHeartbeatEpochMillis = millis(heartbeatAt),
            ),
        )

    @Test
    fun 预热期服务活着且心跳新鲜时是窗口预热就绪而不是轮询中() {
        val status = DutyStatusEngine.evaluate(
            input(runtime = warmUpLedger(), snap = warmUpSnapshot(), now = at(7, 47)),
        )
        assertTrue("预热期不能被说成轮询中：$status", status is DutyStatus.WarmingUp)
        val detail = (status as DutyStatus.WarmingUp).detail
        assertTrue(detail, detail.contains("07:50"))
        assertTrue(detail, detail.contains("预热"))
    }

    @Test
    fun 到了轮询起点就转为轮询中() {
        // 红证明的另一半：同一份账本，把时刻推到 07:50（轮询起点）必须变成 Polling。
        val status = DutyStatusEngine.evaluate(
            input(runtime = warmUpLedger(at(7, 50)), snap = warmUpSnapshot(), now = at(7, 50)),
        )
        assertTrue("到了轮询起点还报预热：$status", status is DutyStatus.Polling)
    }

    @Test
    fun 预热期心跳停掉仍要判成窗内失守() {
        // 预热期唯一的心跳来源是保活节拍；它停了，就必须报异常（首页据此给一键补救）。
        val stale = warmUpLedger(at(7, 40))
        val status = DutyStatusEngine.evaluate(
            input(runtime = stale, snap = warmUpSnapshot(), now = at(7, 47)),
        )
        assertTrue("预热期心跳停了还报正常：$status", status is DutyStatus.Blocked)
        assertEquals(
            DutyBlockerKind.SERVICE_INTERRUPTED,
            (status as DutyStatus.Blocked).primary.blocker.kind,
        )
    }

    @Test
    fun 等待窗口_有下一个时段时说出开始时刻() {
        val status = DutyStatusEngine.evaluate(input(runtime = scheduledLedger(), now = at(6, 30)))
        val detail = (status as DutyStatus.WaitingWindow).detail
        assertTrue(detail, detail.contains("07:45"))
        assertTrue(detail, detail.contains("等待可签时段"))
    }

    @Test
    fun 等待窗口_今日无课与全部结束的文案不同() {
        val noClass = snapshot(courses = emptyList(), spans = emptyList())
        val empty = DutyStatusEngine.evaluate(
            input(
                runtime = scheduledLedger(plannedWindows = emptyList()),
                snap = noClass,
                now = at(6, 30),
            ),
        )
        assertEquals("今日无课 · 等待下次 07:30 自动同步", (empty as DutyStatus.WaitingWindow).detail)

        val ended = DutyStatusEngine.evaluate(input(runtime = scheduledLedger(), now = at(10, 0)))
        val endedDetail = (ended as DutyStatus.WaitingWindow).detail
        assertTrue(endedDetail, endedDetail.contains("今日可签时段已结束"))
        assertTrue(endedDetail, endedDetail.contains("07:30"))
    }

    // ------------------------------------------------------------------
    // #91 / H1：没有「账本正在轮询 + 窗口区间对齐」的证据，不许自称轮询中
    // ------------------------------------------------------------------

    @Test
    fun 进程里有服务但账本没在轮询时不许报轮询中() {
        // 红证明：pollingActive = false，其余证据（进程内实例、新鲜心跳、课程名残留）都在。
        // 旧实现只判 active != null && pollingIsLive(...)，这条会红成 Polling。
        val runtime = scheduledLedger().copy(
            windowRuntime = WindowRuntimeState(
                pollingActive = false,
                windowStartedAtIso = at(7, 45).toString(),
                windowStopAtIso = at(9, 45).toString(),
                currentCourseName = "上一窗口的残留课程",
                signedCountInWindow = 3,
                lastHeartbeatEpochMillis = millis(at(8, 0)),
            ),
        )
        val status = DutyStatusEngine.evaluate(
            input(runtime = runtime, serviceLive = true, now = at(8, 0)),
        )
        assertFalse("账本说没在轮询，绝不能报轮询中：$status", status is DutyStatus.Polling)
        // 红证明的另一半：把同一份账本的 pollingActive 翻成 true，必须真的变成轮询中，
        // 否则上面那条只是「恒不返回 Polling」的假断言。
        val polling = DutyStatusEngine.evaluate(
            input(
                runtime = runtime.copy(
                    windowRuntime = runtime.windowRuntime.copy(pollingActive = true),
                ),
                serviceLive = true,
                now = at(8, 0),
            ),
        )
        assertTrue(polling is DutyStatus.Polling)
    }

    @Test
    fun 账本窗口区间与当前时段不一致时不许报轮询中() {
        // 账本记着的是上一段的起止：墙上时间落在本段内，但服务根本不属于这一段。
        val staleWindow = scheduledLedger().copy(
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                windowStartedAtIso = at(6, 0).toString(),
                windowStopAtIso = at(7, 30).toString(),
                currentCourseName = "上一窗口的残留课程",
                lastHeartbeatEpochMillis = millis(at(8, 0)),
            ),
        )
        val status = DutyStatusEngine.evaluate(input(runtime = staleWindow, serviceLive = true))
        assertFalse("起止时刻对不上就不是这一段的轮询：$status", status is DutyStatus.Polling)
        // 红证明的另一半：把起止改成与当前时段一致，必须真的变成轮询中。
        val matched = staleWindow.copy(
            windowRuntime = staleWindow.windowRuntime.copy(
                windowStartedAtIso = at(7, 45).toString(),
                windowStopAtIso = at(9, 45).toString(),
            ),
        )
        assertTrue(DutyStatusEngine.evaluate(input(runtime = matched, serviceLive = true)) is DutyStatus.Polling)
    }

    // ------------------------------------------------------------------
    // #91 / H2：没有「今天真的受理过闹钟」的证据，不许自称等待窗口中
    // ------------------------------------------------------------------

    @Test
    fun 今天没排上任何闹钟时不许报等待窗口中() {
        // 红证明：开机后 / 07:30 前 / 同步还没跑过的第一帧 —— 账本里一条被受理的排程都没有。
        val noSchedule = DutyStatusEngine.evaluate(
            input(runtime = DutyRuntimeLedger.coldStart(), now = at(6, 30)),
        )
        assertFalse("今天一条闹钟都没被受理，不许说「等待窗口中」：$noSchedule",
            noSchedule is DutyStatus.WaitingWindow)
        val blocked = noSchedule as DutyStatus.Blocked
        assertEquals(DutyBlockerKind.EXACT_ALARM_DENIED, blocked.primary.blocker.kind)

        // 红证明的另一半：同一时刻、同一份快照，只把「今天已受理」的证据补上，
        // 必须真的变成等待窗口中 —— 否则上面那条可能只是恒返回 Blocked。
        val accepted = DutyStatusEngine.evaluate(
            input(runtime = scheduledLedger(), now = at(6, 30)),
        )
        assertTrue(accepted is DutyStatus.WaitingWindow)
    }

    @Test
    fun 账本说排了但系统没给精确闹钟时不许报等待窗口中() {
        // 计划写进账本 ≠ 系统收下了：排程那一刻系统的回复才是证据。
        val ledger = scheduledLedger().copy(
            alarmSync = scheduledLedger().alarmSync.copy(exactAlarmGranted = false),
        )
        val status = DutyStatusEngine.evaluate(input(runtime = ledger, now = at(6, 30)))
        assertFalse(status is DutyStatus.WaitingWindow)
        assertEquals(
            DutyBlockerKind.EXACT_ALARM_DENIED,
            (status as DutyStatus.Blocked).primary.blocker.kind,
        )
    }

    @Test
    fun 排程日期不是今天时不许报等待窗口中() {
        val ledger = scheduledLedger().copy(
            alarmSync = scheduledLedger().alarmSync.copy(
                scheduledDate = day.minusDays(1).toString(),
            ),
        )
        val status = DutyStatusEngine.evaluate(input(runtime = ledger, now = at(6, 30)))
        assertFalse(status is DutyStatus.WaitingWindow)
        assertEquals(
            DutyBlockerKind.SYNC_FAILED,
            (status as DutyStatus.Blocked).primary.blocker.kind,
        )
    }

    @Test
    fun 早间同步没排上时不许报等待窗口中() {
        val ledger = scheduledLedger().copy(
            alarmSync = scheduledLedger().alarmSync.copy(morningSyncScheduled = false),
        )
        val status = DutyStatusEngine.evaluate(input(runtime = ledger, now = at(6, 30)))
        assertFalse(status is DutyStatus.WaitingWindow)
    }

    // ------------------------------------------------------------------
    // 阻塞项与引导
    // ------------------------------------------------------------------

    @Test
    fun 每一种阻塞项都给出非空原因与步骤() {
        for (kind in DutyBlockerKind.entries) {
            val status = DutyStatusEngine.evaluate(
                input(runtime = DutyRuntimeLedger.coldStart().withBlocker(blocker(kind))),
            )
            assertTrue(kind.toString(), status is DutyStatus.Blocked)
            val view = (status as DutyStatus.Blocked).primary
            assertTrue("$kind 的原因为空", view.guidance.cause.isNotBlank())
            assertTrue("$kind 没有补救步骤", view.guidance.steps.isNotEmpty())
            assertTrue("$kind 的步骤里有空行", view.guidance.steps.none { it.isBlank() })
        }
    }

    @Test
    fun RETRY_SYNC_NOW只挂在同步失败的阻塞项上() {
        val withRetry = ArrayList<DutyBlockerKind>()
        for (kind in DutyBlockerKind.entries) {
            // 窗外时刻：否则窗内失守会再补一条 SERVICE_INTERRUPTED 并抢走主位。
            val status = DutyStatusEngine.evaluate(
                input(runtime = DutyRuntimeLedger.coldStart().withBlocker(blocker(kind)), now = at(6, 30)),
            )
            val action = (status as DutyStatus.Blocked).primary.guidance.action
            if (action == DutyRemediationAction.RETRY_SYNC_NOW) withRetry += kind
        }
        assertEquals(listOf(DutyBlockerKind.SYNC_FAILED), withRetry)
    }

    @Test
    fun 会话类阻塞按原因给不同动作() {
        fun actionFor(reason: String?) = DutyStatusEngine.evaluate(
            input(
                runtime = DutyRuntimeLedger.coldStart()
                    .withBlocker(blocker(DutyBlockerKind.SESSION_EXPIRED, reason)),
            ),
        ).let { (it as DutyStatus.Blocked).primary.guidance.action }

        assertEquals(DutyRemediationAction.OPEN_CREDENTIAL_SETTINGS, actionFor("no_credential"))
        assertEquals(DutyRemediationAction.OPEN_CREDENTIAL_SETTINGS, actionFor("auto_relogin_off"))
        assertEquals(DutyRemediationAction.OPEN_CREDENTIAL_SETTINGS, actionFor("credential_corrupt"))
        assertEquals(DutyRemediationAction.OPEN_LOGIN_WEBVIEW, actionFor("cred_rejected"))
        assertEquals(DutyRemediationAction.OPEN_LOGIN_WEBVIEW, actionFor("cookie_residual"))
        // 红证明：不同原因的处置确实不同，不是恒返回同一个动作。
        assertTrue(actionFor("no_credential") != actionFor("cred_rejected"))
        // 瞬时原因没有设置页可去：它只需要等下一轮。
        assertNull(actionFor("transient"))
    }

    @Test
    fun 旧账本没有记录原因时按必须人工处置_与回到前台的结论一致() {
        // #91 / S6：同一个 null 不能一边判「等下一轮」一边判「必须人来处理」。
        val withNullReason = DutyRuntimeLedger.coldStart()
            .withBlocker(blocker(DutyBlockerKind.SESSION_EXPIRED, null))
        val status = DutyStatusEngine.evaluate(input(runtime = withNullReason)) as DutyStatus.Blocked
        assertEquals(
            "旧账本的 null 原因必须给一个可执行的处置（不是等下一轮）",
            DutyRemediationAction.OPEN_LOGIN_WEBVIEW,
            status.primary.guidance.action,
        )
        // 红证明：回到前台的判定对同一个 null 给出同一个结论（停在阻塞项）。
        assertEquals(
            ForegroundEntryAction.StayOnBlocker(DutyBlockerKind.SESSION_EXPIRED),
            DutyStatusEngine.decideForegroundEntryAction(
                input(snap = null, runtime = withNullReason, now = at(9, 30)),
            ),
        )
        // 红证明的另一半：瞬时原因是「等下一轮」，两边不能混为一谈。
        assertNull(
            (DutyStatusEngine.evaluate(
                input(
                    runtime = DutyRuntimeLedger.coldStart()
                        .withBlocker(blocker(DutyBlockerKind.SESSION_EXPIRED, "transient")),
                ),
            ) as DutyStatus.Blocked).primary.guidance.action,
        )
        assertFalse(
            DutyStatusEngine.decideForegroundEntryAction(
                input(
                    snap = null,
                    runtime = DutyRuntimeLedger.coldStart()
                        .withBlocker(blocker(DutyBlockerKind.SESSION_EXPIRED, "transient")),
                    now = at(9, 30),
                ),
            ) is ForegroundEntryAction.StayOnBlocker,
        )
    }

    @Test
    fun 多个阻塞项时按优先级排序_次要项一个都不丢() {
        val runtime = DutyRuntimeLedger.coldStart()
            .withBlocker(blocker(DutyBlockerKind.SYNC_FAILED, at = at(7, 1)))
            .withBlocker(blocker(DutyBlockerKind.EXACT_ALARM_DENIED, at = at(7, 2)))
            .withBlocker(blocker(DutyBlockerKind.SESSION_EXPIRED, "cred_rejected", at = at(7, 3)))
        // now 取 06:30（窗外）：这条只钉「按优先级排序、次要项一个都不丢」，
        // 窗内失守补 SERVICE_INTERRUPTED 是另一条用例（#150 Spec C2）的事。
        val status = DutyStatusEngine.evaluate(input(runtime = runtime, now = at(6, 30))) as DutyStatus.Blocked
        assertEquals(DutyBlockerKind.SESSION_EXPIRED, status.primary.blocker.kind)
        assertEquals(
            listOf(DutyBlockerKind.EXACT_ALARM_DENIED, DutyBlockerKind.SYNC_FAILED),
            status.secondary.map { it.blocker.kind },
        )
    }

    @Test
    fun 同种阻塞项只保留最新一条() {
        val ledger = DutyRuntimeLedger.coldStart()
            .withBlocker(blocker(DutyBlockerKind.SYNC_FAILED, at = at(6, 0)))
            .withBlocker(blocker(DutyBlockerKind.SYNC_FAILED, at = at(7, 0)))
        assertEquals(1, ledger.blockers.size)
        assertEquals(millis(at(7, 0)), ledger.blockers.single().occurredAtEpochMillis)
    }

    // ------------------------------------------------------------------
    // 心跳超时（Q9）
    // ------------------------------------------------------------------

    @Test
    fun 心跳阈值是下限60秒与两个轮询周期加30秒的较大者() {
        assertEquals(60_000L, DutyStatusEngine.heartbeatTimeoutMillis(8_000L))
        assertEquals(60_000L, DutyStatusEngine.heartbeatTimeoutMillis(10_000L))
        assertEquals(150_000L, DutyStatusEngine.heartbeatTimeoutMillis(60_000L))
        // 阈值随配置变大：轮询越慢，允许的心跳间隔越长（否则正常慢轮询会被判死）。
        assertTrue(
            DutyStatusEngine.heartbeatTimeoutMillis(60_000L) >
                DutyStatusEngine.heartbeatTimeoutMillis(8_000L),
        )
    }

    @Test
    fun 心跳刚好等于阈值仍算新鲜_差一毫秒才算中断() {
        val poll = 8_000L
        val timeout = DutyStatusEngine.heartbeatTimeoutMillis(poll)
        val now = millis(at(8, 0))
        val boundary = WindowRuntimeState(
            pollingActive = true,
            windowStopAtIso = at(9, 45).toString(),
            lastHeartbeatEpochMillis = now - timeout,
        )
        assertTrue("刚好到阈值仍应算新鲜", DutyStatusEngine.isHeartbeatFresh(boundary, poll, now))
        assertFalse(
            "超过阈值一毫秒必须判为不新鲜",
            DutyStatusEngine.isHeartbeatFresh(
                boundary.copy(lastHeartbeatEpochMillis = now - timeout - 1), poll, now,
            ),
        )
    }

    @Test
    fun 窗口已收口后不再报心跳中断() {
        // 窗口结束后 pollingActive 还停在 true（异常路径）不该被当成「服务被杀了」：
        // 那时候本来就该停了，再报一条阻塞项只会制造假告警。
        val runtime = DutyRuntimeLedger.coldStart().copy(
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                windowStopAtIso = at(9, 45).toString(),
                lastHeartbeatEpochMillis = millis(at(8, 0)) - 10 * 60_000L,
            ),
        )
        assertFalse(
            "窗口已过，不该再报中断",
            DutyStatusEngine.heartbeatStalled(input(runtime = runtime, now = at(10, 0))),
        )
        // 红证明：同一个账本在窗口内就必须报。
        assertTrue(DutyStatusEngine.heartbeatStalled(input(runtime = runtime, now = at(8, 0))))
    }

    @Test
    fun 心跳中断的引导指向自启动与电池优化() {
        val runtime = DutyRuntimeLedger.coldStart().copy(
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                windowStopAtIso = at(9, 45).toString(),
                lastHeartbeatEpochMillis = millis(at(8, 0)) - 10 * 60_000L,
            ),
        )
        val status = DutyStatusEngine.evaluate(input(runtime = runtime)) as DutyStatus.Blocked
        assertEquals(DutyBlockerKind.SERVICE_INTERRUPTED, status.primary.blocker.kind)
        val text = status.primary.guidance.steps.joinToString(" ")
        assertTrue(text, text.contains("自启动"))
        assertTrue(text, text.contains("电池"))
        // #151：窗内失守的第一颗按钮是「立刻拉起」，不再只把人送去改系统设置 ——
        // 改完权限这一节也上完了；电池优化的说明仍在步骤里。
        assertEquals(
            DutyRemediationAction.START_WINDOW_DUTY_NOW,
            status.primary.guidance.action,
        )
    }

    @Test
    fun 进程还在但心跳停了_报探测卡住而不是健康的轮询中() {
        // 2026-12-01 现场：服务对象活着，协程从 08:40 起不再写心跳，11 点仍写
        // 「轮询中 · 健康 ok」。进程在不能当成心跳新鲜的证据。
        val runtime = DutyRuntimeLedger.coldStart().copy(
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                windowStartedAtIso = at(7, 45).toString(),
                windowStopAtIso = at(9, 45).toString(),
                lastHeartbeatEpochMillis = millis(at(8, 0)) - 10 * 60_000L,
            ),
        )
        val status = DutyStatusEngine.evaluate(input(runtime = runtime, serviceLive = true))
        assertTrue("进程还在但心跳停了，不能继续报 $status", status is DutyStatus.Blocked)
        val blocked = status as DutyStatus.Blocked
        assertEquals("probe_stalled", blocked.primary.blocker.kind.wire)
        val text = blocked.primary.guidance.steps.joinToString(" ")
        assertTrue(text, text.contains("关掉"))
        assertNull("探测卡住没有一键按钮，必须先关掉再打开", blocked.primary.guidance.action)

        // 对照：同一账本进程不在时，仍是原来的「服务中断」。
        val dead = DutyStatusEngine.evaluate(input(runtime = runtime, serviceLive = false))
        assertTrue("进程不在时必须是阻塞", dead is DutyStatus.Blocked)
        assertEquals(
            DutyBlockerKind.SERVICE_INTERRUPTED,
            (dead as DutyStatus.Blocked).primary.blocker.kind,
        )
    }

    @Test
    fun 进程还在且心跳新鲜时仍是轮询中() {
        // 新增「心跳停了」不能把正常慢轮询误判成卡住：心跳新鲜时进程在仍是轮询中。
        val now = at(8, 0)
        val runtime = DutyRuntimeLedger.coldStart().copy(
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                windowStartedAtIso = at(7, 45).toString(),
                windowStopAtIso = at(9, 45).toString(),
                lastHeartbeatEpochMillis = millis(now),
            ),
        )
        val status = DutyStatusEngine.evaluate(
            input(runtime = runtime, serviceLive = true, now = now),
        )
        assertTrue("心跳新鲜时应是轮询中，实际 $status", status is DutyStatus.Polling)
    }

    // ------------------------------------------------------------------
    // 回到前台的决策
    // ------------------------------------------------------------------

    @Test
    fun 有快照且闹钟都在时绝不触发网络同步() {
        // 注意：取 06:30（还没到 07:45 的唤醒时刻）才是「闹钟都在且不在窗内」。
        // 窗内那一支现在由 StartActiveWindowNow 负责（#151），见下面
        // 「窗内未轮询时回到前台必须立即拉起窗口」。
        val action = DutyStatusEngine.decideForegroundEntryAction(
            input(runtime = scheduledLedger(), now = at(6, 30)),
        )
        assertFalse(
            "有今日快照又排好闹钟时绝不触发网络同步",
            action is ForegroundEntryAction.TriggerAutoMorningSync,
        )
        assertEquals(ForegroundEntryAction.WaitExistingSync, action)
    }

    @Test
    fun 有快照但闹钟缺失只重排本地闹钟() {
        // 选 10:00（今日时段已收口）：不在窗内时才轮到「只重排本地闹钟」；
        // 窗内的正确动作是立刻拉起，见 #151 的用例。
        assertEquals(
            ForegroundEntryAction.RescheduleLocalAlarmsOnly,
            DutyStatusEngine.decideForegroundEntryAction(
                input(runtime = DutyRuntimeLedger.coldStart(), now = at(10, 0)),
            ),
        )
    }

    @Test
    fun 没有快照时07_30之后也照样触发补同步() {
        // 这是旧实现最典型的静默失败：过了早间同步时刻就什么都不做，
        // 于是 09:30 打开应用，今天一整天都没有课表、没有闹钟。
        assertEquals(
            ForegroundEntryAction.TriggerAutoMorningSync,
            DutyStatusEngine.decideForegroundEntryAction(
                input(snap = null, runtime = DutyRuntimeLedger.coldStart(), now = at(9, 30)),
            ),
        )
    }

    @Test
    fun 没有快照时距上次尝试不足30秒不重复打接口() {
        val now = at(9, 30)
        fun ledgerAfter(millisAgo: Long) = DutyRuntimeLedger(
            sync = SyncState(lastAutoSyncAttemptEpochMillis = millis(now) - millisAgo),
        )
        assertEquals(
            ForegroundEntryAction.WaitExistingSync,
            DutyStatusEngine.decideForegroundEntryAction(
                input(snap = null, runtime = ledgerAfter(10_000L), now = now),
            ),
        )
        assertEquals(
            ForegroundEntryAction.WaitExistingSync,
            DutyStatusEngine.decideForegroundEntryAction(
                input(snap = null, runtime = ledgerAfter(29_999L), now = now),
            ),
        )
        // 红证明：刚好 30 秒就必须重新尝试（不是恒不触发）。
        assertEquals(
            ForegroundEntryAction.TriggerAutoMorningSync,
            DutyStatusEngine.decideForegroundEntryAction(
                input(snap = null, runtime = ledgerAfter(30_000L), now = now),
            ),
        )
    }

    @Test
    fun 凭据被拒时停在阻塞项_不在回到前台时反复撞CAS() {
        // CAS 拒绝落成 SESSION_EXPIRED + cred_rejected（CRED_REJECTED 枚举已删除，见 D4）。
        val runtime = DutyRuntimeLedger(
            sync = SyncState(lastAutoSyncAttemptEpochMillis = millis(at(9, 0))),
        ).withBlocker(blocker(DutyBlockerKind.SESSION_EXPIRED, "cred_rejected", at = at(9, 0)))
        assertEquals(
            ForegroundEntryAction.StayOnBlocker(DutyBlockerKind.SESSION_EXPIRED),
            DutyStatusEngine.decideForegroundEntryAction(
                input(snap = null, runtime = runtime, now = at(9, 30)),
            ),
        )
    }

    @Test
    fun 没有凭据或凭据损坏时同样停在阻塞项() {
        for (reason in listOf("no_credential", "auto_relogin_off", "credential_corrupt")) {
            val runtime = DutyRuntimeLedger.coldStart()
                .withBlocker(blocker(DutyBlockerKind.SESSION_EXPIRED, reason))
            assertEquals(
                reason,
                ForegroundEntryAction.StayOnBlocker(DutyBlockerKind.SESSION_EXPIRED),
                DutyStatusEngine.decideForegroundEntryAction(
                    input(snap = null, runtime = runtime, now = at(9, 30)),
                ),
            )
        }
    }

    @Test
    fun 瑞数拦截与同步失败仍可补同步() {
        for (kind in listOf(DutyBlockerKind.RUSHI_BLOCKED, DutyBlockerKind.SYNC_FAILED)) {
            val runtime = DutyRuntimeLedger.coldStart().withBlocker(blocker(kind))
            assertEquals(
                kind.toString(),
                ForegroundEntryAction.TriggerAutoMorningSync,
                DutyStatusEngine.decideForegroundEntryAction(
                    input(snap = null, runtime = runtime, now = at(9, 30)),
                ),
            )
        }
    }

    @Test
    fun 同步进行中时等待_不发起第二次() {
        val runtime = DutyRuntimeLedger(sync = SyncState(syncInProgress = true))
        assertEquals(
            ForegroundEntryAction.WaitExistingSync,
            DutyStatusEngine.decideForegroundEntryAction(
                input(snap = null, runtime = runtime, now = at(9, 30)),
            ),
        )
    }

    @Test
    fun 总开关关闭时取消全部排程() {
        assertEquals(
            ForegroundEntryAction.EnsureSchedulesCancelled,
            DutyStatusEngine.decideForegroundEntryAction(
                input(
                    cfg = config(dutyEnabled = false),
                    runtime = scheduledLedger(),
                    now = at(9, 30),
                ),
            ),
        )
    }

    @Test
    fun 没有精确闹钟权限时记录阻塞项并尽力重排() {
        // 10:00 不在窗内：窗内的第一优先级是立刻拉起（#151），轮不到排闹钟。
        val action = DutyStatusEngine.decideForegroundEntryAction(
            input(
                runtime = DutyRuntimeLedger.coldStart(),
                exactAlarmGranted = false,
                now = at(10, 0),
            ),
        )
        assertTrue(action is ForegroundEntryAction.RecordExactAlarmDenied)
        val denied = action as ForegroundEntryAction.RecordExactAlarmDenied
        assertTrue(denied.reschedule)
        // 账本里还没有这条阻塞项：判定层要求壳层把它落下来。
        assertTrue("首次发现精确闹钟被拒时必须落地这条阻塞项", denied.shouldPersistBlocker)
        // 红证明：有精确闹钟权限时绝不该走这条路。
        assertFalse(
            DutyStatusEngine.decideForegroundEntryAction(
                input(runtime = DutyRuntimeLedger.coldStart(), now = at(10, 0)),
            ) is ForegroundEntryAction.RecordExactAlarmDenied,
        )
    }

    @Test
    fun 精确闹钟被拒且已记过时不再要求重复落地阻塞项() {
        // #91 / H5：要不要再记一次是**判定层**的结论，不是 Activity 里的 if。
        val ledger = DutyRuntimeLedger.coldStart()
            .withBlocker(blocker(DutyBlockerKind.EXACT_ALARM_DENIED))
        val action = DutyStatusEngine.decideForegroundEntryAction(
            input(runtime = ledger, exactAlarmGranted = false, now = at(10, 0)),
        ) as ForegroundEntryAction.RecordExactAlarmDenied
        assertFalse("账本里已经有这条阻塞项，不该要求再落一次", action.shouldPersistBlocker)
        // 红证明的另一半：账本里没有这条阻塞项时，判定层必须要求落地。
        val fresh = DutyStatusEngine.decideForegroundEntryAction(
            input(runtime = DutyRuntimeLedger.coldStart(), exactAlarmGranted = false, now = at(10, 0)),
        ) as ForegroundEntryAction.RecordExactAlarmDenied
        assertTrue(fresh.shouldPersistBlocker)
        // 没有精确闹钟权限时对账永远要求重排：壳层据此仍会排一次。
        assertTrue(action.reschedule)
    }

    // ------------------------------------------------------------------
    // 本地告警（不阻塞）
    // ------------------------------------------------------------------

    @Test
    fun 通知权限与电池优化缺失各给一条带动作的告警() {
        val warnings = DutyStatusEngine.localWarnings(
            input(notifications = false, batteryIgnored = false),
        )
        val kinds = warnings.map { it.kind }
        assertTrue(kinds.contains(DutyWarningKind.NOTIFICATION_PERMISSION_MISSING))
        assertTrue(kinds.contains(DutyWarningKind.BATTERY_OPTIMIZATION_NOT_IGNORED))
        assertEquals(
            DutyRemediationAction.OPEN_NOTIFICATION_SETTINGS,
            warnings.first { it.kind == DutyWarningKind.NOTIFICATION_PERMISSION_MISSING }.action,
        )
        assertEquals(
            DutyRemediationAction.OPEN_BATTERY_OPTIMIZATION,
            warnings.first { it.kind == DutyWarningKind.BATTERY_OPTIMIZATION_NOT_IGNORED }.action,
        )
        // 红证明：两项都正常、也不存在教室类告警时，清单必须为空。
        // 这里刻意用空课表：否则「没有匹配到教室」会额外产出一条真实告警。
        assertTrue(
            DutyStatusEngine.localWarnings(
                input(snap = snapshot(courses = emptyList(), spans = emptyList())),
            ).isEmpty(),
        )
    }

    @Test
    fun 待配教室与兜底关闭各给一条可跳转告警_但不阻塞值守() {
        val pending = SignerConfig(
            dutyEnabled = true,
            rooms = listOf(RoomRule.Pending(jasmc = "NEW-101")),
            fallback = FallbackRule(enabled = false),
            allowFallback = false,
        )
        assertTrue(
            "待配教室不该把值守判成受阻",
            DutyStatusEngine.evaluate(
                input(cfg = pending, runtime = scheduledLedger(), now = at(6, 30)),
            ) is DutyStatus.WaitingWindow,
        )

        val pendingWarnings = DutyStatusEngine.localWarnings(
            input(cfg = pending, snap = snapshot(courses = listOf(course(room = "NEW-101")))),
        )
        val pendingWarning = pendingWarnings.first { it.kind == DutyWarningKind.PENDING_ROOM }
        assertEquals(DutyRemediationAction.OPEN_ROOM_CONFIG, pendingWarning.action)
        assertEquals("NEW-101", pendingWarning.roomName)

        val noMatch = SignerConfig(
            dutyEnabled = true,
            rooms = emptyList(),
            fallback = FallbackRule(enabled = false),
            allowFallback = false,
        )
        val fallbackWarnings = DutyStatusEngine.localWarnings(
            input(cfg = noMatch, snap = snapshot(courses = listOf(course(room = "XX-101")))),
        )
        // #152 起「认不出楼栋」统一归入 UNKNOWN_ROOM，首页据此挂出高可见提醒卡。
        assertTrue(fallbackWarnings.any { it.kind == DutyWarningKind.UNKNOWN_ROOM })
    }

    @Test
    fun 地点告警按拒签原因一门课一条_文案与旧实现逐字一致() {
        val cfg = SignerConfig(
            dutyEnabled = true,
            rooms = listOf(
                RoomRule.Pending(jasmc = "NEW-101"),
                RoomRule.Configured(
                    jasmc = "ASLX1108",
                    latitude = 30.5683,
                    longitude = 103.9707,
                    accuracy = 30,
                    verified = false,
                ),
            ),
            confirmedRooms = emptySet(),
            allowFallback = false,
            fallback = FallbackRule(enabled = false),
        )
        val courses = listOf(
            course(name = "待配课", room = "NEW-101"),
            course(name = "旧课", room = "ASLX1108"),
            course(name = "未知课", room = "TY-101"),
            course(name = "已知楼栋", room = "BX-210"),
        )

        val warnings = DutyStatusEngine.localWarnings(
            input(cfg = cfg, snap = snapshot(courses = courses)),
        ).filter {
            it.kind == DutyWarningKind.PENDING_ROOM || it.kind == DutyWarningKind.UNKNOWN_ROOM
        }

        // 已知楼栋开箱即用，一条都不该有；其余三门各一条。
        assertEquals("实际：" + warnings, 3, warnings.size)
        val pending = warnings.first { it.kind == DutyWarningKind.PENDING_ROOM }
        assertEquals("「待配课」的教室「NEW-101」是待配教室，这节课不会被盲签。", pending.message)
        assertEquals("NEW-101", pending.roomName)

        val legacy = warnings.first { it.roomName == "ASLX1108" }
        assertEquals(DutyWarningKind.UNKNOWN_ROOM, legacy.kind)
        assertEquals(
            "「旧课」的教室「ASLX1108」位置还没确认，这节课不会被盲签。请在地图上点选它的位置。",
            legacy.message,
        )

        val unmatched = warnings.first { it.roomName == "TY-101" }
        assertEquals(DutyWarningKind.UNKNOWN_ROOM, unmatched.kind)
        assertEquals(
            "「未知课」的地点「TY-101」认不出是哪栋楼，这节课不会被盲签。请在地图上点选它的位置。",
            unmatched.message,
        )
        assertTrue(warnings.none { it.message.contains("已知楼栋") })
    }

    // ------------------------------------------------------------------
    // #152：已知楼栋静默、真正未知的地点才上首页
    // ------------------------------------------------------------------

    @Test
    fun 已知楼栋的课程不产生任何地点告警() {
        // 冷启动配置：教室表为空、没有兜底点 —— 这正是新装用户的形态。
        val coldStart = SignerConfig(dutyEnabled = true, rooms = emptyList(), allowFallback = false)
        val courses = listOf(
            course(room = "BX-210"),
            course(name = "体育", room = "群言堂"),
            course(name = "田径", room = "田径场（南区）"),
        )
        val warnings = DutyStatusEngine.localWarnings(
            input(cfg = coldStart, snap = snapshot(courses = courses)),
        )
        val roomWarnings = warnings.filter {
            it.kind == DutyWarningKind.UNKNOWN_ROOM ||
                it.kind == DutyWarningKind.PENDING_ROOM
        }
        assertTrue("已知楼栋不该打扰用户，实际：" + roomWarnings, roomWarnings.isEmpty())
    }

    @Test
    fun 未知地点与教室代码各给一条可跳地图的强告警() {
        val coldStart = SignerConfig(dutyEnabled = true, rooms = emptyList(), allowFallback = false)
        val courses = listOf(
            course(room = "未知教室"),
            course(name = "代码课", room = "ASLX1109"),
            course(name = "已登记楼栋", room = "BX-210"),
        )
        val warnings = DutyStatusEngine.localWarnings(
            input(cfg = coldStart, snap = snapshot(courses = courses)),
        )
        val unknown = warnings.filter { it.kind == DutyWarningKind.UNKNOWN_ROOM }
        assertEquals("未知教室与教室代码各一条，已知楼栋不许出现：" + warnings, 2, unknown.size)
        assertTrue(unknown.all { it.action == DutyRemediationAction.OPEN_ROOM_CONFIG })
        // #160 起 ASLX1109 不再被过滤成无法绑定，告警必须带上原名以便跳往选点页。
        assertEquals(
            "告警必须带上地点名，首页的跳转按钮才能直接预选",
            listOf("未知教室", "ASLX1109"),
            unknown.map { it.roomName },
        )
        // 红证明：把同一门课换到已知楼栋，告警立刻消失（说明不是恒返回 2 条）。
        assertTrue(
            DutyStatusEngine.localWarnings(
                input(cfg = coldStart, snap = snapshot(courses = listOf(course(room = "BX-210")))),
            ).none { it.kind == DutyWarningKind.UNKNOWN_ROOM },
        )
    }

    @Test
    fun 地点告警不改变值守状态判定() {
        val coldStart = SignerConfig(dutyEnabled = true, rooms = emptyList(), allowFallback = false)
        val unknownRoom = snapshot(courses = listOf(course(room = "TY-101")))
        val knownRoom = snapshot(courses = listOf(course(room = "BX-210")))
        assertEquals(
            "地点未配只是告警，不该把整个值守判成受阻",
            DutyStatusEngine.evaluate(input(cfg = coldStart, snap = knownRoom, runtime = scheduledLedger())),
            DutyStatusEngine.evaluate(input(cfg = coldStart, snap = unknownRoom, runtime = scheduledLedger())),
        )
    }

    @Test
    fun 缺jxbid与时间不可解析的课程各给逐条告警() {
        val courses = listOf(
            course(name = "线性代数Ⅰ"),
            course(name = "英语", jxbid = ""),
            course(name = "时间不可解析", kssj = "坏值", jssj = "也坏"),
        )
        val warnings = DutyStatusEngine.localWarnings(
            input(snap = snapshot(courses = courses)),
        )
        assertTrue(warnings.any { it.kind == DutyWarningKind.COURSE_MISSING_JXBID })
        assertTrue(warnings.any { it.kind == DutyWarningKind.COURSE_TIME_UNPARSABLE })
        // 红证明：全都正常的课表不该产出任何一条逐条告警。
        assertTrue(
            DutyStatusEngine.localWarnings(input(snap = snapshot(courses = listOf(course()))))
                .none { it.kind == DutyWarningKind.COURSE_MISSING_JXBID },
        )
    }

    @Test
    fun 告警文案在出口统一脱敏() {
        val dirty = "课程 " + "{\"xm\":\"测试戊同学\"}"
        val courses = listOf(course(name = dirty, jxbid = ""))
        val warnings = DutyStatusEngine.localWarnings(input(snap = snapshot(courses = courses)))
        val text = warnings.joinToString(" ") { it.message }
        assertFalse("告警泄露了姓名：$text", text.contains("测试戊同学"))
    }

    @Test
    fun 本地告警不改变值守状态判定() {
        // 同一份账本，只翻转两个权限位：状态必须完全一致（告警不是阻塞）。
        val runtime = scheduledLedger()
        assertEquals(
            DutyStatusEngine.evaluate(input(runtime = runtime, now = at(6, 30))),
            DutyStatusEngine.evaluate(
                input(
                    runtime = runtime,
                    now = at(6, 30),
                    notifications = false,
                    batteryIgnored = false,
                ),
            ),
        )
    }

    // ------------------------------------------------------------------
    // 排程核对（ScheduleReconciler）
    // ------------------------------------------------------------------

    @Test
    fun 排程日期不是今天就必须重排() {
        val ledger = scheduledLedger()
        assertFalse(
            "今天已排好就不该重排",
            ScheduleReconciler.alarmsNeedReschedule(
                ledger.alarmSync, snapshot(), exactAlarmGranted = true, today = day, now = at(8, 0),
            ),
        )
        assertTrue(
            "跨天后旧账本是垃圾",
            ScheduleReconciler.alarmsNeedReschedule(
                ledger.alarmSync.copy(scheduledDate = day.minusDays(1).toString()),
                snapshot(),
                exactAlarmGranted = true,
                today = day,
                now = at(8, 0),
            ),
        )
    }

    @Test
    fun 早间同步没排上或有窗口被拒都要重排() {
        val base = scheduledLedger().alarmSync
        assertTrue(
            ScheduleReconciler.alarmsNeedReschedule(
                base.copy(morningSyncScheduled = false), snapshot(), true, day, at(8, 0),
            ),
        )
        assertTrue(
            ScheduleReconciler.alarmsNeedReschedule(
                base.copy(failedWindowAlarms = 2), snapshot(), true, day, at(8, 0),
            ),
        )
        assertTrue(
            "没有精确闹钟权限一律重排",
            ScheduleReconciler.alarmsNeedReschedule(base, snapshot(), false, day, at(8, 0)),
        )
    }

    @Test
    fun 快照里的时段变了_排程必须跟着变() {
        val extraSpan = WindowSpan(
            wakeAt = at(12, 0),
            stopAt = at(13, 40),
            courses = listOf(
                SpanCourse(
                    kcm = "英语", kbid = "KB2", jxbid = "JX2",
                    kssj = "12:00", jssj = "13:35", jasmc = "BS-241", room = "BS",
                ),
            ),
        )
        assertTrue(
            "多了一个时段却没排上，必须重排",
            ScheduleReconciler.alarmsNeedReschedule(
                scheduledLedger().alarmSync,
                snapshot(spans = snapshot().spans + extraSpan),
                exactAlarmGranted = true,
                today = day,
                now = at(8, 0),
            ),
        )
    }

    @Test
    fun 已收口的时段不参与排程核对() {
        val ledger = scheduledLedger(plannedWindows = emptyList())
        assertFalse(
            "上午 10 点，早上那段已收口，不该再要求排它",
            ScheduleReconciler.alarmsNeedReschedule(
                ledger.alarmSync, snapshot(), exactAlarmGranted = true, today = day, now = at(10, 0),
            ),
        )
        // 红证明：07:00 时 07:45 那一段**还没到唤醒时刻**，一条都没排上就必须重排。
        assertTrue(
            ScheduleReconciler.alarmsNeedReschedule(
                ledger.alarmSync, snapshot(), exactAlarmGranted = true, today = day, now = at(7, 0),
            ),
        )
        // 而 08:00 已经身处窗内：窗内那段不再需要闹钟（#151 的 future-only 口径），
        // 空计划列表也不算缺 —— 否则每次 ON_RESUME 都会重排一次（无限循环）。
        assertFalse(
            "窗内时段由直接拉起负责，不该再要求一条闹钟",
            ScheduleReconciler.alarmsNeedReschedule(
                ledger.alarmSync, snapshot(), exactAlarmGranted = true, today = day, now = at(8, 0),
            ),
        )
    }

    @Test
    fun 窗内健康轮询时回到前台只空等_不重排也不重复拉起() {
        // #151 集成修复：planWindowAlarms 只排未来时段，所以窗内账本里的 plannedWindows 可以是空的。
        // 对账必须认同这一点，否则 ON_RESUME 每轮都返回 RescheduleLocalAlarmsOnly（无限重排）。
        val runtime = scheduledLedger(plannedWindows = emptyList()).copy(
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                plannedSpanKey = snapshot().spans.single().spanKey,
                windowStartedAtIso = at(7, 50).toString(),
                windowStopAtIso = at(9, 45).toString(),
                currentCourseName = "线性代数Ⅰ",
                lastHeartbeatEpochMillis = millis(at(8, 0)),
            ),
        )
        val action = DutyStatusEngine.decideForegroundEntryAction(
            input(runtime = runtime, serviceLive = true, now = at(8, 0)),
        )
        assertEquals(ForegroundEntryAction.WaitExistingSync, action)
        // 红证明的另一半：同一份快照如果在 07:00（未来时段一条都没排），必须要求重排。
        assertEquals(
            ForegroundEntryAction.RescheduleLocalAlarmsOnly,
            DutyStatusEngine.decideForegroundEntryAction(
                input(
                    runtime = scheduledLedger(plannedWindows = emptyList()),
                    now = at(7, 0),
                ),
            ),
        )
    }

    @Test
    fun 心跳新鲜度只由时间与配置决定() {
        val window = WindowRuntimeState(
            pollingActive = true,
            lastHeartbeatEpochMillis = millis(at(8, 0)),
        )
        val now = millis(at(8, 0))
        assertTrue(DutyStatusEngine.isHeartbeatFresh(window, 8_000L, now))
        assertTrue(DutyStatusEngine.isHeartbeatFresh(window, 60_000L, now + 100_000L))
        assertFalse(DutyStatusEngine.isHeartbeatFresh(window, 8_000L, now + 100_000L))
        // 没有心跳（0）永远不新鲜：那是「从没开始过」，不是「刚刚跳过」。
        assertFalse(DutyStatusEngine.isHeartbeatFresh(WindowRuntimeState(), 8_000L, now))
    }

    @Test
    fun 同步失败的账本字段原样进入阻塞项() {
        val runtime = DutyRuntimeLedger(
            sync = SyncState(
                syncInProgress = false,
                lastSyncFailure = SyncFailure("api_error", null, "接口 502", millis(at(7, 0))),
            ),
        ).withBlocker(blocker(DutyBlockerKind.SYNC_FAILED, at = at(7, 0)))
        // 这道门只验「同步失败字段原样进阻塞项」，所以取窗外时刻，避开窗内失守的补充项。
        val status = DutyStatusEngine.evaluate(input(runtime = runtime, now = at(6, 30))) as DutyStatus.Blocked
        assertEquals(DutyBlockerKind.SYNC_FAILED, status.primary.blocker.kind)
        assertEquals("接口 502", runtime.sync.lastSyncFailure?.detail)
    }

    @Test
    fun 等待窗口文案里的课程数取自快照() {
        val twoCourses = snapshot(
            spans = snapshot().spans.map { span ->
                span.copy(
                    courses = span.courses + SpanCourse(
                        kcm = "英语", kbid = "KB2", jxbid = "JX2",
                        kssj = "08:00", jssj = "09:35", jasmc = "BS-241", room = "BS",
                    ),
                )
            },
        )
        val detail = DutyStatusEngine.evaluate(
            input(runtime = scheduledLedger(), snap = twoCourses, now = at(6, 30)),
        ).let { (it as DutyStatus.WaitingWindow).detail }
        assertTrue(detail, detail.contains("共 2 节课"))
    }

    @Test
    fun 五态互斥_同时满足的输入只会得到一个状态() {
        // 窗口内 + 有阻塞项 + 正在同步 + 进程内有服务：必须只报一个（同步中优先）。
        val runtime = DutyRuntimeLedger(
            sync = SyncState(syncInProgress = true),
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                windowStopAtIso = at(9, 45).toString(),
                lastHeartbeatEpochMillis = millis(at(8, 0)),
            ),
        ).withBlocker(blocker(DutyBlockerKind.SYNC_FAILED))
        assertTrue(
            DutyStatusEngine.evaluate(
                input(runtime = runtime, serviceLive = true),
            ) is DutyStatus.Syncing,
        )
    }

    // ------------------------------------------------------------------
    // #151：窗内未轮询必须告警，绝不跳过当前时段渲染晚课等待
    // ------------------------------------------------------------------

    /** 晚课时段：用来证明「窗内失守时不许越过它去显示下一段」。 */
    private fun eveningSpan(): WindowSpan = WindowSpan(
        wakeAt = at(18, 45),
        stopAt = at(21, 50),
        courses = listOf(
            SpanCourse(
                kcm = "大学英语", kbid = "KB9", jxbid = "JX9",
                kssj = "19:00", jssj = "21:45", jasmc = "BS-241", room = "BS",
            ),
        ),
    )

    @Test
    fun 窗内活跃时段但没在轮询时必须报异常受阻() {
        // 现场（#149）：10:13 已在上午窗口内，账本没有任何轮询证据，
        // 旧实现把当前时段过滤掉，直接渲染「等待可签时段 18:45 开始」。
        val snap = snapshot(spans = snapshot().spans + eveningSpan())
        val status = DutyStatusEngine.evaluate(
            input(runtime = scheduledLedger(), snap = snap, now = at(8, 13)),
        )
        assertTrue("窗内没轮询时必须是告警而不是等待：$status", status is DutyStatus.Blocked)
        val blocked = status as DutyStatus.Blocked
        assertEquals(DutyBlockerKind.SERVICE_INTERRUPTED, blocked.primary.blocker.kind)
        // 文案里不许出现晚课时段：那正是把用户引向「今天没事」的错句。
        val text = blocked.primary.blocker.detail + blocked.primary.guidance.cause
        assertFalse("窗内失守时文案提到了下一段：$text", text.contains("18:45"))
    }

    @Test
    fun 窗内未轮询的告警给出一键立即开始值守() {
        val snap = snapshot(spans = snapshot().spans + eveningSpan())
        val blocked = DutyStatusEngine.evaluate(
            input(runtime = scheduledLedger(), snap = snap, now = at(8, 13)),
        ) as DutyStatus.Blocked
        assertEquals(
            DutyRemediationAction.START_WINDOW_DUTY_NOW,
            blocked.primary.guidance.action,
        )
        // 红证明：正常轮询时不得出现这条告警（否则正常态也会挂一颗手动按钮）。
        val healthy = scheduledLedger().copy(
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                windowStartedAtIso = at(8, 0).toString(),
                windowStopAtIso = at(9, 45).toString(),
                plannedSpanKey = snapshot().spans.single().spanKey,
                currentCourseName = "线性代数Ⅰ",
                lastHeartbeatEpochMillis = millis(at(8, 13)),
            ),
        )
        val polling = DutyStatusEngine.evaluate(input(runtime = healthy, now = at(8, 13)))
        assertTrue("$polling", polling is DutyStatus.Polling)
    }

    @Test
    fun 窗内未轮询时回到前台必须立即拉起窗口() {
        val snap = snapshot(spans = snapshot().spans + eveningSpan())
        val action = DutyStatusEngine.decideForegroundEntryAction(
            input(runtime = scheduledLedger(), snap = snap, now = at(8, 13)),
        )
        assertEquals(ForegroundEntryAction.StartActiveWindowNow, action)
        // 红证明：已经在健康轮询时只该空等，不许重复拉起。
        val healthy = scheduledLedger().copy(
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                windowStartedAtIso = at(8, 0).toString(),
                windowStopAtIso = at(9, 45).toString(),
                plannedSpanKey = snapshot().spans.single().spanKey,
                lastHeartbeatEpochMillis = millis(at(8, 13)),
            ),
        )
        assertEquals(
            ForegroundEntryAction.WaitExistingSync,
            DutyStatusEngine.decideForegroundEntryAction(input(runtime = healthy, now = at(8, 13))),
        )
    }


    // ------------------------------------------------------------------
    // #154：整学期缓存过期
    // ------------------------------------------------------------------

    private fun expiryNotice(
        expiry: edu.swun.aci.signer.FallbackExpiry = edu.swun.aci.signer.FallbackExpiry.AGE_EXCEEDED,
        ageDays: Long = 15,
        rawWeek: Int = 14,
        maxWeek: Int = 20,
    ) = SemesterCacheExpiryNotice(
        expiry = expiry,
        ageDays = ageDays,
        rawWeek = rawWeek,
        maxWeek = maxWeek,
        message = ServiceRuntimeLogic.expiredCacheMessage(expiry, ageDays, rawWeek, maxWeek),
    )

    @Test
    fun `整学期缓存过期时给一条可重试同步的本地告警`() {
        val warnings = DutyStatusEngine.localWarnings(input(cacheExpiry = expiryNotice()))
        val expired = warnings.single { it.kind == DutyWarningKind.SEMESTER_CACHE_EXPIRED }
        assertTrue(expired.message, expired.message.contains("15 天"))
        assertEquals(DutyRemediationAction.RETRY_SYNC_NOW, expired.action)
        // 红证明：没有过期事实时这条告警必须消失（不是常驻噪音）。
        assertTrue(
            DutyStatusEngine.localWarnings(input()).none {
                it.kind == DutyWarningKind.SEMESTER_CACHE_EXPIRED
            },
        )
    }

// ------------------------------------------------------------------
    // #150 Spec C2：有其它阻塞项时，窗内失守仍必须可见
    // ------------------------------------------------------------------

    @Test
    fun `窗内失守且另有阻塞项时_SERVICE_INTERRUPTED 也必须进清单`() {
        // 现场：窗内杀进程，账本里同时还有早间同步失败。
        val snap = snapshot()
        val ledger = scheduledLedger().withBlocker(blocker(DutyBlockerKind.SYNC_FAILED))
        val blocked = DutyStatusEngine.evaluate(
            input(runtime = ledger, snap = snap, now = at(8, 13)),
        ) as DutyStatus.Blocked
        val kinds = listOf(blocked.primary.blocker.kind) + blocked.secondary.map { it.blocker.kind }
        assertTrue("窗内失守必须进清单，实际：" + kinds, kinds.contains(DutyBlockerKind.SERVICE_INTERRUPTED))
        // 排序不许被破坏：SERVICE_INTERRUPTED 的优先级高于 SYNC_FAILED，必须是主项。
        assertEquals(DutyBlockerKind.SERVICE_INTERRUPTED, blocked.primary.blocker.kind)
    }

    @Test
    fun `窗内失守时 hero 运行事实必须是死_哪怕另有阻塞项`() {
        val snap = snapshot()
        val ledger = scheduledLedger().withBlocker(blocker(DutyBlockerKind.EXACT_ALARM_DENIED))
        val dutyInput = input(runtime = ledger, snap = snap, now = at(8, 13), serviceLive = false)
        val facts = DutyStatusEngine.heroRuntime(dutyInput)
        assertNotNull("窗内失守必须交出运行事实，不能返回 null（那会被 hero 当成正常态）", facts)
        assertFalse("服务已死时 hero 绝不能报活", facts!!.live)
        assertFalse("服务已死时 hero 绝不能报轮询中", facts.polling)
        // 红证明：同一账本、同一时刻，补上真实的轮询证据后必须反过来是活的。
        val healthy = ledger.copy(
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                windowStartedAtIso = at(8, 0).toString(),
                windowStopAtIso = at(9, 45).toString(),
                plannedSpanKey = snap.spans.single().spanKey,
                currentCourseName = "线性代数Ⅰ",
                lastHeartbeatEpochMillis = millis(at(8, 13)),
            ),
        )
        val healthyFacts = DutyStatusEngine.heroRuntime(dutyInput.copy(runtime = healthy))
        assertTrue("有轮询证据时必须报活：" + healthyFacts, healthyFacts!!.live)
        assertTrue(healthyFacts.polling)
    }

    @Test
    fun `进程还在但心跳停了_hero 也不能报健康轮询`() {
        // 状态判定已经改成 PROBE_STALLED，但 hero 还看进程内实例就会把
        // lastHealthWire=ok 原样带到首页。这条锁住「首页不能与判定分叉」。
        val snap = snapshot()
        val now = at(8, 13)
        val stale = DutyRuntimeLedger.coldStart().copy(
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                windowStartedAtIso = at(7, 45).toString(),
                windowStopAtIso = at(9, 45).toString(),
                plannedSpanKey = snap.spans.single().spanKey,
                currentCourseName = "线性代数Ⅰ",
                lastHealthWire = "ok",
                lastHeartbeatEpochMillis = millis(now) - 10 * 60_000L,
            ),
        )
        val facts = DutyStatusEngine.heroRuntime(
            input(runtime = stale, snap = snap, now = now, serviceLive = true),
        )
        assertNotNull("心跳停了必须交出运行事实，不能返回 null", facts)
        assertFalse("进程还在但心跳停了，hero 不能报活", facts!!.live)
        assertFalse("进程还在但心跳停了，hero 不能报轮询中", facts.polling)
        assertNull("心跳停了不能再带上次的健康 ok", facts.lastHealthWire)
    }

    @Test
    fun `hero 运行事实搬运服务端可签状态与活动剩余秒_并按绝对到期时刻换算`() {
        // #296：页面的两个事实只由账本搬运，不在这里重新推理。剩余秒按「读到它之后过了多久」
        // 递减，避免首页倒计时在两次轮询之间冻住。
        val snap = snapshot()
        val now = at(8, 13)
        val ledger = DutyRuntimeLedger.coldStart().copy(
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                windowStartedAtIso = at(8, 0).toString(),
                windowStopAtIso = at(9, 45).toString(),
                plannedSpanKey = snap.spans.single().spanKey,
                currentCourseName = "线性代数Ⅰ",
                lastHeartbeatEpochMillis = millis(now) - 10_000L,
                lastServerSignStatus = "NOT_IN_TIME",
                activityEndsAtEpochMillis = millis(now) + 600_000L,
            ),
        )

        val facts = DutyStatusEngine.heroRuntime(
            input(runtime = ledger, snap = snap, now = now, serviceLive = true),
        )

        assertNotNull(facts)
        assertTrue("有轮询证据时必须报活：" + facts, facts!!.live)
        assertEquals(ServerSignStatus.NOT_IN_TIME, facts.lastServerSignStatus)
        assertEquals("到期时刻是 now + 600 秒，现在应剩 600 秒", 600, facts.activityLeftSeconds)
    }

    @Test
    fun `活动到期后投影不再带服务端状态_剩余秒也为 null`() {
        // #296：状态是瞬时判定。到期时刻已过还继续搬「可签」的旧快照，就是假状态。
        val snap = snapshot()
        val now = at(8, 13)
        fun ledger(endsAt: Long?, status: String?) = DutyRuntimeLedger.coldStart().copy(
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                windowStartedAtIso = at(8, 0).toString(),
                windowStopAtIso = at(9, 45).toString(),
                plannedSpanKey = snap.spans.single().spanKey,
                currentCourseName = "线性代数Ⅰ",
                lastHeartbeatEpochMillis = millis(now),
                lastServerSignStatus = status,
                activityEndsAtEpochMillis = endsAt,
            ),
        )

        val expired = DutyStatusEngine.heroRuntime(
            input(runtime = ledger(millis(now) - 1L, "IS_ALLOW"), snap = snap, now = now, serviceLive = true),
        )!!
        assertNull("到期后不得继续显示服务端状态", expired.lastServerSignStatus)
        assertNull("到期后剩余秒必须是 null，而不是 0", expired.activityLeftSeconds)

        // 没读到到期时刻（只有探针状态）时，状态仍然保留。
        val endsUnknown = DutyStatusEngine.heroRuntime(
            input(runtime = ledger(null, "NOT_IN_TIME"), snap = snap, now = now, serviceLive = true),
        )!!
        assertEquals(ServerSignStatus.NOT_IN_TIME, endsUnknown.lastServerSignStatus)
        assertNull(endsUnknown.activityLeftSeconds)
    }

    @Test
    fun `未知状态读成 null_但活动剩余时间照常显示`() {
        val snap = snapshot()
        val now = at(8, 13)
        val ledger = DutyRuntimeLedger.coldStart().copy(
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                windowStartedAtIso = at(8, 0).toString(),
                windowStopAtIso = at(9, 45).toString(),
                plannedSpanKey = snap.spans.single().spanKey,
                currentCourseName = "线性代数Ⅰ",
                lastHeartbeatEpochMillis = millis(now),
                lastServerSignStatus = "SOMETHING_NEW",
                activityEndsAtEpochMillis = millis(now) + 600_000L,
            ),
        )

        val facts = DutyStatusEngine.heroRuntime(
            input(runtime = ledger, snap = snap, now = now, serviceLive = true),
        )

        assertNull("未知状态不得猜成任何一种：" + facts, facts!!.lastServerSignStatus)
        assertEquals(600, facts.activityLeftSeconds)
    }

    @Test
    fun `窗外有阻塞项时 hero 不给相反证据`() {
        // 精确闹钟被拒这类配置问题由 BlockerCard 说，不该把 hero 也改成「异常未运行」。
        val ledger = DutyRuntimeLedger.coldStart().withBlocker(blocker(DutyBlockerKind.SYNC_FAILED))
        assertNull(DutyStatusEngine.heroRuntime(input(runtime = ledger, now = at(6, 30))))
    }

    @Test
    fun `缓存过期只影响提醒_不改变值守状态判定`() {
        // 过期缓存自己不是阻塞项：判定结果必须与「没有这条提醒」时**完全一致**。
        assertEquals(
            DutyStatusEngine.evaluate(input()).toString(),
            DutyStatusEngine.evaluate(input(cacheExpiry = expiryNotice())).toString(),
        )
        // 红证明的另一半：它确实进了告警清单，而不是被静默吞掉。
        assertTrue(
            DutyStatusEngine.localWarnings(input(cacheExpiry = expiryNotice())).any {
                it.kind == DutyWarningKind.SEMESTER_CACHE_EXPIRED
            },
        )
    }
}
