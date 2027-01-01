package edu.swun.aci.app.ui.campus.bus

import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.bus.BusBoard
import edu.swun.aci.campus.bus.BusDayType
import edu.swun.aci.campus.bus.BusServiceState
import edu.swun.aci.campus.bus.BusSlotState
import java.time.Duration
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** 时刻表一行的语义色调；颜色由页面从 AppPalette 取，不在模型里写值。 */
enum class BusRowTone {
    NEXT,
    DEPARTED,
    UPCOMING,
}

data class BusRowCopy(
    val time: String,
    val middle: String,
    val status: String,
    val tone: BusRowTone,
)

data class BusHeroCopy(
    val stateLabel: String,
    val nextTime: String?,
    val countdown: String?,
    val caption: String?,
    val endedTitle: String?,
    val endedDetail: String?,
    val fromStation: String,
    val toStation: String,
    val fromShort: String,
    val toShort: String,
    val travelText: String?,
    val lastText: String?,
)

data class BusTomorrowCopy(
    val date: String,
    val title: String,
    val detail: String,
    val time: String,
)

data class BusEmptyCopy(
    val title: String,
    val detail: String,
)

data class BusPageModel(
    val hero: BusHeroCopy?,
    val rows: List<BusRowCopy>,
    val totalText: String,
    val dayTypeLabel: String,
    val tomorrow: BusTomorrowCopy?,
    val note: String?,
    val empty: BusEmptyCopy?,
)

/** 提示卡的动作：同步 / 去验证 / 重试。四态各有独立动作，不合并成一句「重试」。 */
enum class BusNoticeAction {
    SYNC,
    VERIFY,
    RETRY,
}

sealed class BusPageView {
    /** 有数据：Fresh 的 `staleText` 为 null；Stale 必须带「数据较旧」的标注。 */
    data class Content(
        val model: BusPageModel,
        val staleText: String?,
    ) : BusPageView()

    /** 没有可用数据：只给提示与动作，绝不带出一个编造的 board。 */
    data class Notice(
        val title: String,
        val detail: String,
        val action: BusNoticeAction,
    ) : BusPageView()
}

private val timeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val dateFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日")

/** 页面唯一的「board → 文案」入口。 */
fun busPageView(readout: Readout<BusBoard>): BusPageView = when (readout) {
    is Readout.Fresh -> BusPageView.Content(modelOf(readout.value), staleText = null)
    is Readout.Stale -> if (readout.value.slots.isEmpty()) {
        BusPageView.Notice(
            title = "数据较旧",
            detail = "上次同步未找到该方向班次，刷新后才能确认。",
            action = BusNoticeAction.SYNC,
        )
    } else {
        BusPageView.Content(
            model = modelOf(readout.value),
            staleText = "数据较旧 · ${ageText(readout.age)}",
        )
    }

    is Readout.Missing -> noticeFor(readout.reason)
    is Readout.Failed -> noticeFor(readout.reason)
}

private fun noticeFor(reason: ReadoutReason): BusPageView.Notice = when (reason) {
    ReadoutReason.NO_DATA -> BusPageView.Notice(
        title = "还没同步到校车时刻",
        detail = "同步一次后才能推算下一班；现在不会编造班次。",
        action = BusNoticeAction.SYNC,
    )

    ReadoutReason.OUT_OF_SEMESTER -> BusPageView.Notice(
        title = "不在校历范围内",
        detail = "当前日期不在校历范围内，无法读取校车时刻。",
        action = BusNoticeAction.SYNC,
    )

    ReadoutReason.SESSION -> BusPageView.Notice(
        title = "需要重新验证校园账号",
        detail = "登录状态过期后，校车时刻需要重新验证才能读取。",
        action = BusNoticeAction.VERIFY,
    )

    ReadoutReason.TRANSPORT -> BusPageView.Notice(
        title = "校车时刻获取失败",
        detail = "网络或接口没有返回，请重试。",
        action = BusNoticeAction.RETRY,
    )

    ReadoutReason.CORRUPT -> BusPageView.Notice(
        title = "校车数据不完整",
        detail = "暂不能确认班次，请重新读取。",
        action = BusNoticeAction.RETRY,
    )
}

private fun modelOf(board: BusBoard): BusPageModel {
    val empty = board.slots.isEmpty()
    return BusPageModel(
        hero = if (empty) null else heroOf(board),
        rows = board.slots.map { slot ->
            when (slot.state) {
                BusSlotState.NEXT -> BusRowCopy(
                    time = timeFormat.format(slot.time),
                    middle = board.next?.let { next ->
                        if (next.minutesLeft <= 0) "即将发车" else "还有 ${next.minutesLeft} 分钟"
                    } ?: "下一班",
                    status = "下一班",
                    tone = BusRowTone.NEXT,
                )

                BusSlotState.DEPARTED -> BusRowCopy(
                    time = timeFormat.format(slot.time),
                    middle = "已经走了",
                    status = "已发车",
                    tone = BusRowTone.DEPARTED,
                )

                BusSlotState.UPCOMING -> BusRowCopy(
                    time = timeFormat.format(slot.time),
                    middle = "预计准点",
                    status = "待发车",
                    tone = BusRowTone.UPCOMING,
                )
            }
        },
        totalText = "共 ${board.totalCount} 班 · ${board.dayType.label}",
        dayTypeLabel = board.dayType.label,
        tomorrow = board.tomorrowFirst?.let { tomorrow ->
            BusTomorrowCopy(
                date = dateFormat.format(tomorrow.date),
                title = "明日首班 · ${board.direction.fromShort} → ${board.direction.toShort}",
                detail = "还有 ${remainingText(tomorrow.minutesLeft)}",
                time = timeFormat.format(tomorrow.time),
            )
        },
        note = if (empty || board.serviceState == BusServiceState.ENDED) null else noteOf(board.dayType),
        empty = if (empty) {
            BusEmptyCopy(
                title = "今日暂无校车班次",
                detail = "可切换工作日 / 双休日查看不同班次",
            )
        } else {
            null
        },
    )
}

private fun heroOf(board: BusBoard): BusHeroCopy {
    val next = board.next
    val tomorrow = board.tomorrowFirst
    return BusHeroCopy(
        stateLabel = when (board.serviceState) {
            BusServiceState.POWERED -> "待发车"
            BusServiceState.LIVE -> "即将发车"
            BusServiceState.ENDED -> "今日已收班"
        },
        nextTime = next?.let { timeFormat.format(it.time) },
        countdown = next?.let { countdownText(it.minutesLeft) },
        caption = if (next == null) {
            null
        } else {
            "下一班 · ${board.direction.fromShort} → ${board.direction.toShort}"
        },
        endedTitle = if (next == null) "今日班次已结束" else null,
        endedDetail = if (next == null) {
            if (tomorrow == null) {
                "明日暂无班次"
            } else {
                "明日首班 ${dateFormat.format(tomorrow.date)} ${timeFormat.format(tomorrow.time)}" +
                    " · 还有 ${remainingText(tomorrow.minutesLeft)}"
            }
        } else {
            null
        },
        fromStation = board.direction.fromStation,
        toStation = board.direction.toStation,
        fromShort = board.direction.fromShort,
        toShort = board.direction.toShort,
        travelText = board.travelMinutes?.let { "约 $it 分钟车程" },
        lastText = board.lastToday?.let { "末班 ${timeFormat.format(it)}" },
    )
}

private fun noteOf(dayType: BusDayType): String = when (dayType) {
    BusDayType.WEEKDAY -> "时刻表按工作日执行 · 周末与节假日班次会减少"
    BusDayType.WEEKEND_HOLIDAY -> "时刻表按双休日 / 节假日执行 · 发车前请留意公告"
} + "\n发车时间如遇拥堵可能延后 3–5 分钟"

internal fun countdownText(minutes: Long): String = when {
    minutes <= 0 -> "即将发车"
    minutes < 60 -> "$minutes 分钟后发车"
    else -> "${remainingText(minutes)}后发车"
}

internal fun remainingText(minutes: Long): String {
    if (minutes <= 0) return "即将发车"
    val hours = minutes / 60
    val rest = minutes % 60
    return when {
        hours == 0L -> "$rest 分钟"
        rest == 0L -> "$hours 小时"
        else -> "$hours 小时 $rest 分"
    }
}

internal fun timeText(time: LocalTime): String = timeFormat.format(time)

internal fun ageText(age: Duration): String {
    val minutes = age.toMinutes()
    return when {
        minutes < 1 -> "刚刚"
        minutes < 60 -> "$minutes 分钟前"
        else -> {
            val hours = minutes / 60
            val rest = minutes % 60
            if (rest == 0L) "$hours 小时前" else "$hours 小时 $rest 分前"
        }
    }
}
