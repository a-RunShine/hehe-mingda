package edu.swun.aci.app.ui.seat

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.seat.TodayCandidateKind

/** Shape is redundant with color. A non-result in a queried room is not necessarily occupied. */
internal enum class AtlasMark(val title: String) {
    FULL("全程"), PARTIAL("连续"), LATER("稍后"), BLOCKED("不可约"), UNKNOWN("未核实"),
    POSITION("座位"), SAVED("候选"),
}

internal fun atlasMark(mode: SeatMapMode, kind: TodayCandidateKind?, queried: Boolean, rank: Int?): AtlasMark =
    if (mode == SeatMapMode.TOMORROW) {
        if (rank != null) AtlasMark.SAVED else AtlasMark.POSITION
    } else when (kind) {
        TodayCandidateKind.FULL -> AtlasMark.FULL
        TodayCandidateKind.PARTIAL -> AtlasMark.PARTIAL
        TodayCandidateKind.LATER -> AtlasMark.LATER
        null -> if (queried) AtlasMark.BLOCKED else AtlasMark.UNKNOWN
    }

internal fun AtlasMark.ink(): Color = when (this) {
    AtlasMark.FULL -> AppColors.LiveInk
    AtlasMark.PARTIAL -> AppColors.WarnInk
    AtlasMark.LATER -> AppColors.LiveInk
    AtlasMark.SAVED -> AppColors.PrimaryInk
    AtlasMark.BLOCKED, AtlasMark.UNKNOWN, AtlasMark.POSITION -> AppColors.Ink3
}

internal fun DrawScope.drawAtlasMark(mark: AtlasMark, p: Offset, side: Float) {
    val r = side / 2
    val topLeft = p - Offset(r, r)
    val bounds = Size(side, side)
    val round = CornerRadius(side * .22f)
    val ink = mark.ink()
    val stroke = (side * .13f).coerceIn(.55.dp.toPx(), 2.dp.toPx())
    when (mark) {
        AtlasMark.FULL, AtlasMark.SAVED -> drawRoundRect(ink, topLeft, bounds, round)
        AtlasMark.PARTIAL -> {
            drawCircle(ink, r, p, style = Stroke(stroke))
            drawArc(ink, 90f, 180f, true, topLeft = topLeft, size = bounds)
        }
        AtlasMark.LATER -> {
            val path = Path().apply {
                moveTo(p.x, p.y - r); lineTo(p.x + r, p.y + r)
                lineTo(p.x - r, p.y + r); close()
            }
            drawPath(path, ink, style = Stroke(stroke))
        }
        AtlasMark.BLOCKED -> {
            drawLine(ink, p - Offset(r, r), p + Offset(r, r), stroke)
            drawLine(ink, p + Offset(-r, r), p + Offset(r, -r), stroke)
        }
        AtlasMark.UNKNOWN -> drawCircle(ink, r, p, style = Stroke(stroke))
        AtlasMark.POSITION -> drawRoundRect(ink, topLeft, bounds, round, style = Stroke(stroke))
    }
}
