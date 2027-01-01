package edu.swun.aci.app.ui.seat

import edu.swun.aci.seat.MinuteRange
import org.junit.Assert.*
import org.junit.Test

class SeatManualPresentationTest {
    private fun evidence(phase: SeatAgendaPhase = SeatAgendaPhase.READY, quota: Int? = 3,
        windows: List<MinuteRange>? = listOf(MinuteRange(840,1260))) =
        SeatAgendaEvidence(phase,emptyList(),quota,windows)

    private fun receipt(pending: Boolean) = SeatBookingReceiptUi(ReceiptKind.PARTIAL,null,null,null,null,
        "fixture",emptyList(),emptyList(),pending)

    @Test fun accessUsesTypedEvidenceNotReceiptLabel() {
        val ready = evidence()
        assertEquals(SeatAddAccess.ALLOWED,SeatManualAccess.resolve(ready,receipt(false),false).add)
        assertEquals(SeatAddAccess.ATTEMPT_UNRESOLVED,SeatManualAccess.resolve(ready,receipt(true),false).add)
        assertFalse(SeatManualAccess.resolve(ready,receipt(true),false).mayQuery)
        assertFalse(SeatManualAccess.resolve(ready,null,true).mayQuery)
        assertEquals(SeatAddAccess.QUOTA_FULL,SeatManualAccess.resolve(evidence(quota=0),null,false).add)
        assertEquals(SeatAddAccess.NO_INTERVAL,SeatManualAccess.resolve(evidence(windows=emptyList()),null,false).add)
        assertFalse(SeatManualAccess.resolve(evidence(quota=null),null,false).mayQuery)
        assertFalse(SeatManualAccess.resolve(evidence(windows=null),null,false).mayQuery)
        SeatAgendaPhase.entries.filter { it != SeatAgendaPhase.READY }.forEach {
            assertEquals(SeatAddAccess.READ_REQUIRED,SeatManualAccess.resolve(evidence(it),null,false).add)
            assertFalse(SeatManualAccess.resolve(evidence(it),null,false).mayQuery)
        }
    }

    @Test fun agendaOwnsPrimaryActionsWhileAnAttemptIsAvailableAsDisclosure() {
        val attempt = receipt(pending = true)
        for (editing in listOf(false, true)) for (phase in SeatAgendaPhase.entries) {
            val view = SeatManualPresentation.resolve(true, editing, evidence(phase), attempt, true, false, true)
            assertEquals(SeatSummaryRegion.AGENDA, view.summary)
            assertEquals(SeatPrimaryRegion.NONE, view.primary)
            assertSame(attempt, view.agendaAttempt)
        }
        val onlyAttempt = SeatManualPresentation.resolve(false, false, evidence(), attempt, true, false, false)
        assertEquals(SeatPrimaryRegion.RECEIPT, onlyAttempt.primary)
        assertNull(onlyAttempt.agendaAttempt)
        val edit = SeatManualPresentation.resolve(true, true, evidence(), receipt(false), false, false, false)
        assertEquals(SeatSummaryRegion.ADD_CONTEXT, edit.summary)
        assertEquals(SeatPrimaryRegion.FINDER, edit.primary)
        assertNull(edit.agendaAttempt)
    }

    @Test fun primaryRegionIsNeverAbsentExceptWhenAnAgendaOwnsIt() {
        val booleans = listOf(false,true)
        for (phase in SeatAgendaPhase.entries) for (agenda in booleans) for (adding in booleans)
            for (attempt in booleans) for (submitting in booleans) for (history in booleans)
                for (receipt in listOf(null,receipt(false),receipt(true))) {
                    val surface = SeatManualPresentation.resolve(agenda,adding,evidence(phase),receipt,attempt,submitting,history)
                    if (surface.primary == SeatPrimaryRegion.NONE) assertEquals(SeatSummaryRegion.AGENDA,surface.summary)
                    if (surface.agendaAttempt != null) {
                        assertEquals(SeatSummaryRegion.AGENDA, surface.summary)
                        assertEquals(SeatPrimaryRegion.NONE, surface.primary)
                    }
                    if (submitting) {
                        assertEquals(SeatSummaryRegion.NONE,surface.summary)
                        assertEquals(if (receipt == null) SeatPrimaryRegion.SUBMITTING else SeatPrimaryRegion.RECEIPT,surface.primary)
                    }
                    if (surface.primary == SeatPrimaryRegion.FINDER) assertEquals(SeatAgendaPhase.READY,phase)
                }
    }
}
