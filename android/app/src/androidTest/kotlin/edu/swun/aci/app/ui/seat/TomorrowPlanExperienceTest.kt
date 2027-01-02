package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.seat.*
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Tests the presentation and caller intents only, with no desk, alarm, network, or OS permissions. */
@RunWith(AndroidJUnit4::class)
class TomorrowPlanExperienceTest {
    @get:Rule val compose = createComposeRule()
    private val primary = SeatKey(SeatAreas.ALL.last().roomId, "399")
    private val backup = SeatKey(SeatAreas.ALL.first().roomId, "001")
    private val clock = LocalDateTime.of(2027, 1, 7, 10, 0)
    private val period = StudyPeriod(480, 960)
    private val toggles = mutableListOf<Boolean>()
    private var previewReads = 0
    private var timeEdits = 0
    private var maps = 0
    private var logins = 0
    private var records = 0
    private var located: SeatKey? = null

    private fun show(keys: List<SeatKey> = listOf(primary, backup), login: SeatSessionState = SeatSessionState.CONNECTED,
        at: LocalDateTime = clock, exact: Boolean = true, armed: Boolean = false, pending: Boolean = false) {
        compose.setContent {
            var list by remember { mutableStateOf(keys) }
            var enabled by remember { mutableStateOf(armed) }
            var result by remember { mutableStateOf<SeatReservationQueryOutcome?>(null) }
            ParityAppFrame { Box(Modifier.fillMaxSize().systemBarsPadding()) {
                TomorrowPlanExperience(now=at, period=period, candidates=list, enabled=enabled, ready=true,
                    session=login, exactAlarmGranted=exact, preview=result, previewLoading=false,
                    onEditTime={timeEdits++}, onPickSeats={maps++}, onLocate={located=it},
                    onMove={from,to -> list=list.toMutableList().apply { add(to,removeAt(from)) }; result=null},
                    onRemove={list=list-it; result=null}, onSetEnabled={toggles += it; enabled=it}, onConnect={logins++},
                    onRecheck={}, onSettings={records++}, onPreview={
                        previewReads++
                        val day=NextSeatPlan.at(at).target
                        val key=list.first()
                        val plan=DayPlan(day,key.area.room,key.seatNum,period,
                            listOf(ReservationSegment(day,key.area.room,key.seatNum,480,840)),
                            listOf(UncoveredInterval(840,960,UncoveredReason.OVER_SEGMENT_LIMIT)))
                        result=SeatReservationQueryOutcome.Planned(plan,key,false,480,960,emptyList(),3,1)
                    }, pendingChange = pending)
            } }
        }
    }

    private fun tap(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()
    private fun tapFooter(text: String) = compose.onNodeWithText(text).assertIsDisplayed().performClick()

    @Test fun compactPrototypeSwitchRetainsAnAccessibleHitTargetAndMovesOnlyAfterConfirmedEnable() {
        show()
        val control = compose.onNodeWithText("每天 18:00")
        val track = compose.onNodeWithTag("seat-plan-switch-track", useUnmergedTree = true)
        val thumb = compose.onNodeWithTag("seat-plan-switch-thumb", useUnmergedTree = true)
        fun assertGeometry(checked: Boolean) {
            val surface = control.getUnclippedBoundsInRoot()
            val rail = track.getUnclippedBoundsInRoot()
            val dot = thumb.getUnclippedBoundsInRoot()
            assertTrue(surface.bottom - surface.top >= 48.dp)
            assertEquals(44f, (rail.right - rail.left).value, 1f)
            assertEquals(26f, (rail.bottom - rail.top).value, 1f)
            assertEquals(20f, (dot.right - dot.left).value, 1f)
            assertEquals(20f, (dot.bottom - dot.top).value, 1f)
            assertEquals(if (checked) 21f else 3f, (dot.left - rail.left).value, 1f)
            assertEquals(3f, (dot.top - rail.top).value, 1f)
        }
        control.assertIsOff()
        assertGeometry(false)
        control.performClick()
        compose.onNodeWithText("暂不开启").performClick()
        control.assertIsOff()
        assertGeometry(false)
        control.performClick()
        compose.onNodeWithText("确认开启").performClick()
        compose.waitForIdle()
        control.assertIsOn()
        assertGeometry(true)
        compose.runOnIdle { assertEquals(listOf(true),toggles); assertEquals(0,previewReads) }
    }

    @Test fun armRequiresExplicitConfirmationAndPauseDoesNotClaimCancellationOfExistingSeats() {
        show(exact = false)
        compose.onNodeWithText("未开启精确闹钟权限", substring=true).assertExists()
        tap("每天 18:00")
        compose.onNodeWithText("开启每日自动预约？").assertIsDisplayed()
        compose.runOnIdle { assertTrue(toggles.isEmpty()) }
        compose.onNodeWithText("暂不开启").performClick()
        compose.waitForIdle()
        tap("每天 18:00")
        compose.onNodeWithText("确认开启").performClick()
        compose.onNodeWithText("已开启 · 今天 18:00 尝试预约").assertExists()
        compose.runOnIdle { assertEquals(listOf(true),toggles) }
        tap("每天 18:00")
        compose.runOnIdle { assertEquals(listOf(true,false),toggles); assertEquals(0,previewReads) }
    }

    @Test fun emptyDoesNotArmAndLateEveningExplainsTargetDate() {
        show(keys=emptyList(), at=clock.withHour(19))
        compose.onNodeWithText("后天 · 1月9日 周六").assertIsDisplayed()
        compose.onNodeWithText("每天 18:00").assertIsNotEnabled()
        tapFooter("去地图选座")
        compose.runOnIdle { assertEquals(1,maps); assertTrue(toggles.isEmpty()) }
    }

    @Test fun expiredSessionBlocksStartingButNotPausing() {
        show(login=SeatSessionState.EXPIRED, armed=true)
        tapFooter("连接校园账号")
        tap("每天 18:00")
        compose.onNodeWithText("每天 18:00").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(1,logins); assertEquals(listOf(false),toggles) }
    }

    @Test fun setupButtonsFollowTheRealNextStep() {
        show(login=SeatSessionState.EXPIRED)
        compose.onNodeWithText("连接校园账号").assertExists()
        compose.onNodeWithText("预览可用时段").assertDoesNotExist()
        compose.onNodeWithText("每天 18:00").assertIsNotEnabled()
        tapFooter("连接校园账号")
        compose.runOnIdle { assertEquals(1,logins); assertEquals(0,previewReads); assertTrue(toggles.isEmpty()) }
    }

    @Test fun rankActionsAndMapAddAreAvailableWithoutAnEditMode() {
        val third = SeatKey(SeatAreas.ALL.first().roomId, "002")
        show(keys=listOf(primary,backup,third))
        compose.onNodeWithText("备用 2 · ${third.area.shortName}").assertExists()
        compose.onNodeWithContentDescription("上移 ${primary.display}").assertIsNotEnabled()
        compose.onNodeWithContentDescription("下移 ${third.display}").assertIsNotEnabled()
        compose.onNodeWithContentDescription("移除 ${third.display}").performScrollTo().performClick()
        compose.onNodeWithText("${third.seatNum} 号").assertDoesNotExist()
        tap("添加座位")
        compose.runOnIdle { assertEquals(1,maps); assertTrue(toggles.isEmpty()); assertEquals(0,previewReads) }
    }

    @Test fun inFlightRuleSaveDoesNotAdvertiseSuccessOrPermitAnotherMutation() {
        show(armed = true, pending = true)
        compose.onNodeWithText("正在保存…").assertExists()
        compose.onNodeWithText("每天 18:00").assertIsOn().assertIsNotEnabled()
        compose.onNodeWithText("08:00").assertIsNotEnabled()
        compose.onNodeWithText("添加座位").assertIsNotEnabled()
        compose.onNodeWithContentDescription("移除 ${primary.display}").assertIsNotEnabled()
        compose.onNodeWithContentDescription("上移 ${backup.display}").assertIsNotEnabled()
        compose.onNodeWithText("预览可用时段").assertIsNotEnabled()
        compose.runOnIdle {
            assertTrue(toggles.isEmpty())
            assertEquals(0,timeEdits)
            assertEquals(0,previewReads)
        }
    }

    @Test fun armedPlanCannotLoseItsLastSeat() {
        show(keys=listOf(primary), armed=true)
        compose.onNodeWithContentDescription("移除 ${primary.display}").assertIsNotEnabled()
        compose.onNodeWithContentDescription("上移 ${primary.display}").assertDoesNotExist()
        compose.onNodeWithContentDescription("下移 ${primary.display}").assertDoesNotExist()
        tap("${primary.seatNum} 号")
        compose.runOnIdle { assertEquals(primary,located); assertTrue(toggles.isEmpty()) }
    }

    @Test fun timeRangeOpensEditorWithoutArmingOrReadingAvailability() {
        show()
        compose.onNodeWithText("开始时间").assertExists()
        compose.onNodeWithText("结束时间").assertExists()
        tap("08:00")
        compose.runOnIdle { assertEquals(1,timeEdits); assertTrue(toggles.isEmpty()); assertEquals(0,previewReads) }
    }

    @Test fun mixedAreaRankingAndPreviewDoNotArmOrBook() {
        show()
        compose.onNodeWithContentDescription("上移 ${backup.display}").performScrollTo().performClick()
        tap("${backup.seatNum} 号")
        compose.runOnIdle { assertEquals(backup,located) }
        tapFooter("预览可用时段")
        compose.onNodeWithText("只能覆盖部分时段").assertExists()
        compose.onNodeWithText("${backup.display} · 08:00–14:00 · 1 段").assertExists()
        compose.onNodeWithText("未覆盖 14:00–16:00",substring=true).assertExists()
        tap("账户与设置")
        compose.runOnIdle { assertEquals(1,previewReads); assertEquals(1,records); assertTrue(toggles.isEmpty()) }
    }
}
