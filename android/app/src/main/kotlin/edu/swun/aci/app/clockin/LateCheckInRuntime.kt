package edu.swun.aci.app.clockin

import android.content.Context
import android.util.Log
import edu.swun.aci.clockin.ClockInConfig
import edu.swun.aci.clockin.ClockInOutcome
import edu.swun.aci.clockin.ClockInPlan
import edu.swun.aci.clockin.ClockInStore
import edu.swun.aci.clockin.ClockInUnavailable
import edu.swun.aci.clockin.DefaultLateCheckInDuty
import edu.swun.aci.clockin.LateCheckInDuty
import edu.swun.aci.signer.Clock
import edu.swun.aci.signer.RandomUnit
import edu.swun.aci.signer.RunLog
import edu.swun.aci.app.probe.ProbeForegroundService
import edu.swun.aci.app.web.RecentRunLogStore
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.random.Random

/**
 * 晚打卡运行时装配：存储、网关、通知、值守模块与闹钟的唯一组装点。
 *
 * 服务、开机接收器、设置页与详情弹层都从这里取，避免各入口各拼一套（那正是
 * 「一个入口忘了写 Attempting」的来源）。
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
        randomUnit = RandomUnit { Random.nextDouble() },
    )

    /**
     * 每天 / 手动刷新时对齐闹钟：查当天时段 → 排目标时刻 → 排明天的规划唤醒。
     *
     * 开关关闭时清掉晚打卡闹钟并返回 [SyncReport.Disabled]。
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
            LateCheckInAlarmPlanner.cancel(appContext)
            return SyncReport.Disabled
        }
        val gateway = AndroidClockInGateway(appContext)
        val duty = duty(appContext, gateway, store)
        return try {
            val plan = duty.plan(now.toLocalDate(), now)
            when (plan) {
                is ClockInPlan.Ready -> {
                    store.cacheWindow(plan.date, plan.window)
                    when {
                        plan.targetAt.isAfter(now) -> {
                            LateCheckInAlarmPlanner.scheduleTarget(
                                appContext,
                                plan.targetAt,
                                zoneId,
                            )
                            SyncReport.Scheduled(plan.targetAt)
                        }
                        plan.window.contains(now) && startNowIfDue -> {
                            startService(appContext, manual = false)
                            SyncReport.StartedNow
                        }
                        else -> {
                            // 计划时刻已过但还在窗内：补一次短延迟唤醒，而不是跳过今天。
                            if (plan.window.contains(now)) {
                                LateCheckInAlarmPlanner.scheduleRetry(
                                    appContext,
                                    now.plusMinutes(1),
                                    zoneId,
                                )
                            }
                            SyncReport.AwaitingWindow
                        }
                    }
                }
                is ClockInPlan.Unavailable -> {
                    if (plan.reason == ClockInUnavailable.WINDOW_NOT_PUBLISHED ||
                        plan.reason == ClockInUnavailable.UNKNOWN
                    ) {
                        val retryAt = now.plusMinutes(RETRY_MINUTES)
                        if (retryAt.toLocalTime().isBefore(LATEST_PLAN_TIME)) {
                            LateCheckInAlarmPlanner.scheduleRetry(appContext, retryAt, zoneId)
                        }
                    }
                    SyncReport.Unavailable(plan.reason)
                }
            }.also {
                LateCheckInAlarmPlanner.scheduleNextDailyPlan(appContext, now, zoneId)
            }
        } finally {
            gateway.release()
        }
    }

    /**
     * 执行一次晚打卡（自动或手动）。结果同时交给通知层；返回给调用方做界面收口。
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
            LateCheckInAlarmPlanner.cancel(appContext)
            return RunReport(null, null, "晚打卡已关闭，忽略定时唤醒")
        }
        val gateway = AndroidClockInGateway(appContext)
        val duty = duty(appContext, gateway, store)
        val notifier = AndroidClockInNotifier(appContext, store)
        return try {
            val plan = duty.plan(now.toLocalDate(), now)
            var outcome: ClockInOutcome? = null
            if (plan is ClockInPlan.Ready) {
                store.cacheWindow(plan.date, plan.window)
                when {
                    // 手动「立即打卡」不等随机延迟，但仍要过时段 / 状态 / 账本闸门。
                    manual && plan.window.contains(now) -> outcome = duty.run(plan)
                    // 规划唤醒（例如 20:30）只负责把目标时刻排上，不提前提交。
                    now.isBefore(plan.targetAt) -> {
                        LateCheckInAlarmPlanner.scheduleTarget(appContext, plan.targetAt, zoneId)
                    }
                    plan.window.contains(now) -> outcome = duty.run(plan)
                    else -> Unit
                }
                if (outcome != null) {
                    notifier.notifyOutcome(now.toLocalDate(), outcome, plan.point.name)
                }
            }
            if (config.enabled) {
                LateCheckInAlarmPlanner.scheduleNextDailyPlan(appContext, now, zoneId)
            }
            RunReport(plan, outcome, describe(plan, outcome))
        } finally {
            gateway.release()
        }
    }

    /**
     * 开机只做**本地**重排：不碰网络、不拉 WebView，只把明天的规划唤醒补上。
     *
     * Android 15 禁止 BOOT_COMPLETED 启动受限前台服务，也不该在开机时跑一轮页面会话。
     */
    suspend fun rescheduleOnBoot(context: Context, now: LocalDateTime, zoneId: ZoneId) {
        val appContext = context.applicationContext
        val config = runCatching { store(appContext).loadConfig() }.getOrDefault(ClockInConfig())
        if (!config.enabled) {
            LateCheckInAlarmPlanner.cancel(appContext)
            return
        }
        LateCheckInAlarmPlanner.scheduleNextDailyPlan(appContext, now, zoneId)
        Log.i(TAG, "开机重排晚打卡规划唤醒")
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

    private fun describe(plan: ClockInPlan, outcome: ClockInOutcome?): String = when {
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
        else -> "等待时段"
    }

    /** 规划唤醒的补查间隔：时段可能晚一点才下发。 */
    const val RETRY_MINUTES: Long = 20L

    /** 超过这个时刻就不再补查（避免半夜反复唤醒）。 */
    val LATEST_PLAN_TIME: java.time.LocalTime = java.time.LocalTime.of(23, 50)

    private const val TAG = "LateCheckInRuntime"

    sealed class SyncReport {
        data object Disabled : SyncReport()
        data class Scheduled(val targetAt: LocalDateTime) : SyncReport()
        data object StartedNow : SyncReport()
        data object AwaitingWindow : SyncReport()
        data class Unavailable(val reason: ClockInUnavailable) : SyncReport()
    }

    data class RunReport(
        val plan: ClockInPlan?,
        val outcome: ClockInOutcome?,
        val message: String,
    )
}
