package edu.swun.aci.app.notify

import edu.swun.aci.signer.BuildingRegistry
import edu.swun.aci.signer.CampusMap
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.InsightEngine
import edu.swun.aci.signer.Notifier
import edu.swun.aci.signer.SemesterSchedule
import edu.swun.aci.signer.WeekResolver
import kotlin.math.roundToInt

/**
 * 哪些目录条目有真实生产者，哪些因为没有信号而先不发。
 *
 * 不发的那几条留在目录里，是为了和设计稿的 37 条对齐；原因写在 [DORMANT]，
 * 避免以后有人用假数字把它们填上。
 */
object CatalogCoverage {
    val LIVE: Set<String> = setOf(
        "guard_next",
        "guard_signing",
        "guard_paused",
        "result_offline",
        "result_missed",
        "block_rushi_blocked",
        "block_room_unconfirmed",
        "advice_method_not_allowed",
        "advice_room_todo",
        "advice_permissions",
        "info_guard_started",
        "info_schedule_synced",
        "info_relogin_ok",
    )

    val DORMANT: Map<String, String> = mapOf(
        "result_confirmed" to "没有独立的回查信号，提交成功不能说成回查通过",
        "result_checking" to "没有独立的回查倒计时信号，不编造正在回查",
        "result_retrying" to "没有真实的重试序号，不编造重试进度",
        "block_window_closing" to "没有真实的自动签次数，不编造尝试了几次",
        "block_verify_failed" to "没有本地已记而教务未落地的回查结论",
        "block_page_unknown" to "没有签到页结构校验信号",
        "block_session_stolen" to "会话失效要按原因分别说明，不能收成账号在别处登录",
        "block_credential_rejected" to "凭据失败要保留调用方按原因写的原文，不能收成密码不对",
        "block_region_rejected" to "提交返回非 200 时只记一条跳过，不单独发这条目录通知；标题仅供 #224 的失败合并通知复用，不用教务原文冒充它",
        "advice_room_changed" to "没有课表换教室的前后差分",
        "advice_battery" to "没有电量与充电状态的采样",
        "advice_watchdog_recovered" to "没有进程中断分钟数的采样",
        "advice_schedule_weekly" to "没有单双周字段的前后差分",
        "advice_schedule_makeup" to "没有补课新增时段的前后差分",
        "info_daily_digest" to "标题写的是全天全部签上，一节课的收口不能冒充全天",
        "fun_streak" to "没有跨天的连续到课次数，早间同步不编这个数",
        "fun_peak_today" to "趣味统计只在 App 内卡片展示，不再推入系统通知栏",
        "fun_daily_bar" to "趣味统计只在 App 内卡片展示，不再推入系统通知栏",
        "fun_early_class_tax" to "趣味统计只在 App 内卡片展示，不再推入系统通知栏",
        "fun_term_progress" to "趣味统计只在 App 内卡片展示，不再推入系统通知栏",
        "fun_top_course" to "趣味统计只在 App 内卡片展示，不再推入系统通知栏",
        "fun_same_building" to "趣味统计只在 App 内卡片展示，不再推入系统通知栏",
        "fun_multi_building" to "趣味统计只在 App 内卡片展示，不再推入系统通知栏",
        "fun_weekend_free" to "趣味统计只在 App 内卡片展示，不再推入系统通知栏",
    )
}

// MissedSignQuery / MissedSignPolicy 已搬到 :core-signer（#213）：窗口值守会话收口时调它，
// 且必须能在 JVM 单测里覆盖。这里保留原文件其余通知生产者不动。

/** 常驻三条是同一条前台通知的三种文案，同一时刻只选一条。 */
object ResidentTrack {
    fun pick(phase: String): String = when (phase) {
        Notifier.PHASE_PAUSED -> "guard_paused"
        Notifier.PHASE_SIGNING -> "guard_signing"
        else -> "guard_next"
    }

    fun line(
        phase: String,
        facts: NotifyFacts,
        fallbackCourse: String,
        fallbackRoom: String?,
        fallbackAt: String,
    ): String {
        val spec = NotificationCatalog.byId(pick(phase))
        val rendered = spec?.let { NotificationCatalog.render(it, facts.vars()) }
        if (rendered != null) return rendered.title + "\n" + rendered.body
        return ForegroundStatusText.format(fallbackCourse, fallbackRoom, fallbackAt)
    }
}

data class FunInput(
    val schedule: SemesterSchedule?,
    val week: Int,
    val todayIndex: Int,
    val annualFee: Int,
    val tuitionReady: Boolean,
    val maxWeek: Int = InsightEngine.TERM_WEEKS,
    val streakCount: Int? = null,
)

/**
 * E 通道 9 条。金额只来自 [InsightEngine] 和用户保存的学年学费。
 * 没配学费、课表为空、或某条句子的前提对不上（例如最贵的一节不在晚上）时，那一条不发。
 */
object FunBroadcasts {

    fun posts(input: FunInput): List<Pair<String, NotifyFacts>> {
        if (!TuitionGate.ready(input.tuitionReady, input.annualFee)) return emptyList()
        val schedule = input.schedule ?: return emptyList()
        val maxWeek = input.maxWeek.coerceAtLeast(1)
        val tuition = InsightEngine.tuition(
            schedule,
            input.week,
            input.annualFee,
            days = 7,
            todayIndex = input.todayIndex,
            totalWeeks = maxWeek,
        )
        if (tuition.perLesson <= 0.0 || tuition.totalLessons == 0) return emptyList()
        val progress = InsightEngine.semesterProgress(schedule, input.week, maxWeek)
        val weekCourses = InsightEngine.weekCourses(schedule, input.week)
        val today = weekCourses.filter { it.skxq == input.todayIndex }.sortedBy { it.kssj }
        val per = tuition.perLesson
        fun yuan(lessons: Int): Int = (lessons * per).roundToInt()
        val out = ArrayList<Pair<String, NotifyFacts>>()
        fun add(id: String, facts: NotifyFacts) {
            val spec = NotificationCatalog.byId(id) ?: return
            if (NotificationCatalog.render(spec, facts.vars()) != null) out += id to facts
        }

        val weekly = weekCourses.sumOf { InsightEngine.lessonsOf(it) }
        add(
            "fun_term_progress",
            NotifyFacts(
                percent = progress.percent,
                amount = tuition.burned.toString(),
                total = input.annualFee,
                count = input.week,
                done = progress.finishedLessons,
                attempts = progress.totalLessons,
                slices = weekly,
                left = progress.remainingWeeks,
                leftSlices = progress.remainBeforeExam,
                tuitionReady = true,
            ),
        )

        if (today.isNotEmpty()) {
            val priced = today.map { it to yuan(InsightEngine.lessonsOf(it)) }
            val ordered = priced.sortedByDescending { it.second }
            val barCost = priced.sumOf { it.second }
            add(
                "fun_daily_bar",
                NotifyFacts(
                    count = today.size,
                    cost = barCost.toString(),
                    legs = ordered.joinToString(" / ") { (course, value) -> course.kssj + " ¥" + value },
                    tuitionReady = true,
                ),
            )
            val peak = ordered.first()
            val startMin = InsightEngine.sectionOf(peak.first.ksjc)?.let { InsightEngine.periodStart(it) }
            if (startMin != null && startMin >= 18 * 60 && barCost > 0) {
                val morning = today.filter { course ->
                    val start = InsightEngine.sectionOf(course.ksjc)?.let { InsightEngine.periodStart(it) }
                    start != null && start < 12 * 60
                }.sumOf { yuan(InsightEngine.lessonsOf(it)) }
                add(
                    "fun_peak_today",
                    NotifyFacts(
                        cost = peak.second.toString(),
                        time = peak.first.kssj,
                        course = peak.first.kcm,
                        slices = InsightEngine.lessonsOf(peak.first),
                        share = (peak.second * 100 / barCost).toString() + "%",
                        rest = morning.toString(),
                        tuitionReady = true,
                    ),
                )
            }
        }

        val early = weekCourses.filter { InsightEngine.sectionOf(it.ksjc) == 1 }
        val firstEarly = early.minByOrNull { it.skxq * 10000 + it.kssj.replace(":", "").toIntOrNull().orZero() }
        if (firstEarly != null && firstEarly.kssj.isNotBlank()) {
            val legs = early.sortedBy { it.skxq }.joinToString("、") { course ->
                "周" + InsightEngine.DAY_CN.getOrElse(course.skxq - 1) { "" } + course.kcm
            }
            add(
                "fun_early_class_tax",
                NotifyFacts(
                    time = firstEarly.kssj,
                    cost = yuan(InsightEngine.lessonsOf(firstEarly)).toString(),
                    count = early.size,
                    legs = legs,
                    tuitionReady = true,
                ),
            )
        }

        var topName = ""
        var topYuan = -1
        var topWeekCount = 0
        var topWeekSlices = 0
        var topAttempts = 0
        for ((name, items) in schedule.items().groupBy { it.kcm }) {
            if (name.isBlank()) continue
            var semesterLessons = 0
            for (item in items) {
                val weeks = WeekResolver.resolve(item).weeks.count { it in 1..maxWeek }
                semesterLessons += InsightEngine.lessonsOf(item) * weeks
            }
            val value = yuan(semesterLessons)
            if (value > topYuan) {
                val thisWeek = weekCourses.filter { it.kcm == name }
                topYuan = value
                topName = name
                topAttempts = semesterLessons
                topWeekCount = thisWeek.size
                topWeekSlices = thisWeek.sumOf { InsightEngine.lessonsOf(it) }
            }
        }
        if (topYuan > 0 && topWeekCount > 0 && topName.isNotBlank()) {
            add(
                "fun_top_course",
                NotifyFacts(
                    course = topName,
                    cost = topYuan.toString(),
                    count = topWeekCount,
                    slices = topWeekSlices,
                    attempts = topAttempts,
                    tuitionReady = true,
                ),
            )
        }

        val buildings = today.map { BuildingRegistry.match(it.jasmc) }
        if (today.size >= 2 && buildings.all { it != null }) {
            val names = buildings.map { it!!.name }.distinct()
            if (names.size == 1) {
                add(
                    "fun_same_building",
                    NotifyFacts(
                        legs = today.joinToString(" → ") { it.kssj + " " + it.jasmc },
                        count = today.size,
                        building = names.single(),
                        tuitionReady = true,
                    ),
                )
            }
        }

        val tomorrowIndex = if (input.todayIndex == 7) 1 else input.todayIndex + 1
        val tomorrow = weekCourses.filter { it.skxq == tomorrowIndex }.sortedBy { it.kssj }
        if (tomorrow.size >= 2 && tomorrow.all { BuildingRegistry.match(it.jasmc) != null }) {
            val collapsed = ArrayList<edu.swun.aci.signer.Building>()
            for (course in tomorrow) {
                val building = BuildingRegistry.match(course.jasmc) ?: continue
                if (collapsed.lastOrNull()?.name != building.name) collapsed += building
            }
            if (collapsed.size >= 2) {
                var meters = 0
                val parts = ArrayList<String>()
                for (i in 1 until collapsed.size) {
                    val hop = CampusMap.distanceMeters(
                        collapsed[i - 1].latitude,
                        collapsed[i - 1].longitude,
                        collapsed[i].latitude,
                        collapsed[i].longitude,
                    ).roundToInt()
                    meters += hop
                    parts += hop.toString()
                }
                add(
                    "fun_multi_building",
                    NotifyFacts(
                        count = collapsed.size,
                        distance = meters,
                        legs = tomorrow.joinToString(" → ") { it.kssj + " " + it.jasmc },
                        legParts = parts.joinToString(" + "),
                        tuitionReady = true,
                    ),
                )
            }
        }

        val weekend = weekCourses.filter { it.skxq == 6 || it.skxq == 7 }
        if (input.todayIndex >= 6 && weekend.isEmpty() && weekCourses.isNotEmpty()) {
            add(
                "fun_weekend_free",
                NotifyFacts(
                    count = weekCourses.size,
                    slices = weekly,
                    tuitionReady = true,
                ),
            )
        }

        val streak = input.streakCount
        if (streak != null && streak >= 10 && weekly > 0) {
            add(
                "fun_streak",
                NotifyFacts(
                    count = streak,
                    cost = (streak * per).roundToInt().toString(),
                    slices = weekly,
                    tuitionReady = true,
                ),
            )
        }
        return out
    }
}

private fun Int?.orZero(): Int = this ?: 0

/**
 * 早间待配教室。只发今天真的会用到、而且课表能对上课程名和上课时间的那几间。
 * 对不上的不编一门课进去。
 */
object RoomTodoPosts {
    fun posts(pendingRooms: List<String>, today: List<CourseScheduleItem>): List<Pair<String, NotifyFacts>> {
        for (room in pendingRooms) {
            val name = room.trim()
            if (name.isEmpty()) continue
            val course = today.firstOrNull {
                it.jasmc.trim() == name && it.kcm.isNotBlank() && it.kssj.isNotBlank()
            } ?: continue
            return listOf("advice_room_todo" to NotifyFacts(room = name, time = course.kssj, course = course.kcm))
        }
        return emptyList()
    }
}

/**
 * 三项会挡住值守的权限：通知、精确闹钟、电池优化白名单。
 * 自启动不在这三项里。三项都已允许时不发。
 */
object PermissionGap {
    fun missing(
        notificationsGranted: Boolean,
        exactAlarmGranted: Boolean,
        batteryWhitelist: Boolean,
    ): NotifyFacts? {
        val names = ArrayList<String>()
        if (!notificationsGranted) names += "通知权限"
        if (!exactAlarmGranted) names += "精确闹钟"
        if (!batteryWhitelist) names += "电池优化白名单"
        if (names.isEmpty()) return null
        return NotifyFacts(count = names.size, names = names.joinToString("、"))
    }
}

/** 早间同步能诚实填上的两条普通信息。没课的日子不发「值守已启动」。 */
object DigestPosts {
    fun guardStarted(courses: List<CourseScheduleItem>): NotifyFacts? {
        if (courses.isEmpty()) return null
        val first = courses.minBy { it.kssj }
        if (first.kcm.isBlank() || first.kssj.isBlank()) return null
        return NotifyFacts(count = courses.size, time = first.kssj, course = first.kcm)
    }

    fun scheduleSynced(week: Int, spanCount: Int, nextSync: String): NotifyFacts? {
        if (week <= 0 || nextSync.isBlank()) return null
        return NotifyFacts(note = "第 " + week + " 周", count = spanCount, time = nextSync)
    }
}
