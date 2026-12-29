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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import edu.swun.aci.seat.SeatDesk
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
import edu.swun.aci.seat.TodaySeatCandidate
import java.time.LocalDateTime
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    val desk = remember(context) { SeatRuntime.desk(context) }
    SeatFinderContent(desk = desk, onSessionChanged = onSessionChanged, onBookingsChanged = onBookingsChanged,
        exactAlarm = { SeatRuntime.exactAlarmGranted(context) },
        onEnter = { SeatRuntime.reconcileAttendanceOnForeground(context.applicationContext) },
        onExit = { SeatRuntime.syncAttendanceSchedule(context.applicationContext) },
        syncAuto = { SeatRuntime.syncSchedule(context.applicationContext) })
}

@Composable
internal fun SeatFinderContent(
    desk: SeatDesk,
    clock: () -> LocalDateTime = LocalDateTime::now,
    onSessionChanged: (SeatSessionState) -> Unit = {},
    onBookingsChanged: () -> Unit = {},
    exactAlarm: () -> Boolean = { true },
    onEnter: suspend () -> Unit = {},
    onExit: () -> Unit = {},
    syncAuto: suspend () -> Unit = {},
) {
    val popups = LocalPopupController.current
    val scope = rememberCoroutineScope()
    var panel by remember { mutableStateOf<FinderPanel?>(null) }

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

    var mode by remember { mutableStateOf(SeatMode.TODAY) }
    var activeAreaId by remember { mutableStateOf("south-2f-b") }
    var focusedKey by remember { mutableStateOf<SeatKey?>(null) }
    var mapExpanded by remember { mutableStateOf(false) }
    var focusTick by remember { mutableIntStateOf(0) }
    var searchText by remember { mutableStateOf("") }

    // 今天找座状态
    var liveNow by remember { mutableStateOf(clock()) }
    LaunchedEffect(Unit) {
        while (true) {
            liveNow = clock()
            kotlinx.coroutines.delay(5_000)
        }
    }
    val liveMinute = liveNow.hour * 60 + liveNow.minute
    val nowForInit = remember { liveNow }
    val initialNowMinute = remember(nowForInit) { nowForInit.hour * 60 + nowForInit.minute }
    var useNow by remember { mutableStateOf(true) }
    var todayStartMinute by remember {
        mutableStateOf(alignStart(initialNowMinute))
    }
    var autoEnd by remember { mutableStateOf(true) }
    var todayEndMinute by remember { mutableIntStateOf(FinderWindow.defaultEnd(initialNowMinute) ?: SeatRules.DEFAULT_CLOSE_MINUTE) }
    val preferenceWrites = remember { Mutex() }
    var todayAreaIds by remember { mutableStateOf(SeatAreas.ALL.map { it.id }.toSet()) }
    var todayOutcome by remember { mutableStateOf<SeatTodayQueryOutcome?>(null) }
    var todayLoading by remember { mutableStateOf(false) }
    var selectedResult by remember { mutableStateOf<TodaySeatCandidate?>(null) }
    var submitting by remember { mutableStateOf(false) }
    var lastSubmitMessage by remember { mutableStateOf<String?>(null) }
    var officialFallback by remember { mutableStateOf<OfficialSeatTarget?>(null) }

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
        exactAlarmGranted = exactAlarm()
        onEnter()
        loaded = true
    }

    DisposableEffect(Unit) {
        onDispose {
            onExit()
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
            when (val result = preferenceWrites.withLock { desk.savePreferences(prefs) }) {
                SeatPreferencesSaveResult.Saved -> {
                    if (syncSchedule) {
                        enabled = nextEnabled
                        notice = if (nextEnabled) "自动预约已开启：" + desk.nextOpeningHint() else "自动预约已关闭"
                        syncAuto()
                        exactAlarmGranted = exactAlarm()
                    }
                }
                is SeatPreferencesSaveResult.Rejected ->
                    notice = "没有保存：" + result.errors.joinToString("；") { it.message }
            }
        }
    }

    fun updateCandidateList(next: List<SeatKey>): Boolean {
        if (!loaded || corrupt != null) return false
        if (enabled && next.isEmpty()) {
            notice = "自动预约正在使用最后一个候选。请先关闭自动预约，再移除该座位。"
            return false
        }
        candidates = next
        reservationOutcome = null
        persist(nextCandidates = next)
        return true
    }

    fun openLogin() {
        val objectId = "seat.login"
        popups.show(
            FullScreenRequest(
                objectId = objectId,
                title = "连接学校图书馆",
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

    fun openOfficial(target: OfficialSeatTarget) {
        if (submitting) return
        panel = null
        mapExpanded = false
        val id = "seat.official"
        fun refreshAfterOfficial() {
            sessionTick++
            officialFallback = null
            notice = "请以学校预约记录为准，返回后重新查座。"
            scope.launch {
                todayResult = desk.loadTodayResult()
                attendanceStatus = desk.loadAttendanceStatus()
                onBookingsChanged()
            }
        }
        popups.show(FullScreenRequest(objectId = id, title = "学校官方选座",
            onClose = ::refreshAfterOfficial,
            content = { SeatOfficialBookingPage(target) {
                popups.dismiss(id)
                refreshAfterOfficial()
            } }))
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

    var queryRevision by remember { mutableIntStateOf(0) }
    val snappedNow = if (useNow) (liveMinute + SeatRules.SLOT_MINUTES - 1) / SeatRules.SLOT_MINUTES else null
    LaunchedEffect(snappedNow, autoEnd, liveNow.toLocalDate()) {
        if (useNow && autoEnd) todayEndMinute = FinderWindow.defaultEnd(liveMinute) ?: SeatRules.DEFAULT_CLOSE_MINUTE
    }
    LaunchedEffect(todayAreaIds, todayStartMinute, todayEndMinute, useNow, liveNow.toLocalDate(), snappedNow, sessionTick) {
        queryRevision++; todayLoading = false; todayOutcome = null; selectedResult = null
    }
    LaunchedEffect(candidates, period, liveNow.toLocalDate()) { reservationOutcome = null }

    fun runTodayQuery() {
        if (todayLoading) return
        todayLoading = true
        selectedResult = null
        todayOutcome = null
        notice = null
        officialFallback = null
        scope.launch {
            val now = clock()
            val currentMinute = now.hour * 60 + now.minute
            val start = if (useNow) alignStart(currentMinute) else todayStartMinute
            if (start < currentMinute || todayEndMinute <= start ||
                (useNow && FinderWindow.defaultEnd(currentMinute) == null)) {
                todayOutcome = SeatTodayQueryOutcome.Failed("当前时段已结束，请调整学习时段")
                todayLoading = false
                return@launch
            }
            val request = TodayQueryRequest(
                date = now.toLocalDate(),
                endMinute = todayEndMinute,
                startMinute = start,
                areaIds = todayAreaIds.toList(),
                nowMinute = if (useNow) currentMinute else null,
            )
            val queryId = queryRevision
            val outcome = try { desk.queryToday(request) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { SeatTodayQueryOutcome.Failed("无法取得实时状态，请重试") }
            if (queryRevision != queryId) return@launch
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
            val date = SeatRules.nextOpeningTargetDate(clock())
            val sourceCandidates = candidates
            val sourcePeriod = period
            val outcome = try { desk.planReservation(date, sourcePeriod, sourceCandidates) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { SeatReservationQueryOutcome.QueryFailed("暂时无法查询，请重试") }
            if (sourceCandidates != candidates || sourcePeriod != period || date != SeatRules.nextOpeningTargetDate(clock())) {
                reservationLoading = false; return@launch
            }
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
        activeAreaId = area.id
        focusedKey = key
        focusTick++
    }

    val activeArea = SeatAreas.byIdOrNull(activeAreaId) ?: SeatAreas.ALL.last()
    val result = (todayOutcome as? SeatTodayQueryOutcome.Evaluated)?.result
    val best = result?.let { it.full.firstOrNull() ?: it.partial.firstOrNull() }
    val presented = selectedResult ?: best
    val todayKinds = remember(result) { result?.all?.associate { it.key to it.kind }.orEmpty() }
    val preferredRanks = remember(candidates) { candidates.mapIndexed { i, key -> key to i + 1 }.toMap() }
    val dragThreshold = with(LocalDensity.current) { 34.dp.toPx() }
    val todayResultValue = result
    val validWindow = if (useNow) FinderWindow.defaultEnd(liveMinute) != null && todayEndMinute > alignStart(liveMinute)
        else todayStartMinute >= liveMinute && todayStartMinute < todayEndMinute
    val scopeLabel = if (todayAreaIds.size == SeatAreas.ALL.size) "五区" else "${todayAreaIds.size} 区"
    val targetDate = SeatRules.nextOpeningTargetDate(liveNow)
    fun locate(c: TodaySeatCandidate) {
        selectedResult = c
        selectCandidate(c.key)
        panel = null
    }
    fun changeArea(area: edu.swun.aci.seat.SeatArea) {
        activeAreaId = area.id
        focusedKey = null
        selectedResult = null
        searchText = ""
        panel = null
    }
    val mapCaption = when {
        result == null -> "灰点为座位位置 · 未查余座"
        result.unknownAreas.any { it.areaId == activeArea.id } -> "本区状态未知 · 灰点不代表已占"
        activeArea.id !in result.knownAreas -> "仅看位置 · 本次未查此区"
        else -> "绿 全程  ·  橙 连续  ·  蓝 稍后"
    }
    val sessionNeeded = todayOutcome is SeatTodayQueryOutcome.SessionRequired
    val message = when (val q = todayOutcome) {
        is SeatTodayQueryOutcome.Failed -> "查询失败，没有把未知座位算作空位"
        is SeatTodayQueryOutcome.SessionRequired -> if (q.state == SeatSessionState.EXPIRED) "超星登录已过期" else "连接学校图书馆，即可查实时余座"
        is SeatTodayQueryOutcome.CorruptPreferences -> "座位偏好需要修复"
        is SeatTodayQueryOutcome.Evaluated -> when {
            q.result.remainingQuota == 0 -> "本机记录已达 4 笔"
            q.result.knownAreas.isEmpty() && q.result.unknownAreas.isNotEmpty() -> "没有查到区域状态，不能推荐"
            q.result.nowNotBookableReason != null -> q.result.nowNotBookableReason
            q.result.later.isNotEmpty() -> "此刻无连续空座，稍后有 ${q.result.later.size} 个"
            else -> "所选时段没有连续空座"
        }
        null -> null
    }

    Column(Modifier.fillMaxSize().navigationBarsPadding().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SeatMode.entries.forEach { item ->
                FinderPill(item.label, item == mode) {
                    mode = item; selectedResult = null; focusedKey = null; notice = null; mapExpanded = false
                }
                Spacer(Modifier.width(4.dp))
            }
            Spacer(Modifier.weight(1f))
            FinderLink("更多") { panel = FinderPanel.SETTINGS }
        }
        if (mode == SeatMode.TODAY && !mapExpanded) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("从${if (useNow) "现在" else SeatRules.formatMinute(todayStartMinute)}坐到 ${SeatRules.formatMinute(todayEndMinute)}",
                    fontSize = 14.sp, fontWeight = FontWeight.Medium, color = AppColors.Ink, modifier = Modifier.weight(1f))
                FinderLink("改时段") { panel = FinderPanel.TIME }
            }
            val located = presented != null && focusedKey == presented.key
            if (presented != null && result != null && result.remainingQuota > 0) {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(AppColors.PrimarySoft)
                    .clickable { locate(presented) }.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(if (selectedResult != null && located) "已定位 · ${presented.kind.label}" else "推荐座位 · ${presented.kind.label}",
                        color = AppColors.PrimaryInk, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(presented.key.display, Modifier.weight(1f), color = AppColors.Ink,
                            fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        Text(if (located) "地图已定位" else "在图上看 ›", color = AppColors.PrimaryInk, fontSize = 12.sp)
                    }
                    Text("${presented.timeRangeText} · 连续 ${finderDuration(presented.durationMinutes)}" +
                        (if (presented.quotaLimited) " · 额度限制" else "") +
                        (if (result.unknownAreas.isNotEmpty()) " · ${result.unknownAreas.size} 区未查到" else ""),
                        color = AppColors.Ink2, fontSize = 12.sp)
                }
            } else {
                Text(if (todayLoading) "正在查${scopeLabel}实时余座…" else message ?: if (!validWindow) "当前没有可用的查询时段" else "今天坐哪儿？",
                    color = AppColors.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(if (result?.unknownAreas?.isNotEmpty() == true) "未查到的区域不计入空位" else
                    if (result == null) "不必先挑区域，先找能一直坐的座位。" else "可以改时段，或查看各区结果。",
                    color = AppColors.Ink3, fontSize = 12.sp)
            }
            if (notice != null) {
                val bookingNotice = notice == lastSubmitMessage
                val tone = when {
                    bookingNotice && notice.orEmpty().startsWith("预约失败") -> AppColors.BadInk
                    bookingNotice && notice.orEmpty().startsWith("预约成功") -> AppColors.OkInk
                    bookingNotice -> AppColors.WarnInk
                    else -> AppColors.Ink2
                }
                Row(verticalAlignment = Alignment.Top, modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    if (bookingNotice && notice.orEmpty().startsWith("预约失败")) {
                        FailureIcon()
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(notice.orEmpty(), color = tone, fontSize = 12.sp, modifier = Modifier.weight(1f))
                }
            }
            if (notice == lastSubmitMessage) officialFallback?.let { target ->
                FinderLink("在学校官方页面继续") { openOfficial(target) }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (todayOutcome != null && !sessionNeeded) {
                    FinderLink(if (result != null) "其他座位" else "查询详情") { panel = FinderPanel.RESULTS }
                    if (result != null) FinderLink("重查") { runTodayQuery() }
                }
                if (presented != null && result != null && result.remainingQuota > 0 && validWindow) {
                    FinderButton("预约此座", Modifier.weight(1f)) { selectedResult = presented; panel = FinderPanel.REVIEW }
                } else {
                    FinderButton(when {
                        todayLoading -> "查询中…"
                        sessionNeeded -> "用校园账号连接图书馆"
                        !validWindow -> "调整时段"
                        else -> "找${scopeLabel}推荐座位"
                    }, Modifier.weight(1f), !todayLoading) {
                        if (sessionNeeded) openLogin() else if (!validWindow) panel = FinderPanel.TIME else runTodayQuery()
                    }
                }
            }
            val backup = (result?.full.orEmpty() + result?.partial.orEmpty()).firstOrNull { candidate ->
                presented != null && candidate.key != presented.key && candidate.segments.isNotEmpty()
            }
            if (backup != null && presented != null && result != null && result.remainingQuota > 0 && validWindow) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable {
                    selectedResult = backup; selectCandidate(backup.key); panel = FinderPanel.REVIEW
                }.heightIn(min = 44.dp).padding(horizontal = 4.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("备用 · ${backup.key.display}" + if (backup.timeRangeText != presented.timeRangeText) "  ${backup.timeRangeText}" else "",
                        Modifier.weight(1f), fontSize = 12.sp, color = AppColors.Ink2)
                    Text("查看 ›", color = AppColors.PrimaryInk, fontSize = 12.sp)
                }
            }
        }
        if (mode == SeatMode.TOMORROW && !mapExpanded) {
            Text("候选顺位 · ${candidates.size} 席", color = AppColors.Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("${targetDate.monthValue}月${targetDate.dayOfMonth}日 ${period.startText}–${period.endText}",
                    color = AppColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                FinderLink("改时段") { panel = FinderPanel.TIME }
            }
            Text("每日 18:00 自动预约 · ${if (enabled) "已开启" else "未开启"}",
                color = if (enabled) AppColors.OkInk else AppColors.Ink2, fontSize = 12.sp)
            if (notice != null) Text(notice.orEmpty(), color = AppColors.Ink2, fontSize = 12.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                FinderLink("18:00 设置") { panel = FinderPanel.SETTINGS }
                FinderButton(if (candidates.isEmpty()) "输入座号选座" else "管理全局顺位", Modifier.weight(1f)) {
                    panel = if (candidates.isEmpty()) FinderPanel.SEARCH else FinderPanel.RANK
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable { panel = FinderPanel.AREA }
                .padding(vertical = 6.dp, horizontal = 4.dp)) {
                Text("当前地图 · ${activeArea.floor}", fontSize = 10.sp, color = AppColors.Ink3)
                Text("${activeArea.shortName}  ▾", color = AppColors.Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            FinderLink("找座号") { panel = FinderPanel.SEARCH }
            FinderLink(if (mapExpanded) "收起地图" else "展开地图") { mapExpanded = !mapExpanded }
        }
        if (!mapExpanded) Text(if (mode == SeatMode.TODAY) mapCaption else "展开地图或输入座号选座",
            color = AppColors.Ink3, fontSize = 11.sp, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
        Box(Modifier.fillMaxWidth().weight(1f, fill = mapExpanded)
            .then(if (!mapExpanded) Modifier.heightIn(max = 440.dp) else Modifier)
            .clip(RoundedCornerShape(16.dp))
            .background(AppColors.Raised).border(1.dp, AppColors.Line, RoundedCornerShape(16.dp))) {
            SeatMapView(
                area = activeArea,
                mode = if (mode == SeatMode.TODAY) SeatMapMode.TODAY else SeatMapMode.TOMORROW,
                preferredRanks = preferredRanks, todayKinds = todayKinds, focusedKey = focusedKey, focusTick = focusTick,
                todayMapCaption = mapCaption,
                onSeatTap = { key ->
                    focusedKey = key
                    if (mode == SeatMode.TODAY) {
                        val hit = result?.all?.firstOrNull { it.key == key }
                        selectedResult = hit
                        notice = if (hit == null) "${key.display} · " +
                            (if (result == null) "尚未查询实时状态" else "此时段无可推荐结果") else null
                    } else if (loaded && corrupt == null) {
                        val next = if (key in candidates) candidates - key else candidates + key
                        if (updateCandidateList(next)) notice = if (key in next) "已加入第 ${next.indexOf(key) + 1} 顺位 · ${key.display}" else "已移除 ${key.display}"
                    }
                },
                modifier = Modifier.fillMaxSize(),
                topInset = if (mapExpanded) 40.dp else 6.dp,
                bottomInset = if (mapExpanded) 50.dp else 6.dp,
                showControls = mapExpanded,
            )
        }
        Spacer(Modifier.height(7.dp))
        if (mapExpanded) {
            if (mode == SeatMode.TODAY) {
                val candidate = selectedResult
                if (candidate != null && result != null && result.remainingQuota > 0 && validWindow) {
                    Text(candidate.key.display + " · " + candidate.timeRangeText, color = AppColors.Ink, fontSize = 13.sp)
                    FinderButton("预约此座") { panel = FinderPanel.REVIEW }
                } else {
                    Text(notice ?: "点图放大，选择座位；也可收起地图找推荐。",
                        color = AppColors.Ink2, fontSize = 12.sp)
                }
            } else {
                FinderButton("查看候选顺位（${candidates.size} 席）") { panel = FinderPanel.RANK }
            }
        }
        Spacer(Modifier.height(8.dp))
    }

    val sheet = panel
    if (sheet != null) FinderSheet(sheet, onClose = { panel = null; pendingEnableConfirm = false }) {
        when (sheet) {
            FinderPanel.AREA -> {
                SubNote("这里只切换地图，不改变今天查座的范围。")
                SeatAreas.ALL.forEach { a ->
                    SubRow(title = a.shortName, subtitle = "${a.floor} · ${a.capacity} 席" +
                        if (preferredRanks.keys.any { it.roomId == a.roomId }) " · 有候选" else "", onClick = { changeArea(a) }) {
                        Text(if (a.id == activeAreaId) "当前" else "查看", color = AppColors.PrimaryInk)
                    }
                }
            }
            FinderPanel.SEARCH -> {
                var inputError by remember { mutableStateOf<String?>(null) }
                Text("${activeArea.shortName} · 001–${activeArea.capacity.toString().padStart(3,'0')}", fontSize = 13.sp, color = AppColors.Ink2)
                OutlinedTextField(value = searchText, onValueChange = { searchText = it.filter(Char::isDigit).take(3); inputError = null },
                    singleLine = true, label = { Text("座号") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth())
                inputError?.let { Text(it, color = AppColors.BadInk) }
                if (mode == SeatMode.TOMORROW) {
                    val n = SeatNumbers.normalizeForOrNull(activeArea, searchText)
                    val k = n?.let { SeatKey(activeArea.roomId, it) }
                    FinderButton(if (k in candidates) "从全局顺位移除" else "加入全局顺位", enabled = k != null && loaded && corrupt == null) {
                        if (k != null) {
                            val next = if (k in candidates) candidates - k else candidates + k
                            if (updateCandidateList(next)) {
                                selectCandidate(k)
                                notice = if (k in next) "第 ${next.indexOf(k) + 1} 顺位 · ${k.display}" else "已移除 ${k.display}"
                                panel = null
                                searchText = ""
                            } else inputError = notice
                        }
                    }
                }
                FinderButton("在地图上定位") {
                    val n = SeatNumbers.normalizeForOrNull(activeArea, searchText)
                    if (n == null) inputError = "该区没有这个座号，请重新输入"
                    else {
                        val k = SeatKey(activeArea.roomId, n); selectCandidate(k)
                        selectedResult = result?.all?.firstOrNull { it.key == k }
                        notice = "已定位 ${k.display}" + if (mode == SeatMode.TOMORROW) " · 轻点高亮座位加入或移除" else ""
                        searchText = ""; panel = null
                    }
                }
            }
            FinderPanel.TIME -> {
                if (mode == SeatMode.TODAY) {
                    Row {
                        ToggleChip("现在", useNow) { useNow = true; autoEnd = true; todayEndMinute = FinderWindow.defaultEnd(liveMinute) ?: SeatRules.DEFAULT_CLOSE_MINUTE }
                        Spacer(Modifier.width(8.dp))
                        ToggleChip("自定时段", !useNow) { useNow = false; autoEnd = false; todayStartMinute = alignStart(liveMinute) }
                    }
                    if (!useNow) FinderTime("从", todayStartMinute, SeatRules.DEFAULT_OPEN_MINUTE, todayEndMinute - 30) { todayStartMinute = it }
                    FinderTime("到", todayEndMinute, (if (useNow) alignStart(liveMinute) else todayStartMinute) + 30, SeatRules.DEFAULT_CLOSE_MINUTE) { autoEnd = false; todayEndMinute = it }
                    Text("查询范围", color = AppColors.Ink, fontWeight = FontWeight.Bold)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ToggleChip("全五区", todayAreaIds.size == SeatAreas.ALL.size) { todayAreaIds = SeatAreas.ALL.map { it.id }.toSet() }
                        SeatAreas.ALL.forEach { a ->
                            ToggleChip(a.shortName, a.id in todayAreaIds) {
                                todayAreaIds = when {
                                    todayAreaIds.size == SeatAreas.ALL.size -> setOf(a.id)
                                    a.id !in todayAreaIds -> todayAreaIds + a.id
                                    todayAreaIds.size > 1 -> todayAreaIds - a.id
                                    else -> todayAreaIds
                                }
                            }
                        }
                    }
                    if (!validWindow) SubNote("所选时间已经过去，或没有下一格开放时段。可切换到明天。")
                    FinderButton("完成") { panel = null }
                } else {
                    FinderTime("从", period.startMinute, SeatRules.DEFAULT_OPEN_MINUTE, period.endMinute - 30) {
                        StudyPeriod.ofOrNull(it, period.endMinute)?.let { p -> period = p; persist(nextPeriod = p) }
                    }
                    FinderTime("到", period.endMinute, period.startMinute + 30, SeatRules.DEFAULT_CLOSE_MINUTE) {
                        StudyPeriod.ofOrNull(period.startMinute, it)?.let { p -> period = p; persist(nextPeriod = p) }
                    }
                    FinderButton("完成") { panel = null }
                }
            }
            FinderPanel.RESULTS, FinderPanel.REVIEW -> {
                if (sheet == FinderPanel.REVIEW && selectedResult == null) {
                    SubNote("方案已失效，请返回重新查询。")
                } else {
                                            TodayDrawerContent(
                            outcome = todayOutcome,
                            loading = todayLoading,
                            focusedResult = if (sheet == FinderPanel.REVIEW) selectedResult else null,
                            submitting = submitting,
                            onSubmit = { candidate ->
                                val result = todayResultValue
                                val fresh = clock()
                                if (result == null || submitting) return@TodayDrawerContent
                                if (result.date != fresh.toLocalDate() || candidate.startMinute < fresh.hour * 60 + fresh.minute) {
                                    notice = "预约窗口已过，请重新查询"; todayOutcome = null; selectedResult = null; panel = null
                                    return@TodayDrawerContent
                                }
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
                                    val outcome = try { desk.submitConfirmedPlan(plan, clock()) }
                                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                        catch (_: Exception) { BookingRunOutcome.NeedsHuman("提交结果未核实，请先核对学校预约记录，不要重复提交") }
                                    lastSubmitMessage = describeBookingOutcome(outcome)
                                    notice = lastSubmitMessage
                                    // Never prompt another booking when a write may have succeeded.
                                    officialFallback = (outcome as? BookingRunOutcome.Planned)?.plan?.takeIf { booked ->
                                        booked.segments.any { it.status == SegmentStatus.FAILED } &&
                                            booked.segments.none { it.status == SegmentStatus.SUBMITTING || it.status == SegmentStatus.RESERVED_UNVERIFIED }
                                    }?.let { OfficialSeatTarget(candidate.key, result.date) }
                                    submitting = false
                                    mapExpanded = false
                                    selectedResult = null
                                    todayOutcome = null
                                    panel = null
                                    todayResult = desk.loadTodayResult()
                                    attendanceStatus = desk.loadAttendanceStatus()
                                    onBookingsChanged()
                                }
                            },
                            onCancel = { panel = null },
                            onLocate = ::locate,
                            onReview = { candidate ->
                                selectedResult = candidate
                                selectCandidate(candidate.key)
                                panel = FinderPanel.REVIEW
                            },
                            onOfficial = { candidate ->
                                todayResultValue?.let { openOfficial(OfficialSeatTarget(candidate.key, it.date)) }
                            },
                        )

                }
            }
            FinderPanel.RANK -> {
                FinderButton(if (reservationLoading) "查询中…" else "只预览，不预约", enabled = candidates.isNotEmpty() && !reservationLoading) { runReservationPreview() }
                                        TomorrowDrawerContent(
                            candidates = candidates,
                            outcome = reservationOutcome,
                            dragThresholdPx = dragThreshold,
                            onMove = { from, to ->
                                if (from in candidates.indices && to in candidates.indices && from != to) {
                                    val next = candidates.toMutableList()
                                    val moved = next.removeAt(from)
                                    next.add(to, moved)
                                    updateCandidateList(next)
                                }
                            },
                            onRemove = { key ->
                                val next = candidates - key
                                updateCandidateList(next)
                            },
                            onLocate = { key ->
                                selectCandidate(key)
                                panel = null
                            },
                            onSave = { persist(nextCandidates = candidates) },
                        )

            }
            FinderPanel.SETTINGS -> {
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
                            TextButton(onClick = { panel = null; openLogin() }) { Text("用校园账号连接图书馆") }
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
                        val target = SeatRules.nextOpeningTargetDate(clock())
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
                                    persist(nextEnabled = true, nextCandidates = candidates, nextPeriod = period, syncSchedule = true)
                                    notice = "正在保存自动预约设置"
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

            }
        }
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
    onReview: (TodaySeatCandidate) -> Unit,
    onOfficial: (TodaySeatCandidate) -> Unit,
) {
    if (focusedResult != null) {
        val result = (outcome as? SeatTodayQueryOutcome.Evaluated)?.result
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(AppColors.PrimarySoft)
            .padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("确认预约 · ${focusedResult.key.display}", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AppColors.Ink)
            Text("${focusedResult.timeRangeText} · ${finderDuration(focusedResult.durationMinutes)}" +
                if (focusedResult.kind == TodayCandidateKind.LATER) "（稍后空闲）" else "",
                color = AppColors.Ink2, fontSize = 13.sp)
            if (focusedResult.segments.size > 1) {
                Text("同一个座位，将分 ${focusedResult.segments.size} 段提交", color = AppColors.Ink2, fontSize = 12.sp)
                focusedResult.segments.forEachIndexed { i, segment ->
                    Text("${i + 1}. ${segment.timeRangeText}", color = AppColors.Ink, fontSize = 13.sp)
                }
            }
            focusedResult.uncovered.forEach { gap ->
                Text("未覆盖 ${gap.timeRangeText}：${gap.reason.label}", color = AppColors.WarnInk, fontSize = 12.sp)
            }
            Text(result?.let { "本机估算剩余 ${it.remainingQuota} 笔；提交前核对学校已有预约、座位与时段。" }
                ?: "提交前会复查座位、时段与冲突。", color = AppColors.Ink3, fontSize = 12.sp)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!submitting) FinderLink("取消", onClick = onCancel)
            FinderButton(if (submitting) "正在提交…" else "确认预约", Modifier.weight(1f),
                !submitting && focusedResult.segments.isNotEmpty()) { onSubmit(focusedResult) }
        }
        if (!submitting) FinderLink("在学校官方页面继续") { onOfficial(focusedResult) }
    }
    if (focusedResult != null) return
    when (outcome) {
        null -> Text(
            "点「找推荐座位」后在这里看结果；查看结果、切区、选座都不会下单。",
            color = AppColors.Ink3,
            fontSize = 12.sp,
            modifier = Modifier.padding(8.dp),
        )
        is SeatTodayQueryOutcome.SessionRequired -> ErrorCard(
            title = if (outcome.state == SeatSessionState.EXPIRED) "超星登录已过期" else "还没有登录超星",
            message = (outcome.detail ?: "请先完成学校统一认证") + "。请返回地图，点「用校园账号连接图书馆」。",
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
                var showUnknown by remember(result) { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("${result.unknownAreas.size} 区状态未知，不计入空位", color = AppColors.WarnInk,
                        fontSize = 12.sp, modifier = Modifier.weight(1f))
                    FinderLink(if (showUnknown) "收起" else "详情") { showUnknown = !showUnknown }
                }
                if (showUnknown) Text(result.unknownAreas.joinToString("\n") {
                    (SeatAreas.byIdOrNull(it.areaId)?.shortName ?: it.areaId) +
                        "（${it.reason.label}${it.detail?.let { d -> "：$d" } ?: ""}）"
                }, color = AppColors.WarnInk, fontSize = 12.sp)
            }
            TodayRecommendations(result, onLocate = onLocate, onReview = onReview)
        }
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
                    " · 本机估算剩余 ${outcome.remainingQuota} 笔",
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

internal fun describeBookingOutcome(outcome: BookingRunOutcome): String = when (outcome) {
    BookingRunOutcome.AlreadyRunning -> "已有预约提交正在进行，本次未重复提交。"
    is BookingRunOutcome.Planned -> {
        val segments = outcome.plan.segments
        val reserved = segments.count { it.status == SegmentStatus.RESERVED }
        val pending = segments.count { it.status == SegmentStatus.RESERVED_UNVERIFIED || it.status == SegmentStatus.SUBMITTING }
        val failures = segments.filter { it.status == SegmentStatus.FAILED }
        val details = failures.map { "${it.timeRangeText}：${it.failureReason?.takeIf(String::isNotBlank) ?: "学校未提供失败原因"}" }
            .joinToString("\n")
        val summary = when {
            segments.isNotEmpty() && reserved == segments.size && outcome.plan.uncovered.isEmpty() ->
                "预约成功：${outcome.plan.room.name} ${outcome.plan.seat} 号共 ${reserved} 段。"
            pending > 0 -> "结果待核验：$reserved 段已确认、$pending 段待核验；请先核对学校预约记录，不要重复提交。"
            reserved > 0 -> "部分成功：已保留 $reserved 段，其余时段未覆盖。"
            failures.isNotEmpty() -> "预约失败：${failures.size} 段未成功。"
            else -> "没有已确认的预约，请先核对学校预约记录。"
        }
        listOf(summary, details).filter(String::isNotBlank).joinToString("\n")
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
internal fun TimeStepper(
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
