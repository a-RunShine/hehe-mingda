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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.motion.ReflowSlot
import edu.swun.aci.app.ui.app.LineIcons
import edu.swun.aci.app.ui.app.LineSvgIcon
import edu.swun.aci.seat.*

/** Group identical offers, not just identical clock labels. Preserve the planner's ranking inside each group. */
internal data class RecommendationBand(
    val start: Int,
    val end: Int,
    val segments: List<Pair<Int, Int>>,
    val uncovered: List<UncoveredInterval>,
)
internal fun recommendationBands(items: List<TodaySeatCandidate>): List<List<TodaySeatCandidate>> =
    items.groupBy { RecommendationBand(it.startMinute, it.endMinute,
        it.segments.map { segment -> segment.startMinute to segment.endMinute }, it.uncovered) }.values.toList()

@Composable
internal fun TodayRecommendations(
    result: TodaySearchResult,
    onLocate: (TodaySeatCandidate) -> Unit,
    onReview: (TodaySeatCandidate) -> Unit,
) {
    val kinds = remember(result) {
        listOf(Triple("全程", TodayCandidateKind.FULL, result.full), Triple("连续", TodayCandidateKind.PARTIAL, result.partial),
            Triple("稍后", TodayCandidateKind.LATER, result.later)).filter { it.third.isNotEmpty() }
    }
    if (result.remainingQuota <= 0) {
        Text("本机记录已达上限，请核对学校预约记录。", color = AppColors.WarnInk, fontSize = 13.sp)
    }
    if (kinds.isEmpty()) {
        if (result.unknownAreas.isEmpty()) Text("所选时段没有可用座位。", color = AppColors.Ink2, fontSize = 14.sp)
        return
    }
    var kind by remember(result) { mutableStateOf(kinds.first().second) }
    val items = kinds.first { it.second == kind }.third
    val bands = remember(items) { recommendationBands(items) }
    var selectedBand by remember(result, kind) { mutableIntStateOf(0) }
    val group = bands[selectedBand]
    val best = group.first()
    val canReview = result.remainingQuota > 0
    var showAlternatives by remember(group) { mutableStateOf(false) }
    var showBands by remember(result, kind) { mutableStateOf(false) }
    var bandLimit by remember(result, kind) { mutableIntStateOf(4) }

    if (kinds.size > 1) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            kinds.forEach { (label, k, list) ->
                SeatFilter("$label ${list.size}", kind == k) { kind = k }
            }
        }
    }

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(AppColors.Card)
        .border(1.dp, AppColors.Line, RoundedCornerShape(16.dp)).padding(13.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(if (selectedBand == 0 && kind == kinds.first().second) "首推 · ${best.kind.label}" else best.kind.label,
            color = AppColors.Ink2, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(best.key.seatNum, color = AppColors.Ink, fontSize = 32.sp, lineHeight = 38.sp,
                fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            Text(best.key.area.shortName, Modifier.weight(1f), color = AppColors.Ink, fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold)
        }
        Text(bandLabel(best), color = AppColors.Ink2, fontSize = 13.sp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button) { onLocate(best) }
                .heightIn(min = 48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                LineSvgIcon(LineIcons.PIN, AppColors.PrimaryInk, size = 16.dp)
                Text("地图定位", color = AppColors.PrimaryInk, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
            FinderButton("预约此座", Modifier.weight(1f), canReview && best.segments.isNotEmpty()) { onReview(best) }
        }
    }

    ReflowSlot(visible = group.size > 1, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FoldRow(if (showAlternatives) "收起同一时段座位" else "同一时段另有 ${group.size - 1} 席", showAlternatives) {
                showAlternatives = !showAlternatives
            }
            if (showAlternatives) {
                val byRoom = remember(group) { group.drop(1).groupBy { it.key.roomId } }
                var room by remember(group) { mutableIntStateOf(byRoom.keys.first()) }
                val seats = byRoom.getValue(room)
                var limit by remember(group, room) { mutableIntStateOf(6) }
                if (byRoom.size > 1) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        byRoom.forEach { (id, offers) ->
                            SeatFilter(offers.first().key.area.shortName, id == room) { room = id }
                        }
                    }
                } else Text(seats.first().key.area.shortName, color = AppColors.Ink2, fontSize = 13.sp,
                    fontWeight = FontWeight.Medium)
                seats.take(limit).chunked(3).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { c ->
                            Box(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(AppColors.Card)
                                .border(1.dp, AppColors.Line, RoundedCornerShape(10.dp)).semantics {
                                    contentDescription = "${c.key.display}，${c.timeRangeText}，" +
                                        if (canReview && c.segments.isNotEmpty()) "查看预约方案" else "在地图上定位"
                                }.clickable(role = Role.Button) {
                                    if (canReview && c.segments.isNotEmpty()) onReview(c) else onLocate(c)
                                }.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                                Text(c.key.seatNum + if (c.favorite) " ★" else "", fontSize = 15.sp,
                                    color = AppColors.Ink, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium)
                            }
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                if (seats.size > limit) FinderLink("再看 ${minOf(6, seats.size - limit)} 席") { limit += 6 }
            }
        }
    }
    ReflowSlot(visible = bands.size > 1, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FoldRow(if (showBands) "收起其他时段" else "其他时段（${bands.size - 1} 组）", showBands) { showBands = !showBands }
            if (showBands) {
                val others = bands.indices.filter { it != selectedBand }
                others.take(bandLimit).forEach { index ->
                    val other = bands[index]
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(AppColors.Card)
                        .clickable(role = Role.Button) { selectedBand = index; showBands = false }
                        .heightIn(min = 48.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(bandLabel(other.first()), Modifier.weight(1f), color = AppColors.Ink, fontSize = 13.sp)
                        Text("${other.size} 席", color = AppColors.Ink2, fontSize = 12.sp)
                        LineSvgIcon(LineIcons.CHEVRON_RIGHT, AppColors.Ink3, size = 14.dp)
                    }
                }
                if (others.size > bandLimit) FinderLink("查看更多时段") { bandLimit += 4 }
            }
        }
    }
    Text("本机估算剩余 ${result.remainingQuota} 笔 · 确认前复查", color = AppColors.Ink3, fontSize = 12.sp)
}

@Composable
private fun SeatFilter(text: String, active: Boolean, click: () -> Unit) {
    Box(Modifier.clip(RoundedCornerShape(10.dp)).selectable(active, role = Role.Tab, onClick = click)
        .heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        Text(text, Modifier.clip(RoundedCornerShape(8.dp)).background(if (active) AppColors.PrimarySoft else AppColors.Card)
            .padding(horizontal = 9.dp, vertical = 6.dp), color = if (active) AppColors.PrimaryInk else AppColors.Ink2,
            fontSize = 13.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
private fun FoldRow(label: String, expanded: Boolean, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = click)
        .heightIn(min = 48.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = AppColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        LineSvgIcon(if (expanded) "M6 15l6-6 6 6" else LineIcons.CHEVRON_DOWN, AppColors.Ink2, size = 16.dp)
    }
}

private fun bandLabel(c: TodaySeatCandidate): String =
    "${c.timeRangeText} · ${finderDuration(c.durationMinutes)} · ${c.segments.size} 段" +
        if (c.quotaLimited) " · 额度限制" else ""
