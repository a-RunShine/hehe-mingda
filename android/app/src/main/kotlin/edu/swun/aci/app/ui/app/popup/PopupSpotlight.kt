package edu.swun.aci.app.ui.app.popup

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.data.AcceptanceLog
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.guide.SpotlightGuideGeometry
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * 聚光灯引导层：画在宿主**同一窗口**里的整屏层，不是独立 `Dialog` 窗口。
 *
 * 为什么不和对话框一样用 `Dialog`：目标控件在页面窗口里，独立窗口既量不到同一
 * 坐标系，也收不到洞口内的点击。同一窗口里才能做到「洞内点击落到页面控件、
 * 洞外点击被吞掉」。全屏页 [PopupFullScreen] 出于同一原因也走这条路。
 *
 * 洞外的点击由四块透明带子接住；洞本身不铺任何一层，事件自然落到页面。遮罩
 * （带圆角镂空的 EvenOdd 路径）只负责画，不参与命中测试。
 *
 * 气泡位置来自纯几何 [SpotlightGuideGeometry]：优先洞口下方，放不下放上方，
 * 再放不下或锚点不可用就居中。页面只需用 `Modifier.guideAnchor` 交出坐标。
 */
@Composable
internal fun PopupSpotlightGuide(
    request: SpotlightGuideRequest,
    visible: Boolean,
    reducedMotion: Boolean,
    onContinue: () -> Unit,
    onSkip: () -> Unit,
    onExit: () -> Unit,
) {
    val motion = PopupMotionPolicy.resolve(request.motionInput(reducedMotion))
    val easing = motion.easing?.toComposeEasing() ?: LinearEasing
    val enterMs = motion.enterDurationMs
    val exitMs = motion.exitDurationMs
    val density = LocalDensity.current
    val holePadPx = with(density) { PopupTokens.SpotlightHolePadding.toPx() }
    val holeCornerPx = with(density) { PopupTokens.SpotlightHoleCorner.toPx() }
    val gapPx = with(density) { PopupTokens.SpotlightAnchorGap.toPx() }
    val marginPx = with(density) { PopupTokens.SpotlightBubbleMargin.toPx() }
    val maxBubbleWidthPx = with(density) { PopupTokens.SpotlightBubbleMaxWidth.toPx() }
    val ringWidthPx = with(density) { PopupTokens.SpotlightRingWidth.toPx() }

    val scrim = remember { Animatable(0f) }
    val bubbleAlpha = remember { Animatable(0f) }
    val continueFocus = remember { FocusRequester() }
    val skipFocus = remember { FocusRequester() }

    // 锚点是从页面窗口坐标来的；这一层也铺满同一个窗口。记下自己的左上角再相减，
    // 即使以后宿主被放进带偏移的容器里，洞也不会错位。
    var layerOrigin by remember { mutableStateOf(Offset.Zero) }
    var bubbleHeightPx by remember(request.stepLabel) { mutableIntStateOf(0) }

    // 读锚点注册表：目标滚走 / 换页时会触发重组，洞跟着目标走。
    val anchor = runCatching { request.anchor() }.getOrNull()

    // 跨页切步时新页面的控件要等一轮布局后才登记锚点。以步骤标识为键记等待态：
    // 拿到可用锚点立即置真；超过 [PopupTokens.SpotlightAnchorWaitMs] 仍没有，就按
    // 「拿不到坐标」退化居中。退出动画沿用已经就绪的状态，不重新等待。
    val anchorKey = request.stepId.ifEmpty { request.stepLabel }
    var anchorSettled by remember(anchorKey) { mutableStateOf(false) }
    val anchorReady = SpotlightGuideGeometry.isUsable(anchor)
    LaunchedEffect(anchorKey, anchorReady) {
        if (anchorReady) anchorSettled = true
    }
    LaunchedEffect(anchorKey) {
        if (!anchorSettled) {
            delay(PopupTokens.SpotlightAnchorWaitMs.toLong())
            anchorSettled = true
        }
    }

    // 验收日志用稳定标识（INTRO / LOCATION / …），没有标识时退回显示标签。
    // stepLabel 里有空格，脚本按 key=value 取字段时会被截断，不能拿它当步骤键。
    val stepForLog = request.stepId.ifEmpty { request.stepLabel }
    val latestExit by rememberUpdatedState(onExit)
    val requestExit: () -> Unit = {
        AcceptanceLog.event("guide_exit", "step=" + stepForLog)
        latestExit()
    }

    LaunchedEffect(request.objectId, request.stepLabel) {
        AcceptanceLog.event("guide_show", "step=" + stepForLog)
    }
    LaunchedEffect(visible, reducedMotion) {
        val target = if (visible) 1f else 0f
        if (reducedMotion) {
            scrim.snapTo(target)
        } else {
            scrim.animateTo(target, tween(if (visible) enterMs else exitMs, easing = easing))
        }
    }
    // 气泡量到高度后才出现；否则第一帧会画在错误的位置再跳一下。
    val measured = bubbleHeightPx > 0
    LaunchedEffect(visible, measured, reducedMotion) {
        if (!measured) return@LaunchedEffect
        val target = if (visible) 1f else 0f
        if (reducedMotion) {
            bubbleAlpha.snapTo(target)
        } else {
            bubbleAlpha.animateTo(target, tween(if (visible) enterMs else exitMs, easing = easing))
        }
    }
    // 焦点落在气泡的主按钮上；主按钮禁用时退到「跳过这步」，不让焦点掉回页面。
    LaunchedEffect(request.stepLabel, request.primaryEnabled) {
        withFrameNanos { }
        val target = if (request.primaryEnabled) continueFocus else skipFocus
        runCatching { target.requestFocus() }
    }
    // 返回键等同「退出」，不逐步回退。
    BackHandler { requestExit() }

    // 呼吸只在允许动效时跑；减弱动态时读固定的静止透明度，不启动无限动画。
    val breathState: State<Float>? = if (reducedMotion) {
        null
    } else {
        val transition = rememberInfiniteTransition(label = "spotlightBreath")
        transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 0.9f,
            animationSpec = infiniteRepeatable(
                animation = tween(PopupTokens.SpotlightBreathMs, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "spotlightBreathAlpha",
        )
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { layerOrigin = it.boundsInWindow().topLeft },
    ) {
        val window = Rect(0f, 0f, constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        val localAnchor = if (anchor != null && anchor.isFiniteRect()) {
            anchor.translate(-layerOrigin.x, -layerOrigin.y)
        } else {
            null
        }
        val hole = SpotlightGuideGeometry.hole(localAnchor, window, holePadPx)
        // 锚点未就绪前不画洞：遮罩整窗压暗，整窗点击被下面的带子吞掉，
        // 避免切页瞬间用户把点击落到还没摆好的页面上。就绪后再画洞、气泡与四块带子。
        val activeHole = if (anchorSettled) hole else null
        val bubbleWidthPx = (constraints.maxWidth.toFloat() - marginPx * 2f)
            .coerceAtMost(maxBubbleWidthPx)
            .coerceAtLeast(0f)
        val placement = SpotlightGuideGeometry.bubble(
            hole = activeHole,
            window = window,
            bubbleSize = Size(bubbleWidthPx, bubbleHeightPx.toFloat()),
            gapPx = gapPx,
            marginPx = marginPx,
        )

        // 遮罩只负责画：EvenOdd 路径把洞口挖空，不拦截任何事件。
        Canvas(Modifier.fillMaxSize().clearAndSetSemantics { }) {
            val alpha = scrim.value * PopupTokens.SpotlightScrimAlpha
            if (alpha > 0f) {
                val path = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRect(window)
                    activeHole?.let { addRoundRect(RoundRect(it, CornerRadius(holeCornerPx))) }
                }
                drawPath(path, AppColors.SpotlightScrim, alpha = alpha)
            }
            activeHole?.let {
                val ring = (breathState?.value ?: PopupTokens.SpotlightRingRestAlpha) * scrim.value
                drawRoundRect(
                    color = AppColors.SpotlightRing.copy(alpha = ring),
                    topLeft = it.topLeft,
                    size = it.size,
                    cornerRadius = CornerRadius(holeCornerPx),
                    style = Stroke(width = ringWidthPx),
                )
            }
        }

        // 洞外四块透明带子：只吞点击，不画东西、不进读屏。洞内没有这一层，
        // 点击会继续落到下面的页面控件上。锚点未就绪时 activeHole 为空，
        // scrimBands 返回整块窗口，切页瞬间的误点由它挡下。
        SpotlightGuideGeometry.scrimBands(activeHole, window).forEach { band ->
            Box(
                Modifier
                    .offset(
                        x = with(density) { band.left.toDp() },
                        y = with(density) { band.top.toDp() },
                    )
                    .size(
                        width = with(density) { band.width.toDp() },
                        height = with(density) { band.height.toDp() },
                    )
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent().changes.forEach { it.consume() }
                            }
                        }
                    }
                    .clearAndSetSemantics { },
            )
        }

        if (anchorSettled && bubbleWidthPx > 0f) {
            Box(
                Modifier
                    .offset {
                        if (!measured) {
                            IntOffset.Zero
                        } else {
                            IntOffset(
                                placement.rect.left.roundToInt(),
                                placement.rect.top.roundToInt(),
                            )
                        }
                    }
                    .width(with(density) { bubbleWidthPx.toDp() })
                    .onSizeChanged { bubbleHeightPx = it.height }
                    .graphicsLayer {
                        alpha = if (measured) bubbleAlpha.value else 0f
                        val scale = 0.96f + 0.04f * bubbleAlpha.value
                        scaleX = scale
                        scaleY = scale
                    }
                    .shadow(
                        elevation = 24.dp,
                        shape = RoundedCornerShape(PopupTokens.SpotlightBubbleCorner),
                        ambientColor = AppColors.Shadow,
                        spotColor = AppColors.Shadow,
                    )
                    .clip(RoundedCornerShape(PopupTokens.SpotlightBubbleCorner))
                    .background(AppColors.DarkButton)
                    // 气泡本身也吞点击：它可能压在洞口上，不能让点击穿透到页面。
                    // 默认 Main pass 里子按钮先拿到事件，这一段只收尾。
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent().changes.forEach { it.consume() }
                            }
                        }
                    }
                    .focusGroup(),
            ) {
                // 组合顺序就是读屏顺序：步骤标签 → 标题 → 正文 → 继续 → 跳过这步 → 退出。
                // 「退出」在气泡里是右上角的视觉位置，但组合上排在按钮之后。
                Column(
                    Modifier.padding(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 18.dp),
                ) {
                    Text(
                        text = request.stepLabel,
                        color = AppColors.OnDarkSurface.copy(alpha = 0.62f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.4.sp,
                        // 给右上角的「退出」留位，短标签也不会被压住。
                        modifier = Modifier.padding(end = 64.dp),
                    )
                    Text(
                        text = request.title,
                        color = AppColors.OnDarkSurface,
                        fontSize = 19.sp,
                        lineHeight = 26.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .semantics { heading() },
                    )
                    Text(
                        text = request.body,
                        color = AppColors.OnDarkSurface.copy(alpha = 0.78f),
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = onContinue,
                            enabled = request.primaryEnabled,
                            modifier = Modifier
                                .focusRequester(continueFocus)
                                .heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AppColors.Primary,
                                contentColor = AppColors.OnPrimary,
                                // 禁用时压暗但文字仍可读：语义上 disabled，视觉上不是「消失」。
                                disabledContainerColor = AppColors.Primary.copy(alpha = 0.32f),
                                disabledContentColor = AppColors.OnPrimary.copy(alpha = 0.8f),
                            ),
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                        ) {
                            Text("继续", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                        TextButton(
                            onClick = onSkip,
                            modifier = Modifier
                                .focusRequester(skipFocus)
                                .heightIn(min = 48.dp),
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = AppColors.OnDarkSurface.copy(alpha = 0.82f),
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Text("跳过这步", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
                TextButton(
                    onClick = requestExit,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 4.dp, end = 6.dp),
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = AppColors.OnDarkSurface.copy(alpha = 0.66f),
                    ),
                ) {
                    Text("退出", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

/** 锚点矩形必须是有限数：`Rect.translate` 会把 NaN / 无穷原样带进几何计算。 */
private fun Rect.isFiniteRect(): Boolean =
    left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite()
