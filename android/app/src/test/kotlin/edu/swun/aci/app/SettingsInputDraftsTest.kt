package edu.swun.aci.app

import edu.swun.aci.app.ui.app.AnnualFeeInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置页输入框的编辑态规则：年学费允许删空最后一位。
 */
class SettingsInputDraftsTest {

    @Test
    fun `年学费允许暂空与继续输入但只接受合法非负整数`() {
        assertTrue(AnnualFeeInput.accepts(""))
        assertTrue(AnnualFeeInput.accepts("0"))
        assertTrue(AnnualFeeInput.accepts("100000"))
        assertFalse(AnnualFeeInput.accepts("1234567"))
        assertFalse(AnnualFeeInput.accepts("12a"))
        assertFalse(AnnualFeeInput.accepts("-1"))
        assertNull(AnnualFeeInput.parsed(""))
        assertEquals(0, AnnualFeeInput.parsed("0"))
        assertEquals(100000, AnnualFeeInput.parsed("100000"))
        assertNull(AnnualFeeInput.parsed("100001"))
    }
}
