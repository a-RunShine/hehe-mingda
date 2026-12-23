package edu.swun.aci.app.clockin

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import edu.swun.aci.app.web.RecentRunLogStore
import edu.swun.aci.clockin.ClockInConfig
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * 晚打卡 21:30 的 **WorkManager 兜底**。
 *
 * 真机（OnePlus Android 17）实测：单条 21:30 精确闹钟会被系统拦掉，21:35 早间同步
 * Worker 醒来时又只重排课表、不管晚打卡。这里把「21:30 附近没醒」的兜底交给
 * WorkManager：对齐到下一次 21:30 入队唯一任务，醒来时若仍在 21:30–23:50 且当日
 * 账本未 VERIFIED、也未在轮询，就复用 [LateCheckInRuntime.reconcileMissedWindow]
 * 立刻拉起晚打卡轮询；执行完顺手把次日 21:30 的兜底排上。
 *
 * 与晚打卡闹钟成对取消（[LateCheckInRuntime.cancelScheduling]）：关闭晚打卡开关时
 * 二者必须一起撤，绝不碰课堂值守；关闭课堂总开关也不撤销这个独立兜底。
 */
class LateCheckInFallbackWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val appContext = applicationContext
        val store = LateCheckInRuntime.store(appContext)
        val now = LocalDateTime.now()
        val zoneId = ZoneId.systemDefault()
        RecentRunLogStore.append(appContext, "晚打卡兜底任务开始（WorkManager）")

        val config = runCatching { store.loadConfig() }.getOrDefault(ClockInConfig())
        if (!config.enabled) {
            LateCheckInAlarmPlanner.cancel(appContext)
            RecentRunLogStore.append(appContext, "晚打卡兜底：开关已关闭，不再排下一次")
            return Result.success()
        }

        var started = false
        try {
            started = LateCheckInRuntime.reconcileMissedWindow(appContext, now, zoneId)
            return Result.success()
        } finally {
            // 无论这次是补拉了轮询、已收工还是窗外被延迟唤醒，都把下一次 21:30 排上，
            // 否则明天没有任何东西再叫醒兜底任务。
            enqueueNext(appContext, now, zoneId)
            RecentRunLogStore.append(
                appContext,
                if (started) {
                    "晚打卡兜底：窗内未收工，已拉起晚打卡轮询并排定下一次 21:30"
                } else {
                    "晚打卡兜底：当前无需补拉，已排定下一次 21:30"
                },
            )
        }
    }

    companion object {
        /** 唯一任务名：去重靠它，改名等于允许排队多份兜底。 */
        const val UNIQUE_WORK_NAME: String = LateCheckInFallbackPolicy.UNIQUE_WORK_NAME

        /** 外部对齐（开关开启 / 同步排程 / 开机恢复）：替换为对齐下一次 21:30 的唯一任务。 */
        fun enqueue(context: Context, now: LocalDateTime, zoneId: ZoneId) {
            enqueueWith(context, now, zoneId, ExistingWorkPolicy.REPLACE)
        }

        /** 关闭晚打卡开关时撤销尚未执行的兜底任务。 */
        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(UNIQUE_WORK_NAME)
        }

        /**
         * Worker 自己执行完后排下一次。
         *
         * 用 REPLACE 而不是 KEEP：当前任务在 doWork 返回前仍算未完成，KEEP 会把新的
         * 请求当成重复直接丢掉，明天就断档；REPLACE 会以新任务接替旧任务。
         */
        private fun enqueueNext(context: Context, now: LocalDateTime, zoneId: ZoneId) {
            runCatching { enqueueWith(context, now, zoneId, ExistingWorkPolicy.REPLACE) }
                .onFailure { error ->
                    RecentRunLogStore.append(
                        context,
                        "晚打卡兜底：排下一次 21:30 失败（${error.javaClass.simpleName}）",
                    )
                }
        }

        private fun enqueueWith(
            context: Context,
            now: LocalDateTime,
            zoneId: ZoneId,
            policy: ExistingWorkPolicy,
        ) {
            val request = OneTimeWorkRequestBuilder<LateCheckInFallbackWorker>()
                .setInitialDelay(
                    LateCheckInFallbackPolicy.fallbackDelayMillis(now, zoneId),
                    TimeUnit.MILLISECONDS,
                )
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, policy, request)
        }
    }
}

/** 晚打卡 WorkManager 兜底排程 / 成对取消 / 窗内漏响补拉的纯决策（不依赖 Android，可 JVM 单测）。 */
internal object LateCheckInFallbackPolicy {

    const val UNIQUE_WORK_NAME: String = "swun-aci-late-clockin-fallback"

    /** Worker 醒来后该做什么：关闭 / 只排下次 / 立刻补拉轮询。 */
    enum class WakeDecision {
        Disabled,
        ScheduleNext,
        StartPolling,
    }

    /**
     * 21:30–23:50 窗口内、开关开启、当日账本未 VERIFIED 且当前没有晚打卡轮询时，
     * 才拉起轮询；其余情况只排下一次 21:30。
     */
    fun decideWake(
        enabled: Boolean,
        now: LocalDateTime,
        doneToday: Boolean,
        pollingActive: Boolean,
    ): WakeDecision = when {
        !enabled -> WakeDecision.Disabled
        !LateCheckInAlarmPlanner.isInPollingWindow(now.toLocalTime()) ->
            WakeDecision.ScheduleNext
        doneToday -> WakeDecision.ScheduleNext
        pollingActive -> WakeDecision.ScheduleNext
        else -> WakeDecision.StartPolling
    }

    /** 兜底任务对齐的目标：下一次 21:30。 */
    fun nextFallbackAt(now: LocalDateTime): LocalDateTime =
        LateCheckInAlarmPlanner.nextFixedStartAt(now)

    /** 到下一次 21:30 的初始延迟（毫秒）。 */
    fun fallbackDelayMillis(now: LocalDateTime, zoneId: ZoneId): Long {
        val target = nextFallbackAt(now)
        val delay = target.atZone(zoneId).toInstant().toEpochMilli() -
            now.atZone(zoneId).toInstant().toEpochMilli()
        return delay.coerceAtLeast(0L)
    }

    /** 一次开关切换要落地的排程动作：开启同时排闹钟+兜底，关闭同时撤闹钟+兜底。 */
    data class SchedulingPlan(
        val scheduleFixedAlarm: Boolean,
        val enqueueFallbackWork: Boolean,
        val cancelFixedAlarm: Boolean,
        val cancelFallbackWork: Boolean,
    )

    fun planScheduling(enabled: Boolean): SchedulingPlan =
        if (enabled) {
            SchedulingPlan(
                scheduleFixedAlarm = true,
                enqueueFallbackWork = true,
                cancelFixedAlarm = false,
                cancelFallbackWork = false,
            )
        } else {
            SchedulingPlan(
                scheduleFixedAlarm = false,
                enqueueFallbackWork = false,
                cancelFixedAlarm = true,
                cancelFallbackWork = true,
            )
        }
}
