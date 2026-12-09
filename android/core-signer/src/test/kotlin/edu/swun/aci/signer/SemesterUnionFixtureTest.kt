package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * fix11：真机两份快照（querySchedule 第 14 周网格 + queryCourseInfo 全量分组）的并集回归。
 *
 * fixture 取自 #123 的 `fix11_union.json`，13 条 theory 覆盖了四种合并分支：
 * 四键全等 / jxbid 退化 / kch+kxh 回退 / 仅 info 侧存在。这里钉的是**并集之后**的
 * 可观察结果，不是内部实现：#127 明确要求「原有有效 kssj/jssj 在任何合并分支下保持原样」。
 */
class SemesterUnionFixtureTest {

    private val fixture = ContractFixtures.loadAndroid("fix11_union.json")

    private fun run(): UnionScheduleResult {
        val theory = ScheduleJson.parseCourses(fixture.arr("theory"))
        val info = JsonPlain.toPlain(fixture["courseInfo"])
        return CourseSchedulePlanner.unionWithCourseInfo(
            SemesterSchedule(theorySchedule = theory, changeSchedule = emptyList()),
            info,
        )
    }

    @Test
    @DisplayName("13 条 theory 的 kssj/jssj 一字不改（契约：只补空字段）")
    fun everyOriginalBoundarySurvives() {
        val original = ScheduleJson.parseCourses(fixture.arr("theory"))
        val result = run()

        assertEquals(original.size, result.schedule.theorySchedule.take(original.size).size)
        original.forEachIndexed { index, before ->
            val after = result.schedule.theorySchedule[index]
            assertEquals(before.kbid, after.kbid, "第 " + index + " 条并集后换了课，顺序被搅乱")
            assertEquals(before.kssj, after.kssj, "第 " + index + " 条的 kssj 被改写了")
            assertEquals(before.jssj, after.jssj, "第 " + index + " 条的 jssj 被改写了")
        }
    }

    @Test
    @DisplayName("并集后没有重复课：同一 kbid 不会出现两次")
    fun noDuplicatedOccurrences() {
        val result = run()
        val withKbid = result.schedule.items().map { it.kbid }.filter { it.isNotBlank() }
        assertEquals(withKbid.size, withKbid.toSet().size, "出现重复 kbid：" + withKbid.groupBy { it }.filter { it.value.size > 1 })
    }

    @Test
    @DisplayName("info 侧独有的单周资源库 03 会被追加，双周团队沟通仍在 theory 网格里")
    fun infoOnlyOddSlotIsAdded() {
        val result = run()

        val odd = result.schedule.items().single { it.kch == "56050465" && it.kxh == "03" }
        assertEquals(4, odd.skxq)
        assertEquals("9", odd.ksjc)
        assertEquals("10", odd.jsjc)
        assertEquals("BX-201", odd.jasmc)
        assertEquals("1-15周(单)", odd.zcmc)
        assertEquals("19:00", odd.kssj)
        assertEquals("20:35", odd.jssj)

        assertTrue(result.schedule.items().any { it.kch == "56050389" && it.kxh == "01" })
    }

    @Test
    @DisplayName("周次过滤：第 14 周（双周）排除单周资源库 03，第 13 周（单周）保留")
    fun weekFilterStillWorks() {
        val result = run()
        val isOdd: (CourseScheduleItem) -> Boolean = { it.kch == "56050465" && it.kxh == "03" }
        val isTeam: (CourseScheduleItem) -> Boolean = { it.kch == "56050389" && it.kxh == "01" }

        assertFalse(InsightEngine.weekCourses(result.schedule, 14).any(isOdd))
        assertTrue(InsightEngine.weekCourses(result.schedule, 13).any(isOdd))
        assertTrue(InsightEngine.weekCourses(result.schedule, 14).any(isTeam))
        assertFalse(InsightEngine.weekCourses(result.schedule, 13).any(isTeam))
    }

    @Test
    @DisplayName("fixture 没带 jsxm 时，并集不会凭空造出教师姓名")
    fun teacherIsNotInvented() {
        val result = run()
        assertTrue(
            result.schedule.items().all { it.jsxm.isBlank() },
            "fixture 里根本没有 jsxm，不该有任何一条冒出一个名字：" +
                result.schedule.items().filter { it.jsxm.isNotBlank() }.map { it.kcm to it.jsxm },
        )
        assertEquals(0, result.teacherFilled)
    }

    @Test
    @DisplayName("并集规模：13 条原有 + info 独有条目，且 added 与库内可解释")
    fun unionSizeIsExplained() {
        val result = run()
        assertEquals(13 + result.added.size, result.schedule.items().size)
        assertEquals(
            result.added.size,
            result.schedule.theorySchedule.drop(13).size,
            "新增条目必须全部落在 theory 之后",
        )
        assertTrue(result.added.isNotEmpty(), "fixture 里确实有 info 独有教学班")
    }
}
