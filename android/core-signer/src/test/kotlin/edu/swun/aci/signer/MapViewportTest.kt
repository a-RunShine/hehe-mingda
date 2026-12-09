package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.math.abs

/**
 * 视口投影模型（#129 / 评审 R2）的契约测试。
 *
 * 这张表是这一票的**判决依据**：任何屏宽、任何缩放档位下，「画在图上的像素」与
 * 「点击反算出的经纬度」必须是同一个变换的两个方向。旧实现有三套公式，只在
 * scale == 1 时偶然重合 —— 下面 [legacyPickerPercentAt] 就是那套旧公式的复刻，
 * 用来证明这个测试**能红**（否则整份文件可能只是恒真）。
 */
class MapViewportTest {

    /** 主流机型 + 极端长屏 + 横屏 + 平板：投影不能只在一种框里成立。 */
    private val screens = listOf(
        "1080x1600" to (1080.0 to 1600.0),
        "1080x2340" to (1080.0 to 2340.0),
        "1080x2400" to (1080.0 to 2400.0),
        "1440x3120" to (1440.0 to 3120.0),
        "2400x1080(横屏)" to (2400.0 to 1080.0),
        "1600x2560(平板)" to (1600.0 to 2560.0),
        "720x1280" to (720.0 to 1280.0),
    )

    private val zooms = listOf(1.0, 1.2, 1.639, 2.0, 3.0, 5.0)

    @Test
    @DisplayName("任意屏宽 × 任意缩放：视觉中心点击必须反算回 50% / 50%")
    fun centerTapAlwaysMapsToCenter() {
        for ((label, size) in screens) {
            for (zoom in zooms) {
                val viewport = MapViewport.fit(size.first, size.second, scale = zoom)
                val center = viewport.screenOf(50.0, 50.0)
                val back = viewport.percentAt(center.x, center.y)
                assertTrue(back != null, label + " @" + zoom + "：图中心落在框外")
                assertEquals(50.0, back!!.x, 1e-9, label + " @" + zoom + " 的 x")
                assertEquals(50.0, back.y, 1e-9, label + " @" + zoom + " 的 y")
            }
        }
    }

    @Test
    @DisplayName("红证明：旧版反算与底图不同源，1080×2400 / 1.8 倍时纵向偏 42.5 个百分点")
    fun legacyFormulasDisagreeOnceZoomed() {
        // 旧实现的三个公式（CampusMapPicker.kt 2026-12-02 之前）：
        //   底图：dstOffset = (origin + pan)，dstSize = draw * scale
        //   圆点：sx = (origin + f * draw) * scale + pan
        //   反算：base = (tap - pan) / scale; p = (base - origin) / draw * 100
        //
        // 参照物是**底图**：用户眼睛看到并对准的是那张位图，所以「这一点在图上是几成」
        // 只能由 dst 矩形算（见 [bitmapPercentAt]）。旧反算跟的是圆点那一套，于是
        // 只有 originY * (scale - 1) 这一项把它们分开 —— 纵向漂、横向不漂（竖屏下 originX = 0）。
        val boxW = 1080.0
        val boxH = 2400.0
        val scale = 1.8
        val drawWidth = boxW
        val drawHeight = drawWidth * CampusMap.IMAGE_HEIGHT / CampusMap.IMAGE_WIDTH
        val originY = (boxH - drawHeight) / 2.0

        // 用户在图上看到的中点 = dst 矩形中心（不是视图框中心：上下有黑边）。
        val visualCenterY = originY + drawHeight * scale / 2.0
        val seen = bitmapPercentAt(
            boxW / 2.0,
            visualCenterY,
            0.0,
            0.0,
            scale,
            originY = originY,
            drawWidth = drawWidth,
            drawHeight = drawHeight,
        )
        val legacy = legacyPickerPercentAt(
            tapX = boxW / 2.0,
            tapY = visualCenterY,
            panX = 0.0,
            panY = 0.0,
            scale = scale,
            originX = 0.0,
            originY = originY,
            drawWidth = drawWidth,
            drawHeight = drawHeight,
        )
        assertTrue(seen != null && legacy != null, "两边都该算得出值")
        assertEquals(50.0, seen!!.second, 1e-9, "参照物：看到的中点就是 50%")
        assertEquals(seen.first, legacy!!.first, 1e-9, "横向恰好对得上，所以肉眼看不出来")
        assertTrue(
            abs(legacy.second - seen.second) > 40.0,
            "旧公式纵向必须偏出 40 个百分点以上，实际 " + legacy.second,
        )
        assertEquals(7.5, legacy.second, 0.2, "偏差值与评审复算的 7.5 一致")
    }

    @Test
    @DisplayName("红证明：旧公式在 scale == 1 时是「对的」，所以单测与截图都发现不了")
    fun legacyFormulasAgreeOnlyAtScaleOne() {
        val boxW = 1080.0
        val boxH = 2400.0
        val drawWidth = boxW
        val drawHeight = drawWidth * CampusMap.IMAGE_HEIGHT / CampusMap.IMAGE_WIDTH
        val originY = (boxH - drawHeight) / 2.0
        val centerY = originY + drawHeight / 2.0
        val legacy = legacyPickerPercentAt(
            tapX = boxW / 2.0,
            tapY = centerY,
            panX = 0.0,
            panY = 0.0,
            scale = 1.0,
            originX = 0.0,
            originY = originY,
            drawWidth = drawWidth,
            drawHeight = drawHeight,
        )
        val viewport = MapViewport.fit(boxW, boxH, scale = 1.0)
        val strict = viewport.percentAt(boxW / 2.0, centerY)
        assertEquals(50.0, legacy!!.first, 1e-9)
        assertEquals(50.0, legacy.second, 1e-9)
        assertEquals(strict!!.y, legacy.second, 1e-9, "scale == 1 时旧实现与新实现完全重合")
    }

    @Test
    @DisplayName("底图 dst 矩形与楼栋标牌同源：标牌必然落在图上的对应位置")
    fun markersAgreeWithBitmapRect() {
        for ((label, size) in screens) {
            for (zoom in zooms) {
                val viewport = MapViewport.fit(size.first, size.second, scale = zoom)
                val rect = viewport.bitmapRect
                val topLeft = viewport.screenOf(0.0, 0.0)
                val bottomRight = viewport.screenOf(100.0, 100.0)
                assertEquals(rect.left, topLeft.x, 1e-9, label + " @" + zoom + " 左上 x")
                assertEquals(rect.top, topLeft.y, 1e-9, label + " @" + zoom + " 左上 y")
                assertEquals(rect.right, bottomRight.x, 1e-9, label + " @" + zoom + " 右下 x")
                assertEquals(rect.bottom, bottomRight.y, 1e-9, label + " @" + zoom + " 右下 y")

                for (point in CampusMap.points) {
                    val screen = viewport.screenOf(point.xPercent, point.yPercent)
                    // 圆点必须落在图矩形内部按比例的位置上，而不是另一个变换的结果。
                    val expectedX = rect.left + point.xPercent / 100.0 * rect.width
                    val expectedY = rect.top + point.yPercent / 100.0 * rect.height
                    assertEquals(expectedX, screen.x, 1e-9, point.name + " 的 x")
                    assertEquals(expectedY, screen.y, 1e-9, point.name + " 的 y")
                }
            }
        }
    }

    @Test
    @DisplayName("百分比 -> 屏幕 -> 百分比往返无损（22 个楼栋点 × 全部屏宽 × 全部缩放）")
    fun percentRoundTripIsLossless() {
        for ((label, size) in screens) {
            for (zoom in zooms) {
                val viewport = MapViewport.fit(size.first, size.second, scale = zoom)
                for (point in CampusMap.points) {
                    val screen = viewport.screenOf(point.xPercent, point.yPercent)
                    val back = viewport.percentAt(screen.x, screen.y)
                    assertTrue(back != null, label + " @" + zoom + " " + point.name + " 被算法判在图外")
                    assertEquals(point.xPercent, back!!.x, 1e-9, label + " @" + zoom + " " + point.name)
                    assertEquals(point.yPercent, back.y, 1e-9, label + " @" + zoom + " " + point.name)
                }
            }
        }
    }

    @Test
    @DisplayName("图外的点返回 null；图边正好 0 / 100 可点")
    fun outsideTapIsRejected() {
        val viewport = MapViewport.fit(1080.0, 1600.0, scale = 1.0)
        val rect = viewport.bitmapRect
        assertNull(viewport.percentAt(rect.left - 1.0, rect.top + 1.0), "左侧黑边不该能选点")
        assertNull(viewport.percentAt(rect.right + 1.0, rect.top + 1.0), "右侧黑边不该能选点")
        assertNull(viewport.percentAt(rect.left + 1.0, rect.top - 1.0), "上边黑边不该能选点")
        val onLeft = viewport.percentAt(rect.left, rect.top)
        assertEquals(0.0, onLeft!!.x, 1e-9)
        assertEquals(0.0, onLeft.y, 1e-9)
        val onRight = viewport.percentAt(rect.right, rect.bottom)
        assertEquals(100.0, onRight!!.x, 1e-9)
        assertEquals(100.0, onRight.y, 1e-9)
    }

    @Test
    @DisplayName("平移边界以图的实际大小为准：图比框大时图边不许进入框内")
    fun clampUsesDrawnSizeNotBoxSize() {
        val viewport = MapViewport.fit(1080.0, 2400.0, scale = 3.0)
        val farRight = viewport.panBy(100_000.0, 100_000.0)
        assertEquals(0.0, farRight.offsetX, 1e-9, "右边界：图的左边不能被拖进框内")
        assertEquals(0.0, farRight.offsetY, 1e-9, "下边界：图的上边不能被拖进框内")

        val farLeft = viewport.panBy(-100_000.0, -100_000.0)
        assertEquals(1080.0 - viewport.drawnWidth, farLeft.offsetX, 1e-9, "左边界")
        assertEquals(2400.0 - viewport.drawnHeight, farLeft.offsetY, 1e-9, "上边界")
    }

    @Test
    @DisplayName("图比框小时居中，不跟着手势跑（否则会漂出一块黑边）")
    fun smallerThanBoxIsCentered() {
        val viewport = MapViewport.fit(1080.0, 2400.0, scale = 1.0)
        assertTrue(viewport.drawnWidth <= 1080.0, "这个框里图宽度不该超过框")
        val moved = viewport.panBy(300.0, -300.0)
        assertEquals((1080.0 - viewport.drawnWidth) / 2.0, moved.offsetX, 1e-9)
        assertEquals((2400.0 - viewport.drawnHeight) / 2.0, moved.offsetY, 1e-9)
    }

    @Test
    @DisplayName("手势以质心为不动点：缩放后手指按住的图上那一点仍在原处")
    fun gestureKeepsCentroidAnchor() {
        // 必须用「两个方向都超出框」的取景：letterbox 时图比框小，夹紧强制居中，
        // 任何不动点都会被覆盖 —— 那不是 bug，是「没得平移」。
        val start = MapViewport.prototype(1080.0, 2400.0, scale = MapViewport.PROTOTYPE_ZOOM_MAX)
            .focusOn(78.0, 47.0, MapViewport.PROTOTYPE_ZOOM_MAX)
        val centroidX = 620.0
        val centroidY = 1200.0
        val before = start.percentAt(centroidX, centroidY)
        assertTrue(before != null, "测试前提：质心必须落在图上")

        val zoomed = start.transformBy(centroidX, centroidY, zoom = 1.5)
        val after = zoomed.percentAt(centroidX, centroidY)
        assertTrue(after != null, "放大后质心不该跑到图外")
        assertEquals(before!!.x, after!!.x, 1e-9, "质心的图上 x 必须不动")
        assertEquals(before.y, after.y, 1e-9, "质心的图上 y 必须不动")
        assertEquals(MapViewport.PROTOTYPE_ZOOM_MAX * 1.5, zoomed.scale, 1e-9)
    }

    @Test
    @DisplayName("旧版以「框左上角」为缩放原点时，质心会跟着漂（红证明）")
    fun legacyZoomOriginDrifts() {
        // 旧实现：scale/pan 直接乘在 origin 上，缩放原点固定为框左上角。
        val boxW = 1080.0
        val boxH = 2400.0
        val drawWidth = boxW
        val drawHeight = drawWidth * CampusMap.IMAGE_HEIGHT / CampusMap.IMAGE_WIDTH
        val originY = (boxH - drawHeight) / 2.0
        val scale = 1.8
        val centroidX = 620.0
        val centroidY = 1500.0
        val legacy = legacyPickerPercentAt(
            tapX = centroidX,
            tapY = centroidY,
            panX = 0.0,
            panY = 0.0,
            scale = scale,
            originX = 0.0,
            originY = originY,
            drawWidth = drawWidth,
            drawHeight = drawHeight,
        )
        val correct = MapViewport.fit(boxW, boxH, scale = scale).percentAt(centroidX, centroidY)
        assertTrue(legacy != null && correct != null)
        assertTrue(
            abs(legacy!!.second - correct!!.y) > 1.0,
            "旧公式在同一个屏幕上算出的 y 与正确值必须差出 1 个百分点以上",
        )
    }

    @Test
    @DisplayName("focusOn 把指定楼栋摆到视图中心，且夹紧后不越界")
    fun focusPutsBuildingInCenter() {
        // 原型取景（世界图 ≈ 4.52 倍框宽）下两个方向都真的有可平移的余量；
        // 用 letterbox 取景做这条会有一半方向「本来就装得下」，测不出东西。
        val boxW = 354.0
        val boxH = 300.0
        val viewport = MapViewport.prototype(boxW, boxH, scale = MapViewport.PROTOTYPE_ZOOM_MAX)
        assertTrue(viewport.drawnWidth > boxW && viewport.drawnHeight > boxH, "前提：两个方向都超出框")

        for (name in listOf("博学楼", "群言堂", "智远楼")) {
            val target = CampusMap.points.first { it.name == name }
            val focused = viewport.focusOn(target.xPercent, target.yPercent, scale = viewport.scale)
            val screen = focused.screenOf(target.xPercent, target.yPercent)
            assertEquals(boxW / 2.0, screen.x, 1e-6, name + " 的 x 必须在框中心")
            assertEquals(boxH / 2.0, screen.y, 1e-6, name + " 的 y 必须在框中心")
        }

        // 角落的楼被夹紧后不会把图边拖进框内（露黑边就是「点到了图外」）。
        val corner = CampusMap.points.first { it.name == "建筑学院" }
        val clamped = viewport.focusOn(corner.xPercent, corner.yPercent, scale = viewport.scale)
        assertTrue(clamped.offsetX <= 1e-9 && clamped.offsetY <= 1e-9, "夹紧后偏移必须 <= 0")
        assertTrue(clamped.offsetX >= boxW - clamped.drawnWidth - 1e-9, "夹紧后图的右边不许离框")
        assertTrue(clamped.offsetY >= boxH - clamped.drawnHeight - 1e-9, "夹紧后图的下边不许离框")
    }

    @Test
    @DisplayName("lerp 两端就是两个端点，且中途每一帧都夹紧在图内")
    fun lerpEndpointsAndMonotonicClamp() {
        val from = MapViewport.prototype(1080.0, 2400.0, scale = MapViewport.PROTOTYPE_ZOOM_MIN)
            .focusOn(74.0, 47.0, MapViewport.PROTOTYPE_ZOOM_MIN)
        val to = MapViewport.prototype(1080.0, 2400.0, scale = MapViewport.PROTOTYPE_ZOOM_MAX)
            .focusOn(20.0, 40.0, MapViewport.PROTOTYPE_ZOOM_MAX)
        assertEquals(from.scale, from.lerp(to, 0.0).scale, 1e-12)
        assertEquals(from.offsetX, from.lerp(to, 0.0).offsetX, 1e-12)
        assertEquals(to.scale, from.lerp(to, 1.0).scale, 1e-12)
        assertEquals(to.offsetX, from.lerp(to, 1.0).offsetX, 1e-12)
        for (step in 0..10) {
            val frame = from.lerp(to, step / 10.0)
            assertTrue(frame.offsetX <= 1e-9 && frame.offsetY <= 1e-9, "第 " + step + " 帧偏移越界")
            assertTrue(frame.offsetX >= 1080.0 - frame.drawnWidth - 1e-9, "第 " + step + " 帧右边露白")
            assertTrue(frame.offsetY >= 2400.0 - frame.drawnHeight - 1e-9, "第 " + step + " 帧下边露白")
        }
    }

    @Test
    @DisplayName("fit / cover / prototype 三种取景各自满足它该满足的性质")
    fun framingModels() {
        val boxW = 354.0
        val boxH = 300.0

        val fit = MapViewport.fit(boxW, boxH)
        assertTrue(fit.drawnWidth <= boxW + 1e-9, "fit 必须整张图装得下")
        assertTrue(fit.drawnHeight <= boxH + 1e-9, "fit 必须整张图装得下")
        // fit 至少一边贴边，否则说明比例算错了。
        assertTrue(
            abs(fit.drawnWidth - boxW) < 1e-9 || abs(fit.drawnHeight - boxH) < 1e-9,
            "fit 必须至少一边贴边",
        )

        val cover = MapViewport.cover(boxW, boxH)
        assertTrue(cover.drawnWidth >= boxW - 1e-9, "cover 不许留黑边（宽）")
        assertTrue(cover.drawnHeight >= boxH - 1e-9, "cover 不许留黑边（高）")

        val prototype = MapViewport.prototype(boxW, boxH)
        assertEquals(
            boxW * MapViewport.WORLD_PER_BOX * MapViewport.PROTOTYPE_ZOOM_MIN,
            prototype.drawnWidth,
            1e-9,
            "原型取景在最低档位下的世界宽度",
        )
        assertEquals(4.5197, MapViewport.WORLD_PER_BOX, 0.001, "1600 / 354 的倍数")
        assertEquals(1.098, MapViewport.PROTOTYPE_ZOOM_MIN, 0.0)
        assertEquals(1.639, MapViewport.PROTOTYPE_ZOOM_MAX, 0.0)
    }

    @Test
    @DisplayName("withScale 保持视图中心对应的图上点不动")
    fun withScaleKeepsCenter() {
        val start = MapViewport.fit(1080.0, 2400.0, scale = 1.5).focusOn(60.0, 50.0, 1.5)
        val center = start.centerPercent()
        val zoomed = start.withScale(4.0)
        val after = zoomed.centerPercent()
        assertEquals(center.x, after.x, 1e-6)
        assertEquals(center.y, after.y, 1e-6)
        assertEquals(4.0, zoomed.scale, 1e-12)
    }

    @Test
    @DisplayName("零尺寸框不崩：没有可画的图时不产出坐标")
    fun degenerateBoxIsSafe() {
        val empty = MapViewport.fit(0.0, 0.0, scale = 1.0)
        assertNull(empty.percentAt(0.0, 0.0), "空框不能选点")
        assertEquals(0.0, empty.drawnWidth, 0.0)
    }

    companion object {

        /**
         * 旧版**底图**的落点公式：dst = (origin + pan)，大小 draw * scale。
         *
         * 这是「用户看到的像素」，也是判断旧反算错没错的唯一参照物 —— 不能拿旧反算
         * 自己当参照物（那样等于自证自己）。
         */
        fun bitmapPercentAt(
            tapX: Double,
            tapY: Double,
            panX: Double,
            panY: Double,
            scale: Double,
            originX: Double = 0.0,
            originY: Double = 0.0,
            drawWidth: Double,
            drawHeight: Double,
        ): Pair<Double, Double>? {
            val dw = drawWidth * scale
            val dh = drawHeight * scale
            if (dw <= 0.0 || dh <= 0.0) return null
            val px = (tapX - (originX + panX)) / dw * 100.0
            val py = (tapY - (originY + panY)) / dh * 100.0
            if (px < 0.0 || px > 100.0 || py < 0.0 || py > 100.0) return null
            return px to py
        }

        /**
         * 旧版 `CampusMapPickerDialog.percentAt` 的逐行复刻（含它用的 origin / draw 口径）。
         *
         * 保留在测试里是为了给 [MapViewport] 一个**独立的对照物**：如果哪天有人把
         * MapViewport 改回「origin * scale」那套，这两条红证明会立刻变绿 —— 那就说明
         * 对照物被同化成了被测对象，本身也失去意义。所以这条注释也是契约的一部分。
         */
        fun legacyPickerPercentAt(
            tapX: Double,
            tapY: Double,
            panX: Double,
            panY: Double,
            scale: Double,
            originX: Double,
            originY: Double,
            drawWidth: Double,
            drawHeight: Double,
        ): Pair<Double, Double>? {
            if (drawWidth <= 0.0 || drawHeight <= 0.0 || scale <= 0.0) return null
            val baseX = (tapX - panX) / scale
            val baseY = (tapY - panY) / scale
            val px = (baseX - originX) / drawWidth * 100.0
            val py = (baseY - originY) / drawHeight * 100.0
            if (px < 0.0 || px > 100.0 || py < 0.0 || py > 100.0) return null
            return px to py
        }
    }
}
