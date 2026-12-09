package edu.swun.aci.app.widget

import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * 组件点击：整张卡打开应用。
 *
 * 不在桌面上直接提交签到。requestCode 放在 3000，离开可签时段闹钟的 2100 段。
 */
object WidgetClicks {

    const val REQUEST_CODE: Int = 3000

    /**
     * 桌面组件拉起主界面时带上的标记。
     *
     * 冷启动只认这个键在不在：从组件进来要直接落到目标页，不能先播启动动画。
     */
    const val EXTRA_FROM_WIDGET: String = "edu.swun.aci.EXTRA_FROM_WIDGET"

    /** 写入启动 Intent 的那一对。openApp 原样 putExtra，单测钉住键和值。 */
    fun launchExtra(): Pair<String, Boolean> = EXTRA_FROM_WIDGET to true

    fun openApp(context: Context): PendingIntent {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(Intent.ACTION_MAIN)
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val (key, marked) = launchExtra()
        launch.putExtra(key, marked)
        return PendingIntent.getActivity(
            context,
            REQUEST_CODE,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
