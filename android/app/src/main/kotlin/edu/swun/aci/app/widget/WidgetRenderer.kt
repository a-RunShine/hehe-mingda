package edu.swun.aci.app.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.widget.RemoteViews
import edu.swun.aci.app.R

/**
 * 把一屏画成一张位图。宽高跟 launcher 给的格子走，画完再按 [WidgetBitmapBudget] 缩小，
 * 避免一次更新超过 Binder 事务上限。
 */
object WidgetRenderer {

    enum class Variant { SIGN, PLAIN }

    fun render(
        context: Context,
        variant: Variant,
        snap: WidgetSnapshot,
        widthDp: Int,
        heightDp: Int,
    ): RemoteViews {
        val density = context.resources.displayMetrics.density
        val cardH = WidgetSizing.cardHeight(widthDp, heightDp)
        val rawW = (widthDp * density).toInt().coerceAtLeast(1)
        val rawH = (cardH * density).toInt().coerceAtLeast(1)
        val full = Bitmap.createBitmap(rawW, rawH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(full)
        when (variant) {
            Variant.SIGN -> SignPainter.draw(
                canvas,
                density,
                widthDp.toFloat(),
                cardH.toFloat(),
                snap,
                medium = WidgetSizing.isMedium(widthDp),
            )
            Variant.PLAIN -> PlainPainter.draw(
                canvas,
                density,
                widthDp.toFloat(),
                cardH.toFloat(),
                snap,
                weather = WidgetWeather.cached(context),
            )
        }
        val (fitW, fitH) = WidgetBitmapBudget.fit(rawW, rawH)
        val bitmap = if (fitW == rawW && fitH == rawH) {
            full
        } else {
            Bitmap.createScaledBitmap(full, fitW, fitH, true).also { scaled ->
                if (scaled != full) full.recycle()
            }
        }
        val spoken = snap.spoken.ifBlank { context.getString(R.string.widget_talkback_fallback) }
        return RemoteViews(context.packageName, R.layout.widget_swun_canvas).apply {
            setImageViewBitmap(R.id.widget_image, bitmap)
            // 只给图片一句说明。外框再写同一句时，TalkBack 会把整张卡读两遍。
            setContentDescription(R.id.widget_image, spoken)
            setOnClickPendingIntent(R.id.widget_image, WidgetClicks.openApp(context))
        }
    }
}
