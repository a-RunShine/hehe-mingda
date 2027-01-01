package edu.swun.aci.seat

import java.time.LocalDate
import java.time.LocalDateTime

/** 一次会话检查的结果：状态 + 给用户看的平实原因（可能为空）。 */
data class SeatSessionCheck(
    val state: SeatSessionState,
    val detail: String? = null,
)

/** 「查看余座与预览方案」的完整结果：一次调用完成偏好校验、会话确认、只读查询与选座分段。 */
sealed interface SeatPreviewResult {
    data class Planned(val date: LocalDate, val plan: DayPlan) : SeatPreviewResult
    data class NoUsableSeat(
        val date: LocalDate,
        val room: SeatRoom,
        val studyPeriod: StudyPeriod,
        val reason: NoSeatReason,
    ) : SeatPreviewResult
    data class InvalidPreferences(val errors: List<SeatPreferenceError>) : SeatPreviewResult
    data class CorruptPreferences(val reason: String) : SeatPreviewResult
    data class SessionRequired(val state: SeatSessionState, val detail: String?) : SeatPreviewResult
    data class QueryFailed(val message: String) : SeatPreviewResult
}

/** 今天找座查询的显式结果。 */
sealed interface SeatTodayQueryOutcome {
    data class Evaluated(val result: TodaySearchResult) : SeatTodayQueryOutcome
    data class SessionRequired(val state: SeatSessionState, val detail: String?) : SeatTodayQueryOutcome
    data class CorruptPreferences(val reason: String) : SeatTodayQueryOutcome
    data class Failed(val message: String) : SeatTodayQueryOutcome
}

/** 明天预约方案预览的显式结果（只读，不提交）。 */
sealed interface SeatReservationQueryOutcome {
    data class Planned(
        val plan: DayPlan,
        val chosen: SeatKey,
        val fullCover: Boolean,
        val runStartMinute: Int,
        val runEndMinute: Int,
        val unknownAreas: List<AreaDayAvailability.Unknown>,
        val existingReservedCount: Int,
        val remainingQuota: Int,
    ) : SeatReservationQueryOutcome

    data class NoUsableSeat(
        val date: LocalDate,
        val studyPeriod: StudyPeriod,
        val reason: NoSeatReason,
        val unknownAreas: List<AreaDayAvailability.Unknown> = emptyList(),
    ) : SeatReservationQueryOutcome

    data class Invalid(val errors: List<SeatPreferenceError>) : SeatReservationQueryOutcome
    data class SessionRequired(val state: SeatSessionState, val detail: String?) : SeatReservationQueryOutcome
    data class QueryFailed(val message: String) : SeatReservationQueryOutcome
}

/** 页面读取「最近一次预约执行结果」的结果：严格区分缺失与损坏。 */
sealed interface SeatTodayResult {
    data object Missing : SeatTodayResult
    data class Present(val record: SeatLedgerRecord) : SeatTodayResult
    data class Corrupt(val reason: String) : SeatTodayResult
}

/** 页面读取「签到 / 签退状态」的只读投影：严格区分缺失与损坏。 */
sealed interface SeatAttendanceStatus {
    data object Missing : SeatAttendanceStatus
    data class Present(val groups: List<SeatAttendanceGroupView>) : SeatAttendanceStatus {
        /** 由核心投影按统一身份查找覆盖指定预约段的连续组（UI 不再重写匹配逻辑，#116 S9）。 */
        fun findGroupFor(segment: ReservationSegment): SeatAttendanceGroupView? =
            SeatAttendancePlanner.findGroupFor(groups, segment)
    }
    data class Corrupt(val reason: String) : SeatAttendanceStatus
}

/**
 * 图书馆座位的深模块接口（Issue #107 阶段 1）。
 *
 * 页面、设置入口与后续的自动预约只跨这个接口：
 * - 偏好读写 / 重置（缺失用默认，损坏显式报错）；
 * - 超星会话检查（Cookie + 实际只读探测）与退出；
 * - 一次 [previewPlan] 完成「读偏好 → 校验 → 确认会话 → 只读查余座 → 选座分段」，
 *   返回可渲染的 [SeatPreviewResult]。
 *
 * 外部座位接口、偏好存储、超星 Cookie 容器与时钟都从构造参数注入；内部实现可以拆分，
 * 但都不出现在调用方与测试的接口上。
 */
interface SeatDesk {

    suspend fun loadPreferences(): SeatPreferencesLoad

    suspend fun savePreferences(preferences: SeatPreferences): SeatPreferencesSaveResult

    suspend fun resetPreferences()

    /** 检查超星会话：没有 Cookie 直接未登录；有 Cookie 时以一次实际只读请求为准。 */
    suspend fun checkSession(): SeatSessionCheck

    /** 退出超星：只清超星独立白名单 Cookie，不碰其它校园会话。 */
    suspend fun signOutChaoxing(): ChaoxingClearOutcome

    /**
     * 只读预览：不提交任何预约。
     *
     * [date] 为 null 时取「下一次 18:00 开放对应的预约日」。
     */
    suspend fun previewPlan(date: LocalDate? = null): SeatPreviewResult

    /** 今天找座：五区整房批量查询 + 从指定起点算连续可坐（只读，不下单）。 */
    suspend fun queryToday(request: TodayQueryRequest): SeatTodayQueryOutcome

    /** 明天预约方案预览：五区共用全局有序候选，只读，不提交。 */
    suspend fun planReservation(
        date: LocalDate,
        studyPeriod: StudyPeriod,
        candidates: List<SeatKey>,
    ): SeatReservationQueryOutcome

    /** 用户确认后的提交入口：与自动预约共用并发锁、账本与逐段提交状态机。 */
    suspend fun submitConfirmedPlan(
        plan: DayPlan,
        now: LocalDateTime = LocalDateTime.now(),
    ): BookingRunOutcome = BookingRunOutcome.NeedsHuman("当前不支持确认提交")

    /** 从西南民族大学图书馆的机构入口发起校园统一认证，随后返回原阅览室。 */
    fun loginEntryUrl(): String

    /** 下一次 18:00 开放预约的平实中文说明。 */
    fun nextOpeningHint(): String

    /**
     * 最近一次预约执行结果（今天或明天的目标日账本里更新时间较新的那条）。
     *
     * 页面只渲染返回的账本，不自己拼规则；账本损坏时显式返回 [SeatTodayResult.Corrupt]。
     */
    suspend fun loadTodayResult(): SeatTodayResult

    /** Official account history plus separate local receipts. No writes, including attendance. */
    suspend fun loadReservationBook(today: LocalDate): SeatRecordBook

    suspend fun loadResultFor(date: LocalDate): SeatTodayResult = when (val latest = loadTodayResult()) {
        is SeatTodayResult.Present -> if (latest.record.date == date) latest else SeatTodayResult.Missing
        else -> latest
    }

    /**
     * 今日附近（昨天 / 今天 / 明天账本）所有已预约连续组的签到 / 签退状态与下一次自动动作提示。
     *
     * 纯只读投影，规则（合并、窗口、状态文案）全部在 `:core-seat`；页面只渲染。
     */
    suspend fun loadAttendanceStatus(): SeatAttendanceStatus

    /** 用户回到官方页面之后只读核验，不从预约或设备时钟推断到场。 */
    suspend fun refreshOfficialAttendance(date: LocalDate) = Unit

    /** 页面「立即签到」：只在窗口内且需要签到的连续组可用，与自动签到共用同一套逻辑与串行锁。 */
    suspend fun checkInNow(
        now: LocalDateTime = LocalDateTime.now(),
        target: SeatCheckInTarget,
    ): SeatManualCheckInOutcome = SeatManualCheckInOutcome.Failed(null, null, null, "当前不支持立即签到")
}

/**
 * [SeatDesk] 的唯一真实实现：规则、解析与状态转换都在核心模块内完成。
 *
 * @param preferencesPort 偏好存储端口（App 侧独立 SharedPreferences 文件，测试用内存实现）
 * @param readPort 只读座位接口端口（生产为 [ChaoxingSeatReadAdapter]，测试用假实现）
 * @param session 超星会话端口（生产为 [ChaoxingSession] + CookieManager 适配器，测试用内存实现）
 * @param clock 时钟端口；预览日期、会话探测日期与开放提示都从这里取
 * @param room 首期阅览室（模型保留通用 id / 名称）
 */
class DefaultSeatDesk(
    private val preferencesPort: SeatPreferencesPort,
    private val readPort: SeatReadPort,
    private val session: ChaoxingSessionPort,
    private val ledgerPort: SeatLedgerPort,
    private val clock: () -> LocalDateTime = { LocalDateTime.now() },
    private val room: SeatRoom = SeatRooms.NAN_GUAN_2F_B,
    private val writePort: SeatWritePort? = null,
    private val notifier: SeatNotifier = SeatNotifier { },
    private val snapshotPort: SeatOfficialSnapshotPort = InMemorySeatOfficialSnapshotPort(),
) : SeatDesk {

    private val store = SeatPreferencesStore(preferencesPort)
    private val ledger = SeatLedgerStore(ledgerPort)
    private val snapshotStore = SeatOfficialSnapshotStore(snapshotPort)
    private val attendanceRunner by lazy {
        OfficialSeatAttendance(readPort, ledger, notifier::notify, writePort, snapshotPort)
    }
    private val automation by lazy {
        writePort?.let { write ->
            DefaultSeatAutomation(
                preferencesPort = preferencesPort,
                readPort = readPort,
                writePort = write,
                ledgerPort = ledgerPort,
                notifier = notifier,
                clock = clock,
                room = room,
                snapshotPort = snapshotPort,
            )
        }
    }

    override suspend fun loadPreferences(): SeatPreferencesLoad = store.load()

    override suspend fun savePreferences(preferences: SeatPreferences): SeatPreferencesSaveResult =
        store.save(preferences)

    override suspend fun resetPreferences() {
        store.reset()
    }

    override suspend fun checkSession(): SeatSessionCheck = probeSession()

    override suspend fun signOutChaoxing(): ChaoxingClearOutcome = session.clear()

    override fun loginEntryUrl(): String =
        SwunLibraryLogin.entry(room.id, SeatRules.nextOpeningTargetDate(clock()))

    override fun nextOpeningHint(): String = SeatRules.nextOpeningHint(clock())

    override suspend fun loadResultFor(date: LocalDate): SeatTodayResult = when (val load = ledger.load(date)) {
        is SeatLedgerLoad.Loaded -> SeatTodayResult.Present(load.record)
        is SeatLedgerLoad.Corrupt -> SeatTodayResult.Corrupt(load.reason)
        SeatLedgerLoad.Missing -> SeatTodayResult.Missing
    }

    override suspend fun loadReservationBook(today: LocalDate): SeatRecordBook {
        val school = if (!session.hasCookie()) SeatReservationsResult.SessionExpired("尚未连接图书馆账号")
            else try { readPort.myReservations(today) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { SeatReservationsResult.TransportFailed("暂时读不到学习通预约") }
        if (school is SeatReservationsResult.Success && school.completePage && school.date == today) {
            snapshotStore.recordOfficialList(today, school, clock())
        }
        val dates = ledgerPort.savedDates() + today + today.plusDays(1)
        return SeatRecordBook.of(school, dates.associateWith { loadResultFor(it) })
    }

    override suspend fun loadTodayResult(): SeatTodayResult {
        val today = clock().toLocalDate()
        var latest: SeatLedgerRecord? = null
        for (date in listOf(today, today.plusDays(1))) {
            when (val load = ledger.load(date)) {
                is SeatLedgerLoad.Corrupt -> return SeatTodayResult.Corrupt(load.reason)
                SeatLedgerLoad.Missing -> Unit
                is SeatLedgerLoad.Loaded -> {
                    if (latest == null || load.record.updatedAt.isAfter(latest.updatedAt)) {
                        latest = load.record
                    }
                }
            }
        }
        val record = latest ?: return SeatTodayResult.Missing
        return SeatTodayResult.Present(record)
    }

    override suspend fun loadAttendanceStatus(): SeatAttendanceStatus {
        val now = clock()
        val today = now.toLocalDate()
        val window = ledger.loadAround(today)
        if (window is SeatLedgerWindow.Corrupt) {
            return SeatAttendanceStatus.Corrupt(window.reason)
        }
        val records = (window as SeatLedgerWindow.Loaded).records
        val snapshots = snapshotStore.loadAround(today)
        val dates = (records.keys + snapshots.keys).distinct().sorted()
        val segments = mutableListOf<ReservationSegment>()
        val attendance = mutableListOf<SeatAttendanceRecord>()
        for (date in dates) {
            val record = records[date]
            val merged = SeatOfficialSnapshotStore.mergeCandidates(
                date = date,
                ledgerSegments = record?.segments.orEmpty(),
                ledgerAttendance = record?.attendance.orEmpty(),
                snapshot = snapshots[date],
            )
            segments += merged.segments
            attendance += merged.attendance
        }
        val groups = SeatAttendancePlanner.project(segments, attendance, now)
        return if (groups.isEmpty()) SeatAttendanceStatus.Missing else SeatAttendanceStatus.Present(groups)
    }

    override suspend fun refreshOfficialAttendance(date: LocalDate) {
        attendanceRunner.refresh(clock(), date)
    }

    override suspend fun checkInNow(now: LocalDateTime, target: SeatCheckInTarget): SeatManualCheckInOutcome {
        if (writePort == null) return SeatManualCheckInOutcome.Failed(null, null, null, "当前没有可用的签到通道")
        return attendanceRunner.checkInNow(now, target)
    }

    override suspend fun previewPlan(date: LocalDate?): SeatPreviewResult {
        val preferences = when (val load = store.load()) {
            is SeatPreferencesLoad.Loaded -> load.preferences
            SeatPreferencesLoad.Missing -> SeatPreferences.DEFAULT
            is SeatPreferencesLoad.Corrupt -> return SeatPreviewResult.CorruptPreferences(load.reason)
        }
        val errors = SeatPreferencesValidator.validate(preferences, requireCandidates = true)
        if (errors.isNotEmpty()) return SeatPreviewResult.InvalidPreferences(errors)

        if (!session.hasCookie()) {
            return SeatPreviewResult.SessionRequired(
                SeatSessionState.NOT_LOGGED_IN,
                "还没有登录超星，请先点「登录超星」完成学校统一认证",
            )
        }
        val targetDate = date ?: SeatRules.nextOpeningTargetDate(clock())
        return when (
            val result = readPort.readDay(
                SeatDayRequest(
                    roomId = preferences.room.id,
                    date = targetDate,
                    candidateSeats = preferences.candidateSeats,
                ),
            )
        ) {
            is SeatReadResult.Success -> when (
                val outcome = SeatPlanner.plan(targetDate, preferences, result.availabilities)
            ) {
                is SeatPlanOutcome.Planned -> SeatPreviewResult.Planned(targetDate, outcome.plan)
                is SeatPlanOutcome.NoUsableSeat -> SeatPreviewResult.NoUsableSeat(
                    date = targetDate,
                    room = outcome.room,
                    studyPeriod = outcome.studyPeriod,
                    reason = outcome.reason,
                )
                is SeatPlanOutcome.Invalid -> SeatPreviewResult.InvalidPreferences(outcome.errors)
            }
            is SeatReadResult.SessionExpired ->
                SeatPreviewResult.SessionRequired(SeatSessionState.EXPIRED, result.message)
            is SeatReadResult.BusinessError -> SeatPreviewResult.QueryFailed(result.message)
            is SeatReadResult.TransportFailed -> SeatPreviewResult.QueryFailed(result.message)
        }
    }

    override suspend fun queryToday(request: TodayQueryRequest): SeatTodayQueryOutcome {
        val preferences = when (val load = store.load()) {
            is SeatPreferencesLoad.Loaded -> load.preferences
            SeatPreferencesLoad.Missing -> SeatPreferences.DEFAULT
            is SeatPreferencesLoad.Corrupt -> return SeatTodayQueryOutcome.CorruptPreferences(load.reason)
        }
        if (!session.hasCookie()) {
            return SeatTodayQueryOutcome.SessionRequired(
                SeatSessionState.NOT_LOGGED_IN,
                "还没有登录超星，请先点「登录超星」完成学校统一认证",
            )
        }
        val areas = request.areaIds.distinct().mapNotNull { SeatAreas.byIdOrNull(it) }
        val availabilities = mutableListOf<AreaDayAvailability>()
        for (area in areas) {
            val result = readPort.readAreaDay(SeatAreaDayRequest(area.roomId, request.date))
            availabilities += when (result) {
                is RoomDayReadResult.Known -> result.availability
                is RoomDayReadResult.Unknown -> result.availability
            }
        }
        if (availabilities.isNotEmpty() && availabilities.all { it is AreaDayAvailability.Unknown }) {
            val firstSession = availabilities.filterIsInstance<AreaDayAvailability.Unknown>()
                .firstOrNull { it.reason == AreaUnknownReason.SESSION_EXPIRED }
            if (firstSession != null) {
                return SeatTodayQueryOutcome.SessionRequired(SeatSessionState.EXPIRED, firstSession.detail)
            }
        }
        val book = inspectDay(request.date)
        val quota = book.capacity(request.date)
        val favorites = request.favoriteKeys + preferences.resolvedCandidates().toSet()
        val result = SeatFiveAreaPlanner.planToday(
            request = request.copy(favoriteKeys = favorites),
            availabilities = availabilities,
            existingReservedCount = (quota as? SeatQuota.Known)?.used ?: SeatRules.MAX_SIMULTANEOUS_RESERVATIONS,
        )
        if (quota is SeatQuota.Unknown) return SeatTodayQueryOutcome.Evaluated(result.copy(accountCheckIssue = quota.reason))
        book.overlapMessage(request.date, result.effectiveStartMinute, request.endMinute)?.let {
            return SeatTodayQueryOutcome.Failed(it)
        }
        return SeatTodayQueryOutcome.Evaluated(result)
    }

    override suspend fun planReservation(
        date: LocalDate,
        studyPeriod: StudyPeriod,
        candidates: List<SeatKey>,
    ): SeatReservationQueryOutcome {
        if (!session.hasCookie()) {
            return SeatReservationQueryOutcome.SessionRequired(
                SeatSessionState.NOT_LOGGED_IN,
                "还没有登录超星，请先点「登录超星」完成学校统一认证",
            )
        }
        val roomIds = candidates.map { it.roomId }.distinct()
        val availabilities = mutableListOf<AreaDayAvailability>()
        for (roomId in roomIds) {
            val result = readPort.readAreaDay(SeatAreaDayRequest(roomId, date))
            availabilities += when (result) {
                is RoomDayReadResult.Known -> result.availability
                is RoomDayReadResult.Unknown -> result.availability
            }
        }
        if (availabilities.isNotEmpty() && availabilities.all { it is AreaDayAvailability.Unknown }) {
            val firstSession = availabilities.filterIsInstance<AreaDayAvailability.Unknown>()
                .firstOrNull { it.reason == AreaUnknownReason.SESSION_EXPIRED }
            if (firstSession != null) {
                return SeatReservationQueryOutcome.SessionRequired(SeatSessionState.EXPIRED, firstSession.detail)
            }
            val message = availabilities.filterIsInstance<AreaDayAvailability.Unknown>()
                .joinToString("；") { it.detail ?: it.reason.label }
            return SeatReservationQueryOutcome.QueryFailed(message.ifBlank { "余座查询失败" })
        }
        val book = inspectDay(date)
        val quota = book.capacity(date)
        if (quota is SeatQuota.Unknown) return SeatReservationQueryOutcome.QueryFailed(quota.reason)
        book.overlapMessage(date, studyPeriod.startMinute, studyPeriod.endMinute)?.let {
            return SeatReservationQueryOutcome.QueryFailed(it)
        }
        val existingReserved = (quota as SeatQuota.Known).used
        return when (
            val outcome = SeatFiveAreaPlanner.planReservation(
                date = date,
                studyPeriod = studyPeriod,
                candidates = candidates,
                availabilities = availabilities,
                existingReservedCount = existingReserved,
            )
        ) {
            is ReservationPlanOutcome.Planned -> SeatReservationQueryOutcome.Planned(
                plan = outcome.plan,
                chosen = outcome.chosen,
                fullCover = outcome.fullCover,
                runStartMinute = outcome.runStartMinute,
                runEndMinute = outcome.runEndMinute,
                unknownAreas = outcome.unknownAreas,
                existingReservedCount = outcome.existingReservedCount,
                remainingQuota = outcome.remainingQuota,
            )
            is ReservationPlanOutcome.NoUsableSeat -> SeatReservationQueryOutcome.NoUsableSeat(
                outcome.date,
                outcome.studyPeriod,
                outcome.reason,
                outcome.unknownAreas,
            )
            is ReservationPlanOutcome.Invalid -> SeatReservationQueryOutcome.Invalid(outcome.errors)
        }
    }

    override suspend fun submitConfirmedPlan(plan: DayPlan, now: LocalDateTime): BookingRunOutcome {
        val runner = automation ?: return BookingRunOutcome.NeedsHuman("当前没有可用的预约提交通道")
        return runner.submitConfirmedPlan(plan, now)
    }

    private suspend fun inspectDay(date: LocalDate) = SeatRecordBook.of(
        readPort.safeReservationQuota(date), mapOf(date to loadResultFor(date)))

    private suspend fun probeSession(): SeatSessionCheck {
        if (!session.hasCookie()) {
            return SeatSessionCheck(SeatSessionState.NOT_LOGGED_IN, "还没有登录超星")
        }
        val probe = readPort.readDay(
            SeatDayRequest(
                roomId = room.id,
                date = clock().toLocalDate(),
                candidateSeats = listOf("001"),
            ),
        )
        val state = SeatSessionEvaluator.evaluate(true, probe)
        val detail = when (probe) {
            is SeatReadResult.Success -> null
            is SeatReadResult.SessionExpired -> probe.message
            is SeatReadResult.BusinessError -> probe.message
            is SeatReadResult.TransportFailed -> probe.message
        }
        return SeatSessionCheck(state, detail)
    }
}
