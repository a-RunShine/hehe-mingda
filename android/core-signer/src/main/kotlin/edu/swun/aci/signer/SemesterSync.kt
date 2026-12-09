package edu.swun.aci.signer

/**
 * 整学期课表同步：逐周 `querySchedule` 合并，再按教学班补教师。
 *
 * 早间同步只要今天和当日可签时段，一周一次请求就够。整学期给课表页和洞察用，
 * 一次要很多周请求加若干教师详情，不能挂在每天早晨的自动值守路径上。
 *
 * 合并键是「教学班 + 星期 + 起始节 + 结束节」：只按教学班去重会把一周多节课压成一块。
 * 没有教学班编号时退到课程号 + 课序号，避免无关课块撞成一条。
 * `zcmc` 不同就用「、」并起来，不丢周次；已有的起止时刻、教室、教师只补空，不覆盖。
 */
object SemesterSync {

    /** 某一周 `querySchedule` 没拿到可用课表。原因用健康四态区分，不把失败周当成「这周没课」。 */
    data class WeekFailure(
        val week: Int,
        val state: HealthState,
        val detail: String,
    )

    /**
     * 单次整学期同步的结果。
     *
     * [weeksWithData] 是这几周里真正有课的周数。
     * [failedWeeks] 是没拿到可用课表的周数（非 200、瑞数拦截、业务会话失效、或课表体损坏）。
     * 它和「这周没课」不是一回事：没课的周仍算成功，失败周不能拿去覆盖已有整学期缓存。
     */
    data class Outcome(
        val schedule: SemesterSchedule,
        val weeksRequested: Int,
        val weeksWithData: Int,
        val teacherFilled: Int,
        val teacherFailed: Int,
        val weekFailures: List<WeekFailure> = emptyList(),
    ) {
        val courseCount: Int get() = schedule.items().size
        val failedWeeks: Int get() = weekFailures.size
    }

    /** `queryScheduleDetail` 的请求体。键和默认值见 [SchedulePayloads.detailQuery]。 */
    fun detailBody(item: CourseScheduleItem): String = SchedulePayloads.detailQuery(item)

    /** 课块合并键：教学班（或课程号）+ 星期 + 起始节 + 结束节。 */
    fun unionKey(item: CourseScheduleItem): String {
        val base = if (item.jxbid.isNotBlank()) {
            "B\u0001" + item.jxbid
        } else {
            "C\u0001" + item.kch + "\u0001" + item.kxh
        }
        return base + "\u0001" + item.skxq + "\u0001" + item.ksjc + "\u0001" + item.jsjc
    }

    /**
     * 周次串合并：按「、」拆开后逐段精确比较，相同段只留一次。
     * 不做子串包含：「12周」不能把「2周」吃掉，「11-16周」也不能把「1-16周」吃掉。
     */
    private fun mergeRanges(first: String?, second: String?): String? {
        val parts = ArrayList<String>()
        fun add(raw: String?) {
            for (segment in raw?.split("、").orEmpty()) {
                val text = segment.trim()
                if (text.isNotEmpty() && parts.none { it == text }) parts.add(text)
            }
        }
        add(first)
        add(second)
        if (parts.isEmpty()) return null
        return parts.joinToString("、")
    }

    /**
     * 多周课表合并。同一课块保留先出现的字段，只补空；`zcmc` 例外，两边都有就并集。
     * 输出按「星期 → 起始节 → 课名」排序。
     */
    fun mergeWeeks(parts: List<List<CourseScheduleItem>>): List<CourseScheduleItem> {
        val merged = LinkedHashMap<String, CourseScheduleItem>()
        for (part in parts) {
            for (item in part) {
                val key = unionKey(item)
                val prev = merged[key]
                if (prev == null) {
                    merged[key] = item
                } else {
                    merged[key] = prev.copy(
                        zcmc = mergeRanges(prev.zcmc, item.zcmc),
                        skzc = prev.skzc?.takeIf { it.isNotBlank() } ?: item.skzc,
                        jxblx = prev.jxblx?.takeIf { it.isNotBlank() } ?: item.jxblx,
                        jsxm = prev.jsxm.takeIf { it.isNotBlank() } ?: item.jsxm,
                        jasmc = prev.jasmc.takeIf { it.isNotBlank() } ?: item.jasmc,
                        kssj = prev.kssj.takeIf { it.isNotBlank() } ?: item.kssj,
                        jssj = prev.jssj.takeIf { it.isNotBlank() } ?: item.jssj,
                    )
                }
            }
        }
        return merged.values.sortedWith(
            compareBy(
                { it.skxq },
                { InsightEngine.sectionOf(it.ksjc) ?: Int.MAX_VALUE },
                { it.kcm },
            ),
        )
    }

    /** 把当周课表并进已有的整学期缓存：只补不删，不用一周覆盖整学期。 */
    fun mergeWeekInto(cached: SemesterSchedule, weekly: SemesterSchedule): SemesterSchedule =
        SemesterSchedule(
            theorySchedule = mergeWeeks(listOf(cached.theorySchedule, weekly.theorySchedule)),
            changeSchedule = mergeWeeks(listOf(cached.changeSchedule, weekly.changeSchedule)),
        )

    /**
     * 拉整学期：逐周 `querySchedule`，再按教学班问 `queryScheduleDetail`。
     *
     * @param maxWeek 学期总周数，超出 1..30 的按边界截断。
     * @param maxTeacherLookups 单轮最多问多少个教学班。连续失败达到上限会提前停。
     */
    suspend fun fetch(
        transport: PageTransport,
        term: String,
        maxWeek: Int,
        maxTeacherLookups: Int = 60,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Outcome {
        val weeks = maxWeek.coerceIn(1, 30)
        val theoryParts = ArrayList<List<CourseScheduleItem>>()
        val changeParts = ArrayList<List<CourseScheduleItem>>()
        val weekFailures = ArrayList<WeekFailure>()
        var weeksWithData = 0
        for (week in 1..weeks) {
            val response = transport.fetch(
                SignerEndpoints.QUERY_SCHEDULE,
                "POST",
                SchedulePayloads.weekQuery(term, week),
            )
            val health = ProbeClassifier.classify(response.toProbeResponse())
            if (health.state != HealthState.OK) {
                weekFailures.add(WeekFailure(week, health.state, health.detail))
            } else {
                when (val parsed = ScheduleJson.parseSchedule(response.body)) {
                    is ScheduleJson.ScheduleParseResult.Malformed ->
                        weekFailures.add(WeekFailure(week, HealthState.API_ERROR, parsed.detail))
                    is ScheduleJson.ScheduleParseResult.Parsed -> {
                        val theory = parsed.schedule.theorySchedule
                        val change = parsed.schedule.changeSchedule
                        if (theory.isNotEmpty() || change.isNotEmpty()) weeksWithData += 1
                        theoryParts.add(theory)
                        changeParts.add(change)
                    }
                }
            }
            onProgress(week, weeks)
        }

        val merged = SemesterSchedule(mergeWeeks(theoryParts), mergeWeeks(changeParts))
        val enriched = TeacherEnrichment.apply(
            schedule = merged,
            maxLookups = maxTeacherLookups,
            memo = HashMap(),
        ) { sample ->
            val response = transport.fetch(
                SignerEndpoints.QUERY_SCHEDULE_DETAIL,
                "POST",
                detailBody(sample),
            )
            if (response.status !in 200..299) {
                null
            } else {
                ScheduleJson.teacherNames(response.body)
            }
        }
        return Outcome(
            schedule = enriched.schedule,
            weeksRequested = weeks,
            weeksWithData = weeksWithData,
            teacherFilled = enriched.schedule.items().count { it.jsxm.isNotBlank() },
            teacherFailed = enriched.failed,
            weekFailures = weekFailures,
        )
    }
}
