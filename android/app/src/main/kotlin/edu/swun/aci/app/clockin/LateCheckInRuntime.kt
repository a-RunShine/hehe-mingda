package edu.swun.aci.app.clockin

import android.content.Context
import android.util.Log
import edu.swun.aci.clockin.ClockInConfig
import edu.swun.aci.clockin.ClockInLedgerCorrupt
import edu.swun.aci.clockin.ClockInLedgerEntry
import edu.swun.aci.clockin.ClockInOutcome
import edu.swun.aci.clockin.ClockInPhase
import edu.swun.aci.clockin.ClockInPlan
import edu.swun.aci.clockin.ClockInPoint
import edu.swun.aci.clockin.ClockInStore
import edu.swun.aci.clockin.ClockInUnavailable
import edu.swun.aci.clockin.ClockInWindow
import edu.swun.aci.clockin.DefaultLateCheckInDuty
import edu.swun.aci.clockin.LateCheckInDuty
import edu.swun.aci.clockin.LateCheckInPollingSession
import edu.swun.aci.clockin.LateCheckInSchedule
import edu.swun.aci.clockin.home.ClockInFacts
import edu.swun.aci.clockin.home.ClockInStatus
import edu.swun.aci.clockin.home.ClockInStatusMapper
import edu.swun.aci.signer.Clock
import edu.swun.aci.signer.RunLog
import edu.swun.aci.signer.Sleeper
import edu.swun.aci.app.probe.ProbeForegroundService
import edu.swun.aci.app.probe.ServiceRuntimeLogic
import edu.swun.aci.app.web.RecentRunLogStore
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.delay

/**
 * 晚打卡运行时装配：存储、网关、通知、值守模块与闹钟的唯一组装点。
 *
 * 服务、开机接收器、设置页与详情弹层都从这里取，避免各入口各拼一套（那正是
 * 「一个入口忘了写 Attempting」的来源）。
 *
 * 调度只有一条固定闹钟（每天 21:30，ADR-0018）：[syncSchedule] 负责「排下一次
 * 21:30」；21:30～23:50 之间开开关或开机未收工则立刻拉起前台轮询。
 */
object LateCheckInRuntime {

    fun store(context: Context): ClockInPreferencesStore = ClockInPreferencesStore(context)

    fun duty(
        context: Context,
        gateway: AndroidClockInGateway,
        store: ClockInStore,
    ): LateCheckInDuty = DefaultLateCheckInDuty(
        gateway = gateway,
        store = store,
        clock = Clock.system(),
        runLog = RunLog { text -> RecentRunLogStore.append(context, text) },
    )

    /**
     * 统一切换晚打卡自动值守开关（首页半卡与详情弹层共用）。
     *
     * 关闭时先撤闹钟、停正在运行的晚打卡前台服务（绝不动课堂值守），再落配置；
     * 开启时落配置并按当前时刻排定下一次 21:30（已在 21:30–23:50 内则立刻拉起轮询）。
     */
    suspend fun setAutoDutyEnabled(
        context: Context,
        enabled: Boolean,
        now: LocalDateTime = LocalDateTime.now(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): SyncReport {
        val appContext = context.applicationContext
        val store = store(appContext)
        val config = runCatching { store.loadConfig() }.getOrDefault(ClockInConfig())
        if (!enabled) {
            cancelScheduling(appContext)
            runCatching { ProbeForegroundService.stopLateClockIn(appContext) }
            store.saveConfig(config.copy(enabled = false))
            return SyncReport.Disabled
        }
        store.saveConfig(config.copy(enabled = true))
        return syncSchedule(
            context = appContext,
            now = now,
            zoneId = zoneId,
            startNowIfDue = true,
        )
    }

    /**
     * 晚打卡排程的**唯一成对取消入口**：闹钟与 WorkManager 兜底一起撤。
     *
     * 只碰晚打卡自己的排程，绝不动课堂值守；反过来课堂总开关的
     * [edu.swun.aci.app.probe.RuntimeNotifications.disableAutoDutyScheduling]
     * 也不会撤销晚打卡兜底任务。
     */
    fun cancelScheduling(context: Context) {
        val appContext = context.applicationContext
        runCatching { LateCheckInAlarmPlanner.cancel(appContext) }
        runCatching { LateCheckInFallbackWorker.cancel(appContext) }
    }

    /**
     * 查当天晚打卡计划，并在拿到有效时段时自动写进本地缓存。
     *
     * 所有需要调 `duty.plan()` 的入口（手动打卡、后台轮询、详情刷新）都走这里，
     * 保证首页永远能读到最新的今日时段，不会因为某个入口漏调 `cacheWindow` 而失步。
     */
    suspend fun planAndCache(
        context: Context,
        today: LocalDate = LocalDate.now(),
        now: LocalDateTime = LocalDateTime.now(),
    ): ClockInPlan {
        val appContext = context.applicationContext
        val store = store(appContext)
        val gateway = AndroidClockInGateway(appContext)
        val duty = duty(appContext, gateway, store)
        return try {
            planAndCache(duty, store, today, now)
        } finally {
            gateway.release()
        }
    }

    private suspend fun planAndCache(
        duty: LateCheckInDuty,
        store: ClockInPreferencesStore,
        today: LocalDate,
        now: LocalDateTime,
    ): ClockInPlan {
        val plan = duty.plan(today, now)
        if (plan is ClockInPlan.Ready) {
            store.cacheWindow(plan.date, plan.window)
        }
        return plan
    }

    /**
     * 读取首页晚打卡半卡所需的全部本地事实（不发网络请求）。
     *
     * 把账本损坏、缓存时段、五态映射和前台轮询态收在这一层，Activity 不再直接操作存储细节。
     */
    suspend fun loadHomeFacts(
        context: Context,
        today: LocalDate = LocalDate.now(),
        now: LocalDateTime = LocalDateTime.now(),
    ): ClockInFacts {
        val store = store(context.applicationContext)
        val config = runCatching { store.loadConfig() }.getOrDefault(ClockInConfig())
        var ledgerCorrupt = false
        val ledger = try {
            store.loadLedger(today)
        } catch (_: ClockInLedgerCorrupt) {
            ledgerCorrupt = true
            null
        }
        val window = runCatching { store.cachedWindow(today) }.getOrNull()
        val point = runCatching { store.loadPoint() }.getOrNull() ?: ClockInPoint.DEFAULT
        val pollingActive = ProbeForegroundService.activeServiceMode ==
            LateCheckInAlarmPlanner.MODE_LATE_CLOCK_IN
        return buildHomeFacts(
            config = config,
            ledger = ledger,
            ledgerCorrupt = ledgerCorrupt,
            window = window,
            point = point,
            pollingActive = pollingActive,
            today = today,
            now = now,
        )
    }

    /** 纯投影拼装：供 [loadHomeFacts] 与 JVM 单测共用，不依赖 Android Context。 */
    internal fun buildHomeFacts(
        config: ClockInConfig,
        ledger: ClockInLedgerEntry?,
        ledgerCorrupt: Boolean,
        window: ClockInWindow?,
        point: ClockInPoint,
        pollingActive: Boolean,
        today: LocalDate,
        now: LocalDateTime,
    ): ClockInFacts {
        val plan = window?.let {
            ClockInPlan.Ready(
                date = today,
                window = it,
                targetAt = LocalDateTime.of(today, it.start),
                point = point,
            )
        }
        val status = if (ledgerCorrupt) {
            ClockInStatus.VERIFY_REQUIRED
        } else {
            ClockInStatusMapper.of(
                ledger = ledger,
                plan = plan,
                now = now,
            )
        }
        return ClockInFacts(
            enabled = config.enabled,
            status = status,
            windowStart = window?.start,
            windowEnd = window?.end,
            remaining = window?.let {
                Duration.between(now, LocalDateTime.of(today, it.end))
                    .takeIf { left -> !left.isNegative && !left.isZero }
            },
            doneAt = ledger?.verifiedAt?.toLocalTime() ?: ledger?.attemptAt?.toLocalTime(),
            pollingActive = pollingActive,
            detail = when {
                ledgerCorrupt -> "本地账本损坏 · 去核对"
                else -> when (ledger?.phase) {
                    ClockInPhase.SUBMITTED,
                    ClockInPhase.ATTEMPTING,
                    -> "已提交，待核对 · 查看详情"
                    ClockInPhase.FAILED -> "没有完成 · 查看详情"
                    else -> null
                }
            },
        )
    }

    /**
     * 每天 / 开关切换 / 手动刷新时对齐闹钟：排下一次 21:30；窗口内且允许立刻启动时拉起服务。
     *
     * 开关关闭时清掉晚打卡闹钟并返回 [SyncReport.Disabled]。只碰晚打卡自己的三条闹钟，
     * 绝不动课堂值守的排程（反之亦然，见 `stopLateClockInNow`）。
     */
    suspend fun syncSchedule(
        context: Context,
        now: LocalDateTime,
        zoneId: ZoneId,
        startNowIfDue: Boolean,
    ): SyncReport {
        val appContext = context.applicationContext
        val store = store(appContext)
        val config = runCatching { store.loadConfig() }.getOrDefault(ClockInConfig())
        if (!config.enabled) {
            cancelScheduling(appContext)
            return SyncReport.Disabled
        }
        val next = LateCheckInAlarmPlanner.nextFixedStartAt(now)
        val exactAlarmGranted = LateCheckInAlarmPlanner.scheduleFixedStart(appContext, next, zoneId)
        enqueueFallback(appContext, now, zoneId)
        if (startNowIfDue && ServiceRuntimeLogic.shouldStartLateClockInNow(config.enabled, now)) {
            startService(appContext, manual = false)
            return SyncReport.StartedNow(exactAlarmGranted = exactAlarmGranted)
        }
        return SyncReport.Scheduled(next, exactAlarmGranted = exactAlarmGranted)
    }

    /**
     * 回到前台时的晚打卡兜底对齐：
     * 已开启自动值守、当前处于 21:30–23:50 轮询窗口、今天未核验完成且后台未在轮询时，
     * 补排下一次 21:30 并立即拉起前台轮询（兜住精确闹钟被系统延迟或漏触发）。
     */
    suspend fun reconcileOnForeground(
        context: Context,
        now: LocalDateTime = LocalDateTime.now(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ) {
        val appContext = context.applicationContext
        val store = store(appContext)
        val config = runCatching { store.loadConfig() }.getOrDefault(ClockInConfig())
        if (!config.enabled) return
        val doneToday = runCatching {
            store.loadLedger(now.toLocalDate())?.phase == ClockInPhase.VERIFIED
        }.getOrDefault(false)
        val pollingActive = ProbeForegroundService.activeServiceMode ==
            LateCheckInAlarmPlanner.MODE_LATE_CLOCK_IN
        when (
            LateCheckInFallbackPolicy.decideWake(
                enabled = true,
                now = now,
                doneToday = doneToday,
                pollingActive = pollingActive,
            )
        ) {
            LateCheckInFallbackPolicy.WakeDecision.StartPolling -> syncSchedule(
                context = appContext,
                now = now,
                zoneId = zoneId,
                startNowIfDue = true,
            )
            LateCheckInFallbackPolicy.WakeDecision.ScheduleNext ->
                // 窗外 / 已收工 / 正在轮询：只保底兜底任务在队，不额外拉服务。
                enqueueFallback(appContext, now, zoneId)
            LateCheckInFallbackPolicy.WakeDecision.Disabled -> Unit
        }
    }

    /**
     * WorkManager 兜底 / 早间同步 Worker 共用的「21:30–23:50 漏响补拉」入口。
     *
     * 开关开启且窗内、当日账本未 VERIFIED、当前没有晚打卡轮询时，先对齐下一次
     * 21:30 闹钟，再立刻拉起晚打卡轮询；其余情况只对齐闹钟不改轮询状态。
     * 不在这里入队兜底任务：Worker 自己执行时替换同名任务会打断当前任务，
     * 下一次兜底由调用方（Worker）负责排。
     *
     * @return true = 已拉起晚打卡轮询
     */
    suspend fun reconcileMissedWindow(
        context: Context,
        now: LocalDateTime,
        zoneId: ZoneId,
    ): Boolean {
        val appContext = context.applicationContext
        val store = store(appContext)
        val config = runCatching { store.loadConfig() }.getOrDefault(ClockInConfig())
        if (!config.enabled) return false
        val doneToday = runCatching {
            store.loadLedger(now.toLocalDate())?.phase == ClockInPhase.VERIFIED
        }.getOrDefault(false)
        val pollingActive = ProbeForegroundService.activeServiceMode ==
            LateCheckInAlarmPlanner.MODE_LATE_CLOCK_IN
        val decision = LateCheckInFallbackPolicy.decideWake(
            enabled = config.enabled,
            now = now,
            doneToday = doneToday,
            pollingActive = pollingActive,
        )
        if (decision == LateCheckInFallbackPolicy.WakeDecision.Disabled) return false
        runCatching {
            LateCheckInAlarmPlanner.scheduleFixedStart(
                appContext,
                LateCheckInAlarmPlanner.nextFixedStartAt(now),
                zoneId,
            )
        }
        if (decision != LateCheckInFallbackPolicy.WakeDecision.StartPolling) return false
        RecentRunLogStore.append(
            appContext,
            "晚打卡漏响补拉：窗内未收工且未轮询，立刻拉起晚打卡轮询",
        )
        startService(appContext, manual = false)
        return true
    }

    /**
     * 执行一次晚打卡（自动首轮或手动「立即打卡」）。结果同时交给通知层。
     *
     * 手动与自动共用同一账本与前置核验规则：传输失败后允许再次手动提交，
     * 由核心账本保证「先核验再补提」。
     */
    suspend fun run(
        context: Context,
        now: LocalDateTime,
        zoneId: ZoneId,
        manual: Boolean,
    ): RunReport {
        val appContext = context.applicationContext
        val store = store(appContext)
        val config = runCatching { store.loadConfig() }.getOrDefault(ClockInConfig())
        if (!config.enabled && !manual) {
            cancelScheduling(appContext)
            return RunReport(null, null, "晚打卡已关闭，忽略定时唤醒")
        }
        val gateway = AndroidClockInGateway(appContext)
        val duty = duty(appContext, gateway, store)
        val notifier = AndroidClockInNotifier(appContext, store)
        return try {
            val plan = planAndCache(duty, store, now.toLocalDate(), now)
            var outcome: ClockInOutcome? = null
            if (plan is ClockInPlan.Ready) {
                // 手动「立即打卡」不等 21:30，但仍要过时段 / 状态 / 账本闸门；
                // 自动首轮只在窗内提交，窗外等轮询会话的下一轮。
                if (plan.window.contains(now)) {
                    outcome = duty.run(plan)
                }
                if (outcome != null) {
                    notifier.notifyOutcome(now.toLocalDate(), outcome, plan.point.name)
                }
            }
            if (config.enabled) {
                LateCheckInAlarmPlanner.scheduleFixedStart(
                    appContext,
                    LateCheckInAlarmPlanner.nextFixedStartAt(now),
                    zoneId,
                )
                enqueueFallback(appContext, now, zoneId)
            }
            RunReport(plan, outcome, describe(plan, outcome))
        } finally {
            gateway.release()
        }
    }

    /**
     * 前台服务内的完整轮询：每 1 分钟一轮，直到收工或到达截止时刻后退出。
     *
     * 截止时刻优先用本次规划到的当天时段结束；规划不到时用缓存时段；都没有时按
     * 23:50 兜底。退出后排好下一次 21:30，服务即可干净收口。
     *
     * @param onProgress 每轮开始时的进度回调（服务层据此刷新前台通知）。
     */
    suspend fun runPolling(
        context: Context,
        manual: Boolean,
        onProgress: (String) -> Unit = {},
    ): RunReport {
        val appContext = context.applicationContext
        val store = store(appContext)
        val config = runCatching { store.loadConfig() }.getOrDefault(ClockInConfig())
        val now = Clock.system().currentLocalDateTime()
        if (!config.enabled && !manual) {
            cancelScheduling(appContext)
            return RunReport(null, null, "晚打卡已关闭，忽略定时唤醒")
        }
        val gateway = AndroidClockInGateway(appContext)
        val duty = duty(appContext, gateway, store)
        val notifier = AndroidClockInNotifier(appContext, store)
        return try {
            val today = now.toLocalDate()
            // 开始轮询前先把下一次 21:30 预排好：轮询中途被系统杀掉或异常中断时，
            // 明天仍有一条闹钟，不会从此永久失约。
            scheduleNextFixedStartIfEnabled(
                context = appContext,
                enabled = config.enabled,
                now = now,
                zoneId = ZoneId.systemDefault(),
            )
            val initialPlan = runCatching { planAndCache(duty, store, today, now) }.getOrNull()
            val window = (initialPlan as? ClockInPlan.Ready)?.window
                ?: runCatching { store.cachedWindow(today) }.getOrNull()
            val deadline = LateCheckInSchedule.resolveDeadline(window, today)
        onProgress("晚打卡进行中…")
            RecentRunLogStore.append(appContext, "晚打卡轮询开始（截止 $deadline）")
            val session = LateCheckInPollingSession(
                duty = duty,
                clock = Clock.system(),
                sleeper = Sleeper { millis -> delay(millis) },
                runLog = RunLog { text -> RecentRunLogStore.append(appContext, text) },
            )
            // 首轮复用刚查到的计划，避免 21:30 准点唤醒后重复查一遍时段与状态。
            val result = session.runPolling(today, deadline, initialPlan = initialPlan)
            val pointName = runCatching { store.loadPoint()?.name }.getOrNull().orEmpty()
            notifier.notifyOutcome(today, result.outcome, pointName)
            val doneAt = Clock.system().currentLocalDateTime()
            RecentRunLogStore.append(
                appContext,
                "晚打卡轮询收口（${result.rounds} 轮）：${describe(null, result.outcome)}",
            )
            RunReport(null, result.outcome, describe(null, result.outcome) + "（${result.rounds} 轮，止于 ${doneAt.toLocalTime()}）")
        } finally {
            // 正常收口或被中断都重排一次；前提是用户此刻仍开启自动值守。
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                val stillEnabled = runCatching { store.loadConfig().enabled }.getOrDefault(false)
                scheduleNextFixedStartIfEnabled(
                    context = appContext,
                    enabled = stillEnabled,
                    now = Clock.system().currentLocalDateTime(),
                    zoneId = ZoneId.systemDefault(),
                )
            }
            gateway.release()
        }
    }

    /**
     * 开机只做**本地**重排：不碰网络、不拉 WebView。
     *
     * 21:30～23:50 之间且当天未收工 → 1 分钟后拉起轮询补打；其余只排下一次 21:30。
     * Android 15 禁止 BOOT_COMPLETED 启动受限前台服务，补打走一条精确闹钟。
     */
    suspend fun rescheduleOnBoot(context: Context, now: LocalDateTime, zoneId: ZoneId) {
        val appContext = context.applicationContext
        val store = store(appContext)
        val config = runCatching { store.loadConfig() }.getOrDefault(ClockInConfig())
        if (!config.enabled) {
            cancelScheduling(appContext)
            return
        }
        val today = now.toLocalDate()
        // 本地账本已收口（VERIFIED）= 当天已打完：只排明天 21:30。
        val doneToday = runCatching {
            store.loadLedger(today)?.phase == edu.swun.aci.clockin.ClockInPhase.VERIFIED
        }.getOrDefault(false)
        when (ServiceRuntimeLogic.decideLateClockInBoot(config.enabled, now, doneToday)) {
            ServiceRuntimeLogic.LateClockInBootAction.Skip -> {
                cancelScheduling(appContext)
            }
            ServiceRuntimeLogic.LateClockInBootAction.BootRetry -> {
                LateCheckInAlarmPlanner.scheduleBootRetry(appContext, now.plusMinutes(1), zoneId)
                // 补打闹钟只负责一分钟后拉起轮询；同时预排下一次 21:30，
                // 免得补打之后进程被杀，明晚从此失约。
                LateCheckInAlarmPlanner.scheduleFixedStart(
                    appContext,
                    LateCheckInAlarmPlanner.nextFixedStartAt(now),
                    zoneId,
                )
                Log.i(TAG, "开机重排晚打卡：窗内未收工，1 分钟后补打")
                enqueueFallback(appContext, now, zoneId)
            }
            ServiceRuntimeLogic.LateClockInBootAction.ScheduleNext -> {
                LateCheckInAlarmPlanner.scheduleFixedStart(
                    appContext,
                    LateCheckInAlarmPlanner.nextFixedStartAt(now),
                    zoneId,
                )
                enqueueFallback(appContext, now, zoneId)
                Log.i(TAG, "开机重排晚打卡：排下一次 21:30")
            }
        }
    }

    private fun startService(context: Context, manual: Boolean) {
        try {
            ProbeForegroundService.start(
                context = context,
                mode = LateCheckInAlarmPlanner.MODE_LATE_CLOCK_IN,
                manual = manual,
            )
        } catch (error: Exception) {
            Log.w(TAG, "拉起晚打卡前台服务失败：${error.javaClass.simpleName}")
            RecentRunLogStore.append(
                context,
                "拉起晚打卡前台服务失败：" + error.javaClass.simpleName,
            )
        }
    }

    private fun scheduleNextFixedStartIfEnabled(
        context: Context,
        enabled: Boolean,
        now: LocalDateTime,
        zoneId: ZoneId,
    ) {
        val next = LateCheckInAlarmPolicy.nextFixedStart(enabled, now) ?: return
        runCatching { LateCheckInAlarmPlanner.scheduleFixedStart(context, next, zoneId) }
        enqueueFallback(context, now, zoneId)
    }

    /** 入队唯一的 WorkManager 21:30 兜底任务（失败只留痕，不打断主流程）。 */
    private fun enqueueFallback(context: Context, now: LocalDateTime, zoneId: ZoneId) {
        runCatching { LateCheckInFallbackWorker.enqueue(context, now, zoneId) }
            .onFailure { error ->
                RecentRunLogStore.append(
                    context,
                    "晚打卡兜底任务入队失败：${error.javaClass.simpleName}",
                )
            }
    }

    private fun describe(plan: ClockInPlan?, outcome: ClockInOutcome?): String = when {
        outcome != null -> when (outcome) {
            is ClockInOutcome.Submitted -> "已提交并核验"
            is ClockInOutcome.SubmittedUnverified -> "已提交，待核对"
            is ClockInOutcome.NeedsHuman -> "需要人工处理"
            is ClockInOutcome.Failed -> "没有完成"
            ClockInOutcome.NotNeeded -> "今天不用打"
            ClockInOutcome.AlreadyDone -> "今天已经打过"
            ClockInOutcome.OutsideWindow -> "不在时段内"
            ClockInOutcome.OutsideFence -> "提交点不在围栏内"
        }
        plan is ClockInPlan.Unavailable -> when (plan.reason) {
            ClockInUnavailable.NOT_NEEDED -> "今天不用打"
            ClockInUnavailable.ALREADY_DONE -> "今天已经打过"
            ClockInUnavailable.WINDOW_NOT_PUBLISHED -> "时段未取到"
            ClockInUnavailable.WINDOW_ABSENT -> "今日无晚打卡时段"
            ClockInUnavailable.WINDOW_CLOSED -> "已过时段"
            ClockInUnavailable.SESSION_UNAVAILABLE -> "会话不可用"
            ClockInUnavailable.UNKNOWN -> "状态未知"
        }
        else -> "等待 21:30 开始打卡"
    }

    private const val TAG = "LateCheckInRuntime"

    sealed class SyncReport {
        data object Disabled : SyncReport()
        data class Scheduled(
            val nextStartAt: LocalDateTime,
            /** false = 系统未授精确闹钟权限，已降级为不精确闹钟，可能延迟。 */
            val exactAlarmGranted: Boolean = true,
        ) : SyncReport()
        data class StartedNow(
            val exactAlarmGranted: Boolean = true,
        ) : SyncReport()
        data class Unavailable(val reason: ClockInUnavailable) : SyncReport()
    }

    data class RunReport(
        val plan: ClockInPlan?,
        val outcome: ClockInOutcome?,
        val message: String,
    )
}

/** 晚打卡闹钟排程的纯逻辑：把「该不该排、排哪一刻」从 Android Context 中拆出来，便于 JVM 单测。 */
internal object LateCheckInAlarmPolicy {
    /** 轮询开始前 / 收口时预排的下一次固定唤醒；关闭自动值守时返回 null。 */
    fun nextFixedStart(enabled: Boolean, now: LocalDateTime): LocalDateTime? =
        if (enabled) LateCheckInAlarmPlanner.nextFixedStartAt(now) else null
}
