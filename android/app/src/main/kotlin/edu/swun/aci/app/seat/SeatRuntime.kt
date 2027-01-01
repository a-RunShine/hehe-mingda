package edu.swun.aci.app.seat

import android.content.Context
import android.util.Log
import android.webkit.CookieManager
import edu.swun.aci.app.probe.ProbeForegroundService
import edu.swun.aci.app.probe.ProbeScheduler
import edu.swun.aci.app.web.RecentRunLogStore
import edu.swun.aci.seat.BookingRunOutcome
import edu.swun.aci.seat.AttendanceRunOutcome
import edu.swun.aci.seat.ChaoxingClearOutcome
import edu.swun.aci.seat.ChaoxingCookies
import edu.swun.aci.seat.ChaoxingSeatReadAdapter
import edu.swun.aci.seat.ChaoxingSeatWriteAdapter
import edu.swun.aci.seat.ChaoxingSession
import edu.swun.aci.seat.DefaultSeatAutomation
import edu.swun.aci.seat.DefaultSeatDesk
import edu.swun.aci.seat.SeatAutomation
import edu.swun.aci.seat.SeatDesk
import edu.swun.aci.seat.SeatHttpGet
import edu.swun.aci.seat.SeatHttpPost
import edu.swun.aci.seat.SeatHttpRequest
import edu.swun.aci.seat.SeatHttpResponse
import edu.swun.aci.seat.SeatAttendanceAction
import edu.swun.aci.seat.SeatAttendancePlanner
import edu.swun.aci.seat.SeatAttendanceRecord
import edu.swun.aci.seat.SeatLedgerLoad
import edu.swun.aci.seat.SeatLedgerStore
import edu.swun.aci.seat.SeatLedgerWindow
import edu.swun.aci.seat.SeatOfficialSnapshotStore
import edu.swun.aci.seat.SeatPreferencesLoad
import edu.swun.aci.seat.ReservationSegment
import edu.swun.aci.seat.SeatRules
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 图书馆座位的运行时装配：唯一把真实适配器接进 `:core-seat` 深模块的地方。
 *
 * 页面、前台服务、开机接收器与 WorkManager 兜底都从这里取深模块：
 * `SeatDesk`（页面读写偏好 / 预览 / 今日结果）与 `SeatAutomation`（18:00 自动预约编排）。
 * 调度只排闹钟、兜底与拉起现有前台服务的座位模式，不在外层写业务规则。
 */
object SeatRuntime {

    fun desk(context: Context, now: () -> LocalDateTime = { LocalDateTime.now(SeatRules.SHANGHAI_ZONE) }): SeatDesk {
        val appContext = context.applicationContext
        return DefaultSeatDesk(
            preferencesPort = SharedPreferencesSeatPort(appContext),
            readPort = readPort(appContext),
            session = ChaoxingSession(AndroidChaoxingCookieJar()),
            ledgerPort = SharedPreferencesSeatLedgerPort(appContext),
            clock = now,
            writePort = writePort(appContext),
            notifier = AndroidSeatNotifier(appContext),
            snapshotPort = SharedPreferencesSeatOfficialSnapshotPort(appContext),
        )
    }

    fun automation(
        context: Context,
        now: () -> LocalDateTime = { LocalDateTime.now(SeatRules.SHANGHAI_ZONE) },
        sleeper: suspend (Long) -> Unit = { delay(it) },
    ): SeatAutomation {
        val appContext = context.applicationContext
        return DefaultSeatAutomation(
            preferencesPort = SharedPreferencesSeatPort(appContext),
            readPort = readPort(appContext),
            writePort = writePort(appContext),
            ledgerPort = SharedPreferencesSeatLedgerPort(appContext),
            notifier = AndroidSeatNotifier(appContext),
            clock = now,
            sleeper = sleeper,
            snapshotPort = SharedPreferencesSeatOfficialSnapshotPort(appContext),
        )
    }

    private fun readPort(appContext: Context): ChaoxingSeatReadAdapter =
        ChaoxingSeatReadAdapter(
            cookieHeader = { CookieManager.getInstance().getCookie(ChaoxingCookies.ORIGIN) },
            httpGet = AndroidSeatHttpGet,
            log = { message -> runCatching { Log.i("SeatRead", message) } },
            httpPost = AndroidSeatHttpPost,
        )

    private fun writePort(appContext: Context): ChaoxingSeatWriteAdapter =
        ChaoxingSeatWriteAdapter(
            cookieHeader = { CookieManager.getInstance().getCookie(ChaoxingCookies.ORIGIN) },
            http = AndroidSeatHttpTransport,
            log = { message -> runCatching { Log.i("SeatWrite", message) } },
        )

    /**
     * 首页已确认预约摘要：只读本地账本（今天 / 明天），只展示状态为已预约的段。
     * 部分成功只显示已订时段，不把失败 / 未覆盖写成已订。不碰网络。
     */
    fun homeSummaries(
        context: Context,
        now: LocalDateTime = LocalDateTime.now(SeatRules.SHANGHAI_ZONE),
    ): List<edu.swun.aci.app.ui.app.SeatHomeSummary> {
        val appContext = context.applicationContext
        val store = SeatLedgerStore(SharedPreferencesSeatLedgerPort(appContext))
        val today = now.toLocalDate()
        return listOf(today, today.plusDays(1)).mapNotNull { date ->
            edu.swun.aci.app.ui.app.projectSeatHomeSummary(date, store.load(date), now)
        }
    }

    /** 退出登录 / 换号 / 页面退出超星：只清超星独立白名单 Cookie。 */
    fun clearChaoxingSession(): ChaoxingClearOutcome =
        ChaoxingSession(AndroidChaoxingCookieJar()).clear()

    fun exactAlarmGranted(context: Context): Boolean =
        ProbeScheduler.canScheduleExactAlarms(context.applicationContext)

    fun isBookingRunning(): Boolean =
        ProbeForegroundService.activeServiceMode == SeatAlarmPlanner.MODE_SEAT_BOOKING

    fun isAttendanceRunning(): Boolean =
        ProbeForegroundService.activeServiceMode == SeatAlarmPlanner.MODE_SEAT_ATTENDANCE

    /** 目标日账本是否已收口（本地读取，不碰网络）。损坏按未收口处理，让窗口内补跑并告警。 */
    internal fun isSettled(context: Context, now: LocalDateTime): Boolean {
        val targetDate = SeatRules.targetDateForRun(now.toLocalDate())
        val load = SeatLedgerStore(SharedPreferencesSeatLedgerPort(context.applicationContext)).load(targetDate)
        return load is SeatLedgerLoad.Loaded && load.record.completed
    }

    sealed class SeatScheduleSync {
        data object Disabled : SeatScheduleSync()
        data class Corrupt(val reason: String) : SeatScheduleSync()
        data class Scheduled(
            val nextOpenAt: LocalDateTime,
            /** false = 未授精确闹钟权限，已降级为不精确闹钟，可能被推迟。 */
            val exactAlarmGranted: Boolean,
        ) : SeatScheduleSync()
    }

    data class SeatRunReport(
        val outcome: BookingRunOutcome?,
        val message: String,
    )

    data class SeatAttendanceRunReport(
        val outcome: AttendanceRunOutcome?,
        val message: String,
    )

    internal data class AttendanceLedgerSnapshot(
        val corrupted: Boolean,
        val segments: List<ReservationSegment>,
        val attendance: List<SeatAttendanceRecord>,
    )

    sealed class SeatAttendanceScheduleSync {
        data object Cancelled : SeatAttendanceScheduleSync()
        data class Corrupt(val reason: String) : SeatAttendanceScheduleSync()
        data class Scheduled(
            val action: SeatAttendanceAction,
            val exactAlarmGranted: Boolean,
            val bootRetryScheduled: Boolean = false,
        ) : SeatAttendanceScheduleSync()
    }

    /**
     * 排程唯一入口：读当前座位偏好，开启则排下一次 18:00 闹钟 + 入队 WorkManager 兜底，
     * 关闭或偏好损坏则成对撤掉闹钟与兜底任务。
     */
    suspend fun syncSchedule(
        context: Context,
        now: LocalDateTime = LocalDateTime.now(SeatRules.SHANGHAI_ZONE),
        zoneId: ZoneId = SeatRules.SHANGHAI_ZONE,
        syncAttendance: Boolean = true,
    ): SeatScheduleSync {
        val appContext = context.applicationContext
        val load = desk(appContext, { now }).loadPreferences()
        val enabled = when (load) {
            is SeatPreferencesLoad.Corrupt -> {
                cancelScheduling(appContext)
                RecentRunLogStore.append(appContext, "座位预约偏好损坏，已停止自动排程：${load.reason}")
                if (syncAttendance) syncAttendanceSchedule(appContext, now, zoneId)
                return SeatScheduleSync.Corrupt(load.reason)
            }
            SeatPreferencesLoad.Missing -> false
            is SeatPreferencesLoad.Loaded -> load.preferences.enabled
        }
        if (!enabled) {
            cancelScheduling(appContext)
            if (syncAttendance) syncAttendanceSchedule(appContext, now, zoneId)
            return SeatScheduleSync.Disabled
        }
        val exact = runCatching { SeatAlarmPlanner.scheduleNext(appContext, now, zoneId) }
            .getOrElse { error ->
                RecentRunLogStore.append(
                    appContext,
                    "座位预约闹钟排程失败：${error.javaClass.simpleName}",
                )
                false
        }
        enqueueFallback(appContext, now, zoneId)
        if (syncAttendance) syncAttendanceSchedule(appContext, now, zoneId)
        return SeatScheduleSync.Scheduled(SeatAlarmPlanner.nextOpenAt(now), exact)
    }

    fun cancelScheduling(context: Context) {
        val appContext = context.applicationContext
        runCatching { SeatAlarmPlanner.cancel(appContext) }
        runCatching { SeatBookingFallbackWorker.cancel(appContext) }
    }

    fun enqueueFallback(context: Context, now: LocalDateTime, zoneId: ZoneId) {
        runCatching { SeatBookingFallbackWorker.enqueue(context.applicationContext, now, zoneId) }
            .onFailure { error ->
                RecentRunLogStore.append(
                    context.applicationContext,
                    "座位预约兜底任务入队失败：${error.javaClass.simpleName}",
                )
            }
    }

    /** 读取今天 ±1 天账本与校方只读快照合并后的已预约段与到点状态（本地读取，不碰网络）。 */
    internal fun attendanceSnapshot(context: Context, now: LocalDateTime): AttendanceLedgerSnapshot {
        val appContext = context.applicationContext
        val store = SeatLedgerStore(SharedPreferencesSeatLedgerPort(appContext))
        val snapshotStore = SeatOfficialSnapshotStore(SharedPreferencesSeatOfficialSnapshotPort(appContext))
        val today = now.toLocalDate()
        val window = store.loadAround(today)
        if (window is SeatLedgerWindow.Corrupt) {
            return AttendanceLedgerSnapshot(true, emptyList(), emptyList())
        }
        val records = (window as SeatLedgerWindow.Loaded).records
        val snapshots = snapshotStore.loadAround(today)
        val dates = (records.keys + snapshots.keys).distinct().sorted()
        val segments = mutableListOf<ReservationSegment>()
        val attendance = mutableListOf<SeatAttendanceRecord>()
        for (date in dates) {
            val record = records[date]
            val merged = SeatOfficialSnapshotStore.mergeCandidates(
                date = date,
                ledgerSegments = record?.segments.orEmpty(),
                ledgerAttendance = record?.attendance.orEmpty(),
                snapshot = snapshots[date],
            )
            segments += merged.segments
            attendance += merged.attendance
        }
        return AttendanceLedgerSnapshot(false, segments, attendance)
    }

    /**
     * 座位到点任务调度（本地，不碰网络）：
     * 读账本 -> 用核心纯规则算出下一次签到 / 签退动作 -> 排 2302 精确闹钟 + 入队兜底任务；
     * 没有待执行动作或账本损坏则取消全部到点任务闹钟（不碰 18:00 预约闹钟）。
     * 只在调度层做「排 / 取消 / 拉起」，窗口与合并规则完全在 `SeatAttendancePlanner`。
     */
    fun syncAttendanceSchedule(
        context: Context,
        now: LocalDateTime = LocalDateTime.now(SeatRules.SHANGHAI_ZONE),
        zoneId: ZoneId = SeatRules.SHANGHAI_ZONE,
        deferOpenWindowForBoot: Boolean = false,
        suppressOpenWindow: Boolean = false,
    ): SeatAttendanceScheduleSync {
        val appContext = context.applicationContext
        val snapshot = attendanceSnapshot(appContext, now)
        SeatArrivalAssistant.sync(appContext, if (snapshot.corrupted) emptyList() else
            SeatAttendancePlanner.groups(snapshot.segments, snapshot.attendance), now)
        if (snapshot.corrupted) {
            cancelAttendanceScheduling(appContext)
            RecentRunLogStore.append(appContext, "座位账本损坏，已取消全部到点任务闹钟")
            return SeatAttendanceScheduleSync.Corrupt("预约账本损坏")
        }
        val next = SeatAttendancePlanner.nextAction(snapshot.segments, snapshot.attendance, now)
        if (next == null) {
            cancelAttendanceScheduling(appContext)
            return SeatAttendanceScheduleSync.Cancelled
        }
        // 前台检查点已判定要直接拉起服务（或刚执行完无需立即重复排程）时，
        // 不重复排同一开放窗口的即时闹钟；下次前台 / 开机 / 运行时会再次对齐。
        if (suppressOpenWindow && next.windowOpen) {
            cancelAttendanceScheduling(appContext)
            return SeatAttendanceScheduleSync.Cancelled
        }
        val bootRetry = deferOpenWindowForBoot && next.windowOpen
        val exact = runCatching {
            if (bootRetry) {
                SeatAlarmPlanner.cancelAttendance(appContext)
                val retryAt = now.plusSeconds(3)
                RecentRunLogStore.append(appContext, "开机时座位到点任务窗口已开放，安排补跑：$retryAt")
                SeatAlarmPlanner.scheduleAttendanceBootRetry(appContext, retryAt, zoneId)
            } else {
                SeatAlarmPlanner.scheduleAttendanceNext(
                    context = appContext,
                    triggerAt = next.triggerAt,
                    zoneId = zoneId,
                    actionLabel = "${next.kind.label} ${next.date} ${next.seat} 号 ${next.windowStart.toLocalTime()}–${next.windowEnd.toLocalTime()}",
                )
            }
        }.getOrElse { error ->
            RecentRunLogStore.append(
                appContext,
                "座位到点任务闹钟排程失败：${error.javaClass.simpleName}",
            )
            false
        }
        runCatching { SeatAttendanceFallbackWorker.enqueue(appContext, now, zoneId, next) }
            .onFailure { error ->
                RecentRunLogStore.append(
                    appContext,
                    "座位到点兜底任务入队失败：${error.javaClass.simpleName}",
                )
            }
        return SeatAttendanceScheduleSync.Scheduled(next, exact, bootRetry)
    }

    fun cancelAttendanceScheduling(context: Context) {
        val appContext = context.applicationContext
        runCatching { SeatAlarmPlanner.cancelAttendance(appContext) }
        runCatching { SeatAttendanceFallbackWorker.cancel(appContext) }
    }

    /**
     * 回到前台 / 页面打开时的本地对齐：排下一次闹钟；
     * 若此刻正在 18:00–18:03 窗口内、未收口且服务没在跑，立刻拉起前台服务补跑。
     */
    suspend fun reconcileOnForeground(
        context: Context,
        now: LocalDateTime = LocalDateTime.now(SeatRules.SHANGHAI_ZONE),
        zoneId: ZoneId = SeatRules.SHANGHAI_ZONE,
    ) {
        val appContext = context.applicationContext
        val sync = syncSchedule(appContext, now, zoneId, syncAttendance = false)
        if (sync is SeatScheduleSync.Scheduled) {
            val decision = SeatSchedulePolicy.decideWake(
                enabled = true,
                now = now,
                running = isBookingRunning(),
                settled = isSettled(appContext, now),
            )
            if (decision == SeatSchedulePolicy.WakeDecision.StartNow) {
                startService(appContext, manual = false)
            }
        }
        reconcileAttendanceOnForeground(appContext, now, zoneId)
    }

    /**
     * 回到前台 / 页面打开时的到点任务对齐：
     * - 先按账本排下一次闹钟与兜底；
     * - 如果此刻有窗口已开放的动作或已过期未收口的签到 / 签退，直接拉起现有座位到点服务补跑，
     *   让核心 `advanceAttendance` 在检查点补记 MISSED / 高优提醒或执行到期动作。
     * 这里只做「读账本 → 排 / 取消 / 拉起」，不写规则、不写账本。
     */
    suspend fun reconcileAttendanceOnForeground(
        context: Context,
        now: LocalDateTime = LocalDateTime.now(SeatRules.SHANGHAI_ZONE),
        zoneId: ZoneId = SeatRules.SHANGHAI_ZONE,
    ) {
        val appContext = context.applicationContext
        val snapshot = attendanceSnapshot(appContext, now)
        if (snapshot.corrupted) {
            syncAttendanceSchedule(appContext, now, zoneId)
            return
        }
        val needs = SeatAttendancePlanner.needsAttention(snapshot.segments, snapshot.attendance, now)
        // 此刻可只读核验时让前台调用方等到回填，再刷新回执；不依赖退出页面或后台服务启动。
        // 先保留闹钟和 WorkManager，即使页面离开导致取消也有兜底。
        syncAttendanceSchedule(appContext, now, zoneId, deferOpenWindowForBoot = false)
        if (needs && !isAttendanceRunning()) {
            try {
                withContext(Dispatchers.IO) { automation(appContext).advanceAttendance(now, resumeBlocked = true) }
            } finally {
                syncAttendanceSchedule(appContext, LocalDateTime.now(zoneId), zoneId)
            }
        }
    }

    /**
     * 开机只做本地重排：不碰网络、不拉起前台服务。
     * 18:00 窗口内且目标日账本未收口时，排一条 3 秒后的精确补跑闹钟（2301）由接收器拉起服务。
     */
    suspend fun rescheduleOnBoot(
        context: Context,
        now: LocalDateTime = LocalDateTime.now(SeatRules.SHANGHAI_ZONE),
        zoneId: ZoneId = SeatRules.SHANGHAI_ZONE,
    ) {
        val appContext = context.applicationContext
        val sync = syncSchedule(appContext, now, zoneId, syncAttendance = false)
        if (sync is SeatScheduleSync.Scheduled &&
            SeatRules.isWithinBookingRetryWindow(now) &&
            !isSettled(appContext, now)
        ) {
            val retryAt = now.plusSeconds(3)
            runCatching { SeatAlarmPlanner.scheduleBootRetry(appContext, retryAt, zoneId) }
            RecentRunLogStore.append(
                appContext,
                "开机时处于 18:00 座位预约窗口且未收口，已安排补跑：$retryAt",
            )
        }
        // 开机只重排到点任务；窗口已开放时排 2303 补跑闹钟，不在开机广播里直接拉起服务。
        syncAttendanceSchedule(appContext, now, zoneId, deferOpenWindowForBoot = true)
    }

    fun startService(context: Context, manual: Boolean) {
        try {
            ProbeForegroundService.start(
                context = context.applicationContext,
                mode = SeatAlarmPlanner.MODE_SEAT_BOOKING,
                manual = manual,
            )
        } catch (error: Exception) {
            Log.w("SeatRuntime", "拉起座位预约前台服务失败：${error.javaClass.simpleName}")
            RecentRunLogStore.append(
                context.applicationContext,
                "拉起座位预约前台服务失败：${error.javaClass.simpleName}",
            )
        }
    }

    fun startAttendanceService(context: Context) {
        try {
            ProbeForegroundService.start(
                context = context.applicationContext,
                mode = SeatAlarmPlanner.MODE_SEAT_ATTENDANCE,
            )
        } catch (error: Exception) {
            Log.w("SeatRuntime", "拉起座位到点前台服务失败：${error.javaClass.simpleName}")
            RecentRunLogStore.append(
                context.applicationContext,
                "拉起座位到点前台服务失败：${error.javaClass.simpleName}",
            )
        }
    }

    /**
     * 前台服务内执行一轮自动预约：服务只负责壳层（通知 / 唤醒锁 / 进度），
     * 「规则、幂等、核验、账本、通知分类」全部在 `DefaultSeatAutomation.runBooking`。
     * 结束后无论结果如何都按当前偏好重排下一次 18:00 与兜底。
     */
    suspend fun runScheduledBooking(
        context: Context,
        manual: Boolean,
        onProgress: (String) -> Unit = {},
        clock: () -> LocalDateTime = { LocalDateTime.now(SeatRules.SHANGHAI_ZONE) },
        zoneId: ZoneId = SeatRules.SHANGHAI_ZONE,
        sleeper: suspend (Long) -> Unit = { delay(it) },
    ): SeatRunReport {
        val appContext = context.applicationContext
        val load = desk(appContext, clock).loadPreferences()
        val enabled = when (load) {
            is SeatPreferencesLoad.Corrupt ->
                return SeatRunReport(null, "座位偏好损坏：${load.reason}")
            SeatPreferencesLoad.Missing -> false
            is SeatPreferencesLoad.Loaded -> load.preferences.enabled
        }
        if (!enabled && !manual) {
            cancelScheduling(appContext)
            return SeatRunReport(null, "自动预约已关闭，忽略定时唤醒")
        }
        if (!manual) {
            val waitMs = SeatSchedulePolicy.waitUntilOpenMillis(clock())
            if (waitMs > 0L) {
                onProgress("图书馆座位：等待 18:00 开放预约…")
                sleeper(waitMs)
            }
        }
        val automation = automation(appContext, clock, sleeper)
        return try {
            val outcome = automation.runBooking(clock())
            SeatRunReport(outcome, describeOutcome(outcome))
        } finally {
            withContext(NonCancellable) {
                runCatching { syncSchedule(appContext, LocalDateTime.now(SeatRules.SHANGHAI_ZONE), zoneId) }
            }
        }
    }

    internal fun describeOutcome(outcome: BookingRunOutcome): String = when (outcome) {
        BookingRunOutcome.AlreadyRunning -> "已有预约提交正在进行，本次未重复提交"
        is BookingRunOutcome.Planned -> {
            val reserved = outcome.plan.segments.count { it.status == edu.swun.aci.seat.SegmentStatus.RESERVED }
            when {
                outcome.plan.segments.isNotEmpty() && outcome.plan.segments.all {
                    it.status == edu.swun.aci.seat.SegmentStatus.CANCELLED
                } -> "校方显示预约已取消（${outcome.date}）"
                reserved == 0 && outcome.plan.segments.any { it.status == edu.swun.aci.seat.SegmentStatus.RESERVED_UNVERIFIED ||
                    it.status == edu.swun.aci.seat.SegmentStatus.SUBMITTING } -> "预约结果待核验，请查看学习通，勿重复提交"
                reserved == 0 -> "没抢到座位（${outcome.date}）：全部时段未预约成功"
                reserved == outcome.plan.segments.size && outcome.plan.uncovered.isEmpty() ->
                    "已预约 ${outcome.plan.seat} 号 ${outcome.plan.segments.size} 段（${outcome.date}）"
                else -> "部分预约成功：成功 $reserved 段，其余见账本与通知"
            }
        }
        is BookingRunOutcome.Disabled -> "自动预约已关闭，未提交（${outcome.date}）"
        is BookingRunOutcome.NoSeat -> "没抢到座位（${outcome.date}）：${outcome.reason.message}"
        is BookingRunOutcome.NeedsHuman -> "需要人工处理：${outcome.reason}"
        is BookingRunOutcome.QueryFailed -> "查询余座失败（${outcome.date}）：${outcome.message}"
    }

    /**
     * 前台服务内执行一轮座位到点任务：只调用深模块 `SeatAutomation.advanceAttendance`，
     * 规则、窗口、连续组合并、核验与通知全部在 `:core-seat`；执行完按账本里的
     * 下一次动作（含 RetryLater 写入的 retryAt）重排下一次到点闹钟与兜底。
     */
    suspend fun runScheduledAttendance(
        context: Context,
        onProgress: (String) -> Unit = {},
        clock: () -> LocalDateTime = { LocalDateTime.now(SeatRules.SHANGHAI_ZONE) },
        zoneId: ZoneId = SeatRules.SHANGHAI_ZONE,
    ): SeatAttendanceRunReport {
        val appContext = context.applicationContext
        val automation = automation(appContext, clock)
        var outcome: AttendanceRunOutcome? = null
        return try {
            outcome = automation.advanceAttendance(clock())
            SeatAttendanceRunReport(outcome, describeAttendanceOutcome(outcome))
        } finally {
            withContext(NonCancellable) {
                runCatching {
                    syncAttendanceSchedule(
                        context = appContext,
                        now = clock(),
                        zoneId = zoneId,
                        suppressOpenWindow = outcome is AttendanceRunOutcome.Idle,
                    )
                }
            }
        }
    }

    internal fun describeAttendanceOutcome(outcome: AttendanceRunOutcome): String = when (outcome) {
        is AttendanceRunOutcome.Idle -> "到点任务：${outcome.reason}"
        is AttendanceRunOutcome.CheckedIn ->
            "已签到：${outcome.segment.seat} 号 ${outcome.segment.timeRangeText}"
        is AttendanceRunOutcome.CheckedOut ->
            "已签退：${outcome.segment.seat} 号 ${outcome.segment.timeRangeText}"
        is AttendanceRunOutcome.RetryLater ->
            "到点任务稍后重试（${outcome.retryAt}）：${outcome.reason}"
        is AttendanceRunOutcome.Unverified ->
            "${outcome.kind.label}待核验：${outcome.segment.seat} 号 ${outcome.segment.timeRangeText} · ${outcome.reason}"
        is AttendanceRunOutcome.Failed ->
            "${outcome.kind.label}失败：${outcome.segment.seat} 号 ${outcome.segment.timeRangeText} · ${outcome.reason}"
        is AttendanceRunOutcome.Missed ->
            "已错过${outcome.kind.label}：${outcome.segment.seat} 号 ${outcome.segment.timeRangeText} · ${outcome.reason}"
        is AttendanceRunOutcome.NeedsHuman -> "到点任务需要人工处理：${outcome.reason}"
    }
}

/**
 * 只读 HTTP 的真实传输适配器：`HttpURLConnection` GET，带 `CookieManager` 的会话 Cookie。
 *
 * 不跟随跨域重定向、不做任何写请求；失败返回状态码 0，由核心适配器转成传输失败分类。
 */
/** 只读 POST 传输：只用于 `room/info` 整房查询，带独立超星 Cookie，不跟随跨域重定向。 */
object AndroidSeatHttpPost : SeatHttpPost {
    override suspend fun post(url: String, formBody: String, cookieHeader: String?): SeatHttpResponse {
        val headers = buildMap {
            put("Accept", "application/json, text/plain, */*")
            if (!cookieHeader.isNullOrBlank()) put("Cookie", cookieHeader)
        }
        return AndroidSeatHttpTransport.execute(
            SeatHttpRequest(
                method = "POST",
                url = url,
                headers = headers,
                body = formBody,
                contentType = "application/x-www-form-urlencoded; charset=UTF-8",
            ),
        )
    }
}

object AndroidSeatHttpGet : SeatHttpGet {

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    override suspend fun get(url: String, cookieHeader: String?): SeatHttpResponse =
        withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/json, text/plain, */*")
                    setRequestProperty("User-Agent", USER_AGENT)
                    if (!cookieHeader.isNullOrBlank()) setRequestProperty("Cookie", cookieHeader)
                }
                val code = conn.responseCode
                val location = conn.getHeaderField("Location")
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                SeatHttpResponse(statusCode = code, body = body, location = location)
            } catch (c: CancellationException) {
                throw c
            } catch (_: IOException) {
                SeatHttpResponse(statusCode = 0)
            } catch (_: Exception) {
                SeatHttpResponse(statusCode = 0)
            } finally {
                conn?.disconnect()
            }
        }
}
