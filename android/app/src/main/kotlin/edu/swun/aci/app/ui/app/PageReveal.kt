package edu.swun.aci.app.ui.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion

/** A scene's timed reveal. Delays use the animation clock as well; accessibility never hides content behind a timer. */
@Composable
internal fun rememberPageReveal(
    playKey: Any?,
    durationMs: Int,
    delayMs: Int,
    easing: Easing,
    enabled: Boolean = true,
    reducedMotion: Boolean = rememberReducedMotion(),
): State<Float> {
    // Hidden is a real scene state (e.g. the splash still owns the logo), not an animation.
    if (!enabled) return rememberUpdatedState(0f)
    val progress = remember(playKey, durationMs, delayMs) { Animatable(if (reducedMotion) 1f else 0f) }
    LaunchedEffect(progress, reducedMotion) {
        if (reducedMotion) {
            progress.snapTo(1f)
        } else if (progress.value < 1f) {
            progress.animateTo(1f, tween(durationMillis = durationMs, delayMillis = delayMs, easing = easing))
        }
    }
    // The reduced setting takes effect before the effect coroutine or a further animation frame.
    return if (reducedMotion) rememberUpdatedState(1f) else progress.asState()
}
