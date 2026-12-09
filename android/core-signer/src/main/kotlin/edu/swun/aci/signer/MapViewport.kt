package edu.swun.aci.signer

import kotlin.math.abs

/** 屏幕坐标（像素，原点在视图左上角）。 */
data class ViewportPoint(val x: Double, val y: Double)

/** 图上百分比坐标（0..100）。 */
data class MapPercent(val x: Double, val y: Double)

/** 像素矩形。 */
data class ViewportRect(val left: Double, val top: Double, val width: Double, val height: Double) {
    val right: Double get() = left + width
    val bottom: Double get() = top + height
}

/**
 * 校园地图的**唯一**视口投影模型。
 *
 * 为什么要有它（#129 / 评审 R2）：旧版 `CampusMapPickerDialog` 里同一张图有三套公式 ——
 * 底图按「未缩放原点 + pan、大小 draw*scale」画，楼栋圆点按「origin*scale + pan」画，
 * 点击反算跟的是圆点那一套。三者在 scale == 1 时恰好重合，于是一缩放就分离，1080×2400
 * 屏在 1.8 倍时视觉中心点击会反算出 (50, 7.5)，偏 42.5 个百分点（≈445 m）。
 *
 * 这里只留一个变换：
 * ```
 * screen = offset + (percent / 100) * contentSize * scale
 * ```
 * 底图 dst 矩形、22 个楼栋标牌、选中气泡、边界裁剪、点击反算**全部**由它派生，
 * 于是「画在哪里」与「算出来是哪里」在结构上不可能不一致。
 *
 * 纯 Kotlin、零 Android 依赖：坐标正确性要能在 JVM 单测里逐屏宽逐缩放档位钉死，
 * 而不是靠截图眼看。
 *
 * 关于 [contentWidth] / [contentHeight]：它是 scale == 1 时整张图在屏幕上的像素尺寸。
 * 取值方式不同只影响「看多大范围」，不影响像素与经纬度的一致性 —— 一致性由
 * [screenOf] / [percentAt] 互为逆变换保证。
 */
data class MapViewport(
    /** 视图框宽（像素）。 */
    val boxWidth: Double,
    /** 视图框高（像素）。 */
    val boxHeight: Double,
    /** scale == 1 时整张图在屏幕上的宽（像素）。 */
    val contentWidth: Double,
    /** scale == 1 时整张图在屏幕上的高（像素）。 */
    val contentHeight: Double,
    /** 缩放倍数。 */
    val scale: Double,
    /** 图左上角在视图框里的 x（像素，未夹紧）。 */
    val offsetX: Double,
    /** 图左上角在视图框里的 y（像素，未夹紧）。 */
    val offsetY: Double,
) {

    /** 当前 scale 下整张图在屏幕上的宽（像素）。 */
    val drawnWidth: Double get() = contentWidth * scale

    /** 当前 scale 下整张图在屏幕上的高（像素）。 */
    val drawnHeight: Double get() = contentHeight * scale

    /** 底图要画在屏幕的哪个矩形里（`drawImage` 的 dstOffset / dstSize 唯一来源）。 */
    val bitmapRect: ViewportRect get() = ViewportRect(offsetX, offsetY, drawnWidth, drawnHeight)

    /** 图上一个百分比点画在屏幕哪里（楼栋标牌、选中气泡、网格都用它）。 */
    fun screenOf(xPercent: Double, yPercent: Double): ViewportPoint = ViewportPoint(
        x = offsetX + xPercent / 100.0 * drawnWidth,
        y = offsetY + yPercent / 100.0 * drawnHeight,
    )

    /**
     * 屏幕一点反算回图上百分比（点击选点用它）；落在图外返回 null。
     *
     * 与 [screenOf] 严格互逆：`percentAt(screenOf(p)) == p`。单测逐屏宽、逐缩放档位钉住。
     */
    fun percentAt(x: Double, y: Double): MapPercent? {
        if (drawnWidth <= 0.0 || drawnHeight <= 0.0) return null
        val px = (x - offsetX) / drawnWidth * 100.0
        val py = (y - offsetY) / drawnHeight * 100.0
        if (px < 0.0 || px > 100.0 || py < 0.0 || py > 100.0) return null
        return MapPercent(px, py)
    }

    /** 视图框中心对应的图上百分比（没有选中时气泡不画，仅用于定位兜底）。 */
    fun centerPercent(): MapPercent = percentAt(boxWidth / 2.0, boxHeight / 2.0)
        ?: MapPercent(50.0, 50.0)

    /**
     * 把图上某个百分比点摆到视图中心，并夹紧到图的边界内（切楼动画的终点）。
     *
     * 夹紧规则与原型 `mapTransform` 同口径：图比框大时不允许把图边拖进框内（露黑边），
     * 图比框小时居中显示（两侧留等宽的黑边）。旧版 `clampPan` 用 `boxWidth` 而不是
     * `drawWidth` 算边界，平移范围与图的实际大小对不上 —— 这里以 [drawnWidth] 为准。
     */
    fun focusOn(xPercent: Double, yPercent: Double, scale: Double = this.scale): MapViewport {
        val safeScale = if (scale > 0.0) scale else this.scale
        val dw = contentWidth * safeScale
        val dh = contentHeight * safeScale
        return copy(
            scale = safeScale,
            offsetX = boxWidth / 2.0 - xPercent / 100.0 * dw,
            offsetY = boxHeight / 2.0 - yPercent / 100.0 * dh,
        ).clamped()
    }

    /**
     * 缩放 + 平移手势：以 [centroidX] / [centroidY] 为不动点缩放，再叠加手势位移，最后夹紧。
     *
     * 「不动点」是修 R2 的关键：旧版用「框左上角」当缩放原点，而手势语义是按质心缩放，
     * 于是手指下的那一点会跑掉。这里先反算出质心对应图上百分比，再按新 scale 把它摆回
     * 质心，数学上保证手指按住的位置不动。
     *
     * @param zoom 相对当前 scale 的倍数（>0）
     * @param panDX / [panDY] 手势平移量（像素）
     */
    fun transformBy(
        centroidX: Double,
        centroidY: Double,
        zoom: Double,
        panDX: Double = 0.0,
        panDY: Double = 0.0,
    ): MapViewport {
        if (zoom <= 0.0) return this
        val nextScale = scale * zoom
        if (nextScale <= 0.0) return this
        val dw = contentWidth * nextScale
        val dh = contentHeight * nextScale
        val anchor = percentAt(centroidX, centroidY) ?: centerPercent()
        return copy(
            scale = nextScale,
            offsetX = centroidX - anchor.x / 100.0 * dw + panDX,
            offsetY = centroidY - anchor.y / 100.0 * dh + panDY,
        ).clamped()
    }

    /** 只换缩放，保持当前视图中心对应的图上点不动。 */
    fun withScale(scale: Double): MapViewport {
        if (scale <= 0.0) return this
        val center = centerPercent()
        return copy(scale = scale).focusOn(center.x, center.y, scale)
    }

    /** 平移（像素），随后夹紧。 */
    fun panBy(dx: Double, dy: Double): MapViewport =
        copy(offsetX = offsetX + dx, offsetY = offsetY + dy).clamped()

    /** 按边界夹紧：图比框大 -> 图边不许进入框内；图比框小 -> 居中。 */
    fun clamped(): MapViewport {
        val x = if (drawnWidth <= boxWidth) {
            (boxWidth - drawnWidth) / 2.0
        } else {
            offsetX.coerceIn(boxWidth - drawnWidth, 0.0)
        }
        val y = if (drawnHeight <= boxHeight) {
            (boxHeight - drawnHeight) / 2.0
        } else {
            offsetY.coerceIn(boxHeight - drawnHeight, 0.0)
        }
        return copy(offsetX = x, offsetY = y)
    }

    /** 两个视口之间线性插值（切楼动画逐帧用；两端必须同框同 content）。 */
    fun lerp(other: MapViewport, fraction: Double): MapViewport {
        val k = fraction.coerceIn(0.0, 1.0)
        return copy(
            scale = scale + (other.scale - scale) * k,
            offsetX = offsetX + (other.offsetX - offsetX) * k,
            offsetY = offsetY + (other.offsetY - offsetY) * k,
        )
    }

    companion object {

        /** 原型 `.mworld` 的固定世界宽度（px）：`prototype-0.1.0` 标签里的 index.html。 */
        const val PROTOTYPE_WORLD_WIDTH: Double = 1600.0

        /** 原型 `.mapbox` 的实测宽度（px）。 */
        const val PROTOTYPE_BOX_WIDTH: Double = 354.0

        /** 原型里「一张 1600 宽的世界图铺在 354 宽的框里」的倍数，≈4.52。 */
        val WORLD_PER_BOX: Double get() = PROTOTYPE_WORLD_WIDTH / PROTOTYPE_BOX_WIDTH

        /** 原型的最小 / 最大缩放档位（用户实测调出来的，见 index.html MAP_ZOOM）。 */
        const val PROTOTYPE_ZOOM_MIN: Double = 1.098
        const val PROTOTYPE_ZOOM_MAX: Double = 1.639

        /** 图完整装进框（letterbox），scale == 1 时整张图可见。 */
        fun fit(
            boxWidth: Double,
            boxHeight: Double,
            imageWidth: Int = CampusMap.IMAGE_WIDTH,
            imageHeight: Int = CampusMap.IMAGE_HEIGHT,
            scale: Double = 1.0,
        ): MapViewport = fromContent(
            boxWidth = boxWidth,
            boxHeight = boxHeight,
            contentWidth = fitContentWidth(boxWidth, boxHeight, imageWidth, imageHeight),
            contentHeight = fitContentWidth(boxWidth, boxHeight, imageWidth, imageHeight) *
                imageHeight.toDouble() / imageWidth.toDouble(),
            scale = scale,
        )

        /** 图铺满框（cover），scale == 1 时看不到黑边。 */
        fun cover(
            boxWidth: Double,
            boxHeight: Double,
            imageWidth: Int = CampusMap.IMAGE_WIDTH,
            imageHeight: Int = CampusMap.IMAGE_HEIGHT,
            scale: Double = 1.0,
        ): MapViewport {
            val byWidth = boxWidth / imageWidth.toDouble() * imageHeight.toDouble()
            val contentWidth = if (byWidth >= boxHeight) {
                boxWidth
            } else {
                boxHeight / imageHeight.toDouble() * imageWidth.toDouble()
            }
            return fromContent(
                boxWidth = boxWidth,
                boxHeight = boxHeight,
                contentWidth = contentWidth,
                contentHeight = contentWidth * imageHeight.toDouble() / imageWidth.toDouble(),
                scale = scale,
            )
        }

        /**
         * 原型取景：世界图宽度 = 框宽 × [WORLD_PER_BOX]，于是 1.098 / 1.639 两档
         * 看到的范围与 `prototype-0.1.0` 标签里的 index.html 的地图抽屉一致。
         */
        fun prototype(
            boxWidth: Double,
            boxHeight: Double,
            imageWidth: Int = CampusMap.IMAGE_WIDTH,
            imageHeight: Int = CampusMap.IMAGE_HEIGHT,
            scale: Double = PROTOTYPE_ZOOM_MIN,
        ): MapViewport = fromContent(
            boxWidth = boxWidth,
            boxHeight = boxHeight,
            contentWidth = boxWidth * WORLD_PER_BOX,
            contentHeight = boxWidth * WORLD_PER_BOX * imageHeight.toDouble() / imageWidth.toDouble(),
            scale = scale,
        )

        /** 以「图左上角在框中心」为初值构造并夹紧（scale == 1 时即居中）。 */
        fun fromContent(
            boxWidth: Double,
            boxHeight: Double,
            contentWidth: Double,
            contentHeight: Double,
            scale: Double,
        ): MapViewport = MapViewport(
            boxWidth = boxWidth,
            boxHeight = boxHeight,
            contentWidth = contentWidth,
            contentHeight = contentHeight,
            scale = scale,
            offsetX = (boxWidth - contentWidth * scale) / 2.0,
            offsetY = (boxHeight - contentHeight * scale) / 2.0,
        ).clamped()

        /** 图按宽高比完整装进框时的宽（像素）。 */
        fun fitContentWidth(
            boxWidth: Double,
            boxHeight: Double,
            imageWidth: Int,
            imageHeight: Int,
        ): Double {
            if (boxWidth <= 0.0 || boxHeight <= 0.0) return 0.0
            val imageAspect = imageWidth.toDouble() / imageHeight.toDouble()
            val boxAspect = boxWidth / boxHeight
            return if (imageAspect > boxAspect) boxWidth else boxHeight * imageAspect
        }
    }
}
