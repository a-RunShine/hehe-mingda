package edu.swun.aci.app

import edu.swun.aci.app.ui.app.buildTodayRows
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.SemesterSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 三页壳的「今日课表」组装契约（JVM 单测，不需要设备）。
 *
 * 这里钉的是最容易出错的三件事：是否只取当天、是否只取本周、节次坏掉时是否跳过。
 */
class TodayRowsTest {

    private fun course(
        name: String,
        day: Int,
        start: String,
        end: String,
        weeks: String = "1-20",
        room: String = "BX-202",
        teacher: String = "",
    ) = CourseScheduleItem(
        kcm = name,
        kbid = "KB",
        jxbid = "JXB",
        jasmc = room,
        skxq = day,
        ksjc = start,
        jsjc = end,
        zcmc = weeks,
        jsxm = teacher,
    )

    @Test
    fun `没有课表时返回空列表`() {
        assertTrue(buildTodayRows(null, 1, 1).isEmpty())
    }

    @Test
    fun `只取当天并按起始节排序`() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                course("晚间课", 2, "9", "11"),
                course("上午课", 2, "1", "2"),
                course("别的天", 3, "1", "2"),
            ),
        )
        val rows = buildTodayRows(schedule, 1, 2)
        assertEquals(listOf("上午课", "晚间课"), rows.map { it.name })
        assertEquals(listOf("08:30", "19:00"), rows.map { it.startTime })
    }

    @Test
    fun `非本周课程不出现`() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(course("第 3 周才上", 1, "1", "2", weeks = "3")),
        )
        assertTrue(buildTodayRows(schedule, 1, 1).isEmpty())
        assertEquals(1, buildTodayRows(schedule, 3, 1).size)
    }

    @Test
    fun `节次解析不出来时跳过该条而不是编一个时间`() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                course("空节次", 1, "", ""),
                course("越界节次", 1, "12", "13"),
                course("正常课", 1, "3", "4"),
            ),
        )
        val rows = buildTodayRows(schedule, 1, 1)
        assertEquals(listOf("正常课"), rows.map { it.name })
        assertEquals("10:25", rows.first().startTime)
    }

    @Test
    fun `教师姓名带进今日行，上游没给就留空`() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                course("有老师", 1, "1", "2", teacher = "张三"),
                course("没老师", 1, "3", "4"),
            ),
        )
        val rows = buildTodayRows(schedule, 1, 1)

        assertEquals("张三", rows[0].teacher)
        assertEquals("上游没给教师就留空，不编一个", "", rows[1].teacher)
    }

    @Test
    fun `调课表里的课程同样计入当天`() {
        val schedule = SemesterSchedule(
            changeSchedule = listOf(course("调课来的", 1, "5", "6")),
        )
        assertEquals(listOf("调课来的"), buildTodayRows(schedule, 1, 1).map { it.name })
    }
}
