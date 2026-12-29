package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.seat.SeatArea
import edu.swun.aci.seat.SeatKey
import edu.swun.aci.seat.SeatPoint
import edu.swun.aci.seat.TodayCandidateKind
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** 选座地图模式：决定座位上色与点选行为。 */
enum class SeatMapMode { TODAY, TOMORROW }

/**
 * 原生 Compose 选座地图：按实测中心点等比绘制，支持单指拖动、双指缩放、点击选座、
 * 放大后显示三位座号与全局顺位、回全图与搜索定位。
 *
 * 总览（座格小于 20dp）点击先放大，不直接选座，避免误触。
 */
@Composable
fun SeatMapView(
    area: SeatArea,
    mode: SeatMapMode,
    preferredRanks: Map<SeatKey, Int>,
    todayKinds: Map<SeatKey, TodayCandidateKind>,
    focusedKey: SeatKey?,
    focusTick: Int,
    onSeatTap: (SeatKey) -> Unit,
    todayMapCaption: String = "灰点为座位位置 · 未查余座",
    modifier: Modifier = Modifier,
    topInset: Dp = 0.dp,
    bottomInset: Dp = 0.dp,
    showControls: Boolean = true,
) {
    val textMeasurer = rememberTextMeasurer()
    val tapSeat by rememberUpdatedState(onSeatTap)
    val density = LocalDensity.current
    val focusSizePx = with(density) { 40.dp.toPx() }
    val pickSizePx = with(density) { 20.dp.toPx() }
    val topInsetPx = with(density) { topInset.toPx() }
    val bottomInsetPx = with(density) { bottomInset.toPx() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember(area.id) { mutableFloatStateOf(0f) }
    var cx by remember(area.id) { mutableFloatStateOf((area.minX + area.maxX) / 2f) }
    var cy by remember(area.id) { mutableFloatStateOf((area.minY + area.maxY) / 2f) }

    fun usableWidth(): Float = max(120f, size.width - 24f)
    fun usableHeight(): Float = max(1f, size.height - topInsetPx - bottomInsetPx)
    fun anchorX(): Float = size.width / 2f
    fun anchorY(): Float = topInsetPx + usableHeight() / 2f

    fun fitScale(): Float {
        if (size.width <= 0 || size.height <= 0) return 1f
        val pad = area.seatSize * 2.4f
        val worldW = (area.maxX - area.minX) + pad * 2
        val worldH = (area.maxY - area.minY) + pad * 2
        return min(usableWidth() / worldW, usableHeight() / worldH).coerceAtLeast(0.001f)
    }

    fun minScale(): Float = fitScale() * 0.85f
    fun maxScale(): Float = max(fitScale() * 9f, focusSizePx / area.seatSize)

    fun clampCamera() {
        val pad = area.seatSize * 3f
        cx = cx.coerceIn(area.minX - pad, area.maxX + pad)
        cy = cy.coerceIn(area.minY - pad, area.maxY + pad)
    }

    fun resetView() {
        val fit = fitScale()
        if (fit <= 0f) return
        cx = (area.minX + area.maxX) / 2f
        cy = (area.minY + area.maxY) / 2f
        scale = fit
    }

    fun zoomAt(screen: Offset, factor: Float) {
        if (scale <= 0f || size.width <= 0) return
        val beforeX = (screen.x - anchorX()) / scale + cx
        val beforeY = (screen.y - anchorY()) / scale + cy
        val next = (scale * factor).coerceIn(minScale(), maxScale())
        cx = beforeX - (screen.x - anchorX()) / next
        cy = beforeY - (screen.y - anchorY()) / next
        scale = next
        clampCamera()
    }

    LaunchedEffect(area.id, size) {
        if (size.width > 0 && size.height > 0) resetView()
    }
    LaunchedEffect(focusTick, area.id, size) {
        val key = focusedKey ?: return@LaunchedEffect
        if (key.roomId != area.roomId || size.width <= 0) return@LaunchedEffect
        if (area.pointsBySeat[key.seatNum] == null) return@LaunchedEffect
        // Search and recommendation locate a seat in its room, not in an isolated close-up.
        // The enlarged pin keeps the exact point identifiable even when the full map is visible.
        resetView()
    }

    Box(modifier.onSizeChanged { size = it }) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .semantics {
                    contentDescription = "${area.shortName}座位图，${area.capacity}席。" +
                        (if (mode == SeatMapMode.TODAY) todayMapCaption else "可通过找座号添加候选。") +
                        (focusedKey?.takeIf { it.roomId == area.roomId }?.let { " 已定位 ${it.seatNum} 号。" } ?: "")
                }
                .background(AppColors.Card)
                .pointerInput(area.id) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        if (scale <= 0f) resetView()
                        val next = (scale * zoom).coerceIn(minScale(), maxScale())
                        val beforeX = (centroid.x - anchorX()) / scale + cx
                        val beforeY = (centroid.y - anchorY()) / scale + cy
                        cx = beforeX - (centroid.x + pan.x - anchorX()) / next
                        cy = beforeY - (centroid.y + pan.y - anchorY()) / next
                        scale = next
                        clampCamera()
                    }
                }
                .pointerInput(area.id, scale, mode, focusedKey) {
                    detectTapGestures { tap ->
                        if (scale <= 0f) return@detectTapGestures
                        val seatPx = area.seatSize * scale
                        if (seatPx < pickSizePx) {
                            // An explicitly located seat has its own touch target in overview.
                            val key = focusedKey?.takeIf { it.roomId == area.roomId }
                            val selected = key?.let { area.pointsBySeat[it.seatNum] }
                            if (key != null && selected != null) {
                                val at = Offset((selected.x - cx) * scale + anchorX(), (selected.y - cy) * scale + anchorY())
                                if ((tap - at).getDistance() <= 16.dp.toPx()) {
                                    tapSeat(key)
                                    return@detectTapGestures
                                }
                            }
                            zoomAt(tap, 2.2f)
                            return@detectTapGestures
                        }
                        val worldX = (tap.x - anchorX()) / scale + cx
                        val worldY = (tap.y - anchorY()) / scale + cy
                        val tolerance = max(area.seatSize * 0.62f, 10f / scale)
                        var best: SeatPoint? = null
                        var bestDist = Float.MAX_VALUE
                        for (point in area.points) {
                            val dx = point.x - worldX
                            val dy = point.y - worldY
                            if (kotlin.math.abs(dx) <= tolerance && kotlin.math.abs(dy) <= tolerance) {
                                val d = dx * dx + dy * dy
                                if (d < bestDist) {
                                    bestDist = d
                                    best = point
                                }
                            }
                        }
                        val hit = best
                        if (hit != null) {
                            tapSeat(SeatKey(area.roomId, hit.seatNum))
                        } else {
                            zoomAt(tap, 1.8f)
                        }
                    }
                },
        ) {
            if (scale <= 0f || size.width <= 0) return@Canvas
            val centerX = anchorX()
            val centerY = anchorY()
            fun toScreen(x: Float, y: Float): Offset =
                Offset((x - cx) * scale + centerX, (y - cy) * scale + centerY)

            val pad = area.seatSize * 1.15f
            val tl = toScreen(area.minX - pad, area.minY - pad)
            val br = toScreen(area.maxX + pad, area.maxY + pad)
            drawRoundRect(
                color = AppColors.Raised.copy(alpha = 0.55f),
                topLeft = tl,
                size = Size(br.x - tl.x, br.y - tl.y),
                cornerRadius = CornerRadius(18.dp.toPx(), 18.dp.toPx()),
            )
            drawRoundRect(
                color = AppColors.Line,
                topLeft = tl,
                size = Size(br.x - tl.x, br.y - tl.y),
                cornerRadius = CornerRadius(18.dp.toPx(), 18.dp.toPx()),
                style = Stroke(width = 1.2f),
            )

            val seatPx = area.seatSize * scale
            val side = max(2.8f, seatPx * 0.78f)
            val corner = side * 0.28f
            val showLabel = seatPx >= 20.dp.toPx()
            val labelStyle = TextStyle(
                color = AppColors.Ink2,
                fontSize = (side * 0.44f).toSp(),
                fontWeight = FontWeight.Medium,
            )
            val activeLabelStyle = TextStyle(
                color = AppColors.OnPrimary,
                fontSize = (side * 0.44f).toSp(),
                fontWeight = FontWeight.SemiBold,
            )
            val rankStyle = TextStyle(
                color = AppColors.OnPrimary,
                fontSize = (side * 0.42f).toSp(),
                fontWeight = FontWeight.Bold,
            )
            for (point in area.points) {
                val sx = (point.x - cx) * scale + centerX
                val sy = (point.y - cy) * scale + centerY
                if (sx < -side || sy < -side || sx > size.width + side || sy > size.height + side) continue
                val key = SeatKey(area.roomId, point.seatNum)
                val rank = preferredRanks[key]
                val focused = focusedKey == key
                val todayKind = if (mode == SeatMapMode.TODAY) todayKinds[key] else null
                val color: Color = when {
                    focused -> AppColors.Live
                    mode == SeatMapMode.TODAY -> when (todayKind) {
                        TodayCandidateKind.FULL -> AppColors.Ok
                        TodayCandidateKind.PARTIAL -> AppColors.Warn
                        TodayCandidateKind.LATER -> AppColors.Live
                        null -> AppColors.Ink3.copy(alpha = 0.70f)
                    }
                    rank != null -> AppColors.Primary
                    else -> AppColors.Ink3.copy(alpha = 0.70f)
                }
                drawRoundRect(
                    color = color,
                    topLeft = Offset(sx - side / 2f, sy - side / 2f),
                    size = Size(side, side),
                    cornerRadius = CornerRadius(corner, corner),
                )
                if (showLabel) {
                    val text = point.seatNum
                    val highlighted = focused ||
                        (rank != null && mode == SeatMapMode.TOMORROW) ||
                        (todayKind == TodayCandidateKind.FULL || todayKind == TodayCandidateKind.PARTIAL)
                    val style = if (highlighted) activeLabelStyle else labelStyle
                    val measured = textMeasurer.measure(text, style)
                    drawText(
                        textLayoutResult = measured,
                        topLeft = Offset(sx - measured.size.width / 2f, sy - measured.size.height / 2f),
                    )
                }
                if (mode == SeatMapMode.TOMORROW && rank != null && seatPx >= 16.dp.toPx()) {
                    val badgeRadius = max(4.5f, side * 0.34f)
                    val badgeCenter = Offset(sx + side * 0.42f, sy - side * 0.42f)
                    drawCircle(color = AppColors.Ok, radius = badgeRadius, center = badgeCenter)
                    val text = if (rank > 99) "99" else rank.toString()
                    val measured = textMeasurer.measure(text, rankStyle.copy(fontSize = (badgeRadius * 1.15f).toSp()))
                    drawText(
                        textLayoutResult = measured,
                        topLeft = Offset(
                            badgeCenter.x - measured.size.width / 2f,
                            badgeCenter.y - measured.size.height / 2f,
                        ),
                    )
                }
            }
            // Draw the selected pin on top of all neighbors; its label does not depend on map zoom.
            val selected = focusedKey?.takeIf { it.roomId == area.roomId }
                ?.let { area.pointsBySeat[it.seatNum] }
            if (selected != null) {
                val at = toScreen(selected.x, selected.y)
                if (at.x in 0f..size.width.toFloat() && at.y in topInsetPx..(size.height - bottomInsetPx)) {
                    val radius = max(9.dp.toPx(), side * 0.73f)
                    drawCircle(AppColors.Card, radius + 2.dp.toPx(), at)
                    drawCircle(AppColors.Live, radius, at, style = Stroke(width = 2.dp.toPx()))
                    drawCircle(AppColors.Live, max(3.dp.toPx(), side * 0.40f), at)
                    if (!showLabel) {
                        val label = textMeasurer.measure(selected.seatNum, TextStyle(
                            color = AppColors.OnPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold))
                        val padX = 7.dp.toPx()
                        val padY = 3.dp.toPx()
                        val w = label.size.width + 2 * padX
                        val h = label.size.height + 2 * padY
                        val x = (at.x - w / 2f).coerceIn(2.dp.toPx(), (size.width - w - 2.dp.toPx()).coerceAtLeast(2.dp.toPx()))
                        val y = if (at.y - radius - h - 4.dp.toPx() >= topInsetPx) at.y - radius - h - 4.dp.toPx()
                            else at.y + radius + 4.dp.toPx()
                        drawRoundRect(AppColors.Live, Offset(x, y), Size(w, h), CornerRadius(6.dp.toPx()))
                        drawText(label, topLeft = Offset(x + padX, y + padY))
                    } else {
                        val label = textMeasurer.measure(selected.seatNum, activeLabelStyle)
                        drawText(label, topLeft = at - Offset(label.size.width / 2f, label.size.height / 2f))
                    }
                }
            }
        }

        if (showControls) {
        // 缩放与回全图控件
        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 7.dp, bottom = 5.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                MapChip(text = "全图", onClick = { resetView() })
                MapChip(text = "+", onClick = {
                    zoomAt(Offset(size.width / 2f, size.height / 2f), 1.35f)
                })
                MapChip(text = "−", onClick = {
                    zoomAt(Offset(size.width / 2f, size.height / 2f), 1f / 1.35f)
                })
            }
        }

        val pickable = scale > 0f && area.seatSize * scale >= pickSizePx
        Text(
            text = when {
                mode == SeatMapMode.TODAY -> todayMapCaption
                pickable -> "可点选 · 点击座号加入或移除全局顺位"
                focusedKey?.roomId == area.roomId -> "点高亮座位，或放大地图选座"
                else -> "点图放大，再点座号加入候选"
            },
            color = AppColors.Ink3,
            fontSize = 11.sp,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 7.dp, top = 5.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(AppColors.Card.copy(alpha = 0.92f))
                .border(1.dp, AppColors.Line, RoundedCornerShape(999.dp))
                .padding(horizontal = 10.dp, vertical = 5.dp),
        )
        }
    }
}

@Composable
private fun MapChip(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(AppColors.Card.copy(alpha = 0.94f))
            .border(1.dp, AppColors.Line, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = AppColors.Ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}
