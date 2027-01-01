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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalConfiguration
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
import edu.swun.aci.seat.SeatRules
import edu.swun.aci.seat.TodaySeatCandidate
import edu.swun.aci.app.ui.app.motion.rememberSystemReducedMotion
import edu.swun.aci.app.ui.app.motion.reflowSpec
import edu.swun.aci.app.ui.app.motion.reflowSize

@Composable
internal fun SeatModeTabs(mode: SeatMode, onMode: (SeatMode) -> Unit, onRecords: () -> Unit,
    enabled: Boolean = true, recordsSelected: Boolean = false) {
    val choices = listOf("订座", "我的预约", "自动预约")
    val selected = if (recordsSelected) 1 else if (mode.isManual) 0 else 2
    SeatUnderlineTabs(choices, selected, enabled, shortLine = false, tagPrefix = "seat-tab") { index ->
        when (index) {
            0 -> onMode(if (mode.isManual) mode else SeatMode.TODAY)
            1 -> onRecords()
            2 -> onMode(SeatMode.TOMORROW)
        }
    }
}

@Composable
internal fun SeatDateTabs(mode: SeatMode, onMode: (SeatMode) -> Unit, enabled: Boolean = true) {
    SeatUnderlineTabs(listOf("今天", "明天"),
        if (mode == SeatMode.MANUAL_TOMORROW) 1 else 0, enabled, shortLine = true, tagPrefix = "seat-find-date") {
        onMode(if (it == 0) SeatMode.TODAY else SeatMode.MANUAL_TOMORROW)
    }
}

/** Immediate accessibility selection; only the underline travels using the shared motion policy. */
@Composable
internal fun SeatUnderlineTabs(labels: List<String>, selected: Int, enabled: Boolean,
    shortLine: Boolean, tagPrefix: String? = null, onSelect: (Int) -> Unit) {
    require(labels.isNotEmpty())
    val reduced = rememberSystemReducedMotion()
    val position = if (reduced || selected !in labels.indices) null else animateFloatAsState(selected.toFloat(),
        animationSpec = reflowSpec<Float>(0.001f), label = "seatTabUnderline")
    val ink = if (shortLine) AppColors.PrimaryInk else AppColors.Ink
    val underline = if (shortLine) AppColors.Primary else AppColors.Ink
    BoxWithConstraints(Modifier.fillMaxWidth().background(AppColors.Card)) {
        val measurer = rememberTextMeasurer()
        val textStyle = LocalTextStyle.current.copy(fontSize = 16.sp, fontWeight = FontWeight.Bold)
        val density = LocalDensity.current
        val required = with(density) {
            maxOf(48.dp, labels.maxOf { measurer.measure(it, textStyle, softWrap = false).size.width }.toDp() + 8.dp)
        }
        @Composable fun Choice(index: Int, modifier: Modifier) {
            val suffix = if (shortLine) listOf("today", "tomorrow").getOrNull(index)
                else listOf("find", "records", "auto").getOrNull(index)
            val tag = if (tagPrefix != null) Modifier.testTag("$tagPrefix-${suffix ?: index}") else Modifier
            Box(modifier.then(tag).selectable(selected = index == selected, enabled = enabled, role = Role.Tab) {
                onSelect(index)
            }.heightIn(min = 48.dp).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                Text(labels[index], fontSize = 16.sp, color = if (!enabled) AppColors.Ink3 else
                    if (index == selected) ink else AppColors.Ink2,
                    fontWeight = if (index == selected) FontWeight.Bold else FontWeight.Medium)
            }
        }
        if (maxWidth < required * labels.size) {
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                labels.indices.forEach { index ->
                    Choice(index, Modifier.fillMaxWidth().drawBehind {
                        if (index == selected) drawRect(underline, Offset(0f, size.height - 3.dp.toPx()),
                            Size(size.width, 3.dp.toPx()))
                    })
                }
            }
        } else Box(Modifier.fillMaxWidth()) {
            Spacer(Modifier.matchParentSize().drawBehind {
                if (selected !in labels.indices) return@drawBehind
                val cell = size.width / labels.size
                val leading = cell * (position?.value ?: selected.toFloat()).coerceIn(0f, labels.lastIndex.toFloat())
                val left = if (layoutDirection == LayoutDirection.Rtl) size.width - cell - leading else leading
                val lineWidth = if (shortLine) minOf(28.dp.toPx(), cell) else cell
                drawRoundRect(underline, Offset(left + (cell - lineWidth) / 2f, size.height - 3.dp.toPx()),
                    Size(lineWidth, 3.dp.toPx()), CornerRadius(if (shortLine) 1.5.dp.toPx() else 0f))
            })
            Row(Modifier.fillMaxWidth().selectableGroup()) {
                labels.indices.forEach { Choice(it, Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
internal fun SeatManualFields(
    mode: SeatMode, onMode: (SeatMode) -> Unit, from: String, until: String,
    selectedAreas: Set<String>, enabled: Boolean, onTime: () -> Unit, onAreas: (Set<String>) -> Unit,
    showFilters: Boolean = true, animateReflow: Boolean = true,
) {
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(AppColors.Card).border(1.dp, AppColors.Line, shape)) {
        SeatDateTabs(mode, onMode, enabled)
        SeatGrowingRegion(Modifier.fillMaxWidth(), animateReflow) {
            if (showFilters) Column(Modifier.fillMaxWidth()) {
                FieldRule()
                SeatFilterCard(from, until, selectedAreas, enabled, onTime, onAreas)
            }
        }
    }
}

/**
 * A persistent region estimates its final extent from the newest content. While it grows,
 * soften the reveal edge instead of exposing horizontally sliced glyphs or controls.
 * The mask is draw-only, has no effect on measurement or settled hit targets; reduced
 * motion and direct scrolling bypass the reveal entirely.
 */
@Composable
internal fun SeatGrowingRegion(modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    val moving = enabled && !rememberSystemReducedMotion()
    var desiredHeight by remember { mutableIntStateOf(0) }
    val reveal = if (moving) Modifier
        // Layer parameter callbacks can be measured from a separate semantics traversal.
        // Keep Snapshot reads out of that callback; the cached layer only masks on draw.
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithContent {
            drawContent()
            val remaining = desiredHeight - size.height
            if (remaining > 1f && size.height > 0f) {
                val fadeHeight = minOf(30.dp.toPx(), remaining, size.height)
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(AppColors.Ink, Color.Transparent),
                        startY = size.height - fadeHeight,
                        endY = size.height,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            }
        } else Modifier
    Box(modifier.then(reveal).reflowSize(moving)) {
        Box(Modifier.onSizeChanged { desiredHeight = it.height }) { content() }
    }
}

@Composable
private fun FieldRule() = Spacer(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))

private val areaLabels = mapOf(
    "north-1f-zhulao" to "北馆 1F\n铸牢",
    "south-2f-b" to "南馆\n2F-B",
    "south-2f-a" to "南馆\n2F-A",
    "north-2f-arc" to "北馆 2F\n圆弧",
    "corridor-2f" to "2F\n连廊区",
)
internal fun seatAreaLabel(area: SeatArea): String = areaLabels[area.id]?.replace('\n', ' ') ?: area.shortName
private val allAreas = SeatAreas.ALL.map { it.id }.toSet()
private val displayedAreas = areaLabels.keys.map(SeatAreas::require)

@Composable
internal fun SeatFilterCard(from: String, until: String, selectedAreas: Set<String>,
    enabled: Boolean, onTime: () -> Unit, onAreas: (Set<String>) -> Unit) {
    val compact = LocalConfiguration.current.screenWidthDp <= 365
    val short = LocalConfiguration.current.screenHeightDp <= 650
    val gap = if (short) 6.dp else 12.dp
    Column(Modifier.fillMaxWidth().background(AppColors.Card).padding(horizontal = if (compact) 12.dp else 16.dp)) {
        Spacer(Modifier.height(gap))
        SeatTimeField(from, until, enabled, onTime)
        Spacer(Modifier.height(gap))
        FieldRule()
        Row(Modifier.fillMaxWidth().padding(top = if (short) 0.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) {
            LineSvgIcon(LineIcons.PIN, AppColors.Ink2, size = 15.dp)
            Text("区域", Modifier.weight(1f).padding(start = 8.dp), color = AppColors.Ink2, fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold)
            Box(Modifier.clickable(enabled, role = Role.Button) { onAreas(allAreas) }
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp), contentAlignment = Alignment.CenterEnd) {
                Text("全选", color = if (selectedAreas.containsAll(allAreas)) AppColors.PrimaryInk else AppColors.Ink2,
                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        AreaChoices(selectedAreas, enabled, compact, onAreas)
        Spacer(Modifier.height(gap))
    }
}

@Composable
internal fun SeatTimeField(from: String, until: String, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    val short = LocalConfiguration.current.screenHeightDp <= 650
    val valueSize = if (LocalConfiguration.current.screenWidthDp <= 365) 24.sp else 26.sp
    val valueStyle = LocalTextStyle.current.copy(fontSize = valueSize, lineHeight = valueSize * 1.15f,
        fontWeight = FontWeight.SemiBold, color = AppColors.Ink)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val valueWidth = with(density) {
        maxOf(measurer.measure(from, valueStyle, softWrap = false).size.width,
            measurer.measure(until, valueStyle, softWrap = false).size.width).toDp()
    }
    BoxWithConstraints(Modifier.fillMaxWidth().clip(shape).background(AppColors.Cell).border(1.dp, AppColors.Line, shape)
        .testTag("seat-manual-time-field").semantics { contentDescription = "选择时段，$from 到 $until" }
        .clickable(enabled, role = Role.Button, onClick = onClick).heightIn(min = if (short) 62.dp else 70.dp)
        .padding(horizontal = 10.dp, vertical = if (short) 6.dp else 8.dp), contentAlignment = Alignment.Center) {
        @Composable fun Label(text: String, modifier: Modifier) {
            Text(text, modifier, textAlign = TextAlign.Center, fontSize = 14.sp, color = AppColors.Ink2)
        }
        @Composable fun Value(text: String, modifier: Modifier) {
            Text(text, modifier, textAlign = TextAlign.Center, style = valueStyle)
        }
        if (maxWidth < valueWidth * 2 + 44.dp) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("开始时间" to from, "结束时间" to until).forEach { (label, value) ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Label(label, Modifier.weight(1f))
                        Value(value, Modifier.width(valueWidth + 1.dp))
                    }
                }
            }
        } else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Label("开始时间", Modifier.weight(1f))
                Spacer(Modifier.width(44.dp))
                Label("结束时间", Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Value(from, Modifier.weight(1f))
                Box(Modifier.width(44.dp), contentAlignment = Alignment.Center) {
                    LineSvgIcon(FinderGlyph.ARROW, AppColors.Ink2, size = 18.dp)
                }
                Value(until, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun AreaChoices(selectedAreas: Set<String>, enabled: Boolean, compact: Boolean, onAreas: (Set<String>) -> Unit) {
    val font = if (compact) 12.sp else 13.sp
    val gap = if (compact) 4.dp else 6.dp
    val textStyle = LocalTextStyle.current.copy(fontSize = font, fontWeight = FontWeight.SemiBold)
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val minimum = with(density) { maxOf(48.dp, measurer.measure("北馆 2F", textStyle, softWrap = false).size.width.toDp() + 4.dp) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = ((maxWidth + gap) / (minimum + gap)).toInt().coerceIn(1, displayedAreas.size)
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            displayedAreas.chunked(columns).forEach { group ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    group.forEach { area ->
                        val picked = area.id in selectedAreas
                        val tile = RoundedCornerShape(9.dp)
                        Box(Modifier.weight(1f).clip(tile).background(if (picked) AppColors.PrimarySoft else AppColors.Cell)
                            .border(1.dp, if (picked) AppColors.Primary else AppColors.Line, tile)
                            .semantics { contentDescription = area.shortName }
                            .selectable(selected = picked, enabled = enabled, role = Role.Checkbox) {
                                val next = if (picked) selectedAreas - area.id else selectedAreas + area.id
                                if (next.isNotEmpty()) onAreas(next)
                            }.heightIn(min = 48.dp).padding(horizontal = 1.dp, vertical = 3.dp),
                            contentAlignment = Alignment.Center) {
                            Text(areaLabels.getValue(area.id), fontSize = font, lineHeight = font * 1.24f,
                                fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                                color = if (picked) AppColors.PrimaryInk else AppColors.Ink)
                        }
                    }
                    repeat(columns - group.size) { Spacer(Modifier.weight(1f)) }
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
    queryTicket: SeatQueryTicket?,
    onSelect: (TodaySeatCandidate) -> Unit,
    onLocate: () -> Unit,
    onOthers: (() -> Unit)?,
) {
    val selected = candidate?.takeIf { state == FinderState.CHOSEN }
    val rows = remember(choices) { choices.filter { it.segments.isNotEmpty() }.distinctBy { it.key } }
    // A list batch belongs to this exact read, not to the seat most recently selected
    // on the map. A fourth (or later) map choice must not replace the three visible cards.
    var batchStart by remember(queryTicket) { mutableIntStateOf(0) }
    val firstIndex = batchStart.coerceAtMost(((rows.size - 1).coerceAtLeast(0) / 3) * 3)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val statusTag = when (state) {
            FinderState.READY -> "seat-finder-ready"
            FinderState.LOOKING -> "seat-finder-looking"
            else -> "seat-finder-results"
        }
        FinderHeading(if (selected == null) "座位" else "推荐座位", statusTag,
            if (selected != null && rows.size > 3) ({
                batchStart = if (firstIndex + 3 < rows.size) firstIndex + 3 else 0
                onSelect(rows[batchStart])
            }) else null,
            onLocate)
        if (selected != null) {
            Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rows.subList(firstIndex, minOf(firstIndex + 3, rows.size)).forEach { seat ->
                    androidx.compose.runtime.key(seat.key) {
                        SeatRecommendation(seat, selected.key == seat.key) { onSelect(seat) }
                    }
                }
            }
            detail?.let { Text(it, color = AppColors.Ink2, fontSize = 13.sp) }
        } else if (state != FinderState.READY && state != FinderState.LOOKING) {
            val shape = RoundedCornerShape(14.dp)
            Row(Modifier.fillMaxWidth().clip(shape).background(AppColors.WarnBg).padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                LineSvgIcon(FinderGlyph.ALERT, AppColors.WarnInk, size = 19.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(headline.orEmpty(), Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite },
                        color = AppColors.WarnInk, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    detail?.let { Text(it, color = AppColors.Ink2, fontSize = 14.sp) }
                    onOthers?.let { FinderLink(if (state == FinderState.LATER) "其他座位" else "查询详情", it) }
                }
            }
        }
    }
}

internal object FinderGlyph {
    const val CHAIR = "M5 11V5a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2v6M5 11a2 2 0 0 0-2 2v2a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-2a2 2 0 0 0-2-2ZM6 17v4M18 17v4"
    const val MAP = "M3 6l6-3 6 3 6-3v15l-6 3-6-3-6 3V6Zm6-3v15m6-12v15"
    const val CHECK = "M5 12L10 17 19 7"
    const val ARROW = "M4 12h16m-6-6 6 6-6 6"
    const val ALERT = "M12 8v5m0 3v.2M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0Z"
}

@Composable
private fun FinderHeading(title: String, statusTag: String, onNext: (() -> Unit)?, onMap: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().testTag(statusTag)) {
        @Composable fun Title(modifier: Modifier) {
            Text(title, modifier.semantics { heading() }, color = AppColors.Ink,
                fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        @Composable fun Actions() {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onNext != null) FinderLink("换一批", onNext)
                val shape = RoundedCornerShape(12.dp)
                Row(Modifier.clip(shape).background(AppColors.Card).border(1.dp, AppColors.PrimarySoft, shape)
                    .clickable(role = Role.Button, onClick = onMap).heightIn(min = 48.dp)
                    .padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    LineSvgIcon(FinderGlyph.MAP, AppColors.PrimaryInk, size = 18.dp)
                    Text("座位地图", color = AppColors.PrimaryInk, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (maxWidth < (if (onNext == null) 190.dp else 265.dp) * LocalDensity.current.fontScale) {
            Column(Modifier.fillMaxWidth()) { Title(Modifier.fillMaxWidth()); Actions() }
        } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Title(Modifier.weight(1f)); Actions()
        }
    }
}

@Composable
private fun SeatRecommendation(item: TodaySeatCandidate, picked: Boolean, onSelect: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    val border by animateColorAsState(if (picked) AppColors.Primary else AppColors.Line,
        animationSpec = reflowSpec(), label = "seatRecommendationStroke")
    val tile by animateColorAsState(if (picked) AppColors.PrimarySoft else AppColors.Cell,
        animationSpec = reflowSpec(), label = "seatRecommendationChair")
    val compact = LocalConfiguration.current.screenWidthDp <= 365
    val short = LocalConfiguration.current.screenHeightDp <= 730
    // Occupancy can cover the full window even when a school quota trims the actual segments.
    val offered = remember(item.segments) {
        item.segments.sortedBy { it.startMinute }.fold(mutableListOf<Pair<Int, Int>>()) { ranges, segment ->
            val last = ranges.lastOrNull()
            if (last != null && segment.startMinute <= last.second)
                ranges[ranges.lastIndex] = last.first to maxOf(last.second, segment.endMinute)
            else ranges.add(segment.startMinute to segment.endMinute)
            ranges
        }.joinToString("、") { (from, until) -> "${SeatRules.formatMinute(from)}–${SeatRules.formatMinute(until)}" }
    }
    Row(Modifier.fillMaxWidth().clip(shape).background(AppColors.Card)
        .border(if (picked) 1.5.dp else 1.dp, border, shape)
        .testTag("seat-candidate-${item.key.areaId}-${item.key.seatNum}")
        .semantics { contentDescription = "${item.key.area.shortName} ${item.key.seatNum} 号，$offered" }
        .selectable(selected = picked, role = Role.RadioButton, onClick = onSelect)
        .heightIn(min = if (short) 68.dp else 76.dp)
        .padding(horizontal = if (compact) 11.dp else 15.dp, vertical = if (short) 9.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 13.dp)) {
        Box(Modifier.size(44.dp).background(tile, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
            LineSvgIcon(FinderGlyph.CHAIR, if (picked) AppColors.PrimaryInk else AppColors.Ink2, size = 25.dp)
        }
        Column(Modifier.weight(1f)) {
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${item.key.seatNum} 号", Modifier.alignByBaseline(), color = AppColors.Ink, fontSize = 20.sp,
                    lineHeight = 25.sp, fontWeight = FontWeight.Bold)
                Text(seatAreaLabel(item.key.area),
                    Modifier.alignByBaseline(), color = AppColors.Ink, fontSize = 16.sp,
                    lineHeight = 22.sp, fontWeight = FontWeight.Medium)
            }
            if (item.uncovered.isNotEmpty() && offered.isNotEmpty())
                Text("仅可约 $offered", color = AppColors.WarnInk, fontSize = 14.sp, lineHeight = 19.sp)
        }
        val circle = RoundedCornerShape(percent = 50)
        Box(Modifier.size(21.dp).clip(circle)
            .background(if (picked) AppColors.Primary else AppColors.Card)
            .border(2.dp, if (picked) AppColors.Primary else AppColors.Ink4, circle),
            contentAlignment = Alignment.Center) {
            if (picked) LineSvgIcon(FinderGlyph.CHECK, AppColors.OnPrimary, size = 15.dp, strokeWidth = 2.dp)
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
    } else FinderButton(primary, modifier = Modifier.fillMaxWidth().testTag("seat-finder-primary"), enabled = available, onClick = onPrimary)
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
