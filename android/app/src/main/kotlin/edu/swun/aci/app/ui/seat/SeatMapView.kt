package edu.swun.aci.app.ui.seat

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.motion.reflowSpec
import edu.swun.aci.app.ui.app.motion.rememberSystemReducedMotion
import edu.swun.aci.seat.*
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class SeatMapMode { TODAY, TOMORROW }

private data class SeatMarker(val key: SeatKey, val point: SeatPoint, val mark: AtlasMark, val rank: Int?, val label: String = point.seatNum.trimStart('0').ifEmpty { "0" })

@Composable
fun SeatMapView(
    area: SeatArea,
    mode: SeatMapMode,
    preferredRanks: Map<SeatKey, Int>,
    todayKinds: Map<SeatKey, TodayCandidateKind>,
    focusedKey: SeatKey?,
    focusTick: Int,
    onSeatTap: (SeatKey) -> Unit,
    todayMapCaption: String = "未查余座",
    modifier: Modifier = Modifier,
    topInset: Dp = 0.dp,
    bottomInset: Dp = 0.dp,
    showControls: Boolean = true,
    todayAreaEvaluated: Boolean = false,
) {
    val density = LocalDensity.current.density
    val onTap by rememberUpdatedState(onSeatTap)
    val markers = remember(area.id, mode, preferredRanks, todayKinds, todayAreaEvaluated) {
        area.points.map { p ->
            val k = SeatKey(area.roomId, p.seatNum)
            SeatMarker(k, p, atlasMark(mode, todayKinds[k], todayAreaEvaluated, preferredRanks[k]), preferredRanks[k])
        }
    }
    val focused = remember(markers, focusedKey) { markers.firstOrNull { it.key == focusedKey } }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val geometry = remember(area.id, viewport, density) { SeatAtlasGeometry(area,
        viewport.width.coerceAtLeast(1).toFloat(), viewport.height.coerceAtLeast(1).toFloat(), density) }
    val lens = remember(area.id, density) { SeatMapLens() }
    val scope = rememberCoroutineScope()
    val reduced = rememberSystemReducedMotion()
    val spec = reflowSpec<Float>(0.001f)
    fun moveTo(target: AtlasCamera) = lens.fly(scope, geometry, target, reduced, spec)
    val currentMove by rememberUpdatedState(::moveTo)
    val focus by rememberUpdatedState(focused)
    DisposableEffect(lens) { onDispose { lens.takeControl() } }
    SideEffect {
        lens.resized(geometry, focused?.point)
        if (reduced) lens.settle(geometry)
    }
    // Resizing the actions below a selected seat is not a second locate command.
    val measured = viewport.width > 0 && viewport.height > 0
    LaunchedEffect(lens, measured, focusTick) {
        val p = focus?.point
        if (measured && p != null && focusTick > 0) currentMove(geometry.centerOn(p.x, p.y, geometry.detailScale))
    }
    val numberPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    } }
    val informativeMarks = remember(mode, todayAreaEvaluated) {
        when {
            mode == SeatMapMode.TOMORROW -> listOf(AtlasMark.POSITION, AtlasMark.SAVED)
            todayAreaEvaluated -> listOf(AtlasMark.FULL, AtlasMark.PARTIAL, AtlasMark.LATER, AtlasMark.BLOCKED)
            else -> listOf(AtlasMark.UNKNOWN)
        }
    }
    val canvasBg = AppColors.Cell
    val frame = RoundedCornerShape(15.dp)
    Column(modifier.clipToBounds().background(AppColors.Card)) {
        Column(Modifier.weight(1f).fillMaxWidth().then(if (showControls)
            Modifier.clip(frame).background(canvasBg).border(1.dp, AppColors.Line, frame)
            else Modifier)) {
            Canvas(
                Modifier.weight(1f).fillMaxWidth()
                    .then(if (showControls) Modifier else Modifier.padding(top = topInset, bottom = bottomInset))
                    .onSizeChanged { viewport = it }.clipToBounds().background(canvasBg)
                    .semantics {
                        contentDescription = "${area.shortName}座位图，${area.capacity}席。" +
                            (if (mode == SeatMapMode.TODAY) todayMapCaption else "可通过找座号添加候选。") +
                            (focused?.let { " 已定位 ${it.key.seatNum} 号。${it.mark.title}。" } ?: "")
                        focused?.let { s -> onClick(label = if (mode == SeatMapMode.TODAY) "查看定位座位"
                            else if (s.rank == null) "加入定位座位" else "移除定位座位") { onTap(s.key); true } }
                    }
                    .pointerInput(geometry) {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            lens.place(geometry, geometry.transform(lens.displayed(geometry), centroid.x, centroid.y, pan.x, pan.y, zoom))
                        }
                    }
                    .pointerInput(geometry) {
                        detectTapGestures(
                            onPress = { lens.takeControl() },
                            onDoubleTap = { p ->
                                val current = lens.displayed(geometry)
                                currentMove(if (geometry.canPick(current)) geometry.overview else geometry.inspect(current, p.x, p.y))
                            },
                            onTap = { p ->
                                val current = lens.displayed(geometry)
                                if (geometry.canPick(current)) {
                                    geometry.nearest(current, p.x, p.y)?.let { onTap(SeatKey(area.roomId, it.seatNum)) }
                                } else {
                                    // A map tap is reversible inspection; never toggle a tiny overview dot.
                                    currentMove(geometry.inspect(current, p.x, p.y))
                                }
                            },
                        )
                    },
            ) {
                val camera = lens.displayed(geometry)
                fun project(p: SeatPoint) = Offset(geometry.screenX(camera, p.x), geometry.screenY(camera, p.y))
                val pitch = area.seatSize * camera.scale
                val side = max(1.4.dp.toPx(), pitch * .82f)
                val numberSize = min(15.dp.toPx(), side * .44f)
                numberPaint.textSize = numberSize
                val baseline = -(numberPaint.ascent() + numberPaint.descent()) / 2f
                for (s in markers) {
                    val at = project(s.point)
                    if (at.x < -side || at.y < -side || at.x > size.width + side || at.y > size.height + side) continue
                    val active = s == focused || (mode == SeatMapMode.TOMORROW && s.rank != null)
                    drawAtlasMark(s.mark, at, side, focused = active)
                    numberPaint.color = s.mark.ink().toArgb()
                    drawIntoCanvas { it.nativeCanvas.drawText(s.label, at.x, at.y + baseline, numberPaint) }
                }
            }
            if (showControls) AtlasControls(lens, geometry, ::moveTo)
        }
        if (showControls) AtlasLegend(informativeMarks)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AtlasLegend(marks: List<AtlasMark>) {
    FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        marks.forEach { mark ->
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(11.dp)) { drawAtlasMark(mark, center, size.minDimension * .85f) }
                Text(mark.title, color = AppColors.Ink2, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun AtlasControls(lens: SeatMapLens, geometry: SeatAtlasGeometry, moveTo: (AtlasCamera) -> Unit) {
    val camera = lens.displayed(geometry)
    val scaleFraction = camera.scale / geometry.overview.scale
    Row(Modifier.fillMaxWidth().padding(end = 7.dp, bottom = 7.dp), horizontalArrangement = Arrangement.End) {
        val shape = RoundedCornerShape(10.dp)
        Row(Modifier.clip(shape).background(AppColors.Card).border(1.dp, AppColors.Line, shape)
            .semantics { stateDescription = "地图缩放 ${(scaleFraction * 100).roundToInt()}%" },
            verticalAlignment = Alignment.CenterVertically) {
            ZoomKey("↺", "重置视图", true) { moveTo(geometry.overview) }
            ControlDivider()
            ZoomKey("−", "缩小地图", scaleFraction > 1.001f) {
                moveTo(geometry.transform(lens.intended(geometry), geometry.width/2, geometry.height/2, 0f, 0f, 1f / 1.8f))
            }
            ControlDivider()
            ZoomKey("+", "放大地图", camera.scale < geometry.maxScale - .001f) {
                moveTo(geometry.transform(lens.intended(geometry), geometry.width/2, geometry.height/2, 0f, 0f, 1.8f))
            }
        }
    }
}

@Composable private fun ControlDivider() { Spacer(Modifier.width(1.dp).height(48.dp).background(AppColors.Line)) }

@Composable
private fun ZoomKey(glyph: String, name: String, enabled: Boolean, click: () -> Unit) {
    Box(Modifier.size(48.dp).semantics { contentDescription = name }
        .clickable(enabled = enabled, role = Role.Button, onClick = click), contentAlignment = Alignment.Center) {
        Text(glyph, fontSize = 20.sp, color = if (enabled) AppColors.Ink else AppColors.Ink4)
    }
}
