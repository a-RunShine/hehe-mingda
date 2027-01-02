package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.motion.ReflowSlot
import edu.swun.aci.seat.MinuteRange
import edu.swun.aci.seat.SeatRules

/** Uncommitted input. A sheet never mutates its caller until Apply. */
internal data class SeatTimeDraft(
    val useNow: Boolean,
    val autoEnd: Boolean,
    val startMinute: Int,
    val endMinute: Int,
    val areaIds: Set<String>,
) {
    fun start(now: Int): Int = if (useNow) earliest(now) else startMinute
    fun valid(now: Int): Boolean = start(now) >= now && endMinute > start(now) &&
        (!useNow || FinderWindow.defaultEnd(now) != null)
    fun selectNow(now: Int) = copy(useNow = true, autoEnd = true,
        endMinute = FinderWindow.defaultEnd(now) ?: SeatRules.DEFAULT_CLOSE_MINUTE)
    private fun earliest(now: Int): Int =
        ((now + SeatRules.SLOT_MINUTES - 1) / SeatRules.SLOT_MINUTES * SeatRules.SLOT_MINUTES)
            .coerceIn(SeatRules.DEFAULT_OPEN_MINUTE, SeatRules.DEFAULT_CLOSE_MINUTE - SeatRules.SLOT_MINUTES)
}

internal object SeatLinkedSlots {
    private const val step = SeatRules.SLOT_MINUTES
    val tiles = (SeatRules.DEFAULT_OPEN_MINUTE until SeatRules.DEFAULT_CLOSE_MINUTE step step).toList()

    fun starts(now: Int, windows: List<MinuteRange>?): List<Int> = tiles.filter { slot ->
        slot >= now && (windows == null || windows.any { slot >= it.startMinute && slot + step <= it.endMinute })
    }

    fun select(first: Int, second: Int, allowed: List<Int>): MinuteRange? {
        if (first !in allowed || second !in allowed) return null
        val from = minOf(first, second)
        val last = maxOf(first, second)
        if ((last - from) % step != 0 || (from..last step step).any { it !in allowed }) return null
        return MinuteRange(from, last + step)
    }
}

/**
 * The anchor belongs to a single open picker, not to the persisted booking criteria.
 * The two-tap interaction never selects through an unavailable half-hour.
 */
internal class SeatTimeSelection {
    private var allowed: List<Int>? = null
    private var anchor by mutableStateOf<Int?>(null)
    private var crossedGap by mutableStateOf(false)

    fun syncAvailable(slots: List<Int>) {
        if (allowed != slots) {
            allowed = slots
            reset()
        }
    }

    fun reset() { anchor = null; crossedGap = false }

    fun pick(slot: Int, slots: List<Int>): MinuteRange? {
        syncAvailable(slots)
        if (slot !in slots) return null
        val previous = anchor
        val range = SeatLinkedSlots.select(previous ?: slot, slot, slots)
        if (range == null) {
            crossedGap = true
            anchor = slot
            return SeatLinkedSlots.select(slot, slot, slots)
        }
        crossedGap = false
        anchor = if (previous == null) slot else null
        return range
    }

    fun hint(conflict: Boolean): Pair<String, Boolean> = when {
        crossedGap -> "不能跨过已占用时段，已从这一格重新选择" to true
        conflict -> "与已有预约重叠" to true
        anchor != null -> "再点一格，或确认这半小时" to false
        else -> "点两格选连续时段" to false
    }
}

private fun SeatTimeDraft.withRange(range: MinuteRange) = copy(
    useNow = false, autoEnd = false, startMinute = range.startMinute, endMinute = range.endMinute,
)

@Composable
internal fun SeatTimeEditor(
    draft: SeatTimeDraft, now: Int, allowNow: Boolean = true, multiMode: Boolean = false,
    freeWindows: List<MinuteRange>? = null, selection: SeatTimeSelection, onChange: (SeatTimeDraft) -> Unit,
) {
    val allowed = SeatLinkedSlots.starts(now, freeWindows)
    SideEffect { selection.syncAvailable(allowed) }

    Column(Modifier.fillMaxWidth()) {
        LinkedTimeGrid(draft.start(now), draft.endMinute, allowed) { slot ->
            selection.pick(slot, allowed)?.let { onChange(draft.withRange(it)) }
        }
        ReflowSlot(visible = allowNow && !multiMode && draft.areaIds.isNotEmpty() && !draft.useNow &&
            FinderWindow.defaultEnd(now) != null, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(top = 6.dp)) {
                FinderLink("从现在开始") { selection.reset(); onChange(draft.selectNow(now)) }
            }
        }
        if (multiMode && !freeWindows.isNullOrEmpty()) {
            val gaps = freeWindows.mapNotNull { gap ->
                val fitting = allowed.filter { it >= gap.startMinute && it + SeatRules.SLOT_MINUTES <= gap.endMinute }
                if (fitting.size < 2) null else SeatLinkedSlots.select(fitting.first(), fitting.last(), allowed)
            }
            if (gaps.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState())) {
                gaps.forEach { gap -> FinderLink("选整段 ${gap.startText}–${gap.endText}") {
                    selection.reset(); onChange(draft.withRange(gap))
                } }
            }
        }
    }
}

private val pillShape = RoundedCornerShape(8.dp)
private val pillText = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 12.sp, letterSpacing = (-0.15).sp)

@Composable
private fun LinkedTimeGrid(start: Int, end: Int, allowed: List<Int>, onPick: (Int) -> Unit) {
    val narrow = LocalConfiguration.current.screenWidthDp <= 350
    val columnGap = if (LocalConfiguration.current.screenWidthDp <= 365) 5.dp else 7.dp
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val targetWidth = with(density) { measurer.measure("00:00–00:00", pillText).size.width.toDp() } + 4.dp
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 2.dp)) {
        val wanted = if (narrow) 3 else 4
        val columns = (wanted downTo 1).firstOrNull { (maxWidth - columnGap * (it - 1)) / it >= maxOf(48.dp, targetWidth) } ?: 1
        Column {
            SeatLinkedSlots.tiles.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(columnGap)) {
                    row.forEach { slot ->
                        val slotEnd = slot + SeatRules.SLOT_MINUTES
                        val available = slot in allowed
                        val picked = available && slot >= start && slotEnd <= end
                        HalfHourPill(slot, slotEnd, available, picked, picked && (slot == start || slotEnd == end),
                            Modifier.weight(1f)) { onPick(slot) }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun HalfHourPill(slot: Int, end: Int, available: Boolean, picked: Boolean, edge: Boolean,
    modifier: Modifier, onPick: () -> Unit) {
    val fill = when { edge -> AppColors.PrimaryInk; picked -> AppColors.PrimarySoft; else -> AppColors.Card }
    val stroke = when { edge -> fill; picked -> AppColors.PrimaryInk.copy(alpha = .18f); else -> AppColors.Line }
    val ink = when {
        edge -> if (AppColors.Card.luminance() < AppColors.Ink.luminance()) AppColors.Card else AppColors.OnPrimary
        picked -> AppColors.Ink
        else -> AppColors.Ink2
    }
    Box(modifier.heightIn(min = 48.dp).selectable(selected = picked, enabled = available, role = Role.Button, onClick = onPick),
        contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxWidth().alpha(if (available) 1f else .48f)
            .clip(pillShape).background(fill).border(1.dp, stroke, pillShape)
            .heightIn(min = 32.dp).padding(horizontal = 1.dp, vertical = 2.dp), contentAlignment = Alignment.Center) {
            Text("${SeatRules.formatMinute(slot)}–${SeatRules.formatMinute(end)}", color = ink, style = pillText,
                softWrap = false, maxLines = 1)
        }
    }
}

@Composable
internal fun SeatTimeFooter(draft: SeatTimeDraft?, now: Int, enabled: Boolean,
    selection: SeatTimeSelection, conflict: Boolean, onApply: () -> Unit) {
    val (hint, warning) = selection.hint(conflict)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ReflowSlot(Modifier.fillMaxWidth()) {
            Text(hint, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                color = if (warning) AppColors.WarnInk else AppColors.Ink2,
                fontSize = 13.sp, textAlign = TextAlign.Center)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val summaryMaxWidth = maxWidth * 0.55f
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (draft != null) {
                    val start = draft.start(now)
                    Column(Modifier.widthIn(max = summaryMaxWidth)) {
                        Text("${SeatRules.formatMinute(start)}–${SeatRules.formatMinute(draft.endMinute)}",
                            color = AppColors.PrimaryInk, fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 23.sp)
                        val minutes = (draft.endMinute - start).coerceAtLeast(0)
                        val duration = listOfNotNull(
                            (minutes / 60).takeIf { it > 0 }?.let { "$it 小时" },
                            (minutes % 60).takeIf { it > 0 }?.let { "$it 分钟" },
                        ).joinToString(" ")
                        Text(duration, color = AppColors.Ink2, fontSize = 14.sp, lineHeight = 20.sp)
                    }
                }
                val buttonShape = RoundedCornerShape(15.dp)
                Box(Modifier.weight(1f).clip(buttonShape)
                    .background(if (enabled) AppColors.Primary else AppColors.Raised)
                    .clickable(enabled = enabled, role = Role.Button, onClick = onApply)
                    .heightIn(min = 50.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                    Text("确认时段", color = if (enabled) AppColors.OnPrimary else AppColors.Ink3,
                        fontWeight = FontWeight(650), fontSize = if (LocalConfiguration.current.screenWidthDp <= 365) 15.sp else 16.sp,
                        textAlign = TextAlign.Center)
                }
            }
        }
    }
}
