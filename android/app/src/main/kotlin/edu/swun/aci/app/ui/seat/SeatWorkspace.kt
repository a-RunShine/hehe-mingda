package edu.swun.aci.app.ui.seat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.LineIcons
import edu.swun.aci.app.ui.app.LineSvgIcon
import edu.swun.aci.seat.SeatArea
import edu.swun.aci.seat.TodaySeatCandidate
import java.time.LocalDate
import edu.swun.aci.app.ui.app.motion.rememberSystemReducedMotion
import edu.swun.aci.app.ui.app.motion.reflowSpec

@Composable
internal fun SeatModeTabs(mode: SeatMode, onMode: (SeatMode) -> Unit, onRecords: () -> Unit, enabled: Boolean = true) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 12.dp)) {
        val measurer = rememberTextMeasurer()
        val textStyle = LocalTextStyle.current
        val density = LocalDensity.current
        val minRow = remember(measurer, textStyle, density) {
            val tabStyle = textStyle.copy(fontSize = 14.sp, fontWeight = FontWeight.Bold)
            val linkStyle = textStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium)
            with(density) {
                val widest = SeatMode.entries.maxOf { measurer.measure(it.label, tabStyle, softWrap = false).size.width }.toDp()
                val records = measurer.measure("我的预约", linkStyle, softWrap = false).size.width.toDp()
                // The track adds 3dp on both edges; the records button adds 9dp on each side.
                maxOf(48.dp, widest + 2.dp) * SeatMode.entries.size + 6.dp + 8.dp + maxOf(48.dp, records + 18.dp)
            }
        }
        if (maxWidth < minRow) {
            // Give each choice a full label and keep all four targets visible without a horizontal scroll.
            val entries: List<SeatMode?> = SeatMode.entries + listOf(null)
            Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                entries.chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        pair.forEach { entry ->
                            if (entry == null) Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                FinderLink("我的预约", enabled = enabled, onClick = onRecords)
                            } else {
                                val fill = animateColorAsState(
                                    if (mode == entry) AppColors.PrimarySoft else AppColors.Raised,
                                    animationSpec = reflowSpec(), label = "seatModeTile",
                                )
                                SeatModeChoice(entry, mode, enabled, onMode,
                                    Modifier.weight(1f).background(fill.value, RoundedCornerShape(11.dp)))
                            }
                        }
                        if (pair.size < 2) Spacer(Modifier.weight(1f))
                    }
                }
            }
        } else SeatModeBar(mode, onMode, onRecords, enabled)
    }
}

@Composable
private fun SeatModeChoice(entry: SeatMode, mode: SeatMode, enabled: Boolean, onMode: (SeatMode) -> Unit,
    modifier: Modifier) {
    val active = mode == entry
    Box(modifier.clip(RoundedCornerShape(11.dp))
        .selectable(selected = active, enabled = enabled, role = Role.Tab) { onMode(entry) }
        .heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        Text(entry.label, fontSize = 14.sp,
            color = if (!enabled) AppColors.Ink3 else if (active) AppColors.PrimaryInk else AppColors.Ink2,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
    }
}

@Composable
private fun SeatModeBar(mode: SeatMode, onMode: (SeatMode) -> Unit, onRecords: () -> Unit, enabled: Boolean) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(AppColors.Raised).padding(3.dp)) {
            val count = SeatMode.entries.size
            val reduced = rememberSystemReducedMotion()
            val position = if (reduced) null else animateFloatAsState(
                mode.ordinal.toFloat(), animationSpec = reflowSpec<Float>(0.001f), label = "seatModeIndicator",
            )
            // Only the decoration travels. Touch targets and accessibility selection follow the new mode immediately.
            val fill = AppColors.PrimarySoft
            Spacer(Modifier.matchParentSize().drawBehind {
                val cell = size.width / count
                val leading = cell * (position?.value ?: mode.ordinal.toFloat()).coerceIn(0f, (count - 1).toFloat())
                val left = if (layoutDirection == LayoutDirection.Rtl) size.width - cell - leading else leading
                drawRoundRect(fill, Offset(left, 0f), Size(cell, size.height), CornerRadius(11.dp.toPx()))
            })
            Row(Modifier.fillMaxWidth().selectableGroup()) {
                SeatMode.entries.forEach { SeatModeChoice(it, mode, enabled, onMode, Modifier.weight(1f)) }
            }
        }
        FinderLink("我的预约", enabled = enabled, onClick = onRecords)
    }
}

/** A real account-read state, not a recommendation with placeholder hours. */
@Composable
internal fun SeatAgendaGateCard(phase: SeatAgendaPhase, tomorrow: Boolean, onRetry: () -> Unit, onConnect: () -> Unit) {
    if (phase == SeatAgendaPhase.READY) return
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(AppColors.Card).border(1.dp, AppColors.Line, shape)
        .padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LineSvgIcon(LineIcons.CAL, AppColors.Ink2, size = 18.dp)
            Text(if (tomorrow) "明天 · 图书馆" else "今天 · 图书馆", fontSize = 13.sp, color = AppColors.Ink2)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(when (phase) {
                SeatAgendaPhase.CHECKING -> "正在核对预约"
                SeatAgendaPhase.CONNECT -> "先连接学校图书馆"
                SeatAgendaPhase.UNAVAILABLE -> "暂时无法核对预约"
                SeatAgendaPhase.INCOMPLETE -> "预约记录尚未核实"
                SeatAgendaPhase.READY -> ""
            }, Modifier.weight(1f).semantics { heading(); liveRegion = LiveRegionMode.Polite },
                color = AppColors.Ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            if (phase == SeatAgendaPhase.CHECKING) CircularProgressIndicator(Modifier.size(21.dp),
                color = AppColors.PrimaryInk, strokeWidth = 2.dp)
        }
        Text(when (phase) {
            SeatAgendaPhase.CHECKING -> "核对学习通预约与本机回执后，再为你推荐座位。"
            SeatAgendaPhase.CONNECT -> "请重新连接图书馆账号，确认已有预约。"
            SeatAgendaPhase.UNAVAILABLE -> "未能读取完整预约状态。暂不显示推荐或开放新预约。"
            SeatAgendaPhase.INCOMPLETE -> "已有预约或剩余时段未核实，请重新核对。"
            SeatAgendaPhase.READY -> ""
        }, color = AppColors.Ink2, fontSize = 13.sp, lineHeight = 19.sp)
        when (phase) {
            SeatAgendaPhase.CONNECT -> FinderButton("用校园账号连接图书馆", onClick = onConnect)
            SeatAgendaPhase.UNAVAILABLE, SeatAgendaPhase.INCOMPLETE -> FinderButton("重新核对预约", onClick = onRetry)
            else -> Unit
        }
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
