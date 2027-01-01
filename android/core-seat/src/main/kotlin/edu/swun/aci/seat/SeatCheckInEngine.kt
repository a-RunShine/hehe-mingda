package edu.swun.aci.seat

import java.time.LocalDateTime

/**
 * 图书馆座位自动 / 手动共用的签到状态机（#116 S5 职责拆分）。
 *
 * - 窗口内先以校方只读预约列表确认「待履约」，再调用 [SeatWritePort.checkIn]；
 *   写后以同一列表核验，只有校方记录确认才记「已签到」。
 * - 无法识别的业务拒绝在窗口内按 60 秒间隔重试（#116 C2），保持手动按钮可用；
 *   明确取消 / 记录不存在 / 已过期 / 已结束才进入终态失败。
 * - 自动与手动均返回统一的 [EntryUpdate]，由 [OfficialSeatAttendance] 负责串行门与落盘。
 */
internal class SeatCheckInEngine(
    private val write: SeatWritePort?,
) {
    enum class AttendanceAlertReason { UNVERIFIED, SESSION_EXPIRED, RISK_BLOCKED }

    sealed interface RowLookup {
        data class CheckedIn(val label: String) : RowLookup
        data object Cancelled : RowLookup
        data class Finished(val label: String) : RowLookup
        data object NotFound : RowLookup
        data object Pending : RowLookup
        data class Ambiguous(val message: String) : RowLookup
    }

    /** 检查是否需要向校方确认 / 核验（纯窗口结束检查点不碰网络）。 */
    fun needsOfficialRead(group: SeatAttendanceGroup, now: LocalDateTime): Boolean {
        val window = SeatAttendancePlanner.checkInWindow(group)
        val status = group.checkInStatus
        val retry = group.checkInRetryAt
        if (now !in window || status.isCheckInFinal) return false
        if (status != CheckInStatus.CHECKED_IN_UNVERIFIED) return true
        return retry != null && !retry.isAfter(now)
    }

    /** 检查自动到点入口是否需要处理该连续组的签到。 */
    fun needsAutoWork(group: SeatAttendanceGroup, now: LocalDateTime, resumeBlocked: Boolean): Boolean {
        val window = SeatAttendancePlanner.checkInWindow(group)
        val status = group.checkInStatus
        val retry = group.checkInRetryAt
        return when {
            status.isCheckInFinal -> false
            window.isExpired(now) -> if (status == CheckInStatus.CHECKED_IN_UNVERIFIED) {
                retry != null || !group.checkInAlerted
            } else {
                true
            }
            window.isPending(now) -> false
            else -> when (status) {
                CheckInStatus.CHECKED_IN_UNVERIFIED -> retry != null && !retry.isAfter(now)
                CheckInStatus.OFFICIAL_ACTION_REQUIRED, CheckInStatus.STATUS_UNKNOWN ->
                    resumeBlocked || (retry != null && !retry.isAfter(now))
                else -> retry == null || !retry.isAfter(now)
            }
        }
    }

    suspend fun handleCheckIn(
        ctx: DayAttendanceContext,
        group: SeatAttendanceGroup,
        groups: List<SeatAttendanceGroup>,
        now: LocalDateTime,
        manual: Boolean,
    ): EntryUpdate? {
        val prior = SeatAttendancePlanner.matchingRecord(ctx.attendance, group, groups)
        val entry = (prior ?: SeatAttendanceRecord.of(group)).copy(roomId = group.room.id.takeIf { it > 0 })
        val anchor = group.segments.first()
        val inWindow = SeatAttendancePlanner.checkInWindow(group)
        val slot = groupRangeText(group)
        val status = entry.checkInStatus

        if (status.isCheckInFinal) return null

        // 窗口已结束：停止提交，收敛为终态（待核验保持待核验，其余记错过）。
        if (inWindow.isExpired(now)) {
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
                return EntryUpdate(
                    entry = updated,
                    outcome = AttendanceRunOutcome.Unverified(
                        SeatAttendanceActionKind.CHECK_IN, anchor, updated.checkInDetail.orEmpty(),
                    ),
                    note = note,
                )
            }
            val wasMissedAlerted = entry.checkInMissedAlerted
            val windowText = inWindow.formatClock()
            val updated = entry.copy(
                checkInStatus = CheckInStatus.MISSED,
                checkInDetail = "签到窗口已过（$windowText），未能完成自动签到",
                checkInRetryAt = null,
                checkInAlerted = true,
                checkInMissedAlerted = true,
            )
            val note = if (!wasMissedAlerted) {
                SeatNotificationComposer.attendanceMissed(group.date, group.seat, slot, "签到", windowText)
            } else null
            return EntryUpdate(
                entry = updated,
                outcome = AttendanceRunOutcome.Missed(SeatAttendanceActionKind.CHECK_IN, anchor, "签到窗口已过"),
                note = note,
            )
        }

        if (inWindow.isPending(now)) return null

        if (status == CheckInStatus.CHECKED_IN_UNVERIFIED) {
            return verifyOnlyCheckIn(ctx, entry, group, anchor, inWindow, now)
        }

        if (!manual) {
            val retry = entry.checkInRetryAt
            if (status in setOf(CheckInStatus.WINDOW_OPEN, CheckInStatus.NOT_YET_WINDOW) &&
                retry != null && retry.isAfter(now)
            ) {
                return null
            }
        }
        return attemptCheckIn(ctx, entry, group, anchor, inWindow, now, slot)
    }

    private suspend fun attemptCheckIn(
        ctx: DayAttendanceContext,
        entry: SeatAttendanceRecord,
        group: SeatAttendanceGroup,
        anchor: ReservationSegment,
        inWindow: SeatTimeWindow,
        now: LocalDateTime,
        slot: String,
    ): EntryUpdate {
        val list = ctx.reservations(group.date)
        return when (list) {
            is SeatReservationsResult.SessionExpired -> blockOnOfficial(
                entry, group, anchor,
                detail = "超星登录已过期，请重新登录后点「立即签到」",
                reason = AttendanceAlertReason.SESSION_EXPIRED,
                detailMessage = list.message,
            )
            is SeatReservationsResult.TransportFailed -> retryable(
                entry, anchor, now, inWindow, "暂时无法连接学习通，稍后自动重试",
            )
            is SeatReservationsResult.BusinessError -> {
                if (ChaoxingSeatRisk.reason(list.message) != null) {
                    blockOnOfficial(
                        entry, group, anchor,
                        detail = "遇到安全验证，请打开学习通处理后再试",
                        reason = AttendanceAlertReason.RISK_BLOCKED,
                        detailMessage = list.message,
                    )
                } else {
                    blockOnOfficial(
                        entry, group, anchor,
                        detail = list.message.ifBlank { "校方预约列表暂时无法确认，请查看学习通" },
                        reason = AttendanceAlertReason.UNVERIFIED,
                        detailMessage = list.message,
                    )
                }
            }
            is SeatReservationsResult.Success -> when (val lookup = lookup(list, anchor)) {
                is RowLookup.CheckedIn -> confirmedCheckedIn(entry, group, anchor, lookup.label)
                RowLookup.Cancelled -> cancelledFailure(entry, group, anchor, "校方显示该笔预约已取消")
                is RowLookup.Finished -> failedFinal(entry, group, anchor, "学习通显示：${lookup.label}，该预约已结束")
                RowLookup.NotFound -> failedFinal(entry, group, anchor, "学习通未找到这笔预约记录，未提交签到")
                RowLookup.Pending -> {
                    if (anchor.reserveId.isNullOrBlank()) {
                        blockOnOfficial(
                            entry, group, anchor,
                            detail = "校方记录缺少预约编号，请打开学习通完成签到",
                            reason = AttendanceAlertReason.UNVERIFIED,
                            detailMessage = null,
                        )
                    } else {
                        submitCheckIn(ctx, entry, group, anchor, inWindow, now, slot)
                    }
                }
                is RowLookup.Ambiguous -> blockOnOfficial(
                    entry, group, anchor,
                    detail = lookup.message,
                    reason = AttendanceAlertReason.UNVERIFIED,
                    detailMessage = null,
                )
            }
        }
    }

    private suspend fun submitCheckIn(
        ctx: DayAttendanceContext,
        entry: SeatAttendanceRecord,
        group: SeatAttendanceGroup,
        anchor: ReservationSegment,
        inWindow: SeatTimeWindow,
        now: LocalDateTime,
        slot: String,
    ): EntryUpdate {
        val port = write ?: return failedFinal(entry, group, anchor, "当前没有可用的签到通道")
        return when (val result = port.checkIn(anchor)) {
            is SeatWriteResult.Ok -> verifyAfterSubmit(ctx, entry, group, anchor, inWindow, now, slot, transportFirst = false)
            is SeatWriteResult.TransportFailed -> verifyAfterSubmit(
                ctx, entry, group, anchor, inWindow, now, slot, transportFirst = true,
            )
            is SeatWriteResult.BusinessError ->
                classifyBusinessReject(ctx, entry, group, anchor, result.message, inWindow, now, slot)
            is SeatWriteResult.SessionExpired -> blockOnOfficial(
                entry, group, anchor,
                detail = "超星登录已过期，请重新登录后点「立即签到」",
                reason = AttendanceAlertReason.SESSION_EXPIRED,
                detailMessage = result.message,
            )
            is SeatWriteResult.NeedsHuman -> blockOnOfficial(
                entry, group, anchor,
                detail = "遇到安全验证，请打开学习通处理后再试",
                reason = AttendanceAlertReason.RISK_BLOCKED,
                detailMessage = result.message,
            )
        }
    }

    private suspend fun classifyBusinessReject(
        ctx: DayAttendanceContext,
        entry: SeatAttendanceRecord,
        group: SeatAttendanceGroup,
        anchor: ReservationSegment,
        rawMessage: String,
        inWindow: SeatTimeWindow,
        now: LocalDateTime,
        slot: String,
    ): EntryUpdate {
        val message = rawMessage.ifBlank { "服务拒绝了签到请求" }
        val text = message.lowercase()
        val already = listOf("已签到", "已经签到", "已打卡", "重复签到").any { text.contains(it) }
        val notYet = listOf(
            "还没到", "没到时间", "未到时间", "未开始",
            "签到未开始", "不在签到时间", "不在可签到", "时间未到",
        ).any { text.contains(it) }
        val cancelled = listOf("已取消", "不存在", "已失效").any { text.contains(it) }
        val expired = listOf("已过期", "已结束", "已违约").any { text.contains(it) }
        return when {
            already -> verifyAfterSubmit(ctx, entry, group, anchor, inWindow, now, slot, transportFirst = false)
            notYet -> retryable(entry, anchor, now, inWindow, message)
            cancelled -> failedFinal(
                entry, group, anchor, message,
                segmentsToCancel = if (text.contains("取消")) group.segments else emptyList(),
            )
            expired -> failedFinal(entry, group, anchor, message)
            // #116 C2：窗口内无法识别的业务拒绝（如系统繁忙、请求过频繁）走可重试，不落终态。
            else -> retryable(entry, anchor, now, inWindow, message)
        }
    }

    /**
     * 写后核验。transportFirst 表示写请求本身传输失败、先核对校方列表再决定：
     * 已签到记成功；确认未签到且仍在窗口内安排重试；无法确认记待核验且不重复提交。
     */
    private suspend fun verifyAfterSubmit(
        ctx: DayAttendanceContext,
        entry: SeatAttendanceRecord,
        group: SeatAttendanceGroup,
        anchor: ReservationSegment,
        inWindow: SeatTimeWindow,
        now: LocalDateTime,
        slot: String,
        transportFirst: Boolean,
    ): EntryUpdate {
        val list = ctx.refreshReservations(group.date)
        if (list is SeatReservationsResult.Success) {
            return when (val lookup = lookup(list, anchor)) {
                is RowLookup.CheckedIn -> confirmedCheckedIn(entry, group, anchor, lookup.label)
                RowLookup.Cancelled -> cancelledFailure(entry, group, anchor, "校方显示该笔预约已取消")
                is RowLookup.Finished -> failedFinal(entry, group, anchor, "学习通显示：${lookup.label}，该预约已结束")
                RowLookup.NotFound, RowLookup.Pending -> {
                    if (transportFirst) {
                        retryable(entry, anchor, now, inWindow, "提交结果未确认，稍后自动重试签到")
                    } else {
                        unverified(
                            entry, group, anchor, inWindow, now, slot,
                            detail = "签到请求已提交，正在等待校方记录更新",
                            reason = AttendanceAlertReason.UNVERIFIED,
                        )
                    }
                }
                is RowLookup.Ambiguous -> {
                    val detail = if (transportFirst) {
                        "提交结果未确认：${lookup.message}"
                    } else {
                        "签到请求已提交，暂未能核实校方记录"
                    }
                    unverified(entry, group, anchor, inWindow, now, slot, detail, AttendanceAlertReason.UNVERIFIED)
                }
            }
        }
        if (transportFirst) {
            return unverified(
                entry, group, anchor, inWindow, now, slot,
                detail = "签到请求的提交结果未确认，正在核对校方记录",
                reason = AttendanceAlertReason.UNVERIFIED,
            )
        }
        return when (list) {
            is SeatReservationsResult.SessionExpired -> unverified(
                entry, group, anchor, inWindow, now, slot,
                detail = "签到请求已提交，但超星登录已过期，暂时无法核验",
                reason = AttendanceAlertReason.SESSION_EXPIRED,
            )
            else -> unverified(
                entry, group, anchor, inWindow, now, slot,
                detail = "签到请求已提交，暂时无法从校方记录核验",
                reason = AttendanceAlertReason.UNVERIFIED,
            )
        }
    }

    /** 待核验状态下窗口内只继续核验，绝不重复提交。 */
    private suspend fun verifyOnlyCheckIn(
        ctx: DayAttendanceContext,
        entry: SeatAttendanceRecord,
        group: SeatAttendanceGroup,
        anchor: ReservationSegment,
        inWindow: SeatTimeWindow,
        now: LocalDateTime,
    ): EntryUpdate {
        val list = ctx.reservations(group.date)
        if (list is SeatReservationsResult.Success) {
            when (val lookup = lookup(list, anchor)) {
                is RowLookup.CheckedIn -> return confirmedCheckedIn(entry, group, anchor, lookup.label)
                RowLookup.Cancelled -> return cancelledFailure(entry, group, anchor, "校方显示该笔预约已取消")
                else -> Unit
            }
        }
        val retryAt = minOf(now.plusSeconds(SeatRules.ATTENDANCE_RETRY_INTERVAL_SECONDS), inWindow.end)
        val detail = when (list) {
            is SeatReservationsResult.Success -> "签到请求已提交，正在等待校方记录更新"
            is SeatReservationsResult.SessionExpired -> "签到请求已提交，但超星登录已过期，暂时无法核验"
            is SeatReservationsResult.TransportFailed -> "签到请求已提交，暂时无法连接学习通核验"
            is SeatReservationsResult.BusinessError -> "签到请求已提交，校方预约列表暂时无法确认"
        }
        val updated = entry.copy(checkInDetail = detail, checkInRetryAt = retryAt, checkInAlerted = true)
        val note = if (entry.checkInStatus != CheckInStatus.CHECKED_IN_UNVERIFIED || !entry.checkInAlerted) {
            SeatNotificationComposer.attendanceUnverified(group.date, group.seat, groupRangeText(group), "签到", detail)
        } else null
        return EntryUpdate(
            entry = updated,
            outcome = AttendanceRunOutcome.Unverified(SeatAttendanceActionKind.CHECK_IN, anchor, detail),
            note = note,
        )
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
            SeatNotificationComposer.attendanceSuccess(group.date, group.seat, groupRangeText(group), "签到")
        } else null
        return EntryUpdate(updated, AttendanceRunOutcome.CheckedIn(anchor), note)
    }

    private fun cancelledFailure(
        entry: SeatAttendanceRecord,
        group: SeatAttendanceGroup,
        anchor: ReservationSegment,
        detail: String,
    ): EntryUpdate = failedFinal(entry, group, anchor, detail, segmentsToCancel = group.segments)

    private fun failedFinal(
        entry: SeatAttendanceRecord,
        group: SeatAttendanceGroup,
        anchor: ReservationSegment,
        detail: String,
        segmentsToCancel: List<ReservationSegment> = emptyList(),
    ): EntryUpdate {
        val updated = entry.copy(
            checkInStatus = CheckInStatus.CHECK_IN_FAILED,
            checkInDetail = detail,
            checkInRetryAt = null,
            checkInAlerted = true,
        )
        val note = if (entry.checkInStatus != CheckInStatus.CHECK_IN_FAILED) {
            SeatNotificationComposer.attendanceFailed(group.date, group.seat, groupRangeText(group), "签到", detail)
        } else null
        return EntryUpdate(
            entry = updated,
            outcome = AttendanceRunOutcome.Failed(SeatAttendanceActionKind.CHECK_IN, anchor, detail),
            note = note,
            segmentsToCancel = segmentsToCancel,
        )
    }

    private fun retryable(
        entry: SeatAttendanceRecord,
        anchor: ReservationSegment,
        now: LocalDateTime,
        inWindow: SeatTimeWindow,
        detail: String,
    ): EntryUpdate {
        val retryAt = minOf(now.plusSeconds(SeatRules.ATTENDANCE_RETRY_INTERVAL_SECONDS), inWindow.end)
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
        inWindow: SeatTimeWindow,
        now: LocalDateTime,
        slot: String,
        detail: String,
        reason: AttendanceAlertReason,
    ): EntryUpdate {
        val retryAt = minOf(now.plusSeconds(SeatRules.ATTENDANCE_RETRY_INTERVAL_SECONDS), inWindow.end)
        val updated = entry.copy(
            checkInStatus = CheckInStatus.CHECKED_IN_UNVERIFIED,
            checkInDetail = detail,
            checkInRetryAt = retryAt,
            checkInAlerted = true,
        )
        val note = if (entry.checkInStatus != CheckInStatus.CHECKED_IN_UNVERIFIED || !entry.checkInAlerted) {
            composeAlert(reason, group, slot, detail, detailMessage = detail, unverifiedContext = true)
        } else null
        return EntryUpdate(
            entry = updated,
            outcome = AttendanceRunOutcome.Unverified(SeatAttendanceActionKind.CHECK_IN, anchor, detail),
            note = note,
        )
    }

    private fun blockOnOfficial(
        entry: SeatAttendanceRecord,
        group: SeatAttendanceGroup,
        anchor: ReservationSegment,
        detail: String,
        reason: AttendanceAlertReason,
        detailMessage: String?,
    ): EntryUpdate {
        val updated = entry.copy(
            checkInStatus = CheckInStatus.OFFICIAL_ACTION_REQUIRED,
            checkInDetail = detail,
            // #116 A4：会话过期 / 风控 / 无法核实不置后台重试时间，改由回前台、重新登录或手动入口恢复。
            checkInRetryAt = null,
            checkInAlerted = true,
        )
        val note = if (!entry.checkInAlerted) {
            composeAlert(reason, group, groupRangeText(group), detail, detailMessage, unverifiedContext = false)
        } else null
        return EntryUpdate(
            entry = updated,
            outcome = AttendanceRunOutcome.NeedsHuman(detail),
            note = note,
            alertReason = reason,
        )
    }

    private fun composeAlert(
        reason: AttendanceAlertReason,
        group: SeatAttendanceGroup,
        slot: String,
        detail: String,
        detailMessage: String?,
        unverifiedContext: Boolean,
    ): SeatNotification = when (reason) {
        AttendanceAlertReason.SESSION_EXPIRED -> SeatNotificationComposer.attendanceSessionExpired(
            group.date,
            group.seat,
            slot,
            "签到",
            if (unverifiedContext) "签到请求已提交但暂时无法核验，请重新登录学习通确认" else detailMessage.orEmpty(),
        )
        AttendanceAlertReason.RISK_BLOCKED -> SeatNotificationComposer.attendanceRiskBlocked(
            group.date,
            group.seat,
            slot,
            "签到",
            if (unverifiedContext) "签到请求已提交但暂时无法核验" else detailMessage.orEmpty(),
        )
        AttendanceAlertReason.UNVERIFIED -> SeatNotificationComposer.attendanceUnverified(
            group.date, group.seat, slot, "签到", detail,
        )
    }

    companion object {
        fun lookup(list: SeatReservationsResult.Success, anchor: ReservationSegment): RowLookup {
            if (!list.completePage || list.date != anchor.date || anchor.startMinute >= anchor.endMinute) {
                return RowLookup.Ambiguous("校方预约列表不完整，无法确认这笔预约")
            }
            val localId = anchor.reserveId?.trim()?.takeIf { it.isNotEmpty() }
            val wantedSeat = SeatNumbers.normalizeOrNull(anchor.seat)
            val anchorRoomId = anchor.room.id.takeIf { it > 0 }
            val matches = list.reservations.filter { row ->
                val rowId = row.reserveId?.trim()?.takeIf { it.isNotEmpty() }
                val seat = row.seat?.let { SeatNumbers.normalizeOrNull(it) }
                if (localId != null && rowId != null) {
                    rowId == localId &&
                        (row.date == null || row.date == anchor.date) &&
                        (anchorRoomId == null || row.roomId == null || row.roomId == anchorRoomId)
                } else {
                    row.date == anchor.date &&
                        (anchorRoomId == null || row.roomId == anchorRoomId) &&
                        seat == wantedSeat &&
                        row.startMinute == anchor.startMinute &&
                        row.endMinute == anchor.endMinute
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
    }
}
