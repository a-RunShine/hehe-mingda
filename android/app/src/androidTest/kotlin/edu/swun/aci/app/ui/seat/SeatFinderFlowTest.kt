package edu.swun.aci.app.ui.seat

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.platform.app.InstrumentationRegistry
import android.graphics.Bitmap
import java.io.File
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import kotlinx.coroutines.CompletableDeferred
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performScrollTo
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
    private class Desk(val unknown: Boolean = false, val many: Boolean = false, val failWrite: Boolean = false,
        val waitForWrite: CompletableDeferred<Unit>? = null, val confirmWrite: Boolean = false) : SeatDesk {
        var writes = 0
        var confirmations = 0
        var records: SeatTodayResult = SeatTodayResult.Missing
        var query: TodayQueryRequest? = null
        override suspend fun loadPreferences() = SeatPreferencesLoad.Missing
        override suspend fun savePreferences(preferences: SeatPreferences) = SeatPreferencesSaveResult.Saved
        override suspend fun resetPreferences() = Unit
        override suspend fun checkSession() = SeatSessionCheck(SeatSessionState.CONNECTED)
        override suspend fun signOutChaoxing() = ChaoxingClearOutcome.Clean
        override suspend fun previewPlan(date: LocalDate?) = error("unexpected preview")
        override suspend fun planReservation(date: LocalDate, studyPeriod: StudyPeriod, candidates: List<SeatKey>) = error("unexpected preview")
        override suspend fun submitConfirmedPlan(plan: DayPlan, now: LocalDateTime): BookingRunOutcome {
            writes++
            waitForWrite?.await()
            if (confirmWrite) {
                val reserved = plan.copy(segments = plan.segments.map { it.copy(status = SegmentStatus.RESERVED) })
                records = SeatTodayResult.Present(SeatLedgerRecord(plan.date, plan.room, plan.seat, plan.studyPeriod,
                    segments = reserved.segments, status = SeatLedgerRunStatus.SUCCESS, updatedAt = now))
                return BookingRunOutcome.Planned(plan.date, reserved)
            }
            return if (failWrite) BookingRunOutcome.Planned(plan.date, plan.copy(
                segments = plan.segments.map { it.copy(status = SegmentStatus.FAILED, failureReason = "模拟：选座页发生了意外跳转") }))
            else BookingRunOutcome.NeedsHuman("测试模拟：没有提交")
        }
        override fun nextOpeningHint() = "今晚 18:00"
        override fun loginEntryUrl() = error("a fixture must never open the network")
        override suspend fun loadTodayResult() = records
        override suspend fun loadAttendanceStatus() = SeatAttendanceStatus.Missing
        override suspend fun queryToday(request: TodayQueryRequest): SeatTodayQueryOutcome {
            query = request
            if (unknown) return SeatTodayQueryOutcome.Failed("离线测试")
            val area = SeatAreas.ALL.last()
            fun candidate(n: Int, kind: TodayCandidateKind, end: Int): TodaySeatCandidate {
                val key = SeatKey(area.roomId, n.toString().padStart(3, '0'))
                val segment = ReservationSegment(request.date, key.area.room, key.seatNum, 600, end)
                return TodaySeatCandidate(key, kind, 600, end, listOf(segment), emptyList(), false, 0)
            }
            val full = (1..if (many) 30 else 1).map { candidate(it, TodayCandidateKind.FULL, 840) }
            val partial = if (many) listOf(candidate(31, TodayCandidateKind.PARTIAL, 780), candidate(32, TodayCandidateKind.PARTIAL, 720)) else emptyList()
            return SeatTodayQueryOutcome.Evaluated(TodaySearchResult(request.date, StudyPeriod(600,840),600,full,
                partial,emptyList(),emptyList(),SeatAreas.ALL.map { it.id },0,4))
        }
    }
    private fun show(desk: Desk, initialReservations: Boolean = false) {
        compose.setContent {
            ParityAppFrame { Box(Modifier.fillMaxSize().statusBarsPadding()) {
                SeatFinderContent(desk = desk, clock = { fixed }, initialReservations = initialReservations,
                    onConfirmedBookings = { desk.confirmations++ })
            } }
        }
    }

    @Test fun oneTapFindsAllAreasAndLocationOrReviewNeverReserve() {
        val desk = Desk()
        show(desk)
        compose.onNodeWithText("找五区推荐座位").assertIsDisplayed()
        screenshot("initial")
        compose.onNodeWithText("找五区推荐座位").performClick()
        compose.onNodeWithText("推荐座位 · 同座全程").assertIsDisplayed()
        compose.onNodeWithText("10:00–14:00 · 连续 4小时").assertIsDisplayed()
        compose.runOnIdle { assertEquals(SeatAreas.ALL.map { it.id }, desk.query?.areaIds); assertEquals(0, desk.writes) }
        compose.onNodeWithText("在图上看 ›").performClick()
        compose.onNodeWithText("收起地图").assertIsDisplayed()
        compose.onNodeWithContentDescription("已定位 001 号。", substring = true).assertIsDisplayed()
        screenshot("map-located")
        compose.onNodeWithText("预约此座").performClick()
        compose.onNodeWithText("预约前确认").assertIsDisplayed()
        compose.onNodeWithText("能到馆再预约，预约不等于签到。").assertExists()
        compose.onNodeWithText("学校限制取消次数", substring = true).assertExists()
        compose.onNodeWithText("确认预约").assertExists()
        compose.runOnIdle { assertEquals(0, desk.writes) }
    }

    @Test fun failureOffersRetryAndDoesNotInventAvailableSeats() {
        val desk = Desk(unknown = true)
        show(desk)
        compose.onNodeWithText("找五区推荐座位").performClick()
        compose.onNodeWithText("暂时查不到实时余座").assertIsDisplayed()
        compose.onNodeWithText("预约此座").assertDoesNotExist()
        compose.onNodeWithText("查询详情").performClick()
        compose.onNodeWithText("离线测试").assertExists()
        compose.runOnIdle { assertEquals(0, desk.writes) }
    }

    @Test fun sameWindowCandidatesStayCollapsedAndReviewDirectly() {
        val desk = Desk(many = true)
        show(desk)
        compose.onNodeWithText("找五区推荐座位").performClick()
        compose.onNodeWithText("002").assertDoesNotExist()
        compose.onNodeWithText("备用 · 002 号").assertIsDisplayed()
        screenshot("today-many")
        compose.onNodeWithText("其他座位").performClick()
        compose.onNodeWithText("首推 · 同座全程").assertIsDisplayed()
        compose.onNodeWithText("10:00–14:00 · 4小时 · 1 段").assertIsDisplayed()
        compose.onNodeWithText("002").assertDoesNotExist()
        screenshot("results-collapsed")
        compose.onNodeWithText("同一时段另有 29 席", substring = true).performClick()
        compose.onNodeWithText("002").assertExists()
        screenshot("results-expanded")
        compose.onNodeWithText("002").performClick()
        compose.onNodeWithText("预约前确认").assertIsDisplayed()
        compose.onNodeWithText("确认预约 · ${SeatAreas.ALL.last().shortName} 002").assertExists()
        compose.onNodeWithText("在学校官方页面继续").assertExists()
        compose.runOnIdle { assertEquals(0, desk.writes) }
        screenshot("direct-review")
    }

    @Test fun mapExpansionAndTomorrowSettingsStayDistinct() {
        val desk = Desk()
        show(desk)
        compose.onNodeWithText("展开地图").performClick()
        compose.onNodeWithText("找五区推荐座位").assertDoesNotExist()
        compose.onNodeWithText("收起地图").assertIsDisplayed()
        compose.onNodeWithText("收起地图").performClick()
        compose.onNodeWithText("找五区推荐座位").assertIsDisplayed()
        compose.onNodeWithText("明天预约").performClick()
        compose.onNodeWithText("每天 18:00 自动预约").assertIsDisplayed()
        compose.onNodeWithText("先选一个座位", substring = true).assertExists()
        screenshot("tomorrow")
        compose.runOnIdle { assertEquals(0, desk.writes) }
    }

    @Test fun knownFailureExplainsActualReasonAndOffersOfficialPage() {
        val desk = Desk(failWrite = true)
        show(desk)
        compose.onNodeWithText("找五区推荐座位").performClick()
        compose.onNodeWithText("预约此座").performClick()
        compose.onNodeWithText("确认预约").performClick()
        compose.onNodeWithText("模拟：选座页发生了意外跳转", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("打开学校页面").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, desk.writes) }
        screenshot("explicit-failure")
    }

    @Test fun oneConfirmationChangesTheHomeIntoAReceiptBeforeUpdatingAttendance() {
        val release = CompletableDeferred<Unit>()
        val desk = Desk(waitForWrite = release, confirmWrite = true)
        show(desk)
        compose.onNodeWithText("找五区推荐座位").performClick()
        compose.onNodeWithText("预约此座").performClick()
        compose.onNodeWithText("确认预约").performClick()
        compose.onNodeWithText("正在提交预约").assertIsDisplayed()
        compose.onNodeWithText("确认预约").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, desk.writes); assertEquals(0, desk.confirmations); release.complete(Unit) }
        compose.onNodeWithText("预约成功").assertIsDisplayed()
        compose.onNodeWithText("找五区推荐座位").assertDoesNotExist()
        compose.onNodeWithText("已签到").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, desk.writes); assertEquals(1, desk.confirmations) }
        screenshot("confirmed-receipt")
    }

    @Test fun reopeningFromHomeUsesTheStoredReceiptWithNoBookingWrite() {
        val desk = Desk()
        val key = SeatKey(SeatAreas.ALL.last().roomId, "039")
        val day = fixed.toLocalDate()
        desk.records = SeatTodayResult.Present(SeatLedgerRecord(day, key.area.room, key.seatNum,
            StudyPeriod(600, 840), segments = listOf(ReservationSegment(day, key.area.room, key.seatNum, 600, 840,
                status = SegmentStatus.RESERVED)), status = SeatLedgerRunStatus.SUCCESS, updatedAt = fixed))
        show(desk, initialReservations = true)
        compose.onNodeWithText("预约详情").assertIsDisplayed()
        compose.onNode(hasText("预约成功") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithText("明天 1/8").performClick()
        compose.onNodeWithText("这一天没有本机预约记录", substring = true).assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, desk.writes); assertNull(desk.query) }
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        Thread.sleep(450) // Allow system/compositor transitions to finish before capturing evidence.
        val instr = InstrumentationRegistry.getInstrumentation()
        val bmp = instr.uiAutomation.takeScreenshot() ?: return
        val dir = File(instr.targetContext.filesDir, "seat-ux-qa")
        dir.mkdirs()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }
}
