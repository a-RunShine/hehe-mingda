package edu.swun.aci.seat

/** What this device's previous run permits. Independent of current availability, attendance and quota. */
enum class SeatLedgerAdmission(val blockReason: String? = null) {
    APPEND,
    REPLACE_UNBOOKED,
    UNVERIFIED_WRITE("原预约结果仍待核验，请先在学习通确认；未提交新方案"),
    SCHOOL_CHALLENGE("原预约需要安全验证，请先在学习通完成验证；未提交新方案"),
    UNFINISHED_RUN("已有未确认的预约，请先核实；未提交新时段"),
}

val SeatLedgerRecord.manualBookingAdmission: SeatLedgerAdmission
    get() {
        if (segments.any { it.status == SegmentStatus.SUBMITTING || it.status == SegmentStatus.RESERVED_UNVERIFIED })
            return SeatLedgerAdmission.UNVERIFIED_WRITE
        if (attempts.any { it.outcome == SeatAttemptOutcome.RISK_BLOCKED })
            return SeatLedgerAdmission.SCHOOL_CHALLENGE
        val replaceUnbooked = segments.none { it.status == SegmentStatus.RESERVED || it.reserveId != null } &&
            attendance.isEmpty() && attempts.none {
                it.outcome == SeatAttemptOutcome.SUBMITTED || it.outcome == SeatAttemptOutcome.TRANSPORT_FAILED ||
                    it.outcome == SeatAttemptOutcome.VERIFIED_FOUND || it.outcome == SeatAttemptOutcome.VERIFY_FAILED
            }
        if (replaceUnbooked) return SeatLedgerAdmission.REPLACE_UNBOOKED
        if (!completed || pendingSegments.isNotEmpty() || status == SeatLedgerRunStatus.NEEDS_HUMAN)
            return SeatLedgerAdmission.UNFINISHED_RUN
        return SeatLedgerAdmission.APPEND
    }
