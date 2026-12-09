package edu.swun.aci.app

import edu.swun.aci.app.ui.app.MapSheetGeometry
import edu.swun.aci.signer.CampusMap
import edu.swun.aci.signer.MapViewport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 地图抽屉的绘制几何契约（#129 / 评审 R2 的 UI 侧）。
 *
 * 单测层面守住一句话：**22 个楼栋标牌的位置只能由 [MapViewport] 决定**。
 * 任何人在绘制侧偷偷再算一套「origin * scale」，这里会立刻红 ——
 * 这正是旧 `CampusMapPickerDialog` 的出错方式（底图与圆点两套公式）。
 */
class MapSheetGeometryTest {

    private val boxes = listOf(
        "窄条 320x240" to (320.0 to 240.0),
        "原型 354x300" to (354.0 to 300.0),
        "长屏 360x520" to (360.0 to 520.0),
        "宽屏 720x300" to (720.0 to 300.0),
    )

    @Test
    fun `标牌位置与底图同源_每个点都落在bitmapRect的按比例位置上`() {
        for ((label, size) in boxes) {
            val base = MapViewport.prototype(size.first, size.second)
            for (zoom in listOf(MapViewport.PROTOTYPE_ZOOM_MIN, 1.3, MapViewport.PROTOTYPE_ZOOM_MAX)) {
                val viewport = base.focusOn(60.0, 45.0, zoom)
                val rect = viewport.bitmapRect
                val markers = MapSheetGeometry.markers(viewport, CampusMap.points, "博学楼")
                assertEquals(label + " 必须画满 22 个点", 22, markers.size)
                for (marker in markers) {
                    val expectedX = rect.left + marker.point.xPercent / 100.0 * rect.width
                    val expectedY = rect.top + marker.point.yPercent / 100.0 * rect.height
                    assertEquals(
                        label + " " + marker.point.name + " x",
                        expectedX,
                        marker.x.toDouble(),
                        1e-3,
                    )
                    assertEquals(
                        label + " " + marker.point.name + " y",
                        expectedY,
                        marker.y.toDouble(),
                        1e-3,
                    )
                }
            }
        }
    }

    @Test
    fun `只有被选中的那一个标牌是选中态_其余21个都不是`() {
        val viewport = MapViewport.prototype(354.0, 300.0).focusOn(70.0, 50.0, 1.3)
        val markers = MapSheetGeometry.markers(viewport, CampusMap.points, "群言堂")
        assertEquals("选中态必须唯一", 1, markers.count { it.selected })
        assertEquals("群言堂", markers.first { it.selected }.point.name)
        assertTrue("选中态要更大更明显", markers.filter { it.selected }.all { it.outerRadius > 4f })

        // 没有选中时一个都不高亮（不能因为「默认第一栋」而让人以为已经选过）。
        assertTrue(
            "selectedName 为 null 时不许有标牌处于选中态",
            MapSheetGeometry.markers(viewport, CampusMap.points, null).none { it.selected },
        )
    }

    @Test
    fun `标牌位置随视角变化_换楼后目标点靠近视图中心`() {
        val base = MapViewport.prototype(354.0, 300.0)
        val target = CampusMap.points.first { it.name == "建筑学院" }
        val focused = base.focusOn(target.xPercent, target.yPercent, MapViewport.PROTOTYPE_ZOOM_MAX)
        val marker = MapSheetGeometry.markers(focused, CampusMap.points, target.name)
            .first { it.point.name == target.name }
        assertTrue("标牌必须在框内（x）", marker.x in 0f..354f)
        assertTrue("标牌必须在框内（y）", marker.y in 0f..300f)
        assertTrue(
            "换成目标楼后它应靠近框中心，实际 x=" + marker.x,
            kotlin.math.abs(marker.x - 177f) < 60f,
        )
    }

    @Test
    fun `底图dst矩形就是viewport的bitmapRect_不许另算一套`() {
        val viewport = MapViewport.prototype(354.0, 300.0).focusOn(50.0, 50.0, 1.4)
        val dst = MapSheetGeometry.bitmapDst(viewport)
        assertEquals(dst[0].toLong(), viewport.bitmapRect.left.toLong())
        assertEquals(dst[1].toLong(), viewport.bitmapRect.top.toLong())
        assertEquals(dst[2].toLong(), viewport.bitmapRect.width.toLong())
        assertEquals(dst[3].toLong(), viewport.bitmapRect.height.toLong())
    }

    @Test
    fun `气泡锚点与标牌同一点_尖端正对楼栋`() {
        val viewport = MapViewport.prototype(354.0, 300.0).focusOn(70.0, 50.0, 1.5)
        val point = CampusMap.points.first { it.name == "博学楼" }
        val anchor = MapSheetGeometry.bubbleAnchor(viewport, point)
        val marker = MapSheetGeometry.markers(viewport, CampusMap.points, point.name)
            .first { it.point.name == point.name }
        assertEquals(anchor.x, marker.x, 1e-6f)
        assertEquals(anchor.y, marker.y, 1e-6f)
    }
}
