package edu.swun.aci.app.ui.campus.rooms

import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.requireMatchingScope
import edu.swun.aci.campus.rooms.EmptyRoomBoard
import edu.swun.aci.campus.rooms.EmptyRoomBuilding
import edu.swun.aci.campus.rooms.EmptyRoomQuery
import edu.swun.aci.campus.rooms.SlotRange
import java.time.Duration
import java.time.LocalTime

/** 空教室页可执行的下一动作。文案与动作必须成对出现，不能只改字不改行为。 */
enum class RoomsAction {
    NONE,
    NEXT_SLOT,
    RELOAD,
    REFRESH,
    VERIFY,
    RETRY,
}

/**
 * 页面要画的东西。页面只按这里的结果渲染，不再自己判断「有没有数据 / 新不新」。
 */
sealed interface EmptyRoomsView {

    /** 骨架屏阶段：切换校区 / 日期 / 节次时先看到它。 */
    data object Loading : EmptyRoomsView

    /** 有数据。过期数据会带 [staleNote] 与 [refreshLabel]。 */
    data class Content(
        val total: Int,
        val buildings: List<EmptyRoomBuilding>,
        val staleNote: String?,
        val refreshLabel: String?,
    ) : EmptyRoomsView

    /** 数据确实是空的：当前节次没有空闲教室。 */
    data class Empty(
        val title: String,
        val message: String,
        val actionLabel: String,
        val action: RoomsAction,
    ) : EmptyRoomsView

    /** 没同步 / 会话失效 / 读取失败：必须与「空列表」区分开。 */
    data class Notice(
        val title: String,
        val message: String,
        val actionLabel: String,
        val action: RoomsAction,
    ) : EmptyRoomsView
}

/**
 * `Readout` → 文案与动作的唯一映射。
 *
 * 四态互不冒充：`Missing` 不是空列表，`Stale` 不是 `Fresh`。把任一映射改错，
 * `EmptyRoomsPresentationTest` 会直接变红。
 */
object EmptyRoomsPresentation {

    fun present(readout: Readout<EmptyRoomBoard>, query: EmptyRoomQuery): EmptyRoomsView =
        when (val matched = readout.requireMatchingScope { it.matches(query) }) {
            is Readout.Fresh -> content(matched.value, staleNote = null)
            is Readout.Stale -> stale(matched.value, matched.age)
            is Readout.Missing -> when (matched.reason) {
                ReadoutReason.NO_DATA -> EmptyRoomsView.Notice(
                    title = "还没同步",
                    message = "空闲教室还没同步过，先同步一次。",
                    actionLabel = "重新同步",
                    action = RoomsAction.RELOAD,
                )
                ReadoutReason.OUT_OF_SEMESTER -> EmptyRoomsView.Notice(
                    title = "不在校历范围内",
                    message = "所选日期不在本学期校历内。",
                    actionLabel = "重新同步",
                    action = RoomsAction.RELOAD,
                )
                ReadoutReason.SESSION -> verifyNotice()
                ReadoutReason.TRANSPORT -> retryNotice()
                ReadoutReason.CORRUPT -> EmptyRoomsView.Notice(
                    title = "本地数据损坏",
                    message = "本地缓存读不出来，重新同步一次会覆盖它。",
                    actionLabel = "重新同步",
                    action = RoomsAction.RELOAD,
                )
            }
            is Readout.Failed -> when (matched.reason) {
                ReadoutReason.SESSION -> verifyNotice()
                ReadoutReason.CORRUPT -> EmptyRoomsView.Notice(
                    title = "空教室数据不完整",
                    message = "暂时无法确认哪些教室空闲，请重新读取。",
                    actionLabel = "重试",
                    action = RoomsAction.RETRY,
                )
                else -> retryNotice()
            }
        }

    private fun stale(board: EmptyRoomBoard, age: Duration): EmptyRoomsView =
        if (board.isEmpty) {
            // 过期且为空：不能顺着说「当前没有空闲教室」——那是把旧数据当结论。
            EmptyRoomsView.Notice(
                title = "数据较旧",
                message = "上次同步没有可用的空闲教室，刷新一次再确认。",
                actionLabel = "刷新",
                action = RoomsAction.REFRESH,
            )
        } else {
            content(board, staleNote = staleNote(age))
        }

    private fun content(board: EmptyRoomBoard, staleNote: String?): EmptyRoomsView =
        if (board.isEmpty) {
            EmptyRoomsView.Empty(
                title = "当前节次暂无空闲教室",
                message = "这个时段教室大多在上课，换个节次看看",
                actionLabel = "查看下一节",
                action = RoomsAction.NEXT_SLOT,
            )
        } else {
            EmptyRoomsView.Content(
                total = board.roomCount,
                buildings = board.buildings,
                staleNote = staleNote,
                refreshLabel = if (staleNote != null) "刷新" else null,
            )
        }

    private fun verifyNotice() = EmptyRoomsView.Notice(
        title = "需要重新验证校园账号",
        message = "登录状态过期后，空闲教室需要重新验证才能读取。",
        actionLabel = "一键验证",
        action = RoomsAction.VERIFY,
    )

    private fun retryNotice() = EmptyRoomsView.Notice(
        title = "读取失败",
        message = "没能连上教务系统，检查网络后重试。",
        actionLabel = "重试",
        action = RoomsAction.RETRY,
    )

    /** 「数据较旧 · 12 分钟前同步」：只说已过去多久，不猜具体同步时刻。 */
    fun staleNote(age: Duration): String {
        val minutes = age.toMinutes()
        val ago = when {
            minutes < 1 -> "刚刚"
            minutes < 60 -> "$minutes 分钟前"
            else -> "${minutes / 60} 小时前"
        }
        return "数据较旧 · $ago 同步"
    }
}

/**
 * 「按楼栋直达」卡片（`BuildingTile`）的纯展示规则：标题字号阶梯、楼层辅助文案、空余度比例。
 *
 * 页面只按这里的结果渲染，不在 Composable 里做长度判断，方便单测覆盖边界。
 */
object BuildingTilePresentation {

    /** 标题单行自适应字号：短名 17sp，超过 5 / 7 / 9 字符逐级缩小，长楼栋代码不挤星标。 */
    fun titleFontSizeSp(name: String): Float = when (name.length) {
        0 -> 17f
        in 1..5 -> 17f
        in 6..7 -> 15f
        in 8..9 -> 13f
        else -> 11.5f
    }

    /** 楼层数辅助文案：仅 1 层或 0 层不占位，返回 null。 */
    fun floorsLabel(floorCount: Int): String? =
        if (floorCount > 1) "$floorCount 层" else null

    /** 空余度微进度条比例：按当前页面最大楼栋空余数归一化，结果落在 0f..1f。 */
    fun emptyRatio(roomCount: Int, maxRoomCount: Int): Float {
        if (maxRoomCount <= 0 || roomCount <= 0) return 0f
        return (roomCount.toFloat() / maxRoomCount.toFloat()).coerceIn(0f, 1f)
    }
}

/** 筛选区的一格：半天段或两节联排。 */
data class SlotChoice(
    val label: String,
    val range: SlotRange,
    val isBand: Boolean,
    val index: Int = 0,
)

/**
 * 筛选区的固定排布：三行 × 三格 = 三个半天 + 六个两节联排。
 *
 * 行内用等分权重渲染，360dp 下不折行、不横向滚动；这里只提供数据，不画界面。
 */
object EmptyRoomsFilters {

    val rows: List<List<SlotChoice>> = listOf(
        row(band = 0),
        row(band = 1),
        row(band = 2),
    )

    /** 默认高亮的联排下标（0–5），按传入时间推算。 */
    fun currentPairIndex(time: LocalTime): Int =
        SlotRange.pairs.indexOf(SlotRange.currentPairAt(time))

    private fun row(band: Int): List<SlotChoice> {
        val pairStart = band * 2
        return listOf(
            SlotChoice(halfDayLabel(band), SlotRange.halfDays[band], isBand = true, index = band),
            SlotChoice(pairLabel(SlotRange.pairs[pairStart]), SlotRange.pairs[pairStart], isBand = false, index = pairStart),
            SlotChoice(
                pairLabel(SlotRange.pairs[pairStart + 1]),
                SlotRange.pairs[pairStart + 1],
                isBand = false,
                index = pairStart + 1,
            ),
        )
    }

    private fun halfDayLabel(band: Int): String = when (band) {
        0 -> "上午 1–4 节"
        1 -> "下午 5–8 节"
        else -> "晚上 9–12 节"
    }

    private fun pairLabel(range: SlotRange): String = "${range.first}–${range.last} 节"
}

/** 摘要行：`今天 · 1–2 节` / `明天 · 下午 5–8 节`。 */
object EmptyRoomsSummary {

    fun title(dayOffset: Int, slot: SlotRange): String =
        dayLabel(dayOffset) + " · " + slotLabel(slot)

    private fun dayLabel(dayOffset: Int): String = when (dayOffset) {
        0 -> "今天"
        1 -> "明天"
        else -> "${dayOffset} 天后"
    }

    /** 时段短标签：`9–10 节` / `上午 1–4 节`，筛选药丸与摘要共用。 */
    fun slotLabel(slot: SlotRange): String = when (slot) {
        SlotRange.halfDays[0] -> "上午 1–4 节"
        SlotRange.halfDays[1] -> "下午 5–8 节"
        SlotRange.halfDays[2] -> "晚上 9–12 节"
        else -> if (slot.count == 2 && slot.first % 2 == 1) {
            "${slot.first}–${slot.last} 节"
        } else {
            "第 ${slot.first}–${slot.last} 节"
        }
    }
}
