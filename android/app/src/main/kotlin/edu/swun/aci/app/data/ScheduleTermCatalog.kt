package edu.swun.aci.app.data

import edu.swun.aci.signer.filterTermsByAdmissionYear

/**
 * 学期切换弹层里的一项：来自校园网关学期目录，或本地已缓存的浏览学期。
 *
 * [isActive] 是「当前在读 / 值守学期」标记：它永远由 [SemesterCache] 的学期代号决定，
 * 不随用户在课表页浏览哪个学期变化。
 */
data class ScheduleTermChoice(
    val id: String,
    val label: String,
    val isActive: Boolean,
    val cached: Boolean = false,
    val isNextTerm: Boolean = false,
)

/**
 * 轻量学期目录（Spec #53 第一期）：
 *  - 优先使用校园网关已有的学期列表（`GatewayScoreSource.fetchTerms`）；
 *  - 成绩目录可能落后于排课发布，保底展示当前在读学期及紧接的下一常规学期；
 *  - 本地已缓存过的浏览学期也并入目录，离线时仍能切回去看。
 *
 * 纯函数，JVM 单测直接断言顺序、去重与「当前在读」标记。
 */
object ScheduleTermCatalog {

    private val TERM_ID = Regex("""^(\d{4}-\d{4})-(\d+)$""")

    /** `2026-2027-2` → `2026-2027 第2学期`；不认识的形态原样返回。 */
    fun labelFor(termId: String): String {
        val id = termId.trim()
        val match = TERM_ID.matchEntire(id) ?: return id
        return match.groupValues[1] + " 第" + match.groupValues[2] + "学期"
    }

    /**
     * 汇总成一个去重、按学期代号降序（未来学期在前、历史学期在后）的列表。
     *
     * @param gatewayTermIds 网关学期目录里的学期代号（顺序不重要）。
     * @param activeTermId 当前在读 / 值守学期代号；空串时只用一个占位项。
     * @param activeTermLabel 在读学期的展示名（教务带回的值，如「2026-2027-1」）。
     * @param cachedTermIds 本地已缓存的浏览学期代号。
     */
    fun choices(
        gatewayTermIds: List<String>,
        activeTermId: String,
        activeTermLabel: String = "",
        cachedTermIds: List<String> = emptyList(),
        admissionYear: Int? = null,
        fallbackUsername: String? = null,
    ): List<ScheduleTermChoice> {
        val active = activeTermId.trim()
        val ids = LinkedHashSet<String>()
        if (active.isNotEmpty()) ids.add(active)
        val nextTerm = nextRegularTerm(active)
        if (nextTerm != null) ids.add(nextTerm)
        for (id in gatewayTermIds) {
            val clean = id.trim()
            if (clean.isNotEmpty()) ids.add(clean)
        }
        val cached = cachedTermIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        for (id in cached) ids.add(id)
        val visibleIds = filterTermsByAdmissionYear(ids.toList(), admissionYear, fallbackUsername)
        return visibleIds
            .sortedWith(compareByDescending<String> { it }.thenBy { it })
            .map { id ->
                val label = if (id == active && activeTermLabel.isNotBlank()) {
                    activeTermLabel.trim()
                } else {
                    labelFor(id)
                }
                ScheduleTermChoice(
                    id = id,
                    label = label,
                    isActive = id == active,
                    cached = id in cached,
                    isNextTerm = id == nextTerm,
                )
            }
    }

    /** 成绩目录不是排课发布目录。只推导紧接的一学期作为查询入口，不声称已发布。 */
    private fun nextRegularTerm(active: String): String? {
        val match = TERM_ID.matchEntire(active) ?: return null
        val years = match.groupValues[1].split('-')
        val start = years[0].toIntOrNull() ?: return null
        val end = years[1].toIntOrNull() ?: return null
        if (end != start + 1) return null
        return when (match.groupValues[2]) {
            "1" -> "${match.groupValues[1]}-2"
            "2" -> "$end-${end + 1}-1"
            else -> null
        }
    }

    /** 网关只给出 `xn` / `xq` 时拼成与课表接口一致的学期代号。 */
    fun idFromYearAndTerm(year: String, term: Int): String {
        val clean = year.trim()
        if (clean.isEmpty() || term <= 0) return ""
        return "$clean-$term"
    }
}
