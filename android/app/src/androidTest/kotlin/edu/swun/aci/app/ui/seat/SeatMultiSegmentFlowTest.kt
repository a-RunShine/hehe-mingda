package edu.swun.aci.app.ui.seat

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.Choreographer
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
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
        // Count even a duplicate request rejected by the fake school's overlap guard.
        val reserveCalls = AtomicInteger()
        @Volatile var accountReadError = false
        @Volatile var nextWriteFailure: SeatWriteResult? = null
        private val ledger = ConcurrentHashMap<LocalDate, String>()
        private val ledgerPort = object : SeatLedgerPort {
            override fun readRaw(date: LocalDate) = ledger[date]
            override fun writeRaw(date: LocalDate, raw: String) { ledger[date] = raw }
            override fun savedDates(): Set<LocalDate> = ledger.keys.toSet()
        }
        fun seedLocal(record: SeatLedgerRecord) = SeatLedgerStore(ledgerPort).save(record)

        val desk = DefaultSeatDesk(
            preferencesPort = object : SeatPreferencesPort {
                private var value: String? = null
                override fun readRaw() = value
                override fun writeRaw(raw: String) { value = raw }
                override fun clear() { value = null }
            }, readPort = this, writePort = this, session = object : ChaoxingSessionPort {
                override fun hasCookie() = true
                override fun clear() = ChaoxingClearOutcome.Clean
            }, ledgerPort = ledgerPort, clock = { now },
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
            reserveCalls.incrementAndGet()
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
            SeatFinderContent(desk = f.desk, clock = { f.now })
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

    private fun confirmWhileReviewCanStillBeRetiring() {
        val confirm = compose.onNodeWithText("确认预约").assertIsDisplayed().assertHasClickAction()
        val previous = compose.mainClock.autoAdvance
        compose.mainClock.autoAdvance = false
        try {
            // Both taps address the real confirmation hit target. Freeze the test
            // animation clock so the old sheet cannot finish exiting between taps.
            // A duplicate would reach Fixture.reserveCalls before the overlap guard.
            confirm.performTouchInput {
                click(center)
                advanceEventTime(48)
                click(center)
            }
            compose.mainClock.advanceTimeByFrame()
        } finally {
            compose.mainClock.autoAdvance = previous
        }
    }

    private val reviewSemantics
        get() = hasTestTag("popup-sheet-grip") or
            hasText("预约前确认") or hasText("确认预约") or hasText("正在提交…") or
            hasText("确认预约 ·", substring = true)

    private fun reviewStillComposed() = compose.onAllNodes(reviewSemantics, useUnmergedTree = true)
        .fetchSemanticsNodes().isNotEmpty()

    /** Business state may already be visible while the old Dialog is still exiting. */
    private fun captureFirstReceipt(name: String) {
        val previous = compose.mainClock.autoAdvance
        compose.mainClock.autoAdvance = false
        try {
            val reviewPresent = reviewStillComposed()
            // The receipt can appear before the outgoing confirmation leaves the window.
            // The retiring review is neither an active invalid plan nor an actionable form.
            assertReviewRetired()
            capture("$name-first-observed")
            assertReviewRetired()
            val ctx = InstrumentationRegistry.getInstrumentation().targetContext
            File(ctx.filesDir, "seat-ux-qa/multi-$name-first-observed.txt").writeText(
                "review_semantics_present=$reviewPresent\n" +
                    "false_invalid_warning_count=0\nretiring_review_action_count=0\n" +
                    "First business-state observation; not a stable visual endpoint.\n",
            )
        } finally {
            compose.mainClock.autoAdvance = previous
        }
    }

    private fun assertReviewRetired() {
        compose.onAllNodesWithText("方案已失效，请返回重新查询。", useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodes(hasClickAction() and
            (hasText("确认预约") or hasText("正在提交…") or hasText("取消") or hasText("在学校官方页面继续")),
            useUnmergedTree = true).assertCountEquals(0)
    }

    private fun waitForRealRenderFrames() {
        val latch = CountDownLatch(1)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val choreographer = Choreographer.getInstance()
            // The next two complete display frame opportunities happen before
            // the third callback; this also lets the dismissed window's surface leave.
            choreographer.postFrameCallback {
                choreographer.postFrameCallback {
                    choreographer.postFrameCallback { latch.countDown() }
                }
            }
        }
        check(latch.await(3, TimeUnit.SECONDS)) { "Display did not produce three render frame opportunities" }
        instrumentation.waitForIdleSync()
    }

    /** Prove retired controls and a stable display, not merely new receipt semantics. */
    private fun captureSettledReceipt(name: String, receiptLabel: String) {
        compose.waitUntil(timeoutMillis = 8_000) { !reviewStillComposed() }
        compose.onAllNodes(reviewSemantics, useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodes(hasClickAction() and hasText("确认预约")).assertCountEquals(0)
        assertReviewRetired()
        val i = InstrumentationRegistry.getInstrumentation()
        val dir = File(i.targetContext.filesDir, "seat-ux-qa").apply { mkdirs() }
        val deadline = SystemClock.uptimeMillis() + 8_000
        var before: Bitmap? = null
        try {
            do {
                waitForRealRenderFrames()
                compose.waitForIdle()
                // Recheck after the real display frames, so a reappearing old
                // sheet invalidates the endpoint rather than being cropped out.
                compose.onAllNodes(reviewSemantics, useUnmergedTree = true).assertCountEquals(0)
                assertReviewRetired()
                compose.onNodeWithText(receiptLabel).assertExists()
                val screenshot = i.uiAutomation.takeScreenshot() ?: error("No screenshot")
                var retained = false
                try {
                    if (before?.sameAs(screenshot) == true) {
                        File(dir, "multi-$name.png").outputStream().use {
                            check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
                        }
                        File(dir, "multi-$name-stable.txt").writeText(
                            "review_semantics_present=false\n" +
                                "confirm_action_count=0\n" +
                                "two identical full-display samples separated by display frame opportunities\n",
                        )
                        return
                    }
                    before?.recycle()
                    before = screenshot
                    retained = true
                } finally {
                    if (!retained) screenshot.recycle()
                }
            } while (SystemClock.uptimeMillis() < deadline)
            error("Receipt display did not stabilize after review window left: $name")
        } finally {
            before?.recycle()
        }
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
        confirmWhileReviewCanStillBeRetiring()
        awaitLabel("16:00–20:00")
        captureFirstReceipt("two")
        compose.onNodeWithText("10:30–14:00").assertIsDisplayed()
        compose.onNodeWithText("添加时段").assertHasClickAction()
        assertEquals(listOf(morning, 960 to 1200), f.writes.map { it.startMinute to it.endMinute })
        val persisted = runBlocking { f.desk.loadResultFor(date) } as SeatTodayResult.Present
        assertEquals(listOf("test-booking-1", "test-booking-2"), persisted.record.segments.map { it.reserveId })
        captureSettledReceipt("two", "16:00–20:00")
        assertEquals("retiring confirmation cannot issue another reserve call", 2, f.reserveCalls.get())
    }

    @Test fun verifiedSchoolRowButUnfinishedLocalWriteKeepsOneBlockedAgenda() {
        val f = Fixture(now)
        val segment = ReservationSegment(date, north.room, "080", 660, 840, "school-proof", SegmentStatus.RESERVED)
        f.school += SeatReservationRecord("school-proof", "080", 660, 840, date,
            SeatReservationRecord.STATUS_PENDING, north.roomId, north.shortName)
        f.seedLocal(SeatLedgerRecord(date,north.room,"080",StudyPeriod(660,840),listOf(segment),
            status=SeatLedgerRunStatus.NEEDS_HUMAN,completed=false,updatedAt=now))
        show(f)
        awaitLabel("今天的安排")
        awaitLabel("学校已确认时段；本机上次提交仍待处理，暂不能添加时段。")
        compose.onNodeWithText("11:00–14:00").assertExists()
        compose.onNodeWithText("先核对本次预约").assertIsNotEnabled()
        compose.onAllNodesWithText("待核对").assertCountEquals(1)
        compose.onAllNodes(hasText("添加时段") and hasClickAction() and isEnabled()).assertCountEquals(0)
        assertEquals(0,f.reserveCalls.get())
    }

    @Test fun partialReceiptBesideOfficialAgendaHasOneActionSetAndDisclosesLocalOnlySlot() {
        val at = date.atTime(10, 29)
        val f = Fixture(at)
        f.school += SeatReservationRecord("external", "001", 600, 720, date,
            SeatReservationRecord.STATUS_IN_USE, north.roomId, north.shortName)
        f.school += SeatReservationRecord("matched", "013", 720, 1080, date,
            SeatReservationRecord.STATUS_PENDING, north.roomId, north.shortName)
        f.seedLocal(SeatLedgerRecord(date, north.room, "013", StudyPeriod(720, 1350),
            segments = listOf(
                ReservationSegment(date, north.room, "013", 720, 1080, "matched", SegmentStatus.RESERVED),
                ReservationSegment(date, north.room, "013", 1080, 1320, "device-only", SegmentStatus.RESERVED),
            ),
            uncovered = listOf(UncoveredInterval(1320, 1350, UncoveredReason.NOT_AVAILABLE)),
            status = SeatLedgerRunStatus.PARTIAL, completed = true, updatedAt = at))
        show(f)

        awaitLabel("部分预约成功")
        capture("partial-first-observation")
        awaitLabel("校方待核对")
        listOf("今天的安排", "10:00–12:00", "12:00–18:00", "18:00–22:00", "部分预约成功",
            "查看时段明细", "打开学习通", "核对状态").forEach {
            compose.onAllNodesWithText(it).assertCountEquals(1)
        }
        compose.onNodeWithText("学习中").assertExists()
        compose.onNodeWithText("待签到").assertExists()
        compose.onNodeWithText("先核对本次预约").assertIsNotEnabled()
        compose.onNodeWithText("2 段已确认", substring = true).assertDoesNotExist()
        listOf("22:00–22:30", "未覆盖", "预约成功", "打开学习通办理", "核对学校签到状态", "重新找座",
            "预约此座", "确认预约").forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        capture("partial-official-agenda")
        compose.onNodeWithText("查看时段明细").performScrollTo().performClick()
        compose.onNodeWithText("收起时段明细").assertExists()
        compose.onAllNodesWithText("已确认").assertCountEquals(1)
        compose.onNodeWithText("本机待核验").assertExists()
        compose.onNodeWithText("22:00–22:30").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("未覆盖").assertExists()
        capture("partial-attempt-detail")
        compose.onNodeWithText("收起时段明细").performScrollTo().performClick()
        compose.onNodeWithText("未覆盖").assertDoesNotExist()
        compose.onNodeWithText("查看时段明细").assertExists()
        assertEquals("opening or closing local details must never submit a reservation", 0, f.reserveCalls.get())
        assertEquals(listOf("external", "matched"), f.school.map { it.reserveId })
    }

    @Test fun existingBookingAndUncertainSecondAttemptKeepOldRowButDisableNewActions() {
        val f = Fixture(now)
        f.school += SeatReservationRecord("existing-080", "080", morning.first, morning.second, date,
            SeatReservationRecord.STATUS_PENDING, north.roomId, north.shortName)
        show(f)
        awaitLabel("今天的安排")
        compose.onNodeWithText("添加时段").assertIsEnabled().performClick()
        compose.onNodeWithContentDescription("选择结束时间").performClick()
        compose.onNodeWithContentDescription("结束 20:00").performScrollTo().performClick()
        compose.onNodeWithContentDescription("选择开始时间").performClick()
        compose.onNodeWithContentDescription("开始 16:00").performScrollTo().performClick()
        compose.onNodeWithText("应用时段").performClick()
        compose.onNodeWithText("找五区推荐座位").performScrollTo().performClick()
        compose.onNodeWithText("预约此座").performScrollTo().performClick()
        f.nextWriteFailure = SeatWriteResult.NeedsHuman(message = "fixture: result not confirmed")
        confirmWhileReviewCanStillBeRetiring()
        awaitLabel("需要人工核对")
        compose.waitUntil(8_000) {
            compose.onAllNodesWithText("核对状态").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("10:30–14:00").assertExists()
        val unsafeAction = (hasText("添加时段") or hasText("预约此座") or hasText("确认预约")) and hasClickAction() and isEnabled()
        assertEquals("a pending new attempt must not enable another attempt on an existing agenda",
            0, compose.onAllNodes(unsafeAction).fetchSemanticsNodes().size)
        assertEquals(1, f.reserveCalls.get())
        assertEquals("existing-080", f.school.single().reserveId)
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
        confirmWhileReviewCanStillBeRetiring()
        awaitLabel("今天的安排")
        captureFirstReceipt("cancelled-new-success")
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
        captureSettledReceipt("cancelled-new-success", "17:00–21:00")
        assertEquals("retiring confirmation cannot issue another reserve call", 2, f.reserveCalls.get())
    }

    @Test fun cancelledMorningNewBookingRejectedDoesNotInheritTheOldSuccess() {
        val f = newSeatAfterCancellation()
        f.nextWriteFailure = SeatWriteResult.BusinessError(message = "test: school refused 077")
        confirmWhileReviewCanStillBeRetiring()
        awaitLabel("预约失败")
        captureFirstReceipt("cancelled-new-rejected")
        compose.onNodeWithText("077 号", substring = true).assertExists()
        compose.onNodeWithText("预约成功").assertDoesNotExist()
        compose.onNodeWithText("080 号").assertDoesNotExist()
        assertEquals(2, f.writes.size)
        assertTrue(f.writes.last().seat == "077")
        assertTrue(f.school.single().isCancelledStatus)
        captureSettledReceipt("cancelled-new-rejected", "预约失败")
        assertEquals("retiring confirmation cannot issue another reserve call", 2, f.reserveCalls.get())
    }

    @Test fun cancelledMorningLossOfOfficialEvidenceBlocksNewWriteInsteadOfReusingReceipt() {
        val f = newSeatAfterCancellation()
        f.accountReadError = true
        confirmWhileReviewCanStillBeRetiring()
        awaitLabel("需要人工核对")
        captureFirstReceipt("cancelled-new-unknown")
        compose.onNodeWithText("预约成功").assertDoesNotExist()
        compose.onNodeWithText("080 号").assertDoesNotExist()
        assertEquals(1, f.writes.size)
        assertTrue(f.school.single().isCancelledStatus)
        captureSettledReceipt("cancelled-new-unknown", "需要人工核对")
        assertEquals("retiring confirmation cannot issue another reserve call", 1, f.reserveCalls.get())
    }
}
