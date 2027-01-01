package edu.swun.aci.app.ui.app.motion

import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Samples the actual AndroidX animation kernel, not a polynomial approximating it. */
class ReflowResponseTest {
    private fun response(from: Float, to: Float, velocity: Float = 0f) = TargetBasedAnimation(
        animationSpec = reflowSpring(0.001f),
        typeConverter = Float.VectorConverter,
        initialValue = from,
        targetValue = to,
        initialVelocityVector = AnimationVector1D(velocity),
    )
    private fun Long.ms() = this * 1_000_000L

    @Test fun visuallySubstantialChangeStartsWithoutAJumpButSettlesQuickly() {
        val distance = 192f
        val response = response(0f, distance)
        val xs = (0L..320L step 8).associateWith { response.getValueFromNanos(it.ms()) }
        assertEquals(0f, xs.getValue(0), 0.001f)
        // Avoid an entire third of a 192dp card disappearing on the first 60Hz frame.
        assertTrue("16ms = ${xs[16]} dp", xs.getValue(16) in 6f..25f)
        assertTrue("128ms = ${xs[128]} dp", xs.getValue(128) >= distance * 0.90f)
        assertTrue("256ms = ${xs[256]} dp", abs(distance - xs.getValue(256)) < 1f)
        assertTrue(xs.values.zipWithNext().all { (a, b) -> b >= a && b <= distance })
    }

    @Test fun retargetRespectsVelocityAndTheNewDestinationWins() {
        val opening = response(0f, 192f)
        val t = 64L.ms()
        val whenReversed = opening.getValueFromNanos(t)
        val velocity = opening.getVelocityVectorFromNanos(t).value
        assertTrue(velocity > 0f)
        val closing = response(whenReversed, 0f, velocity)
        assertEquals(whenReversed, closing.getValueFromNanos(0), 0.01f)
        assertEquals(velocity, closing.getVelocityVectorFromNanos(0).value, 0.05f)
        // Momentum has a short braking phase, not a discontinuous flip or a second bounce.
        assertTrue(closing.getValueFromNanos(4L.ms()) > whenReversed)
        assertTrue(closing.getValueFromNanos(64L.ms()) < whenReversed)
        val tail = (64L..320L step 8).map { closing.getValueFromNanos(it.ms()) }
        assertTrue(tail.zipWithNext().all { (a, b) -> b in 0f..a })
        assertTrue(tail.last() < 1f)
    }
}
