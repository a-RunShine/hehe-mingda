package edu.swun.aci.app.ui.seat

import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.assertCountEquals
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
import androidx.compose.ui.test.hasStateDescription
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
        val waitForWrite: CompletableDeferred<Unit>? = null, val confirmWrite: Boolean = false,
        val laterOnly: Boolean = false) : SeatDesk {
        var writes = 0
        var confirmations = 0
        var records: SeatTodayResult = SeatTodayResult.Missing
        var query: TodayQueryRequest? = null
        var responseDateOverride: LocalDate? = null
        var responseWindowOverride: StudyPeriod? = null
        var preferenceLoad: SeatPreferencesLoad = SeatPreferencesLoad.Missing
        var previewHandler: suspend (LocalDate, StudyPeriod, List<SeatKey>) -> SeatReservationQueryOutcome = { _, _, _ -> error("unexpected preview") }
        override suspend fun loadPreferences() = preferenceLoad
        @Volatile var preferenceWrites = 0
        var lastSaved: SeatPreferences? = null
        override suspend fun savePreferences(preferences: SeatPreferences): SeatPreferencesSaveResult {
            preferenceWrites++
            lastSaved = preferences
            preferenceLoad = SeatPreferencesLoad.Loaded(preferences)
            return SeatPreferencesSaveResult.Saved
        }
        override suspend fun resetPreferences() = Unit
        override suspend fun checkSession() = SeatSessionCheck(SeatSessionState.CONNECTED)
        override suspend fun signOutChaoxing() = ChaoxingClearOutcome.Clean
        override suspend fun previewPlan(date: LocalDate?) = error("unexpected preview")
        override suspend fun planReservation(date: LocalDate, studyPeriod: StudyPeriod, candidates: List<SeatKey>) = previewHandler(date,studyPeriod,candidates)
        override suspend fun submitConfirmedPlan(plan: DayPlan, now: LocalDateTime): BookingRunOutcome {
            writes++
            waitForWrite?.await()
            if (confirmWrite) {
                val reserved = plan.copy(segments = plan.segments.mapIndexed { i, segment ->
                    segment.copy(status = SegmentStatus.RESERVED, reserveId = "fixture-$writes-$i")
                })
                schoolRows += reserved.segments.map { s ->
                    SeatReservationRecord(s.reserveId, s.seat, s.startMinute, s.endMinute, s.date,
                        SeatReservationRecord.STATUS_PENDING, s.room.id, s.room.name)
                }
                records = SeatTodayResult.Present(SeatLedgerRecord(plan.date, plan.room, plan.seat, plan.studyPeriod,
                    segments = reserved.segments, status = SeatLedgerRunStatus.SUCCESS, completed = true, updatedAt = now))
                return BookingRunOutcome.Planned(plan.date, reserved)
            }
            return if (failWrite) BookingRunOutcome.Planned(plan.date, plan.copy(
                segments = plan.segments.map { it.copy(status = SegmentStatus.FAILED, failureReason = "模拟：选座页发生了意外跳转") }))
            else BookingRunOutcome.NeedsHuman("测试模拟：没有提交")
        }
        override fun nextOpeningHint() = "今晚 18:00"
        override fun loginEntryUrl() = error("a fixture must never open the network")
        var schoolRows: List<SeatReservationRecord> = emptyList()
        override suspend fun loadReservationBook(today: LocalDate) = SeatRecordBook.of(
            SeatReservationsResult.Success(today, schoolRows),
            mapOf(today to loadResultFor(today), today.plusDays(1) to loadResultFor(today.plusDays(1))),
        )
        override suspend fun loadTodayResult() = records
        override suspend fun loadAttendanceStatus() = SeatAttendanceStatus.Missing
        override suspend fun queryToday(request: TodayQueryRequest): SeatTodayQueryOutcome {
            query = request
            if (unknown) return SeatTodayQueryOutcome.Failed("离线测试")
            val area = SeatAreas.ALL.last { it.id in request.areaIds }
            val window = responseWindowOverride ?: StudyPeriod(request.startMinute, request.endMinute)
            fun candidate(n: Int, kind: TodayCandidateKind, end: Int): TodaySeatCandidate {
                val key = SeatKey(area.roomId, n.toString().padStart(3, '0'))
                val start = window.startMinute
                val segments = generateSequence(start) { previous -> (previous + 360).takeIf { it < end } }
                    .map { from -> ReservationSegment(request.date, area.room, key.seatNum, from, minOf(from + 360, end)) }.toList()
                return TodaySeatCandidate(key, kind, start, end, segments, emptyList(), false, 0)
            }
            val full = if (laterOnly) emptyList() else (1..if (many) 30 else 1).map { candidate(it, TodayCandidateKind.FULL, window.endMinute) }
            val partial = if (!laterOnly && many) listOf(candidate(31, TodayCandidateKind.PARTIAL, window.endMinute - 60), candidate(32, TodayCandidateKind.PARTIAL, window.endMinute - 120)) else emptyList()
            val later = if (laterOnly) (1..3).map { number ->
                val key = SeatKey(area.roomId, number.toString().padStart(3, '0'))
                val start = window.startMinute + 60
                TodaySeatCandidate(key, TodayCandidateKind.LATER, start, window.endMinute,
                    listOf(ReservationSegment(request.date, area.room, key.seatNum, start, window.endMinute)),
                    listOf(UncoveredInterval(window.startMinute, start, UncoveredReason.NOT_AVAILABLE)), false, 0)
            } else emptyList()
            return SeatTodayQueryOutcome.Evaluated(TodaySearchResult(responseDateOverride ?: request.date, window,window.startMinute,full,
                partial,later,emptyList(),request.areaIds,0,4))
        }
    }
    private fun show(desk: Desk, initialReservations: Boolean = false, now: LocalDateTime = fixed) {
        compose.setContent {
            ParityAppFrame { Box(Modifier.fillMaxSize().statusBarsPadding()) {
                SeatFinderContent(desk = desk, clock = { now }, initialReservations = initialReservations,
                    onConfirmedBookings = { desk.confirmations++ })
            } }
        }
    }

    private fun showSeatRoute(desk: Desk, fromHome: Boolean) {
        compose.setContent {
            ParityAppFrame {
                val nav = edu.swun.aci.app.ui.app.rememberSecondaryNavigator()
                androidx.compose.runtime.LaunchedEffect(Unit) { nav.openSeat(fromHome) }
                edu.swun.aci.app.ui.app.SecondaryPageHost(nav) { page, label, pop ->
                    val route = (page as edu.swun.aci.app.ui.app.SecondaryPage.Me).sub
                    edu.swun.aci.app.ui.app.MeSubPage(route, pop, label) {
                        SeatFinderContent(desk = desk, clock = { fixed })
                    }
                }
            }
        }
    }

    private fun systemBack() {
        androidx.test.uiautomator.UiDevice.getInstance(
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation(),
        ).pressBack()
        compose.waitForIdle()
    }

    @Test fun manualTomorrowAfterOpeningQueriesTomorrowAndRequiresConfirmation() {
        val desk = Desk(confirmWrite = true)
        show(desk, now = fixed.withHour(18).withMinute(1))
        compose.onNodeWithText("明天").performClick()
        screenshot("manual-tomorrow-entry")
        compose.onNodeWithText("查询余座").performClick()
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(fixed.toLocalDate().plusDays(1), desk.query?.date)
            assertEquals(null, desk.query?.nowMinute)
            assertEquals(0, desk.writes)
        }
        screenshot("manual-tomorrow-recommendation")
        compose.onNode((hasText("预约此座") or (hasText("预约 ", substring = true) and hasText("号座", substring = true)))).performClick()
        screenshot("manual-tomorrow-confirm")
        compose.onNodeWithText("明天 · 1月8日").assertExists()
        compose.onNodeWithText("确认预约").assertExists()
        compose.runOnIdle { assertEquals(0, desk.writes) }
        compose.onNodeWithText("确认预约").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, desk.writes) }
        compose.waitUntil(8_000) { compose.onAllNodesWithText("预约成功").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("预约成功").assertExists()
    }

    @Test fun manualTomorrowMapCanQueryWithoutWriting() {
        val desk = Desk()
        show(desk, now = fixed.withHour(18).withMinute(1))
        compose.onNodeWithText("明天").performClick()
        compose.onNodeWithText("座位地图").performScrollTo().performClick()
        compose.onNodeWithText("查询余座").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(fixed.toLocalDate().plusDays(1), desk.query?.date); assertEquals(0, desk.writes) }
        compose.onNodeWithContentDescription("收起地图").performClick()
        compose.onNode((hasText("预约此座") or (hasText("预约 ", substring = true) and hasText("号座", substring = true)))).assertExists()
    }

    @Test fun manualTomorrowBeforeOpeningDoesNotQueryOrReserve() {
        val desk = Desk()
        show(desk)
        compose.onNodeWithText("明天").performClick()
        compose.onNodeWithText("今晚 18:00 开放明天预约").assertExists()
        compose.onNodeWithText("先选时段").assertExists()
        compose.runOnIdle { assertEquals(null, desk.query); assertEquals(0, desk.writes) }
    }

    @Test fun systemBackClosesSheetThenMapThenSeatRoute() {
        val desk = Desk()
        showSeatRoute(desk, fromHome = true)
        compose.onNodeWithText("座位地图").performScrollTo().performClick()
        compose.onNodeWithContentDescription("地图区域", substring = true).performClick()
        compose.onNodeWithText("切换地图").assertExists()
        systemBack()
        compose.onNodeWithContentDescription("收起地图").assertIsDisplayed()
        compose.onNodeWithText("切换地图").assertDoesNotExist()
        systemBack()
        compose.onNodeWithText("查询余座").assertIsDisplayed()
        systemBack()
        compose.onNodeWithText("图书馆座位").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, desk.writes) }
    }

    @Test fun edgeSwipeReturnsFromMapWithoutLeavingSeatFinder() {
        val desk = Desk()
        showSeatRoute(desk, fromHome = true)
        compose.onNodeWithText("座位地图").performScrollTo().performClick()
        val device = androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val y = device.displayHeight / 2
        assertTrue(device.swipe(12, y, device.displayWidth / 2, y, 16))
        screenshot("edge-after")
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(hasText("查询余座")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("查询余座").assertIsDisplayed()
        compose.onNodeWithContentDescription("收起地图").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, desk.writes) }
    }

    @Test fun headerReturnsToTomorrowPlanWithoutGoingToMe() {
        val desk = Desk()
        showSeatRoute(desk, fromHome = false)
        compose.onNodeWithText("自动预约").performClick()
        compose.onNodeWithText("去地图选座").performClick()
        compose.onNodeWithContentDescription("收起地图").assertIsDisplayed()
        compose.onNodeWithText("返回").performClick()
        compose.onNodeWithText("每天 18:00").assertExists()
        compose.onNodeWithText("我的").assertExists()
        compose.runOnIdle { assertEquals(0, desk.writes) }
    }

    @Test fun oneTapFindsAllAreasAndLocationOrReviewNeverReserve() {
        val desk = Desk()
        show(desk)
        compose.onNodeWithText("查询余座").assertIsDisplayed()
        screenshot("initial")
        compose.onNodeWithText("查询余座").performClick()
        compose.onNodeWithText("推荐座位").assertIsDisplayed()
        compose.onNodeWithContentDescription("10:00–14:00", substring = true).assertIsDisplayed()
        compose.runOnIdle { assertEquals(SeatAreas.ALL.map { it.id }, desk.query?.areaIds); assertEquals(0, desk.writes) }
        compose.onNodeWithText("座位地图").performClick()
        compose.onNodeWithContentDescription("收起地图").assertIsDisplayed()
        compose.onNode(hasText("001", substring = true) and hasText("全程可约", substring = true)).assertExists()
        screenshot("map-located")
        compose.onNode((hasText("预约此座") or (hasText("预约 ", substring = true) and hasText("号座", substring = true)))).performClick()
        compose.onNodeWithText("预约前确认").assertIsDisplayed()
        compose.onNodeWithText("能到馆再预约，预约不等于签到。").assertExists()
        compose.onNodeWithText("学校限制取消次数", substring = true).assertExists()
        compose.onNodeWithText("确认预约").assertExists()
        compose.runOnIdle { assertEquals(0, desk.writes) }
    }

    @Test fun resultForAnotherDateCannotOfferCurrentDateBooking() {
        val desk = Desk()
        desk.responseDateOverride = fixed.toLocalDate().minusDays(1)
        show(desk)
        compose.onNodeWithText("查询余座").performClick()
        compose.waitUntil(8_000) {
            compose.onAllNodes((hasText("预约此座") or (hasText("预约 ", substring = true) and hasText("号座", substring = true)))).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("重新查座").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodes((hasText("预约此座") or (hasText("预约 ", substring = true) and hasText("号座", substring = true))) and hasClickAction() and isEnabled()).assertCountEquals(0)
        compose.onNodeWithText("重新查座").assertIsDisplayed()
        assertEquals(0, desk.writes)
    }

    @Test fun selfConsistentWrongWindowCannotOfferBooking() {
        val desk = Desk()
        desk.responseWindowOverride = StudyPeriod(660,900)
        show(desk)
        compose.onNodeWithText("查询余座").performClick()
        compose.waitUntil(8_000) {
            compose.onAllNodes((hasText("预约此座") or (hasText("预约 ", substring = true) and hasText("号座", substring = true)))).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("重新查座").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodes((hasText("预约此座") or (hasText("预约 ", substring = true) and hasText("号座", substring = true))) and hasClickAction() and isEnabled()).assertCountEquals(0)
        compose.onNodeWithText("重新查座").assertIsDisplayed()
        assertEquals(0, desk.writes)
    }

    @Test fun leavingAndReturningToReadOnlyPreviewRetiresOldSessionResult() {
        val desk = Desk()
        val area = SeatAreas.ALL.first()
        val key = SeatKey(area.roomId,"007")
        desk.preferenceLoad = SeatPreferencesLoad.Loaded(SeatPreferences(false,area.room,emptyList(),StudyPeriod(600,720),listOf(key)))
        val pending = CompletableDeferred<Unit>()
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val sessions = java.util.concurrent.CopyOnWriteArrayList<SeatSessionState>()
        desk.previewHandler = { date, period, _ ->
            if (calls.incrementAndGet() == 1) {
                pending.await()
                SeatReservationQueryOutcome.SessionRequired(SeatSessionState.EXPIRED,"old fixture session")
            } else SeatReservationQueryOutcome.NoUsableSeat(date,period,NoSeatReason.NO_AVAILABILITY)
        }
        compose.setContent { ParityAppFrame { SeatFinderContent(desk,clock={ fixed },onSessionChanged={ sessions += it }) } }
        try {
            compose.onNodeWithText("自动预约").performClick()
            compose.onNodeWithText("预览可用时段").performClick()
            compose.waitUntil(5_000) { calls.get() == 1 }
            compose.onNodeWithText("订座").performClick()
            compose.onNodeWithText("自动预约").performClick()
            compose.onNodeWithText("预览可用时段").assertIsDisplayed().performClick()
            compose.waitUntil(5_000) { calls.get() == 2 }
            pending.complete(Unit)
            compose.onNodeWithText("候选座位没有可用时段").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("需要连接图书馆").assertDoesNotExist()
            assertFalse(sessions.contains(SeatSessionState.EXPIRED))
            assertEquals(0,desk.writes)
        } finally { pending.complete(Unit) }
    }

    @Test fun failureOffersRetryAndDoesNotInventAvailableSeats() {
        val desk = Desk(unknown = true)
        show(desk)
        compose.onNodeWithText("查询余座").performClick()
        compose.onNodeWithText("暂时查不到实时余座").assertIsDisplayed()
        compose.onNode((hasText("预约此座") or (hasText("预约 ", substring = true) and hasText("号座", substring = true)))).assertDoesNotExist()
        compose.onNodeWithText("查询详情").performClick()
        compose.onNodeWithText("离线测试").assertExists()
        compose.runOnIdle { assertEquals(0, desk.writes) }
    }

    private fun candidateTag(number: String, area: SeatArea = SeatAreas.ALL.last()) =
        "seat-candidate-${area.id}-$number"

    private fun searchMap(number: String, replace: Boolean = false) {
        val field = compose.onNode(hasSetTextAction())
        if (replace) field.performTextReplacement(number) else field.performTextInput(number)
        compose.onNodeWithContentDescription("定位座位").performClick()
        compose.waitForIdle()
    }

    @Test fun sameWindowCandidatesStayCollapsedAndMapSelectionUpdatesTheFooter() {
        val desk = Desk(many = true)
        show(desk)
        compose.onNodeWithText("查询余座").performClick()
        listOf("001", "002", "003").forEach { compose.onNodeWithTag(candidateTag(it)).assertExists() }
        compose.onNodeWithTag(candidateTag("001")).assertIsSelected()
        compose.onNodeWithTag(candidateTag("004")).assertDoesNotExist()
        compose.onNodeWithText("其他座位").assertDoesNotExist()
        compose.onNodeWithText("预约 001 号座").assertIsDisplayed()
        screenshot("today-many")

        compose.onNodeWithText("座位地图").performScrollTo().performClick()
        searchMap("004")
        compose.onNode(hasText("004", substring = true) and hasText("全程可约", substring = true)).assertExists()
        compose.onNodeWithText("预约 004 号座").assertIsDisplayed()
        screenshot("map-more")
        compose.onNodeWithText("在列表中查看").performClick()
        listOf("001", "002", "003").forEach { compose.onNodeWithTag(candidateTag(it)).assertExists() }
        compose.onNodeWithTag(candidateTag("004")).assertDoesNotExist()
        compose.onNodeWithText("其他座位").assertDoesNotExist()
        compose.onNodeWithText("预约 004 号座").assertIsDisplayed()
        screenshot("map-return")
        compose.runOnIdle { assertEquals(0, desk.writes); assertEquals(0, desk.preferenceWrites) }

        // An explicit batch change still shows only the next three, and choosing one
        // keeps the real date/seat/window in the confirmation path.
        compose.onNodeWithText("换一批").performScrollTo().performClick()
        listOf("004", "005", "006").forEach { compose.onNodeWithTag(candidateTag(it)).assertExists() }
        compose.onNodeWithTag(candidateTag("001")).assertDoesNotExist()
        compose.onNodeWithTag(candidateTag("007")).assertDoesNotExist()
        compose.onNodeWithTag(candidateTag("005")).performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("预约 005 号座").performClick()
        compose.onNodeWithText("预约前确认").assertIsDisplayed()
        compose.onNodeWithText("确认预约 · ${SeatAreas.ALL.last().shortName} 005").assertExists()
        compose.onNodeWithText("10:00–14:00").assertExists()
        compose.onNodeWithText("在学校官方页面继续").assertExists()
        compose.runOnIdle { assertEquals(0, desk.writes) }
        screenshot("direct-review")
    }

    @Test fun laterOnlyOffersRetainTheirAdvancedResultsAndExactReview() {
        val desk = Desk(laterOnly = true)
        show(desk)
        compose.onNodeWithText("查询余座").performClick()
        compose.onNodeWithText("查看稍后空位").assertIsDisplayed().performClick()
        compose.onNodeWithText("首推 · 稍后空闲").assertIsDisplayed()
        compose.onNodeWithText("11:00–14:00 · 3小时 · 1 段").assertIsDisplayed()
        compose.onNodeWithText("002").assertDoesNotExist()
        screenshot("results-collapsed")
        compose.onNodeWithText("同一时段另有 2 席", substring = true).performScrollTo().performClick()
        compose.onNodeWithText("002").assertExists()
        screenshot("results-expanded")
        compose.onNodeWithText("002").performScrollTo().performClick()
        compose.onNodeWithText("预约前确认").assertIsDisplayed()
        compose.onNodeWithText("确认预约 · ${SeatAreas.ALL.last().shortName} 002").assertExists()
        compose.onNodeWithText("11:00–14:00").assertExists()
        compose.onNodeWithText("未覆盖 10:00–11:00", substring = true).assertExists()
        compose.runOnIdle { assertEquals(0, desk.writes) }
    }

    @Test fun invalidAndUnqueriedMapSeatsNeverReplacePreviousVerifiedSelection() {
        val desk = Desk(many = true)
        val area = SeatAreas.ALL.last()
        val otherArea = SeatAreas.ALL.first { it != area }
        show(desk)
        SeatAreas.ALL.filter { it != area }.forEach {
            compose.onNodeWithContentDescription(it.shortName).performScrollTo().performClick()
        }
        compose.onNodeWithText("查询余座").performClick()
        compose.onNodeWithTag(candidateTag("002", area)).performScrollTo().performClick()
        compose.onNodeWithText("预约 002 号座").assertIsDisplayed()
        compose.onNodeWithText("座位地图").performScrollTo().performClick()
        searchMap("999")
        compose.onNodeWithText("该区没有这个座号", substring = true).assertExists()
        compose.onAllNodes(hasText("预约 ", substring = true) and hasText("号座", substring = true) and hasClickAction() and isEnabled()).assertCountEquals(0)
        compose.onNodeWithText("返回列表").performClick()
        compose.onNodeWithTag(candidateTag("002", area)).assertIsSelected()
        compose.onNodeWithText("预约 002 号座").assertIsDisplayed()

        compose.onNodeWithText("座位地图").performScrollTo().performClick()
        compose.onNodeWithContentDescription("地图区域", substring = true).performClick()
        compose.onNodeWithText(otherArea.shortName).performClick()
        searchMap("001")
        compose.onNodeWithText("该区域未在本次筛选内", substring = true).assertExists()
        compose.onAllNodes(hasText("预约 ", substring = true) and hasText("号座", substring = true) and hasClickAction() and isEnabled()).assertCountEquals(0)
        compose.onNodeWithText("返回列表").performClick()
        compose.onNodeWithTag(candidateTag("002", area)).assertIsSelected()
        compose.onNodeWithText("预约 002 号座").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf(area.id), desk.query?.areaIds)
            assertEquals(0, desk.writes)
            assertEquals(0, desk.preferenceWrites)
        }
    }

    @Test fun automaticMapBrowsingOnlySavesAfterAnExplicitAction() {
        val desk = Desk()
        show(desk)
        compose.onNodeWithText("自动预约").performClick()
        compose.onNodeWithText("去地图选座").performClick()
        compose.onNodeWithText("选择候选座位").assertIsDisplayed()
        searchMap("007")
        compose.onNodeWithText("设为首选").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, desk.preferenceWrites); assertEquals(0, desk.writes) }
        compose.onNodeWithText("完成").performClick()
        compose.onNodeWithText("去地图选座").assertIsDisplayed()
        compose.onNodeWithText("去地图选座").performClick()
        searchMap("007", replace = true)
        compose.onNodeWithText("设为首选").performClick()
        compose.waitUntil(5_000) { desk.preferenceWrites == 1 }
        compose.onNodeWithText("移除候选").assertExists()
        searchMap("008", replace = true)
        compose.onNodeWithText("加入备用").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, desk.preferenceWrites)
            assertEquals(listOf("007"), desk.lastSaved?.resolvedCandidates()?.map { it.seatNum })
            assertEquals(0, desk.writes)
        }
        compose.onNodeWithText("完成").performClick()
        compose.onNodeWithText("007 号").assertExists()
        compose.onNodeWithText("008 号").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, desk.preferenceWrites); assertEquals(0, desk.writes) }
    }

    @Test fun mapExpansionAndTomorrowSettingsStayDistinct() {
        val desk = Desk()
        show(desk)
        compose.onNodeWithText("座位地图").performClick()
        // The workspace's fixed action is hidden, but the map can have its own query action.
        compose.onNodeWithTag("seat-finder-primary").assertDoesNotExist()
        compose.onNodeWithContentDescription("收起地图").assertIsDisplayed()
        compose.onNodeWithContentDescription("收起地图").performClick()
        compose.onNodeWithText("查询余座").assertIsDisplayed()
        compose.onNodeWithText("自动预约").performClick()
        compose.onNodeWithText("每天 18:00").assertIsDisplayed()
        compose.onNodeWithText("去地图选座").assertIsDisplayed()
        screenshot("tomorrow")
        compose.runOnIdle { assertEquals(0, desk.writes) }
    }

    @Test fun knownFailureExplainsActualReasonAndOffersOfficialPage() {
        val desk = Desk(failWrite = true)
        show(desk)
        compose.onNodeWithText("查询余座").performClick()
        compose.onNode((hasText("预约此座") or (hasText("预约 ", substring = true) and hasText("号座", substring = true)))).performClick()
        compose.onNodeWithText("确认预约").performClick()
        compose.onNodeWithText("模拟：选座页发生了意外跳转", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("打开学校页面").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, desk.writes) }
        screenshot("explicit-failure")
    }

    @Test fun oneConfirmationShowsReceiptAndNextSlotWithoutAnotherWrite() {
        val release = CompletableDeferred<Unit>()
        val desk = Desk(waitForWrite = release, confirmWrite = true)
        show(desk)
        compose.onNodeWithText("查询余座").performClick()
        compose.onNode((hasText("预约此座") or (hasText("预约 ", substring = true) and hasText("号座", substring = true)))).performClick()
        compose.onNodeWithText("确认预约").performClick()
        compose.onNodeWithText("正在提交预约").assertIsDisplayed()
        compose.onNodeWithText("确认预约").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, desk.writes); assertEquals(0, desk.confirmations); release.complete(Unit) }
        compose.waitUntil(8_000) { compose.onAllNodesWithText("预约成功").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("预约成功").assertIsDisplayed()
        compose.onNodeWithText("添加时段").assertIsDisplayed()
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
        compose.onNodeWithText("我的预约").assertIsDisplayed()
        compose.onNodeWithText("仅在本机的回执").assertIsDisplayed()
        compose.onNodeWithText("明天").performClick()
        compose.onNodeWithText("学习通列表中未见当天记录").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, desk.writes); assertNull(desk.query) }
    }

    @Test fun dismissingTimeSheetDiscardsUnconfirmedEdits() {
        val desk = Desk()
        show(desk)
        compose.onNodeWithTag("seat-manual-time-field").performScrollTo().performClick()
        compose.onNodeWithText("10:00–10:30").performScrollTo().performClick()
        compose.onNodeWithText("14:00–14:30").performScrollTo().performClick()
        compose.onNodeWithText("10:00–14:30", substring = true).assertExists()
        androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        compose.onNodeWithText("查询余座").performClick()
        compose.runOnIdle { assertEquals(840, desk.query?.endMinute); assertEquals(0, desk.writes) }
    }

    @Test fun officialAppBookingIsVisibleWithoutAnAppLedger() {
        val desk = Desk()
        val day = fixed.toLocalDate()
        desk.schoolRows = listOf(SeatReservationRecord("outside", "039", 600, 720, day.minusDays(1),
            SeatReservationRecord.STATUS_FINISHED, SeatAreas.ALL.last().roomId))
        show(desk, initialReservations = true)
        compose.onNodeWithText("其他记录").assertIsDisplayed()
        compose.onNodeWithText("039 号", substring = true).assertIsDisplayed()
        compose.onNodeWithText("已履约/已结束", substring = true).assertIsDisplayed()
        screenshot("official-records")
        compose.runOnIdle { assertEquals(0, desk.writes) }
    }

    @Test fun applyingTimeSheetCommitsOnlyOnExplicitApply() {
        val desk = Desk()
        show(desk)
        compose.onNodeWithTag("seat-manual-time-field").performScrollTo().performClick()
        compose.onNodeWithText("10:00–10:30").performScrollTo().performClick()
        compose.onNodeWithText("14:00–14:30").performScrollTo().performClick()
        compose.onNodeWithText("确认时段").assertIsDisplayed()
        screenshot("time-edit")
        compose.onNodeWithText("确认时段").performClick()
        compose.onNodeWithText("查询余座").performClick()
        compose.runOnIdle { assertEquals(870, desk.query?.endMinute); assertEquals(0, desk.writes) }
    }

    @Test fun inlineAreaChoicesUpdateTheRealQueryWithoutWriting() {
        val desk = Desk()
        val area = SeatAreas.ALL.first()
        show(desk)
        SeatAreas.ALL.filter { it != area }.forEach {
            compose.onNodeWithContentDescription(it.shortName).performScrollTo().performClick()
        }
        compose.onNodeWithText("查询余座").performClick()
        compose.runOnIdle { assertEquals(listOf(area.id), desk.query?.areaIds); assertEquals(0, desk.writes) }
    }

    @Test fun recordsTabBackUsesTheSharedNavigationAndNeverBooks() {
        val desk = Desk()
        showSeatRoute(desk, fromHome = false)
        compose.onNodeWithText("我的预约").performClick().assertIsSelected()
        compose.onNodeWithText("我的预约").assertIsDisplayed()
        androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        compose.onNodeWithText("订座").assertIsSelected()
        compose.onNodeWithText("查询余座").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, desk.writes) }
    }

    @Test fun recordDateFooterNeverAddsToTheWrongDay() {
        val desk = Desk()
        val day = fixed.toLocalDate()
        val area = SeatAreas.ALL.first()
        desk.schoolRows = listOf(
            SeatReservationRecord("fixture-live", "013", 660, 720, day, SeatReservationRecord.STATUS_PENDING, area.roomId),
            SeatReservationRecord("fixture-done", "002", 480, 540, day, SeatReservationRecord.STATUS_FINISHED, area.roomId)
        )
        show(desk, initialReservations = true)
        compose.onNodeWithText("当前预约").assertIsDisplayed()
        compose.onNodeWithText("013 号").assertIsDisplayed()
        compose.onNodeWithText("其他记录").assertIsDisplayed()
        screenshot("records-current")
        compose.onNodeWithText("明天").performClick()
        compose.onNodeWithText("学习通列表中未见当天记录").assertExists()
        compose.onNodeWithText("去订座").performClick()
        compose.onNodeWithText("明天").assertIsSelected()
        compose.runOnIdle { assertEquals(0, desk.writes); assertNull(desk.query) }
    }

    @Test fun prototypeScreenshotsUseRealAppRouteAndOnlySyntheticReadPorts() {
        val desk = Desk(many = true)
        val area = SeatAreas.ALL.last()
        desk.preferenceLoad = SeatPreferencesLoad.Loaded(SeatPreferences(false, area.room, emptyList(),
            StudyPeriod(540, 1020), listOf(SeatKey(area.roomId, "086"), SeatKey(area.roomId, "023"), SeatKey(area.roomId, "041"))))
        showSeatRoute(desk, fromHome = true)
        compose.onNodeWithText("查询余座").performClick()
        compose.onNodeWithText("推荐座位").assertIsDisplayed()
        compose.onAllNodesWithText("\\n", substring = true).assertCountEquals(0)
        compose.onNodeWithContentDescription("账户与设置").assertIsDisplayed()
        // Do not scroll or reset the map before screenshots: capture the real initial view.
        compose.onNodeWithText("001 号").assertIsDisplayed()
        screenshot("prototype-find")
        compose.onNodeWithText("座位地图").performClick()
        compose.onNode(hasStateDescription("地图缩放 100%")).assertExists()
        screenshot("prototype-map")
        compose.onNodeWithContentDescription("收起地图").performClick()
        compose.onNodeWithTag("seat-manual-time-field").performScrollTo().performClick()
        compose.onNodeWithText("确认时段").assertIsDisplayed()
        screenshot("prototype-time")
        systemBack()
        compose.onNodeWithText("自动预约").performClick()
        compose.onNodeWithText("每天 18:00").assertIsDisplayed()
        screenshot("prototype-auto")
        desk.schoolRows = listOf(
            SeatReservationRecord("fixture-prototype-live", "086", 660, 720, fixed.toLocalDate(), SeatReservationRecord.STATUS_PENDING, area.roomId),
            SeatReservationRecord("fixture-prototype-past", "023", 480, 540, fixed.toLocalDate(), SeatReservationRecord.STATUS_FINISHED, area.roomId))
        compose.onNodeWithText("我的预约").performClick()
        compose.onNodeWithText("我的预约").assertIsSelected()
        compose.onNodeWithText("当前预约").assertIsDisplayed()
        screenshot("prototype-records")
        compose.runOnIdle { assertEquals(0, desk.writes) }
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
