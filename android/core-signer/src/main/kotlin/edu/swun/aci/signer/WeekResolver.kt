package edu.swun.aci.signer

/** 教学周集合解析结果；[source] 区分规则过滤为空与不可解析。 */
data class WeekResolution(
    val weeks: Set<Int>,
    val source: Source,
    val warnings: List<String> = emptyList(),
) {
    /** 周次来源。与契约 fixture 的 sourceValues 一一对应。 */
    enum class Source { ZCMC, SKZC_BITMAP, NONE }
}

/** 教学周解析（优先解析 `zcmc`，有合法分段时不回退 `skzc` 位图）。 */
object WeekResolver {

    /** `skzc` 位图的最小长度（16 周）。短于此的串不是位图，是脏数据。 */
    const val MIN_BITMAP_LENGTH: Int = 16

    private const val RANGE_SEPARATORS = "-~～–—至"

    /** 单双周标注：裸写（单/双/单周/双周）或括号写法；括号开闭不要求全半角配对。 */
    private const val PARITY_TOKEN = """(?:[单双]周?|[\(\（\[【]\s*[单双]\s*周?\s*[\)\）\]】])"""

    /** 周次段尾部允许出现的字符单元：周字、裸单双、括号标注（可省略单双）。 */
    private const val SUFFIX_PIECE = """(?:周|[单双]|[\(\（\[【]\s*[单双]?\s*周?\s*[\)\）\]】])"""

    private val SEGMENT = Regex(
        """\s*第?\s*(?<pre>$PARITY_TOKEN)?\s*(?<start>\d+)\s*""" +
            """(?:[$RANGE_SEPARATORS]\s*(?<end>\d+)\s*)?(?<suffix>(?:$SUFFIX_PIECE\s*)*)""",
    )
    private val ALLOWED_SUFFIX = Regex("""^(?:周)?(?:$PARITY_TOKEN)?(?:周)?$""")
    private val SEPARATORS = Regex("[,，、;；]")
    private val WHITESPACE = Regex("\\s+")

    /** 解析单门课教学周与告警（告警不含身份字段）。 */
    fun resolve(course: CourseScheduleItem): WeekResolution {
        val parsed = parseZcmc(course.zcmc)
        val warnings = ArrayList<String>()
        for (part in parsed.unknownParts) {
            warnings.add(warn("zcmc 存在无法解析的分段 '" + part + "'，已跳过该分段", course))
        }
        if (parsed.weeks.isNotEmpty()) {
            // 已解析出周次但仍有未识别分段：把可用位图并入，避免未识别分段静默丢课。
            // 来源仍归 ZCMC；位图不可用或全 0 时维持原结果。
            val bitmap = course.skzc
            if (parsed.unknownParts.isNotEmpty() && isBitmap(bitmap)) {
                val bitmapWeeks = bitmapWeeks(bitmap!!)
                if (bitmapWeeks.isNotEmpty()) {
                    warnings.add(
                        warn(
                            "zcmc 存在未识别分段，已将 skzc 位图周次并入：len=" + bitmap.length +
                                " -> weeks=" + bitmapWeeks.sorted(),
                            course,
                        ),
                    )
                    return WeekResolution(
                        parsed.weeks + bitmapWeeks, WeekResolution.Source.ZCMC, warnings,
                    )
                }
            }
            return WeekResolution(parsed.weeks, WeekResolution.Source.ZCMC, warnings)
        }
        if (parsed.matchedParts > 0) {
            warnings.add(
                warn("zcmc 奇偶规则过滤后无教学周，以 zcmc 规则为准且未回退 skzc 位图", course),
            )
            return WeekResolution(emptySet(), WeekResolution.Source.NONE, warnings)
        }
        val bitmap = course.skzc
        if (isBitmap(bitmap)) {
            val weeks = bitmapWeeks(bitmap!!)
            if (weeks.isEmpty()) {
                warnings.add(
                    warn("zcmc 未展开且 skzc 位图全 0（无教学周，len=" + bitmap.length + "），不入课表", course),
                )
                return WeekResolution(emptySet(), WeekResolution.Source.NONE, warnings)
            }
            warnings.add(
                warn(
                    "zcmc 未展开出教学周，已回退 skzc 位图：len=" + bitmap.length +
                        " -> weeks=" + weeks.sorted(),
                    course,
                ),
            )
            return WeekResolution(weeks, WeekResolution.Source.SKZC_BITMAP, warnings)
        }
        warnings.add(
            warn("zcmc 未展开出任何教学周且 skzc 位图不可用：" + bitmapReason(bitmap), course),
        )
        return WeekResolution(emptySet(), WeekResolution.Source.NONE, warnings)
    }

    /** `skzc` 是不是一个可用的位图：字符串、纯 0/1、长度 >= [MIN_BITMAP_LENGTH]。 */
    fun isBitmap(skzc: String?): Boolean =
        skzc != null && skzc.length >= MIN_BITMAP_LENGTH && skzc.all { it == '0' || it == '1' }

    private fun bitmapWeeks(bitmap: String): Set<Int> =
        bitmap.withIndex().filter { it.value == '1' }.map { it.index + 1 }.toSet()

    private fun bitmapReason(skzc: String?): String = when {
        skzc == null || skzc.isEmpty() -> "空"
        skzc.any { it != '0' && it != '1' } -> "非纯0/1串"
        else -> "长度不足" + MIN_BITMAP_LENGTH + "(len=" + skzc.length + ")"
    }

    private fun warn(reason: String, course: CourseScheduleItem): String =
        reason + "（课程=" + course.kcm + " kbid=" + course.kbid + " jxbid=" + course.jxbid +
            ", zcmc='" + course.zcmc + "'）"

    /** 单个周次段：起止周与显式奇偶（1=单 / 0=双 / null=未声明）。 */
    private data class Segment(val start: Int, val end: Int, val parity: Int?) {
        fun weeks(inheritedParity: Int?): Set<Int> {
            val effective = parity ?: inheritedParity
            return (start..end).filter { effective == null || it % 2 == effective }.toSet()
        }
    }

    /**
     * 把一个分隔符分段拆成若干「空白分隔」的周次段，返回 (segments, 是否整段可识别)。
     *
     * 整段无法完整识别时返回 `([], false)`，不做部分猜测；段内空白允许
     * （`第 1-15 周（单周）`），纯空格分隔的多个段（`3-5周(单) 9周`）分别解析。
     * 共享后缀由 [parseZcmc] 施加。
     */
    private fun parseSegment(rawChunk: String?): Pair<List<Segment>, Boolean> {
        val chunk = rawChunk.orEmpty()
        val segments = ArrayList<Segment>()
        var pos = 0
        while (pos < chunk.length) {
            if (chunk[pos].isWhitespace()) {
                pos += 1
                continue
            }
            val match = SEGMENT.matchAt(chunk, pos) ?: return emptyList<Segment>() to false
            val start = match.groups["start"]?.value?.toIntOrNull()
                ?: return emptyList<Segment>() to false
            val end = match.groups["end"]?.value?.toIntOrNull() ?: start
            val pre = match.groups["pre"]?.value ?: ""
            val suffix = WHITESPACE.replace(match.groups["suffix"]?.value ?: "", "")
            val combined = pre + suffix
            if (start <= 0 || end < start) return emptyList<Segment>() to false
            if (combined.contains('单') && combined.contains('双')) return emptyList<Segment>() to false
            if (!ALLOWED_SUFFIX.matches(suffix)) return emptyList<Segment>() to false
            val parity = when {
                combined.contains('单') -> 1
                combined.contains('双') -> 0
                else -> null
            }
            segments.add(Segment(start, end, parity))
            if (match.range.last < match.range.first) return emptyList<Segment>() to false
            pos = match.range.last + 1
        }
        return segments to true
    }

    internal data class ParsedZcmc(
        val weeks: Set<Int>,
        val unknownParts: List<String>,
        val matchedParts: Int,
    )

    /**
     * 拆分并解析 zcmc。
     *
     * 分隔符切出的分段再按空白拆分；当最后一个分段的末尾周次段带显式单/双周后缀时，
     * 其余没有显式声明的周次段继承该奇偶（`1-5,9-13周(单)` 的前段也按单周过滤）；
     * 显式后缀优先，末尾段没有奇偶后缀时不传播。
     */
    internal fun parseZcmc(zcmc: String?): ParsedZcmc {
        val weeks = LinkedHashSet<Int>()
        val unknown = ArrayList<String>()
        var matched = 0
        if (zcmc.isNullOrEmpty()) return ParsedZcmc(emptySet(), emptyList(), 0)

        val parsed = ArrayList<Triple<String, List<Segment>, Boolean>>()
        for (rawChunk in SEPARATORS.split(zcmc)) {
            val chunk = rawChunk.trim()
            if (chunk.isEmpty()) continue
            val (segments, ok) = parseSegment(chunk)
            parsed.add(Triple(chunk, segments, ok))
        }
        val inherited = parsed.lastOrNull()?.let { (_, segments, ok) ->
            if (ok && segments.isNotEmpty()) segments.last().parity else null
        }
        for ((chunk, segments, ok) in parsed) {
            if (!ok) {
                unknown.add(chunk)
                continue
            }
            matched += 1
            for (segment in segments) {
                weeks.addAll(segment.weeks(segment.parity ?: inherited))
            }
        }
        return ParsedZcmc(weeks, unknown, matched)
    }
}
