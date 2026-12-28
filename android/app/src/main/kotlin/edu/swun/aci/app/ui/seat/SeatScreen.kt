package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.seat.SeatRuntime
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
import edu.swun.aci.seat.BookingRunOutcome
import edu.swun.aci.seat.ChaoxingClearOutcome
import edu.swun.aci.seat.DayPlan
import edu.swun.aci.seat.SeatArea
import edu.swun.aci.seat.SeatAreas
import edu.swun.aci.seat.SeatAttendanceStatus
import edu.swun.aci.seat.SeatKey
import edu.swun.aci.seat.SeatLedgerRunStatus
import edu.swun.aci.seat.SeatNumbers
import edu.swun.aci.seat.SeatPreferences
import edu.swun.aci.seat.SeatPreferencesLoad
import edu.swun.aci.seat.SeatPreferencesSaveResult
import edu.swun.aci.seat.SeatReservationQueryOutcome
import edu.swun.aci.seat.SeatRooms
import edu.swun.aci.seat.SeatRules
import edu.swun.aci.seat.SeatSessionCheck
import edu.swun.aci.seat.SeatSessionState
import edu.swun.aci.seat.SeatTodayQueryOutcome
import edu.swun.aci.seat.SeatTodayResult
import edu.swun.aci.seat.SegmentStatus
import edu.swun.aci.seat.StudyPeriod
import edu.swun.aci.seat.TodayCandidateKind
import edu.swun.aci.seat.TodayQueryRequest
import edu.swun.aci.seat.TodaySearchResult
import edu.swun.aci.seat.TodaySeatCandidate
import java.time.LocalDateTime
import kotlinx.coroutines.launch

/** 选座页的两种模式：今天找座 / 明天预约，相互独立。 */
enum class SeatMode(val label: String) {
    TODAY("今天找座"),
    TOMORROW("明天预约"),
}

/**
 * 图书馆五区选座页面（首页快捷入口 / 「我的 → 图书馆座位」）。
 *
 * 页面只渲染状态与转发事件：区域注册表、复合座位身份、批量查询、连续段规划、
 * 全局候选排序、提交状态机全部在 `:core-seat`；这里不重算规则。
 */
@Composable
fun SeatSubContent(
    onSessionChanged: (SeatSessionState) -> Unit = {},
    onBookingsChanged: () -> Unit = {},
) {
    val context = LocalContext.current
    val popups = LocalPopupController.current
    val scope = rememberCoroutineScope()
    val desk = remember(context) { SeatRuntime.desk(context) }
    val configuration = LocalConfiguration.current
    val screenHeightDp = configuration.screenHeightDp
    val mapHeight = (screenHeightDp - 168).coerceAtLeast(430).dp

    var loaded by remember { mutableStateOf(false) }
    var corrupt by remember { mutableStateOf<String?>(null) }
    var enabled by remember { mutableStateOf(false) }
    var candidates by remember { mutableStateOf<List<SeatKey>>(emptyList()) }
    var period by remember { mutableStateOf(StudyPeriod.DEFAULT) }
    var notice by remember { mutableStateOf<String?>(null) }
    var session by remember { mutableStateOf<SeatSessionCheck?>(null) }
    var sessionTick by remember { mutableIntStateOf(0) }
    var todayResult by remember { mutableStateOf<SeatTodayResult?>(null) }
    var attendanceStatus by remember { mutableStateOf<SeatAttendanceStatus?>(null) }
    var exactAlarmGranted by remember { mutableStateOf(true) }

    var mode by remember { mutableStateOf(SeatMode.TOMORROW) }
    var activeFloor by remember { mutableStateOf("2F") }
    var activeAreaId by remember { mutableStateOf("south-2f-b") }
    val lastAreaByFloor = remember { mutableMapOf("1F" to "north-1f-zhulao", "2F" to "south-2f-b") }
    var focusedKey by remember { mutableStateOf<SeatKey?>(null) }
    var focusTick by remember { mutableIntStateOf(0) }
    var searchText by remember { mutableStateOf("") }
    var drawerExpanded by remember { mutableStateOf(false) }

    // 今天找座状态
    val nowForInit = remember { LocalDateTime.now() }
    val initialNowMinute = remember(nowForInit) { nowForInit.hour * 60 + nowForInit.minute }
    var useNow by remember { mutableStateOf(true) }
    var todayStartMinute by remember {
        mutableStateOf(alignStart(initialNowMinute))
    }
    var todayEndMinute by remember {
        mutableStateOf(
            (alignStart(initialNowMinute) + 4 * 60)
                .coerceAtMost(SeatRules.DEFAULT_CLOSE_MINUTE)
                .coerceAtLeast(alignStart(initialNowMinute) + SeatRules.SLOT_MINUTES),
        )
    }
    var todayAreaIds by remember { mutableStateOf(SeatAreas.ALL.map { it.id }.toSet()) }
    var todayOutcome by remember { mutableStateOf<SeatTodayQueryOutcome?>(null) }
    var todayLoading by remember { mutableStateOf(false) }
    var selectedResult by remember { mutableStateOf<TodaySeatCandidate?>(null) }
    var submitting by remember { mutableStateOf(false) }
    var lastSubmitMessage by remember { mutableStateOf<String?>(null) }

    // 明天预约状态
    var pendingEnableConfirm by remember { mutableStateOf(false) }
    var reservationOutcome by remember { mutableStateOf<SeatReservationQueryOutcome?>(null) }
    var reservationLoading by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        when (val result = desk.loadPreferences()) {
            is SeatPreferencesLoad.Loaded -> {
                enabled = result.preferences.enabled
                candidates = result.preferences.resolvedCandidates()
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
        onDispose {
            SeatRuntime.syncAttendanceSchedule(context.applicationContext)
            onBookingsChanged()
        }
    }

    LaunchedEffect(sessionTick) {
        val check = desk.checkSession()
        session = check
        onSessionChanged(check.state)
    }

    fun persist(
        nextEnabled: Boolean = enabled,
        nextCandidates: List<SeatKey> = candidates,
        nextPeriod: StudyPeriod = period,
        syncSchedule: Boolean = false,
    ) {
        if (corrupt != null) return
        val prefs = SeatPreferences(
            enabled = nextEnabled,
            room = nextCandidates.firstOrNull()?.area?.room ?: SeatRooms.NAN_GUAN_2F_B,
            candidateSeats = emptyList(),
            studyPeriod = nextPeriod,
            candidates = nextCandidates,
        )
        scope.launch {
            when (val result = desk.savePreferences(prefs)) {
                SeatPreferencesSaveResult.Saved -> {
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

    fun resetCorruptPreferences() {
        scope.launch {
            desk.resetPreferences()
            corrupt = null
            enabled = false
            candidates = emptyList()
            period = StudyPeriod.DEFAULT
            notice = "已重置座位偏好。"
            persist(nextEnabled = false, nextCandidates = emptyList(), nextPeriod = StudyPeriod.DEFAULT, syncSchedule = true)
            todayResult = desk.loadTodayResult()
            attendanceStatus = desk.loadAttendanceStatus()
        }
    }

    fun runTodayQuery() {
        if (todayLoading) return
        todayLoading = true
        selectedResult = null
        scope.launch {
            val now = LocalDateTime.now()
            val currentMinute = now.hour * 60 + now.minute
            val start = if (useNow) todayStartMinute else todayStartMinute
            val request = TodayQueryRequest(
                date = now.toLocalDate(),
                endMinute = todayEndMinute,
                startMinute = start,
                areaIds = todayAreaIds.toList(),
                nowMinute = if (useNow) currentMinute else null,
            )
            val outcome = desk.queryToday(request)
            todayOutcome = outcome
            if (outcome is SeatTodayQueryOutcome.SessionRequired) {
                session = SeatSessionCheck(outcome.state, outcome.detail)
                onSessionChanged(outcome.state)
            }
            todayLoading = false
        }
    }

    fun runReservationPreview() {
        if (reservationLoading) return
        if (candidates.isEmpty()) {
            notice = "请先在明天预约模式下放大地图，点座位加入全局候选项。"
            return
        }
        reservationLoading = true
        scope.launch {
            val date = SeatRules.nextOpeningTargetDate(LocalDateTime.now())
            val outcome = desk.planReservation(date, period, candidates)
            reservationOutcome = outcome
            if (outcome is SeatReservationQueryOutcome.SessionRequired) {
                session = SeatSessionCheck(outcome.state, outcome.detail)
                onSessionChanged(outcome.state)
            }
            reservationLoading = false
        }
    }

    fun selectCandidate(key: SeatKey) {
        val area = SeatAreas.byRoomIdOrNull(key.roomId) ?: return
        activeFloor = area.floor
        activeAreaId = area.id
        lastAreaByFloor[area.floor] = area.id
        focusedKey = key
        focusTick++
    }

    val activeArea: SeatArea = SeatAreas.byIdOrNull(activeAreaId) ?: SeatAreas.ALL.last()
    val todayResultValue = (todayOutcome as? SeatTodayQueryOutcome.Evaluated)?.result
    val todayKinds = remember(todayResultValue) {
        todayResultValue?.all?.associate { it.key to it.kind } ?: emptyMap()
    }
    val preferredRanks = remember(candidates) {
        candidates.mapIndexed { index, key -> key to index + 1 }.toMap()
    }
    val mapHeightPx = with(LocalDensity.current) { mapHeight.toPx() }
    val dragThreshold = with(LocalDensity.current) { 34.dp.toPx() }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(mapHeight)
            .background(AppColors.Card)
            .clip(RoundedCornerShape(20.dp))
            .border(1.dp, AppColors.Line, RoundedCornerShape(20.dp)),
    ) {
        SeatMapView(
            area = activeArea,
            mode = if (mode == SeatMode.TODAY) SeatMapMode.TODAY else SeatMapMode.TOMORROW,
            preferredRanks = preferredRanks,
            todayKinds = todayKinds,
            focusedKey = focusedKey,
            focusTick = focusTick,
            onSeatTap = { key ->
                if (mode == SeatMode.TODAY) {
                    focusedKey = key
                    focusTick++
                    val result = todayResultValue
                    val hit = result?.all?.firstOrNull { it.key == key }
                    if (hit != null) {
                        selectedResult = hit
                        drawerExpanded = true
                    }
                } else {
                    val next = if (key in candidates) candidates - key else candidates + key
                    candidates = next
                    focusedKey = key
                    focusTick++
                    persist(nextCandidates = next)
                    notice = if (key in next) "已加入 ${key.display}" else "已移除 ${key.display}"
                }
            },
            modifier = Modifier.fillMaxWidth().height(mapHeight),
            topInset = 286.dp,
            bottomInset = 118.dp,
        )

        // 顶部浮层：模式 / 楼层区域 / 搜索 / 条件 / 登录
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(AppColors.Card.copy(alpha = 0.94f))
                        .border(1.dp, AppColors.Line, RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(Modifier.fillMaxWidth()) {
                        SeatMode.entries.forEach { item ->
                            val selected = item == mode
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) AppColors.Primary else Color.Transparent)
                                    .clickable {
                                        mode = item
                                        selectedResult = null
                                        focusedKey = null
                                        reservationOutcome = null
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    item.label,
                                    color = if (selected) AppColors.OnPrimary else AppColors.Ink2,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.width(6.dp))
                val sessionState = session?.state
                val chipText = when (sessionState) {
                    SeatSessionState.CONNECTED -> "已登录"
                    SeatSessionState.EXPIRED -> "重新登录"
                    SeatSessionState.CHECK_FAILED -> "检查登录"
                    else -> "登录超星"
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (sessionState == SeatSessionState.CONNECTED) AppColors.OkBg else AppColors.WarnBg,
                        )
                        .border(
                            1.dp,
                            if (sessionState == SeatSessionState.CONNECTED) AppColors.OkInk else AppColors.WarnInk,
                            RoundedCornerShape(10.dp),
                        )
                        .clickable {
                            if (sessionState == SeatSessionState.CONNECTED) {
                                sessionTick++
                            } else {
                                openLogin()
                            }
                        }
                        .padding(horizontal = 8.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        chipText,
                        color = if (sessionState == SeatSessionState.CONNECTED) AppColors.OkInk else AppColors.WarnInk,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            // 楼层与区域切换
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(AppColors.Card.copy(alpha = 0.94f))
                        .border(1.dp, AppColors.Line, RoundedCornerShape(10.dp)),
                ) {
                    listOf("1F", "2F").forEach { floor ->
                        val selected = activeFloor == floor
                        val count = SeatAreas.areasOnFloor(floor).size
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) AppColors.Primary else Color.Transparent)
                                .clickable {
                                    if (activeFloor != floor) {
                                        activeFloor = floor
                                        val target = lastAreaByFloor[floor]
                                            ?: SeatAreas.areasOnFloor(floor).first().id
                                        activeAreaId = target
                                        focusedKey = null
                                        selectedResult = null
                                    }
                                }
                                .padding(horizontal = 9.dp, vertical = 8.dp),
                        ) {
                            Text(
                                "$floor $count",
                                color = if (selected) AppColors.OnPrimary else AppColors.Ink2,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
                Spacer(Modifier.width(6.dp))
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SeatAreas.areasOnFloor(activeFloor).forEach { area ->
                        val selected = area.id == activeAreaId
                        val saved = if (mode == SeatMode.TOMORROW) candidates.count { it.roomId == area.roomId } else 0
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) AppColors.PrimarySoft else AppColors.Card.copy(alpha = 0.94f))
                                .border(
                                    1.dp,
                                    if (selected) AppColors.Primary else AppColors.Line,
                                    RoundedCornerShape(10.dp),
                                )
                                .clickable {
                                    activeAreaId = area.id
                                    focusedKey = null
                                    selectedResult = null
                                }
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier
                                    .size(6.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (selected) AppColors.Primary else AppColors.Ok),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                area.shortName,
                                color = if (selected) AppColors.PrimaryInk else AppColors.Ink,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (saved > 0) "${area.capacity}·$saved" else area.capacity.toString(),
                                color = if (selected) AppColors.PrimaryInk else AppColors.Ink3,
                                fontSize = 10.5.sp,
                            )
                        }
                    }
                }
            }

            // 搜索定位
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(AppColors.Card.copy(alpha = 0.94f))
                    .border(1.dp, AppColors.Line, RoundedCornerShape(10.dp))
                    .padding(start = 10.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            ) {
                OutlinedTextField(
                    value = searchText,
                    onValueChange = { value ->
                        searchText = value.filter { it.isDigit() }.take(3)
                    },
                    singleLine = true,
                    placeholder = { Text("输入座号定位，如 399", fontSize = 12.sp, color = AppColors.Ink4) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = {
                    val normalized = SeatNumbers.normalizeForOrNull(activeArea, searchText)
                    if (normalized == null) {
                        notice = "该区域座位号在 001–${activeArea.capacity.toString().padStart(3, '0')} 之间"
                    } else {
                        val key = SeatKey(activeArea.roomId, normalized)
                        focusedKey = key
                        focusTick++
                        searchText = ""
                    }
                }) { Text("定位", fontWeight = FontWeight.Medium) }
            }

            // 条件栏
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(AppColors.Card.copy(alpha = 0.95f))
                    .border(1.dp, AppColors.Line, RoundedCornerShape(12.dp))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (mode == SeatMode.TODAY) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val nowLabel = SeatRules.formatMinute(alignStart(initialNowMinute))
                        ToggleChip(text = "现在 $nowLabel", active = useNow) { useNow = true }
                        Spacer(Modifier.width(4.dp))
                        TimeStepper(
                            value = if (useNow) nowLabel else SeatRules.formatMinute(todayStartMinute),
                            decreaseLabel = "开始时间提前 30 分钟",
                            increaseLabel = "开始时间推后 30 分钟",
                            canDecrease = !useNow && todayStartMinute - SeatRules.SLOT_MINUTES >= SeatRules.DEFAULT_OPEN_MINUTE,
                            canIncrease = !useNow && todayStartMinute + SeatRules.SLOT_MINUTES < todayEndMinute,
                            onDecrease = {
                                useNow = false
                                todayStartMinute = (todayStartMinute - SeatRules.SLOT_MINUTES)
                                    .coerceAtLeast(SeatRules.DEFAULT_OPEN_MINUTE)
                            },
                            onIncrease = {
                                useNow = false
                                todayStartMinute = (todayStartMinute + SeatRules.SLOT_MINUTES)
                                    .coerceAtMost(todayEndMinute - SeatRules.SLOT_MINUTES)
                            },
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("至", color = AppColors.Ink3, fontSize = 12.sp)
                        TimeStepper(
                            value = SeatRules.formatMinute(todayEndMinute),
                            decreaseLabel = "结束时间提前 30 分钟",
                            increaseLabel = "结束时间推后 30 分钟",
                            canDecrease = todayEndMinute - SeatRules.SLOT_MINUTES > todayStartMinute,
                            canIncrease = todayEndMinute + SeatRules.SLOT_MINUTES <= SeatRules.DEFAULT_CLOSE_MINUTE,
                            onDecrease = {
                                todayEndMinute = (todayEndMinute - SeatRules.SLOT_MINUTES)
                                    .coerceAtLeast(todayStartMinute + SeatRules.SLOT_MINUTES)
                            },
                            onIncrease = {
                                todayEndMinute = (todayEndMinute + SeatRules.SLOT_MINUTES)
                                    .coerceAtMost(SeatRules.DEFAULT_CLOSE_MINUTE)
                            },
                        )
                        Spacer(Modifier.weight(1f))
                        ToggleChip(
                            text = if (todayLoading) "查询中…" else "查空座",
                            active = true,
                            onClick = { runTodayQuery() },
                        )
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val allSelected = todayAreaIds.size == SeatAreas.ALL.size
                        ToggleChip(text = "全五区", active = allSelected) {
                            todayAreaIds = SeatAreas.ALL.map { it.id }.toSet()
                        }
                        SeatAreas.ALL.forEach { area ->
                            val selected = area.id in todayAreaIds
                            ToggleChip(text = area.shortName, active = selected) {
                                todayAreaIds = if (allSelected) {
                                    setOf(area.id)
                                } else if (selected) {
                                    if (todayAreaIds.size > 1) todayAreaIds - area.id else todayAreaIds
                                } else {
                                    todayAreaIds + area.id
                                }
                            }
                        }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val targetDate = SeatRules.nextOpeningTargetDate(LocalDateTime.now())
                        Text(
                            "目标日 ${targetDate.monthValue} 月 ${targetDate.dayOfMonth} 日",
                            color = AppColors.Ink2,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.weight(1f))
                        ToggleChip(
                            text = if (reservationLoading) "预览中…" else "预览方案",
                            active = true,
                            onClick = { runReservationPreview() },
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("时段", color = AppColors.Ink3, fontSize = 12.sp)
                        TimeStepper(
                            value = period.startText,
                            decreaseLabel = "开始时间提前 30 分钟",
                            increaseLabel = "开始时间推后 30 分钟",
                            canDecrease = period.startMinute - SeatRules.SLOT_MINUTES >= 0,
                            canIncrease = period.startMinute + SeatRules.SLOT_MINUTES < period.endMinute,
                            onDecrease = {
                                StudyPeriod.ofOrNull(period.startMinute - SeatRules.SLOT_MINUTES, period.endMinute)
                                    ?.let { period = it; persist(nextPeriod = it) }
                            },
                            onIncrease = {
                                StudyPeriod.ofOrNull(period.startMinute + SeatRules.SLOT_MINUTES, period.endMinute)
                                    ?.let { period = it; persist(nextPeriod = it) }
                            },
                        )
                        Text("–", color = AppColors.Ink3, fontSize = 12.sp)
                        TimeStepper(
                            value = period.endText,
                            decreaseLabel = "结束时间提前 30 分钟",
                            increaseLabel = "结束时间推后 30 分钟",
                            canDecrease = period.endMinute - SeatRules.SLOT_MINUTES > period.startMinute,
                            canIncrease = period.endMinute + SeatRules.SLOT_MINUTES <= SeatRules.MINUTES_PER_DAY,
                            onDecrease = {
                                StudyPeriod.ofOrNull(period.startMinute, period.endMinute - SeatRules.SLOT_MINUTES)
                                    ?.let { period = it; persist(nextPeriod = it) }
                            },
                            onIncrease = {
                                StudyPeriod.ofOrNull(period.startMinute, period.endMinute + SeatRules.SLOT_MINUTES)
                                    ?.let { period = it; persist(nextPeriod = it) }
                            },
                        )
                    }
                }
            }
        }

        // 底部抽屉
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(if (drawerExpanded) (mapHeight * 0.46f) else 112.dp)
                .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
                .background(AppColors.Card.copy(alpha = 0.97f))
                .border(1.dp, AppColors.Line, RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { drawerExpanded = !drawerExpanded }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val title = when (mode) {
                    SeatMode.TODAY -> {
                        val r = todayResultValue
                        if (r == null) "今天找座" else "今天结果 · 全程 ${r.full.size} · 连续 ${r.partial.size} · 稍后 ${r.later.size}"
                    }
                    SeatMode.TOMORROW -> "全局候选 · ${activeArea.shortName}"
                }
                Text(
                    title,
                    color = AppColors.Ink,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (mode == SeatMode.TOMORROW) {
                    Text(
                        "已选 ${candidates.size}",
                        color = AppColors.PrimaryInk,
                        fontSize = 11.5.sp,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                }
                Text(
                    if (drawerExpanded) "收起" else if (mode == SeatMode.TODAY) "展开结果" else "展开排序",
                    color = AppColors.Ink3,
                    fontSize = 11.5.sp,
                )
            }
            if (!drawerExpanded) {
                Text(
                    text = when (mode) {
                        SeatMode.TODAY -> todayResultValue?.let { r ->
                            when {
                                r.nowNotBookableReason != null -> r.nowNotBookableReason
                                r.unknownAreas.isNotEmpty() -> "有 ${r.unknownAreas.size} 个区域状态未知，未计入空位"
                                r.remainingQuota == 0 -> "今日可预约额度已满（已有 ${r.existingReservedCount} 笔）"
                                else -> "点结果可定位地图；用户确认后才预约（剩余额度 ${r.remainingQuota} 笔）"
                            }
                        } ?: "选好起止和区域后点「查空座」；实时整房查询，不下单"
                        SeatMode.TOMORROW -> "放大后点座位加入或移出全局候选；与其它分区同号不串区（偏好≠实时余座）"
                    },
                    color = AppColors.Ink3,
                    fontSize = 11.5.sp,
                    maxLines = 2,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp),
                ) {
                    if (mode == SeatMode.TODAY) {
                        TodayDrawerContent(
                            outcome = todayOutcome,
                            loading = todayLoading,
                            focusedResult = selectedResult,
                            submitting = submitting,
                            onSubmit = { candidate ->
                                val result = todayResultValue
                                if (result == null || submitting) return@TodayDrawerContent
                                if (candidate.segments.isEmpty()) {
                                    notice = "可预约笔数不足，无法提交这一段"
                                    return@TodayDrawerContent
                                }
                                val plan = DayPlan(
                                    date = result.date,
                                    room = candidate.key.area.room,
                                    seat = candidate.key.seatNum,
                                    studyPeriod = result.window,
                                    segments = candidate.segments,
                                    uncovered = candidate.uncovered,
                                )
                                submitting = true
                                scope.launch {
                                    val outcome = desk.submitConfirmedPlan(plan, LocalDateTime.now())
                                    lastSubmitMessage = describeBookingOutcome(outcome)
                                    notice = lastSubmitMessage
                                    submitting = false
                                    selectedResult = null
                                    todayResult = desk.loadTodayResult()
                                    attendanceStatus = desk.loadAttendanceStatus()
                                    onBookingsChanged()
                                }
                            },
                            onCancel = { selectedResult = null },
                            onLocate = { candidate -> selectCandidate(candidate.key) },
                        )
                    } else {
                        TomorrowDrawerContent(
                            candidates = candidates,
                            outcome = reservationOutcome,
                            dragThresholdPx = dragThreshold,
                            onMove = { from, to ->
                                if (from in candidates.indices && to in candidates.indices && from != to) {
                                    val next = candidates.toMutableList()
                                    val moved = next.removeAt(from)
                                    next.add(to, moved)
                                    candidates = next
                                    persist(nextCandidates = next)
                                }
                            },
                            onRemove = { key ->
                                val next = candidates - key
                                candidates = next
                                persist(nextCandidates = next)
                            },
                            onLocate = { key ->
                                selectCandidate(key)
                            },
                            onSave = { persist(nextCandidates = candidates) },
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }
        }
    }

    // 下方设置与结果区（可滚动）
    Column(Modifier.fillMaxWidth()) {
        if (notice != null) {
            Text(
                notice ?: "",
                color = AppColors.Ink2,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
            )
        }

        SubSection("超星登录")
        SubCard {
            SeatSessionRow(session = session, checking = loaded && session == null)
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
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
        SubNote("超星登录独立于教务登录，只用于图书馆座位；账号管理放「我的」，退出只清超星。")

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
            SubSection("明天预约自动提交")
            SubCard {
                SubSwitchRow(
                    title = "每天 18:00 自动预约次日",
                    subtitle = if (enabled) {
                        "按最新已保存的全局候选与时段查询次日；只订一个座位，不自动换座。"
                    } else {
                        "默认关闭。开启前会先显示目标日、候选、时段与下次执行时间。"
                    },
                    checked = enabled,
                    onChange = { value ->
                        if (value) {
                            if (candidates.isEmpty()) {
                                notice = "请先在明天预约模式下放大地图，点座位加入全局候选中。"
                            } else {
                                pendingEnableConfirm = true
                            }
                        } else {
                            pendingEnableConfirm = false
                            persist(nextEnabled = false, syncSchedule = true)
                        }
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
            if (pendingEnableConfirm) {
                val target = SeatRules.nextOpeningTargetDate(LocalDateTime.now())
                SubCard {
                    SubRow(
                        title = "确认开启自动预约",
                        subtitle = "目标日 ${target.monthValue} 月 ${target.dayOfMonth} 日 · 时段 ${period.startText}–${period.endText}",
                    )
                    SubRow(
                        title = "候选顺位（${candidates.size} 个）",
                        subtitle = candidates.joinToString(" → ") { it.display }.ifBlank { "还没有候选座位" },
                        divider = true,
                    )
                    SubRow(
                        title = "下次执行",
                        subtitle = desk.nextOpeningHint(),
                        divider = true,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextButton(onClick = {
                            pendingEnableConfirm = false
                            enabled = true
                            persist(nextEnabled = true, nextCandidates = candidates, nextPeriod = period, syncSchedule = true)
                            notice = "自动预约已开启：" + desk.nextOpeningHint()
                        }) { Text("确认开启") }
                        TextButton(onClick = { pendingEnableConfirm = false }) { Text("取消") }
                    }
                }
            }
            SubNote(desk.nextOpeningHint() + (if (enabled) "；已按当前设置排程。" else "。"))

            SubSection("最近一次预约结果")
            SeatTodayResultCard(result = todayResult, attendanceStatus = attendanceStatus)
        }
        if (notice != null) SubNote(notice ?: "")
        SubNote("今天找座与明天预约共用规则：同座每段最多 6 小时、最多 4 笔（含已有），提交前复查冲突；结果不明不重提。")
        SubGap()
    }
}

@Composable
private fun ToggleChip(text: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (active) AppColors.Primary else AppColors.Raised)
            .border(1.dp, if (active) AppColors.Primary else AppColors.Line, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (active) AppColors.OnPrimary else AppColors.Ink2,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun TodayDrawerContent(
    outcome: SeatTodayQueryOutcome?,
    loading: Boolean,
    focusedResult: TodaySeatCandidate?,
    submitting: Boolean,
    onSubmit: (TodaySeatCandidate) -> Unit,
    onCancel: () -> Unit,
    onLocate: (TodaySeatCandidate) -> Unit,
) {
    if (focusedResult != null) {
        val result = (outcome as? SeatTodayQueryOutcome.Evaluated)?.result
        SubCard {
            SubRow(
                title = "确认预约 · ${focusedResult.key.display}",
                subtitle = "${focusedResult.timeRangeText} · ${focusedResult.durationMinutes / 60} 小时 ${focusedResult.durationMinutes % 60} 分钟" +
                    if (focusedResult.kind == TodayCandidateKind.LATER) "（稍后空闲，断档不拼接）" else "",
            )
            focusedResult.segments.forEachIndexed { index, segment ->
                SubRow(
                    title = "第 ${index + 1} 段 · ${segment.timeRangeText}",
                    subtitle = "${segment.durationHoursText} · ${segment.room.name} ${segment.seat} 号",
                    divider = true,
                )
            }
            if (focusedResult.uncovered.isNotEmpty()) {
                focusedResult.uncovered.take(4).forEach { gap ->
                    SubRow(
                        title = "未覆盖 ${gap.timeRangeText}",
                        subtitle = gap.reason.label,
                        subtitleColor = AppColors.WarnInk,
                        divider = true,
                    )
                }
            }
            val quotaText = result?.let {
                "已用 ${it.existingReservedCount} 笔，剩余 ${it.remainingQuota} 笔；提交前会复查座位、时段与冲突。"
            } ?: "提交前会复查座位、时段与冲突。"
            SubRow(title = "额度与复查", subtitle = quotaText, divider = true)
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    enabled = !submitting && focusedResult.segments.isNotEmpty(),
                    onClick = { onSubmit(focusedResult) },
                ) { Text(if (submitting) "正在提交…" else "确认预约") }
                TextButton(enabled = !submitting, onClick = onCancel) { Text("取消") }
            }
        }
    }
    when (outcome) {
        null -> Text(
            "点「查空座」后在这里看结果；查看结果、切区、选座都不会下单。",
            color = AppColors.Ink3,
            fontSize = 12.sp,
            modifier = Modifier.padding(8.dp),
        )
        is SeatTodayQueryOutcome.SessionRequired -> ErrorCard(
            title = if (outcome.state == SeatSessionState.EXPIRED) "超星登录已过期" else "还没有登录超星",
            message = (outcome.detail ?: "请先完成学校统一认证") + "。点顶部登录入口处理。",
        )
        is SeatTodayQueryOutcome.CorruptPreferences -> ErrorCard("偏好文件损坏", outcome.reason)
        is SeatTodayQueryOutcome.Failed -> ErrorCard("查询失败", outcome.message)
        is SeatTodayQueryOutcome.Evaluated -> {
            val result = outcome.result
            val nowReason = result.nowNotBookableReason
            if (nowReason != null) {
                ErrorCard("当前半小时不可预约", nowReason, AppColors.WarnInk)
            }
            if (result.unknownAreas.isNotEmpty()) {
                SubRow(
                    title = "未查到的区域（状态未知，不计入空位）",
                    subtitle = result.unknownAreas.joinToString("、") {
                        (SeatAreas.byIdOrNull(it.areaId)?.shortName ?: it.areaId) +
                            "（${it.reason.label}${it.detail?.let { d -> "：$d" } ?: ""}）"
                    },
                    subtitleColor = AppColors.WarnInk,
                )
            }
            val quotaText = buildString {
                append("已用 ${result.existingReservedCount} 笔，剩余 ${result.remainingQuota} 笔；")
                append("窗口 ${result.window.startText}–${result.window.endText}")
                if (result.remainingQuota == 0) append("；额度不足，当天不能再预约")
            }
            Text(quotaText, color = AppColors.Ink3, fontSize = 11.5.sp, modifier = Modifier.padding(6.dp))
            if (result.full.isEmpty() && result.partial.isEmpty() && result.later.isEmpty() && result.unknownAreas.isEmpty()) {
                Text("该时段没有可用座位。", color = AppColors.Ink3, fontSize = 12.sp, modifier = Modifier.padding(8.dp))
            }
            TodayGroup("同座全程", result.full, onLocate, focusedResult)
            TodayGroup("从起点连续可坐", result.partial, onLocate, focusedResult)
            TodayGroup("稍后空闲 · 另列（断档不拼接）", result.later, onLocate, focusedResult)
        }
    }
}

@Composable
private fun TodayGroup(
    title: String,
    list: List<TodaySeatCandidate>,
    onLocate: (TodaySeatCandidate) -> Unit,
    focused: TodaySeatCandidate?,
) {
    if (list.isEmpty()) return
    Text(
        "$title · ${list.size}",
        color = AppColors.Ink3,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 4.dp),
    )
    list.take(30).forEach { candidate ->
        val selected = focused == candidate
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(if (selected) AppColors.PrimarySoft else Color.Transparent)
                .clickable { onLocate(candidate) }
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(
                        when (candidate.kind) {
                            TodayCandidateKind.FULL -> AppColors.Ok
                            TodayCandidateKind.PARTIAL -> AppColors.Warn
                            TodayCandidateKind.LATER -> AppColors.Ink4
                        },
                    ),
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    candidate.key.display,
                    color = AppColors.Ink,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    "${candidate.timeRangeText} · ${candidate.durationMinutes / 60}小时${candidate.durationMinutes % 60}分" +
                        (if (candidate.segments.size > 1) " · ${candidate.segments.size} 段同座" else "") +
                        (if (candidate.favorite) " · 已收藏" else "") +
                        (if (candidate.quotaLimited) " · 额度不足" else ""),
                    color = AppColors.Ink3,
                    fontSize = 11.sp,
                )
            }
            Text("定位", color = AppColors.PrimaryInk, fontSize = 11.5.sp)
        }
    }
    if (list.size > 30) {
        Text(
            "还有 ${list.size - 30} 个结果，缩小区域或缩短时段可看更多。",
            color = AppColors.Ink4,
            fontSize = 11.sp,
            modifier = Modifier.padding(8.dp),
        )
    }
}

@Composable
private fun TomorrowDrawerContent(
    candidates: List<SeatKey>,
    outcome: SeatReservationQueryOutcome?,
    dragThresholdPx: Float,
    onMove: (Int, Int) -> Unit,
    onRemove: (SeatKey) -> Unit,
    onLocate: (SeatKey) -> Unit,
    onSave: () -> Unit,
) {
    when (outcome) {
        null -> Unit
        is SeatReservationQueryOutcome.Planned -> SubCard {
            SubRow(
                title = "方案预览 · ${outcome.chosen.display}",
                subtitle = "窗口 ${outcome.plan.studyPeriod.startText}–${outcome.plan.studyPeriod.endText} · " +
                    (if (outcome.fullCover) "同座覆盖全程" else "最长连续 ${outcome.runStartMinute.let(SeatRules::formatMinute)}–${SeatRules.formatMinute(outcome.runEndMinute)}") +
                    " · 剩余额度 ${outcome.remainingQuota} 笔",
                subtitleColor = if (outcome.fullCover) AppColors.OkInk else AppColors.WarnInk,
            )
            outcome.plan.segments.forEachIndexed { index, segment ->
                SubRow(
                    title = "第 ${index + 1} 段 · ${segment.room.name} ${segment.seat} 号",
                    subtitle = "${segment.timeRangeText} · ${segment.durationHoursText}",
                    divider = true,
                )
            }
            outcome.plan.uncovered.take(4).forEach { gap ->
                SubRow(
                    title = "未覆盖 ${gap.timeRangeText}",
                    subtitle = gap.reason.label,
                    subtitleColor = AppColors.WarnInk,
                    divider = true,
                )
            }
            if (outcome.unknownAreas.isNotEmpty()) {
                SubRow(
                    title = "未查到区域（未知不计空位）",
                    subtitle = outcome.unknownAreas.joinToString("、") {
                        (SeatAreas.byIdOrNull(it.areaId)?.shortName ?: it.areaId) + "（${it.reason.label}）"
                    },
                    subtitleColor = AppColors.WarnInk,
                    divider = true,
                )
            }
            SubRow(title = "只预览，不下单", subtitle = "自动开关开启后由 18:00 按最新保存的计划执行；今天找座也可由你确认后提交。")
        }
        is SeatReservationQueryOutcome.NoUsableSeat -> SubCard {
            SubRow(
                title = "候选座位在该时段不可用",
                subtitle = outcome.reason.message + if (outcome.unknownAreas.isNotEmpty()) "（有未查到区域）" else "",
                subtitleColor = AppColors.WarnInk,
            )
        }
        is SeatReservationQueryOutcome.Invalid -> SubCard {
            SubRow(
                title = "候选需要调整",
                subtitle = outcome.errors.joinToString("；") { it.message },
                subtitleColor = AppColors.BadInk,
            )
        }
        is SeatReservationQueryOutcome.SessionRequired -> SubCard {
            SubRow(title = "需要登录超星", subtitle = outcome.detail ?: "请先完成学校统一认证")
        }
        is SeatReservationQueryOutcome.QueryFailed -> SubCard {
            SubRow(title = "查询失败", subtitle = outcome.message, subtitleColor = AppColors.BadInk)
        }
    }

    if (candidates.isEmpty()) {
        Text(
            "还没有全局候选。放大当前区域后点座位即可加入；可跨区增删、拖动排序，切区与重启不改变顺位。",
            color = AppColors.Ink3,
            fontSize = 12.sp,
            modifier = Modifier.padding(10.dp),
        )
    } else {
        Text(
            "全局顺位（跨区共享；拖动左侧手柄或用 ↑ ↓ 排序）",
            color = AppColors.Ink3,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = 4.dp),
        )
        candidates.forEachIndexed { index, key ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(AppColors.Raised.copy(alpha = 0.5f))
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(AppColors.Card)
                        .border(1.dp, AppColors.Line, RoundedCornerShape(8.dp))
                        .pointerInput(candidates.size, index, dragThresholdPx) {
                            detectDragGesturesAfterLongPress(
                                onDrag = { change, drag ->
                                    change.consume()
                                    if (drag.y > dragThresholdPx && index < candidates.lastIndex) {
                                        onMove(index, index + 1)
                                    } else if (drag.y < -dragThresholdPx && index > 0) {
                                        onMove(index, index - 1)
                                    }
                                },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("≡", color = AppColors.Ink3, fontSize = 15.sp)
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    "${index + 1}",
                    color = AppColors.PrimaryInk,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.width(22.dp),
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onLocate(key) }
                        .padding(vertical = 3.dp),
                ) {
                    Text(key.display, color = AppColors.Ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text("定位并查看地图顺位", color = AppColors.Ink4, fontSize = 10.5.sp)
                }
                TextButton(
                    enabled = index > 0,
                    onClick = { onMove(index, index - 1) },
                ) { Text("↑") }
                TextButton(
                    enabled = index < candidates.lastIndex,
                    onClick = { onMove(index, index + 1) },
                ) { Text("↓") }
                TextButton(onClick = { onRemove(key) }) { Text("删") }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SubButton(text = "保存全局顺位", primary = true, modifier = Modifier.weight(1f), onClick = onSave)
        }
    }
}

private fun alignStart(nowMinute: Int): Int {
    val minute = nowMinute.coerceIn(0, SeatRules.MINUTES_PER_DAY - 1)
    val floor = (minute / SeatRules.SLOT_MINUTES) * SeatRules.SLOT_MINUTES
    val ceil = if (minute == floor) floor else floor + SeatRules.SLOT_MINUTES
    return ceil.coerceIn(SeatRules.DEFAULT_OPEN_MINUTE, SeatRules.DEFAULT_CLOSE_MINUTE - SeatRules.SLOT_MINUTES)
}

private fun describeBookingOutcome(outcome: BookingRunOutcome): String = when (outcome) {
    BookingRunOutcome.AlreadyRunning -> "已有预约提交正在进行，本次未重复提交。"
    is BookingRunOutcome.Planned -> {
        val reserved = outcome.plan.segments.count { it.status == SegmentStatus.RESERVED }
        val pending = outcome.plan.segments.count { it.status == SegmentStatus.RESERVED_UNVERIFIED }
        when {
            reserved == outcome.plan.segments.size && outcome.plan.uncovered.isEmpty() ->
                "预约成功：${outcome.plan.room.name} ${outcome.plan.seat} 号共 ${reserved} 段。"
            pending > 0 -> "已提交 ${reserved + pending} 段：其中 $reserved 段已确认、$pending 段待核验；不会重复提交。"
            reserved > 0 -> "部分成功：已保留 $reserved 段，其余时段未覆盖（未显示全程成功）。"
            else -> "没有预约成功，请稍后重新查询。"
        }
    }
    is BookingRunOutcome.Disabled -> "自动预约未开启。"
    is BookingRunOutcome.NoSeat -> "没有可用座位：${outcome.reason.message}"
    is BookingRunOutcome.NeedsHuman -> "需要处理：${outcome.reason}"
    is BookingRunOutcome.QueryFailed -> "查询或复查失败：${outcome.message}"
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
            "可以查看余座、找座与预览方案；正式提交前仍需你确认或按计划执行。",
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
    SubRow(title = title, subtitle = subtitle, subtitleColor = tone) {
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
        Text(value, color = AppColors.Ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        TextButton(
            enabled = canIncrease,
            onClick = onIncrease,
            modifier = Modifier.semantics { contentDescription = increaseLabel },
        ) { Text("+") }
    }
}

@Composable
private fun ErrorCard(
    title: String,
    message: String,
    tone: Color = AppColors.BadInk,
) {
    SubCard {
        SubRow(
            title = title,
            subtitle = message,
            subtitleColor = tone,
        ) { FailureIcon() }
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
                subtitle = "今天找座确认提交，或开启自动预约后每天 18:00 为次日预约，结果会显示在这里。",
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
                subtitle = record.seat?.let { it } ?: "没有选中座位",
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
                    SeatLedgerRunStatus.SUCCESS -> AppColors.OkInk
                    SeatLedgerRunStatus.PARTIAL -> AppColors.WarnInk
                    SeatLedgerRunStatus.FAILED,
                    SeatLedgerRunStatus.NEEDS_HUMAN,
                    -> AppColors.BadInk
                    else -> AppColors.WarnInk
                },
                divider = true,
            )
            record.segments.forEachIndexed { index, segment ->
                SubRow(
                    title = "第 ${index + 1} 段 · ${segment.timeRangeText} · ${segment.room.name} ${segment.seat} 号",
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
