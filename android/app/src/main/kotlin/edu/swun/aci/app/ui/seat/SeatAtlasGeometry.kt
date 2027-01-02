package edu.swun.aci.app.ui.seat

import edu.swun.aci.seat.SeatArea
import edu.swun.aci.seat.SeatAreas
import edu.swun.aci.seat.SeatPoint
import kotlin.math.max
import kotlin.math.min

/** Native coordinate space is the measured school map, never a diagram synthesized from row numbers. */
internal data class AtlasCamera(val x: Float, val y: Float, val scale: Float)
internal data class AtlasPosition(val x: Float, val y: Float)
internal data class AtlasRange(val left: Float, val top: Float, val right: Float, val bottom: Float)

internal class SeatAtlasGeometry(
    val area: SeatArea, val width: Float, val height: Float, val density: Float,
) {
    private val world = AtlasRange(area.minX - area.seatSize, area.minY - area.seatSize,
        area.maxX + area.seatSize, area.maxY + area.seatSize)
    // The prototype turns the long corridor upright, about its own center. All cameras,
    // bookmarks and SeatPoints continue to use original school coordinates.
    private val uprightCorridor = area.id == SeatAreas.BRIDGE_AREA.id
    private val sourceWidth = if (uprightCorridor) height else width
    private val sourceHeight = if (uprightCorridor) width else height
    private val gutter = min(15 * density, min(width, height) * .10f)
    private val midX = (world.left + world.right) / 2
    private val midY = (world.top + world.bottom) / 2
    val overview = AtlasCamera(midX, midY, min((sourceWidth - 2 * gutter) / (world.right - world.left),
        (sourceHeight - 2 * gutter) / (world.bottom - world.top)).coerceAtLeast(.0001f))
    val detailScale = max(overview.scale, 44 * density / area.seatSize)
    val maxScale = max(detailScale * 1.5f, overview.scale * 2f)

    private fun displayDelta(x: Float, y: Float) =
        if (uprightCorridor) AtlasPosition(y, -x) else AtlasPosition(x, y)

    private fun sourceDelta(x: Float, y: Float) =
        if (uprightCorridor) AtlasPosition(-y, x) else AtlasPosition(x, y)

    fun project(c: AtlasCamera, point: SeatPoint): AtlasPosition {
        val delta = displayDelta(point.x - c.x, point.y - c.y)
        return AtlasPosition(delta.x * c.scale + width / 2, delta.y * c.scale + height / 2)
    }

    private fun sourceAt(c: AtlasCamera, x: Float, y: Float): AtlasPosition {
        val delta = sourceDelta((x - width / 2) / c.scale, (y - height / 2) / c.scale)
        return AtlasPosition(c.x + delta.x, c.y + delta.y)
    }

    fun transform(c: AtlasCamera, x: Float, y: Float, panX: Float, panY: Float, factor: Float): AtlasCamera {
        val scale = (c.scale * factor).coerceIn(overview.scale, maxScale)
        val anchor = sourceAt(c, x, y)
        val offset = sourceDelta((x + panX - width / 2) / scale, (y + panY - height / 2) / scale)
        return centerOn(anchor.x - offset.x, anchor.y - offset.y, scale)
    }

    fun centerOn(x: Float, y: Float, scale: Float): AtlasCamera =
        clamp(AtlasCamera(x, y, scale.coerceIn(overview.scale, maxScale)))

    // A null bookmark means "fit all desks" rather than a scale tied to the old screen.
    fun bookmark(camera: AtlasCamera): AtlasCamera? = camera.takeIf { it != overview }
    fun isVisible(c: AtlasCamera, point: SeatPoint): Boolean {
        val screen = project(c, point)
        return screen.x in 0f..width && screen.y in 0f..height
    }

    fun restore(bookmark: AtlasCamera?, keepVisible: SeatPoint? = null): AtlasCamera {
        val c = bookmark?.let { centerOn(it.x, it.y, it.scale) } ?: return overview
        if (keepVisible == null) return c
        val screen = project(c, keepVisible)
        val dx = screen.x - screen.x.coerceIn(gutter, width - gutter)
        val dy = screen.y - screen.y.coerceIn(gutter, height - gutter)
        val delta = sourceDelta(dx / c.scale, dy / c.scale)
        return if (dx == 0f && dy == 0f) c else centerOn(c.x + delta.x, c.y + delta.y, c.scale)
    }

    fun between(from: AtlasCamera, to: AtlasCamera, progress: Float): AtlasCamera {
        val t = progress.coerceIn(0f, 1f)
        if (t == 0f) return from
        if (t == 1f) return to
        return centerOn(from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t,
            from.scale + (to.scale - from.scale) * t)
    }

    fun inspect(c: AtlasCamera, x: Float, y: Float): AtlasCamera {
        val source = sourceAt(c, x, y)
        return centerOn(source.x, source.y, max(detailScale, c.scale))
    }

    private fun clamp(c: AtlasCamera): AtlasCamera {
        fun axis(value: Float, lo: Float, hi: Float, view: Float): Float {
            val half = (view / 2 - gutter) / c.scale
            return if (hi - lo <= 2 * half) (lo + hi) / 2 else value.coerceIn(lo + half, hi - half)
        }
        return c.copy(x = axis(c.x, world.left, world.right, sourceWidth),
            y = axis(c.y, world.top, world.bottom, sourceHeight))
    }

    fun canPick(c: AtlasCamera) = c.scale * area.seatSize >= 28 * density
    fun nearest(c: AtlasCamera, screenX: Float, screenY: Float): SeatPoint? {
        if (!canPick(c)) return null
        val source = sourceAt(c, screenX, screenY)
        val radius = max(24 * density / c.scale, area.seatSize * .56f)
        var distance = radius * radius
        var chosen: SeatPoint? = null
        for (p in area.points) {
            val dx = p.x - source.x
            val dy = p.y - source.y
            val d = dx * dx + dy * dy
            if (d <= distance) { distance = d; chosen = p }
        }
        return chosen
    }

    /** The locator crops the viewing window to the measured coordinate extent. */
    fun normalizedWindow(c: AtlasCamera): AtlasRange {
        fun nx(x: Float) = ((x - world.left) / (world.right - world.left)).coerceIn(0f, 1f)
        fun ny(y: Float) = ((y - world.top) / (world.bottom - world.top)).coerceIn(0f, 1f)
        val a = sourceAt(c, 0f, 0f)
        val b = sourceAt(c, width, height)
        return AtlasRange(nx(min(a.x, b.x)), ny(min(a.y, b.y)), nx(max(a.x, b.x)), ny(max(a.y, b.y)))
    }
}
