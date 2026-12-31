package edu.swun.aci.app.ui.seat

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.seat.*
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real screen + real booking orchestration; only the school, clock and storage are replaced. */
@RunWith(AndroidJUnit4::class)
class SeatMultiSegmentFlowTest {
    @get:Rule val compose = createComposeRule()
    private val now = LocalDateTime.of(2026, 12, 31, 10, 1)
    private val date = now.toLocalDate()
    private val north = SeatAreas.require("north-1f-zhulao")
    private val morning = 630 to 840

    private class Fixture(val now: LocalDateTime) : SeatReadPort, SeatWritePort {
        val school = CopyOnWriteArrayList<SeatReservationRecord>()
        val writes = CopyOnWriteArrayList<ReservationSegment>()
        @Volatile var accountReadError = false
        @Volatile var nextWriteFailure: SeatWriteResult? = null
        private val ledger = ConcurrentHashMap<LocalDate, String>()
        val desk = DefaultSeatDesk(
            preferencesPort = object : SeatPreferencesPort {
                private var value: String? = null
                override fun readRaw() = value
                override fun writeRaw(raw: String) { value = raw }
                override fun clear() { value = null }
            }, readPort = this, writePort = this, session = object : ChaoxingSessionPort {
                override fun hasCookie() = true
                override fun clear() = ChaoxingClearOutcome.Clean
            }, ledgerPort = object : SeatLedgerPort {
                override fun readRaw(date: LocalDate) = ledger[date]
                override fun writeRaw(date: LocalDate, raw: String) { ledger[date] = raw }
                override fun savedDates(): Set<LocalDate> = ledger.keys.toSet()
            }, clock = { now },
        )
        override suspend fun readDay(request: SeatDayRequest) = SeatReadResult.Success(request.roomId,
            request.date, request.candidateSeats.map { SeatAvailability.allDay(it) })
        override suspend fun readAreaDay(request: SeatAreaDayRequest): RoomDayReadResult {
            val area = SeatAreas.requireByRoomId(request.roomId)
            val occupied = school.filter { it.date == request.date && it.roomId == request.roomId && !it.isCancelledStatus }
                .groupBy { it.seat!! }.mapValues { (_, rows) -> rows.map { MinuteRange(it.startMinute!!, it.endMinute!!) } }
            return RoomDayReadResult.Known(AreaDayAvailability.Known(area.id, request.date, area.roomId,
                seatUsed = occupied, closed = area.id != "north-1f-zhulao"))
        }
        override suspend fun myReservations(date: LocalDate): SeatReservationsResult =
            if (accountReadError) SeatReservationsResult.TransportFailed("test: offline before confirming")
            else SeatReservationsResult.Success(date, school.toList())
        override suspend fun reserve(segment: ReservationSegment): SeatWriteResult {
            check(school.none { it.date == segment.date && !it.isCancelledStatus &&
                it.startMinute!! < segment.endMinute && segment.startMinute < it.endMinute!! })
            writes += segment
            nextWriteFailure?.let { return it }
            val id = "test-booking-${writes.size}"
            school += SeatReservationRecord(id, segment.seat, segment.startMinute, segment.endMinute, segment.date,
                SeatReservationRecord.STATUS_PENDING, segment.room.id, segment.room.name)
            return SeatWriteResult.Ok(id)
        }
        override suspend fun cancel(reserveId: String): SeatWriteResult = error("unexpected cancellation")
        override suspend fun checkIn(segment: ReservationSegment): SeatWriteResult = error("unexpected attendance action")
        override suspend fun checkOut(segment: ReservationSegment): SeatWriteResult = error("unexpected attendance action")
    }

    private fun show(f: Fixture) {
        compose.setContent { ParityAppFrame { Box(Modifier.fillMaxSize().statusBarsPadding()) {
            SeatFinderContent(desk = f.desk, clock = { now })
        } } }
    }

    private fun awaitLabel(label: String) {
        compose.waitUntil(timeoutMillis = 8_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val i = InstrumentationRegistry.getInstrumentation()
        val b = i.uiAutomation.takeScreenshot() ?: error("No screenshot")
        try {
            val dir = File(i.targetContext.filesDir, "seat-ux-qa").apply { mkdirs() }
            File(dir, "multi-$name.png").outputStream().use { check(b.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { b.recycle() }
    }

    @Test fun confirmedMorningThenIndependentlyChooseEveningAndKeepBoth() {
        val f = Fixture(now)
        val first = ReservationSegment(date, north.room, "080", morning.first, morning.second)
        runBlocking {
            val result = f.desk.submitConfirmedPlan(DayPlan(date, north.room, first.seat,
                StudyPeriod(first.startMinute, first.endMinute), listOf(first), emptyList()), now)
            assertTrue(result is BookingRunOutcome.Planned)
        }
        assertEquals(1, f.writes.size)
        show(f)
        awaitLabel("今天的安排")
        compose.onNodeWithText("10:30–14:00").assertIsDisplayed()
        compose.onNodeWithText("080 号", substring = true).assertIsDisplayed()
        val add = compose.onNodeWithText("添加时段").assertIsDisplayed().assertHasClickAction()
        capture("one")
        add.performClick()
        compose.onNodeWithContentDescription("选择结束时间").performClick()
        compose.onNodeWithContentDescription("结束 20:00").performScrollTo().performClick()
        compose.onNodeWithContentDescription("选择开始时间").performClick()
        compose.onNodeWithContentDescription("开始 16:00").performScrollTo().performClick()
        compose.onNodeWithText("应用时段").performClick()
        compose.onNodeWithText("找五区推荐座位").performScrollTo().performClick()
        compose.onNodeWithText("预约此座").performScrollTo().performClick()
        compose.onNodeWithText("确认预约").assertIsDisplayed()
        assertEquals(1, f.writes.size)
        capture("review")
        compose.onNodeWithText("确认预约").performClick()
        awaitLabel("16:00–20:00")
        compose.onNodeWithText("10:30–14:00").assertIsDisplayed()
        compose.onNodeWithText("添加时段").assertHasClickAction()
        assertEquals(listOf(morning, 960 to 1200), f.writes.map { it.startMinute to it.endMinute })
        val persisted = runBlocking { f.desk.loadResultFor(date) } as SeatTodayResult.Present
        assertEquals(listOf("test-booking-1", "test-booking-2"), persisted.record.segments.map { it.reserveId })
        capture("two")
    }

    @Test fun externalBookingsAppearWithoutLocalLedgerAndEditorDismissNeverBooks() {
        val f = Fixture(now)
        for ((i, range) in listOf(morning, 960 to 1050, 1140 to 1170).withIndex()) {
            f.school += SeatReservationRecord("other-$i", "080", range.first, range.second, date,
                SeatReservationRecord.STATUS_PENDING, north.roomId, north.shortName)
        }
        show(f)
        awaitLabel("今天的安排")
        listOf("10:30–14:00", "16:00–17:30", "19:00–19:30").forEach { compose.onNodeWithText(it).assertExists() }
        val add = compose.onNodeWithText("添加时段").performScrollTo()
        capture("three")
        add.performClick()
        compose.onNodeWithText("应用时段").assertExists()
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        compose.onNodeWithText("添加时段").assertExists()
        assertTrue(f.writes.isEmpty())
        assertSame(SeatTodayResult.Missing, runBlocking { f.desk.loadResultFor(date) })
    }


    private fun newSeatAfterCancellation(): Fixture {
        val f = Fixture(now)
        val first = ReservationSegment(date, north.room, "080", morning.first, morning.second)
        runBlocking {
            assertTrue(f.desk.submitConfirmedPlan(DayPlan(date, north.room, first.seat,
                StudyPeriod(first.startMinute, first.endMinute), listOf(first), emptyList()), now)
                is BookingRunOutcome.Planned)
        }
        show(f)
        awaitLabel("10:30–14:00")
        assertEquals(1, f.writes.size)
        // Learning Pass changes its official record while Hehe's old receipt is visible.
        f.school[0] = f.school[0].copy(status = SeatReservationRecord.STATUS_CANCELLED)
        compose.onNodeWithText("核对状态").performScrollTo().performClick()
        compose.waitUntil(8_000) {
            compose.onAllNodesWithText("重新找座").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("找五区推荐座位").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("预约成功").assertDoesNotExist()
        if (compose.onAllNodesWithText("重新找座").fetchSemanticsNodes().isNotEmpty())
            compose.onNodeWithText("重新找座").performScrollTo().performClick()
        // The cancelled morning may remain explicitly cancelled history, but must
        // not monopolize the screen or be announced as a current success.
        compose.onNodeWithText("找五区推荐座位").assertIsDisplayed()
        if (compose.onAllNodesWithText("10:30–14:00", substring = true).fetchSemanticsNodes().isNotEmpty())
            compose.onNodeWithText("预约已取消").assertExists()
        capture("cancelled-refresh")
        compose.onNodeWithText("改时段").performScrollTo().performClick()
        if (compose.onAllNodesWithContentDescription("选择开始时间").fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithContentDescription("选择结束时间").performClick()
            compose.onNodeWithContentDescription("结束 21:00").performScrollTo().performClick()
            compose.onNodeWithContentDescription("选择开始时间").performClick()
            compose.onNodeWithContentDescription("开始 17:00").performScrollTo().performClick()
        } else {
            compose.onNodeWithText("自定时段").performClick()
            // Given the fixed 10:01 clock, initial custom interval is 10:30–14:30.
            repeat(13) { compose.onNodeWithContentDescription("到推后半小时").performClick() }
            repeat(13) { compose.onNodeWithContentDescription("从推后半小时").performClick() }
        }
        compose.onNodeWithText("应用时段").performClick()
        compose.onNodeWithText("17:00–21:00").assertExists()
        compose.onNodeWithText("找五区推荐座位").performScrollTo().performClick()
        compose.onNodeWithText("在图上看 ›").performScrollTo().performClick()
        compose.onNodeWithText("找座号").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("077")
        compose.onNodeWithText("在地图上定位").performScrollTo().performClick()
        compose.onNodeWithText("077", substring = true).assertExists()
        compose.onNodeWithText("预约此座").performClick()
        compose.onNodeWithText("确认预约").assertIsDisplayed()
        compose.onNode(hasText("确认预约 ·", substring = true) and hasText("077", substring = true)).assertIsDisplayed()
        compose.onNode(hasText("077", substring = true) and hasText("17:00–21:00", substring = true)).assertExists()
        assertEquals(1, f.writes.size)
        capture("cancelled-new-review")
        return f
    }

    @Test fun cancelledMorningThenMapSeat077ShowsOnlyTheActualNewBooking() {
        val f = newSeatAfterCancellation()
        compose.onNodeWithText("确认预约").performClick()
        awaitLabel("今天的安排")
        compose.onNodeWithText("17:00–21:00").assertIsDisplayed()
        compose.onNodeWithText("077 号", substring = true).assertIsDisplayed()
        compose.onNodeWithText("080 号").assertDoesNotExist()
        compose.onNodeWithText("10:30–14:00").assertDoesNotExist()
        assertEquals(2, f.writes.size)
        assertEquals("077", f.writes.last().seat)
        assertEquals(1020 to 1260, f.writes.last().let { it.startMinute to it.endMinute })
        assertTrue(f.school[0].isCancelledStatus)
        assertEquals("077", f.school[1].seat)
        assertEquals("test-booking-2", f.school[1].reserveId)
        capture("cancelled-new-success")
    }

    @Test fun cancelledMorningNewBookingRejectedDoesNotInheritTheOldSuccess() {
        val f = newSeatAfterCancellation()
        f.nextWriteFailure = SeatWriteResult.BusinessError(message = "test: school refused 077")
        compose.onNodeWithText("确认预约").performClick()
        awaitLabel("预约失败")
        compose.onNodeWithText("077 号", substring = true).assertExists()
        compose.onNodeWithText("预约成功").assertDoesNotExist()
        compose.onNodeWithText("080 号").assertDoesNotExist()
        assertEquals(2, f.writes.size)
        assertTrue(f.writes.last().seat == "077")
        assertTrue(f.school.single().isCancelledStatus)
        capture("cancelled-new-rejected")
    }

    @Test fun cancelledMorningLossOfOfficialEvidenceBlocksNewWriteInsteadOfReusingReceipt() {
        val f = newSeatAfterCancellation()
        f.accountReadError = true
        compose.onNodeWithText("确认预约").performClick()
        awaitLabel("需要人工核对")
        compose.onNodeWithText("预约成功").assertDoesNotExist()
        compose.onNodeWithText("080 号").assertDoesNotExist()
        assertEquals(1, f.writes.size)
        assertTrue(f.school.single().isCancelledStatus)
        capture("cancelled-new-unknown")
    }
}
