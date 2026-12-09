package edu.swun.aci.app.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/**
 * 组件心跳：到点再算一遍倒计时。
 *
 * 不用 setAlarmClock。那个是可签时段用的，会在状态栏挂闹钟图标。
 * 这里用 setAndAllowWhileIdle，Doze 下允许推迟。requestCode 见 [WidgetAlarmCodes]。
 */
object WidgetAlarm {

    const val ACTION_TICK: String = "edu.swun.aci.app.action.WIDGET_TICK"
    const val REQUEST_CODE: Int = WidgetAlarmCodes.REQUEST_CODE

    private const val TAG: String = "WidgetAlarm"

    fun scheduleNext(context: Context) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val at = System.currentTimeMillis() + WidgetAlarmCodes.INTERVAL_MS
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                manager.setAndAllowWhileIdle(AlarmManager.RTC, at, pending(context))
            } else {
                manager.set(AlarmManager.RTC, at, pending(context))
            }
        } catch (e: Exception) {
            Log.w(TAG, "组件心跳排程失败：" + e.javaClass.simpleName)
        }
    }

    fun cancel(context: Context) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        try {
            manager.cancel(pending(context))
        } catch (e: Exception) {
            Log.w(TAG, "取消组件心跳失败：" + e.javaClass.simpleName)
        }
    }

    private fun pending(context: Context): PendingIntent {
        val intent = Intent(context, WidgetTickReceiver::class.java).setAction(ACTION_TICK)
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
