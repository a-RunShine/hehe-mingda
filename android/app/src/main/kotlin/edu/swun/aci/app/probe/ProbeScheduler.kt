package edu.swun.aci.app.probe

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import edu.swun.aci.signer.ClockText

/**
 * 精确闹钟的注册与取消。
 *
 * ## 为什么首选 [AlarmManager.setAlarmClock]
 *
 * 真机反馈「2 分钟后闹钟没动静」之后，这里从 `setExactAndAllowWhileIdle` 升级为
 * `setAlarmClock`。三个能力差异都不是锦上添花：
 *  1. **穿透 Doze 与国产 ROM 的能力最强**：`AlarmClockInfo` 是系统「闹钟」级别的
 *     预约（状态栏会出现闹钟图标），ColorOS / MIUI 的省电策略对它网开一面；
 *  2. **Android 14/15 后台启动前台服务的豁免最高**：闹钟触发的广播属于用户可见的
 *     预约，是「可以从后台拉起 specialUse FGS」里最稳的一条路径；
 *  3. **用户可看见**：状态栏闹钟图标本身就是「我已经预约过了」的凭证 ——
 *     原先无声失败时，用户连「到底排上没排上」都无法判断。
 *
 * 没有精确闹钟权限时**退回** `setAndAllowWhileIdle`（仍是可见的退化，不是静默成功）；
 * 两者都失败时返回 false，由调用方把原因显示出来。
 *
 * ## 每个 mode 有自己的 requestCode
 *
 * 两种模式共用一个 code 时，后一次排程会直接覆盖前一次（`FLAG_UPDATE_CURRENT` 的语义
 * 就是「同 code 同 intent = 更新」），而 `cancel()` 也只能取消其中一个 —— 于是
 * 「取消探活」会把自动重登一起取消，或者反之。
 */
object ProbeScheduler {

    const val ACTION_PROBE_ALARM = "edu.swun.aci.app.action.PROBE_ALARM"

    /** 「点闹钟图标」时打开的应用页面（`AlarmClockInfo` 的第二参数）。 */
    const val ACTION_SHOW_SCHEDULE = "edu.swun.aci.app.action.SHOW_SCHEDULE"
    private const val TAG = "ProbeScheduler"

    /** mode -> requestCode。两种模式必须彼此独立，禁止复用同一个数字。 */
    private val REQUEST_CODES = mapOf(
        ProbeForegroundService.MODE_PROBE to 2001,
        ProbeForegroundService.MODE_RELOGIN to 2002,
    )

    /** 是否已经拿到精确闹钟权限。Android 12 以下恒为 true。 */
    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return manager.canScheduleExactAlarms()
    }

    /** 某个 mode 的 requestCode（也用于证明两种 mode 不互相覆盖）。 */
    fun requestCodeFor(mode: String): Int =
        REQUEST_CODES[mode] ?: REQUEST_CODES.getValue(ProbeForegroundService.MODE_PROBE)

    /**
     * 在 triggerAtMillis 精确唤醒一次探活。
     *
     * @param mode ProbeForegroundService.MODE_PROBE 或 MODE_RELOGIN
     * @return 是否真的排上了（没有精确闹钟权限时退化为非精确排程，但仍返回 true）
     */
    fun scheduleAt(context: Context, triggerAtMillis: Long, mode: String): Boolean {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        val pending = pendingIntent(context, mode)
        return try {
            if (canScheduleExactAlarms(context)) {
                // setAlarmClock 是最高优先级的预约：Doze / 厂商省电都绕不过它。
                manager.setAlarmClock(
                    AlarmManager.AlarmClockInfo(triggerAtMillis, showScheduleIntent(context)),
                    pending,
                )
            } else {
                // 没有精确权限时退到 setAndAllowWhileIdle：仍能唤醒，但可能被 Doze 推迟。
                // 不静默失败 —— 让用户看到「没排上精确闹钟」比让他在第二天发现漏签好。
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pending)
                Log.w(TAG, "没有精确闹钟权限，已退化为 setAndAllowWhileIdle（可能被推迟）")
            }
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "排程精确闹钟被系统拒绝：" + e.javaClass.simpleName)
            false
        }
    }

    /**
     * 「N 分钟后」的锁屏探活测试。
     *
     * 返回是否真的排上了；调用方要把「排上了」变成**可看见的证据**（Toast +
     * IMPORTANCE_DEFAULT 确认通知），否则用户仍然只能靠猜。
     */
    fun scheduleLockScreenTest(
        context: Context,
        mode: String = ProbeForegroundService.MODE_PROBE,
    ): Boolean = scheduleAt(
        context,
        System.currentTimeMillis() + PlatformContracts.SCHEDULE_TEST_DELAY_MS,
        mode,
    )

    /** 预约的确认通知正文：写明**具体时刻**与「不要强杀卡片」。 */
    fun confirmationText(context: Context, mode: String = ProbeForegroundService.MODE_PROBE): String {
        val triggerAt = System.currentTimeMillis() + PlatformContracts.SCHEDULE_TEST_DELAY_MS
        val clock = ClockText.format(triggerAt, timezoneOffsetMillis(context))
        val delay = ClockText.describeDelay(triggerAt, System.currentTimeMillis())
        val exact = if (canScheduleExactAlarms(context)) "精确闹钟" else "非精确排程（可能被推迟）"
        return "已预约 " + clock + " 锁屏探活（" + delay + "，" + exact + "）。" +
            "请按电源键熄屏，不要在多任务里强划掉应用。"
    }

    /** 取消某个 mode 的闹钟。默认只取消探活那一个，不影响自动重登的排程。 */
    fun cancel(context: Context, mode: String = ProbeForegroundService.MODE_PROBE) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        try {
            manager.cancel(pendingIntent(context, mode))
        } catch (e: Exception) {
            Log.w(TAG, "取消闹钟失败：" + e.javaClass.simpleName)
        }
    }

    /** 当前时区相对 UTC 的偏移（毫秒）。格式化放在纯模块，取时区留在这里。 */
    fun timezoneOffsetMillis(context: Context): Int =
        java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis())

    /** 点系统闹钟图标时打开应用（不指定 Activity，走启动页）。 */
    private fun showScheduleIntent(context: Context): PendingIntent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: return null
        launch.action = ACTION_SHOW_SCHEDULE
        return PendingIntent.getActivity(
            context,
            0,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun pendingIntent(context: Context, mode: String): PendingIntent {
        val intent = Intent(context, ProbeAlarmReceiver::class.java)
            .setAction(ACTION_PROBE_ALARM)
            .putExtra(ProbeForegroundService.EXTRA_MODE, mode)
            // data 参与 PendingIntent 的 identity：不加这一行时，同 action 同组件同
            // requestCode 的两个 mode 会被系统当成同一个 PendingIntent。
            .setData(Uri.parse("swun-aci://probe-alarm/" + mode))
        return PendingIntent.getBroadcast(
            context,
            requestCodeFor(mode),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
