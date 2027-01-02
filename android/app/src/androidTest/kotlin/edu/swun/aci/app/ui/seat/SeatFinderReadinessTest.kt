package edu.swun.aci.app.ui.seat

import android.graphics.Bitmap
import android.view.Choreographer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.seat.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Real SeatFinderContent, fake read-only account; never opens a WebView or school endpoint. */
@RunWith(AndroidJUnit4::class)
class SeatFinderReadinessTest {
    @get:Rule val ui = createComposeRule()
    private val fixed = LocalDateTime.of(2027, 2, 3, 19, 10)
    private val day = fixed.toLocalDate()
    private val area = SeatAreas.ALL.first()
    private val dark get() = InstrumentationRegistry.getArguments().getString("motion_theme", "dark") == "dark"
    private val fixtures = mutableListOf<Desk>()

    private class Desk : SeatDesk {
        val reads = CopyOnWriteArrayList<LocalDate>()
        val localReads = AtomicInteger()
        val queries = AtomicInteger()
        val writes = AtomicInteger()
        private val gates = ConcurrentHashMap<LocalDate, CompletableDeferred<SeatRecordBook>>()
        private val allocated = CopyOnWriteArrayList<CompletableDeferred<SeatRecordBook>>()
        fun gate(date: LocalDate) = gates.computeIfAbsent(date) { newGate() }
        fun replace(date: LocalDate) = newGate().also { gates[date] = it }
        private fun newGate() = CompletableDeferred<SeatRecordBook>().also { allocated += it }
        fun unblock() {
            allocated.forEach { it.complete(SeatRecordBook.of(SeatReservationsResult.TransportFailed("fixture disposed"), emptyMap())) }
        }
        override suspend fun loadReservationBook(today: LocalDate): SeatRecordBook {
            val pending = gate(today)
            reads += today
            // Simulate a port that finishes even after an old request is retired.
            return withContext(NonCancellable) { pending.await() }
        }
        override suspend fun loadPreferences() = SeatPreferencesLoad.Missing
        override suspend fun savePreferences(preferences: SeatPreferences): SeatPreferencesSaveResult = error("unexpected write")
        override suspend fun resetPreferences() = error("unexpected reset")
        override suspend fun checkSession() = SeatSessionCheck(SeatSessionState.CONNECTED)
        override suspend fun signOutChaoxing(): ChaoxingClearOutcome = error("unexpected sign out")
        override suspend fun previewPlan(date: LocalDate?): SeatPreviewResult = error("unexpected auto preview")
        override suspend fun planReservation(date: LocalDate, studyPeriod: StudyPeriod, candidates: List<SeatKey>): SeatReservationQueryOutcome = error("unexpected auto preview")
        override suspend fun submitConfirmedPlan(plan: DayPlan, now: LocalDateTime): BookingRunOutcome {
            writes.incrementAndGet()
            error("unexpected reservation")
        }
        override suspend fun queryToday(request: TodayQueryRequest): SeatTodayQueryOutcome {
            queries.incrementAndGet()
            return SeatTodayQueryOutcome.Failed("fixture query unavailable")
        }
        override fun loginEntryUrl() = error("no real login in a fixture")
        override fun nextOpeningHint() = "今晚 18:00"
        override suspend fun loadTodayResult() = SeatTodayResult.Missing
        override suspend fun loadResultFor(date: LocalDate): SeatTodayResult {
            localReads.incrementAndGet()
            return SeatTodayResult.Missing
        }
        override suspend fun loadAttendanceStatus() = SeatAttendanceStatus.Missing
    }

    @After fun releaseReads() { fixtures.forEach { it.unblock() } }

    private fun desk() = Desk().also { fixtures += it }
    private fun row(date: LocalDate, seat: String) =
        SeatReservationRecord("synthetic-$seat", seat, 1170, 1260, date,
            SeatReservationRecord.STATUS_PENDING, area.roomId, area.shortName)
    private fun book(date: LocalDate, vararg rows: SeatReservationRecord, complete: Boolean = true) =
        SeatRecordBook.of(SeatReservationsResult.Success(date, rows.toList(), complete), emptyMap())
    private fun failed() = SeatRecordBook.of(SeatReservationsResult.TransportFailed("fixture offline"), emptyMap())
    private fun expired() = SeatRecordBook.of(SeatReservationsResult.SessionExpired("fixture expired"), emptyMap())
    private fun complete(gate: CompletableDeferred<SeatRecordBook>, value: SeatRecordBook) {
        assertTrue("fixture gate must be unreleased", gate.complete(value))
    }

    private fun show(desk: Desk, clock: () -> LocalDateTime = { fixed }) {
        ui.setContent {
            ParityAppFrame(dark = dark) {
                Box(Modifier.fillMaxSize().statusBarsPadding()) {
                    SeatFinderContent(desk = desk, clock = clock)
                }
            }
        }
    }

    private fun awaitRead(desk: Desk, date: LocalDate, previous: Int = 0) {
        ui.waitUntil(8_000) { desk.reads.count { it == date } > previous && desk.localReads.get() > 0 }
        ui.waitForIdle()
    }
    private fun await(label: String) = ui.waitUntil(8_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }

    private fun defaultCount() = ui.onAllNodesWithText("查询余座").fetchSemanticsNodes().size
    private fun wrongActions(state: String): Int {
        val confirmation = (hasText("预约此座") or (hasText("预约 ", substring = true) and hasText("号座", substring = true))) or hasText("确认预约")
        val find = hasText("查询余座") or hasText("重新查座")
        val add = hasText("添加时段")
        val forbidden = when (state) {
            "empty" -> confirmation or add
            "existing" -> confirmation or find
            else -> confirmation or find or add
        }
        return ui.onAllNodes(hasClickAction() and isEnabled() and forbidden).fetchSemanticsNodes().size
    }

    private fun capture(stem: String, state: String, desk: Desk) {
        ui.waitForIdle()
        val default = defaultCount()
        val wrong = wrongActions(state)
        val anchor = when (stem) {
            "cold-existing", "midnight-existing" -> "今天的安排"
            "empty-incomplete" -> "预约记录尚未核实"
            "empty-ready", "history-exit-ready" -> "查询余座"
            "refresh-pending", "history-exit-pending" -> "上次记录 · 待核对"
            "refresh-failed" -> "预约状态待核实，请核对后再添加。"
            "session-expired" -> "先连接学校图书馆"
            "date-tomorrow-ready" -> "查询余座"
            else -> "正在核对预约"
        }
        val anchorCount = ui.onAllNodesWithText(anchor).fetchSemanticsNodes().size
        val i = InstrumentationRegistry.getInstrumentation()
        val latch = CountDownLatch(1)
        i.runOnMainSync {
            Choreographer.getInstance().postFrameCallback {
                Choreographer.getInstance().postFrameCallback { latch.countDown() }
            }
        }
        check(latch.await(3, TimeUnit.SECONDS)) { "No real display frame" }
        val bitmap = i.uiAutomation.takeScreenshot() ?: error("No screenshot")
        val dir = File(i.targetContext.filesDir, "seat-entry-qa").apply { mkdirs() }
        try {
            File(dir, "entry-$stem.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
        File(dir, "entry-$stem.txt").writeText(
            "state=$state\ntheme=${if (dark) "dark" else "light"}\n" +
                "state_anchor=$anchor\nstate_anchor_count=$anchorCount\n" +
                "default_recommendation_count=$default\nactive_wrong_action_count=$wrong\n" +
                "query_calls=${desk.queries.get()}\nreserve_calls=${desk.writes.get()}\nbook_reads=${desk.reads.size}\n"
        )
        assertEquals("unexpected default recommendation at $stem", if (state == "empty") 1 else 0, default)
        assertEquals("old or wrong action still enabled at $stem", 0, wrong)
        assertEquals("expected visible read-state anchor at $stem: $anchor", 1, anchorCount)
        ui.onNodeWithText(anchor).assertIsDisplayed()
        assertEquals(0, desk.queries.get())
        assertEquals(0, desk.writes.get())
    }

    private fun advance(ms: Long) {
        val previous = ui.mainClock.autoAdvance
        ui.mainClock.autoAdvance = false
        try { ui.mainClock.advanceTimeBy(ms) }
        finally { ui.mainClock.autoAdvance = previous }
    }

    @Test fun initialDelayedReadGoesStraightToExistingAgenda() {
        val f = desk()
        val held = f.gate(day)
        show(f)
        awaitRead(f, day)
        // Keep the old baseline screenshot on a red run too: the assertion follows capture.
        capture("cold-first", "loading", f)
        ui.onNodeWithText("正在核对预约").assertIsDisplayed()
        advance(650)
        capture("cold-mid", "loading", f)
        complete(held, book(day, row(day, "017")))
        await("今天的安排")
        ui.onNodeWithText("017 号", substring = true).assertIsDisplayed()
        capture("cold-existing", "existing", f)
    }

    @Test fun completeEmptyIsTheOnlyPathToFinder() {
        val f = desk()
        val held = f.gate(day)
        show(f)
        awaitRead(f, day)
        complete(held, book(day, complete = false))
        await("预约记录尚未核实")
        capture("empty-incomplete", "error", f)
        val retry = f.replace(day)
        val before = f.reads.size
        ui.onNodeWithText("重新核对预约").performClick()
        awaitRead(f, day, before)
        ui.onNodeWithText("正在核对预约").assertExists()
        complete(retry, book(day))
        await("查询余座")
        capture("empty-ready", "empty", f)
        ui.onNodeWithText("查询余座").assertIsEnabled().performClick()
        ui.waitUntil(5_000) { f.queries.get() == 1 }
        assertEquals(0, f.writes.get())
    }

    @Test fun failedRefreshKeepsPriorRowsWithoutEnablingNewActions() {
        val f = desk()
        complete(f.gate(day), book(day, row(day, "018")))
        show(f)
        await("今天的安排")
        val next = f.replace(day)
        val count = f.reads.size
        val refresh = ui.onNodeWithText("核对状态").performScrollTo().assertIsDisplayed()
        val oldAdd = ui.onNodeWithText("添加时段").assertIsDisplayed().assertIsEnabled()
        val refreshPoint = refresh.fetchSemanticsNode().boundsInRoot.center
        val oldAddPoint = oldAdd.fetchSemanticsNode().boundsInRoot.center
        val previous = ui.mainClock.autoAdvance
        ui.mainClock.autoAdvance = false
        try {
            // Hit the old Add position immediately after refresh in the same test frame.
            ui.onRoot().performTouchInput {
                click(refreshPoint)
                advanceEventTime(48)
                click(oldAddPoint)
            }
            ui.mainClock.advanceTimeByFrame()
        } finally { ui.mainClock.autoAdvance = previous }
        awaitRead(f, day, count)
        ui.onNodeWithText("选择时段").assertDoesNotExist()
        ui.onNodeWithText("018 号", substring = true).assertExists()
        ui.onNodeWithText("上次记录 · 待核对").assertExists()
        ui.onNodeWithText("核对后可添加时段").assertIsNotEnabled()
        capture("refresh-pending", "loading", f)
        complete(next, failed())
        await("预约状态待核实，请核对后再添加。")
        ui.onNodeWithText("018 号", substring = true).assertExists()
        capture("refresh-failed", "error", f)

        // Explicit settings recheck creates a new session generation. A late old response
        // may contain a prior account's data, but it must not authorize or display on return.
        val oldGate = f.replace(day)
        val oldCount = f.reads.size
        ui.onNodeWithText("核对状态").performScrollTo().performClick()
        awaitRead(f, day, oldCount)
        ui.onNodeWithText("账户与设置").performScrollTo().performClick()
        val newGate = f.replace(day)
        val newCount = f.reads.size
        ui.onNodeWithText("重新检查").performScrollTo().performClick()
        awaitRead(f, day, newCount)
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        await("正在核对预约")
        complete(oldGate, book(day, row(day, "019")))
        advance(650)
        ui.onNodeWithText("018 号", substring = true).assertDoesNotExist()
        ui.onNodeWithText("019 号", substring = true).assertDoesNotExist()
        capture("session-pending", "loading", f)
        complete(newGate, expired())
        await("先连接学校图书馆")
        ui.onNodeWithText("018 号", substring = true).assertDoesNotExist()
        ui.onNodeWithText("019 号", substring = true).assertDoesNotExist()
        capture("session-expired", "error", f)
    }

    @Test fun historyCancellationRefreshesWorkspaceWhenClosed() {
        val f = desk()
        val active = row(day, "022")
        complete(f.gate(day), book(day, active))
        show(f)
        await("今天的安排")

        val history = f.replace(day)
        val beforeHistory = f.reads.size
        ui.onNodeWithText("我的预约").performClick()
        awaitRead(f, day, beforeHistory)
        val cancellation = book(day, active.copy(status = SeatReservationRecord.STATUS_CANCELLED))
        complete(history, cancellation)
        ui.waitUntil(8_000) { ui.onAllNodesWithText("已取消", substring = true).fetchSemanticsNodes().isNotEmpty() }

        val reconcile = f.replace(day)
        val beforeExit = f.reads.size
        ui.onNodeWithText("订座").performClick()
        ui.waitForIdle()
        // Capture even the old behavior's red state before asserting on request count.
        capture("history-exit-pending", "loading", f)
        awaitRead(f, day, beforeExit)
        ui.onNodeWithText("022 号", substring = true).assertExists()
        complete(reconcile, cancellation)
        await("查询余座")
        ui.onNodeWithText("022 号", substring = true).assertDoesNotExist()
        capture("history-exit-ready", "empty", f)

        // Visiting the same history again does not create an extra refresh when nothing changed.
        val identical = f.replace(day)
        val beforeIdentical = f.reads.size
        ui.onNodeWithText("我的预约").performClick()
        awaitRead(f, day, beforeIdentical)
        complete(identical, cancellation)
        ui.waitUntil(8_000) { ui.onAllNodesWithText("已取消", substring = true).fetchSemanticsNodes().isNotEmpty() }
        val afterHistory = f.reads.size
        ui.onNodeWithText("订座").performClick()
        ui.waitForIdle()
        advance(650)
        assertEquals("identical history doesn't trigger another request", afterHistory, f.reads.size)
        ui.onNodeWithText("查询余座").assertIsEnabled()
        assertEquals(0, f.queries.get())
        assertEquals(0, f.writes.get())
    }

    @Test fun repeatedTodayTomorrowSwitchNeverClipsTheCurrentPrimaryCard() {
        val f = desk()
        val time = fixed.withHour(9).withMinute(41)
        val tomorrow = day.plusDays(1)
        val todayRow = row(day, "081").copy(startMinute = 630, endMinute = 1260)
        complete(f.gate(day), book(day, todayRow))
        val tomorrowGate = f.gate(tomorrow)
        complete(tomorrowGate, book(tomorrow))
        show(f) { time }
        await("今天的安排")
        ui.onNodeWithText("今天的安排").assertIsDisplayed()
        val previous = ui.mainClock.autoAdvance
        ui.mainClock.autoAdvance = false
        try {
            repeat(3) {
                ui.onNodeWithText("明天").performClick()
                // Real IO completion may arrive between animation frames; keep the animation
                // clock stopped so its first content frame cannot be silently skipped.
                for (frame in 1..10) {
                    ui.mainClock.advanceTimeByFrame()
                    ui.waitForIdle()
                    val gate = ui.onAllNodesWithText("正在核对预约").fetchSemanticsNodes()
                    val headline = ui.onAllNodesWithText("今晚 18:00 开放明天预约").fetchSemanticsNodes()
                    assertTrue("tomorrow anchor missing, frame $frame", gate.isNotEmpty() || headline.isNotEmpty())
                    assertTrue("tomorrow anchor clipped, frame $frame", (gate + headline).any { it.boundsInRoot.height > 0f })
                    ui.onNodeWithText("今天的安排").assertDoesNotExist()
                }
                ui.mainClock.advanceTimeBy(600)
                ui.onNodeWithText("今天").performClick()
                for (frame in 1..10) {
                    ui.mainClock.advanceTimeByFrame()
                    ui.waitForIdle()
                    val today = ui.onAllNodesWithText("今天的安排").fetchSemanticsNodes()
                    assertTrue("today agenda missing/clipped, frame $frame", today.any { it.boundsInRoot.height > 0f })
                    ui.onNodeWithText("今晚 18:00 开放明天预约").assertDoesNotExist()
                }
                ui.mainClock.advanceTimeBy(600)
            }
        } finally { ui.mainClock.autoAdvance = previous }
        ui.onNodeWithText("081 号", substring = true).assertIsDisplayed()
        assertEquals(0, f.writes.get())
    }

    @Test fun dateSwitchAndReadCompletionKeepMapMovingContinuously() {
        val f = desk()
        val tomorrow = day.plusDays(1)
        val tomorrowRow = row(tomorrow, "081").copy(startMinute = 630, endMinute = 1080)
        complete(f.gate(day), book(day, complete = false))
        complete(f.gate(tomorrow), book(tomorrow, tomorrowRow))
        show(f)
        await("预约记录尚未核实")
        // Warm tomorrow's independent cached record, as in the phone video.
        ui.onNodeWithTag("seat-find-date-tomorrow").performClick()
        await("明天的安排")
        ui.onNodeWithTag("seat-find-date-today").performClick()
        await("预约记录尚未核实")
        ui.waitForIdle()

        val out = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "date-motion-qa")
            .apply { mkdirs() }
        val csv = StringBuilder("phase,frame,clock_ms,map_top_dp,map_visible_height_px,anchor_visible_height_px\n")
        val errors = mutableListOf<String>()
        val settledPositions = mutableListOf<Float>()
        val mapLabel = "展开地图"
        val i = InstrumentationRegistry.getInstrumentation()
        val key = "date-motion"
        fun captureFrame(phase: String, index: Int): Float {
            ui.waitForIdle()
            val map = ui.onNodeWithText(mapLabel)
            val top = map.getUnclippedBoundsInRoot().top.value
            val anchor = ui.onAllNodes(hasText("今天的安排") or hasText("明天的安排") or
                hasText("正在核对预约") or hasText("预约记录尚未核实")).fetchSemanticsNodes()
            val visible = anchor.maxOfOrNull { it.boundsInRoot.height } ?: 0f
            val mapHeight = map.fetchSemanticsNode().boundsInRoot.height
            csv.append("$phase,$index,${ui.mainClock.currentTime},$top,$mapHeight,$visible\n")
            if (visible <= 0f || mapHeight <= 0f) errors += "$phase frame $index: clipped or absent anchor/map"
            if (index in setOf(0, 1, 3, 6, 12, 20)) {
                val bitmap = checkNotNull(i.uiAutomation.takeScreenshot())
                try {
                    File(out, "$key-$phase-${index.toString().padStart(2, '0')}.png").outputStream().use {
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                } finally { bitmap.recycle() }
            }
            return top
        }
        fun transition(name: String, change: () -> Unit) {
            val points = mutableListOf(captureFrame(name, 0))
            change()
            repeat(20) { j ->
                ui.mainClock.advanceTimeByFrame()
                // Permit the fake read to resume on its separate IO dispatcher without
                // advancing animation time or bypassing intermediate Compose frames.
                android.os.SystemClock.sleep(6)
                points += captureFrame(name, j + 1)
            }
            settledPositions += points.first()
            settledPositions += points.last()
            val span = (points.maxOrNull()!! - points.minOrNull()!!)
            if (span > 8f) {
                val peak = points.zipWithNext { before, after -> kotlin.math.abs(after - before) }.maxOrNull()!!
                if (peak > maxOf(span * .34f, 3f)) errors += "$name: adjacent jump $peak dp across $span dp; $points"
                val low = points.minOrNull()!!
                val high = points.maxOrNull()!!
                if (points.none { it > low + 1f && it < high - 1f }) errors += "$name: no intermediate position"
            }
        }
        fun clickDate(tag: String) { ui.onNodeWithTag("seat-find-date-$tag").performClick() }
        val oldClock = ui.mainClock.autoAdvance
        ui.mainClock.autoAdvance = false
        try {
            val tomorrowRefresh = f.replace(tomorrow)
            transition("today-to-tomorrow-pending") { clickDate("tomorrow") }
            ui.onNodeWithText("明天的安排").assertExists()
            ui.onNodeWithText("核对后可添加时段").assertIsNotEnabled()
            transition("tomorrow-pending-to-ready") { complete(tomorrowRefresh, book(tomorrow, tomorrowRow)) }
            ui.onNodeWithText("添加时段").assertIsEnabled()
            ui.onNodeWithText("081 号", substring = true).assertExists()
            val todayRefresh = f.replace(day)
            transition("tomorrow-to-today-pending") { clickDate("today") }
            ui.onNodeWithText("正在核对预约").assertExists()
            ui.onNodeWithText("081 号", substring = true).assertDoesNotExist()
            transition("today-pending-to-incomplete") { complete(todayRefresh, book(day, complete = false)) }
            ui.onNodeWithText("预约记录尚未核实").assertIsDisplayed()

            val fastT = f.replace(tomorrow)
            val fastD = f.replace(day)
            val fast = mutableListOf(captureFrame("rapid-reversal", 0))
            clickDate("tomorrow")
            repeat(4) {
                ui.mainClock.advanceTimeByFrame()
                fast += captureFrame("rapid-reversal", it + 1)
            }
            clickDate("today")
            repeat(4) {
                ui.mainClock.advanceTimeByFrame()
                fast += captureFrame("rapid-reversal", it + 5)
            }
            complete(fastT, book(tomorrow, tomorrowRow))
            complete(fastD, book(day, complete = false))
            repeat(20) {
                ui.mainClock.advanceTimeByFrame()
                android.os.SystemClock.sleep(6)
                fast += captureFrame("rapid-reversal", it + 9)
            }
            // A reversal after four frames intentionally does not reach its target.
            // Use measured settled-state separation instead of this truncated path's span
            // (which would penalize successful early interruption).
            val referenceSpan = settledPositions.maxOrNull()!! - settledPositions.minOrNull()!!
            val maxStep = fast.zipWithNext { a, b -> kotlin.math.abs(a - b) }.maxOrNull()!!
            if (maxStep > maxOf(3f, referenceSpan * .30f))
                errors += "rapid-reversal: jump $maxStep dp across settled-state range $referenceSpan dp"
            if (kotlin.math.abs(fast.last() - fast.first()) > 2f)
                errors += "rapid-reversal: failed to settle at original position: ${fast.first()} → ${fast.last()}"
            ui.onNodeWithText("预约记录尚未核实").assertIsDisplayed()
            ui.onNodeWithText("081 号", substring = true).assertDoesNotExist()
        } finally {
            File(out, "motion.csv").writeText(csv.toString())
            File(out, "summary.txt").writeText("queries=${f.queries.get()}\nreservation_writes=${f.writes.get()}\n" +
                errors.joinToString("\n"))
            ui.mainClock.autoAdvance = oldClock
        }
        assertEquals(0, f.queries.get())
        assertEquals(0, f.writes.get())
        assertTrue(errors.joinToString("\n"), errors.isEmpty())
    }

    @Test fun switchingDatesCannotPublishThePreviousDelayedRead() {
        val f = desk()
        val time = AtomicReference(fixed)
        val old = f.gate(day)
        val tomorrow = day.plusDays(1)
        val next = f.gate(tomorrow)
        show(f) { time.get() }
        awaitRead(f, day)
        ui.onNodeWithText("明天").performClick()
        awaitRead(f, tomorrow)
        complete(old, book(day, row(tomorrow, "020")))
        advance(650)
        ui.onNodeWithText("020 号", substring = true).assertDoesNotExist()
        capture("date-tomorrow-pending", "loading", f)
        complete(next, book(tomorrow))
        await("查询余座")
        ui.onNodeWithText("明天").assertIsSelected()
        capture("date-tomorrow-ready", "empty", f)

        ui.onNodeWithText("今天").performClick()
        await("查询余座")
        ui.onNodeWithText("今天").assertIsSelected()
        val midnight = f.replace(tomorrow)
        val priorReads = f.reads.count { it == tomorrow }
        time.set(tomorrow.atTime(0, 1))
        // The production clock updates every 5 seconds. Drive it with the test clock.
        advance(5_200)
        awaitRead(f, tomorrow, priorReads)
        capture("midnight-pending", "loading", f)
        complete(midnight, book(tomorrow, row(tomorrow, "021")))
        await("今天的安排")
        ui.onNodeWithText("021 号", substring = true).assertExists()
        capture("midnight-existing", "existing", f)
    }
}
