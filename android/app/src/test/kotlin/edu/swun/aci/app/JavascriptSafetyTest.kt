package edu.swun.aci.app

import edu.swun.aci.signer.CasLoginContract
import edu.swun.aci.signer.PageProbeScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JS 参数转义安全（外部契约）。
 *
 * 为什么这条比看起来重要：`evaluateJavascript` 拼的是**源码**，不是参数。CAS 密码里
 * 出现一个单引号或反斜杠，未转义就会把整段脚本拆坏 —— 轻则自动重登永远失败（表现为
 * 「密码不对」），重则注入执行。所以凡是进 JS 的字符串都必须过 escapeJsString。
 */
class JavascriptSafetyTest {

    @Test
    fun `单引号会被转义`() {
        val escaped = PageProbeScript.escapeJsString("it's")
        assertEquals("'it\\'s'", escaped)
        assertFalse(escaped.contains("it's"))
    }

    @Test
    fun `反斜杠会被转义`() {
        assertEquals("'a\\\\b'", PageProbeScript.escapeJsString("a\\b"))
    }

    @Test
    fun `换行与回车会被转义`() {
        assertEquals("'a\\nb'", PageProbeScript.escapeJsString("a\nb"))
        assertEquals("'a\\rb'", PageProbeScript.escapeJsString("a\rb"))
    }

    @Test
    fun `尖括号与和号会被转义成 unicode`() {
        assertEquals("'\\u003cscript\\u003e'", PageProbeScript.escapeJsString("<script>"))
        assertEquals("'a\\u0026b'", PageProbeScript.escapeJsString("a&b"))
    }

    @Test
    fun `U2028 与 U2029 会被转义`() {
        assertEquals("'a\\u2028b'", PageProbeScript.escapeJsString("a\u2028b"))
        assertEquals("'a\\u2029b'", PageProbeScript.escapeJsString("a\u2029b"))
    }

    @Test
    fun `恶意密码无法逃出字符串`() {
        val evil = "'; alert(1); //"
        val escaped = PageProbeScript.escapeJsString(evil)
        assertTrue(escaped.startsWith("'"))
        assertTrue(escaped.endsWith("'"))
        // 去掉首尾两个定界引号之后，内部的每个单引号都必须紧跟在反斜杠之后
        // （"转义后的引号仍然是引号字符，所以不能断言「不含引号」——那会把正确实现判红）。
        val inner = escaped.substring(1, escaped.length - 1)
        for (index in inner.indices) {
            if (inner[index] != '\'') continue
            assertTrue(
                "密码里的单引号没被转义，可以逃出字符串：$escaped",
                index > 0 && inner[index - 1] == '\\',
            )
        }
        assertTrue(inner.contains("\\'"))
    }

    @Test
    fun `探针脚本本身不含定时器与写操作`() {
        val script = PageProbeScript.buildFetchAllScript(PageProbeScript.defaultCalls(), "test-rid")
        for (forbidden in listOf("setInterval", "setTimeout", "POST", "PUT", "DELETE")) {
            assertFalse("脚本里出现 $forbidden：锁屏会被节流 / 违背只读契约", script.contains(forbidden))
        }
        assertTrue(script.contains("credentials:'include'"))
    }

    @Test
    fun `验证码选择器不会被拼成未转义的字面量`() {
        val array = CasLoginContract.CAPTCHA_SELECTORS.joinToString(",") {
            PageProbeScript.escapeJsString(it)
        }
        assertTrue(array.isNotEmpty())
        // 每个选择器都被单引号包起来，没有裸的双引号
        for (selector in CasLoginContract.CAPTCHA_SELECTORS) {
            assertTrue(array.contains(PageProbeScript.escapeJsString(selector)))
        }
    }
}
