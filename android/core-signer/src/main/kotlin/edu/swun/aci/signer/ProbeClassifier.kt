package edu.swun.aci.signer

/**
 * 一次页面内 `fetch` 的原始结果，对应 `tools/signer.py` 的 `{status, json, raw, exc}`。
 *
 * @param status HTTP 状态码；`-1` 表示 fetch 传输层直接抛异常（没拿到响应）。
 * @param json   解析成功的 JSON 对象（顶层非对象时为 null）。
 * @param raw    未能解析成 JSON 时的原始文本（截断到 300 字符，与 Python 侧一致）。
 * @param exc    fetch 抛出的异常文本。
 */
data class ProbeResponse(
    val status: Int?,
    val json: Map<String, Any?>? = null,
    val raw: String? = null,
    val exc: String? = null,
    val requireUser: Boolean = false,
)

/**
 * 探测结果分类。**纯函数**：同样的输入永远得到同样的四态，不读系统时间、不碰网络。
 *
 * 逐条对齐 `tools/signer.py:classify_probe_response`（含判定顺序，顺序本身就是契约）：
 *  1. status 为 null / -1            -> RUSHI_BLOCKED（fetch 传输崩溃）
 *  2. status == 412                  -> RUSHI_BLOCKED（瑞数挑战未通过）
 *  3. status == 400 且非 JSON 且 raw 空 -> RUSHI_BLOCKED（空体 400，指纹不匹配）
 *  4. status 301/302/401/403 或 HTML 登录页 -> SESSION_EXPIRED
 *  5. status != 200                  -> API_ERROR
 *  6. 非 JSON 对象                    -> API_ERROR
 *  7. loginOutFlag == 1（顶层或 data 内，数字或字符串）-> SESSION_EXPIRED
 *  8. code 401/403                   -> SESSION_EXPIRED
 *  9. code 非 null/200               -> API_ERROR
 * 10. requireUser 且缺 usertype/xh    -> SESSION_EXPIRED
 * 11. 其余                           -> OK
 *
 * **detail 一律先过 [RedactedSummary.scrub] 再截断**：这里的每一处 raw 都是服务端
 * 响应体，而 `user/info` 的响应体里就有姓名与学号。detail 会一路进通知与 logcat，
 * 所以脱敏必须在产生 detail 的**这一处**发生，而不是指望每个调用方记得再脱一次。
 */
object ProbeClassifier {

    private val HTML_LOGIN_MARKERS = listOf("<html", "authserver", "<form")

    fun classify(response: ProbeResponse): HealthResult {
        val status = response.status
        val json = response.json
        val raw = response.raw.orEmpty()

        if (status == null || status == -1) {
            val hint = response.exc?.let { safe(it, 300) } ?: safe(raw, 120)
            return HealthResult(HealthState.RUSHI_BLOCKED, "页面 fetch 异常：" + hint)
        }
        if (status == 412) {
            return HealthResult(HealthState.RUSHI_BLOCKED, "HTTP 412 瑞数挑战未通过")
        }
        if (status == 400 && json == null && raw.isBlank()) {
            return HealthResult(HealthState.RUSHI_BLOCKED, "HTTP 400 空响应体（疑似瑞数拦截/指纹不匹配）")
        }

        val rawLower = raw.lowercase()
        val looksLikeLoginHtml = json == null && (
            rawLower.trimStart().startsWith("<") ||
                HTML_LOGIN_MARKERS.any { rawLower.contains(it) }
            )
        if (status in AUTH_FAILURE_STATUSES || looksLikeLoginHtml) {
            return HealthResult(
                HealthState.SESSION_EXPIRED,
                "业务会话失效或跳转 CAS 登录页（status=" + status + " head=" + safe(raw, 80) + "）",
            )
        }
        if (status != 200) {
            return HealthResult(HealthState.API_ERROR, "HTTP status=" + status + " detail=" + safe(raw, 120))
        }
        if (json == null) {
            return HealthResult(HealthState.API_ERROR, "响应非 JSON 对象：raw=" + safe(raw, 120))
        }

        if (isLoginOutFlagSet(json["loginOutFlag"]) ||
            isLoginOutFlagSet(dataField(json)["loginOutFlag"])
        ) {
            return HealthResult(HealthState.SESSION_EXPIRED, "服务端返回 loginOutFlag=1（业务会话已失效）")
        }

        val code = asInt(json["code"])
        if (code == 401 || code == 403) {
            return HealthResult(HealthState.SESSION_EXPIRED, "服务端返回 code=" + code + "（业务会话失效）")
        }
        if (code != null && code != 200) {
            return HealthResult(
                HealthState.API_ERROR,
                "业务错误 code=" + code + " msg=" + safe(json["msg"]?.toString().orEmpty(), 120),
            )
        }

        if (response.requireUser) {
            // 与 Python 严格一致：data **是 dict 就用它**（哪怕是空 dict），否则用顶层。
            // 写成 ifEmpty { json } 会把「data 是空对象」误当成「没有 data」，
            // 于是从顶层找到残留的 usertype 判成 OK —— 一个已登出的响应会被判成健康。
            val inner = (json["data"] as? Map<String, Any?>) ?: json
            val usertype = inner["usertype"]?.toString()?.trim().orEmpty()
            val xh = inner["xh"]?.toString()?.trim().orEmpty()
            if (usertype.isEmpty() && xh.isEmpty()) {
                return HealthResult(
                    HealthState.SESSION_EXPIRED,
                    "user/info 缺少 usertype/xh（未登录或已退出）",
                )
            }
        }
        return HealthResult(HealthState.OK, "")
    }

    /** 脱敏 + 截断。detail 的每一个字符最终都会进通知与 logcat。 */
    private fun safe(text: String, limit: Int): String =
        RedactedSummary.scrub(text).take(limit)

    /** 与 Python 侧 `j.get("data") if isinstance(j.get("data"), dict) else j` 等价。 */
    private fun dataField(json: Map<String, Any?>): Map<String, Any?> =
        (json["data"] as? Map<String, Any?>) ?: emptyMap()

    /** Python 侧同时接受数字 1 与字符串 "1"。 */
    private fun isLoginOutFlagSet(value: Any?): Boolean = when (value) {
        1, 1L, 1.0 -> true
        is String -> value.trim() == "1"
        is Number -> value.toLong() == 1L
        else -> false
    }

    private fun asInt(value: Any?): Int? = when (value) {
        is Number -> value.toInt()
        is String -> value.trim().toIntOrNull()
        else -> null
    }

    private val AUTH_FAILURE_STATUSES = setOf(301, 302, 401, 403)
}

/** 分类结果：四态 + 面向日志/通知的 detail（**绝不**含姓名/学号/凭据）。 */
data class HealthResult(
    val state: HealthState,
    val detail: String = "",
) {
    val ok: Boolean get() = state == HealthState.OK
}
