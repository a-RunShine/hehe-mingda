package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.LineIcons
import edu.swun.aci.app.ui.app.LineSvgIcon
import edu.swun.aci.seat.SeatArea
import edu.swun.aci.seat.TodaySeatCandidate
import java.time.LocalDate

@Composable
internal fun SeatModeTabs(mode: SeatMode, onMode: (SeatMode) -> Unit, onRecords: () -> Unit, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.weight(1f).selectableGroup().clip(RoundedCornerShape(14.dp)).background(AppColors.Raised).padding(3.dp)) {
            SeatMode.entries.forEach {
                val active = it == mode
                Box(Modifier.weight(1f).clip(RoundedCornerShape(11.dp))
                    .background(if (active) AppColors.PrimarySoft else AppColors.Raised)
                    .selectable(selected = active, enabled = enabled, role = Role.Tab) { onMode(it) }
                    .heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                    Text(it.label,
                        fontSize = 14.sp, color = if (!enabled) AppColors.Ink3 else if (active) AppColors.PrimaryInk else AppColors.Ink2,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
        FinderLink("我的预约", enabled = enabled, onClick = onRecords)
    }
}

internal enum class FinderState { READY, LOOKING, CHOSEN, CONNECT, CHANGE, LATER, RETRY, FULL, REPAIR, CLOSED, BEFORE_OPEN }

@Composable
internal fun TodayFinderTicket(
    date: LocalDate,
    state: FinderState,
    scopeLabel: String,
    from: String,
    until: String,
    candidate: TodaySeatCandidate?,
    headline: String?,
    detail: String?,
    primary: String,
    available: Boolean,
    onChange: () -> Unit,
    onPrimary: () -> Unit,
    onLocate: () -> Unit,
    backup: TodaySeatCandidate?,
    onBackup: (TodaySeatCandidate) -> Unit,
    onOthers: (() -> Unit)?,
    isTomorrow: Boolean = false,
) {
    val shape = RoundedCornerShape(18.dp)
    val selected = candidate?.takeIf { state == FinderState.CHOSEN }
    Column(Modifier.fillMaxWidth().clip(shape).background(AppColors.Card)
        .border(1.dp, AppColors.Line, shape).padding(horizontal = 18.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LineSvgIcon(LineIcons.CAL, AppColors.Ink3, size = 15.dp)
            Spacer(Modifier.width(7.dp))
            Text("${date.monthValue}月${date.dayOfMonth}日  ·  航空港图书馆", color = AppColors.Ink2, fontSize = 12.sp)
        }
        Spacer(Modifier.height(10.dp))
        when {
            selected != null -> {
                Text("推荐座位 · ${selected.kind.label}", color = AppColors.Ink2,
                    fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(selected.key.seatNum, color = AppColors.Ink, fontSize = 44.sp, lineHeight = 52.sp,
                        fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(selected.key.area.shortName, color = AppColors.Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Text("${selected.timeRangeText} · 连续 ${finderDuration(selected.durationMinutes)}",
                    color = AppColors.Ink2, fontSize = 14.sp)
            }
            state == FinderState.READY || state == FinderState.LOOKING -> {
                Text(if (isTomorrow) "明天的学习时段" else "今天的学习时段", color = AppColors.Ink2, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Text("$from–$until", Modifier.semantics { heading() },
                    color = AppColors.Ink, fontSize = 35.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold)
                Text("优先推荐能连续学习的座位", color = AppColors.Ink2, fontSize = 13.sp)
            }
            else -> {
                if (state in setOf(FinderState.RETRY, FinderState.REPAIR)) {
                    LineSvgIcon(LineIcons.CLOSE, AppColors.BadInk, size = 19.dp)
                    Spacer(Modifier.height(5.dp))
                }
                Text(headline.orEmpty(), Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite },
                    color = AppColors.Ink, fontSize = 23.sp, lineHeight = 31.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (detail != null) {
            Spacer(Modifier.height(6.dp))
            Text(detail, color = AppColors.Ink2, fontSize = 13.sp, lineHeight = 19.sp)
        }
        Spacer(Modifier.height(10.dp))
        if (state == FinderState.LOOKING) {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AppColors.Raised)
                .heightIn(min=48.dp).semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                CircularProgressIndicator(Modifier.size(17.dp), color = AppColors.PrimaryInk, strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("正在查${scopeLabel}余座…", color = AppColors.Ink2, fontSize = 14.sp)
            }
        } else FinderButton(primary, enabled = available, onClick = onPrimary)
        if (selected != null && backup != null) {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { onBackup(backup) }
                .heightIn(min = 46.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                val title = if (backup.key.roomId == selected.key.roomId) "${backup.key.seatNum} 号" else backup.key.display
                Text("备用 · $title", Modifier.weight(1f), color = AppColors.Ink2, fontSize = 13.sp)
                if (backup.timeRangeText != selected.timeRangeText)
                    Text(backup.timeRangeText, color = AppColors.Ink2, fontSize = 12.sp)
                LineSvgIcon(LineIcons.CHEVRON_RIGHT, AppColors.Ink3, size = 14.dp)
            }
        }
        if (selected != null || onOthers != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (selected != null) FinderLink("在图上看 ›", onLocate)
                onOthers?.let { FinderLink(if (selected != null || state == FinderState.LATER) "其他座位" else "查询详情", it) }
            }
        } else if (state == FinderState.READY) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${scopeLabel}查询 · 不自动预约", Modifier.weight(1f), color = AppColors.Ink3, fontSize = 12.sp)
                FinderLink("改时段", onChange)
            }
        }
    }
}

@Composable
internal fun MapPortal(area: SeatArea, onOpen: () -> Unit) {
    val shape = RoundedCornerShape(15.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(AppColors.Raised)
        .clickable(role = Role.Button, onClick = onOpen).padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val dots = remember(area.id) { area.points }
        val ink = AppColors.Ink3
        Canvas(Modifier.size(width = 64.dp, height = 51.dp)) {
            val scale = minOf(size.width / (area.maxX-area.minX+area.seatSize), size.height / (area.maxY-area.minY+area.seatSize))
            val x0 = (size.width - (area.maxX-area.minX)*scale)/2
            val y0 = (size.height - (area.maxY-area.minY)*scale)/2
            val s = (area.seatSize*scale).coerceAtLeast(1f)
            dots.forEach { drawRoundRect(ink, Offset(x0+(it.x-area.minX)*scale-s/2, y0+(it.y-area.minY)*scale-s/2), Size(s,s), CornerRadius(s/4)) }
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text("展开地图", color = AppColors.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text("${area.shortName} · 可切换五区", color = AppColors.Ink2, fontSize = 12.sp)
        }
        LineSvgIcon(LineIcons.CHEVRON_RIGHT, AppColors.Ink3, size = 16.dp)
    }
}
