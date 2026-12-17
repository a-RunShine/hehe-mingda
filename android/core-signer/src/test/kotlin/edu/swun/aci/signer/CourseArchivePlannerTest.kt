package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** 课程档案 / 今日进度抽屉 / 周网格的纯判定契约。 */
class CourseArchivePlannerTest {

    private fun course(
        name: String = "高等数学",
        day: Int = 4,
        start: String = "3",
        end: String = "4",
        room: String = "BX-202",
        weeks: String? = "1-16周",
        bitmap: String? = null,
    ) = CourseScheduleItem(
        kcm = name,
        kbid = "KB-" + name.hashCode(),
        jxbid = "JXB-" + name.hashCode(),
        kssj = "10:25",
        jssj = "11:10",
        jasmc = room,
        skxq = day,
        ksjc = start,
        jsjc = end,
        zcmc = weeks,
        skzc = bitmap,
    )


    @Test
    @DisplayName("周次文案：zcmc 优先、奇偶保留，解析不出退回 skzc 位图，都没有写「周次待定」")
    fun weekTextPrecedence() {
        assertEquals("1-16 周", CourseArchivePlanner.weekText(course(weeks = "1-16周")))
        assertEquals("2-16 周（双）", CourseArchivePlanner.weekText(course(weeks = "2-16周(双)")))
        assertEquals("2-6、9-15 周", CourseArchivePlanner.weekText(course(weeks = "2-6周,9-15周")))
        assertEquals(
            "1-16 周",
            CourseArchivePlanner.weekText(course(weeks = null, bitmap = "1111111111111111")),
        )
        assertEquals(
            "1-15 周（单）",
            CourseArchivePlanner.weekText(
                course(weeks = null, bitmap = "101010101010101000000000000000"),
            ),
        )
        assertEquals("周次待定", CourseArchivePlanner.weekText(course(weeks = null, bitmap = null)))
        assertEquals("周次待定", CourseArchivePlanner.weekText(course(weeks = "说不好", bitmap = "0")))
    }


    @Test
    @DisplayName("进度状态优先级：已签 > 教室没坐标 > 已过点 > 守候中 > 待签")
    fun progressStatePrecedence() {
        fun state(
            signed: Boolean = false,
            roomConfirmed: Boolean = true,
            now: Int = 0,
            guardOn: Boolean = true,
        ) = CourseArchivePlanner.progressState(
            signed = signed,
            roomConfirmed = roomConfirmed,
            nowMinutes = now,
            startMinutes = 625,
            endMinutes = 670,
            guardOn = guardOn,
        )

        assertEquals(CourseArchivePlanner.TodayProgressState.SIGNED, state(signed = true, roomConfirmed = false, now = 9999))
        assertEquals(CourseArchivePlanner.TodayProgressState.BLOCKED, state(roomConfirmed = false, now = 9999))
        assertEquals(CourseArchivePlanner.TodayProgressState.MISSED, state(now = 671))
        assertEquals(CourseArchivePlanner.TodayProgressState.LIVE, state(now = 620))
        assertEquals(CourseArchivePlanner.TodayProgressState.WAITING, state(now = 600))
        assertEquals(
            CourseArchivePlanner.TodayProgressState.WAITING,
            state(now = 620, guardOn = false),
            "守候关着就不是「正在签」",
        )
    }

    @Test
    @DisplayName("进度时间轴：守候关着时不写「每 8 秒看一眼」，轮询间隔跟着配置走")
    fun progressTimelineRespectsGuardState() {
        val off = CourseArchivePlanner.progressTimeline(
            state = CourseArchivePlanner.TodayProgressState.WAITING,
            startMinutes = 625, endMinutes = 670, pollSeconds = 8,
            roomText = "BX-202", guardOn = false,
        )
        assertTrue(off.any { it.desc.contains("不排定时") }, off.toString())
        assertFalse(off.any { it.desc.contains("每 8 秒") })

        val on = CourseArchivePlanner.progressTimeline(
            state = CourseArchivePlanner.TodayProgressState.LIVE,
            startMinutes = 625, endMinutes = 670, pollSeconds = 12,
            roomText = "BX-202", guardOn = true,
        )
        assertTrue(on.any { it.desc.contains("每 12 秒") }, on.toString())
    }

    @Test
    @DisplayName("进度时间轴：未绑定地点要说清这次记住的是整栋前缀还是仅原名")
    fun blockedTimelineExplainsRoom() {
        val steps = CourseArchivePlanner.progressTimeline(
            state = CourseArchivePlanner.TodayProgressState.BLOCKED,
            startMinutes = 625, endMinutes = 670, pollSeconds = 8,
            roomText = "QQ-101", guardOn = true,
        )
        assertEquals("10:15", steps.first().time)
        assertEquals("这个地点还没有绑定", steps.first().title)
        assertEquals("签到时教务系统要坐标，QQ-101 还没有绑定，所以签不了。", steps.first().desc)
        assertEquals("点一次，把这个地点绑上以后才能签。", steps[1].desc)
        val prefix = CourseArchivePlanner.progressTimeline(
            state = CourseArchivePlanner.TodayProgressState.BLOCKED,
            startMinutes = 625, endMinutes = 670, pollSeconds = 8,
            roomText = "TY-101", guardOn = true, bindingNote = "整栋前缀 TY",
        )
        assertEquals("点一次，整栋前缀 TY 的课以后都能签。", prefix[1].desc)
        val exact = CourseArchivePlanner.progressTimeline(
            state = CourseArchivePlanner.TodayProgressState.BLOCKED,
            startMinutes = 625, endMinutes = 670, pollSeconds = 8,
            roomText = "体育馆", guardOn = true, bindingNote = "仅原名 体育馆",
        )
        assertEquals("点一次，以后只记住「体育馆」这个原名。", exact[1].desc)
        assertEquals("签不了", CourseArchivePlanner.stateLabel(CourseArchivePlanner.TodayProgressState.BLOCKED))
    }


    @Test
    @DisplayName("周网格：整学期的课都上格子，只有落在查看周次的才是实的")
    fun gridBlocksIncludeWholeSemesterWithActiveFlag() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                course(name = "第 1-8 周", weeks = "1-8周"),
                course(name = "第 9-16 周", weeks = "9-16周", start = "5", end = "6"),
            ),
        )

        val week5 = ScheduleGridPlanner.blocks(schedule, 5)
        assertEquals(listOf("第 1-8 周" to true, "第 9-16 周" to false), week5.map { it.item.kcm to it.active })

        val week10 = ScheduleGridPlanner.blocks(schedule, 10)
        assertEquals(listOf("第 1-8 周" to false, "第 9-16 周" to true), week10.map { it.item.kcm to it.active })
    }

    @Test
    @DisplayName("周网格：星期越界、节次解析不出或倒置的条目不猜位置")
    fun gridBlocksSkipUnplaceable() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                course(name = "正常", day = 1, start = "1", end = "2"),
                course(name = "星期 0", day = 0),
                course(name = "星期 8", day = 8),
                course(name = "空节次", day = 1, start = "", end = ""),
                course(name = "越界节次", day = 1, start = "12", end = "13"),
                course(name = "倒置", day = 1, start = "5", end = "3"),
            ),
        )
        assertEquals(listOf("正常"), ScheduleGridPlanner.blocks(schedule, 1).map { it.item.kcm })
    }

    @Test
    @DisplayName("周网格：淡化块不压在本周的实块上（同一格只画本周那条）")
    fun gridBlocksDimmedNeverCoversActive() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                course(name = "单周项目", day = 2, start = "1", end = "2", weeks = "1-15周(单)"),
                course(name = "双周项目", day = 2, start = "1", end = "2", weeks = "2-16周(双)"),
            ),
        )

        val even = ScheduleGridPlanner.blocks(schedule, 14)
        assertEquals(listOf("双周项目"), even.map { it.item.kcm }, "第 14 周只该画双周那条")
        assertTrue(even.single().active)

        val odd = ScheduleGridPlanner.blocks(schedule, 13)
        assertEquals(listOf("单周项目"), odd.map { it.item.kcm }, "第 13 周只该画单周那条")

        // 两条都不在本周时，淡化块照常出现（用户要知道这门课存在）。
        val empty = SemesterSchedule(theorySchedule = listOf(course(name = "只在第 3 周", weeks = "3周")))
        val week9 = ScheduleGridPlanner.blocks(empty, 9)
        assertEquals(listOf("只在第 3 周"), week9.map { it.item.kcm })
        assertFalse(week9.single().active)
    }

    @Test
    @DisplayName("周网格：同一天按起始节排序，空课表返回空")
    fun gridBlocksSortedByDayAndSection() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                course(name = "晚", day = 2, start = "9", end = "10"),
                course(name = "早", day = 2, start = "1", end = "2"),
                course(name = "周三", day = 3, start = "1", end = "2"),
            ),
        )
        assertEquals(listOf("早", "晚", "周三"), ScheduleGridPlanner.blocks(schedule, 1).map { it.item.kcm })
        assertTrue(ScheduleGridPlanner.blocks(null, 1).isEmpty())
        assertTrue(ScheduleGridPlanner.blocks(SemesterSchedule(), 1).isEmpty())
    }
}
