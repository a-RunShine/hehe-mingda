package edu.swun.aci.signer

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.LocalDate
import java.time.LocalDateTime

/** 签到引擎顶层入口，通过 4 个接缝串联早间同步与步进式窗口值守（等待节拍由调用方控制）。 */
class AttendanceOrchestrator(
    private val transport: PageTransport,
    private val clock: Clock,
    private val stateStore: StateStore,
    private val notifier: Notifier,
) {

    private var term: String = ""
    private var week: Int = 0
    private var todayCourses: List<CourseScheduleItem> = emptyList()
    private var config: SignerConfig = SignerConfig.builtIn()

    /** 给一个窗口创建独立的恢复协调器（预算跟着窗口走，不跟进程走）。 */
    internal fun newRecoveryForWindow(): SessionRecoveryCoordinator = newRecovery()

    /** 当前配置的教室指纹：用于在「教室被改过」之后解除按活动的告警节流。 */
    internal fun currentConfigRoomVersion(): String = config.roomVersion()

    /**
     * 每轮值守前刷新一次配置快照：地图绑点 / 开关变更当节立即生效，
     * 不再整窗沿用 beginWindow() 时冻结的旧配置。读失败时保留上一份可用配置。
     */
    internal suspend fun refreshConfigForStep(): SignerConfig = try {
        stateStore.loadConfig().also { config = it }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        config
    }

    /** 本轮「现在」：窗口刷新常驻条与轮询必须读同一个时刻。 */
    internal fun currentNow(): LocalDateTime = clock.currentLocalDateTime()

    internal fun newRecovery(): SessionRecoveryCoordinator = SessionRecoveryCoordinator(
        transport = transport,
        stateStore = stateStore,
        notifier = notifier,
        clock = clock,
        config = { config },
    )

    // 早间同步

    /** 早间同步：拉取用户、校历与课表并落盘当日快照；任一步失败均显式返回 [MorningSyncOutcome.Failed]。 */
    suspend fun morningSync(): MorningSyncOutcome {
        config = stateStore.loadConfig()
        val recovery = newRecovery()

        val user = when (val fetched = fetchWithRecovery(
            SignerEndpoints.USER_INFO, "GET", null, recovery, requireUser = true,
        )) {
            is Fetched.Ok -> fetched.response
            is Fetched.Halted -> return failedFromStep(fetched.step)
            is Fetched.Unavailable -> return failedSync(fetched.detail)
        }
        val userHealth = ProbeClassifier.classify(user.toProbeResponse(requireUser = true))
        if (userHealth.state != HealthState.OK) {
            return failedSync(userHealth.detail, userHealth.state)
        }

        val calendar = when (val fetched = fetchWithRecovery(
            SignerEndpoints.SCHOOL_TIME, "GET", null, recovery,
        )) {
            is Fetched.Ok -> fetched.response
            is Fetched.Halted -> return failedFromStep(fetched.step)
            is Fetched.Unavailable -> return failedSync(fetched.detail)
        }
        val calendarHealth = ProbeClassifier.classify(calendar.toProbeResponse())
        if (calendarHealth.state != HealthState.OK) {
            return failedSync(calendarHealth.detail, calendarHealth.state)
        }
        val calendarData = ScheduleJson.dataObjectOrEmpty(calendar.body)
        // todayWeekNum 用宽松整形收整值文本（如 "13.0"），<= 0 或不可解析则显式失败。
        val weekNumber = ScheduleJson.lenientIntField(calendarData, "todayWeekNum")
            ?: return failedSync("schedule/school/time 缺少 todayWeekNum（绝不静默回退第 1 周）")
        if (weekNumber <= 0) {
            return failedSync("todayWeekNum 非法：" + weekNumber)
        }
        week = weekNumber
        term = ScheduleJson.stringField(calendarData, "xnxqdm").orEmpty()

        val scheduleBody = SchedulePayloads.weekQuery(term, week)
        val scheduleResponse = when (val fetched = fetchWithRecovery(
            SignerEndpoints.QUERY_SCHEDULE, "POST", scheduleBody, recovery,
        )) {
            is Fetched.Ok -> fetched.response
            is Fetched.Halted -> return failedFromStep(fetched.step)
            is Fetched.Unavailable -> return failedSync(fetched.detail)
        }
        val scheduleHealth = ProbeClassifier.classify(scheduleResponse.toProbeResponse())
        if (scheduleHealth.state != HealthState.OK) {
            return failedSync(scheduleHealth.detail, scheduleHealth.state)
        }
        // 严格解析：200 + {"code":200}（缺 data）绝不退化成「今日无课」。
        val schedule = when (val parsed = ScheduleJson.parseSchedule(scheduleResponse.body)) {
            is ScheduleJson.ScheduleParseResult.Malformed -> return failedSync(parsed.detail)
            is ScheduleJson.ScheduleParseResult.Parsed -> parsed.schedule
        }

        val merged = enrichWithCourseInfo(schedule, recovery)
        // 例行早间同步**不**补教师姓名（#154）：queryScheduleDetail 每天最多 40 条串行请求，
        // 只是为了让课表页显示教师，却挂在「今天能不能排上闹钟」的关键路径上。教师姓名改由
        // 首登同步与手动全学期拉取（MainActivity / SemesterSync）负责，它们不在每日关键路径上。
        val enrichedSchedule = merged.schedule

        val todayWeekday = clock.currentLocalDateTime().dayOfWeek.value
        val todaysRaw = ArrayList<CourseScheduleItem>()
        for (item in enrichedSchedule.items()) {
            if (item.skxq != todayWeekday) continue
            if (week !in WeekResolver.resolve(item).weeks) continue
            todaysRaw.add(item)
        }
        // 值班窗口用补全后的下课时间；学期课表 [MorningSyncOutcome.schedule] 仍是并集原文。
        val todays = CourseSchedulePlanner.prepareDutyCourses(todaysRaw, merged.courseInfo)
        todayCourses = todays

        // 先合并新增待配教室再构造 registry，使本轮排期可识别新教室。
        // 只扫**本周真的上课**的条目：全学期并集把整学期教学班都装进来了，若照单全收，
        // 用户「教室位置」清单会长出一堆这学期根本还没上的教室（#123 评审 M6）。
        val knownIds = config.rooms.map { it.jasmc.trim().uppercase() }.toSet()
        val pending = config.roomRegistry().scanPendingRooms(enrichedSchedule, week)
        val newlyAddedPending = pending.filter { it !in knownIds }
        if (newlyAddedPending.isNotEmpty()) {
            config = config.copy(rooms = mergePendingRooms(config.rooms, newlyAddedPending))
            stateStore.saveConfig(config)
        }
        val registry = config.roomRegistry()
        val now = clock.currentLocalDateTime()
        val plan = CourseSchedulePlanner.buildWindowSpansDetailed(
            courses = todays,
            now = now,
            wakeLeadMinutes = config.wakeLeadMinutes,
            mergeGapMinutes = config.mergeGapMinutes,
            policy = config.windowPolicy(),
            registry = registry,
        )
        val spans = plan.spans

        val classDay = todays.isNotEmpty()
        if (classDay && spans.isEmpty()) {
            val detail = "今日 " + todays.size + " 门课，但没有任何一门能解析出合法起止时间，" +
                "无法排定值守时段。"
            notifier.postHighPriorityAlert(
                kind = AlertKind.SYNC_FAILED,
                title = "今日课表缺少合法时间，无法值守",
                body = RedactedSummary.scrub(
                    detail + "请检查课表（kssj / jssj）后手动签到，或联系教务确认课表数据。",
                ),
                deepLink = DeepLinkTarget.Today,
            )
            safeAppendDailyEvent(
                stateStore,
                DailyEvent(clock.nowEpochMillis(), "morning_sync_bad_times", RedactedSummary.scrub(detail)),
            )
            return MorningSyncOutcome.Failed(HealthState.API_ERROR, RedactedSummary.scrub(detail))
        }

        if (plan.skippedCourses.isNotEmpty()) {
            val skippedDetail = "今日 " + todays.size + " 门课，其中 " +
                plan.skippedCourses.size + " 门（" + plan.skippedCourses.size + "/" + todays.size +
                "）的起止时间无法解析，已跳过这些课的值守：" +
                plan.skippedKeys.joinToString("；")
            safeAppendDailyEvent(
                stateStore,
                DailyEvent(
                    clock.nowEpochMillis(),
                    "unparsable_course_time",
                    RedactedSummary.scrub(skippedDetail),
                ),
            )
            notifier.postHighPriorityAlert(
                kind = AlertKind.SYNC_FAILED,
                title = "部分课程时间不可解析",
                body = RedactedSummary.scrub(
                    skippedDetail + "。其余时段的守护照常进行，但这些课请手动签到。",
                ),
                deepLink = DeepLinkTarget.Today,
            )
        }

        // 无课日静默要同时满足：用户勾了「无课时静默」且勾了「只在有课时运行」。
        // 「只在有课时运行」关掉 = 没课的日子也要起床同步，那就不能再把它当成静默日。
        val silent = !classDay && config.silentWhenNoClass && config.onlyClass
        val title = if (classDay) "今日课表已就绪" else "今日无课"
        val body = if (classDay) {
            "今天 " + todays.size + " 节课，共 " + spans.size + " 个签到时间，首节 " +
                ClockText.hhmm(spans.first().wakeAt) + " 开始自动签到"
        } else {
            "今天没有课程安排，自动值守保持关闭。"
        }

        val snapshot = DailyScheduleSnapshot(
            date = now.toLocalDate(),
            term = term,
            week = week,
            todayCourses = todays.toList(),
            spans = spans,
        )
        // 先落盘当日快照再发摘要；落盘失败显式返回 Failed，避免冷唤醒丢失排期。
        try {
            stateStore.saveDailySchedule(snapshot)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val detail = RedactedSummary.scrub(
                "当日排期快照写入失败（冷唤醒将失去排期来源）：" + error.message,
            )
            safeAppendDailyEvent(
                stateStore,
                DailyEvent(clock.nowEpochMillis(), "persist_failed", detail),
            )
            notifier.postHighPriorityAlert(
                kind = AlertKind.PERSIST_FAILED,
                title = "排期未能保存",
                body = RedactedSummary.scrub(
                    detail + "。今日值守无法跨进程恢复，请检查存储空间后重新同步，并手动留意签到。",
                ),
                deepLink = DeepLinkTarget.Today,
            )
            return MorningSyncOutcome.Failed(HealthState.API_ERROR, detail)
        }

        notifier.postScheduleSummary(
            title = RedactedSummary.scrub(title),
            body = RedactedSummary.scrub(body),
            silent = silent,
        )

        // 仅在有课日提醒待配 / 待确认教室（无课日不打扰）。
        if (classDay) {
            val todayPending = LinkedHashSet<String>()
            for (course in todays) {
                // 与签到链读同一份判定（#205）：可签（含已知楼栋）不提醒，开箱即用的正常路径不该报警（#152）。
                val verdict = registry.verdict(course.jasmc, allowFallback = false)
                when (verdict.rejectReason) {
                    null -> Unit
                    RoomRejectReason.PENDING_ROOM,
                    RoomRejectReason.UNCONFIRMED_LEGACY,
                    -> todayPending.add(verdict.displayName)
                    // 空白地点没有可跳转的名字。
                    RoomRejectReason.UNMATCHED ->
                        verdict.rawLocation.takeIf { it.isNotEmpty() }?.let { todayPending.add(it) }
                }
            }
            val toNotify = LinkedHashSet<String>()
            toNotify.addAll(newlyAddedPending)
            toNotify.addAll(todayPending)
            if (toNotify.isNotEmpty()) {
                val isOnlyToday = newlyAddedPending.isEmpty()
                notifier.postHighPriorityAlert(
                    kind = AlertKind.UNCONFIGURED_ROOM,
                    title = if (isOnlyToday) "今日课程有地点未匹配" else "有地点未匹配",
                    body = RedactedSummary.scrub(
                        (if (isOnlyToday) "今日课程涉及的地点尚未匹配："
                        else "课表里出现了尚未匹配的地点：") +
                            toNotify.joinToString("、") +
                            "。请到「教学楼位置」点一下地图，未匹配地点不会签到。",
                    ),
                    deepLink = DeepLinkTarget.RoomPicker(toNotify.first()),
                )
            }
        }

        safeAppendDailyEvent(
            stateStore,
            DailyEvent(
                clock.nowEpochMillis(),
                if (classDay) "morning_sync" else "morning_sync_no_class",
                RedactedSummary.scrub(body),
            ),
        )

        return MorningSyncOutcome.Success(
            schedule = enrichedSchedule,
            todayCourses = todays.toList(),
            spans = spans,
            pendingRooms = pending,
            term = term,
            week = week,
            classDay = classDay,
            silent = silent,
            date = snapshot.date,
        )
    }

    /**
     * 一次 `queryCourseInfo` 的并集结果。
     *
     * [schedule] 给学期课表（已有 `kssj`/`jssj` 不动）；[courseInfo] 留给值班窗口再走
     * [CourseSchedulePlanner.enrichCourses]，避免第二次网络请求。拉取失败时 [courseInfo] 为 null。
     */
    private data class CourseInfoMerge(
        val schedule: SemesterSchedule,
        val courseInfo: Any?,
    )

    /** 拉取 `queryCourseInfo` 做全学期并集；失败或未匹配项写入日事件。 */
    private suspend fun enrichWithCourseInfo(
        schedule: SemesterSchedule,
        recovery: SessionRecoveryCoordinator,
    ): CourseInfoMerge {
        val infoBody = buildJsonObject {
            put("xnxqdm", term)
            put("skzc", week)
        }.toString()
        val infoFetched = fetchWithRecovery(
            SignerEndpoints.QUERY_COURSE_INFO, "POST", infoBody, recovery,
        )
        if (infoFetched !is Fetched.Ok) {
            // 恢复都失败了：保留 querySchedule 的时段，但必须留下诊断线索。
            safeAppendDailyEvent(
                stateStore,
                DailyEvent(
                    clock.nowEpochMillis(),
                    "course_info_failed",
                    "schedule/queryCourseInfo 恢复失败，保留 querySchedule 时段",
                ),
            )
            return CourseInfoMerge(schedule, courseInfo = null)
        }
        val infoResponse = infoFetched.response
        val infoHealth = ProbeClassifier.classify(infoResponse.toProbeResponse())
        if (infoHealth.state != HealthState.OK || infoResponse.body == null) {
            safeAppendDailyEvent(
                stateStore,
                DailyEvent(
                    clock.nowEpochMillis(),
                    "course_info_failed",
                    RedactedSummary.scrub(
                        "schedule/queryCourseInfo 获取失败（" + infoHealth.detail + "），保留 querySchedule 时段",
                    ),
                ),
            )
            return CourseInfoMerge(schedule, courseInfo = null)
        }
        val payload = JsonPlain.toPlain(infoResponse.body["data"])
        if (isEmptyCourseInfoPayload(payload)) {
            // 接口返回空 data：没有可并集的课表信息，记一条空返回事件即可，
            // 不再对整周每节课逐个写入 course_info_unmatched 噪声。
            safeAppendDailyEvent(
                stateStore,
                DailyEvent(
                    clock.nowEpochMillis(),
                    "course_info_empty",
                    "schedule/queryCourseInfo 返回空数据，保留 querySchedule 时段",
                ),
            )
            return CourseInfoMerge(schedule, courseInfo = null)
        }
        val result = CourseSchedulePlanner.unionWithCourseInfo(schedule, payload)
        for (key in result.unmatchedKeys) {
            safeAppendDailyEvent(
                stateStore,
                DailyEvent(
                    clock.nowEpochMillis(),
                    "course_info_unmatched",
                    RedactedSummary.scrub(
                        "queryCourseInfo 未匹配到完整时段，保留 querySchedule 时段：" + key,
                    ),
                ),
            )
        }
        // 内部拼数据过程行（并集条数、教师姓名补齐数）只留 logcat 排查，
        // 不记日事件：真机屏内日志、记录页事件列与上报文本均不再展示（#23 / Spec #21）。
        // 升级前已落盘的存量由展示侧的 DailyEventFold 统一过滤，不做数据迁移。
        return CourseInfoMerge(result.schedule, payload)
    }

    /** queryCourseInfo 的 data 是否为空（null / 空数组 / 空对象）。 */
    private fun isEmptyCourseInfoPayload(payload: Any?): Boolean = when (payload) {
        null -> true
        is Collection<*> -> payload.isEmpty()
        is Map<*, *> -> payload.isEmpty()
        is kotlinx.serialization.json.JsonArray -> payload.isEmpty()
        is kotlinx.serialization.json.JsonObject -> payload.isEmpty()
        else -> false
    }

    // 注：例行早间同步不再补教师姓名（#154）。`schedule/queryScheduleDetail` 的 40 条串行
    // 请求已从关键路径移除，教师字段改由首登同步与手动全学期拉取负责；相关纯逻辑仍在
    // [TeacherEnrichment] / [SemesterSync]（它们的失败语义有单测）。

    // 窗口值守

    /** 进入可签时段并创建值守会话（刷新配置、校验 `week > 0` 并发送进窗摘要）。 */
    suspend fun beginWindow(
        week: Int,
        courses: List<CourseScheduleItem>,
        manual: Boolean = false,
    ): WindowDuty {
        require(week > 0) { "beginWindow 需要有效的教学周（> 0），实际：" + week }
        this.week = week
        config = stateStore.loadConfig()
        val watch = courses.ifEmpty { todayCourses }
        val now = clock.currentLocalDateTime()
        // 捕获进窗配置快照，防止重叠窗口互相覆盖。
        val cfg = config
        val duty = WindowDuty(this, watch, week, cfg, manual)
        refreshForeground(watch, now, cfg)
        notifier.postScheduleSummary(
            title = RedactedSummary.scrub("到时间了 · 开始自动签到"),
            body = RedactedSummary.scrub(beginWindowBody(watch, now, cfg)),
            silent = false,
        )
        return duty
    }

    private fun beginWindowBody(
        watch: List<CourseScheduleItem>,
        now: LocalDateTime,
        cfg: SignerConfig = config,
    ): String {
        if (watch.isEmpty()) return "本节没有需要自动签到的课程，到点会继续自动检查。"
        val active = activeCourses(watch, now, cfg)
        val target = active.firstOrNull() ?: watch.first()
        val room = target.jasmc.trim().ifEmpty { "教室未填写" }
        return target.kcm + " · " + room + " · " + ClockText.hhmmss(now) + " 起开始自动签到"
    }

    /** 当前处于可签时段内的课程（实现复用 :core-signer 的纯函数，避免两套口径）。 */
    internal fun activeCourses(
        courses: List<CourseScheduleItem>,
        now: LocalDateTime,
        cfg: SignerConfig = config,
    ): List<CourseScheduleItem> = CourseSchedulePlanner.activeCourses(courses, now, cfg.windowPolicy())

    /**
     * 此刻该写进账本的活动课程：合并窗口内随时刻推进（#108）。
     *
     * 返回 null 表示当前时刻没有任何课程落在自己的可签时段里（相邻课之间的空档），
     * 调用方应保留账本上一轮的课程名而不是写回第一门课。
     */
    internal fun currentCourse(
        courses: List<CourseScheduleItem>,
        now: LocalDateTime,
        cfg: SignerConfig = config,
    ): CourseScheduleItem? = CourseSchedulePlanner.currentCourse(courses, now, cfg.windowPolicy())

    /** 刷新静默常驻条（优先展示当前窗口内课程，时间带秒）。 */
    internal fun refreshForeground(
        courses: List<CourseScheduleItem>,
        now: LocalDateTime,
        cfg: SignerConfig = config,
    ) {
        // 合并窗口内按此刻命中的课程轮换（#108）：断章取义地固定第一门课会让面板
        // 在 11 点仍写着 8 点的线性代数。
        val target = currentCourse(courses, now, cfg) ?: courses.firstOrNull()
        // 教室名用课表原文。未确认时 match() 是 null，若拿它填 {room}，
        // 「教室未确认」这条告警会因为缺教室名而整条不发。
        notifier.publishNotifyContext(
            course = target?.kcm?.takeIf { it.isNotBlank() },
            room = target?.jasmc?.trim()?.takeIf { it.isNotEmpty() },
            time = target?.kssj?.trim()?.takeIf { it.isNotEmpty() },
            phase = Notifier.PHASE_NEXT,
        )
        notifier.updateForegroundStatus(
            courseName = RedactedSummary.scrub(target?.kcm.orEmpty()),
            roomName = target?.let { cfg.roomRegistry().match(it.jasmc)?.jasmc },
            lastPollAt = ClockText.hhmmss(now),
        )
    }

    /** 执行单轮探测；单课跳过继续下一门，整轮全断连计入弱网状态机。 */
    internal suspend fun pollRound(
        courses: List<CourseScheduleItem>,
        gate: AlertGate,
        watchdog: WeakNetworkWatchdog,
        recovery: SessionRecoveryCoordinator,
        cfg: SignerConfig = config,
        source: SignFailureSource = SignFailureSource.AUTO,
        /**
         * 服务端展示事实的落点（#296）。事实按活动归属：只要本轮还选中同一个活动就跨轮保留
         * （签到成功后活动仍在进行，首页仍要显示剩余时间）；换成另一个活动、或整轮没有选中
         * 任何活动时才清空，账本随后写入 null，不让旧状态冒充。
         */
        facts: ServerSignFacts = ServerSignFacts(),
        onActivitySeen: (
            activityId: String,
            alreadySigned: Boolean,
            serverAlreadySigned: Boolean,
        ) -> Unit = { _, _, _ -> },
    ): DutyStep {
        val now = clock.currentLocalDateTime()
        val watch = activeCourses(courses, now, cfg)
        var anySuccess = false
        var transportFailures = 0
        var sawUnhealthyResponse = false
        var selectedActivity = false
        var firstSkip: DutyStep.Skipped? = null
        val executor = ActivitySignExecutor(transport, stateStore, notifier, clock, gate, facts) { cfg }

        for (course in watch) {
            if (course.jxbid.isBlank()) {
                // jxbid 缺失记事件后跳过，避免与无活动混淆。
                // 这一门根本没问到 —— 不能据此确认「没有活动」。
                sawUnhealthyResponse = true
                safeAppendDailyEvent(
                    stateStore,
                    DailyEvent(
                        clock.nowEpochMillis(),
                        "missing_jxbid",
                        RedactedSummary.scrub(
                            "课表项缺少 jxbid，无法轮询：课程=" + course.kcm +
                                " kbid=" + course.kbid + " 地点=" + course.jasmc,
                        ),
                    ),
                )
                continue
            }
            val lessonBody = buildJsonObject {
                put("teachClassId", course.jxbid)
                put("teachClassType", course.teachClassType)
                put("scheduleId", course.kbid)
                put("week", week)
                put("weekDay", course.skxq)
                put("startNode", course.ksjc)
                put("endNode", course.jsjc)
            }.toString()

            var lessonResponse = transport.fetch(SignerEndpoints.CURRENT_LESSON, "POST", lessonBody)
            if (lessonResponse.redirected) {
                // 二次导航重载后重问，不计入弱网。
                if (!transport.reloadJwcIndex()) {
                    return DutyStep.RushiBlocked
                }
                lessonResponse = transport.fetch(SignerEndpoints.CURRENT_LESSON, "POST", lessonBody)
            }
            if (lessonResponse.status == PageTransport.TRANSPORT_FAILURE_STATUS) {
                transportFailures += 1
                sawUnhealthyResponse = true
                continue
            }
            val lessonHealth = ProbeClassifier.classify(lessonResponse.toProbeResponse())
            if (lessonHealth.state != HealthState.OK) {
                // 恢复成功后本轮也没有重问这一门课：这一轮仍然算「没问到」，
                // 不能据此确认「没有活动」，否则一次抖动就会清掉已签活动的事实。
                sawUnhealthyResponse = true
                when (val outcome = recovery.recover(lessonHealth)) {
                    is SessionRecoveryCoordinator.Outcome.Recovered -> continue
                    is SessionRecoveryCoordinator.Outcome.Halted -> return outcome.step
                }
            }
            anySuccess = true

            val picked = CurrentActivitySelector.select(
                JsonPlain.toPlain(lessonResponse.body?.get("data")),
            ) ?: continue
            selectedActivity = true
            // 同一个活动跨轮保留事实（已签后仍要展示剩余时间）；换活动才丢掉旧事实。
            // 用活动 id 绑定，避免多课同窗时把 A 的活动剩余时间挂到 B 的状态上。
            if (facts.activityId != picked.activityId) {
                facts.clear()
                facts.activityId = picked.activityId
            }
            val alreadySigned = stateStore.isActivitySigned(picked.activityId)
            onActivitySeen(picked.activityId, alreadySigned, false)
            if (alreadySigned) continue

            when (
                val result = executor.execute(
                    course,
                    picked.activityId,
                    week,
                    recovery,
                    source = source,
                )
            ) {
                is ActivitySignExecutor.Result.Signed -> return DutyStep.Signed(result.activityId)
                is ActivitySignExecutor.Result.AlreadySigned -> {
                    onActivitySeen(picked.activityId, true, true)
                    continue
                }
                is ActivitySignExecutor.Result.Skipped -> {
                    if (firstSkip == null) {
                        firstSkip = DutyStep.Skipped(result.activityId, result.reason)
                    }
                    continue
                }
                is ActivitySignExecutor.Result.PersistFailed ->
                    return DutyStep.PersistFailed(result.detail)
                is ActivitySignExecutor.Result.Halted -> return result.step
            }
        }

        // 只有「确认没活动」才清空事实：本轮所有需要轮询的课程都拿到了健康响应，
        // 且都没有选中活动。任一门课传输失败 / 分类非 OK / recovery 后仍没重问，
        // 或整个 watch 为空（合并窗口空档），都保留上一轮事实——「没问到」不等于「没有」。
        // 到期后的旧事实由投影层自动失效（DutyStatusEngine 在 endsAt <= now 时丢掉状态与剩余秒）。
        // 早退路径（Rushi / SessionLost / Signed / PersistFailed）不经过这里，保持原有行为：
        // 清空只发生在「全部健康且无活动」的正常轮末，不会把刚写入的事实清掉。
        val confirmedNoActivity = watch.isNotEmpty() &&
            anySuccess &&
            !sawUnhealthyResponse &&
            !selectedActivity
        if (confirmedNoActivity) facts.clear()

        if (anySuccess) {
            watchdog.recordSuccess()
        } else if (transportFailures > 0 && watchdog.recordFailure(clock.nowEpochMillis())) {
            notifier.postHighPriorityAlert(
                kind = AlertKind.WEAK_NETWORK,
                title = "网络持续异常",
                body = RedactedSummary.scrub(
                    "连续断连已超过 " +
                        (WeakNetworkWatchdog.WEAK_NETWORK_THRESHOLD_MILLIS / 60_000) +
                        " 分钟，本时段可能漏签。请检查手机网络后回到应用确认。",
                ),
                deepLink = DeepLinkTarget.Today,
            )
        }
        return firstSkip ?: DutyStep.Idle()
    }

    /** 发送收口摘要并清除常驻条。 */
    internal fun postWindowClosing(body: String) {
        notifier.postScheduleSummary(
            title = RedactedSummary.scrub("本节值守结束"),
            body = RedactedSummary.scrub(body),
            silent = false,
        )
        notifier.clearForegroundStatus()
    }

    private suspend fun failedSync(
        detail: String,
        state: HealthState = HealthState.API_ERROR,
        sessionLossReason: SessionLossReason? = null,
    ): MorningSyncOutcome {
        val scrubbed = RedactedSummary.scrub(detail)
        safeAppendDailyEvent(
            stateStore,
            DailyEvent(clock.nowEpochMillis(), "morning_sync_failed", scrubbed),
        )
        // 早间同步失败必须有人看见：今天可能一个窗口都排不上。
        notifier.postHighPriorityAlert(
            kind = AlertKind.SYNC_FAILED,
            title = "早间同步失败",
            body = RedactedSummary.scrub(
                scrubbed + "。今日值守可能无法排定，请检查网络或重新登录后重试。",
            ),
            deepLink = DeepLinkTarget.Today,
        )
        return MorningSyncOutcome.Failed(state, scrubbed, sessionLossReason)
    }

    /** 带恢复链的 fetch 结果。**不允许把三种结局压成一个 null**（CODING_STANDARDS 第 2 条）。 */
    private sealed class Fetched {
        class Ok(val response: RawProbeResponse) : Fetched()

        /** 恢复链判定「这一轮到此为止」：必须把 [step] 原样透给调用点。 */
        class Halted(val step: DutyStep) : Fetched()

        /** 恢复链返回了「已恢复」但复探仍不健康：调用点按 API 错误显式失败。 */
        class Unavailable(val detail: String) : Fetched()
    }

    /**
     * 带恢复链的 fetch。
     *
     * 于是 `RUSHI_BLOCKED` 与 `SESSION_EXPIRED + 具体原因` 全被抹平成「接口抽风」，
     * 而这三者的处置完全不同（重新解锁手机 / 手动登录 / 等下一轮）。
     */
    private suspend fun fetchWithRecovery(
        path: String,
        method: String,
        bodyJson: String?,
        recovery: SessionRecoveryCoordinator,
        requireUser: Boolean = false,
    ): Fetched {
        var refetched = 0
        while (true) {
            var response = transport.fetch(path, method, bodyJson)
            if (response.redirected && refetched == 0) {
                // 二次导航重载重问，不计入弱网。
                if (!transport.reloadJwcIndex()) {
                    return Fetched.Halted(DutyStep.RushiBlocked)
                }
                response = transport.fetch(path, method, bodyJson)
            }
            val health = ProbeClassifier.classify(response.toProbeResponse(requireUser = requireUser))
            if (health.state == HealthState.OK) return Fetched.Ok(response)
            // 恢复成功后须重问，避免拿旧错误响应做判定。
            when (val outcome = recovery.recover(health)) {
                is SessionRecoveryCoordinator.Outcome.Halted -> return Fetched.Halted(outcome.step)
                is SessionRecoveryCoordinator.Outcome.Recovered -> {
                    refetched += 1
                    if (refetched > 1) {
                        return Fetched.Unavailable(
                            "恢复链报告已恢复，但复探仍不健康（" + health.detail + "）",
                        )
                    }
                }
            }
        }
    }

    /** 把恢复链的终止态转成早间同步的显式失败（保留四态与原因，绝不折成 API_ERROR）。 */
    private suspend fun failedFromStep(step: DutyStep): MorningSyncOutcome = when (step) {
        is DutyStep.SessionLost -> failedSync(step.detail, HealthState.SESSION_EXPIRED, step.reason)
        DutyStep.RushiBlocked -> failedSync("教务安全校验没有通过，本轮早间同步中止", HealthState.RUSHI_BLOCKED)
        is DutyStep.PersistFailed -> failedSync(step.detail, HealthState.API_ERROR)
        else -> failedSync("恢复链返回了非终止态：" + step, HealthState.API_ERROR)
    }

    /**
     * 将新扫描出的教室并入配置。
     *
     * 字母前缀能查到楼栋的，落成带**楼栋坐标**的 [RoomRule.Configured]（verified=false，
     * 且不在 confirmedRooms 里 -> 仍然拒签），用户在确认页看到的就是一个可核对的点；
     * 前缀查不到的落成 [RoomRule.Pending]，只能地图选点。
     */
    private fun mergePendingRooms(
        rooms: List<RoomRule>,
        pending: List<String>,
    ): List<RoomRule> {
        val existing = rooms.map { it.jasmc.trim().uppercase() }.toSet()
        val added = pending.filter { it.trim().uppercase() !in existing }.map { name ->
            val building = BuildingRegistry.match(name)
            if (building == null) {
                RoomRule.Pending(jasmc = name)
            } else {
                // 内置楼栋直接提交地图原始坐标（2026-12-04 实签证据视为 WGS-84），不再纠偏。
                val submit = building.coords()
                RoomRule.Configured(
                    jasmc = name,
                    latitude = submit.latitude,
                    longitude = submit.longitude,
                    accuracy = submit.accuracy,
                    verified = false,
                )
            }
        }
        return rooms + added
    }

}

/** 窗口内按 `(activityId, blockKind)` 去重发送告警的门控。 */
internal fun interface AlertGate {

    fun shouldAlert(activityId: String, blockKind: String): Boolean

    companion object {
        val ALWAYS: AlertGate = AlertGate { _, _ -> true }
    }
}

/** 单次可签时段的值守会话（跨轮保存已签集合、去重门控，并在终结态或 [close] 后停止）。 */
class WindowDuty internal constructor(
    private val orchestrator: AttendanceOrchestrator,
    private val courses: List<CourseScheduleItem>,
    private val week: Int,
    private var config: SignerConfig,
    /** #225：用户主动发起的手动测试，失败事实写 `MANUAL_TEST`，不进任何用户可见提醒。 */
    private val manual: Boolean = false,
) : WindowDutyPort {

    /** 窗口级恢复协调器，保证自动重登提交预算在单窗口内严格共享。 */
    private val recovery = orchestrator.newRecoveryForWindow()

    private val signed = LinkedHashSet<String>()
    private val seenActivities = LinkedHashSet<String>()
    private val alreadySigned = LinkedHashSet<String>()
    private val serverSigned = LinkedHashSet<String>()
    private val skipped = ArrayList<String>()
    private val watchdog = WeakNetworkWatchdog()
    private val alertedBlocks = HashSet<String>()
    private var alertedRoomVersion: String = ""
    private var closed = false
    private var cachedResult: WindowDutyResult? = null
    private val roundFacts = ServerSignFacts()

    val signedActivityIds: List<String> get() = signed.toList()

    /** 当前活动最近一次探测的服务端事实（#296）；没活动 / 没探测时为 null。只供账本展示。 */
    override val lastServerSignStatus: ServerSignStatus? get() = roundFacts.serverSignStatus
    override val lastActivityEndsAtEpochMillis: Long? get() = roundFacts.activityEndsAtEpochMillis

    /** 这一窗口里服务端已签、并已写入本地的活动。桌面据此马上重画，不必等下一轮闹钟。 */
    override val serverSignedIds: Set<String> get() = serverSigned.toSet()

    val skippedReasons: List<String> get() = skipped.toList()

    /** 窗口是否已经终止（终结态或已 close）。 */
    override val isClosed: Boolean get() = closed

    private val gate = AlertGate { activityId, blockKind ->
        val version = orchestrator.currentConfigRoomVersion()
        if (version != alertedRoomVersion) {
            // 配置教室变更（例如地图选点保存）后放行已阻断的活动重新评估。
            alertedBlocks.clear()
            alertedRoomVersion = version
        }
        alertedBlocks.add(activityId + "|" + blockKind)
    }

    /** 推进一轮探测并在每轮刷新常驻条时间戳（含秒）。 */
    override suspend fun step(): DutyStep {
        if (closed) return DutyStep.Idle()
        // 每轮刷新配置：用户收到「地点未匹配」后立刻去地图绑好教室 / 改开关，
        // 当节剩余时间必须立即生效，而不是等下一个窗口。
        config = orchestrator.refreshConfigForStep()
        val now = orchestrator.currentNow()
        orchestrator.refreshForeground(courses, now, config)
        val outcome = orchestrator.pollRound(
            courses = courses,
            gate = gate,
            watchdog = watchdog,
            recovery = recovery,
            cfg = config,
            source = if (manual) SignFailureSource.MANUAL_TEST else SignFailureSource.AUTO,
            facts = roundFacts,
        ) { id, wasSigned, fromServer ->
            seenActivities.add(id)
            if (wasSigned) alreadySigned.add(id)
            if (fromServer) serverSigned.add(id)
        }
        when (outcome) {
            is DutyStep.Signed -> signed.add(outcome.activityId)
            is DutyStep.Skipped -> skipped.add(outcome.reason)
            else -> Unit
        }
        if (outcome.shouldHaltWindow) {
            closed = true
        }
        return outcome
    }

    /** 收口：发小结并清除常驻条，幂等返回窗口统计。 */
    override suspend fun close(): WindowDutyResult {
        cachedResult?.let { return it }
        closed = true
        val body = when {
            signed.isNotEmpty() -> "本节完成 " + signed.size + " 次签到。"
            serverSigned.isNotEmpty() ->
                "服务端已经签过 " + serverSigned.size + " 个活动，本窗口没有再提交。"
            alreadySigned.isNotEmpty() -> "这些活动进来之前就已经签过，本窗口没有再提交。"
            else -> "本节未发起签到，已停止值守。"
        }
        orchestrator.postWindowClosing(body)
        val succeeded = alreadySigned + signed + serverSigned
        val result = WindowDutyResult(
            signedActivityIds = signed.toList(),
            skippedReasons = skipped.toList(),
            activityDiscovered = seenActivities.isNotEmpty(),
            signedSuccess = seenActivities.isNotEmpty() && seenActivities.all { it in succeeded },
        )
        cachedResult = result
        return result
    }
}
