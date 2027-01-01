package edu.swun.aci.app.ui.app.motion

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

private val SizeReflow = reflowSpring(IntSize(1, 1))

/** Use the same positional response for an indicator or disclosure that belongs to a moving layout. */
@Composable
internal fun <T> reflowSpec(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
    if (rememberSystemReducedMotion()) remember { snap<T>() }
    else remember(visibilityThreshold) { reflowSpring(visibilityThreshold) }

/** Animate intrinsic layout size changes, never an initial mount or pointer-driven geometry. */
@Composable
internal fun Modifier.reflowSize(enabled: Boolean = true): Modifier =
    if (!enabled || rememberSystemReducedMotion()) this
    else animateContentSize(SizeReflow)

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
    reflowSpec(IntOffset(1, 1))
