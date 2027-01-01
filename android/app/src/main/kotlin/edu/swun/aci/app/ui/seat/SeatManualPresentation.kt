package edu.swun.aci.app.ui.seat

/** One decision for every entry to a new manual reservation. UI strings are not evidence. */
internal enum class SeatAddAccess(val label: String) {
    ALLOWED("添加时段"), READ_REQUIRED("核对后可添加时段"),
    ATTEMPT_UNRESOLVED("先核对本次预约"), QUOTA_FULL("预约笔数已满"),
    NO_INTERVAL("没有剩余时段");

    val enabled: Boolean get() = this == ALLOWED
}

internal class SeatManualAccess private constructor(
    val mayQuery: Boolean,
    val add: SeatAddAccess,
) {
    companion object {
        fun resolve(evidence: SeatAgendaEvidence, receipt: SeatBookingReceiptUi?, submitting: Boolean): SeatManualAccess {
            val pending = submitting || receipt?.requiresReconciliation == true
            val add = when {
                pending -> SeatAddAccess.ATTEMPT_UNRESOLVED
                !evidence.ready || evidence.quota == null || evidence.windows == null -> SeatAddAccess.READ_REQUIRED
                evidence.quota <= 0 -> SeatAddAccess.QUOTA_FULL
                evidence.windows.isEmpty() -> SeatAddAccess.NO_INTERVAL
                else -> SeatAddAccess.ALLOWED
            }
            return SeatManualAccess(add.enabled, add)
        }
    }
}

/** The primary region is total and exclusive; optional context cannot create another primary action. */
internal enum class SeatSummaryRegion { NONE, AGENDA, ADD_CONTEXT, HISTORY }
internal enum class SeatPrimaryRegion { NONE, GATE, FINDER, RECEIPT, SUBMITTING }
internal class SeatManualPresentation private constructor(
    val summary: SeatSummaryRegion,
    val primary: SeatPrimaryRegion,
    val agendaAttempt: SeatBookingReceiptUi? = null,
) {
    companion object {
        fun resolve(
            hasAgenda: Boolean, addingSlot: Boolean, evidence: SeatAgendaEvidence,
            receipt: SeatBookingReceiptUi?, showAttempt: Boolean, submitting: Boolean,
            showHistory: Boolean,
        ): SeatManualPresentation {
            if (submitting) return SeatManualPresentation(SeatSummaryRegion.NONE,
                if (receipt != null) SeatPrimaryRegion.RECEIPT else SeatPrimaryRegion.SUBMITTING)
            val visibleAttempt = receipt.takeIf { showAttempt }
            if (hasAgenda && (!addingSlot || visibleAttempt != null)) {
                // Existing bookings remain the work surface. A later attempt can explain them,
                // but must not present a second set of booking or school actions.
                return SeatManualPresentation(SeatSummaryRegion.AGENDA, SeatPrimaryRegion.NONE, visibleAttempt)
            }
            val summary = when {
                hasAgenda -> SeatSummaryRegion.ADD_CONTEXT
                showHistory -> SeatSummaryRegion.HISTORY
                else -> SeatSummaryRegion.NONE
            }
            val primary = when {
                visibleAttempt != null -> SeatPrimaryRegion.RECEIPT
                !evidence.ready -> SeatPrimaryRegion.GATE
                else -> SeatPrimaryRegion.FINDER
            }
            return SeatManualPresentation(summary, primary)
        }
    }
}
