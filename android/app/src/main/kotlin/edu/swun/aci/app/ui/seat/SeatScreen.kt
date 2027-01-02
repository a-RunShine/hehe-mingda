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
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import edu.swun.aci.seat.SeatCheckInTarget
import edu.swun.aci.seat.SeatKey
import edu.swun.aci.seat.SeatManualCheckInOutcome
import edu.swun.aci.seat.SeatNumbers
import edu.swun.aci.seat.SeatPreferences
import edu.swun.aci.seat.SeatPreferencesLoad
import edu.swun.aci.seat.SeatPreferencesSaveResult
import edu.swun.aci.seat.SeatReservationQueryOutcome
import edu.swun.aci.seat.SeatRooms
import edu.swun.aci.seat.SeatReservationRecord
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

private data class SeatLocalRead(
    val date: LocalDate,
    val session: Int,
    val result: SeatTodayResult?,
    val attendance: SeatAttendanceStatus?,
    val failed: Boolean,
)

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
    val hostedNavigation = LocalSeatFinderNavigation.current
    val nav = hostedNavigation ?: remember(initialReservations) { SeatFinderNavigation(initialReservations) }
    var panel by nav::panel
    val mapExpanded = nav.mapExpanded

    var loaded by remember { mutableStateOf(false) }
    var corrupt by remember { mutableStateOf<String?>(null) }
    var enabled by remember { mutableStateOf(false) }
    var candidates by remember { mutableStateOf<List<SeatKey>>(emptyList()) }
    var period by remember { mutableStateOf(StudyPeriod.DEFAULT) }
    var notice by remember { mutableStateOf<String?>(null) }
    var mapNotice by remember { mutableStateOf<String?>(null) }
    var schoolAppUnavailable by remember { mutableStateOf(false) }
    var session by remember { mutableStateOf<SeatSessionCheck?>(null) }
    var sessionTick by remember { mutableIntStateOf(0) }
    var receiptHidden by remember { mutableStateOf(false) }
    var savePending by remember { mutableIntStateOf(0) }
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
    val manualQuery = remember(desk) { SeatManualQuery() }
    fun queryScope(now: LocalDateTime): SeatQueryScope {
        val start = if (useNow) alignStart(mode.earliestMinute(now)) else todayStartMinute
        return SeatQueryScope(mode.dateAt(now), mode, sessionTick, agendaRevision,
            start, todayEndMinute, todayAreaIds.toSet(), useNow)
    }
    val queryView = manualQuery.current(queryScope(liveNow))
    val todayOutcome = (queryView as? SeatManualQueryState.Result)?.outcome
    val todayLoading = queryView is SeatManualQueryState.Looking
    val selectedResult = (queryView as? SeatManualQueryState.Result)?.selected
    var submitting by remember { mutableStateOf(false) }
    var attemptedPlan by remember { mutableStateOf<DayPlan?>(null) }
    var attemptStartedAt by remember { mutableStateOf<LocalDateTime?>(null) }
    var writeOutcome by remember { mutableStateOf<BookingRunOutcome?>(null) }
    var officialFallback by remember { mutableStateOf<OfficialSeatTarget?>(null) }

    // 明天预约状态
    fun previewScope(now: LocalDateTime) =
        PlanPreviewScope(NextSeatPlan.at(now).target, mode, sessionTick, agendaRevision, period, candidates.toList())
    val previewInputs = previewScope(liveNow)
    val preview = remember(desk, previewInputs) { SeatPlanPreview(previewInputs) }
    val visiblePreview by rememberUpdatedState(preview)

    var localRead by remember(desk) { mutableStateOf<SeatLocalRead?>(null) }
    val currentLocalRead = localRead?.takeIf { it.date == finderDate && it.session == sessionTick }
    val todayResult = currentLocalRead?.result
    val attendanceStatus = currentLocalRead?.attendance

    suspend fun loadRecords(): SeatTodayResult? {
        val revision = ++recordRevision
        val date = mode.dateAt(clock())
        val generation = sessionTick
        val previous = localRead?.takeIf { it.date == date && it.session == generation }
        var failed = false
        val today = try { desk.loadResultFor(date) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { failed = true; previous?.result }
        val attendance = try { desk.loadAttendanceStatus() }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { null }
        if (revision != recordRevision || date != mode.dateAt(clock()) || generation != sessionTick) return null
        localRead = SeatLocalRead(date, generation, today, attendance, failed)
        return today
    }

    // Use the requested date (today or manual tomorrow), not the day that happened
    // to be selected when the workspace was opened. Old replies cannot stamp a new generation.
    val agendaDate = finderDate
    val requestSession = sessionTick
    val requestRevision = agendaRevision
    var agendaCache by remember(desk, requestSession) {
        mutableStateOf<Map<LocalDate, SeatAgendaCache>>(emptyMap())
    }
    var agendaRead by remember(desk, agendaDate, requestSession, requestRevision) {
        mutableStateOf<SeatAgendaCompletion?>(null)
    }
    val agendaBook = agendaRead?.book
    LaunchedEffect(desk, agendaDate, requestSession, requestRevision) {
        val fresh = try { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            desk.loadReservationBook(agendaDate)
        } } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { null }
        if (mode.dateAt(clock()) != agendaDate || sessionTick != requestSession ||
            agendaRevision != requestRevision) return@LaunchedEffect
        val today = clock().toLocalDate()
        agendaCache = agendaCache.filterKeys { it == today || it == today.plusDays(1) } +
            (agendaDate to (agendaCache[agendaDate] ?: SeatAgendaCache()).observe(agendaDate, fresh))
        agendaRead = SeatAgendaCompletion(fresh)
    }
    LaunchedEffect(sessionTick) {
        attemptedPlan = null
        attemptStartedAt = null
        writeOutcome = null
        receiptHidden = false
        officialFallback = null
    }
    LaunchedEffect(desk, finderDate, mode, sessionTick) {
        if (attemptedPlan?.date?.isBefore(liveNow.toLocalDate()) == true ||
            attemptedPlan?.date?.let { it != finderDate } == true) {
            attemptedPlan = null; writeOutcome = null; receiptHidden = false
        }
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
        successNotice: String? = null,
    ): Boolean {
        if (corrupt != null || !loaded || savePending > 0) return false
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
                val result = try { preferenceWrites.withLock { desk.savePreferences(prefs) } }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) {
                        notice = "暂时无法保存，原设置未改变"
                        return@launch
                    }
                when (result) {
                    SeatPreferencesSaveResult.Saved -> {
                        // One persisted preference snapshot owns the UI. Do not display an edited
                        // rule or schedule switch until the corresponding write has succeeded.
                        enabled = nextEnabled
                        candidates = nextCandidates
                        period = nextPeriod
                        notice = successNotice ?: if (syncSchedule)
                            if (nextEnabled) "自动预约已开启：" + desk.nextOpeningHint() else "自动预约已关闭"
                        else null
                        if (syncSchedule) {
                            try {
                                syncAuto()
                                exactAlarmGranted = exactAlarm()
                            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                            catch (_: Exception) { notice = "规则已保存，提醒状态待核对" }
                        }
                    }
                    is SeatPreferencesSaveResult.Rejected ->
                        notice = "没有保存：" + result.errors.joinToString("；") { it.message }
                }
            } finally { savePending-- }
        }
        return true
    }

    fun updateCandidateList(next: List<SeatKey>): Boolean {
        if (!loaded || corrupt != null || savePending > 0 || next == candidates) return false
        if (enabled && next.isEmpty()) {
            notice = "自动预约正在使用最后一个候选。请先关闭自动预约，再移除该座位。"
            return false
        }
        val added = (next - candidates.toSet()).singleOrNull()
        val removed = (candidates - next.toSet()).singleOrNull()
        val feedback = when {
            added != null -> "已加入第 ${next.indexOf(added) + 1} 顺位 · ${added.display}"
            removed != null -> "已移除 ${removed.display}"
            else -> null
        }
        return persist(nextCandidates = next, successNotice = feedback)
    }

    var checkingSchool by remember { mutableStateOf(false) }
    var checkInSubmitting by remember { mutableStateOf<SeatCheckInTarget?>(null) }
    var checkInOutcome by remember { mutableStateOf<SeatManualCheckInOutcome?>(null) }
    fun manualCheckIn(target: SeatCheckInTarget) {
        if (submitting || checkInSubmitting != null) return
        checkInSubmitting = target
        checkInOutcome = null
        scope.launch {
            val outcome = try {
                desk.checkInNow(clock(), target)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                SeatManualCheckInOutcome.RetryableFailed(target.date, target.seat, "", "暂时无法签到，请稍后重试")
            }
            checkInSubmitting = null
            checkInOutcome = outcome
            loadRecords()
            onBookingsChanged()
        }
    }
    val agendaEvidence = seatAgendaEvidence(finderDate, finderMinute, agendaRead,
        agendaCache[agendaDate] ?: SeatAgendaCache(), todayResult,
        localFailed = currentLocalRead?.failed == true, setupPending = !loaded, schoolRefreshPending = checkingSchool)
    val currentReceipt = bookingReceipt(attempt = attemptedPlan, outcome = writeOutcome, ledger = todayResult,
        attendance = attendanceStatus, submitting = submitting, now = liveNow, attemptStartedAt = attemptStartedAt,
        officialBook = agendaBook.takeIf { !checkingSchool && agendaRead != null },
        requireOfficialEvidence = true)
    val homeReceipt = currentReceipt?.takeIf { it.showOnFinder && (it.date == null || it.date == finderDate) }
    val schoolDate = liveNow.toLocalDate()
    val agenda = agendaEvidence.rows.map { row ->
        if (agendaEvidence.ready && !row.official) row.copy(statusLabel = "校方待核对") else row
    }
    val windows = agendaEvidence.windows
    val quota = agendaEvidence.quota
    val hasAgenda = mode.isManual && agenda.isNotEmpty()
    val finalReceipt = homeReceipt?.kind == ReceiptKind.CONFIRMED && !homeReceipt.requiresReconciliation
    val inactiveHistory = homeReceipt?.takeIf { it.isInactiveHistory(attemptedPlan != null || writeOutcome != null) }
    val showAttempt = homeReceipt != null && inactiveHistory == null && (!receiptHidden || homeReceipt.requiresReconciliation) &&
        (homeReceipt.kind != ReceiptKind.CONFIRMED || homeReceipt.requiresReconciliation)
    val access = SeatManualAccess.resolve(agendaEvidence, homeReceipt, submitting)
    val unsafeToConfirm = !access.mayQuery
    fun manualReadReady(): Boolean = mode.isManual && mode.dateAt(clock()) == agendaDate &&
        sessionTick == requestSession && agendaRevision == requestRevision &&
        !submitting && !checkingSchool && loaded && agendaEvidence.ready &&
        localRead?.let { it.date == agendaDate && it.session == requestSession &&
            !it.failed && it.result != null && it.result !is SeatTodayResult.Corrupt } == true
    fun retryAgenda() {
        if (submitting || checkingSchool) return
        agendaRevision++
        scope.launch { loadRecords() }
    }
    fun refreshSchool(date: LocalDate) {
        if (checkingSchool || date != mode.dateAt(clock())) return
        checkingSchool = true
        scope.launch {
            try {
                desk.refreshOfficialAttendance(date)
                loadRecords()
                onBookingsChanged()
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { notice = "暂时无法核对学校签到状态。" }
            finally { checkingSchool = false }
            // Even if attendance verification failed, a read-only reservation refresh can recover.
            agendaRevision++
        }
    }
    fun openLogin() {
        val reopenRecords = panel == FinderPanel.RECEIPT
        if (reopenRecords) {
            panel = null
            popups.dismiss("library.finder.RECEIPT")
        }
        val objectId = "seat.login"
        var enterTriggered = false
        fun refreshAfterLoginOnce() {
            if (enterTriggered) return
            enterTriggered = true
            scope.launch {
                try {
                    onEnter()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // 前台补跑失败不阻断已完成的登录流程。
                }
            }
        }
        fun afterLogin() {
            sessionTick++
            if (reopenRecords) panel = FinderPanel.RECEIPT
            refreshAfterLoginOnce()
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
                        onLoggedIn = {
                            sessionTick++
                            refreshAfterLoginOnce()
                        },
                    )
                },
            ),
        )
    }

    fun openOfficial(target: OfficialSeatTarget) {
        if (submitting || mode.isManual && (!access.mayQuery || !manualReadReady() || target.date != mode.dateAt(clock()))) return
        panel = null
        nav.resetMap()
        val id = "seat.official"
        fun refreshAfterOfficial() {
            sessionTick++
            agendaRevision++
            officialFallback = null
            manualQuery.clear()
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

    val snappedNow = if (useNow) (liveMinute + SeatRules.SLOT_MINUTES - 1) / SeatRules.SLOT_MINUTES else null
    LaunchedEffect(snappedNow, autoEnd, liveNow.toLocalDate()) {
        if (useNow && autoEnd) todayEndMinute = FinderWindow.defaultEnd(liveMinute) ?: SeatRules.DEFAULT_CLOSE_MINUTE
    }

    fun runTodayQuery() {
        val now = clock()
        if (!access.mayQuery || !manualReadReady() || !mode.canQueryAt(now)) return
        val owner = queryScope(now)
        val ticket = manualQuery.begin(owner) ?: return
        notice = null
        mapNotice = null
        officialFallback = null
        val minute = owner.mode.earliestMinute(now)
        if (owner.start < minute || owner.end <= owner.start ||
            (owner.useNow && FinderWindow.defaultEnd(minute) == null)) {
            manualQuery.complete(ticket, queryScope(clock()), SeatTodayQueryOutcome.Failed("当前时段已结束，请调整学习时段"))
            return
        }
        val request = TodayQueryRequest(
            date = owner.date, endMinute = owner.end, startMinute = owner.start,
            areaIds = owner.areas.toList(), nowMinute = if (owner.useNow) minute else null,
        )
        scope.launch {
            val outcome = try { desk.queryToday(request) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { SeatTodayQueryOutcome.Failed("无法取得实时状态，请重试") }
            val validFocus = (outcome as? SeatTodayQueryOutcome.Evaluated)?.result?.let { read ->
                focusedKey.takeIf { target ->
                    mapExpanded && read.accountCheckIssue == null && read.remainingQuota > 0 &&
                        (read.full + read.partial).any { it.key == target && it.segments.isNotEmpty() }
                }
            }
            if (!manualReadReady() || !manualQuery.complete(ticket, queryScope(clock()), outcome,
                    validFocus)) return@launch
            if (outcome is SeatTodayQueryOutcome.SessionRequired) {
                session = SeatSessionCheck(outcome.state, outcome.detail)
                onSessionChanged(outcome.state)
            }
        }
    }

    fun runReservationPreview() {
        if (candidates.isEmpty()) {
            notice = "请先在明天预约模式下放大地图，点座位加入全局候选项。"
            return
        }
        val owner = preview
        val request = owner.scope
        if (owner !== visiblePreview || request != previewScope(clock())) return
        val ticket = owner.begin() ?: return
        scope.launch {
            val outcome = try { desk.planReservation(request.date, request.period, request.candidates) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { SeatReservationQueryOutcome.QueryFailed("暂时无法查询，请重试") }
            val accepted = owner.finish(ticket, visiblePreview, previewScope(clock()), outcome) ?: return@launch
            if (accepted is SeatReservationQueryOutcome.SessionRequired) {
                session = SeatSessionCheck(accepted.state, accepted.detail)
                onSessionChanged(accepted.state)
            }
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
    val best = result?.let { (it.full + it.partial).firstOrNull { candidate -> candidate.segments.isNotEmpty() } }
    val presented = selectedResult ?: best
    val todayKinds = remember(result) {
        result?.let { (it.full + it.partial).filter { candidate -> candidate.segments.isNotEmpty() }
            .associate { candidate -> candidate.key to candidate.kind } }.orEmpty()
    }
    val preferredRanks = remember(candidates) { candidates.mapIndexed { i, key -> key to i + 1 }.toMap() }
    val validWindow = if (useNow) FinderWindow.defaultEnd(liveMinute) != null && todayEndMinute > alignStart(liveMinute)
        else todayStartMinute >= finderMinute && todayStartMinute < todayEndMinute
    val scopeLabel = if (todayAreaIds.size == SeatAreas.ALL.size) "五区" else "${todayAreaIds.size} 区"
    // Opening the general map starts at its full overview. Only an explicit seat
    // lookup/locator increments focusTick and moves the camera into detail.
    fun openMapOverview(key: SeatKey? = null) {
        key?.let { activeAreaId = it.areaId }
        if (key == null && mode.isManual && activeAreaId !in todayAreaIds)
            todayAreaIds.firstOrNull()?.let { activeAreaId = it }
        focusedKey = key
        focusTick = 0
        searchText = ""
        notice = null
        mapNotice = null
        nav.openMap()
    }
    fun locate(c: TodaySeatCandidate) {
        if (!manualQuery.choose(queryScope(clock()), c)) return
        selectCandidate(c.key)
        mapNotice = null
        nav.openMap()
    }
    fun verifiedMapCandidate(key: SeatKey?): TodaySeatCandidate? {
        if (key == null || !mode.isManual || !manualReadReady() || !access.mayQuery ||
            !validWindow || !manualOpen || result == null || result.remainingQuota <= 0 ||
            result.accountCheckIssue != null || result.nowNotBookableReason != null ||
            key.areaId !in result.knownAreas) return null
        return (result.full + result.partial).firstOrNull { it.key == key && it.segments.isNotEmpty() }
    }
    fun inspectMapKey(key: SeatKey, locate: Boolean = false) {
        if (locate) selectCandidate(key) else focusedKey = key
        val hit = verifiedMapCandidate(key)
        if (hit != null) manualQuery.choose(queryScope(clock()), hit)
        if (!mode.isManual) notice = null
        mapNotice = if (!mode.isManual || hit != null) null else when {
            !manualReadReady() -> "预约记录待核对"
            key.areaId !in todayAreaIds -> "该区域未在本次筛选内"
            result == null || key.areaId !in result.knownAreas -> "此区域余座未核实"
            result.accountCheckIssue != null -> "余座尚未核实"
            else -> "此座不符合所选时段"
        }
    }
    fun changeArea(area: edu.swun.aci.seat.SeatArea) {
        activeAreaId = area.id
        focusedKey = null
        searchText = ""
        notice = null
        mapNotice = null
        panel = null
    }
    val mapCaption = when {
        !agendaEvidence.ready && mode.isManual -> "预约记录待核对，地图只供浏览。"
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

    fun addSlot() {
        if (!access.add.enabled || !manualReadReady()) return
        suggestedWindow = windows?.firstOrNull { it.startMinute >= (agenda.firstOrNull()?.endMinute ?: 0) }
            ?: windows?.firstOrNull()
        panel = FinderPanel.TIME
    }
    var historyObservation by remember(desk, finderDate, sessionTick) {
        mutableStateOf<SeatAgendaCompletion?>(null)
    }
    var reviewReturnPanel by remember { mutableStateOf<FinderPanel?>(null) }
    fun openReview(candidate: TodaySeatCandidate) {
        if (!access.mayQuery || !manualReadReady()) return
        if (!manualQuery.choose(queryScope(clock()), candidate)) return
        reviewReturnPanel = panel.takeIf { it == FinderPanel.RESULTS }
        panel = FinderPanel.REVIEW
    }
    fun closePanel() {
        val exitingHistory = panel == FinderPanel.RECEIPT
        val observed = historyObservation
        val reconcile = exitingHistory && observed != null && sessionTick == requestSession &&
            mode.dateAt(clock()) == finderDate && agendaNeedsReconciliation(finderDate, agendaBook, observed.book)
        if (panel == FinderPanel.TIME) suggestedWindow = null
        panel = if (panel == FinderPanel.REVIEW) reviewReturnPanel else null
        reviewReturnPanel = null
        if (exitingHistory) {
            historyObservation = null
            if (reconcile) retryAgenda()
        }
    }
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
        access.add == SeatAddAccess.QUOTA_FULL || result != null && result.remainingQuota <= 0 -> FinderState.FULL
        access.add == SeatAddAccess.NO_INTERVAL -> FinderState.CLOSED
        canReview -> FinderState.CHOSEN
        result?.later?.isNotEmpty() == true -> FinderState.LATER
        todayOutcome is SeatTodayQueryOutcome.Failed || result?.knownAreas?.isEmpty() == true -> FinderState.RETRY
        result != null -> FinderState.CHANGE
        else -> FinderState.READY
    }
    var recordsDate by remember { mutableStateOf<LocalDate?>(null) }
    fun openRecords() {
        historyObservation = null
        recordsDate = null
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
        manualQuery.clear()
        receiptHidden = false; officialFallback = null
        addingSlot = false; suggestedWindow = null
        checkInOutcome = null
        mode = next; focusedKey = null; focusTick = 0; notice = null; mapNotice = null; nav.resetMap()
    }
    fun moveSeat(from: Int, to: Int) {
        if (from !in candidates.indices || to !in candidates.indices || from == to) return
        val next = candidates.toMutableList()
        val moved = next.removeAt(from)
        next.add(to, moved)
        updateCandidateList(next)
    }
    val surface = SeatManualPresentation.resolve(hasAgenda, addingSlot, agendaEvidence,
        homeReceipt, showAttempt, submitting,
        inactiveHistory != null && !todayLoading && todayOutcome == null && !receiptHidden)
    if (mode.isManual && !submitting && (!showAttempt || surface.agendaAttempt != null)) SeatReceiptResumeRefresh {
        if (finalReceipt) { attemptedPlan = null; writeOutcome = null }
        if (hasAgenda) refreshSchool(finderDate) else agendaRevision++
    }
    val recordsVisible = panel == FinderPanel.RECEIPT
    val closeRecords by rememberUpdatedState(::closePanel)
    SideEffect {
        nav.onRecordsBack = { closeRecords() }
        nav.settingsAvailable = !submitting && !mapExpanded && panel == null
    }
    DisposableEffect(nav) { onDispose { nav.onRecordsBack = null; nav.settingsAvailable = false } }
    val finderPrimary = when (state) {
        FinderState.CONNECT -> "用校园账号连接图书馆"
        FinderState.CHOSEN -> "预约 ${presented?.key?.seatNum.orEmpty()} 号座"
        FinderState.CLOSED -> "去明天选座"
        FinderState.BEFORE_OPEN -> "先选时段"
        FinderState.CHANGE -> "调整时段"
        FinderState.FULL -> "查看我的预约"
        FinderState.LATER -> "查看稍后空位"
        FinderState.RETRY -> "重新查座"
        FinderState.REPAIR -> "查看偏好设置"
        else -> "查询余座"
    }
    fun finderPrimaryAction() {
        when (state) {
            FinderState.CHOSEN -> presented?.let(::openReview)
            FinderState.CONNECT -> openLogin()
            FinderState.CHANGE -> panel = FinderPanel.TIME
            FinderState.FULL -> openRecords()
            FinderState.LATER -> panel = FinderPanel.RESULTS
            FinderState.REPAIR -> panel = FinderPanel.SETTINGS
            FinderState.CLOSED -> goMode(SeatMode.MANUAL_TOMORROW)
            FinderState.BEFORE_OPEN -> panel = FinderPanel.TIME
            else -> runTodayQuery()
        }
    }
    fun updateAreas(next: Set<String>) {
        if (next != todayAreaIds && manualReadReady()) {
            manualQuery.clear()
            todayAreaIds = next
            notice = null
        }
    }
    val scroll = rememberScrollState()
    val planState = rememberSaveableStateHolder()
    // Initial reads and direct user scroll do not animate. Receipt changes retain their scroll anchor.
    val reflow = !scroll.isScrollInProgress
    val pageInset = if (LocalConfiguration.current.screenWidthDp <= 365) 14.dp else 18.dp
    val shortViewport = LocalConfiguration.current.screenHeightDp <= 650
    Box(Modifier.fillMaxSize().background(AppColors.SeatWorkspace).navigationBarsPadding()) {
    Column(Modifier.fillMaxSize().then(if (mapExpanded) Modifier.clearAndSetSemantics {} else Modifier)) {
        Box(Modifier.fillMaxWidth().background(AppColors.Card).padding(horizontal = 8.dp)) { SeatModeTabs(mode, onMode = { next ->
            if (recordsVisible) closePanel()
            goMode(next)
        }, onRecords = { if (!recordsVisible) openRecords() }, enabled = !submitting,
            recordsSelected = recordsVisible) }
        if (recordsVisible) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = pageInset, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (mode.isManual && recordsDate == finderDate && currentReceipt != null && currentReceipt.date == finderDate &&
                    (inactiveHistory != null || hasAgenda && currentReceipt.kind in setOf(ReceiptKind.CONFIRMED, ReceiptKind.PARTIAL))) {
                    var showLocal by remember { mutableStateOf(false) }
                    SeatAgendaAction(if (showLocal) "收起本机回执" else "本机回执与签到详情", LineIcons.CARD,
                        Modifier.fillMaxWidth()) { showLocal = !showLocal }
                    ReflowSlot(visible = showLocal, modifier = Modifier.fillMaxWidth()) {
                        SeatBookingReceipt(currentReceipt, onRefresh = { refreshSchool(finderDate) }, refreshing = checkingSchool,
                            onCheckIn = ::manualCheckIn, checkInSubmitting = checkInSubmitting,
                            checkInOutcome = checkInOutcome)
                    }
                }
                SeatOfficialRecords(desk = desk, today = schoolDate, sessionRevision = sessionTick, onConnect = ::openLogin,
                    onBookObserved = { observedDay, observedSession, observedBook ->
                        if (panel == FinderPanel.RECEIPT && observedDay == clock().toLocalDate() &&
                            sessionTick == observedSession && mode.dateAt(clock()) == finderDate) {
                            historyObservation = SeatAgendaCompletion(observedBook)
                        }
                    },
                    onDateObserved = { if (panel == FinderPanel.RECEIPT) recordsDate = it })
                if (schoolAppUnavailable) SubNote("未能打开学习通，可手动进入官方预约页面。")
            }
            val recordsMode = when (recordsDate) {
                schoolDate -> SeatMode.TODAY
                schoolDate.plusDays(1) -> SeatMode.MANUAL_TOMORROW
                else -> null
            }
            val sameDay = recordsMode == mode && recordsDate == finderDate
            val recordBook = historyObservation?.book
            val recordReadComplete = (recordBook?.school as? SeatReservationsResult.Success)?.completePage == true
            val activeRecords = recordsDate?.let { date ->
                recordBook?.officialOn(date)?.any { it.status == SeatReservationRecord.STATUS_PENDING || it.isCheckedInStatus }
            } == true
            val goLabel = when {
                submitting || recordsMode == null -> null
                !sameDay -> "去订座"
                !agendaEvidence.ready -> if (agendaEvidence.phase == SeatAgendaPhase.CONNECT) "连接图书馆账号" else "核对预约"
                !access.add.enabled || !manualReadReady() -> null
                hasAgenda -> "添加时段"
                else -> "去订座"
            }
            val officialVisible = activeRecords || !recordReadComplete || recordsMode == null || goLabel == null
            fun leaveRecords() {
                val targetMode = recordsMode ?: return
                val previousSameDay = sameDay
                closePanel()
                if (!previousSameDay) goMode(targetMode)
                else when (goLabel) {
                    "连接图书馆账号" -> openLogin()
                    "添加时段" -> addSlot()
                    // Empty or unverified records return to the proper date workspace;
                    // that workspace owns the exact read gate and any subsequent request.
                }
            }
            Column(Modifier.fillMaxWidth().background(AppColors.Card)) {
                Spacer(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
                Box(Modifier.fillMaxWidth().padding(horizontal = pageInset, vertical = 8.dp)) {
                    @Composable fun Official(m: Modifier) {
                        SeatAgendaAction("学习通办理", LineIcons.DOOR, m, plain = true,
                            onClick = { schoolAppUnavailable = !onOpenSchoolApp() })
                    }
                    @Composable fun Go(m: Modifier) {
                        goLabel?.let { SeatAgendaAction(it, LineIcons.CAL, m, primary = true, plain = true, onClick = ::leaveRecords) }
                    }
                    when {
                        officialVisible && goLabel != null -> SeatAdaptivePair(equalWidth = true,
                            leading = { Official(it) }, trailing = { Go(it) })
                        officialVisible -> Official(Modifier.fillMaxWidth())
                        else -> Go(Modifier.fillMaxWidth())
                    }
                }
            }
        } else if (mode.isManual) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll)
                .padding(horizontal = pageInset, vertical = if (shortViewport) 6.dp else 14.dp),
                verticalArrangement = Arrangement.spacedBy(if (shortViewport) 8.dp else 12.dp)) {
                SeatManualFields(mode, ::goMode,
                    from = SeatRules.formatMinute(if (useNow) alignStart(liveMinute) else todayStartMinute),
                    until = SeatRules.formatMinute(todayEndMinute), selectedAreas = todayAreaIds,
                    enabled = !submitting, onTime = { panel = FinderPanel.TIME },
                    onAreas = ::updateAreas, showFilters = surface.primary == SeatPrimaryRegion.FINDER &&
                        state in setOf(FinderState.READY, FinderState.LOOKING, FinderState.CHOSEN), animateReflow = reflow)
                // The summary/card and recommendation body are siblings, never nested
                // size animations. Date identity only replaces content; history collapse must
                // move the recommendation heading and map button through intermediate positions.
                Column(Modifier.fillMaxWidth()) {
                    val needsVisibleHeader = surface.summary == SeatSummaryRegion.AGENDA ||
                        surface.primary in setOf(SeatPrimaryRegion.GATE, SeatPrimaryRegion.RECEIPT)
                    SeatGrowingRegion(modifier = Modifier.fillMaxWidth()
                        .heightIn(min = if (needsVisibleHeader) 72.dp else 0.dp), enabled = reflow) {
                        key(mode, finderDate) {
                            Column(Modifier.fillMaxWidth()) {
                                if (surface.summary != SeatSummaryRegion.NONE) {
                                    Column(Modifier.fillMaxWidth().padding(bottom =
                                        if (surface.primary != SeatPrimaryRegion.NONE) 12.dp else 0.dp)) {
                                        if (surface.summary == SeatSummaryRegion.AGENDA) {
                                            SeatDayAgenda(agenda, quota, access.add, isTomorrow = mode == SeatMode.MANUAL_TOMORROW,
                                                newReceipt = finalReceipt && agendaEvidence.ready &&
                                                    writeOutcome is BookingRunOutcome.Planned,
                                                onAdd = ::addSlot, onRecords = ::openRecords,
                                                onSchool = { schoolAppUnavailable = !onOpenSchoolApp() },
                                                onRefresh = {
                                                    when (agendaEvidence.phase) {
                                                        SeatAgendaPhase.READY -> refreshSchool(finderDate)
                                                        SeatAgendaPhase.CONNECT -> openLogin()
                                                        else -> retryAgenda()
                                                    }
                                                }, refreshing = checkingSchool, readPhase = agendaEvidence.phase,
                                                schoolUnavailable = schoolAppUnavailable)
                                            surface.agendaAttempt?.let { attempt ->
                                                Spacer(Modifier.height(12.dp))
                                                SeatBookingReceipt(receipt = attempt, initiallyCollapsed = true,
                                                    onOfficial = officialFallback?.takeIf { access.mayQuery }?.let { target ->
                                                        { openOfficial(target) }
                                                    },
                                                    onCheckIn = ::manualCheckIn,
                                                    checkInSubmitting = checkInSubmitting,
                                                    checkInOutcome = checkInOutcome)
                                            }
                                        }
                                        if (surface.summary == SeatSummaryRegion.ADD_CONTEXT) {
                                            SeatAgendaAction("已选 ${agenda.size} 段 · 查看安排", LineIcons.CAL,
                                                Modifier.fillMaxWidth()) { addingSlot = false }
                                        }
                                        if (surface.summary == SeatSummaryRegion.HISTORY && inactiveHistory != null) {
                                            SeatPastReceiptStrip(inactiveHistory, onRecords = ::openRecords)
                                        }
                                    }
                                }
                                if (surface.primary != SeatPrimaryRegion.NONE && surface.primary != SeatPrimaryRegion.FINDER) {
                                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        if (surface.primary == SeatPrimaryRegion.RECEIPT && homeReceipt != null) {
                                            SeatBookingReceipt(receipt = homeReceipt, onOfficial = officialFallback?.takeIf { agendaEvidence.ready }?.let { target ->
                                                { openOfficial(target) }
                                            }, refreshing = checkingSchool, onRefresh = if (!submitting && homeReceipt.kind in
                                                setOf(ReceiptKind.CONFIRMED, ReceiptKind.PARTIAL)) ({ refreshSchool(finderDate) }) else null,
                                                onCheckIn = ::manualCheckIn,
                                                checkInSubmitting = checkInSubmitting,
                                                checkInOutcome = checkInOutcome)
                                            if (!submitting && homeReceipt.kind in setOf(ReceiptKind.CONFIRMED, ReceiptKind.PARTIAL, ReceiptKind.UNVERIFIED, ReceiptKind.NEEDS_HUMAN)) {
                                                OfficialAppAction(schoolAppUnavailable) { schoolAppUnavailable = !onOpenSchoolApp() }
                                            }
                                            if (!submitting && !homeReceipt.blocksResubmit && agendaEvidence.ready) {
                                                FinderLink("重新找座") { if (manualReadReady()) { receiptHidden = true; notice = null; manualQuery.clear() } }
                                            }
                                            if (!submitting && !agendaEvidence.ready) {
                                                SeatAgendaGateCard(agendaEvidence.phase, mode == SeatMode.MANUAL_TOMORROW,
                                                    onRetry = ::retryAgenda, onConnect = ::openLogin)
                                            }
                                        } else if (surface.primary == SeatPrimaryRegion.SUBMITTING) {
                                            SubNote("正在提交预约，请勿重复操作。")
                                        } else if (surface.primary == SeatPrimaryRegion.GATE) {
                                            SeatAgendaGateCard(agendaEvidence.phase, mode == SeatMode.MANUAL_TOMORROW,
                                                onRetry = ::retryAgenda, onConnect = ::openLogin)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (surface.primary == SeatPrimaryRegion.FINDER) {
                        SeatGrowingRegion(modifier = Modifier.fillMaxWidth(), enabled = reflow) {
                            key(mode, finderDate) {
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            val showStatusFirst = state !in setOf(FinderState.READY, FinderState.LOOKING, FinderState.CHOSEN)
                            TodayFinderTicket(
                                state = state, candidate = presented,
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
                                choices = result?.let { it.full + it.partial }.orEmpty().filter { it.segments.isNotEmpty() },
                                queryTicket = (queryView as? SeatManualQueryState.Result)?.ticket,
                                onSelect = { candidate -> manualQuery.choose(queryScope(clock()), candidate) },
                                onLocate = { openMapOverview(presented?.key) },
                                onOthers = if (todayOutcome != null && state !in setOf(FinderState.CONNECT, FinderState.LATER, FinderState.CHOSEN))
                                    ({ panel = FinderPanel.RESULTS }) else null,
                            )
                            if (showStatusFirst) SeatFilterCard(
                                from = SeatRules.formatMinute(if (useNow) alignStart(liveMinute) else todayStartMinute),
                                until = SeatRules.formatMinute(todayEndMinute), selectedAreas = todayAreaIds,
                                enabled = !submitting, onTime = { panel = FinderPanel.TIME },
                                onAreas = ::updateAreas)
                                }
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
                        if (surface.primary != SeatPrimaryRegion.FINDER) MapPortal(mapArea) {
                            activeAreaId = mapArea.id
                            openMapOverview()
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            if (hostedNavigation == null) FinderLink("账户与设置") { panel = FinderPanel.SETTINGS }
                            if (surface.primary != SeatPrimaryRegion.FINDER && access.mayQuery && (!hasAgenda || addingSlot) &&
                                (homeReceipt == null || receiptHidden || inactiveHistory != null) && state != FinderState.READY)
                                FinderLink("改时段") { panel = FinderPanel.TIME }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            if (surface.primary == SeatPrimaryRegion.FINDER) {
                Column(Modifier.fillMaxWidth().background(AppColors.Card)) {
                    Spacer(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
                    Box(Modifier.fillMaxWidth().padding(horizontal = pageInset, vertical = if (shortViewport) 4.dp else 8.dp)) {
                        SeatFinderBottomAction(state, scopeLabel, finderPrimary,
                            loaded && todayResult != null && !todayLoading, ::finderPrimaryAction)
                    }
                }
            }
        } else {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                planState.SaveableStateProvider("plan") {
                    TomorrowPlanExperience(now = liveNow, period = period, candidates = candidates,
                        enabled = enabled, ready = loaded && corrupt == null, session = session?.state,
                        exactAlarmGranted = exactAlarmGranted, preview = preview.outcome, previewLoading = preview.busy,
                        onEditTime = { panel = FinderPanel.TIME }, onPickSeats = { openMapOverview(candidates.firstOrNull()) },
                        onLocate = { key -> selectCandidate(key); mapNotice = null; notice = null; nav.openMap() }, onMove = ::moveSeat,
                        onRemove = { key -> updateCandidateList(candidates - key) }, onPreview = ::runReservationPreview,
                        onSetEnabled = { value -> persist(nextEnabled = value, syncSchedule = true) },
                        onConnect = ::openLogin, onRecheck = { sessionTick++ }, onSettings = { panel = FinderPanel.SETTINGS },
                        notice = notice, onSearch = { panel = FinderPanel.SEARCH }, pendingChange = savePending > 0, pageInset = pageInset, showSettings = hostedNavigation == null)
                }
            }
        }
    }
    if (mapExpanded) {
        Box(Modifier.matchParentSize().background(AppColors.Scrim)
            .clickable { nav.backFromMap() }.clearAndSetSemantics {})
        val sheetShape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .fillMaxHeight(if (LocalConfiguration.current.screenHeightDp <= 650) .97f else .94f)
            .clip(sheetShape).background(AppColors.Card)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .padding(horizontal = pageInset, vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (mode.isManual) "座位地图" else "选择候选座位", Modifier.weight(1f), color = AppColors.Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp))
                    .semantics { contentDescription = "收起地图" }
                    .clickable { nav.backFromMap() }, contentAlignment = Alignment.Center) {
                    Text("×", fontSize = 26.sp, color = AppColors.Ink)
                }
            }
            SeatMapToolbar(activeArea, searchText,
                onNumberChange = { searchText = it.filter(Char::isDigit).take(3) },
                onArea = { panel = FinderPanel.AREA },
                onLocate = {
                    val n = SeatNumbers.normalizeForOrNull(activeArea, searchText)
                    if (n == null) {
                        focusedKey = null
                        mapNotice = "该区没有这个座号，请重新输入"
                    } else inspectMapKey(SeatKey(activeArea.roomId, n), locate = true)
                })
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().weight(1f)) {
                SeatMapView(
                    area = activeArea,
                    mode = if (mode.isManual) SeatMapMode.TODAY else SeatMapMode.TOMORROW,
                    preferredRanks = preferredRanks, todayKinds = if (mode.isManual && !agendaEvidence.ready) emptyMap() else todayKinds, focusedKey = focusedKey, focusTick = focusTick,
                    todayMapCaption = mapCaption,
                    todayAreaEvaluated = mode.isManual && agendaEvidence.ready && access.mayQuery && result?.let {
                        activeArea.id in it.knownAreas && it.nowNotBookableReason == null && it.accountCheckIssue == null &&
                            it.remainingQuota > 0 && validWindow && manualOpen
                    } == true,
                    onSeatTap = { key -> inspectMapKey(key) },
                    modifier = Modifier.fillMaxSize(),
                    topInset = 44.dp,
                    bottomInset = 50.dp,
                    showControls = true,
                )
            }
            Spacer(Modifier.height(7.dp))
            val focus = focusedKey?.takeIf { it.areaId == activeArea.id }
            if (mode.isManual) {
                val candidate = verifiedMapCandidate(focus)
                val focusText = focus?.let { "${it.seatNum} 号 · " }.orEmpty()
                val status = when {
                    candidate != null -> if (candidate.uncovered.isEmpty()) "全程可约"
                        else "部分可约 ${candidate.segments.first().startText}–${candidate.segments.last().endText}"
                    !agendaEvidence.ready -> "预约记录待核对"
                    mapNotice != null -> mapNotice.orEmpty()
                    result == null || activeArea.id !in result.knownAreas -> "余座待核实"
                    focus != null -> "此座不符合时段"
                    else -> "请选择座位"
                }
                Text(focusText + status, color = if (candidate != null) AppColors.OkInk else AppColors.Ink2,
                    fontSize = 13.sp)
                val secondary = if (candidate != null) "在列表中查看" else "返回列表"
                val canQueryMap = candidate == null && agendaEvidence.ready && access.mayQuery &&
                    validWindow && manualOpen && activeArea.id in todayAreaIds &&
                    (result == null || activeArea.id !in result.knownAreas)
                val extraLabel = when {
                    candidate != null -> "预约 ${candidate.key.seatNum} 号座"
                    agendaEvidence.phase == SeatAgendaPhase.CONNECT -> "连接图书馆账号"
                    !agendaEvidence.ready && agendaEvidence.phase != SeatAgendaPhase.CHECKING -> "重新核对"
                    canQueryMap -> if (todayLoading) "查询中…" else "查询余座"
                    else -> null
                }
                if (extraLabel != null) SeatAdaptivePair(equalWidth = true,
                    leading = { m -> SeatAgendaAction(secondary, LineIcons.CHEVRON_LEFT, m, plain = true) { nav.backFromMap() } },
                    trailing = { m -> FinderButton(extraLabel, m, enabled = !todayLoading) {
                        when {
                            candidate != null -> openReview(candidate)
                            agendaEvidence.phase == SeatAgendaPhase.CONNECT -> openLogin()
                            !agendaEvidence.ready -> retryAgenda()
                            canQueryMap -> runTodayQuery()
                        }
                    } })
                else FinderButton(secondary) { nav.backFromMap() }
            } else {
                val rank = focus?.let { candidates.indexOf(it) } ?: -1
                val status = when {
                    mapNotice != null -> mapNotice.orEmpty()
                    notice != null -> notice.orEmpty()
                    focus == null -> "请选择候选座位"
                    rank >= 0 -> "${focus.seatNum} 号 · ${if (rank == 0) "首选" else "备用 $rank"}"
                    else -> "${focus.seatNum} 号 · 未添加"
                }
                Text(status, color = AppColors.Ink2, fontSize = 13.sp)
                val readyToSave = focus != null && loaded && corrupt == null && savePending == 0
                if (focus != null) SeatAdaptivePair(equalWidth = true,
                    leading = { m -> SeatAgendaAction("完成", LineIcons.CHEVRON_LEFT, m, plain = true) { nav.backFromMap() } },
                    trailing = { m -> FinderButton(if (rank >= 0) "移除候选" else if (candidates.isEmpty()) "设为首选" else "加入备用",
                        m, enabled = readyToSave && !(enabled && rank >= 0 && candidates.size == 1)) {
                        val next = if (rank >= 0) candidates - focus else candidates + focus
                        updateCandidateList(next)
                    } })
                else FinderButton("完成") { nav.backFromMap() }
            }
        }
    }
    }

    fun submitCandidate(candidate: TodaySeatCandidate) {
        val fresh = clock()
        val activeQuery = manualQuery.current(queryScope(fresh)) as? SeatManualQueryState.Result ?: return
        val result = (activeQuery.outcome as? SeatTodayQueryOutcome.Evaluated)?.result
        if (activeQuery.selected != candidate || !manualReadReady() || result == null || result.accountCheckIssue != null || unsafeToConfirm || submitting) return
        if (!mode.canQueryAt(fresh) || result.date != mode.dateAt(fresh) || candidate.startMinute < mode.earliestMinute(fresh)) {
            notice = "预约窗口已过，请重新查询"; manualQuery.clear(); panel = null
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
            manualQuery.clear()
            onBookingsChanged()
            val confirmed = returned?.segments?.any { it.status == SegmentStatus.RESERVED } == true ||
                (outcome is BookingRunOutcome.NeedsHuman && run {
                    // An interrupted multi-segment booking may retain a verified first segment.
                    // Only use fresh, same-attempt evidence accepted by the receipt projection.
                    val latestLocal = loadRecords()
                    bookingReceipt(attempt = plan, outcome = outcome, ledger = latestLocal,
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
    val timeSelection = remember(sheet, mode) { SeatTimeSelection() }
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
                manualQuery.clear()
            }
            if (draft != SeatTimeDraft(useNow, autoEnd, todayStartMinute, todayEndMinute, todayAreaIds))
                manualQuery.clear()
            suggestedWindow = null
            useNow = draft.useNow
            autoEnd = draft.autoEnd
            todayStartMinute = draft.startMinute
            todayEndMinute = draft.endMinute
            todayAreaIds = draft.areaIds
        } else {
            val next = StudyPeriod.ofOrNull(draft.startMinute, draft.endMinute) ?: return
            if (next != period) {
                val reopen = enabled
                if (!persist(nextEnabled = false, nextPeriod = next, syncSchedule = reopen,
                        successNotice = if (reopen) "规则已修改，请重新开启自动预约。" else null)) return
            }
        }
        panel = null
    }
    // A retained outgoing request outlives this composition. Capture display values, not
    // delegates to the live query state that the booking coroutine clears after submission.
    val reviewCandidateSnapshot = selectedResult.takeIf { sheet == FinderPanel.REVIEW }
    val reviewOutcomeSnapshot = todayOutcome.takeIf { sheet == FinderPanel.REVIEW }
    val reviewTomorrowSnapshot = mode == SeatMode.MANUAL_TOMORROW
    val reviewSubmittingSnapshot = submitting
    fun reviewActive(): Boolean = panel == FinderPanel.REVIEW &&
        popups.current?.objectId == finderSheetId(FinderPanel.REVIEW)

    if (sheet != null && sheet != FinderPanel.RECEIPT) FinderSheet(
        sheet,
        onClose = { if (sheet != FinderPanel.REVIEW || panel == FinderPanel.REVIEW) closePanel() },
        actions = when (sheet) {
            FinderPanel.TIME -> ({
                val draft = timeDraft
                SeatTimeFooter(draft, if (mode.isManual) finderMinute else 0, enabled = draft != null &&
                    (if (mode.isManual) draft.valid(finderMinute) && !draftConflicts else savePending == 0),
                    selection = timeSelection, conflict = draftConflicts, onApply = ::applyTime)
            })
            FinderPanel.REVIEW -> ({
                val interactive = reviewActive()
                val candidate = if (interactive) selectedResult else reviewCandidateSnapshot
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FinderLink("取消", enabled = interactive, interactive = interactive) {
                        if (reviewActive()) closePanel()
                    }
                    FinderButton(if (!interactive) "正在关闭…" else if (submitting) "正在提交…" else "确认预约",
                        Modifier.weight(1f),
                        enabled = interactive && !submitting && !unsafeToConfirm && result?.accountCheckIssue == null &&
                            candidate?.segments?.isNotEmpty() == true, interactive = interactive) {
                        if (reviewActive()) candidate?.let(::submitCandidate)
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
                    FinderButton(if (k in candidates) "从全局顺位移除" else "加入全局顺位", enabled = k != null && loaded && corrupt == null && savePending == 0) {
                        if (k != null) {
                            val next = if (k in candidates) candidates - k else candidates + k
                            if (updateCandidateList(next)) {
                                selectCandidate(k)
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
                        inspectMapKey(SeatKey(activeArea.roomId, n), locate = true)
                        nav.openMap()
                    }
                }
            }
            FinderPanel.TIME -> {
                val draft = timeDraft
                if (draft != null) SeatTimeEditor(draft, if (mode.isManual) finderMinute else 0, allowNow = mode == SeatMode.TODAY,
                    multiMode = hasAgenda || (mode.isManual && finalReceipt),
                    freeWindows = if (hasAgenda) windows else null, selection = timeSelection,
                    onChange = { timeDraft = it })
            }
            FinderPanel.RESULTS, FinderPanel.REVIEW -> {
                val review = sheet == FinderPanel.REVIEW
                val interactive = !review || reviewActive()
                val candidate = if (!review) null else if (interactive) selectedResult else reviewCandidateSnapshot
                if (review && candidate == null) {
                    SubNote(if (interactive) "方案已失效，请返回重新查询。" else "正在关闭预约确认。")
                } else {
                    TodayDrawerContent(
                            outcome = if (interactive) todayOutcome else reviewOutcomeSnapshot,
                            isTomorrow = if (interactive) mode == SeatMode.MANUAL_TOMORROW else reviewTomorrowSnapshot,
                            loading = todayLoading,
                            focusedResult = candidate,
                            submitting = if (interactive) submitting else reviewSubmittingSnapshot,
                            interactive = interactive,
                            officialEnabled = access.mayQuery,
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
                                val active = manualQuery.current(queryScope(clock())) as? SeatManualQueryState.Result
                                val current = (active?.outcome as? SeatTodayQueryOutcome.Evaluated)?.result
                                if (current != null && candidate in current.all &&
                                    (!review || reviewActive() && active.selected == candidate)) {
                                    openOfficial(OfficialSeatTarget(candidate.key, current.date))
                                }
                            },
                        )

                }
            }
            FinderPanel.RECEIPT -> Unit // Rendered in the records workspace above.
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
    interactive: Boolean = true,
    officialEnabled: Boolean = true,
    onLocate: (TodaySeatCandidate) -> Unit,
    onReview: (TodaySeatCandidate) -> Unit,
    onOfficial: (TodaySeatCandidate) -> Unit,
) {
    if (focusedResult != null) {
        val result = (outcome as? SeatTodayQueryOutcome.Evaluated)?.result
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(AppColors.Card)
            .padding(horizontal = 15.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${if (interactive) "确认预约" else "预约方案"} · ${focusedResult.key.display}", fontSize = 16.sp, lineHeight = 22.sp,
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
        if (!submitting) FinderLink(if (interactive) "在学校官方页面继续" else "正在关闭预约确认",
            enabled = interactive && officialEnabled, interactive = interactive) {
                if (interactive && officialEnabled) onOfficial(focusedResult)
            }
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
