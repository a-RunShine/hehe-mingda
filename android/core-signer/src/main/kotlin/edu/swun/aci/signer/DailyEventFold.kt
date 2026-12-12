package edu.swun.aci.signer

/**
 * 当日诊断事件的共享折叠口（#23 / #24 / Spec #21）。
 *
 * 同一原因的重复诊断行按「种类 + 课程身份」合并为一行并附重复次数（`×N`），
 * 时刻取首次出现时刻。调用方只做展示时折叠：本地落盘格式、排序与 30 条上限不变，
 * 不做数据迁移。
 *
 * 两条调用链共用这一份实现，不各写一遍：
 *  - 记录页投影（`:app` 的 `buildLogTimeline` 与今日控制旧记录区块）走 [fold]；
 *  - 问题上报预览文本（`:app` 的 `IssueReportBuilder`）走 [foldLines]；
 *  - 上报文本里的最近运行日志连续空闲探测行走 [foldRunLines]（#24）。
 *
 * 合并口径：
 *  - 可合并的只是已知的高频诊断行（[MERGEABLE_KINDS]），未知种类一律逐条保留，
 *    新的结论类事件不会被顺手吞掉；
 *  - 结论类（已签、中止原因、早间同步结论、自动重登结论等）逐条保留；
 *  - 内部拼数据过程行（并集条数、教师姓名补齐数）展示时直接丢弃：它们只留 logcat，
 *    不进屏内日志、记录页事件列与上报文本，升级前的存量也一样过滤。
 *
 * 分组先过一遍 [RedactedSummary.scrub] 再按键：展示行是脱敏后的形态，
 * 仅脱敏占位不同的两行在屏上本来就是同一行，不该占两行。
 *
 * 术语只用课程、教学班、签到活动、可签时段、未匹配地点、教学楼位置，不引入新词。
 */
object DailyEventFold {

    /** 内部拼数据过程行：展示层直接丢弃（写入侧见 `AttendanceOrchestrator.enrichWithCourseInfo`）。 */
    private val INTERNAL_ONLY_KINDS = setOf("course_info_merged", "course_info_teacher")

    /**
     * 允许合并的高频诊断行。
     *
     * 不在这里的种类一律逐条保留：已签（`signed` / `server_already_signed`）、
     * 跳过与中止原因（`sign_failed` / `activity_expired` / `unsupported_sign_type` /
     * `sign_code_missing` / `signin_detail_failed` / `room_unconfirmed` /
     * `fallback_blocked`）、早间同步结论（`morning_sync*`）、自动重登结论
     * （`auto_relogin*`）、持久化失败（`persist_failed`）等结论一律不受合并影响。
     *
     * 注意区分两种「未匹配」：这里的 `course_info_unmatched`
     * 只是早间同步的课表信息备注（queryCourseInfo 没对上完整时段，保留原时段），
     * 同一原因高频出现才合并；签到时刻的未匹配地点拒绝行
     * （`sign_failed` 位置越界、`room_unconfirmed`、`fallback_blocked`
     * 等结论行）永远逐条保留，不参与合并。
     */
    private val MERGEABLE_KINDS = setOf(
        "course_info_unmatched",
        "course_info_failed",
        "missing_jxbid",
        "check_allow_sign",
        "sign_code_source",
        "room_unverified",
        "room_building_estimate",
        "fallback_used",
        "jasmc_jasdm_equal",
        "unparsable_course_time",
    )

    private val JXBID_RE = Regex("""jxbid=([A-Za-z0-9_-]+)""")
    private val TIME_RANGE_RE = Regex("""(\d{1,2}:\d{2})\s*[~～-]\s*(\d{1,2}:\d{2})""")
    private val ACTIVITY_RE = Regex("""activity=([A-Za-z0-9]+)""")
    private val ROOM_RE = Regex("""教室\s*([^\s,，；;。（(]+)""")
    private val COURSE_RE = Regex("""课程=([^\s,，；;]+)""")
    private val KIND_LINE_RE = Regex("""^([A-Za-z][A-Za-z0-9_]*):\s?(.*)$""")
    private val COUNT_SUFFIX_RE = Regex("""\s+[×x](\d+)$""")
    private val RUN_CLOCK_RE = Regex("""^(\d{1,2}:\d{2}(?::\d{2})?)\s+(.*)$""")
    private val IDLE_ROUND_RE = Regex("""第\s*\d+\s*轮""")
    private const val IDLE_ROUND_SLOT = "第_轮"
    private const val GROUP_SEPARATOR = ""

    /**
     * 折叠展示用的 [DailyEvent] 列表。
     *
     * 输入应已按时刻升序（记录页投影即如此）：输出保持首次出现顺序，
     * 合并行的时刻取该组第一行的时刻。只做展示变换，绝不写回存储。
     */
    fun fold(events: List<DailyEvent>): List<DailyEvent> {
        var serial = 0
        val groups = LinkedHashMap<String, FoldGroup>()
        for (event in events) {
            if (shouldDrop(event.kind)) continue
            val clean = RedactedSummary.scrub(event.detail)
            val key = if (shouldMerge(event.kind)) {
                event.kind + GROUP_SEPARATOR + courseKeyOf(clean)
            } else {
                // 结论类：每条独立成组，时刻与正文原样逐条保留。
                serial += 1
                event.kind + GROUP_SEPARATOR + "@" + serial
            }
            val existing = groups[key]
            if (existing == null) {
                groups[key] = FoldGroup(event.copy(detail = clean), clean, 1)
            } else {
                existing.count += 1
            }
        }
        return groups.values.map { group ->
            if (group.count <= 1) group.first
            else group.first.copy(detail = group.cleanDetail + " ×" + group.count)
        }
    }

    /**
     * 折叠上报文本里的 `kind: detail` 行（`IssueReportBuilder` 用）。
     *
     * 认不出 `kind:` 前缀的行原样透传；内部过程行直接丢弃；
     * 已带 `×N` 尾巴的行先还原计数再参与合并，重复折叠不会叠出 `×8 ×8`。
     */
    fun foldLines(lines: List<String>): List<String> {
        var serial = 0
        val groups = LinkedHashMap<String, LineGroup>()
        for (line in lines) {
            val parsed = KIND_LINE_RE.find(line)
            if (parsed == null) {
                serial += 1
                groups["@" + serial + GROUP_SEPARATOR + line] = LineGroup(line, 1, null, null)
                continue
            }
            val kind = parsed.groupValues[1]
            if (shouldDrop(kind)) continue
            val unsuffixed = stripCountSuffix(RedactedSummary.scrub(parsed.groupValues[2]))
            val detail = unsuffixed.first
            val baseCount = unsuffixed.second
            if (!shouldMerge(kind)) {
                serial += 1
                val text = kind + ": " + detail
                groups["@" + serial + GROUP_SEPARATOR + text] = LineGroup(text, baseCount, null, null)
                continue
            }
            val key = kind + GROUP_SEPARATOR + courseKeyOf(detail)
            val existing = groups[key]
            if (existing == null) {
                groups[key] = LineGroup(null, baseCount, kind, detail)
            } else {
                existing.count += baseCount
            }
        }
        return groups.values.map { group ->
            if (group.kind == null) group.text!!
            else if (group.count <= 1) group.kind + ": " + group.detail!!
            else group.kind + ": " + group.detail!! + " ×" + group.count
        }
    }

    /**
     * 折叠上报文本里的最近运行日志行（`IssueReportBuilder` 用，#24）。
     *
     * 只合并**连续**的空闲探测行（正文含 `轮探测` 与 `暂无待签活动`）：
     * 轮号差异归一化后逐字相同的连续段合并为段首行并附 `×N`，时刻取段首行。
     * 结论行（签到成功、跳过、中止原因、收口汇总等）永远逐条保留：
     * 结论把连续段切断，前后两段各算各的，位置也不动。
     * 健康状态变化（`健康 ok` → 别的）本来就是逐字不同，自然另起一段。
     *
     * 脱敏在先、折叠在后；已带 `×N` 尾巴的行先还原计数再参与合并，
     * 重复折叠不会叠出 `×30 ×30`。
     */
    fun foldRunLines(lines: List<String>): List<String> {
        val out = ArrayList<String>(lines.size)
        var runKey: String? = null
        var runFirst: String? = null
        var runCount = 0
        fun flush() {
            val first = runFirst ?: return
            out.add(if (runCount <= 1) first else first + " ×" + runCount)
            runKey = null
            runFirst = null
            runCount = 0
        }
        for (raw in lines) {
            val clean = RedactedSummary.scrub(raw)
            val body = RUN_CLOCK_RE.find(clean)?.groupValues?.get(2) ?: clean
            val unsuffixed = stripCountSuffix(body)
            val detail = unsuffixed.first
            val baseCount = unsuffixed.second
            val idleKey = if (isIdleProbe(detail)) {
                "idle:" + IDLE_ROUND_RE.replace(detail, IDLE_ROUND_SLOT).trim().replace(Regex("\\s+"), " ")
            } else {
                null
            }
            if (idleKey == null) {
                flush()
                // 结论行原样逐条保留：只过脱敏，不碰计数。
                out.add(clean)
                continue
            }
            if (runKey == idleKey) {
                runCount += baseCount
            } else {
                flush()
                val clock = RUN_CLOCK_RE.find(clean)?.groupValues?.get(1)
                runFirst = if (clock == null) detail else clock + " " + detail
                runKey = idleKey
                runCount = baseCount
            }
        }
        flush()
        return out
    }

    /**
     * 课程身份：决定「同一门课的同一原因」是不是同一组。
     *
     * 优先级：`jxbid`（含时段则连时段一起，同课不同节不串组）→ 签到活动
     * → 教室名 → `课程=` 名 → 归一化后的全文（没身份可抓时只有逐字相同的才合并）。
     */
    private fun courseKeyOf(detail: String): String {
        JXBID_RE.find(detail)?.let { jxbid ->
            val range = TIME_RANGE_RE.find(detail)
            val slot = if (range == null) "" else "|" + range.groupValues[1] + "~" + range.groupValues[2]
            return "jxbid:" + jxbid.groupValues[1] + slot
        }
        ACTIVITY_RE.find(detail)?.let { return "activity:" + it.groupValues[1] }
        ROOM_RE.find(detail)?.let { return "room:" + it.groupValues[1] }
        COURSE_RE.find(detail)?.let { return "course:" + it.groupValues[1] }
        return "detail:" + detail.trim().replace(Regex("\\s+"), " ")
    }

    /** 空闲探测行：轮号可能不同，但课程与健康状态逐字相同的才算同一段。 */
    private fun isIdleProbe(detail: String): Boolean =
        detail.contains("轮探测") && detail.contains("暂无待签活动")

    /** 内部拼数据过程行：展示层直接丢弃，不进屏内日志与上报文本。 */
    private fun shouldDrop(kind: String): Boolean = kind in INTERNAL_ONLY_KINDS

    /** 允许合并的高频诊断行：不在这里的种类（含结论类）一律逐条保留。 */
    private fun shouldMerge(kind: String): Boolean = kind in MERGEABLE_KINDS

    /**
     * 去掉已折叠行尾巴上的 `×N`，返回（正文，计数）。
     *
     * 重复折叠先还原计数再参与合并，不会叠出 `×8 ×8`。
     */
    private fun stripCountSuffix(detail: String): Pair<String, Int> {
        val suffix = COUNT_SUFFIX_RE.find(detail) ?: return detail to 1
        val count = suffix.groupValues[1].toIntOrNull() ?: 1
        return detail.substring(0, suffix.range.first).trimEnd() to count
    }

    private class FoldGroup(val first: DailyEvent, val cleanDetail: String, var count: Int)

    private class LineGroup(
        val text: String?,
        var count: Int,
        val kind: String?,
        val detail: String?,
    )
}
