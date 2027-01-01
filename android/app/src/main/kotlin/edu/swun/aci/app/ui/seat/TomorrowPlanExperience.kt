package edu.swun.aci.app.ui.seat

import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.animateBounds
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.motion.ReflowSlot
import edu.swun.aci.app.ui.app.motion.reflowSpec
import edu.swun.aci.app.ui.app.motion.rememberSystemReducedMotion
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
    onSettings: () -> Unit,
    notice: String? = null,
    onSearch: (() -> Unit)? = null,
    pendingChange: Boolean = false,
) {
    val next = NextSeatPlan.at(now)
    val gate = planGate(ready, candidates.size, session)
    var confirm by remember(next.target, period, candidates, enabled, gate, exactAlarmGranted) { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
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

    val readout = preview?.let { previewReadout(it, next.target) }
    val scroll = rememberScrollState()
    val reflow = ready && !scroll.isScrollInProgress
    Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(AppColors.Hero)) {
            Column(Modifier.fillMaxWidth().clickable(enabled = ready, role = Role.Button, onClick = onEditTime)
                .heightIn(min = 48.dp).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp)) {
                Text(next.studyDay, Modifier.semantics { heading() }, fontSize = 14.sp,
                    color = AppColors.Ink2, fontWeight = FontWeight.Medium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val big = if (LocalDensity.current.fontScale > 1.3f) 22.sp else 28.sp
                    Text("${period.startText}–${period.endText}", Modifier.weight(1f), fontSize = big,
                        color = AppColors.Ink, fontWeight = FontWeight.SemiBold, lineHeight = big * 1.2f)
                    Text("改时段", color = AppColors.PrimaryInk, fontSize = 13.sp)
                    LineSvgIcon(LineIcons.CHEVRON_RIGHT, AppColors.PrimaryInk, size = 14.dp)
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = AppColors.Line)
            val canToggle = ready && !pendingChange && (enabled || gate == PlanGate.READY)
            Row(Modifier.fillMaxWidth().toggleable(value = enabled, enabled = canToggle, role = Role.Switch,
                onValueChange = { if (it) confirm = true else update(false) })
                .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text("每天 18:00 自动预约", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = AppColors.Ink)
                    Text(when {
                        pendingChange -> scheduleLabel
                        !ready -> "正在读取计划"
                        enabled && (gate == PlanGate.CONNECT || gate == PlanGate.RECHECK) -> "已开启，但登录状态需要处理"
                        enabled -> "已开启 · ${next.runDay} 18:00 尝试预约"
                        else -> "未开启 · 不会自动订座"
                    }, color = AppColors.Ink2, fontSize = 12.sp, lineHeight = 17.sp)
                }
                Switch(checked = enabled, onCheckedChange = null, enabled = canToggle, colors = SwitchDefaults.colors(
                    checkedThumbColor = AppColors.OnPrimary, checkedTrackColor = AppColors.Primary,
                    uncheckedThumbColor = AppColors.SwitchThumb, uncheckedTrackColor = AppColors.SwitchTrackOff,
                    uncheckedBorderColor = Color.Transparent, disabledUncheckedTrackColor = AppColors.SwitchTrackOff,
                    disabledUncheckedThumbColor = AppColors.SwitchThumb, disabledUncheckedBorderColor = Color.Transparent))
            }
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("候选座位", Modifier.weight(1f).semantics { heading() }, color = AppColors.Ink,
                fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            if (candidates.isNotEmpty()) PlanTextAction(if (editing) "完成编辑" else "管理座位",
                { editing = !editing }, enabled = ready)
        }
        ReflowSlot(Modifier.fillMaxWidth(), enabled = reflow) {
            if (candidates.isEmpty()) {
                Text(if (ready) "还没选首选座位。可以再加备用座。" else "正在读取候选座位…",
                    color = AppColors.Ink2, fontSize = 14.sp, lineHeight = 20.sp)
            } else {
                Column {
                    val displayed = if (editing) candidates else candidates.take(2)
                    RankedSeatStack(displayed, candidates.size, editing, reflow, ready, enabled, onLocate, onMove, onRemove)
                    if (editing) {
                        Text(if (enabled && candidates.size == 1) "暂停自动预约后才能移除最后一个座位。" else
                            "能坐全程的座位优先；时长相同时按这里的顺序选。", Modifier.padding(vertical = 4.dp),
                            color = AppColors.Ink2, fontSize = 12.sp, lineHeight = 17.sp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PlanTextAction("去地图加座", onPickSeats, enabled = ready)
                            onSearch?.let { PlanTextAction("输入座号", it, enabled = ready) }
                        }
                    } else if (candidates.size > 2) {
                        Text("另有 ${candidates.size - 2} 个备用座", color = AppColors.Ink2, fontSize = 12.sp)
                    }
                }
            }
        }

        ReflowSlot(Modifier.fillMaxWidth(), enabled = reflow) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val action = gate.nextAction(previewLoading, readout != null)
                if (action != null) FinderButton(action.label, enabled = action.actionable, onClick = when (action) {
                    PlanNextAction.PICK_SEAT -> onPickSeats
                    PlanNextAction.CONNECT -> onConnect
                    PlanNextAction.RECHECK -> onRecheck
                    PlanNextAction.READ_PREVIEW, PlanNextAction.REFRESH_PREVIEW -> onPreview
                    PlanNextAction.LOADING_PREVIEW -> ({})
                })
                if (gate == PlanGate.ADD_SEATS) {
                    onSearch?.let { PlanTextAction("输入座号添加", it, Modifier.align(Alignment.CenterHorizontally)) }
                } else if (gate == PlanGate.READY && !previewLoading) {
                    if (readout != null) PreviewResult(readout)
                    else Text("只查余座，不会提交预约。", Modifier.align(Alignment.CenterHorizontally),
                        color = AppColors.Ink2, fontSize = 12.sp)
                } else if (ready && gate == PlanGate.WAIT) {
                    Text("正在核验图书馆登录状态…", color = AppColors.Ink2, fontSize = 13.sp)
                }
                if ((enabled || gate == PlanGate.READY) && ready && !exactAlarmGranted) {
                    PlanWarning("未开启精确闹钟权限，18:00 的任务可能延后。可在「我的 → 权限检查」查看。")
                }
                if (!notice.isNullOrBlank()) Text(notice, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = AppColors.Ink2, fontSize = 13.sp, lineHeight = 18.sp)
            }
        }
        HorizontalDivider(color = AppColors.Line)
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = onSettings)
            .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("账户与设置", Modifier.weight(1f), fontSize = 14.sp, color = AppColors.Ink2)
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
    Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.clip(RoundedCornerShape(12.dp)).background(bg).padding(12.dp),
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

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun RankedSeatStack(displayed: List<SeatKey>, total: Int, editing: Boolean, reflow: Boolean,
    ready: Boolean, enabled: Boolean, onLocate: (SeatKey) -> Unit, onMove: (Int, Int) -> Unit,
    onRemove: (SeatKey) -> Unit) {
    val placement = reflowSpec<Rect>()
    val bounds = remember(placement) { BoundsTransform { _, _ -> placement } }
    val moveRanks = editing && reflow && !rememberSystemReducedMotion()
    // Scope coordinates to the ranked stack so scrolling never receives a second animation.
    LookaheadScope {
        Column {
            displayed.forEachIndexed { index, seat ->
                key(seat) {
                    val row = if (moveRanks) Modifier.animateBounds(this@LookaheadScope, boundsTransform = bounds) else Modifier
                    Column(row.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button, onClickLabel = "在地图定位") { onLocate(seat) }
                            .heightIn(min = 48.dp).padding(horizontal = 2.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(if (index == 0) "首选" else "备用 $index", Modifier.widthIn(min = 52.dp),
                                fontSize = 12.sp, color = AppColors.Ink2)
                            Text(seat.display, Modifier.weight(1f), color = AppColors.Ink,
                                fontSize = 16.sp, fontWeight = if (index == 0) FontWeight.SemiBold else FontWeight.Normal)
                            LineSvgIcon(LineIcons.PIN, AppColors.Ink3, size = 16.dp)
                        }
                        if (editing) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            PlanTextAction("上移", { onMove(index, index - 1) }, enabled = ready && index > 0, spoken = "上移 ${seat.display}")
                            PlanTextAction("下移", { onMove(index, index + 1) }, enabled = ready && index < total - 1, spoken = "下移 ${seat.display}")
                            PlanTextAction("移除", { onRemove(seat) }, enabled = ready && (!enabled || total > 1), spoken = "移除 ${seat.display}")
                        }
                        // Keep the row height fixed when its rank changes.
                        HorizontalDivider(color = if (index != displayed.lastIndex) AppColors.Line else Color.Transparent)
                    }
                }
            }
        }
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
