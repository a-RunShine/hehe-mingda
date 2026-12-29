package edu.swun.aci.app.seat

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import edu.swun.aci.app.web.RecentRunLogStore
import edu.swun.aci.seat.SeatAttendanceAction
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * 座位到点任务（签到 / 签退）的 WorkManager 兜底（仿 18:00 预约兜底）。
 *
 * 对齐到下一次到点动作触发后 1 分钟入队唯一任务；醒来时重读账本算出下一次动作：
 * 没有动作→取消；窗口已开放且到点服务没在跑→拉起 `ProbeForegroundService` 的座位签到模式；
 * 其余只重排。执行完重新对齐闹钟与兜底任务。
 */
class SeatAttendanceFallbackWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val appContext = applicationContext
        val now = LocalDateTime.now(edu.swun.aci.seat.SeatRules.SHANGHAI_ZONE)
        val zoneId = edu.swun.aci.seat.SeatRules.SHANGHAI_ZONE
        RecentRunLogStore.append(appContext, "座位到点兜底任务开始（WorkManager）")
        val snapshot = SeatRuntime.attendanceSnapshot(appContext, now)
        val next: SeatAttendanceAction? = if (snapshot.corrupted) {
            null
        } else {
            edu.swun.aci.seat.SeatAttendancePlanner.nextAction(
                snapshot.segments,
                snapshot.attendance,
                now,
            )
        }
        val decision = SeatAttendanceSchedulePolicy.decideWake(
            now = now,
            next = next,
            running = SeatRuntime.isAttendanceRunning(),
        )
        return try {
            when (decision) {
                SeatAttendanceSchedulePolicy.WakeDecision.NoAction -> {
                    SeatRuntime.cancelAttendanceScheduling(appContext)
                    RecentRunLogStore.append(
                        appContext,
                        if (snapshot.corrupted) {
                            "座位到点兜底：账本损坏，不再排到点任务"
                        } else {
                            "座位到点兜底：没有待执行的签到 / 签退动作，已取消后续闹钟"
                        },
                    )
                }
                SeatAttendanceSchedulePolicy.WakeDecision.StartNow -> {
                    SeatRuntime.startAttendanceService(appContext)
                    RecentRunLogStore.append(appContext, "座位到点兜底：窗口已开放，拉起座位到点任务")
                }
                SeatAttendanceSchedulePolicy.WakeDecision.ScheduleNext -> {
                    RecentRunLogStore.append(appContext, "座位到点兜底：当前无需补跑")
                }
            }
            Result.success()
        } finally {
            if (decision != SeatAttendanceSchedulePolicy.WakeDecision.NoAction) {
                runCatching {
                    SeatRuntime.syncAttendanceSchedule(
                        context = appContext,
                        now = LocalDateTime.now(edu.swun.aci.seat.SeatRules.SHANGHAI_ZONE),
                        zoneId = zoneId,
                        suppressOpenWindow = decision == SeatAttendanceSchedulePolicy.WakeDecision.StartNow,
                    )
                }
            }
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME: String = "swun-aci-seat-attendance-fallback"

        fun enqueue(
            context: Context,
            now: LocalDateTime,
            zoneId: ZoneId,
            next: SeatAttendanceAction,
        ) {
            val request = OneTimeWorkRequestBuilder<SeatAttendanceFallbackWorker>()
                .setInitialDelay(
                    SeatAttendanceSchedulePolicy.fallbackDelayMillis(now, next, zoneId),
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
