package edu.swun.aci.app.ui.campus.calendar

import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.SemesterSchedule
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 校历的「有课日 / 当天课程」复用课表周次解析（#354）。
 *
 * 这里不测界面，只钉住：周次来自 `WeekResolver`（`zcmc` 的奇偶、范围都生效），
 * 星期过滤、节次排序与节次文案正确；调课表也参与判定。
 */
class CalendarScheduleAdapterTest {

    private val monday = LocalDate.parse("2026-09-14") // 秋季第 3 周周一

    private val schedule = SemesterSchedule(
        theorySchedule = listOf(
            CourseScheduleItem(
                kcm = "高等数学",
                skxq = 1,
                ksjc = "1",
                jsjc = "2",
                jasmc = "BX-202",
                kssj = "08:30",
                zcmc = "1-16周",
            ),
            CourseScheduleItem(
                kcm = "大学英语",
                skxq = 1,
                ksjc = "5",
                jsjc = "6",
                jasmc = "H-302",
                kssj = "14:00",
                zcmc = "1-16周",
            ),
            CourseScheduleItem(
                kcm = "线性代数",
                skxq = 1,
                ksjc = "3",
                jsjc = "4",
                jasmc = "BX-109",
                kssj = "10:25",
                zcmc = "1-5周(单)",
            ),
            CourseScheduleItem(kcm = "", skxq = 1, ksjc = "7", zcmc = "1-16周"),
        ),
        changeSchedule = listOf(
            CourseScheduleItem(
                kcm = "软件工程实训",
                skxq = 1,
                ksjc = "9",
                jsjc = "10",
                jasmc = "BS-226",
                kssj = "19:00",
                zcmc = "3周",
            ),
        ),
    )

    @Test
    fun weeksComeFromWeekResolver() {
        val source = SemesterCalendarCourses(schedule, "2026-2027-1")
        val week3 = source.coursesOn(monday, 3)
        assertEquals(4, week3.size)
        assertTrue(week3.any { it.name == "高等数学" })

        assertTrue("1-16 周之外的周不应有课", source.coursesOn(monday, 17).isEmpty())
    }

    @Test
    fun oddWeekRuleApplies() {
        val source = SemesterCalendarCourses(schedule, "2026-2027-1")
        val week4 = source.coursesOn(monday.plusWeeks(1), 4)
        assertTrue("单周课不应出现在第 4 周", week4.none { it.name == "线性代数" })
        assertTrue(week4.any { it.name == "高等数学" })
    }

    @Test
    fun weekdayFilter() {
        val source = SemesterCalendarCourses(schedule, "2026-2027-1")
        assertTrue(source.coursesOn(monday.plusDays(1), 3).isEmpty())
    }

    @Test
    fun sortedBySectionWithScheduleCopy() {
        val source = SemesterCalendarCourses(schedule, "2026-2027-1")
        val names = source.coursesOn(monday, 3).map { it.name }
        assertEquals(listOf("高等数学", "线性代数", "大学英语", "软件工程实训"), names)

        val math = source.coursesOn(monday, 3).first { it.name == "高等数学" }
        assertEquals("1–2 节", math.section)
        assertEquals("08:30", math.time)
        assertEquals("BX-202", math.room)
    }

    @Test
    fun changeScheduleCountsToo() {
        val source = SemesterCalendarCourses(schedule, "2026-2027-1")
        // 调课条目只在第 3 周出现；第 4 周不应再有它。
        assertTrue(source.coursesOn(monday, 3).any { it.name == "软件工程实训" })
        assertTrue(source.coursesOn(monday.plusWeeks(1), 4).none { it.name == "软件工程实训" })
    }
}
