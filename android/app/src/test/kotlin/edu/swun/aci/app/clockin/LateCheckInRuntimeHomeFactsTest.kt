package edu.swun.aci.app.clockin

import edu.swun.aci.clockin.ClockInConfig
import edu.swun.aci.clockin.ClockInLedgerEntry
import edu.swun.aci.clockin.ClockInPhase
import edu.swun.aci.clockin.ClockInPoint
import edu.swun.aci.clockin.ClockInResult
import edu.swun.aci.clockin.ClockInWindow
import edu.swun.aci.clockin.home.ClockInStatus
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LateCheckInRuntimeHomeFactsTest {

    private val today = LocalDate.of(2026, 12, 15)
    private val window = ClockInWindow(LocalTime.of(21, 30), LocalTime.of(23, 50))
    private val inWindow = LocalDateTime.of(today, LocalTime.of(21, 40))

    @Test
    fun `账本损坏时映射为需验证并给出核对提示`() {
        val facts = LateCheckInRuntime.buildHomeFacts(
            config = ClockInConfig(enabled = true),
            ledger = null,
            ledgerCorrupt = true,
            window = window,
            point = ClockInPoint.DEFAULT,
            pollingActive = false,
            today = today,
            now = inWindow,
        )
        assertEquals(ClockInStatus.VERIFY_REQUIRED, facts.status)
        assertEquals("本地账本损坏 · 去核对", facts.detail)
    }

    @Test
    fun `已核验账本映射为DONE并带上核验时间`() {
        val verifiedAt = LocalDateTime.of(today, LocalTime.of(21, 35))
        val facts = LateCheckInRuntime.buildHomeFacts(
            config = ClockInConfig(enabled = false),
            ledger = ClockInLedgerEntry(
                date = today,
                attemptAt = LocalDateTime.of(today, LocalTime.of(21, 34)),
                point = ClockInPoint.DEFAULT,
                phase = ClockInPhase.VERIFIED,
                result = ClockInResult.SUCCESS,
                verifiedAt = verifiedAt,
            ),
            ledgerCorrupt = false,
            window = window,
            point = ClockInPoint.DEFAULT,
            pollingActive = false,
            today = today,
            now = inWindow,
        )
        assertEquals(ClockInStatus.DONE, facts.status)
        assertEquals(LocalTime.of(21, 35), facts.doneAt)
        assertNull(facts.detail)
    }

    @Test
    fun `窗内无账本且正在轮询时映射为READY并保留剩余时长与轮询态`() {
        val facts = LateCheckInRuntime.buildHomeFacts(
            config = ClockInConfig(enabled = true),
            ledger = null,
            ledgerCorrupt = false,
            window = window,
            point = ClockInPoint.DEFAULT,
            pollingActive = true,
            today = today,
            now = inWindow,
        )
        assertEquals(ClockInStatus.READY, facts.status)
        assertTrue(facts.pollingActive)
        assertEquals(Duration.ofMinutes(130), facts.remaining)
    }
}
