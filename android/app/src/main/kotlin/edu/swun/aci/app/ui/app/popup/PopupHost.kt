package edu.swun.aci.app.ui.app.popup

import androidx.activity.compose.BackHandler
import android.view.View
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import edu.swun.aci.app.ui.app.motion.rememberSystemReducedMotion
import edu.swun.aci.app.ui.app.AppColors
import kotlinx.coroutines.delay

/**
 * 弹窗宿主：App 根部只挂一次，统一负责遮罩、进出动效、返回键、焦点与读屏。
 *
 * 对话框与浮动卡片用 Compose 的 [Dialog] 而不是像底部抽屉那样直接画在 Activity
 * 窗口里：Dialog 自带一个独立窗口，天然满足「焦点限制在弹窗内」与「背后页面对读屏
 * 隐藏」，返回键也先交给最上层窗口。遮罩仍然由我们画（Dialog 的系统 dim 被清零），
 * 所以 22% 浓度、圆角和动效都还是这套令牌说了算。
 *
 * 全屏页是例外：它用同一窗口的整屏层（见 [PopupFullScreen]），因为登录页的 Logo 位
 * 要和冷启动层做交接，独立窗口的坐标对不上。
 *
 * 宿主自己维护「正在显示的请求」与「可见」两个状态：队列在 dismiss 的瞬间就推进了，
 * 但退出动画要 180ms。先把旧的那张淡出，再让新的一张进场，避免两个窗口叠在一起。
 */
@Composable
fun PopupHost(
    controller: PopupController,
    /**
     * 全屏页的首次进场是否播放动效。
     *
     * 冷启动揭幕期间由冷启动层盖着：登录页要先把 Logo 位量出来交给飞行图标，
     * 外层再做一次淡入上移会让量到的矩形停在动画中间。这里让全屏页直接落位，
     * 揭幕结束后再恢复统一进出动效。
     */
    animateFullScreenEnter: Boolean = true,
) {
    val current = controller.current
    var host by remember { mutableStateOf(PopupHostState<PopupRequest>()) }
    // 神奇动画的起点（屏幕坐标）。只有真正要走 MORPH 时才非空：
    // 为空既表示「这张不形变」，也负责让宿主别去隐藏触发元素。
    var morphStart by remember { mutableStateOf<Rect?>(null) }
    var morphTriggerHidden by remember { mutableStateOf(false) }
    val hostView = LocalView.current
    val reducedMotion = rememberReducedMotion()

    LaunchedEffect(current, reducedMotion) {
        val next = current
        val previous = host.rendered
        val sameObject = previous != null && next != null && next.objectId == previous.objectId

        // 首次展示与同对象更新都由纯状态机决定。后者也覆盖「退场动画还没走完、
        // 同一个对象又被 show」：状态机会把 visible 设回 true，弹窗重新进场，
        // 不会停在「rendered 非空但 visible=false」。
        host = PopupHostStateMachine.onCurrentChange(host, next)
        // Finish the active morph when motion is disabled; enabling motion again
        // may animate a future opening, not replay this already visible card.
        if (reducedMotion && morphStart != null) {
            if (morphTriggerHidden) previous?.trigger?.onMorphVisibility?.invoke(false)
            morphTriggerHidden = false
            morphStart = null
        }
        if (previous == null || sameObject) {
            if (previous == null) {
                morphStart = beginMorph(next, reducedMotion, hostView)
                morphTriggerHidden = morphStart != null
            }
            return@LaunchedEffect
        }

        // 不同对象或关闭：等旧窗口退场完再推进。
        val motion = PopupMotionPolicy.resolve(previous.motionInput(reducedMotion))
        if (!reducedMotion) {
            delay(motion.exitDurationMs.toLong())
            // 让缩回的最后一帧画出来，再恢复触发元素并拆掉窗口。
            withFrameNanos { }
        }
        // 退场期间又来了更新的变化时，让新的 LaunchedEffect 接手，避免把旧请求写回去。
        if (controller.current?.objectId != next?.objectId) return@LaunchedEffect

        // 神奇动画反向缩回起点后，触发元素才重新出现；焦点回归在窗口拆掉后再做。
        if (morphTriggerHidden) {
            previous.trigger?.onMorphVisibility?.invoke(false)
            morphTriggerHidden = false
        }
        morphStart = null

        host = if (next == null) {
            PopupHostState()
        } else {
            PopupHostState(rendered = next, visible = true)
        }
        if (next == null) {
            // 等一帧让 Dialog 窗口真正离开，再把焦点还回去；触发控件不在时退回备用目标。
            withFrameNanos { }
            hostView.post { previous.trigger?.restoreFocus() }
        } else {
            morphStart = beginMorph(next, reducedMotion, hostView)
            morphTriggerHidden = morphStart != null
        }
    }

    val request = host.rendered ?: return
    when (request) {
        is DialogRequest -> PopupDialog(
            request = request,
            visible = host.visible,
            reducedMotion = reducedMotion,
            // 退场中的旧窗口仍可点击；dispatchAction 会确认它仍是当前请求，
            // 避免一次危险操作被执行两次（同对象被重新 show 时仍可操作，用最新回调）。
            onCancel = { controller.dispatchAction(request, confirm = false) },
            onConfirm = { controller.dispatchAction(request, confirm = true) },
        )

        is FloatingCardRequest -> {
            val planned = PopupMotionPolicy.resolve(request.motionInput(reducedMotion))
            PopupFloatingCardOrSheet(
                request = request,
                visible = host.visible,
                reducedMotion = reducedMotion,
                // 起点不可用（没有触发点 / 尺寸为零 / 通知入口 / 减弱动态）时，
                // 把策略输出的 MORPH 显式降级为淡入 + 上移，与 #234 的淡入版一致。
                motion = planned.asImplementedHostMotion(morphStart),
                morphStartScreen = morphStart,
                // 同样的闸门：× / 遮罩 / 返回键与主按钮都只在它仍是当前请求时生效。
                isStillCurrent = { (controller.current as? FloatingCardRequest)?.objectId == request.objectId },
                onDismiss = { controller.dismissFloatingCard(request) },
                onConfirm = { controller.confirmFloatingCard(request) },
                onSecondary = { controller.secondaryFloatingCard(request) },
            )
        }

        is BottomSheetRequest -> key(request.objectId) {
            PopupBottomSheet(
                request = request,
                visible = host.visible,
                reducedMotion = reducedMotion,
                // 遮罩 / 返回键 / × / 下滑四条路径共用一个受控关闭入口；
                // 退场期间重复触发只执行一次。
                isStillCurrent = { (controller.current as? BottomSheetRequest)?.objectId == request.objectId },
                onDismiss = { controller.dispatchDismiss(request) },
            )
        }

        is FullScreenRequest -> PopupFullScreen(
            request = request,
            visible = host.visible,
            reducedMotion = reducedMotion,
            animateEnter = animateFullScreenEnter,
            // 返回键先交给这一层；流程正忙或本来就没有退路时，dispatch 会吞掉。
            onBack = { controller.dispatchFullScreenClose(request) },
        )

        is SpotlightGuideRequest -> PopupSpotlightGuide(
            request = request,
            visible = host.visible,
            reducedMotion = reducedMotion,
            // 三条动作都过控制器的闸门：退场中的旧层再点一次会被丢弃。
            onContinue = { controller.continueSpotlight(request) },
            onSkip = { controller.skipSpotlight(request) },
            onExit = { controller.exitSpotlight(request) },
        )
    }
}

/**
 * 打开一张新弹窗时，判断能不能做神奇动画，并读出触发点在屏幕上的矩形。
 *
 * 返回屏幕坐标的起点矩形；null 表示照常走淡入（调用方不要去隐藏任何东西）。
 * 判定顺序与策略一致：减弱动态 / 通知入口 / 触发点不可见都在
 * [PopupMotionPolicy] 里已经否定，这里再补一条「真的拿得到一个有效矩形」。
 *
 * 隐藏触发元素不在这里做：卡片要等自己量到落定矩形、确实能画在起点上时
 * 才调用 [PopupTrigger.onMorphVisibility]，避免中间空出一帧。
 *
 * 坐标换算：`trigger.bounds` 按约定返回触发控件所在窗口的坐标（`boundsInWindow`），
 * 而 Dialog 是另一个窗口。这里先加上 App 窗口在屏幕上的原点，交给卡片再减去
 * Dialog 窗口的原点，避免状态栏 / 边到边在不同窗口里被算两次或漏算。
 */
private fun beginMorph(
    request: PopupRequest?,
    reducedMotion: Boolean,
    appView: View,
): Rect? {
    if (reducedMotion || request !is FloatingCardRequest) return null
    val trigger = request.trigger ?: return null
    if (!trigger.visible) return null
    val planned = PopupMotionPolicy.resolve(request.motionInput(reducedMotion))
    if (planned.action != PopupMotionAction.MORPH) return null

    val windowBounds = runCatching { trigger.bounds?.invoke() }.getOrNull()
    if (!PopupMorphGeometry.isUsable(windowBounds)) return null

    val location = IntArray(2)
    appView.getLocationOnScreen(location)
    return windowBounds!!.translate(
        location[0].toFloat(),
        location[1].toFloat(),
    )
}

/** Keep the popup entry point while sharing the app's live animator-scale observer. */
@Composable
internal fun rememberReducedMotion(): Boolean = rememberSystemReducedMotion()

internal fun PopupRequest.motionInput(reducedMotion: Boolean) = PopupMotionInput(
    variant = variant,
    entry = entry,
    reducedMotion = reducedMotion,
    triggerVisible = trigger?.visible == true,
)

/**
 * 宿主实际能画的动效。
 *
 * 神奇动画需要真实的起点矩形：策略说 MORPH、但宿主没拿到可用矩形（没有触发点、
 * 已滚出屏幕、尺寸为零）时，显式降级为淡入 + 轻微上移，并清掉内容延迟。
 * 降级写成独立纯函数，而不是在绘制分支里悄悄忽略 action，是为了让
 * 「策略说形变、宿主其实没做」这件事在单测里可见。
 */
internal fun PopupMotion.asImplementedHostMotion(startBounds: Rect? = null): PopupMotion =
    if (action == PopupMotionAction.MORPH && !PopupMorphGeometry.isUsable(startBounds)) {
        copy(action = PopupMotionAction.FADE_RISE, contentDelayMs = 0)
    } else {
        this
    }
internal fun PopupEasing.toComposeEasing(): Easing =
    CubicBezierEasing(x1, y1, x2, y2)

/** 统一遮罩：只承接点击，不参与读屏朗读。对话框与浮动卡片共用这一份。 */
@Composable
private fun PopupScrim(alpha: Float, onTap: () -> Unit) {
    // pointerInput(Unit) 只在首次组合挂手势，必须通过 state 读最新回调，
    // 否则同对象更新后点遮罩会落到旧请求的闭包上。
    val latestTap by rememberUpdatedState(onTap)
    Box(
        Modifier
            .fillMaxSize()
            // 语义 scrim 自带浓度（浅 / 深两套）；这里只做淡入，不动它的 alpha。
            .graphicsLayer { this.alpha = alpha }
            .background(AppColors.Scrim)
            .pointerInput(Unit) { detectTapGestures { latestTap() } }
            .clearAndSetSemantics { },
    )
}

/** 焦点回归是尽力而为：触发控件可能已经随列表滚走，请求不到就退到备用目标。 */
private fun PopupTrigger.restoreFocus() {
    val restored = returnFocus?.let { runCatching { it.requestFocus() }.isSuccess } ?: false
    if (!restored) {
        fallback?.let { runCatching { it.requestFocus() } }
    }
}

/**
 * 全屏页：同一窗口里的整屏层，不是独立 `Dialog` 窗口。
 *
 * 为什么不和对话框一样用 `Dialog`：登录页的 Logo 位由 `onGloballyPositioned`
 * 报给冷启动层做交接，独立窗口的 `boundsInRoot()` 属于另一个窗口，飞过去会错位；
 * 冷启动层也画在本窗口里，独立窗口会把它整个盖住。全屏页因此画在宿主里，
 * 遮罩、动效、返回键与焦点仍由这一层统一负责。
 *
 * 没有遮罩，也没有背景点击关闭：只能走页面里明确的返回 / 关闭。返回键交给
 * [onBack]（控制器会再确认这次展示仍是当前对象、且流程允许退出）。
 */
@Composable
private fun PopupFullScreen(
    request: FullScreenRequest,
    visible: Boolean,
    reducedMotion: Boolean,
    animateEnter: Boolean,
    onBack: () -> Unit,
) {
    val motion = PopupMotionPolicy.resolve(request.motionInput(reducedMotion))
    val easing = motion.easing?.toComposeEasing() ?: LinearEasing
    val enterMs = motion.enterDurationMs
    val exitMs = motion.exitDurationMs
    val transition = remember(request.objectId) { MutableTransitionState(false) }
    val paneFocus = remember { FocusRequester() }
    val risePx = with(LocalDensity.current) { PopupTokens.FullScreenEnterRise.roundToPx() }

    LaunchedEffect(visible, request.objectId) { transition.targetState = visible }
    LaunchedEffect(request.objectId) {
        // 等一帧，确保整屏内容已经挂上，再把焦点送进这一页。
        withFrameNanos { }
        runCatching { paneFocus.requestFocus() }
    }
    // 返回键始终由这一层接住：流程不允许退出时什么也不做，但不把按键漏给页面导航。
    BackHandler { onBack() }

    AnimatedVisibility(
        visibleState = transition,
        modifier = Modifier.fillMaxSize(),
        enter = if (reducedMotion || !animateEnter) {
            EnterTransition.None
        } else {
            fadeIn(tween(enterMs, easing = easing)) +
                slideInVertically(tween(enterMs, easing = easing)) { risePx }
        },
        exit = if (reducedMotion) {
            ExitTransition.None
        } else {
            fadeOut(tween(exitMs, easing = easing)) +
                slideOutVertically(tween(exitMs, easing = easing)) { risePx }
        },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                // 全屏页自己就是整块不透明底：没有遮罩，也不让背后的页面透出来。
                .background(AppColors.Page)
                .focusGroup()
                .focusRequester(paneFocus)
                .focusable()
                .semantics { paneTitle = request.title },
        ) {
            request.content()
        }
    }
}

@Composable
private fun PopupDialog(
    request: DialogRequest,
    visible: Boolean,
    reducedMotion: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val motion = PopupMotionPolicy.resolve(request.motionInput(reducedMotion))
    val easing = motion.easing?.toComposeEasing() ?: LinearEasing
    val enterMs = motion.enterDurationMs
    val exitMs = motion.exitDurationMs
    val transition = remember(request.objectId) { MutableTransitionState(false) }
    val titleFocus = remember { FocusRequester() }
    val scrim = remember { Animatable(0f) }
    val latestCancel by rememberUpdatedState(onCancel)

    LaunchedEffect(visible, request.objectId) { transition.targetState = visible }
    LaunchedEffect(visible, reducedMotion) {
        val target = if (visible) PopupTokens.ScrimAlpha else 0f
        if (reducedMotion) {
            scrim.snapTo(target)
        } else {
            scrim.animateTo(
                targetValue = target,
                animationSpec = tween(if (visible) enterMs else exitMs, easing = easing),
            )
        }
    }
    LaunchedEffect(request.objectId) {
        // 等一帧，确保 Dialog 窗口和标题节点都已经挂上。
        withFrameNanos { }
        runCatching { titleFocus.requestFocus() }
    }

    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            windowTitle = request.title,
        ),
    ) {
        // 系统 Dialog 自带一层 dim，会叠加到我们的 22% 遮罩上；清零，只保留自己的视觉口径。
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { dialogWindow?.setDimAmount(0f) }

        Box(Modifier.fillMaxSize()) {
            // 遮罩只负责承接点击，不参与读屏朗读。
            PopupScrim(alpha = scrim.value, onTap = latestCancel)
            AnimatedVisibility(
                visibleState = transition,
                modifier = Modifier.fillMaxSize(),
                enter = if (reducedMotion) {
                    EnterTransition.None
                } else {
                    fadeIn(tween(enterMs, easing = easing)) +
                        scaleIn(
                            initialScale = PopupTokens.DialogEnterScale,
                            animationSpec = tween(enterMs, easing = easing),
                        )
                },
                exit = if (reducedMotion) {
                    ExitTransition.None
                } else {
                    fadeOut(tween(exitMs, easing = easing)) +
                        scaleOut(
                            targetScale = PopupTokens.DialogEnterScale,
                            animationSpec = tween(exitMs, easing = easing),
                        )
                },
            ) {
                BoxWithConstraints(
                    Modifier.fillMaxSize().safeDrawingPadding(),
                    contentAlignment = Alignment.Center,
                ) {
                    DialogCard(
                        request = request,
                        titleFocus = titleFocus,
                        onCancel = onCancel,
                        onConfirm = onConfirm,
                        maxHeight = maxHeight,
                    )
                }
            }
        }
    }
}

/**
 * 浮动卡片的落点选择（#231 §9）：可用宽度不足 360dp、或横屏可用高度不足 480dp
 * 时，同一份内容改用底部弹层的壳渲染；其余情况仍是浮动卡片。
 *
 * 这里用宿主拿到的实际可用宽高（已扣掉系统栏）调用 [FloatingCardLayoutPolicy]，
 * 而不是读设备方向：分屏、折叠屏内屏、自由窗口都能得到与真实视口一致的结果。
 */
@Composable
private fun PopupFloatingCardOrSheet(
    request: FloatingCardRequest,
    visible: Boolean,
    reducedMotion: Boolean,
    motion: PopupMotion,
    morphStartScreen: Rect?,
    isStillCurrent: () -> Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onSecondary: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val insets = WindowInsets.safeDrawing.asPaddingValues()
        val direction = LocalLayoutDirection.current
        val availableWidth =
            (maxWidth - insets.calculateLeftPadding(direction) - insets.calculateRightPadding(direction)).value
        val availableHeight =
            (maxHeight - insets.calculateTopPadding() - insets.calculateBottomPadding()).value
        when (FloatingCardLayoutPolicy.resolve(availableWidth, availableHeight)) {
            FloatingCardLayout.FLOATING_CARD -> PopupFloatingCard(
                request = request,
                visible = visible,
                motion = motion,
                morphStartScreen = morphStartScreen,
                onDismiss = onDismiss,
                onConfirm = onConfirm,
                onSecondary = onSecondary,
            )

            // 小屏 / 横屏：同一份标题、正文与按钮，换底部弹层的壳（#231 用户故事 27）。
            FloatingCardLayout.BOTTOM_SHEET -> FloatingCardBottomSheet(
                request = request,
                visible = visible,
                reducedMotion = reducedMotion,
                isStillCurrent = isStillCurrent,
                onDismiss = onDismiss,
                onConfirm = onConfirm,
                onSecondary = onSecondary,
            )
        }
    }
}

/**
 * 浮动卡片的底部弹层形态：复用 [PopupBottomSheet] 的壳（把手、滑入滑出、×、
 * 下滑关闭），内容仍是 [FloatingCardRequest] 的标题 / 正文 / 动作区。
 */
@Composable
private fun FloatingCardBottomSheet(
    request: FloatingCardRequest,
    visible: Boolean,
    reducedMotion: Boolean,
    isStillCurrent: () -> Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onSecondary: () -> Unit,
) {
    val hasActions = request.dismissLabel != null || request.confirmLabel != null
    val sheetRequest = BottomSheetRequest(
        objectId = request.objectId,
        title = request.title,
        onDismiss = onDismiss,
        header = { FloatingCardSheetHeader(request) },
        content = { request.body?.invoke() },
        actions = if (hasActions) {
            { FloatingCardFooter(request, onDismiss, onConfirm, onSecondary) }
        } else {
            null
        },
    )
    PopupBottomSheet(
        request = sheetRequest,
        visible = visible,
        reducedMotion = reducedMotion,
        isStillCurrent = isStillCurrent,
        onDismiss = onDismiss,
    )
}

/** 底部弹层形态的头部：角标 / 标题 / 副标题与浮动卡片一致，× 由弹层壳提供。 */
@Composable
private fun FloatingCardSheetHeader(request: FloatingCardRequest) {
    Column(Modifier.fillMaxWidth()) {
        request.kicker?.let { kicker ->
            Text(
                text = kicker,
                color = AppColors.Ink3,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.4.sp,
                modifier = Modifier.padding(bottom = 5.dp),
            )
        }
        Text(
            text = request.title,
            color = AppColors.Ink,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        request.subtitle?.let { subtitle ->
            Text(
                text = subtitle,
                color = AppColors.Ink3,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/**
 * 浮动卡片：有可用触发点时走神奇动画（#235），否则保持 #234 的淡入 + 8dp 上移。
 *
 * 承载方式与对话框一致：独立 Dialog 窗口负责焦点限制、背后页面隐藏与返回键；
 * 遮罩仍由宿主画，浓度由语义 scrim 自带 alpha 决定。走哪条路由
 * [PopupMotion.asImplementedHostMotion] 的结论决定，绘制分支不再自己猜。
 */
@Composable
private fun PopupFloatingCard(
    request: FloatingCardRequest,
    visible: Boolean,
    motion: PopupMotion,
    morphStartScreen: Rect?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onSecondary: () -> Unit,
) {
    val instant = motion.action == PopupMotionAction.INSTANT
    val morph = motion.action == PopupMotionAction.MORPH && morphStartScreen != null
    val easing = motion.easing?.toComposeEasing() ?: LinearEasing
    val enterMs = motion.enterDurationMs
    val exitMs = motion.exitDurationMs
    val risePx = with(LocalDensity.current) { PopupTokens.FloatingCardEnterRise.roundToPx() }
    val transition = remember(request.objectId) { MutableTransitionState(false) }
    val titleFocus = remember { FocusRequester() }
    val scrim = remember { Animatable(0f) }
    val latestDismiss by rememberUpdatedState(onDismiss)

    LaunchedEffect(visible, request.objectId) { transition.targetState = visible }
    LaunchedEffect(visible, motion) {
        val target = if (visible) PopupTokens.ScrimAlpha else 0f
        if (instant) {
            scrim.snapTo(target)
        } else {
            scrim.animateTo(
                targetValue = target,
                animationSpec = tween(if (visible) enterMs else exitMs, easing = easing),
            )
        }
    }
    if (!morph) {
        LaunchedEffect(request.objectId) {
            // 等一帧，确保 Dialog 窗口和标题节点都已经挂上，再把焦点送进标题。
            withFrameNanos { }
            runCatching { titleFocus.requestFocus() }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            // 点遮罩、返回键都能关；下滑不关（宿主没有实现下滑手势）。
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            windowTitle = request.title,
        ),
    ) {
        // 系统 Dialog 自带一层 dim，会叠加到自己的 22% 遮罩上；清零，只保留模块令牌。
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { dialogWindow?.setDimAmount(0f) }

        Box(Modifier.fillMaxSize()) {
            PopupScrim(alpha = scrim.value, onTap = latestDismiss)
            BoxWithConstraints(
                Modifier.fillMaxSize().safeDrawingPadding(),
                contentAlignment = Alignment.Center,
            ) {
                // 卡片底边停在导航栏上方 16dp，顶部也留同样的间距。
                val maxCardHeight = (
                    maxHeight - PopupTokens.FloatingCardVerticalMargin * 2
                    ).coerceAtLeast(0.dp)
                if (morph) {
                    MorphFloatingCard(
                        request = request,
                        titleFocus = titleFocus,
                        maxHeight = maxCardHeight,
                        visible = visible,
                        motion = motion,
                        startScreen = morphStartScreen!!,
                        onDismiss = onDismiss,
                        onConfirm = onConfirm,
                        onSecondary = onSecondary,
                    )
                } else {
                    AnimatedVisibility(
                        visibleState = transition,
                        modifier = Modifier.fillMaxSize(),
                        enter = if (instant) {
                            EnterTransition.None
                        } else {
                            fadeIn(tween(enterMs, easing = easing)) +
                                slideInVertically(
                                    animationSpec = tween(enterMs, easing = easing),
                                    initialOffsetY = { risePx },
                                )
                        },
                        exit = if (instant) {
                            ExitTransition.None
                        } else {
                            fadeOut(tween(exitMs, easing = easing))
                        },
                    ) {
                        FloatingCard(
                            request = request,
                            titleFocus = titleFocus,
                            maxHeight = maxCardHeight,
                            reducedMotion = instant,
                            onDismiss = onDismiss,
                            onConfirm = onConfirm,
                            onSecondary = onSecondary,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 神奇动画的卡片。
 *
 * 卡片按最终位置和尺寸正常布局，再用 graphicsLayer 缩放 / 平移到触发点矩形与
 * 最终矩形之间的插值位置；内容在 [PopupMorphGeometry.contentFade] 给出的延迟后淡入。
 * 这样形变只影响绘制，滚动区、最大高度与底部动作区仍按落定后的尺寸工作。
 *
 * 起点用屏幕坐标传入，这里减去 Dialog 窗口在屏幕上的原点后再参与插值，
 * 与触发元素所在窗口的坐标口径对齐。
 */
@Composable
private fun MorphFloatingCard(
    request: FloatingCardRequest,
    titleFocus: FocusRequester,
    maxHeight: Dp,
    visible: Boolean,
    motion: PopupMotion,
    startScreen: Rect,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onSecondary: () -> Unit,
) {
    val easing = motion.easing?.toComposeEasing() ?: LinearEasing
    val dialogView = LocalView.current
    val start = remember(startScreen, dialogView) {
        val location = IntArray(2)
        dialogView.getLocationOnScreen(location)
        startScreen.translate(-location[0].toFloat(), -location[1].toFloat())
    }
    var end by remember { mutableStateOf<Rect?>(null) }
    val progress = remember { Animatable(0f) }
    val contentAlpha = remember { Animatable(0f) }
    val fade = remember(motion) {
        PopupMorphGeometry.contentFade(motion.enterDurationMs, motion.contentDelayMs)
    }

    // 量到落定矩形、卡片确实能画在起点上时，才隐藏触发元素：
    // 两者在同一帧交接，不会出现「触发元素没了、卡片还没出来」的空档。
    LaunchedEffect(end) {
        if (end == null) return@LaunchedEffect
        runCatching { request.trigger?.onMorphVisibility?.invoke(true) }
    }

    // 先量到卡片的最终矩形，再开始形变；否则第一帧会画在最终位置。
    LaunchedEffect(visible, end) {
        if (end == null) return@LaunchedEffect
        if (visible) {
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(motion.enterDurationMs, easing = easing),
            )
            // 形变落定后才把焦点送进标题（父规格 #231「动画结束后焦点进卡片」）。
            runCatching { titleFocus.requestFocus() }
        } else {
            // 关闭时内容立即消失，卡片本身反向缩回，避免文字跟着一起被压扁。
            contentAlpha.snapTo(0f)
            progress.animateTo(
                targetValue = 0f,
                animationSpec = tween(motion.exitDurationMs, easing = easing),
            )
        }
    }

    // 内容延迟淡入；与形变同时开始，只比外壳晚 [fade.delayMs]。
    LaunchedEffect(visible, end, fade) {
        if (!visible || end == null) return@LaunchedEffect
        contentAlpha.snapTo(0f)
        contentAlpha.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = fade.durationMs.coerceAtLeast(1),
                delayMillis = fade.delayMs,
                easing = easing,
            ),
        )
    }

    FloatingCard(
        request = request,
        titleFocus = titleFocus,
        maxHeight = maxHeight,
        reducedMotion = false,
        contentAlpha = { contentAlpha.value },
        onDismiss = onDismiss,
        onConfirm = onConfirm,
        onSecondary = onSecondary,
        modifier = Modifier
            // 第一次测量发生在变换仍是恒等的时候，拿到的就是卡片落定后的矩形；
            // 之后不再覆盖，避免把缩放后的视觉矩形当成布局矩形。
            .onGloballyPositioned { coordinates ->
                if (end == null) end = coordinates.boundsInRoot()
            }
            .graphicsLayer {
                val cardBounds = end
                if (cardBounds == null || !PopupMorphGeometry.isUsable(cardBounds)) {
                    // 还没量到最终矩形（或极端小窗里量出零尺寸）：先别把卡片画在落定位置。
                    alpha = 0f
                } else {
                    val transform = PopupMorphGeometry.layerTransform(
                        start = start,
                        end = cardBounds,
                        t = progress.value,
                    )
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = transform.scaleX
                    scaleY = transform.scaleY
                    translationX = transform.translationX
                    translationY = transform.translationY
                }
            },
    )
}

@Composable
private fun FloatingCard(
    request: FloatingCardRequest,
    titleFocus: FocusRequester,
    maxHeight: Dp,
    reducedMotion: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onSecondary: () -> Unit,
    contentAlpha: () -> Float = { 1f },
    modifier: Modifier = Modifier,
) {
    val corner = RoundedCornerShape(PopupTokens.FloatingCardCorner)
    // 底部动作区叠在滚动内容之上；按它实测高度给内容留 padding，最后一行才不会被盖住。
    var footerHeightPx by remember { mutableIntStateOf(0) }
    val footerHeight = with(LocalDensity.current) { footerHeightPx.toDp() }
    val density = LocalDensity.current
    val growth = remember(request.objectId) { FloatingCardGrowth() }
    val scrollState = rememberScrollState()
    val contentGapPx = with(density) { PopupTokens.FloatingCardContentGap.roundToPx() }
    // 内容区滚动状态交给正文（#240）：列表超过最大高度后靠它把新行滚进可见区域，
    // 底部被固定动作区盖住的高度每次都读实测值。
    val contentScroll = remember(scrollState) {
        PopupContentScroll(scrollState) { footerHeightPx + contentGapPx }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PopupTokens.SideMargin),
        // 平板最大宽度 560dp 后居中，不贴左边缘。
        contentAlignment = Alignment.Center,
    ) {
        Column(
            // [modifier] 必须放在最外层：神奇动画的 graphicsLayer 要罩住背景、阴影与内容，
            // 否则只会缩放正文，白色卡片本体不动。
            modifier
                .layout { measurable, constraints ->
                    val child = measurable.measure(constraints)
                    val dy = if (request.growDownward) {
                        growth.verticalOffsetPx(child.height, maxHeight.roundToPx())
                    } else 0
                    layout(child.width, child.height) { child.placeRelative(0, dy) }
                }
                .widthIn(max = PopupTokens.MaxContentWidth)
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .shadow(
                    elevation = 24.dp,
                    shape = corner,
                    ambientColor = AppColors.Shadow,
                    spotColor = AppColors.Shadow,
                )
                .clip(corner)
                .background(AppColors.Raised)
                // 让整张卡片成为命中目标：点在标题 / 正文空白处时不会被当成「点遮罩」。
                // 这里只占位、不消费事件，子节点的滚动与按钮照常工作。
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent()
                    }
                }
                .focusGroup()
                // 标题作为这个弹窗的可访问名称；读屏进入窗口时会先报它。
                .semantics { paneTitle = request.title },
        ) {
            FloatingCardHeader(
                request = request,
                titleFocus = titleFocus,
                onDismiss = onDismiss,
                contentAlpha = contentAlpha,
                reducedMotion = reducedMotion,
            )
            Box(
                Modifier
                    .weight(1f, fill = false)
                    .graphicsLayer { alpha = contentAlpha() },
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(scrollState)
                        .padding(
                            bottom = footerHeight + PopupTokens.FloatingCardContentGap,
                        ),
                ) {
                    CompositionLocalProvider(LocalPopupContentScroll provides contentScroll) {
                        request.body?.invoke()
                    }
                }
                FloatingCardFooter(
                    request = request,
                    onDismiss = onDismiss,
                    onConfirm = onConfirm,
                    onSecondary = onSecondary,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .onSizeChanged { footerHeightPx = it.height },
                )
            }
        }
    }
}

/** 固定头部：角标、标题、副标题与右上角 ×；只有正文滚动。 */
@Composable
private fun FloatingCardHeader(
    request: FloatingCardRequest,
    titleFocus: FocusRequester,
    onDismiss: () -> Unit,
    contentAlpha: () -> Float = { 1f },
    reducedMotion: Boolean = false,
) {
    // 列表增删时角标与标题会换字（#240）：约 160ms 交叉淡入，不做数字滚动。
    // 标题外面留一层稳定的焦点节点，交叉淡入换的是文字，不会把焦点一起换掉。
    val crossfade = request.crossfadeHeader && !reducedMotion
    val crossfadeSpec = remember {
        tween<Float>(
            durationMillis = PopupTokens.ListHeaderCrossfadeMs,
            easing = PopupTokens.Easing.toComposeEasing(),
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = contentAlpha() }
            .padding(start = 22.dp, end = 10.dp, top = 18.dp, bottom = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            request.kicker?.let { kicker ->
                if (crossfade) {
                    Crossfade(
                        targetState = kicker,
                        animationSpec = crossfadeSpec,
                        label = "floatingCardKicker",
                        modifier = Modifier.padding(bottom = 5.dp),
                    ) { text ->
                        Text(
                            text = text,
                            color = AppColors.Ink3,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.4.sp,
                        )
                    }
                } else {
                    Text(
                        text = kicker,
                        color = AppColors.Ink3,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.4.sp,
                        modifier = Modifier.padding(bottom = 5.dp),
                    )
                }
            }
            Box(
                Modifier
                    .focusRequester(titleFocus)
                    .focusable()
                    // 合并子节点：读屏把标题读成一个 heading，而不是一个空标题 + 一段正文。
                    .semantics(mergeDescendants = true) { heading() },
            ) {
                if (crossfade) {
                    Crossfade(
                        targetState = request.title,
                        animationSpec = crossfadeSpec,
                        label = "floatingCardTitle",
                    ) { text ->
                        Text(
                            text = text,
                            color = AppColors.Ink,
                            fontSize = 18.sp,
                            lineHeight = 24.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                } else {
                    Text(
                        text = request.title,
                        color = AppColors.Ink,
                        fontSize = 18.sp,
                        lineHeight = 24.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            request.subtitle?.let { subtitle ->
                Text(
                    text = subtitle,
                    color = AppColors.Ink3,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        FloatingCardCloseButton(onClick = onDismiss)
    }
}

/**
 * 右上角关闭：32dp 圆底是视觉尺寸，外面套 48dp 可点区域，满足最小触控目标。
 */
@Composable
private fun FloatingCardCloseButton(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(
                role = Role.Button,
                onClickLabel = "关闭",
                onClick = onClick,
            )
            .semantics { contentDescription = "关闭" },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(AppColors.Sel),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(15.dp)) {
                val s = size.width
                drawLine(
                    color = AppColors.Ink3,
                    start = Offset(s * 0.08f, s * 0.08f),
                    end = Offset(s * 0.92f, s * 0.92f),
                    strokeWidth = 2.2f,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = AppColors.Ink3,
                    start = Offset(s * 0.92f, s * 0.08f),
                    end = Offset(s * 0.08f, s * 0.92f),
                    strokeWidth = 2.2f,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

/** 固定底部动作区：次按钮在左、主按钮在右；两个标签都为空时不占位。 */
@Composable
private fun FloatingCardFooter(
    request: FloatingCardRequest,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onSecondary: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasSecondary = request.dismissLabel != null
    val hasPrimary = request.confirmLabel != null
    if (!hasSecondary && !hasPrimary) return

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(AppColors.Raised),
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            request.dismissLabel?.let { label ->
                PopupTextButton(
                    label = label,
                    color = AppColors.Ink2,
                    // 次按钮有真正的第二动作时走它；否则次按钮就是「关闭」。
                    onClick = if (request.onSecondary != null) onSecondary else onDismiss,
                )
            }
            request.confirmLabel?.let { label ->
                FloatingCardPrimaryButton(
                    label = label,
                    destructive = request.confirmStyle == PopupActionStyle.DESTRUCTIVE,
                    onClick = onConfirm,
                )
            }
        }
    }
}

@Composable
private fun FloatingCardPrimaryButton(
    label: String,
    destructive: Boolean,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            // 失败按钮用失败填充语义：浅色深砖红配白字，深色提亮红配深字。
            containerColor = if (destructive) AppColors.BadFill else AppColors.Primary,
            contentColor = if (destructive) AppColors.OnBadFill else AppColors.OnPrimary,
        ),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
    ) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun DialogCard(
    request: DialogRequest,
    titleFocus: FocusRequester,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    maxHeight: Dp = Dp.Unspecified,
) {
    val corner = RoundedCornerShape(PopupTokens.DialogCorner)
    val contentScroll = key(request.objectId) { rememberScrollState() }
    Box(Modifier.fillMaxWidth().padding(horizontal = PopupTokens.SideMargin)) {
        Column(
            Modifier
                .widthIn(max = PopupTokens.MaxContentWidth)
                .fillMaxWidth()
                .then(if (maxHeight.isSpecified) Modifier.heightIn(max = maxHeight) else Modifier)
                .shadow(
                    elevation = 24.dp,
                    shape = corner,
                    ambientColor = AppColors.Shadow,
                    spotColor = AppColors.Shadow,
                )
                .clip(corner)
                .background(AppColors.Raised)
                .focusGroup()
                // 标题作为这个弹窗的可访问名称；读屏进入窗口时会先报它。
                .semantics { paneTitle = request.title },
        ) {
            Text(
                text = request.title,
                color = AppColors.Ink,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(titleFocus)
                    .focusable()
                    .semantics { heading() }
                    .padding(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 8.dp),
            )
            if (request.message != null || request.body != null) {
                Column(
                    Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(contentScroll),
                ) {
                    request.message?.let { text ->
                        Text(
                            text = text,
                            color = AppColors.Ink3,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 4.dp),
                        )
                    }
                    request.body?.invoke()
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                request.dismissLabel?.let { label ->
                    PopupTextButton(
                        label = label,
                        color = AppColors.Ink2,
                        onClick = onCancel,
                    )
                }
                request.confirmLabel?.let { label ->
                    // 文字按钮在深色面上要读得清：用链接档（深色是提亮档），
                    // 失败用失败红本身，提亮后在暖灰面上仍达标。
                    PopupTextButton(
                        label = label,
                        color = if (request.confirmStyle == PopupActionStyle.DESTRUCTIVE) {
                            AppColors.Bad
                        } else {
                            AppColors.PrimaryInk
                        },
                        onClick = onConfirm,
                    )
                }
            }
        }
    }
}

@Composable
private fun PopupTextButton(
    label: String,
    color: Color,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = color),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}
