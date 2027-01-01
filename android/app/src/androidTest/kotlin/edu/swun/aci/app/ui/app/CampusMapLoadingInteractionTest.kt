package edu.swun.aci.app.ui.app

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.signer.CampusMap
import edu.swun.aci.signer.SignCoordinates
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CampusMapLoadingInteractionTest {
    @get:Rule val ui = createComposeRule()
    private val pointName = CampusMap.points.first().name
    // Fake image and fake submit value; no location or attendance service is invoked.
    private val fixtureCoords = SignCoordinates(0.1, 0.1)

    @Test fun loadingImageIsNotFailureAndCannotConfirmUntilReady() {
        val pending = CompletableDeferred<Unit>()
        val attempts = AtomicInteger()
        val loader: suspend (Context) -> ImageBitmap? = {
            if (attempts.incrementAndGet() == 1) {
                pending.await()
                null
            } else ImageBitmap(64, 64)
        }
        var confirms = 0
        ui.setContent {
            ParityAppFrame {
                CampusMapSheet(
                    roomName = "fixture_unknown_A", initial = null,
                    onDismiss = {}, onConfirm = { confirms++ },
                    resolveBuildingSubmitCoords = { fixtureCoords }, imageLoader = loader,
                )
            }
        }
        try {
            ui.waitUntil(2_000) { attempts.get() == 1 }
            ui.onNodeWithText(MapSheetGuard.LOADING_NOTICE).assertExists()
            ui.onNodeWithText(MapSheetGuard.LOAD_FAILURE_NOTICE).assertDoesNotExist()
            ui.onNodeWithText("地图加载中").assertIsNotEnabled()
            ui.onNodeWithText(pointName).assertIsNotEnabled()
        } finally {
            pending.complete(Unit)
        }
        ui.waitUntil(2_000) { ui.onAllNodesWithText("重试加载").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("地图不可用").assertIsNotEnabled()
        ui.onNodeWithText(pointName).assertIsNotEnabled()
        ui.onNodeWithText("重试加载").assertIsEnabled().performClick()
        ui.waitUntil(2_000) { ui.onAllNodesWithText("先选一栋楼").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("先选一栋楼").assertIsNotEnabled()
        ui.onNodeWithText(pointName).assertIsEnabled().performClick()
        ui.onNodeWithText("用这个位置").assertIsEnabled()
        ui.runOnIdle {
            assertEquals(2, attempts.get())
            assertEquals(0, confirms)
        }
    }

    @Test fun changingRoomWhileMountedDoesNotReuseOldSelection() {
        val room = mutableStateOf("fixture_unknown_A")
        val loader: suspend (Context) -> ImageBitmap? = { ImageBitmap(64, 64) }
        var confirms = 0
        ui.setContent {
            ParityAppFrame {
                CampusMapSheet(
                    roomName = room.value, initial = null,
                    onDismiss = {}, onConfirm = { confirms++ },
                    resolveBuildingSubmitCoords = { fixtureCoords }, imageLoader = loader,
                )
            }
        }
        ui.waitUntil(2_000) { ui.onAllNodesWithText("先选一栋楼").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(pointName).performClick()
        ui.onNodeWithText("用这个位置").assertIsEnabled()
        ui.runOnIdle { room.value = "fixture_unknown_B" }
        ui.waitForIdle()
        ui.onNodeWithText("先选一栋楼").assertIsNotEnabled()
        ui.onNodeWithText("用这个位置").assertDoesNotExist()
        ui.runOnIdle { assertEquals(0, confirms) }
    }
}
