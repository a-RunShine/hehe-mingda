package edu.swun.aci.signer

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** WGS-84：GPS 与教务服务端采信的那一套坐标。 */
data class Wgs84Point(val latitude: Double, val longitude: Double)

/** GCJ-02：国内地图底图（高德/腾讯）使用的火星坐标。 */
data class Gcj02Point(val latitude: Double, val longitude: Double)

/** GCJ-02 <-> WGS-84 坐标纠偏（常数取自 `prototype-0.1.0` 标签里的 index.html）。 */
object CoordTransform {

    /** 克拉索夫斯基椭球长半轴（米）。 */
    const val A: Double = 6378245.0

    /** 第一偏心率平方。 */
    const val EE: Double = 0.00669342162296594323

    /** 地球平均半径（米），只用于 [offsetMeters]。 */
    const val EARTH_RADIUS_METERS: Double = 6_371_000.0

    private const val PI = Math.PI

    /** GCJ-02 -> WGS-84（地图选点保存前调用）。 */
    fun gcjToWgs(latitude: Double, longitude: Double): Wgs84Point {
        if (outOfChina(latitude, longitude)) return Wgs84Point(latitude, longitude)
        val (dLat, dLng) = delta(latitude, longitude)
        return Wgs84Point(latitude - dLat, longitude - dLng)
    }

    /**
     * WGS-84 -> GCJ-02（一次近似，与原型 `index.html` 逐位一致）。
     *
     * 注意它**不是** [gcjToWgs] 的精确逆：把 `gcjToWgs` 的结果再喂回来，会残留
     * 约 1e-6 度（≈0.5 m）的误差 —— 这是火星坐标正反变换的固有性质，不是实现 bug。
     * 契约测试要的是「与原型逐位相同」，所以这里保持一次近似；
     * 需要精确逆（把已存坐标画回图上、闭环校验）请用 [gcjOf]。
     */
    fun wgsToGcj(latitude: Double, longitude: Double): Gcj02Point {
        if (outOfChina(latitude, longitude)) return Gcj02Point(latitude, longitude)
        val (dLat, dLng) = delta(latitude, longitude)
        return Gcj02Point(latitude + dLat, longitude + dLng)
    }

    /**
     * WGS-84 -> GCJ-02 的**精确逆**（迭代收敛，残差 < 1e-12 度）。
     *
     * 用途只有一个：把已保存的 WGS-84 教室坐标画回 GCJ-02 底图上。用一次近似的
     * [wgsToGcj] 画回去，图上会差半米 —— 在放大后的地图上是肉眼可见的一两个像素，
     * 也是「闭环契约测试」会立刻抓到的那种误差。
     *
     * 迭代格式就是不动点：`p <- p + (wgs - gcjToWgs(p))`。3~4 次即收敛到双精度极限。
     */
    fun gcjOf(latitude: Double, longitude: Double, iterations: Int = 4): Gcj02Point {
        if (outOfChina(latitude, longitude)) return Gcj02Point(latitude, longitude)
        var lat = wgsToGcj(latitude, longitude).latitude
        var lng = wgsToGcj(latitude, longitude).longitude
        repeat(iterations.coerceAtLeast(1)) {
            val back = gcjToWgs(lat, lng)
            lat += latitude - back.latitude
            lng += longitude - back.longitude
        }
        return Gcj02Point(lat, lng)
    }

    /** 球面距离（米）。`min(1.0, ...)` 防浮点误差导致 `asin` 产生 NaN。 */
    fun offsetMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val toRad = PI / 180
        val dLat = (lat2 - lat1) * toRad
        val dLng = (lng2 - lng1) * toRad
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(lat1 * toRad) * cos(lat2 * toRad) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * EARTH_RADIUS_METERS * Math.asin(minOf(1.0, sqrt(a)))
    }

    /** 境外坐标不做纠偏（境外没有火星偏移，强行纠偏会引入几百米误差）。 */
    fun outOfChina(latitude: Double, longitude: Double): Boolean =
        longitude < 72.004 || longitude > 137.8347 || latitude < 0.8293 || latitude > 55.8271

    private fun delta(latitude: Double, longitude: Double): Pair<Double, Double> {
        val x = longitude - 105
        val y = latitude - 35
        var dLat = transformLat(x, y)
        var dLng = transformLng(x, y)
        val radLat = latitude / 180 * PI
        var magic = sin(radLat)
        magic = 1 - EE * magic * magic
        val sqrtMagic = sqrt(magic)
        dLat = (dLat * 180) / ((A * (1 - EE)) / (magic * sqrtMagic) * PI)
        dLng = (dLng * 180) / (A / sqrtMagic * cos(radLat) * PI)
        return dLat to dLng
    }

    private fun transformLat(x: Double, y: Double): Double {
        var ret = -100 + 2 * x + 3 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
        ret += (20 * sin(6 * x * PI) + 20 * sin(2 * x * PI)) * 2 / 3
        ret += (20 * sin(y * PI) + 40 * sin(y / 3 * PI)) * 2 / 3
        ret += (160 * sin(y / 12 * PI) + 320 * sin(y * PI / 30)) * 2 / 3
        return ret
    }

    private fun transformLng(x: Double, y: Double): Double {
        var ret = 300 + x + 2 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
        ret += (20 * sin(6 * x * PI) + 20 * sin(2 * x * PI)) * 2 / 3
        ret += (20 * sin(x * PI) + 40 * sin(x / 3 * PI)) * 2 / 3
        ret += (150 * sin(x / 12 * PI) + 300 * sin(x / 30 * PI)) * 2 / 3
        return ret
    }
}
