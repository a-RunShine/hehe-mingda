package edu.swun.aci.app.ui.app

import android.graphics.Bitmap
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import edu.swun.aci.app.ui.app.motion.ReflowSlot
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.app.ui.seat.SeatFinderContent
import edu.swun.aci.seat.*
import java.time.LocalDate
import java.time.LocalDateTime
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Measure physical sibling geometry and touch behavior, rather than inspecting animation implementation. */
@RunWith(AndroidJUnit4::class)
class ReflowMotionBehaviorTest {
    @get:Rule val compose = createComposeRule()
    private val open = mutableStateOf(false)
    private val enabled = mutableStateOf(true)
    private var nextClicks = 0
    private var contentClicks = 0
    private val range = 192f

    private fun show(motion: Boolean = true) {
        enabled.value = motion
        compose.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 48.dp)) {
                    ReflowSlot(Modifier.fillMaxWidth().testTag("changing-slot"), enabled = enabled.value) {
                        Box(Modifier.fillMaxWidth().height(if (open.value) 248.dp else 56.dp)
                            .background(if (open.value) Color(0xffdce9fc) else Color(0xfff4dfd9))) {
                            Button(onClick = { contentClicks++ }, Modifier.align(Alignment.TopStart).testTag("content-action")) {
                                Text(if (open.value) "新的操作" else "旧的操作")
                            }
                        }
                    }
                    Button(onClick = { nextClicks++ }, modifier = Modifier.fillMaxWidth().testTag("next-action")) {
                        Text("始终可点击的下一项")
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private fun top(): Float = compose.onNodeWithTag("next-action").getUnclippedBoundsInRoot().top.value

    private fun change(value: Boolean) {
        compose.runOnIdle { open.value = value }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun frame(ms: Long): Float {
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
        return top()
    }

    private fun directory(): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return File(context.filesDir, "motion-qa").apply { mkdirs() }
    }

    private fun snapshot(name: String) {
        compose.waitForIdle()
        val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try {
            File(directory(), "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
    }

    @Test fun siblingActuallyMovesAtChangingSpeedAndCurrentContentRemainsInteractive() {
        show()
        val base = top()
        snapshot("reflow-start")
        change(true)
        compose.onNodeWithText("旧的操作").assertDoesNotExist()
        compose.onNodeWithText("新的操作").assertIsDisplayed()
        val points = mutableListOf(0L to top())
        repeat(9) { i ->
            points += 32L * (i + 1) to frame(32)
            if (i == 1) snapshot("reflow-mid")
        }
        val intermediate = points[2].second
        val final = points.last().second
        assertTrue("Must visibly move through an intermediate position: $points", intermediate > base + range * .15f &&
            intermediate < base + range * .98f)
        assertEquals("Final sibling layout matches actual expanded size", base + range, final, 2f)
        assertTrue("Movement must not reverse or overshoot: $points",
            points.zipWithNext().all { (a, b) -> b.second >= a.second - 1f && b.second <= final + 2f })
        // Equal-length windows, excluding start-up composition frame; a linear interpolator
        // would show approximately equal displacements until the final endpoint.
        val earlyTravel = points[3].second - points[1].second
        val lateTravel = points[6].second - points[4].second
        assertTrue("Movement must have changing speed: early=$earlyTravel late=$lateTravel samples=$points",
            earlyTravel > lateTravel * 1.3f + 3f)
        compose.onNodeWithTag("content-action").performTouchInput { click(center) }
        compose.onNodeWithTag("next-action").performTouchInput { click(center) }
        compose.waitForIdle()
        assertEquals(1, contentClicks)
        assertEquals(1, nextClicks)
        compose.onNodeWithText("旧的操作").assertDoesNotExist()
        compose.onAllNodesWithTag("next-action").assertCountEquals(1)
        snapshot("reflow-end")
        File(directory(), "reflow-samples.csv").writeText("elapsed_ms,sibling_top_dp\n" +
            points.joinToString("\n") { (t, y) -> "$t,$y" } + "\n")
    }

    @Test fun interruptedMotionReversesWithoutJumpingAndFollowingButtonIsStillLive() {
        show()
        val base = top()
        change(true)
        val mid = frame(64)
        assertTrue(mid > base + 1f && mid < base + range - 1f)
        change(false)
        val firstReverse = top()
        assertTrue("Retarget must not jump to either endpoint", firstReverse > base + 1f &&
            firstReverse <= base + range + 1f)
        compose.onNodeWithText("新的操作").assertDoesNotExist()
        compose.onNodeWithText("旧的操作").assertIsDisplayed()
        compose.onNodeWithTag("next-action").performTouchInput { click(center) }
        compose.waitForIdle()
        assertEquals(1, nextClicks)
        val reversed = frame(64)
        assertTrue("Reversed path must move back: $mid->$firstReverse->$reversed", reversed < mid)
        assertEquals(base, frame(256), 2f)
        repeat(2) {
            change(true)
            assertEquals(base + range, frame(288), 2f)
            compose.onAllNodesWithTag("content-action").assertCountEquals(1)
            change(false)
            assertEquals(base, frame(288), 2f)
            compose.onAllNodesWithTag("next-action").assertCountEquals(1)
        }
        snapshot("reflow-reset")
    }

    @Test fun firstMovingFrameIsGentleAndLiveDisableSettlesImmediately() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue("Measures nominal 1× frame timing",
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 1f)
        show()
        val base = top()
        change(true)
        val samples = mutableListOf(top() - base)
        repeat(4) { samples += frame(16) - base }
        val first = samples.firstOrNull { it > 1f }
        assertNotNull("Expected visible motion within four frames: $samples", first)
        assertTrue("An initial layout jump is not a smooth transition: $samples", first!! < range * .16f)
        assertTrue("Must be in flight when disabling motion: $samples", samples.last() < range - 1f)
        compose.runOnIdle { enabled.value = false }
        assertEquals("Disabling cannot leave a clipped or delayed hit target", base + range, frame(16), 2f)
        compose.onNodeWithTag("next-action").performTouchInput { click(center) }
        compose.waitForIdle()
        assertEquals(1, nextClicks)
    }

    @Test fun explicitlyDisabledMotionSnapsInsteadOfAnimating() {
        show(motion = false)
        val base = top()
        change(true)
        // One additional UI frame permits measure/draw without a 220 ms animation.
        assertEquals(base + range, frame(16), 2f)
        compose.onNodeWithText("旧的操作").assertDoesNotExist()
        change(false)
        assertEquals(base, frame(16), 2f)
    }

    @Test fun operatingSystemReducedMotionSnapsWhenAnimatorScaleIsZero() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue("Run this case on a dedicated device with duration scale 0",
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f)
        show(motion = true)
        val base = top()
        change(true)
        assertEquals(base + range, frame(16), 2f)
        compose.onNodeWithText("旧的操作").assertDoesNotExist()
        change(false)
        assertEquals(base, frame(16), 2f)
        snapshot("reflow-reduced")
    }
}

/** The actual library screen; a cancelled history row gives way to the new recommendation. */
@RunWith(AndroidJUnit4::class)
class LibraryReflowBehaviorTest {
    @get:Rule val compose = createComposeRule()
    private val now = LocalDateTime.of(2026, 12, 31, 10, 1)
    private val room = SeatAreas.ALL.first().room

    private class Desk(now: LocalDateTime, room: SeatRoom) : SeatDesk {
        private val row = SeatReservationRecord("motion-fixture-080", "080", 630, 840,
            now.toLocalDate(), SeatReservationRecord.STATUS_CANCELLED, room.id, room.name)
        private val cancelled = ReservationSegment(now.toLocalDate(), room, "080", 630, 840,
            status = SegmentStatus.CANCELLED, reserveId = "motion-fixture-080")
        private val receipt = SeatTodayResult.Present(SeatLedgerRecord(now.toLocalDate(), room, "080",
            StudyPeriod(630, 840), listOf(cancelled), status = SeatLedgerRunStatus.SUCCESS, completed = true, updatedAt = now))

        override suspend fun loadTodayResult() = receipt
        override suspend fun loadReservationBook(today: LocalDate) = SeatRecordBook.of(
            SeatReservationsResult.Success(today, listOf(row)), mapOf(today to receipt))
        override suspend fun loadAttendanceStatus() = SeatAttendanceStatus.Missing
        override suspend fun loadPreferences() = SeatPreferencesLoad.Missing
        override suspend fun savePreferences(preferences: SeatPreferences) = SeatPreferencesSaveResult.Saved
        override suspend fun resetPreferences() = Unit
        override suspend fun checkSession() = SeatSessionCheck(SeatSessionState.CONNECTED)
        override suspend fun signOutChaoxing() = ChaoxingClearOutcome.Clean
        override fun loginEntryUrl() = error("No network")
        override fun nextOpeningHint() = "test"
        override suspend fun previewPlan(date: LocalDate?) = error("Unexpected query")
        override suspend fun planReservation(date: LocalDate, studyPeriod: StudyPeriod, candidates: List<SeatKey>) =
            error("Unexpected query")
        override suspend fun submitConfirmedPlan(plan: DayPlan, now: LocalDateTime): BookingRunOutcome =
            error("This is read-only motion QA")
        override suspend fun queryToday(request: TodayQueryRequest): SeatTodayQueryOutcome {
            val area = SeatAreas.ALL.first()
            val key = SeatKey(area.roomId, "077")
            val candidate = TodaySeatCandidate(key, TodayCandidateKind.FULL, request.startMinute, request.endMinute,
                listOf(ReservationSegment(request.date, key.area.room, key.seatNum, request.startMinute, request.endMinute)),
                emptyList(), false, 0)
            return SeatTodayQueryOutcome.Evaluated(TodaySearchResult(request.date,
                StudyPeriod(request.startMinute, request.endMinute), request.startMinute,
                listOf(candidate), emptyList(), emptyList(), emptyList(), request.areaIds, 0, 4))
        }
    }

    private fun mapY() = compose.onNodeWithText("座位地图").getUnclippedBoundsInRoot().top.value
    private val dir get() = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "motion-qa")
        .apply { mkdirs() }
    private fun capture(name: String) {
        compose.waitForIdle()
        val b = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try { File(dir, "$name.png").outputStream().use { check(b.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
        finally { b.recycle() }
    }

    @Test fun actualLibraryMapFollowsRecommendationReflowInsteadOfTeleporting() {
        val desk = Desk(now, room)
        compose.setContent {
            ParityAppFrame { Box(Modifier.fillMaxSize().statusBarsPadding()) {
                SeatFinderContent(desk = desk, clock = { now })
            } }
        }
        compose.waitUntil(8_000) {
            compose.onAllNodesWithText("预约已取消").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText("找五区推荐座位").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        val baseline = mapY()
        capture("library-reflow-before")
        capture("library-frame-00")
        compose.onNodeWithText("找五区推荐座位").performClick()
        compose.mainClock.advanceTimeByFrame()
        val positions = mutableListOf(0L to mapY())
        repeat(10) { i ->
            compose.mainClock.advanceTimeBy(32)
            compose.waitForIdle()
            positions += (32L * (i + 1)) to mapY()
            capture("library-frame-%02d".format(i + 1))
            if (i == 1) capture("library-reflow-during")
        }
        val settled = positions.last().second
        assertTrue("This real layout should change materially: baseline=$baseline samples=$positions",
            kotlin.math.abs(settled - baseline) > 12f)
        val low = minOf(settled, baseline)
        val high = maxOf(settled, baseline)
        assertTrue("The following map must physically visit an intermediate position: baseline=$baseline samples=$positions",
            positions.any { (_, y) -> y > low + 2f && y < high - 2f })
        compose.onNodeWithText("077 号").assertIsDisplayed()
        compose.onNodeWithText("预约已取消").assertDoesNotExist()
        compose.onNode((hasText("预约此座") or (hasText("预约 ", substring = true) and hasText("号座", substring = true)))).assertIsDisplayed().assertHasClickAction()
        compose.onAllNodesWithText("座位地图").assertCountEquals(1)
        capture("library-reflow-after")
        File(dir, "library-reflow.csv").writeText("elapsed_ms,map_label_top_dp\nbaseline,$baseline\n" +
            positions.joinToString("\n") { (t, y) -> "$t,$y" } + "\n")
    }
}
