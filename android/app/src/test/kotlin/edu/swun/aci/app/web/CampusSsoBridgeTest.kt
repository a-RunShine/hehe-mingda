package edu.swun.aci.app.web

import edu.swun.aci.signer.session.CampusSite
import edu.swun.aci.signer.session.SiteReadiness
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
            ssoBridge = { bridge.ensureJwxtSession() },
        )
        val readiness = session.ensure(CampusSite.JWXT)
        assertEquals(SiteReadiness.Ready, readiness)
        assertTrue(cookieStore[CampusSsoBridge.JWXT_COOKIE_URL].orEmpty().contains("JWXT-BRIDGED-OK"))
    }

    @Test
    fun `ensureNativeGatewayToken exchanges CAS ticket for mobileToken`() = runBlocking {
        val cookieStore = linkedMapOf(
            CampusSsoBridge.CAS_COOKIE_URL to ("CASTGC=" + "TGT-TEST-456"),
        )
        var savedToken: String? = null
        val bridge = CampusSsoBridge(
            cookieProvider = { url -> cookieStore[url] },
            tokenProvider = { savedToken },
            tokenSaver = { savedToken = it },
            httpExecutor = { step ->
                when {
                    step.url.startsWith("https://authserver.swun.edu.cn/authserver/login") ->
                        CampusSsoBridge.HttpResult(
                            statusCode = 302,
                            location = "https://app.swun.edu.cn/wma/wma_login.html?ticket=ST-NATIVE-99",
                        )
                    step.url == CampusSsoBridge.NATIVE_LOGIN_URL ->
                        CampusSsoBridge.HttpResult(
                            statusCode = 200,
                            body = """{"code":0,"data":{"mobileToken":"NATIVE-TOKEN-777"}}""",
                        )
                    else -> CampusSsoBridge.HttpResult(statusCode = 404)
                }
            },
            nowMillis = { 1_700_000_000_000L },
        )

        val session = NativeGatewayCampusSession(
            tokenProvider = { savedToken },
            ssoBridge = { bridge.ensureNativeGatewayToken() },
        )
        val readiness = session.ensure(CampusSite.NATIVE_GATEWAY)
        assertEquals(SiteReadiness.Ready, readiness)
        assertEquals("NATIVE-TOKEN-777", savedToken)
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
