package edu.swun.aci.campus.scores

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CreditSummaryTest {

    private fun course(
        name: String,
        category: String,
        credits: Double,
        score: Double? = null,
        grade: String? = null,
        code: String = "",
        invalidated: Boolean = false,
        termId: String = "2024-2025-1",
        termName: String = "2024-2025 第1学期",
    ) = ScoreCourse(
        name = name,
        category = category,
        credits = credits,
        score = score,
        grade = grade,
        courseCode = code,
        invalidated = invalidated,
        termId = termId,
        termName = termName,
    )

    @Test
    fun `通过判定_数值六十分边界与等级制排除词`() {
        assertTrue(CreditRules.isPassed(course("A", "必修", 1.0, score = 60.0)))
        assertFalse(CreditRules.isPassed(course("B", "必修", 1.0, score = 59.9)))
        assertTrue(CreditRules.isPassed(course("C", "必修", 1.0, grade = "优秀")))
        assertTrue(CreditRules.isPassed(course("D", "必修", 1.0, grade = "合格")))
        assertFalse(CreditRules.isPassed(course("E", "必修", 1.0, grade = "不及格")))
        assertFalse(CreditRules.isPassed(course("F", "必修", 1.0, grade = "不合格")))
        assertFalse(CreditRules.isPassed(course("G", "必修", 1.0, grade = "未通过")))
        assertFalse(CreditRules.isPassed(course("H", "必修", 1.0, grade = "F")))
        assertFalse(CreditRules.isPassed(course("I", "必修", 1.0, grade = "缺考")))
        assertFalse(CreditRules.isPassed(course("J", "必修", 1.0, grade = "缓考")))
        assertFalse(CreditRules.isPassed(course("K", "必修", 1.0, grade = "取消")))
        assertFalse(CreditRules.isPassed(course("L", "必修", 1.0, score = 90.0, invalidated = true)))
        assertFalse(CreditRules.isPassed(course("M", "必修", 1.0)))
    }

    @Test
    fun `补考重修按课程代码去重只计一次_取最高成绩展示`() {
        val summary = CreditSummaryCalculator.summarize(
            listOf(
                course("高等数学", "专业必修课", 4.0, score = 55.0, code = "A001"),
                course("高等数学", "专业必修课", 4.0, score = 88.0, code = "A001", termId = "2024-2025-2"),
                course("高等数学", "专业必修课", 4.0, score = 92.0, code = "A001", termId = "2025-2026-1"),
            ),
        )
        assertEquals(4.0, summary.totalEarnedCredits)
        assertEquals(1, summary.passedCourseCount)
        val detail = summary.groups.single().courses.single()
        assertEquals(92.0, detail.score)
    }

    @Test
    fun `没有课程代码时按规范化课程名去重`() {
        val summary = CreditSummaryCalculator.summarize(
            listOf(
                course("大学 英语", "通识必修课", 2.0, score = 70.0),
                course("大学英语", "通识必修课", 2.0, score = 85.0, termId = "2024-2025-2"),
            ),
        )
        assertEquals(2.0, summary.totalEarnedCredits)
        assertEquals(85.0, summary.groups.single().courses.single().score)
    }

    @Test
    fun `顶层三类归组_实践优先于选修和必修`() {
        assertEquals(CreditTopGroup.PRACTICE, CreditRules.topGroupOf("实践必修课"))
        assertEquals(CreditTopGroup.PRACTICE, CreditRules.topGroupOf("专业实验课"))
        assertEquals(CreditTopGroup.PRACTICE, CreditRules.topGroupOf("毕业设计"))
        assertEquals(CreditTopGroup.ELECTIVE, CreditRules.topGroupOf("专业选修课"))
        assertEquals(CreditTopGroup.REQUIRED, CreditRules.topGroupOf("公共基础课"))
        assertEquals(CreditTopGroup.REQUIRED, CreditRules.topGroupOf("学位课"))
        assertEquals(CreditTopGroup.OTHER, CreditRules.topGroupOf("其他课程"))

        val summary = CreditSummaryCalculator.summarize(
            listOf(
                course("数学", "公共基础课", 4.0, score = 80.0),
                course("电影鉴赏", "通识选修课", 2.0, score = 90.0),
                course("物理实验", "实践必修课", 1.0, score = 85.0),
                course("讲座", "其他", 0.5, score = 70.0),
            ),
        )
        assertEquals(4.0, summary.topTotal(CreditTopGroup.REQUIRED))
        assertEquals(2.0, summary.topTotal(CreditTopGroup.ELECTIVE))
        assertEquals(1.0, summary.topTotal(CreditTopGroup.PRACTICE))
        assertEquals(0.5, summary.topTotal(CreditTopGroup.OTHER))
        assertEquals(7.5, summary.totalEarnedCredits)
    }

    @Test
    fun `挂科与作废课程不计入明细与学分`() {
        val summary = CreditSummaryCalculator.summarize(
            listOf(
                course("已过", "专业必修课", 3.0, score = 75.0, code = "P1"),
                course("挂科", "专业必修课", 3.0, score = 40.0, code = "P2"),
                course("作废", "专业必修课", 3.0, score = 95.0, code = "P3", invalidated = true),
                course("待出分", "专业必修课", 3.0, code = "P4"),
            ),
        )
        assertEquals(3.0, summary.totalEarnedCredits)
        assertEquals(listOf("已过"), summary.groups.single().courses.map { it.name })
    }

    @Test
    fun `最低毕业学分与自定义目标达标判定`() {
        val courses = listOf(
            course("数学", "公共基础课", 50.0, score = 80.0, code = "M1"),
            course("专业课", "专业必修课", 100.0, score = 85.0, code = "M2"),
            course("选修", "专业选修课", 5.0, score = 90.0, code = "M3"),
        )
        val summary = CreditSummaryCalculator.summarize(
            courses = courses,
            schoolCategoryRequirements = mapOf("公共基础课" to 50.0),
            customTargets = mapOf("专业必修课" to 120.0, "专业选修课" to 5.0),
            minGraduationCredits = 160.5,
        )
        assertEquals(160.5, summary.minGraduationCredits)
        assertEquals(155.0, summary.totalEarnedCredits)
        assertEquals(155.0 / 160.5, summary.graduationFraction!!, 1e-9)
        assertEquals(96, summary.graduationPercent)

        val public = summary.groups.first { it.name == "公共基础课" }
        assertEquals(50.0, public.targetCredits)
        assertEquals(true, public.targetMet)

        val major = summary.groups.first { it.name == "专业必修课" }
        assertEquals(120.0, major.targetCredits)
        assertEquals(false, major.targetMet)

        val elective = summary.groups.first { it.name == "专业选修课" }
        assertEquals(true, elective.targetMet)

        val untargeted = CreditSummaryCalculator.summarize(courses).groups.first()
        assertNull(untargeted.targetCredits)
        assertNull(untargeted.targetMet)
        assertNull(summary.groups.firstOrNull { it.name == "不存在" })
    }

    @Test
    fun `零要求与零目标不当作有效目标`() {
        val summary = CreditSummaryCalculator.summarize(
            courses = listOf(course("数学", "公共基础课", 4.0, score = 80.0, code = "M1")),
            schoolCategoryRequirements = mapOf("公共基础课" to 0.0),
            customTargets = mapOf("公共基础课" to 0.0),
            minGraduationCredits = 0.0,
        )
        assertNull(summary.minGraduationCredits)
        assertNull(summary.graduationFraction)
        assertNull(summary.groups.single().targetCredits)
    }

    @Test
    fun `自定义目标编解码保留有效值并忽略损坏项`() {
        val encoded = CreditTargetsCodec.encode(mapOf("专业必修课" to 80.0, "专业选修课" to 20.5))
        assertEquals(mapOf("专业必修课" to 80.0, "专业选修课" to 20.5), CreditTargetsCodec.decode(encoded))
        assertTrue(CreditTargetsCodec.decode("").isEmpty())
        assertTrue(CreditTargetsCodec.decode("not json").isEmpty())
        assertEquals(
            mapOf("专业必修课" to 80.0),
            CreditTargetsCodec.decode("""{"专业必修课":80,"坏":-1,"空":0,"x":"abc"}"""),
        )
    }
}
