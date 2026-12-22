package edu.swun.aci.clockin.home

import edu.swun.aci.clockin.LateCheckInCopy
import edu.swun.aci.clockin.LateCheckInSchedule
import java.time.format.DateTimeFormatter

/**
 * 首页「今日双值守」看板的纯投影（#356，Module 4）。
 *
 * 输入是中性事实，输出是两半卡、告警行、空态与固定尺寸。它不读墙钟、不碰 I/O、
 * 不 import `:app`。三条诚实性规则收在这里：
 *  1. 两半互相独立 —— 课堂阻塞不改晚打卡，晚打卡需验证不改课堂；
 *  2. 只有课表已知才说「今天无课」，否则「同步未知」；
 *  3. 晚打卡未核验一律「需验证」，不得写成「已打卡」。
 */
object HomeDutyBoard {

    const val ACTION_CLASSROOM_FIX = "classroom.fix"
    const val ACTION_CLASSROOM_TOGGLE = "classroom.toggle"
    const val ACTION_CLOCK_IN_FIX = "clockIn.fix"
    const val ACTION_CLOCK_IN_VERIFY = "clockIn.verify"
    const val ACTION_CLOCK_IN_RETRY = "clockIn.retry"
    const val ACTION_CLOCK_IN_TOGGLE = "clockIn.toggle"

    /** 固定尺寸：正常 / 异常 / 空态共用同一份，切换时页面不跳。 */
    val LAYOUT = HomeDutyLayout(
        halfCardHeightDp = 148,
        bottomLineHeightDp = 18,
        dockHeightDp = 64,
    )

    private val HHMM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    fun project(input: HomeDutyFacts): HomeDutyProjection {
        val classroom = classroomCard(input.classroom)
        val clockIn = clockInCard(input.clockIn, input.now)
        // 排序、去重与「共 N 项」的唯一来源是 HomeWarningProjector（`:app`）。
        // 看板只按已经排好的顺序取前两条，不再另写一套排序，避免两处结论漂移。
        val (alerts, overflow) = visibleAlerts(input.alerts)
        val emptyState = when {
            input.todayCourses.isNotEmpty() -> null
            input.classroom.coursesKnown -> HomeEmptyState.NO_CLASS
            else -> HomeEmptyState.SYNC_UNKNOWN
        }
        return HomeDutyProjection(
            classroom = classroom,
            clockIn = clockIn,
            alerts = alerts,
            alertOverflow = overflow,
            emptyState = emptyState,
            layout = LAYOUT,
        )
    }

    /**
     * 告警只取已排序结果的前两条；其余用「共 N 项」计数，**不静默丢弃**。
     *
     * 输入顺序就是优先级（硬故障在前、同 id 已去重），由 `HomeWarningProjector` 保证；
     * 这里再排一次会让两处排序在改规则时悄悄分叉。
     */
    private fun visibleAlerts(facts: List<HomeAlertFact>): Pair<List<HomeAlertRow>, Int> {
        val visible = facts.take(MAX_VISIBLE_ALERTS).map {
            HomeAlertRow(
                id = it.id,
                severity = it.severity,
                title = it.title,
                detail = it.detail,
                actionId = it.actionId,
            )
        }
        return visible to (facts.size - visible.size)
    }

    private fun classroomCard(facts: ClassroomDutyFacts): DutyHalfCard {
        // 没签上永远压过开关状态：异常必须被看见。
        if (facts.status == ClassroomStatus.BLOCKED) {
            val course = facts.courseName?.takeIf { it.isNotBlank() } ?: "课堂"
            return card(
                id = "classroom",
                title = "课堂签到",
                status = "没签上",
                bottom = "$course · 去处理",
                tone = DutyTone.BAD,
                enabled = facts.enabled,
                actionId = ACTION_CLASSROOM_FIX,
            )
        }
        if (!facts.enabled || facts.status == ClassroomStatus.OFF) {
            return card(
                id = "classroom",
                title = "课堂签到",
                status = "值守已关闭",
                bottom = "开启后自动签到",
                tone = DutyTone.IDLE,
                enabled = facts.enabled,
                actionId = ACTION_CLASSROOM_TOGGLE,
            )
        }
        return when (facts.status) {
            ClassroomStatus.SYNCING -> card(
                "classroom", "课堂签到", "同步中", "正在同步课表",
                DutyTone.NORMAL, facts.enabled, null,
            )
            ClassroomStatus.WAITING -> card(
                "classroom", "课堂签到", "值守中",
                facts.nextCourseAt?.let { "下一节 " + it.format(HHMM) } ?: "等待签到时间",
                DutyTone.NORMAL, facts.enabled, null,
            )
            ClassroomStatus.WARMING -> card(
                "classroom", "课堂签到", "准备中", "马上开始自动签到",
                DutyTone.NORMAL, facts.enabled, null,
            )
            ClassroomStatus.POLLING -> card(
                "classroom", "课堂签到", "值守中",
                pollingBottom(facts),
                DutyTone.NORMAL, facts.enabled, null,
            )
            // NO_CLASS 只在课表已知时说；未知一律退回 SYNC_UNKNOWN。
            ClassroomStatus.NO_CLASS -> if (facts.coursesKnown) {
                card(
                    "classroom", "课堂签到", "今天无课", "今天课表为空",
                    DutyTone.NORMAL, facts.enabled, null,
                )
            } else {
                syncUnknownCard(facts)
            }
            ClassroomStatus.DONE -> card(
                "classroom", "课堂签到", "已完成",
                if (facts.totalCount > 0) "已签 ${facts.signedCount}/${facts.totalCount} 节" else "今天的课都签完了",
                DutyTone.NORMAL, facts.enabled, null,
            )
            ClassroomStatus.SYNC_UNKNOWN -> syncUnknownCard(facts)
            // BLOCKED / OFF 已在上面处理，这里只为编译期穷尽。
            ClassroomStatus.BLOCKED, ClassroomStatus.OFF -> syncUnknownCard(facts)
        }
    }

    private fun syncUnknownCard(facts: ClassroomDutyFacts) = card(
        "classroom", "课堂签到", "同步未知", "课表还没同步",
        DutyTone.NORMAL, facts.enabled, null,
    )

    private fun pollingBottom(facts: ClassroomDutyFacts): String = when {
        facts.signedInWindow > 0 -> "本节已签 ${facts.signedInWindow} 次"
        else -> "正在自动签到"
    }

    private fun clockInCard(facts: ClockInFacts, now: java.time.LocalDateTime): DutyHalfCard {
        // 需验证是异常，开关关着也必须让人看见。
        if (facts.status == ClockInStatus.VERIFY_REQUIRED) {
            return card(
                id = "clockIn",
                title = "晚打卡",
                status = "需验证",
                bottom = facts.detail?.takeIf { it.isNotBlank() } ?: "登录过期 · 去验证",
                tone = DutyTone.WARN,
                enabled = facts.enabled,
                actionId = ACTION_CLOCK_IN_VERIFY,
            )
        }
        // 今天已核验完成（含关闭自动值守时的手动打卡 / 官方入口打卡）：直接显示「已打卡」，开关态原样保留。
        if (facts.status == ClockInStatus.DONE) {
            return card(
                id = "clockIn",
                title = "晚打卡",
                status = ClockInStatusMapper.label(ClockInStatus.DONE),
                bottom = facts.doneAt?.let { it.format(HHMM) + " · 已核对" } ?: "记录已核对",
                tone = DutyTone.NORMAL,
                enabled = facts.enabled,
                actionId = null,
            )
        }
        if (!facts.enabled) {
            // 关闭不等于「时段不存在」：右侧仍要告诉用户今天几点到几点可以手动打。
            return card(
                id = "clockIn",
                title = "晚打卡",
                status = "已关闭",
                bottom = facts.windowText()?.let { it + " 可手动打卡" }
                    ?: LateCheckInCopy.noWindow(enabled = false, now = now).bottom,
                tone = DutyTone.IDLE,
                enabled = false,
                actionId = null,
            )
        }
        return when (facts.status) {
            ClockInStatus.NOT_YET -> {
                val windowText = facts.windowText()
                when {
                    windowText != null -> card(
                        "clockIn", "晚打卡", ClockInStatusMapper.label(ClockInStatus.NOT_YET),
                        "$windowText 可打卡",
                        DutyTone.NORMAL, facts.enabled, null,
                    )
                    facts.pollingActive -> card(
                        "clockIn", "晚打卡", "正在检查",
                        "正在自动打卡…",
                        DutyTone.NORMAL, facts.enabled, null,
                    )
                    !LateCheckInSchedule.isBeforeFixedStart(now.toLocalTime()) -> {
                        val copy = LateCheckInCopy.noWindow(enabled = true, now = now)
                        card(
                            "clockIn", "晚打卡", copy.title,
                            copy.subtitle,
                            DutyTone.NORMAL, facts.enabled, null,
                        )
                    }
                    else -> card(
                        "clockIn", "晚打卡", ClockInStatusMapper.label(ClockInStatus.NOT_YET),
                        LateCheckInCopy.noWindow(enabled = true, now = now).bottom,
                        DutyTone.NORMAL, facts.enabled, null,
                    )
                }
            }
            ClockInStatus.READY -> card(
                "clockIn", "晚打卡", ClockInStatusMapper.label(ClockInStatus.READY),
                // 轮询中复用「可打卡」档：只换底行，不新增状态色。
                if (facts.pollingActive) "正在自动打卡…" else (
                    facts.remaining?.let { "还剩 " + it.toMinutes() + " 分钟" }
                        ?: facts.windowText()?.let { "今晚 " + it }
                        ?: "现在可以打卡"
                    ),
                DutyTone.NORMAL, facts.enabled, null,
            )
            ClockInStatus.DONE -> card(
                "clockIn", "晚打卡", ClockInStatusMapper.label(ClockInStatus.DONE),
                facts.doneAt?.let { it.format(HHMM) + " · 已核对" } ?: "记录已核对",
                DutyTone.NORMAL, facts.enabled, null,
            )
            ClockInStatus.CLOSED -> card(
                "clockIn", "晚打卡", ClockInStatusMapper.label(ClockInStatus.CLOSED),
                facts.windowText()?.let { it + " 已结束" } ?: "今天已过时段",
                DutyTone.NORMAL, facts.enabled, null,
            )
            ClockInStatus.VERIFY_REQUIRED -> card(
                "clockIn", "晚打卡", ClockInStatusMapper.label(ClockInStatus.VERIFY_REQUIRED),
                "登录过期 · 去验证",
                DutyTone.WARN, facts.enabled, ACTION_CLOCK_IN_VERIFY,
            )
        }
    }

    private fun ClockInFacts.windowText(): String? {
        val start = windowStart ?: return null
        val end = windowEnd ?: return null
        return start.format(HHMM) + "–" + end.format(HHMM)
    }

    private fun card(
        id: String,
        title: String,
        status: String,
        bottom: String,
        tone: DutyTone,
        enabled: Boolean,
        actionId: String?,
    ) = DutyHalfCard(
        id = id,
        title = title,
        statusLabel = status,
        bottomLine = bottom,
        tone = tone,
        enabled = enabled,
        actionId = actionId,
        heightDp = LAYOUT.halfCardHeightDp,
    )

    private const val MAX_VISIBLE_ALERTS = 2
}
