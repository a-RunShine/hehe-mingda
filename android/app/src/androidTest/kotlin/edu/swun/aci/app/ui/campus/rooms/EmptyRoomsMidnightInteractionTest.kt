package edu.swun.aci.app.ui.campus.rooms

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.app.ui.app.popup.SnackbarController
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.rooms.EmptyRoomBoard
import edu.swun.aci.campus.rooms.EmptyRoomQuery
import edu.swun.aci.campus.rooms.EmptyRoomRecord
import edu.swun.aci.campus.rooms.SlotRange
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EmptyRoomsMidnightInteractionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun todayRollsOverWithoutShowingYesterdayAsEmptyOrChangingMySlot() = verifyRollover(0)

    @Test fun tomorrowRollsOverWithMyChosenSlot() = verifyRollover(1)

    @Test fun lateOldDayReplyCannotOverwriteTheNewDayBoard() {
        val clock = RolloverClock()
        val requests = CopyOnWriteArrayList<EmptyRoomQuery>()
        val pending = CompletableDeferred<Unit>()
        val lateReturned = AtomicBoolean(false)
        val before = LocalDate.of(2026, 12, 31)
        val snackbars = SnackbarController()
        ui.setContent {
            ParityAppFrame {
                EmptyRoomsPage(
                    clock = clock,
                    load = { query, _ ->
                        requests.add(query)
                        if (query.date == before) {
                            withContext(NonCancellable) { pending.await() }
                            lateReturned.set(true)
                            Readout.Fresh(empty(query))
                        } else {
                            Readout.Fresh(available(query))
                        }
                    },
                    onBack = {}, snackbars = snackbars,
                )
            }
        }
        try {
            ui.waitUntil(5_000) { requests.size == 1 }
            clock.advanceToNextDay()
            ui.waitUntil(5_000) { requests.any { it.date == before.plusDays(1) } }
            ui.onNodeWithText("共 1 间空着").assertExists()
        } finally {
            pending.complete(Unit)
        }
        ui.waitUntil(5_000) { lateReturned.get() }
        ui.onNodeWithText("共 1 间空着").assertExists()
        ui.onNodeWithText("0 间空着").assertDoesNotExist()
        assertEquals(2, requests.size)
    }

    private fun verifyRollover(dayOffset: Int) {
        val clock = RolloverClock()
        val requests = CopyOnWriteArrayList<EmptyRoomQuery>()
        val pending = CompletableDeferred<Unit>()
        val before = LocalDate.of(2026, 12, 31).plusDays(dayOffset.toLong())
        val after = before.plusDays(1)
        val chosen = SlotRange.pairs[1]
        val snackbars = SnackbarController()
        ui.setContent {
            ParityAppFrame {
                EmptyRoomsPage(
                    clock = clock,
                    load = { query, _ ->
                        requests.add(query)
                        if (query.date == after) {
                            pending.await()
                            Readout.Fresh(available(query))
                        } else {
                            Readout.Fresh(empty(query))
                        }
                    },
                    onBack = {}, snackbars = snackbars,
                )
            }
        }
        try {
            ui.onNodeWithText("0 间空着").assertExists()
            ui.onNodeWithText("今天").performClick()
            if (dayOffset == 1) ui.onNodeWithText("明天").performClick()
            ui.onNodeWithText("3–4 节").performClick()
            ui.onNodeWithText("应用").performClick()
            ui.waitUntil(5_000) { requests.any { it.date == before && it.slot == chosen } }
            ui.onNodeWithText("当前节次暂无空闲教室").assertExists()
            clock.advanceToNextDay()
            ui.waitUntil(5_000) { requests.any { it.date == after } }
            ui.onNodeWithText("正在读取…").assertExists()
            ui.onNodeWithText("0 间空着").assertDoesNotExist()
            ui.onNodeWithText("当前节次暂无空闲教室").assertDoesNotExist()
            assertEquals(chosen, requests.last().slot)
        } finally {
            pending.complete(Unit)
        }
        ui.onNodeWithText("共 1 间空着").assertExists()
        ui.onNodeWithText("3–4 节").assertExists()
        ui.onNodeWithText(if (dayOffset == 0) "今天" else "明天").assertExists()
        assertEquals(3, requests.size)
    }

    private fun empty(query: EmptyRoomQuery) =
        EmptyRoomBoard.of(query.campus, query.date, query.slot, emptyList())

    private fun available(query: EmptyRoomQuery) = EmptyRoomBoard.of(
        query.campus, query.date, query.slot, listOf(EmptyRoomRecord("教学楼", roomName = "201")),
    )
}

private class RolloverClock(
    private val time: AtomicReference<Instant> =
        AtomicReference(Instant.parse("2026-12-31T15:59:59Z")),
    private val zone: ZoneId = ZoneId.of("Asia/Shanghai"),
) : Clock() {
    override fun getZone(): ZoneId = zone
    override fun withZone(zone: ZoneId): Clock = RolloverClock(time, zone)
    override fun instant(): Instant = time.get()
    fun advanceToNextDay() { time.set(Instant.parse("2026-12-31T16:00:01Z")) }
}
