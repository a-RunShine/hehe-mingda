package edu.swun.aci.campus.ecard

import java.math.BigDecimal
import java.math.RoundingMode

object EcardBalanceHtmlParser {
    private val genericBalancePattern = Regex(
        """[账帐][户户]余额\s*[：:]\s*<input\b[^>]*\bvalue\s*=\s*["']([^"']*)["'][^>]*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val genericStatusPattern = Regex(
        """[账帐][户户]状态\s*[：:]\s*<input\b[^>]*\bvalue\s*=\s*["']([^"']*)["'][^>]*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    fun parse(html: String, fetchedAtMillis: Long): EcardSummary? {
        if (html.isBlank()) return null
        val balanceRaw = genericBalancePattern.find(html)?.groupValues?.getOrNull(1)
            ?: return null
        val balanceFen = parseYuanToFen(balanceRaw) ?: return null
        val statusText = genericStatusPattern.find(html)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        return EcardSummary(
            balanceFen = balanceFen,
            fetchedAtMillis = fetchedAtMillis,
            statusText = statusText,
        )
    }

    internal fun parseYuanToFen(raw: String): Long? {
        val cleaned = raw.trim()
            .removeSuffix("元")
            .replace(",", "")
            .trim()
        if (cleaned.isEmpty()) return null
        return runCatching {
            BigDecimal(cleaned)
                .multiply(BigDecimal(100))
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact()
        }.getOrNull()
    }
}
