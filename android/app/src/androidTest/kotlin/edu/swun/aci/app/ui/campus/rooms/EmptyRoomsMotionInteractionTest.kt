package edu.swun.aci.app.ui.campus.rooms

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.app.ui.app.popup.SnackbarController
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EmptyRoomsMotionInteractionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun lateOldQueryCannotOverwriteAChangedDate() {
        val pending = CompletableDeferred<Unit>()
        val requests = AtomicInteger(0)
        val lateReturned = AtomicBoolean(false)
        val snackbars = SnackbarController()
        ui.setContent {
            ParityAppFrame {
                EmptyRoomsPage(
                    load = { _, _ ->
                        if (requests.incrementAndGet() == 1) {
                            // Simulate a cached or network adapter that ignores cancellation.
                            withContext(NonCancellable) { pending.await() }
                            lateReturned.set(true)
                            Readout.Failed(ReadoutReason.TRANSPORT)
                        } else {
                            Readout.Missing(ReadoutReason.NO_DATA)
                        }
                    },
                    onBack = {},
                    snackbars = snackbars,
                )
            }
        }
        try {
            ui.waitUntil(2_000) { requests.get() == 1 }
            ui.onNodeWithText("今天").performClick()
            ui.onNodeWithText("明天").performClick()
            ui.onNodeWithText("应用").performClick()
            ui.onNodeWithText("还没同步").assertExists()
        } finally {
            pending.complete(Unit)
        }
        ui.waitUntil(2_000) { lateReturned.get() }
        ui.waitForIdle()
        assertTrue(lateReturned.get())
        assertEquals(2, requests.get())
        ui.onNodeWithText("读取失败").assertDoesNotExist()
        ui.onNodeWithText("还没同步").assertExists()
    }
}
