package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.popup.BottomSheetRequest
import edu.swun.aci.app.ui.app.popup.BottomSheetStyle
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.seat.SeatRules

internal object FinderWindow {
    fun defaultEnd(nowMinute: Int): Int? {
        val next = ((nowMinute + SeatRules.SLOT_MINUTES - 1) / SeatRules.SLOT_MINUTES * SeatRules.SLOT_MINUTES)
            .coerceAtLeast(SeatRules.DEFAULT_OPEN_MINUTE)
        return if (next >= SeatRules.DEFAULT_CLOSE_MINUTE) null
            else (next + 240).coerceAtMost(SeatRules.DEFAULT_CLOSE_MINUTE)
    }
}

internal fun finderDuration(minutes: Int): String = listOfNotNull(
    (minutes / 60).takeIf { it > 0 }?.let { "${it}小时" },
    (minutes % 60).takeIf { it > 0 }?.let { "${it}分钟" },
).joinToString("")

internal enum class FinderPanel(val title: String) {
    AREA("切换地图"), SEARCH("找座号"), TIME("选择时段"), RESULTS("推荐与其他座位"),
    REVIEW("预约前确认"), RECEIPT("预约记录"), SETTINGS("预约与账户"),
}

internal fun finderSheetId(sheet: FinderPanel): String = "library.finder.${sheet.name}"

@Composable
internal fun FinderSheet(
    sheet: FinderPanel,
    onClose: () -> Unit,
    actions: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val controller = LocalPopupController.current
    val currentContent by rememberUpdatedState(content)
    val currentClose by rememberUpdatedState(onClose)
    val currentActions by rememberUpdatedState(actions)
    DisposableEffect(sheet, controller) {
        val id = finderSheetId(sheet)
        val prototype = sheet == FinderPanel.TIME
        controller.show(BottomSheetRequest(objectId = id, title = sheet.title, content = {
            Column(Modifier.fillMaxWidth().padding(horizontal = if (prototype) 0.dp else 2.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                currentContent()
            }
        }, actions = if (actions == null) null else ({ currentActions?.invoke() }),
            style = if (prototype) BottomSheetStyle.SEAT_PROTOTYPE else BottomSheetStyle.STANDARD,
            onDismiss = { currentClose() }))
        onDispose { controller.dismiss(id) }
    }
}

@Composable internal fun FinderLink(text: String, onClick: () -> Unit) = FinderLink(text, enabled = true, onClick = onClick)

@Composable internal fun FinderLink(text: String, enabled: Boolean, onClick: () -> Unit) =
    FinderLink(text, enabled, interactive = true, onClick = onClick)

@Composable internal fun FinderLink(text: String, enabled: Boolean, interactive: Boolean, onClick: () -> Unit) {
    Box(Modifier.clip(RoundedCornerShape(10.dp))
        .then(if (interactive) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            else Modifier.clearAndSetSemantics { })
        .sizeIn(minWidth = 48.dp, minHeight = 48.dp).padding(horizontal = 9.dp), contentAlignment = Alignment.Center) {
        Text(text, color = if (enabled) AppColors.PrimaryInk else AppColors.Ink3, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable internal fun FinderButton(text: String, modifier: Modifier = Modifier.fillMaxWidth(), enabled: Boolean = true,
    interactive: Boolean = true, onClick: () -> Unit) {
    Box(modifier.padding(vertical = 4.dp).clip(RoundedCornerShape(15.dp))
        .background(if (enabled) AppColors.Primary else AppColors.Raised)
        .then(if (interactive) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            else Modifier.clearAndSetSemantics { }).heightIn(min = 50.dp)
        .padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
        Text(text, color = if (enabled) AppColors.OnPrimary else AppColors.Ink3, fontSize = 15.sp, textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold)
    }
}

@Composable internal fun FinderPill(text: String, active: Boolean, onClick: () -> Unit) {
    Box(Modifier.padding(vertical = 3.dp).clip(RoundedCornerShape(13.dp))
        .background(if (active) AppColors.PrimarySoft else AppColors.Raised)
        .selectable(selected = active, role = Role.Tab, onClick = onClick).heightIn(min = 48.dp)
        .padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        Text(text, color = if (active) AppColors.PrimaryInk else AppColors.Ink2, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable internal fun FinderTime(label: String, value: Int, min: Int, max: Int, onChange: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = AppColors.Ink3, fontSize = 13.sp)
        TimeStepper(value = SeatRules.formatMinute(value), decreaseLabel = "${label}提前半小时", increaseLabel = "${label}推后半小时",
            canDecrease = value - 30 >= min, canIncrease = value + 30 <= max,
            onDecrease = { onChange(value - 30) }, onIncrease = { onChange(value + 30) })
    }
}
