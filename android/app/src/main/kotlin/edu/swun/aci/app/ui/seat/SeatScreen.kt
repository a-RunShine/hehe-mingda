package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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
import edu.swun.aci.app.ui.app.SubNote
import edu.swun.aci.app.ui.app.SubRow
import edu.swun.aci.app.ui.app.SubSection
import edu.swun.aci.app.ui.app.motion.ReflowSlot
import edu.swun.aci.app.ui.app.popup.FullScreenRequest
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.seat.BookingRunOutcome
import edu.swun.aci.seat.ChaoxingClearOutcome
import edu.swun.aci.seat.DayPlan
import edu.swun.aci.seat.SeatDesk
import edu.swun.aci.seat.SeatAreas
import edu.swun.aci.seat.SeatAttendanceStatus
import edu.swun.aci.seat.SeatKey
import edu.swun.aci.seat.SeatNumbers
import edu.swun.aci.seat.SeatPreferences
import edu.swun.aci.seat.SeatPreferencesLoad
import edu.swun.aci.seat.SeatPreferencesSaveResult
import edu.swun.aci.seat.SeatReservationQueryOutcome
import edu.swun.aci.seat.SeatRooms
import edu.swun.aci.seat.SeatAgendaSegment
import edu.swun.aci.seat.SeatReservationsResult
import edu.swun.aci.seat.SeatRecordBook
import edu.swun.aci.seat.MinuteRange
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
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 选座页的三种模式：今天手选 / 明天手选 / 自动预约，相互独立。 */
enum class SeatMode(val label: String) {
    TODAY("今天找座"),
    MANUAL_TOMORROW("明天手选"),
    TOMORROW("自动预约");

    val isManual: Boolean get() = this != TOMORROW
    fun dateAt(now: LocalDateTime): LocalDate = now.toLocalDate().plusDays(if (this == MANUAL_TOMORROW) 1 else 0)
    fun canQueryAt(now: LocalDateTime): Boolean = isManual && (this != MANUAL_TOMORROW || SeatRules.isOpeningTimeReached(now))
    fun earliestMinute(now: LocalDateTime): Int = if (this == MANUAL_TOMORROW) 0 else now.hour * 60 + now.minute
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
    initialReservations: Boolean = false,
) {
    val context = LocalContext.current
    val desk = remember(context) { SeatRuntime.desk(context) }
    SeatFinderContent(desk = desk, onSessionChanged = onSessionChanged, onBookingsChanged = onBookingsChanged,
        initialReservations = initialReservations,
        onOpenSchoolApp = {
            runCatching {
                val intent = context.packageManager.getLaunchIntentForPackage("com.chaoxing.mobile")
                if (intent == null) false else { context.startActivity(intent); true }
            }.getOrDefault(false)
        },
        onConfirmedBookings = { SeatRuntime.reconcileAttendanceOnForeground(context.applicationContext) },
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
    initialReservations: Boolean = false,
    onConfirmedBookings: suspend () -> Unit = {},
    onOpenSchoolApp: () -> Boolean = { false },
) {
    val popups = LocalPopupController.current
    val scope = rememberCoroutineScope()
    val nav = LocalSeatFinderNavigation.current ?: remember(initialReservations) { SeatFinderNavigation(initialReservations) }
    var panel by nav::panel
    val mapExpanded = nav.mapExpanded

    var loaded by remember { mutableStateOf(false) }
    var corrupt by remember { mutableStateOf<String?>(null) }
    var enabled by remember { mutableStateOf(false) }
    var candidates by remember { mutableStateOf<List<SeatKey>>(emptyList()) }
    var period by remember { mutableStateOf(StudyPeriod.DEFAULT) }
    var notice by remember { mutableStateOf<String?>(null) }
    var schoolAppUnavailable by remember { mutableStateOf(false) }
    var session by remember { mutableStateOf<SeatSessionCheck?>(null) }
    var sessionTick by remember { mutableIntStateOf(0) }
    var todayResult by remember { mutableStateOf<SeatTodayResult?>(null) }
    var attendanceStatus by remember { mutableStateOf<SeatAttendanceStatus?>(null) }
    var receiptHidden by remember { mutableStateOf(false) }
    var savePending by remember { mutableIntStateOf(0) }
    var agendaBook by remember(sessionTick, desk) { mutableStateOf<SeatRecordBook?>(null) }
    var agendaRevision by remember { mutableIntStateOf(0) }
    var addingSlot by remember { mutableStateOf(false) }
    var suggestedWindow by remember { mutableStateOf<MinuteRange?>(null) }
    var recordRevision by remember { mutableIntStateOf(0) }
    var exactAlarmGranted by remember { mutableStateOf(true) }

    var mode by remember { mutableStateOf(SeatMode.TODAY) }
    var activeAreaId by remember { mutableStateOf("south-2f-b") }
    var focusedKey by remember { mutableStateOf<SeatKey?>(null) }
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
    val finderMinute = mode.earliestMinute(liveNow)
    val finderDate = mode.dateAt(liveNow)
    val manualOpen = mode.canQueryAt(liveNow)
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
    var attemptedPlan by remember { mutableStateOf<DayPlan?>(null) }
    var attemptStartedAt by remember { mutableStateOf<LocalDateTime?>(null) }
    var writeOutcome by remember { mutableStateOf<BookingRunOutcome?>(null) }
    var officialFallback by remember { mutableStateOf<OfficialSeatTarget?>(null) }

    // 明天预约状态
    var reservationOutcome by remember { mutableStateOf<SeatReservationQueryOutcome?>(null) }
    var reservationLoading by remember { mutableStateOf(false) }

    suspend fun loadRecords() {
        val revision = ++recordRevision
        val date = mode.dateAt(clock())
        val today = desk.loadResultFor(date)
        val attendance = desk.loadAttendanceStatus()
        if (revision == recordRevision && date == mode.dateAt(clock())) {
            todayResult = today
            attendanceStatus = attendance
        }
    }

    val localDay = liveNow.toLocalDate()
    var lastCompleteBook by remember(localDay, desk, sessionTick) { mutableStateOf<SeatRecordBook?>(null) }
    var fetchedRevision by remember(localDay, desk, sessionTick) { mutableIntStateOf(-1) }
    LaunchedEffect(desk, localDay, sessionTick, agendaRevision) {
        val fresh = try { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            desk.loadReservationBook(localDay)
        } } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { null }
        agendaBook = fresh
        fetchedRevision = agendaRevision
        if ((fresh?.school as? SeatReservationsResult.Success)?.completePage == true) lastCompleteBook = fresh
        if (fresh?.school is SeatReservationsResult.SessionExpired) lastCompleteBook = null
    }
    LaunchedEffect(liveNow.toLocalDate(), mode) {
        if (attemptedPlan?.date?.isBefore(liveNow.toLocalDate()) == true ||
            attemptedPlan?.date?.let { it != finderDate } == true) {
            attemptedPlan = null; writeOutcome = null; receiptHidden = false
        }
        todayResult = null
        loadRecords()
    }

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
        exactAlarmGranted = exactAlarm()
        loaded = true
        onEnter()
        loadRecords()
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
        if (corrupt != null || !loaded) return
        val prefs = SeatPreferences(
            enabled = nextEnabled,
            room = nextCandidates.firstOrNull()?.area?.room ?: SeatRooms.NAN_GUAN_2F_B,
            candidateSeats = emptyList(),
            studyPeriod = nextPeriod,
            candidates = nextCandidates,
        )
        savePending++
        scope.launch {
            try {
                when (val result = preferenceWrites.withLock { desk.savePreferences(prefs) }) {
                    SeatPreferencesSaveResult.Saved -> {
                        if (syncSchedule) {
                            enabled = nextEnabled
                            notice = if (nextEnabled) "自动预约已开启：" + desk.nextOpeningHint() else "自动预约已关闭"
                            syncAuto()
                            exactAlarmGranted = exactAlarm()
                        }
                    }
                    is SeatPreferencesSaveResult.Rejected -> {
                            notice = "没有保存：" + result.errors.joinToString("；") { it.message }
                            if (savePending == 1) when (val previous = desk.loadPreferences()) {
                                is SeatPreferencesLoad.Loaded -> {
                                    enabled = previous.preferences.enabled
                                    candidates = previous.preferences.resolvedCandidates()
                                    period = previous.preferences.studyPeriod ?: StudyPeriod.DEFAULT
                                }
                                SeatPreferencesLoad.Missing -> { enabled = false; candidates = emptyList(); period = StudyPeriod.DEFAULT }
                                is SeatPreferencesLoad.Corrupt -> corrupt = previous.reason
                            }
                        }
                }
            } finally { savePending-- }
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

    var checkingSchool by remember { mutableStateOf(false) }
    fun refreshSchool(date: LocalDate) {
        if (checkingSchool) return
        checkingSchool = true
        scope.launch {
            try {
                desk.refreshOfficialAttendance(date)
                agendaRevision++
                loadRecords()
                onBookingsChanged()
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { notice = "暂时无法核对学校签到状态。" }
            finally { checkingSchool = false }
        }
    }
    fun openLogin() {
        val reopenRecords = panel == FinderPanel.RECEIPT
        if (reopenRecords) {
            panel = null
            popups.dismiss("library.finder.RECEIPT")
        }
        val objectId = "seat.login"
        fun afterLogin() {
            sessionTick++
            if (reopenRecords) panel = FinderPanel.RECEIPT
        }
        popups.show(
            FullScreenRequest(
                objectId = objectId,
                title = "连接学校图书馆",
                onClose = ::afterLogin,
                content = {
                    SeatLoginWebPage(
                        initialUrl = desk.loginEntryUrl(),
                        desk = desk,
                        onClose = {
                            popups.dismiss(objectId)
                            afterLogin()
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
        nav.resetMap()
        val id = "seat.official"
        fun refreshAfterOfficial() {
            sessionTick++
            agendaRevision++
            officialFallback = null
            todayOutcome = null; selectedResult = null
            notice = "从学校页面返回，请在学习通「我的预约」核对是否约上。"
            scope.launch {
                try { desk.refreshOfficialAttendance(target.date) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { notice = "学校状态暂时无法核对，请到学习通查看。" }
                loadRecords()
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
            loadRecords()
        }
    }

    var queryRevision by remember { mutableIntStateOf(0) }
    val snappedNow = if (useNow) (liveMinute + SeatRules.SLOT_MINUTES - 1) / SeatRules.SLOT_MINUTES else null
    LaunchedEffect(snappedNow, autoEnd, liveNow.toLocalDate()) {
        if (useNow && autoEnd) todayEndMinute = FinderWindow.defaultEnd(liveMinute) ?: SeatRules.DEFAULT_CLOSE_MINUTE
    }
    LaunchedEffect(todayAreaIds, todayStartMinute, todayEndMinute, useNow, finderDate, mode, snappedNow, sessionTick) {
        queryRevision++; todayLoading = false; todayOutcome = null; selectedResult = null
    }
    LaunchedEffect(candidates, period, NextSeatPlan.at(liveNow).target) { reservationOutcome = null }

    fun runTodayQuery() {
        if (todayLoading || !mode.canQueryAt(clock())) return
        val queryMode = mode
        todayLoading = true
        selectedResult = null
        todayOutcome = null
        notice = null
        officialFallback = null
        scope.launch {
            val now = clock()
            val currentMinute = queryMode.earliestMinute(now)
            val start = if (useNow) alignStart(currentMinute) else todayStartMinute
            if (start < currentMinute || todayEndMinute <= start ||
                (useNow && FinderWindow.defaultEnd(currentMinute) == null)) {
                todayOutcome = SeatTodayQueryOutcome.Failed("当前时段已结束，请调整学习时段")
                todayLoading = false
                return@launch
            }
            val request = TodayQueryRequest(
                date = queryMode.dateAt(now),
                endMinute = todayEndMinute,
                startMinute = start,
                areaIds = todayAreaIds.toList(),
                nowMinute = if (useNow) currentMinute else null,
            )
            val queryId = queryRevision
            val outcome = try { desk.queryToday(request) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { SeatTodayQueryOutcome.Failed("无法取得实时状态，请重试") }
            if (queryRevision != queryId || queryMode != mode || request.date != mode.dateAt(clock())) return@launch
            todayOutcome = outcome
            if (mapExpanded && outcome is SeatTodayQueryOutcome.Evaluated) {
                selectedResult = outcome.result.all.firstOrNull { it.key == focusedKey }
            }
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
            val date = NextSeatPlan.at(clock()).target
            val sourceCandidates = candidates
            val sourcePeriod = period
            val outcome = try { desk.planReservation(date, sourcePeriod, sourceCandidates) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { SeatReservationQueryOutcome.QueryFailed("暂时无法查询，请重试") }
            if (sourceCandidates != candidates || sourcePeriod != period || date != NextSeatPlan.at(clock()).target) {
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
    val todayResultValue = result
    val validWindow = if (useNow) FinderWindow.defaultEnd(liveMinute) != null && todayEndMinute > alignStart(liveMinute)
        else todayStartMinute >= finderMinute && todayStartMinute < todayEndMinute
    val scopeLabel = if (todayAreaIds.size == SeatAreas.ALL.size) "五区" else "${todayAreaIds.size} 区"
    fun locate(c: TodaySeatCandidate) {
        selectedResult = c
        selectCandidate(c.key)
        nav.openMap()
    }
    fun changeArea(area: edu.swun.aci.seat.SeatArea) {
        activeAreaId = area.id
        focusedKey = null
        selectedResult = null
        searchText = ""
        panel = null
    }
    val mapCaption = when {
        result == null -> "只显示座位位置，余座未经核实。"
        result.unknownAreas.any { it.areaId == activeArea.id } -> "本区余座未经核实，不代表已占。"
        activeArea.id !in result.knownAreas -> "仅看位置 · 本次未查此区"
        else -> "所选时段：全程、部分连续、稍后或不可约。"
    }
    val sessionNeeded = todayOutcome is SeatTodayQueryOutcome.SessionRequired ||
        session?.state in setOf(SeatSessionState.EXPIRED, SeatSessionState.NOT_LOGGED_IN)
    val message = when (val q = todayOutcome) {
        is SeatTodayQueryOutcome.Failed -> "暂时查不到实时余座"
        is SeatTodayQueryOutcome.SessionRequired -> if (q.state == SeatSessionState.EXPIRED) "超星登录已过期" else "连接学校图书馆，即可查实时余座"
        is SeatTodayQueryOutcome.CorruptPreferences -> "座位偏好需要修复"
        is SeatTodayQueryOutcome.Evaluated -> when {
            q.result.accountCheckIssue != null -> q.result.accountCheckIssue
            q.result.remainingQuota == 0 -> "所选日期的预约笔数已满"
            q.result.knownAreas.isEmpty() && q.result.unknownAreas.isNotEmpty() -> "没有查到区域状态，不能推荐"
            q.result.nowNotBookableReason != null -> q.result.nowNotBookableReason
            q.result.later.isNotEmpty() -> "此刻无连续空座，稍后有 ${q.result.later.size} 个"
            else -> "所选时段没有连续空座"
        }
        null -> null
    }

    val currentReceipt = bookingReceipt(attempt = attemptedPlan, outcome = writeOutcome, ledger = todayResult,
        attendance = attendanceStatus, submitting = submitting, now = liveNow, attemptStartedAt = attemptStartedAt)
    val homeReceipt = currentReceipt?.takeIf { it.showOnFinder && (it.date == null || it.date == finderDate) }
    val schoolDate = liveNow.toLocalDate()
    val latestAgenda = agendaBook?.activeSegments(finderDate, finderMinute).orEmpty()
    val knownIncomplete = (agendaBook?.school as? SeatReservationsResult.Success)?.completePage != true
    val previousRows = if (knownIncomplete) lastCompleteBook?.activeSegments(finderDate, finderMinute).orEmpty()
        .filter { prev -> prev.official && latestAgenda.none { it.roomId == prev.roomId && it.seat == prev.seat &&
            it.startMinute == prev.startMinute && it.endMinute == prev.endMinute } &&
            agendaBook?.officialOn(finderDate).orEmpty().none { it.roomId == prev.roomId && it.seat == prev.seat &&
            it.startMinute == prev.startMinute && it.endMinute == prev.endMinute } }
        .map { it.copy(official = false, statusLabel = "上次记录 · 待核对") } else emptyList()
    val officialAgenda = latestAgenda + previousRows
    // A freshly accepted result is a receipt until the read-only school list catches up.
    // Do not promote a cached historical receipt or a cancelled confirmed write on later visits.
    val justAccepted = (writeOutcome as? BookingRunOutcome.Planned)?.plan?.takeIf {
        attemptedPlan != null && fetchedRevision != agendaRevision &&
            homeReceipt?.kind == ReceiptKind.CONFIRMED && it.date == finderDate
    }?.segments.orEmpty().filter { it.status == SegmentStatus.RESERVED && it.endMinute > finderMinute }
        .filter { s -> agendaBook?.officialOn(finderDate).orEmpty().none { row ->
            (s.reserveId != null && row.reserveId == s.reserveId ||
                row.roomId == s.room.id && row.seat == s.seat && row.startMinute == s.startMinute && row.endMinute == s.endMinute)
        } && officialAgenda.none { it.startMinute == s.startMinute && it.endMinute == s.endMinute &&
            it.roomId == s.room.id && it.seat == s.seat } }
        .map { SeatAgendaSegment(it.startMinute, it.endMinute, it.seat, it.room.name, "本机回执", false, it.room.id) }
    val agenda = (officialAgenda + justAccepted).sortedBy { it.startMinute }
    val windows = agendaBook?.freeWindows(finderDate, maxOf(finderMinute, SeatRules.DEFAULT_OPEN_MINUTE),
        SeatRules.DEFAULT_CLOSE_MINUTE)
    val quota = agendaBook?.remainingQuota(finderDate)
    val hasAgenda = mode.isManual && agenda.isNotEmpty()
    val finalReceipt = homeReceipt?.kind == ReceiptKind.CONFIRMED
    val inactiveHistory = homeReceipt?.takeIf { it.isInactiveHistory(attemptedPlan != null || writeOutcome != null) }
    val showAttempt = homeReceipt != null && inactiveHistory == null && !receiptHidden &&
        homeReceipt.kind != ReceiptKind.CONFIRMED
    fun addSlot() {
        if (submitting) return
        suggestedWindow = windows?.firstOrNull { it.startMinute >= (agenda.firstOrNull()?.endMinute ?: 0) }
            ?: windows?.firstOrNull()
        panel = FinderPanel.TIME
    }
    var reviewReturnPanel by remember { mutableStateOf<FinderPanel?>(null) }
    fun openReview(candidate: TodaySeatCandidate) {
        reviewReturnPanel = panel.takeIf { it == FinderPanel.RESULTS }
        selectedResult = candidate
        panel = FinderPanel.REVIEW
    }
    fun closePanel() {
        if (panel == FinderPanel.TIME) suggestedWindow = null
        panel = if (panel == FinderPanel.REVIEW) reviewReturnPanel else null
        reviewReturnPanel = null
    }
    val unsafeToConfirm = homeReceipt?.kind in setOf(ReceiptKind.SUBMITTING, ReceiptKind.UNVERIFIED,
        ReceiptKind.NEEDS_HUMAN, ReceiptKind.UNREADABLE, ReceiptKind.ALREADY_RUNNING) ||
        homeReceipt?.let { it.kind == ReceiptKind.PARTIAL && it.slots.any { s -> s.label == "待核验" } } == true
    val canReview = !unsafeToConfirm && presented != null && result != null && result.remainingQuota > 0 &&
        presented.segments.isNotEmpty() && validWindow && manualOpen && result.accountCheckIssue == null
    val state = when {
        todayLoading -> FinderState.LOOKING
        !manualOpen && mode == SeatMode.MANUAL_TOMORROW -> FinderState.BEFORE_OPEN
        corrupt != null || todayOutcome is SeatTodayQueryOutcome.CorruptPreferences -> FinderState.REPAIR
        sessionNeeded -> FinderState.CONNECT
        !validWindow && useNow && FinderWindow.defaultEnd(liveMinute) == null -> FinderState.CLOSED
        !validWindow -> FinderState.CHANGE
        result?.accountCheckIssue != null -> FinderState.RETRY
        result != null && result.remainingQuota <= 0 -> FinderState.FULL
        canReview -> FinderState.CHOSEN
        result?.later?.isNotEmpty() == true -> FinderState.LATER
        todayOutcome is SeatTodayQueryOutcome.Failed || result?.knownAreas?.isEmpty() == true -> FinderState.RETRY
        result != null -> FinderState.CHANGE
        else -> FinderState.READY
    }
    fun openRecords() {
        panel = FinderPanel.RECEIPT
    }
    var savedTodayDraft by remember { mutableStateOf<SeatTimeDraft?>(null) }
    var savedTomorrowDraft by remember { mutableStateOf<SeatTimeDraft?>(null) }
    fun goMode(next: SeatMode) {
        if (submitting || mode == next) return
        val draft = SeatTimeDraft(useNow, autoEnd, todayStartMinute, todayEndMinute, todayAreaIds)
        when (mode) {
            SeatMode.TODAY -> savedTodayDraft = draft
            SeatMode.MANUAL_TOMORROW -> savedTomorrowDraft = draft
            SeatMode.TOMORROW -> Unit
        }
        val nextDraft = when (next) {
            SeatMode.TODAY -> savedTodayDraft ?: SeatTimeDraft(true, true, alignStart(liveMinute),
                FinderWindow.defaultEnd(liveMinute) ?: SeatRules.DEFAULT_CLOSE_MINUTE, SeatAreas.ALL.map { it.id }.toSet())
            SeatMode.MANUAL_TOMORROW -> savedTomorrowDraft ?: SeatTimeDraft(false, false,
                period.startMinute, period.endMinute, SeatAreas.ALL.map { it.id }.toSet())
            SeatMode.TOMORROW -> null
        }
        nextDraft?.let {
            useNow = it.useNow; autoEnd = it.autoEnd; todayStartMinute = it.startMinute
            todayEndMinute = it.endMinute; todayAreaIds = it.areaIds
        }
        queryRevision++; todayLoading = false; todayOutcome = null; todayResult = null
        receiptHidden = false; officialFallback = null
        addingSlot = false; suggestedWindow = null
        mode = next; selectedResult = null; focusedKey = null; notice = null; nav.resetMap()
    }
    fun moveSeat(from: Int, to: Int) {
        if (from !in candidates.indices || to !in candidates.indices || from == to) return
        val next = candidates.toMutableList()
        val moved = next.removeAt(from)
        next.add(to, moved)
        updateCandidateList(next)
    }
    if (mode.isManual && !submitting && !showAttempt) SeatReceiptResumeRefresh {
        if (finalReceipt) { attemptedPlan = null; writeOutcome = null }
        if (hasAgenda) refreshSchool(finderDate) else agendaRevision++
    }
    val scroll = rememberScrollState()
    val planState = rememberSaveableStateHolder()
    // Initial reads and direct user scroll do not animate. Receipt changes retain their scroll anchor.
    val reflow = loaded && todayResult != null && fetchedRevision >= 0 && !scroll.isScrollInProgress
    Column(Modifier.fillMaxSize().navigationBarsPadding().padding(horizontal = 14.dp)) {
        if (!mapExpanded) SeatModeTabs(mode, ::goMode, ::openRecords, enabled = !submitting)
        if (!mapExpanded && mode.isManual) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Separate stable slots: the primary card itself follows a collapsing summary, and the map
                // follows a changing primary card. Neither slot retains outgoing booking actions.
                val summaryVisible = hasAgenda && !submitting ||
                    (inactiveHistory != null && !hasAgenda && !submitting && !todayLoading && todayOutcome == null && !receiptHidden)
                val primaryVisible = homeReceipt != null && (showAttempt || submitting) || !hasAgenda || addingSlot
                Column(Modifier.fillMaxWidth()) {
                    ReflowSlot(visible = summaryVisible, modifier = Modifier.fillMaxWidth(), enabled = reflow) {
                        Column(Modifier.fillMaxWidth()) {
                            if (hasAgenda && !submitting && !addingSlot) {
                                SeatDayAgenda(agenda, quota, windows?.isNotEmpty(), isTomorrow = mode == SeatMode.MANUAL_TOMORROW,
                                    newReceipt = finalReceipt && (writeOutcome as? BookingRunOutcome.Planned)?.plan?.segments.orEmpty().any { just ->
                                        agenda.any { it.roomId == just.room.id && it.seat == just.seat &&
                                            it.startMinute == just.startMinute && it.endMinute == just.endMinute }
                                    },
                                    onAdd = ::addSlot, onRecords = ::openRecords,
                                    onSchool = { schoolAppUnavailable = !onOpenSchoolApp() },
                                    onRefresh = { refreshSchool(finderDate) }, refreshing = checkingSchool,
                                    schoolUnavailable = schoolAppUnavailable)
                            }
                            if (hasAgenda && addingSlot && !submitting) {
                                SeatAgendaAction("已选 ${agenda.size} 段 · 查看安排", LineIcons.CAL,
                                    Modifier.fillMaxWidth()) { addingSlot = false }
                            }
                            if (inactiveHistory != null && !hasAgenda && !submitting && !todayLoading && todayOutcome == null && !receiptHidden) {
                                SeatPastReceiptStrip(inactiveHistory, onRecords = ::openRecords)
                            }
                            if (primaryVisible) Spacer(Modifier.height(12.dp))
                        }
                    }
                    ReflowSlot(visible = primaryVisible, modifier = Modifier.fillMaxWidth(), enabled = reflow) {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (homeReceipt != null && (showAttempt || submitting)) {
                                SeatBookingReceipt(receipt = homeReceipt, onOfficial = officialFallback?.let { target ->
                                    { openOfficial(target) }
                                }, refreshing = checkingSchool, onRefresh = if (!submitting && homeReceipt.kind in
                                    setOf(ReceiptKind.CONFIRMED, ReceiptKind.PARTIAL)) ({ refreshSchool(finderDate) }) else null)
                                if (!submitting && homeReceipt.kind in setOf(ReceiptKind.CONFIRMED, ReceiptKind.PARTIAL, ReceiptKind.UNVERIFIED, ReceiptKind.NEEDS_HUMAN)) {
                                    OfficialAppAction(schoolAppUnavailable) { schoolAppUnavailable = !onOpenSchoolApp() }
                                }
                                if (!submitting && !homeReceipt.blocksResubmit) {
                                    FinderLink("重新找座") { receiptHidden = true; notice = null; todayOutcome = null }
                                }
                            } else if (!hasAgenda || addingSlot) {
                                TodayFinderTicket(
                                    date = finderDate, state = state, scopeLabel = scopeLabel,
                                    isTomorrow = mode == SeatMode.MANUAL_TOMORROW,
                                    from = SeatRules.formatMinute(if (useNow) alignStart(liveMinute) else todayStartMinute),
                                    until = SeatRules.formatMinute(todayEndMinute), candidate = presented,
                                    headline = when (state) {
                                        FinderState.CONNECT -> if (session?.state == SeatSessionState.EXPIRED) "图书馆登录已过期" else "先连接学校图书馆"
                                        FinderState.REPAIR -> "座位偏好需要修复"
                                        FinderState.CLOSED -> "今天可预约的时段已结束"
                                        FinderState.FULL -> "所选日期的预约笔数已满"
                                        FinderState.BEFORE_OPEN -> "今晚 18:00 开放明天预约"
                                        FinderState.LATER -> "稍后有座"
                                        else -> message ?: "调整一下学习时段"
                                    },
                                    detail = when (state) {
                                        FinderState.CHOSEN -> if (result?.unknownAreas?.isNotEmpty() == true) "${result.unknownAreas.size} 个区域未查到，未计入推荐" else null
                                        FinderState.CONNECT -> "使用校园账号登录后，就能查实时余座。"
                                        FinderState.RETRY -> result?.accountCheckIssue ?: "未能核实，可重查或查看详情。"
                                        FinderState.CLOSED -> "可以先查看明天的座位。"
                                        FinderState.BEFORE_OPEN -> "现在可以先选时段，开放后手动查座并确认预约。"
                                        FinderState.FULL -> null
                                        FinderState.LATER -> "当前没有合适的连续空位，稍后还有 ${result?.later?.size} 席可选。"
                                        FinderState.CHANGE -> if (validWindow) "试试更短的时段或其他阅览区。" else "请选择尚未开始的时段。"
                                        else -> null
                                    },
                                    primary = when (state) {
                                        FinderState.CONNECT -> "用校园账号连接图书馆"
                                        FinderState.CHOSEN -> "预约此座"
                                        FinderState.CLOSED -> "去明天选座"
                                        FinderState.BEFORE_OPEN -> "先选时段"
                                        FinderState.CHANGE -> "调整时段"
                                        FinderState.FULL -> "查看我的预约"
                                        FinderState.LATER -> "查看稍后空位"
                                        FinderState.RETRY -> "重新查座"
                                        FinderState.REPAIR -> "查看偏好设置"
                                        else -> "找${scopeLabel}推荐座位"
                                    },
                                    available = loaded && todayResult != null && !todayLoading,
                                    onChange = { panel = FinderPanel.TIME },
                                    onPrimary = {
                                        when (state) {
                                            FinderState.CHOSEN -> { presented?.let(::openReview) }
                                            FinderState.CONNECT -> openLogin()
                                            FinderState.CHANGE -> panel = FinderPanel.TIME
                                            FinderState.FULL -> openRecords()
                                            FinderState.LATER -> panel = FinderPanel.RESULTS
                                            FinderState.REPAIR -> panel = FinderPanel.SETTINGS
                                            FinderState.CLOSED -> goMode(SeatMode.MANUAL_TOMORROW)
                                            FinderState.BEFORE_OPEN -> panel = FinderPanel.TIME
                                            else -> runTodayQuery()
                                        }
                                    },
                                    onLocate = { presented?.let(::locate) },
                                    backup = result?.let { seats -> (seats.full.asSequence() + seats.partial.asSequence())
                                        .firstOrNull { it.key != presented?.key && it.segments.isNotEmpty() } },
                                    onBackup = ::openReview,
                                    onOthers = if (todayOutcome != null && state !in setOf(FinderState.CONNECT, FinderState.LATER))
                                        ({ panel = FinderPanel.RESULTS }) else null,
                                )
                            }
                        }
                    }
                }
                if (!submitting) {
                    // Keep the optional notice's geometry distinct from the map and controls below it.
                    Column(Modifier.fillMaxWidth()) {
                        ReflowSlot(visible = !notice.isNullOrBlank(), modifier = Modifier.fillMaxWidth(), enabled = reflow) {
                            Text(notice.orEmpty(), Modifier.padding(bottom = 12.dp), color = AppColors.Ink2, fontSize = 13.sp)
                        }
                        val mapArea = if (hasAgenda && !addingSlot) agenda.firstOrNull()?.roomId?.let(SeatAreas::byRoomIdOrNull)
                            ?: activeArea else activeArea
                        MapPortal(mapArea) {
                            activeAreaId = mapArea.id
                            nav.openMap(); notice = null
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            FinderLink("账户与设置") { panel = FinderPanel.SETTINGS }
                            if ((!hasAgenda || addingSlot) && (homeReceipt == null || receiptHidden || inactiveHistory != null) && state != FinderState.READY)
                                FinderLink("改时段") { panel = FinderPanel.TIME }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        } else if (!mapExpanded) {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                planState.SaveableStateProvider("plan") {
                    TomorrowPlanExperience(now = liveNow, period = period, candidates = candidates,
                        enabled = enabled, ready = loaded && corrupt == null, session = session?.state,
                        exactAlarmGranted = exactAlarmGranted, preview = reservationOutcome, previewLoading = reservationLoading,
                        onEditTime = { panel = FinderPanel.TIME }, onPickSeats = { nav.openMap(); notice = null },
                        onLocate = { key -> selectCandidate(key); nav.openMap() }, onMove = ::moveSeat,
                        onRemove = { key -> updateCandidateList(candidates - key) }, onPreview = ::runReservationPreview,
                        onSetEnabled = { value -> persist(nextEnabled = value, syncSchedule = true) },
                        onConnect = ::openLogin, onRecheck = { sessionTick++ }, onSettings = { panel = FinderPanel.SETTINGS },
                        notice = notice, onSearch = { panel = FinderPanel.SEARCH }, pendingChange = savePending > 0)
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable { panel = FinderPanel.AREA }
                    .padding(vertical = 6.dp, horizontal = 4.dp)) {
                    Text("当前地图 · ${activeArea.floor}", fontSize = 10.sp, color = AppColors.Ink3)
                    Text("${activeArea.shortName}  ▾", color = AppColors.Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
                FinderLink("找座号") { panel = FinderPanel.SEARCH }
                FinderLink("收起地图") { nav.backFromMap() }
            }
            Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(18.dp))
                .background(AppColors.Card).border(1.dp, AppColors.Line, RoundedCornerShape(18.dp))) {
                SeatMapView(
                    area = activeArea,
                    mode = if (mode.isManual) SeatMapMode.TODAY else SeatMapMode.TOMORROW,
                    preferredRanks = preferredRanks, todayKinds = todayKinds, focusedKey = focusedKey, focusTick = focusTick,
                    todayMapCaption = mapCaption,
                    todayAreaEvaluated = result?.let { activeArea.id in it.knownAreas && it.nowNotBookableReason == null } == true,
                    onSeatTap = { key ->
                        focusedKey = key
                        if (mode.isManual) {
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
                    topInset = 44.dp,
                    bottomInset = 50.dp,
                    showControls = true,
                )
            }
            Spacer(Modifier.height(7.dp))
            if (mode.isManual) {
                val candidate = selectedResult
                if (!unsafeToConfirm && candidate != null && candidate.segments.isNotEmpty() && result != null && result.remainingQuota > 0 && result.accountCheckIssue == null && validWindow && manualOpen) {
                    Text(candidate.key.display + " · " + candidate.timeRangeText, color = AppColors.Ink, fontSize = 13.sp)
                    FinderButton("预约此座") { openReview(candidate) }
                } else {
                    Text(notice ?: "点地图放大选座，或按座号查找。",
                        color = AppColors.Ink2, fontSize = 12.sp)
                    if (mode == SeatMode.MANUAL_TOMORROW && manualOpen && validWindow &&
                        (result == null || activeArea.id !in result.knownAreas)) {
                        FinderButton(if (todayLoading) "查询中…" else "查询余座", enabled = !todayLoading) { runTodayQuery() }
                    }
                }
            } else {
                FinderButton("回到计划（${candidates.size} 席）") { nav.resetMap() }
            }
        }
        Spacer(Modifier.height(8.dp))
    }

    fun submitCandidate(candidate: TodaySeatCandidate) {
        val result = todayResultValue
        val fresh = clock()
        if (result == null || result.accountCheckIssue != null || unsafeToConfirm || submitting) return
        if (!mode.canQueryAt(fresh) || result.date != mode.dateAt(fresh) || candidate.startMinute < mode.earliestMinute(fresh)) {
            notice = "预约窗口已过，请重新查询"; todayOutcome = null; selectedResult = null; panel = null
            return
        }
        if (candidate.segments.isEmpty()) {
            notice = "可预约笔数不足，无法提交这一段"
            return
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
        attemptedPlan = plan; attemptStartedAt = fresh; writeOutcome = null; officialFallback = null
        receiptHidden = false; addingSlot = false; nav.resetMap(); panel = null; notice = null
        scope.launch {
            val outcome = try { desk.submitConfirmedPlan(plan, clock()) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { BookingRunOutcome.NeedsHuman("提交结果未核实，请核对学校预约记录，不要重复提交") }
            writeOutcome = outcome
            agendaRevision++
            val returned = (outcome as? BookingRunOutcome.Planned)?.plan
            // An official booking page can write: only offer it if every segment definitively failed.
            officialFallback = returned?.takeIf { it.segments.isNotEmpty() && it.segments.all { s -> s.status == SegmentStatus.FAILED } }
                ?.let { OfficialSeatTarget(candidate.key, result.date) }
            submitting = false
            selectedResult = null
            todayOutcome = null
            onBookingsChanged()
            val confirmed = returned?.segments?.any { it.status == SegmentStatus.RESERVED } == true ||
                (outcome is BookingRunOutcome.NeedsHuman && run {
                    // An interrupted multi-segment booking may retain a verified first segment.
                    // Only use fresh, same-attempt evidence accepted by the receipt projection.
                    loadRecords()
                    bookingReceipt(attempt = plan, outcome = outcome, ledger = todayResult,
                        now = clock(), attemptStartedAt = fresh)?.kind == ReceiptKind.PARTIAL
                })
            if (confirmed) {
                try { onConfirmedBookings() } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { notice = "暂时无法更新签到状态，请核对学校记录。" }
            }
            loadRecords()
            onBookingsChanged()
        }
    }

    val sheet = panel
    // Reopening the editor creates a fresh draft. Dismissal never writes preferences or invalidates a query.
    var timeDraft by remember(sheet, mode) {
        mutableStateOf(if (sheet == FinderPanel.TIME) {
            if (mode.isManual && suggestedWindow != null) suggestedWindow!!.let { gap ->
                SeatTimeDraft(false, false, gap.startMinute, gap.endMinute, todayAreaIds)
            } else if (mode.isManual && hasAgenda && !addingSlot)
                SeatTimeDraft(false, false, alignStart(finderMinute), SeatRules.DEFAULT_CLOSE_MINUTE, todayAreaIds)
            else if (mode.isManual) SeatTimeDraft(useNow, autoEnd, todayStartMinute, todayEndMinute, todayAreaIds)
            else SeatTimeDraft(false, false, period.startMinute, period.endMinute, emptySet())
        } else null)
    }
    val draftConflicts = mode.isManual && timeDraft?.let { draft ->
        agenda.any { draft.start(finderMinute) < it.endMinute && it.startMinute < draft.endMinute }
    } == true
    fun applyTime() {
        val draft = timeDraft ?: return
        if (mode.isManual) {
            if (!draft.valid(finderMinute) || draftConflicts) return
            if (mode.isManual && (hasAgenda || finalReceipt)) {
                addingSlot = true
                receiptHidden = true
                todayOutcome = null; selectedResult = null
            }
            suggestedWindow = null
            useNow = draft.useNow
            autoEnd = draft.autoEnd
            todayStartMinute = draft.startMinute
            todayEndMinute = draft.endMinute
            todayAreaIds = draft.areaIds
        } else {
            val next = StudyPeriod.ofOrNull(draft.startMinute, draft.endMinute) ?: return
            if (next != period) {
                period = next
                persist(nextPeriod = next)
            }
        }
        panel = null
    }
    if (sheet != null) FinderSheet(
        sheet,
        onClose = ::closePanel,
        actions = when (sheet) {
            FinderPanel.TIME -> ({
                val draft = timeDraft
                FinderButton("应用时段", enabled = draft != null &&
                    (!mode.isManual || draft.valid(finderMinute) && !draftConflicts)) { applyTime() }
            })
            FinderPanel.REVIEW -> ({
                val candidate = selectedResult
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FinderLink("取消") { closePanel() }
                    FinderButton(if (submitting) "正在提交…" else "确认预约", Modifier.weight(1f),
                        !submitting && !unsafeToConfirm && result?.accountCheckIssue == null &&
                            candidate?.segments?.isNotEmpty() == true) {
                        candidate?.let(::submitCandidate)
                    }
                }
            })
            else -> null
        },
    ) {
        when (sheet) {
            FinderPanel.AREA -> {
                SubNote("这里只切换地图，不改变本次查座的范围。")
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
                        nav.openMap()
                    }
                }
            }
            FinderPanel.TIME -> {
                val draft = timeDraft
                if (draft != null) SeatTimeEditor(draft, finderMinute, allowNow = mode == SeatMode.TODAY,
                    multiMode = hasAgenda || (mode.isManual && finalReceipt),
                    freeWindows = if (hasAgenda) windows else null, conflict = draftConflicts,
                    onChange = { timeDraft = it })
            }
            FinderPanel.RESULTS, FinderPanel.REVIEW -> {
                if (sheet == FinderPanel.REVIEW && selectedResult == null) {
                    SubNote("方案已失效，请返回重新查询。")
                } else {
                    TodayDrawerContent(
                            outcome = todayOutcome,
                            isTomorrow = mode == SeatMode.MANUAL_TOMORROW,
                            loading = todayLoading,
                            focusedResult = if (sheet == FinderPanel.REVIEW) selectedResult else null,
                            submitting = submitting,
                            onLocate = ::locate,
                            onReview = { candidate ->
                                if (result?.accountCheckIssue != null || unsafeToConfirm) {
                                    notice = result?.accountCheckIssue ?: "先核对上次预约结果"
                                    panel = null
                                } else {
                                    selectCandidate(candidate.key)
                                    openReview(candidate)
                                }
                            },
                            onOfficial = { candidate ->
                                todayResultValue?.let { openOfficial(OfficialSeatTarget(candidate.key, it.date)) }
                            },
                        )

                }
            }
            FinderPanel.RECEIPT -> {
                if (mode.isManual && currentReceipt != null && currentReceipt.date == finderDate &&
                    (inactiveHistory != null || hasAgenda && currentReceipt.kind in setOf(ReceiptKind.CONFIRMED, ReceiptKind.PARTIAL))) {
                    var showLocal by remember { mutableStateOf(false) }
                    SeatAgendaAction(if (showLocal) "收起本机回执" else "本机回执与签到详情", LineIcons.CARD,
                        Modifier.fillMaxWidth()) { showLocal = !showLocal }
                    ReflowSlot(visible = showLocal, modifier = Modifier.fillMaxWidth()) {
                        SeatBookingReceipt(currentReceipt, onRefresh = { refreshSchool(finderDate) }, refreshing = checkingSchool)
                    }
                }
                SeatOfficialRecords(desk = desk, today = schoolDate, sessionRevision = sessionTick, onConnect = ::openLogin)
                if (!submitting) {
                    FinderLink("在学习通查看详情") { schoolAppUnavailable = !onOpenSchoolApp() }
                    if (schoolAppUnavailable) SubNote("未能打开学习通，可手动进入官方预约页面。")
                }
            }
            FinderPanel.SETTINGS -> {
                SeatArrivalSetup()
                SubSection("图书馆账号")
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
                }
                FinderLink("我的预约") { openRecords() }
                if (notice != null) SubNote(notice ?: "")
                SubNote("今天找座与明天预约共用规则：同座每段最多 6 小时、最多 4 笔（含已有），提交前复查冲突；结果不明不重提。")

            }
        }
    }
}

@Composable
private fun TodayDrawerContent(
    outcome: SeatTodayQueryOutcome?,
    isTomorrow: Boolean,
    loading: Boolean,
    focusedResult: TodaySeatCandidate?,
    submitting: Boolean,
    onLocate: (TodaySeatCandidate) -> Unit,
    onReview: (TodaySeatCandidate) -> Unit,
    onOfficial: (TodaySeatCandidate) -> Unit,
) {
    if (focusedResult != null) {
        val result = (outcome as? SeatTodayQueryOutcome.Evaluated)?.result
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(AppColors.Card)
            .padding(horizontal = 15.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("确认预约 · ${focusedResult.key.display}", fontSize = 16.sp, lineHeight = 22.sp,
                fontWeight = FontWeight.SemiBold, color = AppColors.Ink)
            result?.date?.let {
                Text("${if (isTomorrow) "明天" else "今天"} · ${it.monthValue}月${it.dayOfMonth}日", color = AppColors.Ink2, fontSize = 13.sp)
            }
            Text(focusedResult.timeRangeText, fontSize = 29.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, color = AppColors.Ink)
            Text("${finderDuration(focusedResult.durationMinutes)} · ${focusedResult.kind.label}", color = AppColors.Ink2, fontSize = 13.sp)
            if (focusedResult.segments.size > 1) {
                Spacer(Modifier.height(4.dp))
                Text("同一座位，分 ${focusedResult.segments.size} 笔预约", color = AppColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                focusedResult.segments.forEachIndexed { i, segment ->
                    Text("第 ${i + 1} 笔   ${segment.timeRangeText}", color = AppColors.Ink2, fontSize = 14.sp)
                }
            }
            focusedResult.uncovered.forEach { gap ->
                Text("未覆盖 ${gap.timeRangeText}：${gap.reason.label}", color = AppColors.WarnInk, fontSize = 13.sp)
            }
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(AppColors.WarnBg)
            .padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("能到馆再预约，预约不等于签到。", color = AppColors.WarnInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text("学校限制取消次数，能否取消以学校页面为准。行程有变请尽早取消。",
                color = AppColors.Ink2, fontSize = 12.sp, lineHeight = 18.sp)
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
            message = (outcome.detail ?: "请先完成学校统一认证") + "。返回手动选座即可重新连接。",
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
            colors = ButtonDefaults.textButtonColors(contentColor = AppColors.PrimaryInk, disabledContentColor = AppColors.Ink3),
            onClick = onDecrease,
            modifier = Modifier.semantics { contentDescription = decreaseLabel },
        ) { Text("−") }
        Text(value, color = AppColors.Ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        TextButton(
            enabled = canIncrease,
            colors = ButtonDefaults.textButtonColors(contentColor = AppColors.PrimaryInk, disabledContentColor = AppColors.Ink3),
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

private fun SeatTodayResult?.hasConfirmedSegment(): Boolean =
    (this as? SeatTodayResult.Present)?.record?.segments?.any { it.status == SegmentStatus.RESERVED } == true
