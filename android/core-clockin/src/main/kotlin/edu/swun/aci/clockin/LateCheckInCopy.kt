package edu.swun.aci.clockin

import java.time.LocalDateTime

/** 「今天还没有拿到时段」这组文案的单一投影。 */
data class NoWindowCopy(
    val title: String,
    val subtitle: String,
    val detail: String,
    /** 首页半卡底行（一句话、能放下一行）。 */
    val bottom: String,
    /** 详情弹层的主操作：21:30 前为 null，之后可重试。 */
    val actionLabel: String?,
)

/**
 * 首页半卡与详情弹层共用的结论词（ADR-0018）。
 *
 * 21:30 前开启值守且当天尚未拿到时段：两边都说「未到时段 · 21:30 自动开始」；
 * 21:30 后（或开关关闭）：两边都如实说「时段未取到」，不再一处说「今晚时段还没公布」、
 * 另一处说「时段未取到」互相打架。
 */
object LateCheckInCopy {

    const val WINDOW_MISSING: String = "时段未取到"
    const val WINDOW_NOT_YET: String = "未到时段"
    const val RETRY: String = "点一下重试"

    /** 21:30 前开启值守时展示的自动开始文案。 */
    fun waitingStartText(): String = LateCheckInSchedule.fixedStartText() + " 自动开始"

    fun noWindow(enabled: Boolean, now: LocalDateTime): NoWindowCopy =
        if (enabled && LateCheckInSchedule.isBeforeFixedStart(now.toLocalTime())) {
            NoWindowCopy(
                title = WINDOW_NOT_YET,
                subtitle = waitingStartText(),
                detail = "今晚 " + LateCheckInSchedule.fixedStartText() + " 自动开始打卡",
                bottom = waitingStartText(),
                actionLabel = null,
            )
        } else {
            NoWindowCopy(
                title = WINDOW_MISSING,
                subtitle = RETRY,
                detail = "还没有拿到今天的晚打卡时段",
                bottom = WINDOW_MISSING,
                actionLabel = "重试",
            )
        }

    fun autoDutyHint(): String =
        "开启后每天 " + LateCheckInSchedule.fixedStartText() + " 自动开始打卡；关闭只保留手动入口"

    fun exactAlarmHint(): String =
        "已排定但未授精确闹钟权限，" + LateCheckInSchedule.fixedStartText() +
            " 自动开始可能延迟；请到系统设置允许精确闹钟"
}
