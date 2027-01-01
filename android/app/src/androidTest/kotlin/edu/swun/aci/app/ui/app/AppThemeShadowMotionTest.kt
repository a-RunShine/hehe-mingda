package edu.swun.aci.app.ui.app

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppThemeShadowMotionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun layeredShadowMatchesLegacyAcrossResizeAndTheme() {
        val useLegacy = mutableStateOf(false)
        val width = mutableStateOf(116.dp)
        val height = mutableStateOf(64.dp)
        val radius = mutableStateOf(14.dp)
        val previous = Palettes.current
        try {
            ui.runOnUiThread { Palettes.current = Palettes.Light }
            ui.setContent {
                // Fixed background deliberately independent of theme: a palette change must invalidate the draw cache itself.
                Box(Modifier.size(200.dp, 170.dp).background(Color.White).testTag("shadow-region")) {
                    val shape = RoundedCornerShape(radius.value)
                    val shadow = if (useLegacy.value) Modifier.legacyShadow(radius.value)
                    else Modifier.cardShadowLayered(radius.value)
                    Box(Modifier.align(Alignment.Center).size(width.value, height.value)
                        .then(shadow).clip(shape).background(Color.White))
                }
            }
            fun capture(): Bitmap {
                ui.waitForIdle()
                return ui.onNodeWithTag("shadow-region").captureToImage().asAndroidBitmap()
            }
            fun resize(w: Dp, h: Dp, r: Dp) = ui.runOnIdle {
                width.value = w
                height.value = h
                radius.value = r
            }
            val light = capture()
            ui.runOnIdle { Palettes.current = Palettes.Dark }
            val dark = capture()
            resize(146.dp, 88.dp, 20.dp)
            val darkLarge = capture()
            ui.runOnIdle { Palettes.current = Palettes.Light }
            val lightLarge = capture()
            resize(116.dp, 64.dp, 14.dp)
            assertTrue("returning to first geometry must restore exact original pixels", light.sameAs(capture()))

            // Vacuity guards: actual shadows must be visible and the palette/geometry changes must affect pixels.
            assertTrue("shadow must render non-white pixels", light.hasShadowPixels())
            assertFalse("theme change must affect the existing shadow", light.sameAs(dark))
            assertFalse("resize must affect the existing shadow", dark.sameAs(darkLarge))

            ui.runOnIdle { useLegacy.value = true }
            assertTrue("light", light.sameAs(capture()))
            ui.runOnIdle { Palettes.current = Palettes.Dark }
            assertTrue("live dark", dark.sameAs(capture()))
            resize(146.dp, 88.dp, 20.dp)
            assertTrue("live dark resize", darkLarge.sameAs(capture()))
            ui.runOnIdle { Palettes.current = Palettes.Light }
            assertTrue("resized light", lightLarge.sameAs(capture()))
        } finally {
            ui.runOnIdle { Palettes.current = previous }
        }
    }

    private fun Bitmap.hasShadowPixels(): Boolean {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        return pixels.count { it != android.graphics.Color.WHITE } > 100
    }

    private data class LegacyLayer(val offset: Dp, val sigma: Dp, val inset: Dp, val alpha: Float)

    // Frozen pre-cache renderer. A/B pixels compare only the cache lifetime, not a visual redesign.
    private fun Modifier.legacyShadow(cornerRadius: Dp): Modifier = drawBehind {
        val radiusPx = cornerRadius.toPx()
        val layers = listOf(
            LegacyLayer(20.dp, 14.dp, 28.dp, .36f),
            LegacyLayer(8.dp, 7.5.dp, 12.dp, .34f),
            LegacyLayer(1.dp, 2.dp, 0.dp, .04f),
        )
        drawIntoCanvas { canvas ->
            val paint = Paint()
            layers.forEach { layer ->
                val inset = layer.inset.toPx()
                paint.color = AppColors.CardShadowBase.copy(alpha = layer.alpha).toArgb()
                paint.maskFilter = BlurMaskFilter(layer.sigma.toPx(), BlurMaskFilter.Blur.NORMAL)
                paint.isAntiAlias = true
                canvas.nativeCanvas.drawRoundRect(
                    inset,
                    inset + layer.offset.toPx(),
                    size.width - inset,
                    size.height - inset + layer.offset.toPx(),
                    radiusPx, radiusPx, paint,
                )
            }
        }
    }
}
