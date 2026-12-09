package edu.swun.aci.app

import edu.swun.aci.app.probe.ProbeForegroundService
import edu.swun.aci.app.probe.ProbeScheduler
import edu.swun.aci.app.probe.ScheduleAlarmPlanner
import edu.swun.aci.app.probe.ScheduleSyncResult
import edu.swun.aci.app.widget.WidgetAlarmCodes
import edu.swun.aci.signer.SpanCourse
import edu.swun.aci.signer.WindowSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 精确闹钟规划的**纯函数**契约（JVM 单测，零 Android、零真实墙钟）。
 *
 * 为什么每条都自己传 `now` / `zoneId`：这三个分支（已结束 / 窗内 / 未开始）的差异
 * 只有几秒，靠真实时间跑根本撞不到。而它们的错误形态都很贵 ——
 * 「已结束还排」会每次开机都把前台服务立刻拉起来；「窗内不补排」会整节课漏值守。
 */
class ScheduleAlarmPlannerTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun at(hour: Int, minute: Int, second: Int = 0, day: Int = 25): LocalDateTime =
        LocalDateTime.of(2026, 11, day, hour, minute, second)

    private fun span(wakeAt: LocalDateTime, stopAt: LocalDateTime): WindowSpan = WindowSpan(
        wakeAt = wakeAt,
        stopAt = stopAt,
        courses = listOf(
            SpanCourse(
                kcm = "高等数学",
                kbid = "kb-1",
                jxbid = "jxb-1",
                kssj = "08:00",
                jssj = "09:35",
                jasmc = "BX-241",
                room = "BX",
            ),
        ),
    )

    // -------------------------------------------------------------------
    // 常量：绝不能与 ProbeScheduler 的 2001/2002 撞车
    // -------------------------------------------------------------------

    @Test
    fun `早间同步与窗口闹钟的 requestCode 从 2100 起且不碰探活`() {
        val probe = ProbeScheduler.requestCodeFor(ProbeForegroundService.MODE_PROBE)
        val relogin = ProbeScheduler.requestCodeFor(ProbeForegroundService.MODE_RELOGIN)
        assertEquals(2100, ScheduleAlarmPlanner.REQUEST_CODE_MORNING_SYNC)
        assertEquals(2101, ScheduleAlarmPlanner.REQUEST_CODE_WINDOW_BASE)
        assertNotEquals(probe, ScheduleAlarmPlanner.REQUEST_CODE_MORNING_SYNC)
        assertNotEquals(relogin, ScheduleAlarmPlanner.REQUEST_CODE_MORNING_SYNC)
        assertEquals("morning_sync", ScheduleAlarmPlanner.MODE_MORNING_SYNC)
        assertEquals("course_window", ScheduleAlarmPlanner.MODE_COURSE_WINDOW)
    }

    @Test
    fun `每条窗口闹钟的 requestCode 与 data URI 都唯一`() {
        val codes = (0 until ScheduleAlarmPlanner.MAX_WINDOW_ALARMS)
            .map { ScheduleAlarmPlanner.requestCodeForWindow(it) }
        assertEquals(codes.size, codes.toSet().size)
        val uris = (0 until ScheduleAlarmPlanner.MAX_WINDOW_ALARMS)
            .map { ScheduleAlarmPlanner.uriForWindow(it) }
        assertEquals(uris.size, uris.toSet().size)
        // 红证明：超出上限的序号必须被夹住，而不是溢出到探活的 2001 段。
        val clamped = ScheduleAlarmPlanner.requestCodeForWindow(ScheduleAlarmPlanner.MAX_WINDOW_ALARMS + 5)
        assertTrue(clamped >= ScheduleAlarmPlanner.REQUEST_CODE_WINDOW_BASE)
        assertFalse(clamped == ProbeScheduler.requestCodeFor("nope"))
    }

    @Test
    fun `组件心跳的 requestCode 不落在可签时段闹钟这段里`() {
        val window = (0 until ScheduleAlarmPlanner.MAX_WINDOW_ALARMS)
            .map { ScheduleAlarmPlanner.requestCodeForWindow(it) }
        assertTrue(window.contains(ScheduleAlarmPlanner.REQUEST_CODE_WINDOW_BASE))
        assertFalse(window.contains(WidgetAlarmCodes.REQUEST_CODE))
        assertNotEquals(ScheduleAlarmPlanner.REQUEST_CODE_MORNING_SYNC, WidgetAlarmCodes.REQUEST_CODE)
        assertTrue(WidgetAlarmCodes.overlapsReserved(ScheduleAlarmPlanner.REQUEST_CODE_WINDOW_BASE))
        assertFalse(WidgetAlarmCodes.overlapsReserved(WidgetAlarmCodes.REQUEST_CODE))
    }

    @Test
    fun `早间同步 URI 与窗口 URI 属于不同的 data`() {
        assertEquals("swun-aci://schedule-alarm/morning-sync", ScheduleAlarmPlanner.URI_MORNING_SYNC)
        assertNotEquals(ScheduleAlarmPlanner.URI_MORNING_SYNC, ScheduleAlarmPlanner.uriForWindow(0))
    }

    // -------------------------------------------------------------------
    // parseLocalTime
    // -------------------------------------------------------------------

    @Test
    fun `合法 HH mm 解析成 LocalTime`() {
        assertEquals(java.time.LocalTime.of(7, 30), ScheduleAlarmPlanner.parseLocalTime("07:30"))
        assertEquals(java.time.LocalTime.of(0, 0), ScheduleAlarmPlanner.parseLocalTime("00:00"))
        assertEquals(java.time.LocalTime.of(23, 59), ScheduleAlarmPlanner.parseLocalTime("23:59"))
        assertEquals(java.time.LocalTime.of(7, 30), ScheduleAlarmPlanner.parseLocalTime(" 7:30 "))
    }

    @Test
    fun `非法 HH mm 返回 null 而不是崩溃`() {
        for (bad in listOf("", "  ", "7", "07:30:00", "24:00", "07:60", "-1:30", "ab:cd", "07-30")) {
            assertNull("应拒绝 " + bad, ScheduleAlarmPlanner.parseLocalTime(bad))
        }
    }

    @Test
    fun `解析失败时显式回退到 07 30`() {
        assertEquals(
            java.time.LocalTime.of(7, 30),
            ScheduleAlarmPlanner.parseLocalTimeOrFallback("坏配置"),
        )
        assertEquals(
            java.time.LocalTime.of(8, 0),
            ScheduleAlarmPlanner.parseLocalTimeOrFallback("坏配置", "08:00"),
        )
    }

    // -------------------------------------------------------------------
    // nextMorningSyncTriggerMillis
    // -------------------------------------------------------------------

    @Test
    fun `今天还没到 07 30 时排今天`() {
        val now = at(6, 0)
        val trigger = ScheduleAlarmPlanner.nextMorningSyncTriggerMillis("07:30", now, zone)
        val local = java.time.Instant.ofEpochMilli(trigger).atZone(zone).toLocalDateTime()
        assertEquals(LocalDateTime.of(2026, 11, 25, 7, 30), local)
    }

    @Test
    fun `已经过了 07 30 时排明天`() {
        val now = at(8, 0)
        val trigger = ScheduleAlarmPlanner.nextMorningSyncTriggerMillis("07:30", now, zone)
        val local = java.time.Instant.ofEpochMilli(trigger).atZone(zone).toLocalDateTime()
        assertEquals(LocalDateTime.of(2026, 11, 26, 7, 30), local)
    }

    @Test
    fun `正好卡在 07 30 00 秒时排明天_口径是严格晚于`() {
        val now = at(7, 30, 0)
        val trigger = ScheduleAlarmPlanner.nextMorningSyncTriggerMillis("07:30", now, zone)
        val local = java.time.Instant.ofEpochMilli(trigger).atZone(zone).toLocalDateTime()
        assertEquals(LocalDateTime.of(2026, 11, 26, 7, 30), local)
    }

    @Test
    fun `差一秒到点仍排今天`() {
        val now = at(7, 29, 59)
        val trigger = ScheduleAlarmPlanner.nextMorningSyncTriggerMillis("07:30", now, zone)
        val local = java.time.Instant.ofEpochMilli(trigger).atZone(zone).toLocalDateTime()
        assertEquals(LocalDateTime.of(2026, 11, 25, 7, 30), local)
        assertTrue("触发时刻必须晚于 now", trigger > now.atZone(zone).toInstant().toEpochMilli())
    }

    @Test
    fun `跨月边界排到第二天而不是 32 号`() {
        val now = LocalDateTime.of(2026, 11, 30, 9, 0)
        val trigger = ScheduleAlarmPlanner.nextMorningSyncTriggerMillis("07:30", now, zone)
        val local = java.time.Instant.ofEpochMilli(trigger).atZone(zone).toLocalDateTime()
        assertEquals(LocalDateTime.of(2026, 12, 1, 7, 30), local)
    }

    @Test
    fun `DST 切换日按墙钟 07 30 而不是固定 UTC 偏移`() {
        // 2026-03-08 是美东夏令时切换日：当天 02:00 之后偏移从 -05:00 变 -04:00。
        // 固定偏移加法会得到 08:30 墙钟；atZone 才能保住「07:30」这个用户承诺。
        val newYork = ZoneId.of("America/New_York")
        val now = LocalDateTime.of(2026, 3, 7, 9, 0)
        val trigger = ScheduleAlarmPlanner.nextMorningSyncTriggerMillis("07:30", now, newYork)
        val local = java.time.Instant.ofEpochMilli(trigger).atZone(newYork).toLocalDateTime()
        assertEquals(LocalDateTime.of(2026, 3, 8, 7, 30), local)
        val offset = java.time.Instant.ofEpochMilli(trigger).atZone(newYork).offset.totalSeconds
        assertEquals("切换日后应是 -04:00", -4 * 3600, offset)
    }

    @Test
    fun `同一墙钟在不同时区得到不同毫秒`() {
        val now = at(6, 0)
        val shanghai = ScheduleAlarmPlanner.nextMorningSyncTriggerMillis("07:30", now, zone)
        val utc = ScheduleAlarmPlanner.nextMorningSyncTriggerMillis("07:30", now, ZoneId.of("UTC"))
        // 东八区的 07:30 比 UTC 的 07:30 早 8 小时（毫秒更小），符号不能反。
        assertEquals(-8 * 3600_000L, shanghai - utc)
    }

    // -------------------------------------------------------------------
    // planWindowAlarms 三分支
    // -------------------------------------------------------------------

    @Test
    fun `已经结束的时段一条都不排`() {
        val now = at(12, 0)
        val ended = span(at(7, 50), at(11, 0))
        val boundary = span(at(7, 50), at(12, 0))
        assertEquals(0, ScheduleAlarmPlanner.planWindowAlarms(listOf(ended), 12, now, zone).size)
        // stopAt == now 也算结束（闭区间之外的最后一刻，再排就会立刻触发）
        assertEquals(0, ScheduleAlarmPlanner.planWindowAlarms(listOf(boundary), 12, now, zone).size)
    }

    @Test
    fun `正在窗内时不再排闹钟_改由调用方直接拉起窗口`() {
        // #151：旧实现排一条延迟 2 秒的精确闹钟（低于系统常见 5 秒最小提前量），
        // 一旦被 OEM 省略就是整节课漏值守。现在窗内时段由 StartActiveWindowNow 直接拉起，
        // 这里必须一条都不排。
        val now = at(8, 30)
        val ongoing = span(at(7, 50), at(9, 40))
        val planned = ScheduleAlarmPlanner.planWindowAlarms(listOf(ongoing), 12, now, zone)
        assertEquals(0, planned.size)
        // 红证明的另一半：同一个时段，只要还没到 wakeAt，就必须照排（不是「什么都不排」）。
        val future = ScheduleAlarmPlanner.planWindowAlarms(listOf(ongoing), 12, at(6, 0), zone)
        assertEquals(1, future.size)
        assertEquals(at(7, 50), future[0].triggerAt)
    }

    @Test
    fun `还没开始的时段按精确 wakeAt 排`() {
        val now = at(6, 0)
        val future = span(at(7, 50), at(9, 40))
        val planned = ScheduleAlarmPlanner.planWindowAlarms(listOf(future), 12, now, zone)
        assertEquals(1, planned.size)
        assertEquals(at(7, 50), planned[0].triggerAt)
        assertEquals(
            at(7, 50).atZone(zone).toInstant().toEpochMilli(),
            planned[0].triggerAtMillis,
        )
    }

    @Test
    fun `混合时段只保留未结束的那些且序号连续`() {
        val now = at(10, 0)
        val spans = listOf(
            span(at(7, 50), at(9, 40)),
            span(at(12, 0), at(13, 40)),
            span(at(15, 0), at(16, 40)),
        )
        val planned = ScheduleAlarmPlanner.planWindowAlarms(spans, 12, now, zone)
        assertEquals(2, planned.size)
        assertEquals(listOf(0, 1), planned.map { it.index })
        assertEquals(
            listOf(ScheduleAlarmPlanner.requestCodeForWindow(0), ScheduleAlarmPlanner.requestCodeForWindow(1)),
            planned.map { it.requestCode },
        )
        assertEquals(at(12, 0), planned[0].triggerAt)
        assertEquals(at(15, 0), planned[1].triggerAt)
    }

    @Test
    fun `无课日排零条窗口闹钟_只留下早间同步`() {
        val now = at(6, 0)
        assertEquals(0, ScheduleAlarmPlanner.planWindowAlarms(emptyList(), 12, now, zone).size)
        assertEquals(0, ScheduleAlarmPlanner.planWindowAlarmsCount(emptyList(), 12, now, zone))
        // 无课日仍然要排明天（或今天）的早间同步，否则第二天永远不会醒来
        val next = ScheduleAlarmPlanner.nextMorningSyncTriggerMillis("07:30", now, zone)
        assertTrue(next > now.atZone(zone).toInstant().toEpochMilli())
    }

    @Test
    fun `超过上限的时段被截断_序号仍然连续`() {
        val now = at(0, 0)
        val many = (0 until ScheduleAlarmPlanner.MAX_WINDOW_ALARMS + 10).map { index ->
            span(at(1, 0).plusMinutes((index * 10).toLong()), at(1, 5).plusMinutes((index * 10).toLong()))
        }
        val planned = ScheduleAlarmPlanner.planWindowAlarms(many, 12, now, zone)
        assertEquals(ScheduleAlarmPlanner.MAX_WINDOW_ALARMS, planned.size)
        assertEquals((0 until ScheduleAlarmPlanner.MAX_WINDOW_ALARMS).toList(), planned.map { it.index })
    }

    @Test
    fun `planWindowAlarms 不读系统墙钟_同一输入永远同一输出`() {
        // 纯函数的最强判据：把同一组参数连跑两次，结果必须逐字段相等。
        // 若实现内部偷读了一次墙钟，两次结果的 triggerAtMillis 会差几毫秒。
        val now = at(8, 30)
        val spans = listOf(span(at(7, 50), at(9, 40)), span(at(12, 0), at(13, 40)))
        val first = ScheduleAlarmPlanner.planWindowAlarms(spans, 12, now, zone)
        val second = ScheduleAlarmPlanner.planWindowAlarms(spans, 12, now, zone)
        assertEquals(first, second)
    }

    @Test
    fun `计划里带上教学周与收口时刻供跨进程重建`() {
        val now = at(6, 0)
        val planned = ScheduleAlarmPlanner.planWindowAlarms(listOf(span(at(7, 50), at(9, 40))), 12, now, zone)
        assertEquals(12, planned[0].week)
        assertEquals(at(9, 40), planned[0].span.stopAt)
        assertEquals("高等数学", planned[0].span.courses[0].kcm)
    }

    @Test
    fun `不同时区下同一墙钟的毫秒不同`() {
        val now = at(6, 0)
        val span = span(at(7, 50), at(9, 40))
        val shanghai = ScheduleAlarmPlanner.planWindowAlarms(listOf(span), 12, now, zone)
        val utc = ScheduleAlarmPlanner.planWindowAlarms(listOf(span), 12, now, ZoneId.of("UTC"))
        assertEquals(-8 * 3600_000L, shanghai[0].triggerAtMillis - utc[0].triggerAtMillis)
    }

    // -------------------------------------------------------------------
    // ScheduleSyncResult：排程失败必须能被调用方看见
    // -------------------------------------------------------------------

    @Test
    fun `三个条件全满足时 allScheduled 才为真_精确闹钟权限缺一不可`() {
        val result = ScheduleSyncResult(
            windowAlarms = emptyList(),
            morningSyncAtMillis = 0L,
            skippedSpans = 0,
            exactAlarmGranted = true,
        )
        assertTrue(result.allScheduled)
        assertTrue(result.morningSyncScheduled)
        assertEquals(0, result.failedWindowAlarms)
        // 红证明：任意一条被拒，allScheduled 必须立刻变假。
        assertFalse(result.copy(morningSyncScheduled = false).allScheduled)
        assertFalse(result.copy(failedWindowAlarms = 1).allScheduled)
        // 只有跳过过期时段不算失败：那是正常分支，不是排程被拒。
        assertTrue(result.copy(skippedSpans = 7).allScheduled)
    }

    @Test
    fun `没有精确闹钟权限时 allScheduled 必须为假_哪怕其它都排上了`() {
        val result = ScheduleSyncResult(
            windowAlarms = emptyList(),
            morningSyncAtMillis = 0L,
            skippedSpans = 0,
            morningSyncScheduled = true,
            failedWindowAlarms = 0,
            exactAlarmGranted = false,
        )
        // 红证明：这正是旧实现的漏洞 —— 没有权限时 setAlarmClock 被降级成
        // setAndAllowWhileIdle（可能推迟几分钟到几小时），却仍然宣布「已排定」。
        assertFalse("没有精确闹钟权限时绝不能宣称排程成功", result.allScheduled)
        assertTrue(result.morningSyncScheduled)
        assertEquals(0, result.failedWindowAlarms)
        // 红证明的另一半：把权限位翻转回来，结论必须真的变（不是恒假）。
        assertTrue(result.copy(exactAlarmGranted = true).allScheduled)
    }

    @Test
    fun `exactAlarmGranted 默认关闭_防止构造时漏传就被当成成功`() {
        val result = ScheduleSyncResult(emptyList(), 0L, 0)
        assertFalse("默认值必须 fail-closed", result.exactAlarmGranted)
        assertFalse(result.allScheduled)
    }

    @Test
    fun `早间同步被拒与窗口被拒是两件可区分的事`() {
        val base = ScheduleSyncResult(emptyList(), 0L, 0)
        val noMorning = base.copy(morningSyncScheduled = false)
        val noWindows = base.copy(failedWindowAlarms = 2)
        // 两者都让 allScheduled 为假，但调用方需要分别说清是哪一类失败。
        assertFalse(noMorning.allScheduled)
        assertFalse(noWindows.allScheduled)
        assertFalse(noMorning.morningSyncScheduled)
        assertEquals(0, noMorning.failedWindowAlarms)
        assertTrue(noWindows.morningSyncScheduled)
        assertEquals(2, noWindows.failedWindowAlarms)
    }

    @Test
    fun `ZonedDateTime 往返不丢秒`() {
        val now = ZonedDateTime.of(2026, 11, 25, 6, 0, 0, 0, zone).toLocalDateTime()
        val planned = ScheduleAlarmPlanner.planWindowAlarms(
            listOf(span(at(7, 50, 30), at(9, 40, 15))),
            12,
            now,
            zone,
        )
        assertEquals(30, planned[0].triggerAt.second)
    }

    // -------------------------------------------------------------------
    // #126：跨教学周时排程必须按当前日历重算周次
    // -------------------------------------------------------------------

    @Test
    fun `快照是一周前的_闹钟里带的周次必须按今天重算`() {
        // 快照在 2026-11-30（周一，第 5 周）生成，今天是 2026-12-07（周一）。
        // 直接用 snapshot.week 会把值守排到第 5 周的可签时段上 —— 课表按周次过滤，
        // 那一周可能根本没有这节课，表现为「到点了什么都没发生」。
        val today = LocalDateTime.of(2026, 12, 7, 6, 0)
        val snapshotDate = LocalDateTime.of(2026, 11, 30, 6, 0).toLocalDate()
        assertEquals(
            6,
            ScheduleAlarmPlanner.resolveAlarmWeek(
                snapshotWeek = 5,
                snapshotDate = snapshotDate,
                today = today,
                maxWeek = 20,
            ),
        )
    }

    @Test
    fun `同一天内_闹钟周次沿用快照周次`() {
        val today = LocalDateTime.of(2026, 11, 30, 6, 0)
        assertEquals(
            5,
            ScheduleAlarmPlanner.resolveAlarmWeek(
                snapshotWeek = 5,
                snapshotDate = today.toLocalDate(),
                today = today,
                maxWeek = 20,
            ),
        )
    }

    @Test
    fun `跨周重算后仍然夹在学期总周数内`() {
        val today = LocalDateTime.of(2027, 2, 1, 6, 0)
        assertEquals(
            20,
            ScheduleAlarmPlanner.resolveAlarmWeek(
                snapshotWeek = 19,
                snapshotDate = LocalDateTime.of(2026, 11, 30, 6, 0).toLocalDate(),
                today = today,
                maxWeek = 20,
            ),
        )
    }

    @Test
    fun `重算过的周次真的写进每一条闹钟`() {
        val snapshot = edu.swun.aci.signer.DailyScheduleSnapshot(
            date = java.time.LocalDate.of(2026, 11, 30),
            term = "2026-2027-1",
            week = 5,
            todayCourses = emptyList(),
            spans = listOf(
                WindowSpan(
                    wakeAt = LocalDateTime.of(2026, 12, 7, 7, 50),
                    stopAt = LocalDateTime.of(2026, 12, 7, 9, 40),
                    courses = emptyList(),
                ),
            ),
        )
        val planned = ScheduleAlarmPlanner.planWindowAlarms(
            spans = snapshot.spans,
            week = ScheduleAlarmPlanner.resolveAlarmWeek(
                snapshotWeek = snapshot.week,
                snapshotDate = snapshot.date,
                today = LocalDateTime.of(2026, 12, 7, 6, 0),
                maxWeek = 20,
            ),
            now = LocalDateTime.of(2026, 12, 7, 6, 0),
            zoneId = zone,
        )
        assertEquals(6, planned[0].week)
    }

    // -------------------------------------------------------------------
    // #151：已在窗内不再排 2 秒补醒闹钟（改由调用方直接拉起窗口服务）
    // -------------------------------------------------------------------

    @Test
    fun `已经身处窗内时不再排两秒补醒闹钟`() {
        val now = at(8, 30)
        val ongoing = span(at(7, 50), at(9, 40))
        val future = span(at(12, 0), at(13, 40))
        val planned = ScheduleAlarmPlanner.planWindowAlarms(listOf(ongoing, future), 12, now, zone)
        // 窗内那一段由 StartActiveWindowNow 直接拉起，闹钟只为未来时段保留。
        assertEquals(listOf(future.stopAt), planned.map { it.span.stopAt })
        assertEquals(at(12, 0), planned[0].triggerAt)
        // 红证明：未来时段仍必须是精确闹钟（不许因为「窗内跳过」把未来也一起丢掉）。
        assertEquals(
            at(12, 0).atZone(zone).toInstant().toEpochMilli(),
            planned[0].triggerAtMillis,
        )
    }

    @Test
    fun `窗内时段仍然被报告为需要立刻拉起`() {
        val now = at(8, 30)
        val ongoing = span(at(7, 50), at(9, 40))
        val future = span(at(12, 0), at(13, 40))
        val active = ScheduleAlarmPlanner.activeWindowSpans(listOf(ongoing, future), now)
        assertEquals(listOf(ongoing), active)
        // 红证明：不在任何窗内时必须是空集合，不许返回「所有未结束时段」。
        assertTrue(ScheduleAlarmPlanner.activeWindowSpans(listOf(future), now).isEmpty())
    }

}
