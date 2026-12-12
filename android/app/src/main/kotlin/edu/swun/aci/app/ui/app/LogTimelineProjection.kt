package edu.swun.aci.app.ui.app

import edu.swun.aci.signer.DailyEvent
import edu.swun.aci.signer.DailyEventFold
import edu.swun.aci.signer.RecentRunLog
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.RunLogEntry
import edu.swun.aci.signer.SignRecord
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 三页壳「我的 -> 记录日志」的**双源投影**（#155 / Spec #150 第 6 条）。
 *
 * 这一层只做三件事：排序、组行、脱敏。为什么必须收进纯函数：
 *
 *  1. **两本账的口径不一样** —— 后台轨迹（[RunLogEntry]）是「一条一句、最新的在末尾」，
 *     而当日记录（[SignRecord] / [DailyEvent]）是「按时刻升序」。谁倒序、谁正序如果写在
 *     Composable 的 forEach 里，只能靠真机肉眼判断；写成纯函数就能在 JVM 上钉死。
 *  2. **脱敏必须是出口性质**，不是「上游记得擦」。这些行有的来自服务端原文摘要，
 *     有的来自用户填的教室名，任何一条漏过 [RedactedSummary.scrub] 就等于把学号 /
 *     姓名 / 口令种子 / 会话凭据摆到普通用户眼前。这里对**每一行**在**离开投影时**再擦一遍。
 *  3. 空状态要有可执行的说法：空列表画成一片空白，用户无法区分「今天没跑」与「界面坏了」。
 *
 * 与 [edu.swun.aci.app.ui.formatSignRecordLine] / [edu.swun.aci.app.ui.formatDailyEventLine]
 * 的关系：那两个函数服务于「今日控制」的调试面板，用系统默认时区；本文件用**注入的时区**，
 * 这样跨时区单测可复现。两者都过同一份 [RedactedSummary]。
 */
data class LogTimelineLine(val text: String)

/** 一屏要渲染的全部内容。四个列表各有明确的空态文案，界面不再自己拼。 */
data class LogTimelineProjection(
    val date: LocalDate,
    val traceLines: List<LogTimelineLine>,
    val signedLines: List<LogTimelineLine>,
    val eventLines: List<LogTimelineLine>,
    val traceEmptyHint: String,
    val dailyEmptyHint: String,
) {
    /** 三块全空才算「这一天什么都没发生」；只有轨迹空不算。 */
    val isEmpty: Boolean
        get() = traceLines.isEmpty() && signedLines.isEmpty() && eventLines.isEmpty()
}

/**
 * 把两本账拼成一屏。
 *
 * 轨迹**最新的在最上面**：排查时第一眼要看的永远是「刚才那一轮」，而不是三小时前那次。
 * 当日记录与事件按时刻**升序**：同一天里「先发生什么」才是事件列表要回答的问题。
 */
fun buildLogTimeline(
    entries: List<RunLogEntry>,
    date: LocalDate,
    records: List<SignRecord>,
    events: List<DailyEvent>,
    zone: ZoneId,
    today: LocalDate? = null,
): LogTimelineProjection {
    // 轨迹条目按**所属日期**过滤（#150 A2）：翻到前一天时不该展示今天的最新 30 条。
    // 升级前的存量没有日期：只在看今天（或调用方没给 today）时才纳入，绝不冒充其它日期。
    val sameDay = entries.filter { entry ->
        entry.date?.let { it == date.toString() } ?: (today == null || date == today)
    }
    val trace = sameDay.asReversed().map { entry ->
        // RecentRunLog.render 已过一遍脱敏，这里再过一遍：出口不能假设上游干净。
        LogTimelineLine(RedactedSummary.scrub(RecentRunLog.render(entry)))
    }
    val signed = records.sortedBy { it.signedAtEpochMillis }.map { record ->
        LogTimelineLine(
            RedactedSummary.scrub(
                record.courseName + " · " + record.signType + " · 教室 " + record.roomName +
                    " · " + clockOf(record.signedAtEpochMillis, zone),
            ),
        )
    }
    // 事件列走共享折叠口（#23）：同一原因的重复诊断行合并计数，结论类逐条保留，
    // 内部拼数据过程行直接丢弃。折叠只做展示变换，落盘格式、排序与条数上限不变。
    val eventLines = DailyEventFold.fold(events.sortedBy { it.atEpochMillis }).map { event ->
        LogTimelineLine(
            RedactedSummary.scrub(
                clockOf(event.atEpochMillis, zone) + " [" + event.kind + "] " + event.detail,
            ),
        )
    }
    return LogTimelineProjection(
        date = date,
        traceLines = trace,
        signedLines = signed,
        eventLines = eventLines,
        traceEmptyHint = "还没有后台唤醒记录。值守排上闹钟并跑过一轮之后，" +
            "闹钟触发、服务拉起或被系统拦截、进窗收口与每轮探测都会出现在这里。",
        dailyEmptyHint = "这一天还没有已签记录或诊断事件。可以先回看前一天，" +
            "或跑一次值守再回来刷新。",
    )
}

private val LOG_CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

private fun clockOf(epochMillis: Long, zone: ZoneId): String =
    Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalTime().format(LOG_CLOCK)

/**
 * 「记录日志」页的**唯一刷新状态**。
 *
 * 为什么要一个显式的 (日期, 版本) 而不是散在界面里的几个 mutableState：
 * 一次刷新要同时重读**两个来源**（运行轨迹 + 当日记录/事件）。如果两个来源各自读一次、
 * 各自 set 一次，就会出现「轨迹已经是新日期、记录还是旧日期」的中间态；而翻页时若只改日期
 * 不改版本，晚到的旧日期结果会把新页面覆盖掉（[LogPageState.loadRequest] 就是判据）。
 */
data class LogPageState(
    val selectedDate: LocalDate,
    val revision: Long = 0L,
) {
    /** 一次读盘请求的身份：日期 + 版本。两个来源共用一个 key。 */
    val loadRequest: LogPageLoadRequest get() = LogPageLoadRequest(selectedDate, revision)

    /** 打开 / 手动刷新：日期不动，版本 +1 强制重读。 */
    fun refresh(): LogPageState = copy(revision = revision + 1)

    fun previousDay(): LogPageState = show(selectedDate.minusDays(1))

    fun nextDay(): LogPageState = show(selectedDate.plusDays(1))

    /** 切到指定日期；同样是一次重读，所以版本必须跟着变。 */
    fun show(date: LocalDate): LogPageState = copy(selectedDate = date, revision = revision + 1)

    /** 回到今天。当天再点一次仍然是一次重读（用户就是想看最新记录）。 */
    fun today(today: LocalDate): LogPageState = show(today)
}

/** 一次读盘请求的不可变身份。两个来源与界面判定都用它比对，避免读到一半的旧结果。 */
data class LogPageLoadRequest(val date: LocalDate, val revision: Long)
