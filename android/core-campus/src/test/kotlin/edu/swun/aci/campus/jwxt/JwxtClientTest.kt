package edu.swun.aci.campus.jwxt

import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite
import edu.swun.aci.signer.session.HumanReason
import edu.swun.aci.signer.session.Method
import edu.swun.aci.signer.session.RequestBody
import edu.swun.aci.signer.session.SiteReadiness
import edu.swun.aci.signer.session.SiteRequest
import edu.swun.aci.signer.session.SiteResponse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class JwxtClientTest {

    private class FakeSession(
        private val readiness: SiteReadiness = SiteReadiness.Ready,
        private val response: SiteResponse = SiteResponse.Ok(200, null, null),
    ) : CampusSession {
        var lastRequest: SiteRequest? = null
        override suspend fun ensure(site: CampusSite): SiteReadiness = readiness
        override suspend fun call(site: CampusSite, request: SiteRequest): SiteResponse {
            lastRequest = request
            return response
        }
    }

    @Test
    fun `JwxtTermParams 换算三个学期码并拒绝非法格式`() {
        assertEquals(JwxtTermParams("2026", "3"), JwxtTermParams.fromTermId("2026-2027-1"))
        assertEquals(JwxtTermParams("2026", "12"), JwxtTermParams.fromTermId("2026-2027-2"))
        assertEquals(JwxtTermParams("2026", "16"), JwxtTermParams.fromTermId("2026-2027-3"))
        assertEquals(JwxtTermParams("2025", "3"), JwxtTermParams.fromTermId(" 2025-2026-1 "))
        assertNull(JwxtTermParams.fromTermId("2026-2027-4"))
        assertNull(JwxtTermParams.fromTermId("2026-2027"))
        assertNull(JwxtTermParams.fromTermId("abcd-efgh-1"))
        assertNull(JwxtTermParams.fromTermId(""))
    }

    @Test
    fun `queryForm 自动补齐分页参数且使用 POST 幂等请求`() = runBlocking {
        val payload = Json.parseToJsonElement("""{"items":[]}""").jsonObject
        val session = FakeSession(response = SiteResponse.Ok(200, payload, null))
        val client = JwxtClient(session)
        val result = assertInstanceOf(
            JwxtQueryResult.Ok::class.java,
            client.queryForm("/jwglxt/test", mapOf("xnm" to "2026", "xqm" to "3"), showCount = 100, currentPage = 2),
        )
        assertEquals(payload, result.json)
        val req = session.lastRequest!!
        assertEquals(Method.POST, req.method)
        assertEquals(true, req.idempotent)
        val form = req.body as RequestBody.Form
        assertEquals("2026", form.fields["xnm"])
        assertEquals("3", form.fields["xqm"])
        assertEquals("100", form.fields["queryModel.showCount"])
        assertEquals("2", form.fields["queryModel.currentPage"])
    }

    @Test
    fun `SiteResponse 六分支错误语义映射正确`() = runBlocking {
        val ok = JwxtClient(FakeSession(response = SiteResponse.Ok(200, null, null)))
            .queryForm("/p", emptyMap())
        assertInstanceOf(JwxtQueryResult.Ok::class.java, ok)

        val biz = JwxtClient(FakeSession(response = SiteResponse.BusinessError(500, "失败")))
            .queryForm("/p", emptyMap())
        assertInstanceOf(JwxtQueryResult.TransportFailed::class.java, biz)
        assertEquals("业务错误 500: 失败", (biz as JwxtQueryResult.TransportFailed).detail)

        val shield = JwxtClient(FakeSession(response = SiteResponse.ShieldBlocked("shield")))
            .queryForm("/p", emptyMap())
        assertInstanceOf(JwxtQueryResult.SessionExpired::class.java, shield)

        val expired = JwxtClient(FakeSession(response = SiteResponse.SessionExpired("exp")))
            .queryForm("/p", emptyMap())
        assertInstanceOf(JwxtQueryResult.SessionExpired::class.java, expired)

        val net = JwxtClient(FakeSession(response = SiteResponse.TransportFailed("net")))
            .queryForm("/p", emptyMap())
        assertInstanceOf(JwxtQueryResult.TransportFailed::class.java, net)

        val rejected = JwxtClient(FakeSession(response = SiteResponse.SignedRejected("rej")))
            .queryForm("/p", emptyMap())
        assertInstanceOf(JwxtQueryResult.TransportFailed::class.java, rejected)
    }

    @Test
    fun `SiteReadiness 未就绪时按原因分类映射`() = runBlocking {
        val broken = JwxtClient(
            FakeSession(readiness = SiteReadiness.NeedsHuman(HumanReason.PAGE_CONTRACT_BROKEN, "changed")),
        ).queryForm("/p", emptyMap())
        assertInstanceOf(JwxtQueryResult.TransportFailed::class.java, broken)

        val login = JwxtClient(
            FakeSession(readiness = SiteReadiness.NeedsHuman(HumanReason.NO_CREDENTIAL, "need login")),
        ).queryForm("/p", emptyMap())
        assertInstanceOf(JwxtQueryResult.SessionExpired::class.java, login)
    }
}
