package edu.swun.aci.signer

import java.net.URI
import java.net.URISyntaxException

/**
 * 全屏登录页那一条**紧凑诊断条**的文案（纯函数）。
 *
 * 为什么需要它：真机卡在 `/jwmobile/index` 的两个蓝点时，可能的死因至少有三种——
 * 缺 Cookie（302 回 CAS）、瑞数把 `; wv)` UA 拦了（400/412）、或静态资源挂了。没有
 * `adb logcat` 时，唯一能区分它们的信息就是「最近一次 HTTP 错误码 + 路径」。所以这一行
 * 必须**短、可读、可复制给协作者**。
 *
 * 三个约束，每个都有真实失败形态：
 *  1. **脱敏**（[RedactedSummary.scrub]）：URL 里可能带 `?ticket=ST-...`，那是凭据；
 *  2. **只留 path**，不含 query —— 同 1 的理由，也让人一眼看清是哪个接口；
 *  3. **有上限**：这条要挤进 1~2 行，超长的错误描述会把状态码挤出屏幕。
 */
object WebDiagnostics {

    /** 单行文案上限。两行放得下，再多就滚不到了。 */
    const val MAX_LINE_LENGTH: Int = 160

    /**
     * 从 URL 里取「路径」，丢了 scheme/host/query/fragment。
     *
     * 为什么不用 [JwcUrl.safeOriginLabel]：那个只说域，而排查要的是**哪个接口**。
     * 为什么不做成通用 URL 解析：畸形输入必须返回可读的兜底值，不能抛异常——它跑在
     * `onReceivedHttpError` 回调里，抛出去就是一次崩溃。
     */
    fun pathLabel(url: String?): String {
        if (url.isNullOrEmpty()) return "<空地址>"
        val path = try {
            URI(url).rawPath.orEmpty()
        } catch (e: URISyntaxException) {
            ""
        }
        if (path.isEmpty()) {
            // 退化路径：手工切掉 scheme/host 与 query，至少还能看出是哪一段。
            val head = url.split("?", limit = 2).first().split("#", limit = 2).first()
            val afterHost = head.substringAfter("://", head).substringAfter('/', "")
            return "/" + afterHost
        }
        return path
    }

    /**
     * `onReceivedHttpError` 的那一行：`HTTP 412 · /jwmobile/biz/user/info`。
     *
     * 状态码在前：人先看码，再看接口。反过来的话每个字都要读一遍才知道是不是 4xx。
     */
    fun httpErrorLine(statusCode: Int, url: String?, reason: String? = null): String {
        val head = "HTTP " + statusCode + " · " + pathLabel(url)
        val trimmedReason = RedactedSummary.scrub(reason.orEmpty()).trim()
        return clamp(if (trimmedReason.isEmpty()) head else head + " · " + trimmedReason)
    }

    /**
     * `onReceivedError` 的那一行（传输层失败，没有状态码）。
     *
     * 这类错误最常见的是 `net::ERR_EMPTY_RESPONSE`（现场首开常态）与
     * `net::ERR_CONNECTION_RESET`（WAF 直接断连），所以描述必须原样带出来。
     */
    fun networkErrorLine(errorCode: Int, description: String?, url: String?): String {
        val safe = RedactedSummary.scrub(description.orEmpty()).trim()
        val body = if (safe.isEmpty()) "网络错误 " + errorCode else "网络错误 " + errorCode + " · " + safe
        return clamp(body + " · " + pathLabel(url))
    }

    /**
     * 「用本页测探针」的结果行：`探针 ok · 812ms` 或 `探针 api_error · 探针回传超时`。
     *
     * @param stateWire 四态线上值（`ok` / `rushi_blocked` / `session_expired` / `api_error`），
     *                  与 Python 侧同名，粘贴给协作者时不需要翻译。
     */
    fun probeLine(stateWire: String, detail: String, elapsedMs: Long): String {
        val head = "探针 " + stateWire + " · " + elapsedMs + "ms"
        val safeDetail = RedactedSummary.scrub(detail).trim()
        return clamp(if (safeDetail.isEmpty()) head else head + " · " + safeDetail)
    }

    /**
     * 课表探针的那一行：`课表 2026-2027-1 第13周 · 本周 12 条（理论 10/调课 2）`。
     *
     * 为什么必须单独一行而不是塞进 [probeLine]：这一条回答的是「全屏页中间为什么空白」，
     * 它与「会话健不健康」是两个问题。混在一行里，先到的那个会把后到的挤掉。
     */
    fun scheduleLine(outcome: ScheduleQueryProbe.Outcome): String = clamp(outcome.line)

    /**
     * 全屏页 `onConsoleMessage` 的 ERROR 行：`JS ERROR · 上传于 index.js:12 · xxx`。
     *
     * 为什么要它：教务页是 qiankun 微前端，白屏绝大多数时候是**前端 JS 抛错**而不是接口。
     * 没有这一行，「接口没数据」与「框架没起来」在屏幕上完全同形。正文必须脱敏 +
     * 截断：控制台消息里可能带响应体片段。
     */
    fun consoleErrorLine(message: String?, sourceId: String?, lineNumber: Int): String {
        val where = safeShort(sourceId)
        val body = safeShort(message)
        val head = "JS ERROR" + (if (where.isEmpty()) "" else " · " + where) +
            (if (lineNumber > 0) ":" + lineNumber else "")
        return clamp(if (body.isEmpty()) head else head + " · " + body)
    }

    /** 一条「这页到底在哪」的状态行：`当前 https://ktkq.swun.edu.cn · 未落教务域`。 */
    fun pageLine(url: String?, isJwc: Boolean): String {
        val label = JwcUrl.safeOriginLabel(url)
        return clamp("当前 " + label + (if (isJwc) " · 已在教务域" else " · 未落教务域"))
    }

    /**
     * 组装全屏页诊断条的多行输出。
     *
     * 为什么不能用单分支 `when`（2026-11-27 真机缺陷）：点「用本页测探针」后 `probeLine`
     * 永远非空，单分支 `when` 命中 `probeLine` 就直接返回，导致 `scheduleLine`（课表条数）
     * 与 `consoleLine`（前端 JS 报错）永远被遮住、无法上屏。改成按固定顺序保留全部非空行，
     * 只有四类动态信号都为空时才退回 `pageLine`。
     */
    fun composeLines(
        errorLine: String,
        probeLine: String,
        scheduleLine: String,
        consoleLine: String,
        pageLine: String,
    ): List<String> {
        val active = listOf(errorLine, probeLine, scheduleLine, consoleLine)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (active.isNotEmpty()) return active
        val fallback = pageLine.trim()
        return if (fallback.isEmpty()) emptyList() else listOf(fallback)
    }

    /** 单条片段的上限：控制台消息可能是一整段报错正文，不能让一行吃掉整块屏。 */
    private const val FRAGMENT_LIMIT: Int = 70

    private fun safeShort(text: String?): String {
        val safe = RedactedSummary.scrub(text.orEmpty()).trim().replace('\n', ' ')
        return if (safe.length > FRAGMENT_LIMIT) safe.take(FRAGMENT_LIMIT - 1) + "…" else safe
    }

    private fun clamp(text: String): String =
        if (text.length > MAX_LINE_LENGTH) text.take(MAX_LINE_LENGTH - 1) + "…" else text
}
