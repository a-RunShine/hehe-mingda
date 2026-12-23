package edu.swun.aci.campus.scores

import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite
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

class ZhengfangScoreSourceTest {

    private class FakeSession(
        private val responses: (SiteRequest) -> SiteResponse,
    ) : CampusSession {
        val requests = mutableListOf<SiteRequest>()
        override suspend fun ensure(site: CampusSite): SiteReadiness = SiteReadiness.Ready
        override suspend fun call(site: CampusSite, request: SiteRequest): SiteResponse {
            requests.add(request)
            return responses(request)
        }
    }

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `全学期查询带空 xnm xqm 与分页参数并读取毕业要求`() = runBlocking {
        val session = FakeSession { request ->
            if (request.path.contains("cjcx_cxXsgrcj")) {
                SiteResponse.Ok(
                    200,
                    json(
                        """{"items":[{"kch":"A1","kcmc":"高数","kcxzmc":"专业必修课","xf":"4","cj":"88","xnmmc":"2024-2025","xqmmc":"1"}]}""",
                    ),
                    null,
                )
            } else {
                SiteResponse.Ok(200, json("""{"zdbyxf":"160.5"}"""), null)
            }
        }
        val source = ZhengfangScoreSource(session)
        val result = assertInstanceOf(CreditFetch.Ok::class.java, source.loadAll("2024"))
        assertEquals(1, result.courses.size)
        assertEquals(160.5, result.requirement.minTotalCredits)
        assertEquals(2, session.requests.size)

        val scoresForm = session.requests[0].body as RequestBody.Form
        assertEquals("", scoresForm.fields["xnm"])
        assertEquals("", scoresForm.fields["xqm"])
        assertEquals("500", scoresForm.fields["queryModel.showCount"])
        assertEquals("1", scoresForm.fields["queryModel.currentPage"])
        val planForm = session.requests[1].body as RequestBody.Form
        assertEquals("2024", planForm.fields["njdm_id"])
    }

    @Test
    fun `会话过期与传输失败不会被压成空数据`() = runBlocking {
        val expired = ZhengfangScoreSource(FakeSession { SiteResponse.SessionExpired("expired") })
        assertInstanceOf(CreditFetch.SessionExpired::class.java, expired.loadAll(null))

        val failed = ZhengfangScoreSource(FakeSession { SiteResponse.TransportFailed("net") })
        assertInstanceOf(CreditFetch.TransportFailed::class.java, failed.loadAll(null))

        val noData = ZhengfangScoreSource(FakeSession { SiteResponse.Ok(200, null, null) })
        assertInstanceOf(CreditFetch.NoData::class.java, noData.loadAll(null))
    }

    @Test
    fun `毕业要求读取失败不影响成绩`() = runBlocking {
        val session = FakeSession { request ->
            if (request.path.contains("cjcx_cxXsgrcj")) {
                SiteResponse.Ok(
                    200,
                    json("""{"items":[{"kch":"A1","kcmc":"高数","kcxzmc":"专业必修课","xf":"4","cj":"88"}]}"""),
                    null,
                )
            } else {
                SiteResponse.TransportFailed("plan down")
            }
        }
        val result = assertInstanceOf(CreditFetch.Ok::class.java, ZhengfangScoreSource(session).loadAll("2024"))
        assertEquals(1, result.courses.size)
        assertNull(result.requirement.minTotalCredits)
    }

    @Test
    fun `单学期优先正方_正方失败时回退网关`() = runBlocking {
        val term = ScoreTerm("2024-2025-1", "2024-2025 第1学期")
        val zf = FakeSession { request ->
            if (request.path.contains("cjcx_cxXsgrcj")) SiteResponse.TransportFailed("down")
            else SiteResponse.Ok(200, json("""{}"""), null)
        }
        val gateway = ScoreSource {
            ScoreFetch.Ok(true, listOf(ScoreCourse("网关课", "必修", 2.0, 90.0)))
        }
        val fallback = FallbackScoreSource(ZhengfangScoreSource(zf), gateway)
        val ok = assertInstanceOf(ScoreFetch.Ok::class.java, fallback.load(term))
        assertEquals("网关课", ok.courses.single().name)
    }

    @Test
    fun `单学期查询发送正方标准 xnm 与 xqm`() = runBlocking {
        val session = FakeSession {
            SiteResponse.Ok(
                200,
                json("""{"items":[{"kch":"A1","kcmc":"高数","kcxzmc":"专业必修课","xf":"4","cj":"88"}]}"""),
                null,
            )
        }
        val source = ZhengfangScoreSource(session)
        assertInstanceOf(CreditFetch.Ok::class.java, source.loadTerm(ScoreTerm("2026-2027-1", "2026-2027 第1学期")))
        val form = session.requests.single().body as RequestBody.Form
        assertEquals("2026", form.fields["xnm"])
        assertEquals("3", form.fields["xqm"])
    }

    @Test
    fun `汇总读区把空成绩映射为无数据_失败映射会话与网络`() {
        val empty = CreditSummaryReadout(object : CreditSource {
            override suspend fun loadAll(gradeYear: String?): CreditFetch = CreditFetch.Ok(emptyList())
        })
        runBlocking {
            val missing = empty.load(null)
            assertInstanceOf(edu.swun.aci.campus.Readout.Missing::class.java, missing)

            val session = CreditSummaryReadout(object : CreditSource {
                override suspend fun loadAll(gradeYear: String?): CreditFetch =
                    CreditFetch.SessionExpired("expired")
            })
            val failed = assertInstanceOf(
                edu.swun.aci.campus.Readout.Failed::class.java,
                session.load(null),
            )
            assertEquals(edu.swun.aci.campus.ReadoutReason.SESSION, failed.reason)
        }
    }
}
