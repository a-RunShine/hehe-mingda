package edu.swun.aci.app.ui.seat

import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.animateBounds
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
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
    pageInset: androidx.compose.ui.unit.Dp = 18.dp,
    showSettings: Boolean = true,
) {
    val next = NextSeatPlan.at(now)
    val gate = planGate(ready, candidates.size, session)
    var confirm by remember(next.target, period, candidates, enabled, gate, exactAlarmGranted) { mutableStateOf(false) }
    val update by rememberUpdatedState(onSetEnabled)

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
    val canToggle = ready && !pendingChange && (enabled || gate == PlanGate.READY)
    val canEdit = ready && !pendingChange
    val action = gate.nextAction(previewLoading, readout != null)
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(horizontal = pageInset, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val scheduleShape = RoundedCornerShape(18.dp)
            Column(Modifier.fillMaxWidth().clip(scheduleShape).background(AppColors.Card)
                .border(1.dp, AppColors.Line, scheduleShape).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth().toggleable(value = enabled, enabled = canToggle, role = Role.Switch,
                    onValueChange = { if (it) confirm = true else update(false) }).heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(44.dp).background(AppColors.IconChip, RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center) { LineSvgIcon(LineIcons.CLOCK, AppColors.Ink3, size = 24.dp) }
                    Column(Modifier.weight(1f)) {
                        Text("每天 18:00", fontSize = 17.sp, lineHeight = 22.sp,
                            fontWeight = FontWeight.SemiBold, color = AppColors.Ink)
                        Text(when {
                            pendingChange -> "正在保存…"
                            !ready -> "正在读取计划"
                            enabled && (gate == PlanGate.CONNECT || gate == PlanGate.RECHECK) -> "已开启，但登录状态需要处理"
                            enabled -> "已开启 · ${next.runDay} 18:00 尝试预约"
                            next.runDay == "明天" -> next.studyDay
                            else -> "预约次日座位"
                        }, color = AppColors.Ink3, fontSize = 14.sp, lineHeight = 19.sp)
                    }
                    PlanSwitchGlyph(checked = enabled, available = canToggle)
                }
                SeatTimeField(period.startText, period.endText, canEdit, onEditTime)
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("候选座位", Modifier.weight(1f).semantics { heading() }, color = AppColors.Ink,
                    fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                if (candidates.isNotEmpty()) {
                    val shape = RoundedCornerShape(12.dp)
                    PlanTextAction("添加座位", onPickSeats,
                        Modifier.background(AppColors.Card, shape).border(1.dp, AppColors.PrimarySoft, shape), enabled = canEdit)
                }
            }
            ReflowSlot(Modifier.fillMaxWidth(), enabled = reflow) {
                if (candidates.isEmpty()) {
                    val shape = RoundedCornerShape(18.dp)
                    Text(if (ready) "选一个首选座位，可加备用。" else "正在读取候选座位…",
                        Modifier.fillMaxWidth().background(AppColors.Card, shape).border(1.dp, AppColors.Line, shape).padding(16.dp),
                        color = AppColors.Ink3, fontSize = 14.sp, lineHeight = 20.sp)
                } else {
                    RankedSeatStack(candidates, canEdit, enabled, onLocate, onMove, onRemove)
                }
            }

            ReflowSlot(Modifier.fillMaxWidth(), enabled = reflow) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (gate == PlanGate.ADD_SEATS) {
                        onSearch?.let { PlanTextAction("输入座号添加", it, Modifier.align(Alignment.CenterHorizontally), enabled = canEdit) }
                    } else if (gate == PlanGate.READY && !previewLoading) {
                        readout?.let { PreviewResult(it) }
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
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (candidates.isNotEmpty() && onSearch != null) PlanTextAction("输入座号", onSearch, enabled = canEdit)
                if (showSettings) PlanTextAction("账户与设置", onSettings)
            }
            Spacer(Modifier.height(6.dp))
        }
        if (action != null) Column(Modifier.fillMaxWidth().background(AppColors.Card)) {
            Spacer(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
            Box(Modifier.fillMaxWidth().padding(horizontal = pageInset, vertical = 8.dp)) {
                FinderButton(action.label, enabled = action.actionable && !pendingChange, onClick = when (action) {
                    PlanNextAction.PICK_SEAT -> onPickSeats
                    PlanNextAction.CONNECT -> onConnect
                    PlanNextAction.RECHECK -> onRecheck
                    PlanNextAction.READ_PREVIEW, PlanNextAction.REFRESH_PREVIEW -> onPreview
                    PlanNextAction.LOADING_PREVIEW -> ({})
                })
            }
        }
    }
}

@Composable
private fun PlanSwitchGlyph(checked: Boolean, available: Boolean) {
    val track by animateColorAsState(
        targetValue = if (checked) AppColors.Primary else AppColors.SwitchTrackOff,
        animationSpec = reflowSpec(), label = "planSwitchTrack")
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 21.dp else 3.dp,
        animationSpec = reflowSpec(), label = "planSwitchThumb")
    Box(Modifier.size(54.dp, 48.dp).alpha(if (available) 1f else .48f),
        contentAlignment = Alignment.Center) {
        Box(Modifier.size(44.dp, 26.dp).clip(CircleShape).background(track)
            .testTag("seat-plan-switch-track")) {
            Box(Modifier.offset(x = thumbOffset, y = 3.dp).size(20.dp)
                .shadow(1.dp, CircleShape).background(
                    if (checked) AppColors.OnPrimary else AppColors.SwitchThumb, CircleShape)
                .testTag("seat-plan-switch-thumb"))
        }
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
private fun RankedSeatStack(displayed: List<SeatKey>, canEdit: Boolean, armed: Boolean,
    onLocate: (SeatKey) -> Unit, onMove: (Int, Int) -> Unit, onRemove: (SeatKey) -> Unit) {
    val placement = reflowSpec<Rect>()
    val bounds = remember(placement) { BoundsTransform { _, _ -> placement } }
    val moveRanks = !rememberSystemReducedMotion()
    LookaheadScope {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            displayed.forEachIndexed { index, seat ->
                key(seat) {
                    val row = if (moveRanks) Modifier.animateBounds(this@LookaheadScope, boundsTransform = bounds) else Modifier
                    val shape = RoundedCornerShape(18.dp)
                    Row(row.fillMaxWidth().clip(shape).background(AppColors.Card).border(1.dp, AppColors.Line, shape)
                        .heightIn(min = 62.dp).padding(start = 13.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button, onClickLabel = "在地图定位") { onLocate(seat) }
                            .heightIn(min = 48.dp).padding(vertical = 6.dp), verticalArrangement = Arrangement.Center) {
                            Text("${seat.seatNum} 号", color = AppColors.Ink, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                            val rank = if (index == 0) "首选" else "备用 $index"
                            Text("$rank · ${seat.area.shortName}", color = AppColors.Ink3, fontSize = 14.sp, lineHeight = 19.sp)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            if (displayed.size > 1) {
                                PlanIconAction("上移 ${seat.display}", "M6 15l6-6 6 6", canEdit && index > 0) { onMove(index, index - 1) }
                                PlanIconAction("下移 ${seat.display}", LineIcons.CHEVRON_DOWN, canEdit && index < displayed.lastIndex) { onMove(index, index + 1) }
                            }
                            PlanIconAction("移除 ${seat.display}", LineIcons.CLOSE, canEdit && (!armed || displayed.size > 1)) { onRemove(seat) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlanIconAction(label: String, path: String, enabled: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(RoundedCornerShape(50)).clickable(role = Role.Button, enabled = enabled, onClick = onClick)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        LineSvgIcon(path, if (enabled) AppColors.Ink3 else AppColors.Ink3.copy(alpha = .24f), size = 18.dp)
    }
}

@Composable
private fun PlanTextAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Box(modifier.clip(RoundedCornerShape(9.dp)).clickable(role = Role.Button, enabled = enabled, onClick = onClick)
        .sizeIn(minWidth = 48.dp, minHeight = 48.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
        Text(text, color = if (enabled) AppColors.PrimaryInk else AppColors.Ink3, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}
