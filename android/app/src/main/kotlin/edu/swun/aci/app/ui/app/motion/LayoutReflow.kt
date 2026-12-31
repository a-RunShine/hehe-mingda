package edu.swun.aci.app.ui.app.motion

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion

private const val ReflowDurationMs = 220
private val ReflowEaseOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

/** Animate intrinsic layout size changes, never an initial mount or pointer-driven geometry. */
@Composable
internal fun Modifier.reflowSize(enabled: Boolean = true): Modifier =
    if (!enabled || rememberReducedMotion()) this
    else animateContentSize(tween(durationMillis = ReflowDurationMs, easing = ReflowEaseOut))

/** Keep this slot mounted when its contents change. Only the latest content exists or receives input. */
@Composable
internal fun ReflowSlot(modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    Box(modifier.reflowSize(enabled)) { content() }
}

@Composable
internal fun ReflowSlot(visible: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable () -> Unit) = ReflowSlot(modifier, enabled) { if (visible) content() }

/** Stable-key lazy items may move using the same cadence, without keeping departing rows interactive. */
@Composable
internal fun reflowPlacementSpec(): FiniteAnimationSpec<IntOffset> =
    if (rememberReducedMotion()) snap() else tween(durationMillis = ReflowDurationMs, easing = ReflowEaseOut)
