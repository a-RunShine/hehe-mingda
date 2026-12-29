package edu.swun.aci.app.ui.seat

import androidx.compose.runtime.Composable
import edu.swun.aci.app.seat.AndroidSeatNotifier
import edu.swun.aci.app.seat.SeatSessionHooks
import edu.swun.aci.app.ui.app.MeSeatFact
import edu.swun.aci.app.ui.app.MeSub

/** 图书馆共享壳有两个明确入口：去找座，或回到自己的预约。 */
internal object SeatRoutes {
    fun fromNotification(section: String?): MeSub? = when (section) {
        AndroidSeatNotifier.SEAT_RECEIPTS_SECTION -> MeSub.SEAT_RECEIPTS
        AndroidSeatNotifier.SEAT_DEEP_LINK_SECTION -> MeSub.SEAT
        else -> null
    }

    fun description(section: String?): String? = when (fromNotification(section)) {
        MeSub.SEAT_RECEIPTS -> "来自通知：我的图书馆预约。"
        MeSub.SEAT -> "来自通知：图书馆座位。"
        else -> null
    }

    @Composable
    fun Page(route: MeSub, onSessionFact: (MeSeatFact) -> Unit, onBookingsChanged: () -> Unit) {
        SeatSubContent(
            initialReservations = route == MeSub.SEAT_RECEIPTS,
            onSessionChanged = { onSessionFact(SeatSessionHooks.onSessionState(it)) },
            onBookingsChanged = onBookingsChanged,
        )
    }
}
