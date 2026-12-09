package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 选择性清 Cookie 的执行计划 —— 评审 P0-2 的三处缺陷（枚举域、Path、Domain）的回归断言。
 *
 * 这些断言的价值在于「它们能在 JVM 上变红」：真机上清理失效的表现是**安静的成功**，
 * 没有任何一条日志会告诉你 `CASTGC` 还在。只有把组合表本身钉住，才有机会发现
 * 「清理语句少了一种 Path」。
 */
class SessionCookiePlanTest {

    @Test
    @DisplayName("枚举面必须覆盖教务（含 auth/biz）与 CAS 两个 host 的全部关键入口")
    fun enumerationCoversBothHosts() {
        assertEquals(6, SessionCookiePlan.ENUMERATION_URLS.size)
        for (url in listOf(
            "https://ktkq.swun.edu.cn/",
            "https://ktkq.swun.edu.cn/jwmobile/index",
            "https://ktkq.swun.edu.cn/jwmobile/auth/index",
            "https://ktkq.swun.edu.cn/jwmobile/biz/user/info",
            "https://authserver.swun.edu.cn/",
            "https://authserver.swun.edu.cn/authserver/login",
        )) {
            assertTrue(SessionCookiePlan.ENUMERATION_URLS.contains(url), "缺少枚举入口：$url")
        }
        // 红证明：只问教务入口时，CAS 侧的 cookie 永远看不到。
        val onlyJwc = SessionCookiePlan.ENUMERATION_URLS.filter { it.contains("authserver") }
        assertTrue(onlyJwc.isNotEmpty(), "枚举面里一个 CAS 入口都没有")
    }

    @Test
    @DisplayName("删除语句要覆盖 /、/jwmobile(/), /jwmobile/auth(/), /jwmobile/biz(/), /authserver(/)")
    fun clearCoversAllCommonPaths() {
        for (path in listOf(
            "/",
            "/jwmobile",
            "/jwmobile/",
            "/jwmobile/index",
            "/jwmobile/auth",
            "/jwmobile/auth/",
            "/jwmobile/biz",
            "/jwmobile/biz/",
            "/authserver",
            "/authserver/",
            "/authserver/login",
        )) {
            assertTrue(SessionCookiePlan.CLEAR_PATHS.contains(path), "缺少 Path：$path")
        }
    }

    @Test
    @DisplayName("删除语句要同时覆盖 host-only、.swun.edu.cn 与目标子域名 Domain 形态")
    fun clearCoversBothDomainScopes() {
        val scopes = SessionCookiePlan.DOMAIN_SCOPES
        assertTrue(scopes.contains(""), "缺少 host-only 形态")
        assertTrue(scopes.contains(".swun.edu.cn"), "缺少域级形态")
        assertEquals(
            listOf("", ".swun.edu.cn", "ktkq.swun.edu.cn"),
            SessionCookiePlan.domainScopesFor("https://ktkq.swun.edu.cn/"),
        )
        assertEquals(
            listOf("", ".swun.edu.cn", "authserver.swun.edu.cn"),
            SessionCookiePlan.domainScopesFor("https://authserver.swun.edu.cn/"),
        )
    }

    @Test
    @DisplayName("残留定位只含 cookie 名与域路径，绝不泄露 Cookie 值")
    fun residualLocationsAreRedacted() {
        val urls = listOf(
            "https://ktkq.swun.edu.cn/jwmobile/index",
            "https://authserver.swun.edu.cn/authserver/login",
        )
        val headers = listOf(
            "route=secret-route-val; Authorization=eyJ-secret; OTHER=1",
            null,
        )
        val locations = SessionCookiePlan.residualLocations(urls, headers, AuthSessionCookies.NAMES)
        assertEquals(
            listOf(
                "route@https://ktkq.swun.edu.cn/jwmobile/index",
                "Authorization@https://ktkq.swun.edu.cn/jwmobile/index",
            ),
            locations,
        )
        val joined = locations.joinToString(",")
        assertFalse(joined.contains("secret-route-val"))
        assertFalse(joined.contains("eyJ-secret"))
    }

    @Test
    @DisplayName("过期值是 Max-Age=0 + 1970 的 Expires（不能依赖系统时钟）")
    fun expiryValueShape() {
        val hostOnly = SessionCookiePlan.expiryCookieValue("CASTGC", "/authserver", "")
        assertEquals(
            "CASTGC=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/authserver",
            hostOnly,
        )
        assertFalse(hostOnly.contains("Domain="), "host-only 形态不该带 Domain 属性")
        val domainWide = SessionCookiePlan.expiryCookieValue("CASTGC", "/", ".swun.edu.cn")
        assertTrue(domainWide.contains("Domain=.swun.edu.cn"), domainWide)
        assertTrue(domainWide.contains("Path=/"), domainWide)
    }

    @Test
    @DisplayName("从 getCookie 头里解析名字（值可能是脏的，只要名字）")
    fun parseCookieNames() {
        val header = "Authorization=abc; JSESSIONID=1; route=2"
        assertEquals(setOf("Authorization", "JSESSIONID", "route"), SessionCookiePlan.cookieNames(header))
        assertEquals(emptySet<String>(), SessionCookiePlan.cookieNames(null))
        assertEquals(emptySet<String>(), SessionCookiePlan.cookieNames(""))
        // 没有 '=' 的垃圾片段不参与（否则会被当成一个名字）
        assertEquals(setOf("a"), SessionCookiePlan.cookieNames("a=1; garbage; =empty"))
    }

    @Test
    @DisplayName("回读验证：残留里包含白名单名字时必须报出来（这是唯一能阻止静默成功的地方）")
    fun residualDetection() {
        val names = AuthSessionCookies.NAMES
        // 清干净了
        assertEquals(
            emptySet<String>(),
            SessionCookiePlan.residualNames(listOf("OTHER=1; something=2", null), names),
        )
        // 三个还活着（旧实现会把这个当成功）：Authorization / JSESSIONID / CASTGC
        val residual = SessionCookiePlan.residualNames(
            listOf("Authorization=x; JSESSIONID=y", "CASTGC=z; OTHER=1"),
            names,
        )
        assertEquals(setOf("Authorization", "JSESSIONID", "CASTGC"), residual)
        // 非白名单名字（OTHER / 瑞数占位）绝不能被当成残留：否则会去清一个不该清的东西
        assertTrue("OTHER" !in residual)
    }

    @Test
    @DisplayName("清 localStorage.EM_TOKEN 前必须校验当前页在教务域（对齐 login.py 的 is_jwc_url）")
    fun localStoreOnlyOnJwcHost() {
        assertTrue(SessionCookiePlan.shouldClearLocalStorage(JwcUrl.JWC_MOBILE_ENTRY))
        assertFalse(
            SessionCookiePlan.shouldClearLocalStorage(
                "https://authserver.swun.edu.cn/authserver/login?service=https%3A%2F%2Fktkq.swun.edu.cn%2Fjwmobile%2Findex",
            ),
            "停在 CAS 页时不该清 EM_TOKEN：它属于另一个 origin",
        )
        assertFalse(SessionCookiePlan.shouldClearLocalStorage(null))
        assertFalse(SessionCookiePlan.shouldClearLocalStorage("about:blank"))
    }

    @Test
    @DisplayName("不在教务域或 EM_TOKEN 没删成时，Cookie 名单为空也必须是残留")
    fun emTokenMissIsResidualEvenWhenCookiesAreGone() {
        val offOrigin = SessionCookiePlan.finishClearOutcome(
            onJwcOrigin = false,
            localStorageCleared = false,
            cookieResidual = emptySet(),
            cookieLocations = emptyList(),
            originLabel = "about:blank",
        )
        assertTrue(offOrigin is CookieClearOutcome.Residual)
        val off = offOrigin as CookieClearOutcome.Residual
        assertTrue(AuthSessionCookies.LOCAL_STORAGE_EM_TOKEN in off.names)
        assertTrue(off.locations.any { it.contains("不在教务域") && it.contains("about:blank") })

        val notConfirmed = SessionCookiePlan.finishClearOutcome(
            onJwcOrigin = true,
            localStorageCleared = false,
            cookieResidual = emptySet(),
            cookieLocations = emptyList(),
            originLabel = "https://ktkq.swun.edu.cn",
        )
        assertTrue(notConfirmed is CookieClearOutcome.Residual)
        val missed = notConfirmed as CookieClearOutcome.Residual
        assertEquals(setOf(AuthSessionCookies.LOCAL_STORAGE_EM_TOKEN), missed.names)
        assertTrue(missed.locations.any { it.contains("removeItem未确认") })

        val clean = SessionCookiePlan.finishClearOutcome(
            onJwcOrigin = true,
            localStorageCleared = true,
            cookieResidual = emptySet(),
            cookieLocations = emptyList(),
            originLabel = "https://ktkq.swun.edu.cn",
        )
        assertTrue(clean is CookieClearOutcome.Clean)

        val merged = SessionCookiePlan.finishClearOutcome(
            onJwcOrigin = false,
            localStorageCleared = false,
            cookieResidual = setOf("CASTGC"),
            cookieLocations = listOf("CASTGC@https://authserver.swun.edu.cn/"),
            originLabel = "<empty>",
        ) as CookieClearOutcome.Residual
        assertEquals(setOf("CASTGC", AuthSessionCookies.LOCAL_STORAGE_EM_TOKEN), merged.names)
    }

    @Test
    @DisplayName("清理范围仍然严格是那 6 个名字（瑞数一个都不许动）")
    fun clearScopeStaysAtSix() {
        assertEquals(AuthSessionCookies.EXPECTED_SIZE, AuthSessionCookies.NAMES.size)
        for (name in AuthSessionCookies.NAMES) {
            assertTrue(SessionCookiePlan.expiryCookieValue(name, "/", "").startsWith(name + "="), name)
        }
    }
}
