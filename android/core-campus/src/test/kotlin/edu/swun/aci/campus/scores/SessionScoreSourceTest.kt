package edu.swun.aci.campus.scores

import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite
import edu.swun.aci.signer.session.HumanReason
import edu.swun.aci.signer.session.SiteReadiness
import edu.swun.aci.signer.session.SiteRequest
import edu.swun.aci.signer.session.SiteResponse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 成绩来源适配器：把 [CampusSession] 的六类返回值翻译成 [ScoreFetch]（#353）。
 *
 * 会话层只回答「认证与请求发生了什么」，成绩层只回答「这份数据能不能用、失败该
 * 验证还是重试」。两层不互相假定，所以这里用脚本化会话逐条对拍。
 */
class SessionScoreSourceTest {

    private val term = ScoreTerm("2026-2027-1", "2026-2027 第一学期")

    private class ScriptedSession(
        var readiness: SiteReadiness = SiteReadiness.Ready,
        var response: SiteResponse = SiteResponse.Ok(
            status = 200,
            json = Json.parseToJsonElement(
                """{"published":true,"items":[{"courseName":"高等数学 A","credit":5,"score":92}]}""",
            ) as JsonObject,
            raw = null,
        ),
    ) : CampusSession {
        var ensureCalls = 0
        var callCalls = 0
        var lastSite: CampusSite? = null
        var lastRequest: SiteRequest? = null

        override suspend fun ensure(site: CampusSite): SiteReadiness {
            ensureCalls++
            lastSite = site
            return readiness
        }

        override suspend fun call(site: CampusSite, request: SiteRequest): SiteResponse {
            callCalls++
            lastSite = site
            lastRequest = request
            return response
        }
    }

    private fun source(session: ScriptedSession) =
        SessionScoreSource(session = session, path = "/jwglxt/cjcx/cjcx_cxXsgrcj.html")

    @Test
    fun `正常响应解析成已公布课程并带上学期查询参数`() = runBlocking {
        val session = ScriptedSession()

        val fetch = source(session).load(term)

        val ok = assertInstanceOf(ScoreFetch.Ok::class.java, fetch)
        assertEquals(true, ok.published)
        assertEquals(ScoreCourse("高等数学 A", "", 5.0, 92.0), ok.courses.single())
        assertEquals(CampusSite.JWXT, session.lastSite)
        assertTrue(session.lastRequest!!.path.contains("xnxqdm=2026-2027-1"), session.lastRequest!!.path)
        assertTrue(session.lastRequest!!.idempotent)
    }

    @Test
    fun `响应没有 JSON 时是 NoData 而不是空成绩`() = runBlocking {
        val session = ScriptedSession(
            response = SiteResponse.Ok(status = 200, json = null, raw = "not json"),
        )

        assertInstanceOf(ScoreFetch.NoData::class.java, source(session).load(term))
    }

    @Test
    fun `会话失效与盾牌拦截都要求重新验证`() = runBlocking {
        for (response in listOf(
            SiteResponse.SessionExpired("会话失效"),
            SiteResponse.ShieldBlocked("瑞数拦截"),
        )) {
            val fetch = source(ScriptedSession(response = response)).load(term)
            assertInstanceOf(ScoreFetch.SessionExpired::class.java, fetch)
        }
    }

    @Test
    fun `网络失败_签名被拒与业务错误都归为可重试失败`() = runBlocking {
        for (response in listOf(
            SiteResponse.TransportFailed("连接超时"),
            SiteResponse.SignedRejected("签名被拒"),
            SiteResponse.BusinessError(code = 500, message = "服务暂不可用"),
        )) {
            val fetch = source(ScriptedSession(response = response)).load(term)
            assertInstanceOf(ScoreFetch.TransportFailed::class.java, fetch)
        }
    }

    @Test
    fun `站点未就绪时不再发起请求`() = runBlocking {
        val session = ScriptedSession(
            readiness = SiteReadiness.NeedsHuman(HumanReason.SESSION_EXPIRED, "过期"),
        )

        val fetch = source(session).load(term)

        assertInstanceOf(ScoreFetch.SessionExpired::class.java, fetch)
        assertEquals(0, session.callCalls)
        assertEquals(1, session.ensureCalls)
    }

    @Test
    fun `无凭据同样要求用户先处理而不是重试`() = runBlocking {
        val fetch = source(
            ScriptedSession(
                readiness = SiteReadiness.NeedsHuman(HumanReason.NO_CREDENTIAL, "还没保存账号"),
            ),
        ).load(term)

        assertInstanceOf(ScoreFetch.SessionExpired::class.java, fetch)
    }

    @Test
    fun `页面契约破裂按接口失败处理并保留原因`() = runBlocking {
        val fetch = source(
            ScriptedSession(
                readiness = SiteReadiness.NeedsHuman(HumanReason.PAGE_CONTRACT_BROKEN, "字段变了"),
            ),
        ).load(term)

        val failed = assertInstanceOf(ScoreFetch.TransportFailed::class.java, fetch)
        assertTrue(failed.detail.contains("PAGE_CONTRACT_BROKEN"), failed.detail)
    }
}
