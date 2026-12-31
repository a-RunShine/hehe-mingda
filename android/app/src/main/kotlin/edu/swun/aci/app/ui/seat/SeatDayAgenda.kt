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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.LineIcons
import edu.swun.aci.app.ui.app.LineSvgIcon
import edu.swun.aci.seat.SeatAgendaSegment
import edu.swun.aci.seat.SeatRules

private const val ADD = "M12 5v14M5 12h14"

@Composable
internal fun SeatAgendaAction(text: String, icon: String, modifier: Modifier = Modifier,
    primary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    val ink = when { !enabled -> AppColors.Ink3; primary -> AppColors.OnPrimary; else -> AppColors.PrimaryInk }
    Row(modifier.clip(shape).background(if (primary && enabled) AppColors.Primary else AppColors.Card)
        .border(1.dp, if (primary && enabled) AppColors.Primary else AppColors.Line, shape)
        .clickable(enabled, role = Role.Button, onClick = onClick).heightIn(min = 48.dp)
        .padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        LineSvgIcon(icon, ink, size = 17.dp)
        Text(text, color = ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** The overview can grow by N separate bookings. The colored rail is redundant, not the sole time indicator. */
@Composable
internal fun SeatDayAgenda(items: List<SeatAgendaSegment>, remaining: Int?, hasLaterWindow: Boolean?,
    isTomorrow: Boolean, newReceipt: Boolean, onAdd: () -> Unit, onRecords: () -> Unit, onSchool: () -> Unit,
    onRefresh: () -> Unit, refreshing: Boolean, schoolUnavailable: Boolean) {
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(AppColors.Card).border(1.dp, AppColors.Line, shape)
        .padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LineSvgIcon(LineIcons.CAL, AppColors.Ink2, size = 18.dp)
            Spacer(Modifier.width(7.dp))
            Text(if (isTomorrow) "明天的安排" else "今天的安排", Modifier.weight(1f).semantics { heading() }, color = AppColors.Ink,
                fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            if (newReceipt) Text("预约成功", Modifier.semantics { liveRegion = LiveRegionMode.Polite }.background(AppColors.OkBg, RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp), color = AppColors.OkInk, fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold)
            else Text(remaining?.let { "余 ${it} 笔" } ?: "余量待核对",
                color = if (remaining == null) AppColors.WarnInk else AppColors.Ink2, fontSize = 12.sp)
        }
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
        val allowNew = remaining != 0 && hasLaterWindow != false
        @Composable fun AddButton() {
            SeatAgendaAction(if (remaining == 0) "预约笔数已满" else if (hasLaterWindow == false) "没有剩余时段" else "添加时段",
                ADD, Modifier.fillMaxWidth(), primary = true, enabled = allowNew, onClick = onAdd)
        }
        // Stable anchor: adding a third booking must not move the primary action to a new position.
        AddButton()
        items.forEach { slot ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = onRecords)
                .heightIn(min = 48.dp).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text("${SeatRules.formatMinute(slot.startMinute)}–${SeatRules.formatMinute(slot.endMinute)}",
                        color = AppColors.Ink, fontSize = 19.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold)
                    Text(listOfNotNull(slot.roomName, slot.seat?.let { "$it 号" }).joinToString(" · ").ifEmpty { "座位信息待核对" },
                        color = AppColors.Ink2, fontSize = 12.sp)
                }
                val pending = slot.official && slot.statusLabel == "待履约"
                val studying = slot.official && slot.statusLabel == "学习中"
                val statusText = if (pending) "待签到" else slot.statusLabel
                val statusInk = when {
                    studying -> AppColors.OkInk
                    !slot.official -> AppColors.WarnInk
                    else -> AppColors.Ink2
                }
                val statusBg = when {
                    studying -> AppColors.OkBg
                    !slot.official -> AppColors.WarnBg
                    else -> AppColors.Cell
                }
                Row(Modifier.background(statusBg, RoundedCornerShape(8.dp))
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (pending) LineSvgIcon(LineIcons.CLOCK, statusInk, size = 13.dp)
                    Text(statusText, color = statusInk, fontSize = 12.sp)
                }
                LineSvgIcon(LineIcons.CHEVRON_RIGHT, AppColors.Ink3, size = 14.dp)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SeatAgendaAction("打开学习通", LineIcons.DOOR, Modifier.weight(1f), onClick = onSchool)
            SeatAgendaAction(if (refreshing) "核对中…" else "核对状态", LineIcons.CLOCK, Modifier.weight(1f),
                enabled = !refreshing, onClick = onRefresh)
        }
        if (schoolUnavailable) Text("未能打开学习通，请在学习通「我的预约」查看。", color = AppColors.WarnInk, fontSize = 12.sp)
    }
}
