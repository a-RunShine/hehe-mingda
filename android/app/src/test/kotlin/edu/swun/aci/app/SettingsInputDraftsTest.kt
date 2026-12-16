package edu.swun.aci.app

import edu.swun.aci.app.ui.app.AnnualFeeInput
import edu.swun.aci.app.ui.app.TermAliasInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置页输入框的编辑态规则：年学费允许删空最后一位，学期名称允许输入空格与清空重输。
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

    @Test
    fun `学期名称编辑中保留草稿原文且提交时才归一`() {
        // 未编辑时显示已保存别名，空别名回落到教务学期名
        assertEquals("我的学期", TermAliasInput.display(null, "我的学期", "2026-2027-1"))
        assertEquals("2026-2027-1", TermAliasInput.display(null, "", "2026-2027-1"))
        // 编辑中允许空串与带空格草稿原样显示
        assertEquals("", TermAliasInput.display("", "我的学期", "2026-2027-1"))
        assertEquals("我的 学期 ", TermAliasInput.display("我的 学期 ", "我的学期", "2026-2027-1"))
        // 提交时 trim；与教务原名相同等价于不用别名
        assertEquals("我的 学期", TermAliasInput.normalized("  我的 学期  ", "2026-2027-1"))
        assertEquals("", TermAliasInput.normalized(" 2026-2027-1 ", "2026-2027-1"))
        assertEquals("", TermAliasInput.normalized("   ", "2026-2027-1"))
    }
}
