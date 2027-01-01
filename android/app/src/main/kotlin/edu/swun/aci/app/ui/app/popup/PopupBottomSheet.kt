package edu.swun.aci.app.ui.app.popup

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import edu.swun.aci.app.ui.app.AppColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 底部弹层的宿主绘制：遮罩、滑入滑出、顶部圆角、拖拽把手、固定头 / 滚动体 / 固定动作区。
 *
 * 承载方式和对话框变体一致，用的是 Compose 的 [Dialog]：独立窗口天然满足「焦点限制
 * 在弹层内」与「背后页面对读屏隐藏」，返回键也先交给最上层窗口。遮罩仍由我们画
 * （系统 dim 清零），浓度 / 圆角 / 时长都只由 [PopupTokens] 决定。
 *
 * 高度：最高占窗口高度的 90%，并再避开状态栏；内容短时按内容高，不撑成半屏空白。
 * 默认只有正文滚动；头部（把手、标题、×）与动作区固定。底部用导航栏 inset 留白，
 * 白底仍然铺到屏幕底边，避免手势区下方露出一条缝。
 *
 * [BottomSheetRequest.contentFillsHeight] 为 true 时（地图选点）不套滚动容器：
 * 内容区直接拿到「头部 / 动作区之外」的有界高度并铺满，地图才能按视图框绘制，
 * 垂直拖拽也先落到地图自己的手势上，而不是被宿主的滚动层截走。
 *
 * 关闭路径（遮罩 / 返回 / × / 下滑）全部交给 [PopupController.dispatchDismiss]，
 * 退场期间重复触发只执行一次；焦点回归由 [PopupHost] 统一负责。
 */
@Composable
internal fun PopupBottomSheet(
    request: BottomSheetRequest,
    visible: Boolean,
    reducedMotion: Boolean,
    isStillCurrent: () -> Boolean = { false },
    onDismiss: () -> Unit,
) {
    val motion = PopupMotionPolicy.resolve(request.motionInput(reducedMotion))
    val easing = motion.easing?.toComposeEasing() ?: LinearEasing
    val enterMs = motion.enterDurationMs
    val exitMs = motion.exitDurationMs
    val scrim = remember { Animatable(0f) }
    val slide = remember { Animatable(0f) }
    val titleFocus = remember { FocusRequester() }
    // 弹层内容与下拉位移都按请求对象隔离：连续换弹层时不能把上一张的
    // 滚动位置或下拉位移带到下一张，否则新弹层会整体下沉错位。
    val scroll = remember(request.objectId) { ScrollState(0) }
    var pullPx by remember(request.objectId) { mutableFloatStateOf(0f) }
    // Direct manipulation owns pullPx. Only an already released sheet owns tailPx.
    var tailPx by remember(request.objectId) { mutableFloatStateOf(0f) }
    var settleJob by remember(request.objectId) { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val latestReduced by rememberUpdatedState(reducedMotion)
    val latestDismiss by rememberUpdatedState(onDismiss)
    val latestIsCurrent by rememberUpdatedState(isStillCurrent)
    val density = LocalDensity.current
    val dismissPx = with(density) { PopupTokens.BottomSheetDismissDistance.toPx() }
    val flingPx = with(density) { PopupTokens.BottomSheetFlingVelocity.toPx() }
    val minimumDragPx = with(density) { PopupTokens.BottomSheetMinDragDistance.toPx() }

    fun returnReleasedOffset() {
        val released = tailPx
        if (released <= 0f) return
        settleJob?.cancel()
        settleJob = scope.launch {
            animate(released, 0f, animationSpec = tween(PopupTokens.ExitMs, easing = easing)) { value, _ ->
                tailPx = value
            }
        }
    }

    LaunchedEffect(visible, reducedMotion) {
        val scrimTarget = if (visible) PopupTokens.ScrimAlpha else 0f
        val slideTarget = if (visible) 1f else 0f
        if (reducedMotion) {
            settleJob?.cancel()
            tailPx = 0f
            scrim.snapTo(scrimTarget)
            slide.snapTo(slideTarget)
        } else {
            val duration = if (visible) enterMs else exitMs
            // A matching request may reopen before its dismissal animation has finished.
            if (visible && pullPx == 0f) returnReleasedOffset()
            launch { scrim.animateTo(scrimTarget, tween(duration, easing = easing)) }
            slide.animateTo(slideTarget, tween(duration, easing = easing))
        }
    }
    LaunchedEffect(request.objectId) {
        // 等一帧，确保 Dialog 窗口与标题节点都已经挂上。
        withFrameNanos { }
        runCatching { titleFocus.requestFocus() }
    }

    fun drag(delta: Float): Float {
        val current = pullPx + tailPx
        if (!PopupSheetDragPolicy.respondsToDrag(scroll.value <= 0, current, delta)) return 0f
        settleJob?.cancel()
        val next = (current + delta).coerceAtLeast(0f)
        tailPx = 0f
        pullPx = next
        return next - current
    }

    // Transfer the exact displayed offset on release, instead of jumping to rest before exit.
    val settle: (Float) -> Boolean = { velocityY ->
        val released = pullPx + tailPx
        val dismiss = PopupSheetDragPolicy.shouldDismiss(released, dismissPx, velocityY, flingPx, minimumDragPx)
        settleJob?.cancel()
        pullPx = 0f
        tailPx = if (latestReduced) 0f else released
        if (dismiss) latestDismiss()
        // The dismissal callback can synchronously reopen the same request.
        // Visibility never changes in this case, so its effect cannot reset the offset.
        val closed = dismiss && !latestIsCurrent()
        if (!closed) returnReleasedOffset()
        closed
    }
    val latestDrag by rememberUpdatedState<(Float) -> Float> { delta -> drag(delta) }
    val latestSettle by rememberUpdatedState(settle)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            windowTitle = request.title,
        ),
    ) {
        // 系统 Dialog 自带一层 dim，清零，遮罩浓度只由令牌决定。
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { dialogWindow?.setDimAmount(0f) }

        BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
            val statusBarTop = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
            // Dialog 窗口正常情况下是整屏约束；万一拿到无界高度，退到屏幕高度，
            // 否则下面 Column 里的 weight 会因为没有上界而崩。
            val availableHeight = if (maxHeight.value.isInfinite()) {
                LocalConfiguration.current.screenHeightDp.dp
            } else {
                maxHeight
            }
            val maxSheet = (availableHeight * PopupTokens.BottomSheetMaxHeightFraction)
                .coerceAtMost((availableHeight - statusBarTop - 8.dp).coerceAtLeast(0.dp))

            // 遮罩只负责承接点击，不参与读屏朗读。
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = scrim.value }
                    .background(AppColors.Scrim)
                    .pointerInput(Unit) { detectTapGestures { latestDismiss() } }
                    .clearAndSetSemantics { },
            )

            val pullConnection = remember(scroll, dismissPx, flingPx, minimumDragPx) {
                object : NestedScrollConnection {
                    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                        if (source != NestedScrollSource.UserInput) return Offset.Zero
                        return Offset(0f, latestDrag(available.y))
                    }

                    override suspend fun onPreFling(available: Velocity): Velocity {
                        if (pullPx <= 0f) return Velocity.Zero
                        val shouldClose = latestSettle(available.y)
                        return if (shouldClose) available else Velocity.Zero
                    }
                }
            }

            val handleDrag = rememberDraggableState { delta -> latestDrag(delta) }

            Box(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .heightIn(max = maxSheet)
                    .graphicsLayer {
                        translationY = PopupSheetDragPolicy.offset(size.height, slide.value, pullPx + tailPx)
                    }
                    .nestedScroll(pullConnection)
                    // 面板自己吃掉点按：否则点在面板空白处会穿透到下层遮罩，把弹层关掉。
                    .pointerInput(Unit) { detectTapGestures(onTap = {}) }
                    .clip(
                        RoundedCornerShape(
                            topStart = PopupTokens.BottomSheetCorner,
                            topEnd = PopupTokens.BottomSheetCorner,
                        ),
                    )
                    .background(AppColors.Raised)
                    .focusGroup()
                    // 标题作为这个弹层的可访问名称；读屏进入窗口时会先报它。
                    .semantics { paneTitle = request.title },
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(
                            start = PopupTokens.BottomSheetHorizontalPadding,
                            end = PopupTokens.BottomSheetHorizontalPadding,
                            top = 10.dp,
                            bottom = 20.dp,
                        ),
                ) {
                    SheetGrip(onDragState = handleDrag, onDragStopped = { latestSettle(it) })
                    SheetHeader(request = request, titleFocus = titleFocus)
                    if (request.contentFillsHeight) {
                        // 铺满模式：内容自己量有界高度（地图视图框依赖它），不套滚动。
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        ) {
                            request.content(this)
                        }
                    } else {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(scroll),
                        ) {
                            request.content(this)
                        }
                    }
                    request.actions?.let { actions ->
                        Box(Modifier.fillMaxWidth().padding(top = 12.dp)) { actions() }
                    }
                }
                SheetCloseButton(
                    onClick = onDismiss,
                    // 48dp 触控区 + 32dp 视觉圆；内边距让圆仍落在原型的 top 10 / right 12。
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 2.dp, end = 4.dp),
                )
            }
        }
    }
}

/** 顶部拖拽把手（原型 .grip：36×4、#d8dde4、高 26）。 */
@Composable
private fun SheetGrip(
    onDragState: DraggableState,
    onDragStopped: (Float) -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(26.dp)
            .testTag("popup-sheet-grip")
            .draggable(
                orientation = Orientation.Vertical,
                state = onDragState,
                onDragStopped = { velocity -> onDragStopped(velocity) },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .width(36.dp)
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(AppColors.TrackFill),
        )
    }
}

/** 固定头部：调用方给了 [BottomSheetRequest.header] 就画它，否则画标题 / 副标题。 */
@Composable
private fun SheetHeader(request: BottomSheetRequest, titleFocus: FocusRequester) {
    val headerModifier = Modifier
        .fillMaxWidth()
        .padding(end = 44.dp)
        .focusRequester(titleFocus)
        .focusable()
        .semantics { heading() }
    if (request.header != null) {
        Box(headerModifier.padding(top = 2.dp, bottom = 2.dp)) {
            request.header.invoke()
        }
    } else {
        Column(headerModifier.padding(top = 2.dp, bottom = 4.dp)) {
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
}

/** 右上角关闭（原型 .xbtn：32dp 圆、#f2f4f8、Ink3 的叉；触控区放大到 48dp）。 */
@Composable
private fun SheetCloseButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(48.dp)
            .semantics { contentDescription = "关闭弹窗" }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(AppColors.IconChip),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(15.dp)) {
                drawCloseCross()
            }
        }
    }
}

private fun DrawScope.drawCloseCross() {
    val s = size.width
    drawLine(
        AppColors.Ink3,
        Offset(s * 0.08f, s * 0.08f),
        Offset(s * 0.92f, s * 0.92f),
        2.2f,
        StrokeCap.Round,
    )
    drawLine(
        AppColors.Ink3,
        Offset(s * 0.92f, s * 0.08f),
        Offset(s * 0.08f, s * 0.92f),
        2.2f,
        StrokeCap.Round,
    )
}
