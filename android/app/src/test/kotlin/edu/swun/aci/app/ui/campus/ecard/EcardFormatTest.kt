package edu.swun.aci.app.ui.campus.ecard

import org.junit.Assert.assertEquals
import org.junit.Test

class EcardFormatTest {
    @Test
    fun formatEcardYuan_formatsStandardAndZeroAndNegativeAmounts() {
        assertEquals("0.00", formatEcardYuan(0L))
        assertEquals("0.05", formatEcardYuan(5L))
        assertEquals("12.34", formatEcardYuan(1234L))
        assertEquals("100.00", formatEcardYuan(10_000L))
        assertEquals("-3.50", formatEcardYuan(-350L))
    }

    @Test
    fun formatEcardUpdatedAt_returnsEmptyForNonPositiveMillis() {
        assertEquals("", formatEcardUpdatedAt(0L))
        assertEquals("", formatEcardUpdatedAt(-1L))
    }
}
