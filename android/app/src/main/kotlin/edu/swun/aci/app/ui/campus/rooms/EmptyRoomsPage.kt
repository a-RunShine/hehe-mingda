package edu.swun.aci.app.ui.campus.rooms

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.androidClickable
import edu.swun.aci.app.ui.app.cardShadow
import edu.swun.aci.app.ui.app.popup.SnackbarController
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.rooms.Campus
import edu.swun.aci.campus.rooms.EmptyRoomBoard
import edu.swun.aci.campus.rooms.EmptyRoomBuilding
import edu.swun.aci.campus.rooms.EmptyRoomQuery
import edu.swun.aci.campus.rooms.SlotRange
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 空教室页的导航入口描述。#356 的首页图标坞与课表胶囊打开的是同一个页面，
 * 不应各自再建一份标题或返回路径。
 */
object EmptyRoomsRoute {
    const val TITLE: String = "空闲教室"
}

/**
 * 空闲教室二级页（#351）。
 *
 * 入口：课表页右上角「空教室」胶囊；首页图标坞由 #356 接线，二者渲染同一个
 * [EmptyRoomsPage]。页面只做 `Readout<EmptyRoomBoard>` → 文案的一次映射：
 * 分组、排序、新鲜度都在 `:core-campus`，这里不重算。
 *
 * 交互：切换校区 / 日期 / 节次先显示至少 [EmptyRoomsPresentation.SKELETON_MILLIS]
 * 的骨架屏，再落真实数据；点教室号只做轻选中和轻提示。
 */
@Composable
fun EmptyRoomsPage(
    load: suspend (EmptyRoomQuery, Instant) -> Readout<EmptyRoomBoard>,
    onBack: () -> Unit,
    snackbars: SnackbarController,
    modifier: Modifier = Modifier,
    onVerify: suspend () -> Boolean = { false },
) {
    val zone = remember { ZoneId.systemDefault() }
    val nowTime = remember { LocalTime.now(zone) }
    val today = remember { LocalDate.now(zone) }

    var campus by remember { mutableStateOf(Campus.AIRPORT) }
    var dayOffset by remember { mutableIntStateOf(0) }
    var selectedBand by remember { mutableStateOf<Int?>(null) }
    var selectedPair by remember { mutableIntStateOf(EmptyRoomsFilters.currentPairIndex(nowTime)) }
    var slot by remember { mutableStateOf(SlotRange.currentPairAt(nowTime)) }
    var pickedRoom by remember { mutableStateOf<String?>(null) }

    var request by remember { mutableStateOf(LoadRequest(id = 0, forceRefresh = false)) }
    var loading by remember { mutableStateOf(true) }
    var readout by remember { mutableStateOf<Readout<EmptyRoomBoard>?>(null) }
    var verifying by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun reload(forceRefresh: Boolean) {
        // 同一帧内先切到骨架屏：否则条件变化后、effect 启动前会闪一下旧数据。
        loading = true
        request = LoadRequest(request.id + 1, forceRefresh)
    }

    fun selectBand(band: Int) {
        selectedBand = band
        slot = SlotRange.halfDays[band]
        pickedRoom = null
        reload(forceRefresh = false)
    }

    fun selectPair(pair: Int) {
        selectedBand = null
        selectedPair = pair
        slot = SlotRange.pairs[pair]
        pickedRoom = null
        reload(forceRefresh = false)
    }

    fun nextSlot() {
        val current = EmptyRoomsFilters.currentPairIndex(nowTime)
        val fromPair = SlotRange.pairs.indexOf(slot).takeIf { it >= 0 } ?: current
        selectPair((fromPair + 1) % SlotRange.pairs.size)
    }

    LaunchedEffect(campus, dayOffset, slot, request.id) {
        loading = true
        val query = EmptyRoomQuery(
            campus = campus,
            date = today.plusDays(dayOffset.toLong()),
            slot = slot,
            forceRefresh = request.forceRefresh,
        )
        val startedAt = System.currentTimeMillis()
        val result = try {
            load(query, Instant.now())
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (_: Exception) {
            Readout.Failed(edu.swun.aci.campus.ReadoutReason.TRANSPORT)
        }
        val elapsed = System.currentTimeMillis() - startedAt
        val remaining = EmptyRoomsPresentation.SKELETON_MILLIS - elapsed
        if (remaining > 0) delay(remaining)
        readout = result
        loading = false
    }

    Column(
        modifier
            .fillMaxSize()
            .background(AppColors.Page)
            .statusBarsPadding(),
    ) {
        RoomsTopBar(onBack = onBack)

        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 32.dp),
        ) {
            val view = if (loading) EmptyRoomsView.Loading else readout?.let {
                EmptyRoomsPresentation.present(it, EmptyRoomQuery(campus, today.plusDays(dayOffset.toLong()), slot))
            }
            RoomsSummary(
                title = EmptyRoomsSummary.title(dayOffset, slot),
                campus = campus,
                view = view,
            )
            FilterRow(
                campus = campus,
                dayOffset = dayOffset,
                onCampus = {
                    if (campus != it) {
                        campus = it
                        pickedRoom = null
                        reload(forceRefresh = false)
                    }
                },
                onDay = {
                    if (dayOffset != it) {
                        dayOffset = it
                        pickedRoom = null
                        reload(forceRefresh = false)
                    }
                },
            )
            SlotFilter(
                selectedBand = selectedBand,
                selectedPair = selectedPair,
                currentPair = EmptyRoomsFilters.currentPairIndex(nowTime),
                onBand = ::selectBand,
                onPair = ::selectPair,
            )
            Box(Modifier.padding(horizontal = 16.dp).padding(top = 12.dp)) {
                when (view) {
                    null, EmptyRoomsView.Loading -> SkeletonCards()
                    is EmptyRoomsView.Content -> RoomList(
                        view = view,
                        pickedRoom = pickedRoom,
                        onPick = { building, room ->
                            pickedRoom = building + " " + room
                            snackbars.show("$building $room 现在空着")
                        },
                        onRefresh = { reload(forceRefresh = true) },
                    )
                    is EmptyRoomsView.Empty -> EmptyCard(view) { nextSlot() }
                    is EmptyRoomsView.Notice -> NoticeCard(
                        view = view,
                        busy = verifying,
                        onAction = {
                            when (view.action) {
                                RoomsAction.NEXT_SLOT -> nextSlot()
                                RoomsAction.RELOAD, RoomsAction.REFRESH, RoomsAction.RETRY ->
                                    reload(forceRefresh = true)
                                RoomsAction.VERIFY -> scope.launch {
                                    verifying = true
                                    val verified = try {
                                        onVerify()
                                    } catch (c: kotlinx.coroutines.CancellationException) {
                                        throw c
                                    } catch (_: Exception) {
                                        false
                                    } finally {
                                        verifying = false
                                    }
                                    if (verified) {
                                        reload(forceRefresh = true)
                                    } else {
                                        snackbars.show("验证还没完成")
                                    }
                                }
                                RoomsAction.NONE -> Unit
                            }
                        },
                    )
                }
            }
            Text(
                "空闲教室按教务课表推算，临时调课可能不准",
                color = AppColors.Ink5,
                fontSize = 10.sp,
                lineHeight = 16.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 15.dp),
            )
        }
    }
}

private data class LoadRequest(val id: Int, val forceRefresh: Boolean)

@Composable
private fun RoomsTopBar(onBack: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 16.dp, top = 6.dp, bottom = 6.dp)
            .height(44.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(10.dp))
                .androidClickable(onBack),
            contentAlignment = Alignment.Center,
        ) {
            Text("‹", color = AppColors.Ink2, fontSize = 26.sp, fontWeight = FontWeight.Light)
        }
        Spacer(Modifier.width(2.dp))
        Text(EmptyRoomsRoute.TITLE, color = AppColors.Ink, fontSize = 16.sp, fontWeight = FontWeight(650))
    }
}

@Composable
private fun RoomsSummary(title: String, campus: Campus, view: EmptyRoomsView?) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 2.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = AppColors.Ink, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(2.dp))
            Text(
                "${campus.label}校区 · 按教学楼分组",
                color = AppColors.Ink4,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Text(
            countText(view),
            color = if (view is EmptyRoomsView.Content) AppColors.OkInk else AppColors.Ink4,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

private fun countText(view: EmptyRoomsView?): String = when (view) {
    null, EmptyRoomsView.Loading -> "正在读取…"
    is EmptyRoomsView.Content -> "共 ${view.total} 间空着"
    is EmptyRoomsView.Empty -> "0 间空着"
    is EmptyRoomsView.Notice -> ""
}

@Composable
private fun FilterRow(
    campus: Campus,
    dayOffset: Int,
    onCampus: (Campus) -> Unit,
    onDay: (Int) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Campus.entries.forEach { option ->
                FilterChip(
                    text = option.label,
                    selected = option == campus,
                    modifier = Modifier.weight(1f),
                    onClick = { onCampus(option) },
                )
            }
        }
        Row(
            Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(AppColors.Raised)
                .padding(2.dp),
            horizontalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            DayChip("今天", dayOffset == 0) { onDay(0) }
            DayChip("明天", dayOffset == 1) { onDay(1) }
        }
    }
}

@Composable
private fun FilterChip(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Text(
        text,
        color = if (selected) AppColors.OnPrimary else AppColors.Ink3,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) AppColors.Primary else AppColors.Raised)
            .androidClickable(onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
    )
}

@Composable
private fun DayChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text,
        color = if (selected) AppColors.OnPrimary else AppColors.Ink3,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) AppColors.Primary else AppColors.Raised)
            .androidClickable(onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
    )
}

@Composable
private fun SlotFilter(
    selectedBand: Int?,
    selectedPair: Int,
    currentPair: Int,
    onBand: (Int) -> Unit,
    onPair: (Int) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        EmptyRoomsFilters.rows.forEachIndexed { bandIndex, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                row.forEach { choice ->
                    val isBand = choice.isBand
                    val selected = if (isBand) {
                        selectedBand == bandIndex
                    } else {
                        selectedBand == null && selectedPair == choice.index
                    }
                    SlotChip(
                        text = choice.label,
                        selected = selected,
                        showCurrent = !isBand && choice.index == currentPair,
                        modifier = Modifier.weight(if (isBand) 1.06f else 1f),
                        onClick = {
                            if (isBand) onBand(choice.index) else onPair(choice.index)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SlotChip(
    text: String,
    selected: Boolean,
    showCurrent: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) AppColors.Primary else AppColors.Raised)
            .androidClickable(onClick)
            .padding(horizontal = 5.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showCurrent) {
            Box(
                Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(if (selected) AppColors.OnPrimary else AppColors.Primary),
            )
            Spacer(Modifier.width(4.dp))
        }
        Text(
            text,
            color = if (selected) AppColors.OnPrimary else AppColors.Ink3,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun RoomList(
    view: EmptyRoomsView.Content,
    pickedRoom: String?,
    onPick: (String, String) -> Unit,
    onRefresh: () -> Unit,
) {
    Column {
        if (view.staleNote != null && view.refreshLabel != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(11.dp))
                    .background(AppColors.WarnBg)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    view.staleNote,
                    color = AppColors.WarnInk,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    view.refreshLabel,
                    color = AppColors.WarnInk,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .androidClickable(onRefresh)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        view.buildings.forEach { building ->
            BuildingCard(building, pickedRoom, onPick)
        }
    }
}

@Composable
private fun BuildingCard(
    building: EmptyRoomBuilding,
    pickedRoom: String?,
    onPick: (String, String) -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 11.dp)
            .cardShadow(shape, 10.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 15.dp, bottom = 11.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    building.name,
                    color = AppColors.Ink,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                if (building.area.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        building.area,
                        color = AppColors.Ink5,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            Text(
                "空 ${building.roomCount} 间",
                color = AppColors.PrimaryInk,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
            )
        }
        building.floors.forEachIndexed { index, floor ->
            if (index > 0) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    floor.label,
                    color = AppColors.Ink4,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.width(30.dp),
                )
                Column(Modifier.weight(1f)) {
                    floor.rooms.chunked(4).forEach { rowRooms ->
                        Row(Modifier.fillMaxWidth()) {
                            rowRooms.forEach { room ->
                                RoomCell(
                                    text = room,
                                    selected = pickedRoom == building.name + " " + room,
                                    modifier = Modifier.weight(1f),
                                    onClick = { onPick(building.name, room) },
                                )
                            }
                            repeat(4 - rowRooms.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoomCell(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(modifier, contentAlignment = Alignment.CenterStart) {
        Text(
            text,
            color = if (selected) AppColors.PrimaryInk else AppColors.Ink2,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(if (selected) AppColors.PrimarySoft else AppColors.Card)
                .androidClickable(onClick)
                .padding(horizontal = 7.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun EmptyCard(view: EmptyRoomsView.Empty, onAction: () -> Unit) {
    NoticeSurface(
        title = view.title,
        message = view.message,
        actionLabel = view.actionLabel,
        action = view.action,
        busy = false,
        onAction = onAction,
    )
}

@Composable
private fun NoticeCard(view: EmptyRoomsView.Notice, busy: Boolean, onAction: () -> Unit) {
    NoticeSurface(
        title = view.title,
        message = view.message,
        actionLabel = view.actionLabel,
        action = view.action,
        busy = busy,
        onAction = onAction,
    )
}

@Composable
private fun NoticeSurface(
    title: String,
    message: String,
    actionLabel: String,
    action: RoomsAction,
    busy: Boolean,
    onAction: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 11.dp)
            .cardShadow(shape, 10.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(horizontal = 20.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            title,
            color = AppColors.Ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.ExtraBold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(7.dp))
        Text(
            message,
            color = AppColors.Ink4,
            fontSize = 11.5.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        val enabled = !busy
        Text(
            if (busy) "正在验证…" else actionLabel,
            color = if (enabled) AppColors.OnPrimary else AppColors.Ink4,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (enabled) AppColors.Primary else AppColors.Sel)
                .androidClickable { if (enabled) onAction() }
                .padding(vertical = 12.dp),
        )
        if (action == RoomsAction.VERIFY) {
            Spacer(Modifier.height(10.dp))
            Text(
                "验证只用于恢复校园登录，不会读取其他信息",
                color = AppColors.Ink5,
                fontSize = 10.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun SkeletonCards() {
    val transition = rememberInfiniteTransition(label = "rooms-skeleton")
    val alpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.9f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 750),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "rooms-skeleton-alpha",
    )
    Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
        repeat(3) { index ->
            val shape = RoundedCornerShape(18.dp)
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(AppColors.Card)
                    .border(1.dp, AppColors.CardLine, shape)
                    .padding(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SkeletonBar(width = if (index == 1) 64.dp else 86.dp, alpha = alpha)
                    Spacer(Modifier.weight(1f))
                    SkeletonBar(width = 48.dp, alpha = alpha)
                }
                repeat(2) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SkeletonBar(width = 24.dp, alpha = alpha)
                        Spacer(Modifier.width(12.dp))
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            repeat(4) {
                                SkeletonBar(width = 0.dp, alpha = alpha, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SkeletonBar(width: androidx.compose.ui.unit.Dp, alpha: Float, modifier: Modifier = Modifier) {
    Box(
        modifier
            .then(if (width > 0.dp) Modifier.width(width) else Modifier)
            .height(11.dp)
            .clip(RoundedCornerShape(5.dp))
            .graphicsLayer { this.alpha = alpha }
            .background(AppColors.Sel),
    )
}
