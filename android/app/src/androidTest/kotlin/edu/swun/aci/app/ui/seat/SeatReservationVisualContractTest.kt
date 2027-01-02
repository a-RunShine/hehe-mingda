package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.app.ui.app.LineIcons
import edu.swun.aci.seat.SeatAgendaSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic display-only fixtures; tapping a disclosure must never submit, sign in, or reconcile. */
@RunWith(AndroidJUnit4::class)
class SeatReservationVisualContractTest {
    @get:Rule val compose = createComposeRule()

    @Test fun attemptSummaryKeepsWarningVisibleAndDetailsAreOptIn() {
        val receipt = SeatBookingReceiptUi(
            kind = ReceiptKind.PARTIAL, date = null, dateLabel = "今天", roomLabel = "南馆", seatLabel = "013",
            summary = "1 段已确认，1 段待核验。请先核对，不要重复预约。",
            slots = listOf(ReceiptSlot("12:00–18:00", "已确认", ReceiptTone.OK),
                ReceiptSlot("18:00–22:00", "待核验", ReceiptTone.NOTICE)), attendanceRows = emptyList(),
            requiresReconciliation = true)
        var callbacks = 0
        compose.setContent {
            ParityAppFrame {
                Column(Modifier.width(280.dp).verticalScroll(rememberScrollState())) {
                    SeatBookingReceipt(receipt, onRefresh = { callbacks++ }, onOfficial = { callbacks++ }, initiallyCollapsed = true)
                }
            }
        }
        compose.onNodeWithText("部分预约成功").assertIsDisplayed()
        compose.onNodeWithText(receipt.summary).assertIsDisplayed()
        compose.onNodeWithText("18:00–22:00").assertDoesNotExist()
        compose.onNodeWithText("核对学校签到状态").assertDoesNotExist()
        compose.onNodeWithText("查看时段明细").performClick()
        compose.onNodeWithText("18:00–22:00").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("待核验").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("收起时段明细").performScrollTo().performClick()
        compose.onNodeWithText("18:00–22:00").assertDoesNotExist()
        compose.onNodeWithText("已签到").assertDoesNotExist()
        compose.runOnIdle { assertTrue(callbacks == 0) }
    }

    @Test fun narrowLargeTypeAgendaUsesRealRowsAndReadableActions() {
        val pending = "上次记录 · 待核对"
        compose.setContent {
            ParityAppFrame {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                    Column(Modifier.width(280.dp).testTag("viewport").verticalScroll(rememberScrollState())) {
                        SeatDayAgenda(listOf(SeatAgendaSegment(600, 720, "013", "航空港校区图书馆二楼 B 区",
                            pending, false)), remaining = null, addAccess = SeatAddAccess.READ_REQUIRED,
                            isTomorrow = false, newReceipt = false, onAdd = {}, onRecords = {}, onSchool = {},
                            onRefresh = {}, refreshing = false, schoolUnavailable = false)
                    }
                }
            }
        }
        val view = compose.onNodeWithTag("viewport").getUnclippedBoundsInRoot()
        fun text(s: String) = compose.onNodeWithText(s, useUnmergedTree = true).getUnclippedBoundsInRoot()
        fun button(s: String) = compose.onNode(hasText(s) and hasClickAction()).getUnclippedBoundsInRoot()
        val room = text("航空港校区图书馆二楼 B 区 · 013 号")
        val badge = text(pending)
        assertTrue("status should follow the room, not squeeze the time range", badge.top >= room.bottom)
        val first = button("打开学习通")
        val next = button("核对状态")
        assertTrue("large-type buttons must stack rather than wrap beside each other", next.top >= first.bottom)
        listOf(room, badge, first, next).forEach {
            assertTrue("row must remain within the 280dp viewport", it.left >= view.left && it.right <= view.right)
        }
        assertTrue("50dp prototype tap targets", first.bottom - first.top >= 50.dp && next.bottom - next.top >= 50.dp)
        compose.onNodeWithText("已签到").assertDoesNotExist()
    }

    @Test fun recordsFooterUsesEqualPrototypeButtonsAndHonorsDisabledAction() {
        var schoolActions = 0
        var addActions = 0
        compose.setContent {
            ParityAppFrame {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                    Column(Modifier.width(280.dp)) {
                        SeatAdaptivePair(equalWidth = true,
                            leading = { m ->
                                SeatAgendaAction("学习通办理", LineIcons.DOOR, m, plain = true) { schoolActions++ }
                            },
                            trailing = { m ->
                                SeatAgendaAction("添加时段", LineIcons.CAL, m, primary = true,
                                    enabled = false, plain = true) { addActions++ }
                            })
                    }
                }
            }
        }
        val school = compose.onNode(hasText("学习通办理") and hasClickAction()).assertIsEnabled()
        val add = compose.onNode(hasText("添加时段") and hasClickAction()).assertIsNotEnabled()
        val first = school.getUnclippedBoundsInRoot()
        val second = add.getUnclippedBoundsInRoot()
        assertEquals(first.top, second.top)
        assertEquals(first.bottom, second.bottom)
        assertTrue(first.bottom - first.top >= 50.dp)
        assertTrue(kotlin.math.abs((first.right - first.left).value - (second.right - second.left).value) <= 1f)
        assertTrue(second.left >= first.right)
        school.performClick()
        compose.runOnIdle {
            assertEquals(1, schoolActions)
            assertEquals(0, addActions)
        }
    }

}
