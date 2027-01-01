package edu.swun.aci.app.ui.seat

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import edu.swun.aci.seat.SeatPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A parked overview follows the viewport. A parked close-up remembers world coordinates, not pixels. */
internal class SeatMapLens {
    private var bookmark by mutableStateOf<AtlasCamera?>(null)
    private var flight: Job? = null
    private data class Journey(
        val scope: CoroutineScope,
        val bookmark: AtlasCamera?,
        val spec: FiniteAnimationSpec<Float>,
    )

    private var destination: Journey? = null
    private var viewport: SeatAtlasGeometry? = null

    fun displayed(g: SeatAtlasGeometry): AtlasCamera = g.restore(bookmark)
    fun intended(g: SeatAtlasGeometry): AtlasCamera = destination?.let { g.restore(it.bookmark) } ?: displayed(g)

    fun resized(g: SeatAtlasGeometry, selection: SeatPoint?) {
        val old = viewport
        if (old === g) return
        viewport = g
        if (old == null) return
        val keep = selection?.takeIf { old.isVisible(displayed(old), it) }
        val pending = destination
        val keepAtDestination = selection?.takeIf { pending != null && old.isVisible(old.restore(pending.bookmark), it) }
        takeControl()
        bookmark = g.bookmark(g.restore(bookmark, keep))
        // A layout resize is not a finger interruption. Retarget the outstanding command
        // from the new visible frame; overview remains fit-to-window, not the old pixel scale.
        pending?.let { fly(it.scope, g, g.restore(it.bookmark, keepAtDestination), immediate = false, spec = it.spec) }
    }

    fun takeControl() {
        flight?.cancel()
        flight = null
        destination = null
    }

    fun place(g: SeatAtlasGeometry, target: AtlasCamera) {
        takeControl()
        bookmark = g.bookmark(target)
    }

    fun settle(g: SeatAtlasGeometry) {
        destination?.let { place(g, g.restore(it.bookmark)) }
    }

    fun fly(scope: CoroutineScope, g: SeatAtlasGeometry, target: AtlasCamera,
        immediate: Boolean, spec: FiniteAnimationSpec<Float>) {
        val from = displayed(g)
        takeControl()
        if (immediate || from == target) {
            bookmark = g.bookmark(target)
            return
        }
        destination = Journey(scope, g.bookmark(target), spec)
        flight = scope.launch {
            animate(0f, 1f, animationSpec = spec) { t, _ ->
                bookmark = g.bookmark(g.between(from, target, t))
            }
            bookmark = g.bookmark(target)
            destination = null
        }
    }
}
