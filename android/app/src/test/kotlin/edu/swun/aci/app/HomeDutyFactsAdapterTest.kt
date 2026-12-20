package edu.swun.aci.app

import edu.swun.aci.app.probe.DutyStatus
import edu.swun.aci.app.ui.DutyStatusCardModel
import edu.swun.aci.app.ui.app.HomeDutyFactsAdapter
import edu.swun.aci.app.ui.app.HomeSignFailureState
import edu.swun.aci.app.ui.app.HomeState
import edu.swun.aci.app.ui.app.TodayCourse
import edu.swun.aci.clockin.home.ClassroomStatus
import edu.swun.aci.clockin.home.ClockInStatus
import edu.swun.aci.signer.SemesterSchedule
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 首页双值守的事实翻译（#356 评审 STD-2 / SPEC-3 / SPEC-9）。
 *
 * 三条都是「类型而不是文案」与「真实事实而不是恒 0」的守门：
 *  - 课堂状态读 `DutyStatus`，改中文标题不影响半卡；
 *  - DONE 在生产输入下可达，已签数是真实签过的课；
 *  - 下一节取「现在之后最近一节」，不是当天第一节。
 */
class HomeDutyFactsAdapterTest {

    private val now = LocalDateTime.of(2026, 12, 8, 11, 0)

    private fun course(name: String, start: String) = TodayCourse(
        name = name,
        room = "BX-101",
        teacher = "甲老师",
        startSection = 1,
        endSection = 2,
        startTime = start,
        endTime = "09:35",
    )

    private fun state(
        dutyStatus: DutyStatus? = DutyStatus.WaitingWindow("下一时段 14:00"),
        courses: List<TodayCourse> = emptyList(),
        signed: Set<String> = emptySet(),
        dutyEnabled: Boolean = true,
        syncing: Boolean = false,
        statusHeadline: String = "等待窗口中",
    ) = HomeState(
        greeting = "上午好",
        dateLine = "12月8日 星期二",
        week = 15,
        maxWeek = 20,
        termName = "本学期",
        dutyEnabled = dutyEnabled,
        duty = dutyStatus?.let {
            DutyStatusCardModel(
                status = it,
                statusHeadline = statusHeadline,
                statusDetail = "",
                blockerCards = emptyList(),
                warnings = emptyList(),
            )
        },
        syncing = syncing,
        todayCourses = courses,
        signedCourseNames = signed,
        semester = SemesterSchedule(),
        annualFee = 6000,
        todayIndex = 2,
    )

    private fun facts(state: HomeState) =
        HomeDutyFactsAdapter.of(state, HomeSignFailureState(), now)

    @Test
    fun `课堂状态读类型化 DutyStatus，不拿中文标题反推`() {
        val polling = DutyStatus.Polling(
            courseName = "高等数学",
            roomName = "BX-101",
            lastPollAtText = null,
            lastHealthWire = null,
            signedCountInWindow = 1,
        )
        // 标题故意写成和「轮询」无关的字；如果适配器还在 contains("轮询")，这里会退回 WAITING。
        val facts = facts(state(dutyStatus = polling, statusHeadline = "随便写的一句"))
        assertEquals(ClassroomStatus.POLLING, facts.classroom.status)
    }

    @Test
    fun `关闭值守时即使状态是轮询也映射为已关闭`() {
        val facts = facts(
            state(
                dutyStatus = DutyStatus.Polling("课", null, null, null, 0),
                dutyEnabled = false,
            ),
        )
        assertEquals(ClassroomStatus.OFF, facts.classroom.status)
    }

    @Test
    fun `今天的课全部签过时 DONE 可达且已签数是真实值`() {
        val courses = listOf(course("高等数学", "08:00"), course("大学物理", "10:00"))
        val facts = facts(state(courses = courses, signed = setOf("高等数学", "大学物理")))
        assertEquals(ClassroomStatus.DONE, facts.classroom.status)
        assertEquals(2, facts.classroom.signedCount)
        assertEquals(2, facts.classroom.totalCount)
    }

    @Test
    fun `没全部签完时已签数也是真实值，不会恒 0`() {
        val courses = listOf(
            course("高等数学", "08:00"),
            course("大学物理", "10:00"),
            course("实验物理", "14:00"),
        )
        val facts = facts(state(courses = courses, signed = setOf("高等数学", "大学物理")))
        assertEquals(ClassroomStatus.WAITING, facts.classroom.status)
        assertEquals(2, facts.classroom.signedCount)
        assertEquals(3, facts.classroom.totalCount)
    }

    @Test
    fun `下一节取现在之后最近一节，不是当天第一节`() {
        val courses = listOf(
            course("高等数学", "08:00"),
            course("大学物理", "10:00"),
            course("实验物理", "14:00"),
        )
        val facts = facts(state(courses = courses))
        assertEquals(LocalTime.of(14, 0), facts.classroom.nextCourseAt)
    }

    @Test
    fun `晚打卡半卡仍然跟着时钟翻面`() {
        val state = state().copy(
            clockIn = edu.swun.aci.clockin.home.ClockInFacts(
                enabled = true,
                status = ClockInStatus.NOT_YET,
                windowStart = LocalTime.of(21, 30),
                windowEnd = LocalTime.of(23, 25),
            ),
        )
        // 11:00 还没到时段。
        assertEquals(ClockInStatus.NOT_YET, facts(state).clockIn.status)
        // 21:40 落在时段内，适配器自己翻面为 READY，不依赖后台重算。
        val inside = HomeDutyFactsAdapter.of(
            state,
            HomeSignFailureState(),
            LocalDateTime.of(2026, 12, 8, 21, 40),
        )
        assertEquals(ClockInStatus.READY, inside.clockIn.status)
    }

    @Test
    fun `晚打卡轮询标记原样透传给看板_不被时钟翻面丢掉`() {
        val state = state().copy(
            clockIn = edu.swun.aci.clockin.home.ClockInFacts(
                enabled = true,
                status = ClockInStatus.READY,
                windowStart = LocalTime.of(21, 30),
                windowEnd = LocalTime.of(23, 25),
                pollingActive = true,
            ),
        )
        val inside = HomeDutyFactsAdapter.of(
            state,
            HomeSignFailureState(),
            LocalDateTime.of(2026, 12, 8, 21, 40),
        )
        assertEquals(true, inside.clockIn.pollingActive)
    }

    @Test
    fun `今天无课且无真实漏签时，即使值守处于 Blocked 也不得映射为没签上`() {
        val blocker = edu.swun.aci.app.data.DutyBlocker(
            kind = edu.swun.aci.app.data.DutyBlockerKind.EXACT_ALARM_DENIED,
            detail = "精确闹钟权限未授予",
            occurredAtEpochMillis = 0L,
        )
        val guidance = edu.swun.aci.app.probe.DutyGuidance(
            cause = "精确闹钟未允许",
            steps = listOf("去系统设置允许闹钟和提醒"),
            action = edu.swun.aci.app.probe.DutyRemediationAction.OPEN_EXACT_ALARM_SETTINGS,
        )
        val blockedStatus = DutyStatus.Blocked(
            primary = edu.swun.aci.app.probe.DutyBlockerView(blocker, guidance),
            secondary = emptyList(),
        )
        val facts = facts(state(dutyStatus = blockedStatus, courses = emptyList(), dutyEnabled = true))
        assertEquals(ClassroomStatus.NO_CLASS, facts.classroom.status)
    }
}
