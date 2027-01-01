package edu.swun.aci.app.ui.campus.rooms

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.app.ui.app.popup.SnackbarController
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.rooms.EmptyRoomBoard
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EmptyRoomsFactsInteractionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun wrongCampusOrDateCanNeverBePublishedAsConfirmedEmpty() {
        val snackbars = SnackbarController()
        ui.setContent {
            ParityAppFrame {
                EmptyRoomsPage(
                    load = { query, _ -> Readout.Fresh(EmptyRoomBoard.of(query.campus,
                        query.date.minusDays(1), query.slot, emptyList())) },
                    onBack = {}, snackbars = snackbars, backLabel = "课表",
                )
            }
        }
        ui.waitUntil(5_000) {
            ui.onAllNodes(androidx.compose.ui.test.hasText("空教室数据不完整") or
                androidx.compose.ui.test.hasText("当前节次暂无空闲教室")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("当前节次暂无空闲教室").assertDoesNotExist()
        ui.onNodeWithText("0 间空着").assertDoesNotExist()
        ui.onNodeWithText("空教室数据不完整").assertExists()
    }

    @Test fun missingOrCorruptDataDoesNotBecomeConfirmedEmptyBeforeSuccessfulRetry() {
        val pending = CompletableDeferred<Unit>()
        val requests = AtomicInteger()
        val snackbars = SnackbarController()
        ui.setContent {
            ParityAppFrame {
                EmptyRoomsPage(
                    load = { query, _ ->
                        when (requests.incrementAndGet()) {
                            1 -> Readout.Missing(ReadoutReason.NO_DATA)
                            2 -> Readout.Failed(ReadoutReason.CORRUPT)
                            else -> {
                                pending.await()
                                Readout.Fresh(EmptyRoomBoard.of(query.campus, query.date, query.slot, emptyList()))
                            }
                        }
                    },
                    onBack = {},
                    snackbars = snackbars,
                    backLabel = "课表",
                )
            }
        }
        try {
            ui.onNodeWithText("还没同步").assertExists()
            ui.onNodeWithText("当前节次暂无空闲教室").assertDoesNotExist()
            ui.onNodeWithText("0 间空着").assertDoesNotExist()
            ui.onNodeWithText("重新同步").assertIsEnabled().performClick()
            ui.onNodeWithText("空教室数据不完整").assertExists()
            ui.onNodeWithText("0 间空着").assertDoesNotExist()
            ui.onNodeWithText("当前节次暂无空闲教室").assertDoesNotExist()
            ui.onNodeWithText("重试").assertIsEnabled().performClick()
            ui.waitUntil(2_000) { requests.get() == 3 }
            ui.onNodeWithText("正在读取…").assertExists()
            ui.onNodeWithText("0 间空着").assertDoesNotExist()
            ui.onNodeWithText("空教室数据不完整").assertDoesNotExist()
        } finally {
            pending.complete(Unit)
        }
        ui.waitUntil(2_000) { ui.onAllNodes(androidx.compose.ui.test.hasText("当前节次暂无空闲教室")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("当前节次暂无空闲教室").assertExists()
        ui.onNodeWithText("0 间空着").assertExists()
        assertEquals(3, requests.get())
    }
}
