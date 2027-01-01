package edu.swun.aci.app.ui.app

import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import edu.swun.aci.app.parity.ParityAppFrame
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Touch the real moving dock, not the semantic performClick shortcut. */
@RunWith(AndroidJUnit4::class)
class BottomDockHitTest {
    @get:Rule val compose = createComposeRule()

    @Test fun rapidMidFlightTabTouchesReachTheNewTab() {
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        assumeTrue("Only applicable with normal motion", Settings.Global.getFloat(
            resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
        ) == 1f)
        val selected = mutableStateOf(MainTab.HOME)
        val taps = mutableListOf<MainTab>()
        compose.setContent {
            ParityAppFrame {
                val backdrop = rememberLayerBackdrop()
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().layerBackdrop(backdrop).background(AppColors.Page))
                    BottomBar(
                        selected = selected.value,
                        onSelect = { tab -> selected.value = tab; taps += tab },
                        backdrop = backdrop,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        fun tap(tab: MainTab) {
            compose.onNode(hasText(tab.label) and hasClickAction()).performTouchInput { click(center) }
        }
        for (offset in listOf(48L, 64L, 80L)) {
            compose.runOnIdle { selected.value = MainTab.HOME; taps.clear() }
            compose.mainClock.advanceTimeBy(900)
            tap(MainTab.ME)
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeBy(offset)
            compose.runOnIdle { assertEquals(MainTab.ME, selected.value) }
            tap(MainTab.SCHEDULE)
            compose.mainClock.advanceTimeBy(900)
            compose.runOnIdle {
                assertEquals("second real tap after ${offset}ms; moving pill must not swallow it",
                    MainTab.SCHEDULE, selected.value)
                assertEquals(listOf(MainTab.ME, MainTab.SCHEDULE), taps)
            }
        }
    }

    @Test fun horizontalDockDragCommitsExactlyOneTabAndNoTap() {
        val selected = mutableStateOf(MainTab.HOME)
        val taps = mutableListOf<MainTab>()
        compose.setContent {
            ParityAppFrame {
                val backdrop = rememberLayerBackdrop()
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().layerBackdrop(backdrop).background(AppColors.Page))
                    BottomBar(
                        selected = selected.value,
                        onSelect = { tab -> selected.value = tab; taps += tab },
                        backdrop = backdrop,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }
        compose.onNode(hasText("首页") and hasClickAction()).performTouchInput {
            swipe(start = center, end = androidx.compose.ui.geometry.Offset(center.x + width * 2f, center.y),
                durationMillis = 240)
        }
        compose.runOnIdle {
            assertEquals(MainTab.ME, selected.value)
            assertEquals("a bar drag must not also fire its starting tab's tap", listOf(MainTab.ME), taps)
        }
    }
}
