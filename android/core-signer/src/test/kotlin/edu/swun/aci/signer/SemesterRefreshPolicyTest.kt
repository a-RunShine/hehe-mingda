package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** 整学期要不要重拉、失败周能不能覆盖已有缓存。 */
class SemesterRefreshPolicyTest {

    private fun course(name: String, jxbid: String, teacher: String = "") = CourseScheduleItem(
        kcm = name,
        kbid = "KB-" + jxbid,
        jxbid = jxbid,
        kssj = "08:30",
        jssj = "10:05",
        jasmc = "BX-310",
        skxq = 1,
        ksjc = "1",
        jsjc = "2",
        zcmc = "1-16周",
        jsxm = teacher,
    )

    private fun cached(
        courses: List<CourseScheduleItem>,
        attempted: Boolean = false,
        term: String = "2026-2027-1",
        syncedAt: Long = 1_000,
    ) = CachedSemesterSnapshot(
        term = term,
        syncedAtEpochMillis = syncedAt,
        schedule = SemesterSchedule(courses),
        teacherEnrichmentAttempted = attempted,
    )

    @Test
    @DisplayName("失败周不能拿部分结果换掉同一学期里已经有的课")
    fun failedWeekDoesNotReplaceExistingCache() {
        val kept = course("只在失败周", "OLD")
        val added = course("这周拉到了", "NEW", teacher = "张三")
        val full = SemesterSync.Outcome(
            schedule = SemesterSchedule(listOf(added)),
            weeksRequested = 4,
            weeksWithData = 1,
            teacherFilled = 1,
            teacherFailed = 0,
            weekFailures = listOf(
                SemesterSync.WeekFailure(
                    week = 3,
                    state = HealthState.API_ERROR,
                    detail = "xh=209900000001",
                ),
            ),
        )

        val plan = SemesterRefreshPolicy.plan(
            cached = cached(listOf(kept)),
            term = "2026-2027-1",
            weekly = SemesterSchedule(listOf(added)),
            full = full,
            fetchAttempted = true,
        )

        assertEquals(setOf("只在失败周", "这周拉到了"), plan.schedule.theorySchedule.map { it.kcm }.toSet())
        assertFalse(plan.teacherEnrichmentAttempted, "还有失败周，不能当成教师已经问完")
        assertTrue(plan.note.contains("api_error"), plan.note)
        assertTrue(plan.note.contains("已保留原课表并并入成功周"), plan.note)
        assertFalse(plan.note.contains("209900000001"), plan.note)
    }

    @Test
    @DisplayName("没有同一学期的旧课表时，失败周不能说成保留了原课表")
    fun failedWeekWithoutSameTermCacheDoesNotClaimOldTimetable() {
        val added = course("这周拉到了", "NEW")
        val full = SemesterSync.Outcome(
            schedule = SemesterSchedule(listOf(added)),
            weeksRequested = 4,
            weeksWithData = 1,
            teacherFilled = 0,
            teacherFailed = 0,
            weekFailures = listOf(
                SemesterSync.WeekFailure(
                    week = 2,
                    state = HealthState.API_ERROR,
                    detail = "xh=209900000001",
                ),
            ),
        )
        val plan = SemesterRefreshPolicy.plan(
            cached = null,
            term = "2026-2027-1",
            weekly = SemesterSchedule(listOf(added)),
            full = full,
            fetchAttempted = true,
        )
        assertEquals(listOf("这周拉到了"), plan.schedule.theorySchedule.map { it.kcm })
        assertFalse(plan.teacherEnrichmentAttempted)
        assertTrue(plan.note.contains("已先保留拉到的部分课表"), plan.note)
        assertFalse(plan.note.contains("原课表"), plan.note)
        assertFalse(plan.note.contains("209900000001"), plan.note)
    }

    @Test
    @DisplayName("整学期请求抛了异常时保留已有课表，日志不带学号")
    fun thrownFetchKeepsCacheAndLogIsRedacted() {
        val kept = course("高等数学", "JX1", teacher = "李四")
        val plan = SemesterRefreshPolicy.plan(
            cached = cached(listOf(kept), attempted = true),
            term = "2026-2027-1",
            weekly = SemesterSchedule(listOf(course("当周", "JX2"))),
            full = null,
            fetchAttempted = true,
        )

        assertEquals(setOf("高等数学", "当周"), plan.schedule.theorySchedule.map { it.kcm }.toSet())
        assertTrue(plan.note.contains("保留已有课表"), plan.note)
        val line = SemesterRefreshPolicy.interruptedLog("IllegalStateException 209900000001")
        assertTrue(line.contains("整学期同步中断"), line)
        assertFalse(line.contains("209900000001"), line)
        assertTrue(line.contains("[学号]"), line)
    }

    @Test
    @DisplayName("已经问过教师且姓名为空时，不再因为空白重拉")
    fun blankTeachersDoNotRetriggerAfterAttempt() {
        val now = 10_000L
        val fresh = cached(
            listOf(course("高等数学", "JX1")),
            attempted = true,
            syncedAt = now,
        )
        assertFalse(SemesterRefreshPolicy.needsFullFetch(fresh, "2026-2027-1", now))

        val neverAsked = fresh.copy(teacherEnrichmentAttempted = false)
        assertTrue(SemesterRefreshPolicy.needsFullFetch(neverAsked, "2026-2027-1", now))
    }

    @Test
    @DisplayName("换学期或超过 7 天仍然重拉")
    fun termChangeAndStaleStillRefresh() {
        val syncedAt = 5_000L
        val now = syncedAt + SemesterRefreshPolicy.STALE_MILLIS + 1
        val cached = cached(
            listOf(course("高等数学", "JX1", teacher = "张三")),
            attempted = true,
            syncedAt = syncedAt,
        )
        assertTrue(SemesterRefreshPolicy.needsFullFetch(cached, "2026-2027-1", now))
        assertTrue(
            SemesterRefreshPolicy.needsFullFetch(
                cached.copy(syncedAtEpochMillis = now),
                "2026-2027-2",
                now,
            ),
        )
        assertFalse(
            SemesterRefreshPolicy.needsFullFetch(
                cached.copy(syncedAtEpochMillis = now),
                "2026-2027-1",
                now,
            ),
        )
    }

    @Test
    @DisplayName("整周都成功时用新课表换掉旧的，并记上已经问过教师")
    fun completeFetchReplacesCache() {
        val full = SemesterSync.Outcome(
            schedule = SemesterSchedule(listOf(course("新课", "JX9", teacher = "王五"))),
            weeksRequested = 2,
            weeksWithData = 2,
            teacherFilled = 1,
            teacherFailed = 0,
        )
        val plan = SemesterRefreshPolicy.plan(
            cached = cached(listOf(course("旧课", "JX1"))),
            term = "2026-2027-1",
            weekly = SemesterSchedule(emptyList()),
            full = full,
            fetchAttempted = true,
        )
        assertEquals(listOf("新课"), plan.schedule.theorySchedule.map { it.kcm })
        assertTrue(plan.teacherEnrichmentAttempted)
        assertTrue(plan.note.contains("1 门"), plan.note)
    }
}
