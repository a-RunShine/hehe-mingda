package edu.swun.aci.signer

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.JsonElement

/** 课表项；[zcmc]/[skzc] 保留 null 以区分缺字段与空串。 */
data class CourseScheduleItem(
    val kcm: String = "",
    val kbid: String = "",
    val jxbid: String = "",
    val kssj: String = "",
    val jssj: String = "",
    val jasmc: String = "",
    val jasdm: String? = null,
    val skxq: Int = 0,
    val ksjc: String = "",
    val jsjc: String = "",
    val kch: String = "",
    val kxh: String = "",
    val zcmc: String? = null,
    val skzc: String? = null,
    val jxblx: String? = null,
    /**
     * 任课教师姓名。`querySchedule` / `queryCourseInfo` 都不带这个字段，
     * 由 `queryScheduleDetail` 的 `teacherInfo[].xm` 回填；上游缺失时留空串，
     * 界面据此不画教师行，而不是画一个空标签。落盘走 [edu.swun.aci.app.data.CourseScheduleItemDto]。
     */
    val jsxm: String = "",
) {
    /** 提交给 lesson/queryCurrentLesson 的 teachClassType（空/缺失默认 "1"）。 */
    val teachClassType: String get() = jxblx?.takeIf { it.isNotBlank() } ?: "1"
}

/** 可签时段 CourseWindow：含课前/课后缓冲，可跨零点。 */
data class CourseWindow(val start: LocalDateTime, val stop: LocalDateTime) {

    /** 闭区间判定（与 Python 的 `w[0] <= now <= w[1]` 同口径）。 */
    fun contains(now: LocalDateTime): Boolean = !now.isBefore(start) && !now.isAfter(stop)
}

/**
 * 排期用的一段时间：唤醒时刻与收口时刻。
 *
 * [spanKey] 是**确定性时段标识**：由计划起止（含日期）拼成，与「服务实际几点几分进窗」
 * 无关。账本用它回答「这一段和我正在跑的是不是同一段」——旧实现比对实际墙钟与整分
 * `wakeAt` 的字符串，服务晚进窗几毫秒就永远判不出「轮询中」(#149)。
 *
 * 为什么把日期也拼进去：23:50~次日 00:30 这类跨零点时段，只拼时间会让「昨天那段」
 * 与「今天那段」撞成同一个键，账本于是把昨天的残余当成今天的轮询证据。
 */
data class WindowSpan(
    val wakeAt: LocalDateTime,
    val stopAt: LocalDateTime,
    val courses: List<SpanCourse>,
) {

    /** 确定性时段标识（见类注释）；同一份计划永远得到同一个值。 */
    val spanKey: String get() = spanKeyOf(wakeAt, stopAt)

    companion object {

        /** 计划起点/收口 -> 确定性标识。跨零点安全：两侧都带日期。 */
        fun spanKeyOf(wakeAt: LocalDateTime, stopAt: LocalDateTime): String =
            KEY_FORMAT.format(wakeAt) + "~" + KEY_FORMAT.format(stopAt)

        /** 固定到秒的格式：不依赖 `LocalDateTime.toString()` 省略秒的规则。 */
        private val KEY_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
    }
}

/** 排期结果与时间不可解析的课程（[skippedCourses] 供调用方告警）。 */
data class WindowSpanPlan(
    val spans: List<WindowSpan>,
    val skippedCourses: List<CourseScheduleItem> = emptyList(),
) {
    /** 排期用的诊断键：课程名 + 原始起止时刻，不带任何身份字段。 */
    val skippedKeys: List<String>
        get() = skippedCourses.map { it.kcm + " " + it.kssj + "~" + it.jssj }
}

/** 窗口段内仅含公开字段的课程摘要（不含 jasdm/身份字段）。 */
data class SpanCourse(
    val kcm: String,
    val kbid: String,
    val jxbid: String,
    val kssj: String,
    val jssj: String,
    val jasmc: String,
    val room: String?,
)

/** 可签时段前后缓冲配置，默认值引用 [CourseSchedulePlanner]。 */
data class WindowPolicy(
    val beforeMinutes: Int = CourseSchedulePlanner.DEFAULT_BEFORE_MINUTES,
    val afterMinutes: Int = CourseSchedulePlanner.DEFAULT_AFTER_MINUTES,
) {
    companion object {
        val DEFAULT: WindowPolicy = WindowPolicy()
    }
}

/** 时段补全结果与未匹配课程键。 */
data class EnrichCoursesResult(
    val courses: List<CourseScheduleItem>,
    val unmatchedKeys: List<String>,
)

/**
 * 全学期并集的结果。
 *
 * [schedule] 是并集后的课表（theory 在前、change 在后）；[added] 只包含「info 侧独有、
 * 真正被追加」的条目，供调用方判断老师名单有没有变长；[teacherFilled] 是本次从 info 侧
 * 补上教师姓名的条目数 —— 只用来出日志，不含任何姓名。
 */
data class UnionScheduleResult(
    val schedule: SemesterSchedule,
    val unmatchedKeys: List<String> = emptyList(),
    val added: List<CourseScheduleItem> = emptyList(),
    val teacherFilled: Int = 0,
)
/** 课表排期与连堂时段补全纯函数。 */
object CourseSchedulePlanner {

    const val DEFAULT_BEFORE_MINUTES: Int = 10
    const val DEFAULT_AFTER_MINUTES: Int = 5
    const val DEFAULT_WAKE_LEAD_MINUTES: Int = 5
    const val DEFAULT_MERGE_GAP_MINUTES: Int = 10

    /** 计算可签时段；`jssj < kssj` 跨零点，依次试昨/今/明，都不含则返回当天，非法时间返回 null。 */
    fun computeWindow(
        course: CourseScheduleItem,
        now: LocalDateTime,
        policy: WindowPolicy = WindowPolicy.DEFAULT,
    ): CourseWindow? {
        val startPair = parseHhmmPair(course.kssj) ?: return null
        val stopPair = parseHhmmPair(course.jssj) ?: return null
        val baseDate: LocalDate = now.toLocalDate()
        var defaultWindow: CourseWindow? = null
        for (delta in intArrayOf(-1, 0, 1)) {
            val day = baseDate.plusDays(delta.toLong())
            var start = LocalDateTime.of(day, LocalTime.of(startPair.first, startPair.second))
            var stop = LocalDateTime.of(day, LocalTime.of(stopPair.first, stopPair.second))
            if (stop.isBefore(start)) stop = stop.plusDays(1)
            val window = CourseWindow(
                start = start.minusMinutes(policy.beforeMinutes.toLong()),
                stop = stop.plusMinutes(policy.afterMinutes.toLong()),
            )
            if (delta == 0) defaultWindow = window
            if (window.contains(now)) return window
        }
        return defaultWindow
    }

    /** 按可签时段排序合并当日课表为值守窗口，合并后前移 `wakeLead`。 */
    fun buildWindowSpans(
        courses: List<CourseScheduleItem>,
        now: LocalDateTime,
        wakeLeadMinutes: Int = DEFAULT_WAKE_LEAD_MINUTES,
        mergeGapMinutes: Int = DEFAULT_MERGE_GAP_MINUTES,
        policy: WindowPolicy = WindowPolicy.DEFAULT,
        registry: RoomRegistry = RoomRegistry.builtIn(),
    ): List<WindowSpan> = buildWindowSpansDetailed(
        courses = courses,
        now = now,
        wakeLeadMinutes = wakeLeadMinutes,
        mergeGapMinutes = mergeGapMinutes,
        policy = policy,
        registry = registry,
    ).spans

    /** 带时间不可解析课程列表的 [buildWindowSpans]。 */
    fun buildWindowSpansDetailed(
        courses: List<CourseScheduleItem>,
        now: LocalDateTime,
        wakeLeadMinutes: Int = DEFAULT_WAKE_LEAD_MINUTES,
        mergeGapMinutes: Int = DEFAULT_MERGE_GAP_MINUTES,
        policy: WindowPolicy = WindowPolicy.DEFAULT,
        registry: RoomRegistry = RoomRegistry.builtIn(),
    ): WindowSpanPlan {
        class Draft(val start: LocalDateTime, var stop: LocalDateTime, val courses: MutableList<SpanCourse>)

        val drafts = ArrayList<Draft>()
        val skipped = ArrayList<CourseScheduleItem>()
        for (course in courses) {
            val window = computeWindow(course, now, policy)
            if (window == null) {
                skipped.add(course)
                continue
            }
            val room = registry.match(course.jasmc)
            drafts.add(
                Draft(
                    start = window.start,
                    stop = window.stop,
                    courses = mutableListOf(
                        SpanCourse(
                            kcm = course.kcm,
                            kbid = course.kbid,
                            jxbid = course.jxbid,
                            kssj = course.kssj,
                            jssj = course.jssj,
                            jasmc = course.jasmc,
                            room = room?.jasmc,
                        ),
                    ),
                ),
            )
        }
        if (drafts.isEmpty()) return WindowSpanPlan(emptyList(), skipped)

        drafts.sortWith(compareBy({ it.start }, { it.stop }))
        val merged = ArrayList<Draft>()
        merged.add(drafts[0])
        for (index in 1 until drafts.size) {
            val span = drafts[index]
            val tail = merged[merged.size - 1]
            val gapAwareStop = tail.stop.plusMinutes(mergeGapMinutes.coerceAtLeast(0).toLong())
            if (!span.start.isAfter(gapAwareStop)) {
                if (span.stop.isAfter(tail.stop)) tail.stop = span.stop
                tail.courses.addAll(span.courses)
            } else {
                merged.add(span)
            }
        }
        val lead = wakeLeadMinutes.coerceAtLeast(0).toLong()
        val spans = merged.map { span ->
            WindowSpan(
                wakeAt = span.start.minusMinutes(lead),
                stopAt = span.stop,
                courses = span.courses.toList(),
            )
        }
        return WindowSpanPlan(spans, skipped)
    }

    /**
     * 此刻真正落在自己**可签时段**内的课程（按传入顺序）。
     *
     * 合并窗口只表示「这段时间进程保持值守」，不表示整段都算第一节课（#108）。
     * 账本里的当前课程名必须每轮用它重算，而不是固定写窗口第一门课。
     */
    fun activeCourses(
        courses: List<CourseScheduleItem>,
        now: LocalDateTime,
        policy: WindowPolicy = WindowPolicy.DEFAULT,
    ): List<CourseScheduleItem> = courses.filter { course ->
        computeWindow(course, now, policy)?.contains(now) == true
    }

    /**
     * 合并窗口内当前应展示/值守的**首选**课程：优先取此刻命中的那门，
     * 都不命中时（相邻课之间的空档）保留调用方给的兜底。
     */
    fun currentCourse(
        courses: List<CourseScheduleItem>,
        now: LocalDateTime,
        policy: WindowPolicy = WindowPolicy.DEFAULT,
    ): CourseScheduleItem? = activeCourses(courses, now, policy).firstOrNull()

    /**
     * 用当前配置重算一份旧快照的可签时段，日期 / 学期 / 周次 / 课表项原样保留。
     *
     * 用户改了缓冲分钟、唤醒提前量、合并间隔或教室配置后，今天的窗口必须立刻跟着变，
     * 不能等下一次网络同步 —— 否则「已保存设置」与「实际闹钟」会整整差一天。
     * 这里只重算 [WindowSpan]：快照的课表事实（which courses）不属于配置，不许被覆盖。
     */
    fun replanSnapshot(
        snapshot: DailyScheduleSnapshot,
        config: SignerConfig,
        now: LocalDateTime,
    ): DailyScheduleSnapshot = snapshot.copy(
        spans = buildWindowSpansDetailed(
            snapshot.todayCourses,
            now,
            config.wakeLeadMinutes,
            config.mergeGapMinutes,
            config.windowPolicy(),
            config.roomRegistry(),
        ).spans,
    )

    /**
     * 用 queryCourseInfo 按三级键补全**连堂下课时间**，未命中记录进 [EnrichCoursesResult.unmatchedKeys]。
     *
     * 这个函数的语义是「补全」，不是「并集」：它会把命中条目的 `kssj` / `jssj` 整体换成
     * info 侧的值（连堂课在 querySchedule 里只标首节结束时刻，19:45 vs 真实 20:35）。
     * 它由 `tools/signer.py:enrich_courses_with_info` 与共享契约
     * `tests/fixtures/contract/course_window_cases.json` 的 `enrichCases` 双向锁定 ——
     * **改这里必须同时改 Python 侧**，否则双端契约立刻分叉。
     *
     * 全学期并集**不要**调它，走 [unionWithCourseInfo]：那条路径的硬约束是
     * 「已有有效的 `kssj` / `jssj` 一个字都不改」，与本函数的补全语义正相反
     * （#123 评审 M1 / #127 验收标准第二条）。
     */
    fun enrichCourses(
        courses: List<CourseScheduleItem>,
        courseInfo: Any?,
    ): EnrichCoursesResult {
        val index = CourseInfoIndex.from(courseInfo)
        val unmatched = ArrayList<String>()
        val enriched = courses.map { course ->
            val info = index.find(course)
            if (info == null) {
                unmatched.add(unmatchedKey(course))
                return@map course
            }
            val start = formatHhmm(plainValue(info["kssj"]))
            val stop = formatHhmm(plainValue(info["jssj"]))
            if (start != null && stop != null) {
                course.copy(kssj = start, jssj = stop)
            } else {
                unmatched.add(unmatchedKey(course))
                course
            }
        }
        return EnrichCoursesResult(enriched, unmatched)
    }

    /**
     * 为值守窗口准备今日课程：先用 queryCourseInfo 补全连堂下课时间（[enrichCourses]），
     * 再按 `jsjc` 把仍偏早的下课时刻拉到该节结束。
     *
     * 只加长、不缩短。学期课表走 [unionWithCourseInfo]，已有 `kssj`/`jssj` 一个字都不改；
     * 这里改的是值班用的副本。早间同步把结果写进 [DailyScheduleSnapshot.todayCourses]，
     * [replanSnapshot] 因此会按补全后的下课时间重算窗口。
     *
     * [courseInfo] 为 null 表示这次没拿到 queryCourseInfo，直接走节次兜底。
     */
    internal fun prepareDutyCourses(
        courses: List<CourseScheduleItem>,
        courseInfo: Any?,
    ): List<CourseScheduleItem> {
        val afterInfo = if (courseInfo == null) {
            courses
        } else {
            enrichCourses(courses, courseInfo).courses
        }
        return afterInfo.map { extendConsecutiveEndFromSections(it) }
    }

    /**
     * 连堂课在 querySchedule 里常把 `jssj` 截成第一节下课时刻。
     *
     * 仅当起止都能解析成 `HH:mm`、窗口不跨零点、节次构成连堂
     *（`1 <= ksjc < jsjc`），且 `jsjc` 对应下课时刻晚于现有 `jssj` 时，
     * 把值班用的下课时间拉到那一节。只加长，不缩短。
     */
    internal fun extendConsecutiveEndFromSections(course: CourseScheduleItem): CourseScheduleItem {
        val startPair = parseHhmmPair(course.kssj) ?: return course
        val stopPair = parseHhmmPair(course.jssj) ?: return course
        val startMin = startPair.first * 60 + startPair.second
        val stopMin = stopPair.first * 60 + stopPair.second
        if (stopMin <= startMin) return course
        val startSection = InsightEngine.sectionOf(course.ksjc) ?: return course
        val endSection = InsightEngine.sectionOf(course.jsjc) ?: return course
        if (startSection < 1 || startSection >= endSection) return course
        val periodEndMin = InsightEngine.periodEnd(endSection) ?: return course
        if (periodEndMin <= stopMin) return course
        return course.copy(jssj = InsightEngine.fmtClock(periodEndMin))
    }

    /**
     * 只补空字段的合并：`kssj` / `jssj` 各自独立判断，原值为空才用 info 侧补齐。
     *
     * 返回同一个对象表示没有任何改动（调用方据此判断是否需要记录）。
     */
    internal fun fillMissingTimes(course: CourseScheduleItem, info: Map<String, Any?>): CourseScheduleItem {
        val start = if (course.kssj.isBlank()) formatHhmm(plainValue(info["kssj"])) else null
        val stop = if (course.jssj.isBlank()) formatHhmm(plainValue(info["jssj"])) else null
        if (start == null && stop == null) return course
        return course.copy(kssj = start ?: course.kssj, jssj = stop ?: course.jssj)
    }

    /**
     * info 里的值可能是原始 [JsonElement]（生产路径上有 `JsonPlain.toPlain`，但测试与未来调用点
     * 不一定走它）。不摊平就直接 `toString()`，字符串会带引号 —— `"08:30"` 变成 `"08:30\"`，
     * 既解析不出时刻，也会让 zcmc/jsxm 带上一对引号。
     */
    internal fun plainValue(value: Any?): Any? = if (value is JsonElement) JsonPlain.toPlain(value) else value

    // ------------------------------------------------------------------ 全学期并集

    /**
     * 把 queryCourseInfo 的全学期教学班并入课表（并集，不覆盖 querySchedule）。
     *
     * 合并键优先 `kbid`（它把教室 + 星期 + 节次 + 周次位图编在一起，是 per-排课 的），
     * 缺失时退化为 `kch + kxh + skxq + ksjc`。退化键**不是唯一键** ——
     * 同一门课的多个时段可能撞在一起，所以：
     *
     * 1. 已有课表按**下标**回填，不按 key 反查（否则两条同键会塌成一条、再复制同一条）；
     * 2. info 侧独有条目按 [sameOccurrence] 判重后追加（同一次排课只追加一次）。
     *
     * 两边都有的条目只保留 querySchedule 侧字段，仅在 `zcmc` / `skzc` / `jsxm` 为空时补齐；
     * `kssj` / `jssj` 一律不动 —— 这是 #127 的硬约束（#123 评审 M1）。
     */
    fun unionWithCourseInfo(
        schedule: SemesterSchedule,
        courseInfo: Any?,
    ): UnionScheduleResult {
        val index = CourseInfoIndex.from(courseInfo)
        val warnings = ArrayList<String>()

        // 第一步：只补空字段。已匹配但 info 侧缺完整时段的，记进 unmatchedKeys 供日事件取证。
        val existing = ArrayList<CourseScheduleItem>(schedule.items().size)
        var teacherFilled = 0
        for (course in schedule.items()) {
            val info = index.find(course)
            if (info == null) {
                // 完全没对上：多半是 info 侧少返回了这个教学班。记一条取证线索，课表本身不动。
                warnings.add(unmatchedKey(course))
                existing.add(course)
                continue
            }
            val needsFill = course.kssj.isBlank() || course.jssj.isBlank()
            var merged = fillMissingTimes(course, info)
            if (needsFill && merged == course) {
                warnings.add(unmatchedKey(course))
            }
            // 装饰字段同样只补空：zcmc / skzc / jsxm 有值就一个字都不改。
            if (merged.zcmc.isNullOrEmpty()) {
                val zcmc = plainValue(info["zcmc"])?.toString()?.trim().orEmpty()
                if (zcmc.isNotEmpty()) merged = merged.copy(zcmc = zcmc)
            }
            if (merged.skzc.isNullOrEmpty()) {
                val skzc = plainValue(info["skzc"])?.toString()?.trim().orEmpty()
                if (skzc.isNotEmpty()) merged = merged.copy(skzc = skzc)
            }
            if (merged.jsxm.isBlank()) {
                val teacher = plainValue(info["jsxm"])?.toString()?.trim().orEmpty()
                if (teacher.isNotEmpty()) {
                    merged = merged.copy(jsxm = teacher)
                    teacherFilled += 1
                }
            }
            existing.add(merged)
        }

        // 第二步：info 侧独有条目按「是不是同一排课」去重（保留首次出现的那条）。
        val added = ArrayList<CourseScheduleItem>()
        for (slot in CourseInfoIndex.slots(courseInfo)) {
            val plain = plainCourseFromInfo(slot.values, slot.group)
            if (existing.any { sameOccurrence(it, plain) } || added.any { sameOccurrence(it, plain) }) continue
            added.add(plain)
        }

        // 第三步：按下标回填（existing 的顺序 = theory + change），新增条目归 theory。
        val theoryCount = schedule.theorySchedule.size
        val theory = ArrayList<CourseScheduleItem>(theoryCount + added.size)
        val change = ArrayList<CourseScheduleItem>(schedule.changeSchedule.size)
        existing.forEachIndexed { i, course ->
            if (i < theoryCount) theory.add(course) else change.add(course)
        }
        theory.addAll(added)

        return UnionScheduleResult(
            schedule = SemesterSchedule(theory, change),
            unmatchedKeys = warnings,
            added = added,
            teacherFilled = teacherFilled,
        )
    }

    /**
     * queryCourseInfo 明细 Map -> [CourseScheduleItem]；时段规范成 `HH:mm`，教师字段不猜。
     *
     * `kch` / `kxh` 在明细上常常是空的（挂在组上），所以这里接受 group 做回退 ——
     * 否则明细只有 `jxbid/kssj` 时课号就是空串，合并键立刻退化。
     */
    internal fun plainCourseFromInfo(map: Map<String, Any?>, group: Map<String, Any?> = map): CourseScheduleItem {
        fun any(key: String): Any? = plainValue(map[key])
        fun text(key: String): String = any(key)?.toString()?.trim().orEmpty()
        fun groupText(key: String): String = plainValue(group[key])?.toString()?.trim().orEmpty()
        return CourseScheduleItem(
            // 课名同样可能只挂在组上：明细没写课名时用组名，而不是追加一条无名课程。
            kcm = text("kcm").ifEmpty { groupText("kcm") },
            kbid = text("kbid"),
            jxbid = text("jxbid"),
            kssj = formatHhmm(any("kssj")) ?: text("kssj"),
            jssj = formatHhmm(any("jssj")) ?: text("jssj"),
            jasmc = text("jasmc"),
            jasdm = any("jasdm")?.toString(),
            skxq = lenientInt(any("skxq")),
            ksjc = text("ksjc"),
            jsjc = text("jsjc"),
            kch = text("kch").ifEmpty { groupText("kch") },
            kxh = text("kxh").ifEmpty { groupText("kxh") },
            zcmc = any("zcmc")?.toString()?.takeIf { it.isNotBlank() },
            skzc = any("skzc")?.toString()?.takeIf { it.isNotBlank() },
            jxblx = any("jxblx")?.toString()?.takeIf { it.isNotBlank() },
            jsxm = text("jsxm"),
        )
    }

    /**
     * 星期字段的宽松整型：接受 `4`、`"4"`、`4.0`、`"4.0"`、`" 4 "`。
     *
     * 教务返回的 `skxq` 在个别接口上是浮点串。旧实现只做 `toIntOrNull()`，
     * `"4.0"` 得到 0，于是这一条**静默地不属于任何一天**——既不上网格也不进今日列表，
     * 而且没有任何告警。非法值仍返回 0（不猜），但不再把合法的浮点串也一起丢掉。
     */
    internal fun lenientInt(value: Any?): Int {
        when (value) {
            null -> return 0
            is Int -> return value
            is Long -> return if (value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else 0
            is Double -> {
                if (!value.isFinite() || value != Math.floor(value)) return 0
                if (value < Int.MIN_VALUE || value > Int.MAX_VALUE) return 0
                return value.toInt()
            }
            is Float -> {
                val d = value.toDouble()
                if (!d.isFinite() || d != Math.floor(d)) return 0
                if (d < Int.MIN_VALUE || d > Int.MAX_VALUE) return 0
                return d.toInt()
            }
        }
        val text = value.toString().trim()
        if (text.isEmpty()) return 0
        text.toIntOrNull()?.let { return it }
        val asDouble = text.toDoubleOrNull() ?: return 0
        if (!asDouble.isFinite() || asDouble != Math.floor(asDouble)) return 0
        if (asDouble < Int.MIN_VALUE || asDouble > Int.MAX_VALUE) return 0
        return asDouble.toInt()
    }

    /**
     * 两条课表项是不是**同一次排课**。
     *
     * 判据分三层，缺哪层就用下一层：
     * 1. 星期 / 起止节：两侧都有值时必须是同一个（缺的一侧不参与判定，
     *    info 少带一个字段不等于「另一门课」）；
     * 2. 周次集合：两侧都解析得出来时必须一致 —— 同一教学班在第 1–8 周与第 9–16 周
     *    各排一次是**两次**排课，吞掉一次会让洞察把同一节课算错；
     * 3. 身份：`kbid` 相同，或 `jxbid` 相同，或 `kch + kxh` 相同。
     *
     * 三条全不成立 = 不同排课，各自留在课表里。
     */
    internal fun sameOccurrence(a: CourseScheduleItem, b: CourseScheduleItem): Boolean {
        // 未知字段（0 / 空串）不作为「不同」的证据，否则 info 侧少带一个字段就会多出一条重课。
        if (a.skxq != 0 && b.skxq != 0 && a.skxq != b.skxq) return false
        if (a.ksjc.isNotBlank() && b.ksjc.isNotBlank() && a.ksjc.trim() != b.ksjc.trim()) return false
        if (a.jsjc.isNotBlank() && b.jsjc.isNotBlank() && a.jsjc.trim() != b.jsjc.trim()) return false

        // 周次两侧都解析得出来时必须是同一组：同一教学班在第 1–8 周与第 9–16 周各排一次
        // 是两次排课，不能互相吞掉。单侧缺失时无法区分，按同一条处理（宁可少一条重复，
        // 不要多一条把同一节课算两次）。
        val weeksA = WeekResolver.resolve(a).weeks
        val weeksB = WeekResolver.resolve(b).weeks
        if (weeksA.isNotEmpty() && weeksB.isNotEmpty() && weeksA != weeksB) return false

        val sameKbid = a.kbid.isNotBlank() && a.kbid == b.kbid
        val sameClass = a.jxbid.isNotBlank() && a.jxbid == b.jxbid
        val sameCourse = a.kch.isNotBlank() && a.kch == b.kch && a.kxh == b.kxh
        return sameKbid || sameClass || sameCourse
    }

    /**
     * 合并键：`kbid` 优先（per-排课），退化到 课程号 + 课序号 + 星期 + 起始节。
     *
     * 退化键**不是唯一键**（同一门课同一时段可能有多次排课），只用于索引与日志，
     * 判「是不是同一条」请用 [sameOccurrence]。
     */
    internal fun unionKey(course: CourseScheduleItem): String {
        if (course.kbid.isNotBlank()) return "B\u0001" + course.kbid
        return "C\u0001" + course.kch + "\u0001" + course.kxh +
            "\u0001" + course.skxq + "\u0001" + course.ksjc.trim()
    }

    /** 告警用的键：课程名 + 教学班 + 原时段，不带任何身份字段。 */
    private fun unmatchedKey(course: CourseScheduleItem): String =
        course.kcm + " " + course.kssj + "~" + course.jssj + " (jxbid=" + course.jxbid + ")"

    /** `08:30` / `2026-11-25 21:25:00` / `2026-11-25T08:30:00` -> `(8, 30)`；非法返回 null。 */
    internal fun parseHhmmPair(value: Any?): Pair<Int, Int>? {
        val raw = value?.toString()?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val trimmed = when {
            raw.contains(' ') -> raw.substringAfterLast(' ')
            raw.contains('T') -> raw.substringAfter('T', "")
            else -> raw
        }
        val parts = trimmed.split(':')
        if (parts.size < 2) return null
        val hour = parts[0].trim().toIntOrNull() ?: return null
        val minute = parts[1].trim().toIntOrNull() ?: return null
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) return null
        return hour to minute
    }

    /** `(8, 30)` -> `08:30`；非法返回 null（不返回半截值）。 */
    internal fun formatHhmm(value: Any?): String? {
        val pair = parseHhmmPair(value) ?: return null
        return pad(pair.first) + ":" + pad(pair.second)
    }

    private fun pad(value: Int): String = if (value < 10) "0" + value else value.toString()
}

/** queryCourseInfo 的三级索引。内部实现，调用点只需要 [find]。 */
internal class CourseInfoIndex(
    private val byFull: Map<String, Map<String, Any?>>,
    private val byJxbid: Map<String, Map<String, Any?>>,
    private val byKch: Map<String, Map<String, Any?>>,
    private val byKbid: Map<String, Map<String, Any?>>,
) {

    /**
     * 按四级键找这条课表项对应的 info 明细。
     *
     * 顺序：四键全等 -> jxbid + 节次 -> kch+kxh + 节次 -> **kbid 单键**。
     * 最后一级是补的：queryCourseInfo 的明细有时只带 `kbid`（它本身就把教室/星期/节次
     * 编进去了），没有 jxbid 也没有课号，前三级全都落空，教师姓名于是永远补不上。
     */
    fun find(course: CourseScheduleItem): Map<String, Any?>? =
        byFull[key(course.jxbid, course.kbid, course.skxq.toString(), course.ksjc.trim(), course.jsjc.trim())]
            ?: byJxbid[key(course.jxbid, course.skxq.toString(), course.ksjc.trim(), course.jsjc.trim())]
            ?: byKch[key(course.kch, course.kxh, course.skxq.toString(), course.ksjc.trim(), course.jsjc.trim())]
            ?: byKbid[course.kbid.trim()].takeIf { course.kbid.isNotBlank() }

    companion object {

        fun from(courseInfo: Any?): CourseInfoIndex {
            val full = HashMap<String, Map<String, Any?>>()
            val jxb = HashMap<String, Map<String, Any?>>()
            val kch = HashMap<String, Map<String, Any?>>()
            val kbid = HashMap<String, Map<String, Any?>>()
            for (group in groups(courseInfo)) {
                val subList = group["list"]
                if (subList is List<*>) {
                    for (item in maps(subList)) indexOne(item, group, full, jxb, kch, kbid)
                    continue
                }
                // 顶层已经被摊平成明细时，「group」本身就是一条明细：只要带任一可识别字段就收，
                // 不能要求它有 jxbid —— 只有 kbid 的明细以前会整条漏掉（教师姓名因此永远补不上）。
                if (listOf("jxbid", "kbid", "kcm", "kch", "kssj", "jssj").any { group[it] != null }) {
                    indexOne(group, group, full, jxb, kch, kbid)
                }
            }
            return CourseInfoIndex(full, jxb, kch, kbid)
        }

        /**
         * 摊平 info 里的全部明细教学班（`list[]` 嵌套 / `courseList` / 单课组三种形态）。
         *
         * 每条都带上它所属的 group：明细上常常只有 `jxbid/kssj`，`kch`/`kxh` 挂在 group 上，
         * 不把 group 一起带出去就没法做课号回退（#123 评审 M5）。
         */
        fun slots(courseInfo: Any?): List<Slot> {
            val out = ArrayList<Slot>()
            for (group in maps(groups(courseInfo))) {
                val subList = group["list"]
                if (subList is List<*>) {
                    for (item in maps(subList)) {
                        if (isSlot(item)) out.add(Slot(item, group))
                    }
                } else if (isSlot(group)) {
                    out.add(Slot(group, group))
                }
            }
            return out
        }

        /** 一条明细与它所属的课组。 */
        internal data class Slot(val values: Map<String, Any?>, val group: Map<String, Any?>)

        /** 明细判据：至少带一项课名 / 课程号 / 教学班 / 时段，空壳 Map 不算。 */
        private fun isSlot(map: Map<String, Any?>): Boolean =
            listOf("kcm", "kch", "jxbid", "kssj", "jssj").any { map[it] != null }

        /**
         * `List<*>` / `JsonArray` -> `List<Map<String, Any?>>`。
         *
         * 不能用 `filterIsInstance<Map<String, Any?>>()` 就断言「JsonObject 会被滤掉」——
         * `JsonObject` 本身就 `implements Map<String, JsonElement>`，泛型擦除后两者都能过。
         * 这里仍然显式判 `is Map<*, *>`：它不依赖 `JsonObject` 的实现继承关系，
         * 也不会因为将来换 JSON 库而静默丢条目。
         */
        private fun maps(list: List<*>): List<Map<String, Any?>> = list.mapNotNull { item ->
            if (item is Map<*, *>) {
                @Suppress("UNCHECKED_CAST")
                item as Map<String, Any?>
            } else {
                null
            }
        }

        /** 兼容 list / dict（含 courseList / list / data / 单课组）四种形态。 */
        private fun groups(courseInfo: Any?): List<Map<String, Any?>> = when (courseInfo) {
            is kotlinx.serialization.json.JsonArray -> maps(courseInfo)
            is List<*> -> maps(courseInfo)
            is Map<*, *> -> {
                @Suppress("UNCHECKED_CAST")
                val map = courseInfo as Map<String, Any?>
                when {
                    listOf("kch", "jxbid", "kssj", "jssj").any { map.containsKey(it) } -> listOf(map)
                    else -> {
                        val nested = listOf("courseList", "list", "data")
                            .firstNotNullOfOrNull { key -> (map[key] as? List<*>) }
                        if (nested != null) maps(nested) else listOf(map)
                    }
                }
            }
            else -> emptyList()
        }

        private fun indexOne(
            item: Map<*, *>,
            group: Map<String, Any?>,
            full: MutableMap<String, Map<String, Any?>>,
            jxb: MutableMap<String, Map<String, Any?>>,
            kch: MutableMap<String, Map<String, Any?>>,
            kbidIndex: MutableMap<String, Map<String, Any?>>,
        ) {
            @Suppress("UNCHECKED_CAST")
            val raw = item as Map<String, Any?>
            val jxbid = text(raw["jxbid"]).trim()
            val kbid = text(raw["kbid"]).trim()
            // 星期统一成整数形态再进键：索引侧若写 "4.0"、课表侧写 4，两者永远对不上。
            val skxq = CourseSchedulePlanner.lenientInt(CourseSchedulePlanner.plainValue(raw["skxq"])).toString()
            val ksjc = text(raw["ksjc"]).trim()
            val jsjc = text(raw["jsjc"]).trim()
            val courseCode = text(raw["kch"]).ifEmpty { text(group["kch"]) }
            val classOrder = text(raw["kxh"]).ifEmpty { text(group["kxh"]) }
            if (jxbid.isNotEmpty() && kbid.isNotEmpty()) {
                full[key(jxbid, kbid, skxq, ksjc, jsjc)] = raw
            }
            if (jxbid.isNotEmpty()) {
                jxb[key(jxbid, skxq, ksjc, jsjc)] = raw
            }
            if (courseCode.isNotEmpty() && classOrder.isNotEmpty()) {
                kch[key(courseCode, classOrder, skxq, ksjc, jsjc)] = raw
            }
            if (kbid.isNotEmpty()) {
                kbidIndex[kbid] = raw
            }
        }

        /**
         * info 字段 -> 文本。先摊平 [JsonElement]：`JsonPrimitive.toString()` 会带引号，
         * 直接用会让 `"JXB-1"` 变成 `"\"JXB-1\""`，索引键与课表侧永远对不上。
         */
        private fun text(value: Any?): String = when (val plain = CourseSchedulePlanner.plainValue(value)) {
            null -> ""
            is Double -> if (plain % 1.0 == 0.0) plain.toLong().toString() else plain.toString()
            else -> plain.toString()
        }

        private fun key(vararg parts: String): String = parts.joinToString("\u0001")
    }
}
