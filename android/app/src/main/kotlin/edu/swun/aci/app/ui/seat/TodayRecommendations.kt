package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.seat.TodayCandidateKind
import edu.swun.aci.seat.TodaySearchResult
import edu.swun.aci.seat.TodaySeatCandidate

/** Rows in a band share one time label; never group a different split or quota restriction together. */
private data class RecommendationBand(
    val start: Int,
    val end: Int,
    val segments: List<Pair<Int, Int>>,
    val quotaLimited: Boolean,
)

@Composable
internal fun TodayRecommendations(
    result: TodaySearchResult,
    onLocate: (TodaySeatCandidate) -> Unit,
    onReview: (TodaySeatCandidate) -> Unit,
) {
    val kinds = remember(result) {
        listOf(
            Triple("全程", TodayCandidateKind.FULL, result.full),
            Triple("连续", TodayCandidateKind.PARTIAL, result.partial),
            Triple("稍后", TodayCandidateKind.LATER, result.later),
        ).filter { it.third.isNotEmpty() }
    }
    if (result.remainingQuota <= 0) {
        Text("本机记录已达上限，请核对学校预约记录。", color = AppColors.WarnInk, fontSize = 12.sp)
    }
    if (kinds.isEmpty()) {
        if (result.unknownAreas.isEmpty()) Text("所选时段没有可用座位。", color = AppColors.Ink3, fontSize = 13.sp)
        return
    }
    var selectedKind by remember(result) { mutableStateOf(kinds.first().second) }
    val items = kinds.first { it.second == selectedKind }.third
    val bands = remember(items) {
        items.groupBy { RecommendationBand(it.startMinute, it.endMinute,
            it.segments.map { segment -> segment.startMinute to segment.endMinute }, it.quotaLimited) }.values.toList()
    }
    var selectedBand by remember(result, selectedKind) { mutableIntStateOf(0) }
    val group = bands[selectedBand]
    val best = group.first()
    var showSeats by remember(best.key, best.startMinute, best.endMinute) { mutableStateOf(false) }
    var seatLimit by remember(best.key, best.startMinute, best.endMinute) { mutableIntStateOf(12) }
    var showBands by remember(result, selectedKind) { mutableStateOf(false) }
    var bandLimit by remember(result, selectedKind) { mutableIntStateOf(6) }
    val canReview = result.remainingQuota > 0

    if (kinds.size > 1) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            kinds.forEach { (title, kind, list) ->
                Box(Modifier.clip(RoundedCornerShape(10.dp))
                    .background(if (selectedKind == kind) AppColors.PrimarySoft else AppColors.Card)
                    .clickable(role = Role.Tab) { selectedKind = kind; selectedBand = 0 }
                    .heightIn(min = 40.dp).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                    Text("$title ${list.size}", color = if (selectedKind == kind) AppColors.PrimaryInk else AppColors.Ink2,
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(AppColors.PrimarySoft)
        .padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(if (selectedBand == 0 && selectedKind == kinds.first().second) "首推 · ${best.kind.label}" else best.kind.label,
            color = AppColors.PrimaryInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Text(best.key.display, color = AppColors.Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text(bandLabel(best), color = AppColors.Ink2, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            FinderLink("地图定位") { onLocate(best) }
            FinderButton("预约此座", Modifier.weight(1f), canReview && best.segments.isNotEmpty()) { onReview(best) }
        }
    }

    if (group.size > 1) {
        FinderLink(if (showSeats) "收起同一时段座位" else "同一时段另有 ${group.size - 1} 席  ﹀") {
            showSeats = !showSeats
        }
        if (showSeats) {
            Text("与上方时段一致，点座号查看预约方案。", color = AppColors.Ink3, fontSize = 12.sp)
            val alternatives = group.drop(1)
            alternatives.take(seatLimit).groupBy { it.key.roomId }.values.forEach { areaSeats ->
                Text(areaSeats.first().key.area.shortName, color = AppColors.Ink2, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                areaSeats.chunked(3).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { candidate ->
                            Box(Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp))
                                .background(AppColors.Card).border(1.dp, AppColors.Line, RoundedCornerShape(10.dp))
                                .clickable(role = Role.Button) {
                                    if (canReview && candidate.segments.isNotEmpty()) onReview(candidate) else onLocate(candidate)
                                }, contentAlignment = Alignment.Center) {
                                Text(candidate.key.seatNum + if (candidate.favorite) " ★" else "",
                                    fontSize = 14.sp, fontWeight = FontWeight.Medium, color = AppColors.Ink)
                            }
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            if (alternatives.size > seatLimit) FinderLink("再看 ${minOf(12, alternatives.size - seatLimit)} 席") { seatLimit += 12 }
        }
    }
    if (bands.size > 1) {
        FinderLink(if (showBands) "收起其他时段" else "其他时段（${bands.size - 1} 组） ﹀") { showBands = !showBands }
        if (showBands) {
            val others = bands.indices.filter { it != selectedBand }
            others.take(bandLimit).forEach { index ->
                val other = bands[index]
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(AppColors.Card)
                    .clickable(role = Role.Button) { selectedBand = index; showBands = false }
                    .heightIn(min = 44.dp).padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(bandLabel(other.first()), Modifier.weight(1f), color = AppColors.Ink2, fontSize = 12.sp)
                    Text("${other.size} 席 ›", color = AppColors.PrimaryInk, fontSize = 12.sp)
                }
            }
            if (others.size > bandLimit) FinderLink("查看更多时段") { bandLimit += 6 }
        }
    }
    Text("本机估算剩余 ${result.remainingQuota} 笔 · 确认前复查", color = AppColors.Ink3, fontSize = 11.sp)
}

private fun bandLabel(candidate: TodaySeatCandidate): String =
    "${candidate.timeRangeText} · ${finderDuration(candidate.durationMinutes)} · ${candidate.segments.size} 段" +
        if (candidate.quotaLimited) " · 额度限制" else ""
