package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * UA 去除 `; wv)` 的纯函数（真机 A/B 排查瑞数的唯一依据）。
 *
 * 为什么这些断言值钱：真机上「卡在两个蓝点」到底是缺 Cookie 还是 WAF 拦了 WebView UA，
 * 只能靠「同一份 UA 去掉 / 不去掉 `; wv)`」的对照实验区分。所以这个函数必须
 * **精确只动那一段**——多删一个字符就会把 UA 改坏，少删就等于没做实验而结论仍被采信。
 */
class UserAgentPolicyTest {

    /** 真机 WebView 默认 UA 的形态（Android + wv 标记）。 */
    private val defaultUa =
        "Mozilla/5.0 (Linux; Android 15; Pixel 8 Build/AP4A.250105.002; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.135 Mobile Safari/537.36"

    @Test
    @DisplayName("只移除 ; wv) 这一段，其余字符逐个保留")
    fun stripsOnlyTheMarker() {
        val stripped = UserAgentPolicy.stripWebViewMarker(defaultUa)
        assertFalse(stripped.contains("; wv)"), stripped)
        // 收尾括号必须还在：它是 Build 段的闭合括号，删掉会让 UA 结构破损
        assertTrue(stripped.contains("Build/AP4A.250105.002)"), stripped)
        assertEquals(
            defaultUa.replace("; wv)", ")"),
            stripped,
        )
        // 其余部分逐字未变
        assertTrue(stripped.contains("Chrome/131.0.6778.135 Mobile Safari/537.36"), stripped)
        assertTrue(stripped.startsWith("Mozilla/5.0 (Linux; Android 15; Pixel 8"), stripped)
    }

    @Test
    @DisplayName("幂等：重复处理不再变化（apply 可能被调用多次）")
    fun isIdempotent() {
        val once = UserAgentPolicy.stripWebViewMarker(defaultUa)
        assertEquals(once, UserAgentPolicy.stripWebViewMarker(once))
        assertEquals(once, UserAgentPolicy.stripWebViewMarker(UserAgentPolicy.stripWebViewMarker(once)))
    }

    @Test
    @DisplayName("没有标记的 UA 原样返回，绝不按子串乱删")
    fun leavesPlainUaUntouched() {
        val plain = "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36"
        assertEquals(plain, UserAgentPolicy.stripWebViewMarker(plain))
        // 只是「含有 wv 这两个字母」不算标记
        val tricky = "Mozilla/5.0 (Linux; Android 15; swview Build/X) Safari"
        assertEquals(tricky, UserAgentPolicy.stripWebViewMarker(tricky))
    }

    @Test
    @DisplayName("空 UA 返回空串：调用方据此决定不写 userAgentString")
    fun emptyStaysEmpty() {
        assertEquals("", UserAgentPolicy.stripWebViewMarker(null))
        assertEquals("", UserAgentPolicy.stripWebViewMarker(""))
        // 写成空 UA 比不改更糟（部分 WAF 直接 400），所以空输入必须能被识别出来
        assertEquals("", UserAgentPolicy.effectiveUserAgent(null, removeMarker = true))
        assertEquals("", UserAgentPolicy.effectiveUserAgent("", removeMarker = false))
    }

    @Test
    @DisplayName("开关为 false 时原样返回，用于真机 A/B 对照")
    fun switchOffKeepsOriginal() {
        assertEquals(defaultUa, UserAgentPolicy.effectiveUserAgent(defaultUa, removeMarker = false))
        assertEquals(
            UserAgentPolicy.stripWebViewMarker(defaultUa),
            UserAgentPolicy.effectiveUserAgent(defaultUa, removeMarker = true),
        )
    }

    @Test
    @DisplayName("hasStrippedMarker 能区分「真的去掉了」与「本来就没有」")
    fun detectsStrippedState() {
        assertTrue(UserAgentPolicy.hasStrippedMarker(UserAgentPolicy.stripWebViewMarker(defaultUa)))
        assertFalse(UserAgentPolicy.hasStrippedMarker(defaultUa))
        // 空串不是「已去掉」：那条路径根本不该写 UA
        assertFalse(UserAgentPolicy.hasStrippedMarker(""))
        assertFalse(UserAgentPolicy.hasStrippedMarker(null))
    }

    @Test
    @DisplayName("来回切开关永远返回原始 UA：切回「保留 ; wv)」不会静默失效")
    fun pristineSurvivesToggling() {
        // 第一次：没有缓存，基准就是当前值
        val pristine = UserAgentPolicy.pristineOf(defaultUa, null)
        assertEquals(defaultUa, pristine)
        // 第二次：设置里已经是「去掉标记」的值，但基准必须还是原始那份
        val stripped = UserAgentPolicy.stripWebViewMarker(pristine)
        assertEquals(defaultUa, UserAgentPolicy.pristineOf(stripped, pristine))
        // 切回「保留」时拿到的必须是逐字相同的原 UA（A/B 对照的全部意义就在这里）
        assertEquals(defaultUa, UserAgentPolicy.effectiveUserAgent(pristine, removeMarker = false))
        // 红证明：若每次都拿当前值当基准，切回就变成了「已经去掉标记的那份」
        assertFalse(
            UserAgentPolicy.pristineOf(stripped, null).contains("; wv)"),
            "这正是要防的静默失效：基准被当前值污染",
        )
    }

    @Test
    @DisplayName("标记出现多次时每一处都去掉（不留半口气）")
    fun stripsEveryOccurrence() {
        val doubled = "A (X; wv) B (Y; wv) C"
        assertEquals("A (X) B (Y) C", UserAgentPolicy.stripWebViewMarker(doubled))
    }
}
