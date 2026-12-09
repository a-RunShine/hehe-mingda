package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 自动值守总开关与「改配置后立刻重排今日时段」的纯 JVM 契约。
 *
 * 这两条都不碰 Android：dutyEnabled 是领域配置值，replanSnapshot 是纯函数。
 */
class AutoDutyConfigTest {

    private val now: LocalDateTime = LocalDateTime.of(2026, 11, 26, 7, 0)

    private fun course(kssj: String, jssj: String, jasmc: String = "BS-241") = CourseScheduleItem(
        kcm = "线性代数Ⅰ",
        kbid = "KB1",
        jxbid = "JX1",
        kssj = kssj,
        jssj = jssj,
        jasmc = jasmc,
        skxq = 4,
    )

    private fun snapshot(courses: List<CourseScheduleItem>, spans: List<WindowSpan> = emptyList()) =
        DailyScheduleSnapshot(
            date = LocalDate.of(2026, 11, 26),
            term = "2026-2027-1",
            week = 13,
            todayCourses = courses,
            spans = spans,
        )

    @Test
    @DisplayName("dutyEnabled 冷启动默认关闭，内置配置同样关闭（#91）")
    fun dutyEnabledDefaultsOff() {
        assertFalse(SignerConfig().dutyEnabled, "新装默认必须是关闭：不能背着用户自动签到")
        assertFalse(SignerConfig.builtIn().withRoomsConfirmed().dutyEnabled, "内置配置也必须显式关闭")
        // 红证明的另一半：显式开启必须真的生效，否则上面的 false 可以是「恒假」。
        assertTrue(SignerConfig(dutyEnabled = true).dutyEnabled)
        assertTrue(SignerConfig.builtIn().withRoomsConfirmed().copy(dutyEnabled = true).dutyEnabled)
    }

    @Test
    @DisplayName("replanSnapshot 用当前配置重算时段，保留日期/学期/周次/课表项")
    fun replanSnapshotRecomputesSpansOnly() {
        val courses = listOf(course("08:00", "09:35"))
        val stale = snapshot(courses, spans = listOf(WindowSpan(now, now.plusHours(1), emptyList())))
        val config = SignerConfig(
            wakeLeadMinutes = 5,
            mergeGapMinutes = 10,
            beforeMinutes = 10,
            afterMinutes = 5,
        )
        val replanned = CourseSchedulePlanner.replanSnapshot(stale, config, now)

        assertEquals(stale.date, replanned.date)
        assertEquals(stale.term, replanned.term)
        assertEquals(stale.week, replanned.week)
        assertEquals(stale.todayCourses, replanned.todayCourses)
        val expected = CourseSchedulePlanner.buildWindowSpansDetailed(
            courses,
            now,
            config.wakeLeadMinutes,
            config.mergeGapMinutes,
            config.windowPolicy(),
            config.roomRegistry(),
        ).spans
        assertEquals(expected, replanned.spans)
        // 红证明：不是把旧 spans 原样留下。
        assertTrue(replanned.spans.isNotEmpty())
        assertTrue(replanned.spans != stale.spans)
    }

    @Test
    @DisplayName("replanSnapshot 对缓冲/唤醒提前量的变化立即敏感")
    fun replanSnapshotReflectsTimingChanges() {
        val courses = listOf(course("08:00", "09:35"))
        val snapshot = snapshot(courses)
        val smallLead = SignerConfig(wakeLeadMinutes = 5, beforeMinutes = 10, afterMinutes = 5)
        val bigLead = SignerConfig(wakeLeadMinutes = 15, beforeMinutes = 20, afterMinutes = 15)
        val a = CourseSchedulePlanner.replanSnapshot(snapshot, smallLead, now).spans.single()
        val b = CourseSchedulePlanner.replanSnapshot(snapshot, bigLead, now).spans.single()
        // 提前量 +10、前缓冲 +10 -> wakeAt 恰好早 20 分钟；后缓冲 +10 -> stopAt 晚 10 分钟。
        assertEquals(java.time.Duration.ofMinutes(20), java.time.Duration.between(b.wakeAt, a.wakeAt))
        assertEquals(java.time.Duration.ofMinutes(10), java.time.Duration.between(a.stopAt, b.stopAt))
    }
}
