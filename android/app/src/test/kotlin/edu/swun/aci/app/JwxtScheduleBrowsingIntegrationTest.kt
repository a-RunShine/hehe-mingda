package edu.swun.aci.app

import edu.swun.aci.app.data.BrowsingScheduleStore
import edu.swun.aci.app.data.BrowsingUiState
import edu.swun.aci.app.data.ScheduleBrowsingSource
import edu.swun.aci.app.data.ScheduleTermBrowser
import edu.swun.aci.app.data.SemesterCache
import edu.swun.aci.app.data.JwxtScheduleSource
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.ScheduleGridPlanner
import edu.swun.aci.signer.SemesterSchedule
import edu.swun.aci.signer.SemesterSync
import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite
import edu.swun.aci.signer.session.SiteReadiness
import edu.swun.aci.signer.session.SiteRequest
import edu.swun.aci.signer.session.SiteResponse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JwxtScheduleBrowsingIntegrationTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun futureTermFromAcademicContractReachesWeekGridWithoutReplacingAttendanceCache() = runBlocking {
        val activeTerm = "2026-2027-1"
        val futureTerm = "2026-2027-2"
        val historicTerm = "2025-2026-2"
        val root = temp.newFolder("academic-preview")
        val activeCache = SemesterCache(root)
        val dutySchedule = SemesterSchedule(listOf(CourseScheduleItem(
            kcm = "当前学期示例", skxq = 1, ksjc = "1", jsjc = "2", zcmc = "1-16周",
        )))
        activeCache.save(dutySchedule, activeTerm, 17, 1000L)
        val activeBefore = activeCache.load()!!

        val contract = Json.parseToJsonElement("""{"kbList":[
            {"kcmc":"示例通识课","jxb_id":"DEMO-1","kch":"DEMO-A","xnm":"2026","xqm":"12","xqj":"1","jcs":"3-4","jc":"3-4节","zcd":"1-16周","cdmc":"示例教室 A","xm":"教师甲"},
            {"kcmc":"示例实验课","jxb_id":"DEMO-2","kch":"DEMO-B","xnm":"2026","xqm":"12","xqj":"5","jcs":"2-6","jc":"2-6节","zcd":"1-8周","cdmc":"示例教室 B","xm":"教师乙"},
            {"kcmc":"示例实验课","jxb_id":"DEMO-2","kch":"DEMO-B","xnm":"2026","xqm":"12","xqj":"5","jcs":"1-8","jc":"1-8节","zcd":"9-11周,14-16周(双)","cdmc":"示例教室 C","xm":"教师丙"}
        ]}""").jsonObject
        val requests = mutableListOf<SiteRequest>()
        val fakeSession = object : CampusSession {
            override suspend fun ensure(site: CampusSite): SiteReadiness {
                assertEquals(CampusSite.JWXT, site)
                return SiteReadiness.Ready
            }
            override suspend fun call(site: CampusSite, request: SiteRequest): SiteResponse {
                assertEquals(CampusSite.JWXT, site)
                requests += request
                return SiteResponse.Ok(200, contract, null)
            }
        }
        val attendanceCalls = mutableListOf<String>()
        val historicSchedule = SemesterSchedule(listOf(CourseScheduleItem(
            kcm = "历史学期示例", skxq = 2, ksjc = "1", jsjc = "2", zcmc = "1-16周",
        )))
        val source = ScheduleBrowsingSource(
            activeTerm = { activeTerm },
            academic = JwxtScheduleSource(fakeSession)::load,
            attendance = { term, weeks ->
                attendanceCalls += term
                SemesterSync.Outcome(historicSchedule, weeks, 16, 0, 0)
            },
        )
        val store = BrowsingScheduleStore(root)
        val browser = ScheduleTermBrowser(
            store = store,
            fetchSemester = source::load,
            fetchTermIds = { listOf(activeTerm, historicTerm) },
            onActiveRefresh = { error("预览不应刷新当前学期") },
            nowEpochMillis = { 2000L },
        )

        browser.syncActiveTerm(activeTerm, "当前学期")
        browser.refreshCatalog("当前学期")
        assertTrue(browser.state.termChoices.any { it.id == futureTerm && !it.isActive })
        browser.selectTerm(futureTerm, 20, "当前学期")
        assertEquals(activeTerm, browser.state.activeTermId)
        assertEquals(futureTerm, browser.state.previewedTermId)
        assertEquals(1, requests.size)
        assertTrue(attendanceCalls.isEmpty())

        val preview = browser.state.loadedPreview!!
        assertEquals(3, preview.schedule.items().size)
        assertTrue(store.load(futureTerm)!!.fromAcademicSystem)
        val grid = ScheduleGridPlanner.plan(preview.schedule)

        for (week in listOf(1, 10, 14, 15)) {
            browser.setBrowsingWeek(week)
            val activeBlocks = grid.blocks(browser.state.browsingWeek).filter { it.active }
            val monday = activeBlocks.single { it.item.skxq == 1 }
            assertEquals("教师甲", monday.item.jsxm)
            assertEquals("示例教室 A", monday.item.jasmc)
            assertEquals(3, monday.startSection)
            assertEquals(4, monday.endSection)
            val friday = activeBlocks.filter { it.item.skxq == 5 }
            if (week == 15) {
                assertTrue("第15周不在混合单双周的有效周次内", friday.isEmpty())
            } else {
                val block = friday.single()
                assertEquals(if (week == 1) "教师乙" else "教师丙", block.item.jsxm)
                assertEquals(if (week == 1) "示例教室 B" else "示例教室 C", block.item.jasmc)
                assertEquals(if (week == 1) 2 else 1, block.startSection)
                assertEquals(if (week == 1) 6 else 8, block.endSection)
            }
        }
        assertEquals(activeBefore, activeCache.load())

        browser.selectTerm(historicTerm, 20, "当前学期")
        assertEquals(listOf(historicTerm), attendanceCalls)
        assertEquals(historicSchedule, browser.state.loadedPreview!!.schedule)
        assertFalse(store.load(historicTerm)!!.fromAcademicSystem)
        assertEquals(1, requests.size)
        browser.selectTerm(activeTerm, 20, "当前学期")
        assertEquals(BrowsingUiState.Idle, browser.state.browsing)
        assertEquals(activeTerm, browser.state.activeTermId)
        assertEquals(activeBefore, activeCache.load())
        assertEquals(1, requests.size)
    }
}
