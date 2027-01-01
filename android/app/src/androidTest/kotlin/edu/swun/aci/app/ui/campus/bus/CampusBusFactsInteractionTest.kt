package edu.swun.aci.app.ui.campus.bus

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.bus.BusBoardProjector
import edu.swun.aci.campus.bus.BusSchedule
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CampusBusFactsInteractionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun wrongDirectionReadoutNeverBecomesConfirmedEmptyForSelectedRoute() {
        val loader = BusBoardLoader { query ->
            Readout.Fresh(BusBoardProjector.project(BusSchedule(emptyList()), query.direction.reversed, query.dayType, query.now))
        }
        ui.setContent {
            ParityAppFrame { CampusBusScreen(loader, fixedNow = LocalDateTime.of(2026, 12, 31, 9, 0)) }
        }
        ui.waitUntil(5_000) {
            ui.onAllNodes(androidx.compose.ui.test.hasText("校车数据不完整") or
                androidx.compose.ui.test.hasText("今日暂无校车班次")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("今日暂无校车班次").assertDoesNotExist()
        ui.onNodeWithText("校车数据不完整").assertExists()
    }

    @Test fun retryRetiresFailedNoticeWhilePendingAndOnlyPublishesLatestReadout() {
        val pending = CompletableDeferred<Unit>()
        val requests = AtomicInteger()
        val loader = BusBoardLoader { query ->
            if (requests.incrementAndGet() == 1) {
                Readout.Failed(ReadoutReason.TRANSPORT)
            } else {
                pending.await()
                Readout.Fresh(BusBoardProjector.project(BusSchedule(emptyList()), query.direction, query.dayType, query.now))
            }
        }
        ui.setContent {
            ParityAppFrame { CampusBusScreen(loader, fixedNow = LocalDateTime.of(2026, 12, 31, 9, 0)) }
        }
        ui.onNodeWithText("校车时刻获取失败").assertExists()
        ui.onNodeWithText("今日暂无校车班次").assertDoesNotExist()
        val routeControl = ui.onNodeWithContentDescription("切换往返方向")
        val anchor = routeControl.getUnclippedBoundsInRoot()
        try {
            ui.onNodeWithText("重试").assertIsEnabled().performClick()
            ui.waitUntil(2_000) { requests.get() == 2 }
            ui.onNodeWithText("正在读取校车时刻…").assertExists()
            ui.onNodeWithText("校车时刻获取失败").assertDoesNotExist()
            ui.onNodeWithText("重试").assertDoesNotExist()
            ui.onNodeWithText("今日暂无校车班次").assertDoesNotExist()
            assertEquals(anchor.top.value, routeControl.getUnclippedBoundsInRoot().top.value, 1f)
            routeControl.assertIsEnabled()
        } finally {
            pending.complete(Unit)
        }
        ui.waitUntil(2_000) { ui.onAllNodes(androidx.compose.ui.test.hasText("今日暂无校车班次")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("今日暂无校车班次").assertExists()
        ui.onNodeWithText("校车时刻获取失败").assertDoesNotExist()
        assertEquals(2, requests.get())
    }
}
