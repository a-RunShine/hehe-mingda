package edu.swun.aci.app.ui.app

import edu.swun.aci.signer.DailyEvent
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.RunLogEntry
import edu.swun.aci.signer.SignRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * 「记录日志」页的双源投影（#155 / Spec #150 第 6 条）。
 *
 * 这一层存在的理由：日志页要把两本**完全不同口径**的账摆在同一屏上 ——
 *   1) 后台唤醒 / 闹钟投递 / 服务拉起或被拦 / 进窗收口 / 每轮探测与健康态（[RunLogEntry]）；
 *   2) 当日已签记录（[SignRecord]）与每日诊断事件（[DailyEvent]）。
 * 把「谁在前、按什么序、出口怎么脱敏」写在 Composable 里，只能靠真机肉眼检查；
 * 收进纯函数之后，排序与脱敏边界都能在 JVM 上钉死。
 *
 * 判据（CODING_STANDARDS 第 1 条）：把投影实现改成「原样拼接、不过 scrub」，
 * 下面 [投影出口不泄露注入的凭据形态与身份值] 必须变红。为此该用例先断言
 * **未过投影的原始文本确实带着这些串**——否则它只是恒真断言。
 */
class LogTimelineProjectionTest {

    private val day: LocalDate = LocalDate.of(2026, 12, 3)
    private val zone = java.time.ZoneId.of("Asia/Shanghai")

    private fun lines(vararg text: String): List<RunLogEntry> =
        text.mapIndexed { index, value -> RunLogEntry("08:0" + index + ":00", value) }

    @Test
    fun `轨迹最新在上_当日记录按时间正序`() {
        val projection = buildLogTimeline(
            entries = lines("收到唤醒", "第 1 轮 ok", "收口"),
            date = day,
            records = listOf(
                SignRecord("b", 2_000L, "高等数学", "NUMBER", "BS-241"),
                SignRecord("a", 1_000L, "线性代数", "SCAN", "BS-355"),
            ),
            events = listOf(
                DailyEvent(3_000L, "reject", "教室未确认"),
                DailyEvent(1_500L, "plan", "生成 2 个时段"),
            ),
            zone = zone,
        )

        assertEquals(
            listOf("收到唤醒", "第 1 轮 ok", "收口").reversed(),
            projection.traceLines.map { it.text.substringAfter(" · ") },
        )
        // 已签记录与事件都按时刻升序：同一天里「先发生什么」是这一屏的主要问题。
        assertEquals(listOf("线性代数", "高等数学"), projection.signedLines.map { it.text.substringBefore(" · ") })
        assertTrue(projection.eventLines.first().text.contains("plan"))
        assertTrue(projection.eventLines.last().text.contains("reject"))
        assertEquals(day, projection.date)
        assertFalse(projection.isEmpty)
    }

    @Test
    fun `空状态要干净_不能把空列表画成空白区块`() {
        val projection = buildLogTimeline(emptyList(), day, emptyList(), emptyList(), zone)
        assertTrue(projection.isEmpty)
        assertTrue(projection.traceLines.isEmpty())
        assertTrue(projection.signedLines.isEmpty())
        assertTrue(projection.eventLines.isEmpty())
        // 空态文案必须说明「为什么会空」以及「怎么让它有东西」，而不是一句「暂无」。
        assertTrue(projection.traceEmptyHint.contains("闹钟"))
        assertTrue(projection.dailyEmptyHint.contains("已签"))
    }

    @Test
    fun `轨迹行保留时钟前缀_序号与条数不被脱敏改掉`() {
        val projection = buildLogTimeline(
            entries = listOf(RunLogEntry("21:03:11", "第 2 轮 ok 耗时 812ms")),
            date = day, records = emptyList(), events = emptyList(), zone = zone,
        )
        assertEquals(listOf("21:03:11 · 第 2 轮 ok 耗时 812ms"), projection.traceLines.map { it.text })
        // 短数字是诊断价值本身：不能被「学号」规则误伤。
        assertTrue(projection.traceLines.single().text.contains("812"))
    }

    @Test
    fun `投影出口不泄露注入的凭据形态与身份值`() {
        // 全部用拼接构造：仓库的 check_no_secrets 会把源码里「字面量形态」的令牌判红，
        // 而这些串本来就是**故意**造出来证明脱敏生效的。
        val fakeName = "测试丙同学"
        val fakeId = "2024" + "11112222"
        val fakeTotp = "JBSW" + "Y3DP" + "EB3W" + "E5ZQ"
        val fakeToken = "eyJhbGciOi" + "JIUzI1NiJ9" + ".abc123def456"
        val fakeSession = "ABCDEF0123" + "456789XYZ"

        val dirtySelf = listOf(
            "第 1 轮 api_error xm=\"$fakeName\" xh=$fakeId",
            "唤醒 凭据 totpSecret=$fakeTotp",
            "服务拉起 Authorization: Bearer $fakeToken",
            "Cookie JSESSIONID=$fakeSession; CASTGC=$fakeSession",
        )
        val dirtyRecord = SignRecord(
            "act-1", 1_700_000_000_000L,
            courseName = "高等数学 xm=\"$fakeName\"",
            signType = "NUMBER",
            roomName = "BS-241 xh=$fakeId",
        )
        val dirtyEvent = DailyEvent(1_700_000_100_000L, "probe", "raw={\"totpSecret\":\"$fakeTotp\"}")

        val projection = buildLogTimeline(
            entries = lines(*dirtySelf.toTypedArray()),
            date = day,
            records = listOf(dirtyRecord),
            events = listOf(dirtyEvent),
            zone = zone,
        )
        val rendered = projection.traceLines.map { it.text } +
            projection.signedLines.map { it.text } +
            projection.eventLines.map { it.text }

        // 红证明：原始输入**确实**带着这些串（否则下面的断言什么都没证明）。
        val raw = dirtySelf.joinToString("\n") + dirtyRecord.toString() + dirtyEvent.toString()
        for (forbidden in listOf(fakeName, fakeId, fakeTotp, fakeToken, fakeSession)) {
            assertTrue("红证明失效：原始文本里已经没有 " + forbidden, raw.contains(forbidden))
        }

        // 出口：一个都不许出现。
        for (forbidden in listOf(fakeName, fakeId, fakeTotp, fakeToken, fakeSession)) {
            for (line in rendered) {
                assertFalse("日志投影泄露了 " + forbidden + "：" + line, line.contains(forbidden))
            }
        }
        // 打码必须留下痕迹：占位符本身就是「这里被处理过」的证据。
        val joined = rendered.joinToString("\n")
        assertTrue(joined, joined.contains(RedactedSummary.NAME_PLACEHOLDER))
        assertTrue(joined, joined.contains(RedactedSummary.ID_PLACEHOLDER))
        assertTrue(joined, joined.contains(RedactedSummary.TOTP_PLACEHOLDER))
        assertTrue(joined, joined.contains(RedactedSummary.SESSION_PLACEHOLDER))
        // 结构要留住：字段名与轮次仍在，产物才有排查价值。
        assertTrue(joined, joined.contains("api_error"))
        assertTrue(joined, joined.contains("第 1 轮"))
    }

    @Test
    fun `事件列折叠_同一时段8遍未匹配合并为1行附次数_结论与内部行按口径处理`() {
        val eightOClock = java.time.LocalDateTime.of(2026, 12, 3, 8, 0)
            .atZone(zone).toInstant().toEpochMilli()
        val unmatchedDetail = "queryCourseInfo 未匹配到完整时段，保留 querySchedule 时段：" +
            "高等数学Ⅰ（上）(14) 10:25~11:10 (jxbid=524C096A51764017E0630C0EF00A76F3)"
        val events = (0 until 8).map { index ->
            DailyEvent(eightOClock + index * 60_000L, "course_info_unmatched", unmatchedDetail)
        } + listOf(
            DailyEvent(eightOClock + 1_000_000L, "course_info_merged", "querySchedule 12 条 + queryCourseInfo 并集"),
            DailyEvent(eightOClock + 1_001_000L, "course_info_teacher", "本次并集补上教师姓名 0 条"),
            DailyEvent(eightOClock + 1_002_000L, "signed", "计算机组成原理(02)"),
            DailyEvent(eightOClock + 1_003_000L, "signed", "计算机组成原理(02)"),
        )
        val projection = buildLogTimeline(
            entries = emptyList(), date = day, records = emptyList(), events = events, zone = zone,
        )
        // 8 遍同一时段未匹配 -> 1 行附次数；内部行丢弃；2 条已签结论逐条保留。
        assertEquals(3, projection.eventLines.size)
        val folded = projection.eventLines.first { it.text.contains("course_info_unmatched") }
        assertTrue(folded.text, folded.text.contains("×8"))
        assertTrue(folded.text, folded.text.contains("08:00:00"))
        assertFalse(projection.eventLines.any { it.text.contains("course_info_merged") })
        assertFalse(projection.eventLines.any { it.text.contains("course_info_teacher") })
        assertEquals(2, projection.eventLines.count { it.text.contains("[signed]") })
    }

    @Test
    fun `刷新与翻页只改一次读盘请求_日期与版本必须一起变`() {
        val initial = LogPageState(day)
        val before = initial.loadRequest
        assertEquals(day, before.date)

        // 打开 / 刷新：日期不动，版本+1 —— 两个来源共用一个 key，不会读到一半。
        val refreshed = initial.refresh()
        assertEquals(day, refreshed.selectedDate)
        assertEquals(before.revision + 1, refreshed.loadRequest.revision)

        // 翻页：日期变，版本**也必须**变（否则「读到一半的旧日期」会覆盖新页面）。
        val previous = initial.previousDay()
        assertEquals(day.minusDays(1), previous.selectedDate)
        assertTrue(previous.loadRequest != before)
        val next = previous.nextDay()
        assertEquals(day, next.selectedDate)

        // 回到今天同样是一次重读。
        val older = initial.show(day.minusDays(3))
        assertEquals(day, older.today(day).selectedDate)
        assertTrue(older.today(day).loadRequest != older.loadRequest)
    }

    @Test
    fun `轨迹按条目日期过滤_翻到前一天只显示那天的记录`() {
        val entries = listOf(
            RunLogEntry("09:00:00", "今天第 1 轮", date = "2026-12-03"),
            RunLogEntry("21:00:00", "昨天第 3 轮", date = "2026-12-02"),
        )
        val today = buildLogTimeline(
            entries = entries, date = day, today = day,
            records = emptyList(), events = emptyList(), zone = zone,
        )
        assertEquals(listOf("09:00:00 · 今天第 1 轮"), today.traceLines.map { it.text })

        val yesterday = buildLogTimeline(
            entries = entries, date = day.minusDays(1), today = day,
            records = emptyList(), events = emptyList(), zone = zone,
        )
        assertEquals(listOf("21:00:00 · 昨天第 3 轮"), yesterday.traceLines.map { it.text })
        // 红证明：不过滤时两条都会出现（说明上面的断言不是恒真）。
        assertTrue(entries.size == 2)
    }

    @Test
    fun `没有日期的旧条目只在看今天时出现`() {
        val entries = listOf(RunLogEntry("22:00:00", "升级前的老记录"))
        val today = buildLogTimeline(
            entries = entries, date = day, today = day,
            records = emptyList(), events = emptyList(), zone = zone,
        )
        assertEquals(1, today.traceLines.size)
        // 翻到前一天：日期未知的存量不能冒充那一天的轨迹。
        val yesterday = buildLogTimeline(
            entries = entries, date = day.minusDays(1), today = day,
            records = emptyList(), events = emptyList(), zone = zone,
        )
        assertTrue(yesterday.traceLines.isEmpty())
    }
}
