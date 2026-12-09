package edu.swun.aci.signer.session

import edu.swun.aci.signer.RedactedSummary

/**
 * 会话对外文案的统一脱敏出口。
 *
 * 判据只有一条：**脱敏后的产物能否安全地给协作者看**。会话的 detail / message
 * 会流向日志、通知、账本与异常提示，所以只保留字段名、位置与原因，抹掉值本身：
 * `CASTGC`、`JSESSIONID`、`Authorization`、业务 token、`sign`。
 *
 * 复用 [RedactedSummary.scrub] 处理姓名 / 学号 / 口令种子 / Bearer / 长数字，
 * 这里再补上 token 与 sign 两类短值（它们的值不一定是长数字，RedactedSummary
 * 抓不到）。
 */
object SessionRedaction {

    const val SESSION_PLACEHOLDER: String = "[会话]"
    const val TOKEN_PLACEHOLDER: String = "[令牌]"
    const val SIGN_PLACEHOLDER: String = "[签名]"

    /** `CASTGC=...` / `JSESSIONID: ...`。 */
    private val COOKIE_RE = Regex(
        """(?i)\b(CASTGC|JSESSIONID)\b(\s*[:=]\s*["']?)([^"',;}\s&]+)""",
    )

    /** `Authorization: Bearer <token>`：Bearer 与值一起抹掉，避免留下孤儿令牌。 */
    private val AUTHORIZATION_RE = Regex(
        """(?i)\b(Authorization)\b(\s*[:=]\s*)(?:Bearer\s+)?["']?[A-Za-z0-9._~+/=<>-]+""",
    )

    /** `token=...` / `"token":"..."`；32 位业务 token 是主要形态。 */
    private val TOKEN_RE = Regex(
        """(?i)\b(token)\b(\s*[:=]\s*["']?)([A-Za-z0-9._~+/=-]{8,})""",
    )

    /** `sign=...` / `"sign":"..."`；无盐 MD5 是 32 位十六进制。 */
    private val SIGN_RE = Regex(
        """(?i)\b(sign)\b(\s*[:=]\s*["']?)([A-Za-z0-9._~+/=-]{6,})""",
    )

    fun scrub(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        var out = AUTHORIZATION_RE.replace(text) { match ->
            match.groupValues[1] + match.groupValues[2] + SESSION_PLACEHOLDER
        }
        out = COOKIE_RE.replace(out) { match ->
            match.groupValues[1] + match.groupValues[2] + SESSION_PLACEHOLDER
        }
        out = TOKEN_RE.replace(out) { match ->
            match.groupValues[1] + match.groupValues[2] + TOKEN_PLACEHOLDER
        }
        out = SIGN_RE.replace(out) { match ->
            match.groupValues[1] + match.groupValues[2] + SIGN_PLACEHOLDER
        }
        return RedactedSummary.scrub(out)
    }
}
