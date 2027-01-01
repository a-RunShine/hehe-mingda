package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.LineIcons
import edu.swun.aci.app.ui.app.LineSvgIcon
import edu.swun.aci.seat.SeatArea

/** Navigation and search are supplied by the screen. Neither control mutates bookings or candidates. */
@Composable
internal fun SeatMapToolbar(
    area: SeatArea,
    number: String,
    onNumberChange: (String) -> Unit,
    onArea: () -> Unit,
    onLocate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focus = LocalFocusManager.current
    val shape = RoundedCornerShape(10.dp)
    val locate = { focus.clearFocus(); onLocate() }
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1.4f).heightIn(min = 48.dp).clip(shape).background(AppColors.Card)
            .border(1.dp, AppColors.Line, shape)
            .semantics { contentDescription = "地图区域，${area.shortName}" }
            .clickable(role = Role.DropdownList) { focus.clearFocus(); onArea() }
            .padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(area.shortName, Modifier.weight(1f), color = AppColors.Ink, fontSize = 14.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            LineSvgIcon(LineIcons.CHEVRON_DOWN, AppColors.Ink3, size = 16.dp)
        }
        BasicTextField(
            value = number, onValueChange = onNumberChange,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                .clip(shape).background(AppColors.Card).border(1.dp, AppColors.Line, shape)
                .semantics { contentDescription = "座位号" },
            singleLine = true, textStyle = TextStyle(color = AppColors.Ink, fontSize = 14.sp),
            cursorBrush = SolidColor(AppColors.PrimaryInk),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { locate() }),
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 5.dp),
                    contentAlignment = Alignment.CenterStart) {
                    if (number.isEmpty()) Text("座位号", color = AppColors.Ink3, fontSize = 14.sp)
                    inner()
                }
            },
        )
        Box(Modifier.size(48.dp).clip(shape).background(AppColors.SeatWorkspace)
            .semantics { contentDescription = "定位座位" }.clickable(role = Role.Button, onClick = locate),
            contentAlignment = Alignment.Center) {
            LineSvgIcon(LineIcons.SEARCH, AppColors.Ink, size = 20.dp)
        }
    }
}
