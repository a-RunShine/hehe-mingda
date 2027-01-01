package edu.swun.aci.seat

import java.time.LocalDateTime

/**
 * 签退观察与校方只读刷新（#116 B1 / B3 / C1 / S5）：
 *
 * 严格保持基线 `d5dbb89` 的只读观察、窗口保护、通知类型与文案规则：
 * - 不自动提交签退；
 * - 未到本机参考窗口前，只有校方明确「已取消」或「已完成」才落账，绝不提前写签退终态或告警；
 * - `checkOutRetryAt` 封顶到窗口结束 `minOf(now.plusMinutes(5), outEnd)`；
 * - 已确认的记录不因一次网络失败回退为「未知」。
 */
internal class SeatCheckOutObserver {

    enum class State { DONE, PENDING, UNKNOWN, CANCELLED }
    data class Observation(val state: State, val message: String, val recheck: Boolean = false)

    fun needsOfficialRead(group: SeatAttendanceGroup, now: LocalDateTime): Boolean {
        val outWindow = SeatAttendancePlanner.checkOutWindow(group)
        val status = group.checkOutStatus
        val retry = group.checkOutRetryAt
        if (now !in outWindow || status.isCheckOutFinal) return false
        if (status == CheckOutStatus.CHECKED_OUT_UNVERIFIED && (retry == null || retry.isAfter(now))) return false
        if (retry != null && retry.isAfter(now)) return false
        return true
    }

    fun needsAutoWork(group: SeatAttendanceGroup, now: LocalDateTime): Boolean {
        val outWindow = SeatAttendancePlanner.checkOutWindow(group)
        val status = group.checkOutStatus
        val retry = group.checkOutRetryAt
        if (outWindow.isPending(now)) return false
        if (retry != null && retry.isAfter(now)) return false
        return when {
            status.isCheckOutFinal -> false
            status == CheckOutStatus.CHECKED_OUT_UNVERIFIED -> retry != null && !retry.isAfter(now)
            else -> true
        }
    }

    /** 自动到点入口中的签退观察（与基线 `d5dbb89` 语义一致，不自动提交签退）。 */
    suspend fun handleCheckOut(
        ctx: DayAttendanceContext,
        group: SeatAttendanceGroup,
        groups: List<SeatAttendanceGroup>,
        now: LocalDateTime,
    ): EntryUpdate? {
        val prior = SeatAttendancePlanner.matchingRecord(ctx.attendance, group, groups)
        val entry = (prior ?: SeatAttendanceRecord.of(group)).copy(roomId = group.room.id.takeIf { it > 0 })
        val anchor = group.segments.last()
        val outWindow = SeatAttendancePlanner.checkOutWindow(group)
        val status = entry.checkOutStatus
        if (status.isCheckOutFinal) return null
        if (outWindow.isPending(now)) return null
        if (outWindow.isExpired(now)) {
            if (status == CheckOutStatus.CHECKED_OUT_UNVERIFIED) {
                if (entry.checkOutRetryAt == null && entry.checkOutAlerted) return null
                val wasAlerted = entry.checkOutAlerted
                val updated = entry.copy(checkOutRetryAt = null, checkOutAlerted = true)
                val note = if (!wasAlerted) {
                    SeatNotificationComposer.attendanceUnverified(
                        group.date, group.seat, groupRangeText(group), "签退", updated.checkOutDetail.orEmpty(),
                    )
                } else null
                return EntryUpdate(
                    updated,
                    AttendanceRunOutcome.Unverified(SeatAttendanceActionKind.CHECK_OUT, anchor, updated.checkOutDetail.orEmpty()),
                    note,
                )
            }
            val wasAlerted = entry.checkOutAlerted
            val updated = entry.copy(checkOutStatus = CheckOutStatus.MISSED, checkOutRetryAt = null, checkOutAlerted = true)
            val note = if (!wasAlerted) {
                SeatNotificationComposer.attendanceMissed(
                    group.date, group.seat, groupRangeText(group), "签退", outWindow.formatClock(),
                )
            } else null
            return EntryUpdate(updated, AttendanceRunOutcome.Missed(SeatAttendanceActionKind.CHECK_OUT, anchor, "签退窗口已过"), note)
        }
        val retry = entry.checkOutRetryAt
        if (status == CheckOutStatus.CHECKED_OUT_UNVERIFIED && (retry == null || retry.isAfter(now))) return null
        if (retry != null && retry.isAfter(now) && status != CheckOutStatus.WINDOW_OPEN) return null

        val list = ctx.reservations(group.date)
        val observation = observe(list, anchor, SeatAttendanceActionKind.CHECK_OUT)
        if (entry.checkOutStatus == CheckOutStatus.CHECKED_OUT && observation.state == State.UNKNOWN) return null
        val updated = entry.copy(
            checkOutStatus = when (observation.state) {
                State.DONE -> CheckOutStatus.CHECKED_OUT
                State.PENDING -> CheckOutStatus.OFFICIAL_ACTION_REQUIRED
                State.UNKNOWN -> CheckOutStatus.STATUS_UNKNOWN
                State.CANCELLED -> CheckOutStatus.CHECK_OUT_FAILED
            },
            checkOutDetail = observation.message,
            checkOutRetryAt = cappedRetryAt(observation, now, outWindow),
            checkOutAlerted = true,
        )
        val wasConfirmed = entry.checkOutStatus == CheckOutStatus.CHECKED_OUT
        val note = when {
            entry.checkOutAlerted && observation.state == State.DONE && !wasConfirmed ->
                SeatNotificationComposer.attendanceSuccess(group.date, group.seat, groupRangeText(group), "签退")
            entry.checkOutAlerted -> null
            else -> composeBaselineNote(observation, group, SeatAttendanceActionKind.CHECK_OUT)
        }
        val outcome = when (observation.state) {
            State.DONE -> AttendanceRunOutcome.CheckedOut(anchor)
            State.CANCELLED -> AttendanceRunOutcome.Failed(SeatAttendanceActionKind.CHECK_OUT, anchor, observation.message)
            else -> updated.checkOutRetryAt?.let { AttendanceRunOutcome.RetryLater(it, observation.message) }
                ?: AttendanceRunOutcome.NeedsHuman(observation.message)
        }
        return EntryUpdate(
            entry = updated,
            outcome = outcome,
            note = note,
            segmentsToCancel = if (observation.state == State.CANCELLED) group.segments else emptyList(),
        )
    }

    /**
     * 只读核对（页面「核对学校签到状态」与到馆围栏复用）：
     * 恢复基线 `d5dbb89` 的窗口保护与通知规则，绝不提交签到或签退。
     */
    suspend fun refreshGroup(
        ctx: DayAttendanceContext,
        group: SeatAttendanceGroup,
        groups: List<SeatAttendanceGroup>,
        now: LocalDateTime,
        explicitDate: Boolean,
    ): List<EntryUpdate> {
        val updates = mutableListOf<EntryUpdate>()
        val prior = SeatAttendancePlanner.matchingRecord(ctx.attendance, group, groups)
        var entry = (prior ?: SeatAttendanceRecord.of(group)).copy(roomId = group.room.id.takeIf { it > 0 })
        for (kind in SeatAttendanceActionKind.entries) {
            val inAction = kind == SeatAttendanceActionKind.CHECK_IN
            val anchor = if (inAction) group.segments.first() else group.segments.last()
            if (anchor in ctx.cancellations) continue
            val window = if (inAction) SeatAttendancePlanner.checkInWindow(group)
            else SeatAttendancePlanner.checkOutWindow(group)
            if (window.isPending(now) && !explicitDate) continue
            val terminal = if (inAction) entry.checkInStatus.isAttendanceTerminal
            else entry.checkOutStatus.isAttendanceTerminal
            val retry = if (inAction) entry.checkInRetryAt else entry.checkOutRetryAt
            if (!explicitDate && terminal && (retry == null || retry.isAfter(now))) continue
            if (!explicitDate && retry != null && retry.isAfter(now)) continue

            val list = ctx.reservations(group.date)
            val observation = observe(list, anchor, kind)
            // 显式刷新可在窗口前发现真实取消或已完成，但绝不提前写未到窗口的待履约/未知状态（#116 C1）。
            if (window.isPending(now) && observation.state !in setOf(State.CANCELLED, State.DONE)) continue

            val wasConfirmed = if (inAction) entry.checkInStatus == CheckInStatus.CHECKED_IN
            else entry.checkOutStatus == CheckOutStatus.CHECKED_OUT
            if (wasConfirmed && observation.state == State.UNKNOWN) continue

            val alerted = if (inAction) entry.checkInAlerted else entry.checkOutAlerted
            val retryAt = cappedRetryAt(observation, now, window)
            val nextEntry = if (inAction) {
                entry.copy(
                    checkInStatus = when (observation.state) {
                        State.DONE -> CheckInStatus.CHECKED_IN
                        State.PENDING -> CheckInStatus.OFFICIAL_ACTION_REQUIRED
                        State.UNKNOWN -> CheckInStatus.STATUS_UNKNOWN
                        State.CANCELLED -> CheckInStatus.CHECK_IN_FAILED
                    },
                    checkInDetail = observation.message,
                    checkInRetryAt = retryAt,
                    checkInAlerted = true,
                )
            } else {
                entry.copy(
                    checkOutStatus = when (observation.state) {
                        State.DONE -> CheckOutStatus.CHECKED_OUT
                        State.PENDING -> CheckOutStatus.OFFICIAL_ACTION_REQUIRED
                        State.UNKNOWN -> CheckOutStatus.STATUS_UNKNOWN
                        State.CANCELLED -> CheckOutStatus.CHECK_OUT_FAILED
                    },
                    checkOutDetail = observation.message,
                    checkOutRetryAt = retryAt,
                    checkOutAlerted = true,
                )
            }
            if (nextEntry == entry && observation.state != State.CANCELLED) continue
            entry = nextEntry
            val note = if (!alerted || (!wasConfirmed && observation.state == State.DONE)) {
                composeBaselineNote(observation, group, kind)
            } else null
            val outcome = when (observation.state) {
                State.DONE -> if (inAction) AttendanceRunOutcome.CheckedIn(anchor) else AttendanceRunOutcome.CheckedOut(anchor)
                State.CANCELLED -> AttendanceRunOutcome.Failed(kind, anchor, observation.message)
                else -> retryAt?.let { AttendanceRunOutcome.RetryLater(it, observation.message) }
                    ?: AttendanceRunOutcome.NeedsHuman(observation.message)
            }
            updates += EntryUpdate(
                entry = nextEntry,
                outcome = outcome,
                note = note,
                segmentsToCancel = if (observation.state == State.CANCELLED) group.segments else emptyList(),
            )
            if (observation.state == State.CANCELLED) break
        }
        return updates
    }

    private fun cappedRetryAt(
        observation: Observation,
        now: LocalDateTime,
        window: SeatTimeWindow,
    ): LocalDateTime? = if (observation.recheck && now.isBefore(window.end)) {
        minOf(now.plusMinutes(5), window.end)
    } else {
        null
    }

    private fun composeBaselineNote(
        observation: Observation,
        group: SeatAttendanceGroup,
        kind: SeatAttendanceActionKind,
    ): SeatNotification {
        val slot = groupRangeText(group)
        return when (observation.state) {
            State.DONE -> SeatNotificationComposer.attendanceSuccess(group.date, group.seat, slot, kind.label)
            State.UNKNOWN -> SeatNotificationComposer.attendanceUnverified(group.date, group.seat, slot, kind.label, observation.message)
            State.CANCELLED, State.PENDING -> SeatNotification(
                kind = if (observation.state == State.CANCELLED) SeatNotificationKind.ATTENDANCE_FAILED
                else SeatNotificationKind.ATTENDANCE_UNVERIFIED,
                priority = SeatNotificationPriority.HIGH_ALERT,
                date = group.date,
                seat = group.seat,
                title = if (observation.state == State.CANCELLED) "校方预约已取消" else "待${kind.label} · ${group.seat} 号",
                body = "${group.date} · ${group.room.name} ${group.seat} 号 · $slot。${observation.message}",
                nextAction = "查看学习通",
            )
        }
    }

    fun observe(
        list: SeatReservationsResult,
        anchor: ReservationSegment,
        kind: SeatAttendanceActionKind,
    ): Observation {
        val label = kind.label
        return when (list) {
            is SeatReservationsResult.SessionExpired ->
                Observation(State.UNKNOWN, "请重新登录学习通查看${label}状态")
            is SeatReservationsResult.BusinessError ->
                Observation(State.UNKNOWN, "官方页面需要人工确认，请按学习通提示办理")
            is SeatReservationsResult.TransportFailed ->
                Observation(State.UNKNOWN, "暂时无法连接学习通，${label}状态未确认", true)
            is SeatReservationsResult.Success -> {
                val localId = anchor.reserveId?.trim()?.takeIf { it.isNotEmpty() }
                val anchorRoomId = anchor.room.id.takeIf { it > 0 }
                val row = list.reservations.singleOrNull { r ->
                    val rowId = r.reserveId?.trim()?.takeIf { it.isNotEmpty() }
                    val seat = r.seat?.let { SeatNumbers.normalizeOrNull(it) }
                    r.date == anchor.date &&
                        (anchorRoomId == null || r.roomId == null || r.roomId == anchorRoomId) &&
                        (r.seat == null || seat == anchor.seat) &&
                        if (localId != null && rowId != null) localId == rowId
                        else r.roomId == anchor.room.id && seat == anchor.seat &&
                            r.startMinute == anchor.startMinute && r.endMinute == anchor.endMinute
                }
                if (!list.completePage || list.date != anchor.date || row == null) {
                    Observation(State.UNKNOWN, "未能唯一核实这笔预约的校方记录，请查看学习通", true)
                } else if (row.isCancelledStatus) {
                    Observation(State.CANCELLED, "校方显示该笔预约已取消")
                } else if (kind == SeatAttendanceActionKind.CHECK_IN && row.isCheckedInStatus ||
                    kind == SeatAttendanceActionKind.CHECK_OUT && row.isFinishedStatus
                ) {
                    Observation(State.DONE, "学习通显示：${row.statusLabel}")
                } else if (row.status == SeatReservationRecord.STATUS_PENDING ||
                    kind == SeatAttendanceActionKind.CHECK_OUT && row.isCheckedInStatus
                ) {
                    Observation(State.PENDING, "学习通显示：${row.statusLabel}。请到馆按校方提示办理${label}", true)
                } else {
                    Observation(State.UNKNOWN, "学习通显示：${row.statusLabel}，未确认${label}结果", true)
                }
            }
        }
    }
}
