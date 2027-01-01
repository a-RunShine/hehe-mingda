package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.seat.*
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Uses the real finder, popup and map with only in-memory preference, schedule and account ports. */
@RunWith(AndroidJUnit4::class)
class SeatAutoMapPreferencesTest {
    @get:Rule val ui = createComposeRule()
    private val clock = LocalDateTime.of(2027, 1, 7, 10, 0)
    private val area = SeatAreas.SOUTHB_AREA
    private val located = SeatKey(area.roomId, "399")
    private val original = StudyPeriod(540, 1020)
    private val changed = StudyPeriod(600, 1020)

    private class Desk(initial: SeatPreferences) : SeatDesk {
        var persisted = initial
        var reject = false
        val saves = mutableListOf<SeatPreferences>()
        val syncs = mutableListOf<SeatPreferences>()
        var writes = 0

        override suspend fun loadPreferences() = SeatPreferencesLoad.Loaded(persisted)
        override suspend fun savePreferences(preferences: SeatPreferences): SeatPreferencesSaveResult {
            saves += preferences
            if (reject) return SeatPreferencesSaveResult.Rejected(listOf(SeatPreferenceError.INVALID_SEAT_NUMBER))
            persisted = preferences
            return SeatPreferencesSaveResult.Saved
        }
        override suspend fun resetPreferences() = error("unexpected reset")
        override suspend fun checkSession() = SeatSessionCheck(SeatSessionState.CONNECTED)
        override suspend fun signOutChaoxing(): ChaoxingClearOutcome = error("unexpected sign out")
        override suspend fun previewPlan(date: LocalDate?): SeatPreviewResult = error("unexpected preview")
        override suspend fun planReservation(date: LocalDate, studyPeriod: StudyPeriod, candidates: List<SeatKey>): SeatReservationQueryOutcome =
            error("unexpected preview")
        override suspend fun submitConfirmedPlan(plan: DayPlan, now: LocalDateTime): BookingRunOutcome {
            writes++
            error("unexpected school reservation")
        }
        override suspend fun queryToday(request: TodayQueryRequest): SeatTodayQueryOutcome =
            error("unexpected availability request")
        override fun nextOpeningHint() = "今晚 18:00"
        override fun loginEntryUrl() = error("unexpected network")
        override suspend fun loadReservationBook(today: LocalDate) =
            SeatRecordBook.of(SeatReservationsResult.Success(today, emptyList()), emptyMap())
        override suspend fun loadTodayResult(): SeatTodayResult = SeatTodayResult.Missing
        override suspend fun loadAttendanceStatus(): SeatAttendanceStatus = SeatAttendanceStatus.Missing
    }

    private fun desk(armed: Boolean = false) = Desk(SeatPreferences(
        enabled = armed, room = area.room, studyPeriod = original,
        candidates = if (armed) listOf(located) else emptyList(),
    ))

    private fun show(desk: Desk) {
        ui.setContent {
            ParityAppFrame {
                Box(Modifier.fillMaxSize().statusBarsPadding()) {
                    SeatFinderContent(desk = desk, clock = { clock }, syncAuto = { desk.syncs += desk.persisted })
                }
            }
        }
        ui.onNodeWithText("自动预约").performClick()
        ui.waitForIdle()
    }

    private fun lookup(number: String) {
        ui.onNode(hasSetTextAction()).performTextReplacement(number)
        ui.onNodeWithContentDescription("定位座位").performClick()
        ui.waitForIdle()
    }

    @Test fun lookupAndActualMapTapOnlyInspectThenExplicitPrimaryAndBackupPersistOnceEach() {
        val desk = desk()
        show(desk)
        ui.onNodeWithText("去地图选座").performClick()
        ui.onNodeWithText("选择候选座位").assertIsDisplayed()
        lookup(located.seatNum)
        ui.onNodeWithText("399 号 · 未添加").assertIsDisplayed()
        ui.runOnIdle { assertTrue(desk.saves.isEmpty()) }

        val map = ui.onNodeWithContentDescription("${area.shortName}座位图", substring = true)
        val density = ui.density.density
        val point = area.pointsBySeat.getValue(located.seatNum)
        lateinit var neighbor: SeatKey
        map.performTouchInput {
            val geometry = SeatAtlasGeometry(area, width.toFloat(), height.toFloat(), density)
            val camera = geometry.centerOn(point.x, point.y, geometry.detailScale)
            val alternative = area.points.asSequence().filter { it.seatNum != located.seatNum }
                .filter { p ->
                    val q = geometry.project(camera, p)
                    q.x in 20f..(width - 20f) && q.y in 20f..(height - 20f)
                }.minBy { p -> (p.x - point.x) * (p.x - point.x) + (p.y - point.y) * (p.y - point.y) }
            neighbor = SeatKey(area.roomId, alternative.seatNum)
            val hit = geometry.project(camera, alternative)
            click(Offset(hit.x, hit.y))
        }
        ui.waitUntil(5_000) {
            ui.onAllNodesWithText("${neighbor.seatNum} 号 · 未添加").fetchSemanticsNodes().isNotEmpty()
        }
        ui.runOnIdle { assertTrue(desk.saves.isEmpty()) }

        ui.onNodeWithText("设为首选").performClick()
        ui.waitForIdle()
        ui.runOnIdle {
            assertEquals(1, desk.saves.size)
            assertEquals(listOf(neighbor), desk.persisted.resolvedCandidates())
            assertFalse(desk.persisted.enabled)
        }
        lookup(located.seatNum)
        ui.onNodeWithText("399 号 · 未添加").assertIsDisplayed()
        ui.runOnIdle { assertEquals(1, desk.saves.size) }
        ui.onNodeWithText("加入备用").performClick()
        ui.waitForIdle()
        ui.onNodeWithText("完成").performClick()
        ui.onNodeWithText("${neighbor.seatNum} 号").assertExists()
        ui.onNodeWithText("399 号").assertExists()
        ui.runOnIdle {
            assertEquals(2, desk.saves.size)
            assertEquals(listOf(neighbor, located), desk.persisted.resolvedCandidates())
            assertTrue(desk.syncs.isEmpty())
            assertEquals(0, desk.writes)
        }
    }

    private fun openTime() {
        ui.onNodeWithTag("seat-manual-time-field").performScrollTo().performClick()
        ui.onNodeWithText("09:00–17:00").assertIsDisplayed()
    }

    private fun chooseNewTime() {
        ui.onNode(hasText("10:00–10:30") and hasClickAction()).performScrollTo().performClick()
        ui.onNode(hasText("16:30–17:00") and hasClickAction()).performScrollTo().performClick()
        ui.onNodeWithText("10:00–17:00").assertIsDisplayed()
    }

    @Test fun changedArmedRulePersistsExactlyOneDisabledSnapshotAndSyncsThatSnapshot() {
        val desk = desk(armed = true)
        show(desk)
        ui.onNodeWithText("每天 18:00").assertIsOn()
        openTime()
        chooseNewTime()
        ui.runOnIdle { assertTrue(desk.saves.isEmpty()) }
        ui.onNodeWithText("确认时段").performClick()
        ui.onNodeWithText("每天 18:00").assertIsOff()
        ui.onNodeWithText("10:00").assertExists()
        ui.onNodeWithText("规则已修改，请重新开启自动预约。").assertExists()
        ui.runOnIdle {
            val expected = SeatPreferences(enabled = false, room = area.room, studyPeriod = changed, candidates = listOf(located))
            assertEquals(listOf(expected), desk.saves)
            assertEquals(listOf(expected), desk.syncs)
            assertEquals(expected, desk.persisted)
            assertEquals(0, desk.writes)
        }
    }

    @Test fun rejectedChangedRuleKeepsTheOriginalArmedPreferenceAndDoesNotSync() {
        val desk = desk(armed = true).apply { reject = true }
        show(desk)
        openTime()
        chooseNewTime()
        ui.onNodeWithText("确认时段").performClick()
        ui.onNodeWithText("每天 18:00").assertIsOn()
        ui.onNodeWithText("09:00").assertExists()
        ui.onNodeWithText("没有保存：", substring = true).assertExists()
        ui.runOnIdle {
            assertEquals(1, desk.saves.size)
            assertFalse(desk.saves.single().enabled)
            assertEquals(changed, desk.saves.single().studyPeriod)
            assertTrue(desk.persisted.enabled)
            assertEquals(original, desk.persisted.studyPeriod)
            assertEquals(listOf(located), desk.persisted.resolvedCandidates())
            assertTrue(desk.syncs.isEmpty())
            assertEquals(0, desk.writes)
        }
    }

    @Test fun confirmingUnchangedRangeAndClosingChangedDraftNeverTurnOffTheExistingRule() {
        val desk = desk(armed = true)
        show(desk)
        openTime()
        ui.onNodeWithText("确认时段").performClick()
        ui.onNodeWithText("每天 18:00").assertIsOn()
        openTime()
        chooseNewTime()
        ui.onNodeWithContentDescription("关闭弹窗").performClick()
        ui.onNodeWithText("每天 18:00").assertIsOn()
        ui.onNodeWithText("09:00").assertExists()
        ui.runOnIdle {
            assertTrue(desk.saves.isEmpty())
            assertTrue(desk.syncs.isEmpty())
            assertEquals(original, desk.persisted.studyPeriod)
            assertTrue(desk.persisted.enabled)
            assertEquals(0, desk.writes)
        }
    }
}
