package edu.swun.aci.signer.session

import edu.swun.aci.signer.AuthSessionCookies
import edu.swun.aci.signer.CookieClearOutcome
import edu.swun.aci.signer.JwcUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** 分域 Cookie 白名单：清 A 不碰 B，也永远不碰瑞数通行证。 */
class SiteCookiePolicyTest {

    private val ktkqHost = "ktkq.swun.edu.cn"
    private val gyglxtHost = "gyglxt.swun.edu.cn"
    private val authHost = "authserver.swun.edu.cn"

    /**
     * 瑞数通行证在测试里的占位名刻意选成课堂白名单里的 `JSESSIONID`。
     *
     * 这不是臆测真实名字，而是把最坏情况固定下来：另一套部署的通行证完全可能和
     * 课堂的某个业务 Cookie 同名。只要有人图省事把课堂的 6 个名字套到 gyglxt 上，
     * 这条用 `JSESSIONID` 模拟的通行证就会被清掉 —— 红证明因此会失败。
     */
    private val rushiCookieName = "JSESSIONID"

    @Test
    @DisplayName("清 gyglxt 不碰课堂的认证 Cookie，也不碰 gyglxt 的瑞数通行证")
    fun clearingGyglxtLeavesOtherSitesAndRushiAlone() {
        val jar = freshJar()

        val outcome = SiteCookieCleaner.clear(SiteCookiePolicy.GYGLXT, jar)

        assertEquals(CookieClearOutcome.Clean, outcome)
        assertDomainIsolation(jar)
    }

    @Test
    @DisplayName("清课堂不碰 gyglxt 的认证 Cookie 与瑞数通行证")
    fun clearingKtkqLeavesGyglxtAlone() {
        val jar = freshJar()

        val outcome = SiteCookieCleaner.clear(SiteCookiePolicy.KTKQ, jar)

        assertEquals(CookieClearOutcome.Clean, outcome)
        assertTrue(jar.has(gyglxtHost, "CASTGC"), "课堂清理不得碰 gyglxt 的认证 Cookie")
        assertTrue(jar.has(gyglxtHost, rushiCookieName), "课堂清理不得碰 gyglxt 的瑞数通行证")
    }

    @Test
    @DisplayName("红证明（删除形态）：删掉 gyglxt 白名单，跨站点清理断言会变红")
    fun deletingGyglxtWhitelistTurnsIsolationRed() {
        val broken = SiteCookiePolicy.GYGLXT.copy(authCookieNames = emptySet())
        val jar = freshJar()

        SiteCookieCleaner.clear(broken, jar)

        val failure = assertThrows<AssertionError> { assertDomainIsolation(jar) }
        assertTrue(
            failure.message.orEmpty().contains("认证"),
            "坏样本应在「gyglxt 认证 Cookie 已被清」处变红：${failure.message}",
        )
    }

    @Test
    @DisplayName("红证明（绕过形态）：用课堂 6 个 Cookie 名顶替，瑞数通行证断言会变红")
    fun substitutingClassroomNamesTurnsRushiRed() {
        val broken = SiteCookiePolicy.GYGLXT.copy(
            authCookieNames = AuthSessionCookies.NAMES.toSet(),
        )
        val jar = freshJar()

        SiteCookieCleaner.clear(broken, jar)

        val failure = assertThrows<AssertionError> { assertDomainIsolation(jar) }
        assertTrue(
            failure.message.orEmpty().contains("瑞数"),
            "坏样本应在「gyglxt 的瑞数 Cookie 未被清」处变红：${failure.message}",
        )
    }

    @Test
    @DisplayName("清理动作是同名立刻过期：1970 固定时刻，且不携带任何 Cookie 值")
    fun expiryHeadersContainNoValues() {
        val expiry = SiteCookiePolicy.expiries(
            SiteCookiePolicy.GYGLXT,
            setOf("CASTGC"),
        ).first()

        assertEquals("CASTGC", expiry.name)
        val header = expiry.headerValue()
        assertTrue(
            header.startsWith("CASTGC=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT"),
            header,
        )
        assertFalse(header.contains("gyglxt-sso"), "过期头不得携带原 Cookie 值：$header")
    }

    @Test
    @DisplayName("每个站点只登记自己的名字，白名单永远不含任意形式的通配")
    fun whitelistsAreExplicitAndDisjointPerHost() {
        for (site in CampusSite.entries) {
            val scope = SiteCookiePolicy.forSite(site)
            assertEquals(site, scope.site)
            assertTrue(
                scope.authCookieNames.none { it.contains("*") || it.isBlank() },
                "${site} 的白名单出现通配或空名：${scope.authCookieNames}",
            )
            assertTrue(
                scope.clearTargetUrls.isNotEmpty(),
                "${site} 没有清理入口，清理永远清不到东西",
            )
        }
        assertTrue(
            SiteCookiePolicy.GYGLXT.authCookieNames != AuthSessionCookies.NAMES.toSet(),
            "gyglxt 不能复用课堂的 6 个名字",
        )
    }

    private fun assertDomainIsolation(jar: FakeJar) {
        assertTrue(!jar.has(gyglxtHost, "CASTGC"), "gyglxt 认证 Cookie 已被清")
        assertTrue(jar.has(gyglxtHost, rushiCookieName), "gyglxt 的瑞数 Cookie 未被清")
        assertTrue(jar.has(ktkqHost, "Authorization"), "清 gyglxt 不得碰课堂的认证 Cookie")
        assertTrue(jar.has(authHost, "Authorization"), "清 gyglxt 不得碰 authserver 上的课堂 Cookie")
    }

    private fun freshJar(): FakeJar = FakeJar(
        mutableListOf(
            FakeJar.Cookie(ktkqHost, "Authorization", "ktkq-auth"),
            FakeJar.Cookie(authHost, "Authorization", "auth-auth"),
            FakeJar.Cookie(gyglxtHost, "CASTGC", "gyglxt-sso"),
            FakeJar.Cookie(gyglxtHost, rushiCookieName, "rushi-pass"),
        ),
    )

    private class FakeJar(val cookies: MutableList<Cookie>) : SiteCookieJar {

        data class Cookie(val host: String, val name: String, val value: String)

        override fun namesAt(url: String): Set<String> {
            val host = JwcUrl.hostOf(url) ?: return emptySet()
            return cookies.filter { it.host == host }.map { it.name }.toSet()
        }

        override fun expire(expiry: CookieExpiry) {
            val host = JwcUrl.hostOf(expiry.url) ?: return
            cookies.removeAll { it.host == host && it.name == expiry.name }
        }

        override fun flush() = Unit

        fun has(host: String, name: String): Boolean =
            cookies.any { it.host == host && it.name == name }
    }
}
