package edu.swun.aci.signer

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 校园地图上的一个标注点（`docs/shared-assets/buildings.js` 原样搬来）。
 *
 * [xPercent] / [yPercent] 是在共享底图 `campus-map.jpg`（1600×1223，已裁黑边）里的百分比，
 * [latitude] / [longitude] 是标注时的原始经纬度。两者是同一张图上的同一批点，
 * 所以才敢用它们反过来推算「用户点的这一点是哪里」。
 *
 * **两条链路共用同一基准面（#183 / #188）：** 这些数字就是教务接受的 WGS-84，
 * 内置楼栋（`BuildingRegistry`）与手动选点（[CampusMap.coordsAt] / [CampusMap.coordsOf]）
 * 都**原样提交**，不再做 GCJ-02 → WGS-84 纠偏。依据是 2026-12-04 明德楼 M-222
 * 与慧智楼 H-302 的实签（`docs/investigation/m222-not-in-scope-2026-12-04.md`）。
 * [CoordTransform] 不再出现在提交链路上，只用于识别旧版本落盘时多纠偏一次的手动选点。
 *
 * 必须 public：`CampusMap.points` 会交给 :app 的选点页遍历画楼栋标签，跨模块拿不到 internal。
 */
data class CampusMapPoint(
    val name: String,
    val xPercent: Double,
    val yPercent: Double,
    val latitude: Double,
    val longitude: Double,
)

/**
 * 像素百分比 -> **地图原始经纬度**的仿射投影（两条链路共用这一套基准）。
 *
 * 为什么不写死一个比例尺：航拍图不是正射投影，东西向与南北向比例、旋转角度都不同。
 * 22 个标注点正好能解出唯一的仿射变换（6 个未知量）。
 *
 * **这条残差（0.01 m）只说明「22 个标注点与这个线性模型自洽」，不代表坐标精确到厘米。**
 * 模型输入是航拍图上量出来的百分比，标注点本身是地图标注产物 —— 它的绝对
 * 位置精度取决于标注手法，与这个数字无关。把它读成「1 cm 精度」是过度解读。
 *
 * 公式：
 * ```
 * 经度 = lonX * x + lonY * y + lon0
 * 纬度 = latX * x + latY * y + lat0
 * ```
 *
 * 必须 public：:app 的选点页要把已保存的坐标画回图上（[percentOf]），跨模块拿不到 internal。
 */
data class CampusMapProjection(
    val lonX: Double,
    val lonY: Double,
    val lon0: Double,
    val latX: Double,
    val latY: Double,
    val lat0: Double,
) {

    /** 图上一点（百分比）对应的坐标。 */
    fun at(xPercent: Double, yPercent: Double): SignCoordinates = SignCoordinates(
        latitude = latX * xPercent + latY * yPercent + lat0,
        longitude = lonX * xPercent + lonY * yPercent + lon0,
    )

    /** 已知坐标在图上落在哪（用于把已保存的教室点画回图上）；行列式退化时返回 null。 */
    fun percentOf(latitude: Double, longitude: Double): Pair<Double, Double>? {
        val det = lonX * latY - latX * lonY
        if (abs(det) < 1e-18) return null
        val dLon = longitude - lon0
        val dLat = latitude - lat0
        val x = (dLon * latY - dLat * lonY) / det
        val y = (lonX * dLat - latX * dLon) / det
        return x to y
    }
}

/**
 * 校园地图的点位表与投影。
 *
 * 用途只有一个：用户在图上点一下，把「那一点」换算成**能提交给教务的 WGS-84 坐标**，
 * 并顺手告诉他点在哪栋楼旁边（点歪了好当场改）。**不参与签到决策** ——
 * 签到用什么点，仍然只看用户确认过的教室表（[RoomRegistry]）。
 *
 * ## 基准面（坐标 datum）闭环 —— #129 / #183 / #188
 *
 * 三层数据各是什么基准，是本类唯一需要读懂的事。[points] 的数字在两条链路上读法一致：
 * 都是教务接受的 WGS-84，原样提交。
 *
 * | 层 | 基准 | 证据 |
 * |---|---|---|
 * | `campus-map.jpg` 与 [points] 的经纬度 | **WGS-84，原样提交** | 2026-12-04 明德楼 M-222 提交旧纠偏点被 `NOT_IN_SCOPE` 拒，改用地图原始点 / 用户实签点；同日 14:00 慧智楼 H-302 用原始点签到成功。见 `docs/investigation/m222-not-in-scope-2026-12-04.md` |
 * | 教务 `signin/sign` 的 `latitude`/`longitude` | **WGS-84** | 教务前端用 `navigator.geolocation.watchPosition` 原样上报（Geolocation API 只产出 WGS-84）；`docs/investigation` 的 BS-355 / BW_BX 两次实签用的 WGS-84 片区点都返回 `code=200` |
 * | `config/sign_config.json` 的 4 个片区点 | **字面量，不要再纠偏** | 只有 `BW_BX`、`BS` 被实签支撑为 WGS-84：标注点从 GCJ 纠到 WGS 后，博学楼离 `BW_BX` 从 326.5 m 缩到 75.3 m、博识楼离 `BS` 从 294.4 m 缩到 72.8 m。`M_H`、`QYT_THT` 没有这组证据，再走一次 `gcjToWgs` 会从几十米被推到约 400 m。四个数都只给迁移做字面量全等删除 |
 *
 * 所以本类对外只吐地图原始坐标（[coordsAt] / [coordsOf] / [nearestBuilding]），反向画图
 * 也直接用原始坐标（[mapPercentOf]），提交链路里不再有 [CoordTransform]。
 * 旧版本（v0.1.0 ~ v0.1.4）把「标注点纠偏一次」的值写进了手动绑定；打开时走
 * [restoreStoredPick] 认出来并还原到原始点，读文件本身不改这些数字（迁移在配置层做一次）。
 *
 * 闭环由 `CampusMapTest` 的 `datumClosure*` 用例守住：任意百分比 -> 原始坐标 ->
 * 图上百分比必须回到原点。
 */
object CampusMap {

    /**
     * 底图尺寸（`assets/campus-map.jpg` 原图，裁过黑边）。
     *
     * 百分比是在 1600×1223 的缩略图上量的，与原图同源同比例，所以宽高比只有 0.1% 的取整误差；
     * 这里写原图真实尺寸，避免界面上把图拉扁。
     */
    const val IMAGE_WIDTH = 5344
    const val IMAGE_HEIGHT = 4080

    /**
     * 识别「旧版本纠偏值」的容差（米）。
     *
     * 旧值就是同一个 [CoordTransform.gcjToWgs] 的输出，精确反查残差远小于 1 米；
     * 1 米既不会把相邻楼栋认错（楼间距几十米），也不会把用户自选点误判成旧纠偏值。
     */
    const val RESTORE_TOLERANCE_METERS: Double = 1.0


    /** 22 个标注点：15 栋教学楼 + 7 个场馆看台。坐标均为地图标注原始点，原样提交。 */
    val points: List<CampusMapPoint> = listOf(
        CampusMapPoint("博学楼", 77.689, 47.250, 30.5660859, 103.9718406),
        CampusMapPoint("明德楼", 58.959, 52.174, 30.5656219, 103.9691558),
        CampusMapPoint("博闻楼", 78.561, 44.134, 30.5663795, 103.9719655),
        CampusMapPoint("博才楼", 83.814, 48.658, 30.5659532, 103.9727185),
        CampusMapPoint("博识楼", 86.262, 51.606, 30.5656754, 103.9730693),
        CampusMapPoint("智远楼", 53.415, 45.896, 30.5662135, 103.9683612),
        CampusMapPoint("慧智楼", 56.574, 55.283, 30.5653290, 103.9688140),
        CampusMapPoint("群言堂", 60.872, 58.164, 30.5650575, 103.9694300),
        CampusMapPoint("同辉堂", 62.610, 59.405, 30.5649406, 103.9696791),
        CampusMapPoint("神韵楼", 76.485, 61.591, 30.5647346, 103.9716679),
        CampusMapPoint("心韵楼", 73.497, 60.554, 30.5648323, 103.9712397),
        CampusMapPoint("舞韵楼", 73.931, 63.590, 30.5645462, 103.9713018),
        CampusMapPoint("琴韵楼", 71.923, 62.378, 30.5646604, 103.9710140),
        CampusMapPoint("建筑学院", 13.237, 42.891, 30.5664966, 103.9626022),
        CampusMapPoint("电子信息学院", 90.169, 45.612, 30.5662402, 103.9736294),
        CampusMapPoint("敬文园南楼", 17.608, 38.456, 30.5669145, 103.9632287),
        CampusMapPoint("体育馆", 21.554, 43.830, 30.5664082, 103.9637943),
        CampusMapPoint("室内运动中心", 38.619, 26.163, 30.5680729, 103.9662404),
        CampusMapPoint("南区看台东", 35.732, 41.861, 30.5665937, 103.9658266),
        CampusMapPoint("南区看台西", 27.279, 35.733, 30.5671711, 103.9646149),
        CampusMapPoint("北区看台", 61.837, 22.901, 30.5683803, 103.9695683),
        CampusMapPoint("风雨球场", 54.843, 21.211, 30.5685395, 103.9685658),
    )

    /** 由 22 个标注点最小二乘解出的投影（懒加载，解一次）。 */
    val projection: CampusMapProjection by lazy { fit(points) }

    /**
     * 图上一点（百分比）对应的**可提交坐标**（地图原始 WGS-84）。
     *
     * 投影结果原样返回：这里不做、也不允许做基准面转换（#188）。任何重新引入
     * [CoordTransform] 的写法都会被 `tests/test_android_campus_map.py` 打红。
     */
    fun coordsAt(xPercent: Double, yPercent: Double): SignCoordinates =
        projection.at(xPercent, yPercent)

    /**
     * 地图原始坐标在图上落在哪（用于把已保存的教室点画回图上）。
     *
     * 与 [coordsAt] 严格互逆：直接走仿射逆变换，不再经过任何基准面转换。
     * 行列式退化时返回 null。
     */
    fun mapPercentOf(latitude: Double, longitude: Double): Pair<Double, Double>? =
        projection.percentOf(latitude, longitude)

    /**
     * 打开已保存的手动选点时，把旧版本落盘的基准认回来。
     *
     * v0.1.0 ~ v0.1.4 的全新选点只允许点 22 个楼栋标签，写下的坐标是「某个标注点被
     * [CoordTransform.gcjToWgs] 纠偏一次」后的值。这里逐个比对：若入参与某个标注点的
     * 纠偏值相差不超过 [RESTORE_TOLERANCE_METERS]，就返回该标注点的地图原始坐标；
     * 否则原样返回。
     *
     * **已知边界（不修，见 investigation 记录）**：预发布阶段写下的地图原始点，若在
     * v0.1.x 里被 `interpretStoredRoom` 二次纠偏并确认，落盘的是「非标注点」的纠偏值；
     * 它离最近的标注点纠偏值仍有十几米，本函数识别不了，会原样保留（继续偏约 367 米）。
     * 不要为了覆盖它去放宽容差 —— 那会把用户自选点误判成旧值。
     *
     * 为什么不会误伤用户自选点：任意点不会正好落在「标注点纠偏值」一米内；更早的
     * 预发布选点写入的是地图原始点（不匹配纠偏形态），也走原样返回分支。
     *
     * 幂等：地图原始点再进再出不变，已经是原始值的坐标不会被再次改写。
     */
    fun restoreStoredPick(stored: SignCoordinates): SignCoordinates {
        val legacy = points
            .map { point ->
                val corrected = CoordTransform.gcjToWgs(point.latitude, point.longitude)
                point to distanceMeters(
                    stored.latitude,
                    stored.longitude,
                    corrected.latitude,
                    corrected.longitude,
                )
            }
            .minByOrNull { it.second }
            ?: return stored
        if (legacy.second > RESTORE_TOLERANCE_METERS) return stored
        return SignCoordinates(legacy.first.latitude, legacy.first.longitude, stored.accuracy)
    }

    /**
     * 离某个坐标（地图原始 WGS-84）最近的标注楼，及距离（米）；超出 [maxMeters]
     * 就认为「不在任何楼旁边」。
     *
     * 入参与点位表同一基准，直接算球面距离。
     */
    fun nearestBuilding(coords: SignCoordinates, maxMeters: Double = 120.0): Pair<CampusMapPoint, Double>? =
        points
            .map { point ->
                point to distanceMeters(coords.latitude, coords.longitude, point.latitude, point.longitude)
            }
            .minByOrNull { it.second }
            ?.takeIf { it.second <= maxMeters }

    /**
     * 「选点 -> 提交」的唯一出口：标注楼的地图原始坐标原样返回。
     *
     * 这些数字已经是教务接受的 WGS-84，再纠偏一次会整体平移约 367 米
     * （2026-12-04 M-222 `NOT_IN_SCOPE` 的直接成因）。
     */
    fun coordsOf(point: CampusMapPoint): SignCoordinates =
        SignCoordinates(point.latitude, point.longitude)

    /** 球面距离（米）。 */
    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371008.8
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * asin(sqrt(a))
    }

    /**
     * 最小二乘解仿射变换。
     *
     * 每栋楼给一个方程 `lon = lonX*x + lonY*y + lon0`，22 个点解 3 个未知量；
     * 纬度同理。正规方程 3×3，手解（高斯消元）即可，不引第三方矩阵库 ——
     * 这个类要在纯 JVM 单测里跑，不能拖 Android 依赖。
     */
    internal fun fit(anchors: List<CampusMapPoint>): CampusMapProjection {
        require(anchors.size >= 3) { "至少三个标注点才能解仿射变换" }
        val normal = Array(3) { DoubleArray(4) }
        for (anchor in anchors) {
            val f = doubleArrayOf(anchor.xPercent, anchor.yPercent, 1.0)
            for (i in 0..2) {
                for (j in 0..2) normal[i][j] += f[i] * f[j]
                normal[i][3] += f[i] * anchor.longitude
            }
        }
        val lon = solve3(normal)
        val normalLat = Array(3) { DoubleArray(4) }
        for (anchor in anchors) {
            val f = doubleArrayOf(anchor.xPercent, anchor.yPercent, 1.0)
            for (i in 0..2) {
                for (j in 0..2) normalLat[i][j] += f[i] * f[j]
                normalLat[i][3] += f[i] * anchor.latitude
            }
        }
        val lat = solve3(normalLat)
        return CampusMapProjection(
            lonX = lon[0], lonY = lon[1], lon0 = lon[2],
            latX = lat[0], latY = lat[1], lat0 = lat[2],
        )
    }

    /** 3×3 线性方程组（增广矩阵）高斯消元，带主元选取。 */
    private fun solve3(m: Array<DoubleArray>): DoubleArray {
        for (col in 0..2) {
            var pivot = col
            for (row in col + 1..2) if (abs(m[row][col]) > abs(m[pivot][col])) pivot = row
            if (abs(m[pivot][col]) < 1e-15) error("标注点共线，解不出投影")
            if (pivot != col) {
                val tmp = m[col]
                m[col] = m[pivot]
                m[pivot] = tmp
            }
            for (row in 0..2) {
                if (row == col) continue
                val factor = m[row][col] / m[col][col]
                if (factor == 0.0) continue
                for (k in col..3) m[row][k] -= factor * m[col][k]
            }
        }
        return doubleArrayOf(m[0][3] / m[0][0], m[1][3] / m[1][1], m[2][3] / m[2][2])
    }
}
