package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.LineIcons
import edu.swun.aci.app.ui.app.LineSvgIcon
import edu.swun.aci.app.ui.app.popup.DialogRequest
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.seat.SeatKey
import edu.swun.aci.seat.SeatReservationQueryOutcome
import edu.swun.aci.seat.SeatSessionState
import edu.swun.aci.seat.StudyPeriod
import java.time.LocalDateTime

@Composable
internal fun TomorrowPlanExperience(
    now: LocalDateTime,
    period: StudyPeriod,
    candidates: List<SeatKey>,
    enabled: Boolean,
    ready: Boolean,
    session: SeatSessionState?,
    exactAlarmGranted: Boolean,
    preview: SeatReservationQueryOutcome?,
    previewLoading: Boolean,
    onEditTime: () -> Unit,
    onPickSeats: () -> Unit,
    onLocate: (SeatKey) -> Unit,
    onMove: (Int, Int) -> Unit,
    onRemove: (SeatKey) -> Unit,
    onPreview: () -> Unit,
    onSetEnabled: (Boolean) -> Unit,
    onConnect: () -> Unit,
    onRecheck: () -> Unit,
    onRecords: () -> Unit,
    notice: String? = null,
    onSearch: (() -> Unit)? = null,
    pendingChange: Boolean = false,
) {
    val next = NextSeatPlan.at(now)
    val gate = planGate(ready, candidates.size, session)
    var confirm by remember(next.target, period, candidates, enabled, gate, exactAlarmGranted) { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var showAll by rememberSaveable { mutableStateOf(false) }
    val update by rememberUpdatedState(onSetEnabled)
    val scheduleLabel = when {
        pendingChange -> "正在保存…"
        enabled -> "已开启"
        else -> "未开启"
    }

    if (confirm && !enabled && gate == PlanGate.READY && !pendingChange) {
        val controller = LocalPopupController.current
        DisposableEffect(controller) {
            val id = "library.plan.enable"
            controller.show(DialogRequest(objectId = id, title = "开启每日自动预约？",
                message = buildString {
                    append("${next.runDay} 18:00 首次尝试，之后每天为次日预约。\n\n")
                    append("${next.studyDay}　${period.startText}–${period.endText}\n")
                    append("首选：${candidates.first().display}")
                    if (candidates.size > 1) append("；另有 ${candidates.size - 1} 个备用。")
                    append("\n\n优先订能坐全程的同一座；没有全程则选最长连续时段。开启计划不会立即订座。")
                    if (!exactAlarmGranted) append("\n\n未开启精确闹钟权限，执行可能延后。")
                },
                confirmLabel = "确认开启", dismissLabel = "暂不开启",
                onConfirm = { if (confirm) { confirm = false; update(true) } },
                onCancel = { confirm = false }))
            onDispose { controller.dismiss(id) }
        }
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(AppColors.Hero)) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).clickable(enabled = ready, role = Role.Button, onClick = onEditTime)
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LineSvgIcon(LineIcons.CAL, AppColors.Ink3, size = 17.dp)
                    Spacer(Modifier.width(7.dp))
                    Text(next.studyDay, fontSize = 14.sp, color = AppColors.Ink2, fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(6.dp))
                val big = if (LocalDensity.current.fontScale > 1.3f) 26.sp else 32.sp
                Text("${period.startText}–${period.endText}", fontSize = big, color = AppColors.Ink,
                    fontWeight = FontWeight.SemiBold, lineHeight = big * 1.2f)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("学习时段 · ${finderDuration(period.durationMinutes)}", Modifier.weight(1f), color = AppColors.Ink3, fontSize = 13.sp)
                    Text("改时段", color = AppColors.PrimaryInk, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    LineSvgIcon(LineIcons.CHEVRON_RIGHT, AppColors.PrimaryInk, size = 14.dp)
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = AppColors.Line)
            val canToggle = ready && !pendingChange && (enabled || gate == PlanGate.READY)
            Row(Modifier.fillMaxWidth().toggleable(value = enabled, enabled = canToggle, role = Role.Switch,
                onValueChange = { if (it) confirm = true else update(false) })
                .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text("每天 18:00 自动预约", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = AppColors.Ink)
                    Text(when {
                        pendingChange -> scheduleLabel
                        !ready -> "计划尚未就绪"
                        enabled -> "$scheduleLabel · ${next.runDay} 18:00 尝试预约"
                        gate == PlanGate.ADD_SEATS -> "$scheduleLabel · 先选一个座位"
                        gate == PlanGate.CONNECT -> "$scheduleLabel · 先连接校园账号"
                        gate == PlanGate.RECHECK -> "$scheduleLabel · 登录状态待核验"
                        gate == PlanGate.WAIT -> "$scheduleLabel · 等待计划与登录状态"
                        else -> "$scheduleLabel · 开启后每日执行"
                    }, color = AppColors.Ink2, fontSize = 12.sp, lineHeight = 17.sp)
                }
                Switch(checked = enabled, onCheckedChange = null, enabled = canToggle, colors = SwitchDefaults.colors(
                    checkedThumbColor = AppColors.OnPrimary, checkedTrackColor = AppColors.Primary,
                    uncheckedThumbColor = AppColors.SwitchThumb, uncheckedTrackColor = AppColors.SwitchTrackOff,
                    uncheckedBorderColor = Color.Transparent, disabledUncheckedTrackColor = AppColors.SwitchTrackOff,
                    disabledUncheckedThumbColor = AppColors.SwitchThumb, disabledUncheckedBorderColor = Color.Transparent))
            }
            if ((candidates.isNotEmpty() || enabled) && (gate == PlanGate.CONNECT || gate == PlanGate.RECHECK)) {
                if (enabled) PlanWarning("自动预约已开，但图书馆登录失效或未核验。", Modifier.padding(horizontal = 16.dp))
                PlanTextAction(if (gate == PlanGate.CONNECT) "连接校园账号" else "重新检查登录",
                    if (gate == PlanGate.CONNECT) onConnect else onRecheck, Modifier.padding(start = 7.dp))
            }
            if ((enabled || gate == PlanGate.READY) && ready && !exactAlarmGranted) {
                PlanWarning("未开启精确闹钟权限，18:00 的任务可能延后。可在「我的 → 权限检查」查看。",
                    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp))
            }
        }

        Column {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("候选座位", Modifier.weight(1f).semantics { heading() }, color = AppColors.Ink,
                    fontSize = 19.sp, fontWeight = FontWeight.Bold)
                if (candidates.isNotEmpty()) PlanTextAction(if (editing) "完成编辑" else "编辑顺位",
                    { editing = !editing }, enabled = ready)
            }
            if (candidates.isEmpty()) {
                Text("先选常坐的位置，还可以跨区加备用座。", Modifier.padding(top = 5.dp, bottom = 8.dp),
                    fontSize = 14.sp, lineHeight = 20.sp, color = AppColors.Ink2)
            } else {
                val displayed = if (editing || showAll) candidates else candidates.take(2)
                displayed.forEachIndexed { index, key ->
                    key(key) {
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button) { onLocate(key) }
                            .heightIn(min = 50.dp).padding(horizontal = 2.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(if (index == 0) "首选" else "备用 $index", fontSize = 11.sp, color = AppColors.Ink3, fontWeight = FontWeight.Medium)
                                Text(key.display, color = AppColors.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            }
                            LineSvgIcon(LineIcons.PIN, AppColors.Ink3, modifier = Modifier.semantics { contentDescription = "在地图定位 ${key.display}" }, size = 18.dp)
                        }
                        if (editing) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            PlanTextAction("上移", { onMove(index, index - 1) }, enabled = ready && index > 0, spoken = "上移 ${key.display}")
                            PlanTextAction("下移", { onMove(index, index + 1) }, enabled = ready && index < candidates.lastIndex, spoken = "下移 ${key.display}")
                            PlanTextAction("移除", { onRemove(key) }, enabled = ready && (!enabled || candidates.size > 1), spoken = "移除 ${key.display}")
                        }
                        HorizontalDivider(color = AppColors.Line)
                    }
                }
                if (!editing && candidates.size > 2) PlanTextAction(if (showAll) "收起备用座" else "还有 ${candidates.size - 2} 个备用座", { showAll = !showAll })
                if (editing) Text(if (enabled && candidates.size == 1) "暂停自动预约后才能移除最后一个座位。" else
                    "全程优先，其次比较连续时长；条件相同按这里的顺位选。",
                    Modifier.padding(vertical = 5.dp), color = AppColors.Ink3, fontSize = 12.sp)
            }
            if (candidates.isEmpty()) {
                FinderButton("去地图选座", enabled = ready, onClick = onPickSeats)
                onSearch?.let { PlanTextAction("输入座号添加", it, Modifier.align(Alignment.CenterHorizontally), ready) }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PlanTextAction("去地图加座", onPickSeats, enabled = ready)
                    onSearch?.let { PlanTextAction("输入座号", it, enabled = ready) }
                }
            }
        }

        if (!notice.isNullOrBlank()) Text(notice, color = AppColors.Ink2, fontSize = 13.sp, lineHeight = 18.sp)
        if (candidates.isNotEmpty()) {
            HorizontalDivider(color = AppColors.Line)
            val readout = preview?.let { previewReadout(it, next.target) }
            Column {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("方案预览", Modifier.semantics { heading() }, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = AppColors.Ink)
                        Text("只查余座，不会提交预约。", fontSize = 12.sp, color = AppColors.Ink3)
                    }
                    PlanTextAction(when { previewLoading -> "查询中…"; readout == null -> "只读预览"; else -> "重新预览" },
                        onPreview, enabled = ready && !previewLoading && gate == PlanGate.READY)
                }
                if (readout != null && !previewLoading) PreviewResult(readout)
            }
        }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = onRecords)
            .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("查看实际预约记录", Modifier.weight(1f), fontSize = 14.sp, color = AppColors.Ink2)
            LineSvgIcon(LineIcons.CHEVRON_RIGHT, AppColors.Ink3, size = 16.dp)
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun PreviewResult(readout: PlanReadout) {
    val ink = when (readout.tone) {
        PlanTone.NORMAL -> AppColors.Ink
        PlanTone.CAUTION -> AppColors.WarnInk
        PlanTone.PROBLEM -> AppColors.BadInk
    }
    val bg = when (readout.tone) {
        PlanTone.NORMAL -> AppColors.Hero
        PlanTone.CAUTION -> AppColors.WarnBg
        PlanTone.PROBLEM -> AppColors.BadBg
    }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(12.dp)).background(bg).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (readout.tone != PlanTone.NORMAL) {
                LineSvgIcon(if (readout.tone == PlanTone.PROBLEM) LineIcons.CLOSE else PLAN_WARNING, ink, size = 16.dp)
                Spacer(Modifier.width(6.dp))
            }
            Text(readout.title, color = ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        }
        Text(readout.detail, color = AppColors.Ink2, fontSize = 13.sp, lineHeight = 19.sp)
        readout.rows.forEach { Text(it, color = AppColors.Ink2, fontSize = 13.sp, lineHeight = 19.sp) }
    }
}

private const val PLAN_WARNING = "M12 3l9 17H3L12 3ZM12 9v4M12 16v.5"

@Composable
private fun PlanWarning(text: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        LineSvgIcon(PLAN_WARNING, AppColors.WarnInk, size = 16.dp)
        Spacer(Modifier.width(6.dp))
        Text(text, color = AppColors.WarnInk, fontSize = 12.sp, lineHeight = 18.sp)
    }
}

@Composable
private fun PlanTextAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, spoken: String? = null) {
    Box(modifier.clip(RoundedCornerShape(9.dp)).clickable(role = Role.Button, enabled = enabled, onClick = onClick)
        .then(if (spoken == null) Modifier else Modifier.semantics { contentDescription = spoken })
        .sizeIn(minWidth = 48.dp, minHeight = 48.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
        Text(text, color = if (enabled) AppColors.PrimaryInk else AppColors.Ink3, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}
