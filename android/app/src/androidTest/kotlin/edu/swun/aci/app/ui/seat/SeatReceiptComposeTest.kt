package edu.swun.aci.app.ui.seat

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.seat.*
import java.io.File
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Pure fixture rendered by the native Compose host. No account, network or attendance actions. */
@RunWith(AndroidJUnit4::class)
class SeatReceiptComposeTest {
    @get:Rule val compose = createComposeRule()
    private val clock = LocalDateTime.of(2027, 1, 7, 9, 45)
    private val room = SeatRooms.NAN_GUAN_2F_B

    private fun fixture(vararg states: SegmentStatus, at: LocalDateTime = clock): SeatBookingReceiptUi {
        val date = clock.toLocalDate()
        val segments = states.mapIndexed { index, status ->
            ReservationSegment(date, room, "007", 600 + 60 * index, 660 + 60 * index,
                status = status, failureReason = if (status == SegmentStatus.FAILED) "学校未接受该时段" else null)
        }
        val record = SeatLedgerRecord(date, room, "007", StudyPeriod(600, 600 + 60 * states.size),
            segments, completed = true, updatedAt = clock)
        val accepted = segments.filter { it.status == SegmentStatus.RESERVED }.map {
            SeatReservationRecord(it.reserveId, it.seat, it.startMinute, it.endMinute, date,
                SeatReservationRecord.STATUS_PENDING, it.room.id)
        }
        val book = SeatRecordBook.of(SeatReservationsResult.Success(date, accepted), emptyMap())
        return bookingReceipt(ledger = SeatTodayResult.Present(record), now = at, officialBook = book)!!
    }
    private fun show(
        ui: SeatBookingReceiptUi,
        onRefresh: (() -> Unit)? = null,
        onCheckIn: ((SeatCheckInTarget) -> Unit)? = null,
        checkInSubmitting: SeatCheckInTarget? = null,
        attendanceNotice: String? = null,
    ) {
        compose.setContent {
            ParityAppFrame {
                Column(Modifier.fillMaxSize().background(AppColors.Page).statusBarsPadding().navigationBarsPadding()
                    .verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 16.dp)) {
                    SeatBookingReceipt(ui, onRefresh = onRefresh, onCheckIn = onCheckIn,
                        checkInSubmitting = checkInSubmitting, attendanceNotice = attendanceNotice)
                }
            }
        }
    }
    private fun capture(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bmp = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val dir = File(instrumentation.targetContext.filesDir, "seat-ux-qa").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bmp.recycle()
    }
    @Test fun eligibleWindowAfterConfirmedBookingDoesNotImplyCheckIn() {
        var refreshes = 0
        show(fixture(SegmentStatus.RESERVED), onRefresh = { refreshes++ })
        compose.onNodeWithText("预约成功").assertIsDisplayed()
        compose.onNodeWithText("007 号").assertIsDisplayed()
        compose.onNodeWithText(room.name).assertIsDisplayed()
        compose.onNodeWithText("10:00–11:00").assertIsDisplayed()
        compose.onNodeWithText("签到窗口开放").assertIsDisplayed()
        compose.onNodeWithText("已签到").assertDoesNotExist()
        capture("receipt-confirmed")
        compose.onNodeWithText("核对学校签到状态").performClick()
        compose.runOnIdle { assertEquals(1, refreshes) }
    }
    @Test fun manualCheckInButtonOnlyInsideWindowAndSubmitsOnce() {
        var clicks = 0
        val ui = fixture(SegmentStatus.RESERVED)
        assertTrue(ui.attendanceRows.single().canCheckInNow)
        compose.setContent {
            ParityAppFrame {
                var submitting by remember { mutableStateOf<SeatCheckInTarget?>(null) }
                var notice by remember { mutableStateOf<String?>(null) }
                Column(Modifier.fillMaxSize().background(AppColors.Page).statusBarsPadding().navigationBarsPadding()
                    .verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 16.dp)) {
                    SeatBookingReceipt(
                        ui,
                        onCheckIn = { target ->
                            if (submitting == null) {
                                clicks += 1
                                submitting = target
                                notice = "已点击立即签到"
                            }
                        },
                        checkInSubmitting = submitting,
                        attendanceNotice = notice,
                    )
                }
            }
        }
        compose.onNodeWithText("立即签到").assertIsDisplayed().performClick()
        compose.onNodeWithText("正在签到…").assertIsDisplayed()
        compose.onNodeWithText("立即签到").assertDoesNotExist()
        compose.onNodeWithText("已点击立即签到").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, clicks) }
        capture("receipt-manual-checkin-submitting")
    }
    @Test fun manualCheckInButtonNotShownOutsideWindow() {
        show(fixture(SegmentStatus.RESERVED, at = LocalDateTime.of(2027, 1, 7, 9, 30)), onCheckIn = {})
        compose.onNodeWithText("立即签到").assertDoesNotExist()
        compose.onNodeWithText("等待签到").assertIsDisplayed()
    }
    @Test fun manualCheckInFailureMessageIsShownOnPage() {
        show(fixture(SegmentStatus.RESERVED), onCheckIn = {}, attendanceNotice = "超星登录已过期，请重新登录后点「立即签到」")
        compose.onNodeWithText("超星登录已过期，请重新登录后点「立即签到」").assertIsDisplayed()
    }
    @Test fun partialReceiptIdentifiesEachTimeAndReasonOnTheReceipt() {
        show(fixture(SegmentStatus.RESERVED, SegmentStatus.RESERVED_UNVERIFIED, SegmentStatus.FAILED))
        listOf("部分预约成功", "10:00–11:00", "11:00–12:00", "12:00–13:00", "已确认", "待核验", "失败",
            "学校未接受该时段").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        capture("receipt-partial")
    }
}
