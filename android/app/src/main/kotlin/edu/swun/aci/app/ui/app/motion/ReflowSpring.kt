package edu.swun.aci.app.ui.app.motion

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring

// Critical damping: a 192dp step covers ~18dp in the first 16ms (rather than 58dp),
// clears 90% in ~122ms, and carries momentum into a new target without deliberate bounce.
internal fun <T> reflowSpring(threshold: T?) = spring<T>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = 1024f,
    visibilityThreshold = threshold,
)
