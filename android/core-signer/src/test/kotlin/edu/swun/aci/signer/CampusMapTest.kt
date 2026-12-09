package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 地图选点的换算内核（#98 / #105）。
 *
 * 关键断言只有一条：**22 个标注点必须能互相还原到米级**。因为用户点出来的坐标会直接
 * 提交给教务，一旦投影算错，界面看着对、签到位置却是几十米外的另一栋楼。
 *
 * 基准面自 #188 起统一：标注点就是可提交的 WGS-84，手动选点原样提交；
 * 旧版本落盘的「纠偏一次」的值由 `restoreStoredPick` 还原。两条链路都必须自证会红。
 */
class CampusMapTest {

    @Test
    @DisplayName("22 个标注点用拟合出的投影还原，误差都在一米之内")
    fun reprojectsEveryAnchorWithinOneMeter() {
        val projection = CampusMap.projection
        for (point in CampusMap.points) {
            val coords = projection.at(point.xPercent, point.yPercent)
            val meters = CampusMap.distanceMeters(
                point.latitude,
                point.longitude,
                coords.latitude,
                coords.longitude,
            )
            assertTrue(meters < 1.0, point.name + " 还原误差 " + meters + " 米")
        }
    }

    @Test
    @DisplayName("点位表是 22 个且名字不重复")
    fun pointTableIsComplete() {
        assertEquals(22, CampusMap.points.size)
        assertEquals(CampusMap.points.size, CampusMap.points.map { it.name }.toSet().size)
        assertTrue(CampusMap.points.any { it.name == "体育馆" })
        assertTrue(CampusMap.points.any { it.name == "风雨球场" })
    }

    @Test
    @DisplayName("已知坐标能反查回图上的百分比")
    fun inverseOfAnchorMatchesPercent() {
        val projection = CampusMap.projection
        val boXue = CampusMap.points.first { it.name == "博学楼" }
        val percent = projection.percentOf(boXue.latitude, boXue.longitude)
        assertNotNull(percent)
        assertEquals(boXue.xPercent, percent!!.first, 0.01)
        assertEquals(boXue.yPercent, percent.second, 0.01)
    }

    @Test
    @DisplayName("图上任意一点都能换出坐标，且落在校园范围内")
    fun centerOfMapFallsInsideCampus() {
        val coords = CampusMap.coordsAt(50.0, 50.0)
        assertTrue(coords.latitude in 30.55..30.58, "纬度越界：" + coords.latitude)
        assertTrue(coords.longitude in 103.95..103.99, "经度越界：" + coords.longitude)
    }

    @Test
    @DisplayName("最近楼栋：站在博学楼报博学楼，离得太远报没有")
    fun nearestBuildingKeepsItsDistance() {
        val boXue = CampusMap.points.first { it.name == "博学楼" }
        // 入参是**可提交的 WGS-84**（CampusMap 对外只吐这一套），不是标注点的 GCJ 原始值。
        val near = CampusMap.nearestBuilding(CampusMap.coordsOf(boXue))
        assertEquals("博学楼", near?.first?.name)
        assertEquals(0.0, near?.second ?: -1.0, 1.0)

        val far = CampusMap.nearestBuilding(SignCoordinates(30.60, 104.05), maxMeters = 120.0)
        assertNull(far, "十几公里外不该硬认成一栋楼")
    }

    // ---------------------------------------------------------------- 基准面闭环（#129 / R3）

    @Test
    @DisplayName("提交坐标就是地图原始点：22 个标注点一个字都不平移")
    fun submittedCoordsAreMapRawValues() {
        for (point in CampusMap.points) {
            val submitted = CampusMap.coordsOf(point)
            assertEquals(point.latitude, submitted.latitude, 0.0, point.name + " 纬度被改动了")
            assertEquals(point.longitude, submitted.longitude, 0.0, point.name + " 经度被改动了")
        }
    }

    @Test
    @DisplayName("闭环：图上百分比 -> 提交坐标 -> 图上百分比，任意点都回到原处")
    fun datumClosureRoundTrip() {
        val samples = CampusMap.points.map { it.xPercent to it.yPercent } +
            listOf(0.0 to 0.0, 50.0 to 50.0, 100.0 to 100.0, 12.5 to 87.5)
        for ((x, y) in samples) {
            val submitted = CampusMap.coordsAt(x, y)
            val back = CampusMap.mapPercentOf(submitted.latitude, submitted.longitude)
            assertTrue(back != null, "(" + x + ", " + y + ") 反查失败")
            assertEquals(x, back!!.first, 1e-6, "x 没回到原处")
            assertEquals(y, back.second, 1e-6, "y 没回到原处")
        }
    }

    @Test
    @DisplayName("红证明：把地图原始点再纠偏一次，会偏 300 米以上")
    fun extraConversionIsDetectable() {
        val point = CampusMap.points.first { it.name == "博学楼" }
        val correct = CampusMap.coordsOf(point)
        val wrong = CoordTransform.gcjToWgs(point.latitude, point.longitude)
        val error = CampusMap.distanceMeters(
            correct.latitude, correct.longitude,
            wrong.latitude, wrong.longitude,
        )
        assertTrue(error > 300.0, "多纠偏一次的偏差必须大于 300 m，实际 " + error)
        // 默认的最近楼栋阈值是 120 m：这个偏差会让「另一栋楼」被认成这栋，不是精度问题。
        assertTrue(error > 120.0, "偏差远大于默认的 120 m 最近楼栋阈值")
    }

    @Test
    @DisplayName("最近楼栋在原始点表上算距离：每个标注点认回自己")
    fun nearestBuildingWorksOnRawPoints() {
        for (point in CampusMap.points) {
            val submitted = CampusMap.coordsOf(point)
            val nearest = CampusMap.nearestBuilding(submitted, maxMeters = 5.0)
            assertEquals(point.name, nearest?.first?.name, point.name + " 认不回来了")
            assertTrue(nearest!!.second < 0.01, "同一个点的距离必须近似 0，实际 " + nearest.second)
        }
    }

    @Test
    @DisplayName("弃用片区默认点判定：只认那 4 个点，容差 0.1 米")
    fun deprecatedDefaultsAreExact() {
        for ((lat, lon) in RoomRegistry.deprecatedRegionDefaults) {
            assertTrue(
                RoomRegistry.matchesDeprecatedRegionDefault(lat, lon),
                lat.toString() + " 必须命中",
            )
            // 偏 1e-5 度（约 1 m）就不再命中：人手点选不可能精确落在这 4 个点上。
            assertTrue(
                !RoomRegistry.matchesDeprecatedRegionDefault(lat + 1e-5, lon),
                "偏 1e-5 度（约 1 m）不该再算旧默认点",
            )
        }
        assertTrue(
            !RoomRegistry.matchesDeprecatedRegionDefault(30.5656754, 103.9730693),
            "博识楼的标注点是楼坐标，不是旧片区默认点",
        )
    }

    @Test
    @DisplayName("旧版本纠偏值被还原成地图原始点，用户自选点与原始点原样保留")
    fun restoreStoredPickKeepsUsersChoice() {
        val point = CampusMap.points.first { it.name == "博学楼" }
        val corrected = CoordTransform.gcjToWgs(point.latitude, point.longitude)

        // 红证明：旧纠偏值与原始点确实相差 300 米以上 —— 不还原就是把用户签到位置推出去。
        val drift = CampusMap.distanceMeters(
            point.latitude, point.longitude,
            corrected.latitude, corrected.longitude,
        )
        assertTrue(drift > 300.0, "旧纠偏值应偏离原始点 300 m 以上，实际 " + drift)

        // 旧版本落盘的纠偏值：必须逐位还原成该楼的地图原始点。
        val restored = CampusMap.restoreStoredPick(SignCoordinates(corrected.latitude, corrected.longitude))
        assertEquals(point.latitude, restored.latitude, 0.0, "旧纠偏纬度没有还原")
        assertEquals(point.longitude, restored.longitude, 0.0, "旧纠偏经度没有还原")

        // 已经是地图原始点：再进再出不变。
        val raw = CampusMap.restoreStoredPick(SignCoordinates(point.latitude, point.longitude))
        assertEquals(point.latitude, raw.latitude, 0.0, "原始点不该被再次改写")
        assertEquals(point.longitude, raw.longitude, 0.0, "原始点不该被再次改写")

        // 用户自己挑的任意点：不匹配任何标注点的纠偏值，必须逐位保留。
        val pickedLat = 30.5693013
        val pickedLon = 103.9685215
        val picked = CampusMap.restoreStoredPick(SignCoordinates(pickedLat, pickedLon))
        assertEquals(pickedLat, picked.latitude, 0.0, "用户自选纬度被改掉了")
        assertEquals(pickedLon, picked.longitude, 0.0, "用户自选经度被改掉了")

        // 旧片区默认点是字面量 WGS-84，不能当成纠偏值推开。
        val (lat, lon) = RoomRegistry.deprecatedRegionDefaults[0]
        val region = CampusMap.restoreStoredPick(SignCoordinates(lat, lon))
        assertEquals(lat, region.latitude, 0.0, "BW_BX 已经是 WGS，不能被改写")
        assertEquals(lon, region.longitude, 0.0, "BW_BX 已经是 WGS，不能被改写")

        val unknown = CampusMap.restoreStoredPick(SignCoordinates(10.0, 10.0))
        assertEquals(10.0, unknown.latitude, 0.0)
        assertEquals(10.0, unknown.longitude, 0.0)
    }

    @Test
    @DisplayName("还原函数幂等：还原一次与还原两次结果完全一致")
    fun restoreStoredPickIsIdempotent() {
        for (point in CampusMap.points) {
            val corrected = CoordTransform.gcjToWgs(point.latitude, point.longitude)
            val once = CampusMap.restoreStoredPick(SignCoordinates(corrected.latitude, corrected.longitude))
            val twice = CampusMap.restoreStoredPick(once)
            assertEquals(once.latitude, twice.latitude, 0.0, point.name + " 第二次还原改变了纬度")
            assertEquals(once.longitude, twice.longitude, 0.0, point.name + " 第二次还原改变了经度")
        }
    }

    @Test
    @DisplayName("旧值识别容差固定为 1 米：放宽容差会把用户自选点误判成旧纠偏值")
    fun restoreToleranceIsPinned() {
        assertEquals(1.0, CampusMap.RESTORE_TOLERANCE_METERS, 0.0)
    }

    @Test
    @DisplayName("图上取点输出等于投影原始值，不再二次转换")
    fun coordsAtEqualsRawProjection() {
        val raw = CampusMap.projection.at(70.0, 60.0)
        val got = CampusMap.coordsAt(70.0, 60.0)
        assertEquals(raw.latitude, got.latitude, 0.0, "coordsAt 纬度被转换了")
        assertEquals(raw.longitude, got.longitude, 0.0, "coordsAt 经度被转换了")
    }

    @Test
    @DisplayName("精确逆变换：gcjOf 把 gcjToWgs 的结果还原到 1e-9 度内，一次近似做不到")
    fun exactInverseIsExact() {
        val point = CampusMap.points.first { it.name == "博学楼" }
        val wgs = CoordTransform.gcjToWgs(point.latitude, point.longitude)
        val exact = CoordTransform.gcjOf(wgs.latitude, wgs.longitude)
        assertEquals(point.latitude, exact.latitude, 1e-9, "精确逆的纬度")
        assertEquals(point.longitude, exact.longitude, 1e-9, "精确逆的经度")

        // 红证明：一次近似（原型的 wgsToGcj）残差约 0.5 m，不能当逆变换用。
        val approximate = CoordTransform.wgsToGcj(wgs.latitude, wgs.longitude)
        val residual = CampusMap.distanceMeters(
            point.latitude, point.longitude,
            approximate.latitude, approximate.longitude,
        )
        assertTrue(residual > 0.1, "一次近似的残差应当肉眼可辨（>0.1 m），实际 " + residual)
        assertTrue(residual < 2.0, "残差也不该大到米以上，否则是常数抄错了，实际 " + residual)
    }

    @Test
    @DisplayName("同一个点换两次结果完全一致")
    fun projectionIsStable() {
        val first = CampusMap.coordsAt(70.0, 60.0)
        val second = CampusMap.coordsAt(70.0, 60.0)
        assertEquals(first.latitude, second.latitude, 0.0)
        assertEquals(first.longitude, second.longitude, 0.0)
    }
}
