package edu.swun.aci.seat

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex

/**
 * 18:00 自动预约的默认编排实现（Issue #107 阶段 2）。
 *
 * 规则全部在这里：读取最新偏好 → 幂等读取 / 恢复账本 → 18:00–18:03 窗口内重试查余座 →
 * 选座分段 → 逐段提交 → 传输失败先核验再决定是否补提一次 → 座位被占仅在尚未成功时换候选 →
 * 账本持久化 → 按结果分类发安静 / 高优通知。调度器与页面只调 [runBooking] 与
 * [advanceAttendance]，不重算任何规则。
 */
class DefaultSeatAutomation(
    preferencesPort: SeatPreferencesPort,
    private val readPort: SeatReadPort,
    private val writePort: SeatWritePort,
    ledgerPort: SeatLedgerPort,
    private val notifier: SeatNotifier,
    private val clock: () -> LocalDateTime = { LocalDateTime.now() },
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
    private val room: SeatRoom = SeatRooms.NAN_GUAN_2F_B,
) : SeatAutomation {

    private val store = SeatPreferencesStore(preferencesPort)
    private val ledger = SeatLedgerStore(ledgerPort)

    override suspend fun runBooking(now: LocalDateTime): BookingRunOutcome {
        if (!bookingGate.tryLock()) return BookingRunOutcome.AlreadyRunning
        try {
            return runBookingLocked(now)
        } finally {
            bookingGate.unlock()
        }
    }

    private suspend fun runBookingLocked(now: LocalDateTime): BookingRunOutcome {
        val runDate = now.toLocalDate()
        val targetDate = SeatRules.targetDateForRun(runDate)

        val preferences = when (val load = store.load()) {
            is SeatPreferencesLoad.Corrupt -> {
                notify(SeatNotificationComposer.preferencesCorrupt(load.reason))
                return BookingRunOutcome.NeedsHuman("座位偏好损坏：${load.reason}")
            }
            SeatPreferencesLoad.Missing -> SeatPreferences.DEFAULT
            is SeatPreferencesLoad.Loaded -> load.preferences
        }
        if (!preferences.enabled) return BookingRunOutcome.Disabled(targetDate)

        val prefErrors = SeatPreferencesValidator.validate(preferences, requireCandidates = true)
        if (prefErrors.isNotEmpty()) {
            val message = prefErrors.joinToString("；") { it.message }
            notify(SeatNotificationComposer.invalidPreferences(targetDate, message))
            return BookingRunOutcome.NeedsHuman("座位偏好需要调整：$message")
        }
        val period = preferences.studyPeriod ?: StudyPeriod.DEFAULT
        val globalMode = preferences.usesGlobalCandidates
        var candidateKeys = preferences.resolvedCandidates()
        val initialRoom = if (globalMode) candidateKeys.firstOrNull()?.area?.room ?: preferences.room else preferences.room

        val existing = when (val load = ledger.load(targetDate)) {
            is SeatLedgerLoad.Corrupt -> {
                notify(SeatNotificationComposer.ledgerCorrupt(targetDate, load.reason))
                return BookingRunOutcome.NeedsHuman("预约账本损坏：${load.reason}")
            }
            SeatLedgerLoad.Missing -> null
            is SeatLedgerLoad.Loaded -> load.record
        }
        if (existing != null && existing.completed) return outcomeFromRecord(existing)

        var record = existing ?: SeatLedgerRecord(
            date = targetDate,
            room = initialRoom,
            seat = null,
            studyPeriod = period,
            segments = emptyList(),
            uncovered = emptyList(),
            attempts = emptyList(),
            status = null,
            message = null,
            completed = false,
            updatedAt = now,
        )

        // 待核验段先核验，绝不在状态不明时继续提交。
        if (record.segments.any { it.status == SegmentStatus.RESERVED_UNVERIFIED || it.status == SegmentStatus.SUBMITTING }) {
            when (val verified = verifyPending(record, targetDate)) {
                is VerifyOutcome.Updated -> {
                    record = verified.record
                    ledger.save(record)
                }
                is VerifyOutcome.Stop -> {
                    ledger.save(verified.record)
                    notify(verified.notification)
                    return verified.outcome
                }
            }
            if (record.segments.isNotEmpty() && record.segments.all { it.status.isTerminal }) {
                record = finalizeRecord(record)
                ledger.save(record)
                notifyFinal(record)
                return outcomeFromRecord(record)
            }
        }

        var candidateSeats = preferences.candidateSeats
        var availabilities: List<SeatAvailability>? = null

        while (true) {
            if (record.segments.isEmpty()) {
                val quota = quotaFor(targetDate, record.segments)
                val problem = quotaProblem(quota)
                if (problem != null) {
                    notify(quotaNotification(targetDate, record, problem))
                    return BookingRunOutcome.NeedsHuman(problem)
                }
                val knownQuota = quota as SeatQuota.Known
                if (globalMode) {
                    when (val read = readAreasWithRetry(candidateKeys.map { it.roomId }.distinct(), targetDate)) {
                        is AreaReadOutcome.SessionExpired -> {
                            notify(SeatNotificationComposer.sessionExpired(targetDate, emptyList()))
                            return BookingRunOutcome.NeedsHuman("超星登录已过期，请重新登录")
                        }
                        is AreaReadOutcome.Failed -> {
                            notify(SeatNotificationComposer.queryFailed(targetDate, read.message))
                            return BookingRunOutcome.QueryFailed(targetDate, read.message)
                        }
                        is AreaReadOutcome.Done -> {
                            when (
                                val planned = SeatFiveAreaPlanner.planReservation(
                                    date = targetDate,
                                    studyPeriod = period,
                                    candidates = candidateKeys,
                                    availabilities = read.availabilities,
                                    existingReservedCount = knownQuota.used,
                                )
                            ) {
                                is ReservationPlanOutcome.Invalid -> {
                                    val message = planned.errors.joinToString("；") { it.message }
                                    notify(SeatNotificationComposer.invalidPreferences(targetDate, message))
                                    return BookingRunOutcome.NeedsHuman("座位偏好需要调整：$message")
                                }
                                is ReservationPlanOutcome.NoUsableSeat -> {
                                    val unknownText = if (read.unknownAreas.isEmpty()) "" else
                                        "（未查到：" + read.unknownAreas.joinToString("、") { SeatAreas.byIdOrNull(it.areaId)?.shortName ?: it.areaId } + "）"
                                    record = record.copy(
                                        seat = null,
                                        segments = emptyList(),
                                        uncovered = listOf(
                                            UncoveredInterval(period.startMinute, period.endMinute, UncoveredReason.NOT_AVAILABLE),
                                        ),
                                        status = SeatLedgerRunStatus.NO_SEAT,
                                        message = planned.reason.message + unknownText,
                                        completed = true,
                                        updatedAt = clock(),
                                    )
                                    ledger.save(record)
                                    notify(SeatNotificationComposer.noSeat(targetDate, planned.reason, period))
                                    return BookingRunOutcome.NoSeat(targetDate, planned.reason)
                                }
                                is ReservationPlanOutcome.Planned -> {
                                    record = record.copy(
                                        room = planned.chosen.area.room,
                                        seat = planned.chosen.seatNum,
                                        segments = planned.plan.segments,
                                        uncovered = planned.plan.uncovered,
                                        status = null,
                                        message = null,
                                        completed = false,
                                        updatedAt = clock(),
                                    )
                                    ledger.save(record)
                                }
                            }
                        }
                    }
                } else {
                    if (availabilities == null) {
                        when (val read = readWithRetry(preferences.room.id, targetDate, candidateSeats)) {
                            is ReadOutcome.SessionExpired -> {
                                notify(SeatNotificationComposer.sessionExpired(targetDate, emptyList()))
                                return BookingRunOutcome.NeedsHuman("超星登录已过期，请重新登录")
                            }
                            is ReadOutcome.Failed -> {
                                notify(SeatNotificationComposer.queryFailed(targetDate, read.message))
                                return BookingRunOutcome.QueryFailed(targetDate, read.message)
                            }
                            is ReadOutcome.Success -> availabilities = read.availabilities
                        }
                    }
                    val planPrefs = preferences.copy(candidateSeats = candidateSeats)
                    when (val planned = SeatPlanner.plan(targetDate, planPrefs, availabilities.orEmpty())) {
                        is SeatPlanOutcome.Invalid -> {
                            val message = planned.errors.joinToString("；") { it.message }
                            notify(SeatNotificationComposer.invalidPreferences(targetDate, message))
                            return BookingRunOutcome.NeedsHuman("座位偏好需要调整：$message")
                        }
                        is SeatPlanOutcome.NoUsableSeat -> {
                            record = record.copy(
                                seat = null,
                                segments = emptyList(),
                                uncovered = listOf(
                                    UncoveredInterval(period.startMinute, period.endMinute, UncoveredReason.NOT_AVAILABLE),
                                ),
                                status = SeatLedgerRunStatus.NO_SEAT,
                                message = planned.reason.message,
                                completed = true,
                                updatedAt = clock(),
                            )
                            ledger.save(record)
                            notify(SeatNotificationComposer.noSeat(targetDate, planned.reason, period))
                            return BookingRunOutcome.NoSeat(targetDate, planned.reason)
                        }
                        is SeatPlanOutcome.Planned -> {
                            record = record.copy(
                                seat = planned.plan.seat,
                                segments = planned.plan.segments.take(knownQuota.remaining),
                                uncovered = planned.plan.uncovered + planned.plan.segments.drop(knownQuota.remaining).map {
                                    UncoveredInterval(it.startMinute, it.endMinute, UncoveredReason.OVER_SEGMENT_LIMIT)
                                },
                                status = null,
                                message = null,
                                completed = false,
                                updatedAt = clock(),
                            )
                            ledger.save(record)
                        }
                    }
                }
            }

            when (val phase = submitPendingSegments(record, targetDate, recheckWithBatch = globalMode)) {
                is SubmitPhase.Finished -> {
                    record = finalizeRecord(phase.record)
                    ledger.save(record)
                    notifyFinal(record)
                    return outcomeFromRecord(record)
                }
                is SubmitPhase.SwitchSeat -> {
                    record = phase.record
                    val remaining = if (globalMode) {
                        val currentKey = record.room.id to phase.seat
                        candidateKeys = candidateKeys.filter { (it.roomId to it.seatNum) != currentKey }
                        candidateKeys
                    } else {
                        candidateSeats = candidateSeats.filter { it != phase.seat }
                        candidateSeats
                    }
                    if (remaining.isEmpty()) {
                        record = finalizeRecord(markExhausted(record))
                        ledger.save(record)
                        notifyFinal(record)
                        return outcomeFromRecord(record)
                    }
                    record = record.copy(
                        seat = null,
                        segments = emptyList(),
                        uncovered = emptyList(),
                        status = null,
                        message = null,
                        completed = false,
                        updatedAt = clock(),
                    )
                    ledger.save(record)
                }
                is SubmitPhase.Stop -> {
                    ledger.save(phase.record)
                    notify(phase.notification)
                    return phase.outcome
                }
            }
        }
    }

    override suspend fun advanceAttendance(now: LocalDateTime): AttendanceRunOutcome =
        OfficialSeatAttendance(readPort, ledger, ::notify).refresh(now)

    // ------------------------------------------------------------------
    // 查询与重试
    // ------------------------------------------------------------------

    private sealed interface ReadOutcome {
        data class Success(val availabilities: List<SeatAvailability>) : ReadOutcome
        data class SessionExpired(val message: String) : ReadOutcome
        data class Failed(val message: String) : ReadOutcome
    }

    private suspend fun readWithRetry(
        roomId: Int,
        date: LocalDate,
        seats: List<String>,
    ): ReadOutcome {
        var loops = 0
        while (true) {
            val result = readPort.readDay(SeatDayRequest(roomId, date, seats))
            when (result) {
                is SeatReadResult.Success -> return ReadOutcome.Success(result.availabilities)
                is SeatReadResult.SessionExpired -> return ReadOutcome.SessionExpired(result.message)
                is SeatReadResult.BusinessError, is SeatReadResult.TransportFailed -> {
                    val message = when (result) {
                        is SeatReadResult.BusinessError -> result.message
                        is SeatReadResult.TransportFailed -> result.message
                        else -> ""
                    }
                    val current = clock()
                    if (!SeatRules.isWithinBookingRetryWindow(current)) return ReadOutcome.Failed(message)
                    val deadline = SeatRules.bookingRetryDeadline(current.toLocalDate())
                    val remainingMs = Duration.between(current, deadline).toMillis()
                    if (remainingMs <= 0L) return ReadOutcome.Failed(message)
                    sleeper(minOf(SeatRules.QUERY_RETRY_INTERVAL_MILLIS, remainingMs))
                    loops += 1
                    if (loops > MAX_QUERY_RETRY_LOOPS) return ReadOutcome.Failed(message)
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 待核验恢复
    // ------------------------------------------------------------------

    private sealed interface VerifyOutcome {
        data class Updated(val record: SeatLedgerRecord) : VerifyOutcome
        data class Stop(
            val record: SeatLedgerRecord,
            val outcome: BookingRunOutcome,
            val notification: SeatNotification,
        ) : VerifyOutcome
    }

    private suspend fun verifyPending(record: SeatLedgerRecord, targetDate: LocalDate): VerifyOutcome {
        val pendingIndices = record.segments.indices.filter { index ->
            val status = record.segments[index].status
            status == SegmentStatus.RESERVED_UNVERIFIED || status == SegmentStatus.SUBMITTING
        }
        if (pendingIndices.isEmpty()) return VerifyOutcome.Updated(record)
        var current = record
        return when (val list = readPort.myReservations(targetDate)) {
            is SeatReservationsResult.SessionExpired -> {
                current = current.appendVerifyFailure(pendingIndices, "会话过期，无法核验服务端预约")
                current = current.copy(
                    status = SeatLedgerRunStatus.NEEDS_HUMAN,
                    message = list.message,
                    updatedAt = clock(),
                )
                VerifyOutcome.Stop(
                    record = current,
                    outcome = BookingRunOutcome.NeedsHuman("超星登录已过期，请重新登录"),
                    notification = SeatNotificationComposer.sessionExpired(
                        targetDate,
                        SeatNotificationComposer.reservedTimes(current),
                    ),
                )
            }
            is SeatReservationsResult.BusinessError -> stopPendingVerify(current, pendingIndices, targetDate, list.message)
            is SeatReservationsResult.TransportFailed -> stopPendingVerify(current, pendingIndices, targetDate, list.message)
            is SeatReservationsResult.Success -> {
                for (index in pendingIndices) {
                    val segment = current.segments[index]
                    val evidence = list.evidenceFor(targetDate, segment)
                    val found = (evidence as? SeatReservationEvidence.Found)?.row
                    val unknown = evidence == SeatReservationEvidence.Unknown
                    if (found != null) {
                        val reserveId = found.reserveId ?: segment.reserveId
                        current = current.appendAttempt(
                            SeatSubmitAttempt(
                                at = clock(),
                                roomId = segment.room.id,
                                seat = segment.seat,
                                startMinute = segment.startMinute,
                                endMinute = segment.endMinute,
                                outcome = SeatAttemptOutcome.VERIFIED_FOUND,
                                reserveId = reserveId,
                            ),
                        )
                        current = current.updateSegment(index) {
                            it.copy(status = SegmentStatus.RESERVED, reserveId = reserveId, failureReason = null)
                        }
                        continue
                    }
                    if (unknown) {
                        return stopPendingVerify(
                            current,
                            pendingIndices,
                            targetDate,
                            "预约列表不完整或含无法解析的条目，无法确认预约状态",
                        )
                    }
                    current = current.appendAttempt(
                        SeatSubmitAttempt(
                            at = clock(),
                            roomId = segment.room.id,
                            seat = segment.seat,
                            startMinute = segment.startMinute,
                            endMinute = segment.endMinute,
                            outcome = SeatAttemptOutcome.VERIFIED_ABSENT,
                        ),
                    )
                    val submitCount = current.submitCountFor(segment)
                    current = if (submitCount >= 2) {
                        current.updateSegment(index) {
                            it.copy(
                                status = SegmentStatus.FAILED,
                                failureReason = "核验确认未创建预约，且本轮已补提过一次",
                            )
                        }
                    } else {
                        current.updateSegment(index) {
                            it.copy(status = SegmentStatus.PLANNED, reserveId = null, failureReason = null)
                        }
                    }
                }
                current = current.copy(updatedAt = clock())
                VerifyOutcome.Updated(current)
            }
        }
    }

    private fun stopPendingVerify(
        record: SeatLedgerRecord,
        pendingIndices: List<Int>,
        targetDate: LocalDate,
        detail: String,
    ): VerifyOutcome.Stop {
        var current = record.appendVerifyFailure(pendingIndices, detail)
        val times = pendingIndices.map { record.segments[it].timeRangeText }
        val seat = record.seat.orEmpty()
        current = current.copy(
            status = SeatLedgerRunStatus.NEEDS_HUMAN,
            message = "预约结果待核验：$detail",
            updatedAt = clock(),
        )
        return VerifyOutcome.Stop(
            record = current,
            outcome = BookingRunOutcome.NeedsHuman("预约结果待核验：$detail"),
            notification = SeatNotificationComposer.pendingVerify(targetDate, seat, times, detail),
        )
    }

    private fun SeatLedgerRecord.appendVerifyFailure(indices: List<Int>, detail: String): SeatLedgerRecord {
        var result = this
        for (index in indices) {
            val segment = segments[index]
            result = result.appendAttempt(
                SeatSubmitAttempt(
                    at = clock(),
                    roomId = segment.room.id,
                    seat = segment.seat,
                    startMinute = segment.startMinute,
                    endMinute = segment.endMinute,
                    outcome = SeatAttemptOutcome.VERIFY_FAILED,
                    detail = detail,
                ),
            )
        }
        return result
    }

    private sealed interface RecheckResult {
        data object Free : RecheckResult
        data object Blocked : RecheckResult
        data class Unknown(val reason: AreaUnknownReason, val detail: String?) : RecheckResult
    }

    /** 提交前对选中区域、日期和时段做一次整房复查；未知不当空闲。 */
    private suspend fun recheckSegment(segment: ReservationSegment): RecheckResult {
        return when (val result = readPort.readAreaDay(SeatAreaDayRequest(segment.room.id, segment.date))) {
            is RoomDayReadResult.Known -> {
                val avail = result.availability
                if (avail.date != segment.date || avail.roomId != segment.room.id ||
                    SeatAreas.byRoomIdOrNull(segment.room.id)?.id != avail.areaId) {
                    RecheckResult.Unknown(AreaUnknownReason.DATE_MISMATCH, "复查返回的日期或阅览室不一致")
                } else if (avail.isFree(segment.seat, segment.startMinute, segment.endMinute)) {
                    RecheckResult.Free
                } else {
                    RecheckResult.Blocked
                }
            }
            is RoomDayReadResult.Unknown -> RecheckResult.Unknown(result.availability.reason, result.availability.detail)
        }
    }

    private sealed interface AreaReadOutcome {
        data class Done(
            val availabilities: List<AreaDayAvailability>,
            val unknownAreas: List<AreaDayAvailability.Unknown>,
        ) : AreaReadOutcome

        data class SessionExpired(val message: String) : AreaReadOutcome
        data class Failed(val message: String) : AreaReadOutcome
    }

    /** 五区批量读取：按 roomId 各查一次；部分区域失败保留失败区域为未知，不补成空闲。 */
    private suspend fun readAreasWithRetry(roomIds: List<Int>, date: LocalDate): AreaReadOutcome {
        var loops = 0
        while (true) {
            val results = mutableListOf<AreaDayAvailability>()
            val unknown = mutableListOf<AreaDayAvailability.Unknown>()
            var retryableMessage: String? = null
            for (roomId in roomIds) {
                when (val result = readPort.readAreaDay(SeatAreaDayRequest(roomId, date))) {
                    is RoomDayReadResult.Known -> results += result.availability
                    is RoomDayReadResult.Unknown -> {
                        val value = result.availability
                        if (value.reason == AreaUnknownReason.SESSION_EXPIRED) {
                            return AreaReadOutcome.SessionExpired(value.detail ?: "超星登录已过期，请重新登录")
                        }
                        unknown += value
                        results += value
                        if (retryableMessage == null &&
                            (value.reason == AreaUnknownReason.TRANSPORT_FAILED ||
                                value.reason == AreaUnknownReason.BUSINESS_ERROR ||
                                value.reason == AreaUnknownReason.OCCUPANCY_NOT_READY)
                        ) {
                            retryableMessage = value.detail ?: value.reason.label
                        }
                    }
                }
            }
            val knownCount = results.count { it is AreaDayAvailability.Known && !it.closed }
            if (knownCount > 0 || unknown.isEmpty()) {
                return AreaReadOutcome.Done(results, unknown)
            }
            val message = retryableMessage ?: unknown.first().detail ?: unknown.first().reason.label
            val current = clock()
            if (retryableMessage == null || !SeatRules.isWithinBookingRetryWindow(current)) {
                return AreaReadOutcome.Failed(message)
            }
            val deadline = SeatRules.bookingRetryDeadline(current.toLocalDate())
            val remainingMs = Duration.between(current, deadline).toMillis()
            if (remainingMs <= 0L) return AreaReadOutcome.Failed(message)
            sleeper(minOf(SeatRules.QUERY_RETRY_INTERVAL_MILLIS, remainingMs))
            loops += 1
            if (loops > MAX_QUERY_RETRY_LOOPS) return AreaReadOutcome.Failed(message)
        }
    }

    override suspend fun submitConfirmedPlan(plan: DayPlan, now: LocalDateTime): BookingRunOutcome {
        if (!bookingGate.tryLock()) return BookingRunOutcome.AlreadyRunning
        try {
            return submitConfirmedPlanLocked(plan, now)
        } finally {
            bookingGate.unlock()
        }
    }

    /**
     * 用户在「今天找座」里确认方案后的唯一提交入口。
     *
     * 与 18:00 自动预约共用同一把并发锁、同一账本与同一逐段提交状态机：
     * 已成功账本或未核验提交不重复下单；明确未预约成功的记录可在用户重新确认后重试，
     * 已确认失败的旧计划不会被拼入新计划；提交前仍核对额度及整房可用性。
     */
    private suspend fun submitConfirmedPlanLocked(plan: DayPlan, now: LocalDateTime): BookingRunOutcome {
        val date = plan.date
        if (plan.segments.isEmpty()) {
            return BookingRunOutcome.NeedsHuman("没有可提交的预约段，请先重新查询")
        }
        if (plan.segments.any { it.date != date || it.room != plan.room || it.seat != plan.seat ||
                it.status != SegmentStatus.PLANNED || it.reserveId != null ||
                it.startMinute !in plan.studyPeriod.startMinute until plan.studyPeriod.endMinute ||
                it.endMinute > plan.studyPeriod.endMinute || it.durationMinutes > SeatRules.MAX_RESERVATION_MINUTES } ||
            plan.segments.sortedBy { it.startMinute }.zipWithNext().any { (a,b) -> b.startMinute < a.endMinute }) {
            return BookingRunOutcome.NeedsHuman("时段无效或互相重叠，请重新选择")
        }
        val existing = when (val load = ledger.load(date)) {
            is SeatLedgerLoad.Corrupt -> {
                notify(SeatNotificationComposer.ledgerCorrupt(date, load.reason))
                return BookingRunOutcome.NeedsHuman("预约账本损坏：${load.reason}")
            }
            SeatLedgerLoad.Missing -> null
            is SeatLedgerLoad.Loaded -> load.record
        }
        if (existing != null && existing.segments.any {
                it.status == SegmentStatus.SUBMITTING || it.status == SegmentStatus.RESERVED_UNVERIFIED
            }
        ) {
            return BookingRunOutcome.NeedsHuman("原预约结果仍待核验，请先在学习通确认；未提交新方案")
        }
        // A school security challenge is not a normal business rejection.
        if (existing?.attempts?.any { it.outcome == SeatAttemptOutcome.RISK_BLOCKED } == true) {
            return BookingRunOutcome.NeedsHuman("原预约需要安全验证，请先在学习通完成验证；未提交新方案")
        }
        val replaceUnbooked = existing != null &&
            existing.segments.none { it.status == SegmentStatus.RESERVED || it.reserveId != null } &&
            existing.attendance.isEmpty() &&
            existing.attempts.none {
                it.outcome == SeatAttemptOutcome.SUBMITTED ||
                    it.outcome == SeatAttemptOutcome.TRANSPORT_FAILED ||
                    it.outcome == SeatAttemptOutcome.VERIFIED_FOUND ||
                    it.outcome == SeatAttemptOutcome.VERIFY_FAILED
            }
        // A completed ledger describes the day, not the user's next command.
        // Do not resume any unfinished/unconfirmed submission as a side effect of adding a window.
        if (existing != null && !replaceUnbooked && (!existing.completed ||
                existing.pendingSegments.isNotEmpty() || existing.status == SeatLedgerRunStatus.NEEDS_HUMAN)) {
            return BookingRunOutcome.NeedsHuman("已有未确认的预约，请先核实；未提交新时段")
        }
        val book = bookingBook(date, existing)
        val quota = book.capacity(date)
        if (quota is SeatQuota.Unknown) return BookingRunOutcome.NeedsHuman("预约额度未核实：${quota.reason}")
        val official = book.school as? SeatReservationsResult.Success
        fun confirmedAlready(segment: ReservationSegment): Boolean = existing?.segments.orEmpty().any { old ->
            old.status == SegmentStatus.RESERVED && segmentKey(old) == segmentKey(segment) &&
                official?.evidenceFor(date, old) is SeatReservationEvidence.Found
        }
        val newSegments = plan.segments.filterNot(::confirmedAlready)
        if (newSegments.isEmpty() && existing != null) return outcomeFromRecord(currentReceipt(existing, plan))
        quotaProblem(quota)?.let { return BookingRunOutcome.NeedsHuman(it) }
        for (segment in newSegments) {
            book.overlapMessage(date, segment.startMinute, segment.endMinute)?.let { return BookingRunOutcome.NeedsHuman(it) }
        }
        if (newSegments.size > (quota as SeatQuota.Known).remaining) {
            return BookingRunOutcome.NeedsHuman("学习通剩余额度不足，请减少时段后重新确认")
        }
        var record = existing?.let {
            if (replaceUnbooked) it.copy(segments = emptyList(), uncovered = emptyList()) else it
        } ?: SeatLedgerRecord(
            date = date,
            room = plan.room,
            seat = plan.seat,
            studyPeriod = plan.studyPeriod,
            segments = emptyList(),
            uncovered = emptyList(),
            attempts = emptyList(),
            status = null,
            message = null,
            completed = false,
            updatedAt = now,
        )
        val newKeys = newSegments.map(::segmentKey).toSet()
        record = record.copy(
            room = plan.room,
            seat = plan.seat,
            studyPeriod = plan.studyPeriod,
            segments = record.segments.filterNot { segmentKey(it) in newKeys } + newSegments,
            uncovered = (record.uncovered.filterNot { old ->
                plan.segments.any { it.startMinute < old.endMinute && old.startMinute < it.endMinute }
            } + plan.uncovered).distinct(),
            status = null,
            message = null,
            completed = false,
            updatedAt = now,
        )
        ledger.save(record)
        while (true) {
            when (val phase = submitPendingSegments(record, date, recheckWithBatch = true)) {
                is SubmitPhase.Finished -> {
                    record = finalizeRecord(phase.record)
                    ledger.save(record)
                    val receipt = currentReceipt(record, plan)
                    notifyFinal(receipt)
                    return outcomeFromRecord(receipt)
                }
                is SubmitPhase.SwitchSeat -> {
                    record = finalizeRecord(markExhausted(phase.record))
                    ledger.save(record)
                    val receipt = currentReceipt(record, plan)
                    notifyFinal(receipt)
                    return outcomeFromRecord(receipt)
                }
                is SubmitPhase.Stop -> {
                    ledger.save(phase.record)
                    notify(phase.notification)
                    return phase.outcome
                }
            }
        }
    }

    /** UI and notifications describe only this explicitly confirmed request, not historical successes. */
    private fun currentReceipt(day: SeatLedgerRecord, requested: DayPlan): SeatLedgerRecord {
        val keys = requested.segments.map(::segmentKey).toSet()
        return finalizeRecord(day.copy(room = requested.room, seat = requested.seat, studyPeriod = requested.studyPeriod,
            segments = day.segments.filter { segmentKey(it) in keys }, uncovered = requested.uncovered))
    }

    private suspend fun bookingBook(date: LocalDate, day: SeatLedgerRecord?) = SeatRecordBook.of(
        readPort.safeReservationQuota(date), if (day == null) emptyMap() else mapOf(date to SeatTodayResult.Present(day)),
    )

    private fun segmentKey(segment: ReservationSegment): Triple<Int, String, Pair<Int, Int>> =
        Triple(segment.room.id, segment.seat, segment.startMinute to segment.endMinute)

    // ------------------------------------------------------------------
    // 逐段提交
    // ------------------------------------------------------------------

    private suspend fun quotaFor(date: LocalDate, segments: List<ReservationSegment>): SeatQuota =
        SeatQuota.from(date, readPort.reservationsForQuota(date), segments)

    private fun quotaProblem(quota: SeatQuota): String? = when (quota) {
        is SeatQuota.Unknown -> "预约额度未核实：${quota.reason}，已停止提交"
        is SeatQuota.Known -> if (quota.remaining == 0) "学习通已用满 4 笔预约额度，已停止提交" else null
    }

    private fun quotaNotification(date: LocalDate, record: SeatLedgerRecord, problem: String): SeatNotification {
        val kept = SeatNotificationComposer.reservedTimes(record)
        val action = "请先在学习通查看有效预约，再回到图书馆座位处理。"
        return SeatNotification(
            kind = SeatNotificationKind.QUERY_FAILED,
            priority = SeatNotificationPriority.HIGH_ALERT,
            date = date,
            seat = record.seat,
            title = "图书馆预约额度需确认",
            body = problem + (if (kept.isNotEmpty()) "；已确认：" + kept.joinToString("、") else "") + "。" + action,
            reservedTimes = kept,
            nextAction = action,
        )
    }

    private sealed interface SubmitPhase {
        data class Finished(val record: SeatLedgerRecord) : SubmitPhase
        data class SwitchSeat(val record: SeatLedgerRecord, val seat: String) : SubmitPhase
        data class Stop(
            val record: SeatLedgerRecord,
            val outcome: BookingRunOutcome,
            val notification: SeatNotification,
        ) : SubmitPhase
    }

    private suspend fun submitPendingSegments(
        initial: SeatLedgerRecord,
        targetDate: LocalDate,
        recheckWithBatch: Boolean = false,
    ): SubmitPhase {
        var current = initial
        var index = 0
        while (index < current.segments.size) {
            val segment = current.segments[index]
            if (segment.status.isTerminal) {
                index += 1
                continue
            }
            if (segment.status == SegmentStatus.RESERVED_UNVERIFIED || segment.status == SegmentStatus.SUBMITTING) {
                val times = listOf(segment.timeRangeText)
                return SubmitPhase.Stop(
                    record = current,
                    outcome = BookingRunOutcome.NeedsHuman("预约结果待核验"),
                    notification = SeatNotificationComposer.pendingVerify(
                        targetDate,
                        segment.seat,
                        times,
                        "该时段仍处于待核验状态",
                    ),
                )
            }

            inner@ while (true) {
                if (recheckWithBatch) {
                    when (val check = recheckSegment(segment)) {
                        RecheckResult.Free -> Unit
                        RecheckResult.Blocked -> {
                            current = current.updateSegment(index) {
                                it.copy(
                                    status = SegmentStatus.FAILED,
                                    failureReason = "提交前复查发现该时段已被占用或不可用",
                                )
                            }.copy(updatedAt = clock())
                            ledger.save(current)
                            if (!current.hasReserved) {
                                return SubmitPhase.SwitchSeat(current, segment.seat)
                            }
                            current = failRemaining(current, afterIndex = index, reason = "提交前复查发现后续时段已被占用或不可用")
                            ledger.save(current)
                            break@inner
                        }
                        is RecheckResult.Unknown -> {
                            val reasonText = if (check.reason == AreaUnknownReason.SESSION_EXPIRED) {
                                "登录已过期，提交前复查失败"
                            } else {
                                "提交前复查失败（${check.reason.label}）：结果未知，未提交"
                            }
                            current = current.updateSegment(index) {
                                it.copy(status = SegmentStatus.FAILED, failureReason = reasonText)
                            }.copy(updatedAt = clock())
                            current = failRemaining(current, afterIndex = index, reason = "提交前复查未通过，剩余时段未提交")
                            if (check.reason == AreaUnknownReason.SESSION_EXPIRED) {
                                current = current.copy(
                                    status = SeatLedgerRunStatus.NEEDS_HUMAN,
                                    message = check.detail ?: reasonText,
                                    completed = true,
                                    updatedAt = clock(),
                                )
                                ledger.save(current)
                                return SubmitPhase.Stop(
                                    record = current,
                                    outcome = BookingRunOutcome.NeedsHuman("超星登录已过期，请重新登录"),
                                    notification = SeatNotificationComposer.sessionExpired(
                                        targetDate,
                                        SeatNotificationComposer.reservedTimes(current),
                                    ),
                                )
                            }
                            ledger.save(current)
                            break@inner
                        }
                    }
                }
                // The current plan is not proof of today's server-side quota. Recheck each
                // new write (including a manual confirmation and a verified-absent retry).
                val book = bookingBook(targetDate, current)
                val problem = quotaProblem(book.capacity(targetDate))
                    ?: book.overlapMessage(targetDate, segment.startMinute, segment.endMinute)
                if (problem != null) {
                    val stopped = current.copy(
                        status = SeatLedgerRunStatus.NEEDS_HUMAN,
                        message = problem,
                        updatedAt = clock(),
                    )
                    return SubmitPhase.Stop(
                        record = stopped,
                        outcome = BookingRunOutcome.NeedsHuman(problem),
                        notification = quotaNotification(targetDate, stopped, problem),
                    )
                }
                val submittingAt = clock()
                current = current.updateSegment(index) {
                    it.copy(status = SegmentStatus.SUBMITTING, failureReason = null)
                }.copy(updatedAt = submittingAt)
                ledger.save(current)

                val result = writePort.reserve(segment.copy(status = SegmentStatus.SUBMITTING))
                val at = clock()
                when (result) {
                    is SeatWriteResult.Ok -> {
                        current = current.appendAttempt(
                            SeatSubmitAttempt(
                                at = at,
                                roomId = segment.room.id,
                                seat = segment.seat,
                                startMinute = segment.startMinute,
                                endMinute = segment.endMinute,
                                outcome = SeatAttemptOutcome.SUBMITTED,
                                reserveId = result.reserveId,
                            ),
                        )
                        current = current.updateSegment(index) {
                            it.copy(status = SegmentStatus.RESERVED, reserveId = result.reserveId, failureReason = null)
                        }
                        when (val verified = verifyReservedSegment(current, index, targetDate, at)) {
                            is ReservedVerify.Updated -> {
                                current = verified.record
                                ledger.save(current)
                            }
                            is ReservedVerify.Stop -> {
                                ledger.save(verified.record)
                                return SubmitPhase.Stop(verified.record, verified.outcome, verified.notification)
                            }
                        }
                        break@inner
                    }
                    is SeatWriteResult.SessionExpired -> {
                        current = current.appendAttempt(
                            SeatSubmitAttempt(
                                at = at,
                                roomId = segment.room.id,
                                seat = segment.seat,
                                startMinute = segment.startMinute,
                                endMinute = segment.endMinute,
                                outcome = SeatAttemptOutcome.SESSION_EXPIRED,
                                detail = result.message,
                            ),
                        ).updateSegment(index) {
                            it.copy(status = SegmentStatus.PLANNED, failureReason = null)
                        }.copy(
                            status = SeatLedgerRunStatus.NEEDS_HUMAN,
                            message = result.message,
                            updatedAt = at,
                        )
                        return SubmitPhase.Stop(
                            record = current,
                            outcome = BookingRunOutcome.NeedsHuman("超星登录已过期，请重新登录"),
                            notification = SeatNotificationComposer.sessionExpired(
                                targetDate,
                                SeatNotificationComposer.reservedTimes(current),
                            ),
                        )
                    }
                    is SeatWriteResult.NeedsHuman -> {
                        current = current.appendAttempt(
                            SeatSubmitAttempt(
                                at = at,
                                roomId = segment.room.id,
                                seat = segment.seat,
                                startMinute = segment.startMinute,
                                endMinute = segment.endMinute,
                                outcome = SeatAttemptOutcome.RISK_BLOCKED,
                                detail = result.message,
                            ),
                        )
                        current = markRiskStopped(current, fromIndex = index, reason = result.message, at = at)
                        val kept = SeatNotificationComposer.reservedTimes(current)
                        return SubmitPhase.Stop(
                            record = current,
                            outcome = BookingRunOutcome.NeedsHuman(result.message),
                            notification = SeatNotificationComposer.riskBlocked(
                                targetDate,
                                segment.seat,
                                kept,
                                result.message,
                            ),
                        )
                    }
                    is SeatWriteResult.BusinessError -> {
                        val reason = result.message.ifBlank { "预约被拒绝" }
                        current = current.appendAttempt(
                            SeatSubmitAttempt(
                                at = at,
                                roomId = segment.room.id,
                                seat = segment.seat,
                                startMinute = segment.startMinute,
                                endMinute = segment.endMinute,
                                outcome = SeatAttemptOutcome.BUSINESS_REJECTED,
                                detail = listOfNotNull(result.code, reason).joinToString(" "),
                            ),
                        ).updateSegment(index) {
                            it.copy(status = SegmentStatus.FAILED, failureReason = reason)
                        }.copy(updatedAt = at)
                        val rejection = classifyRejection(result.code, result.message)
                        if (rejection == SeatRejection.OCCUPIED && !current.hasReserved) {
                            ledger.save(current)
                            return SubmitPhase.SwitchSeat(current, segment.seat)
                        }
                        if (rejection == SeatRejection.RULE_LIMIT || rejection == SeatRejection.NOT_OPEN) {
                            val remainingReason = when (rejection) {
                                SeatRejection.NOT_OPEN -> "未到开放时间：$reason"
                                else -> "规则或上限限制，未继续提交：$reason"
                            }
                            current = failRemaining(current, afterIndex = index, reason = remainingReason)
                            ledger.save(current)
                            break@inner
                        }
                        ledger.save(current)
                        break@inner
                    }
                    is SeatWriteResult.TransportFailed -> {
                        current = current.appendAttempt(
                            SeatSubmitAttempt(
                                at = at,
                                roomId = segment.room.id,
                                seat = segment.seat,
                                startMinute = segment.startMinute,
                                endMinute = segment.endMinute,
                                outcome = SeatAttemptOutcome.TRANSPORT_FAILED,
                                detail = result.message,
                            ),
                        ).updateSegment(index) {
                            it.copy(status = SegmentStatus.RESERVED_UNVERIFIED)
                        }.copy(updatedAt = at)
                        ledger.save(current)
                        when (val verified = verifyAmbiguousSegment(current, index, targetDate, at)) {
                            is AmbiguousVerify.Found -> {
                                current = verified.record
                                ledger.save(current)
                                break@inner
                            }
                            is AmbiguousVerify.Absent -> {
                                current = verified.record
                                val submitCount = current.submitCountFor(segment)
                                if (submitCount < 2) {
                                    current = current.updateSegment(index) {
                                        it.copy(status = SegmentStatus.PLANNED, reserveId = null, failureReason = null)
                                    }.copy(updatedAt = clock())
                                    ledger.save(current)
                                    continue@inner
                                }
                                current = current.updateSegment(index) {
                                    it.copy(
                                        status = SegmentStatus.FAILED,
                                        failureReason = "核验确认未创建预约，已补提过一次仍未成功",
                                    )
                                }.copy(updatedAt = clock())
                                ledger.save(current)
                                break@inner
                            }
                            is AmbiguousVerify.Unconfirmed -> {
                                current = verified.record.copy(
                                    status = SeatLedgerRunStatus.NEEDS_HUMAN,
                                    message = "预约结果待核验：${verified.detail}",
                                    updatedAt = clock(),
                                )
                                ledger.save(current)
                                return SubmitPhase.Stop(
                                    record = current,
                                    outcome = BookingRunOutcome.NeedsHuman("预约结果待核验：${verified.detail}"),
                                    notification = SeatNotificationComposer.pendingVerify(
                                        targetDate,
                                        segment.seat,
                                        listOf(segment.timeRangeText),
                                        verified.detail,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
            index += 1
        }
        return SubmitPhase.Finished(current)
    }

    private sealed interface ReservedVerify {
        data class Updated(val record: SeatLedgerRecord) : ReservedVerify
        data class Stop(
            val record: SeatLedgerRecord,
            val outcome: BookingRunOutcome,
            val notification: SeatNotification,
        ) : ReservedVerify
    }

    private suspend fun verifyReservedSegment(
        record: SeatLedgerRecord,
        index: Int,
        targetDate: LocalDate,
        at: LocalDateTime,
    ): ReservedVerify {
        val segment = record.segments[index]
        return when (val list = readPort.myReservations(targetDate)) {
            is SeatReservationsResult.Success -> {
                val evidence = list.evidenceFor(targetDate, segment)
                val match = (evidence as? SeatReservationEvidence.Found)?.row
                val unknown = evidence == SeatReservationEvidence.Unknown
                var updated = record
                if (match != null) {
                    val reserveId = match.reserveId ?: segment.reserveId
                    updated = updated.appendAttempt(
                        SeatSubmitAttempt(
                            at = at,
                            roomId = segment.room.id,
                            seat = segment.seat,
                            startMinute = segment.startMinute,
                            endMinute = segment.endMinute,
                            outcome = SeatAttemptOutcome.VERIFIED_FOUND,
                            reserveId = reserveId,
                        ),
                    ).updateSegment(index) {
                        it.copy(status = SegmentStatus.RESERVED, reserveId = reserveId, failureReason = null)
                    }
                } else {
                    val outcome = if (unknown) {
                        SeatAttemptOutcome.VERIFY_FAILED
                    } else {
                        SeatAttemptOutcome.VERIFIED_ABSENT
                    }
                    updated = updated.appendAttempt(
                        SeatSubmitAttempt(
                            at = at,
                            roomId = segment.room.id,
                            seat = segment.seat,
                            startMinute = segment.startMinute,
                            endMinute = segment.endMinute,
                            outcome = outcome,
                            detail = if (unknown) "预约列表含无法解析条目" else "预约列表暂未显示该段",
                        ),
                    )
                }
                ReservedVerify.Updated(updated.copy(updatedAt = at))
            }
            is SeatReservationsResult.SessionExpired -> {
                var current = record.appendAttempt(
                    SeatSubmitAttempt(
                        at = at,
                        roomId = segment.room.id,
                        seat = segment.seat,
                        startMinute = segment.startMinute,
                        endMinute = segment.endMinute,
                        outcome = SeatAttemptOutcome.VERIFY_FAILED,
                        detail = "会话过期，无法核验",
                    ),
                ).copy(
                    status = SeatLedgerRunStatus.NEEDS_HUMAN,
                    message = list.message,
                    updatedAt = at,
                )
                ReservedVerify.Stop(
                    record = current,
                    outcome = BookingRunOutcome.NeedsHuman("超星登录已过期，请重新登录"),
                    notification = SeatNotificationComposer.sessionExpired(
                        targetDate,
                        SeatNotificationComposer.reservedTimes(current),
                    ),
                )
            }
            is SeatReservationsResult.BusinessError,
            is SeatReservationsResult.TransportFailed,
            -> {
                // 写入本身已成功：核验列表暂时不可用不推翻已成功的预约，只记录核验失败。
                val detail = when (list) {
                    is SeatReservationsResult.BusinessError -> list.message
                    is SeatReservationsResult.TransportFailed -> list.message
                    else -> ""
                }
                val updated = record.appendAttempt(
                    SeatSubmitAttempt(
                        at = at,
                        roomId = segment.room.id,
                        seat = segment.seat,
                        startMinute = segment.startMinute,
                        endMinute = segment.endMinute,
                        outcome = SeatAttemptOutcome.VERIFY_FAILED,
                        detail = detail,
                    ),
                ).copy(updatedAt = at)
                ReservedVerify.Updated(updated)
            }
        }
    }

    private sealed interface AmbiguousVerify {
        data class Found(val record: SeatLedgerRecord) : AmbiguousVerify
        data class Absent(val record: SeatLedgerRecord) : AmbiguousVerify
        data class Unconfirmed(val record: SeatLedgerRecord, val detail: String) : AmbiguousVerify
    }

    private suspend fun verifyAmbiguousSegment(
        record: SeatLedgerRecord,
        index: Int,
        targetDate: LocalDate,
        at: LocalDateTime,
    ): AmbiguousVerify {
        val segment = record.segments[index]
        return when (val list = readPort.myReservations(targetDate)) {
            is SeatReservationsResult.Success -> {
                val evidence = list.evidenceFor(targetDate, segment)
                val match = (evidence as? SeatReservationEvidence.Found)?.row
                val unknown = evidence == SeatReservationEvidence.Unknown
                when {
                    match != null -> {
                        val reserveId = match.reserveId ?: segment.reserveId
                        val updated = record.appendAttempt(
                            SeatSubmitAttempt(
                                at = at,
                                roomId = segment.room.id,
                                seat = segment.seat,
                                startMinute = segment.startMinute,
                                endMinute = segment.endMinute,
                                outcome = SeatAttemptOutcome.VERIFIED_FOUND,
                                reserveId = reserveId,
                            ),
                        ).updateSegment(index) {
                            it.copy(status = SegmentStatus.RESERVED, reserveId = reserveId, failureReason = null)
                        }.copy(updatedAt = at)
                        AmbiguousVerify.Found(updated)
                    }
                    unknown -> {
                        val detail = "预约列表不完整或含无法解析的条目，无法确认是否已预约"
                        val updated = record.appendAttempt(
                            SeatSubmitAttempt(
                                at = at,
                                roomId = segment.room.id,
                                seat = segment.seat,
                                startMinute = segment.startMinute,
                                endMinute = segment.endMinute,
                                outcome = SeatAttemptOutcome.VERIFY_FAILED,
                                detail = detail,
                            ),
                        ).copy(updatedAt = at)
                        AmbiguousVerify.Unconfirmed(updated, detail)
                    }
                    else -> {
                        val updated = record.appendAttempt(
                            SeatSubmitAttempt(
                                at = at,
                                roomId = segment.room.id,
                                seat = segment.seat,
                                startMinute = segment.startMinute,
                                endMinute = segment.endMinute,
                                outcome = SeatAttemptOutcome.VERIFIED_ABSENT,
                            ),
                        ).copy(updatedAt = at)
                        AmbiguousVerify.Absent(updated)
                    }
                }
            }
            is SeatReservationsResult.SessionExpired -> {
                val detail = list.message
                val updated = record.appendAttempt(
                    SeatSubmitAttempt(
                        at = at,
                        roomId = segment.room.id,
                        seat = segment.seat,
                        startMinute = segment.startMinute,
                        endMinute = segment.endMinute,
                        outcome = SeatAttemptOutcome.VERIFY_FAILED,
                        detail = detail,
                    ),
                ).copy(updatedAt = at)
                AmbiguousVerify.Unconfirmed(updated, detail)
            }
            is SeatReservationsResult.BusinessError -> {
                val detail = list.message
                val updated = record.appendAttempt(
                    SeatSubmitAttempt(
                        at = at,
                        roomId = segment.room.id,
                        seat = segment.seat,
                        startMinute = segment.startMinute,
                        endMinute = segment.endMinute,
                        outcome = SeatAttemptOutcome.VERIFY_FAILED,
                        detail = detail,
                    ),
                ).copy(updatedAt = at)
                AmbiguousVerify.Unconfirmed(updated, detail)
            }
            is SeatReservationsResult.TransportFailed -> {
                val detail = list.message
                val updated = record.appendAttempt(
                    SeatSubmitAttempt(
                        at = at,
                        roomId = segment.room.id,
                        seat = segment.seat,
                        startMinute = segment.startMinute,
                        endMinute = segment.endMinute,
                        outcome = SeatAttemptOutcome.VERIFY_FAILED,
                        detail = detail,
                    ),
                ).copy(updatedAt = at)
                AmbiguousVerify.Unconfirmed(updated, detail)
            }
        }
    }

    // ------------------------------------------------------------------
    // 记录更新 / 收口 / 通知
    // ------------------------------------------------------------------

    private enum class SeatRejection { OCCUPIED, RULE_LIMIT, NOT_OPEN, OTHER }

    private fun classifyRejection(code: String?, message: String): SeatRejection {
        val text = (message + " " + code.orEmpty()).lowercase()
        val ruleMarkers = listOf("上限", "超过", "最多", "限制", "规则", "违规", "暂停", "超出", "不能预约", "不允许")
        val notOpenMarkers = listOf("未到", "未开放", "尚未开放", "不在预约", "未开始")
        val occupiedMarkers = listOf("占用", "已被预约", "已被占", "被占", "已被选", "occupied", "已被使用", "seat already")
        return when {
            ruleMarkers.any { text.contains(it) } -> SeatRejection.RULE_LIMIT
            notOpenMarkers.any { text.contains(it) } -> SeatRejection.NOT_OPEN
            occupiedMarkers.any { text.contains(it) } -> SeatRejection.OCCUPIED
            else -> SeatRejection.OTHER
        }
    }

    private fun SeatLedgerRecord.updateSegment(
        index: Int,
        transform: (ReservationSegment) -> ReservationSegment,
    ): SeatLedgerRecord = copy(
        segments = segments.mapIndexed { i, segment -> if (i == index) transform(segment) else segment },
    )

    private fun SeatLedgerRecord.appendAttempt(attempt: SeatSubmitAttempt): SeatLedgerRecord =
        copy(attempts = attempts + attempt)

    private fun failRemaining(
        record: SeatLedgerRecord,
        afterIndex: Int,
        reason: String,
    ): SeatLedgerRecord = record.copy(
        segments = record.segments.mapIndexed { i, segment ->
            if (i > afterIndex && segment.status.isPending) {
                segment.copy(status = SegmentStatus.FAILED, failureReason = reason)
            } else {
                segment
            }
        },
        updatedAt = clock(),
    )

    private fun markRiskStopped(
        record: SeatLedgerRecord,
        fromIndex: Int,
        reason: String,
        at: LocalDateTime,
    ): SeatLedgerRecord {
        val reasonText = "安全验证拦截，已停止自动预约：$reason"
        val updated = record.copy(
            segments = record.segments.mapIndexed { i, segment ->
                if (i >= fromIndex && segment.status.isPending) {
                    segment.copy(status = SegmentStatus.FAILED, failureReason = reasonText)
                } else {
                    segment
                }
            },
            updatedAt = at,
        )
        val reserved = updated.segments.count { it.status == SegmentStatus.RESERVED }
        return updated.copy(
            status = if (reserved > 0) SeatLedgerRunStatus.PARTIAL else SeatLedgerRunStatus.FAILED,
            message = reason,
            uncovered = combineUncovered(updated.uncovered, updated.segments),
            completed = true,
            updatedAt = at,
        )
    }

    private fun markExhausted(record: SeatLedgerRecord): SeatLedgerRecord = record.copy(
        segments = record.segments.map { segment ->
            if (segment.status.isPending) {
                segment.copy(status = SegmentStatus.FAILED, failureReason = "候选座位均未预约成功")
            } else {
                segment
            }
        },
        updatedAt = clock(),
    )

    private fun finalizeRecord(record: SeatLedgerRecord): SeatLedgerRecord {
        if (record.segments.isEmpty() || !record.segments.all { it.status.isTerminal }) return record
        val reserved = record.segments.count { it.status == SegmentStatus.RESERVED }
        val uncovered = combineUncovered(record.uncovered, record.segments)
        val status = when {
            reserved == record.segments.size && uncovered.isEmpty() -> SeatLedgerRunStatus.SUCCESS
            reserved > 0 -> SeatLedgerRunStatus.PARTIAL
            else -> SeatLedgerRunStatus.FAILED
        }
        val message = when (status) {
            SeatLedgerRunStatus.SUCCESS -> "已预约全部时段"
            SeatLedgerRunStatus.PARTIAL -> "部分时段预约成功，未覆盖时段需自行安排"
            SeatLedgerRunStatus.FAILED -> "所有时段都没有预约成功"
            else -> record.message
        }
        return record.copy(
            status = status,
            message = message,
            uncovered = uncovered,
            completed = true,
            updatedAt = clock(),
        )
    }

    private fun combineUncovered(
        planUncovered: List<UncoveredInterval>,
        segments: List<ReservationSegment>,
    ): List<UncoveredInterval> {
        val failed = segments.filter { it.status == SegmentStatus.FAILED }.map {
            UncoveredInterval(it.startMinute, it.endMinute, UncoveredReason.BOOKING_FAILED)
        }
        return (planUncovered + failed).distinct().sortedWith(
            compareBy<UncoveredInterval> { it.startMinute }.thenBy { it.endMinute },
        )
    }

    private fun outcomeFromRecord(record: SeatLedgerRecord): BookingRunOutcome = when (record.status) {
        SeatLedgerRunStatus.NO_SEAT -> BookingRunOutcome.NoSeat(record.date, NoSeatReason.NO_AVAILABILITY)
        SeatLedgerRunStatus.NEEDS_HUMAN -> BookingRunOutcome.NeedsHuman(record.message ?: "需要人工处理")
        else -> BookingRunOutcome.Planned(record.date, record.toPlan())
    }

    private suspend fun notifyFinal(record: SeatLedgerRecord) {
        when (record.status) {
            SeatLedgerRunStatus.SUCCESS -> notify(SeatNotificationComposer.success(record))
            SeatLedgerRunStatus.PARTIAL -> notify(SeatNotificationComposer.partial(record))
            SeatLedgerRunStatus.FAILED -> notify(SeatNotificationComposer.failed(record))
            else -> Unit
        }
    }

    private suspend fun notify(notification: SeatNotification) {
        try {
            notifier.notify(notification)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 通知失败不影响已经写入账本的预约结论。
        }
    }

    private companion object {
        const val MAX_QUERY_RETRY_LOOPS: Int = 400

        /** 进程内唯一预约提交锁：自动预约与用户确认提交防并发重复。 */
        val bookingGate: Mutex = seatLedgerGate
    }
}
