package edu.swun.aci.seat

import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 同一进程的预约写入和只读履约回填不能互相覆盖按日账本。 */
internal val seatLedgerGate = Mutex()

/** 仅接收校方只读端口。设备时钟只决定何时提醒/查询，不能作为读者到场或已经离馆的证据。 */
internal class OfficialSeatAttendance(
    private val read: SeatReadPort,
    private val ledger: SeatLedgerStore,
    private val notify: suspend (SeatNotification) -> Unit,
) {
    suspend fun refresh(now: LocalDateTime, requested: LocalDate? = null): AttendanceRunOutcome =
        seatLedgerGate.withLock {
            val today = now.toLocalDate()
            val dates = listOf(today.minusDays(1), today, today.plusDays(1)).filter { requested == null || it == requested }
            val records = dates.mapNotNull { date ->
                when (val loaded = ledger.load(date)) {
                    is SeatLedgerLoad.Corrupt -> {
                        notify(SeatNotificationComposer.ledgerCorrupt(date, loaded.reason))
                        return@withLock AttendanceRunOutcome.NeedsHuman("预约账本损坏，未查询校方状态")
                    }
                    SeatLedgerLoad.Missing -> null
                    is SeatLedgerLoad.Loaded -> loaded.record
                }
            }
            var result: AttendanceRunOutcome = AttendanceRunOutcome.Idle("没有需要核验的预约")
            for (record in records) {
                val groups = SeatAttendancePlanner.groups(record.segments, record.attendance)
                val entries = record.attendance.toMutableList()
                val cancellations = mutableSetOf<ReservationSegment>()
                var list: SeatReservationsResult? = null
                var changed = false
                val pendingNotes = mutableListOf<SeatNotification>()
                for (group in groups) {
                    val prior = SeatAttendancePlanner.matchingRecord(record.attendance, group, groups)
                    var entry = (prior ?: SeatAttendanceRecord.of(group)).copy(roomId = group.room.id)
                    for (kind in SeatAttendanceActionKind.entries) {
                        val inAction = kind == SeatAttendanceActionKind.CHECK_IN
                        val anchor = if (inAction) group.segments.first() else group.segments.last()
                        if (anchor in cancellations) continue
                        val range = attendanceReferenceWindow(if (inAction) group.startMinute else group.endMinute)
                        val open = group.date.atStartOfDay().plusMinutes(range.startMinute.toLong())
                        val close = group.date.atStartOfDay().plusMinutes(range.endMinute.toLong())
                        if (now < open && requested == null) continue
                        val terminal = if (inAction) entry.checkInStatus.isAttendanceTerminal else entry.checkOutStatus.isAttendanceTerminal
                        val retry = if (inAction) entry.checkInRetryAt else entry.checkOutRetryAt
                        if (requested == null && terminal && (retry == null || retry > now)) continue
                        if (requested == null && retry != null && retry > now) continue
                        if (list == null) list = read.myReservations(record.date)
                        val observation = observe(list, anchor, kind)
                        // A manual refresh may discover a genuine official change even before our estimated window.
                        // A pending/unknown observation before that reminder does not make a future check-out due.
                        if (now < open && observation.state !in setOf(State.CANCELLED, State.DONE)) continue
                        if (observation.state == State.CANCELLED) cancellations += group.segments
                        val retryAt = if (observation.recheck && now < close) minOf(now.plusMinutes(5), close) else null
                        val alerted = if (inAction) entry.checkInAlerted else entry.checkOutAlerted
                        val wasConfirmed = if (inAction) entry.checkInStatus == CheckInStatus.CHECKED_IN
                            else entry.checkOutStatus == CheckOutStatus.CHECKED_OUT
                        // 已有明确校方记录时，一次网络失败不能把它改写成「未到场」。
                        if (wasConfirmed && observation.state == State.UNKNOWN) continue
                        entry = if (inAction) entry.copy(
                            checkInStatus = when (observation.state) {
                                State.DONE -> CheckInStatus.CHECKED_IN
                                State.PENDING -> CheckInStatus.OFFICIAL_ACTION_REQUIRED
                                State.UNKNOWN -> CheckInStatus.STATUS_UNKNOWN
                                State.CANCELLED -> CheckInStatus.CHECK_IN_FAILED
                            },
                            checkInDetail = observation.message, checkInRetryAt = retryAt, checkInAlerted = true,
                        ) else entry.copy(
                            checkOutStatus = when (observation.state) {
                                State.DONE -> CheckOutStatus.CHECKED_OUT
                                State.PENDING -> CheckOutStatus.OFFICIAL_ACTION_REQUIRED
                                State.UNKNOWN -> CheckOutStatus.STATUS_UNKNOWN
                                State.CANCELLED -> CheckOutStatus.CHECK_OUT_FAILED
                            },
                            checkOutDetail = observation.message, checkOutRetryAt = retryAt, checkOutAlerted = true,
                        )
                        if (observation.state == State.DONE) {
                            result = if (inAction) AttendanceRunOutcome.CheckedIn(anchor) else AttendanceRunOutcome.CheckedOut(anchor)
                        } else if (retryAt != null) result = AttendanceRunOutcome.RetryLater(retryAt, observation.message)
                        else result = AttendanceRunOutcome.NeedsHuman(observation.message)
                        val slot = "${SeatRules.formatMinute(group.startMinute)}–${SeatRules.formatMinute(group.endMinute)}"
                        if (requested == null && (!alerted || (!wasConfirmed && observation.state == State.DONE))) {
                            // Persist before notifying below so a notification cannot announce an unrecorded outcome.
                            val note = when (observation.state) {
                                State.DONE -> SeatNotificationComposer.attendanceSuccess(group.date, group.seat, slot, kind.label)
                                State.UNKNOWN -> SeatNotificationComposer.attendanceUnverified(group.date, group.seat, slot, kind.label, observation.message)
                                State.CANCELLED, State.PENDING -> SeatNotification(
                                    kind = if (observation.state == State.CANCELLED) SeatNotificationKind.ATTENDANCE_FAILED else SeatNotificationKind.ATTENDANCE_UNVERIFIED,
                                    priority = SeatNotificationPriority.HIGH_ALERT,
                                    date = group.date,
                                    seat = group.seat,
                                    title = if (observation.state == State.CANCELLED) "校方预约已取消" else "待${kind.label} · ${group.seat} 号",
                                    body = "${group.date} · ${group.room.name} ${group.seat} 号 · $slot。${observation.message}",
                                    nextAction = "查看学习通",
                                )
                            }
                            pendingNotes += note
                        }
                    }
                    if (entry != prior && (entry.checkInAlerted || entry.checkOutAlerted)) {
                        if (prior != null) entries.removeAll { it.roomId == prior.roomId && it.matches(group) }
                        entries += entry
                        changed = true
                    }
                }
                if (changed || cancellations.isNotEmpty()) ledger.save(record.copy(
                    attendance = entries,
                    segments = record.segments.map { if (it in cancellations) it.copy(status = SegmentStatus.CANCELLED) else it },
                    updatedAt = now,
                ))
                pendingNotes.forEach { notify(it) }
            }
            result
        }

    private enum class State { DONE, PENDING, UNKNOWN, CANCELLED }
    private data class Observation(val state: State, val message: String, val recheck: Boolean = false)

    private fun observe(list: SeatReservationsResult, anchor: ReservationSegment, kind: SeatAttendanceActionKind): Observation {
        val label = kind.label
        when (list) {
            is SeatReservationsResult.SessionExpired -> return Observation(State.UNKNOWN, "请重新登录学习通查看${label}状态")
            is SeatReservationsResult.BusinessError -> return Observation(State.UNKNOWN, "官方页面需要人工确认，请按学习通提示办理")
            is SeatReservationsResult.TransportFailed -> return Observation(State.UNKNOWN, "暂时无法连接学习通，${label}状态未确认", true)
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
                if (kind == SeatAttendanceActionKind.CHECK_IN && row.isCheckedInStatus ||
                    kind == SeatAttendanceActionKind.CHECK_OUT && row.isFinishedStatus)
                    return Observation(State.DONE, "学习通显示：${row.statusLabel}")
                if (row.status == SeatReservationRecord.STATUS_PENDING ||
                    kind == SeatAttendanceActionKind.CHECK_OUT && row.isCheckedInStatus)
                    return Observation(State.PENDING, "学习通显示：${row.statusLabel}。请到馆按校方提示办理${label}", true)
                return Observation(State.UNKNOWN, "学习通显示：${row.statusLabel}，未确认${label}结果", true)
            }
        }
    }
}
