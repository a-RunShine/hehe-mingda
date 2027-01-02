package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.LineIcons
import edu.swun.aci.app.ui.app.LineSvgIcon
import edu.swun.aci.seat.SeatAgendaSegment
import edu.swun.aci.seat.SeatAreas
import edu.swun.aci.seat.SeatRules

private const val ADD = "M12 5v14M5 12h14"

@Composable
internal fun SeatAgendaAction(text: String, icon: String, modifier: Modifier = Modifier,
    primary: Boolean = false, enabled: Boolean = true, plain: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(if (plain) 15.dp else 12.dp)
    val ink = when {
        !enabled -> AppColors.Ink3
        primary -> AppColors.OnPrimary
        plain -> AppColors.Ink
        else -> AppColors.PrimaryInk
    }
    Row(modifier.clip(shape).background(if (primary && enabled) AppColors.Primary else AppColors.Card)
        .border(1.dp, if (primary && enabled) AppColors.Primary else AppColors.Line, shape)
        .clickable(enabled, role = Role.Button, onClick = onClick).heightIn(min = if (plain) 50.dp else 48.dp)
        .padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        if (!plain) LineSvgIcon(icon, ink, size = 17.dp)
        Text(text, color = ink, fontSize = if (plain) 16.sp else 14.sp,
            fontWeight = if (plain) FontWeight.Bold else FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

/** When the available width in text units falls below a row, put the label back in reading order.
 * Logical font scaling (including user accessibility settings) must not squeeze a time range into a column of digits. */
@Composable
internal fun SeatAdaptivePair(
    modifier: Modifier = Modifier,
    equalWidth: Boolean = false,
    minimumRowWidth: Dp = if (equalWidth) 248.dp else 204.dp,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    leading: @Composable (Modifier) -> Unit,
    trailing: @Composable (Modifier) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val labelWidth = maxWidth * .50f
        val narrow = maxWidth < minimumRowWidth * LocalDensity.current.fontScale.coerceAtLeast(1f)
        if (narrow) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (equalWidth) 6.dp else 2.dp)) {
            leading(Modifier.fillMaxWidth())
            trailing(if (equalWidth) Modifier.fillMaxWidth() else Modifier)
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = verticalAlignment) {
            leading(Modifier.weight(1f))
            trailing(if (equalWidth) Modifier.weight(1f) else Modifier.widthIn(max = labelWidth))
        }
    }
}

/** The overview can grow by N separate bookings. The colored rail is redundant, not the sole time indicator. */
@Composable
internal fun SeatDayAgenda(items: List<SeatAgendaSegment>, remaining: Int?, addAccess: SeatAddAccess,
    isTomorrow: Boolean, newReceipt: Boolean, onAdd: () -> Unit, onRecords: () -> Unit, onSchool: () -> Unit,
    onRefresh: () -> Unit, refreshing: Boolean, schoolUnavailable: Boolean,
    readPhase: SeatAgendaPhase = SeatAgendaPhase.READY) {
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(AppColors.Card).border(1.dp, AppColors.Line, shape)
        .padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SeatAdaptivePair(
            leading = { m -> Row(m, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                LineSvgIcon(LineIcons.CAL, AppColors.Ink2, size = 18.dp)
                Text(if (isTomorrow) "明天的安排" else "今天的安排", Modifier.semantics { heading() }, color = AppColors.Ink,
                    fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
            } },
            trailing = { m ->
                if (newReceipt) Text("预约成功", m.semantics { liveRegion = LiveRegionMode.Polite }
                    .background(AppColors.OkBg, RoundedCornerShape(50)).padding(horizontal = 8.dp, vertical = 4.dp),
                    color = AppColors.OkInk, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
                else Text(when {
                    readPhase == SeatAgendaPhase.CHECKING -> "核对中"
                    addAccess == SeatAddAccess.ATTEMPT_UNRESOLVED -> "待核对"
                    else -> remaining?.let { "余 ${it} 笔" } ?: "余量待核对"
                }, m, color = if (remaining == null || addAccess == SeatAddAccess.ATTEMPT_UNRESOLVED)
                    AppColors.WarnInk else AppColors.Ink2, fontSize = 12.sp, lineHeight = 16.sp)
            })
        val muted = AppColors.Cell
        val solid = AppColors.LiveInk
        val provisional = AppColors.WarnInk
        val first = SeatRules.DEFAULT_OPEN_MINUTE
        val last = SeatRules.DEFAULT_CLOSE_MINUTE
        Canvas(Modifier.fillMaxWidth().height(7.dp)) {
            val cap = CornerRadius(3.dp.toPx())
            drawRoundRect(muted, cornerRadius = cap)
            items.forEach { item ->
                val x = (item.startMinute.coerceIn(first,last) - first) * size.width / (last-first)
                val end = (item.endMinute.coerceIn(first,last) - first) * size.width / (last-first)
                if (end > x) drawRoundRect(if (item.official) solid else provisional, Offset(x,0f),
                    Size(end-x, size.height), cap)
            }
        }
        if (readPhase != SeatAgendaPhase.READY) Text(
            if (readPhase == SeatAgendaPhase.CHECKING) "正在核对，以下为已知记录。" else "预约状态待核实，请核对后再添加。",
            color = AppColors.Ink2, fontSize = 12.sp)
        @Composable fun AddButton() {
            SeatAgendaAction(addAccess.label, ADD, Modifier.fillMaxWidth(), primary = true,
                enabled = addAccess.enabled, plain = true, onClick = onAdd)
        }
        // Stable anchor: adding a third booking must not move the primary action to a new position.
        AddButton()
        items.forEachIndexed { index, slot ->
            if (index > 0) Spacer(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
            val room = slot.roomId?.let(SeatAreas::byRoomIdOrNull)?.let(::seatAreaLabel) ?: slot.roomName
            val pending = slot.official && slot.statusLabel == "待履约"
            val studying = slot.official && slot.statusLabel == "学习中"
            val statusInk = when { studying -> AppColors.OkInk; !slot.official -> AppColors.WarnInk; else -> AppColors.Ink2 }
            val statusBg = when { studying -> AppColors.OkBg; !slot.official -> AppColors.WarnBg; else -> AppColors.Cell }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = onRecords)
                .heightIn(min = 48.dp).padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                SeatAdaptivePair(Modifier.weight(1f),
                    leading = { m -> Column(m) {
                        Text("${SeatRules.formatMinute(slot.startMinute)}–${SeatRules.formatMinute(slot.endMinute)}",
                            color = AppColors.Ink, fontSize = 18.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold)
                        Text(listOfNotNull(room, slot.seat?.let { "$it 号" }).joinToString(" · ").ifEmpty { "座位信息待核对" },
                            color = AppColors.Ink2, fontSize = 13.sp, lineHeight = 18.sp)
                    } },
                    trailing = { m -> Row(m.background(statusBg, RoundedCornerShape(50)).padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (pending) LineSvgIcon(LineIcons.CLOCK, statusInk, size = 13.dp)
                        Text(if (pending) "待签到" else slot.statusLabel, color = statusInk, fontSize = 13.sp, lineHeight = 18.sp)
                    } })
                LineSvgIcon(LineIcons.CHEVRON_RIGHT, AppColors.Ink3, size = 14.dp)
            }
        }
        SeatAdaptivePair(equalWidth = true,
            leading = { m -> SeatAgendaAction("打开学习通", LineIcons.DOOR, m, plain = true, onClick = onSchool) },
            trailing = { m -> SeatAgendaAction(if (refreshing || readPhase == SeatAgendaPhase.CHECKING) "核对中…"
                else if (readPhase == SeatAgendaPhase.CONNECT) "重新连接" else "核对状态", LineIcons.CLOCK, m,
                enabled = !refreshing && readPhase != SeatAgendaPhase.CHECKING, plain = true, onClick = onRefresh) })
        if (schoolUnavailable) Text("未能打开学习通，请在学习通「我的预约」查看。", color = AppColors.WarnInk, fontSize = 12.sp)
    }
}
