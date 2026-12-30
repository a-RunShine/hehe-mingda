package edu.swun.aci.app

import edu.swun.aci.app.data.JwxtScheduleSource

import edu.swun.aci.signer.HealthState
import edu.swun.aci.signer.InsightEngine
import edu.swun.aci.signer.WeekResolver
import edu.swun.aci.signer.session.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class JwxtScheduleSourceTest {
    private class FakeSession(
        private val response: SiteResponse,
        private val readiness: SiteReadiness = SiteReadiness.Ready,
    ) : CampusSession {
        val requests = mutableListOf<SiteRequest>()
        override suspend fun ensure(site: CampusSite): SiteReadiness {
            assertEquals(CampusSite.JWXT, site)
            return readiness
        }
        override suspend fun call(site: CampusSite, request: SiteRequest): SiteResponse {
            assertEquals(CampusSite.JWXT, site)
            requests += request
            return response
        }
    }

    private fun jsonResponse(body: String) = SiteResponse.Ok(200, Json.parseToJsonElement(body).jsonObject, null)

    @Test
    fun `future term sends exact unpaged official request and preserves separate teaching periods`() = runBlocking {
        val response = jsonResponse("""{"kbList":[
            {"kcmc":"示例课程","jxb_id":"synthetic-a","kch":"COURSE-A","xnm":"2026","xqm":"12","xqj":"5","jcs":"1-8","zcd":"9-11周,14-16周(双)","cdmc":"Room A","xm":"Teacher A"},
            {"kcmc":"示例课程","jxb_id":"synthetic-a","kch":"COURSE-A","xnm":"2026","xqm":"12","xqj":"5","jcs":"2-6","zcd":"1-8周","cdmc":"Room A","xm":"Teacher B"},
            {"kcmc":"示例课程","jxb_id":"synthetic-a","kch":"COURSE-A","xnm":"2026","xqm":"12","xqj":"3","jcs":"1-2","zcd":"1-16周","cdmc":"Room B","xm":"Teacher B"}
        ]}""")
        val session = FakeSession(response)
        val result = JwxtScheduleSource(session).load("2026-2027-2", 20)
        val req = session.requests.single()
        assertEquals("/jwglxt/kbcx/xskbcx_cxXsgrkb.html?gnmkdm=N2151", req.path)
        assertEquals(Method.POST, req.method)
        assertTrue(req.idempotent)
        assertEquals(mapOf("xnm" to "2026", "xqm" to "12", "kzlx" to "ck", "xsdm" to "", "kclbdm" to ""), (req.body as RequestBody.Form).fields)
        assertEquals(3, result.courseCount)
        val blocks = result.schedule.items()
        val fridayLate = blocks.single { it.skxq == 5 && it.ksjc == "1" }
        assertEquals(setOf(9,10,11,14,16), WeekResolver.resolve(fridayLate).weeks)
        assertEquals("Teacher A", fridayLate.jsxm)
        assertEquals("08:30", fridayLate.kssj)
        assertEquals("17:30", fridayLate.jssj)
        assertEquals("2", InsightEngine.weekCourses(result.schedule, 1).single { it.skxq == 5 }.ksjc)
        assertEquals(0, result.failedWeeks)
    }

    @Test
    fun `explicit empty list is empty but wrong term or broken payload is failure`() = runBlocking {
        val empty = JwxtScheduleSource(FakeSession(jsonResponse("""{"kbList":[]}"""))).load("2026-2027-2",20)
        assertEquals(0, empty.failedWeeks)
        assertEquals(0, empty.courseCount)
        for (body in listOf("""{}""", """{"success":false,"kbList":[]}""", """{"kbList":[{"kcmc":"Broken"}]}""",
            """{"kbList":[{"kcmc":"Wrong term","xnm":"2026","xqm":"3","xqj":"2","jcs":"1-2","zcd":"1-16周"}]}""")) {
            val failure = JwxtScheduleSource(FakeSession(jsonResponse(body))).load("2026-2027-2",20)
            assertEquals(20, failure.failedWeeks)
            assertEquals(0, failure.courseCount)
            assertEquals(HealthState.API_ERROR, failure.weekFailures.first().state)
        }
    }

    @Test
    fun `expired session returns failure without pretending unpublished or making a request`() = runBlocking {
        val session = FakeSession(SiteResponse.Ok(200,null,null), SiteReadiness.NeedsHuman(HumanReason.SESSION_EXPIRED,"expired"))
        val result = JwxtScheduleSource(session).load("2026-2027-2",20)
        assertEquals(20, result.failedWeeks)
        assertEquals(HealthState.SESSION_EXPIRED,result.weekFailures.first().state)
        assertTrue(session.requests.isEmpty())
    }
}
