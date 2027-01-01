package edu.swun.aci.app.ui.campus.bus

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.motion.ReflowSlot
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.MonoFont
import edu.swun.aci.app.ui.app.cardShadow
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.requireMatchingScope
import edu.swun.aci.campus.bus.BusBoard
import edu.swun.aci.campus.bus.BusDayType
import edu.swun.aci.campus.bus.BusDirection
import edu.swun.aci.campus.bus.BusQuery
import edu.swun.aci.campus.bus.BusReadouts
import edu.swun.aci.campus.bus.BusServiceState
import java.io.IOException
import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 页面取数的唯一入口：查询带 `now`，返回四态 board。适配器由装配层注入。 */
fun interface BusBoardLoader {
    suspend fun load(query: BusQuery): Readout<BusBoard>
}

object BusBoardLoaders {
    /**
     * 原生网关适配器已接线（`getBusTimes.do` 的 `data.busTimeList` 会进入解析），
     * 但元素字段（startTime / lineName / busType）仍是按推测映射，真实结构与取值待真机核对。
     * 解析不出时明确返回 Missing，绝不返回一份编造的时刻表。
     */
    val notConnected: BusBoardLoader = BusBoardLoader { Readout.Missing(ReadoutReason.NO_DATA) }

    /** 把 `:core-campus` 的取数 / 缓存 / 四态接缝接到页面；真实网关适配器落地后从这里进。 */
    fun from(readouts: BusReadouts): BusBoardLoader = BusBoardLoader { query -> readouts.bus(query) }
}

/**
 * 保护校车看板取数边界：取消继续抛出，I/O 故障归为传输失败，其它异常归为数据异常，
 * 不把动画或界面逻辑包进同一个 catch。
 */
internal suspend fun loadBusReadout(loader: BusBoardLoader, query: BusQuery): Readout<BusBoard> =
    try {
        loader.load(query).requireMatchingScope { it.matches(query) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IOException) {
        Readout.Failed(ReadoutReason.TRANSPORT)
    } catch (_: Exception) {
        Readout.Failed(ReadoutReason.CORRUPT)
    }

/**
 * 校车二级页正文。`MeSubPage` 已经提供整屏外壳与返回，这里只画内容。
 *
 * 页面只消费 [busPageView] 的一次映射；方向 / 班次类型切换只改变查询参数，
 * 下一班、末班与剩余分钟都由 `:core-campus` 的 board 给出。
 */
@Composable
fun CampusBusScreen(
    loader: BusBoardLoader = BusBoardLoaders.notConnected,
    onVerify: () -> Unit = {},
    onSync: () -> Unit = {},
    onRetry: () -> Unit = {},
    fixedNow: LocalDateTime? = null,
    modifier: Modifier = Modifier,
) {
    val now = fixedNow ?: rememberBusNow()
    val reducedMotion = rememberReducedMotion()

    var direction by remember { mutableStateOf(BusDirection.AIRPORT_TO_WUHOU) }
    var dayType by remember { mutableStateOf(BusDayType.forDate(now.toLocalDate())) }
    var manualDayType by remember { mutableStateOf(false) }
    // The selected direction is input, not an animation-completion callback. A changed
    // route owns a different result slot so an old response cannot label a new route.
    var readout by remember(direction, dayType) { mutableStateOf<Readout<BusBoard>?>(null) }
    var reloadToken by remember { mutableIntStateOf(0) }
    var refreshing by remember(direction, dayType) { mutableStateOf(false) }
    var previousTime by remember(direction, dayType) { mutableStateOf<String?>(null) }
    var beforeRefreshTime by remember(direction, dayType) { mutableStateOf<String?>(null) }
    val digitProgress = remember(direction, dayType) { List(4) { Animatable(1f) } }
    val destination = if (direction == BusDirection.AIRPORT_TO_WUHOU) 0f else 1f
    val phase = if (reducedMotion) destination else animateFloatAsState(
        targetValue = destination,
        animationSpec = tween(240, easing = FastOutSlowInEasing),
        label = "bus-direction",
    ).value
    val turn = BusMotionPolicy.turnAccent(phase)
    val rotation = 180f * phase

    LaunchedEffect(now.toLocalDate()) {
        if (!manualDayType) dayType = BusDayType.forDate(now.toLocalDate())
    }
    LaunchedEffect(direction, dayType, reloadToken, now.minuteKey) {
        val requestedReload = reloadToken
        val next = loadBusReadout(loader, BusQuery(direction, dayType, now))
        currentCoroutineContext().ensureActive()
        if (requestedReload != reloadToken) return@LaunchedEffect
        readout = next
        refreshing = false
    }

    suspend fun rollDigits(previous: String?, next: String?) {
        if (previous == null || next == null || previous.length != next.length ||
            !BusMotionPolicy.digitRollAllowed(reducedMotion)
        ) {
            previousTime = null
            digitProgress.forEach { it.snapTo(1f) }
            return
        }
        previousTime = previous
        var slot = 0
        coroutineScope {
            next.forEachIndexed { index, character ->
                if (character == ':') return@forEachIndexed
                val animation = digitProgress[slot]
                val old = previous[index]
                val delayMillis = slot * 35L
                if (old == character) {
                    animation.snapTo(1f)
                } else {
                    animation.snapTo(0f)
                    launch {
                        delay(delayMillis)
                        animation.animateTo(1f, tween(280, easing = FastOutSlowInEasing))
                    }
                }
                slot += 1
            }
        }
    }

    val displayTime = readout?.boardOrNull()?.next?.let { timeText(it.time) }
    LaunchedEffect(direction, dayType, displayTime, reducedMotion) {
        // Keep the last completed value only for visual digit transitions. The content
        // and accessible time always come from the current official result.
        val old = beforeRefreshTime
        if (displayTime != null) beforeRefreshTime = displayTime
        rollDigits(old, displayTime)
    }

    fun swapDirection() {
        direction = direction.reversed
    }

    fun selectDayType(next: BusDayType) {
        if (next == dayType) return
        manualDayType = true
        dayType = next
    }

    fun refresh(onRefresh: () -> Unit) {
        if (refreshing) return
        refreshing = true
        reloadToken += 1
        onRefresh()
    }

    fun handleNoticeAction(action: BusNoticeAction) {
        when (action) {
            BusNoticeAction.SYNC -> refresh(onSync)
            BusNoticeAction.RETRY -> refresh(onRetry)
            BusNoticeAction.VERIFY -> onVerify()
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
    ) {
        DayTypeTabs(
            selected = dayType,
            onSelect = ::selectDayType,
        )

        val current = readout
        val resolvedView = remember(current) { current?.let(::busPageView) }
        // An old failure must not appear to remain actionable during a new request.
        val view = if (refreshing && resolvedView is BusPageView.Notice) null else resolvedView
        val board = current?.boardOrNull()
        val content = view as? BusPageView.Content
        // The route switch stays at the same position while data loads or fails.
        RouteCard(direction, turn, rotation, ::swapDirection) {
            ReflowSlot(visible = content?.staleText != null) {
                content?.staleText?.let { staleText ->
                    StaleBanner(staleText, refreshing = refreshing) { refresh(onSync) }
                }
            }
            val hero = content?.model?.hero
            ReflowSlot(visible = hero != null && board != null) {
                if (hero != null && board != null) {
                    HeroDetails(
                        hero = hero,
                        serviceState = board.serviceState,
                        progress = board.trackProgress,
                        reducedMotion = reducedMotion,
                        turn = turn,
                        previousTime = if (reducedMotion) null else previousTime,
                        digitProgress = digitProgress.map { it.value },
                    )
                }
            }
        }
        when (view) {
            null -> LoadingCard()
            is BusPageView.Notice -> NoticeCard(view, onAction = ::handleNoticeAction)
            is BusPageView.Content -> {
                val empty = view.model.empty
                if (empty != null) {
                    EmptyCard(empty)
                } else {
                    Timetable(
                        rows = view.model.rows,
                        nextIndex = board?.nextIndex,
                        totalText = view.model.totalText,
                        reducedMotion = reducedMotion,
                    )
                }
                view.model.tomorrow?.let { TomorrowCard(it) }
                view.model.note?.let { Note(it) }
            }
        }
    }
}

private fun Readout<BusBoard>.boardOrNull(): BusBoard? = when (this) {
    is Readout.Fresh -> value
    is Readout.Stale -> value
    is Readout.Missing, is Readout.Failed -> null
}

// 顶部控件

@Composable
private fun DayTypeTabs(selected: BusDayType, onSelect: (BusDayType) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 10.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(AppColors.Sel)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        BusDayType.entries.forEach { type ->
            val active = type == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .then(
                        if (active) Modifier.cardShadow(RoundedCornerShape(10.dp), 3.dp) else Modifier,
                    )
                    .background(if (active) AppColors.Card else Color.Transparent)
                    .heightIn(min = 44.dp)
                    .semantics { this.selected = active }
                    .clickable(
                        role = Role.Tab,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { onSelect(type) },
                    )
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = type.label,
                    color = if (active) AppColors.Ink else AppColors.Ink4,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun RouteCard(
    direction: BusDirection,
    turn: Float,
    rotation: Float,
    onSwap: () -> Unit,
    details: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .fillMaxWidth()
            .cardShadow(shape, 8.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        RouteHeader(
            direction = direction,
            stationPhase = -0.16f * turn,
            buttonRotation = rotation,
            buttonScale = 1f - 0.04f * turn,
            onSwap = onSwap,
        )
        details()
    }
}

@Composable
private fun RouteHeader(
    direction: BusDirection,
    stationPhase: Float,
    buttonRotation: Float,
    buttonScale: Float,
    onSwap: () -> Unit,
) {
    val out = stationPhase.coerceIn(0f, 1f)
    val incoming = (-stationPhase).coerceIn(0f, 1f)
    val alpha = (1f - out).coerceIn(0f, 1f) * (1f - incoming).coerceIn(0f, 1f)
    val leftDx = if (stationPhase >= 0f) -18f * out else 16f * incoming
    val rightDx = if (stationPhase >= 0f) 18f * out else -16f * incoming

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StationLabel(
            name = direction.fromStation,
            hint = "起点",
            align = TextAlign.Start,
            alpha = alpha,
            dx = leftDx,
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(AppColors.Card)
                .border(1.dp, AppColors.Line, CircleShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onSwap,
                )
                .semantics { contentDescription = "切换往返方向" },
            contentAlignment = Alignment.Center,
        ) {
            // Rotate only the visual glyph; the route control's hit target and
            // accessibility bounds remain fixed through every animation frame.
            SwapGlyph(Modifier.graphicsLayer {
                rotationZ = buttonRotation
                scaleX = buttonScale
                scaleY = buttonScale
            })
        }
        StationLabel(
            name = direction.toStation,
            hint = "终点",
            align = TextAlign.End,
            alpha = alpha,
            dx = rightDx,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun StationLabel(
    name: String,
    hint: String,
    align: TextAlign,
    alpha: Float,
    dx: Float,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.graphicsLayer {
            this.alpha = alpha
            translationX = dx.dp.toPx()
        },
        horizontalAlignment = if (align == TextAlign.End) Alignment.End else Alignment.Start,
    ) {
        Text(
            text = name,
            color = AppColors.Ink,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.45f).sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            textAlign = align,
        )
        Text(
            text = hint,
            color = AppColors.Ink4,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.5.sp,
            maxLines = 1,
        )
    }
}

@Composable
private fun SwapGlyph(modifier: Modifier = Modifier) {
    androidx.compose.foundation.Canvas(modifier.size(19.dp)) {
        val color = AppColors.PrimaryInk
        val width = 1.9.dp.toPx()
        val w = size.width
        val h = size.height
        drawLine(color, Offset(w * 0.18f, h * 0.36f), Offset(w * 0.82f, h * 0.36f), width, StrokeCap.Round)
        drawLine(color, Offset(w * 0.66f, h * 0.20f), Offset(w * 0.82f, h * 0.36f), width, StrokeCap.Round)
        drawLine(color, Offset(w * 0.66f, h * 0.52f), Offset(w * 0.82f, h * 0.36f), width, StrokeCap.Round)
        drawLine(color, Offset(w * 0.18f, h * 0.64f), Offset(w * 0.82f, h * 0.64f), width, StrokeCap.Round)
        drawLine(color, Offset(w * 0.34f, h * 0.48f), Offset(w * 0.18f, h * 0.64f), width, StrokeCap.Round)
        drawLine(color, Offset(w * 0.34f, h * 0.80f), Offset(w * 0.18f, h * 0.64f), width, StrokeCap.Round)
    }
}

// 发车台

@Composable
private fun HeroDetails(
    hero: BusHeroCopy,
    serviceState: BusServiceState,
    progress: Float,
    reducedMotion: Boolean,
    turn: Float,
    previousTime: String?,
    digitProgress: List<Float>,
) {
    Column(Modifier.padding(top = 12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(
                        if (serviceState == BusServiceState.ENDED) AppColors.Ink5 else AppColors.Primary,
                    ),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "校车发车台",
                color = AppColors.Ink4,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 0.4.sp,
                modifier = Modifier.weight(1f),
            )
            StatePill(hero.stateLabel, serviceState)
        }

        BusTrack(
            progress = progress,
            serviceState = serviceState,
            reducedMotion = reducedMotion,
            swapping = turn > 0f,
            charge = 0.4f * turn,
            busShift = 0.08f * turn,
            busAlpha = 1f - 0.15f * turn,
            busScale = 1f - 0.025f * turn,
            busNod = -1.5f * turn,
            speedAlpha = 0.45f * turn,
            modifier = Modifier
                .fillMaxWidth()
                .height(BusTrackHeight),
        )

        if (hero.nextTime != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
            ) {
                RollingTime(
                    text = hero.nextTime,
                    previous = previousTime,
                    progress = digitProgress,
                    modifier = Modifier.weight(1f),
                )
                Column(
                    horizontalAlignment = Alignment.End,
                    modifier = Modifier.padding(bottom = 4.dp),
                ) {
                    Text(
                        text = hero.countdown ?: "",
                        color = AppColors.PrimaryInk,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                    )
                    Text(
                        text = hero.caption ?: "",
                        color = AppColors.Ink4,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        } else {
            Column(Modifier.padding(top = 4.dp, bottom = 2.dp)) {
                Text(
                    text = hero.endedTitle ?: "今日班次已结束",
                    color = AppColors.Ink,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.4f).sp,
                )
                Text(
                    text = hero.endedDetail ?: "",
                    color = AppColors.Ink3,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        MetaRow(hero)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MetaRow(hero: BusHeroCopy) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        hero.travelText?.let { MetaPill(it) }
        MetaPill("刷校园卡")
        hero.lastText?.let { MetaPill(it) }
    }
}

@Composable
private fun MetaPill(text: String) {
    Box(
        Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(AppColors.Sel)
            .padding(horizontal = 9.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            color = AppColors.Ink3,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun StatePill(label: String, state: BusServiceState) {
    val background = when (state) {
        BusServiceState.LIVE -> AppColors.PrimarySoft
        BusServiceState.POWERED -> AppColors.Sel
        BusServiceState.ENDED -> AppColors.Sel
    }
    val ink = when (state) {
        BusServiceState.LIVE -> AppColors.PrimaryInk
        BusServiceState.POWERED -> AppColors.Ink3
        BusServiceState.ENDED -> AppColors.Ink4
    }
    Box(
        Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(background)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            color = ink,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** 四个时刻数字按错峰纵向翻滚；减弱动态效果时直接显示新值。 */
@Composable
private fun RollingTime(
    text: String,
    previous: String?,
    progress: List<Float>,
    modifier: Modifier = Modifier,
) {
    val lineHeight = 46.dp
    Row(
        modifier = modifier.clearAndSetSemantics { contentDescription = text },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        var digit = 0
        text.forEachIndexed { index, character ->
            if (character == ':') {
                Text(
                    text = ":",
                    color = AppColors.Ink,
                    fontSize = 38.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = MonoFont,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            } else {
                val old = previous?.getOrNull(index)
                val value = progress.getOrElse(digit) { 1f }
                Box(
                    modifier = Modifier
                        .height(lineHeight)
                        .clipToBounds(),
                    contentAlignment = Alignment.Center,
                ) {
                    if (old != null && old != character && value < 1f) {
                        Column(
                            Modifier.graphicsLayer {
                                translationY = -value * lineHeight.toPx()
                            },
                        ) {
                            DigitText(old)
                            DigitText(character)
                        }
                    } else {
                        DigitText(character)
                    }
                }
                digit += 1
            }
        }
    }
}

@Composable
private fun DigitText(character: Char) {
    Text(
        text = character.toString(),
        color = AppColors.Ink,
        fontSize = 38.sp,
        lineHeight = 46.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = MonoFont,
        textAlign = TextAlign.Center,
        modifier = Modifier.width(25.dp),
    )
}

// 时刻表与状态卡

@Composable
private fun Timetable(
    rows: List<BusRowCopy>,
    nextIndex: Int?,
    totalText: String,
    reducedMotion: Boolean,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(nextIndex, rows.size) {
        if (nextIndex != null) {
            val target = (nextIndex - 1).coerceAtLeast(0)
            if (reducedMotion) listState.scrollToItem(target) else listState.animateScrollToItem(target)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 22.dp, end = 22.dp, top = 16.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "今日时刻表",
            color = AppColors.Ink,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = totalText,
            color = AppColors.Ink4,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }

    Column(
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, RoundedCornerShape(18.dp)),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .height(244.dp),
        ) {
            itemsIndexed(rows) { index, row ->
                TimetableRow(row, showDivider = index != rows.lastIndex)
            }
        }
    }
}

@Composable
private fun TimetableRow(row: BusRowCopy, showDivider: Boolean) {
    val background = when (row.tone) {
        BusRowTone.NEXT -> AppColors.PrimarySoft
        BusRowTone.DEPARTED, BusRowTone.UPCOMING -> Color.Transparent
    }
    val timeColor = when (row.tone) {
        BusRowTone.NEXT -> AppColors.PrimaryInk
        BusRowTone.DEPARTED -> AppColors.Ink4
        BusRowTone.UPCOMING -> AppColors.Ink2
    }
    val middleColor = when (row.tone) {
        BusRowTone.NEXT -> AppColors.Ink3
        BusRowTone.DEPARTED -> AppColors.Ink4
        BusRowTone.UPCOMING -> AppColors.Ink4
    }
    val statusColor = when (row.tone) {
        BusRowTone.NEXT -> AppColors.PrimaryInk
        BusRowTone.DEPARTED -> AppColors.Ink4
        BusRowTone.UPCOMING -> AppColors.Ink3
    }

    Column(Modifier.fillMaxWidth().background(background)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (row.tone == BusRowTone.NEXT) {
                Box(
                    Modifier
                        .width(3.dp)
                        .height(18.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(AppColors.Primary),
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = row.time,
                color = timeColor,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = MonoFont,
                modifier = Modifier.width(64.dp),
            )
            Text(
                text = row.middle,
                color = middleColor,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = row.status,
                color = statusColor,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
            )
        }
        if (showDivider) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
        }
    }
}

@Composable
private fun TomorrowCard(copy: BusTomorrowCopy) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier
            .padding(start = 16.dp, end = 16.dp, top = 12.dp)
            .fillMaxWidth()
            .cardShadow(shape, 6.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(AppColors.PrimarySoft),
            contentAlignment = Alignment.Center,
        ) {
            Text("车", color = AppColors.PrimaryInk, fontSize = 11.sp, fontWeight = FontWeight.Black)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = copy.title,
                color = AppColors.Ink,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${copy.date} · ${copy.detail}",
                color = AppColors.Ink3,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
        Text(
            text = copy.time,
            color = AppColors.PrimaryInk,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = MonoFont,
        )
    }
}

@Composable
private fun EmptyCard(copy: BusEmptyCopy) {
    Column(
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, RoundedCornerShape(18.dp))
            .padding(horizontal = 20.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(AppColors.Sel),
            contentAlignment = Alignment.Center,
        ) {
            Text("车", color = AppColors.Ink4, fontSize = 15.sp, fontWeight = FontWeight.Black)
        }
        Text(
            text = copy.title,
            color = AppColors.Ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 12.dp),
        )
        Text(
            text = copy.detail,
            color = AppColors.Ink3,
            fontSize = 12.5.sp,
            lineHeight = 19.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun StaleBanner(text: String, refreshing: Boolean, onRefresh: () -> Unit) {
    Row(
        modifier = Modifier
            .padding(top = 10.dp)
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(AppColors.WarnBg)
            .clickable(
                enabled = !refreshing,
                role = Role.Button,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onRefresh,
            )
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            color = AppColors.WarnInk,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = if (refreshing) "刷新中…" else "刷新",
            color = AppColors.WarnInk,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun NoticeCard(notice: BusPageView.Notice, onAction: (BusNoticeAction) -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    val (badgeBackground, badgeInk, badgeText) = when (notice.action) {
        BusNoticeAction.VERIFY -> Triple(AppColors.WarnBg, AppColors.WarnInk, "!")
        BusNoticeAction.RETRY -> Triple(AppColors.BadBg, AppColors.BadInk, "!")
        BusNoticeAction.SYNC -> Triple(AppColors.Sel, AppColors.Ink3, "↻")
    }
    val actionLabel = when (notice.action) {
        BusNoticeAction.SYNC -> "重新同步"
        BusNoticeAction.RETRY -> "重试"
        BusNoticeAction.VERIFY -> "去验证"
    }

    Column(
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .fillMaxWidth()
            .cardShadow(shape, 8.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(horizontal = 20.dp, vertical = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(badgeBackground),
            contentAlignment = Alignment.Center,
        ) {
            Text(badgeText, color = badgeInk, fontSize = 18.sp, fontWeight = FontWeight.Black)
        }
        Text(
            text = notice.title,
            color = AppColors.Ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 12.dp),
        )
        Text(
            text = notice.detail,
            color = AppColors.Ink3,
            fontSize = 12.5.sp,
            lineHeight = 19.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp),
        )
        Box(
            Modifier
                .padding(top = 16.dp)
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(AppColors.Primary)
                .clickable(
                    role = Role.Button,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { onAction(notice.action) },
                )
                .padding(horizontal = 18.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = actionLabel,
                color = AppColors.OnPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun LoadingCard() {
    Column(
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, RoundedCornerShape(18.dp))
            .padding(horizontal = 20.dp, vertical = 30.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "正在读取校车时刻…",
            color = AppColors.Ink3,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun Note(text: String) {
    Text(
        text = text,
        color = AppColors.Ink4,
        fontSize = 10.5.sp,
        lineHeight = 17.sp,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 28.dp),
    )
}

// 时间与系统设置

/** 15 秒一跳的页面时钟；board 自己不读墙钟，`now` 由这里传入。 */
@Composable
private fun rememberBusNow(): LocalDateTime {
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = LocalDateTime.now()
            delay(15_000)
        }
    }
    return now
}

private val LocalDateTime.minuteKey: Long
    get() = toLocalDate().toEpochDay() * 1440L + hour * 60L + minute
