package edu.swun.aci.signer

import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 整学期缓存兜底排班与双护栏（#154）。
 *
 * 每条断言都对应一个真实故障：
 *  - 没有今日快照但缓存还在 14 天内 -> 必须排得出窗口（否则那一天整天没人值守）；
 *  - 满 15 天 -> 必须显式 Expired 并停止兜底（否则按过期课表排幽灵闹钟）；
 *  - 日历越过学期总周数 -> 必须 Expired（否则寒暑假每天照排）；
 *  - 有没有缓存（Missing）与过期（Expired）不能混成一个 null。
 */
class FallbackSchedulePlannerTest {

    private fun date(text: String): LocalDate = LocalDate.parse(text)

    private fun course(
        name: String,
        kbid: String,
        weekday: Int,
        ksjc: String = "1",
        jsjc: String = "2",
        kssj: String = "08:30",
        jssj: String = "09:15",
        zcmc: String = "1-20周",
        jasmc: String = "BX-109",
    ) = CourseScheduleItem(
        kcm = name,
        kbid = kbid,
        jxbid = "JXB-" + kbid,
        kssj = kssj,
        jssj = jssj,
        jasmc = jasmc,
        skxq = weekday,
        ksjc = ksjc,
        jsjc = jsjc,
        zcmc = zcmc,
    )

    private fun cache(
        syncedOn: String = "2026-11-12",
        syncedWeek: Int = 12,
        courses: List<CourseScheduleItem> = listOf(
            course("高等数学", "KB-1", weekday = 4),
            course("大学物理", "KB-2", weekday = 4, ksjc = "3", jsjc = "4", kssj = "10:25", jssj = "11:10"),
            course("体育", "KB-3", weekday = 1),
        ),
    ) = SemesterFallbackCache(
        term = "2026-2027-1",
        syncedOn = date(syncedOn),
        syncedWeek = syncedWeek,
        schedule = SemesterSchedule(courses),
    )

    private val config = SignerConfig.builtIn().copy(rooms = emptyList())

    // ---------------------------------------------------------------- 有效派生

    @Test
    @DisplayName("14 天内且未超周：按日历周次过滤今日课，连堂按节次 table 延展下课时刻")
    fun derivesTodayCoursesAndExtendsConsecutiveEnd() {
        // 2026-11-12（周四，第 12 周）同步；2026-11-26（周四，第 14 周）打开。
        val outcome = SemesterFallbackPlanner.derive(
            cached = cache(),
            today = date("2026-11-26"),
            now = LocalDateTime.of(2026, 11, 26, 8, 0),
            config = config,
        )
        val valid = outcome as FallbackScheduleOutcome.Valid
        assertEquals(14, valid.rawWeek)
        assertEquals(14, valid.ageDays)
        assertEquals(2, valid.snapshot.todayCourses.size, "第 14 周周四只有两门课")
        assertEquals("高等数学", valid.snapshot.todayCourses.first().kcm)
        // 连堂：querySchedule 只给第 1 节下课 09:15，值班用的副本必须拉到第 2 节 10:05。
        assertEquals("10:05", valid.snapshot.todayCourses.first().jssj)
        assertEquals(2, valid.snapshot.spans.single().courses.size, "两门课都进同一段可签时段")
        // 第二节 10:25-11:10（按 jsjc 拉到第 4 节 12:00）+ afterMinutes 5 = 12:05。
        assertEquals(LocalDateTime.of(2026, 11, 26, 12, 5), valid.snapshot.spans.single().stopAt)
        assertEquals("2026-2027-1", valid.snapshot.term)
    }

    @Test
    @DisplayName("周次不在该课 zcmc 里的课不进今日课表")
    fun filtersByTeachingWeek() {
        val outcome = SemesterFallbackPlanner.derive(
            cached = cache(
                courses = listOf(
                    course("只上 1-8 周", "KB-A", weekday = 4, zcmc = "1-8周"),
                    course("只上 9-16 周", "KB-B", weekday = 4, zcmc = "9-16周"),
                ),
            ),
            today = date("2026-11-26"),
            now = LocalDateTime.of(2026, 11, 26, 8, 0),
            config = config,
        )
        val valid = outcome as FallbackScheduleOutcome.Valid
        assertEquals(listOf("只上 9-16 周"), valid.snapshot.todayCourses.map { it.kcm })
    }

    @Test
    @DisplayName("第 14 天仍然可用：护栏是「不超过 14 天」")
    fun day14IsStillAllowed() {
        val outcome = SemesterFallbackPlanner.derive(
            cached = cache(syncedOn = "2026-11-12", syncedWeek = 12),
            today = date("2026-11-26"),
            now = LocalDateTime.of(2026, 11, 26, 8, 0),
            config = config,
        )
        assertTrue(outcome is FallbackScheduleOutcome.Valid, outcome.toString())
        assertEquals(14L, (outcome as FallbackScheduleOutcome.Valid).ageDays)
    }

    // ---------------------------------------------------------------- 护栏

    @Test
    @DisplayName("满 15 天必须 Expired（AGE_EXCEEDED），不是 Missing 也不是 Valid")
    fun day15IsExpired() {
        val outcome = SemesterFallbackPlanner.derive(
            cached = cache(syncedOn = "2026-11-12", syncedWeek = 12),
            today = date("2026-11-27"),
            now = LocalDateTime.of(2026, 11, 27, 8, 0),
            config = config,
        )
        val expired = outcome as FallbackScheduleOutcome.Expired
        assertEquals(FallbackExpiry.AGE_EXCEEDED, expired.expiry)
        assertEquals(15L, expired.ageDays)
        // 红证明：同一份缓存早一天就是 Valid —— 差一天确实分了两种结局。
        assertTrue(
            SemesterFallbackPlanner.derive(
                cache(syncedOn = "2026-11-12", syncedWeek = 12),
                date("2026-11-26"),
                LocalDateTime.of(2026, 11, 26, 8, 0),
                config,
            ) is FallbackScheduleOutcome.Valid,
        )
    }

    @Test
    @DisplayName("日历越过学期总周数必须 Expired（WEEK_EXCEEDED），即使缓存还很新")
    fun weekBeyondMaxIsExpired() {
        // 第 19 周同步，13 天后（日历跨过 2 个周一 -> 第 21 周）—— 年龄没超，但周次必须拦。
        val outcome = SemesterFallbackPlanner.derive(
            cached = cache(syncedOn = "2026-11-26", syncedWeek = 19),
            today = date("2026-12-09"),
            now = LocalDateTime.of(2026, 12, 9, 8, 0),
            config = config,
        )
        val expired = outcome as FallbackScheduleOutcome.Expired
        assertEquals(FallbackExpiry.WEEK_EXCEEDED, expired.expiry)
        assertEquals(21, expired.rawWeek)
        assertEquals(20, expired.maxWeek)
    }

    @Test
    @DisplayName("周次护栏判的是「未夹上限的原始周次」：夹过就永远触发不了")
    fun weekGuardUsesUnclampedWeek() {
        // 同一天的 TeachingWeek.resolve 会夹到 20；护栏必须看到 24，因此必须 Expired。
        assertEquals(
            20,
            TeachingWeek.resolve(date("2026-11-26"), 19, date("2026-12-09"), 20),
            "展示周次应夹在 20",
        )
        assertEquals(21, TeachingWeek.resolveRaw(date("2026-11-26"), 19, date("2026-12-09")))
    }

    @Test
    @DisplayName("两条护栏同时越界时给出合并原因")
    fun bothExceededIsDistinguishable() {
        val outcome = SemesterFallbackPlanner.derive(
            cached = cache(syncedOn = "2026-11-12", syncedWeek = 12),
            today = date("2027-02-01"),
            now = LocalDateTime.of(2027, 2, 1, 8, 0),
            config = config,
        )
        assertEquals(
            FallbackExpiry.AGE_AND_WEEK_EXCEEDED,
            (outcome as FallbackScheduleOutcome.Expired).expiry,
        )
    }

    @Test
    @DisplayName("自定义 maxWeek 生效：学期 16 周时第 17 周就得停")
    fun customMaxWeekIsHonored() {
        val outcome = SemesterFallbackPlanner.derive(
            cached = cache(syncedOn = "2026-11-26", syncedWeek = 16),
            today = date("2026-12-02"),
            now = LocalDateTime.of(2026, 12, 2, 8, 0),
            config = config,
            guardrails = FallbackGuardrails(maxWeek = 16),
        )
        assertEquals(
            FallbackExpiry.WEEK_EXCEEDED,
            (outcome as FallbackScheduleOutcome.Expired).expiry,
        )
    }

    @Test
    @DisplayName("没有缓存时是 Missing，与 Expired 严格区分")
    fun missingIsDistinctFromExpired() {
        val missing = SemesterFallbackPlanner.derive(
            cached = null,
            today = date("2026-11-26"),
            now = LocalDateTime.of(2026, 11, 26, 8, 0),
            config = config,
        )
        assertEquals(FallbackScheduleOutcome.Missing, missing)
        assertFalse(missing is FallbackScheduleOutcome.Expired)
    }

    @Test
    @DisplayName("时钟被改早（today 早于 syncedOn）不产生负数年龄，也不误判过期")
    fun clockRewindDoesNotProduceNegativeAge() {
        val outcome = SemesterFallbackPlanner.derive(
            cached = cache(syncedOn = "2026-11-26", syncedWeek = 14),
            today = date("2026-11-24"),
            now = LocalDateTime.of(2026, 11, 24, 8, 0),
            config = config,
        )
        val valid = outcome as FallbackScheduleOutcome.Valid
        assertEquals(0L, valid.ageDays)
        assertEquals(14, valid.rawWeek, "只往前推，不往回退")
    }

    @Test
    @DisplayName("无课的日子给空课表（Valid），不是 Expired")
    fun emptyDayIsStillValid() {
        val outcome = SemesterFallbackPlanner.derive(
            cached = cache(courses = listOf(course("周一的课", "KB-9", weekday = 1))),
            today = date("2026-11-26"),
            now = LocalDateTime.of(2026, 11, 26, 8, 0),
            config = config,
        )
        val valid = outcome as FallbackScheduleOutcome.Valid
        assertTrue(valid.snapshot.todayCourses.isEmpty())
        assertTrue(valid.snapshot.spans.isEmpty())
    }
}
