package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 全周学分拉取的**合并与失败可见性**契约（#126 / #120 评审 M3）。
 *
 * 旧实现在全部周都失败时直接 `if (merged.isEmpty()) return`：不写运行日志、不置失败标记，
 * 界面继续用「按节数近似」的学分 —— 用户唯一能察觉的方式是洞察卡数字悄悄变了。
 * 这里把「这一轮到底拉到几周」做成纯函数，并**永远**给出可落盘的事件文案。
 */
class CourseMetaSyncTest {

    private fun meta(kch: String, kcm: String, credits: Double) =
        CourseMeta(kch = kch, kcm = kcm, credits = credits, hours = 48)

    private fun ok(vararg metas: CourseMeta): CourseMetaSync.Round =
        CourseMetaSync.Round.Success(metas.toList())

    private fun fail(reason: String): CourseMetaSync.Round = CourseMetaSync.Round.Failure(reason)

    @Test
    @DisplayName("全部周都成功：不是降级，事件写明几门课")
    fun allRoundsSucceed() {
        val result = CourseMetaSync.merge(listOf(ok(meta("A", "高等数学", 5.0)), ok(meta("B", "线性代数", 3.0))))
        assertEquals(2, result.metas.size)
        assertFalse(result.degraded)
        assertEquals(2, result.okRounds)
        assertEquals(0, result.failedRounds)
        assertTrue(result.event.contains("2 门真实学分"), result.event)
        assertTrue(result.event.contains("2/2 周有响应"), result.event)
    }

    @Test
    @DisplayName("全部周都失败：必须给出 degraded 与一条可见事件，绝不静默返回")
    fun allRoundsFailedIsVisible() {
        val result = CourseMetaSync.merge(listOf(fail("超时"), fail("401"), fail("空响应")))
        assertTrue(result.metas.isEmpty())
        assertTrue(result.degraded, "全部失败必须标记为降级")
        assertEquals(0, result.okRounds)
        assertEquals(3, result.failedRounds)
        assertTrue(result.event.contains("0/3 周有响应"), result.event)
        assertTrue(result.event.contains("失败"), result.event)
        assertTrue(result.event.isNotBlank())
        // 失败事件里要留下第一条具体原因，否则排查只能靠猜。
        assertTrue(result.event.contains("超时"), result.event)
    }

    @Test
    @DisplayName("部分周失败：仍是降级，但保留已拿到的学分")
    fun partialFailureKeepsWhatSucceeded() {
        val result = CourseMetaSync.merge(listOf(ok(meta("A", "高等数学", 5.0)), fail("超时")))
        assertEquals(1, result.metas.size)
        assertTrue(result.degraded)
        assertTrue(result.event.contains("1/2 周有响应"), result.event)
    }

    @Test
    @DisplayName("同一门课多周重复出现：按课号去重取最高学分，不会相加")
    fun dedupesByCourseCode() {
        val result = CourseMetaSync.merge(
            listOf(ok(meta("A", "高等数学", 4.0)), ok(meta("A", "高等数学", 5.0))),
        )
        assertEquals(1, result.metas.size)
        assertEquals(5.0, result.metas[0].credits, 1e-9)
    }

    @Test
    @DisplayName("空输入：没有周可拉也算降级，不能显示成「学分已就绪」")
    fun emptyRoundsIsDegraded() {
        val result = CourseMetaSync.merge(emptyList())
        assertTrue(result.metas.isEmpty())
        assertTrue(result.degraded)
        assertEquals(0, result.totalRounds)
        assertTrue(result.event.isNotBlank())
    }

    @Test
    @DisplayName("降级文案要能直接放进入口日志：不含身份字段，只说周数与原因")
    fun eventCarriesNoIdentityFields() {
        val result = CourseMetaSync.merge(listOf(fail("xm=张三 xh=202400000001 超时")))
        for (forbidden in listOf("张三", "202400000001")) {
            assertFalse(result.event.contains(forbidden), "事件里出现身份字段：${result.event}")
        }
    }

    @Test
    @DisplayName("200 且课程列表为空是没课的周，不算降级；非 2xx 仍是失败")
    fun emptyWeekIsSuccessAndHttpErrorIsFailure() {
        val emptyWeek = CourseMetaSync.classify(200, emptyList(), 18)
        assertTrue(emptyWeek is CourseMetaSync.Round.Success)
        val httpError = CourseMetaSync.classify(500, emptyList(), 3)
        assertTrue(httpError is CourseMetaSync.Round.Failure)
        val merged = CourseMetaSync.merge(
            listOf(ok(meta("A", "高等数学", 5.0)), emptyWeek, httpError),
        )
        assertEquals(1, merged.failedRounds)
        assertEquals(2, merged.okRounds)
        assertTrue(merged.degraded)
        val onlyEmpty = CourseMetaSync.merge(listOf(emptyWeek, CourseMetaSync.classify(200, emptyList(), 19)))
        assertFalse(onlyEmpty.degraded, "假期周和学期尾巴的空列表不能把学分标成没拉到")
    }

    @Test
    @DisplayName("周数是调用方给的：拿 1..maxWeek 的窗口，超过 30 也会被夹住")
    fun weeksWindowIsBounded() {
        assertEquals(20, CourseMetaSync.boundedWeeks(20))
        assertEquals(30, CourseMetaSync.boundedWeeks(99))
        assertEquals(1, CourseMetaSync.boundedWeeks(0))
    }
}
