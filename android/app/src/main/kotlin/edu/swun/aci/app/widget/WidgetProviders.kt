package edu.swun.aci.app.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import edu.swun.aci.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 桌面组件的 Provider 基类。
 *
 * 四个组件共用同一套「读课表 → 算状态 → 画一张卡」的流程，差别只有两个枚举位：
 * [variant]（签到版 / 纯课表版）和 launcher 实际给的格尺寸（决定单栏还是双栏）。
 *
 * 所有回调都不在主线程做活：`goAsync()` 拿有限的广播窗口，渲染丢到 IO 线程，完事 `finish()`。
 */
abstract class BaseWidgetProvider : AppWidgetProvider() {

    protected open val variant: WidgetRenderer.Variant = WidgetRenderer.Variant.SIGN

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        refreshInBackground(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle,
    ) {
        // 用户拉大/拉小：尺寸变了必须重画，否则一张旧尺寸的位图会被 fitXY 拉变形。
        refreshInBackground(context)
    }

    override fun onEnabled(context: Context) {
        refreshInBackground(context)
    }

    override fun onDisabled(context: Context) {
        if (!anyBound(context)) WidgetAlarm.cancel(context)
    }

    private fun refreshInBackground(context: Context) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                WidgetUpdater.refresh(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        /**
         * 四个组件：provider、所属类别、大小与选择器同款预览图绑在同一条记录上。
         *
         * 顺序固定 —— 心跳判定依赖它。名称由 [WidgetForm.fullName] 拼出：
         * 学生看得懂的是「签到 · 小」，不是 2×2 / 4×2。
         */
        val FORMS: List<WidgetForm> = listOf(
            WidgetForm(SignSmallWidgetProvider::class.java, WidgetFamily.SIGN, large = false, R.drawable.widget_preview_sign_2x2),
            WidgetForm(SignMediumWidgetProvider::class.java, WidgetFamily.SIGN, large = true, R.drawable.widget_preview_sign_4x2),
            WidgetForm(PlainSmallWidgetProvider::class.java, WidgetFamily.PLAIN, large = false, R.drawable.widget_preview_plain_2x2),
            WidgetForm(PlainMediumWidgetProvider::class.java, WidgetFamily.PLAIN, large = true, R.drawable.widget_preview_plain_4x2),
        )

        /** [FORMS] 里的 provider，顺序相同；只关心「哪几个组件」的调用方用这个。 */
        val ALL: List<Class<out BaseWidgetProvider>> = FORMS.map { it.provider }

        fun anyBound(context: Context): Boolean {
            val manager = AppWidgetManager.getInstance(context) ?: return false
            return ALL.any { manager.getAppWidgetIds(ComponentName(context, it)).isNotEmpty() }
        }
    }
}

/** 两个族：签到版管「这一节要不要我签」，纯课表版只显示课。 */
enum class WidgetFamily(val title: String) {
    SIGN("签到"),
    PLAIN("课表"),
}

/** 弹层里的一行：provider 与它的类别、大小、预览图。 */
data class WidgetForm(
    val provider: Class<out BaseWidgetProvider>,
    val family: WidgetFamily,
    val large: Boolean,
    val previewRes: Int,
) {
    /** 分组标题已经说明类别，行里只写「小 / 大」。 */
    val sizeName: String get() = if (large) "大" else "小"

    /** 读屏与预览层标题用的全名。 */
    val fullName: String get() = family.title + " · " + sizeName
}

/** 签到版 2×2：这一节要不要我签。 */
class SignSmallWidgetProvider : BaseWidgetProvider() {
    override val variant: WidgetRenderer.Variant = WidgetRenderer.Variant.SIGN
}

/** 签到版 4×2：左栏状态 + 右栏今日课程签到结果。 */
class SignMediumWidgetProvider : BaseWidgetProvider() {
    override val variant: WidgetRenderer.Variant = WidgetRenderer.Variant.SIGN
}

/** 纯课表版 2×2：现在这节课 / 还剩多久（youwu 移植）。 */
class PlainSmallWidgetProvider : BaseWidgetProvider() {
    override val variant: WidgetRenderer.Variant = WidgetRenderer.Variant.PLAIN
}

/** 纯课表版 4×2：左栏同纯课表 2×2 + 右栏今日课程表。 */
class PlainMediumWidgetProvider : BaseWidgetProvider() {
    override val variant: WidgetRenderer.Variant = WidgetRenderer.Variant.PLAIN
}
