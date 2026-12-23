package edu.swun.aci.app.clockin

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import edu.swun.aci.app.probe.ProbeAlarmReceiver
import edu.swun.aci.app.probe.ScheduleAlarmPlanner
import edu.swun.aci.app.web.RecentRunLogStore
import edu.swun.aci.clockin.LateCheckInSchedule
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * 晚打卡的固定闹钟：每天一条 **21:30** 精确唤醒（ADR-0018）。
 *
 * 旧的 20:30 规划唤醒、随机目标时刻与补查唤醒已全部取消。只剩两种闹钟：
 *  - [REQUEST_CODE_FIXED_START]：每天 21:30，准点拉起前台服务开始每分钟一轮的轮询；
 *  - [REQUEST_CODE_BOOT_RETRY]：21:30～23:50 之间开机且当天未收工时，1 分钟后补拉轮询。
 *
 * 不新增接收器：仍走 `ProbeAlarmReceiver`，只多一个 [MODE_LATE_CLOCK_IN]。
 * requestCode 从 2200 起，避开课堂的 2100/2101、看门狗与探活的 2001 段。
 *
 * [cancel] 会把旧版本的三条闹钟（目标 / 规划 / 补查）一并清掉：升级用户残留的
 * 20:30 规划唤醒必须在第一次对齐时消失，否则每天多一次无意义唤醒。
 */
object LateCheckInAlarmPlanner {

    const val MODE_LATE_CLOCK_IN: String = "late_clockin"

    /** 每天 21:30 的固定唤醒（沿用旧目标时刻的 requestCode，避免与残留闹钟错位）。 */
    const val REQUEST_CODE_FIXED_START: Int = 2200

    /** 旧版本：每天 20:30 的规划唤醒。只在 [cancel] 里清理，不再排。 */
    const val REQUEST_CODE_LEGACY_DAILY_PLAN: Int = 2201

    /** 开机补打 / 旧版本补查唤醒。 */
    const val REQUEST_CODE_BOOT_RETRY: Int = 2202

    /** 固定唤醒的墙钟：只决定「何时开始轮询」，不决定「时段是什么」。 */
    val FIXED_START_TIME: LocalTime = LateCheckInSchedule.FIXED_START_TIME

    /** 查不到当天时段截止时刻时的兜底收工时刻（与核心轮询会话同一来源）。 */
    val FALLBACK_END_TIME: LocalTime = LateCheckInSchedule.FALLBACK_END_TIME

    fun fixedStartIntent(context: Context): Intent =
        Intent(context, ProbeAlarmReceiver::class.java)
            .setAction(ScheduleAlarmPlanner.ACTION_SCHEDULE_ALARM)
            .putExtra(edu.swun.aci.app.probe.ProbeForegroundService.EXTRA_MODE, MODE_LATE_CLOCK_IN)
            .setData(Uri.parse("swun-aci://late-clockin/fixed-start"))

    fun bootRetryIntent(context: Context): Intent =
        Intent(context, ProbeAlarmReceiver::class.java)
            .setAction(ScheduleAlarmPlanner.ACTION_SCHEDULE_ALARM)
            .putExtra(edu.swun.aci.app.probe.ProbeForegroundService.EXTRA_MODE, MODE_LATE_CLOCK_IN)
            .setData(Uri.parse("swun-aci://late-clockin/boot-retry"))

    /**
     * 排下一次 21:30。返回系统是否真的受理（false = 没有精确闹钟权限或被拒）。
     *
     * 顺手写一条运行日志说明实际走的是 `setAlarmClock` 还是降级的
     * `setAndAllowWhileIdle`：以后看日志一眼能分清是不是系统精确闹钟权限的问题。
     */
    fun scheduleFixedStart(context: Context, at: LocalDateTime, zoneId: ZoneId): Boolean {
        val exactAlarmGranted = ScheduleAlarmPlanner.scheduleExact(
            context = context,
            triggerAtMillis = at.atZone(zoneId).toInstant().toEpochMilli(),
            intent = fixedStartIntent(context),
            requestCode = REQUEST_CODE_FIXED_START,
        )
        val modeText = if (exactAlarmGranted) {
            "精确闹钟 setAlarmClock"
        } else {
            "退化闹钟 setAndAllowWhileIdle（未授精确闹钟权限）"
        }
        RecentRunLogStore.append(
            context.applicationContext,
            "晚打卡 21:30 闹钟：$modeText，目标 $at",
        )
        return exactAlarmGranted
    }

    /** 开机补打：1 分钟后拉起一次轮询。 */
    fun scheduleBootRetry(
        context: Context,
        retryAt: LocalDateTime,
        zoneId: ZoneId,
    ): Boolean = ScheduleAlarmPlanner.scheduleExact(
        context = context,
        triggerAtMillis = retryAt.atZone(zoneId).toInstant().toEpochMilli(),
        intent = bootRetryIntent(context),
        requestCode = REQUEST_CODE_BOOT_RETRY,
    )

    /** 今天 21:30 还没过就排今天，否则排明天。 */
    fun nextFixedStartAt(now: LocalDateTime): LocalDateTime =
        LateCheckInSchedule.nextFixedStartAt(now)

    /** 是否落在 21:30～23:50 的轮询窗口内（含两端）。窗口内开开关立刻启动轮询。 */
    fun isInPollingWindow(time: LocalTime): Boolean =
        LateCheckInSchedule.isInPollingWindow(time)

    fun cancel(context: Context) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intents = listOf(
            REQUEST_CODE_FIXED_START to fixedStartIntent(context),
            REQUEST_CODE_LEGACY_DAILY_PLAN to legacyDailyPlanIntent(context),
            REQUEST_CODE_BOOT_RETRY to bootRetryIntent(context),
        ) + legacyTargetAndRetryIntents(context)
        for ((requestCode, intent) in intents) {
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

    private fun legacyDailyPlanIntent(context: Context): Intent =
        Intent(context, ProbeAlarmReceiver::class.java)
            .setAction(ScheduleAlarmPlanner.ACTION_SCHEDULE_ALARM)
            .putExtra(edu.swun.aci.app.probe.ProbeForegroundService.EXTRA_MODE, MODE_LATE_CLOCK_IN)
            .setData(Uri.parse("swun-aci://late-clockin/daily-plan"))

    /**
     * 旧版本残留的 data URI（目标时刻 / 补查）：requestCode 与现用值相同，
     * 但 data 不同会形成另一条 PendingIntent，必须显式清掉。
     */
    private fun legacyTargetAndRetryIntents(context: Context): List<Pair<Int, Intent>> {
        val base = { data: String ->
            Intent(context, ProbeAlarmReceiver::class.java)
                .setAction(ScheduleAlarmPlanner.ACTION_SCHEDULE_ALARM)
                .putExtra(
                    edu.swun.aci.app.probe.ProbeForegroundService.EXTRA_MODE,
                    MODE_LATE_CLOCK_IN,
                )
                .setData(Uri.parse(data))
        }
        return listOf(
            REQUEST_CODE_FIXED_START to base("swun-aci://late-clockin/target"),
            REQUEST_CODE_BOOT_RETRY to base("swun-aci://late-clockin/retry"),
        )
    }

    private const val TAG = "LateCheckInAlarmPlanner"
}
