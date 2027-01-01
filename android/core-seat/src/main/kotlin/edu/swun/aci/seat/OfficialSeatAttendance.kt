package edu.swun.aci.seat

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 同一进程的预约写入和只读履约回填不能互相覆盖按日账本。 */
internal val seatLedgerGate = Mutex()

/** 自动签到与页面「立即签到」共用同一把串行门：同一时刻最多一次签到提交，绝不双发。 */
internal val seatCheckInGate = Mutex()

/** 页面「立即签到」指向的连续组（由核心投影给出，页面不自己算）。 */
data class SeatCheckInTarget(
    val date: LocalDate,
    val roomId: Int?,
    val seat: String,
    val groupStartMinute: Int,
    val groupEndMinute: Int,
)

/** 手动「立即签到」的显式结果；页面如实显示，不编造成功。 */
sealed interface SeatManualCheckInOutcome {
    val message: String

    data class CheckedIn(
        val date: LocalDate,
        val seat: String,
        val timeRange: String,
        override val message: String,
    ) : SeatManualCheckInOutcome

    data class Unverified(
        val date: LocalDate,
        val seat: String,
        val timeRange: String,
        override val message: String,
    ) : SeatManualCheckInOutcome

    data class Failed(
        val date: LocalDate?,
        val seat: String?,
        val timeRange: String?,
        val reason: String,
    ) : SeatManualCheckInOutcome {
        override val message: String
            get() = listOfNotNull(date?.let { "${it.monthValue} 月 ${it.dayOfMonth} 日" }, seat?.let { "$it 号" }, timeRange, reason)
                .joinToString(" · ")
    }

    data class OutOfWindow(
        val date: LocalDate?,
        val seat: String?,
        val timeRange: String?,
        override val message: String,
    ) : SeatManualCheckInOutcome

    data class NotNeeded(override val message: String) : SeatManualCheckInOutcome

    data class Busy(override val message: String = "正在签到中，请稍候") : SeatManualCheckInOutcome
}

/**
 * 图书馆座位签到 / 签退的核心执行器。
 *
 * - 签到（#116）：窗口内先以校方只读预约列表确认「待履约」，再调用 [SeatWritePort.checkIn]
 *   写签到接口，写后仍以校方列表核验；只有校方记录确认才记「已签到」。窗口内遇到「还没到时间」
 *   或可重试失败按 60 秒间隔重试；窗口结束仍未成功记「已错过」并只提醒一次。
 * - 签退：仍按既有规则观察校方状态与提醒，不自动提交签退。
 * - 自动入口 [advance] 与页面手动入口 [checkInNow] 共用同一套结果分类、核验、账本记录与通知，
 *   并共用串行门 [seatCheckInGate]。
 * - 校方预约列表只作为只读输入（核验与候选来源），不写入预约账本；账本只记录签到 / 签退状态。
 */
internal class OfficialSeatAttendance(
    private val read: SeatReadPort,
    private val ledger: SeatLedgerStore,
    private val notify: suspend (SeatNotification) -> Unit,
    private val write: SeatWritePort? = null,
) {

    /**
     * 自动到点入口：检查点 + 到期签到 / 签退观察，一次处理所有到期连续组（写入串行）。
     *
     * [resumeBlocked] 为 true 时（回到前台 / 重新登录后）才重试此前因会话过期、风控或无法核实
     * 而停在「待按校方提示」的连续组；定时唤醒不会盲目重复提交。
     */
    suspend fun advance(now: LocalDateTime, resumeBlocked: Boolean = false): AttendanceRunOutcome {
        if (!seatCheckInGate.tryLock()) return AttendanceRunOutcome.Idle("正在签到中，本次不重复执行")
        try {
            return seatLedgerGate.withLock { advanceLocked(now, resumeBlocked) }
        } finally {
            seatCheckInGate.unlock()
        }
    }

    /** 页面「立即签到」手动入口：窗口内任何时刻可用，与自动共用同一套逻辑与串行门。 */
    suspend fun checkInNow(now: LocalDateTime, target: SeatCheckInTarget?): SeatManualCheckInOutcome {
        if (!seatCheckInGate.tryLock()) return SeatManualCheckInOutcome.Busy()
        try {
            return seatLedgerGate.withLock { checkInNowLocked(now, target) }
        } finally {
            seatCheckInGate.unlock()
        }
    }

    // ------------------------------------------------------------------
    // 自动到点入口
    // ------------------------------------------------------------------

    private suspend fun advanceLocked(now: LocalDateTime, resumeBlocked: Boolean): AttendanceRunOutcome {
        val today = now.toLocalDate()
        val dates = listOf(today.minusDays(1), today, today.plusDays(1))
        val records = LinkedHashMap<LocalDate, SeatLedgerRecord>()
        for (date in dates) {
            when (val loaded = ledger.load(date)) {
                is SeatLedgerLoad.Corrupt -> {
                    notify(SeatNotificationComposer.ledgerCorrupt(date, loaded.reason))
                    return AttendanceRunOutcome.NeedsHuman("预约账本损坏，未执行签到")
                }
                SeatLedgerLoad.Missing -> Unit
                is SeatLedgerLoad.Loaded -> records[date] = loaded.record
            }
        }
        val outcomes = mutableListOf<AttendanceRunOutcome>()
        for ((_, record) in records) {
            val ctx = DateContext(record)
            val baseGroups = SeatAttendancePlanner.groups(record.segments, record.attendance)
            if (baseGroups.none { needsAutoWork(it, now, resumeBlocked) }) continue
            val groups = if (baseGroups.any { needsOfficialRead(it, now) }) {
                val initial = ctx.reservations(record.date)
                withOfficialCandidates(ctx, baseGroups, initial, record.date)
            } else {
                baseGroups
            }
            for (group in groups) {
                if (!needsAutoWork(group, now, resumeBlocked)) continue
                handleCheckIn(ctx, group, groups, now, manual = false)?.let { update ->
                    applyEntry(ctx, group, groups, update)
                    outcomes += update.outcome
                }
                handleCheckOut(ctx, group, groups, now)?.let { update ->
                    applyEntry(ctx, group, groups, update)
                    outcomes += update.outcome
                }
            }
            persist(ctx, record, now)
            ctx.notes.forEach { notify(it) }
        }
        return pickOutcome(outcomes)
    }

    private fun needsAutoWork(group: SeatAttendanceGroup, now: LocalDateTime, resumeBlocked: Boolean): Boolean {
        val dayStart = group.date.atStartOfDay()
        val inStart = dayStart.plusMinutes(group.startMinute.toLong() - SeatRules.FLEX_WINDOW_MINUTES)
        val inEnd = dayStart.plusMinutes(group.startMinute.toLong() + SeatRules.FLEX_WINDOW_MINUTES)
        val inStatus = group.checkInStatus
        val inRetry = group.checkInRetryAt
        val checkInWork = when {
            inStatus == CheckInStatus.CHECKED_IN || inStatus == CheckInStatus.CHECK_IN_FAILED || inStatus == CheckInStatus.MISSED -> false
            now.isAfter(inEnd) -> when {
                inStatus == CheckInStatus.CHECKED_IN_UNVERIFIED -> inRetry != null || !group.checkInAlerted
                else -> true
            }
            now.isBefore(inStart) -> false
            else -> when (inStatus) {
                CheckInStatus.CHECKED_IN_UNVERIFIED -> inRetry != null && !inRetry.isAfter(now)
                CheckInStatus.OFFICIAL_ACTION_REQUIRED, CheckInStatus.STATUS_UNKNOWN ->
                    resumeBlocked || (inRetry != null && !inRetry.isAfter(now))
                else -> inRetry == null || !inRetry.isAfter(now)
            }
        }
        if (checkInWork) return true

        val outStart = dayStart.plusMinutes(group.endMinute.toLong() - SeatRules.FLEX_WINDOW_MINUTES)
        val outStatus = group.checkOutStatus
        val outRetry = group.checkOutRetryAt
        if (now.isBefore(outStart)) return false
        if (outRetry != null && outRetry.isAfter(now)) return false
        return when (outStatus) {
            CheckOutStatus.CHECKED_OUT, CheckOutStatus.CHECK_OUT_FAILED, CheckOutStatus.MISSED -> false
            CheckOutStatus.CHECKED_OUT_UNVERIFIED -> outRetry != null && !outRetry.isAfter(now)
            else -> true
        }
    }

    /** 只有需要向校方确认 / 核验时才读取预约列表；纯窗口结束检查点不碰网络。 */
    private fun needsOfficialRead(group: SeatAttendanceGroup, now: LocalDateTime): Boolean {
        val dayStart = group.date.atStartOfDay()
        val inStart = dayStart.plusMinutes(group.startMinute.toLong() - SeatRules.FLEX_WINDOW_MINUTES)
        val inEnd = dayStart.plusMinutes(group.startMinute.toLong() + SeatRules.FLEX_WINDOW_MINUTES)
        val inStatus = group.checkInStatus
        val inRetry = group.checkInRetryAt
        if (!now.isBefore(inStart) && !now.isAfter(inEnd) &&
            inStatus !in setOf(CheckInStatus.CHECKED_IN, CheckInStatus.CHECK_IN_FAILED, CheckInStatus.MISSED)
        ) {
            if (inStatus != CheckInStatus.CHECKED_IN_UNVERIFIED) return true
            if (inRetry != null && !inRetry.isAfter(now)) return true
        }
        val outStart = dayStart.plusMinutes(group.endMinute.toLong() - SeatRules.FLEX_WINDOW_MINUTES)
        val outEnd = dayStart.plusMinutes(group.endMinute.toLong() + SeatRules.FLEX_WINDOW_MINUTES)
        val outStatus = group.checkOutStatus
        val outRetry = group.checkOutRetryAt
        if (now.isBefore(outStart) || now.isAfter(outEnd)) return false
        if (outStatus in setOf(CheckOutStatus.CHECKED_OUT, CheckOutStatus.CHECK_OUT_FAILED, CheckOutStatus.MISSED)) return false
        if (outStatus == CheckOutStatus.CHECKED_OUT_UNVERIFIED && (outRetry == null || outRetry.isAfter(now))) return false
        if (outRetry != null && outRetry.isAfter(now)) return false
        return true
    }

    /** 以校方只读预约列表补充候选连续组：只存在于校方列表的待履约预约也纳入本次执行，不写账本。 */
    private fun withOfficialCandidates(
        ctx: DateContext,
        baseGroups: List<SeatAttendanceGroup>,
        initial: SeatReservationsResult,
        date: LocalDate,
    ): List<SeatAttendanceGroup> {
        if (initial !is SeatReservationsResult.Success || !initial.completePage) return baseGroups
        val existing = ctx.record.segments
        val synthetic = mutableListOf<ReservationSegment>()
        for (row in initial.reservations) {
            if (row.status != SeatReservationRecord.STATUS_PENDING) continue
            val id = row.reserveId?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val roomId = row.roomId ?: continue
            val seat = row.seat?.let { SeatNumbers.normalizeOrNull(it) } ?: continue
            val start = row.startMinute ?: continue
            val end = row.endMinute ?: continue
            if (row.date != date || start !in 0 until end || end > SeatRules.MINUTES_PER_DAY) continue
            if (!SeatRules.isSlotAligned(start) || !SeatRules.isSlotAligned(end)) continue
            if (existing.any { seg -> segmentMatchesRow(seg, row, date) }) continue
            val segment = runCatching {
                ReservationSegment(
                    date = date,
                    room = SeatRoom(roomId, row.roomName?.takeIf { it.isNotBlank() } ?: "图书馆座位"),
                    seat = seat,
                    startMinute = start,
                    endMinute = end,
                    reserveId = id,
                    status = SegmentStatus.RESERVED,
                )
            }.getOrNull() ?: continue
            if (baseGroups.any { group -> group.segments.any { it.reserveId == id } }) continue
            synthetic += segment
        }
        if (synthetic.isEmpty()) return baseGroups
        return SeatAttendancePlanner.groups(ctx.record.segments + synthetic, ctx.attendance)
    }

    private fun segmentMatchesRow(segment: ReservationSegment, row: SeatReservationRecord, date: LocalDate): Boolean {
        val segId = segment.reserveId?.trim()?.takeIf { it.isNotEmpty() }
        val rowId = row.reserveId?.trim()?.takeIf { it.isNotEmpty() }
        if (segId != null && rowId != null) return segId == rowId
        val seat = row.seat?.let { SeatNumbers.normalizeOrNull(it) }
        return segment.date == date && row.date == date &&
            (row.roomId == null || row.roomId == segment.room.id) &&
            seat == segment.seat && row.startMinute == segment.startMinute && row.endMinute == segment.endMinute
    }

    // ------------------------------------------------------------------
    // 页面手动入口
    // ------------------------------------------------------------------

    private suspend fun checkInNowLocked(now: LocalDateTime, target: SeatCheckInTarget?): SeatManualCheckInOutcome {
        val today = now.toLocalDate()
        val dates = listOf(today.minusDays(1), today, today.plusDays(1))
        val records = LinkedHashMap<LocalDate, SeatLedgerRecord>()
        for (date in dates) {
            when (val loaded = ledger.load(date)) {
                is SeatLedgerLoad.Corrupt -> {
                    notify(SeatNotificationComposer.ledgerCorrupt(date, loaded.reason))
                    return SeatManualCheckInOutcome.Failed(null, null, null, "预约账本损坏，无法签到")
                }
                SeatLedgerLoad.Missing -> Unit
                is SeatLedgerLoad.Loaded -> records[date] = loaded.record
            }
        }
        data class Candidate(
            val ctx: DateContext,
            val groups: List<SeatAttendanceGroup>,
            val group: SeatAttendanceGroup,
            val inWindow: Boolean,
            val beforeWindow: Boolean,
        )
        val candidates = mutableListOf<Candidate>()
        for ((_, record) in records) {
            val ctx = DateContext(record)
            val groups = SeatAttendancePlanner.groups(record.segments, record.attendance)
            for (group in groups) {
                if (target != null && !groupMatchesTarget(group, target)) continue
                val start = group.date.atStartOfDay().plusMinutes(group.startMinute.toLong() - SeatRules.FLEX_WINDOW_MINUTES)
                val end = group.date.atStartOfDay().plusMinutes(group.startMinute.toLong() + SeatRules.FLEX_WINDOW_MINUTES)
                candidates += Candidate(ctx, groups, group, !now.isBefore(start) && !now.isAfter(end), now.isBefore(start))
            }
        }
        if (candidates.isEmpty()) {
            return SeatManualCheckInOutcome.NotNeeded("当前没有可签到的预约")
        }
        val chosen = candidates.firstOrNull { it.inWindow && manualActionable(it.group) }
            ?: candidates.firstOrNull { it.inWindow }
        if (chosen == null) {
            val first = candidates.minByOrNull { it.group.date.atStartOfDay().plusMinutes(it.group.startMinute.toLong()) }!!
            val slot = rangeText(first.group)
            return SeatManualCheckInOutcome.OutOfWindow(
                first.group.date, first.group.seat, slot,
                if (first.beforeWindow) "还没到签到窗口，稍后再试" else "签到窗口已过（${checkInWindowText(first.group)}）",
            )
        }
        ctx@ run {
            val group = chosen.group
            val slot = rangeText(group)
            if (group.checkInStatus == CheckInStatus.MISSED) {
                return SeatManualCheckInOutcome.OutOfWindow(group.date, group.seat, slot, "签到窗口已过")
            }
            if (group.checkInStatus == CheckInStatus.CHECKED_IN) {
                return SeatManualCheckInOutcome.NotNeeded("已签到，无需重复签到")
            }
            if (group.checkInStatus == CheckInStatus.CHECK_IN_FAILED) {
                val detail = chosen.ctx.detailOf(group) ?: "此前签到失败"
                return SeatManualCheckInOutcome.Failed(group.date, group.seat, slot, detail)
            }
            val update = handleCheckIn(chosen.ctx, group, chosen.groups, now, manual = true)
                ?: return SeatManualCheckInOutcome.NotNeeded("当前没有需要立即执行的签到")
            applyEntry(chosen.ctx, group, chosen.groups, update)
            persist(chosen.ctx, chosen.ctx.record, now)
            chosen.ctx.notes.forEach { notify(it) }
            val entry = update.entry
            return when (entry.checkInStatus) {
                CheckInStatus.CHECKED_IN -> SeatManualCheckInOutcome.CheckedIn(
                    group.date, group.seat, slot, entry.checkInDetail?.takeIf { it.isNotBlank() } ?: "校方记录已确认签到",
                )
                CheckInStatus.CHECKED_IN_UNVERIFIED -> SeatManualCheckInOutcome.Unverified(
                    group.date, group.seat, slot, entry.checkInDetail?.takeIf { it.isNotBlank() } ?: "签到结果待核验",
                )
                CheckInStatus.OFFICIAL_ACTION_REQUIRED, CheckInStatus.STATUS_UNKNOWN -> SeatManualCheckInOutcome.Failed(
                    group.date, group.seat, slot, entry.checkInDetail?.takeIf { it.isNotBlank() } ?: "需要按校方提示处理",
                )
                CheckInStatus.CHECK_IN_FAILED -> SeatManualCheckInOutcome.Failed(
                    group.date, group.seat, slot, entry.checkInDetail?.takeIf { it.isNotBlank() } ?: "签到失败",
                )
                CheckInStatus.MISSED -> SeatManualCheckInOutcome.OutOfWindow(group.date, group.seat, slot, "签到窗口已过")
                else -> {
                    val reason = entry.checkInDetail?.takeIf { it.isNotBlank() }
                        ?: (update.outcome as? AttendanceRunOutcome.RetryLater)?.reason
                        ?: "签到未完成，请稍后重试"
                    SeatManualCheckInOutcome.Failed(group.date, group.seat, slot, reason)
                }
            }
        }
    }

    private fun manualActionable(group: SeatAttendanceGroup): Boolean = when (group.checkInStatus) {
        CheckInStatus.CHECKED_IN, CheckInStatus.CHECK_IN_FAILED, CheckInStatus.MISSED -> false
        else -> true
    }

    private fun groupMatchesTarget(group: SeatAttendanceGroup, target: SeatCheckInTarget): Boolean =
        group.date == target.date &&
            (target.roomId == null || target.roomId == group.room.id) &&
            group.seat == target.seat &&
            group.startMinute == target.groupStartMinute &&
            group.endMinute == target.groupEndMinute

    // ------------------------------------------------------------------
    // 签到状态机（自动与手动共用）
    // ------------------------------------------------------------------

    private data class EntryUpdate(
        val entry: SeatAttendanceRecord,
        val outcome: AttendanceRunOutcome,
        val note: SeatNotification? = null,
        val cancelSegments: Boolean = false,
    )

    private sealed interface RowLookup {
        data class CheckedIn(val label: String) : RowLookup
        data object Cancelled : RowLookup
        data class Finished(val label: String) : RowLookup
        data object NotFound : RowLookup
        data object Pending : RowLookup
        data class Ambiguous(val message: String) : RowLookup
    }

    private suspend fun handleCheckIn(
        ctx: DateContext,
        group: SeatAttendanceGroup,
        groups: List<SeatAttendanceGroup>,
        now: LocalDateTime,
        manual: Boolean,
    ): EntryUpdate? {
        val prior = SeatAttendancePlanner.matchingRecord(ctx.attendance, group, groups)
        var entry = (prior ?: SeatAttendanceRecord.of(group)).copy(roomId = group.room.id)
        val anchor = group.segments.first()
        val dayStart = group.date.atStartOfDay()
        val winStart = dayStart.plusMinutes(group.startMinute.toLong() - SeatRules.FLEX_WINDOW_MINUTES)
        val winEnd = dayStart.plusMinutes(group.startMinute.toLong() + SeatRules.FLEX_WINDOW_MINUTES)
        val slot = rangeText(group)
        val window = checkInWindowText(group)
        val status = entry.checkInStatus

        if (status == CheckInStatus.CHECKED_IN || status == CheckInStatus.CHECK_IN_FAILED || status == CheckInStatus.MISSED) {
            return null
        }

        // 窗口已结束：停止提交，收敛为终态（待核验保持待核验，其余记错过）。
        if (now.isAfter(winEnd)) {
            if (status == CheckInStatus.CHECKED_IN_UNVERIFIED) {
                if (entry.checkInRetryAt == null && entry.checkInAlerted) return null
                val wasAlerted = entry.checkInAlerted
                val updated = entry.copy(
                    checkInDetail = entry.checkInDetail ?: "签到请求已提交，窗口结束前未能从校方记录确认",
                    checkInRetryAt = null,
                    checkInAlerted = true,
                )
                val note = if (!wasAlerted) {
                    SeatNotificationComposer.attendanceUnverified(
                        group.date, group.seat, slot, "签到", updated.checkInDetail.orEmpty(),
                    )
                } else null
                return EntryUpdate(updated, AttendanceRunOutcome.Unverified(SeatAttendanceActionKind.CHECK_IN, anchor, updated.checkInDetail.orEmpty()), note)
            }
            val wasMissedAlerted = entry.checkInMissedAlerted
            val updated = entry.copy(
                checkInStatus = CheckInStatus.MISSED,
                checkInDetail = "签到窗口已过（$window），未能完成自动签到",
                checkInRetryAt = null,
                checkInAlerted = true,
                checkInMissedAlerted = true,
            )
            val note = if (!wasMissedAlerted) {
                SeatNotificationComposer.attendanceMissed(group.date, group.seat, slot, "签到", window)
            } else null
            return EntryUpdate(updated, AttendanceRunOutcome.Missed(SeatAttendanceActionKind.CHECK_IN, anchor, "签到窗口已过"), note)
        }

        if (now.isBefore(winStart)) return null

        if (status == CheckInStatus.CHECKED_IN_UNVERIFIED) {
            return verifyOnlyCheckIn(ctx, entry, group, anchor, now)
        }

        if (!manual) {
            val retry = entry.checkInRetryAt
            if (status in setOf(CheckInStatus.WINDOW_OPEN, CheckInStatus.NOT_YET_WINDOW) && retry != null && retry.isAfter(now)) {
                return null
            }
        }
        return attemptCheckIn(ctx, entry, group, anchor, now, winStart, winEnd, slot, window)
    }

    private suspend fun attemptCheckIn(
        ctx: DateContext,
        entry: SeatAttendanceRecord,
        group: SeatAttendanceGroup,
        anchor: ReservationSegment,
        now: LocalDateTime,
        winStart: LocalDateTime,
        winEnd: LocalDateTime,
        slot: String,
        window: String,
    ): EntryUpdate {
        val list = ctx.reservations(group.date)
        return when (list) {
            is SeatReservationsResult.SessionExpired -> blockOnOfficial(
                entry, group, anchor,
                detail = "超星登录已过期，请重新登录后点「立即签到」",
                kind = NotificationKindFor.SESSION_EXPIRED,
                detailMessage = list.message,
                now = now,
                winEnd = winEnd,
            )
            is SeatReservationsResult.TransportFailed -> retryable(
                entry, group, anchor, now, winEnd, "暂时无法连接学习通，稍后自动重试",
            )
            is SeatReservationsResult.BusinessError -> {
                if (ChaoxingSeatRisk.reason(list.message) != null) {
                    blockOnOfficial(
                        entry, group, anchor,
                        detail = "遇到安全验证，请打开学习通处理后再试",
                        kind = NotificationKindFor.RISK_BLOCKED,
                        detailMessage = list.message,
                        now = now,
                        winEnd = winEnd,
                    )
                } else {
                    blockOnOfficial(
                        entry, group, anchor,
                        detail = list.message.ifBlank { "校方预约列表暂时无法确认，请查看学习通" },
                        kind = NotificationKindFor.UNVERIFIED,
                        detailMessage = list.message,
                        now = now,
                        winEnd = winEnd,
                    )
                }
            }
            is SeatReservationsResult.Success -> when (val lookup = lookup(list, anchor)) {
                is RowLookup.CheckedIn -> confirmedCheckedIn(entry, group, anchor, lookup.label)
                RowLookup.Cancelled -> cancelledFailure(entry, group, anchor, "校方显示该笔预约已取消")
                is RowLookup.Finished -> failedFinal(entry, group, anchor, "学习通显示：${lookup.label}，该预约已结束")
                RowLookup.NotFound -> failedFinal(entry, group, anchor, "学习通未找到这笔预约记录，未提交签到")
                RowLookup.Pending -> submitCheckIn(ctx, entry, group, anchor, now, winEnd, slot, window)
                is RowLookup.Ambiguous -> blockOnOfficial(
                    entry, group, anchor,
                    detail = lookup.message,
                    kind = NotificationKindFor.UNVERIFIED,
                    detailMessage = null,
                    now = now,
                    winEnd = winEnd,
                )
            }
        }
    }

    private suspend fun submitCheckIn(
        ctx: DateContext,
        entry: SeatAttendanceRecord,
        group: SeatAttendanceGroup,
        anchor: ReservationSegment,
        now: LocalDateTime,
        winEnd: LocalDateTime,
        slot: String,
        window: String,
    ): EntryUpdate {
        val port = write ?: return failedFinal(entry, group, anchor, "当前没有可用的签到通道")
        return when (val result = port.checkIn(anchor)) {
            is SeatWriteResult.Ok -> verifyAfterSubmit(ctx, entry, group, anchor, now, winEnd, slot, window, transportFirst = false)
            is SeatWriteResult.TransportFailed -> verifyAfterSubmit(
                ctx, entry, group, anchor, now, winEnd, slot, window, transportFirst = true,
            )
            is SeatWriteResult.BusinessError -> classifyBusinessReject(ctx, entry, group, anchor, result.message, now, winEnd, slot, window)
            is SeatWriteResult.SessionExpired -> blockOnOfficial(
                entry, group, anchor,
                detail = "超星登录已过期，请重新登录后点「立即签到」",
                kind = NotificationKindFor.SESSION_EXPIRED,
                detailMessage = result.message,
                now = now,
                winEnd = winEnd,
            )
            is SeatWriteResult.NeedsHuman -> blockOnOfficial(
                entry, group, anchor,
                detail = "遇到安全验证，请打开学习通处理后再试",
                kind = NotificationKindFor.RISK_BLOCKED,
                detailMessage = result.message,
                now = now,
                winEnd = winEnd,
            )
        }
    }

    private suspend fun classifyBusinessReject(
        ctx: DateContext,
        entry: SeatAttendanceRecord,
        group: SeatAttendanceGroup,
        anchor: ReservationSegment,
        rawMessage: String,
        now: LocalDateTime,
        winEnd: LocalDateTime,
        slot: String,
        window: String,
    ): EntryUpdate {
        val message = rawMessage.ifBlank { "服务拒绝了签到请求" }
        val text = message.lowercase()
        val already = listOf("已签到", "已经签到", "已打卡", "重复签到").any { text.contains(it) }
        val notYet = listOf("还没到", "没到时间", "未到时间", "未开始", "签到未开始", "不在签到时间", "不在可签到", "时间未到").any { text.contains(it) }
        val cancelled = listOf("已取消", "不存在", "已失效").any { text.contains(it) }
        val expired = listOf("已过期", "已结束", "已违约").any { text.contains(it) }
        return when {
            already -> verifyAfterSubmit(ctx, entry, group, anchor, now, winEnd, slot, window, transportFirst = false)
            notYet -> retryable(entry, group, anchor, now, winEnd, message)
            cancelled -> failedFinal(
                entry, group, anchor, message,
                cancelSegments = text.contains("取消"),
            )
            expired -> failedFinal(entry, group, anchor, message)
            else -> failedFinal(entry, group, anchor, message)
        }
    }

    /**
     * 写后核验。transportFirst 表示写请求本身传输失败、先核对校方列表再决定：
     * 已签到记成功；确认未签到且仍在窗口内安排重试；无法确认记待核验且不重复提交。
     */
    private suspend fun verifyAfterSubmit(
        ctx: DateContext,
        entry: SeatAttendanceRecord,
        group: SeatAttendanceGroup,
        anchor: ReservationSegment,
        now: LocalDateTime,
        winEnd: LocalDateTime,
        slot: String,
        window: String,
        transportFirst: Boolean,
    ): EntryUpdate {
        val list = ctx.refreshReservations(group.date)
        if (list is SeatReservationsResult.Success) {
            when (val lookup = lookup(list, anchor)) {
                is RowLookup.CheckedIn -> return confirmedCheckedIn(entry, group, anchor, lookup.label)
                RowLookup.Cancelled -> return cancelledFailure(entry, group, anchor, "校方显示该笔预约已取消")
                is RowLookup.Finished -> return failedFinal(entry, group, anchor, "学习通显示：${lookup.label}，该预约已结束")
                RowLookup.NotFound, RowLookup.Pending -> {
                    if (transportFirst) {
                        return retryable(entry, group, anchor, now, winEnd, "提交结果未确认，稍后自动重试签到")
                    }
                    return unverified(
                        entry, group, anchor, now, winEnd, slot, window,
                        detail = "签到请求已提交，正在等待校方记录更新",
                        kind = NotificationKindFor.UNVERIFIED,
                    )
                }
                is RowLookup.Ambiguous -> {
                    if (transportFirst) {
                        return unverified(
                            entry, group, anchor, now, winEnd, slot, window,
                            detail = "提交结果未确认：${lookup.message}",
                            kind = NotificationKindFor.UNVERIFIED,
                        )
                    }
                    return unverified(
                        entry, group, anchor, now, winEnd, slot, window,
                        detail = "签到请求已提交，暂未能核实校方记录",
                        kind = NotificationKindFor.UNVERIFIED,
                    )
                }
            }
        }
        if (transportFirst) {
            return unverified(
                entry, group, anchor, now, winEnd, slot, window,
                detail = "签到请求的提交结果未确认，正在核对校方记录",
                kind = NotificationKindFor.UNVERIFIED,
            )
        }
        return when (list) {
            is SeatReservationsResult.SessionExpired -> unverified(
                entry, group, anchor, now, winEnd, slot, window,
                detail = "签到请求已提交，但超星登录已过期，暂时无法核验",
                kind = NotificationKindFor.SESSION_EXPIRED,
            )
            else -> unverified(
                entry, group, anchor, now, winEnd, slot, window,
                detail = "签到请求已提交，暂时无法从校方记录核验",
                kind = NotificationKindFor.UNVERIFIED,
            )
        }
    }

    /** 待核验状态下窗口内只继续核验，绝不重复提交。 */
    private suspend fun verifyOnlyCheckIn(
        ctx: DateContext,
        entry: SeatAttendanceRecord,
        group: SeatAttendanceGroup,
        anchor: ReservationSegment,
        now: LocalDateTime,
    ): EntryUpdate? {
        val winEnd = group.date.atStartOfDay().plusMinutes(group.startMinute.toLong() + SeatRules.FLEX_WINDOW_MINUTES)
        val list = ctx.reservations(group.date)
        if (list is SeatReservationsResult.Success) {
            when (val lookup = lookup(list, anchor)) {
                is RowLookup.CheckedIn -> return confirmedCheckedIn(entry, group, anchor, lookup.label)
                RowLookup.Cancelled -> return cancelledFailure(entry, group, anchor, "校方显示该笔预约已取消")
                else -> Unit
            }
        }
        val retryAt = minOf(now.plusSeconds(SeatRules.ATTENDANCE_RETRY_INTERVAL_SECONDS), winEnd)
        val detail = when (list) {
            is SeatReservationsResult.Success -> "签到请求已提交，正在等待校方记录更新"
            is SeatReservationsResult.SessionExpired -> "签到请求已提交，但超星登录已过期，暂时无法核验"
            is SeatReservationsResult.TransportFailed -> "签到请求已提交，暂时无法连接学习通核验"
            is SeatReservationsResult.BusinessError -> "签到请求已提交，校方预约列表暂时无法确认"
        }
        val updated = entry.copy(checkInDetail = detail, checkInRetryAt = retryAt, checkInAlerted = true)
        val note = if (entry.checkInStatus != CheckInStatus.CHECKED_IN_UNVERIFIED || !entry.checkInAlerted) {
            SeatNotificationComposer.attendanceUnverified(group.date, group.seat, rangeText(group), "签到", detail)
        } else null
        return EntryUpdate(updated, AttendanceRunOutcome.Unverified(SeatAttendanceActionKind.CHECK_IN, anchor, detail), note)
    }

    private fun confirmedCheckedIn(
        entry: SeatAttendanceRecord,
        group: SeatAttendanceGroup,
        anchor: ReservationSegment,
        label: String,
    ): EntryUpdate {
        val was = entry.checkInStatus == CheckInStatus.CHECKED_IN
        val updated = entry.copy(
            checkInStatus = CheckInStatus.CHECKED_IN,
            checkInDetail = "学习通显示：$label",
            checkInRetryAt = null,
            checkInAlerted = true,
        )
        val note = if (!was) {
            SeatNotificationComposer.attendanceSuccess(group.date, group.seat, rangeText(group), "签到")
        } else null
        return EntryUpdate(updated, AttendanceRunOutcome.CheckedIn(anchor), note)
    }

    private fun cancelledFailure(
        entry: SeatAttendanceRecord,
        group: SeatAttendanceGroup,
        anchor: ReservationSegment,
        detail: String,
    ): EntryUpdate = failedFinal(entry, group, anchor, detail, cancelSegments = true)

    private fun failedFinal(
        entry: SeatAttendanceRecord,
        group: SeatAttendanceGroup,
        anchor: ReservationSegment,
        detail: String,
        cancelSegments: Boolean = false,
    ): EntryUpdate {
        val updated = entry.copy(
            checkInStatus = CheckInStatus.CHECK_IN_FAILED,
            checkInDetail = detail,
            checkInRetryAt = null,
            checkInAlerted = true,
        )
        val note = if (entry.checkInStatus != CheckInStatus.CHECK_IN_FAILED) {
            SeatNotificationComposer.attendanceFailed(group.date, group.seat, rangeText(group), "签到", detail)
        } else null
        return EntryUpdate(updated, AttendanceRunOutcome.Failed(SeatAttendanceActionKind.CHECK_IN, anchor, detail), note, cancelSegments)
    }

    private fun retryable(
        entry: SeatAttendanceRecord,
        group: SeatAttendanceGroup,
        anchor: ReservationSegment,
        now: LocalDateTime,
        winEnd: LocalDateTime,
        detail: String,
    ): EntryUpdate {
        val retryAt = minOf(now.plusSeconds(SeatRules.ATTENDANCE_RETRY_INTERVAL_SECONDS), winEnd)
        val updated = entry.copy(
            checkInStatus = CheckInStatus.WINDOW_OPEN,
            checkInDetail = detail,
            checkInRetryAt = retryAt,
        )
        return EntryUpdate(updated, AttendanceRunOutcome.RetryLater(retryAt, detail), null)
    }

    private fun unverified(
        entry: SeatAttendanceRecord,
        group: SeatAttendanceGroup,
        anchor: ReservationSegment,
        now: LocalDateTime,
        winEnd: LocalDateTime,
        slot: String,
        window: String,
        detail: String,
        kind: NotificationKindFor,
    ): EntryUpdate {
        val retryAt = minOf(now.plusSeconds(SeatRules.ATTENDANCE_RETRY_INTERVAL_SECONDS), winEnd)
        val updated = entry.copy(
            checkInStatus = CheckInStatus.CHECKED_IN_UNVERIFIED,
            checkInDetail = detail,
            checkInRetryAt = retryAt,
            checkInAlerted = true,
        )
        val note = if (entry.checkInStatus != CheckInStatus.CHECKED_IN_UNVERIFIED || !entry.checkInAlerted) {
            when (kind) {
                NotificationKindFor.SESSION_EXPIRED -> SeatNotificationComposer.attendanceSessionExpired(
                    group.date, group.seat, slot, "签到", "签到请求已提交但暂时无法核验，请重新登录学习通确认",
                )
                NotificationKindFor.RISK_BLOCKED -> SeatNotificationComposer.attendanceRiskBlocked(
                    group.date, group.seat, slot, "签到", "签到请求已提交但暂时无法核验",
                )
                else -> SeatNotificationComposer.attendanceUnverified(group.date, group.seat, slot, "签到", detail)
            }
        } else null
        return EntryUpdate(updated, AttendanceRunOutcome.Unverified(SeatAttendanceActionKind.CHECK_IN, anchor, detail), note)
    }

    private fun blockOnOfficial(
        entry: SeatAttendanceRecord,
        group: SeatAttendanceGroup,
        anchor: ReservationSegment,
        detail: String,
        kind: NotificationKindFor,
        detailMessage: String?,
        now: LocalDateTime,
        winEnd: LocalDateTime,
    ): EntryUpdate {
        val updated = entry.copy(
            checkInStatus = CheckInStatus.OFFICIAL_ACTION_REQUIRED,
            checkInDetail = detail,
            checkInRetryAt = null,
            checkInAlerted = true,
        )
        val slot = rangeText(group)
        val note = if (!entry.checkInAlerted) {
            when (kind) {
                NotificationKindFor.SESSION_EXPIRED -> SeatNotificationComposer.attendanceSessionExpired(
                    group.date, group.seat, slot, "签到", detailMessage.orEmpty(),
                )
                NotificationKindFor.RISK_BLOCKED -> SeatNotificationComposer.attendanceRiskBlocked(
                    group.date, group.seat, slot, "签到", detailMessage.orEmpty(),
                )
                else -> SeatNotificationComposer.attendanceUnverified(
                    group.date, group.seat, slot, "签到", detail,
                )
            }
        } else null
        return EntryUpdate(updated, AttendanceRunOutcome.NeedsHuman(detail), note)
    }

    private enum class NotificationKindFor { UNVERIFIED, SESSION_EXPIRED, RISK_BLOCKED }

    private fun lookup(list: SeatReservationsResult.Success, anchor: ReservationSegment): RowLookup {
        if (!list.completePage || list.date != anchor.date || !anchor.startMinute.let { anchor.startMinute < anchor.endMinute }) {
            return RowLookup.Ambiguous("校方预约列表不完整，无法确认这笔预约")
        }
        val localId = anchor.reserveId?.trim()?.takeIf { it.isNotEmpty() }
        val wantedSeat = SeatNumbers.normalizeOrNull(anchor.seat)
        val matches = list.reservations.filter { row ->
            val rowId = row.reserveId?.trim()?.takeIf { it.isNotEmpty() }
            val seat = row.seat?.let { SeatNumbers.normalizeOrNull(it) }
            if (localId != null && rowId != null) {
                rowId == localId && (row.date == null || row.date == anchor.date) &&
                    (row.roomId == null || row.roomId == anchor.room.id)
            } else {
                row.date == anchor.date && row.roomId == anchor.room.id &&
                    seat == wantedSeat && row.startMinute == anchor.startMinute && row.endMinute == anchor.endMinute
            }
        }
        if (matches.size > 1) return RowLookup.Ambiguous("校方预约列表里有重复记录，无法确认这笔预约")
        val row = matches.singleOrNull() ?: return RowLookup.NotFound
        if (row.date == null || row.status == null) return RowLookup.Ambiguous("预约记录缺少日期或状态，无法确认")
        return when {
            row.isCancelledStatus -> RowLookup.Cancelled
            row.isCheckedInStatus -> RowLookup.CheckedIn(row.statusLabel)
            row.isFinishedStatus -> RowLookup.Finished(row.statusLabel)
            row.status == SeatReservationRecord.STATUS_PENDING -> RowLookup.Pending
            else -> RowLookup.Ambiguous("预约状态无法识别，无法确认签到结果")
        }
    }

    // ------------------------------------------------------------------
    // 签退：保持既有「提醒 + 观察校方状态」规则，不自动签退
    // ------------------------------------------------------------------

    private suspend fun handleCheckOut(
        ctx: DateContext,
        group: SeatAttendanceGroup,
        groups: List<SeatAttendanceGroup>,
        now: LocalDateTime,
    ): EntryUpdate? {
        val prior = SeatAttendancePlanner.matchingRecord(ctx.attendance, group, groups)
        var entry = (prior ?: SeatAttendanceRecord.of(group)).copy(roomId = group.room.id)
        val anchor = group.segments.last()
        val dayStart = group.date.atStartOfDay()
        val outStart = dayStart.plusMinutes(group.endMinute.toLong() - SeatRules.FLEX_WINDOW_MINUTES)
        val outEnd = dayStart.plusMinutes(group.endMinute.toLong() + SeatRules.FLEX_WINDOW_MINUTES)
        val status = entry.checkOutStatus
        if (status == CheckOutStatus.CHECKED_OUT || status == CheckOutStatus.CHECK_OUT_FAILED || status == CheckOutStatus.MISSED) {
            return null
        }
        if (now.isAfter(outEnd)) {
            if (status == CheckOutStatus.CHECKED_OUT_UNVERIFIED) {
                if (entry.checkOutRetryAt == null && entry.checkOutAlerted) return null
                val wasAlerted = entry.checkOutAlerted
                val updated = entry.copy(checkOutRetryAt = null, checkOutAlerted = true)
                val note = if (!wasAlerted) {
                    SeatNotificationComposer.attendanceUnverified(
                        group.date, group.seat, rangeText(group), "签退", updated.checkOutDetail.orEmpty(),
                    )
                } else null
                return EntryUpdate(updated, AttendanceRunOutcome.Unverified(SeatAttendanceActionKind.CHECK_OUT, anchor, updated.checkOutDetail.orEmpty()), note)
            }
            if (status == CheckOutStatus.WINDOW_OPEN || status == CheckOutStatus.NOT_DUE ||
                status == CheckOutStatus.OFFICIAL_ACTION_REQUIRED || status == CheckOutStatus.STATUS_UNKNOWN) {
                val wasAlerted = entry.checkOutAlerted
                val updated = entry.copy(checkOutStatus = CheckOutStatus.MISSED, checkOutRetryAt = null, checkOutAlerted = true)
                val note = if (!wasAlerted) {
                    SeatNotificationComposer.attendanceMissed(
                        group.date, group.seat, rangeText(group), "签退", outWindowText(group),
                    )
                } else null
                return EntryUpdate(updated, AttendanceRunOutcome.Missed(SeatAttendanceActionKind.CHECK_OUT, anchor, "签退窗口已过"), note)
            }
            return null
        }
        if (now.isBefore(outStart)) return null
        if (status == CheckOutStatus.CHECKED_OUT_UNVERIFIED &&
            (entry.checkOutRetryAt == null || entry.checkOutRetryAt.isAfter(now))
        ) return null
        if (status != CheckOutStatus.NOT_DUE && status != CheckOutStatus.WINDOW_OPEN &&
            status != CheckOutStatus.OFFICIAL_ACTION_REQUIRED && status != CheckOutStatus.STATUS_UNKNOWN &&
            status != CheckOutStatus.CHECKED_OUT_UNVERIFIED) return null
        val retry = entry.checkOutRetryAt
        if (retry != null && retry.isAfter(now) && status != CheckOutStatus.WINDOW_OPEN) return null

        val list = ctx.reservations(group.date)
        val observation = observeCheckOut(list, anchor)
        if (observation.state == State.DONE && entry.checkOutStatus == CheckOutStatus.CHECKED_OUT) return null
        var updated = entry.copy(
            checkOutStatus = when (observation.state) {
                State.DONE -> CheckOutStatus.CHECKED_OUT
                State.PENDING -> CheckOutStatus.OFFICIAL_ACTION_REQUIRED
                State.UNKNOWN -> CheckOutStatus.STATUS_UNKNOWN
                State.CANCELLED -> CheckOutStatus.CHECK_OUT_FAILED
            },
            checkOutDetail = observation.message,
            checkOutRetryAt = if (observation.recheck && now.isBefore(outEnd)) minOf(now.plusMinutes(5), outEnd) else null,
            checkOutAlerted = true,
        )
        val wasConfirmed = entry.checkOutStatus == CheckOutStatus.CHECKED_OUT
        if (wasConfirmed && observation.state == State.UNKNOWN) return null
        val slot = rangeText(group)
        val note = when {
            entry.checkOutAlerted && observation.state == State.DONE && !wasConfirmed ->
                SeatNotificationComposer.attendanceSuccess(group.date, group.seat, slot, "签退")
            entry.checkOutAlerted -> null
            observation.state == State.DONE -> SeatNotificationComposer.attendanceSuccess(group.date, group.seat, slot, "签退")
            observation.state == State.UNKNOWN -> SeatNotificationComposer.attendanceUnverified(group.date, group.seat, slot, "签退", observation.message)
            observation.state == State.CANCELLED -> SeatNotification(
                kind = SeatNotificationKind.ATTENDANCE_FAILED,
                priority = SeatNotificationPriority.HIGH_ALERT,
                date = group.date,
                seat = group.seat,
                title = "校方预约已取消",
                body = "${group.date} · ${group.room.name} ${group.seat} 号 · $slot。${observation.message}",
                nextAction = "查看学习通",
            )
            else -> SeatNotification(
                kind = SeatNotificationKind.ATTENDANCE_UNVERIFIED,
                priority = SeatNotificationPriority.HIGH_ALERT,
                date = group.date,
                seat = group.seat,
                title = "待签退 · ${group.seat} 号",
                body = "${group.date} · ${group.room.name} ${group.seat} 号 · $slot。${observation.message}",
                nextAction = "离馆时请按校方提示办理签退",
            )
        }
        val outcome = when (observation.state) {
            State.DONE -> AttendanceRunOutcome.CheckedOut(anchor)
            State.PENDING, State.UNKNOWN, State.CANCELLED -> {
                val retryAt = updated.checkOutRetryAt
                if (retryAt != null) AttendanceRunOutcome.RetryLater(retryAt, observation.message)
                else AttendanceRunOutcome.NeedsHuman(observation.message)
            }
        }
        if (observation.state == State.CANCELLED) {
            return EntryUpdate(updated, outcome, note, cancelSegments = true)
        }
        return EntryUpdate(updated, outcome, note)
    }

    // ------------------------------------------------------------------
    // 只读刷新（页面「核对学校签到状态」/ 到馆围栏）：不提交任何写请求
    // ------------------------------------------------------------------

    suspend fun refresh(now: LocalDateTime, requested: LocalDate? = null): AttendanceRunOutcome =
        seatLedgerGate.withLock {
            val today = now.toLocalDate()
            val dates = listOf(today.minusDays(1), today, today.plusDays(1)).filter { requested == null || it == requested }
            val outcomes = mutableListOf<AttendanceRunOutcome>()
            for (date in dates) {
                val record = when (val loaded = ledger.load(date)) {
                    is SeatLedgerLoad.Corrupt -> {
                        notify(SeatNotificationComposer.ledgerCorrupt(date, loaded.reason))
                        return@withLock AttendanceRunOutcome.NeedsHuman("预约账本损坏，未查询校方状态")
                    }
                    SeatLedgerLoad.Missing -> continue
                    is SeatLedgerLoad.Loaded -> loaded.record
                }
                val ctx = DateContext(record)
                val groups = SeatAttendancePlanner.groups(record.segments, record.attendance)
                for (group in groups) {
                    val prior = SeatAttendancePlanner.matchingRecord(ctx.attendance, group, groups)
                    var entry = (prior ?: SeatAttendanceRecord.of(group)).copy(roomId = group.room.id)
                    if (entry.checkInStatus !in setOf(CheckInStatus.CHECKED_IN, CheckInStatus.CHECK_IN_FAILED, CheckInStatus.MISSED)) {
                        val list = ctx.reservations(group.date)
                        val anchor = group.segments.first()
                        val lookup = (list as? SeatReservationsResult.Success)?.let { lookup(it, anchor) }
                        val updated = when (lookup) {
                            is RowLookup.CheckedIn -> entry.copy(
                                checkInStatus = CheckInStatus.CHECKED_IN,
                                checkInDetail = "学习通显示：${lookup.label}",
                                checkInRetryAt = null,
                                checkInAlerted = true,
                            )
                            RowLookup.Cancelled -> {
                                ctx.cancellations += group.segments
                                entry.copy(
                                    checkInStatus = CheckInStatus.CHECK_IN_FAILED,
                                    checkInDetail = "校方显示该笔预约已取消",
                                    checkInRetryAt = null,
                                    checkInAlerted = true,
                                )
                            }
                            is RowLookup.Finished -> entry.copy(
                                checkInStatus = CheckInStatus.CHECK_IN_FAILED,
                                checkInDetail = "学习通显示：${lookup.label}，该预约已结束",
                                checkInRetryAt = null,
                                checkInAlerted = true,
                            )
                            RowLookup.NotFound -> entry
                            RowLookup.Pending -> entry
                            is RowLookup.Ambiguous -> entry
                            null -> entry
                        }
                        if (updated != entry) {
                            val note = if (updated.checkInStatus == CheckInStatus.CHECKED_IN) {
                                SeatNotificationComposer.attendanceSuccess(group.date, group.seat, rangeText(group), "签到")
                            } else if (!entry.checkInAlerted) {
                                SeatNotificationComposer.attendanceFailed(
                                    group.date, group.seat, rangeText(group), "签到", updated.checkInDetail.orEmpty(),
                                )
                            } else null
                            if (updated.checkInStatus == CheckInStatus.CHECKED_IN) {
                                outcomes += AttendanceRunOutcome.CheckedIn(anchor)
                            } else outcomes += AttendanceRunOutcome.Failed(
                                SeatAttendanceActionKind.CHECK_IN, anchor, updated.checkInDetail.orEmpty(),
                            )
                            entry = updated
                            applyEntry(ctx, group, groups, EntryUpdate(entry, outcomes.last(), note))
                        }
                    }
                    if (entry.checkOutStatus !in setOf(CheckOutStatus.CHECKED_OUT, CheckOutStatus.CHECK_OUT_FAILED, CheckOutStatus.MISSED)) {
                        val list = ctx.reservations(group.date)
                        val anchor = group.segments.last()
                        val observation = observeCheckOut(list, anchor)
                        val updated = entry.copy(
                            checkOutStatus = when (observation.state) {
                                State.DONE -> CheckOutStatus.CHECKED_OUT
                                State.PENDING -> CheckOutStatus.OFFICIAL_ACTION_REQUIRED
                                State.UNKNOWN -> CheckOutStatus.STATUS_UNKNOWN
                                State.CANCELLED -> CheckOutStatus.CHECK_OUT_FAILED
                            },
                            checkOutDetail = observation.message,
                            checkOutRetryAt = if (observation.recheck) now.plusMinutes(5) else null,
                            checkOutAlerted = true,
                        )
                        if (updated != entry) {
                            val note = when {
                                observation.state == State.DONE -> SeatNotificationComposer.attendanceSuccess(
                                    group.date, group.seat, rangeText(group), "签退",
                                )
                                !entry.checkOutAlerted && observation.state == State.UNKNOWN -> SeatNotificationComposer.attendanceUnverified(
                                    group.date, group.seat, rangeText(group), "签退", observation.message,
                                )
                                !entry.checkOutAlerted -> SeatNotification(
                                    kind = SeatNotificationKind.ATTENDANCE_UNVERIFIED,
                                    priority = SeatNotificationPriority.HIGH_ALERT,
                                    date = group.date,
                                    seat = group.seat,
                                    title = "待签退 · ${group.seat} 号",
                                    body = "${group.date} · ${group.room.name} ${group.seat} 号 · ${rangeText(group)}。${observation.message}",
                                    nextAction = "离馆时请按校方提示办理签退",
                                )
                                else -> null
                            }
                            outcomes += when (observation.state) {
                                State.DONE -> AttendanceRunOutcome.CheckedOut(anchor)
                                State.CANCELLED -> AttendanceRunOutcome.Failed(SeatAttendanceActionKind.CHECK_OUT, anchor, observation.message)
                                else -> AttendanceRunOutcome.NeedsHuman(observation.message)
                            }
                            applyEntry(ctx, group, groups, EntryUpdate(updated, outcomes.last(), note))
                        }
                    }
                }
                persist(ctx, record, now)
                ctx.notes.forEach { notify(it) }
            }
            pickOutcome(outcomes)
        }

    private enum class State { DONE, PENDING, UNKNOWN, CANCELLED }
    private data class Observation(val state: State, val message: String, val recheck: Boolean = false)

    private fun observeCheckOut(list: SeatReservationsResult, anchor: ReservationSegment): Observation {
        when (list) {
            is SeatReservationsResult.SessionExpired -> return Observation(State.UNKNOWN, "请重新登录学习通查看签退状态")
            is SeatReservationsResult.BusinessError -> return Observation(State.UNKNOWN, "官方页面需要人工确认，请按学习通提示办理")
            is SeatReservationsResult.TransportFailed -> return Observation(State.UNKNOWN, "暂时无法连接学习通，签退状态未确认", true)
            is SeatReservationsResult.Success -> {
                val localId = anchor.reserveId?.trim()?.takeIf { it.isNotEmpty() }
                val row = list.reservations.singleOrNull { r ->
                    val rowId = r.reserveId?.trim()?.takeIf { it.isNotEmpty() }
                    val seat = r.seat?.let { SeatNumbers.normalizeOrNull(it) }
                    r.date == anchor.date && (r.roomId == null || r.roomId == anchor.room.id) &&
                        (r.seat == null || seat == anchor.seat) &&
                        if (localId != null && rowId != null) localId == rowId
                        else r.roomId == anchor.room.id && seat == anchor.seat &&
                            r.startMinute == anchor.startMinute && r.endMinute == anchor.endMinute
                }
                if (!list.completePage || list.date != anchor.date || row == null)
                    return Observation(State.UNKNOWN, "未能唯一核实这笔预约的校方记录，请查看学习通", true)
                if (row.isCancelledStatus) return Observation(State.CANCELLED, "校方显示该笔预约已取消")
                if (row.isFinishedStatus) return Observation(State.DONE, "学习通显示：${row.statusLabel}")
                if (row.isCheckedInStatus) return Observation(State.PENDING, "学习通显示：${row.statusLabel}。离馆时请按校方提示办理签退", true)
                return Observation(State.UNKNOWN, "学习通显示：${row.statusLabel}，未确认签退结果", true)
            }
        }
    }

    // ------------------------------------------------------------------
    // 账本与文案工具
    // ------------------------------------------------------------------

    private inner class DateContext(val record: SeatLedgerRecord) {
        val attendance = record.attendance.toMutableList()
        val cancellations = mutableSetOf<ReservationSegment>()
        val notes = mutableListOf<SeatNotification>()
        var changed = false
        private var list: SeatReservationsResult? = null

        suspend fun reservations(date: LocalDate): SeatReservationsResult {
            list?.let { return it }
            val fresh = read.myReservations(date)
            list = fresh
            return fresh
        }

        suspend fun refreshReservations(date: LocalDate): SeatReservationsResult {
            val fresh = read.myReservations(date)
            list = fresh
            return fresh
        }

        fun detailOf(group: SeatAttendanceGroup): String? =
            SeatAttendancePlanner.matchingRecord(attendance, group, listOf(group))?.checkInDetail
                ?: attendance.lastOrNull { it.matches(group) }?.checkInDetail
    }

    private fun applyEntry(
        ctx: DateContext,
        group: SeatAttendanceGroup,
        groups: List<SeatAttendanceGroup>,
        update: EntryUpdate,
    ) {
        val prior = SeatAttendancePlanner.matchingRecord(ctx.attendance, group, groups)
        val entry = update.entry
        val unchanged = if (prior == null) entry == SeatAttendanceRecord.of(group).copy(roomId = group.room.id) else prior == entry
        if (unchanged && !update.cancelSegments) return
        if (prior != null) {
            ctx.attendance.removeAll { it.roomId == prior.roomId && it.matches(group) }
        } else {
            ctx.attendance.removeAll { it.matches(group) && (it.roomId == null || it.roomId == group.room.id) }
        }
        ctx.attendance += entry
        if (update.cancelSegments) {
            ctx.cancellations += group.segments
        }
        if (update.note != null) ctx.notes += update.note
        ctx.changed = true
    }

    private fun persist(ctx: DateContext, record: SeatLedgerRecord, now: LocalDateTime) {
        if (!ctx.changed && ctx.cancellations.isEmpty()) return
        ledger.save(
            record.copy(
                attendance = ctx.attendance,
                segments = record.segments.map { if (it in ctx.cancellations) it.copy(status = SegmentStatus.CANCELLED) else it },
                updatedAt = now,
            ),
        )
    }

    private fun rangeText(group: SeatAttendanceGroup): String =
        "${SeatRules.formatMinute(group.startMinute)}–${SeatRules.formatMinute(group.endMinute)}"

    private fun checkInWindowText(group: SeatAttendanceGroup): String {
        val start = group.date.atStartOfDay().plusMinutes(group.startMinute.toLong() - SeatRules.FLEX_WINDOW_MINUTES)
        val end = group.date.atStartOfDay().plusMinutes(group.startMinute.toLong() + SeatRules.FLEX_WINDOW_MINUTES)
        return wallClock(start) + "–" + wallClock(end)
    }

    private fun outWindowText(group: SeatAttendanceGroup): String {
        val start = group.date.atStartOfDay().plusMinutes(group.endMinute.toLong() - SeatRules.FLEX_WINDOW_MINUTES)
        val end = group.date.atStartOfDay().plusMinutes(group.endMinute.toLong() + SeatRules.FLEX_WINDOW_MINUTES)
        return wallClock(start) + "–" + wallClock(end)
    }

    private fun wallClock(value: LocalDateTime): String =
        SeatRules.formatMinute(value.hour * 60 + value.minute)

    private fun pickOutcome(outcomes: List<AttendanceRunOutcome>): AttendanceRunOutcome =
        outcomes.firstOrNull { it is AttendanceRunOutcome.CheckedIn }
            ?: outcomes.firstOrNull { it is AttendanceRunOutcome.CheckedOut }
            ?: outcomes.firstOrNull { it is AttendanceRunOutcome.RetryLater }
            ?: outcomes.firstOrNull { it is AttendanceRunOutcome.Unverified }
            ?: outcomes.firstOrNull { it is AttendanceRunOutcome.Failed }
            ?: outcomes.firstOrNull { it is AttendanceRunOutcome.Missed }
            ?: outcomes.firstOrNull { it is AttendanceRunOutcome.NeedsHuman }
            ?: AttendanceRunOutcome.Idle("没有需要执行的签到 / 签退动作")
}
