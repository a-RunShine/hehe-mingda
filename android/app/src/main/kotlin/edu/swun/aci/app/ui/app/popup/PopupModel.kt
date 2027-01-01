package edu.swun.aci.app.ui.app.popup

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect

/**
 * 弹窗的变体（术语以 GLOSSARY.md 为准）。
 *
 * 五个变体都已落地：[DIALOG]、[FLOATING_CARD]、[BOTTOM_SHEET]、[FULL_SCREEN]，
 * 以及 #301 新增的 [SPOTLIGHT_GUIDE]；宿主按变体分发，请求模型只描述内容与动作。
 */
enum class PopupVariant {
    DIALOG,
    FLOATING_CARD,
    BOTTOM_SHEET,
    FULL_SCREEN,

    /**
     * 聚光灯引导：全屏压暗、目标控件圆角镂空、深色气泡贴近目标。
     *
     * 它与前四种的根本差别是**必须画在宿主同一窗口里**：目标控件在页面窗口内，
     * 独立 `Dialog` 窗口既量不到同一坐标系，也收不到洞口内的点击。边界见 ADR-0010。
     */
    SPOTLIGHT_GUIDE,
}

/**
 * 排队优先级。
 *
 * [BLOCKING] 是登录失效、服务阻塞这类「必须先处理」的状态：它可以立即替换
 * 当前正在显示的普通弹窗，但依然不允许两层模态同时存在。
 */
enum class PopupPriority {
    NORMAL,
    BLOCKING,
}

/**
 * 入口类型：决定同一变体能不能做神奇动画。
 *
 * 只有 [VISIBLE_TRIGGER]（页面上真有一个可见的触发控件）才可能形变；
 * 系统通知深链没有可见起点，即使请求本身是浮动卡片也只能淡入。
 */
enum class PopupEntry {
    VISIBLE_TRIGGER,
    NOTIFICATION,
    PROGRAMMATIC,
}

/** 排队与动效只依赖这三个字段；测试可以用自己的轻量请求实现。 */
interface PopupItem {
    /** 同一对象的新请求就地更新当前这张，不叠新窗。 */
    val objectId: String
    val variant: PopupVariant
    val priority: PopupPriority
}

/**
 * 关闭后焦点的回归目标，以及神奇动画的起点。
 *
 * [returnFocus] 是触发控件本身；[fallback] 是触发控件已经随列表滚走或消失时的
 * 替代目标（它所在的行 / 卡片、首页主区域等）。两者都可以为空（例如程序化触发）。
 * [visible] 表示触发控件此刻是否真的可见：滚出屏幕或尺寸为零时，神奇动画必须退化。
 *
 * [bounds] 返回触发控件在**当前窗口**里的矩形（Compose 的 `boundsInWindow()`）。
 * 宿主在打开动画开始前读一次；返回 null、尺寸为零或坐标不是有限数时按「没有起点」
 * 处理，退化为普通淡入。不要在这里返回屏幕坐标：窗口坐标由宿主统一换算。
 *
 * [onMorphVisibility] 是调用方隐藏 / 恢复自己触发元素的口子：
 * - 宿主只在真正走神奇动画时调用，参数 true 表示「卡片正从它的位置长出来」；
 * - 调用方必须只把元素画成透明 / 禁用，**保留占位**，不能让列表重排；
 * - 退出动画结束、卡片缩回起点后，宿主再调用一次 false。
 */
data class PopupTrigger(
    val returnFocus: FocusRequester? = null,
    val fallback: FocusRequester? = null,
    val visible: Boolean = true,
    val bounds: (() -> Rect?)? = null,
    val onMorphVisibility: ((Boolean) -> Unit)? = null,
)

/** 动作按钮的语气：危险操作（退出登录、删除）用失败红。 */
enum class PopupActionStyle {
    DEFAULT,
    DESTRUCTIVE,
}

/** 页面交给控制器的请求。外壳、遮罩、动作区布局都由宿主拥有。 */
sealed interface PopupRequest : PopupItem {
    val entry: PopupEntry
    val trigger: PopupTrigger?
}

/**
 * 退场动画还没走完的旧窗口，是否还能把按钮 / 返回键转成一次动作。
 *
 * 只有这次请求仍是控制器里的当前对象时才允许：
 * - 队列已经推进到别的对象（或已经清空）→ 旧窗口的动作必须丢弃，
 *   否则「退出登录」这类危险操作会在 180ms 退场期间被执行两次；
 * - 同一对象在退场期间被重新 show → 它仍是当前对象，新请求保持可操作。
 *
 * 只比较对象标识；调用方（宿主）仍需确认变体一致。
 */
fun PopupRequest.acceptsActionFrom(current: PopupItem?): Boolean =
    current?.objectId == objectId

/**
 * 对话框：一句问题 + 最多两个动作按钮，正文短。
 *
 * - 点遮罩、按返回键都等于取消；
 * - 右上角没有 ×；
 * - [body] 是内容槽，调用方可以塞富文本 / 列表；外壳与按钮区仍由宿主负责。
 *
 * 回调由宿主在关闭之后调用（先推进队列，再执行调用方的副作用），
 * 避免调用方在回调里再次 show/dismiss 时看到半关闭的状态。
 *
 * [confirmLabel] 可以为空：只有「取消」一个动作的选择框（课程类型、设置项选值）
 * 不硬造一个确认按钮，免得把「取消」画成品牌蓝的主操作。
 */
data class DialogRequest(
    override val objectId: String,
    val title: String,
    val message: String? = null,
    val body: (@Composable () -> Unit)? = null,
    val confirmLabel: String? = null,
    val dismissLabel: String? = null,
    val confirmStyle: PopupActionStyle = PopupActionStyle.DEFAULT,
    override val priority: PopupPriority = PopupPriority.NORMAL,
    override val entry: PopupEntry = PopupEntry.PROGRAMMATIC,
    override val trigger: PopupTrigger? = null,
    val onConfirm: () -> Unit,
    val onCancel: () -> Unit = {},
) : PopupRequest {
    override val variant: PopupVariant get() = PopupVariant.DIALOG
}

/**
 * 浮动卡片：内容与页面上某个对象绑定，用户要边看上下文边处理。
 *
 * - 点遮罩、返回键、右上角 × 都能关，下滑不关；
 * - 头部（角标 / 标题 / 副标题 / ×）与底部动作区固定，只有 [body] 在窗内滚动；
 * - 底部动作区最多两个按钮：[confirmLabel] 是主按钮，[dismissLabel] 是次按钮；
 *   标签为空就不画对应按钮，两个都为空时只能靠 × / 遮罩 / 返回键关闭；
 * - 次按钮默认就是「关闭」（[onDismiss]）；[onSecondary] 非空时它是一条真正的第二动作
 *   （例如「去签到」），点次按钮执行它，× / 遮罩 / 返回键仍只关闭、不触发动作；
 * - 回调由宿主在关闭之后调用（先推进队列，再执行调用方的副作用），
 *   与 [DialogRequest] 一致，避免调用方在回调里再次 show/dismiss 时看到半关闭的状态。
 *
 * 平板最大宽度、左右边距、圆角与最大高度都由宿主与 [PopupTokens] 说了算，
 * 调用方只描述内容与动作，不描述外壳。
 *
 * 两个为内容区服务的开关（默认关闭，不影响已有调用点）：
 * - [growDownward]：卡片顶边固定在打开时的位置，内容变高只向下长。签到失败列表
 *   插入新行时用它，避免居中布局让整张卡片上下弹跳（#240）。
 * - [crossfadeHeader]：角标与标题变化时做约 160ms 交叉淡入，而不是直接跳字。
 */
data class FloatingCardRequest(
    override val objectId: String,
    val title: String,
    val kicker: String? = null,
    val subtitle: String? = null,
    val body: (@Composable () -> Unit)? = null,
    val confirmLabel: String? = null,
    val confirmStyle: PopupActionStyle = PopupActionStyle.DEFAULT,
    val dismissLabel: String? = null,
    /** 卡片顶边固定、内容变高只向下长（列表插入动画用）。 */
    val growDownward: Boolean = false,
    /** 角标 / 标题变化时交叉淡入。 */
    val crossfadeHeader: Boolean = false,
    override val priority: PopupPriority = PopupPriority.NORMAL,
    override val entry: PopupEntry = PopupEntry.PROGRAMMATIC,
    override val trigger: PopupTrigger? = null,
    val onConfirm: () -> Unit = {},
    val onDismiss: () -> Unit = {},
    /** 次按钮的第二动作；为空时次按钮等同 [onDismiss]。 */
    val onSecondary: (() -> Unit)? = null,
) : PopupRequest {
    override val variant: PopupVariant get() = PopupVariant.FLOATING_CARD
}

enum class BottomSheetStyle {
    STANDARD,
    SEAT_PROTOTYPE,
}

/**
 * 底部弹层：内容多、要滚动、要浏览或选点。
 *
 * - 从底部滑入，圆角、标题和关闭按钮由宿主管理；默认显示独立拖拽把手。
 * - 默认最高 90% 屏幕可用高度，只有 [content] 滚动，[header] 与 [actions] 固定；
 * - [style] 只切换外观令牌；不另建弹窗、拖拽、动效或关闭流程。
 * - 点遮罩、返回键、右上角 ×、下滑都能关；下滑只在内容滚到顶部时响应（规则见
 *   [PopupSheetDragPolicy]）；
 * - [header] 是固定头部的自定义内容槽（课程档案用它保留原来的课程名 + 色条）。
 *   为 null 时宿主画 [title] / [subtitle]；[title] 同时也是读屏的弹层名称与焦点进入点。
 * - [actions] 是固定动作区，为 null 时不占位。
 * - [contentFillsHeight] 为 true 时不套垂直滚动，[content] 拿到弹层剩余的有界高度
 *   自己铺满。地图这类按视图框绘制、要自己接管拖拽 / 缩放手势的面板必须用它：
 *   塞进无限高的滚动容器既量不出视图框，也会把手势先交给滚动层。
 *
 * 回调由宿主在关闭之后调用（先推进队列，再执行调用方的副作用），与 [DialogRequest]
 * 的口径一致。所有关闭路径（遮罩 / 返回 / × / 下滑）都走同一个
 * [PopupController.dispatchDismiss]，退场期间重复触发只执行一次。
 */
data class BottomSheetRequest(
    override val objectId: String,
    val title: String,
    val subtitle: String? = null,
    val header: (@Composable () -> Unit)? = null,
    val content: @Composable ColumnScope.() -> Unit,
    val actions: (@Composable () -> Unit)? = null,
    /** 内容是否自己铺满剩余高度、不进入宿主的滚动容器（地图选点）。 */
    val contentFillsHeight: Boolean = false,
    override val priority: PopupPriority = PopupPriority.NORMAL,
    override val entry: PopupEntry = PopupEntry.PROGRAMMATIC,
    override val trigger: PopupTrigger? = null,
    val style: BottomSheetStyle = BottomSheetStyle.STANDARD,
    val onDismiss: () -> Unit = {},
) : PopupRequest {
    override val variant: PopupVariant get() = PopupVariant.BOTTOM_SHEET
}

/** 全屏页的返回键落到这一页时该做什么。 */
enum class FullScreenBack {
    /** 页面里有明确的返回 / 关闭，且流程此刻允许退出。 */
    CLOSE,

    /** 这个流程必须走完（首登引导、登录同步中），返回键只吞掉、不退出。 */
    BLOCK,
}

/**
 * 全屏页返回键策略：纯函数，JVM 单测直接断言。
 *
 * 两条判据缺一不可：页面自己给了关闭动作，且流程此刻不忙。登录同步中即使
 * 页面是「可关闭的覆盖层」，按返回也不该退出 —— 一次同步被返回键打断，
 * 用户看到的是「回到首页但没登进去」。
 */
object FullScreenBackPolicy {

    fun resolve(canClose: Boolean, busy: Boolean): FullScreenBack =
        if (canClose && !busy) FullScreenBack.CLOSE else FullScreenBack.BLOCK
}

/**
 * 全屏页：登录、首次引导这类「必须完成才能继续」的流程。
 *
 * - 独占屏幕，没有遮罩，也没有可点的背景；
 * - 只能走页面里明确的返回 / 关闭；返回键由 [backAction] 按流程决定；
 * - [busy] 为真（如登录同步中）时返回键只吞掉；
 * - [content] 是内容槽，页面外壳（全屏层、进出动效、读屏与焦点）由宿主负责；
 * - [trigger] 用于关闭后把焦点还给打开它的控件（没有可见触发点时为空）。
 *
 * 全屏页在宿主里用同一窗口的全屏层渲染，不用 `Dialog`：登录页的 Logo 位
 * 要被冷启动层读去做交接，独立窗口的坐标对不上。
 */
data class FullScreenRequest(
    override val objectId: String,
    val title: String,
    val content: @Composable () -> Unit = {},
    /** 页面里明确的返回 / 关闭动作；null 表示这个流程必须走完。 */
    val onClose: (() -> Unit)? = null,
    /** 流程正忙（如登录同步中）：返回键不退出。 */
    val busy: Boolean = false,
    override val priority: PopupPriority = PopupPriority.NORMAL,
    override val entry: PopupEntry = PopupEntry.PROGRAMMATIC,
    override val trigger: PopupTrigger? = null,
) : PopupRequest {
    override val variant: PopupVariant get() = PopupVariant.FULL_SCREEN

    /** 返回键落到这一页时该做什么。 */
    val backAction: FullScreenBack
        get() = FullScreenBackPolicy.resolve(canClose = onClose != null, busy = busy)
}

/**
 * 聚光灯引导（第五种变体）：把用户的注意力压到页面上的一个目标控件上。
 *
 * 请求只描述**内容与动作**，不描述绘制：
 * - [stepLabel] 是「第 1 步 / 共 4 步」这类步骤标签，读屏顺序里最先读；
 * - [title] / [body] 是气泡里的标题与正文；
 * - [anchor] 返回目标控件在**当前窗口**里的矩形（页面侧用 `Modifier.guideAnchor`
 *   注册，再由引导按步骤取 `boundsInWindow()`）。返回 null、尺寸为零或坐标不是
 *   有限数时，气泡退化为居中，不白屏；宿主不会去猜坐标；
 * - [onContinue] / [onSkip] / [onExit] 是三条动作。前两条**不会**自动关闭这一层：
 *   引导会推进到下一步并就地更新同一 [objectId] 的请求；[onExit] 由宿主关闭后执行；
 * - [primaryEnabled] 为 false 时主按钮视觉与语义都禁用（权限没齐、总开关没开），
 *   「跳过这步」仍可用。
 *
 * 返回键等同「退出」，不逐步回退；洞口内的点击落到页面控件，洞外点击被吞掉。
 * 这些都由弹窗模块负责，页面不需要自己画遮罩、挂返回键或管理焦点。
 */
data class SpotlightGuideRequest(
    override val objectId: String,
    val stepLabel: String,
    /**
     * 步骤的稳定标识（`INTRO` / `LOCATION` / …），只进验收日志，不参与绘制与文案。
     *
     * 为空时日志退回 [stepLabel]：预览 / 截图夹具不提供标识，保持原有行为。
     */
    val stepId: String = "",
    val title: String,
    val body: String,
    val anchor: () -> Rect?,
    val primaryEnabled: Boolean = true,
    val onContinue: () -> Unit = {},
    val onSkip: () -> Unit = {},
    val onExit: () -> Unit = {},
    override val priority: PopupPriority = PopupPriority.NORMAL,
    override val entry: PopupEntry = PopupEntry.PROGRAMMATIC,
    override val trigger: PopupTrigger? = null,
) : PopupRequest {
    override val variant: PopupVariant get() = PopupVariant.SPOTLIGHT_GUIDE
}
