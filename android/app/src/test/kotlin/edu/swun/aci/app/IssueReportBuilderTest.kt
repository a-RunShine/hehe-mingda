package edu.swun.aci.app

import edu.swun.aci.app.report.IssueReportBuilder
import edu.swun.aci.app.report.IssueReportBuilder.IssueReportInput
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #346 问题上报脱敏构建器回归测试：
 *  1. 默认不包含定位坐标与具体教室名；勾选后才出现；
 *  2. GitHub Issue 链接固定指向 `a-RunShine/hehe-mingda`；
 *  3. 注入假凭据（Cookie / Authorization / JSESSIONID / totpSecret / 姓名 / 学号 / MAC / activityId）
 *     必须全部被擦除；
 *  4. 无网络暂存本地可完整读回。
 */
class IssueReportBuilderTest {

    @Test
    fun `default preview excludes location info and includeLocationInfo reveals it`() {
        val base = IssueReportInput(
            appVersion = "1.0.0",
            errorType = "SIGN_FAILED",
            errorDetail = "签到失败",
            optionalRoomName = "BX-109",
            optionalCoordsText = "30.566, 103.971",
            includeLocationInfo = false,
        )
        val withoutLoc = IssueReportBuilder.buildPreviewText(base)
        assertFalse(withoutLoc.contains("BX-109"))
        assertFalse(withoutLoc.contains("30.566"))

        val withLoc = IssueReportBuilder.buildPreviewText(base.copy(includeLocationInfo = true))
        assertTrue(withLoc.contains("BX-109"))
        assertTrue(withLoc.contains("30.566"))
    }

    @Test
    fun `github issue url targets public hehe-mingda repo with encoded title and summary`() {
        val url = IssueReportBuilder.buildGitHubIssueUrl(
            title = "[反馈] 签到超时",
            shortSummary = "xm=张三 连接超时",
            appVersion = "1.0.0",
        )
        assertTrue(url.startsWith("https://github.com/a-RunShine/hehe-mingda/issues/new?"))
        assertTrue(url.contains("title="))
        assertTrue(url.contains("body="))
        assertFalse(url.contains("张三"))
    }

    @Test
    fun `secret injection redaction guard removes credentials, identity, MAC, and full activityId`() {
        val fakeSessionCookie = "JSESSIONID=" + "MYSECRETCOOKIE999"
        val fakeSessionCookie2 = "JSESSIONID=" + "ANOTHERCOOKIE123"
        val fakeBearer = "Bearer " + "MYSECRETJWT888"
        val fakeTotp = "totpSecret=" + "JBSWY3DPEHPK3PXP"
        val dirty = IssueReportInput(
            appVersion = "1.0.0",
            errorType = "API_ERROR",
            errorDetail = "Cookie: $fakeSessionCookie; Authorization: $fakeBearer",
            recentRunLogs = listOf(
                "$fakeTotp xm=张三 xh=202400001234",
                "mac=AA:BB:CC:DD:EE:FF activityId=ACT9988776655443322",
            ),
            dailyEvents = listOf(fakeSessionCookie2),
        )
        val preview = IssueReportBuilder.buildPreviewText(dirty)
        assertFalse("JSESSIONID 明文不得残留", preview.contains("MYSECRETCOOKIE999"))
        assertFalse("ANOTHERCOOKIE123 不得残留", preview.contains("ANOTHERCOOKIE123"))
        assertFalse("Bearer JWT 不得残留", preview.contains("MYSECRETJWT888"))
        assertFalse("totpSecret 不得残留", preview.contains("JBSWY3DPEHPK3PXP"))
        assertFalse("姓名不得残留", preview.contains("张三"))
        assertFalse("学号不得残留", preview.contains("202400001234"))
        assertFalse("MAC 不得残留", preview.contains("AA:BB:CC:DD:EE:FF"))
        assertFalse("完整 activityId 不得残留", preview.contains("ACT9988776655443322"))
        assertTrue(preview.contains("ACT998..."))
    }

    @Test
    fun `preview folds repeated diagnosis events and drops internal rows`() {
        val unmatched = "course_info_unmatched: queryCourseInfo 未匹配到完整时段，保留 querySchedule 时段：" +
            "线性代数Ⅰ(06) 08:30~09:15 (jxbid=525262DE59FD139AE0630B0EF00AED66)"
        val input = IssueReportInput(
            appVersion = "1.0.0",
            errorType = "RUN_FEEDBACK",
            errorDetail = "运行反馈",
            dailyEvents = List(8) { unmatched } + listOf(
                "course_info_merged: querySchedule 12 条 + queryCourseInfo 并集，新增 0 条，合计 12 条",
                "course_info_teacher: 本次并集补上教师姓名 0 条",
                "signed: 计算机组成原理(02)",
                "signed: 计算机组成原理(02)",
            ),
        )
        val preview = IssueReportBuilder.buildPreviewText(input)
        // 8 遍同一时段未匹配合并为 1 行附次数。
        assertEquals(1, "course_info_unmatched:".toRegex().findAll(preview).count())
        assertTrue(preview.contains("×8"))
        // 内部拼数据过程行不进上报文本；结论逐条保留。
        assertFalse(preview.contains("course_info_merged"))
        assertFalse(preview.contains("course_info_teacher"))
        assertEquals(2, "signed:".toRegex().findAll(preview).count())
    }

    @Test
    fun `preview folds issue 19 run logs and keeps conclusions visible`() {
        // issue #19 原文形态：连续空闲探测 + 内部过程行 + 结论行。
        // 运行日志共 30 行（触顶截断口径）：28 条连续空闲探测 + 签到结论 + 收口汇总。
        val probes = (117..144).map { round ->
            "08:46:44 第 $round 轮探测（计算机组成原理(02)）：暂无待签活动 · 健康 ok"
        }
        val input = IssueReportInput(
            appVersion = "1.0.0",
            errorType = "RUN_FEEDBACK",
            errorDetail = "从设置/关于页发起问题反馈",
            runtimeSummary = "dutyEnabled=true, lastSyncDate=2026-12-11, pollingActive=true",
            recentRunLogs = probes + listOf(
                "08:50:50 签到了：7b872e35cdb74fe4（本窗口第 1 次）",
                "08:51:00 本窗口值守会话共探测 29 轮，其中暂无待签活动 28 轮",
            ),
            dailyEvents = listOf(
                "course_info_unmatched: queryCourseInfo 未匹配到完整时段，保留 querySchedule 时段：" +
                    "线性代数Ⅰ(06) 08:30~09:15 (jxbid=525262DE59FD139AE0630B0EF00AED66)",
                "course_info_merged: querySchedule 12 条 + queryCourseInfo 并集，新增 0 条，合计 12 条",
                "course_info_teacher: 本次并集补上教师姓名 0 条，并集后带教师姓名 0 条",
                "morning_sync: 今天 3 节课，共 3 个可签时段，首节 08:15 开始值守",
                "signed: 计算机组成原理(02) 7b872e35cdb74fe4",
            ),
        )
        val preview = IssueReportBuilder.buildPreviewText(input)
        // 连续空闲探测合并为 1 行附次数，无需手动删重复行。
        assertEquals(1, preview.lines().count { it.contains("轮探测") })
        assertTrue(preview.contains("×28"))
        // 内部过程行消失。
        assertFalse(preview.contains("course_info_merged"))
        assertFalse(preview.contains("course_info_teacher"))
        assertFalse(preview.contains("并集"))
        // 签到成功与早间同步结论保留可见。
        assertTrue(preview.contains("签到了"))
        assertTrue(preview.contains("morning_sync"))
        assertTrue(preview.contains("signed:"))
        assertTrue(preview.contains("共探测 29 轮"))
    }

    @Test
    fun `offline pending report saves and loads back`() {
        val dir = createTempDirectory("issue-report-test").toFile()
        try {
            val saved = IssueReportBuilder.savePendingReport(dir, "xm=李四\nerror=timeout", 123456L)
            assertTrue(saved.isFile)
            val loaded = IssueReportBuilder.loadPendingReports(dir)
            assertEquals(1, loaded.size)
            val text = loaded.single().readText(Charsets.UTF_8)
            assertFalse(text.contains("李四"))
            assertTrue(text.contains("error=timeout"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
