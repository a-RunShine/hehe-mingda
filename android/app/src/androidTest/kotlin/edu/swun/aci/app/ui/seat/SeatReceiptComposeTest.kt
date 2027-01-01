package edu.swun.aci.app.ui.seat

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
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

    private fun fixture(vararg states: SegmentStatus): SeatBookingReceiptUi {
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
        return bookingReceipt(ledger = SeatTodayResult.Present(record), now = clock, officialBook = book)!!
    }
    private fun show(ui: SeatBookingReceiptUi, onRefresh: (() -> Unit)? = null) {
        compose.setContent {
            ParityAppFrame {
                Column(Modifier.fillMaxSize().background(AppColors.Page).statusBarsPadding().navigationBarsPadding()
                    .verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 16.dp)) {
                    SeatBookingReceipt(ui, onRefresh = onRefresh)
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
        show(fixture(SegmentStatus.RESERVED)) { refreshes++ }
        compose.onNodeWithText("预约成功").assertIsDisplayed()
        compose.onNodeWithText("007 号").assertIsDisplayed()
        compose.onNodeWithText(room.name).assertIsDisplayed()
        compose.onNodeWithText("10:00–11:00").assertIsDisplayed()
        compose.onNodeWithText("到馆后签到").assertIsDisplayed()
        compose.onNodeWithText("已签到").assertDoesNotExist()
        capture("receipt-confirmed")
        compose.onNodeWithText("核对学校签到状态").performClick()
        compose.runOnIdle { assertEquals(1, refreshes) }
    }
    @Test fun partialReceiptIdentifiesEachTimeAndReasonOnTheReceipt() {
        show(fixture(SegmentStatus.RESERVED, SegmentStatus.RESERVED_UNVERIFIED, SegmentStatus.FAILED))
        listOf("部分预约成功", "10:00–11:00", "11:00–12:00", "12:00–13:00", "已确认", "待核验", "失败",
            "学校未接受该时段").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        capture("receipt-partial")
    }
}
