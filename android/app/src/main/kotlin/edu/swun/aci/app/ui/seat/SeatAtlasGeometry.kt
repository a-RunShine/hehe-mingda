package edu.swun.aci.app.ui.seat

import edu.swun.aci.seat.SeatArea
import edu.swun.aci.seat.SeatPoint
import kotlin.math.max
import kotlin.math.min

/** Native coordinate space is the measured school map, never a diagram synthesized from row numbers. */
internal data class AtlasCamera(val x: Float, val y: Float, val scale: Float)
internal data class AtlasRange(val left: Float, val top: Float, val right: Float, val bottom: Float)

internal class SeatAtlasGeometry(
    val area: SeatArea, val width: Float, val height: Float, val density: Float,
) {
    private val world = AtlasRange(area.minX - area.seatSize, area.minY - area.seatSize,
        area.maxX + area.seatSize, area.maxY + area.seatSize)
    private val gutter = min(15 * density, min(width, height) * .10f)
    private val midX = (world.left + world.right) / 2
    private val midY = (world.top + world.bottom) / 2
    val overview = AtlasCamera(midX, midY, min((width - 2 * gutter) / (world.right - world.left),
        (height - 2 * gutter) / (world.bottom - world.top)).coerceAtLeast(.0001f))
    val detailScale = max(overview.scale, 44 * density / area.seatSize)
    val maxScale = max(detailScale * 1.5f, overview.scale * 2f)

    fun screenX(camera: AtlasCamera, x: Float) = (x - camera.x) * camera.scale + width / 2
    fun screenY(camera: AtlasCamera, y: Float) = (y - camera.y) * camera.scale + height / 2
    private fun worldX(camera: AtlasCamera, x: Float) = (x - width / 2) / camera.scale + camera.x
    private fun worldY(camera: AtlasCamera, y: Float) = (y - height / 2) / camera.scale + camera.y

    fun transform(c: AtlasCamera, x: Float, y: Float, panX: Float, panY: Float, factor: Float): AtlasCamera {
        val scale = (c.scale * factor).coerceIn(overview.scale, maxScale)
        return clamp(AtlasCamera(worldX(c, x) - (x + panX - width / 2) / scale,
            worldY(c, y) - (y + panY - height / 2) / scale, scale))
    }

    fun centerOn(x: Float, y: Float, scale: Float): AtlasCamera =
        clamp(AtlasCamera(x, y, scale.coerceIn(overview.scale, maxScale)))

    // A null bookmark means "fit all desks" rather than a scale tied to the old screen.
    fun bookmark(camera: AtlasCamera): AtlasCamera? = camera.takeIf { it != overview }
    fun isVisible(c: AtlasCamera, point: SeatPoint): Boolean =
        screenX(c, point.x) in 0f..width && screenY(c, point.y) in 0f..height

    fun restore(bookmark: AtlasCamera?, keepVisible: SeatPoint? = null): AtlasCamera {
        val c = bookmark?.let { centerOn(it.x, it.y, it.scale) } ?: return overview
        if (keepVisible == null) return c
        val sx = screenX(c, keepVisible.x)
        val sy = screenY(c, keepVisible.y)
        val dx = sx - sx.coerceIn(gutter, width - gutter)
        val dy = sy - sy.coerceIn(gutter, height - gutter)
        return if (dx == 0f && dy == 0f) c else centerOn(c.x + dx / c.scale, c.y + dy / c.scale, c.scale)
    }

    fun between(from: AtlasCamera, to: AtlasCamera, progress: Float): AtlasCamera {
        val t = progress.coerceIn(0f, 1f)
        if (t == 0f) return from
        if (t == 1f) return to
        return centerOn(from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t,
            from.scale + (to.scale - from.scale) * t)
    }

    fun inspect(c: AtlasCamera, x: Float, y: Float) =
        centerOn(worldX(c, x), worldY(c, y), max(detailScale, c.scale))

    private fun clamp(c: AtlasCamera): AtlasCamera {
        fun axis(value: Float, lo: Float, hi: Float, view: Float): Float {
            val half = (view / 2 - gutter) / c.scale
            return if (hi - lo <= 2 * half) (lo + hi) / 2 else value.coerceIn(lo + half, hi - half)
        }
        return c.copy(x = axis(c.x, world.left, world.right, width),
            y = axis(c.y, world.top, world.bottom, height))
    }

    fun canPick(c: AtlasCamera) = c.scale * area.seatSize >= 28 * density
    fun nearest(c: AtlasCamera, screenX: Float, screenY: Float): SeatPoint? {
        if (!canPick(c)) return null
        val x = worldX(c, screenX)
        val y = worldY(c, screenY)
        val radius = max(24 * density / c.scale, area.seatSize * .56f)
        var distance = radius * radius
        var chosen: SeatPoint? = null
        for (p in area.points) {
            val dx = p.x - x
            val dy = p.y - y
            val d = dx * dx + dy * dy
            if (d <= distance) { distance = d; chosen = p }
        }
        return chosen
    }

    /** The locator crops the viewing window to the measured coordinate extent. */
    fun normalizedWindow(c: AtlasCamera): AtlasRange {
        fun nx(x: Float) = ((x - world.left) / (world.right - world.left)).coerceIn(0f, 1f)
        fun ny(y: Float) = ((y - world.top) / (world.bottom - world.top)).coerceIn(0f, 1f)
        return AtlasRange(nx(worldX(c, 0f)), ny(worldY(c, 0f)), nx(worldX(c, width)), ny(worldY(c, height)))
    }
}
