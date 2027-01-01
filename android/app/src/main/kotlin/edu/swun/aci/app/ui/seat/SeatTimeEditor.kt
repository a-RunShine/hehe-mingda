package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import edu.swun.aci.seat.MinuteRange
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.motion.ReflowSlot
import edu.swun.aci.app.ui.app.SubNote
import edu.swun.aci.seat.SeatAreas
import edu.swun.aci.seat.SeatRules

/** Uncommitted input. A sheet never mutates its caller until Apply. */
internal data class SeatTimeDraft(
    val useNow: Boolean,
    val autoEnd: Boolean,
    val startMinute: Int,
    val endMinute: Int,
    val areaIds: Set<String>,
) {
    private val allAreas: Set<String> get() = SeatAreas.ALL.map { it.id }.toSet()
    fun start(now: Int): Int = if (useNow) earliest(now) else startMinute
    fun valid(now: Int): Boolean = start(now) >= now && endMinute > start(now) &&
        (!useNow || FinderWindow.defaultEnd(now) != null)
    fun selectNow(now: Int) = copy(useNow = true, autoEnd = true,
        endMinute = FinderWindow.defaultEnd(now) ?: SeatRules.DEFAULT_CLOSE_MINUTE)
    fun selectCustom(now: Int) = copy(useNow = false, autoEnd = false, startMinute = earliest(now))
    fun selectAll() = copy(areaIds = allAreas)
    fun toggle(area: String) = copy(areaIds = when {
        areaIds == allAreas -> setOf(area)
        area !in areaIds -> areaIds + area
        areaIds.size > 1 -> areaIds - area
        else -> areaIds
    })
    private fun earliest(now: Int): Int =
        ((now + SeatRules.SLOT_MINUTES - 1) / SeatRules.SLOT_MINUTES * SeatRules.SLOT_MINUTES)
            .coerceIn(SeatRules.DEFAULT_OPEN_MINUTE, SeatRules.DEFAULT_CLOSE_MINUTE - SeatRules.SLOT_MINUTES)
}

/** A user selects one half-hour tile, then a second to link the interval. The original
 * draft is untouched until the existing Apply gate accepts it. */
internal object SeatLinkedSlots {
    fun starts(now: Int, windows: List<MinuteRange>?): List<Int> {
        val step = SeatRules.SLOT_MINUTES
        val first = maxOf(SeatRules.DEFAULT_OPEN_MINUTE, ((now + step - 1) / step) * step)
        return (first until SeatRules.DEFAULT_CLOSE_MINUTE step step).filter { slot ->
            windows == null || windows.any { slot >= it.startMinute && slot + step <= it.endMinute }
        }
    }
    fun select(first: Int, second: Int, allowed: List<Int>): MinuteRange? {
        val step = SeatRules.SLOT_MINUTES
        val from = minOf(first, second)
        val last = maxOf(first, second)
        if ((from..last step step).any { it !in allowed }) return null
        return MinuteRange(from, last + step)
    }
}

@Composable
internal fun SeatTimeEditor(draft: SeatTimeDraft, now: Int, allowNow: Boolean = true,
    multiMode: Boolean = false, freeWindows: List<MinuteRange>? = null, conflict: Boolean = false,
    onChange: (SeatTimeDraft) -> Unit) {
    val today = draft.areaIds.isNotEmpty()
    var showCustomAreas by remember { mutableStateOf(today && draft.areaIds.size < SeatAreas.ALL.size) }
    var fineAdjust by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (today && allowNow && !multiMode) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FinderPill("从现在开始", draft.useNow) { onChange(draft.selectNow(now)) }
            FinderPill("自定时段", !draft.useNow) { onChange(draft.selectCustom(now)) }
        }
        LinkedTimeGrid(draft, now, freeWindows, onChange)
        if (conflict) Text("与已有预约重叠", color = AppColors.WarnInk, fontSize = 13.sp)
        FinderLink(if (fineAdjust) "收起精确调整" else "精确调整") { fineAdjust = !fineAdjust }
        ReflowSlot(visible = fineAdjust, modifier = Modifier.fillMaxWidth()) {
            Column {
                if (multiMode) GapTimeChooser(draft, now, freeWindows, onChange)
                else {
                    ReflowSlot(visible = !draft.useNow, modifier = Modifier.fillMaxWidth()) {
                        FinderTime("从", draft.startMinute, SeatRules.DEFAULT_OPEN_MINUTE, draft.endMinute - SeatRules.SLOT_MINUTES) {
                            onChange(draft.copy(startMinute = it))
                        }
                    }
                    FinderTime("到", draft.endMinute, draft.start(now) + SeatRules.SLOT_MINUTES, SeatRules.DEFAULT_CLOSE_MINUTE) {
                        onChange(draft.copy(endMinute = it, autoEnd = false))
                    }
                }
            }
        }
        if (today) {
            Text("查询范围", color = AppColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FinderPill("全部五区", !showCustomAreas) {
                    showCustomAreas = false
                    onChange(draft.selectAll())
                }
                FinderPill("自选区域", showCustomAreas) { showCustomAreas = true }
            }
            ReflowSlot(visible = showCustomAreas, modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SeatAreas.ALL.chunked(2).forEach { pair ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            pair.forEach { area -> FinderPill(area.shortName, area.id in draft.areaIds) {
                                onChange(draft.toggle(area.id))
                            } }
                        }
                    }
                }
            }
            if (!draft.valid(now)) SubNote("请选择尚未开始、长度至少半小时的学习时段。")
        }

    }
}

@Composable
private fun LinkedTimeGrid(draft: SeatTimeDraft, now: Int, windows: List<MinuteRange>?,
    onChange: (SeatTimeDraft) -> Unit) {
    val step = SeatRules.SLOT_MINUTES
    val allowed = SeatLinkedSlots.starts(now, windows)
    var anchor by remember(windows, now / step) { mutableStateOf<Int?>(null) }
    var blocked by remember { mutableStateOf(false) }
    val text = "${SeatRules.formatMinute(draft.start(now))}–${SeatRules.formatMinute(draft.endMinute)}"
    Text(text + " · " + finderDuration((draft.endMinute - draft.start(now)).coerceAtLeast(0)),
        fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AppColors.Ink)
    Text(if (blocked) "所选时段跨越不可用区间，请重新选择" else if (anchor == null) "点两格选择连续时段" else "再点一格，或确认这半小时",
        color = if (blocked) AppColors.WarnInk else AppColors.Ink2, fontSize = 12.sp)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 320.dp && androidx.compose.ui.platform.LocalDensity.current.fontScale <= 1.15f) 4 else
            if (maxWidth >= 250.dp && androidx.compose.ui.platform.LocalDensity.current.fontScale <= 1.3f) 3 else 2
        val all = (SeatRules.DEFAULT_OPEN_MINUTE until SeatRules.DEFAULT_CLOSE_MINUTE step step).toList()
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            all.chunked(columns).forEach { slots ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    slots.forEach { slot ->
                        val available = slot in allowed
                        val picked = slot >= draft.start(now) && slot + step <= draft.endMinute
                        val endpoint = picked && (slot == draft.start(now) || slot + step == draft.endMinute)
                        val shape = RoundedCornerShape(8.dp)
                        val fill = if (endpoint && available) AppColors.Primary else if (picked && available) AppColors.PrimarySoft else AppColors.Raised
                        val color = if (!available) AppColors.Ink3 else if (endpoint) AppColors.OnPrimary else if (picked) AppColors.PrimaryInk else AppColors.Ink
                        Box(Modifier.weight(1f).clip(shape).background(fill)
                            .selectable(selected = picked, enabled = available, role = Role.Button) {
                                val previous = anchor
                                val interval = SeatLinkedSlots.select(previous ?: slot, slot, allowed)
                                if (interval == null) {
                                    blocked = true
                                    anchor = slot
                                    onChange(draft.copy(useNow = false, autoEnd = false, startMinute = slot, endMinute = slot + step))
                                } else {
                                    blocked = false
                                    anchor = if (previous == null) slot else null
                                    onChange(draft.copy(useNow = false, autoEnd = false, startMinute = interval.startMinute,
                                        endMinute = interval.endMinute))
                                }
                            }.heightIn(min = 48.dp).padding(horizontal = 2.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center) {
                            Text("${SeatRules.formatMinute(slot)}–${SeatRules.formatMinute(slot + step)}", color = color,
                                fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        }
                    }
                    repeat(columns - slots.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun GapTimeChooser(
    draft: SeatTimeDraft, now: Int, windows: List<MinuteRange>?, onChange: (SeatTimeDraft) -> Unit,
) {
    var editing by remember { mutableStateOf<String?>(null) }
    if (!windows.isNullOrEmpty()) {
        Text("预约间的空档", color = AppColors.Ink2, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            windows.forEach { gap ->
                FinderPill("${gap.startText}–${gap.endText}", draft.startMinute >= gap.startMinute && draft.endMinute <= gap.endMinute) {
                    editing = null
                    onChange(draft.copy(useNow = false, autoEnd = false, startMinute = gap.startMinute, endMinute = gap.endMinute))
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("开始" to draft.start(now), "结束" to draft.endMinute).forEach { (label, time) ->
            val shape = RoundedCornerShape(12.dp)
            Column(Modifier.weight(1f).clip(shape).background(if (editing == label) AppColors.PrimarySoft else AppColors.Card)
                .border(1.dp, if (editing == label) AppColors.PrimaryInk else AppColors.Line, shape)
                .semantics { contentDescription = "选择${label}时间" }
                .clickable(role = Role.Button) { editing = if (editing == label) null else label }
                .padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text("$label  ▾", color = AppColors.Ink2, fontSize = 12.sp)
                Text(SeatRules.formatMinute(time), color = AppColors.Ink, fontSize = 23.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
    ReflowSlot(Modifier.fillMaxWidth()) {
        val field = editing ?: return@ReflowSlot
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val step = SeatRules.SLOT_MINUTES
            val first = maxOf(SeatRules.DEFAULT_OPEN_MINUTE, ((now + step - 1) / step) * step)
            val last = SeatRules.DEFAULT_CLOSE_MINUTE
            val starting = field == "开始"
            val options = (first..last step step).filter { t ->
                if (starting) t < last && (windows == null || windows.any { t in it.startMinute until it.endMinute })
                else t > draft.start(now) && (windows == null || windows.any { draft.start(now) >= it.startMinute && t <= it.endMinute })
            }
            options.chunked(4).forEach { times ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    times.forEach { t ->
                        val label = SeatRules.formatMinute(t)
                        val picked = t == (if (starting) draft.start(now) else draft.endMinute)
                        Box(Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                            .background(if (picked) AppColors.PrimarySoft else AppColors.Raised)
                            .semantics { contentDescription = "$field $label" }
                            .clickable(role = Role.Button) {
                                val maxEnd = windows?.firstOrNull { t in it.startMinute until it.endMinute }?.endMinute ?: last
                                onChange(if (starting) draft.copy(useNow = false, autoEnd = false, startMinute = t,
                                    endMinute = draft.endMinute.coerceIn(t + step, maxEnd))
                                else draft.copy(useNow = false, autoEnd = false, endMinute = t))
                                editing = null
                            }.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                            Text(label, color = if (picked) AppColors.PrimaryInk else AppColors.Ink, fontSize = 14.sp)
                        }
                    }
                    repeat(4 - times.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
