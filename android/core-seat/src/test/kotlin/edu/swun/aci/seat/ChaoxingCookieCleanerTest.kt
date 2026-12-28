package edu.swun.aci.seat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChaoxingCookieCleanerTest {

    private class FakeJar(initial: Map<String, String>) : ChaoxingCookieJar {
        val headers = initial.toMutableMap()
        val expired = mutableListOf<ChaoxingCookieExpiry>()
        var flushed = false
        /** 模拟某些 ROM 上过期头没生效。 */
        var ignoreExpiry = false

        override fun cookieHeader(url: String): String? = headers[url]

        override fun expire(expiry: ChaoxingCookieExpiry) {
            expired += expiry
            if (ignoreExpiry) return
            // 去掉对应 URL 上该名字的 Cookie
            val current = headers[expiry.url] ?: return
            val kept = current.split(';').map { it.trim() }.filter { part ->
                part.substringBefore('=').trim() != expiry.name
            }
            headers[expiry.url] = kept.joinToString("; ")
        }

        override fun flush() {
            flushed = true
        }
    }

    @Test
    fun `只清理超星白名单内的Cookie_不碰校园会话`() {
        val jar = FakeJar(
            mapOf(
                "https://office.chaoxing.com/" to "UID=secret; cx_p_token=abc; CASTGC=campus; happyVoyage=gate",
                "https://passport2.chaoxing.com/" to "JSESSIONID=passport",
                "https://authserver.swun.edu.cn/" to "CASTGC=campus",
            ),
        )
        val outcome = ChaoxingCookieCleaner.clear(jar)
        assertEquals(ChaoxingClearOutcome.Clean, outcome)
        assertTrue(jar.flushed)
        assertEquals(setOf("UID", "cx_p_token", "JSESSIONID"), jar.expired.map { it.name }.toSet())
        assertTrue(jar.expired.all { it.url.contains("chaoxing.com") })
        // 校园 CAS Cookie 原样保留
        assertEquals("CASTGC=campus", jar.headers["https://authserver.swun.edu.cn/"])
        // 非白名单的超星 Cookie 也保留
        assertTrue(jar.headers["https://office.chaoxing.com/"]!!.contains("happyVoyage=gate"))
        assertTrue(jar.headers["https://office.chaoxing.com/"]!!.contains("CASTGC=campus"))
    }

    @Test
    fun `清理后仍有残留时明确报残留而不是假装成功`() {
        val jar = FakeJar(
            mapOf("https://office.chaoxing.com/" to "UID=secret; cx_p_token=abc"),
        ).apply { ignoreExpiry = true }
        val outcome = ChaoxingCookieCleaner.clear(jar)
        val residual = outcome as ChaoxingClearOutcome.Residual
        assertEquals(setOf("UID", "cx_p_token"), residual.names)
    }

    @Test
    fun `平台层抛错返回失败原因`() {
        val jar = object : ChaoxingCookieJar {
            override fun cookieHeader(url: String): String? = throw IllegalStateException("boom")
            override fun expire(expiry: ChaoxingCookieExpiry) = Unit
            override fun flush() = Unit
        }
        val outcome = ChaoxingCookieCleaner.clear(jar)
        assertEquals(ChaoxingClearOutcome.Failed("IllegalStateException"), outcome)
    }

    @Test
    fun `没有任何Cookie时清理是干净的空操作`() {
        val jar = FakeJar(emptyMap())
        assertEquals(ChaoxingClearOutcome.Clean, ChaoxingCookieCleaner.clear(jar))
        assertTrue(jar.expired.isEmpty())
        assertFalse(ChaoxingCookieCleaner.hasAnyCookie(jar))
    }

    @Test
    fun `存在超星Cookie时粗判为有会话候选`() {
        val jar = FakeJar(mapOf("https://office.chaoxing.com/" to "UID=secret"))
        assertTrue(ChaoxingCookieCleaner.hasAnyCookie(jar))
    }
}
