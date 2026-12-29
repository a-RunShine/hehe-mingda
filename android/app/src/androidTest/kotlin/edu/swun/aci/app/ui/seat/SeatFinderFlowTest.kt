package edu.swun.aci.app.ui.seat

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.seat.*
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Only this instrumentation APK supplies a fake session, time and read/write ports. */
@RunWith(AndroidJUnit4::class)
class SeatFinderFlowTest {
    @get:Rule val compose = createComposeRule()
    private val fixed = LocalDateTime.of(2027, 1, 7, 10, 0)
    private class Desk(val unknown: Boolean = false) : SeatDesk {
        var writes = 0
        var query: TodayQueryRequest? = null
        override suspend fun loadPreferences() = SeatPreferencesLoad.Missing
        override suspend fun savePreferences(preferences: SeatPreferences) = SeatPreferencesSaveResult.Saved
        override suspend fun resetPreferences() = Unit
        override suspend fun checkSession() = SeatSessionCheck(SeatSessionState.CONNECTED)
        override suspend fun signOutChaoxing() = ChaoxingClearOutcome.Clean
        override suspend fun previewPlan(date: LocalDate?) = error("unexpected preview")
        override suspend fun planReservation(date: LocalDate, studyPeriod: StudyPeriod, candidates: List<SeatKey>) = error("unexpected preview")
        override suspend fun submitConfirmedPlan(plan: DayPlan, now: LocalDateTime): BookingRunOutcome {
            writes++; return BookingRunOutcome.NeedsHuman("测试模拟：没有提交")
        }
        override fun nextOpeningHint() = "今晚 18:00"
        override fun loginEntryUrl() = error("a fixture must never open the network")
        override suspend fun loadTodayResult() = SeatTodayResult.Missing
        override suspend fun loadAttendanceStatus() = SeatAttendanceStatus.Missing
        override suspend fun queryToday(request: TodayQueryRequest): SeatTodayQueryOutcome {
            query = request
            if (unknown) return SeatTodayQueryOutcome.Failed("离线测试")
            val key = SeatKey(SeatAreas.ALL.first().roomId, "001")
            val segment = ReservationSegment(request.date, key.area.room, "001", 600, 840)
            val best = TodaySeatCandidate(key, TodayCandidateKind.FULL, 600, 840, listOf(segment), emptyList(), false, 0)
            return SeatTodayQueryOutcome.Evaluated(TodaySearchResult(request.date, StudyPeriod(600,840),600,listOf(best),
                emptyList(),emptyList(),emptyList(),SeatAreas.ALL.map { it.id },0,4))
        }
    }
    private fun show(desk: Desk) {
        compose.setContent {
            ParityAppFrame { SeatFinderContent(desk = desk, clock = { fixed }) }
        }
    }

    @Test fun oneTapFindsAllAreasAndLocationOrReviewNeverReserve() {
        val desk = Desk()
        show(desk)
        compose.onNodeWithText("找五区推荐座位").performClick()
        compose.onNodeWithText("推荐座位 · 同座全程").assertIsDisplayed()
        compose.onNodeWithText("10:00–14:00 · 连续 4小时").assertIsDisplayed()
        compose.runOnIdle { assertEquals(SeatAreas.ALL.map { it.id }, desk.query?.areaIds); assertEquals(0, desk.writes) }
        compose.onNodeWithText("在图上看 ›").performClick()
        compose.onNodeWithText("地图已定位").assertIsDisplayed()
        compose.onNodeWithText("查看预约方案").performClick()
        compose.onNodeWithText("预约前确认").assertIsDisplayed()
        compose.onNodeWithText("确认预约").assertExists()
        compose.runOnIdle { assertEquals(0, desk.writes) }
    }

    @Test fun failureOffersRetryAndDoesNotInventAvailableSeats() {
        val desk = Desk(unknown = true)
        show(desk)
        compose.onNodeWithText("找五区推荐座位").performClick()
        compose.onNodeWithText("查询失败，没有把未知座位算作空位").assertIsDisplayed()
        compose.onNodeWithText("查看预约方案").assertDoesNotExist()
        compose.onNodeWithText("全部结果").performClick()
        compose.onNodeWithText("离线测试").assertExists()
        compose.runOnIdle { assertEquals(0, desk.writes) }
    }
}
