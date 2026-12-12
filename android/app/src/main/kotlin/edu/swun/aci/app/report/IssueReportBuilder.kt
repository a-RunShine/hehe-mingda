package edu.swun.aci.app.report

import edu.swun.aci.signer.DailyEventFold
import edu.swun.aci.signer.RedactedSummary
import java.io.File
import java.net.URLEncoder

/**
 * 问题上报脱敏构建器（#346）：
 *  - 复用 [RedactedSummary.scrub]，并额外擦除 MAC、完整 activityId 与 Cookie/Authorization 头；
 *  - 默认不包含定位坐标与教室名，仅用户显式勾选后才加入；
 *  - 「复制」与「分享文件」共用同一份预览文本；
 *  - 「打开 GitHub Issue」固定指向公开库 `a-RunShine/hehe-mingda`，只带标题与短摘要。
 */
object IssueReportBuilder {

    const val PUBLIC_ISSUE_REPO: String = "a-RunShine/hehe-mingda"
    const val MAX_RECENT_LOGS: Int = 30

    private val HEADER_SECRET_RE = Regex(
        """(?i)(Cookie|Set-Cookie|Authorization)\s*[:=]\s*[^\r\n]+""",
    )
    private val MAC_RE = Regex("""\b(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\b""")
    private val ACTIVITY_ID_RE = Regex(
        """(?i)(activityId\s*[:=]\s*["']?)([A-Za-z0-9_-]{12,})""",
    )

    data class IssueReportInput(
        val appVersion: String,
        val androidVersion: String = "",
        val deviceModel: String = "",
        val errorType: String,
        val errorDetail: String,
        val recentRunLogs: List<String> = emptyList(),
        val dailyEvents: List<String> = emptyList(),
        val signFailures: List<String> = emptyList(),
        val runtimeSummary: String = "",
        val optionalRoomName: String? = null,
        val optionalCoordsText: String? = null,
        val includeLocationInfo: Boolean = false,
    )

    /** 统一文本脱敏：先走 [RedactedSummary.scrub]，再擦除 HTTP 凭据头、MAC 与长 activityId。 */
    fun scrubReportText(raw: String): String {
        val base = RedactedSummary.scrub(raw)
        val noHeaders = HEADER_SECRET_RE.replace(base) { match ->
            match.groupValues[1] + "=[已脱敏]"
        }
        val noMac = MAC_RE.replace(noHeaders, "[MAC]")
        return ACTIVITY_ID_RE.replace(noMac) { match ->
            val prefix = match.groupValues[1]
            val id = match.groupValues[2]
            prefix + id.take(6) + "..."
        }
    }

    /** 构建可编辑的脱敏日志预览（复制与分享文件共用此文本）。 */
    fun buildPreviewText(input: IssueReportInput): String {
        val sb = StringBuilder()
        sb.appendLine("## 问题诊断摘要")
        sb.appendLine("- 应用版本: ${scrubReportText(input.appVersion)}")
        if (input.androidVersion.isNotBlank()) {
            sb.appendLine("- 系统版本: ${scrubReportText(input.androidVersion)}")
        }
        if (input.deviceModel.isNotBlank()) {
            sb.appendLine("- 设备型号: ${scrubReportText(input.deviceModel)}")
        }
        sb.appendLine("- 错误类型: ${scrubReportText(input.errorType)}")
        sb.appendLine("- 错误详情: ${scrubReportText(input.errorDetail)}")

        if (input.includeLocationInfo) {
            input.optionalRoomName?.takeIf { it.isNotBlank() }?.let {
                sb.appendLine("- 教室: ${scrubReportText(it)}")
            }
            input.optionalCoordsText?.takeIf { it.isNotBlank() }?.let {
                sb.appendLine("- 坐标: ${scrubReportText(it)}")
            }
        }

        if (input.runtimeSummary.isNotBlank()) {
            sb.appendLine()
            sb.appendLine("### 运行时状态")
            sb.appendLine(scrubReportText(input.runtimeSummary))
        }

        val logs = input.recentRunLogs.takeLast(MAX_RECENT_LOGS)
        if (logs.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("### 最近运行日志（最多 $MAX_RECENT_LOGS 条）")
            // 与记录页共用折叠口（#24）：连续空闲探测行合并计数，签到成功、
            // 会话失效、瑞数拦截、收口等结论行逐条保留。脱敏在先、折叠在后。
            DailyEventFold.foldRunLines(logs.map { scrubReportText(it) })
                .forEach { sb.appendLine("- $it") }
        }

        if (input.dailyEvents.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("### 当日诊断事件")
            // 与记录页共用折叠口（#23）：重复诊断行合并计数，结论类逐条保留，
            // 内部拼数据过程行直接丢弃。脱敏在先、折叠在后，只做展示变换。
            DailyEventFold.foldLines(input.dailyEvents.map { scrubReportText(it) })
                .forEach { sb.appendLine("- $it") }
        }

        if (input.signFailures.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("### 当日签到失败记录")
            input.signFailures.forEach { sb.appendLine("- ${scrubReportText(it)}") }
        }

        return sb.toString().trimEnd()
    }

    /** 生成指向公开库 `a-RunShine/hehe-mingda` 的预填 GitHub Issue 链接（仅短摘要，不含长日志）。 */
    fun buildGitHubIssueUrl(
        title: String,
        shortSummary: String,
        appVersion: String,
    ): String {
        val safeTitle = scrubReportText(title).take(120)
        val body = buildString {
            appendLine("应用版本: ${scrubReportText(appVersion)}")
            appendLine()
            appendLine("## 现象摘要")
            appendLine(scrubReportText(shortSummary).take(600))
            appendLine()
            appendLine("## 脱敏诊断日志")
            appendLine("（请在此粘贴刚复制或分享导出的脱敏日志）")
        }
        val encodedTitle = URLEncoder.encode(safeTitle, "UTF-8")
        val encodedBody = URLEncoder.encode(body, "UTF-8")
        return "https://github.com/$PUBLIC_ISSUE_REPO/issues/new?title=$encodedTitle&body=$encodedBody"
    }

    /** 无网络时暂存脱敏包到本地，恢复后可重开提交。 */
    fun savePendingReport(dir: File, content: String, atEpochMillis: Long): File {
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, "issue-report-$atEpochMillis.md")
        file.writeText(scrubReportText(content), Charsets.UTF_8)
        return file
    }

    fun loadPendingReports(dir: File): List<File> {
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles { f -> f.isFile && f.name.startsWith("issue-report-") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }
}
