package edu.swun.aci.app.ui.app.guide

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size

/** 气泡相对洞口的位置：下方放不下就放上方，两边都放不下就居中。 */
enum class SpotlightBubbleSide {
    BELOW,
    ABOVE,
    CENTERED,
}

/** 气泡的落点矩形与它相对洞口的位置。 */
data class SpotlightBubblePlacement(
    val rect: Rect,
    val side: SpotlightBubbleSide,
)

/**
 * 聚光灯的纯几何：洞口钳制、气泡在锚点上 / 下 / 居中、洞外四块遮罩。
 *
 * 这里只依赖 compose-ui 的 [Rect] / [Size] 数据载体，不碰 Compose 运行时与
 * Android：宿主算错时界面不会崩，只会把洞画到屏幕外或气泡压住目标，所以边界
 * 必须能在 JVM 单测里逐条钉住。
 *
 * 坐标系全部是**宿主窗口内的像素**。调用方先把锚点从窗口坐标换算到这一层的
 * 局部坐标（减去层的左上角），再交给这里。
 */
object SpotlightGuideGeometry {

    /** 矩形是否可用于定位：坐标有限，宽高严格大于零。 */
    fun isUsable(rect: Rect?): Boolean {
        if (rect == null) return false
        val finite = rect.left.isFinite() &&
            rect.top.isFinite() &&
            rect.right.isFinite() &&
            rect.bottom.isFinite()
        return finite && rect.width > 0f && rect.height > 0f
    }

    /**
     * 洞口 = 目标控件外扩 [paddingPx]，再钳进窗口。
     *
     * 目标只露出一半（滚到屏幕边缘、被系统栏裁掉）时，洞取与窗口的交集；
     * 交集为空、锚点不可用或窗口本身无效时返回 null，气泡走居中退化。
     */
    fun hole(anchor: Rect?, window: Rect, paddingPx: Float): Rect? {
        if (!isUsable(anchor) || !isUsable(window)) return null
        val pad = paddingPx.coerceAtLeast(0f)
        val left = (anchor!!.left - pad).coerceAtLeast(window.left)
        val top = (anchor.top - pad).coerceAtLeast(window.top)
        val right = (anchor.right + pad).coerceAtMost(window.right)
        val bottom = (anchor.bottom + pad).coerceAtMost(window.bottom)
        if (right - left <= 0f || bottom - top <= 0f) return null
        return Rect(left, top, right, bottom)
    }

    /**
     * 气泡落点。
     *
     * 优先放在洞口下方（[SpotlightBubbleSide.BELOW]）；下方放不下、上方放得下时
     * 放上方（[SpotlightBubbleSide.ABOVE]）；两边都放不下、或洞口本来就不存在
     * （坐标未就绪 / 不可用）时居中（[SpotlightBubbleSide.CENTERED]）。
     *
     * 水平方向以洞口中心对齐，再钳进 [marginPx] 的窗口内边距；气泡比可用宽度
     * 还宽时先收窄到可用宽度，绝不画到窗口外。
     */
    fun bubble(
        hole: Rect?,
        window: Rect,
        bubbleSize: Size,
        gapPx: Float,
        marginPx: Float,
    ): SpotlightBubblePlacement {
        val margin = marginPx.coerceAtLeast(0f)
        val availableWidth = (window.width - margin * 2f).coerceAtLeast(0f)
        val width = bubbleSize.width.coerceIn(0f, availableWidth)
        val height = bubbleSize.height.coerceAtLeast(0f)

        if (!isUsable(hole) || width <= 0f || height <= 0f) {
            return centered(window, width, height, margin)
        }

        val centerX = hole!!.center.x
        val belowTop = hole.bottom + gapPx
        if (belowTop + height <= window.bottom - margin) {
            return SpotlightBubblePlacement(
                rect = Rect(
                    left = centeredLeft(centerX, width, window, margin),
                    top = belowTop,
                    right = centeredLeft(centerX, width, window, margin) + width,
                    bottom = belowTop + height,
                ),
                side = SpotlightBubbleSide.BELOW,
            )
        }

        val aboveBottom = hole.top - gapPx
        if (aboveBottom - height >= window.top + margin) {
            return SpotlightBubblePlacement(
                rect = Rect(
                    left = centeredLeft(centerX, width, window, margin),
                    top = aboveBottom - height,
                    right = centeredLeft(centerX, width, window, margin) + width,
                    bottom = aboveBottom,
                ),
                side = SpotlightBubbleSide.ABOVE,
            )
        }

        return centered(window, width, height, margin)
    }

    /**
     * 洞外四块遮罩：上 / 下 / 左 / 右。洞内不铺任何一层，点击才会落到页面控件。
     *
     * 四块拼起来正好是「窗口减去洞口」，彼此不重叠，也不覆盖洞口。洞口为空时
     * 只返回整块窗口（居中气泡的退化形态，页面整体不可点）。
     */
    fun scrimBands(hole: Rect?, window: Rect): List<Rect> {
        if (!isUsable(window)) return emptyList()
        if (!isUsable(hole)) return listOf(window)

        val h = hole!!
        val bands = listOf(
            Rect(window.left, window.top, window.right, h.top),
            Rect(window.left, h.bottom, window.right, window.bottom),
            Rect(window.left, h.top, h.left, h.bottom),
            Rect(h.right, h.top, window.right, h.bottom),
        )
        return bands.filter { isUsable(it) }
    }

    private fun centered(
        window: Rect,
        width: Float,
        height: Float,
        margin: Float,
    ): SpotlightBubblePlacement {
        val left = centeredLeft(window.center.x, width, window, margin)
        val top = (window.center.y - height / 2f)
            .coerceIn(window.top + margin, (window.bottom - margin - height).coerceAtLeast(window.top + margin))
        return SpotlightBubblePlacement(
            rect = Rect(left, top, left + width, top + height),
            side = SpotlightBubbleSide.CENTERED,
        )
    }

    private fun centeredLeft(centerX: Float, width: Float, window: Rect, margin: Float): Float {
        val min = window.left + margin
        val max = (window.right - margin - width).coerceAtLeast(min)
        return (centerX - width / 2f).coerceIn(min, max)
    }
}
