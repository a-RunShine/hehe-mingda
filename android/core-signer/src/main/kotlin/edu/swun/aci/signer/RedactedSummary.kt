package edu.swun.aci.signer

/**
 * 批量探针结果的**脱敏**摘要。
 *
 * 判据（AGENTS.md）：脱敏后的产物能否安全地给协作者看。姓名 `xm` 与学号 `xh`
 * 属于必须打码的值 —— 通知、日志、导出的诊断包全都走这里，一次都不许漏。
 *
 * 注意不是「删掉字段」而是「值打码」：字段名与结构要保留，否则产物失去证据价值。
 *
 * 这个类有**两条**脱敏路径，缺一不可：
 *  1. [redact]：结构化 JSON 的字段级打码；
 *  2. [scrub]：**自由文本**打码。分类器会把服务端原始响应片段（`raw.take(80)`）
 *     拼进 detail，而 `user/info` 的响应体里就躺着实名与学号。只做结构化打码
 *     等于放过这条链路——评审 H8 就是这么漏的。
 */
object RedactedSummary {

    /** 打码后的占位（与 docs/investigation/README.md 的口径一致）。 */
    const val NAME_PLACEHOLDER: String = "[姓名]"
    const val ID_PLACEHOLDER: String = "[学号]"
    const val CLASS_PLACEHOLDER: String = "[班级]"

    /**
     * 口令种子、会话令牌与 Cookie 值各自的占位符（#155）。
     *
     * 为什么单独给它们三种占位而不是统统写成「[已脱敏]」：日志页要能一眼分辨
     * 「这里原本是 TOTP 种子 / 这里是 Bearer 令牌 / 这里是会话 Cookie」——三者泄漏后的
     * 危害不同（种子能离线算出所有签到码，令牌能用一次，Cookie 能用一段时间），
     * 排查时该先改什么完全取决于它是哪一种。
     */
    const val TOTP_PLACEHOLDER: String = "[种子]"
    const val TOKEN_PLACEHOLDER: String = "[令牌]"
    const val SESSION_PLACEHOLDER: String = "[会话]"

    /** 会被打码的班级字段（user/info 里可能的几种写法）。 */
    private val CLASS_KEYS = setOf("bjmc", "bjname", "classname")

    /** 会被打码的字段名。 */
    private val SENSITIVE_KEYS = setOf(
        "xm", "xh", "realname", "realName", "studentName",
    ) + CLASS_KEYS

    /** 键值对形态的班级：`"bjmc":"软件工程2401"`。 */
    private val TEXT_CLASS_RE = Regex(
        """(["']?(?:bjmc|bjname|classname)["']?\s*[:=]\s*["']?)([^"',;}\s&]+)""",
        RegexOption.IGNORE_CASE,
    )

    /** 键值对形态的姓名：`"xm":"张三"` / `xm=张三` / `xm: 张三`。 */
    private val TEXT_NAME_RE = Regex(
        """(["']?(?:xm|realname|realName|studentName)["']?\s*[:=]\s*["']?)([^"',;}\s&]+)""",
        RegexOption.IGNORE_CASE,
    )

    /** 键值对形态的学号：`"xh":"202400000001"`。 */
    private val TEXT_ID_RE = Regex(
        """(["']?xh["']?\s*[:=]\s*["']?)([^"',;}\s&]+)""",
        RegexOption.IGNORE_CASE,
    )

    /** 裸的长数字串：12~18 位，是学号最常见的形态。纯长度启发，不改动短数字。 */
    private val BARE_ID_RE = Regex("""\b\d{12,18}\b""")

    /**
     * 口令种子的键值对形态：`totpSecret=JBSWY3DP...` / `"totpSecret":"..."`（#155）。
     *
     * 为什么必须在这里擦：`signin/detail` 的响应体里就带着它，而探针 detail 会抄一段
     * 原始响应。拿到完整种子等于能离线算出该活动的**所有**签到码 —— 比一次会话更严重。
     */
    private val TEXT_TOTP_RE = Regex(
        """(["']?(?:totpSecret|totp_secret|totp)["']?\s*[:=]\s*["']?)([A-Za-z2-7]{8,})""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Bearer 令牌：`Authorization: Bearer eyJ...` / 裸 `Bearer <token>`（#155）。
     *
     * 值部分按 JWT / base64url 字符集取，长度门槛 8：短于此的不是令牌，
     * 放宽会把「Bearer 认证」这类说明文字打成占位符。
     */
    private val BEARER_RE = Regex("""(?i)(bearer\s+)([A-Za-z0-9._~+/=-]{8,})""")

    /**
     * 业务会话 Cookie 的值：`JSESSIONID=...` / `CASTGC=...`（#155）。
     *
     * 名单只取 [AuthSessionCookies.NAMES] 里那几个真会被清的名字 —— 这正是「可清」与
     * 「是凭据」同一份定义的地方。瑞数通行证的名字随会话变化，仓库口径一律写占位符，
     * 所以这里不猜它的名字，只擦这 6 个已知的。
     */
    private val TEXT_COOKIE_RE = Regex(
        // 前面的负向后行断言挡掉 `subroute=` / `last_route=` 这类**不是** Cookie 的键：
        // 误伤会把一条纯诊断行打成占位符，日志于是失去排查价值。
        "(?<![A-Za-z0-9_])(" + AuthSessionCookies.NAMES.joinToString("|") +
            ")(\\s*[:=]\\s*)([A-Za-z0-9._~+/=-]{8,})",
        RegexOption.IGNORE_CASE,
    )

    /**
     * 生成人类可读的一行摘要：只包含四态、耗时与首个异常轮的细节，**不含任何身份字段**。
     *
     * detail 在这里**再脱敏一遍**：调用方可能已经把服务端原文塞进 detail，
     * 摘要出口不能假设上游干净（CODING_STANDARDS 第 2 条：不要指望调用方守规矩）。
     *
     * @param rounds 每轮的 (序号, 四态, detail)
     */
    fun summarize(rounds: List<ProbeRound>, totalElapsedMs: Long): String {
        if (rounds.isEmpty()) return "共 0 轮：没有执行任何探测"
        val ok = rounds.count { it.state == HealthState.OK }
        val counts = HealthState.entries.joinToString(" / ") { state ->
            state.wire + "=" + rounds.count { it.state == state }
        }
        val firstAbnormal = rounds.firstOrNull { it.state != HealthState.OK }
        return buildString {
            append("共 ").append(rounds.size).append(" 轮，成功 ").append(ok).append("（")
            append(counts).append("），耗时 ").append(totalElapsedMs).append("ms")
            if (firstAbnormal != null) {
                append("；首个异常轮 ").append(firstAbnormal.state.wire)
                if (firstAbnormal.detail.isNotBlank()) {
                    append("：").append(scrub(firstAbnormal.detail).take(120))
                }
            }
        }
    }

    /**
     * 自由文本脱敏：键值对形态的姓名/学号替换成占位符，裸长数字串亦替换。
     *
     * 为什么必须有这一条：`ProbeClassifier` 的 detail 里带 `raw.take(80)` / `raw.take(120)`，
     * 而 raw 就是服务端响应体。结构化打码看不见字符串里的 `"xm":"张三"`。
     */
    fun scrub(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        var out = TEXT_ID_RE.replace(text) { match -> match.groupValues[1] + ID_PLACEHOLDER }
        out = TEXT_NAME_RE.replace(out) { match -> match.groupValues[1] + NAME_PLACEHOLDER }
        out = TEXT_CLASS_RE.replace(out) { match -> match.groupValues[1] + CLASS_PLACEHOLDER }
        // #155：会话凭据与口令种子。顺序是先「带键的」再「裸 Bearer」，最后才是裸长数字，
        // 否则令牌里的长数字段会先被当成学号，剩下的残片又拼不出一条完整的打码痕迹。
        out = TEXT_TOTP_RE.replace(out) { match -> match.groupValues[1] + TOTP_PLACEHOLDER }
        out = BEARER_RE.replace(out) { match -> match.groupValues[1] + TOKEN_PLACEHOLDER }
        out = TEXT_COOKIE_RE.replace(out) { match ->
            match.groupValues[1] + match.groupValues[2] + SESSION_PLACEHOLDER
        }
        out = BARE_ID_RE.replace(out, ID_PLACEHOLDER)
        return out
    }

    /**
     * 递归脱敏一个 JSON-like 结构：敏感键的值替换成占位符，其余原样保留。
     *
     * 为什么递归：user/info 的真实结构是 `{"data": {"xh": ..., "xm": ...}}`，
     * 只处理顶层等于漏掉全部身份字段。
     */
    fun redact(value: Any?): Any? = when (value) {
        is Map<*, *> -> value.entries.associate { (k, v) ->
            val key = k?.toString().orEmpty()
            if (isSensitiveKey(key)) key to placeholderFor(key) else key to redact(v)
        }
        is List<*> -> value.map { redact(it) }
        is String -> scrub(value)
        else -> value
    }

    /** 摘要里是否残留可能的身份值（供单测与运行时自检使用）。 */
    fun leaksIdentity(summary: String, knownNames: List<String>): Boolean =
        knownNames.any { it.isNotBlank() && summary.contains(it) }

    private fun isSensitiveKey(key: String): Boolean =
        SENSITIVE_KEYS.any { it.equals(key, ignoreCase = true) }

    private fun placeholderFor(key: String): String = when {
        key.equals("xm", ignoreCase = true) || key.contains("name", ignoreCase = true) -> NAME_PLACEHOLDER
        CLASS_KEYS.any { it.equals(key, ignoreCase = true) } -> CLASS_PLACEHOLDER
        else -> ID_PLACEHOLDER
    }
}

/** 单轮探测记录。 */
data class ProbeRound(
    val index: Int,
    val state: HealthState,
    val detail: String = "",
    val elapsedMs: Long = 0L,
)
