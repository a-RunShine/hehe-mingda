package edu.swun.aci.app

import edu.swun.aci.app.data.BrowsingScheduleStore
import edu.swun.aci.app.data.BrowsingUiState
import edu.swun.aci.app.data.ScheduleBrowsingCoordinator
import edu.swun.aci.app.data.ScheduleTermCatalog
import edu.swun.aci.app.data.SemesterCache
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.HealthState
import edu.swun.aci.signer.SemesterSchedule
import edu.swun.aci.signer.SemesterSync
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 浏览学期协调器与学期目录（Spec #53 第一期）：
 * 状态机、在读学期隔离、部分周失败、空 / 未开放学期、手动刷新强制重拉。
 */
class ScheduleBrowsingCoordinatorTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun course(name: String) = CourseScheduleItem(
        kcm = name,
        kbid = "KB-" + name.hashCode(),
        jxbid = "JXB-" + name.hashCode(),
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

    private fun outcome(
        courses: List<String> = emptyList(),
        weekFailures: List<SemesterSync.WeekFailure> = emptyList(),
        weeksRequested: Int = 20,
    ): SemesterSync.Outcome {
        val theory = courses.map { course(it) }
        return SemesterSync.Outcome(
            schedule = SemesterSchedule(theorySchedule = theory),
            weeksRequested = weeksRequested,
            weeksWithData = if (theory.isEmpty()) 0 else 1,
            teacherFilled = 0,
            teacherFailed = 0,
            weekFailures = weekFailures,
        )
    }

    @Test
    fun `切换未缓存学期触发按指定学期拉取并只写浏览缓存`() = runBlocking {
        val root = temp.newFolder("root")
        val active = SemesterCache(root)
        active.save(
            SemesterSchedule(listOf(course("在读学期的课"))),
            term = "2026-2027-1",
            week = 16,
            nowEpochMillis = 1L,
        )
        val store = BrowsingScheduleStore(root)
        val calls = ArrayList<Pair<String, Int>>()
        val states = ArrayList<BrowsingUiState>()
        val coordinator = ScheduleBrowsingCoordinator(
            store = store,
            fetch = { term, maxWeek ->
                calls += term to maxWeek
                outcome(courses = listOf("下学期的课"))
            },
            nowEpochMillis = { 500L },
            publish = { states += it },
        )

        val result = coordinator.select("2026-2027-2", 20)

        assertEquals(listOf("2026-2027-2" to 20), calls)
        assertTrue(result is BrowsingUiState.Loaded)
        assertEquals("2026-2027-2", (result as BrowsingUiState.Loaded).termId)
        assertTrue(states.first() is BrowsingUiState.Loading)
        assertNotNull(store.load("2026-2027-2"))
        // 在读学期缓存原样不变
        val stillActive = SemesterCache(root).load()!!
        assertEquals("2026-2027-1", stillActive.term)
        assertEquals("在读学期的课", stillActive.schedule.theorySchedule.single().kcm)
    }

    @Test
    fun `已缓存浏览学期直接命中本地不再拉取`() = runBlocking {
        val root = temp.newFolder("root")
        val store = BrowsingScheduleStore(root)
        store.save(
            SemesterSchedule(listOf(course("缓存里的课"))),
            term = "2026-2027-2",
            maxWeek = 20,
            nowEpochMillis = 100L,
        )
        var fetchCalls = 0
        val coordinator = ScheduleBrowsingCoordinator(
            store = store,
            fetch = { _, _ ->
                fetchCalls++
                outcome(courses = listOf("不该用到"))
            },
        )

        val result = coordinator.select("2026-2027-2", 20)

        assertEquals(0, fetchCalls)
        assertTrue(result is BrowsingUiState.Loaded)
        assertEquals("缓存里的课", (result as BrowsingUiState.Loaded).schedule.theorySchedule.single().kcm)
    }

    @Test
    fun `手动刷新强制重拉并覆盖缓存`() = runBlocking {
        val root = temp.newFolder("root")
        val store = BrowsingScheduleStore(root)
        store.save(
            SemesterSchedule(listOf(course("旧的课"))),
            term = "2026-2027-2",
            maxWeek = 20,
            nowEpochMillis = 100L,
        )
        var fetchCalls = 0
        val coordinator = ScheduleBrowsingCoordinator(
            store = store,
            fetch = { _, _ ->
                fetchCalls++
                outcome(courses = listOf("新的课"))
            },
            nowEpochMillis = { 999L },
        )

        val result = coordinator.select("2026-2027-2", 20, forceRefresh = true)

        assertEquals(1, fetchCalls)
        assertEquals("新的课", (result as BrowsingUiState.Loaded).schedule.theorySchedule.single().kcm)
        assertEquals("新的课", store.load("2026-2027-2")!!.schedule.theorySchedule.single().kcm)
    }

    @Test
    fun `空课表全部周成功判定为未开放空态`() = runBlocking {
        val root = temp.newFolder("root")
        val store = BrowsingScheduleStore(root)
        val coordinator = ScheduleBrowsingCoordinator(
            store = store,
            fetch = { _, _ -> outcome(courses = emptyList()) },
        )

        val result = coordinator.select("2026-2027-2", 20)

        assertTrue(result is BrowsingUiState.EmptyUnpublished)
        assertEquals("2026-2027-2", (result as BrowsingUiState.EmptyUnpublished).termId)
        // 空结果不覆盖别的学期，也不污染在读缓存
        assertNull(store.load("2026-2027-1"))
    }

    @Test
    fun `部分周失败保留失败明细并保存已拿到数据`() = runBlocking {
        val root = temp.newFolder("root")
        val store = BrowsingScheduleStore(root)
        val failures = listOf(
            SemesterSync.WeekFailure(3, HealthState.API_ERROR, "第 3 周接口异常"),
            SemesterSync.WeekFailure(4, HealthState.RUSHI_BLOCKED, "人机校验"),
        )
        val coordinator = ScheduleBrowsingCoordinator(
            store = store,
            fetch = { _, _ -> outcome(courses = listOf("部分数据"), weekFailures = failures) },
            nowEpochMillis = { 700L },
        )

        val result = coordinator.select("2026-2027-2", 20)

        assertTrue(result is BrowsingUiState.Loaded)
        val loaded = result as BrowsingUiState.Loaded
        assertEquals(2, loaded.weekFailures.size)
        assertEquals(3, loaded.weekFailures[0].week)
        assertEquals("api_error", loaded.weekFailures[0].stateWire)
        assertEquals(2, store.load("2026-2027-2")!!.weekFailures.size)
    }

    @Test
    fun `全部周失败报错且不覆盖已有缓存`() = runBlocking {
        val root = temp.newFolder("root")
        val store = BrowsingScheduleStore(root)
        store.save(
            SemesterSchedule(listOf(course("旧数据"))),
            term = "2026-2027-2",
            maxWeek = 20,
            nowEpochMillis = 100L,
        )
        val failures = (1..20).map {
            SemesterSync.WeekFailure(it, HealthState.SESSION_EXPIRED, "登录已失效")
        }
        val coordinator = ScheduleBrowsingCoordinator(
            store = store,
            fetch = { _, _ -> outcome(courses = emptyList(), weekFailures = failures) },
        )

        val result = coordinator.select("2026-2027-2", 20, forceRefresh = true)

        assertTrue(result is BrowsingUiState.Error)
        assertEquals(20, (result as BrowsingUiState.Error).weekFailures.size)
        assertEquals("旧数据", store.load("2026-2027-2")!!.schedule.theorySchedule.single().kcm)
    }

    @Test
    fun `没有课但有失败周不能冒充未开放空态`() = runBlocking {
        val root = temp.newFolder("root")
        val store = BrowsingScheduleStore(root)
        val coordinator = ScheduleBrowsingCoordinator(
            store = store,
            fetch = { _, _ ->
                outcome(
                    courses = emptyList(),
                    weekFailures = listOf(SemesterSync.WeekFailure(5, HealthState.API_ERROR, "异常")),
                )
            },
        )

        val result = coordinator.select("2026-2027-2", 20)

        assertTrue(result is BrowsingUiState.Error)
    }

    @Test
    fun `回到在读学期只复位浏览状态不动任何缓存`() = runBlocking {
        val root = temp.newFolder("root")
        val active = SemesterCache(root)
        active.save(
            SemesterSchedule(listOf(course("在读"))),
            term = "2026-2027-1",
            week = 16,
            nowEpochMillis = 1L,
        )
        val store = BrowsingScheduleStore(root)
        val coordinator = ScheduleBrowsingCoordinator(
            store = store,
            fetch = { _, _ -> outcome(courses = listOf("浏览")) },
        )
        coordinator.select("2026-2027-2", 20)
        assertNotNull(store.load("2026-2027-2"))

        val state = coordinator.selectActive()

        assertTrue(state is BrowsingUiState.Idle)
        assertNotNull(store.load("2026-2027-2"))
        assertNotNull(SemesterCache(root).load())
    }

    @Test
    fun `clearAll 清空全部浏览缓存并复位状态`() = runBlocking {
        val root = temp.newFolder("root")
        val store = BrowsingScheduleStore(root)
        val coordinator = ScheduleBrowsingCoordinator(
            store = store,
            fetch = { _, _ -> outcome(courses = listOf("浏览")) },
        )
        coordinator.select("2026-2027-2", 20)

        val state = coordinator.clearAll()

        assertTrue(state is BrowsingUiState.Idle)
        assertNull(store.load("2026-2027-2"))
    }

    @Test
    fun `拉取抛异常转成错误态`() = runBlocking {
        val root = temp.newFolder("root")
        val coordinator = ScheduleBrowsingCoordinator(
            store = BrowsingScheduleStore(root),
            fetch = { _, _ -> throw IllegalStateException("boom") },
        )

        val result = coordinator.select("2026-2027-2", 20)

        assertTrue(result is BrowsingUiState.Error)
        assertTrue((result as BrowsingUiState.Error).message.contains("拉取失败"))
    }

    @Test
    fun `学期目录包含在读学期与网关学期并按学期代号降序`() {
        val choices = ScheduleTermCatalog.choices(
            gatewayTermIds = listOf("2026-2027-2", "2025-2026-2", "2026-2027-1"),
            activeTermId = "2026-2027-1",
            activeTermLabel = "2026-2027-1",
            cachedTermIds = listOf("2025-2026-2"),
        )
        val ids = choices.map { it.id }
        assertEquals(listOf("2026-2027-2", "2026-2027-1", "2025-2026-2"), ids)
        assertEquals(1, choices.count { it.isActive })
        assertTrue(choices.first { it.id == "2026-2027-1" }.isActive)
        assertTrue(choices.first { it.id == "2025-2026-2" }.cached)
        assertFalse(choices.first { it.id == "2026-2027-2" }.cached)
    }

    @Test
    fun `网关不可用时学期目录至少保底在读学期`() {
        val choices = ScheduleTermCatalog.choices(
            gatewayTermIds = emptyList(),
            activeTermId = "2026-2027-1",
            activeTermLabel = "2026-2027-1",
        )
        assertEquals(listOf("2026-2027-2", "2026-2027-1"), choices.map { it.id })
        assertTrue(choices.first().isNextTerm)
        assertTrue(choices.last().isActive)
        assertEquals("2026-2027 第2学期", ScheduleTermCatalog.labelFor("2026-2027-2"))
        assertEquals("随手写的名字", ScheduleTermCatalog.labelFor("随手写的名字"))
    }
}
