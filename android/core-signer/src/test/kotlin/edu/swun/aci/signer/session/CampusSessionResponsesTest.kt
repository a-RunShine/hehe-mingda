package edu.swun.aci.signer.session

import edu.swun.aci.signer.CredentialLoad
import edu.swun.aci.signer.ReloginResult
import edu.swun.aci.signer.StoredCredential
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** 六类返回值语义，以及「预期失败返回、不抛异常」。 */
class CampusSessionResponsesTest {

    @Test
    @DisplayName("Ok：原样带出 status / json / raw")
    fun okCarriesPayload() = runBlocking {
        val json = JsonObject(mapOf("code" to JsonPrimitive(0)))
        val driver = ScriptedSiteDriver()
        driver.executeReturns(SiteResponse.Ok(status = 200, json = json, raw = """{"code":0}"""))

        val response = DefaultCampusSession({ driver })
            .call(CampusSite.KTKQ, SiteRequest(path = "/ok"))

        assertEquals(SiteResponse.Ok(200, json, """{"code":0}"""), response)
    }

    @Test
    @DisplayName("BusinessError：HTTP 成功但业务 code != 0，原样返回")
    fun businessErrorPassesThrough() = runBlocking {
        val driver = ScriptedSiteDriver()
        driver.executeReturns(SiteResponse.BusinessError(code = 4001, message = "not in window"))

        val response = DefaultCampusSession({ driver })
            .call(CampusSite.KTKQ, SiteRequest(path = "/biz/sign"))

        assertEquals(SiteResponse.BusinessError(4001, "not in window"), response)
    }

    @Test
    @DisplayName("ShieldBlocked：预热预算用尽后原样返回")
    fun shieldBlockedIsReturned() = runBlocking {
        val driver = ScriptedSiteDriver()
        repeat(3) { driver.executeReturns(SiteResponse.ShieldBlocked("blocked")) }
        repeat(2) { driver.warmUpReturns(SiteReadiness.NeedsHuman(HumanReason.SHIELD_BLOCKED, "still")) }

        val response = DefaultCampusSession({ driver })
            .call(CampusSite.KTKQ, SiteRequest(path = "/biz/probe"))

        assertTrue(response is SiteResponse.ShieldBlocked, "实际 $response")
    }

    @Test
    @DisplayName("SessionExpired：没有本机凭据时返回会话失效，不发登录表单")
    fun sessionExpiredWithoutCredential() = runBlocking {
        val driver = ScriptedSiteDriver()
        driver.executeReturns(SiteResponse.SessionExpired("expired"))

        val response = DefaultCampusSession({ driver })
            .call(CampusSite.KTKQ, SiteRequest(path = "/biz/user/info"))

        assertTrue(response is SiteResponse.SessionExpired, "实际 $response")
        assertEquals(0, driver.reloginCalls.size)
    }

    @Test
    @DisplayName("TransportFailed：原样返回，不重试（写操作尤其如此）")
    fun transportFailedDoesNotRetryNonIdempotentWrite() = runBlocking {
        val driver = ScriptedSiteDriver()
        driver.executeReturns(SiteResponse.TransportFailed("timeout"))

        val response = DefaultCampusSession({ driver }).call(
            CampusSite.GYGLXT,
            SiteRequest(
                path = "/clockIn/submit",
                method = Method.POST,
                body = RequestBody.Form(mapOf("type" to "gcj02")),
                idempotent = false,
            ),
        )

        assertEquals(SiteResponse.TransportFailed("timeout"), response)
        assertEquals(1, driver.executeCalls.size, "写请求传输失败绝不重试")
    }

    @Test
    @DisplayName("SignedRejected：原样返回，不触发登录或预热")
    fun signedRejectedPassesThrough() = runBlocking {
        val driver = ScriptedSiteDriver()
        driver.executeReturns(SiteResponse.SignedRejected("bad sign"))

        val response = DefaultCampusSession({ driver }).call(
            CampusSite.NATIVE_GATEWAY,
            SiteRequest(path = "/api/bus", signing = Signing.MD5_UNSALTED),
        )

        assertEquals(SiteResponse.SignedRejected("bad sign"), response)
        assertEquals(0, driver.reloginCalls.size)
    }

    @Test
    @DisplayName("驱动抛异常：执行失败返回 TransportFailed；取消继续向上传播")
    fun driverExceptionsBecomeValues() = runBlocking {
        val driver = ScriptedSiteDriver()
        driver.executeThrows(IllegalStateException("bridge down"))

        val response = DefaultCampusSession({ driver })
            .call(CampusSite.JWXT, SiteRequest(path = "/api/empty-rooms"))

        assertTrue(response is SiteResponse.TransportFailed, "实际 $response")

        val cancelled = ScriptedSiteDriver()
        cancelled.executeThrows(CancellationException("stop"))
        assertThrows<CancellationException> {
            runBlocking {
                DefaultCampusSession({ cancelled })
                    .call(CampusSite.JWXT, SiteRequest(path = "/api/empty-rooms"))
            }
        }
        Unit
    }

    @Test
    @DisplayName("预热抛异常：ensure 返回 NeedsHuman，call 返回会话失效，不抛异常")
    fun warmUpExceptionBecomesReadiness() = runBlocking {
        val driver = ScriptedSiteDriver()
        // 第一次给 ensure，第二次给 call 内部的 ensure —— 两次都必须看到页面契约破裂。
        driver.warmUpThrows(IllegalStateException("page contract"))
        driver.warmUpThrows(IllegalStateException("page contract"))

        val session = DefaultCampusSession({ driver })
        val readiness = session.ensure(CampusSite.KTKQ)
        val response = session.call(CampusSite.KTKQ, SiteRequest(path = "/a"))

        assertTrue(readiness is SiteReadiness.NeedsHuman, "实际 $readiness")
        assertEquals(HumanReason.PAGE_CONTRACT_BROKEN, (readiness as SiteReadiness.NeedsHuman).reason)
        assertTrue(response is SiteResponse.SessionExpired, "实际 $response")
    }

    @Test
    @DisplayName("预热发现会话失效：call 会尝试 1 次自动重登再执行")
    fun expiredReadinessTriggersRelogin() = runBlocking {
        val driver = ScriptedSiteDriver()
        driver.warmUpReturns(SiteReadiness.NeedsHuman(HumanReason.SESSION_EXPIRED, "expired"))
        driver.executeReturns(SiteResponse.Ok(status = 200, json = null, raw = "{}"))
        val vault = object : SessionCredentials {
            override suspend fun load(): CredentialLoad =
                CredentialLoad.Present(StoredCredential("u", "p"))
        }

        val response = DefaultCampusSession({ driver }, vault)
            .call(CampusSite.KTKQ, SiteRequest(path = "/a"))

        assertTrue(response is SiteResponse.Ok, "实际 $response")
        assertEquals(1, driver.reloginCalls.size)
        assertEquals(1, driver.executeCalls.size)
    }
}
