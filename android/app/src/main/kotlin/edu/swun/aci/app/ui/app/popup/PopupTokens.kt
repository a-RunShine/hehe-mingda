package edu.swun.aci.app.ui.app.popup

import androidx.compose.ui.unit.dp

/**
 * 弹窗系统的视觉令牌。**只允许在本模块内读取**，调用方不能逐个覆盖。
 *
 * 数值取自父规格 #231 的「视觉令牌」与「动效规则」两节；改视觉只改这一处。
 * 令牌对象不依赖 Android，JVM 单测可以直接断言数值。
 */
internal object PopupTokens {
    /**
     * 弹层遮罩淡入到的浓度。
     *
     * 浓度本身由语义 `scrim` 自带（浅 / 深两套，见 `AppPalette`）；#319 起统一到
     * 语义遮罩后，这里只表示「淡入到满」，不再自己写一个黑色 alpha。
     */
    const val ScrimAlpha: Float = 1f

    /** 对话框圆角。 */
    val DialogCorner = 20.dp

    /** 浮动卡片圆角。 */
    val FloatingCardCorner = 26.dp

    /** 底部弹层顶部圆角。 */
    val BottomSheetCorner = 24.dp

    /** 底部弹层最高占可用高度的比例。 */
    const val BottomSheetMaxHeightFraction: Float = 0.9f

    /** 下滑超过这个距离就关闭。 */
    val BottomSheetDismissDistance = 90.dp

    /** 短距离下滑时，向下的甩速超过这个值也关闭（dp/s）。 */
    val BottomSheetFlingVelocity = 1200.dp

    /** 短距离下滑的判定下限，避免轻点被当成甩动。 */
    val BottomSheetMinDragDistance = 8.dp

    /** 弹层内容的左右内边距（沿用原课程抽屉的 20dp，内容不因迁移改变留白）。 */
    val BottomSheetHorizontalPadding = 20.dp

    /** 左右各留的边距。 */
    val SideMargin = 16.dp

    /** 浮动卡片与顶部状态栏 / 底部导航栏之间留的间距。 */
    val FloatingCardVerticalMargin = 16.dp

    /** 浮动卡片淡入时的初始下移量；动画向上收 8dp 落位（父规格 #231「动效规则」）。 */
    val FloatingCardEnterRise = 8.dp

    /** 滚动内容与底部动作区之间额外留的呼吸距离。 */
    val FloatingCardContentGap = 12.dp

    /** 平板上的最大卡片宽度。 */
    val MaxContentWidth = 560.dp

    /** 进入时长。 */
    const val EnterMs = 340

    /** 退出时长。 */
    const val ExitMs = 180

    /** 神奇动画里内容区延迟淡入的时长。 */
    const val MorphContentDelayMs = 190

    /** 统一缓动 cubic-bezier(0.2, 0.8, 0.2, 1)。 */
    val Easing = PopupEasing(0.2f, 0.8f, 0.2f, 1f)

    /** 对话框进入时的初始缩放。 */
    const val DialogEnterScale = 0.96f

    /** 全屏页进场时轻微上移的距离。 */
    val FullScreenEnterRise = 8.dp

    // 聚光灯引导（#301 / 父规格 #299）。洞的尺寸只跟目标控件与这份内边距有关，
    // 气泡的上 / 下 / 居中由纯几何决定，这里只放数值。
    /** 全屏压暗的浓度，比普通弹窗遮罩更重，让目标控件成为唯一焦点。 */
    const val SpotlightScrimAlpha: Float = 0.62f

    /** 洞口在目标控件外扩的留白。 */
    val SpotlightHolePadding = 6.dp

    /** 洞口圆角。 */
    val SpotlightHoleCorner = 18.dp

    /** 气泡圆角。 */
    val SpotlightBubbleCorner = 20.dp

    /** 气泡与窗口左右边缘的最小距离。 */
    val SpotlightBubbleMargin = 20.dp

    /** 气泡与洞口之间的垂直距离。 */
    val SpotlightAnchorGap = 12.dp

    /** 平板上气泡的最大宽度。 */
    val SpotlightBubbleMaxWidth = 460.dp

    /** 高亮圈呼吸一次的时长。 */
    const val SpotlightBreathMs = 1600

    /**
     * 切步后等待目标坐标就绪的上限（毫秒）。
     *
     * 新页面控件要等一轮布局后才登记锚点；在这之前不画洞与气泡，遮罩照常压暗、
     * 整窗点击被吞掉。超过这个时间仍拿不到坐标，就按「锚点不可用」退化为居中气泡。
     */
    const val SpotlightAnchorWaitMs = 120

    /** 减弱动态时高亮圈的静止透明度。 */
    const val SpotlightRingRestAlpha: Float = 0.55f

    /** 高亮圈的描边宽度。 */
    val SpotlightRingWidth = 2.dp

    // 列表插入动画（#240 / 父规格 #231 第 10 节）。排序与合并是列表自己的纯逻辑，
    // 时长与位移仍归弹窗模块，调用方不逐个覆盖。
    /** 新行展开 / 淡入 / 上滑的总时长。 */
    const val ListInsertMs = 240

    /** 新行从上方滑入的初始距离。 */
    val ListInsertRise = 7.dp

    /** 标题与角标交叉淡入的时长。 */
    const val ListHeaderCrossfadeMs = 160

    /** 新行落定 / 原行更新后的浅红脉冲时长。 */
    const val ListPulseMs = 600

    /** 到最大高度后把新行滚进可见区域的时长。 */
    const val ListScrollMs = 240
}
