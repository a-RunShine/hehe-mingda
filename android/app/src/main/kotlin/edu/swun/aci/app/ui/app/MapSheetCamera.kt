package edu.swun.aci.app.ui.app

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import edu.swun.aci.signer.MapViewport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Display-only map pose, independent of the selected building or its submit coordinates. */
internal data class CampusMapPose(val x: Float, val y: Float, val zoom: Float) {
    fun viewport(base: MapViewport): MapViewport = base.focusOn(x.toDouble(), y.toDouble(), zoom.toDouble())

    fun between(to: CampusMapPose, progress: Float): CampusMapPose {
        val t = progress.coerceIn(0f, 1f)
        return CampusMapPose(x + (to.x - x) * t, y + (to.y - y) * t, zoom + (to.zoom - zoom) * t)
    }
}

/** One camera journey owns all axes. Gestures write synchronously from the latest visible pose. */
internal class MapSheetCamera(initial: CampusMapPose) {
    var pose by mutableStateOf(initial)
        private set
    private var journey: Job? = null
    private var destination: CampusMapPose? = null

    fun cancel() {
        journey?.cancel()
        journey = null
        destination = null
    }

    fun settle() {
        val target = destination ?: return
        cancel()
        pose = target
    }

    fun locate(scope: CoroutineScope, target: CampusMapPose, immediate: Boolean, spec: FiniteAnimationSpec<Float>) {
        val from = pose
        cancel()
        if (immediate || from == target) {
            pose = target
            return
        }
        destination = target
        journey = scope.launch {
            animate(0f, 1f, animationSpec = spec) { t, _ -> pose = from.between(target, t) }
            pose = target
            destination = null
        }
    }

    fun transform(base: MapViewport, centroidX: Double, centroidY: Double, panX: Double, panY: Double, factor: Double) {
        cancel()
        val current = pose.viewport(base)
        val clamped = (current.scale * factor).coerceIn(MapViewport.PROTOTYPE_ZOOM_MIN, MapViewport.PROTOTYPE_ZOOM_MAX)
        val appliedZoom = if (current.scale <= 0.0) 1.0 else clamped / current.scale
        val next = current.transformBy(centroidX, centroidY, appliedZoom, panDX = panX, panDY = panY)
        if (next.drawnWidth <= 0.0 || next.drawnHeight <= 0.0) return
        pose = CampusMapPose(
            ((base.boxWidth / 2.0 - next.offsetX) / next.drawnWidth * 100.0).toFloat(),
            ((base.boxHeight / 2.0 - next.offsetY) / next.drawnHeight * 100.0).toFloat(),
            next.scale.toFloat(),
        )
    }
}
