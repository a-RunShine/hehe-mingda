package edu.swun.aci.app.ui.seat

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.seat.TodayCandidateKind

/** Shape is redundant with color. A non-result in a queried room is not necessarily occupied. */
internal enum class AtlasMark(val title: String) {
    FULL("全程"), PARTIAL("部分"), LATER("稍后"), BLOCKED("不可用"), UNKNOWN("未核实"),
    POSITION("座位"), SAVED("候选"),
}

internal fun atlasMark(mode: SeatMapMode, kind: TodayCandidateKind?, queried: Boolean, rank: Int?): AtlasMark =
    if (mode == SeatMapMode.TOMORROW) {
        if (rank != null) AtlasMark.SAVED else AtlasMark.POSITION
    } else if (!queried) AtlasMark.UNKNOWN else when (kind) {
        TodayCandidateKind.FULL -> AtlasMark.FULL
        TodayCandidateKind.PARTIAL -> AtlasMark.PARTIAL
        TodayCandidateKind.LATER -> AtlasMark.LATER
        null -> AtlasMark.BLOCKED
    }

/** The face remains unchanged when focused: the red outline describes selection, not availability. */
internal fun AtlasMark.ink(): Color = when (this) {
    AtlasMark.FULL -> AppColors.Ok
    AtlasMark.PARTIAL -> AppColors.Warn
    AtlasMark.LATER -> AppColors.LiveInk
    else -> AppColors.Ink3
}

internal fun AtlasMark.face(): Color = when (this) {
    AtlasMark.FULL -> AppColors.OkBg
    AtlasMark.PARTIAL -> AppColors.WarnBg
    AtlasMark.LATER -> AppColors.LiveBg
    AtlasMark.BLOCKED -> AppColors.Line
    else -> AppColors.Card
}

internal fun AtlasMark.edge(): Color = when (this) {
    AtlasMark.SAVED -> AppColors.PrimaryInk
    else -> androidx.compose.ui.graphics.lerp(face(), ink(), .42f)
}

/** Non-color cues stay clear of the centered number. Unknown is open; later has a clock-like tick. */
internal fun DrawScope.drawAtlasMark(mark: AtlasMark, p: Offset, side: Float, focused: Boolean = false) {
    val r = side / 2
    val topLeft = p - Offset(r, r)
    val bounds = Size(side, side)
    val round = CornerRadius(side * .20f)
    val active = focused || mark == AtlasMark.SAVED
    val stroke = if (active) (side * .14f).coerceIn(.85.dp.toPx(), 1.8.dp.toPx())
        else (side * .07f).coerceIn(.4.dp.toPx(), 1.dp.toPx())
    drawRoundRect(mark.face(), topLeft, bounds, round)
    drawRoundRect(if (active) AppColors.PrimaryInk else mark.edge(), topLeft, bounds, round, style = Stroke(stroke))
    val ink = mark.ink()
    val notch = (side * .065f).coerceIn(.45.dp.toPx(), 1.25.dp.toPx())
    val x = p.x - r * .56f
    val y = p.y + r * .73f
    when (mark) {
        AtlasMark.PARTIAL -> drawLine(ink, Offset(x, y), Offset(x + side * .26f, y), notch)
        AtlasMark.LATER -> {
            drawLine(ink, Offset(x, y - side * .13f), Offset(x, y), notch)
            drawLine(ink, Offset(x, y), Offset(x + side * .14f, y), notch)
        }
        AtlasMark.BLOCKED -> drawLine(ink, Offset(x, y), Offset(x + side * .12f, y - side * .1f), notch)
        AtlasMark.UNKNOWN -> drawCircle(ink, side * .045f, Offset(x, y))
        else -> Unit
    }
}
