package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.seat.SeatRuntime
import edu.swun.aci.seat.SeatSessionCheck
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.LineIcons
import edu.swun.aci.app.ui.app.LineSvgIcon
import edu.swun.aci.app.ui.app.SubButton
import edu.swun.aci.app.ui.app.SubCard
import edu.swun.aci.app.ui.app.SubGap
import edu.swun.aci.app.ui.app.SubNote
import edu.swun.aci.app.ui.app.SubRow
import edu.swun.aci.app.ui.app.SubSection
import edu.swun.aci.app.ui.app.SubSwitchRow
import edu.swun.aci.app.ui.app.popup.FullScreenRequest
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.seat.ChaoxingClearOutcome
import edu.swun.aci.seat.DayPlan
import edu.swun.aci.seat.SeatNumbers
import edu.swun.aci.seat.SeatPreferences
import edu.swun.aci.seat.SeatPreferencesLoad
import edu.swun.aci.seat.SeatPreferencesSaveResult
import edu.swun.aci.seat.SeatPreviewResult
import edu.swun.aci.seat.SeatRooms
import edu.swun.aci.seat.SeatRules
import edu.swun.aci.seat.SeatSessionState
import edu.swun.aci.seat.SeatTodayResult
import edu.swun.aci.seat.SeatAttendanceStatus
import edu.swun.aci.seat.SegmentStatus
import edu.swun.aci.seat.StudyPeriod
import kotlinx.coroutines.launch

/** 余座预览的界面状态。 */
sealed interface SeatPreviewState {
    data object Idle : SeatPreviewState
    data object Loading : SeatPreviewState
    data class Result(val result: SeatPreviewResult) : SeatPreviewState
}

/**
 * 「我的 → 图书馆座位」二级页（Issue #107 阶段 1）。
 *
 * 页面只渲染与转发事件：所有业务规则（偏好校验、会话判定、只读查询、选座分段）都在
 * `:core-seat` 的 [edu.swun.aci.seat.SeatDesk] 深模块里，这里不重算。
 *
 * 阶段 1 只有：App 内超星登录会话、只读余座、偏好设置与选座分段预览。
 * **没有任何提交预约 / 取消 / 签到 / 签退按钮，也不发写请求**；自动预约开关只保存偏好，
 * 等阶段 2 的 18:00 自动预约接入。
 */
@Composable
fun SeatSubContent(
    onSessionChanged: (SeatSessionState) -> Unit = {},
) {
    val context = LocalContext.current
    val popups = LocalPopupController.current
    val scope = rememberCoroutineScope()
    val desk = remember(context) { SeatRuntime.desk(context) }

    var loaded by remember { mutableStateOf(false) }
    var corrupt by remember { mutableStateOf<String?>(null) }
    var enabled by remember { mutableStateOf(false) }
    var candidates by remember { mutableStateOf(listOf<String>()) }
    var period by remember { mutableStateOf(StudyPeriod.DEFAULT) }
    var notice by remember { mutableStateOf<String?>(null) }
    var seatInput by remember { mutableStateOf("") }
    var seatInputError by remember { mutableStateOf<String?>(null) }
    var session by remember { mutableStateOf<SeatSessionCheck?>(null) }
    var sessionTick by remember { mutableIntStateOf(0) }
    var preview by remember { mutableStateOf<SeatPreviewState>(SeatPreviewState.Idle) }
    var todayResult by remember { mutableStateOf<SeatTodayResult?>(null) }
    var attendanceStatus by remember { mutableStateOf<SeatAttendanceStatus?>(null) }
    var exactAlarmGranted by remember { mutableStateOf(SeatRuntime.exactAlarmGranted(context)) }

    LaunchedEffect(Unit) {
        when (val result = desk.loadPreferences()) {
            is SeatPreferencesLoad.Loaded -> {
                enabled = result.preferences.enabled
                candidates = result.preferences.candidateSeats
                period = result.preferences.studyPeriod ?: StudyPeriod.DEFAULT
            }
            SeatPreferencesLoad.Missing -> {
                enabled = false
                candidates = emptyList()
                period = StudyPeriod.DEFAULT
            }
            is SeatPreferencesLoad.Corrupt -> corrupt = result.reason
        }
        todayResult = desk.loadTodayResult()
        attendanceStatus = desk.loadAttendanceStatus()
        exactAlarmGranted = SeatRuntime.exactAlarmGranted(context)
        SeatRuntime.reconcileAttendanceOnForeground(context.applicationContext)
        loaded = true
    }

    DisposableEffect(Unit) {
        onDispose { SeatRuntime.syncAttendanceSchedule(context.applicationContext) }
    }

    LaunchedEffect(sessionTick) {
        val check = desk.checkSession()
        session = check
        onSessionChanged(check.state)
    }

    fun persist(
        nextEnabled: Boolean = enabled,
        nextCandidates: List<String> = candidates,
        nextPeriod: StudyPeriod = period,
        syncSchedule: Boolean = false,
    ) {
        if (corrupt != null) return
        val prefs = SeatPreferences(
            enabled = nextEnabled,
            room = SeatRooms.NAN_GUAN_2F_B,
            candidateSeats = nextCandidates,
            studyPeriod = nextPeriod,
        )
        scope.launch {
            when (val result = desk.savePreferences(prefs)) {
                SeatPreferencesSaveResult.Saved -> {
                    notice = "偏好已保存。"
                    if (syncSchedule) {
                        SeatRuntime.syncSchedule(context.applicationContext)
                        exactAlarmGranted = SeatRuntime.exactAlarmGranted(context)
                    }
                }
                is SeatPreferencesSaveResult.Rejected ->
                    notice = "没有保存：" + result.errors.joinToString("；") { it.message }
            }
        }
    }

    fun openLogin() {
        val objectId = "seat.login"
        popups.show(
            FullScreenRequest(
                objectId = objectId,
                title = "超星登录",
                onClose = { sessionTick++ },
                content = {
                    SeatLoginWebPage(
                        initialUrl = desk.loginEntryUrl(),
                        desk = desk,
                        onClose = {
                            popups.dismiss(objectId)
                            sessionTick++
                        },
                        onLoggedIn = { sessionTick++ },
                    )
                },
            ),
        )
    }

    fun logoutChaoxing() {
        scope.launch {
            when (val outcome = desk.signOutChaoxing()) {
                ChaoxingClearOutcome.Clean ->
                    notice = "已退出超星登录，不影响教务、晚打卡等其它登录。"
                is ChaoxingClearOutcome.Residual ->
                    notice = "超星登录退出不完整：仍有 " + outcome.names.joinToString("、") + "，可以再试一次。"
                is ChaoxingClearOutcome.Failed ->
                    notice = "退出超星登录失败：" + outcome.reason
            }
            sessionTick++
        }
    }

    fun runPreview() {
        preview = SeatPreviewState.Loading
        scope.launch {
            val result = desk.previewPlan()
            if (result is SeatPreviewResult.SessionRequired) {
                session = SeatSessionCheck(result.state, result.detail)
                onSessionChanged(result.state)
            }
            preview = SeatPreviewState.Result(result)
        }
    }

    fun resetCorruptPreferences() {
        scope.launch {
            desk.resetPreferences()
            corrupt = null
            enabled = false
            candidates = emptyList()
            period = StudyPeriod.DEFAULT
            notice = "已重置座位偏好。"
            persist(
                nextEnabled = false,
                nextCandidates = emptyList(),
                nextPeriod = StudyPeriod.DEFAULT,
                syncSchedule = true,
            )
            todayResult = desk.loadTodayResult()
            attendanceStatus = desk.loadAttendanceStatus()
        }
    }

    SubSection("超星登录状态")
    SubCard {
        SeatSessionRow(session = session, checking = loaded && session == null)
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val state = session?.state
            if (state == SeatSessionState.CONNECTED) {
                TextButton(onClick = { logoutChaoxing() }) { Text("退出超星登录") }
            } else {
                TextButton(onClick = { openLogin() }) { Text("登录超星") }
            }
            TextButton(onClick = { sessionTick++ }) { Text("重新检查") }
        }
    }
    SubNote("超星登录独立于教务登录，只用于图书馆座位；退出时只清超星的登录，不影响其它功能。")

    if (corrupt != null) {
        SubSection("偏好设置")
        SubCard {
            SubRow(
                title = "偏好文件损坏",
                subtitle = corrupt,
                subtitleColor = AppColors.BadInk,
            ) { FailureIcon() }
        }
        SubNote("损坏时不会静默回退默认值，也不会自动预约。可以重置这份座位偏好后重新设置。")
        SubButton(text = "重置座位偏好", onClick = { resetCorruptPreferences() })
    } else {
        SubSection("自动预约")
        SubCard {
            SubSwitchRow(
                title = "自动预约",
                subtitle = "默认关闭。开启后每天 18:00 自动查询余座并提交次日预约；执行时以最新设置为准。",
                checked = enabled,
                onChange = { value ->
                    enabled = value
                    persist(nextEnabled = value, syncSchedule = true)
                },
            )
            if (enabled && !exactAlarmGranted) {
                SubRow(
                    title = "精确闹钟权限未开启",
                    subtitle = "18:00 闹钟可能被系统推迟；已用后台兜底补跑，建议到「我的 → 权限检查」开启「闹钟和提醒」。",
                    subtitleColor = AppColors.WarnInk,
                ) { FailureIcon() }
            }
        }
        SubNote(desk.nextOpeningHint() + (if (enabled) "；已按当前设置排程。" else "。"))

        SubSection("学习时段")
        SubCard {
            SubRow(
                title = "开始时间",
                subtitle = "30 分钟为一格",
                divider = false,
            ) {
                TimeStepper(
                    value = period.startText,
                    decreaseLabel = "开始时间提前 30 分钟",
                    increaseLabel = "开始时间推后 30 分钟",
                    canDecrease = period.startMinute - SeatRules.SLOT_MINUTES >= 0,
                    canIncrease = period.startMinute + SeatRules.SLOT_MINUTES < period.endMinute,
                    onDecrease = {
                        val next = StudyPeriod.ofOrNull(period.startMinute - SeatRules.SLOT_MINUTES, period.endMinute)
                        if (next != null) {
                            period = next
                            persist(nextPeriod = next)
                        }
                    },
                    onIncrease = {
                        val next = StudyPeriod.ofOrNull(period.startMinute + SeatRules.SLOT_MINUTES, period.endMinute)
                        if (next != null) {
                            period = next
                            persist(nextPeriod = next)
                        }
                    },
                )
            }
            SubRow(
                title = "结束时间",
                subtitle = "共 " + period.durationMinutes / 60 + " 小时 " + period.durationMinutes % 60 + " 分钟",
                divider = true,
            ) {
                TimeStepper(
                    value = period.endText,
                    decreaseLabel = "结束时间提前 30 分钟",
                    increaseLabel = "结束时间推后 30 分钟",
                    canDecrease = period.endMinute - SeatRules.SLOT_MINUTES > period.startMinute,
                    canIncrease = period.endMinute + SeatRules.SLOT_MINUTES <= SeatRules.MINUTES_PER_DAY,
                    onDecrease = {
                        val next = StudyPeriod.ofOrNull(period.startMinute, period.endMinute - SeatRules.SLOT_MINUTES)
                        if (next != null) {
                            period = next
                            persist(nextPeriod = next)
                        }
                    },
                    onIncrease = {
                        val next = StudyPeriod.ofOrNull(period.startMinute, period.endMinute + SeatRules.SLOT_MINUTES)
                        if (next != null) {
                            period = next
                            persist(nextPeriod = next)
                        }
                    },
                )
            }
        }

        SubSection("阅览室")
        SubCard {
            SubRow(
                title = "阅览室",
                subtitle = "${SeatRooms.NAN_GUAN_2F_B.name}（首期只支持这一间，区域编号 ${SeatRooms.NAN_GUAN_2F_B.id}）",
            )
        }

        SubSection("候选座位（按优先顺序）")
        SubCard {
            if (candidates.isEmpty()) {
                SubRow(
                    title = "还没有候选座位",
                    subtitle = "座位号 001–540；添加后按顺序优先选择，并列时排在前面的优先。",
                )
            } else {
                candidates.forEachIndexed { index, seat ->
                    SubRow(
                        title = "第 ${index + 1} 位 · $seat",
                        subtitle = if (index == 0) "最优先" else null,
                        divider = index > 0,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                enabled = index > 0,
                                onClick = {
                                    val next = candidates.toMutableList().apply {
                                        val moved = removeAt(index)
                                        add(index - 1, moved)
                                    }
                                    candidates = next
                                    persist(nextCandidates = next)
                                },
                                modifier = Modifier.semantics { contentDescription = "上移座位 $seat" },
                            ) { Text("↑") }
                            TextButton(
                                enabled = index < candidates.lastIndex,
                                onClick = {
                                    val next = candidates.toMutableList().apply {
                                        val moved = removeAt(index)
                                        add(index + 1, moved)
                                    }
                                    candidates = next
                                    persist(nextCandidates = next)
                                },
                                modifier = Modifier.semantics { contentDescription = "下移座位 $seat" },
                            ) { Text("↓") }
                            TextButton(
                                onClick = {
                                    val next = candidates.filterIndexed { i, _ -> i != index }
                                    candidates = next
                                    persist(nextCandidates = next)
                                },
                                modifier = Modifier.semantics { contentDescription = "删除座位 $seat" },
                            ) { Text("删除") }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = seatInput,
                    onValueChange = {
                        seatInput = it.filter { ch -> ch.isDigit() }.take(3)
                        seatInputError = null
                    },
                    singleLine = true,
                    label = { Text("添加座位号") },
                    placeholder = { Text("001") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = seatInputError != null,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = {
                    val normalized = SeatNumbers.normalizeOrNull(seatInput)
                    when {
                        normalized == null ->
                            seatInputError = "座位号必须在 001–540 之间"
                        normalized in candidates ->
                            seatInputError = "座位 $normalized 已经在候选列表里"
                        else -> {
                            val next = candidates + normalized
                            candidates = next
                            seatInput = ""
                            seatInputError = null
                            persist(nextCandidates = next)
                        }
                    }
                }) { Text("添加") }
            }
            if (seatInputError != null) {
                SubRow(
                    title = "没有添加",
                    subtitle = seatInputError,
                    subtitleColor = AppColors.BadInk,
                ) { FailureIcon() }
            }
        }
        SubNote("座位号保留前导零显示（例如 001）；同一座位只能出现一次。")

        SubSection("查看余座与预览方案")
        SubCard {
            SubRow(
                title = "只读查询",
                subtitle = "实时查询所选阅览室在学习时段的余座，并按规则算出选中的座位与预约分段。" +
                    "只查询与预览，不会提交任何预约。",
            )
        }
        SubButton(
            text = if (preview is SeatPreviewState.Loading) "正在查询余座…" else "查看余座与预览方案",
            primary = true,
            onClick = { if (preview !is SeatPreviewState.Loading) runPreview() },
        )
        SeatPreviewCard(preview = preview)

        SubSection("最近一次预约结果")
        SeatTodayResultCard(result = todayResult, attendanceStatus = attendanceStatus)
    }

    if (notice != null) {
        SubNote(notice ?: "")
    }
    SubNote("提醒：预约成功后会按连续组自动签到与签退；本页只展示状态，不提供手动提交按钮。")
    SubGap()
}

@Composable
private fun SeatSessionRow(session: SeatSessionCheck?, checking: Boolean) {
    val state = session?.state
    val (title, subtitle, tone) = when {
        checking || (session == null && state == null) -> Triple(
            "正在检查超星登录状态…",
            "会先用一次只读请求确认当前会话是否可用。",
            AppColors.Ink3,
        )
        state == SeatSessionState.CONNECTED -> Triple(
            "已登录超星",
            "可以查看余座与预览方案。",
            AppColors.OkInk,
        )
        state == SeatSessionState.EXPIRED -> Triple(
            "超星登录已过期",
            (session?.detail ?: "请重新登录后再查看余座。") + " 点「登录超星」重新完成学校统一认证。",
            AppColors.WarnInk,
        )
        state == SeatSessionState.NOT_LOGGED_IN -> Triple(
            "未登录超星",
            "点「登录超星」在 App 内完成学校统一认证；不需要安装学习通。",
            AppColors.Ink3,
        )
        else -> Triple(
            "暂时无法确认超星登录状态",
            (session?.detail ?: "请检查网络后点「重新检查」") + "。",
            AppColors.BadInk,
        )
    }
    SubRow(
        title = title,
        subtitle = subtitle,
        subtitleColor = tone,
    ) {
        when (state) {
            SeatSessionState.CONNECTED ->
                LineSvgIcon(pathData = LineIcons.LOGIN_USER, color = AppColors.Ok, size = 18.dp)
            SeatSessionState.EXPIRED, SeatSessionState.CHECK_FAILED ->
                LineSvgIcon(pathData = LineIcons.CLOSE, color = AppColors.Bad, size = 18.dp)
            else -> LineSvgIcon(pathData = LineIcons.LOGIN_USER, color = AppColors.Ink4, size = 18.dp)
        }
    }
}

@Composable
private fun FailureIcon() {
    LineSvgIcon(pathData = LineIcons.CLOSE, color = AppColors.Bad, size = 16.dp)
}

@Composable
private fun TimeStepper(
    value: String,
    decreaseLabel: String,
    increaseLabel: String,
    canDecrease: Boolean,
    canIncrease: Boolean,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(
            enabled = canDecrease,
            onClick = onDecrease,
            modifier = Modifier.semantics { contentDescription = decreaseLabel },
        ) { Text("−") }
        Text(value, color = AppColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        TextButton(
            enabled = canIncrease,
            onClick = onIncrease,
            modifier = Modifier.semantics { contentDescription = increaseLabel },
        ) { Text("+") }
    }
}

@Composable
private fun SeatPreviewCard(preview: SeatPreviewState) {
    when (preview) {
        SeatPreviewState.Idle -> Unit
        SeatPreviewState.Loading -> {
            SubSection("预览结果")
            SubCard {
                SubRow(title = "正在查询余座…", subtitle = "只读请求，不会提交预约。")
            }
        }
        is SeatPreviewState.Result -> when (val result = preview.result) {
            is SeatPreviewResult.Planned -> {
                SubSection("预览结果 · ${result.date.monthValue} 月 ${result.date.dayOfMonth} 日")
                SubCard { PlanRows(result.plan) }
                SubNote("以上只是预览，不会提交预约；本阶段没有提交按钮。")
            }
            is SeatPreviewResult.NoUsableSeat -> {
                SubSection("预览结果 · ${result.date.monthValue} 月 ${result.date.dayOfMonth} 日")
                SubCard {
                    SubRow(
                        title = "没有可用座位",
                        subtitle = result.reason.message + "，可以换一个学习时段或调整候选座位。",
                        subtitleColor = AppColors.WarnInk,
                    ) { FailureIcon() }
                }
                SubNote("以上只是预览，不会提交预约；本阶段没有提交按钮。")
            }
            is SeatPreviewResult.InvalidPreferences -> ErrorCard(
                title = "偏好需要调整",
                message = result.errors.joinToString("；") { it.message },
            )
            is SeatPreviewResult.CorruptPreferences -> ErrorCard(
                title = "偏好文件损坏",
                message = result.reason + "。请重置座位偏好后重新设置。",
            )
            is SeatPreviewResult.SessionRequired -> ErrorCard(
                title = when (result.state) {
                    SeatSessionState.NOT_LOGGED_IN -> "还没有登录超星"
                    SeatSessionState.EXPIRED -> "超星登录已过期"
                    else -> "暂时无法确认超星登录状态"
                },
                message = when (result.state) {
                    SeatSessionState.NOT_LOGGED_IN -> "还没有登录超星，点上方「登录超星」完成学校统一认证。"
                    SeatSessionState.EXPIRED ->
                        (result.detail ?: "超星登录已过期") + "。点上方「登录超星」重新登录。"
                    else ->
                        (result.detail ?: "暂时无法确认超星登录状态") + "。请检查网络后点「重新检查」。"
                },
                tone = if (result.state == SeatSessionState.CHECK_FAILED) AppColors.BadInk else AppColors.WarnInk,
            )
            is SeatPreviewResult.QueryFailed -> ErrorCard(
                title = "查询失败",
                message = result.message + "。请检查网络或稍后重试。",
            )
        }
    }
}

@Composable
private fun ErrorCard(title: String, message: String, tone: androidx.compose.ui.graphics.Color = AppColors.BadInk) {
    SubSection("预览结果")
    SubCard {
        SubRow(
            title = title,
            subtitle = message,
            subtitleColor = tone,
        ) { FailureIcon() }
    }
}

@Composable
private fun PlanRows(plan: DayPlan) {
    SubRow(
        title = "选中座位",
        subtitle = "${plan.room.name} · ${plan.seat} 号（只选这一个座位，不换座）",
    )
    plan.segments.forEachIndexed { index, segment ->
        SubRow(
            title = "第 ${index + 1} 段预约",
            subtitle = "${segment.timeRangeText} · ${segment.durationHoursText}（${segment.status.label}）",
            divider = true,
        )
    }
    if (plan.uncovered.isEmpty()) {
        SubRow(
            title = "覆盖情况",
            subtitle = "学习时段全部覆盖，共 ${plan.segments.size} 段。",
            divider = true,
        )
    } else {
        plan.uncovered.forEach { uncovered ->
            SubRow(
                title = "未覆盖时段",
                subtitle = "${uncovered.timeRangeText} · ${uncovered.durationMinutes} 分钟（${uncovered.reason.label}）",
                subtitleColor = AppColors.WarnInk,
                divider = true,
            )
        }
    }
}

@Composable
private fun SeatTodayResultCard(
    result: SeatTodayResult?,
    attendanceStatus: SeatAttendanceStatus?,
) {
    when (result) {
        null -> SubCard {
            SubRow(title = "正在读取预约结果…", subtitle = "读取本机预约账本，不发起网络请求。")
        }
        SeatTodayResult.Missing -> SubCard {
            SubRow(
                title = "还没有执行记录",
                subtitle = "开启自动预约后，每天 18:00 会为次日自动查询余座并提交预约。",
            )
        }
        is SeatTodayResult.Corrupt -> SubCard {
            SubRow(
                title = "预约账本损坏",
                subtitle = result.reason + "。损坏期间不会自动提交预约，请到超星确认预约状态。",
                subtitleColor = AppColors.BadInk,
            ) { FailureIcon() }
        }
        is SeatTodayResult.Present -> SubCard {
            val record = result.record
            SubRow(
                title = "计划日期",
                subtitle = "${record.date.monthValue} 月 ${record.date.dayOfMonth} 日 · ${record.room.name}",
            )
            SubRow(
                title = "选中座位",
                subtitle = record.seat?.let { "$it 号（保留前导零）" } ?: "没有选中座位",
                divider = true,
            )
            SubRow(
                title = "学习时段",
                subtitle = "${record.studyPeriod.startText}–${record.studyPeriod.endText}",
                divider = true,
            )
            SubRow(
                title = "执行结果",
                subtitle = (record.status?.label ?: "尚未完成") +
                    (record.message?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                subtitleColor = when (record.status) {
                    edu.swun.aci.seat.SeatLedgerRunStatus.SUCCESS -> AppColors.OkInk
                    edu.swun.aci.seat.SeatLedgerRunStatus.PARTIAL -> AppColors.WarnInk
                    edu.swun.aci.seat.SeatLedgerRunStatus.FAILED,
                    edu.swun.aci.seat.SeatLedgerRunStatus.NEEDS_HUMAN,
                    -> AppColors.BadInk
                    else -> AppColors.WarnInk
                },
                divider = true,
            )
            record.segments.forEachIndexed { index, segment ->
                SubRow(
                    title = "第 ${index + 1} 段 · ${segment.timeRangeText} · ${segment.seat} 号",
                    subtitle = segment.status.label +
                        (segment.failureReason?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "") +
                        (segment.reserveId?.takeIf { it.isNotBlank() }?.let { " · 编号 $it" } ?: ""),
                    subtitleColor = when (segment.status) {
                        SegmentStatus.RESERVED -> AppColors.OkInk
                        SegmentStatus.RESERVED_UNVERIFIED,
                        SegmentStatus.SUBMITTING,
                        -> AppColors.WarnInk
                        SegmentStatus.FAILED -> AppColors.BadInk
                        else -> AppColors.Ink3
                    },
                    divider = true,
                )
            }
            when (attendanceStatus) {
                is SeatAttendanceStatus.Present -> attendanceStatus.groups.forEach { view ->
                    val detail = buildString {
                        append("签到：").append(view.checkInLabel)
                        append(" · 签退：").append(view.checkOutLabel)
                        view.detail?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
                        view.nextActionText?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
                    }
                    SubRow(
                        title = "签到 / 签退 · ${view.timeRangeText} · ${view.seat} 号" +
                            if (view.segmentCount > 1) "（${view.segmentCount} 段合并）" else "",
                        subtitle = detail,
                        subtitleColor = when {
                            view.statusLabel.contains("失败") || view.statusLabel.contains("错过") ->
                                AppColors.BadInk
                            view.needsAttention -> AppColors.WarnInk
                            view.statusLabel == "已签到" || view.statusLabel == "已签退" -> AppColors.OkInk
                            else -> AppColors.Ink3
                        },
                        divider = true,
                    )
                }
                is SeatAttendanceStatus.Corrupt -> SubRow(
                    title = "签到 / 签退状态",
                    subtitle = "预约账本损坏：${attendanceStatus.reason}",
                    subtitleColor = AppColors.BadInk,
                    divider = true,
                )
                else -> Unit
            }
            record.uncovered.forEach { uncovered ->
                SubRow(
                    title = "未覆盖时段",
                    subtitle = "${uncovered.timeRangeText} · ${uncovered.reason.label}",
                    subtitleColor = AppColors.WarnInk,
                    divider = true,
                )
            }
            val hasPending = record.segments.any { it.status == SegmentStatus.RESERVED_UNVERIFIED }
            if (hasPending) {
                SubRow(
                    title = "有待核验时段",
                    subtitle = "请打开超星确认是否预约成功；确认前不会重复提交该时段。",
                    subtitleColor = AppColors.WarnInk,
                    divider = true,
                )
            }
        }
    }
}
