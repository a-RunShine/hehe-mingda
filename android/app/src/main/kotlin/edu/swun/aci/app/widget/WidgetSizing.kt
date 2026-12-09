package edu.swun.aci.app.widget

/**
 * 尺寸自适应：与 youwu `WidgetSizing` 同一套判定，保证「代码不写死宽高、适配各家 launcher」。
 *
 *  - launcher 决定组件实际占几格，我们只拿到 min/max 宽高（dp），不做任何假设；
 *  - `medium`（4×2 版式）不是由哪个 provider 决定，而是由**当前宽度**决定：
 *    宽 ≥ 200dp 才有双栏空间，否则一律按 2×2 单栏画；
 *  - 卡片高度默认 `match_parent` 填格；只有格高明显超过偏好比（> 1.35 倍）时才压顶，
 *    否则竖长格会把一张横卡拉成一坨。
 */
object WidgetSizing {

    /** 偏好宽度下限，与 youwu 一致：再窄就没有可读性了。 */
    private const val MIN_PREFERRED = 168f

    /** 宽 ≥ 200dp 视为双栏（medium）。 */
    const val MEDIUM_BREAKPOINT = 200

    fun isMedium(widthDp: Int): Boolean = widthDp >= MEDIUM_BREAKPOINT

    /** 偏好高度：2×2 取正方形，4×2 取 2:1；下限 168dp。 */
    fun preferredHeight(widthDp: Int): Float =
        maxOf(MIN_PREFERRED, if (isMedium(widthDp)) widthDp / 2f else widthDp.toFloat())

    /**
     * 实际卡高：格高比偏好高 1.35 倍还富余时压顶到偏好高，否则填满格。
     * 返回 dp。
     */
    fun cardHeight(widthDp: Int, heightDp: Int): Int {
        val preferred = preferredHeight(widthDp)
        return if (heightDp > preferred * 1.35f) preferred.toInt() else heightDp
    }

    /** 从 launcher options 取实际尺寸（dp）：竖屏取 min 宽 + max 高，横屏反之。 */
    fun fromOptions(widthMin: Int, widthMax: Int, heightMin: Int, heightMax: Int, portrait: Boolean): Pair<Int, Int> {
        val w = if (portrait) widthMin else widthMax
        val h = if (portrait) heightMax else heightMin
        return Pair(w.coerceAtLeast(110), h.coerceAtLeast(110))
    }
}
