package edu.swun.aci.app.seat

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import edu.swun.aci.app.probe.ProbeAlarmReceiver
import edu.swun.aci.app.probe.ProbeForegroundService
import edu.swun.aci.app.probe.ScheduleAlarmPlanner
import edu.swun.aci.app.web.RecentRunLogStore
import edu.swun.aci.seat.SeatRules
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 图书馆座位的 18:00 精确闹钟。
 *
 * requestCode 从 2300 起（2300 = 每天 18:00 开放，2301 = 18:00 窗口内开机补跑），
 * 避开探活 2001/2002、课表 2100/2101/2150、晚打卡 2200/2201/2202。
 * 只把广播投给 [ProbeAlarmReceiver]（复用现有前台服务模式），不自建接收器或服务。
 * 无精确闹钟权限时由 [ScheduleAlarmPlanner.scheduleExact] 降级为 `setAndAllowWhileIdle`
 * 并在运行日志留痕；页面另显式提示，WorkManager 兜底见 [SeatBookingFallbackWorker]。
 */
object SeatAlarmPlanner {

    const val MODE_SEAT_BOOKING: String = "seat_booking"
    const val MODE_SEAT_ATTENDANCE: String = "seat_attendance"
    const val REQUEST_CODE_OPEN: Int = 2300
    const val REQUEST_CODE_BOOT_RETRY: Int = 2301
    const val REQUEST_CODE_ATTENDANCE: Int = 2302
    const val REQUEST_CODE_ATTENDANCE_BOOT_RETRY: Int = 2303

    private const val URI_OPEN = "swun-aci://seat-alarm/open"
    private const val URI_BOOT_RETRY = "swun-aci://seat-alarm/boot-retry"
    private const val URI_ATTENDANCE = "swun-aci://seat-alarm/attendance"
    private const val URI_ATTENDANCE_BOOT_RETRY = "swun-aci://seat-alarm/attendance-boot-retry"

    fun openIntent(context: Context): Intent =
        Intent(context, ProbeAlarmReceiver::class.java)
            .setAction(ScheduleAlarmPlanner.ACTION_SCHEDULE_ALARM)
            .putExtra(ProbeForegroundService.EXTRA_MODE, MODE_SEAT_BOOKING)
            .setData(Uri.parse(URI_OPEN))

    fun bootRetryIntent(context: Context): Intent =
        Intent(context, ProbeAlarmReceiver::class.java)
            .setAction(ScheduleAlarmPlanner.ACTION_SCHEDULE_ALARM)
            .putExtra(ProbeForegroundService.EXTRA_MODE, MODE_SEAT_BOOKING)
            .setData(Uri.parse(URI_BOOT_RETRY))

    fun attendanceIntent(context: Context): Intent =
        Intent(context, ProbeAlarmReceiver::class.java)
            .setAction(ScheduleAlarmPlanner.ACTION_SCHEDULE_ALARM)
            .putExtra(ProbeForegroundService.EXTRA_MODE, MODE_SEAT_ATTENDANCE)
            .setData(Uri.parse(URI_ATTENDANCE))

    fun attendanceBootRetryIntent(context: Context): Intent =
        Intent(context, ProbeAlarmReceiver::class.java)
            .setAction(ScheduleAlarmPlanner.ACTION_SCHEDULE_ALARM)
            .putExtra(ProbeForegroundService.EXTRA_MODE, MODE_SEAT_ATTENDANCE)
            .setData(Uri.parse(URI_ATTENDANCE_BOOT_RETRY))

    /** 下一次 18:00 开放时刻：今天 18:00 还没到就今天，否则明天。 */
    fun nextOpenAt(now: LocalDateTime): LocalDateTime {
        val open = LocalDateTime.of(now.toLocalDate(), SeatRules.OPEN_TIME)
        return if (now.isBefore(open)) open else open.plusDays(1)
    }

    /** 排下一次 18:00 精确闹钟；返回系统是否授予精确闹钟（false = 已降级排程）。 */
    fun scheduleNext(
        context: Context,
        now: LocalDateTime,
        zoneId: ZoneId,
    ): Boolean {
        val appContext = context.applicationContext
        val next = nextOpenAt(now)
        val exact = ScheduleAlarmPlanner.scheduleExact(
            context = appContext,
            triggerAtMillis = next.atZone(zoneId).toInstant().toEpochMilli(),
            intent = openIntent(appContext),
            requestCode = REQUEST_CODE_OPEN,
        )
        RecentRunLogStore.append(
            appContext,
            "图书馆座位 18:00 闹钟：" +
                (if (exact) "精确闹钟 setAlarmClock" else "退化闹钟 setAndAllowWhileIdle（未授精确闹钟权限）") +
                "，目标 $next",
        )
        return exact
    }

    /** 18:00 窗口内开机：排一条几秒后的精确补跑闹钟（开机广播不直接拉起前台服务）。 */
    fun scheduleBootRetry(
        context: Context,
        retryAt: LocalDateTime,
        zoneId: ZoneId,
    ): Boolean = ScheduleAlarmPlanner.scheduleExact(
        context = context.applicationContext,
        triggerAtMillis = retryAt.atZone(zoneId).toInstant().toEpochMilli(),
        intent = bootRetryIntent(context.applicationContext),
        requestCode = REQUEST_CODE_BOOT_RETRY,
    )

    /** 排下一次座位到点任务（签到 / 签退）精确闹钟；返回是否授予精确闹钟。 */
    fun scheduleAttendanceNext(
        context: Context,
        triggerAt: LocalDateTime,
        zoneId: ZoneId,
        actionLabel: String = "",
    ): Boolean {
        val appContext = context.applicationContext
        val exact = ScheduleAlarmPlanner.scheduleExact(
            context = appContext,
            triggerAtMillis = triggerAt.atZone(zoneId).toInstant().toEpochMilli(),
            intent = attendanceIntent(appContext),
            requestCode = REQUEST_CODE_ATTENDANCE,
        )
        RecentRunLogStore.append(
            appContext,
            "图书馆座位到点任务闹钟（$actionLabel）：" +
                (if (exact) "精确闹钟 setAlarmClock" else "退化闹钟 setAndAllowWhileIdle（未授精确闹钟权限）") +
                "，目标 $triggerAt",
        )
        return exact
    }

    /** 开机时若到点任务窗口已开放：排几秒后的补跑闹钟，不在开机广播里直接拉起前台服务。 */
    fun scheduleAttendanceBootRetry(
        context: Context,
        retryAt: LocalDateTime,
        zoneId: ZoneId,
    ): Boolean = ScheduleAlarmPlanner.scheduleExact(
        context = context.applicationContext,
        triggerAtMillis = retryAt.atZone(zoneId).toInstant().toEpochMilli(),
        intent = attendanceBootRetryIntent(context.applicationContext),
        requestCode = REQUEST_CODE_ATTENDANCE_BOOT_RETRY,
    )

    fun cancel(context: Context) {
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val targets = listOf(
            REQUEST_CODE_OPEN to openIntent(appContext),
            REQUEST_CODE_BOOT_RETRY to bootRetryIntent(appContext),
        )
        for ((requestCode, intent) in targets) {
            val pending = PendingIntent.getBroadcast(
                appContext,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            try {
                manager.cancel(pending)
            } catch (error: Exception) {
                Log.w(TAG, "取消座位预约闹钟失败（requestCode=$requestCode）", error)
            }
        }
    }

    /** 取消全部座位到点任务闹钟（不碰 18:00 预约闹钟）。 */
    fun cancelAttendance(context: Context) {
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val targets = listOf(
            REQUEST_CODE_ATTENDANCE to attendanceIntent(appContext),
            REQUEST_CODE_ATTENDANCE_BOOT_RETRY to attendanceBootRetryIntent(appContext),
        )
        for ((requestCode, intent) in targets) {
            val pending = PendingIntent.getBroadcast(
                appContext,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            try {
                manager.cancel(pending)
            } catch (error: Exception) {
                Log.w(TAG, "取消座位到点任务闹钟失败（requestCode=$requestCode）", error)
            }
        }
    }

    private const val TAG = "SeatAlarmPlanner"
}

/** 座位到点任务的调度 / 兜底纯策略（不依赖 Android，可 JVM 单测）。 */
internal object SeatAttendanceSchedulePolicy {

    enum class WakeDecision {
        NoAction,
        ScheduleNext,
        StartNow,
    }

    /**
     * WorkManager 兜底醒来时该做什么：没有下一次动作→取消；窗口已开放（triggerAt <= now）
     * 且服务没在跑→拉起到点任务；其余只重排下一次。
     */
    fun decideWake(
        now: LocalDateTime,
        next: edu.swun.aci.seat.SeatAttendanceAction?,
        running: Boolean,
    ): WakeDecision = when {
        next == null -> WakeDecision.NoAction
        running -> WakeDecision.ScheduleNext
        !next.triggerAt.isAfter(now) -> WakeDecision.StartNow
        else -> WakeDecision.ScheduleNext
    }

    /** 兜底任务落点：动作触发后 1 分钟，且不超过其窗口结束时刻。 */
    fun fallbackAt(
        now: LocalDateTime,
        next: edu.swun.aci.seat.SeatAttendanceAction,
    ): LocalDateTime {
        val base = if (next.triggerAt.isAfter(now)) next.triggerAt else now
        val candidate = base.plusMinutes(1)
        return if (candidate.isAfter(next.windowEnd)) next.windowEnd else candidate
    }

    fun fallbackDelayMillis(
        now: LocalDateTime,
        next: edu.swun.aci.seat.SeatAttendanceAction,
        zoneId: ZoneId,
    ): Long {
        val target = fallbackAt(now, next)
        val delay = target.atZone(zoneId).toInstant().toEpochMilli() -
            now.atZone(zoneId).toInstant().toEpochMilli()
        return delay.coerceAtLeast(0L)
    }
}

/** 座位预约调度 / 兜底的纯决策（不依赖 Android，可 JVM 单测）。 */
internal object SeatSchedulePolicy {

    enum class WakeDecision {
        Disabled,
        ScheduleNext,
        StartNow,
    }

    fun decideWake(
        enabled: Boolean,
        now: LocalDateTime,
        running: Boolean,
        settled: Boolean,
    ): WakeDecision = when {
        !enabled -> WakeDecision.Disabled
        settled -> WakeDecision.ScheduleNext
        running -> WakeDecision.ScheduleNext
        !SeatRules.isWithinBookingRetryWindow(now) -> WakeDecision.ScheduleNext
        else -> WakeDecision.StartNow
    }

    /** 闹钟若提前到达（17:59 起 2 分钟内）在服务内受控等到 18:00:00，避免空转太久。 */
    fun waitUntilOpenMillis(now: LocalDateTime): Long {
        val open = LocalDateTime.of(now.toLocalDate(), SeatRules.OPEN_TIME)
        if (!now.isBefore(open)) return 0L
        if (now.isBefore(open.minusSeconds(EARLY_WAIT_MAX_SECONDS))) return 0L
        return Duration.between(now, open).toMillis().coerceAtLeast(0L)
    }

    /** WorkManager 兜底默认落在开放后 1 分钟（18:01），给精确闹钟让路。 */
    fun nextFallbackAt(now: LocalDateTime): LocalDateTime =
        SeatAlarmPlanner.nextOpenAt(now).plusMinutes(1)

    fun fallbackDelayMillis(now: LocalDateTime, zoneId: ZoneId): Long {
        val target = nextFallbackAt(now)
        val delay = target.atZone(zoneId).toInstant().toEpochMilli() -
            now.atZone(zoneId).toInstant().toEpochMilli()
        return delay.coerceAtLeast(0L)
    }

    private const val EARLY_WAIT_MAX_SECONDS = 120L
}
