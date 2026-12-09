package edu.swun.aci.app.web

import edu.swun.aci.signer.session.CampusSite
import edu.swun.aci.signer.session.SiteReadiness
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CampusSsoBridgeTest {

    @Test
    fun `ensureJwxtSession bridges CASTGC into jwxt JSESSIONID`() = runBlocking {
        val cookieStore = linkedMapOf(
            CampusSsoBridge.CAS_COOKIE_URL to ("CASTGC=" + "TGT-TEST-123"),
        )
        val bridge = CampusSsoBridge(
            cookieProvider = { url -> cookieStore[url] },
            cookieSetter = { url, cookie ->
                val prev = cookieStore[url].orEmpty()
                cookieStore[url] = if (prev.isBlank()) cookie else "$prev; $cookie"
            },
            httpExecutor = { step ->
                when {
                    step.url.startsWith("https://authserver.swun.edu.cn/authserver/login") ->
                        CampusSsoBridge.HttpResult(
                            statusCode = 302,
                            location = "https://jwxt.swun.edu.cn/sso/jziotlogin?ticket=ST-JWXT-1",
                        )
                    step.url.startsWith("https://jwxt.swun.edu.cn/sso/jziotlogin") ->
                        CampusSsoBridge.HttpResult(
                            statusCode = 302,
                            location = "https://jwxt.swun.edu.cn/jwglxt/xtgl/index_initMenu.html",
                            setCookies = listOf("JSESSIONID=" + "JWXT-BRIDGED-OK; Path=/jwglxt; HttpOnly"),
                        )
                    else -> CampusSsoBridge.HttpResult(statusCode = 200, body = "ok")
                }
            },
        )

        val session = JwxtCampusSession(
            cookieProvider = { url -> cookieStore[url] },
            ssoBridge = { forceRefresh -> bridge.ensureJwxtSession(forceRefresh) },
        )
        val readiness = session.ensure(CampusSite.JWXT)
        assertEquals(SiteReadiness.Ready, readiness)
        assertTrue(cookieStore[CampusSsoBridge.JWXT_COOKIE_URL].orEmpty().contains("JWXT-BRIDGED-OK"))
    }

    @Test
    fun `ensureNativeGatewayToken exchanges mobile_code for appToken`() = runBlocking {
        val cookieStore = linkedMapOf(
            "https://authserver.swun.edu.cn/authserver/login" to ("CASTGC=" + "TGT-TEST-456"),
        )
        var savedToken: String? = null
        var seenFormBody: String? = null
        val bridge = CampusSsoBridge(
            cookieProvider = { url -> cookieStore[url] },
            tokenProvider = { savedToken },
            tokenSaver = { savedToken = it },
            httpExecutor = { step ->
                when {
                    step.url.startsWith("https://authserver.swun.edu.cn/authserver/mobile/auth") ->
                        CampusSsoBridge.HttpResult(
                            statusCode = 302,
                            location = "https://authserver.swun.edu.cn/authserver/login?service=callback&login_type=mobileLogin",
                        )
                    step.url.startsWith("https://authserver.swun.edu.cn/authserver/login") ->
                        CampusSsoBridge.HttpResult(
                            statusCode = 302,
                            location = "https://authserver.swun.edu.cn/authserver/mobile/callback?appId=953598782195335168&ticket=ST-99",
                        )
                    step.url.startsWith("https://authserver.swun.edu.cn/authserver/mobile/callback") ->
                        CampusSsoBridge.HttpResult(
                            statusCode = 302,
                            location = "https://authserver.swun.edu.cn/authserver/mobile/default.html#mobile_code=MC-NATIVE-99",
                        )
                    step.url == CampusSsoBridge.NATIVE_LOGIN_URL -> {
                        seenFormBody = step.body
                        CampusSsoBridge.HttpResult(
                            statusCode = 200,
                            body = """{"errorCode":"0","mobileToken":"MOBILE-ONLY","appToken":"NATIVE-TOKEN-777"}""",
                        )
                    }
                    else -> CampusSsoBridge.HttpResult(statusCode = 404)
                }
            },
            nowMillis = { 1_700_000_000_000L },
        )

        val session = NativeGatewayCampusSession(
            tokenProvider = { savedToken },
            ssoBridge = { forceRefresh -> bridge.ensureNativeGatewayToken(forceRefresh) },
        )
        val readiness = session.ensure(CampusSite.NATIVE_GATEWAY)
        assertEquals(SiteReadiness.Ready, readiness)
        assertEquals("mobileCode=MC-NATIVE-99", seenFormBody)
        assertEquals("NATIVE-TOKEN-777", savedToken)
    }

    @Test
    fun `expired jwxt credential is cleared and rebuilt by forced re-bridge`() = runBlocking {
        val cookieStore = linkedMapOf(
            CampusSsoBridge.CAS_COOKIE_URL to ("CASTGC=" + "TGT-TEST-789"),
            CampusSsoBridge.JWXT_COOKIE_URL to ("JSESSIONID=" + "STALE-TOKEN-0001"),
        )
        var httpCalls = 0
        val bridge = CampusSsoBridge(
            cookieProvider = { url -> cookieStore[url] },
            cookieSetter = { url, cookie ->
                val prev = cookieStore[url].orEmpty()
                cookieStore[url] = if (prev.isBlank()) cookie else "$prev; $cookie"
            },
            httpExecutor = { step ->
                httpCalls++
                when {
                    step.url.startsWith("https://authserver.swun.edu.cn/authserver/login") ->
                        CampusSsoBridge.HttpResult(
                            statusCode = 302,
                            location = "https://jwxt.swun.edu.cn/sso/jziotlogin?ticket=ST-JWXT-2",
                        )
                    step.url.startsWith("https://jwxt.swun.edu.cn/sso/jziotlogin") ->
                        CampusSsoBridge.HttpResult(
                            statusCode = 302,
                            location = "https://jwxt.swun.edu.cn/jwglxt/xtgl/index_initMenu.html",
                            setCookies = listOf("JSESSIONID=" + "FRESH-TOKEN-0002; Path=/jwglxt; HttpOnly"),
                        )
                    else -> CampusSsoBridge.HttpResult(statusCode = 200, body = "ok")
                }
            },
        )

        var clearCalls = 0
        val session = JwxtCampusSession(
            cookieProvider = { url -> cookieStore[url] },
            ssoBridge = { forceRefresh -> bridge.ensureJwxtSession(forceRefresh) },
            cookieClearer = {
                clearCalls++
                cookieStore.remove(CampusSsoBridge.JWXT_COOKIE_URL)
            },
        )

        // 凭据还在时 ensure 直接 Ready，不触发桥接。
        assertEquals(SiteReadiness.Ready, session.ensure(CampusSite.JWXT))
        assertEquals(0, httpCalls)

        // 模拟 call() 收到 SessionExpired：清掉过期凭据。
        session.clearSession()
        assertEquals(1, clearCalls)
        assertFalse(cookieStore[CampusSsoBridge.JWXT_COOKIE_URL].orEmpty().contains("STALE-TOKEN-0001"))

        // 再 ensure 时凭据已空，桥重新换到一份新 JSESSIONID。
        assertEquals(SiteReadiness.Ready, session.ensure(CampusSite.JWXT))
        assertFalse(cookieStore[CampusSsoBridge.JWXT_COOKIE_URL].orEmpty().contains("STALE-TOKEN-0001"))
        assertTrue(cookieStore[CampusSsoBridge.JWXT_COOKIE_URL].orEmpty().contains("FRESH-TOKEN-0002"))

        // forceRefresh=true 即使凭据存在也重新走一遍网络换取。
        val callsBefore = httpCalls
        assertTrue(bridge.ensureJwxtSession(forceRefresh = true))
        assertTrue(httpCalls > callsBefore)
    }

    @Test
    fun `expired native token is cleared and rebuilt by forced re-bridge`() = runBlocking {
        var savedToken: String? = "STALE-NATIVE-TOKEN1"
        var httpCalls = 0
        val bridge = CampusSsoBridge(
            cookieProvider = { url ->
                if (url == CampusSsoBridge.CAS_COOKIE_URL) "CASTGC=" + "TGT-TEST-790" else null
            },
            tokenProvider = { savedToken },
            tokenSaver = { savedToken = it },
            httpExecutor = { step ->
                httpCalls++
                when {
                    step.url.startsWith("https://authserver.swun.edu.cn/authserver/mobile/auth") ->
                        CampusSsoBridge.HttpResult(
                            statusCode = 302,
                            location = "https://authserver.swun.edu.cn/authserver/mobile/default.html#mobile_code=MC-100",
                        )
                    step.url == CampusSsoBridge.NATIVE_LOGIN_URL ->
                        CampusSsoBridge.HttpResult(
                            statusCode = 200,
                            body = """{"errorCode":"0","appToken":"FRESH-NATIVE-TOKEN2"}""",
                        )
                    else -> CampusSsoBridge.HttpResult(statusCode = 404)
                }
            },
            nowMillis = { 1_700_000_000_000L },
        )

        val session = NativeGatewayCampusSession(
            tokenProvider = { savedToken },
            ssoBridge = { forceRefresh -> bridge.ensureNativeGatewayToken(forceRefresh) },
            tokenClearer = { savedToken = null },
        )

        assertEquals(SiteReadiness.Ready, session.ensure(CampusSite.NATIVE_GATEWAY))
        assertEquals("STALE-NATIVE-TOKEN1", savedToken)

        session.clearSession()
        assertNull(savedToken)
        assertEquals(SiteReadiness.Ready, session.ensure(CampusSite.NATIVE_GATEWAY))
        assertEquals("FRESH-NATIVE-TOKEN2", savedToken)

        val callsBefore = httpCalls
        assertTrue(bridge.ensureNativeGatewayToken(forceRefresh = true))
        assertTrue(httpCalls > callsBefore)
    }

    @Test
    fun `missing CASTGC returns false cleanly without crashing`() = runBlocking {
        val bridge = CampusSsoBridge(
            cookieProvider = { null },
            tokenProvider = { null },
            httpExecutor = { error("should not make network call when CASTGC is absent") },
        )
        assertFalse(bridge.ensureJwxtSession())
        assertFalse(bridge.ensureNativeGatewayToken())
    }
}
