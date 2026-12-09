package edu.swun.aci.app.ui.app

import edu.swun.aci.app.probe.DutyStatusEngine
import edu.swun.aci.signer.CourseSchedulePlanner
import edu.swun.aci.signer.InsightEngine
import edu.swun.aci.signer.ServerSignStatus

/**
 * 首页 hero 该按哪条时间线走：**可签时段**（含预热准备期），不是上下课铃声（#153）。
 *
 * 旧实现只看课表节次的上下课：进入可签时段开始探测后，卡片仍长久倒数到开课时刻
 * 并写着「后到点自动签」，于是用户以为还没开始轮询；窗内失守时又会顺着找
 * 「下一节」，把上午的课跳过、改成晚课的等待文案（#149）。
 *
 * 现在四态同源（Spec #150 第 3 条 / Ticket #153）：
 *  1. 未到预热：倒计时指向轮询起点（`courseStart - beforeMinutes`），副行写预热时刻与完整窗口；
 *  2. 预热就绪（`wakeAt <= now < pollingStart`）：倒计时至正式轮询起点；
 *  3. 轮询中（`pollingStart <= now < stopAt` 且服务活着）：倒计时指向关窗；
 *  4. 窗内未值守：告警当前时段失守并挂出「立即开始值守」，绝不顺延到下一节课。
 *
 * #296 起第 3 态有两个分支：**发现进行中的活动**时，大数字改倒数活动剩余时间，胶囊显示
 * 服务端可签状态（可签 / 不在时间 / 不在范围 / 超限）；没有活动或探测失败时，退回上面的
 * 本地可签时段倒计时与「正在轮询值守」。
 */

/**
 * hero 状态胶囊的色调。
 *
 * - [LIVE]：绿，正在轮询；有活动且服务端说「可签」时也用它。
 * - [WARM]：蓝/暖，预热就绪；**#296 起也用于「服务端说现在不能签」**（不在时间 / 不在范围 / 超限）。
 * - [WARN]：红，只表示窗内失守。服务端状态**绝不能用 WARN**——首页把 WARN 当作「值守没在跑」，
 *   会把整张卡变红并挂出「立即开始值守」，而「不在时间」并不代表值守停了。
 * - [IDLE]：灰，普通等待。
 */
internal enum class HeroStatusTone { IDLE, WARM, LIVE, WARN }

/** 一条课表进度条片段的状态；与 [heroCourseSegments] 一一对应。 */
internal enum class HeroCourseSegmentState { IDLE, LIVE, DONE }

/**
 * 判定层传下来的运行时事实（不读墙钟、不碰 Android）。
 *
 * 为 null 表示「调用方没给证据」：此时按正常态投影，绝不凭空声称窗内失守。
 * 判定本身仍只在 [DutyStatusEngine] 里做一次，这里只负责把它翻成文案。
 */
data class HeroDutyRuntime(
    val live: Boolean = false,
    val polling: Boolean = false,
    val currentCourseName: String? = null,
    val lastPollAtText: String? = null,
    val lastHealthWire: String? = null,
    val signedCountInWindow: Int = 0,
    /**
     * 最近一次 `checkAllowSign` 的服务端结论（#296）。null = 还没发现活动 / 探测失败，
     * hero 必须回退本地可签时段推算，不显示空白或假状态。
     */
    val lastServerSignStatus: ServerSignStatus? = null,
    /** 当前活动剩余秒（#296，由绝对到期时刻换算）；null = 没有可展示的活动。 */
    val activityLeftSeconds: Int? = null,
)

/** 首页 hero 的投影结果。新增字段全部带默认值，旧调用点逐字兼容。 */
internal data class HeroCourseDisplay(
    val cdText: String,
    val suffix: String,
    val highlight: String? = null,
    val rest: String? = null,
    val phaseMessage: String? = null,
    /** 非空时覆盖状态胶囊文案（如「正在轮询值守」）；null 表示沿用判定层的标题。 */
    val pillText: String? = null,
    val tone: HeroStatusTone = HeroStatusTone.IDLE,
    /** 非空时 hero 卡内直接挂出这颗一键补救按钮。 */
    val actionLabel: String? = null,
    /** 非空时覆盖卡片底部那行 11.5sp 的细节（最近探测 / 健康 / 已签次数）。 */
    val detailLine: String? = null,
)

internal fun formatHeroCountdown(seconds: Int): String {
    val safe = seconds.coerceAtLeast(0)
    return "%d:%02d:%02d".format(safe / 3600, (safe % 3600) / 60, safe % 60)
}

/** 秒 -> `HH:mm`（窗口起止文案用；越界值由调用方保证不会出现）。 */
internal fun heroHhmm(seconds: Int): String {
    val safe = seconds.coerceAtLeast(0)
    return "%02d:%02d".format(safe / 3600, (safe % 3600) / 60)
}

/** 一段可签时段（课程可能在合并窗口里）。 */
internal data class HeroWindow(
    val wakeAt: Int,
    val pollingStart: Int,
    val stopAt: Int,
    val courses: List<TodayCourse>,
)

/**
 * 把今日课表摊成可签时段（按**实际重叠**合并，不用配置的合并间隔）。
 *
 * 为什么不用配置的 `mergeGapMinutes`：那是后台「进程保持值守」的口径，会把
 * 10:10 收口与 10:15 起轮的相邻两节课并成一段，首页就会在 09:50 说「正在轮询到 12:05」，
 * 与「倒计时指向 10:15」的验收直接冲突。这里只把真正重叠（连堂）的课并起来。
 */
internal fun buildHeroWindows(
    todayCourses: List<TodayCourse>,
    beforeSeconds: Int,
    afterSeconds: Int,
    wakeLeadSeconds: Int,
): List<HeroWindow> {
    data class Draft(val pollingStart: Int, var stopAt: Int, val courses: MutableList<TodayCourse>)

    val drafts = todayCourses.mapNotNull { course ->
        val start = (InsightEngine.periodStart(course.startSection) ?: return@mapNotNull null) * 60
        val end = (InsightEngine.periodEnd(course.endSection) ?: return@mapNotNull null) * 60
        Draft(
            pollingStart = (start - beforeSeconds).coerceAtLeast(0),
            stopAt = end + afterSeconds,
            courses = mutableListOf(course),
        )
    }.sortedBy { it.pollingStart }

    val merged = ArrayList<Draft>()
    for (draft in drafts) {
        val tail = merged.lastOrNull()
        if (tail != null && draft.pollingStart <= tail.stopAt) {
            if (draft.stopAt > tail.stopAt) tail.stopAt = draft.stopAt
            tail.courses.addAll(draft.courses)
        } else {
            merged.add(draft)
        }
    }
    return merged.map { draft ->
        HeroWindow(
            wakeAt = (draft.pollingStart - wakeLeadSeconds).coerceAtLeast(0),
            pollingStart = draft.pollingStart,
            stopAt = draft.stopAt,
            courses = draft.courses.toList(),
        )
    }
}

/**
 * 课表进度条：每门课一段，按**轮询起点**点亮、按**自己的收口时刻**转为已完成（#153）。
 *
 * 旧实现按上下课铃声 `periodStart` 点亮，于是 10:25 上课的课在 10:15 已经开始值守了，
 * 进度条却还是灰的，用户看到「没有在跑」。
 */
internal fun heroCourseSegments(
    todayCourses: List<TodayCourse>,
    nowSec: Int,
    dutyEnabled: Boolean,
    beforeMinutes: Int = CourseSchedulePlanner.DEFAULT_BEFORE_MINUTES,
    afterMinutes: Int = CourseSchedulePlanner.DEFAULT_AFTER_MINUTES,
): List<HeroCourseSegmentState> {
    if (!dutyEnabled) return todayCourses.map { HeroCourseSegmentState.IDLE }
    val before = beforeMinutes.coerceAtLeast(0) * 60
    val after = afterMinutes.coerceAtLeast(0) * 60
    return todayCourses.map { course ->
        val start = InsightEngine.periodStart(course.startSection)
        val end = InsightEngine.periodEnd(course.endSection)
        if (start == null || end == null) return@map HeroCourseSegmentState.IDLE
        val pollingStart = (start * 60 - before).coerceAtLeast(0)
        val stopAt = end * 60 + after
        when {
            nowSec >= stopAt -> HeroCourseSegmentState.DONE
            nowSec >= pollingStart -> HeroCourseSegmentState.LIVE
            else -> HeroCourseSegmentState.IDLE
        }
    }
}

/** 合并窗口里此刻应该展示的课程：先取真正命中的那门，空档里取还没收口的。 */
private fun activeCourseOf(window: HeroWindow, nowSec: Int): TodayCourse =
    window.courses.firstOrNull { course ->
        val start = (InsightEngine.periodStart(course.startSection) ?: 0) * 60
        val end = (InsightEngine.periodEnd(course.endSection) ?: 0) * 60
        start <= nowSec && nowSec < end
    }
        ?: window.courses.firstOrNull { course ->
            val end = (InsightEngine.periodEnd(course.endSection) ?: 0) * 60
            nowSec < end
        }
        ?: window.courses.first()

private fun sectionLabel(course: TodayCourse): String =
    "第 ${course.startSection}-${course.endSection} 节 · ${course.name}"

internal fun resolveHeroCourseDisplay(
    todayCourses: List<TodayCourse>,
    nowSec: Int,
    dutyEnabled: Boolean,
    honesty: HomeHonesty,
    beforeMinutes: Int = CourseSchedulePlanner.DEFAULT_BEFORE_MINUTES,
    afterMinutes: Int = CourseSchedulePlanner.DEFAULT_AFTER_MINUTES,
    wakeLeadMinutes: Int = CourseSchedulePlanner.DEFAULT_WAKE_LEAD_MINUTES,
    dutyRuntime: HeroDutyRuntime? = null,
): HeroCourseDisplay {
    // 关掉值守时没有「后台替你值守」这回事：仍按课表铃声说人话，不假装在轮询。
    if (!dutyEnabled) return legacyDisplay(todayCourses, nowSec, honesty)

    val windows = buildHeroWindows(
        todayCourses = todayCourses,
        beforeSeconds = beforeMinutes.coerceAtLeast(0) * 60,
        afterSeconds = afterMinutes.coerceAtLeast(0) * 60,
        wakeLeadSeconds = wakeLeadMinutes.coerceAtLeast(0) * 60,
    )
    val active = windows.firstOrNull { nowSec >= it.wakeAt && nowSec < it.stopAt }
    if (active != null) {
        val course = activeCourseOf(active, nowSec)
        val probeLine = probeDetailLine(dutyRuntime)
        // 证据缺失（null）按正常态投影；显式给了 live=false 才是「窗内失守」。
        val anomaly = dutyRuntime?.let { !it.live && !it.polling } == true
        if (anomaly) {
            return HeroCourseDisplay(
                cdText = formatHeroCountdown(active.stopAt - nowSec),
                suffix = "后关窗",
                highlight = heroHhmm(active.stopAt),
                rest = " · 当前时段未在值守 · " + sectionLabel(course),
                pillText = "值守异常未运行",
                tone = HeroStatusTone.WARN,
                actionLabel = "立即开始值守",
                detailLine = "本时段的值守没有在运行：点上面的按钮马上拉起来",
            )
        }
        // 预热就绪期：已进窗但还没到正式轮询起点。
        if (nowSec < active.pollingStart) {
            return HeroCourseDisplay(
                cdText = formatHeroCountdown(active.pollingStart - nowSec),
                suffix = "后开始轮询",
                highlight = heroHhmm(active.pollingStart),
                rest = " · 窗口预热就绪 · " + heroHhmm(active.pollingStart) + "~" +
                    heroHhmm(active.stopAt) + " · " + sectionLabel(course),
                pillText = "窗口预热就绪",
                tone = HeroStatusTone.WARM,
                detailLine = probeLine ?: "预热已就绪，正在保活等待正式轮询",
            )
        }
        val shownName = dutyRuntime?.currentCourseName?.takeIf { it.isNotBlank() } ?: course.name
        val serverStatus = dutyRuntime?.lastServerSignStatus
        val statusText = serverStatusLabel(serverStatus)
        val activityLeft = dutyRuntime?.activityLeftSeconds?.takeIf { it > 0 }
        // 有进行中的活动：大数字改倒数**活动剩余时间**，胶囊显示服务端结论（#296）。
        if (activityLeft != null) {
            return HeroCourseDisplay(
                cdText = formatHeroCountdown(activityLeft),
                suffix = "后活动结束",
                highlight = null,
                rest = " · " + sectionLabel(course).replace(course.name, shownName),
                pillText = statusText ?: "正在轮询值守",
                tone = serverStatusTone(serverStatus),
                detailLine = probeLine,
            )
        }
        // 没活动 / 没读到剩余秒：沿用本地可签时段倒计时；只有状态时胶囊如实显示状态。
        return HeroCourseDisplay(
            cdText = formatHeroCountdown(active.stopAt - nowSec),
            suffix = "后关窗",
            highlight = heroHhmm(active.stopAt),
            rest = " · " + sectionLabel(course).replace(course.name, shownName),
            pillText = statusText ?: "正在轮询值守",
            tone = serverStatusTone(serverStatus),
            detailLine = probeLine,
        )
    }

    val next = windows.filter { nowSec < it.wakeAt }.minByOrNull { it.wakeAt }
    if (next != null) {
        val course = next.courses.first()
        return HeroCourseDisplay(
            cdText = formatHeroCountdown(next.pollingStart - nowSec),
            suffix = "后开始轮询",
            highlight = heroHhmm(next.pollingStart),
            rest = " · " + heroHhmm(next.wakeAt) + " 开始预热 · " +
                heroHhmm(next.pollingStart) + "~" + heroHhmm(next.stopAt) + " · " +
                sectionLabel(course),
        )
    }
    return emptyDisplay(honesty)
}

/**
 * 服务端可签状态 -> 胶囊文案（#296）。文案映射只留在这里，不散到 Compose。
 *
 * 四种状态与票面一致：可签 / 不在时间 / 不在范围 / 超限。
 */
private fun serverStatusLabel(status: ServerSignStatus?): String? = when (status) {
    ServerSignStatus.ALLOW -> "可签"
    ServerSignStatus.NOT_IN_TIME -> "不在时间"
    ServerSignStatus.NOT_IN_SCOPE -> "不在范围"
    ServerSignStatus.LIMIT_OVER -> "超限"
    null -> null
}

/**
 * 状态胶囊的色调：可签与「没有状态」都是轮询中的绿色；服务端说不能签时用琥珀色提醒。
 *
 * 注意不能用 [HeroStatusTone.WARN]——首页把 WARN 当作「窗内失守」，会把整张卡变红
 * 并挂出「立即开始值守」，而服务端说「不在时间」并不代表值守没在跑。
 */
private fun serverStatusTone(status: ServerSignStatus?): HeroStatusTone =
    if (status == null || status == ServerSignStatus.ALLOW) HeroStatusTone.LIVE else HeroStatusTone.WARM

/** 轮询中的证据行：最近探测 / 健康 / 本节已签次数（一条事实只格式化一处）。 */
private fun probeDetailLine(runtime: HeroDutyRuntime?): String? {
    if (runtime == null) return null
    val parts = ArrayList<String>()
    runtime.lastPollAtText?.takeIf { it.isNotBlank() }?.let { parts.add("最近探测 " + it) }
    runtime.lastHealthWire?.takeIf { it.isNotBlank() }?.let { parts.add("健康 " + it) }
    DutyStatusEngine.signedCountLabel(runtime.signedCountInWindow)?.let { parts.add(it) }
    return if (parts.isEmpty()) null else parts.joinToString(" · ")
}

/** 关掉值守时的旧口径：按课表铃声倒数，说人话。 */
private fun legacyDisplay(
    todayCourses: List<TodayCourse>,
    nowSec: Int,
    honesty: HomeHonesty,
): HeroCourseDisplay {
    val ongoing = todayCourses.firstOrNull { course ->
        courseStartSec(course) <= nowSec && nowSec < courseEndSec(course)
    }
    if (ongoing != null) {
        return HeroCourseDisplay(
            cdText = formatHeroCountdown(courseEndSec(ongoing) - nowSec),
            suffix = "后下课",
            highlight = ongoing.endTime,
            rest = " 下课 · " + sectionLabel(ongoing),
        )
    }
    val next = todayCourses.firstOrNull { courseStartSec(it) > nowSec }
    if (next != null) {
        return HeroCourseDisplay(
            cdText = formatHeroCountdown(courseStartSec(next) - nowSec),
            suffix = "后上课",
            highlight = next.startTime,
            rest = " · " + sectionLabel(next),
        )
    }
    return emptyDisplay(honesty)
}

private fun emptyDisplay(honesty: HomeHonesty): HeroCourseDisplay = HeroCourseDisplay(
    cdText = "今日",
    suffix = honesty.heroSuffix ?: "的课上完了",
    phaseMessage = when (honesty.phase) {
        HomeTodayPhase.NO_CLASS_TODAY -> "今天没有课，好好休息。"
        HomeTodayPhase.HAS_CLASS -> "今天的课都上完了。"
        HomeTodayPhase.SYNCING -> "正在同步课表，稍等一下。"
        HomeTodayPhase.SYNC_FAILED -> "上次同步失败，下面的课表可能不是最新的。"
        HomeTodayPhase.NOT_SYNCED -> "还没有同步过课表，先到「我的」登录一次。"
    },
)

private fun courseStartSec(course: TodayCourse): Int =
    (InsightEngine.periodStart(course.startSection) ?: 0) * 60

private fun courseEndSec(course: TodayCourse): Int =
    (InsightEngine.periodEnd(course.endSection) ?: 0) * 60
