package edu.swun.aci.app

import edu.swun.aci.app.data.BrowsingScheduleStore
import edu.swun.aci.app.data.BrowsingUiState
import edu.swun.aci.app.data.ScheduleTermBrowser
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.SemesterSchedule
import edu.swun.aci.signer.SemesterSync
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScheduleTermBrowserTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun course(name: String) = CourseScheduleItem(
        kcm = name,
        kbid = "KB-${name.hashCode()}",
        jxbid = "JXB-${name.hashCode()}",
        kssj = "08:30",
        jssj = "10:05",
        jasmc = "BX-202",
        skxq = 1,
        ksjc = "1",
        jsjc = "2",
        kch = "56050565",
        kxh = "01",
        zcmc = "1-16周",
        skzc = "1111111111111111",
        jxblx = "1",
        jsxm = "张三",
    )

    private fun outcome(courses: List<String>, weeksRequested: Int = 20): SemesterSync.Outcome {
        val theory = courses.map { course(it) }
        return SemesterSync.Outcome(
            schedule = SemesterSchedule(theorySchedule = theory),
            weeksRequested = weeksRequested,
            weeksWithData = if (theory.isEmpty()) 0 else 1,
            teacherFilled = 0,
            teacherFailed = 0,
            weekFailures = emptyList(),
        )
    }

    @Test
    fun `next term is selectable even when score catalog has only current term`() = runBlocking {
        val store = BrowsingScheduleStore(temp.newFolder("next-term"))
        val requests = mutableListOf<String>()
        val browser = ScheduleTermBrowser(
            store = store,
            fetchSemester = { term, _ -> requests.add(term); outcome(listOf("Next term course")) },
            fetchTermIds = { listOf("2026-2027-1") },
        )
        browser.syncActiveTerm("2026-2027-1", "2026-2027-1")
        browser.refreshCatalog("2026-2027-1")
        val next = browser.state.termChoices.single { it.id == "2026-2027-2" }
        assertFalse(next.isActive)
        browser.selectTerm(next.id, 20, "2026-2027-1")
        assertEquals(listOf("2026-2027-2"), requests)
        assertEquals("Next term course", browser.state.loadedPreview!!.schedule.items().single().kcm)
        assertEquals("2026-2027-1", browser.state.activeTermId)
    }

    @Test
    fun `previously empty next term is queried again on reselect after publication`() = runBlocking {
        val store = BrowsingScheduleStore(temp.newFolder("published-later"))
        var calls = 0
        val browser = ScheduleTermBrowser(
            store = store,
            fetchSemester = { _, _ -> calls++; outcome(if (calls == 1) emptyList() else listOf("New course")) },
        )
        browser.syncActiveTerm("2026-2027-1", "2026-2027-1")
        browser.selectTerm("2026-2027-2", 20, "2026-2027-1")
        assertTrue(browser.state.browsing is BrowsingUiState.EmptyUnpublished)
        browser.selectTerm("2026-2027-1", 20, "2026-2027-1")
        browser.selectTerm("2026-2027-2", 20, "2026-2027-1")
        assertEquals(2, calls)
        assertEquals("New course", browser.state.loadedPreview!!.schedule.items().single().kcm)
    }

    @Test
    fun `selectTerm fetches on cache miss then hits cache on second select`() = runBlocking {
        val store = BrowsingScheduleStore(temp.newFolder("browser"))
        var fetchCalls = 0
        val browser = ScheduleTermBrowser(
            store = store,
            fetchSemester = { _, _ ->
                fetchCalls++
                outcome(listOf("Linear Algebra"))
            },
            nowEpochMillis = { 1000L },
        )
        browser.syncActiveTerm("2026-2027-1", "2026-2027-1")

        browser.selectTerm("2025-2026-2", maxWeek = 20, activeTermLabel = "2026-2027-1")
        assertEquals(1, fetchCalls)
        assertTrue(browser.state.isPreviewing)
        assertEquals("2025-2026-2", browser.state.previewedTermId)
        assertTrue(browser.state.browsing is BrowsingUiState.Loaded)
        assertTrue(browser.state.termChoices.any { it.id == "2025-2026-2" && it.cached })

        browser.selectTerm("2026-2027-1", maxWeek = 20, activeTermLabel = "2026-2027-1")
        assertFalse(browser.state.isPreviewing)
        assertEquals(BrowsingUiState.Idle, browser.state.browsing)

        browser.selectTerm("2025-2026-2", maxWeek = 20, activeTermLabel = "2026-2027-1")
        assertEquals(1, fetchCalls)
        assertTrue(browser.state.browsing is BrowsingUiState.Loaded)
    }

    @Test
    fun `refreshTerm delegates when active and force-refreshes when previewing`() = runBlocking {
        val store = BrowsingScheduleStore(temp.newFolder("browser"))
        var fetchCalls = 0
        var activeRefreshCalls = 0
        val browser = ScheduleTermBrowser(
            store = store,
            fetchSemester = { _, _ ->
                fetchCalls++
                outcome(listOf("Course-$fetchCalls"))
            },
            onActiveRefresh = { activeRefreshCalls++ },
            nowEpochMillis = { 2000L },
        )
        browser.syncActiveTerm("2026-2027-1", "2026-2027-1")

        browser.refreshTerm(maxWeek = 20, activeTermLabel = "2026-2027-1")
        assertEquals(1, activeRefreshCalls)
        assertEquals(0, fetchCalls)

        browser.selectTerm("2025-2026-2", maxWeek = 20, activeTermLabel = "2026-2027-1")
        assertEquals(1, fetchCalls)

        browser.refreshTerm(maxWeek = 20, activeTermLabel = "2026-2027-1")
        assertEquals(2, fetchCalls)
        assertEquals(1, activeRefreshCalls)
    }

    @Test
    fun `selectTerm surfaces error on fetch exception without corrupting active term`() = runBlocking {
        val store = BrowsingScheduleStore(temp.newFolder("browser"))
        val browser = ScheduleTermBrowser(
            store = store,
            fetchSemester = { _, _ -> throw IllegalStateException("boom") },
            nowEpochMillis = { 3000L },
        )
        browser.syncActiveTerm("2026-2027-1", "2026-2027-1")

        browser.selectTerm("2025-2026-1", maxWeek = 20, activeTermLabel = "2026-2027-1")
        assertTrue(browser.state.browsing is BrowsingUiState.Error)
        assertEquals("2026-2027-1", browser.state.activeTermId)
    }

    @Test
    fun `clearOnAccountSwitch resets state, clears cache, and allows catalog reload`() = runBlocking {
        val store = BrowsingScheduleStore(temp.newFolder("browser"))
        var catalogCalls = 0
        val browser = ScheduleTermBrowser(
            store = store,
            fetchSemester = { _, _ -> outcome(listOf("History")) },
            fetchTermIds = {
                catalogCalls++
                listOf("2026-2027-1", "2025-2026-2")
            },
            nowEpochMillis = { 4000L },
        )
        browser.syncActiveTerm("2026-2027-1", "2026-2027-1")
        browser.refreshCatalog("2026-2027-1")
        browser.refreshCatalog("2026-2027-1")
        assertEquals(1, catalogCalls)

        browser.selectTerm("2025-2026-2", maxWeek = 20, activeTermLabel = "2026-2027-1")
        browser.setBrowsingWeek(5)
        assertEquals(5, browser.state.browsingWeek)

        browser.clearOnAccountSwitch(clearActiveTerm = true)
        assertEquals(BrowsingUiState.Idle, browser.state.browsing)
        assertEquals(1, browser.state.browsingWeek)
        assertEquals("", browser.state.activeTermId)
        assertTrue(browser.state.termChoices.isEmpty())
        assertTrue(store.cachedTerms().isEmpty())

        browser.refreshCatalog("本学期")
        assertEquals(2, catalogCalls)
    }

    @Test
    fun `screenTermName prefers choice label and falls back to catalog label`() = runBlocking {
        val store = BrowsingScheduleStore(temp.newFolder("browser"))
        val browser = ScheduleTermBrowser(
            store = store,
            fetchSemester = { _, _ -> outcome(listOf("Physics")) },
            fetchTermIds = { listOf("2026-2027-1", "2025-2026-2") },
            nowEpochMillis = { 5000L },
        )
        browser.syncActiveTerm("2026-2027-1", "当前学期")
        assertEquals("当前学期", browser.state.screenTermName("当前学期"))

        browser.selectTerm("2025-2026-2", maxWeek = 20, activeTermLabel = "当前学期")
        assertEquals("2025-2026 第2学期", browser.state.screenTermName("当前学期"))
    }
    @Test
    fun `legacy attendance cache upgrades to academic cache for future term`() = runBlocking {
        val store = BrowsingScheduleStore(temp.newFolder("legacy"))
        store.save(SemesterSchedule(listOf(course("Old attendance"))), "2026-2027-2", 20, 100L)
        var calls = 0
        val browser = ScheduleTermBrowser(
            store, fetchSemester = { _, _ -> calls++; outcome(listOf("Official schedule")) },
        )
        browser.syncActiveTerm("2026-2027-1", "Current")
        browser.selectTerm("2026-2027-2", 20, "Current")
        assertEquals("Official schedule", browser.state.loadedPreview!!.schedule.items().single().kcm)
        assertTrue(store.load("2026-2027-2")!!.fromAcademicSystem)
        browser.selectTerm("2026-2027-1", 20, "Current")
        browser.selectTerm("2026-2027-2", 20, "Current")
        assertEquals(1, calls)
    }

    @Test
    fun `late response from previous account cannot repopulate cleared cache`() = runBlocking {
        val store = BrowsingScheduleStore(temp.newFolder("account-race"))
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val browser = ScheduleTermBrowser(store, fetchSemester = { _, _ ->
            started.complete(Unit)
            finish.await()
            outcome(listOf("Old account course"))
        })
        browser.syncActiveTerm("2026-2027-1", "Current")
        val request = launch { browser.selectTerm("2026-2027-2", 20, "Current") }
        started.await()
        browser.clearOnAccountSwitch()
        finish.complete(Unit)
        request.join()
        assertEquals(BrowsingUiState.Idle, browser.state.browsing)
        assertTrue(store.cachedTerms().isEmpty())
    }

    @Test
    fun `calendar selects requested week atomically and preserves later user week change`() = runBlocking {
        val store = BrowsingScheduleStore(temp.newFolder("calendar-week"))
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val events = mutableListOf<edu.swun.aci.app.data.TermBrowserState>()
        val browser = ScheduleTermBrowser(
            store = store,
            fetchSemester = { _, _ ->
                started.complete(Unit)
                finish.await()
                outcome(listOf("Selected term course"))
            },
            onStateChange = { events.add(it) },
        )
        browser.syncActiveTerm("2026-2027-1", "Current")
        val request = launch {
            browser.selectTerm("2026-2027-2", 20, "Current", initialWeek = 8)
        }
        started.await()
        assertTrue(browser.state.browsing is BrowsingUiState.Loading)
        assertEquals("2026-2027-2", browser.state.previewedTermId)
        assertEquals(8, browser.state.browsingWeek)
        assertFalse(events.any { it.previewedTermId == null && it.browsingWeek == 8 })
        browser.setBrowsingWeek(9)
        finish.complete(Unit)
        request.join()
        assertEquals(9, browser.state.browsingWeek)
        assertTrue(browser.state.browsing is BrowsingUiState.Loaded)
        assertEquals("2026-2027-1", browser.state.activeTermId)
    }

    @Test
    fun `cached shorter term clamps requested week and normal picker still opens week one`() = runBlocking {
        val store = BrowsingScheduleStore(temp.newFolder("calendar-shorter"))
        store.save(
            SemesterSchedule(listOf(course("Short term"))),
            "2026-2027-2", 12, 100L, fromAcademicSystem = true,
        )
        val browser = ScheduleTermBrowser(store, fetchSemester = { _, _ -> error("cache must be reused") })
        browser.syncActiveTerm("2026-2027-1", "Current")
        browser.selectTerm("2026-2027-2", 20, "Current", initialWeek = 17)
        assertEquals(12, browser.state.browsingWeek)
        browser.selectTerm("2026-2027-2", 20, "Current")
        assertEquals(1, browser.state.browsingWeek)
    }

    @Test
    fun `late calendar term response cannot replace newer term and week`() = runBlocking {
        val store = BrowsingScheduleStore(temp.newFolder("calendar-race"))
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val browser = ScheduleTermBrowser(store, fetchSemester = { term, _ ->
            if (term == "2026-2027-2") {
                started.complete(Unit)
                finish.await()
            }
            outcome(listOf(term))
        })
        browser.syncActiveTerm("2026-2027-1", "Current")
        val old = launch { browser.selectTerm("2026-2027-2", 20, "Current", initialWeek = 8) }
        started.await()
        browser.selectTerm("2025-2026-2", 20, "Current", initialWeek = 4)
        finish.complete(Unit)
        old.join()
        assertEquals("2025-2026-2", browser.state.previewedTermId)
        assertEquals(4, browser.state.browsingWeek)
        assertEquals("2025-2026-2", browser.state.loadedPreview!!.schedule.items().single().kcm)
        assertFalse(store.cachedTerms().contains("2026-2027-2"))
    }
}
