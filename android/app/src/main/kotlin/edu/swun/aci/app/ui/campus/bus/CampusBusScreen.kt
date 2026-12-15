package edu.swun.aci.app.ui.campus.bus

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.MonoFont
import edu.swun.aci.app.ui.app.cardShadow
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.bus.BusBoard
import edu.swun.aci.campus.bus.BusDayType
import edu.swun.aci.campus.bus.BusDirection
import edu.swun.aci.campus.bus.BusQuery
import edu.swun.aci.campus.bus.BusReadouts
import edu.swun.aci.campus.bus.BusServiceState
import java.io.IOException
import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException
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

private data class BusLoadKey(
    val direction: BusDirection,
    val dayType: BusDayType,
    val reloadToken: Int,
    val minuteKey: Long,
)

/**
 * 保护校车看板取数边界：取消继续抛出，I/O 故障归为传输失败，其它异常归为数据异常，
 * 不把动画或界面逻辑包进同一个 catch。
 */
internal suspend fun loadBusReadout(loader: BusBoardLoader, query: BusQuery): Readout<BusBoard> =
    try {
        loader.load(query)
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
    val reducedMotion = BusMotionPolicy.reducedMotion(rememberAnimatorDurationScale())

    var direction by remember { mutableStateOf(BusDirection.AIRPORT_TO_WUHOU) }
    var dayType by remember { mutableStateOf(BusDayType.forDate(now.toLocalDate())) }
    var manualDayType by remember { mutableStateOf(false) }
    var readout by remember { mutableStateOf<Readout<BusBoard>?>(null) }
    var swapping by remember { mutableStateOf(false) }
    var reloadToken by remember { mutableIntStateOf(0) }
    var loadVersion by remember { mutableIntStateOf(0) }
    var lastLoadedKey by remember { mutableStateOf<BusLoadKey?>(null) }
    var previousTime by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val busShift = remember { Animatable(0f) }
    val busAlpha = remember { Animatable(1f) }
    val busScale = remember { Animatable(1f) }
    val busNod = remember { Animatable(0f) }
    val speedAlpha = remember { Animatable(0f) }
    val stationPhase = remember { Animatable(0f) }
    val buttonRotation = remember { Animatable(0f) }
    val buttonScale = remember { Animatable(1f) }
    val trackCharge = remember { Animatable(0f) }
    val countdownPop = remember { Animatable(1f) }
    val listAlpha = remember { Animatable(1f) }
    val contentAlpha = remember { Animatable(1f) }
    val digitProgress = List(4) { remember { Animatable(1f) } }

    LaunchedEffect(now.toLocalDate()) {
        if (!manualDayType) dayType = BusDayType.forDate(now.toLocalDate())
    }

    LaunchedEffect(direction, dayType, reloadToken, now.minuteKey) {
        val key = BusLoadKey(direction, dayType, reloadToken, now.minuteKey)
        if (swapping || key == lastLoadedKey) return@LaunchedEffect
        val version = ++loadVersion
        val result = loadBusReadout(loader, BusQuery(direction, dayType, now))
        if (version == loadVersion && !swapping) {
            lastLoadedKey = key
            readout = result
        }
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

    suspend fun applyImmediately(target: BusDirection, next: Readout<BusBoard>, nextDayType: BusDayType) {
        direction = target
        dayType = nextDayType
        readout = next
        previousTime = null
        digitProgress.forEach { it.snapTo(1f) }
        if (!reducedMotion) {
            buttonRotation.animateTo(buttonRotation.value + 180f, tween(180))
        } else {
            buttonScale.snapTo(1f)
            contentAlpha.snapTo(0.4f)
            contentAlpha.animateTo(1f, tween(160))
        }
    }

    fun runTransition(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) {
        if (swapping) return
        scope.launch {
            swapping = true
            try {
                block()
            } finally {
                swapping = false
            }
        }
    }

    fun swapDirection() {
        val target = direction.reversed
        val targetKey = BusLoadKey(target, dayType, reloadToken, now.minuteKey)
        runTransition {
            val next = loadBusReadout(loader, BusQuery(target, dayType, now))
            lastLoadedKey = targetKey
            if (next is Readout.Failed) {
                direction = target
                readout = next
                return@runTransition
            }
            if (reducedMotion) {
                applyImmediately(target, next, dayType)
                return@runTransition
            }

            val oldTime = readout?.boardOrNull()?.next?.let { timeText(it.time) }
            val nextTime = next.boardOrNull()?.next?.let { timeText(it.time) }

            // 阶段一：按钮按下、车身蓄力后坐。
            buttonScale.snapTo(0.9f)
            busScale.animateTo(0.96f, tween(90))
            busShift.animateTo(-0.03f, tween(110))
            // 阶段二：加速驶出，速度线出现，站名向两侧滑出。
            launch { speedAlpha.animateTo(1f, tween(80)) }
            launch { stationPhase.animateTo(1f, tween(160)) }
            launch { busAlpha.animateTo(0f, tween(200, delayMillis = 60)) }
            launch { busScale.animateTo(1.05f, tween(260)) }
            busShift.animateTo(1.15f, tween(260, easing = FastOutLinearInEasing))

            // 阶段三：换向落地，新车从另一侧驶入。
            direction = target
            readout = next
            busShift.snapTo(-1.15f)
            busScale.snapTo(1f)
            busNod.snapTo(0f)
            stationPhase.snapTo(-1f)
            busAlpha.snapTo(0f)

            launch {
                busAlpha.animateTo(1f, tween(180))
                busShift.animateTo(
                    0f,
                    spring(dampingRatio = 0.58f, stiffness = 230f),
                )
            }
            launch {
                busNod.animateTo(-3f, tween(150))
                busNod.animateTo(0f, spring(dampingRatio = 0.5f, stiffness = 300f))
            }
            launch { stationPhase.animateTo(0f, tween(340, delayMillis = 40)) }
            launch {
                trackCharge.snapTo(0f)
                trackCharge.animateTo(1f, tween(300))
                trackCharge.animateTo(0f, tween(380))
            }
            launch { speedAlpha.animateTo(0f, tween(150)) }
            launch {
                buttonRotation.animateTo(
                    buttonRotation.value + 180f,
                    spring(dampingRatio = 0.5f, stiffness = 200f),
                )
            }
            launch {
                buttonScale.animateTo(
                    1f,
                    spring(dampingRatio = 0.5f, stiffness = 260f),
                )
            }
            launch {
                countdownPop.snapTo(1f)
                countdownPop.animateTo(1.06f, tween(110))
                countdownPop.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 320f))
            }

            rollDigits(oldTime, nextTime)
        }
    }

    fun selectDayType(next: BusDayType) {
        if (next == dayType || swapping) return
        manualDayType = true
        val targetKey = BusLoadKey(direction, next, reloadToken, now.minuteKey)
        runTransition {
            val nextReadout = loadBusReadout(loader, BusQuery(direction, next, now))
            lastLoadedKey = targetKey
            if (nextReadout is Readout.Failed) {
                dayType = next
                readout = nextReadout
                return@runTransition
            }
            val oldTime = readout?.boardOrNull()?.next?.let { timeText(it.time) }
            val nextTime = nextReadout.boardOrNull()?.next?.let { timeText(it.time) }
            dayType = next
            readout = nextReadout
            if (!reducedMotion) {
                launch {
                    listAlpha.snapTo(0.4f)
                    listAlpha.animateTo(1f, tween(240))
                }
                launch {
                    countdownPop.snapTo(1f)
                    countdownPop.animateTo(1.05f, tween(110))
                    countdownPop.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 320f))
                }
                rollDigits(oldTime, nextTime)
            } else {
                previousTime = null
                digitProgress.forEach { it.snapTo(1f) }
                launch {
                    contentAlpha.snapTo(0.5f)
                    contentAlpha.animateTo(1f, tween(160))
                }
            }
        }
    }

    fun handleNoticeAction(action: BusNoticeAction) {
        when (action) {
            BusNoticeAction.SYNC -> {
                reloadToken += 1
                onSync()
            }

            BusNoticeAction.RETRY -> {
                reloadToken += 1
                onRetry()
            }

            BusNoticeAction.VERIFY -> onVerify()
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = contentAlpha.value },
    ) {
        DayTypeTabs(
            selected = dayType,
            onSelect = ::selectDayType,
        )

        val current = readout
        if (current == null) {
            LoadingCard()
            return@Column
        }

        when (val view = busPageView(current)) {
            is BusPageView.Content -> {
                if (view.staleText != null) {
                    StaleBanner(
                        text = view.staleText,
                        onRefresh = {
                            reloadToken += 1
                            onSync()
                        },
                    )
                }
                val hero = view.model.hero
                if (hero == null) {
                    RouteCard(
                        direction = direction,
                        stationPhase = stationPhase.value,
                        buttonRotation = buttonRotation.value,
                        buttonScale = buttonScale.value,
                        enabled = !swapping,
                        reducedMotion = reducedMotion,
                        onSwap = ::swapDirection,
                    )
                } else {
                    HeroCard(
                        hero = hero,
                        serviceState = serviceStateOf(current),
                        direction = direction,
                        progress = current.boardOrNull()?.trackProgress ?: 0f,
                        stationPhase = stationPhase.value,
                        buttonRotation = buttonRotation.value,
                        buttonScale = buttonScale.value,
                        buttonEnabled = !swapping,
                        reducedMotion = reducedMotion,
                        swapping = swapping,
                        charge = trackCharge.value,
                        busShift = busShift.value,
                        busAlpha = busAlpha.value,
                        busScale = busScale.value,
                        busNod = busNod.value,
                        speedAlpha = speedAlpha.value,
                        previousTime = previousTime,
                        digitProgress = digitProgress.map { it.value },
                        countdownPop = countdownPop.value,
                        onSwap = ::swapDirection,
                    )
                }

                val empty = view.model.empty
                if (empty != null) {
                    EmptyCard(empty)
                } else {
                    Timetable(
                        rows = view.model.rows,
                        nextIndex = current.boardOrNull()?.nextIndex,
                        totalText = view.model.totalText,
                        listAlpha = listAlpha.value,
                        reducedMotion = reducedMotion,
                    )
                }

                view.model.tomorrow?.let { TomorrowCard(it) }
                view.model.note?.let { Note(it) }
            }

            is BusPageView.Notice -> {
                RouteCard(
                    direction = direction,
                    stationPhase = stationPhase.value,
                    buttonRotation = buttonRotation.value,
                    buttonScale = buttonScale.value,
                    enabled = !swapping,
                    reducedMotion = reducedMotion,
                    onSwap = ::swapDirection,
                )
                NoticeCard(view, onAction = ::handleNoticeAction)
            }
        }
    }
}

private fun Readout<BusBoard>.boardOrNull(): BusBoard? = when (this) {
    is Readout.Fresh -> value
    is Readout.Stale -> value
    is Readout.Missing, is Readout.Failed -> null
}

private fun serviceStateOf(readout: Readout<BusBoard>): BusServiceState =
    readout.boardOrNull()?.serviceState ?: BusServiceState.ENDED

// ---------------------------------------------------------------- 顶部控件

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
                    .clickable(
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
                    fontSize = 10.5.sp,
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
    stationPhase: Float,
    buttonRotation: Float,
    buttonScale: Float,
    enabled: Boolean,
    reducedMotion: Boolean,
    onSwap: () -> Unit,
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
            stationPhase = stationPhase,
            buttonRotation = buttonRotation,
            buttonScale = buttonScale,
            enabled = enabled,
            reducedMotion = reducedMotion,
            onSwap = onSwap,
        )
    }
}

@Composable
private fun RouteHeader(
    direction: BusDirection,
    stationPhase: Float,
    buttonRotation: Float,
    buttonScale: Float,
    enabled: Boolean,
    reducedMotion: Boolean,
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
                .graphicsLayer {
                    rotationZ = buttonRotation
                    scaleX = buttonScale
                    scaleY = buttonScale
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = enabled,
                    onClick = onSwap,
                )
                .semantics { contentDescription = "切换往返方向" },
            contentAlignment = Alignment.Center,
        ) {
            SwapGlyph()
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
private fun SwapGlyph() {
    androidx.compose.foundation.Canvas(Modifier.size(19.dp)) {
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

// ---------------------------------------------------------------- 发车台

@Composable
private fun HeroCard(
    hero: BusHeroCopy,
    serviceState: BusServiceState,
    direction: BusDirection,
    progress: Float,
    stationPhase: Float,
    buttonRotation: Float,
    buttonScale: Float,
    buttonEnabled: Boolean,
    reducedMotion: Boolean,
    swapping: Boolean,
    charge: Float,
    busShift: Float,
    busAlpha: Float,
    busScale: Float,
    busNod: Float,
    speedAlpha: Float,
    previousTime: String?,
    digitProgress: List<Float>,
    countdownPop: Float,
    onSwap: () -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .fillMaxWidth()
            .cardShadow(shape, 10.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(start = 16.dp, end = 16.dp, top = 15.dp, bottom = 14.dp),
    ) {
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

        Spacer(Modifier.height(13.dp))
        RouteHeader(
            direction = direction,
            stationPhase = stationPhase,
            buttonRotation = buttonRotation,
            buttonScale = buttonScale,
            enabled = buttonEnabled,
            reducedMotion = reducedMotion,
            onSwap = onSwap,
        )
        Spacer(Modifier.height(2.dp))

        BusTrack(
            progress = progress,
            serviceState = serviceState,
            reducedMotion = reducedMotion,
            swapping = swapping,
            charge = charge,
            busShift = busShift,
            busAlpha = busAlpha,
            busScale = busScale,
            busNod = busNod,
            speedAlpha = speedAlpha,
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
                    modifier = Modifier
                        .graphicsLayer {
                            scaleX = countdownPop
                            scaleY = countdownPop
                        }
                        .padding(bottom = 4.dp),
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
        BusServiceState.ENDED -> AppColors.Ink5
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

// ---------------------------------------------------------------- 时刻表与状态卡

@Composable
private fun Timetable(
    rows: List<BusRowCopy>,
    nextIndex: Int?,
    totalText: String,
    listAlpha: Float,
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
            .border(1.dp, AppColors.CardLine, RoundedCornerShape(18.dp))
            .graphicsLayer { alpha = listAlpha },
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
private fun StaleBanner(text: String, onRefresh: () -> Unit) {
    Row(
        modifier = Modifier
            .padding(start = 16.dp, end = 16.dp, top = 10.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AppColors.WarnBg)
            .clickable(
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
            text = "刷新",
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
                .clip(RoundedCornerShape(12.dp))
                .background(AppColors.Primary)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { onAction(notice.action) },
                )
                .padding(horizontal = 18.dp, vertical = 10.dp),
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

// ---------------------------------------------------------------- 时间与系统设置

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

/** 系统「动画时长缩放」为 0 等价于减弱动态效果；设置变化时实时跟随。 */
@Composable
private fun rememberAnimatorDurationScale(): Float {
    val context = LocalContext.current
    var scale by remember { mutableStateOf(readAnimatorScale(context)) }
    DisposableEffect(context) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                scale = readAnimatorScale(context)
            }
        }
        context.contentResolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
            false,
            observer,
        )
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    return scale
}

private fun readAnimatorScale(context: android.content.Context): Float =
    Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    )
