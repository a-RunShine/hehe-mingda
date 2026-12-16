package edu.swun.aci.app.ui.clockin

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.clockin.LateCheckInAlarmPlanner
import edu.swun.aci.app.clockin.LateCheckInRuntime
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.popup.BottomSheetRequest
import edu.swun.aci.app.ui.app.popup.DialogRequest
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.app.popup.PopupEntry
import edu.swun.aci.app.ui.app.popup.PopupPriority
import edu.swun.aci.clockin.ClockInConfig
import edu.swun.aci.clockin.ClockInLedgerEntry
import edu.swun.aci.clockin.ClockInOutcome
import edu.swun.aci.clockin.ClockInPlan
import edu.swun.aci.clockin.ClockInPoint
import edu.swun.aci.clockin.LateCheckInCard
import edu.swun.aci.clockin.LateCheckInProjector
import edu.swun.aci.clockin.LateCheckInUiState
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 晚打卡详情弹层的对象标识；同一对象原地刷新，不叠窗。 */
const val LATE_CHECK_IN_OBJECT_ID: String = "late-check-in"

/**
 * 首页右半卡的入口函数（#356 接线用）。
 *
 * 只负责画卡片与把点击交给 [onOpen]；开关与详情都由晚打卡模块自己处理，
 * 首页不需要知道提交规则。
 */
@Composable
fun LateCheckInHalfCard(
    card: LateCheckInCard?,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = card?.state ?: LateCheckInUiState.NOT_YET
    val background = when (state) {
        LateCheckInUiState.DONE -> AppColors.OkBg
        LateCheckInUiState.VERIFY_REQUIRED -> AppColors.WarnBg
        LateCheckInUiState.READY -> AppColors.LiveBg
        LateCheckInUiState.CLOSED, LateCheckInUiState.NOT_YET -> AppColors.Card
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(background)
            .clickable(onClick = onOpen)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "晚打卡",
                color = AppColors.Ink2,
                fontSize = 11.sp,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = AppColors.SwitchThumb,
                    checkedTrackColor = AppColors.SwitchOn,
                ),
                modifier = Modifier.size(width = 34.dp, height = 20.dp),
            )
        }
        Text(
            text = card?.title ?: "未到时段",
            color = AppColors.Ink,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        Text(
            text = card?.subtitle ?: "时段未取到",
            color = AppColors.Ink3,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (card?.pointName?.isNotBlank() == true) {
            Text(
                text = card.pointName,
                color = AppColors.Ink4,
                fontSize = 11.sp,
                maxLines = 1,
            )
        }
    }
}

/** 详情弹层请求；首页与通知层都通过它打开同一张弹层。 */
fun lateCheckInSheetRequest(
    scope: CoroutineScope = LateCheckInUiScope.scope,
    onDismiss: () -> Unit = {},
    onVerify: () -> Unit = {},
    initialMessage: String? = null,
): BottomSheetRequest =
    BottomSheetRequest(
        objectId = LATE_CHECK_IN_OBJECT_ID,
        title = "晚打卡",
        subtitle = "只在晚打卡时段内、用你选定的校园围栏内坐标提交一次",
        entry = PopupEntry.PROGRAMMATIC,
        content = {
            LateCheckInSheetBody(
                scope = scope,
                onDismiss = onDismiss,
                onVerify = onVerify,
                initialMessage = initialMessage,
            )
        },
        onDismiss = onDismiss,
    )

/**
 * 晚打卡详情弹层。
 *
 * 五个状态只从 [LateCheckInProjector] 取；这里不重算「该不该提交」。手动打卡走
 * `LateCheckInRuntime.run(manual = true)`，与自动流程共用同一本账本。
 */
@Composable
fun LateCheckInSheetBody(
    scope: CoroutineScope = LateCheckInUiScope.scope,
    onDismiss: () -> Unit = {},
    onVerify: () -> Unit = {},
    initialMessage: String? = null,
) {
    val context = LocalContext.current
    val popups = LocalPopupController.current
    val sheetScope = rememberCoroutineScope()
    val actions = remember(context) {
        LateCheckInSheetActions(
            store = { LateCheckInRuntime.store(context) },
            syncSchedule = { now, zoneId, startNowIfDue ->
                LateCheckInRuntime.syncSchedule(context, now, zoneId, startNowIfDue)
            },
            cancelAlarm = {
                LateCheckInAlarmPlanner.cancel(context)
                runCatching { edu.swun.aci.app.probe.ProbeForegroundService.stopLateClockIn(context) }
            },
        )
    }
    val mapPointError = remember { mutableStateOf<String?>(null) }

    var config by remember { mutableStateOf(ClockInConfig()) }
    var plan by remember { mutableStateOf<ClockInPlan?>(null) }
    var ledger by remember { mutableStateOf<ClockInLedgerEntry?>(null) }
    var lastOutcome by remember { mutableStateOf<ClockInOutcome?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf(initialMessage) }
    var loaded by remember { mutableStateOf(false) }
    var point by remember { mutableStateOf(ClockInPoint.DEFAULT) }
    var pointUpdatedAt by remember { mutableStateOf<Long?>(null) }

    suspend fun reload() {
        busy = true
        try {
            val store = LateCheckInRuntime.store(context)
            config = runCatching { store.loadConfig() }.getOrDefault(ClockInConfig())
            point = runCatching { store.loadPoint() }.getOrNull() ?: ClockInPoint.DEFAULT
            pointUpdatedAt = runCatching { store.loadPointUpdatedAt() }.getOrNull()
            ledger = try {
                store.loadLedger(LocalDate.now())
            } catch (corrupt: edu.swun.aci.clockin.ClockInLedgerCorrupt) {
                // 账本损坏不是「没写过」：先按需人工处理展示，绝不再提一次。
                lastOutcome = ClockInOutcome.NeedsHuman(
                    edu.swun.aci.clockin.ClockInHumanReason.LEDGER_CORRUPT,
                    "本地账本损坏，本次不会提交；请先到官方入口核对今天是否已经打过卡",
                )
                null
            }
            try {
                plan = LateCheckInRuntime.planAndCache(context)
            } finally {
                loaded = true
            }
        } finally {
            busy = false
        }
    }

    LaunchedEffect(Unit) { runCatching { reload() } }

    val activeServiceMode by edu.swun.aci.app.probe.ProbeForegroundService.activeServiceModeFlow.collectAsState()
    val card = LateCheckInProjector.project(
        now = LocalDateTime.now(),
        plan = plan,
        ledger = ledger,
        lastOutcome = lastOutcome,
        // 后台轮询进行中由前台服务的 mode 实时流暴露：轮询启停时详情立刻刷新。
        pollingActive = activeServiceMode == LateCheckInAlarmPlanner.MODE_LATE_CLOCK_IN,
        enabled = config.enabled,
    )

    Column(Modifier.fillMaxWidth()) {
        StatusBlock(card, config.enabled)

        Spacer(Modifier.height(12.dp))
        val isDefaultPoint = point == ClockInPoint.DEFAULT
        Text(
            text = "提交点：" + point.name.ifBlank { ClockInPoint.DEFAULT.name },
            color = AppColors.Ink2,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
        Text(
            text = formatCoordinate(point.latitude) + ", " + formatCoordinate(point.longitude) +
                " · " + (pointUpdatedAt?.let { formatUpdatedAt(it) } ?: "默认点"),
            color = AppColors.Ink3,
            fontSize = 11.sp,
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SmallAction("地图换点") {
                sheetScope.launch {
                    val store = LateCheckInRuntime.store(context)
                    val current = runCatching { store.loadPoint() }.getOrNull()
                        ?: ClockInPoint.DEFAULT
                    // 弹窗系统一次只开一张：先关详情，再开地图；地图关掉后把详情放回来。
                    popups.dismiss(LATE_CHECK_IN_OBJECT_ID)
                    popups.show(
                        lateCheckInMapSheetRequest(
                            current = current,
                            onPick = { picked ->
                                scope.launch {
                                    mapPointError.value = when (val result = actions.savePoint(picked)) {
                                        LateCheckInPointResult.Saved -> null
                                        is LateCheckInPointResult.Failed -> result.message
                                    }
                                }
                            },
                            onDismiss = {
                                val error = mapPointError.value
                                mapPointError.value = null
                                popups.show(
                                    lateCheckInSheetRequest(
                                        scope = scope,
                                        onDismiss = onDismiss,
                                        onVerify = onVerify,
                                        initialMessage = error,
                                    ),
                                )
                            },
                        ),
                    )
                }
            }
            if (!isDefaultPoint) {
                SmallAction("换回默认点") {
                    sheetScope.launch {
                        message = when (actions.savePoint(ClockInPoint.DEFAULT)) {
                            LateCheckInPointResult.Saved -> "已换回默认安全中心点"
                            is LateCheckInPointResult.Failed -> "换回默认点失败，原提交点未改"
                        }
                        reload()
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Text(
            text = "当前免拍照；提交后自动核对，未核对到不会误报成功。",
            color = AppColors.Ink3,
            fontSize = 11.sp,
        )

        message?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = AppColors.PrimaryInk, fontSize = 12.sp)
        }

        Spacer(Modifier.height(14.dp))
        when {
            !loaded || busy -> PrimaryAction(
                if (!loaded) "正在读取时段…" else "正在处理…",
                enabled = false,
            ) {}
            card.actionLabel == "重试" -> PrimaryAction("重试", enabled = true) {
                scope.launch {
                    message = null
                    reload()
                }
            }
            card.state == LateCheckInUiState.READY -> PrimaryAction("立即打卡", enabled = !busy) {
                scope.launch {
                    busy = true
                    message = null
                    val report = runCatching {
                        LateCheckInRuntime.run(
                            context = context,
                            now = LocalDateTime.now(),
                            zoneId = ZoneId.systemDefault(),
                            manual = true,
                        )
                    }.getOrElse { error ->
                        LateCheckInRuntime.RunReport(null, null, "打卡过程出错：" + error.javaClass.simpleName)
                    }
                    lastOutcome = report.outcome
                    message = report.message
                    busy = false
                    reload()
                }
            }
            card.state == LateCheckInUiState.NOT_YET -> {
                // 时段外按钮置灰，但把「几点后可打卡 / 今天没有时段」留在它上面。
                PrimaryAction("立即打卡", enabled = false) {}
                Spacer(Modifier.height(8.dp))
                Text(card.subtitle, color = AppColors.Ink3, fontSize = 12.sp)
            }
            card.state == LateCheckInUiState.CLOSED -> {
                PrimaryAction("立即打卡", enabled = false) {}
                Spacer(Modifier.height(8.dp))
                PrimaryAction("官方入口", enabled = true) {
                    message = "今天已过晚打卡时段，请到学校官方入口补录"
                }
            }
            card.state == LateCheckInUiState.VERIFY_REQUIRED -> {
                val needsLogin = card.actionLabel == "去验证"
                PrimaryAction(
                    if (needsLogin) "去验证" else "重新核对记录",
                    enabled = true,
                ) {
                    if (needsLogin) {
                        popups.dismiss(LATE_CHECK_IN_OBJECT_ID)
                        onDismiss()
                        onVerify()
                    } else {
                        scope.launch {
                            message = null
                            reload()
                        }
                    }
                }
            }
            card.state == LateCheckInUiState.DONE -> Text(
                "记录已核对",
                color = AppColors.OkInk,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        Spacer(Modifier.height(18.dp))
        val onAutoDutyChange: (Boolean) -> Unit = { want ->
            if (!want) {
                scope.launch {
                    val result = actions.setAutoDuty(config, enabled = false)
                    config = result.config
                    message = result.message
                }
            } else {
                popups.show(
                    enableExplanation { confirmed ->
                        if (!confirmed) {
                            // BLOCKING 对话框会把原弹层替换掉（ADR-0009）；取消也要把详情放回来。
                            popups.show(
                                lateCheckInSheetRequest(
                                    scope = scope,
                                    onDismiss = onDismiss,
                                    onVerify = onVerify,
                                ),
                            )
                            return@enableExplanation
                        }
                        scope.launch {
                            val result = actions.setAutoDuty(config, enabled = true)
                            config = result.config
                            message = result.message
                            popups.show(
                                lateCheckInSheetRequest(
                                    scope = scope,
                                    onDismiss = onDismiss,
                                    onVerify = onVerify,
                                    initialMessage = result.message,
                                ),
                            )
                        }
                    },
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Switch) { onAutoDutyChange(!config.enabled) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("自动值守", color = AppColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(
                    "开启后每天 21:30 自动开始轮询并立即打卡；关闭只保留手动入口",
                    color = AppColors.Ink3,
                    fontSize = 11.sp,
                )
            }
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = config.enabled,
                onCheckedChange = null,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = AppColors.SwitchThumb,
                    checkedTrackColor = AppColors.SwitchOn,
                ),
            )
        }

        Spacer(Modifier.height(16.dp))
        val exactAlarmAvailable = remember(context) {
            runCatching {
                edu.swun.aci.app.probe.ProbeScheduler.canScheduleExactAlarms(context)
            }.getOrDefault(false)
        }
        if (config.enabled && !exactAlarmAvailable) {
            Text(
                "已排定但未授精确闹钟权限，21:30 自动开始可能延迟；请到系统设置允许精确闹钟",
                color = AppColors.WarnInk,
                fontSize = 11.sp,
            )
            Spacer(Modifier.height(8.dp))
        }
        val onNotifyOnSuccessChange: (Boolean) -> Unit = { want ->
            scope.launch {
                val result = actions.setNotifyOnSuccess(config, enabled = want)
                config = result.config
                if (result.failure != null) message = result.message
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Switch) {
                    onNotifyOnSuccessChange(!config.notifyOnSuccess)
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("成功也通知我", color = AppColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text("默认静默，只在首页与详情留下凭证", color = AppColors.Ink3, fontSize = 11.sp)
            }
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = config.notifyOnSuccess,
                onCheckedChange = null,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = AppColors.SwitchThumb,
                    checkedTrackColor = AppColors.SwitchOn,
                ),
            )
        }
    }
}

/**
 * 第一次打开前的直白说明：会在什么时段、用什么位置、失败怎么处理。
 *
 * 只有点「打开」才真的写配置；点取消不改变任何状态。
 */
fun enableExplanation(onResult: (Boolean) -> Unit): DialogRequest = DialogRequest(
    objectId = "late-check-in-enable",
    title = "打开晚打卡自动值守？",
    message = "它只会在今晚的晚打卡时段内、用你选定的校园围栏内坐标提交一次；" +
        "不使用手机真实定位，也不改变定位权限。提交后会自动核对记录。" +
        "如果需要验证或提交被拒绝，只会通知你去官方入口处理，不会自动补异常打卡。",
    confirmLabel = "打开",
    dismissLabel = "再想想",
    priority = PopupPriority.BLOCKING,
    onConfirm = { onResult(true) },
    onCancel = { onResult(false) },
)

@Composable
private fun StatusBlock(card: LateCheckInCard, enabled: Boolean) {
    val (bg, ink) = when (card.state) {
        LateCheckInUiState.DONE -> AppColors.OkBg to AppColors.OkInk
        LateCheckInUiState.READY -> AppColors.LiveBg to AppColors.LiveInk
        LateCheckInUiState.VERIFY_REQUIRED -> AppColors.WarnBg to AppColors.WarnInk
        LateCheckInUiState.CLOSED -> AppColors.Sel to AppColors.Ink2
        LateCheckInUiState.NOT_YET -> AppColors.Sel to AppColors.Ink2
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(card.title, color = ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(card.subtitle, color = ink, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        card.windowText?.let {
            Text("时段 " + it, color = ink, fontSize = 12.sp, maxLines = 1)
        }
        if (!enabled) {
            Text("自动值守已关闭 · 仍可手动打卡", color = AppColors.Ink3, fontSize = 11.sp, maxLines = 1)
        }
    }
}

@Composable
private fun SmallAction(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(AppColors.Sel)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = AppColors.Ink2, fontSize = 12.sp, maxLines = 1)
    }
}

private fun formatCoordinate(value: Double): String =
    String.format(Locale.US, "%.6f", value)

private fun formatUpdatedAt(epochMillis: Long): String =
    java.time.Instant.ofEpochMilli(epochMillis)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.CHINA))

@Composable
private fun PrimaryAction(label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (enabled) AppColors.Primary else AppColors.Sel)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (enabled) AppColors.OnPrimary else AppColors.Ink4,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}
