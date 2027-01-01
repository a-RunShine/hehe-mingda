package edu.swun.aci.app.ui.seat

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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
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

private data class SeatMarker(val key: SeatKey, val point: SeatPoint, val mark: AtlasMark, val rank: Int?)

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
    val measurer = rememberTextMeasurer(cacheSize = 64)
    val informativeMarks = remember(mode, todayAreaEvaluated) {
        when {
            mode == SeatMapMode.TOMORROW -> listOf(AtlasMark.POSITION, AtlasMark.SAVED)
            todayAreaEvaluated -> listOf(AtlasMark.FULL, AtlasMark.PARTIAL, AtlasMark.LATER, AtlasMark.BLOCKED)
            else -> listOf(AtlasMark.UNKNOWN)
        }
    }
    val canvasBg = lerp(AppColors.Card, AppColors.PrimarySoft, .13f)
    Column(modifier.clipToBounds().background(AppColors.Card)) {
        if (showControls) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                informativeMarks.forEach { mark ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Canvas(Modifier.size(10.dp)) { drawAtlasMark(mark, center, size.minDimension * .72f) }
                        Text(mark.title, color = AppColors.Ink2, fontSize = 11.sp)
                    }
                }
            }
        }
        Canvas(
            Modifier.weight(1f).fillMaxWidth()
                .then(if (showControls) Modifier else Modifier.padding(top = topInset, bottom = bottomInset))
                .onSizeChanged { viewport = it }.clipToBounds().background(canvasBg)
                .semantics {
                    contentDescription = "${area.shortName}座位图，${area.capacity}席。" +
                        (if (mode == SeatMapMode.TODAY) todayMapCaption else "可通过找座号添加候选。") +
                        (focused?.let { " 已定位 ${it.key.seatNum} 号。" } ?: "")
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
            val labeled = geometry.canPick(camera)
            val semicolor = AppColors.Ink
            val labelStyle = TextStyle(color = semicolor, fontWeight = FontWeight.SemiBold,
                fontSize = min(14.dp.toPx(), side * .36f).toSp(), fontFamily = FontFamily.Monospace)
            for (s in markers) {
                val at = project(s.point)
                if (at.x < -side || at.y < -side || at.x > size.width + side || at.y > size.height + side) continue
                if (!labeled) {
                    drawAtlasMark(s.mark, at, side)
                } else {
                    val w = side * 1.13f
                    val h = side * .89f
                    val tl = at - Offset(w / 2, h / 2)
                    val radius = CornerRadius(min(6.dp.toPx(), side * .20f))
                    val active = s == focused || s.rank != null && mode == SeatMapMode.TOMORROW
                    val tint = if (active) AppColors.PrimaryInk else s.mark.ink()
                    drawRoundRect(if (active) AppColors.PrimarySoft else lerp(canvasBg, tint, .06f), tl, Size(w,h), radius)
                    drawRoundRect(tint.copy(alpha = if (active) 1f else .55f), tl, Size(w,h), radius,
                        style = Stroke(width = (if (active) 2.dp else 1.dp).toPx()))
                    val text = measurer.measure(s.point.seatNum, labelStyle)
                    drawText(text, topLeft = at - Offset(text.size.width/2f, text.size.height/2f))
                    val dot = min(9.dp.toPx(), side * .23f)
                    val node = Offset(tl.x + w - dot * .35f, tl.y + dot * .12f)
                    if (s.rank != null && mode == SeatMapMode.TOMORROW) {
                        val badge = measurer.measure(s.rank.toString(), TextStyle(color = AppColors.OnPrimary,
                            fontWeight = FontWeight.Bold, fontSize = 9.sp))
                        val bw = max(12.dp.toPx(), badge.size.width + 4.dp.toPx())
                        val bh = max(12.dp.toPx(), badge.size.height.toFloat())
                        drawRoundRect(AppColors.PrimaryInk, node - Offset(bw/2,bh/2), Size(bw,bh), CornerRadius(bh / 2))
                        drawText(badge, topLeft = node - Offset(badge.size.width / 2f, badge.size.height / 2f))
                    } else if (mode == SeatMapMode.TODAY) {
                        drawCircle(canvasBg, dot * .79f, node)
                        drawAtlasMark(s.mark, node, dot)
                    }
                }
            }
            focused?.let { s ->
                val at = project(s.point)
                if (at.x !in 0f..size.width || at.y !in 0f..size.height) return@let
                if (!labeled) {
                    drawCircle(canvasBg, 6.dp.toPx(), at)
                    drawCircle(AppColors.PrimaryInk, 4.dp.toPx(), at)
                }
                val label = measurer.measure(if (labeled) "已定位" else s.point.seatNum,
                    TextStyle(color = AppColors.OnPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold))
                val w = label.size.width + 13.dp.toPx()
                val h = label.size.height + 5.dp.toPx()
                val gap = if (labeled) side * .5f else 6.dp.toPx()
                val x = (at.x - w/2).coerceIn(1f, (size.width - w - 1f).coerceAtLeast(1f))
                val y = if (at.y - gap - h - 3.dp.toPx() >= 0) at.y - gap - h - 3.dp.toPx()
                    else at.y + gap + 3.dp.toPx()
                drawRoundRect(AppColors.PrimaryInk, Offset(x,y), Size(w,h), CornerRadius(7.dp.toPx()))
                drawText(label, topLeft = Offset(x + (w - label.size.width)/2, y + (h - label.size.height)/2))
            }
        }
        if (showControls) AtlasControls(area, lens, geometry, ::moveTo)
    }
}

@Composable
private fun AtlasControls(area: SeatArea, lens: SeatMapLens, geometry: SeatAtlasGeometry, moveTo: (AtlasCamera) -> Unit) {
    val camera = lens.displayed(geometry)
    val scaleFraction = camera.scale / geometry.overview.scale
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button) { moveTo(geometry.overview) }
            .heightIn(min = 48.dp).padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Locator(area, geometry.normalizedWindow(camera))
            Text("全图", color = AppColors.Ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.weight(1f))
        ZoomKey("−", "缩小地图", scaleFraction > 1.001f) {
            moveTo(geometry.transform(lens.intended(geometry), geometry.width/2, geometry.height/2, 0f, 0f, 1f / 1.8f))
        }
        Text("${(scaleFraction * 100).roundToInt()}%", color = AppColors.Ink2,
            fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        ZoomKey("+", "放大地图", camera.scale < geometry.maxScale - .001f) {
            moveTo(geometry.transform(lens.intended(geometry), geometry.width/2, geometry.height/2, 0f, 0f, 1.8f))
        }
    }
}

@Composable
private fun ZoomKey(glyph: String, name: String, enabled: Boolean, click: () -> Unit) {
    Box(Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).semantics { contentDescription = name }
        .clickable(enabled = enabled, role = Role.Button, onClick = click), contentAlignment = Alignment.Center) {
        Text(glyph, fontSize = 21.sp, color = if (enabled) AppColors.Ink else AppColors.Ink4)
    }
}

/** Miniature uses the same measured points and extent as the lens. No speculative walls or north arrow. */
@Composable private fun Locator(area: SeatArea, visible: AtlasRange) {
    Canvas(Modifier.size(width = 47.dp, height = 30.dp).clip(RoundedCornerShape(4.dp)).background(AppColors.Raised)) {
        val ax = area.minX - area.seatSize
        val ay = area.minY - area.seatSize
        val w = area.maxX + area.seatSize - ax
        val h = area.maxY + area.seatSize - ay
        val z = min((size.width - 5.dp.toPx()) / w, (size.height - 5.dp.toPx()) / h)
        val origin = center - Offset(w*z/2,h*z/2)
        area.points.forEach { p ->
            drawCircle(AppColors.Ink4, max(.40.dp.toPx(), area.seatSize * z * .40f),
                origin + Offset((p.x - ax)*z,(p.y - ay)*z))
        }
        val tl = origin + Offset(visible.left*w*z,visible.top*h*z)
        val bounds = Size(max(1.5.dp.toPx(),(visible.right-visible.left)*w*z),
            max(1.5.dp.toPx(),(visible.bottom-visible.top)*h*z))
        drawRect(AppColors.PrimaryInk, tl, bounds, style = Stroke(1.dp.toPx()))
    }
}
