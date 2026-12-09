package edu.swun.aci.campus.fence

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 一个 **GCJ-02** 坐标点（高德 / 腾讯底图使用的火星坐标）。
 *
 * 晚打卡链路只认这一种基准：页面提交明文里的 `type` 是 `"gcj02"`，课堂签到提交的是
 * 原始 WGS-84（两套坐标不能混）。本类型刻意不叫 `SignCoordinates`，避免有人把
 * 课堂链路那个 WGS-84 点顺手传进来。
 */
data class GcjPoint(val latitude: Double, val longitude: Double)

/** 一个 **WGS-84** 坐标点（`CampusMap` 底图与设备定位 API 的原始基准）。 */
data class Wgs84Point(val latitude: Double, val longitude: Double)

/** 围栏判断结论。 */
sealed class FenceVerdict {
    data object Inside : FenceVerdict()
    data object Outside : FenceVerdict()
}

/**
 * 校园电子围栏（纯几何，无 Android 依赖）。
 *
 * ## 边界从哪来
 *
 * `CampusMap.points` 的 22 个标注点是 `buildings.js` 的 WGS-84 原始点。先按
 * [GcjTransform] 把它们转到 `gcj02`，再取凸包、以质心为原点外扩 120 米，得到
 * [POLYGON]。这样围栏覆盖整个校区，又不把校园外的街区圈进来；它只用于本地
 * 「提交点必须在校内」的前置判断，**不声称服务端也按同一个多边形校验**。
 *
 * ## 为什么围栏要独立于 `:core-signer`
 *
 * 晚打卡不复用课堂的 `BuildingRegistry` / `CampusMap`：那是 15 个教学楼的 WGS-84
 * 提交点，和校园围栏是两件事。跨模块 import 由
 * `tests/test_android_module_boundaries.py` 与
 * `tests/test_clockin_coordinate_boundary.py` 守门。
 */
object CampusFence {

    /** 提交坐标基准。改这个值会让 Android 侧的 `type` 夹具与围栏夹具同时报红。 */
    const val DATUM: String = "gcj02"

    /** 第一次打开晚打卡时使用的安全中心点（22 个标注点的质心，远离围栏边缘）。 */
    val SAFE_CENTER: GcjPoint = GcjPoint(30.563419, 103.971208)

    /** 安全中心点在界面上的名字。 */
    const val DEFAULT_POINT_NAME: String = "校园安全中心点"

    /**
     * 校园围栏多边形（`gcj02`，顺时针 / 逆时针均可，[contains] 用射线法）。
     *
     * 生成口径见类注释；坐标保留 6 位小数（约 0.1 米），足够围栏判断。
     */
    val POLYGON: List<GcjPoint> = listOf(
        GcjPoint(30.561168, 103.974481),
        GcjPoint(30.563838, 103.963526),
        GcjPoint(30.564354, 103.964166),
        GcjPoint(30.566033, 103.967451),
        GcjPoint(30.566893, 103.970559),
        GcjPoint(30.566726, 103.972023),
        GcjPoint(30.563575, 103.977089),
        GcjPoint(30.562840, 103.976518),
        GcjPoint(30.561472, 103.974940),
    )

    /** 判断一个 `gcj02` 点是否落在校园围栏内。 */
    fun contains(point: GcjPoint): Boolean {
        if (!point.latitude.isFinite() || !point.longitude.isFinite()) return false
        var inside = false
        var j = POLYGON.lastIndex
        for (i in POLYGON.indices) {
            val a = POLYGON[i]
            val b = POLYGON[j]
            val crosses = (a.latitude > point.latitude) != (b.latitude > point.latitude)
            if (crosses) {
                val x = (b.longitude - a.longitude) *
                    (point.latitude - a.latitude) / (b.latitude - a.latitude) + a.longitude
                if (point.longitude < x) inside = !inside
            }
            j = i
        }
        return inside
    }

    /** 围栏判断的显式结论（不返回裸 Boolean，避免调用方把「没算」当成「在内」）。 */
    fun validate(point: GcjPoint): FenceVerdict =
        if (contains(point)) FenceVerdict.Inside else FenceVerdict.Outside

    /** 地图选点（WGS-84）转成提交用的 `gcj02` 点；转换只发生在围栏模块内部。 */
    fun fromMapPoint(point: Wgs84Point): GcjPoint =
        GcjTransform.wgsToGcj(point.latitude, point.longitude)

    /** 把已保存的 `gcj02` 点画回 `gcj02` 底图（地图本身就是 GCJ-02）。 */
    fun fromGcj(point: GcjPoint): GcjPoint = point

    /** 把 `gcj02` 点反算成 WGS-84（仅用于把围栏与已选点画回 WGS-84 底图）。 */
    fun toMapPoint(point: GcjPoint): Wgs84Point =
        GcjTransform.gcjToWgs(point.latitude, point.longitude)

    /** 球面距离（米），用于「这一点离默认点多远」这类纯展示。 */
    fun distanceMeters(a: GcjPoint, b: GcjPoint): Double {
        val toRad = Math.PI / 180
        val dLat = (b.latitude - a.latitude) * toRad
        val dLng = (b.longitude - a.longitude) * toRad
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(a.latitude * toRad) * cos(b.latitude * toRad) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * EARTH_RADIUS_METERS * asin(minOf(1.0, sqrt(abs(h))))
    }

    private const val EARTH_RADIUS_METERS = 6_371_000.0
}

/**
 * WGS-84 ↔ GCJ-02 的最小实现（常数与公式与原型 `index.html` 一致）。
 *
 * 为什么不直接 import `:core-signer` 的 `CoordTransform`：新模块只允许依赖会话包与
 * 显式白名单（时钟 / 睡眠 / 日志 / 随机 / 教学周），`CoordTransform` 不在白名单里。
 * 这段数学只服务围栏，且由 `CampusFenceTest` 的往返与已知点夹具钉住。
 */
internal object GcjTransform {

    private const val A: Double = 6378245.0
    private const val EE: Double = 0.00669342162296594323
    private const val PI: Double = Math.PI

    fun wgsToGcj(latitude: Double, longitude: Double): GcjPoint {
        if (outOfChina(latitude, longitude)) return GcjPoint(latitude, longitude)
        val (dLat, dLng) = delta(latitude, longitude)
        return GcjPoint(latitude + dLat, longitude + dLng)
    }

    fun gcjToWgs(latitude: Double, longitude: Double): Wgs84Point {
        if (outOfChina(latitude, longitude)) return Wgs84Point(latitude, longitude)
        val (dLat, dLng) = delta(latitude, longitude)
        return Wgs84Point(latitude - dLat, longitude - dLng)
    }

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

    private fun outOfChina(latitude: Double, longitude: Double): Boolean =
        longitude < 72.004 || longitude > 137.8347 || latitude < 0.8293 || latitude > 55.8271
}
