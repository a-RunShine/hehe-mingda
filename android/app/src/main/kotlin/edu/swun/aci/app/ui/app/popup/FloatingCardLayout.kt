package edu.swun.aci.app.ui.app.popup

/**
 * 浮动卡片在给定视口里的落点。
 *
 * 宿主（`PopupHost.PopupFloatingCardOrSheet`）按 [FloatingCardLayoutPolicy] 的结果
 * 决定用哪种壳：同一份标题 / 正文 / 按钮，[FLOATING_CARD] 用浮动卡片，
 * [BOTTOM_SHEET] 用底部弹层。
 */
enum class FloatingCardLayout {
    FLOATING_CARD,
    BOTTOM_SHEET,
}

/**
 * 浮动卡片何时降级为底部弹层：小屏（宽度不足 360dp）或横屏高度不足。
 *
 * 纯函数，不依赖 Compose / Android，JVM 单测可以直接驱动。阈值取自父规格 #231
 * 「内容与布局」一节；「横屏高度不足」没有给具体数字，这里取 480dp：
 * 常见手机的横屏可用高度约 360–420dp，扣掉状态栏 / 导航栏与上下 16dp 后，
 * 浮动卡片留给内容的空间已经不如底部弹层，因此宁可先降级。
 * 平板横屏高度通常 ≥ 768dp，仍按浮动卡片呈现。
 *
 * 判断只看调用方给的可用宽高（宿主已扣掉系统栏），不在函数里读设备旋转状态；
 * 宽 > 高即视为横屏，避免再引入一个可能与真实窗口不一致的 orientation 参数。
 */
object FloatingCardLayoutPolicy {

    /** 小于这个宽度视为小屏。 */
    const val MinWidthDp: Float = 360f

    /** 横屏时低于这个可用高度，浮动卡片放不下可用的内容区。 */
    const val MinLandscapeHeightDp: Float = 480f

    fun resolve(widthDp: Float, heightDp: Float): FloatingCardLayout {
        val landscape = widthDp > heightDp
        val tooNarrow = widthDp < MinWidthDp
        val tooShortInLandscape = landscape && heightDp < MinLandscapeHeightDp
        return if (tooNarrow || tooShortInLandscape) {
            FloatingCardLayout.BOTTOM_SHEET
        } else {
            FloatingCardLayout.FLOATING_CARD
        }
    }
}

/** 卡片能向下长时固定顶边；贴近安全区边缘时让出空间，保证页脚可点击。 */
internal class FloatingCardGrowth {
    private var openingHeightPx = 0

    fun verticalOffsetPx(currentHeightPx: Int, usableHeightPx: Int): Int {
        if (currentHeightPx <= 0) return 0
        if (openingHeightPx == 0) openingHeightPx = currentHeightPx
        val halfSlack = ((usableHeightPx - currentHeightPx) / 2).coerceAtLeast(0)
        return ((currentHeightPx - openingHeightPx) / 2).coerceIn(-halfSlack, halfSlack)
    }
}
