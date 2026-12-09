package edu.swun.aci.signer

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 排期落地 module 的行为测试：只看接缝上「调了谁、按什么顺序、拿到什么」。
 *
 * 这组用例钉住的是入口真正依赖的东西 —— 后三步（报告 / 小组件 / 日志）任一失败，
 * 都不能把「闹钟已经排上」这个主结果抹掉，也不能拦住后面的步骤。
 */
class ScheduleApplyTest {

    private val now: LocalDateTime = LocalDateTime.of(2026, 12, 4, 7, 30)
    private val zoneId: ZoneId = ZoneId.of("Asia/Shanghai")
    private val config: SignerConfig = SignerConfig.builtIn().copy(dutyEnabled = true)

    @Test
    @DisplayName("成功路径：排钟 -> 报告 -> 刷组件 -> 写日志，结果带回计数")
    fun successRunsAllStepsInOrder() = runBlocking {
        val calls = mutableListOf<String>()
        val outcome = outcome(allScheduled = true, windows = 2, skipped = 4, failed = 0)
        val alarm = RecordingAlarmPort(calls, outcome)
        val report = RecordingReportPort(calls)
        val widget = RecordingWidgetPort(calls)
        val snapshot = snapshot(courseCount = 3)

        val result = ScheduleApply(alarm, report, widget)
            .apply(snapshot, config, now, zoneId, where = "早间同步")

        assertEquals(listOf("alarm", "report", "widget", "log"), calls, "四步的顺序是固定的")
        assertEquals(true, result.allScheduled)
        assertEquals(2, result.windowAlarmCount)
        assertEquals(4, result.skippedSpanCount)
        assertEquals(0, result.failedAlarmCount)
        assertFalse(result.suppressed, "默认不是抑制路径")

        // 闹钟端口拿到的是宿主已经解析好的快照与时刻，module 不再自己选来源。
        assertEquals(snapshot, alarm.lastSnapshot)
        assertEquals(config, alarm.lastConfig)
        assertEquals(now, alarm.lastNow)
        assertEquals(zoneId, alarm.lastZoneId)

        // 报告端口拿到同一份结果与 where 标签。
        assertEquals(outcome, report.lastOutcome)
        assertEquals("早间同步", report.lastWhere)

        // 日志里保留既有的完成文案口径（用户故事 20）。
        assertTrue(report.lastLogText.contains("今日 3 节课"), report.lastLogText)
        assertTrue(report.lastLogText.contains("2 个可签时段已排定"), report.lastLogText)
        assertTrue(report.lastLogText.contains("跳过 4 条过期时段"), report.lastLogText)
    }

    @Test
    @DisplayName("排钟被拒：报告仍被调用，结果如实带出被拒条数")
    fun rejectedAlarmsStillReportAndReturnFailureCount() = runBlocking {
        val calls = mutableListOf<String>()
        val outcome = outcome(allScheduled = false, windows = 2, skipped = 0, failed = 2)
        val report = RecordingReportPort(calls)
        val snapshot = snapshot(courseCount = 3)

        val result = ScheduleApply(RecordingAlarmPort(calls, outcome), report, RecordingWidgetPort(calls))
            .apply(snapshot, config, now, zoneId, where = "早间同步")

        assertEquals(listOf("alarm", "report", "widget", "log"), calls)
        assertFalse(result.allScheduled)
        assertEquals(2, result.failedAlarmCount)
        assertEquals(outcome, report.lastOutcome, "被拒条数必须原样交给报告层")
        assertTrue(report.lastLogText.contains("没能全部排上"), report.lastLogText)
        assertTrue(report.lastLogText.contains("被拒 2 条窗口闹钟"), report.lastLogText)
    }

    @Test
    @DisplayName("报告失败：小组件与日志照常执行，结果仍是排钟结果")
    fun reportFailureDoesNotAbortOrEraseAlarmResult() = runBlocking {
        val calls = mutableListOf<String>()
        val alarm = RecordingAlarmPort(calls, outcome(allScheduled = true, windows = 2))
        val report = RecordingReportPort(calls).apply {
            failOnReport = IllegalStateException("通知失败")
        }
        val widget = RecordingWidgetPort(calls)

        val result = ScheduleApply(alarm, report, widget)
            .apply(snapshot(3), config, now, zoneId, where = "早间同步")

        assertEquals(listOf("alarm", "report", "widget", "log"), calls, "报告失败不能拦截后续步骤")
        assertTrue(result.allScheduled, "报告失败不能抹掉闹钟已排上的事实")
        assertEquals(2, result.windowAlarmCount)
    }

    @Test
    @DisplayName("小组件失败：日志照常执行，结果仍返回")
    fun widgetFailureDoesNotAbortRunLog() = runBlocking {
        val calls = mutableListOf<String>()
        val widget = RecordingWidgetPort(calls).apply {
            failure = IllegalStateException("组件刷新失败")
        }

        val result = ScheduleApply(
            RecordingAlarmPort(calls, outcome(allScheduled = true, windows = 2)),
            RecordingReportPort(calls),
            widget,
        ).apply(snapshot(3), config, now, zoneId, where = "早间同步")

        assertEquals(listOf("alarm", "report", "widget", "log"), calls, "组件失败不能拦截日志")
        assertTrue(result.allScheduled)
    }

    @Test
    @DisplayName("日志失败：结果仍返回，且不再往后抛")
    fun logFailureStillReturnsResult() = runBlocking {
        val calls = mutableListOf<String>()
        val report = RecordingReportPort(calls).apply {
            failOnLog = IllegalStateException("日志写不进去")
        }

        val result = ScheduleApply(
            RecordingAlarmPort(calls, outcome(allScheduled = true, windows = 2)),
            report,
            RecordingWidgetPort(calls),
        ).apply(snapshot(3), config, now, zoneId, where = "早间同步")

        assertEquals(listOf("alarm", "report", "widget", "log"), calls)
        assertTrue(result.allScheduled)
        assertEquals(2, result.windowAlarmCount)
    }

    @Test
    @DisplayName("排钟失败是主结果：向宿主抛出，且不伪装成「后面的步骤还能跑」")
    fun alarmFailurePropagates() = runBlocking {
        val calls = mutableListOf<String>()
        val alarm = RecordingAlarmPort(calls, outcome()).apply {
            failure = IllegalStateException("排钟炸了")
        }

        var thrown: Throwable? = null
        try {
            ScheduleApply(alarm, RecordingReportPort(calls), RecordingWidgetPort(calls))
                .apply(snapshot(3), config, now, zoneId, where = "早间同步")
        } catch (e: Throwable) {
            thrown = e
        }

        assertTrue(thrown is IllegalStateException, "第一步的异常必须交给宿主：" + thrown)
        assertEquals(listOf("alarm"), calls, "主结果失败后不应继续报告 / 刷组件 / 写日志")
    }

    @Test
    @DisplayName("协程取消不被 best-effort 吞掉")
    fun cancellationPropagates() = runBlocking {
        val calls = mutableListOf<String>()
        val report = RecordingReportPort(calls).apply {
            failOnReport = kotlinx.coroutines.CancellationException("停机")
        }

        var thrown: Throwable? = null
        try {
            ScheduleApply(
                RecordingAlarmPort(calls, outcome(allScheduled = true, windows = 1)),
                report,
                RecordingWidgetPort(calls),
            ).apply(snapshot(3), config, now, zoneId, where = "早间同步")
        } catch (e: Throwable) {
            thrown = e
        }

        assertTrue(thrown is kotlinx.coroutines.CancellationException, "取消必须继续上抛：" + thrown)
        assertEquals(listOf("alarm", "report"), calls, "取消后不应再跑后面的步骤")
    }

    @Test
    @DisplayName("抑制标记只是透传：预留给未来的手动同步路径")
    fun suppressedFlagIsEchoed() = runBlocking {
        val calls = mutableListOf<String>()

        val result = ScheduleApply(
            RecordingAlarmPort(calls, outcome(allScheduled = true, windows = 0)),
            RecordingReportPort(calls),
            RecordingWidgetPort(calls),
        ).apply(snapshot(0), config, now, zoneId, where = "手动同步", suppressed = true)

        assertTrue(result.suppressed)
        assertEquals(listOf("alarm", "report", "widget", "log"), calls, "抑制标记目前不改变步骤")
    }

    @Test
    @DisplayName("无课日文案：不伪造「已排定」")
    fun noClassDayLogSaysNothingScheduled() = runBlocking {
        val calls = mutableListOf<String>()
        val report = RecordingReportPort(calls)

        ScheduleApply(
            RecordingAlarmPort(calls, outcome(allScheduled = true, windows = 0, skipped = 0)),
            report,
            RecordingWidgetPort(calls),
        ).apply(snapshot(0), config, now, zoneId, where = "早间同步")

        assertTrue(report.lastLogText.contains("今日无课，窗口闹钟已清空"), report.lastLogText)
    }

    @Test
    @DisplayName("完成日志可用独立标签：报告保留失败上下文，日志不出现「失败…完成」")
    fun logLabelSeparatesFailureContextFromCompletionText() = runBlocking {
        val calls = mutableListOf<String>()
        val report = RecordingReportPort(calls)

        ScheduleApply(
            RecordingAlarmPort(calls, outcome(allScheduled = true, windows = 2)),
            report,
            RecordingWidgetPort(calls),
        ).apply(
            snapshot(3),
            config,
            now,
            zoneId,
            where = "早间同步失败（整学期缓存兜底）",
            logLabel = "早间同步兜底",
        )

        assertEquals("早间同步失败（整学期缓存兜底）", report.lastWhere, "报告仍要带失败上下文")
        assertTrue(report.lastLogText.startsWith("早间同步兜底完成："), report.lastLogText)
        assertFalse(
            report.lastLogText.contains("失败（整学期缓存兜底）完成"),
            "日志不能再拼出「失败…完成」：" + report.lastLogText,
        )
    }

    // ------------------------------------------------------------ 假 adapter

    private fun outcome(
        allScheduled: Boolean = true,
        windows: Int = 0,
        skipped: Int = 0,
        failed: Int = 0,
    ): ScheduleAlarmOutcome = ScheduleAlarmOutcome(
        allScheduled = allScheduled,
        windowAlarmCount = windows,
        skippedSpanCount = skipped,
        failedAlarmCount = failed,
    )

    private fun snapshot(courseCount: Int): DailyScheduleSnapshot = DailyScheduleSnapshot(
        date = LocalDate.of(2026, 12, 4),
        term = "2026-2027-1",
        week = 14,
        todayCourses = List(courseCount) { CourseScheduleItem(kcm = "课程" + it) },
        spans = emptyList(),
    )

    private class RecordingAlarmPort(
        private val calls: MutableList<String>,
        private val outcome: ScheduleAlarmOutcome,
    ) : ScheduleAlarmPort {
        var failure: Exception? = null
        var lastSnapshot: DailyScheduleSnapshot? = null
        var lastConfig: SignerConfig? = null
        var lastNow: LocalDateTime? = null
        var lastZoneId: ZoneId? = null

        override suspend fun schedule(
            snapshot: DailyScheduleSnapshot,
            config: SignerConfig,
            now: LocalDateTime,
            zoneId: ZoneId,
        ): ScheduleAlarmOutcome {
            calls += "alarm"
            lastSnapshot = snapshot
            lastConfig = config
            lastNow = now
            lastZoneId = zoneId
            failure?.let { throw it }
            return outcome
        }
    }

    private class RecordingReportPort(
        private val calls: MutableList<String>,
    ) : ScheduleReportPort {
        var failOnReport: Exception? = null
        var failOnLog: Exception? = null
        var lastOutcome: ScheduleAlarmOutcome? = null
        var lastWhere: String? = null
        var lastLogText: String = ""

        override suspend fun report(outcome: ScheduleAlarmOutcome, where: String) {
            calls += "report"
            lastOutcome = outcome
            lastWhere = where
            failOnReport?.let { throw it }
        }

        override suspend fun appendRunLog(text: String) {
            calls += "log"
            lastLogText = text
            failOnLog?.let { throw it }
        }
    }

    private class RecordingWidgetPort(
        private val calls: MutableList<String>,
    ) : WidgetRefreshPort {
        var failure: Exception? = null

        override suspend fun refresh() {
            calls += "widget"
            failure?.let { throw it }
        }
    }
}
