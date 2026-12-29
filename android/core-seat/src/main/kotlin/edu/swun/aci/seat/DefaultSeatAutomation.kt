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

    override suspend fun advanceAttendance(now: LocalDateTime): AttendanceRunOutcome {
        val today = now.toLocalDate()
        val records = linkedMapOf<LocalDate, SeatLedgerRecord>()
        for (date in listOf(today.minusDays(1), today, today.plusDays(1))) {
            when (val load = ledger.load(date)) {
                is SeatLedgerLoad.Corrupt -> {
                    notify(SeatNotificationComposer.ledgerCorrupt(date, load.reason))
                    return AttendanceRunOutcome.NeedsHuman("预约账本损坏：${load.reason}")
                }
                SeatLedgerLoad.Missing -> Unit
                is SeatLedgerLoad.Loaded -> records[date] = load.record
            }
        }
        if (records.isEmpty()) return AttendanceRunOutcome.Idle("没有预约记录，不需要签到或签退")

        val checkpointOutcome = checkpointAttendanceExpiry(records, now)
        val segments = records.values.flatMap { it.segments }
        val attendance = records.values.flatMap { it.attendance }
        val next = SeatAttendancePlanner.nextAction(segments, attendance, now)
        if (next == null) {
            return checkpointOutcome ?: AttendanceRunOutcome.Idle("没有到点的签到或签退任务")
        }
        if (!next.windowOpen) {
            return checkpointOutcome ?: AttendanceRunOutcome.Idle(
                "下一次${next.kind.label}在 ${next.triggerAt}",
            )
        }
        val record = records[next.date] ?: return AttendanceRunOutcome.Idle("预约账本缺失")
        val existing = record.attendance.lastOrNull { it.matches(next.group) }
            ?: SeatAttendanceRecord.of(next.group)
        return when (next.kind) {
            SeatAttendanceActionKind.CHECK_IN ->
                executeCheckIn(records, next.date, record, existing, next, now)
            SeatAttendanceActionKind.CHECK_OUT ->
                executeCheckOut(records, next.date, record, existing, next, now)
        }
    }

    // ------------------------------------------------------------------
    // 签到 / 签退：过期收口、写结果分类、核验与通知
    // ------------------------------------------------------------------

    private sealed interface AttendanceVerify {
        data class Confirmed(val reserveId: String?) : AttendanceVerify
        data class NotConfirmed(val reason: String) : AttendanceVerify
        data class Unavailable(val reason: String) : AttendanceVerify
        data class Cancelled(val reason: String) : AttendanceVerify
        data class SessionExpired(val reason: String) : AttendanceVerify
    }

    private enum class AttendanceRejection { ALREADY_DONE, NOT_YET_TIME, OTHER }

    /**
     * 窗口已过期的收口检查点：未到终态的签到 / 签退标记 MISSED 并高优提醒一次；
     * 待核验但窗口已结束的记录清掉重试时间，必要时提醒一次。返回一个可观察的结果。
     */
    private suspend fun checkpointAttendanceExpiry(
        records: MutableMap<LocalDate, SeatLedgerRecord>,
        now: LocalDateTime,
    ): AttendanceRunOutcome? {
        var outcome: AttendanceRunOutcome? = null
        for ((date, original) in records.toList()) {
            var record = original
            var recordChanged = false
            val groups = SeatAttendancePlanner.groups(record.segments, record.attendance)
            for (group in groups) {
                val dayStart = group.date.atStartOfDay()
                val flex = SeatRules.FLEX_WINDOW_MINUTES.toLong()
                val inStart = dayStart.plusMinutes(group.startMinute - flex)
                val inEnd = dayStart.plusMinutes(group.startMinute + flex)
                val outStart = dayStart.plusMinutes(group.endMinute - flex)
                val outEnd = dayStart.plusMinutes(group.endMinute + flex)
                var att = record.attendance.lastOrNull { it.matches(group) }
                    ?: SeatAttendanceRecord.of(group)
                var attChanged = false
                val timeRange = attendanceTimeRange(group.startMinute, group.endMinute)

                if (!att.checkInStatus.isAttendanceTerminal && now.isAfter(inEnd)) {
                    att = att.copy(
                        checkInStatus = CheckInStatus.MISSED,
                        checkInDetail = "已错过自动签到窗口",
                        checkInRetryAt = null,
                        checkInAlerted = true,
                    )
                    attChanged = true
                    outcome = outcome ?: AttendanceRunOutcome.Missed(
                        SeatAttendanceActionKind.CHECK_IN,
                        group.segments.first(),
                        "已错过自动签到窗口",
                    )
                    notify(
                        SeatNotificationComposer.attendanceMissed(
                            group.date,
                            group.seat,
                            timeRange,
                            SeatAttendanceActionKind.CHECK_IN.label,
                            attendanceWindowText(inStart, inEnd),
                        ),
                    )
                } else if (att.checkInStatus == CheckInStatus.CHECKED_IN_UNVERIFIED &&
                    now.isAfter(inEnd) &&
                    (att.checkInRetryAt != null || !att.checkInAlerted)
                ) {
                    val alert = !att.checkInAlerted
                    att = att.copy(checkInRetryAt = null, checkInAlerted = true)
                    attChanged = true
                    if (alert) {
                        val detail = "签到窗口已结束，仍未能核验到已签到状态"
                        outcome = outcome ?: AttendanceRunOutcome.Unverified(
                            SeatAttendanceActionKind.CHECK_IN,
                            group.segments.first(),
                            detail,
                        )
                        notify(
                            SeatNotificationComposer.attendanceUnverified(
                                group.date,
                                group.seat,
                                timeRange,
                                SeatAttendanceActionKind.CHECK_IN.label,
                                detail,
                            ),
                        )
                    }
                }

                if (!att.checkOutStatus.isAttendanceTerminal && now.isAfter(outEnd)) {
                    att = att.copy(
                        checkOutStatus = CheckOutStatus.MISSED,
                        checkOutDetail = "已错过自动签退窗口",
                        checkOutRetryAt = null,
                        checkOutAlerted = true,
                    )
                    attChanged = true
                    outcome = outcome ?: AttendanceRunOutcome.Missed(
                        SeatAttendanceActionKind.CHECK_OUT,
                        group.segments.last(),
                        "已错过自动签退窗口",
                    )
                    notify(
                        SeatNotificationComposer.attendanceMissed(
                            group.date,
                            group.seat,
                            timeRange,
                            SeatAttendanceActionKind.CHECK_OUT.label,
                            attendanceWindowText(outStart, outEnd),
                        ),
                    )
                } else if (att.checkOutStatus == CheckOutStatus.CHECKED_OUT_UNVERIFIED &&
                    now.isAfter(outEnd) &&
                    (att.checkOutRetryAt != null || !att.checkOutAlerted)
                ) {
                    val alert = !att.checkOutAlerted
                    att = att.copy(checkOutRetryAt = null, checkOutAlerted = true)
                    attChanged = true
                    if (alert) {
                        val detail = "签退窗口已结束，仍未能核验到已签退状态"
                        outcome = outcome ?: AttendanceRunOutcome.Unverified(
                            SeatAttendanceActionKind.CHECK_OUT,
                            group.segments.last(),
                            detail,
                        )
                        notify(
                            SeatNotificationComposer.attendanceUnverified(
                                group.date,
                                group.seat,
                                timeRange,
                                SeatAttendanceActionKind.CHECK_OUT.label,
                                detail,
                            ),
                        )
                    }
                }

                if (attChanged) {
                    record = record.upsertAttendance(att, now)
                    recordChanged = true
                }
            }
            if (recordChanged) {
                records[date] = record
                ledger.save(record)
            }
        }
        return outcome
    }

    private suspend fun executeCheckIn(
        records: MutableMap<LocalDate, SeatLedgerRecord>,
        recordDate: LocalDate,
        record: SeatLedgerRecord,
        existing: SeatAttendanceRecord,
        action: SeatAttendanceAction,
        now: LocalDateTime,
    ): AttendanceRunOutcome {
        val anchor = action.anchorSegment
        val timeRange = attendanceTimeRange(action.group.startMinute, action.group.endMinute)
        val windowEnd = action.windowEnd
        if (existing.checkInStatus == CheckInStatus.CHECKED_IN_UNVERIFIED) {
            return when (val verify = verifyAttendance(SeatAttendanceActionKind.CHECK_IN, anchor)) {
                is AttendanceVerify.Confirmed -> {
                    val att = existing.copy(
                        checkInStatus = CheckInStatus.CHECKED_IN,
                        checkInDetail = null,
                        checkInRetryAt = null,
                        checkInAlerted = false,
                    )
                    saveAttendance(records, recordDate, record, att, now)
                    notify(
                        SeatNotificationComposer.attendanceSuccess(
                            action.date, action.seat, timeRange, SeatAttendanceActionKind.CHECK_IN.label,
                        ),
                    )
                    AttendanceRunOutcome.CheckedIn(anchor)
                }
                is AttendanceVerify.Cancelled -> failCheckIn(
                    records, recordDate, record, existing, anchor, action, now, verify.reason,
                )
                is AttendanceVerify.NotConfirmed, is AttendanceVerify.Unavailable -> {
                    val detail = when (verify) {
                        is AttendanceVerify.NotConfirmed -> verify.reason
                        is AttendanceVerify.Unavailable -> verify.reason
                        else -> ""
                    }
                    if (!now.isBefore(windowEnd)) {
                        val alert = !existing.checkInAlerted
                        val att = existing.copy(
                            checkInRetryAt = null,
                            checkInDetail = detail,
                            checkInAlerted = true,
                        )
                        saveAttendance(records, recordDate, record, att, now)
                        if (alert) {
                            notify(
                                SeatNotificationComposer.attendanceUnverified(
                                    action.date,
                                    action.seat,
                                    timeRange,
                                    SeatAttendanceActionKind.CHECK_IN.label,
                                    detail,
                                ),
                            )
                        }
                        AttendanceRunOutcome.Unverified(
                            SeatAttendanceActionKind.CHECK_IN, anchor, detail,
                        )
                    } else {
                        val retryAt = retryAtFor(now, windowEnd) ?: windowEnd
                        val att = existing.copy(checkInRetryAt = retryAt, checkInDetail = detail)
                        saveAttendance(records, recordDate, record, att, now)
                        AttendanceRunOutcome.RetryLater(
                            retryAt, "已提交签到但核验未确认：$detail",
                        )
                    }
                }
                is AttendanceVerify.SessionExpired -> {
                    val att = existing.copy(
                        checkInRetryAt = null,
                        checkInDetail = "核验时登录已过期：${verify.reason}",
                    )
                    saveAttendance(records, recordDate, record, att, now)
                    notify(
                        SeatNotificationComposer.attendanceSessionExpired(
                            action.date,
                            action.seat,
                            timeRange,
                            SeatAttendanceActionKind.CHECK_IN.label,
                            verify.reason,
                        ),
                    )
                    AttendanceRunOutcome.NeedsHuman("超星登录已过期，无法继续核验签到")
                }
            }
        }
        val reserveId = anchor.reserveId?.trim().orEmpty()
        if (reserveId.isEmpty()) {
            return failCheckIn(
                records, recordDate, record, existing, anchor, action, now, "缺少预约编号，无法自动签到",
            )
        }
        return when (val result = writePort.checkIn(anchor.copy(reserveId = reserveId))) {
            is SeatWriteResult.Ok ->
                handleCheckInWriteSuccess(records, recordDate, record, existing, action, now)
            is SeatWriteResult.BusinessError -> when (classifyAttendanceRejection(result.code, result.message)) {
                AttendanceRejection.ALREADY_DONE ->
                    handleCheckInWriteSuccess(records, recordDate, record, existing, action, now)
                AttendanceRejection.NOT_YET_TIME ->
                    handleCheckInNotYetTime(records, recordDate, record, existing, action, now, result.message)
                AttendanceRejection.OTHER ->
                    failCheckIn(
                        records, recordDate, record, existing, anchor, action, now,
                        result.message.ifBlank { "服务端拒绝了签到" },
                    )
            }
            is SeatWriteResult.TransportFailed ->
                handleCheckInTransportFailure(records, recordDate, record, existing, action, now, result.message)
            is SeatWriteResult.SessionExpired -> {
                val reason = "超星登录已过期，无法自动签到"
                val att = existing.copy(
                    checkInStatus = CheckInStatus.CHECK_IN_FAILED,
                    checkInDetail = reason,
                    checkInRetryAt = null,
                    checkInAlerted = true,
                )
                saveAttendance(records, recordDate, record, att, now)
                notify(
                    SeatNotificationComposer.attendanceSessionExpired(
                        action.date,
                        action.seat,
                        timeRange,
                        SeatAttendanceActionKind.CHECK_IN.label,
                        result.message,
                    ),
                )
                AttendanceRunOutcome.NeedsHuman("超星登录已过期，请重新登录后手动签到")
            }
            is SeatWriteResult.NeedsHuman -> {
                val reason = result.message.ifBlank { "需要完成安全验证，已停止自动签到" }
                val att = existing.copy(
                    checkInStatus = CheckInStatus.CHECK_IN_FAILED,
                    checkInDetail = reason,
                    checkInRetryAt = null,
                    checkInAlerted = true,
                )
                saveAttendance(records, recordDate, record, att, now)
                notify(
                    SeatNotificationComposer.attendanceRiskBlocked(
                        action.date,
                        action.seat,
                        timeRange,
                        SeatAttendanceActionKind.CHECK_IN.label,
                        reason,
                    ),
                )
                AttendanceRunOutcome.NeedsHuman(reason)
            }
        }
    }

    private suspend fun handleCheckInWriteSuccess(
        records: MutableMap<LocalDate, SeatLedgerRecord>,
        recordDate: LocalDate,
        record: SeatLedgerRecord,
        existing: SeatAttendanceRecord,
        action: SeatAttendanceAction,
        now: LocalDateTime,
    ): AttendanceRunOutcome {
        val anchor = action.anchorSegment
        val timeRange = attendanceTimeRange(action.group.startMinute, action.group.endMinute)
        return when (val verify = verifyAttendance(SeatAttendanceActionKind.CHECK_IN, anchor)) {
            is AttendanceVerify.Confirmed -> {
                val att = existing.copy(
                    checkInStatus = CheckInStatus.CHECKED_IN,
                    checkInDetail = null,
                    checkInRetryAt = null,
                    checkInAlerted = false,
                )
                saveAttendance(records, recordDate, record, att, now)
                notify(
                    SeatNotificationComposer.attendanceSuccess(
                        action.date, action.seat, timeRange, SeatAttendanceActionKind.CHECK_IN.label,
                    ),
                )
                AttendanceRunOutcome.CheckedIn(anchor)
            }
            is AttendanceVerify.Cancelled ->
                failCheckIn(records, recordDate, record, existing, anchor, action, now, verify.reason)
            is AttendanceVerify.NotConfirmed -> {
                val retryAt = retryAtFor(now, action.windowEnd)
                val att = existing.copy(
                    checkInStatus = CheckInStatus.CHECKED_IN_UNVERIFIED,
                    checkInDetail = verify.reason,
                    checkInRetryAt = retryAt,
                    checkInAlerted = true,
                )
                saveAttendance(records, recordDate, record, att, now)
                notify(
                    SeatNotificationComposer.attendanceUnverified(
                        action.date,
                        action.seat,
                        timeRange,
                        SeatAttendanceActionKind.CHECK_IN.label,
                        verify.reason,
                    ),
                )
                if (retryAt != null) {
                    AttendanceRunOutcome.RetryLater(retryAt, "已提交签到但核验未确认：${verify.reason}")
                } else {
                    AttendanceRunOutcome.Unverified(
                        SeatAttendanceActionKind.CHECK_IN, anchor, verify.reason,
                    )
                }
            }
            is AttendanceVerify.Unavailable -> {
                // 写入本身已成功：核验列表暂时不可用不推翻成功，只记录核验失败。
                val att = existing.copy(
                    checkInStatus = CheckInStatus.CHECKED_IN,
                    checkInDetail = "核验失败：${verify.reason}",
                    checkInRetryAt = null,
                    checkInAlerted = false,
                )
                saveAttendance(records, recordDate, record, att, now)
                notify(
                    SeatNotificationComposer.attendanceSuccess(
                        action.date, action.seat, timeRange, SeatAttendanceActionKind.CHECK_IN.label,
                    ),
                )
                AttendanceRunOutcome.CheckedIn(anchor)
            }
            is AttendanceVerify.SessionExpired -> {
                val att = existing.copy(
                    checkInStatus = CheckInStatus.CHECKED_IN,
                    checkInDetail = "核验失败：${verify.reason}",
                    checkInRetryAt = null,
                    checkInAlerted = false,
                )
                saveAttendance(records, recordDate, record, att, now)
                notify(
                    SeatNotificationComposer.attendanceSessionExpired(
                        action.date,
                        action.seat,
                        timeRange,
                        SeatAttendanceActionKind.CHECK_IN.label,
                        verify.reason,
                    ),
                )
                AttendanceRunOutcome.NeedsHuman("超星登录已过期，签到结果待人工确认")
            }
        }
    }

    private suspend fun handleCheckInNotYetTime(
        records: MutableMap<LocalDate, SeatLedgerRecord>,
        recordDate: LocalDate,
        record: SeatLedgerRecord,
        existing: SeatAttendanceRecord,
        action: SeatAttendanceAction,
        now: LocalDateTime,
        reason: String,
    ): AttendanceRunOutcome {
        val detail = reason.ifBlank { "服务端提示还没到签到时间" }
        if (!now.isBefore(action.windowEnd)) {
            return markCheckInMissed(
                records, recordDate, record, existing, action, now, "签到窗口已结束，服务端仍提示未到时间",
            )
        }
        val retryAt = retryAtFor(now, action.windowEnd) ?: action.windowEnd
        val att = existing.copy(
            checkInStatus = CheckInStatus.WINDOW_OPEN,
            checkInDetail = detail,
            checkInRetryAt = retryAt,
        )
        saveAttendance(records, recordDate, record, att, now)
        return AttendanceRunOutcome.RetryLater(retryAt, "签到服务端提示未到时间：$detail")
    }

    private suspend fun handleCheckInTransportFailure(
        records: MutableMap<LocalDate, SeatLedgerRecord>,
        recordDate: LocalDate,
        record: SeatLedgerRecord,
        existing: SeatAttendanceRecord,
        action: SeatAttendanceAction,
        now: LocalDateTime,
        message: String,
    ): AttendanceRunOutcome {
        val anchor = action.anchorSegment
        val timeRange = attendanceTimeRange(action.group.startMinute, action.group.endMinute)
        return when (val verify = verifyAttendance(SeatAttendanceActionKind.CHECK_IN, anchor)) {
            is AttendanceVerify.Confirmed -> {
                val att = existing.copy(
                    checkInStatus = CheckInStatus.CHECKED_IN,
                    checkInDetail = null,
                    checkInRetryAt = null,
                    checkInAlerted = false,
                )
                saveAttendance(records, recordDate, record, att, now)
                notify(
                    SeatNotificationComposer.attendanceSuccess(
                        action.date, action.seat, timeRange, SeatAttendanceActionKind.CHECK_IN.label,
                    ),
                )
                AttendanceRunOutcome.CheckedIn(anchor)
            }
            is AttendanceVerify.Cancelled ->
                failCheckIn(records, recordDate, record, existing, anchor, action, now, verify.reason)
            is AttendanceVerify.NotConfirmed -> {
                if (now.isBefore(action.windowEnd)) {
                    val retryAt = retryAtFor(now, action.windowEnd) ?: action.windowEnd
                    val att = existing.copy(
                        checkInStatus = CheckInStatus.WINDOW_OPEN,
                        checkInDetail = "传输失败，已确认服务端尚未签到，稍后重试：$message",
                        checkInRetryAt = retryAt,
                    )
                    saveAttendance(records, recordDate, record, att, now)
                    AttendanceRunOutcome.RetryLater(
                        retryAt, "传输失败已核验未签到，窗口内稍后重试：$message",
                    )
                } else {
                    markCheckInMissed(
                        records, recordDate, record, existing, action, now,
                        "传输失败且已确认服务端尚未签到，窗口已结束",
                    )
                }
            }
            is AttendanceVerify.Unavailable -> {
                val retryAt = retryAtFor(now, action.windowEnd)
                val detail = "提交超时或传输失败，无法确认是否已签到（${verify.reason}）"
                val att = existing.copy(
                    checkInStatus = CheckInStatus.CHECKED_IN_UNVERIFIED,
                    checkInDetail = detail,
                    checkInRetryAt = retryAt,
                    checkInAlerted = true,
                )
                saveAttendance(records, recordDate, record, att, now)
                notify(
                    SeatNotificationComposer.attendanceUnverified(
                        action.date,
                        action.seat,
                        timeRange,
                        SeatAttendanceActionKind.CHECK_IN.label,
                        detail,
                    ),
                )
                if (retryAt != null) {
                    AttendanceRunOutcome.RetryLater(retryAt, detail)
                } else {
                    AttendanceRunOutcome.Unverified(
                        SeatAttendanceActionKind.CHECK_IN, anchor, detail,
                    )
                }
            }
            is AttendanceVerify.SessionExpired -> {
                val detail = "传输失败后核验时会话已过期，无法确认是否已签到"
                val att = existing.copy(
                    checkInStatus = CheckInStatus.CHECKED_IN_UNVERIFIED,
                    checkInDetail = detail,
                    checkInRetryAt = null,
                    checkInAlerted = true,
                )
                saveAttendance(records, recordDate, record, att, now)
                notify(
                    SeatNotificationComposer.attendanceSessionExpired(
                        action.date,
                        action.seat,
                        timeRange,
                        SeatAttendanceActionKind.CHECK_IN.label,
                        verify.reason,
                    ),
                )
                AttendanceRunOutcome.NeedsHuman("超星登录已过期，无法确认签到结果")
            }
        }
    }

    private suspend fun failCheckIn(
        records: MutableMap<LocalDate, SeatLedgerRecord>,
        recordDate: LocalDate,
        record: SeatLedgerRecord,
        existing: SeatAttendanceRecord,
        anchor: ReservationSegment,
        action: SeatAttendanceAction,
        now: LocalDateTime,
        reason: String,
    ): AttendanceRunOutcome {
        val timeRange = attendanceTimeRange(action.group.startMinute, action.group.endMinute)
        val att = existing.copy(
            checkInStatus = CheckInStatus.CHECK_IN_FAILED,
            checkInDetail = reason,
            checkInRetryAt = null,
            checkInAlerted = true,
        )
        saveAttendance(records, recordDate, record, att, now)
        notify(
            SeatNotificationComposer.attendanceFailed(
                action.date,
                action.seat,
                timeRange,
                SeatAttendanceActionKind.CHECK_IN.label,
                reason,
            ),
        )
        return AttendanceRunOutcome.Failed(SeatAttendanceActionKind.CHECK_IN, anchor, reason)
    }

    private suspend fun markCheckInMissed(
        records: MutableMap<LocalDate, SeatLedgerRecord>,
        recordDate: LocalDate,
        record: SeatLedgerRecord,
        existing: SeatAttendanceRecord,
        action: SeatAttendanceAction,
        now: LocalDateTime,
        reason: String,
    ): AttendanceRunOutcome {
        val timeRange = attendanceTimeRange(action.group.startMinute, action.group.endMinute)
        val att = existing.copy(
            checkInStatus = CheckInStatus.MISSED,
            checkInDetail = reason,
            checkInRetryAt = null,
            checkInAlerted = true,
        )
        saveAttendance(records, recordDate, record, att, now)
        notify(
            SeatNotificationComposer.attendanceMissed(
                action.date,
                action.seat,
                timeRange,
                SeatAttendanceActionKind.CHECK_IN.label,
                attendanceWindowText(action.windowStart, action.windowEnd),
            ),
        )
        return AttendanceRunOutcome.Missed(SeatAttendanceActionKind.CHECK_IN, action.anchorSegment, reason)
    }

    private suspend fun executeCheckOut(
        records: MutableMap<LocalDate, SeatLedgerRecord>,
        recordDate: LocalDate,
        record: SeatLedgerRecord,
        existing: SeatAttendanceRecord,
        action: SeatAttendanceAction,
        now: LocalDateTime,
    ): AttendanceRunOutcome {
        val anchor = action.anchorSegment
        val timeRange = attendanceTimeRange(action.group.startMinute, action.group.endMinute)
        val windowEnd = action.windowEnd
        if (existing.checkOutStatus == CheckOutStatus.CHECKED_OUT_UNVERIFIED) {
            return when (val verify = verifyAttendance(SeatAttendanceActionKind.CHECK_OUT, anchor)) {
                is AttendanceVerify.Confirmed -> {
                    val att = existing.copy(
                        checkOutStatus = CheckOutStatus.CHECKED_OUT,
                        checkOutDetail = null,
                        checkOutRetryAt = null,
                        checkOutAlerted = false,
                    )
                    saveAttendance(records, recordDate, record, att, now)
                    notify(
                        SeatNotificationComposer.attendanceSuccess(
                            action.date, action.seat, timeRange, SeatAttendanceActionKind.CHECK_OUT.label,
                        ),
                    )
                    AttendanceRunOutcome.CheckedOut(anchor)
                }
                is AttendanceVerify.Cancelled -> failCheckOut(
                    records, recordDate, record, existing, anchor, action, now, verify.reason,
                )
                is AttendanceVerify.NotConfirmed, is AttendanceVerify.Unavailable -> {
                    val detail = when (verify) {
                        is AttendanceVerify.NotConfirmed -> verify.reason
                        is AttendanceVerify.Unavailable -> verify.reason
                        else -> ""
                    }
                    if (!now.isBefore(windowEnd)) {
                        val alert = !existing.checkOutAlerted
                        val att = existing.copy(
                            checkOutRetryAt = null,
                            checkOutDetail = detail,
                            checkOutAlerted = true,
                        )
                        saveAttendance(records, recordDate, record, att, now)
                        if (alert) {
                            notify(
                                SeatNotificationComposer.attendanceUnverified(
                                    action.date,
                                    action.seat,
                                    timeRange,
                                    SeatAttendanceActionKind.CHECK_OUT.label,
                                    detail,
                                ),
                            )
                        }
                        AttendanceRunOutcome.Unverified(
                            SeatAttendanceActionKind.CHECK_OUT, anchor, detail,
                        )
                    } else {
                        val retryAt = retryAtFor(now, windowEnd) ?: windowEnd
                        val att = existing.copy(checkOutRetryAt = retryAt, checkOutDetail = detail)
                        saveAttendance(records, recordDate, record, att, now)
                        AttendanceRunOutcome.RetryLater(
                            retryAt, "已提交签退但核验未确认：$detail",
                        )
                    }
                }
                is AttendanceVerify.SessionExpired -> {
                    val att = existing.copy(
                        checkOutRetryAt = null,
                        checkOutDetail = "核验时登录已过期：${verify.reason}",
                    )
                    saveAttendance(records, recordDate, record, att, now)
                    notify(
                        SeatNotificationComposer.attendanceSessionExpired(
                            action.date,
                            action.seat,
                            timeRange,
                            SeatAttendanceActionKind.CHECK_OUT.label,
                            verify.reason,
                        ),
                    )
                    AttendanceRunOutcome.NeedsHuman("超星登录已过期，无法继续核验签退")
                }
            }
        }
        val reserveId = anchor.reserveId?.trim().orEmpty()
        if (reserveId.isEmpty()) {
            return failCheckOut(
                records, recordDate, record, existing, anchor, action, now, "缺少预约编号，无法自动签退",
            )
        }
        return when (val result = writePort.checkOut(anchor.copy(reserveId = reserveId))) {
            is SeatWriteResult.Ok ->
                handleCheckOutWriteSuccess(records, recordDate, record, existing, action, now)
            is SeatWriteResult.BusinessError -> when (classifyAttendanceRejection(result.code, result.message)) {
                AttendanceRejection.ALREADY_DONE ->
                    handleCheckOutWriteSuccess(records, recordDate, record, existing, action, now)
                AttendanceRejection.NOT_YET_TIME ->
                    handleCheckOutNotYetTime(records, recordDate, record, existing, action, now, result.message)
                AttendanceRejection.OTHER ->
                    failCheckOut(
                        records, recordDate, record, existing, anchor, action, now,
                        result.message.ifBlank { "服务端拒绝了签退" },
                    )
            }
            is SeatWriteResult.TransportFailed ->
                handleCheckOutTransportFailure(records, recordDate, record, existing, action, now, result.message)
            is SeatWriteResult.SessionExpired -> {
                val reason = "超星登录已过期，无法自动签退"
                val att = existing.copy(
                    checkOutStatus = CheckOutStatus.CHECK_OUT_FAILED,
                    checkOutDetail = reason,
                    checkOutRetryAt = null,
                    checkOutAlerted = true,
                )
                saveAttendance(records, recordDate, record, att, now)
                notify(
                    SeatNotificationComposer.attendanceSessionExpired(
                        action.date,
                        action.seat,
                        timeRange,
                        SeatAttendanceActionKind.CHECK_OUT.label,
                        result.message,
                    ),
                )
                AttendanceRunOutcome.NeedsHuman("超星登录已过期，请重新登录后手动签退")
            }
            is SeatWriteResult.NeedsHuman -> {
                val reason = result.message.ifBlank { "需要完成安全验证，已停止自动签退" }
                val att = existing.copy(
                    checkOutStatus = CheckOutStatus.CHECK_OUT_FAILED,
                    checkOutDetail = reason,
                    checkOutRetryAt = null,
                    checkOutAlerted = true,
                )
                saveAttendance(records, recordDate, record, att, now)
                notify(
                    SeatNotificationComposer.attendanceRiskBlocked(
                        action.date,
                        action.seat,
                        timeRange,
                        SeatAttendanceActionKind.CHECK_OUT.label,
                        reason,
                    ),
                )
                AttendanceRunOutcome.NeedsHuman(reason)
            }
        }
    }

    private suspend fun handleCheckOutWriteSuccess(
        records: MutableMap<LocalDate, SeatLedgerRecord>,
        recordDate: LocalDate,
        record: SeatLedgerRecord,
        existing: SeatAttendanceRecord,
        action: SeatAttendanceAction,
        now: LocalDateTime,
    ): AttendanceRunOutcome {
        val anchor = action.anchorSegment
        val timeRange = attendanceTimeRange(action.group.startMinute, action.group.endMinute)
        return when (val verify = verifyAttendance(SeatAttendanceActionKind.CHECK_OUT, anchor)) {
            is AttendanceVerify.Confirmed -> {
                val att = existing.copy(
                    checkOutStatus = CheckOutStatus.CHECKED_OUT,
                    checkOutDetail = null,
                    checkOutRetryAt = null,
                    checkOutAlerted = false,
                )
                saveAttendance(records, recordDate, record, att, now)
                notify(
                    SeatNotificationComposer.attendanceSuccess(
                        action.date, action.seat, timeRange, SeatAttendanceActionKind.CHECK_OUT.label,
                    ),
                )
                AttendanceRunOutcome.CheckedOut(anchor)
            }
            is AttendanceVerify.Cancelled ->
                failCheckOut(records, recordDate, record, existing, anchor, action, now, verify.reason)
            is AttendanceVerify.NotConfirmed -> {
                val retryAt = retryAtFor(now, action.windowEnd)
                val att = existing.copy(
                    checkOutStatus = CheckOutStatus.CHECKED_OUT_UNVERIFIED,
                    checkOutDetail = verify.reason,
                    checkOutRetryAt = retryAt,
                    checkOutAlerted = true,
                )
                saveAttendance(records, recordDate, record, att, now)
                notify(
                    SeatNotificationComposer.attendanceUnverified(
                        action.date,
                        action.seat,
                        timeRange,
                        SeatAttendanceActionKind.CHECK_OUT.label,
                        verify.reason,
                    ),
                )
                if (retryAt != null) {
                    AttendanceRunOutcome.RetryLater(retryAt, "已提交签退但核验未确认：${verify.reason}")
                } else {
                    AttendanceRunOutcome.Unverified(
                        SeatAttendanceActionKind.CHECK_OUT, anchor, verify.reason,
                    )
                }
            }
            is AttendanceVerify.Unavailable -> {
                val att = existing.copy(
                    checkOutStatus = CheckOutStatus.CHECKED_OUT,
                    checkOutDetail = "核验失败：${verify.reason}",
                    checkOutRetryAt = null,
                    checkOutAlerted = false,
                )
                saveAttendance(records, recordDate, record, att, now)
                notify(
                    SeatNotificationComposer.attendanceSuccess(
                        action.date, action.seat, timeRange, SeatAttendanceActionKind.CHECK_OUT.label,
                    ),
                )
                AttendanceRunOutcome.CheckedOut(anchor)
            }
            is AttendanceVerify.SessionExpired -> {
                val att = existing.copy(
                    checkOutStatus = CheckOutStatus.CHECKED_OUT,
                    checkOutDetail = "核验失败：${verify.reason}",
                    checkOutRetryAt = null,
                    checkOutAlerted = false,
                )
                saveAttendance(records, recordDate, record, att, now)
                notify(
                    SeatNotificationComposer.attendanceSessionExpired(
                        action.date,
                        action.seat,
                        timeRange,
                        SeatAttendanceActionKind.CHECK_OUT.label,
                        verify.reason,
                    ),
                )
                AttendanceRunOutcome.NeedsHuman("超星登录已过期，签退结果待人工确认")
            }
        }
    }

    private suspend fun handleCheckOutNotYetTime(
        records: MutableMap<LocalDate, SeatLedgerRecord>,
        recordDate: LocalDate,
        record: SeatLedgerRecord,
        existing: SeatAttendanceRecord,
        action: SeatAttendanceAction,
        now: LocalDateTime,
        reason: String,
    ): AttendanceRunOutcome {
        val detail = reason.ifBlank { "服务端提示还没到签退时间" }
        if (!now.isBefore(action.windowEnd)) {
            return markCheckOutMissed(
                records, recordDate, record, existing, action, now, "签退窗口已结束，服务端仍提示未到时间",
            )
        }
        val retryAt = retryAtFor(now, action.windowEnd) ?: action.windowEnd
        val att = existing.copy(
            checkOutStatus = CheckOutStatus.WINDOW_OPEN,
            checkOutDetail = detail,
            checkOutRetryAt = retryAt,
        )
        saveAttendance(records, recordDate, record, att, now)
        return AttendanceRunOutcome.RetryLater(retryAt, "签退服务端提示未到时间：$detail")
    }

    private suspend fun handleCheckOutTransportFailure(
        records: MutableMap<LocalDate, SeatLedgerRecord>,
        recordDate: LocalDate,
        record: SeatLedgerRecord,
        existing: SeatAttendanceRecord,
        action: SeatAttendanceAction,
        now: LocalDateTime,
        message: String,
    ): AttendanceRunOutcome {
        val anchor = action.anchorSegment
        val timeRange = attendanceTimeRange(action.group.startMinute, action.group.endMinute)
        return when (val verify = verifyAttendance(SeatAttendanceActionKind.CHECK_OUT, anchor)) {
            is AttendanceVerify.Confirmed -> {
                val att = existing.copy(
                    checkOutStatus = CheckOutStatus.CHECKED_OUT,
                    checkOutDetail = null,
                    checkOutRetryAt = null,
                    checkOutAlerted = false,
                )
                saveAttendance(records, recordDate, record, att, now)
                notify(
                    SeatNotificationComposer.attendanceSuccess(
                        action.date, action.seat, timeRange, SeatAttendanceActionKind.CHECK_OUT.label,
                    ),
                )
                AttendanceRunOutcome.CheckedOut(anchor)
            }
            is AttendanceVerify.Cancelled ->
                failCheckOut(records, recordDate, record, existing, anchor, action, now, verify.reason)
            is AttendanceVerify.NotConfirmed -> {
                if (now.isBefore(action.windowEnd)) {
                    val retryAt = retryAtFor(now, action.windowEnd) ?: action.windowEnd
                    val att = existing.copy(
                        checkOutStatus = CheckOutStatus.WINDOW_OPEN,
                        checkOutDetail = "传输失败，已确认服务端尚未签退，稍后重试：$message",
                        checkOutRetryAt = retryAt,
                    )
                    saveAttendance(records, recordDate, record, att, now)
                    AttendanceRunOutcome.RetryLater(
                        retryAt, "传输失败已核验未签退，窗口内稍后重试：$message",
                    )
                } else {
                    markCheckOutMissed(
                        records, recordDate, record, existing, action, now,
                        "传输失败且已确认服务端尚未签退，窗口已结束",
                    )
                }
            }
            is AttendanceVerify.Unavailable -> {
                val retryAt = retryAtFor(now, action.windowEnd)
                val detail = "提交超时或传输失败，无法确认是否已签退（${verify.reason}）"
                val att = existing.copy(
                    checkOutStatus = CheckOutStatus.CHECKED_OUT_UNVERIFIED,
                    checkOutDetail = detail,
                    checkOutRetryAt = retryAt,
                    checkOutAlerted = true,
                )
                saveAttendance(records, recordDate, record, att, now)
                notify(
                    SeatNotificationComposer.attendanceUnverified(
                        action.date,
                        action.seat,
                        timeRange,
                        SeatAttendanceActionKind.CHECK_OUT.label,
                        detail,
                    ),
                )
                if (retryAt != null) {
                    AttendanceRunOutcome.RetryLater(retryAt, detail)
                } else {
                    AttendanceRunOutcome.Unverified(
                        SeatAttendanceActionKind.CHECK_OUT, anchor, detail,
                    )
                }
            }
            is AttendanceVerify.SessionExpired -> {
                val detail = "传输失败后核验时会话已过期，无法确认是否已签退"
                val att = existing.copy(
                    checkOutStatus = CheckOutStatus.CHECKED_OUT_UNVERIFIED,
                    checkOutDetail = detail,
                    checkOutRetryAt = null,
                    checkOutAlerted = true,
                )
                saveAttendance(records, recordDate, record, att, now)
                notify(
                    SeatNotificationComposer.attendanceSessionExpired(
                        action.date,
                        action.seat,
                        timeRange,
                        SeatAttendanceActionKind.CHECK_OUT.label,
                        verify.reason,
                    ),
                )
                AttendanceRunOutcome.NeedsHuman("超星登录已过期，无法确认签退结果")
            }
        }
    }

    private suspend fun failCheckOut(
        records: MutableMap<LocalDate, SeatLedgerRecord>,
        recordDate: LocalDate,
        record: SeatLedgerRecord,
        existing: SeatAttendanceRecord,
        anchor: ReservationSegment,
        action: SeatAttendanceAction,
        now: LocalDateTime,
        reason: String,
    ): AttendanceRunOutcome {
        val timeRange = attendanceTimeRange(action.group.startMinute, action.group.endMinute)
        val att = existing.copy(
            checkOutStatus = CheckOutStatus.CHECK_OUT_FAILED,
            checkOutDetail = reason,
            checkOutRetryAt = null,
            checkOutAlerted = true,
        )
        saveAttendance(records, recordDate, record, att, now)
        notify(
            SeatNotificationComposer.attendanceFailed(
                action.date,
                action.seat,
                timeRange,
                SeatAttendanceActionKind.CHECK_OUT.label,
                reason,
            ),
        )
        return AttendanceRunOutcome.Failed(SeatAttendanceActionKind.CHECK_OUT, anchor, reason)
    }

    private suspend fun markCheckOutMissed(
        records: MutableMap<LocalDate, SeatLedgerRecord>,
        recordDate: LocalDate,
        record: SeatLedgerRecord,
        existing: SeatAttendanceRecord,
        action: SeatAttendanceAction,
        now: LocalDateTime,
        reason: String,
    ): AttendanceRunOutcome {
        val timeRange = attendanceTimeRange(action.group.startMinute, action.group.endMinute)
        val att = existing.copy(
            checkOutStatus = CheckOutStatus.MISSED,
            checkOutDetail = reason,
            checkOutRetryAt = null,
            checkOutAlerted = true,
        )
        saveAttendance(records, recordDate, record, att, now)
        notify(
            SeatNotificationComposer.attendanceMissed(
                action.date,
                action.seat,
                timeRange,
                SeatAttendanceActionKind.CHECK_OUT.label,
                attendanceWindowText(action.windowStart, action.windowEnd),
            ),
        )
        return AttendanceRunOutcome.Missed(SeatAttendanceActionKind.CHECK_OUT, action.anchorSegment, reason)
    }

    private suspend fun verifyAttendance(
        kind: SeatAttendanceActionKind,
        anchor: ReservationSegment,
    ): AttendanceVerify = when (val list = readPort.myReservations(anchor.date)) {
        is SeatReservationsResult.SessionExpired ->
            AttendanceVerify.SessionExpired(list.message)
        is SeatReservationsResult.BusinessError ->
            AttendanceVerify.Unavailable(list.message)
        is SeatReservationsResult.TransportFailed ->
            AttendanceVerify.Unavailable(list.message)
        is SeatReservationsResult.Success -> {
            val unknown = list.reservations.any { !it.isUsableForMatch }
            val match = list.reservations.firstOrNull { it.matches(anchor) }
            when {
                match == null -> AttendanceVerify.NotConfirmed(
                    if (unknown) {
                        "预约列表含无法解析条目，无法确认${kind.label}状态"
                    } else {
                        "超星预约列表暂未显示${kind.label}状态"
                    },
                )
                match.isCancelledStatus ->
                    AttendanceVerify.Cancelled("服务端预约已取消，无法${kind.label}")
                kind == SeatAttendanceActionKind.CHECK_IN && match.isCheckedInStatus ->
                    AttendanceVerify.Confirmed(match.reserveId)
                kind == SeatAttendanceActionKind.CHECK_IN ->
                    AttendanceVerify.NotConfirmed(
                        "超星预约状态为「${match.statusLabel}」，尚未显示学习中",
                    )
                kind == SeatAttendanceActionKind.CHECK_OUT && match.isFinishedStatus ->
                    AttendanceVerify.Confirmed(match.reserveId)
                kind == SeatAttendanceActionKind.CHECK_OUT ->
                    AttendanceVerify.NotConfirmed(
                        "超星预约状态为「${match.statusLabel}」，尚未显示已结束",
                    )
                else -> AttendanceVerify.NotConfirmed("无法确认${kind.label}状态")
            }
        }
    }

    private fun classifyAttendanceRejection(code: String?, message: String): AttendanceRejection {
        val text = (message + " " + code.orEmpty()).lowercase()
        val alreadyDone = listOf(
            "已签到", "已经签到", "重复签到", "已签退", "已经签退", "已退座", "已经退座",
            "已结束", "已完成", "已履约", "无需重复",
        )
        val notYetTime = listOf(
            "未到", "还没到", "时间未到", "未开始", "尚未开始", "尚未到", "未开放",
            "not yet", "too early",
        )
        return when {
            alreadyDone.any { text.contains(it) } -> AttendanceRejection.ALREADY_DONE
            notYetTime.any { text.contains(it) } -> AttendanceRejection.NOT_YET_TIME
            else -> AttendanceRejection.OTHER
        }
    }

    private fun retryAtFor(now: LocalDateTime, windowEnd: LocalDateTime): LocalDateTime? {
        if (!now.isBefore(windowEnd)) return null
        val candidate = now.plusSeconds(SeatRules.ATTENDANCE_RETRY_INTERVAL_SECONDS)
        return if (candidate.isAfter(windowEnd)) windowEnd else candidate
    }

    private suspend fun saveAttendance(
        records: MutableMap<LocalDate, SeatLedgerRecord>,
        recordDate: LocalDate,
        record: SeatLedgerRecord,
        att: SeatAttendanceRecord,
        at: LocalDateTime,
    ) {
        val updated = record.upsertAttendance(att, at)
        records[recordDate] = updated
        ledger.save(updated)
    }

    private fun SeatLedgerRecord.upsertAttendance(
        att: SeatAttendanceRecord,
        at: LocalDateTime,
    ): SeatLedgerRecord {
        val index = attendance.indexOfLast {
            it.date == att.date &&
                it.seat == att.seat &&
                it.groupStartMinute == att.groupStartMinute &&
                it.groupEndMinute == att.groupEndMinute
        }
        val list = if (index >= 0) {
            attendance.toMutableList().also { it[index] = att }
        } else {
            attendance + att
        }
        return copy(attendance = list, updatedAt = at)
    }

    private fun attendanceTimeRange(startMinute: Int, endMinute: Int): String =
        "${SeatRules.formatMinute(startMinute)}–${SeatRules.formatMinute(endMinute)}"

    private fun attendanceWindowText(start: LocalDateTime, end: LocalDateTime): String =
        "${SeatRules.formatMinute(start.hour * 60 + start.minute)}–" +
            SeatRules.formatMinute(end.hour * 60 + end.minute)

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
                val unknown = !list.completePage || list.date != targetDate ||
                    list.reservations.any { !it.isUsableForMatch }
                for (index in pendingIndices) {
                    val segment = current.segments[index]
                    val found = list.reservations.takeIf { list.date == targetDate }?.firstOrNull { it.matches(segment) }
                    if (found != null) {
                        val reserveId = found.reserveId ?: segment.reserveId
                        current = current.appendAttempt(
                            SeatSubmitAttempt(
                                at = clock(),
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
                if (avail.isFree(segment.seat, segment.startMinute, segment.endMinute)) {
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
                                value.reason == AreaUnknownReason.BUSINESS_ERROR)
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
        if (existing != null) {
            if (!replaceUnbooked && existing.completed) {
                return when (existing.status) {
                    SeatLedgerRunStatus.SUCCESS, SeatLedgerRunStatus.PARTIAL -> outcomeFromRecord(existing)
                    else -> BookingRunOutcome.NeedsHuman("旧预约有未能独立确认的提交结果，请先核实；未提交新方案")
                }
            }
            if (!replaceUnbooked && existing.segments.map(::segmentKey).toSet() != plan.segments.map(::segmentKey).toSet()) {
                return BookingRunOutcome.NeedsHuman("已有未完成的预约方案，请先核实原预约；未提交新方案")
            }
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
        val existingKeys = record.segments.map(::segmentKey).toSet()
        val newSegments = plan.segments.filter { segmentKey(it) !in existingKeys }
        if (newSegments.isNotEmpty()) {
            val quota = quotaFor(date, record.segments)
            quotaProblem(quota)?.let { return BookingRunOutcome.NeedsHuman(it) }
            if (newSegments.size > (quota as SeatQuota.Known).remaining) {
                return BookingRunOutcome.NeedsHuman("学习通已有预约，剩余额度不足；请减少时段后重新确认")
            }
        }
        record = record.copy(
            room = plan.room,
            seat = plan.seat,
            studyPeriod = plan.studyPeriod,
            segments = record.segments + newSegments,
            uncovered = plan.uncovered,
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
                    notifyFinal(record)
                    return outcomeFromRecord(record)
                }
                is SubmitPhase.SwitchSeat -> {
                    record = finalizeRecord(markExhausted(phase.record))
                    ledger.save(record)
                    notifyFinal(record)
                    return outcomeFromRecord(record)
                }
                is SubmitPhase.Stop -> {
                    ledger.save(phase.record)
                    notify(phase.notification)
                    return phase.outcome
                }
            }
        }
    }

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
            if (segment.status == SegmentStatus.RESERVED || segment.status == SegmentStatus.FAILED) {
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
                val quota = quotaFor(targetDate, current.segments)
                val problem = quotaProblem(quota)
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
                val unknown = list.reservations.any { !it.isUsableForMatch }
                val match = list.reservations.firstOrNull { it.matches(segment) }
                var updated = record
                if (match != null) {
                    val reserveId = match.reserveId ?: segment.reserveId
                    updated = updated.appendAttempt(
                        SeatSubmitAttempt(
                            at = at,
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
                val match = list.reservations.takeIf { list.date == targetDate }?.firstOrNull { it.matches(segment) }
                val unknown = !list.completePage || list.date != targetDate ||
                    list.reservations.any { !it.isUsableForMatch }
                when {
                    match != null -> {
                        val reserveId = match.reserveId ?: segment.reserveId
                        val updated = record.appendAttempt(
                            SeatSubmitAttempt(
                                at = at,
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
        return (planUncovered + failed).sortedWith(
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
        val bookingGate: Mutex = Mutex()
    }
}
