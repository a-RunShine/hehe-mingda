package edu.swun.aci.app.ui.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable

/**
 * 顶层三页的统一转场宿主（Spec #41）。
 *
 * 选型与时长全部来自 [NavMotionPolicy]：顶层 Fade Through（约 200ms），
 * 减弱动画时直接切换。二级页的导航栈、手势与转场统一收在 [SecondaryNavModel] /
 * [SecondaryPageHost]，这里只保留三页壳的切页转场。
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

/** 统一缓动：cubic-bezier(0.2, 0, 0, 1)，克制轻快（Spec #41）。 */
internal val NavEasing = CubicBezierEasing(
    NavMotionTokens.EasingX1,
    NavMotionTokens.EasingY1,
    NavMotionTokens.EasingX2,
    NavMotionTokens.EasingY2,
)
