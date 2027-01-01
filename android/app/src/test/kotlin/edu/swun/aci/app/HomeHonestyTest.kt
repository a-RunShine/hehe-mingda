package edu.swun.aci.app.ui.app

import edu.swun.aci.signer.LoginFailureKind
import edu.swun.aci.signer.SemesterSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 首页「诚实空态」与「错误透出」的判定（#126：必须区分未同步 / 同步中 / 同步失败 / 今日无课）。
 *
 * 这三件事在 [HomeState] 里都是「空列表」，所以旧界面把「没查到」说成「没有」——
 * 正是 #120 评审 M2。把该说的话算成纯函数，Composable 只负责画。
 */
class HomeHonestyTest {

    private fun state(
        syncing: Boolean = false,
        semester: SemesterSchedule? = null,
        todayCourseCount: Int = 0,
        failure: LoginFailureKind? = null,
        failureTitle: String? = null,
        failureMessage: String? = null,
        failureHint: String? = null,
    ) = HomeHonesty(
        syncing = syncing,
        hasSemester = semester != null,
        todayCourseCount = todayCourseCount,
        syncFailure = failure,
        syncFailureTitle = failureTitle,
        syncFailureMessage = failureMessage,
        syncFailureHint = failureHint,
    )

    @Test
    // "从没同步过：标题说「还没有你的课表」，绝不说「今天没课」"
    fun neverSyncedIsNotNoClass() {
        val h = state()
        assertEquals(HomeTodayPhase.NOT_SYNCED, h.phase)
        val empty = h.todayEmpty!!
        assertEquals("还没有你的课表", empty.title)
        assertEquals("登录并同步后，这里就是今天的课。", empty.detail)
        assertEquals("还没同步", h.heroSuffix)
        assertEquals("未同步", h.metricHint)
        for (text in listOf(empty.title, empty.detail, h.heroSuffix!!, h.metricHint!!)) {
            assertEquals("未同步态不能出现「今天没课」：$text", false, text.contains("今天没课"))
            assertEquals("未同步态不能出现「无课」：$text", false, text.contains("无课"))
        }
        assertNull(h.failureBanner)
    }

    @Test
    // "正在同步：给「正在同步」，不是空态也不是无课"
    fun syncingIsExplicit() {
        val h = state(syncing = true)
        assertEquals(HomeTodayPhase.SYNCING, h.phase)
        assertEquals("正在同步", h.heroSuffix)
        assertEquals("同步中", h.metricHint)
        val empty = h.todayEmpty!!
        assertEquals("正在同步课表", empty.title)
        assertEquals(false, empty.title.contains("没课"))
        assertEquals(false, empty.detail.contains("没课"))
    }

    @Test
    // "同步失败：把失败种类写在首页，且不冒充「今天没课」"
    fun failureIsSurfaced() {
        val h = state(
            failure = LoginFailureKind.RUSHI_BLOCKED,
            failureTitle = "需要人机校验",
            failureMessage = "教务要求人机校验：请点「打开教务官方登录页」走一次",
            failureHint = "这不是密码错误，不用改密码。",
        )
        assertEquals(HomeTodayPhase.SYNC_FAILED, h.phase)
        val empty = h.todayEmpty!!
        assertEquals("上次同步失败", empty.title)
        assertEquals("同步失败", h.metricHint)
        assertEquals("同步失败", h.heroSuffix)
        assertNotNull(h.failureBanner)
        assertEquals(LoginFailureKind.RUSHI_BLOCKED, h.failureBanner!!.kind)
        assertEquals("需要人机校验", h.failureBanner!!.title)
        // 失败态可以**主动否认**「今天没课」，但标题不能是它。
        assertEquals(false, empty.title.contains("没课"))
        assertEquals(
            "失败态要主动说明「不代表今天没课」",
            true,
            empty.detail.contains("不代表今天没课"),
        )
    }

    @Test
    // "真的今天没课：这时才允许说「今天没课」"
    fun genuineNoClassSaysNoClass() {
        val h = state(semester = SemesterSchedule())
        assertEquals(HomeTodayPhase.NO_CLASS_TODAY, h.phase)
        val empty = h.todayEmpty!!
        assertEquals("今天没课", empty.title)
        assertEquals("无课", h.heroSuffix)
        assertNull("真没课时指标行照常算 0 节，不需要替换", h.metricHint)
        assertNull(h.failureBanner)
    }

    @Test
    // "今天有课：没有空态文案，指标行照常算"
    fun hasClassHasNoEmptyState() {
        val h = state(semester = SemesterSchedule(), todayCourseCount = 3)
        assertEquals(HomeTodayPhase.HAS_CLASS, h.phase)
        assertNull(h.todayEmpty)
        assertNull(h.heroSuffix)
        assertNull(h.metricHint)
        assertNull(h.failureBanner)
    }

    @Test
    // "五种状态互斥：同一个输入只能落一个 phase"
    fun phasesAreDistinct() {
        val phases = listOf(
            state().phase,
            state(syncing = true).phase,
            state(failure = LoginFailureKind.API_ERROR).phase,
            state(semester = SemesterSchedule()).phase,
            state(semester = SemesterSchedule(), todayCourseCount = 1).phase,
        )
        assertEquals("五种首页状态必须互不相同", 5, phases.toSet().size)
    }

    @Test
    // "同步中优先于「上次同步失败」：正在进行的一轮要先说出来"
    fun syncingWinsOverStaleFailure() {
        val h = state(syncing = true, failure = LoginFailureKind.API_ERROR)
        assertEquals(HomeTodayPhase.SYNCING, h.phase)
        assertNull("同步中不该同时弹上一次失败的横幅", h.failureBanner)
    }

    @Test
    // "失败但旧课表还在：今日课表照常显示，同时保留失败横幅"
    fun failureWithCachedSemesterKeepsTodayList() {
        val h = state(
            semester = SemesterSchedule(),
            todayCourseCount = 2,
            failure = LoginFailureKind.API_ERROR,
            failureTitle = "教务接口异常",
            failureMessage = "教务接口返回异常，与你的密码无关，请稍后重试",
            failureHint = "先不用改密码，等一两分钟再试。",
        )
        assertEquals(HomeTodayPhase.HAS_CLASS, h.phase)
        assertNull(h.todayEmpty)
        assertNotNull("失败横幅必须仍然出现在首页", h.failureBanner)
        assertEquals(LoginFailureKind.API_ERROR, h.failureBanner!!.kind)
    }

    @Test
    // "有课表但同步刚失败且今天没课：仍按失败提示，不偷偷说「今天没课」"
    fun staleSemesterAfterFailureWithoutClassIsFailure() {
        val h = state(
            semester = SemesterSchedule(),
            failure = LoginFailureKind.API_ERROR,
            failureTitle = "教务接口异常",
            failureMessage = "教务接口返回异常",
            failureHint = "等一会再试。",
        )
        assertEquals(HomeTodayPhase.SYNC_FAILED, h.phase)
        assertNotNull(h.failureBanner)
    }

    @Test
    fun cachedTodayRowsSurviveRefreshAndCarryProvenance() {
        val h = state(syncing = true, semester = SemesterSchedule(), todayCourseCount = 2)
        assertEquals(HomeTodayPhase.SYNCING, h.phase)
        assertNull(h.todayEmpty)
        assertEquals("正在更新 · 暂显示已保存课表", h.todayCacheNotice)
        assertEquals("同步失败 · 暂显示已保存课表", h.copy(
            syncing = false, syncFailure = LoginFailureKind.API_ERROR,
        ).todayCacheNotice)
    }
}
