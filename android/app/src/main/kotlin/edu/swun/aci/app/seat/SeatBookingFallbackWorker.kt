package edu.swun.aci.app.seat

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import edu.swun.aci.app.web.RecentRunLogStore
import edu.swun.aci.seat.SeatPreferencesLoad
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * 座位预约的 WorkManager 兜底（仿晚打卡）：
 * 对齐到下一次 18:01 入队唯一任务；醒来时若开关开启、仍在 18:00–18:03 窗口、
 * 当日目标账本未收口且服务不在跑，就拉起座位预约前台服务补跑（账本幂等保证安全）。
 * 执行完顺手排下一次 18:01 与 18:00 精确闹钟。
 */
class SeatBookingFallbackWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val appContext = applicationContext
        val now = LocalDateTime.now(edu.swun.aci.seat.SeatRules.SHANGHAI_ZONE)
        val zoneId = edu.swun.aci.seat.SeatRules.SHANGHAI_ZONE
        RecentRunLogStore.append(appContext, "座位预约兜底任务开始（WorkManager）")
        val load = runCatching {
            SeatRuntime.desk(appContext, { now }).loadPreferences()
        }.getOrNull()
        val enabled = load is SeatPreferencesLoad.Loaded && load.preferences.enabled
        val decision = SeatSchedulePolicy.decideWake(
            enabled = enabled,
            now = now,
            running = SeatRuntime.isBookingRunning(),
            settled = SeatRuntime.isSettled(appContext, now),
        )
        return try {
            when (decision) {
                SeatSchedulePolicy.WakeDecision.Disabled -> {
                    SeatRuntime.cancelScheduling(appContext)
                    RecentRunLogStore.append(appContext, "座位预约兜底：开关已关闭或偏好损坏，不再排下一次")
                }
                SeatSchedulePolicy.WakeDecision.StartNow -> {
                    SeatRuntime.startService(appContext, manual = false)
                    RecentRunLogStore.append(appContext, "座位预约兜底：18:00 窗口内尚未收口，拉起前台服务补跑")
                }
                SeatSchedulePolicy.WakeDecision.ScheduleNext -> {
                    RecentRunLogStore.append(appContext, "座位预约兜底：当前无需补跑")
                }
            }
            Result.success()
        } finally {
            if (decision != SeatSchedulePolicy.WakeDecision.Disabled) {
                runCatching { SeatRuntime.syncSchedule(appContext, LocalDateTime.now(edu.swun.aci.seat.SeatRules.SHANGHAI_ZONE), zoneId) }
            }
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME: String = "swun-aci-seat-booking-fallback"

        fun enqueue(context: Context, now: LocalDateTime, zoneId: ZoneId) {
            val request = OneTimeWorkRequestBuilder<SeatBookingFallbackWorker>()
                .setInitialDelay(
                    SeatSchedulePolicy.fallbackDelayMillis(now, zoneId),
                    TimeUnit.MILLISECONDS,
                )
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(UNIQUE_WORK_NAME)
        }
    }
}
