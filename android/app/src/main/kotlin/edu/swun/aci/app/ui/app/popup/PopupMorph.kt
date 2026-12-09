package edu.swun.aci.app.ui.app.popup

import androidx.compose.ui.geometry.Rect

/**
 * 神奇动画的纯几何：从触发点矩形连续长成卡片最终矩形。
 *
 * 宿主把卡片按**最终**位置与尺寸正常布局，再用 graphicsLayer 把它缩放 / 平移到
 * 插值后的矩形。这样内容（标题、滚动区、底部按钮）始终按落定后的尺寸测量，
 * 形变期间只是整体被缩放，不会因为中间高度变化导致布局抖动或滚动位置跳变。
 *
 * 这里只依赖 compose-ui 的 [Rect] 数据载体，不碰 Compose 运行时 / Android，
 * JVM 单测可以直接驱动「起点、终点、进度 0 / 1」这些边界。
 */
object PopupMorphGeometry {

    /** 起点矩形是否可用于形变：坐标有限，宽高严格大于零。 */
    fun isUsable(start: Rect?): Boolean {
        if (start == null) return false
        val finite = start.left.isFinite() &&
            start.top.isFinite() &&
            start.right.isFinite() &&
            start.bottom.isFinite()
        return finite && start.width > 0f && start.height > 0f
    }

    /** 进度夹到 [0, 1]；越界值不应让卡片缩到触发点之外。 */
    fun progress(value: Float): Float = value.coerceIn(0f, 1f)

    /**
     * 位置与尺寸同时线性插值：t=0 是起点矩形，t=1 是终点矩形。
     *
     * 左 / 上 / 右 / 下四条边分别插值，等价于「位置 + 尺寸」一起连续变化。
     */
    fun lerp(start: Rect, end: Rect, t: Float): Rect {
        val p = progress(t)
        return Rect(
            left = start.left + (end.left - start.left) * p,
            top = start.top + (end.top - start.top) * p,
            right = start.right + (end.right - start.right) * p,
            bottom = start.bottom + (end.bottom - start.bottom) * p,
        )
    }

    /**
     * 卡片按 [end] 布局、用 graphicsLayer（变换原点取左上角）绘制时，
     * 为了让它在进度 t 画成 [lerp] 的矩形所需的缩放与平移。
     *
     * t=0 时画出来的左边缘 = end.left + translationX，宽 = end.width * scaleX，
     * 正好等于 start；t=1 时是恒等变换。
     */
    fun layerTransform(start: Rect, end: Rect, t: Float): MorphLayerTransform {
        require(end.width > 0f && end.height > 0f) {
            "卡片最终尺寸必须大于零，实际 ${end.width}x${end.height}"
        }
        val p = progress(t)
        // 端点直接返回精确值：浮点下 a + (1 - a) 不保证正好等于 1，
        // 落定后若残留 0.9999999 的缩放，卡片边缘会有一像素的抖动。
        if (p == 0f) {
            return MorphLayerTransform(
                scaleX = start.width / end.width,
                scaleY = start.height / end.height,
                translationX = start.left - end.left,
                translationY = start.top - end.top,
            )
        }
        if (p == 1f) return MorphLayerTransform.Identity

        val scaleX = start.width / end.width
        val scaleY = start.height / end.height
        return MorphLayerTransform(
            scaleX = scaleX + (1f - scaleX) * p,
            scaleY = scaleY + (1f - scaleY) * p,
            translationX = (start.left - end.left) * (1f - p),
            translationY = (start.top - end.top) * (1f - p),
        )
    }

    /**
     * 内容延迟淡入的排期：前 [contentDelayMs] 毫秒内容全透明，剩余时间淡入到 1。
     *
     * 与父规格 #231「神奇动画的内容延迟 190ms 淡入」同口径：延迟从形变开始算，
     * 所以内容是在卡片仍在长大时开始浮现，而不是等形变完全落定才出现。
     */
    fun contentFade(enterMs: Int, contentDelayMs: Int): MorphContentFade {
        val enter = enterMs.coerceAtLeast(0)
        val delay = contentDelayMs.coerceIn(0, enter)
        return MorphContentFade(
            delayMs = delay,
            durationMs = (enter - delay).coerceAtLeast(0),
        )
    }
}

/** graphicsLayer 的三项变换；变换原点固定为卡片左上角。 */
data class MorphLayerTransform(
    val scaleX: Float,
    val scaleY: Float,
    val translationX: Float,
    val translationY: Float,
) {
    companion object {
        val Identity = MorphLayerTransform(
            scaleX = 1f,
            scaleY = 1f,
            translationX = 0f,
            translationY = 0f,
        )
    }
}

/** 内容淡入的延迟与时长（毫秒）。 */
data class MorphContentFade(
    val delayMs: Int,
    val durationMs: Int,
)
