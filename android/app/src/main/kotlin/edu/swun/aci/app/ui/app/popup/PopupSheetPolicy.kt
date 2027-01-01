package edu.swun.aci.app.ui.app.popup

/**
 * 底部弹层的下滑关闭规则，纯函数，不依赖 Compose，可在 JVM 单测里直接驱动。
 *
 * 父规格 #231 对底部弹层的关闭规则只有两句：「下滑能关」和「下滑只在内容滚到
 * 顶部时响应」。手势和动画都在宿主里，这里只把「这次位移算不算下拉、松手后
 * 关不关」写成可断言的判断。
 *
 * 坐标口径：`dy` / `pullPx` / `velocityY` 都是屏幕像素，向下为正。
 */
internal object PopupSheetDragPolicy {

    /** Mix the released position with the bottom edge; at rest this is exactly the finger offset. */
    fun offset(height: Float, visibleFraction: Float, dragPx: Float): Float {
        val progress = visibleFraction.coerceIn(0f, 1f)
        return (1f - progress) * maxOf(height, dragPx) + progress * dragPx
    }

    /**
     * 这次位移要不要交给弹层的下拉位移，而不是让内容自己滚。
     *
     * - 向下（[dy] > 0）：只有内容已经在顶部（[atTop]）才响应，否则先把内容滚回顶部；
     * - 向上（[dy] < 0）：只有弹层已经被拉下来（[pullPx] > 0）才响应，把弹层推回去，
     *   推回原位后剩下的位移再交还给内容。
     */
    fun respondsToDrag(atTop: Boolean, pullPx: Float, dy: Float): Boolean = when {
        dy > 0f -> atTop
        dy < 0f -> pullPx > 0f
        else -> false
    }

    /**
     * 松手 / 甩动结束后是否关闭。
     *
     * 两条路径，取最保守的口径：
     * - 拉过 [dismissThresholdPx]：不看速度，直接关；
     * - 没拉够，但已经超过 [minimumDragPx] 且向下甩速达到 [flingThresholdPx]：也算关。
     *
     * 短于 [minimumDragPx] 的轻点、或速度不够，都不关，避免误触。
     */
    fun shouldDismiss(
        pullPx: Float,
        dismissThresholdPx: Float,
        velocityY: Float,
        flingThresholdPx: Float,
        minimumDragPx: Float,
    ): Boolean {
        if (pullPx >= dismissThresholdPx) return true
        return pullPx > minimumDragPx && velocityY >= flingThresholdPx
    }
}
