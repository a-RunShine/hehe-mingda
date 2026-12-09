package edu.swun.aci.app.clockin

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import edu.swun.aci.app.probe.ProbeAlarmReceiver
import edu.swun.aci.app.probe.ScheduleAlarmPlanner
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * 晚打卡的两条闹钟：**每天一次「查时段」** + **当天目标时刻一次「提交」**。
 *
 * 不新增接收器：仍走 `ProbeAlarmReceiver`，只多一个 [MODE_LATE_CLOCK_IN]。
 * requestCode 从 2200 起，避开课堂的 2100/2101 与探活的 2001/2002。
 */
object LateCheckInAlarmPlanner {

    const val MODE_LATE_CLOCK_IN: String = "late_clockin"

    /** 当天目标时刻的提交唤醒。 */
    const val REQUEST_CODE_TARGET: Int = 2200

    /** 每天「查时段」的规划唤醒。 */
    const val REQUEST_CODE_DAILY_PLAN: Int = 2201

    /** 时段还没下发时的补查唤醒（不覆盖明天的那条规划唤醒）。 */
    const val REQUEST_CODE_RETRY: Int = 2202

    /** 规划唤醒的固定墙钟：只决定「何时去查」，不决定「时段是什么」。 */
    val PLAN_CHECK_TIME: LocalTime = LocalTime.of(20, 30)

    fun targetIntent(context: Context): Intent =
        Intent(context, ProbeAlarmReceiver::class.java)
            .setAction(ScheduleAlarmPlanner.ACTION_SCHEDULE_ALARM)
            .putExtra(edu.swun.aci.app.probe.ProbeForegroundService.EXTRA_MODE, MODE_LATE_CLOCK_IN)
            .setData(Uri.parse("swun-aci://late-clockin/target"))

    fun dailyPlanIntent(context: Context): Intent =
        Intent(context, ProbeAlarmReceiver::class.java)
            .setAction(ScheduleAlarmPlanner.ACTION_SCHEDULE_ALARM)
            .putExtra(edu.swun.aci.app.probe.ProbeForegroundService.EXTRA_MODE, MODE_LATE_CLOCK_IN)
            .putExtra(EXTRA_DAILY_PLAN, true)
            .setData(Uri.parse("swun-aci://late-clockin/daily-plan"))

    /** 排当天目标时刻。返回系统是否真的受理（false = 没有精确闹钟权限或被拒）。 */
    fun scheduleTarget(context: Context, targetAt: LocalDateTime, zoneId: ZoneId): Boolean =
        ScheduleAlarmPlanner.scheduleExact(
            context = context,
            triggerAtMillis = targetAt.atZone(zoneId).toInstant().toEpochMilli(),
            intent = targetIntent(context),
            requestCode = REQUEST_CODE_TARGET,
        )

    /** 时段还没下发时的补查。 */
    fun scheduleRetry(
        context: Context,
        retryAt: LocalDateTime,
        zoneId: ZoneId,
    ): Boolean = ScheduleAlarmPlanner.scheduleExact(
        context = context,
        triggerAtMillis = retryAt.atZone(zoneId).toInstant().toEpochMilli(),
        intent = Intent(context, ProbeAlarmReceiver::class.java)
            .setAction(ScheduleAlarmPlanner.ACTION_SCHEDULE_ALARM)
            .putExtra(
                edu.swun.aci.app.probe.ProbeForegroundService.EXTRA_MODE,
                MODE_LATE_CLOCK_IN,
            )
            .setData(Uri.parse("swun-aci://late-clockin/retry")),
        requestCode = REQUEST_CODE_RETRY,
    )

    /** 排下一次「查时段」。 */
    fun scheduleNextDailyPlan(
        context: Context,
        now: LocalDateTime,
        zoneId: ZoneId,
    ): Boolean {
        val next = nextDailyPlanAt(now)
        return ScheduleAlarmPlanner.scheduleExact(
            context = context,
            triggerAtMillis = next.atZone(zoneId).toInstant().toEpochMilli(),
            intent = dailyPlanIntent(context),
            requestCode = REQUEST_CODE_DAILY_PLAN,
        )
    }

    /** 今天 20:30 还没过就排今天，否则排明天。 */
    fun nextDailyPlanAt(now: LocalDateTime): LocalDateTime {
        val today = LocalDateTime.of(now.toLocalDate(), PLAN_CHECK_TIME)
        return if (today.isAfter(now)) today else today.plusDays(1)
    }

    fun cancel(context: Context) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        for (requestCode in intArrayOf(
            REQUEST_CODE_TARGET,
            REQUEST_CODE_DAILY_PLAN,
            REQUEST_CODE_RETRY,
        )) {
            val intent = when (requestCode) {
                REQUEST_CODE_TARGET -> targetIntent(context)
                REQUEST_CODE_DAILY_PLAN -> dailyPlanIntent(context)
                else -> Intent(context, ProbeAlarmReceiver::class.java)
                    .setAction(ScheduleAlarmPlanner.ACTION_SCHEDULE_ALARM)
                    .putExtra(
                        edu.swun.aci.app.probe.ProbeForegroundService.EXTRA_MODE,
                        MODE_LATE_CLOCK_IN,
                    )
                    .setData(Uri.parse("swun-aci://late-clockin/retry"))
            }
            val pending = PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            try {
                manager.cancel(pending)
            } catch (error: Exception) {
                Log.w(TAG, "取消晚打卡闹钟失败（requestCode=$requestCode）", error)
            }
        }
    }

    const val EXTRA_DAILY_PLAN: String = "extra_late_clockin_daily_plan"

    private const val TAG = "LateCheckInAlarmPlanner"
}
