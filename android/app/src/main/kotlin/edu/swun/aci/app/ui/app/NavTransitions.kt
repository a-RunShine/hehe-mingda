package edu.swun.aci.app.ui.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/**
 * 顶层三页与二级页的统一转场宿主（Spec #41）。
 *
 * 选型与时长全部来自 [NavMotionPolicy]：顶层 Fade Through（约 200ms），
 * 二级页水平 Shared Axis（进入 240ms / 返回 220ms 镜像），减弱动画时直接切换。
 */
@Composable
internal fun TopTabHost(
    tab: MainTab,
    reducedMotion: Boolean,
    content: @Composable (MainTab) -> Unit,
) {
    AnimatedContent(
        targetState = tab,
        transitionSpec = {
            val spec = NavMotionPolicy.topTab(reducedMotion)
            if (spec.kind == NavMotionKind.INSTANT) {
                fadeIn(tween(0)) togetherWith fadeOut(tween(0))
            } else {
                val exit = fadeOut(tween(spec.exitMs, easing = NavEasing))
                val enter = fadeIn(
                    tween(spec.enterMs, delayMillis = spec.exitMs, easing = NavEasing),
                ) + scaleIn(
                    initialScale = spec.enterScale,
                    animationSpec = tween(spec.enterMs, delayMillis = spec.exitMs, easing = NavEasing),
                )
                enter togetherWith exit
            }
        },
        label = "top-tab-fade-through",
    ) { current -> content(current) }
}

@Composable
internal fun SecondaryPageHost(
    frame: SecondaryFrame?,
    reducedMotion: Boolean,
    backSnapshot: SecondaryBackSnapshot,
    modifier: Modifier = Modifier,
    content: @Composable (MeSub) -> Unit,
) {
    val density = LocalDensity.current
    // graphicsLayer.translationX 的单位是像素；进度 1 必须正好移出整屏宽度。
    val screenWidthPx = with(density) { LocalConfiguration.current.screenWidthDp.dp.toPx() }
    AnimatedContent(
        targetState = frame,
        modifier = modifier,
        transitionSpec = {
            val to = targetState
            val from = initialState
            val forward = to != null && (from == null || to.depth > from.depth)
            val spec = NavMotionPolicy.secondaryPage(reducedMotion, forward)
            if (spec.kind == NavMotionKind.INSTANT) {
                fadeIn(tween(0)) togetherWith fadeOut(tween(0))
            } else {
                val enter = slideInHorizontally(
                    animationSpec = tween(spec.enterMs, easing = NavEasing),
                ) { width -> width * spec.direction } +
                    fadeIn(tween(spec.enterMs, easing = NavEasing))
                val exit = slideOutHorizontally(
                    animationSpec = tween(spec.exitMs, easing = NavEasing),
                ) { width ->
                    val shift = width * spec.direction *
                        (1f - NavMotionTokens.SharedAxisOutgoingShiftFraction)
                    -shift.toInt()
                } + fadeOut(tween(spec.exitMs, easing = NavEasing))
                enter togetherWith exit
            }
        },
        label = "secondary-shared-axis",
    ) { current ->
        if (current != null) {
            // 预测性返回：手势进度驱动当前二级页跟着手指横向回退并淡出；
            // 提交后同一进度继续叠加在 Shared Axis 退出转场上，父页面不受影响。
            val exitFraction = if (reducedMotion) 0f else backSnapshot.offsetFractionFor(current)
            val opacity = if (reducedMotion) 1f else backSnapshot.opacityFor(current)
            Box(
                Modifier
                    .fillMaxSize()
                    .clipToBounds()
                    .graphicsLayer {
                        translationX = exitFraction.coerceIn(0f, 1f) * screenWidthPx
                        alpha = opacity.coerceIn(0f, 1f)
                    },
            ) {
                content(current.sub)
            }
        }
    }
}

/** 统一缓动：cubic-bezier(0.2, 0, 0, 1)，克制轻快（Spec #41）。 */
private val NavEasing = CubicBezierEasing(
    NavMotionTokens.EasingX1,
    NavMotionTokens.EasingY1,
    NavMotionTokens.EasingX2,
    NavMotionTokens.EasingY2,
)
