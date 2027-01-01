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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import edu.swun.aci.seat.SeatAreas
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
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
internal fun SeatModeTabs(mode: SeatMode, onMode: (SeatMode) -> Unit, onRecords: () -> Unit,
    enabled: Boolean = true, recordsSelected: Boolean = false) {
    val choices = listOf("订座", "我的预约", "自动预约")
    val selected = if (recordsSelected) 1 else if (mode.isManual) 0 else 2
    SeatUnderlineTabs(choices, selected, enabled, shortLine = false) { index ->
        when (index) {
            0 -> onMode(if (mode.isManual) mode else SeatMode.TODAY)
            1 -> onRecords()
            2 -> onMode(SeatMode.TOMORROW)
        }
    }
}

@Composable
internal fun SeatDateTabs(mode: SeatMode, onMode: (SeatMode) -> Unit, enabled: Boolean = true) {
    SeatUnderlineTabs(listOf(SeatMode.TODAY.label, SeatMode.MANUAL_TOMORROW.label),
        if (mode == SeatMode.MANUAL_TOMORROW) 1 else 0, enabled, shortLine = true) {
        onMode(if (it == 0) SeatMode.TODAY else SeatMode.MANUAL_TOMORROW)
    }
}

/** Immediate accessibility selection; only the underline travels using the shared motion policy. */
@Composable
private fun SeatUnderlineTabs(labels: List<String>, selected: Int, enabled: Boolean,
    shortLine: Boolean, onSelect: (Int) -> Unit) {
    val reduced = rememberSystemReducedMotion()
    val position = if (reduced) null else animateFloatAsState(selected.toFloat(),
        animationSpec = reflowSpec<Float>(0.001f), label = "seatTabUnderline")
    val ink = if (shortLine) AppColors.PrimaryInk else AppColors.Ink
    BoxWithConstraints(Modifier.fillMaxWidth().background(AppColors.Card, RoundedCornerShape(12.dp))) {
        val measurer = rememberTextMeasurer()
        val textStyle = LocalTextStyle.current.copy(fontSize = 14.sp, fontWeight = FontWeight.Bold)
        val density = LocalDensity.current
        val required = with(density) {
            maxOf(48.dp, labels.maxOf { measurer.measure(it, textStyle, softWrap = false).size.width }.toDp() + 8.dp)
        }
        @Composable fun Choice(index: Int, modifier: Modifier) {
            Box(modifier.selectable(selected = index == selected, enabled = enabled, role = Role.Tab) {
                onSelect(index)
            }.heightIn(min = 48.dp).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                Text(labels[index], fontSize = 14.sp, color = if (!enabled) AppColors.Ink3 else
                    if (index == selected) ink else AppColors.Ink2,
                    fontWeight = if (index == selected) FontWeight.Bold else FontWeight.Medium)
            }
        }
        if (maxWidth < required * labels.size) {
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                labels.indices.forEach { index ->
                    Choice(index, Modifier.fillMaxWidth().drawBehind {
                        if (index == selected) drawRect(ink, Offset(0f, size.height - 3.dp.toPx()),
                            Size(size.width, 3.dp.toPx()))
                    })
                }
            }
        } else Box(Modifier.fillMaxWidth()) {
            Spacer(Modifier.matchParentSize().drawBehind {
                val cell = size.width / labels.size
                val leading = cell * (position?.value ?: selected.toFloat()).coerceIn(0f, labels.lastIndex.toFloat())
                val left = if (layoutDirection == LayoutDirection.Rtl) size.width - cell - leading else leading
                val lineWidth = if (shortLine) minOf(28.dp.toPx(), cell) else cell
                drawRoundRect(ink, Offset(left + (cell - lineWidth) / 2f, size.height - 3.dp.toPx()),
                    Size(lineWidth, 3.dp.toPx()), CornerRadius(1.5.dp.toPx()))
            })
            Row(Modifier.fillMaxWidth().selectableGroup()) {
                labels.indices.forEach { Choice(it, Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
internal fun SeatFilterCard(from: String, until: String, selectedAreas: Set<String>,
    enabled: Boolean, onTime: () -> Unit, onAreas: (Set<String>) -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    val all = SeatAreas.ALL.map { it.id }.toSet()
    Column(Modifier.fillMaxWidth().clip(shape).background(AppColors.Card).border(1.dp, AppColors.Line, shape)
        .padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AppColors.Raised)
            .clickable(enabled = enabled, role = Role.Button, onClick = onTime).heightIn(min = 66.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("开始时间", fontSize = 12.sp, color = AppColors.Ink2)
                Text(from, fontSize = if (LocalDensity.current.fontScale > 1.3f) 20.sp else 26.sp, color = AppColors.Ink, fontWeight = FontWeight.Bold)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                LineSvgIcon(LineIcons.CHEVRON_RIGHT, AppColors.Ink3, size = 18.dp)
                Text("改时段", fontSize = 11.sp, color = AppColors.PrimaryInk)
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("结束时间", fontSize = 12.sp, color = AppColors.Ink2)
                Text(until, fontSize = if (LocalDensity.current.fontScale > 1.3f) 20.sp else 26.sp, color = AppColors.Ink, fontWeight = FontWeight.Bold)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LineSvgIcon(LineIcons.PIN, AppColors.Ink2, size = 16.dp)
            Text("区域", Modifier.weight(1f).padding(start = 6.dp), color = AppColors.Ink2, fontSize = 13.sp)
            FinderLink("全选", enabled = enabled) { onAreas(all) }
        }
        val displayOrder = listOf("north-1f-zhulao", "south-2f-b", "south-2f-a", "north-2f-arc", "corridor-2f")
        val areas = SeatAreas.ALL.sortedBy { displayOrder.indexOf(it.id).let { rank -> if (rank < 0) Int.MAX_VALUE else rank } }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns = if (maxWidth >= 250.dp && LocalDensity.current.fontScale <= 1.15f) 5 else 2
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                areas.chunked(columns).forEach { group ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        group.forEach { area ->
                            val selected = area.id in selectedAreas
                            val tile = RoundedCornerShape(9.dp)
                            Box(Modifier.weight(1f).clip(tile).background(if (selected) AppColors.PrimarySoft else AppColors.Card)
                                .border(1.dp, if (selected) AppColors.PrimaryInk else AppColors.Line, tile)
                                .semantics { contentDescription = area.shortName }
                                .selectable(selected = selected, enabled = enabled, role = Role.Checkbox) {
                                    val next = if (selected) selectedAreas - area.id else selectedAreas + area.id
                                    if (next.isNotEmpty()) onAreas(next)
                                }.heightIn(min = 48.dp).padding(3.dp), contentAlignment = Alignment.Center) {
                                val label = when (area.id) {
                                    "north-1f-zhulao" -> "北馆1F\n铸牢"
                                    "south-2f-b" -> "南馆\n2F-B"
                                    "south-2f-a" -> "南馆\n2F-A"
                                    "north-2f-arc" -> "北馆2F\n圆弧"
                                    "corridor-2f" -> "2F\n连廊区"
                                    else -> area.shortName
                                }
                                Text(label, fontSize = 12.sp, lineHeight = 16.sp, textAlign = TextAlign.Center,
                                    color = if (selected) AppColors.PrimaryInk else AppColors.Ink2)
                            }
                        }
                        repeat(columns - group.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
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
    state: FinderState,
    candidate: TodaySeatCandidate?,
    headline: String?,
    detail: String?,
    choices: List<TodaySeatCandidate>,
    onSelect: (TodaySeatCandidate) -> Unit,
    onLocate: () -> Unit,
    onOthers: (() -> Unit)?,
) {
    val selected = candidate?.takeIf { state == FinderState.CHOSEN }
    if (selected != null) {
        val rows = choices.distinctBy { it.key }.ifEmpty { listOf(selected) }
        var page by remember(rows) { mutableIntStateOf(0) }
        val pages = rows.chunked(3)
        val batch = pages[page.coerceIn(pages.indices)].let {
            if (selected in it) it else if (selected in rows) pages[rows.indexOf(selected) / 3] else it
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("推荐座位", Modifier.weight(1f).semantics { heading() }, color = AppColors.Ink, fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold)
                if (pages.size > 1) FinderLink("换一批") {
                    val current = rows.indexOf(selected).coerceAtLeast(0) / 3
                    page = (current + 1) % pages.size
                    onSelect(pages[page].first())
                }
                FinderLink("在图上看 ›", onLocate)
            }
            batch.forEach { item ->
                androidx.compose.runtime.key(item.key) {
                    val picked = selected.key == item.key
                    val shape = RoundedCornerShape(14.dp)
                    val fill = animateColorAsState(if (picked) AppColors.PrimarySoft else AppColors.Card,
                        animationSpec = reflowSpec(), label = "seatRecommendation")
                    Row(Modifier.fillMaxWidth().clip(shape).background(fill.value)
                        .border(1.dp, if (picked) AppColors.PrimaryInk else AppColors.Line, shape)
                        .selectable(selected = picked, role = Role.RadioButton) { onSelect(item) }
                        .heightIn(min = 64.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        LineSvgIcon(LineIcons.PIN, if (picked) AppColors.PrimaryInk else AppColors.Ink3, size = 20.dp)
                        Column(Modifier.weight(1f)) {
                            Text("${item.key.seatNum} 号 · ${item.key.area.shortName}", color = AppColors.Ink,
                                fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            Text("${item.timeRangeText} · 连续 ${finderDuration(item.durationMinutes)}", color = AppColors.Ink2, fontSize = 12.sp)
                            Text(item.kind.label, color = AppColors.Ink3, fontSize = 11.sp)
                        }
                        Box(Modifier.size(20.dp).border(1.dp, if (picked) AppColors.PrimaryInk else AppColors.Line,
                            RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                            if (picked) Box(Modifier.size(10.dp).background(AppColors.PrimaryInk, RoundedCornerShape(8.dp)))
                        }
                    }
                }
            }
            detail?.let { Text(it, color = AppColors.Ink2, fontSize = 12.sp) }
            onOthers?.let { FinderLink("其他座位", it) }
        }
    } else if (state == FinderState.READY || state == FinderState.LOOKING) {
        Text("优先推荐能连续学习的座位", color = AppColors.Ink2, fontSize = 13.sp)
    } else {
        val shape = RoundedCornerShape(18.dp)
        Column(Modifier.fillMaxWidth().clip(shape).background(AppColors.Card)
            .border(1.dp, AppColors.Line, shape).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (state in setOf(FinderState.RETRY, FinderState.REPAIR)) LineSvgIcon(LineIcons.CLOSE, AppColors.BadInk, size = 19.dp)
            Text(headline.orEmpty(), Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite },
                color = AppColors.Ink, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            detail?.let { Text(it, color = AppColors.Ink2, fontSize = 13.sp) }
            onOthers?.let { FinderLink(if (state == FinderState.LATER) "其他座位" else "查询详情", it) }
        }
    }
}

@Composable
internal fun SeatFinderBottomAction(state: FinderState, scopeLabel: String, primary: String,
    available: Boolean, onPrimary: () -> Unit) {
    if (state == FinderState.LOOKING) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AppColors.Raised)
            .heightIn(min = 48.dp).semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            CircularProgressIndicator(Modifier.size(17.dp), color = AppColors.PrimaryInk, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
            Text("正在查${scopeLabel}余座…", color = AppColors.Ink2, fontSize = 14.sp)
        }
    } else FinderButton(primary, enabled = available, onClick = onPrimary)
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
            Text("展开地图", color = AppColors.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text("${area.shortName} · 可切换五区", color = AppColors.Ink2, fontSize = 12.sp)
        }
        LineSvgIcon(LineIcons.CHEVRON_RIGHT, AppColors.Ink3, size = 16.dp)
    }
}
