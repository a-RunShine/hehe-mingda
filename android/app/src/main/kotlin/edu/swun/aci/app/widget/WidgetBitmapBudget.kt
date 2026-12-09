package edu.swun.aci.app.widget

/**
 * RemoteViews 把位图塞进一次 Binder 事务。事务上限大约 1MB，
 * 4×2 在高密度屏上按原像素画会超过它，更新被系统丢掉，桌面就停在旧图。
 *
 * 这里把宽高收进 [MAX_BYTES] 以内。ARGB_8888 一像素 4 字节。
 */
object WidgetBitmapBudget {

    const val MAX_BYTES: Int = 1_000_000
    const val BYTES_PER_PIXEL: Int = 4

    fun byteSize(widthPx: Int, heightPx: Int): Long {
        val width = widthPx.coerceAtLeast(0).toLong()
        val height = heightPx.coerceAtLeast(0).toLong()
        return width * height * BYTES_PER_PIXEL
    }

    /** 超预算就按比例缩小，比例缩完仍超再逐像素往下收。没超则原样返回。 */
    fun fit(widthPx: Int, heightPx: Int): Pair<Int, Int> {
        var width = widthPx.coerceAtLeast(1)
        var height = heightPx.coerceAtLeast(1)
        if (byteSize(width, height) <= MAX_BYTES) return width to height
        val scale = Math.sqrt(
            MAX_BYTES.toDouble() / (width.toDouble() * height.toDouble() * BYTES_PER_PIXEL),
        )
        width = (width * scale).toInt().coerceAtLeast(1)
        height = (height * scale).toInt().coerceAtLeast(1)
        while (byteSize(width, height) > MAX_BYTES) {
            if (width >= height && width > 1) {
                width -= 1
            } else if (height > 1) {
                height -= 1
            } else {
                break
            }
        }
        return width to height
    }
}
