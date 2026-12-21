package edu.swun.aci.campus.ecard

object EcardPaymentCodeParser {
    private const val MIN_CODE_LENGTH = 8
    private const val MAX_CODE_LENGTH = 64
    private val VALID_CODE_REGEX = Regex("""^[A-Za-z0-9_+\-/=:.\|$%*]+$""")

    fun parse(
        raw: String,
        fetchedAtMillis: Long,
        ttlMillis: Long = EcardPaymentCode.TTL_MILLIS,
    ): Result<EcardPaymentCode> {
        val trimmed = raw.trim()
        val cleaned = if (
            trimmed.length >= 2 &&
            ((trimmed.startsWith('"') && trimmed.endsWith('"')) ||
                (trimmed.startsWith('\'') && trimmed.endsWith('\'')))
        ) {
            trimmed.substring(1, trimmed.length - 1).trim()
        } else {
            trimmed
        }
        if (cleaned.isEmpty()) {
            return Result.failure(IllegalArgumentException("付款码响应为空"))
        }
        val lower = cleaned.lowercase()
        if (cleaned.contains('<') || cleaned.contains('>') ||
            lower.contains("<!doctype") || lower.contains("<html") ||
            lower.contains("<script") || lower.contains("<body")
        ) {
            return Result.failure(IllegalArgumentException("付款码响应异常，请重新登录或重试"))
        }
        if (cleaned.startsWith('{') || cleaned.startsWith('[')) {
            return Result.failure(IllegalArgumentException("付款码响应格式异常"))
        }
        if (cleaned.length < MIN_CODE_LENGTH || cleaned.length > MAX_CODE_LENGTH) {
            return Result.failure(IllegalArgumentException("付款码长度异常"))
        }
        if (!VALID_CODE_REGEX.matches(cleaned)) {
            return Result.failure(IllegalArgumentException("付款码内容异常"))
        }
        val effectiveTtl = ttlMillis.coerceAtLeast(1_000L)
        return Result.success(
            EcardPaymentCode(
                code = cleaned,
                fetchedAtMillis = fetchedAtMillis,
                expiresAtMillis = fetchedAtMillis + effectiveTtl,
            ),
        )
    }
}
