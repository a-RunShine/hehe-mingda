package edu.swun.aci.app.ui.app

import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.Settings
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.app.ui.app.motion.rememberSystemReducedMotion
import edu.swun.aci.app.widget.BaseWidgetProvider
import edu.swun.aci.app.widget.WidgetForm
import edu.swun.aci.app.widget.WidgetInventory
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WidgetSheetMotionInteractionTest {
    @get:Rule val ui = createComposeRule()

    private val forms = BaseWidgetProvider.FORMS
    private val fixtureInventory = WidgetInventory.of(forms, List(forms.size) { 0 }, true)
    private class Fixture {
        val open = mutableStateOf(true)
        val preview = mutableStateOf<WidgetForm?>(null)
        val pending = mutableStateOf(emptySet<WidgetForm>())
        val pins = mutableListOf<WidgetForm>()
        var closes = 0
    }

    private fun show(fixture: Fixture, observedReduced: AtomicBoolean = AtomicBoolean(false)) {
        ui.setContent {
            ParityAppFrame {
                val reduced = rememberSystemReducedMotion()
                SideEffect { observedReduced.set(reduced) }
                MeWidgetSheet(
                    open = fixture.open.value,
                    inventory = fixtureInventory.withPending(fixture.pending.value),
                    previewing = fixture.preview.value,
                    onPreviewChange = {
                        if (it == null) fixture.closes++
                        fixture.preview.value = it
                    },
                    // A pure fake adapter. Nothing asks the system launcher to pin a widget.
                    onPin = {
                        fixture.pins += it
                        fixture.pending.value = fixture.pending.value + it
                        true
                    },
                    onDismiss = {
                        fixture.open.value = false
                        fixture.preview.value = null
                    },
                )
            }
        }
        ui.waitForIdle()
    }

    @Test fun externalSelectionAndRapidReplacementAlwaysShowTheCurrentForm() {
        val f = Fixture()
        val a = forms.first()
        val b = forms[1]
        show(f)
        ui.runOnIdle { f.preview.value = a }
        ui.onNodeWithText(a.fullName).assertIsDisplayed()
        ui.onNodeWithContentDescription(a.fullName).assertDoesNotExist()
        ui.runOnIdle { f.preview.value = b }
        ui.onNodeWithText(a.fullName).assertDoesNotExist()
        ui.onNodeWithText(b.fullName).assertIsDisplayed()
        ui.mainClock.autoAdvance = false
        ui.runOnIdle { f.preview.value = null }
        ui.mainClock.advanceTimeByFrame()
        // A retained visual is not a retained semantic action target.
        ui.onNodeWithText(b.fullName).assertDoesNotExist()
        ui.onNodeWithText("返回").assertDoesNotExist()
        ui.onNodeWithContentDescription(a.fullName).assertIsEnabled()
        ui.runOnIdle { f.preview.value = a }
        ui.mainClock.advanceTimeBy(450)
        ui.onNodeWithText(a.fullName).assertIsDisplayed()
        ui.onNodeWithText(b.fullName).assertDoesNotExist()
        ui.runOnIdle { assertEquals(emptyList<WidgetForm>(), f.pins) }
    }

    @Test fun oldPinFeedbackCannotCloseAReopenedPreviewOfTheSameForm() {
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        assumeTrue("Requires normal animator scale",
            Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 1f)
        val f = Fixture()
        val form = forms.first()
        show(f)
        ui.onNodeWithContentDescription(form.fullName).performClick()
        ui.onNodeWithText("添加到桌面").assertIsEnabled()
        ui.mainClock.autoAdvance = false
        ui.onNodeWithText("添加到桌面").performClick()
        ui.mainClock.advanceTimeByFrame()
        ui.onNodeWithText("已添加").assertIsDisplayed()
        ui.onNodeWithText("返回").performClick()
        ui.mainClock.advanceTimeByFrame()
        ui.runOnIdle {
            assertEquals(null, f.preview.value)
            assertEquals(1, f.closes)
            // Reopen before the old exit can dispose its composable.
            f.preview.value = form
        }
        ui.mainClock.advanceTimeBy(650)
        ui.onNodeWithText(form.fullName).assertIsDisplayed()
        ui.runOnIdle {
            assertEquals(form, f.preview.value)
            assertEquals(1, f.closes)
            assertEquals(listOf(form), f.pins)
        }
    }

    @Test fun liveReducedMotionSnapsTheWidgetSheetAndDoesNotReplayPreviewOnRestore() {
        assumeTrue("Disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish") ||
            Build.MODEL.startsWith("sdk_gphone"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val resolver = instrumentation.targetContext.contentResolver
        val initial = Settings.Global.getString(resolver, Settings.Global.ANIMATOR_DURATION_SCALE)
        assumeTrue("Requires default or 1x scale", initial == null || initial.toFloatOrNull() == 1f)
        fun command(command: String) {
            val result = instrumentation.uiAutomation.executeShellCommand(command)
            ParcelFileDescriptor.AutoCloseInputStream(result).bufferedReader().use { it.readText() }
        }
        val f = Fixture()
        val observed = AtomicBoolean(false)
        val form = forms.first()
        show(f, observed)
        val sheetTitle = ui.onNodeWithText("桌面小组件")
        val origin = sheetTitle.getUnclippedBoundsInRoot().top.value
        ui.mainClock.autoAdvance = false
        fun awaitObserved(expected: Boolean) {
            ui.waitUntil(2_000) {
                ui.mainClock.advanceTimeByFrame()
                observed.get() == expected
            }
            ui.mainClock.advanceTimeByFrame()
        }
        try {
            // Turn off motion partway through the old dismissal.
            ui.runOnIdle { f.open.value = false }
            ui.mainClock.advanceTimeBy(48)
            sheetTitle.assertDoesNotExist()
            command("settings put global animator_duration_scale 0")
            awaitObserved(true)
            ui.runOnIdle { f.open.value = true }
            ui.mainClock.advanceTimeBy(32)
            assertEquals(origin, sheetTitle.getUnclippedBoundsInRoot().top.value, 1f)
            ui.runOnIdle { f.preview.value = form }
            ui.mainClock.advanceTimeBy(32)
            ui.onNodeWithText(form.fullName).assertIsDisplayed()
        } finally {
            if (initial == null) command("settings delete global animator_duration_scale")
            else command("settings put global animator_duration_scale 1")
        }
        awaitObserved(false)
        val title = ui.onNodeWithText(form.fullName)
        val anchored = title.getUnclippedBoundsInRoot()
        ui.mainClock.advanceTimeBy(450)
        assertEquals(anchored.top.value, title.getUnclippedBoundsInRoot().top.value, 1f)
        ui.runOnIdle {
            assertEquals(form, f.preview.value)
            assertEquals(emptyList<WidgetForm>(), f.pins)
        }
    }
}
