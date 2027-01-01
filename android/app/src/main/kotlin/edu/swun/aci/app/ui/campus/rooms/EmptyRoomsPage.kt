package edu.swun.aci.app.ui.campus.rooms

import edu.swun.aci.app.ui.app.motion.ReflowSlot
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.LineIcons
import edu.swun.aci.app.ui.app.LineSvgIcon
import edu.swun.aci.app.ui.app.MonoFont
import edu.swun.aci.app.ui.app.SecondaryTopBar
import edu.swun.aci.app.ui.app.UiPreferences
import edu.swun.aci.app.ui.app.androidClickable
import edu.swun.aci.app.ui.app.cardShadow
import edu.swun.aci.app.ui.app.hehe.HeheExpression
import edu.swun.aci.app.ui.app.hehe.HeheMascot
import edu.swun.aci.app.ui.app.hehe.HeheMascotMapper
import edu.swun.aci.app.ui.app.hehe.HehePullToRefreshBox
import edu.swun.aci.app.ui.app.popup.BottomSheetRequest
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.app.popup.SnackbarController
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.rooms.Campus
import edu.swun.aci.campus.rooms.EmptyRoomBoard
import edu.swun.aci.campus.rooms.EmptyRoomBuilding
import edu.swun.aci.campus.rooms.EmptyRoomQuery
import edu.swun.aci.campus.rooms.SlotRange
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * 空教室页的导航入口描述。#356 的首页图标坞与课表胶囊打开的是同一个页面，
 * 不应各自再建一份标题或返回路径。
 */
object EmptyRoomsRoute {
    const val TITLE: String = "空闲教室"
}

/** 定位子视图的目标：楼栋 + 楼层 + 可选目标教室。 */
private data class LocateTarget(
    val building: String,
    val floor: String?,
    val room: String? = null,
    val fromSearch: Boolean = false,
)

/** 正在打开教室详情弹层的教室。 */
private data class SheetRoom(
    val building: String,
    val floor: String,
    val room: String,
)

/**
 * 空闲教室二级页（#351 / #355 方向 C）。
 *
 * 入口：课表页右上角「空教室」胶囊与首页图标坞（#356）共用同一个页面。页面只做
 * `Readout<EmptyRoomBoard>` → 视图的映射：分组、排序、新鲜度都在 `:core-campus`，这里不重算。
 *
 * 交互：首屏大搜索框（楼栋简称 / 教室号 / 楼层区域）→ 筛选药丸 → 收藏与最近 → 按楼栋直达
 * 瓷砖宫格；搜索后正文切成「教学楼 / 楼层区域 / 教室」分组，点结果进入单层定位视图。
 * 切换校区 / 日期 / 节次只在查询期间显示骨架屏，不为动效扣留已经取到的结果；
 * 教学楼 / 楼层筛选只对当前 board 本地过滤；收藏与最近持久化在 [UiPreferences]。
 */
@Composable
fun EmptyRoomsPage(
    load: suspend (EmptyRoomQuery, Instant) -> Readout<EmptyRoomBoard>,
    onBack: () -> Unit,
    snackbars: SnackbarController,
    modifier: Modifier = Modifier,
    onVerify: suspend () -> Boolean = { false },
    backLabel: String = "首页",
    clock: Clock = Clock.systemDefaultZone(),
) {
    val now = rememberRoomsNow(clock)
    val nowTime = now.toLocalTime()
    val today = now.toLocalDate()
    val context = LocalContext.current
    val favoriteStore = remember { EmptyRoomsFavoriteStore(UiPreferences(context)) }

    var campus by remember { mutableStateOf(Campus.AIRPORT) }
    var dayOffset by remember { mutableIntStateOf(0) }
    var selectedBand by remember { mutableStateOf<Int?>(null) }
    var selectedPair by remember { mutableIntStateOf(EmptyRoomsFilters.currentPairIndex(nowTime)) }
    var slot by remember { mutableStateOf(SlotRange.currentPairAt(nowTime)) }
    var localFilter by remember { mutableStateOf(EmptyRoomsLocalFilter()) }
    var query by remember { mutableStateOf("") }
    var filterOpen by remember { mutableStateOf(false) }
    var favorites by remember { mutableStateOf(favoriteStore.load()) }

    val currentQuery = EmptyRoomQuery(campus, today.plusDays(dayOffset.toLong()), slot)
    var request by remember { mutableStateOf(LoadRequest()) }
    val resultOwner = remember(currentQuery, request) { mutableStateOf<Readout<EmptyRoomBoard>?>(null) }
    val readout = resultOwner.value
    val loading = readout == null
    val pullRefreshing = loading && request.query == currentQuery && request.fromPull
    var locate by remember(currentQuery) { mutableStateOf<LocateTarget?>(null) }
    var sheetRoom by remember(currentQuery, request) { mutableStateOf<SheetRoom?>(null) }
    var verifying by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val popups = LocalPopupController.current

    fun reload(forceRefresh: Boolean, fromPull: Boolean = false) {
        request = LoadRequest(request.id + 1, currentQuery, forceRefresh, fromPull)
    }

    fun selectBand(band: Int) {
        selectedBand = band
        slot = SlotRange.halfDays[band]
        reload(forceRefresh = false)
    }

    fun selectPair(pair: Int) {
        selectedBand = null
        selectedPair = pair
        slot = SlotRange.pairs[pair]
        reload(forceRefresh = false)
    }

    fun nextSlot() {
        val current = EmptyRoomsFilters.currentPairIndex(nowTime)
        val fromPair = SlotRange.pairs.indexOf(slot).takeIf { it >= 0 } ?: current
        selectPair((fromPair + 1) % SlotRange.pairs.size)
    }

    fun updateFavorites(next: EmptyRoomsFavorites) {
        favorites = next
        favoriteStore.save(next)
    }

    fun rememberRecent(building: String, room: String) {
        updateFavorites(
            favorites.pushRecent(EmptyRoomsRoomRef(campus, building, room)),
        )
    }

    LaunchedEffect(resultOwner) {
        val query = currentQuery.copy(forceRefresh = request.query == currentQuery && request.forceRefresh)
        val result = try {
            load(query, clock.instant())
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (_: Exception) {
            Readout.Failed(edu.swun.aci.campus.ReadoutReason.TRANSPORT)
        }
        currentCoroutineContext().ensureActive()
        resultOwner.value = result
    }

    val view = readout?.let { EmptyRoomsPresentation.present(it, currentQuery) } ?: EmptyRoomsView.Loading
    val content = view as? EmptyRoomsView.Content
    val filtered = content?.let { localFilter.reduceContent(it) }

    Column(
        modifier
            .fillMaxSize()
            .background(AppColors.Page)
            .statusBarsPadding(),
    ) {
        val filteredCount = if (localFilter.isActive) (filtered?.total ?: 0) else null
        val roomCount = countText(view, filteredCount)
        val roomCountOk = view is EmptyRoomsView.Content && (filteredCount ?: 1) > 0
        SecondaryTopBar(
            title = EmptyRoomsRoute.TITLE,
            backLabel = backLabel,
            onBack = onBack,
            trailing = if (roomCount.isNotEmpty()) {
                {
                    Text(
                        roomCount,
                        color = if (roomCountOk) AppColors.OkInk else AppColors.Ink4,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
            } else {
                null
            },
        )

        val scrollState = rememberScrollState()
        val scrollContent: @Composable ColumnScope.() -> Unit = {
            if (view is EmptyRoomsView.Content && view.staleNote != null && view.refreshLabel != null) {
                StaleBanner(
                    note = view.staleNote,
                    refreshLabel = view.refreshLabel,
                    onRefresh = { reload(forceRefresh = true) },
                )
            }

            if (locate == null) {
                SearchBox(
                    query = query,
                    onQueryChange = { query = it },
                    onClear = { query = "" },
                )
                FilterPills(
                    campus = campus,
                    dayOffset = dayOffset,
                    slot = slot,
                    currentPair = EmptyRoomsFilters.currentPairIndex(nowTime),
                    localCount = localFilter.activeCount,
                    onClick = { filterOpen = true },
                )
            }

            Box(Modifier.padding(horizontal = 16.dp).padding(top = 12.dp)) {
                when {
                    locate != null && content != null -> LocateView(
                        target = locate!!,
                        board = content.buildings,
                        campus = campus,
                        favorites = favorites,
                        onBack = { locate = null },
                        onFloor = { floor -> locate = locate!!.copy(floor = floor, room = null) },
                        onRoom = { floor, room ->
                            val current = locate!!
                            locate = current.copy(floor = floor, room = room)
                            rememberRecent(current.building, room)
                            sheetRoom = SheetRoom(current.building, floor, room)
                        },
                        onToggleRoom = { room ->
                            val current = locate!!
                            updateFavorites(
                                favorites.toggleRoom(EmptyRoomsRoomRef(campus, current.building, room)),
                            )
                        },
                        onToggleBuilding = {
                            updateFavorites(
                                favorites.toggleBuilding(EmptyRoomsBuildingRef(campus, locate!!.building)),
                            )
                        },
                    )
                    view is EmptyRoomsView.Loading -> SkeletonCards()
                    view is EmptyRoomsView.Empty -> EmptyCard(view) { nextSlot() }
                    view is EmptyRoomsView.Notice -> NoticeCard(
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
                    filtered == null -> FilteredEmptyCard(onClear = { localFilter = EmptyRoomsLocalFilter() })
                    query.isNotBlank() -> SearchResults(
                        board = filtered.buildings,
                        query = query,
                        campus = campus,
                        favorites = favorites,
                        onClear = { query = "" },
                        onBuilding = { building, code ->
                            val floors = building.floors.map { it.label }
                            val favFloor = floors.firstOrNull { floor ->
                                val rooms = building.floors.firstOrNull { it.label == floor }?.rooms.orEmpty()
                                rooms.any { favorites.isFavoriteRoom(campus, building.name, it) }
                            }
                            locate = LocateTarget(
                                building = building.name,
                                floor = favFloor ?: floors.firstOrNull(),
                                fromSearch = true,
                            )
                        },
                        onRegion = { building, floor ->
                            locate = LocateTarget(building.name, floor, fromSearch = true)
                        },
                        onRoom = { building, floor, room ->
                            locate = LocateTarget(building.name, floor, room, fromSearch = true)
                            rememberRecent(building.name, room)
                        },
                        onToggleBuilding = { building ->
                            updateFavorites(
                                favorites.toggleBuilding(EmptyRoomsBuildingRef(campus, building)),
                            )
                        },
                        onToggleRoom = { building, room ->
                            updateFavorites(
                                favorites.toggleRoom(EmptyRoomsRoomRef(campus, building, room)),
                            )
                        },
                        codeOf = { EmptyRoomsCodes.codeOf(it) },
                    )
                    else -> HomeContent(
                        buildings = filtered.buildings,
                        campus = campus,
                        favorites = favorites,
                        onBuilding = { building ->
                            val floors = building.floors.map { it.label }
                            val favFloor = floors.firstOrNull { floor ->
                                val rooms = building.floors.firstOrNull { it.label == floor }?.rooms.orEmpty()
                                rooms.any { favorites.isFavoriteRoom(campus, building.name, it) }
                            }
                            locate = LocateTarget(
                                building = building.name,
                                floor = favFloor ?: floors.firstOrNull(),
                            )
                        },
                        onLocateRef = { ref, floor ->
                            if (findRoomFloor(content.buildings, ref.building, ref.room) == null) {
                                snackbars.show("${ref.building} ${ref.room} 本时段不空")
                            } else {
                                locate = LocateTarget(ref.building, floor, ref.room)
                                rememberRecent(ref.building, ref.room)
                            }
                        },
                        onLocateBuildingRef = { ref ->
                            val building = content.buildings.firstOrNull { it.name == ref.building }
                            if (building == null) {
                                snackbars.show("${ref.building} 本时段没有空教室")
                            } else {
                                locate = LocateTarget(
                                    building = building.name,
                                    floor = building.floors.firstOrNull()?.label,
                                )
                            }
                        },
                        onToggleRoom = { building, room ->
                            updateFavorites(
                                favorites.toggleRoom(EmptyRoomsRoomRef(campus, building, room)),
                            )
                        },
                        onToggleBuilding = { building ->
                            updateFavorites(
                                favorites.toggleBuilding(EmptyRoomsBuildingRef(campus, building)),
                            )
                        },
                        board = content?.buildings ?: filtered.buildings,
                    )
                }
            }
            Text(
                "空闲教室按教务课表推算，临时调课可能不准",
                color = AppColors.Ink4,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 15.dp),
            )
        }
        HehePullToRefreshBox(
            isRefreshing = pullRefreshing,
            onRefresh = { reload(forceRefresh = true, fromPull = true) },
            modifier = Modifier.fillMaxWidth().weight(1f),
            enabled = locate == null,
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(bottom = 32.dp),
                content = scrollContent,
            )
        }
    }

    if (filterOpen) {
        RoomsFilterSheet(
            openCampus = campus,
            openDayOffset = dayOffset,
            openSelectedBand = selectedBand,
            openSelectedPair = selectedPair,
            openSlot = slot,
            openFilter = localFilter,
            buildingOptions = content?.buildings.orEmpty(),
            floorOptions = EmptyRoomsLocalFilter.floorOptions(content?.buildings.orEmpty()),
            popups = popups,
            onDismiss = { filterOpen = false },
            onApply = { draft ->
                val queryChanged = draft.campus != campus || draft.dayOffset != dayOffset || draft.slot != slot
                campus = draft.campus
                dayOffset = draft.dayOffset
                selectedBand = draft.selectedBand
                selectedPair = draft.selectedPair
                slot = draft.slot
                localFilter = EmptyRoomsLocalFilter(draft.buildings.toSet(), draft.floors.toSet())
                locate = null
                if (queryChanged) reload(forceRefresh = false)
            },
        )
    }

    sheetRoom?.let { target ->
        val building = content?.let { c ->
            c.buildings.firstOrNull { it.name == target.building }
        }
        val roomExists = building?.floors?.firstOrNull { it.label == target.floor }?.rooms?.contains(target.room) == true
        RoomsRoomSheet(
            target = target,
            campus = campus,
            codeOfBuilding = building?.let { EmptyRoomsCodes.codeOf(it) },
            roomExists = roomExists,
            isFavorite = favorites.isFavoriteRoom(campus, target.building, target.room),
            popups = popups,
            onDismiss = { sheetRoom = null },
            onToggleFavorite = {
                updateFavorites(
                    favorites.toggleRoom(EmptyRoomsRoomRef(campus, target.building, target.room)),
                )
            },
        )
    }
}

private data class LoadRequest(
    val id: Int = 0,
    val query: EmptyRoomQuery? = null,
    val forceRefresh: Boolean = false,
    val fromPull: Boolean = false,
)

@Composable
private fun rememberRoomsNow(clock: Clock): LocalDateTime {
    val now = remember(clock) {
        mutableStateOf(LocalDateTime.now(clock).truncatedTo(ChronoUnit.MINUTES))
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, clock) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                now.value = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MINUTES)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(clock) {
        while (true) {
            val instant = clock.instant()
            now.value = LocalDateTime.ofInstant(instant, clock.zone).truncatedTo(ChronoUnit.MINUTES)
            delay(60_000L - Math.floorMod(instant.toEpochMilli(), 60_000L))
        }
    }
    return now.value
}

private fun countText(view: EmptyRoomsView?, filteredTotal: Int?): String = when (view) {
    null, EmptyRoomsView.Loading -> "正在读取…"
    is EmptyRoomsView.Content -> if (filteredTotal != null) "筛选后 $filteredTotal 间" else "共 ${view.total} 间空着"
    is EmptyRoomsView.Empty -> "0 间空着"
    is EmptyRoomsView.Notice -> ""
}

@Composable
private fun StaleBanner(note: String, refreshLabel: String, onRefresh: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 12.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(AppColors.WarnBg)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            note,
            color = AppColors.WarnInk,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        Text(
            refreshLabel,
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

@Composable
private fun SearchBox(
    query: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 12.dp)
            .cardShadow(shape, 6.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(if (focused) 1.5.dp else 1.dp, if (focused) AppColors.Primary else AppColors.CardLine, shape)
            .padding(start = 14.dp, end = 8.dp)
            .height(48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LineSvgIcon(
            pathData = LineIcons.SEARCH,
            color = AppColors.Ink4,
            size = 18.dp,
            strokeWidth = 1.9.dp,
        )
        Spacer(Modifier.width(9.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(
                    color = AppColors.Ink,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                ),
                cursorBrush = SolidColor(AppColors.Primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                interactionSource = interaction,
                decorationBox = { inner ->
                    Box {
                        if (query.isEmpty()) {
                            Text(
                                "搜楼栋、教室号或楼层",
                                color = AppColors.Ink4,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        inner()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            Box(
                Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(AppColors.Sel)
                    .androidClickable(onClear)
                    .semantics { contentDescription = "清除搜索" },
                contentAlignment = Alignment.Center,
            ) {
                LineSvgIcon(
                    pathData = LineIcons.CLOSE,
                    color = AppColors.Ink3,
                    size = 11.dp,
                    strokeWidth = 2.4.dp,
                )
            }
        }
    }
}

@Composable
private fun FilterPills(
    campus: Campus,
    dayOffset: Int,
    slot: SlotRange,
    currentPair: Int,
    localCount: Int,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterPill(text = "${campus.label}校区", primary = true, onClick = onClick)
        FilterPill(text = if (dayOffset == 0) "今天" else "明天", onClick = onClick)
        val isCurrent = SlotRange.pairs.indexOf(slot) == currentPair
        FilterPill(text = EmptyRoomsSummary.slotLabel(slot), showDot = isCurrent, onClick = onClick)
        FilterPill(
            text = if (localCount > 0) "筛选 $localCount" else "筛选",
            primary = localCount > 0,
            onClick = onClick,
        )
    }
}

@Composable
private fun FilterPill(
    text: String,
    primary: Boolean = false,
    showDot: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (primary) AppColors.PrimarySoft else AppColors.Sel)
            .androidClickable(onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (showDot) {
            Box(
                Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(if (primary) AppColors.PrimaryInk else AppColors.Primary),
            )
        }
        Text(
            text,
            color = if (primary) AppColors.PrimaryInk else AppColors.Ink2,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun SectionHead(title: String, count: String? = null) {
    Row(
        Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(title, color = AppColors.Ink, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
        if (count != null) {
            Spacer(Modifier.width(5.dp))
            Text(count, color = AppColors.Ink4, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun StarButton(
    on: Boolean,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .size(34.dp)
            .clip(RoundedCornerShape(9.dp))
            .androidClickable(onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        LineSvgIcon(
            pathData = LineIcons.STAR,
            color = if (on) AppColors.Primary else AppColors.Ink4,
            size = 17.dp,
            strokeWidth = 1.9.dp,
            filled = on,
        )
    }
}

@Composable
private fun HomeContent(
    buildings: List<EmptyRoomBuilding>,
    board: List<EmptyRoomBuilding>,
    campus: Campus,
    favorites: EmptyRoomsFavorites,
    onBuilding: (EmptyRoomBuilding) -> Unit,
    onLocateRef: (EmptyRoomsRoomRef, String?) -> Unit,
    onLocateBuildingRef: (EmptyRoomsBuildingRef) -> Unit,
    onToggleRoom: (String, String) -> Unit,
    onToggleBuilding: (String) -> Unit,
) {
    val campusRooms = favorites.rooms.filter { it.campus == campus }
    val campusBuildings = favorites.buildings.filter { it.campus == campus }
    val campusRecents = favorites.recents.filter { it.campus == campus }.take(3)

    Column(Modifier.fillMaxWidth()) {
    SectionHead("收藏与最近")
    ReflowSlot {
        if (campusRooms.isEmpty() && campusBuildings.isEmpty()) {
            HomeHintCard("还没有收藏")
        } else {
            FavoriteCards(
                rooms = campusRooms,
                buildings = campusBuildings,
                board = board,
                campus = campus,
                onRoom = { ref ->
                    val floor = findRoomFloor(board, ref.building, ref.room) ?: ref.floorLabel()
                    onLocateRef(ref, floor)
                },
                onBuilding = onLocateBuildingRef,
                onToggleRoom = onToggleRoom,
                onToggleBuilding = onToggleBuilding,
            )
        }
    }
    ReflowSlot {
        if (campusRecents.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                campusRecents.forEach { ref ->
                    val code = board.firstOrNull { it.name == ref.building }?.let { EmptyRoomsCodes.codeOf(it) }
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(AppColors.Sel)
                            .androidClickable { onLocateRef(ref, ref.floorLabel()) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        LineSvgIcon(
                            pathData = LineIcons.CLOCK,
                            color = AppColors.Ink4,
                            size = 12.dp,
                            strokeWidth = 1.8.dp,
                        )
                        Text(
                            listOfNotNull(code, shortRoomName(ref.room, code)).joinToString(" "),
                            color = AppColors.Ink2,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }

    val ordered = orderBuildingsForHome(buildings, campusBuildings.map { it.building }.toSet())
    val maxRoomCount = ordered.maxOfOrNull { it.roomCount } ?: 0
    SectionHead("按楼栋直达", "${ordered.size} 栋")
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        ordered.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                row.forEach { building ->
                    BuildingTile(
                        building = building,
                        maxRoomCount = maxRoomCount,
                        favorite = favorites.isFavoriteBuilding(campus, building.name),
                        onClick = { onBuilding(building) },
                        onToggleFavorite = { onToggleBuilding(building.name) },
                        modifier = Modifier.weight(1f),
                    )
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
    }
}

@Composable
private fun HomeHintCard(text: String) {
    val shape = RoundedCornerShape(17.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(horizontal = 14.dp, vertical = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = AppColors.Ink4, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun FavoriteCards(
    rooms: List<EmptyRoomsRoomRef>,
    buildings: List<EmptyRoomsBuildingRef>,
    board: List<EmptyRoomBuilding>,
    campus: Campus,
    onRoom: (EmptyRoomsRoomRef) -> Unit,
    onBuilding: (EmptyRoomsBuildingRef) -> Unit,
    onToggleRoom: (String, String) -> Unit,
    onToggleBuilding: (String) -> Unit,
) {
    val entries: List<Any> = rooms + buildings
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        entries.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                row.forEach { entry ->
                    when (entry) {
                        is EmptyRoomsRoomRef -> FavoriteRoomCard(
                            ref = entry,
                            available = findRoomFloor(board, entry.building, entry.room) != null,
                            onOpen = { onRoom(entry) },
                            onToggle = { onToggleRoom(entry.building, entry.room) },
                            modifier = Modifier.weight(1f),
                        )
                        is EmptyRoomsBuildingRef -> FavoriteBuildingCard(
                            ref = entry,
                            available = board.any { it.name == entry.building },
                            availableCount = board.firstOrNull { it.name == entry.building }?.roomCount,
                            onOpen = { onBuilding(entry) },
                            onToggle = { onToggleBuilding(entry.building) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun FavoriteRoomCard(
    ref: EmptyRoomsRoomRef,
    available: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(17.dp)
    Column(
        modifier
            .cardShadow(shape, 8.dp)
            .clip(shape)
            .background(if (available) AppColors.PrimarySoft else AppColors.Card)
            .border(1.dp, if (available) AppColors.Primary else AppColors.CardLine, shape)
            .androidClickable { if (available) onOpen() }
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                ref.room,
                color = if (available) AppColors.PrimaryInk else AppColors.Ink4,
                fontSize = 17.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            StarButton(
                on = true,
                label = "取消收藏教室 ${ref.building} ${ref.room}",
                onClick = onToggle,
            )
        }
        Text(
            if (available) "${ref.building} · ${ref.floorLabel()}" else "${ref.building} · 本时段不空",
            color = if (available) AppColors.Ink3 else AppColors.Ink4,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun FavoriteBuildingCard(
    ref: EmptyRoomsBuildingRef,
    available: Boolean,
    availableCount: Int?,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(17.dp)
    Column(
        modifier
            .cardShadow(shape, 8.dp)
            .clip(shape)
            .background(if (available) AppColors.PrimarySoft else AppColors.Card)
            .border(1.dp, if (available) AppColors.Primary else AppColors.CardLine, shape)
            .androidClickable { if (available) onOpen() }
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                ref.building,
                color = if (available) AppColors.PrimaryInk else AppColors.Ink4,
                fontSize = 15.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            StarButton(
                on = true,
                label = "取消收藏楼栋 ${ref.building}",
                onClick = onToggle,
            )
        }
        Text(
            if (available) "空 ${availableCount ?: 0} 间" else "本时段不空",
            color = if (available) AppColors.PrimaryInk else AppColors.Ink4,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
private fun BuildingTile(
    building: EmptyRoomBuilding,
    maxRoomCount: Int,
    favorite: Boolean,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(17.dp)
    Column(
        modifier
            .cardShadow(shape, 8.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .androidClickable(onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                building.name,
                color = AppColors.Ink,
                fontSize = BuildingTilePresentation.titleFontSizeSp(building.name).sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(6.dp))
            StarButton(
                on = favorite,
                label = if (favorite) "取消收藏楼栋 ${building.name}" else "收藏楼栋 ${building.name}",
                onClick = onToggleFavorite,
            )
        }
        Spacer(Modifier.height(5.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                "${building.roomCount}",
                color = AppColors.PrimaryInk,
                fontFamily = MonoFont,
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                softWrap = false,
            )
            Spacer(Modifier.width(3.dp))
            Text(
                "间空",
                color = AppColors.Ink4,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
            )
            Spacer(Modifier.weight(1f))
            BuildingTilePresentation.floorsLabel(building.floors.size)?.let { label ->
                Text(
                    label,
                    color = AppColors.Ink4,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        Spacer(Modifier.height(7.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(AppColors.Track),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(BuildingTilePresentation.emptyRatio(building.roomCount, maxRoomCount))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(2.dp))
                    .background(AppColors.PrimarySoft50),
            )
        }
    }
}

@Composable
private fun SearchResults(
    board: List<EmptyRoomBuilding>,
    query: String,
    campus: Campus,
    favorites: EmptyRoomsFavorites,
    onClear: () -> Unit,
    onBuilding: (EmptyRoomBuilding, String?) -> Unit,
    onRegion: (EmptyRoomBuilding, String) -> Unit,
    onRoom: (EmptyRoomBuilding, String, String) -> Unit,
    onToggleBuilding: (String) -> Unit,
    onToggleRoom: (String, String) -> Unit,
    codeOf: (EmptyRoomBuilding) -> String?,
) {
    val result = searchEmptyRooms(board, query)
    if (result.isEmpty) {
        Column(
            Modifier.fillMaxWidth().padding(top = 34.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("没有找到「${query.trim()}」", color = AppColors.Ink, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(14.dp))
            Text(
                "清除搜索",
                color = AppColors.PrimaryInk,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .androidClickable(onClear)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            )
        }
        return
    }

    Column(Modifier.fillMaxWidth()) {
    Row(
        Modifier.fillMaxWidth().padding(top = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "搜索「${result.query}」· ${result.total} 处结果",
            color = AppColors.Ink3,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            "清除",
            color = AppColors.PrimaryInk,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .androidClickable(onClear)
                .padding(horizontal = 6.dp, vertical = 4.dp),
        )
    }

    if (result.buildings.isNotEmpty()) {
        SectionHead("教学楼", "${result.buildings.size}")
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            result.buildings.forEach { hit ->
                val code = hit.code
                val fav = favorites.isFavoriteBuilding(campus, hit.building.name)
                ResultRow(
                    badge = code ?: hit.building.name.take(1),
                    title = listOfNotNull(code, hit.building.name).joinToString(" "),
                    subtitle = "空 ${hit.building.roomCount} 间",
                    onClick = { onBuilding(hit.building, code) },
                    trailing = {
                        StarButton(
                            on = fav,
                            label = if (fav) "取消收藏楼栋 ${hit.building.name}" else "收藏楼栋 ${hit.building.name}",
                            onClick = { onToggleBuilding(hit.building.name) },
                        )
                        LineSvgIcon(
                            pathData = LineIcons.CHEVRON_RIGHT,
                            color = AppColors.Ink5,
                            size = 15.dp,
                            strokeWidth = 2.dp,
                        )
                    },
                )
            }
        }
    }

    if (result.regions.isNotEmpty()) {
        SectionHead("楼层区域", "${result.regions.size} 处")
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            result.regions.forEach { hit ->
                RegionCard(
                    hit = hit,
                    favorites = favorites,
                    campus = campus,
                    onOpen = { onRegion(hit.building, hit.floor) },
                    onRoom = { room -> onRoom(hit.building, hit.floor, room) },
                    onToggleRoom = { room -> onToggleRoom(hit.building.name, room) },
                )
            }
        }
    }

    if (result.rooms.isNotEmpty()) {
        val best = result.bestRoom
        SectionHead(
            "教室",
            if (result.rooms.size > 8) "${result.rooms.size}，显示前 8 间" else "${result.rooms.size}",
        )
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            result.rooms.take(8).forEach { hit ->
                val fav = favorites.isFavoriteRoom(campus, hit.building.name, hit.room)
                ResultRow(
                    badge = hit.code ?: hit.room.take(1),
                    title = listOfNotNull(hit.code, shortRoomName(hit.room, hit.code)).joinToString(" "),
                    subtitle = "${hit.building.name} · ${hit.floor}",
                    tag = if (hit == best) "最匹配" else null,
                    highlighted = hit == best,
                    onClick = { onRoom(hit.building, hit.floor, hit.room) },
                    trailing = {
                        StarButton(
                            on = fav,
                            label = if (fav) {
                                "取消收藏教室 ${hit.building.name} ${hit.room}"
                            } else {
                                "收藏教室 ${hit.building.name} ${hit.room}"
                            },
                            onClick = { onToggleRoom(hit.building.name, hit.room) },
                        )
                        LineSvgIcon(
                            pathData = LineIcons.CHEVRON_RIGHT,
                            color = AppColors.Ink5,
                            size = 15.dp,
                            strokeWidth = 2.dp,
                        )
                    },
                )
            }
        }
    }
    }
}

@Composable
private fun ResultRow(
    badge: String,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit,
    tag: String? = null,
    highlighted: Boolean = false,
) {
    val shape = RoundedCornerShape(15.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (highlighted) AppColors.PrimarySoft else AppColors.Card)
            .border(1.dp, if (highlighted) AppColors.Primary else AppColors.CardLine, shape)
            .androidClickable(onClick)
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (highlighted) AppColors.Card else AppColors.Sel),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                badge,
                color = if (highlighted) AppColors.PrimaryInk else AppColors.Ink2,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    color = AppColors.Ink,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (tag != null) {
                    Spacer(Modifier.width(5.dp))
                    Text(
                        tag,
                        color = AppColors.OnPrimary,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(AppColors.Primary)
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
            }
            Text(
                subtitle,
                color = AppColors.Ink4,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(6.dp))
        trailing()
    }
}

@Composable
private fun RegionCard(
    hit: EmptyRoomsRegionHit,
    favorites: EmptyRoomsFavorites,
    campus: Campus,
    onOpen: () -> Unit,
    onRoom: (String) -> Unit,
    onToggleRoom: (String) -> Unit,
) {
    val shape = RoundedCornerShape(17.dp)
    val preview = hit.rooms.take(8)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().androidClickable(onOpen),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(AppColors.PrimarySoft),
                contentAlignment = Alignment.Center,
            ) {
                Text(hit.floor, color = AppColors.PrimaryInk, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
            }
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "${hit.building.name} · ${hit.floor}",
                    color = AppColors.Ink,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${hit.rooms.size} 间空着",
                    color = AppColors.Ink4,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            LineSvgIcon(
                pathData = LineIcons.CHEVRON_RIGHT,
                color = AppColors.PrimaryInk,
                size = 16.dp,
                strokeWidth = 2.dp,
            )
        }
        Spacer(Modifier.height(9.dp))
        preview.chunked(4).forEach { rowRooms ->
            Row(Modifier.fillMaxWidth().padding(bottom = 5.dp)) {
                rowRooms.forEach { room ->
                    val fav = favorites.isFavoriteRoom(campus, hit.building.name, room)
                    Box(
                        Modifier
                            .weight(1f)
                            .height(36.dp)
                            .padding(end = 5.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (fav) AppColors.PrimarySoft else AppColors.Sel)
                            .androidClickable { onRoom(room) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            shortRoomName(room, hit.code),
                            color = if (fav) AppColors.PrimaryInk else AppColors.Ink2,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                }
                repeat(4 - rowRooms.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (hit.rooms.size > preview.size) {
            Text(
                "查看全部 ${hit.rooms.size} 间",
                color = AppColors.PrimaryInk,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(AppColors.PrimarySoft)
                    .androidClickable(onOpen)
                    .padding(vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun LocateView(
    target: LocateTarget,
    board: List<EmptyRoomBuilding>,
    campus: Campus,
    favorites: EmptyRoomsFavorites,
    onBack: () -> Unit,
    onFloor: (String) -> Unit,
    onRoom: (String, String) -> Unit,
    onToggleRoom: (String) -> Unit,
    onToggleBuilding: () -> Unit,
) {
    val building = board.firstOrNull { it.name == target.building }
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .androidClickable(onBack)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LineSvgIcon(
                pathData = LineIcons.CHEVRON_LEFT,
                color = AppColors.PrimaryInk,
                size = 13.dp,
                strokeWidth = 2.dp,
            )
            Spacer(Modifier.width(2.dp))
            Text("返回", color = AppColors.PrimaryInk, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        if (building == null) {
            HomeHintCard("当前时段这栋楼没有空教室")
            return@Column
        }
        val code = EmptyRoomsCodes.codeOf(building)
        val floorLabel = pickLocateFloor(building.floors, target.floor)
        val floor = building.floors.firstOrNull { it.label == floorLabel }

        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(AppColors.PrimarySoft),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    code ?: building.name.take(1),
                    color = AppColors.PrimaryInk,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                building.name,
                color = AppColors.Ink,
                fontSize = 18.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                "空 ${building.roomCount} 间",
                color = AppColors.PrimaryInk,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
            )
            StarButton(
                on = favorites.isFavoriteBuilding(campus, building.name),
                label = if (favorites.isFavoriteBuilding(campus, building.name)) {
                    "取消收藏楼栋 ${building.name}"
                } else {
                    "收藏楼栋 ${building.name}"
                },
                onClick = onToggleBuilding,
            )
        }

        Spacer(Modifier.height(10.dp))

        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(bottom = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            building.floors.forEach { option ->
                val selected = option.label == floorLabel
                Box(
                    Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) AppColors.Primary else AppColors.Sel)
                        .androidClickable { onFloor(option.label) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        option.label,
                        color = if (selected) AppColors.OnPrimary else AppColors.Ink3,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                    )
                }
            }
        }

        if (floor != null) {
            val shape = RoundedCornerShape(20.dp)
            Column(
                Modifier
                    .fillMaxWidth()
                    .cardShadow(shape, 8.dp)
                    .clip(shape)
                    .background(AppColors.Card)
                    .border(1.dp, AppColors.CardLine, shape)
                    .padding(14.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${building.name} ${floor.label}",
                        color = AppColors.Ink,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "${floor.rooms.size} 间空着",
                        color = AppColors.Ink4,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                floor.rooms.chunked(4).forEach { rowRooms ->
                    Row(Modifier.fillMaxWidth().padding(bottom = 7.dp)) {
                        rowRooms.forEach { room ->
                            val fav = favorites.isFavoriteRoom(campus, building.name, room)
                            val isTarget = target.room == room
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(46.dp)
                                    .padding(end = 7.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        when {
                                            isTarget -> AppColors.Primary
                                            fav -> AppColors.PrimarySoft
                                            else -> AppColors.Cell
                                        },
                                    )
                                    .then(
                                        if (fav && !isTarget) {
                                            Modifier.border(1.5.dp, AppColors.Primary, RoundedCornerShape(12.dp))
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .androidClickable { onRoom(floor.label, room) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    shortRoomName(room, code),
                                    color = when {
                                        isTarget -> AppColors.OnPrimary
                                        fav -> AppColors.PrimaryInk
                                        else -> AppColors.Ink2
                                    },
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                )
                            }
                        }
                        repeat(4 - rowRooms.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                if (target.room != null) {
                    val fav = favorites.isFavoriteRoom(campus, building.name, target.room)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 5.dp)
                            .height(42.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (fav) AppColors.PrimarySoft else AppColors.Primary)
                            .androidClickable { onToggleRoom(target.room) }
                            .semantics {
                                contentDescription = if (fav) "取消收藏教室 ${building.name} ${target.room}" else "收藏教室 ${building.name} ${target.room}"
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (fav) "已收藏 · 点击取消" else "收藏这间教室",
                            color = if (fav) AppColors.PrimaryInk else AppColors.OnPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                        )
                    }
                }
            }
        }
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
        mascot = HeheMascotMapper.forEmptyRoomsEmpty(),
    )
}

@Composable
private fun FilteredEmptyCard(onClear: () -> Unit) {
    NoticeSurface(
        title = "筛选后没有空教室",
        message = "换个条件或清除筛选。",
        actionLabel = "清除筛选",
        action = RoomsAction.NONE,
        busy = false,
        onAction = onClear,
        mascot = HeheMascotMapper.forEmptyRoomsEmpty(),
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
    mascot: HeheExpression? = null,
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
        if (mascot != null) {
            HeheMascot(
                expression = mascot,
                modifier = Modifier.size(40.dp),
            )
            Spacer(Modifier.height(10.dp))
        }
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
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (enabled) AppColors.Primary else AppColors.Sel)
                .clickable(enabled = enabled, role = Role.Button, onClick = onAction)
                .padding(horizontal = 10.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (busy) "正在验证…" else actionLabel,
                color = if (enabled) AppColors.OnPrimary else AppColors.Ink4,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
        }
        if (action == RoomsAction.VERIFY) {
            Spacer(Modifier.height(10.dp))
            Text(
                "验证只用于恢复校园登录，不会读取其他信息",
                color = AppColors.Ink4,
                fontSize = 11.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 筛选底部弹层的草稿：在弹层里改，点「应用」才回写页面并（必要时）触发一次 reload。 */
private class RoomsFilterDraft(
    campus: Campus,
    dayOffset: Int,
    selectedBand: Int?,
    selectedPair: Int,
    slot: SlotRange,
    buildings: Collection<String>,
    floors: Collection<String>,
) {
    var campus by mutableStateOf(campus)
    var dayOffset by mutableStateOf(dayOffset)
    var selectedBand by mutableStateOf(selectedBand)
    var selectedPair by mutableStateOf(selectedPair)
    var slot by mutableStateOf(slot)
    val buildings = mutableStateListOf<String>().apply { addAll(buildings) }
    val floors = mutableStateListOf<String>().apply { addAll(floors) }
}

@Composable
private fun RoomsFilterSheet(
    openCampus: Campus,
    openDayOffset: Int,
    openSelectedBand: Int?,
    openSelectedPair: Int,
    openSlot: SlotRange,
    openFilter: EmptyRoomsLocalFilter,
    buildingOptions: List<EmptyRoomBuilding>,
    floorOptions: List<String>,
    popups: edu.swun.aci.app.ui.app.popup.PopupController,
    onDismiss: () -> Unit,
    onApply: (RoomsFilterDraft) -> Unit,
) {
    val draft = remember {
        RoomsFilterDraft(
            campus = openCampus,
            dayOffset = openDayOffset,
            selectedBand = openSelectedBand,
            selectedPair = openSelectedPair,
            slot = openSlot,
            buildings = openFilter.buildings,
            floors = openFilter.floors,
        )
    }
    val objectId = "rooms.filter"
    val request = BottomSheetRequest(
        objectId = objectId,
        title = "筛选教室",
        onDismiss = onDismiss,
        content = {
            FilterSection("校区") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Campus.entries.forEach { option ->
                        DraftChip(
                            text = option.label,
                            selected = draft.campus == option,
                            modifier = Modifier.weight(1f),
                            onClick = { draft.campus = option },
                        )
                    }
                }
            }
            FilterSection("日期") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DraftChip(
                        text = "今天",
                        selected = draft.dayOffset == 0,
                        modifier = Modifier.weight(1f),
                        onClick = { draft.dayOffset = 0 },
                    )
                    DraftChip(
                        text = "明天",
                        selected = draft.dayOffset == 1,
                        modifier = Modifier.weight(1f),
                        onClick = { draft.dayOffset = 1 },
                    )
                }
            }
            FilterSection("时段") {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    EmptyRoomsFilters.rows.forEachIndexed { bandIndex, row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            row.forEach { choice ->
                                val isBand = choice.isBand
                                val selected = if (isBand) {
                                    draft.selectedBand == bandIndex
                                } else {
                                    draft.selectedBand == null && draft.slot == choice.range
                                }
                                DraftChip(
                                    text = choice.label,
                                    selected = selected,
                                    modifier = Modifier.weight(if (isBand) 1.1f else 1f),
                                    onClick = {
                                        if (isBand) {
                                            draft.selectedBand = bandIndex
                                            draft.slot = SlotRange.halfDays[bandIndex]
                                        } else {
                                            draft.selectedBand = null
                                            draft.selectedPair = choice.index
                                            draft.slot = choice.range
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
            if (buildingOptions.isNotEmpty()) {
                FilterSection("教学楼") {
                    var rowBuildings = buildingOptions
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        rowBuildings.chunked(2).forEach { row ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                row.forEach { building ->
                                    val selected = building.name in draft.buildings
                                    DraftChip(
                                        text = building.name,
                                        selected = selected,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            if (selected) draft.buildings.remove(building.name)
                                            else draft.buildings.add(building.name)
                                        },
                                    )
                                }
                                if (row.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
            if (floorOptions.isNotEmpty()) {
                FilterSection("楼层") {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        floorOptions.forEach { floor ->
                            val selected = floor in draft.floors
                            DraftChip(
                                text = floor,
                                selected = selected,
                                onClick = {
                                    if (selected) draft.floors.remove(floor) else draft.floors.add(floor)
                                },
                            )
                        }
                    }
                }
            }
        },
        actions = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SheetButton(
                    text = "取消",
                    primary = false,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        popups.dismiss(objectId)
                        onDismiss()
                    },
                )
                SheetButton(
                    text = "应用",
                    primary = true,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        popups.dismiss(objectId)
                        onApply(draft)
                        onDismiss()
                    },
                )
            }
        },
    )
    SideEffect { popups.show(request) }
    DisposableEffect(objectId) {
        onDispose { popups.dismiss(objectId) }
    }
}

@Composable
private fun FilterSection(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text(title, color = AppColors.Ink4, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
        Spacer(Modifier.height(7.dp))
        content()
    }
}

@Composable
private fun DraftChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(9.dp)
    Text(
        text,
        color = if (selected) AppColors.OnPrimary else AppColors.Ink2,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
        modifier = modifier
            .clip(shape)
            .background(if (selected) AppColors.Primary else AppColors.Card)
            .border(1.dp, if (selected) AppColors.Primary else AppColors.Line, shape)
            .androidClickable(onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp),
    )
}

@Composable
private fun SheetButton(
    text: String,
    primary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier
            .height(42.dp)
            .clip(shape)
            .background(if (primary) AppColors.Primary else AppColors.Card)
            .border(1.dp, if (primary) AppColors.Primary else AppColors.Line, shape)
            .androidClickable(onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (primary) AppColors.OnPrimary else AppColors.Ink2,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun RoomsRoomSheet(
    target: SheetRoom,
    campus: Campus,
    codeOfBuilding: String?,
    roomExists: Boolean,
    isFavorite: Boolean,
    popups: edu.swun.aci.app.ui.app.popup.PopupController,
    onDismiss: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    val objectId = "rooms.room.${target.building}.${target.room}"
    val request = BottomSheetRequest(
        objectId = objectId,
        title = "${target.building} ${shortRoomName(target.room, codeOfBuilding)}",
        onDismiss = onDismiss,
        content = {
            Text(
                "${campus.label}校区 · ${target.floor}",
                color = AppColors.Ink4,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (roomExists) AppColors.OkBg else AppColors.WarnBg)
                    .padding(horizontal = 11.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (roomExists) AppColors.Ok else AppColors.Warn),
                )
                Text(
                    if (roomExists) "当前时段空着" else "当前时段不在空教室列表",
                    color = if (roomExists) AppColors.OkInk else AppColors.WarnInk,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.height(14.dp))
            SheetButton(
                text = if (isFavorite) "已收藏 · 点击取消" else "收藏这间教室",
                primary = !isFavorite,
                modifier = Modifier.fillMaxWidth(),
                onClick = onToggleFavorite,
            )
        },
    )
    SideEffect { popups.show(request) }
    DisposableEffect(objectId) {
        onDispose { popups.dismiss(objectId) }
    }
}

@Composable
private fun SkeletonCards() {
    val alpha = if (rememberReducedMotion()) {
        0.68f
    } else {
        rememberInfiniteTransition(label = "rooms-skeleton").animateFloat(
            initialValue = 0.45f,
            targetValue = 0.9f,
            animationSpec = infiniteRepeatable(tween(750), RepeatMode.Reverse),
            label = "rooms-skeleton-alpha",
        ).value
    }
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text("收藏与最近", color = AppColors.Ink4, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            repeat(2) {
                SkeletonTile(alpha = alpha, modifier = Modifier.weight(1f))
            }
        }
        Text(
            "按楼栋直达",
            color = AppColors.Ink4,
            fontSize = 13.sp,
            fontWeight = FontWeight.ExtraBold,
            modifier = Modifier.padding(top = 7.dp),
        )
        repeat(2) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                repeat(2) {
                    SkeletonTile(alpha = alpha, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun SkeletonTile(alpha: Float, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(17.dp)
    Column(
        modifier
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SkeletonBar(alpha = alpha, width = 36.dp, height = 36.dp, radius = 11.dp)
            Spacer(Modifier.weight(1f))
            SkeletonBar(alpha = alpha, width = 22.dp, height = 22.dp, radius = 8.dp)
        }
        Spacer(Modifier.height(10.dp))
        SkeletonBar(alpha = alpha, width = 64.dp, height = 13.dp)
        Spacer(Modifier.height(7.dp))
        SkeletonBar(alpha = alpha, width = 46.dp, height = 10.dp)
    }
}

@Composable
private fun SkeletonBar(
    alpha: Float,
    width: androidx.compose.ui.unit.Dp,
    height: androidx.compose.ui.unit.Dp = 11.dp,
    radius: androidx.compose.ui.unit.Dp = 5.dp,
) {
    Box(
        Modifier
            .width(width)
            .height(height)
            .clip(RoundedCornerShape(radius))
            .graphicsLayer { this.alpha = alpha }
            .background(AppColors.Sel),
    )
}
