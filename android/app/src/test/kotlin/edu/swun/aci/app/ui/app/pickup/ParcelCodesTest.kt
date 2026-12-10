package edu.swun.aci.app.ui.app.pickup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** 取件码规范化、去重键与默认打码（纯 JVM）。 */
class ParcelCodesTest {

    @Test
    fun `规范化去掉空白并大写`() {
        assertEquals("1-2-3456", ParcelCodes.normalize(" 1 - 2 - 3456 "))
        assertEquals("ABCD12", ParcelCodes.normalize("ab cd12"))
    }

    @Test
    fun `默认打码保留分隔结构但不保留任何数字`() {
        assertEquals("•-•-••••", ParcelCodes.mask("1-2-3456"))
        assertEquals("••••", ParcelCodes.mask("0000"))
        // 打码结果里不允许出现原码中的任何数字。
        val masked = ParcelCodes.mask("7-8-9012")
        assertEquals("•-•-••••", masked)
        assertNotEquals("7-8-9012", masked)
    }

    @Test
    fun `同一平台下忽略空白后去重键一致`() {
        val a = ParcelRecord.key(ParcelPlatform.TAOBAO, "1 - 2 - 3456")
        val b = ParcelRecord.key(ParcelPlatform.TAOBAO, "1-2-3456")
        assertEquals(a, b)
    }

    @Test
    fun `同平台不同取件码不去重`() {
        assertNotEquals(
            ParcelRecord.key(ParcelPlatform.TAOBAO, "0000"),
            ParcelRecord.key(ParcelPlatform.TAOBAO, "0001"),
        )
    }
}
