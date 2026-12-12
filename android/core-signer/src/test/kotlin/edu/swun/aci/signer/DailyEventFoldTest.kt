package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 共享折叠口（#23 / Spec #21）：同一原因的重复诊断行合并计数，结论逐条保留。
 *
 * 断言的都是展示行为（行数、次数、首时刻、丢弃），不锁定内部计数器与私有调用顺序。
 */
class DailyEventFoldTest {

    private fun unmatched(
        at: Long,
        course: String = "高等数学Ⅰ（上）(14)",
        slot: String = "10:25~11:10",
        jxbid: String = "524C096A51764017E0630C0EF00A76F3",
    ): DailyEvent = DailyEvent(
        atEpochMillis = at,
        kind = "course_info_unmatched",
        detail = "queryCourseInfo 未匹配到完整时段，保留 querySchedule 时段：" +
            course + " " + slot + " (jxbid=" + jxbid + ")",
    )

    @Test
    @DisplayName("#19 验收：同一时段 8 遍未匹配合并为 1 行附次数，时刻取首次")
    fun foldsEightIdenticalUnmatchedIntoOneRow() {
        val events = (0 until 8).map { index -> unmatched(at = 1_000L + index * 60_000L) }
        val folded = DailyEventFold.fold(events)
        assertEquals(1, folded.size, folded.toString())
        assertEquals(1_000L, folded.single().atEpochMillis, "时刻取首次出现时刻")
        assertEquals("course_info_unmatched", folded.single().kind)
        assertTrue(folded.single().detail.contains("×8"), folded.single().detail)
        assertTrue(folded.single().detail.contains("高等数学"), folded.single().detail)
    }

    @Test
    @DisplayName("不同课程 / 不同时段不串组：各保留一行")
    fun keepsDifferentCoursesSeparate() {
        val folded = DailyEventFold.fold(
            listOf(
                unmatched(at = 1_000L, course = "高等数学Ⅰ（上）(14)", slot = "10:25~11:10"),
                unmatched(at = 2_000L, course = "高等数学Ⅰ（上）(14)", slot = "08:30~09:15"),
                unmatched(at = 3_000L, course = "线性代数Ⅰ(06)", slot = "08:30~09:15",
                    jxbid = "525262DE59FD139AE0630B0EF00AED66"),
                unmatched(at = 4_000L, course = "高等数学Ⅰ（上）(14)", slot = "10:25~11:10"),
            ),
        )
        assertEquals(3, folded.size, folded.toString())
        val counts = folded.map { it.detail.substringAfterLast("×", "") }
        assertTrue(counts.contains("2"), folded.toString())
        // 首次出现顺序不变：第一组仍是 10:25 那节。
        assertEquals(1_000L, folded.first().atEpochMillis)
    }

    @Test
    @DisplayName("结论类逐条保留：已签、早间同步、自动重登结论不合并")
    fun neverMergesConclusions() {
        val events = listOf(
            DailyEvent(1_000L, "signed", "计算机组成原理(02) 7b872e35cdb74fe4"),
            DailyEvent(2_000L, "signed", "计算机组成原理(02) 7b872e35cdb74fe4"),
            DailyEvent(3_000L, "morning_sync", "今天 3 节课"),
            DailyEvent(4_000L, "morning_sync", "今天 3 节课"),
            DailyEvent(5_000L, "auto_relogin", "ok"),
            DailyEvent(6_000L, "auto_relogin", "ok"),
            DailyEvent(7_000L, "persist_failed", "快照写盘失败"),
            DailyEvent(8_000L, "persist_failed", "快照写盘失败"),
            DailyEvent(9_000L, "sign_failed", "提交未成功"),
            DailyEvent(10_000L, "sign_failed", "提交未成功"),
        )
        val folded = DailyEventFold.fold(events)
        assertEquals(events.size, folded.size, folded.toString())
        assertFalse(folded.any { it.detail.contains("×") }, folded.toString())
    }

    @Test
    @DisplayName("内部拼数据过程行展示时丢弃：merged / teacher 不进记录页与上报文本")
    fun dropsInternalMergeAndTeacherRows() {
        val events = listOf(
            DailyEvent(1_000L, "course_info_merged", "querySchedule 12 条 + queryCourseInfo 并集，新增 0 条"),
            DailyEvent(2_000L, "course_info_teacher", "本次并集补上教师姓名 0 条"),
            unmatched(at = 3_000L),
        )
        val folded = DailyEventFold.fold(events)
        assertEquals(1, folded.size, folded.toString())
        assertEquals("course_info_unmatched", folded.single().kind)
    }

    @Test
    @DisplayName("同教室的楼栋估算提示按教室合并，不同时段按签到活动合并")
    fun mergesByRoomAndActivity() {
        val folded = DailyEventFold.fold(
            listOf(
                DailyEvent(1_000L, "room_building_estimate", "教室 M-222 走楼栋估算（明德楼），本次提交。"),
                DailyEvent(2_000L, "room_building_estimate", "教室 M-222 走楼栋估算（明德楼），本次提交。"),
                DailyEvent(3_000L, "room_building_estimate", "教室 BX-202 走楼栋估算（博学楼），本次提交。"),
                DailyEvent(4_000L, "check_allow_sign", "activity=aaa http=200 status=IS_ALLOW"),
                DailyEvent(5_000L, "check_allow_sign", "activity=aaa http=200 status=IS_ALLOW"),
                DailyEvent(6_000L, "check_allow_sign", "activity=bbb http=200 status=IS_ALLOW"),
            ),
        )
        assertEquals(4, folded.size, folded.toString())
        val estimate = folded.filter { it.kind == "room_building_estimate" }
        assertEquals(2, estimate.size)
        assertTrue(estimate.first { it.detail.contains("M-222") }.detail.contains("×2"))
        val probe = folded.filter { it.kind == "check_allow_sign" }
        assertEquals(2, probe.size)
        assertTrue(probe.first { it.detail.contains("activity=aaa") }.detail.contains("×2"))
    }

    @Test
    @DisplayName("分组看的是脱敏后的展示行：仅身份不同的两行本来就是同一行")
    fun groupsOnScrubbedDisplayRows() {
        val folded = DailyEventFold.fold(
            listOf(
                DailyEvent(1_000L, "check_allow_sign", "activity=aaa http=200 xm=\"测试甲同学\""),
                DailyEvent(2_000L, "check_allow_sign", "activity=aaa http=200 xm=\"测试乙同学\""),
            ),
        )
        assertEquals(1, folded.size, folded.toString())
        assertTrue(folded.single().detail.contains("×2"), folded.single().detail)
        assertFalse(folded.single().detail.contains("测试甲"), folded.single().detail)
        assertFalse(folded.single().detail.contains("测试乙"), folded.single().detail)
    }

    @Test
    @DisplayName("文本行折叠：8 行 kind 行合并为 1 行，内部行丢弃，结论行保留")
    fun foldsDisplayLines() {
        val lines = (0 until 8).map {
            "course_info_unmatched: queryCourseInfo 未匹配到完整时段，保留 querySchedule 时段：" +
                "高等数学Ⅰ（上）(14) 10:25~11:10 (jxbid=524C096A51764017E0630C0EF00A76F3)"
        } + listOf(
            "course_info_merged: querySchedule 12 条 + queryCourseInfo 并集，新增 0 条，合计 12 条",
            "course_info_teacher: 本次并集补上教师姓名 0 条",
            "signed: 计算机组成原理(02) 7b872e35cdb74fe4",
            "signed: 计算机组成原理(02) 7b872e35cdb74fe4",
            "morning_sync: 今天 3 节课",
        )
        val folded = DailyEventFold.foldLines(lines)
        assertEquals(4, folded.size, folded.toString())
        assertTrue(folded.first().startsWith("course_info_unmatched: "), folded.toString())
        assertTrue(folded.first().endsWith("×8"), folded.toString())
        assertFalse(folded.any { it.startsWith("course_info_merged") }, folded.toString())
        assertFalse(folded.any { it.startsWith("course_info_teacher") }, folded.toString())
        assertEquals(2, folded.count { it.startsWith("signed:") })
    }

    @Test
    @DisplayName("文本行重复折叠不叠次数：×8 再折仍是 ×8")
    fun foldLinesIsIdempotent() {
        val once = DailyEventFold.foldLines(
            (0 until 8).map { "course_info_unmatched: 同一时段 (jxbid=ABCDEF01)" },
        )
        assertEquals(1, once.size)
        val twice = DailyEventFold.foldLines(once)
        assertEquals(once, twice)
    }

    private fun idleProbe(clock: String, round: Int, health: String = "ok"): String =
        clock + " 第 " + round + " 轮探测（计算机组成原理(02)）：暂无待签活动 · 健康 " + health

    @Test
    @DisplayName("#24 / issue 19：连续 30 轮空闲探测合并为 1 行附次数，时刻取段首")
    fun foldsThirtyConsecutiveIdleProbesIntoOneRow() {
        val lines = (117..146).map { round ->
            val total = 46 * 60 + 44 + (round - 117) * 7
            val clock = "08:" + String.format("%02d", total / 60) + ":" + String.format("%02d", total % 60)
            idleProbe(clock, round)
        }
        val folded = DailyEventFold.foldRunLines(lines)
        assertEquals(1, folded.size, folded.toString())
        assertTrue(folded.single().endsWith("×30"), folded.toString())
        assertTrue(folded.single().startsWith("08:46:44"), folded.toString())
        assertTrue(folded.single().contains("第 117 轮"), folded.toString())
        assertTrue(folded.single().contains("计算机组成原理(02)"), folded.toString())
    }

    @Test
    @DisplayName("结论行切断连续段：前后两段各算各的，结论逐条保留")
    fun conclusionsSplitIdleRuns() {
        val lines = listOf(
            idleProbe("08:46:44", 117),
            idleProbe("08:46:52", 118),
            "08:47:00 签到了：7b872e35cdb74fe4（本窗口第 1 次）",
            idleProbe("08:47:10", 120),
            idleProbe("08:47:20", 121),
        )
        val folded = DailyEventFold.foldRunLines(lines)
        assertEquals(3, folded.size, folded.toString())
        assertTrue(folded[0].endsWith("×2"), folded.toString())
        assertEquals("08:47:00 签到了：7b872e35cdb74fe4（本窗口第 1 次）", folded[1])
        assertTrue(folded[2].endsWith("×2"), folded.toString())
        assertTrue(folded[2].contains("第 120 轮"), folded.toString())
    }

    @Test
    @DisplayName("健康状态变化另起一段：ok 与异常不合并")
    fun healthChangeStartsNewRun() {
        val folded = DailyEventFold.foldRunLines(
            listOf(
                idleProbe("08:46:44", 117, "ok"),
                idleProbe("08:46:52", 118, "rushi_blocked"),
            ),
        )
        assertEquals(2, folded.size, folded.toString())
        assertFalse(folded.any { it.contains("×") }, folded.toString())
    }

    @Test
    @DisplayName("不同课程不合并：各留一段")
    fun differentCoursesDoNotMerge() {
        val folded = DailyEventFold.foldRunLines(
            listOf(
                "08:46:44 第 117 轮探测（计算机组成原理(02)）：暂无待签活动 · 健康 ok",
                "08:46:52 第 118 轮探测（线性代数Ⅰ(06)）：暂无待签活动 · 健康 ok",
            ),
        )
        assertEquals(2, folded.size, folded.toString())
    }

    @Test
    @DisplayName("运行行重复折叠不叠次数：×30 再折仍是 ×30")
    fun foldRunLinesIsIdempotent() {
        val once = DailyEventFold.foldRunLines((117..146).map { idleProbe("08:46:44", it) })
        assertEquals(1, once.size)
        assertTrue(once.single().endsWith("×30"), once.toString())
        assertEquals(once, DailyEventFold.foldRunLines(once))
    }
}
