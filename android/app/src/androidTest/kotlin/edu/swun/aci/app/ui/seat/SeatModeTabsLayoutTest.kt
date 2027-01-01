package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SeatModeTabsLayoutTest {
    @get:Rule val compose = createComposeRule()

    private fun checkBar(fontScale: Float, wrapped: Boolean) {
        val selected = mutableStateOf(SeatMode.TODAY)
        val records = mutableStateOf(false)
        var recordOpens = 0
        compose.setContent {
            ParityAppFrame {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    // 320dp device minus the finder's 14dp content inset at each edge.
                    Box(Modifier.width(292.dp)) {
                        SeatModeTabs(selected.value, { selected.value = it; records.value = false }, { recordOpens++; records.value = true }, recordsSelected = records.value)
                    }
                }
            }
        }
        val labels = listOf("订座", "我的预约", "自动预约")
        val positions = labels.map { text ->
            val label = compose.onNodeWithText(text, useUnmergedTree = true)
            val layouts = mutableListOf<TextLayoutResult>()
            label.assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertEquals("$text should not wrap", 1, layout.lineCount)
            assertFalse("$text should not be ellipsized", layout.isLineEllipsized(0))
            assertEquals(text.length, layout.getLineEnd(0, visibleEnd = true))
            assertTrue("$text glyphs exceed their box", layout.getLineRight(0) <= layout.size.width + 1f)
            val target = compose.onNode(hasText(text) and hasClickAction())
            target.assertIsEnabled().getUnclippedBoundsInRoot().also { assertTrue(it.bottom - it.top >= 48.dp) }
        }
        if (wrapped) {
            assertTrue("all labels remain visible when the tabs wrap", positions[1].top >= positions[0].bottom)
            assertTrue(positions[2].top >= positions[1].bottom)
        } else {
            assertTrue("320dp/standard font keeps its single-row control",
                positions.maxOf { it.top } < positions.minOf { it.bottom })
        }
        compose.onNodeWithText("自动预约").performClick().assertIsSelected()
        compose.onNodeWithText("我的预约").performClick().assertIsSelected()
        compose.runOnIdle {
            assertEquals(SeatMode.TOMORROW, selected.value)
            assertEquals(1, recordOpens)
        }
    }

    @Test fun normalFontKeepsSingleRowAt320dp() = checkBar(1f, false)
    @Test fun largerFontUsesTwoRowsWithoutClippingAnyLabelAt320dp() = checkBar(1.8f, true)
}
