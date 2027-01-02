package edu.swun.aci.app.ui.seat

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/** Map entry remembers its caller. Looking up another seat on an open map is not a new visit. */
internal enum class SeatNestedBack { MAP, RECORDS }

@Stable
internal class SeatFinderNavigation(initialReservations: Boolean = false) {
    var panel by mutableStateOf<FinderPanel?>(if (initialReservations) FinderPanel.RECEIPT else null)
    private data class MapVisit(val from: FinderPanel?)
    private var visit by mutableStateOf<MapVisit?>(null)
    val mapExpanded get() = visit != null
    val mapBackLabel get() = visit?.from?.title ?: "图书馆座位"
    val handlesMapBack get() = mapExpanded && panel == null
    val nestedBackTarget: SeatNestedBack? get() = when {
        handlesMapBack -> SeatNestedBack.MAP
        !mapExpanded && panel == FinderPanel.RECEIPT -> SeatNestedBack.RECORDS
        else -> null
    }
    val handlesNestedBack get() = nestedBackTarget != null
    // The current workspace owns reconciliation; the root owns the system/header back dispatch.
    var onRecordsBack: (() -> Unit)? = null
    var settingsAvailable by mutableStateOf(false)
        internal set

    fun backFromNested(): Boolean = when (nestedBackTarget) {
        SeatNestedBack.MAP -> backFromMap()
        SeatNestedBack.RECORDS -> onRecordsBack?.let { it(); true } ?: false
        null -> false
    }

    fun openMap() {
        if (visit == null) visit = MapVisit(panel)
        panel = null
    }

    fun backFromMap(): Boolean {
        if (!handlesMapBack) return false
        panel = visit?.from
        visit = null
        return true
    }

    fun resetMap() { visit = null }
}

internal val LocalSeatFinderNavigation = staticCompositionLocalOf<SeatFinderNavigation?> { null }
