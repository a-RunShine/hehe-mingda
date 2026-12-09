package edu.swun.aci.app.ui.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.CoordinateOverrideLogic
import edu.swun.aci.app.ui.CoordinateOverrideLogic.CoordinateValidation
import edu.swun.aci.app.ui.app.popup.DialogRequest
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.app.popup.PopupEntry
import edu.swun.aci.app.ui.app.popup.PopupTrigger
import edu.swun.aci.signer.SignCoordinates
import kotlin.math.roundToInt

/**
 * 手动输入坐标覆盖弹层（#345）。
 *
 * 复用统一弹窗宿主 [LocalPopupController]，支持：
 *  - 显示当前坐标；
 *  - 纬度 / 经度双字段输入与剪贴板 `lat,lon` 粘贴拆分；
 *  - 范围 / 同点校验报错；
 *  - 距当前点超过 500m 仅提示确认、不阻止保存；
 *  - 恢复默认 / 删除绑定与保存。
 */
@Composable
fun CoordinateOverrideDialog(
    target: String,
    currentCoords: SignCoordinates?,
    isBuiltIn: Boolean,
    hasOverrideOrBinding: Boolean,
    onSave: (latitude: Double, longitude: Double) -> Unit,
    onRestoreOrDelete: (() -> Unit)?,
    onDismiss: () -> Unit,
    triggerFocus: FocusRequester? = null,
    /** 来自地图选点带入的预填坐标（#347）；不改变用于同点/500m 比较的 [currentCoords]。 */
    prefillCoords: SignCoordinates? = currentCoords,
) {
    val popups = LocalPopupController.current
    val clipboard = LocalClipboardManager.current
    var latText by remember(target, prefillCoords) {
        mutableStateOf(prefillCoords?.let { String.format("%.7f", it.latitude) }.orEmpty())
    }
    var lonText by remember(target, prefillCoords) {
        mutableStateOf(prefillCoords?.let { String.format("%.7f", it.longitude) }.orEmpty())
    }
    var errorText by remember(target) { mutableStateOf<String?>(null) }
    var farWarningMeters by remember(target) { mutableStateOf<Double?>(null) }

    val request = DialogRequest(
        objectId = "coordinate-override:" + target,
        title = if (isBuiltIn) "手动改点 · $target" else "手动输入坐标 · $target",
        confirmLabel = null,
        dismissLabel = null,
        entry = if (triggerFocus != null) PopupEntry.VISIBLE_TRIGGER else PopupEntry.PROGRAMMATIC,
        trigger = triggerFocus?.let { PopupTrigger(returnFocus = it) },
        onConfirm = {},
        onCancel = onDismiss,
        body = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (currentCoords != null) {
                    Text(
                        "当前提交点：" + String.format("%.7f, %.7f", currentCoords.latitude, currentCoords.longitude),
                        color = AppColors.Ink3,
                        fontSize = 12.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                OutlinedTextField(
                    value = latText,
                    onValueChange = { input ->
                        val parsed = CoordinateOverrideLogic.parseLatLonPair(input)
                        if (parsed != null) {
                            latText = parsed.first
                            lonText = parsed.second
                        } else {
                            latText = input
                        }
                        errorText = null
                        farWarningMeters = null
                    },
                    label = { Text("纬度（WGS-84，例如 30.566380）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = lonText,
                    onValueChange = { input ->
                        val parsed = CoordinateOverrideLogic.parseLatLonPair(input)
                        if (parsed != null) {
                            latText = parsed.first
                            lonText = parsed.second
                        } else {
                            lonText = input
                        }
                        errorText = null
                        farWarningMeters = null
                    },
                    label = { Text("经度（WGS-84，例如 103.971966）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "粘贴 lat,lon",
                        color = AppColors.PrimaryInk,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                val text = clipboard.getText()?.text.orEmpty()
                                val parsed = CoordinateOverrideLogic.parseLatLonPair(text)
                                if (parsed == null) {
                                    errorText = "剪贴板里没有识别到合法的「纬度,经度」格式。"
                                } else {
                                    latText = parsed.first
                                    lonText = parsed.second
                                    errorText = null
                                    farWarningMeters = null
                                }
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                    if (hasOverrideOrBinding && onRestoreOrDelete != null) {
                        Text(
                            if (isBuiltIn) "恢复默认" else "删除绑定",
                            color = AppColors.BadInk,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    onRestoreOrDelete()
                                    onDismiss()
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }
                }
                if (errorText != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(errorText.orEmpty(), color = AppColors.BadInk, fontSize = 12.sp)
                }
                if (farWarningMeters != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "新坐标距当前点约 ${farWarningMeters!!.roundToInt()} 米（超过 500 米），请确认无误后再点「仍要保存」。",
                        color = AppColors.WarnInk,
                        fontSize = 12.sp,
                    )
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 42.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(AppColors.Sel)
                            .clickable { onDismiss() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("取消", color = AppColors.Ink2, fontSize = 14.sp)
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 42.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(AppColors.Primary)
                            .clickable {
                                when (
                                    val result = CoordinateOverrideLogic.validateCoordinateInput(
                                        latText = latText,
                                        lonText = lonText,
                                        currentCoords = currentCoords,
                                    )
                                ) {
                                    is CoordinateValidation.Invalid -> {
                                        errorText = result.message
                                        farWarningMeters = null
                                    }
                                    is CoordinateValidation.Valid -> {
                                        if (result.requiresFarConfirmation && farWarningMeters == null) {
                                            farWarningMeters = result.distanceFromCurrentMeters
                                        } else {
                                            onSave(result.latitude, result.longitude)
                                            onDismiss()
                                        }
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (farWarningMeters != null) "仍要保存" else "保存",
                            color = AppColors.OnPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        },
    )
    SideEffect { popups.show(request) }
    DisposableEffect(request.objectId) {
        onDispose { popups.dismiss(request.objectId) }
    }
}
