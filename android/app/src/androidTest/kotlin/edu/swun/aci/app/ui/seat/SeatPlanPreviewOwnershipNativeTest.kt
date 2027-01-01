package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.seat.*
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real route; old pending read is released only after a newer successful session check. */
@RunWith(AndroidJUnit4::class)
class SeatPlanPreviewOwnershipNativeTest {
    @get:Rule val ui = createComposeRule()
    private class PreviewDesk : SeatDesk {
        val started = AtomicBoolean()
        val returned = AtomicBoolean()
        val answer = CompletableDeferred<SeatReservationQueryOutcome>()
        override suspend fun loadPreferences() = SeatPreferencesLoad.Loaded(SeatPreferences(
            candidates = listOf(SeatKey(SeatAreas.ALL.first().roomId,"001")), studyPeriod = StudyPeriod(600,720)))
        override suspend fun loadReservationBook(today: LocalDate) =
            SeatRecordBook.of(SeatReservationsResult.Success(today,emptyList(),true), emptyMap())
        override suspend fun loadTodayResult() = SeatTodayResult.Missing
        override suspend fun loadResultFor(date: LocalDate) = SeatTodayResult.Missing
        override suspend fun loadAttendanceStatus() = SeatAttendanceStatus.Missing
        override suspend fun checkSession() = SeatSessionCheck(SeatSessionState.CONNECTED)
        override suspend fun planReservation(date: LocalDate, studyPeriod: StudyPeriod, candidates: List<SeatKey>): SeatReservationQueryOutcome {
            started.set(true)
            return answer.await().also { returned.set(true) }
        }
        override suspend fun queryToday(request: TodayQueryRequest): SeatTodayQueryOutcome = error("not expected")
        override suspend fun savePreferences(preferences: SeatPreferences): SeatPreferencesSaveResult = error("write forbidden")
        override suspend fun resetPreferences(): Unit = error("write forbidden")
        override suspend fun signOutChaoxing(): ChaoxingClearOutcome = error("write forbidden")
        override suspend fun previewPlan(date: LocalDate?): SeatPreviewResult = error("not expected")
        override suspend fun submitConfirmedPlan(plan: DayPlan, now: LocalDateTime): BookingRunOutcome = error("write forbidden")
        override fun loginEntryUrl() = error("no real login")
        override fun nextOpeningHint() = "今晚 18:00"
    }

    private fun tap(label: String) {
        val node = ui.onNodeWithText(label)
        ui.waitUntil(8_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        if (!node.isDisplayed()) node.performScrollTo()
        node.performClick()
    }

    @Test fun aPreviewStartedBeforeSuccessfulRecheckCannotExpireTheNewSession() {
        val desk = PreviewDesk()
        val reported = CopyOnWriteArrayList<SeatSessionState>()
        val now = LocalDateTime.of(2027,1,7,10,0)
        ui.setContent {
            ParityAppFrame { Box(Modifier.fillMaxSize().statusBarsPadding()) {
                SeatFinderContent(desk, clock = { now }, onSessionChanged = { reported += it })
            } }
        }
        try {
            tap("自动预约"); tap("预览可用时段")
            ui.waitUntil(8_000) { desk.started.get() }
            val baseline = reported.count { it == SeatSessionState.CONNECTED }
            tap("账户与设置"); tap("重新检查")
            ui.waitUntil(8_000) { reported.count { it == SeatSessionState.CONNECTED } > baseline }
            assertTrue(desk.answer.complete(SeatReservationQueryOutcome.SessionRequired(SeatSessionState.EXPIRED, "old read")))
            ui.waitUntil(8_000) { desk.returned.get() }
            ui.waitForIdle()
            ui.runOnIdle {
                assertFalse("old preview expired newly verified session: $reported", SeatSessionState.EXPIRED in reported)
                assertEquals(SeatSessionState.CONNECTED, reported.last())
            }
        } finally {
            desk.answer.complete(SeatReservationQueryOutcome.QueryFailed("fixture ended"))
        }
    }
}
