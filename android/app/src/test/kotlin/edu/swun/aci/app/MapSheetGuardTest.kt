package edu.swun.aci.app

import edu.swun.aci.app.ui.app.MapSheetGuard
import edu.swun.aci.signer.Building
import edu.swun.aci.signer.BuildingRegistry
import edu.swun.aci.signer.CampusMap
import edu.swun.aci.signer.SignCoordinates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 地图抽屉的防呆状态机（#129 / #113 的 `37545a0` 保证，强化后）。
 *
 * 这一层守的是**两条会造成真机误签的路径**：
 * 1. 底图没加载上（资源缺失 / 解码失败）时，空白画布仍然能接收手势，于是能选出一个
 *    没有任何依据的坐标 —— 签上去等于乱签；
 * 2. 打开抽屉时教室还没选楼栋（`picked == null`），确认按钮如果还亮着，用户按一下就
 *    把「没选」当成「选好了」。
 *
 * 状态判定全在 [MapSheetGuard] 里，所以每条都能在 JVM 上钉死。
 */
class MapSheetGuardTest {

    @Test
    fun `底图缺失时22个楼栋标签全禁_手势全关_确认全禁`() {
        assertFalse("底图缺失：chip 必须禁用", MapSheetGuard.chipsEnabled(imageLoaded = false))
        assertFalse("底图缺失：手势必须关", MapSheetGuard.gesturesEnabled(imageLoaded = false))
        assertFalse("底图缺失：未选中也不许确认", MapSheetGuard.confirmEnabled(imageLoaded = false, picked = null))
        assertFalse(
            "底图缺失：即使有旧坐标也不许确认",
            MapSheetGuard.confirmEnabled(imageLoaded = false, picked = SignCoordinates(30.56, 103.96)),
        )
        assertFalse(
            "底图缺失：旧坐标也不许当成可选中的点",
            MapSheetGuard.initialPickIsSelectable(imageLoaded = false, hasPick = true),
        )
        // 运行时第二道门：即便有人绕过 disabled 直接调 onClick，也拿不到可提交坐标。
        assertNull(
            "底图缺失：运行时不返回坐标",
            MapSheetGuard.screen(imageLoaded = false, picked = SignCoordinates(30.56, 103.96)),
        )
        // 确认区提示用 UNAVAILABLE_NOTICE；地图区内叠的失败说明用 LOAD_FAILURE_NOTICE（两处都必须在）。
        assertEquals(MapSheetGuard.UNAVAILABLE_NOTICE, MapSheetGuard.notice(false, true))
        assertTrue(MapSheetGuard.LOAD_FAILURE_NOTICE.contains("底图加载失败"))
        assertEquals("先选一栋楼", MapSheetGuard.confirmLabel(false, true))
    }

    @Test
    fun `弹层头部副标题在底图缺失时换成失败说明`() {
        assertEquals("点楼栋标签，选好后确认", MapSheetGuard.headerHint(true, "点楼栋标签，选好后确认"))
        assertEquals(MapSheetGuard.LOAD_FAILURE_NOTICE, MapSheetGuard.headerHint(false, "点楼栋标签，选好后确认"))
        // 红证明：不能退化成恒返回同一个字符串。
        assertTrue(MapSheetGuard.headerHint(true, "x") != MapSheetGuard.headerHint(false, "x"))
    }

    @Test
    fun `底图正常但未选楼栋时确认禁用_并提示先选楼栋`() {
        assertTrue("底图在：chip 可点", MapSheetGuard.chipsEnabled(imageLoaded = true))
        assertTrue("底图在：手势可用", MapSheetGuard.gesturesEnabled(imageLoaded = true))
        assertFalse(
            "没选楼栋：确认必须禁用",
            MapSheetGuard.confirmEnabled(imageLoaded = true, picked = null),
        )
        assertEquals(MapSheetGuard.NO_PICK_NOTICE, MapSheetGuard.notice(true, false))
        assertEquals("先选一栋楼", MapSheetGuard.confirmLabel(true, false))
        assertNull(MapSheetGuard.screen(imageLoaded = true, picked = null))
    }

    @Test
    fun `底图正常且已选楼栋时确认可用_提示清空`() {
        val picked = CampusMap.coordsOf(CampusMap.points.first())
        assertTrue(MapSheetGuard.confirmEnabled(imageLoaded = true, picked = picked))
        assertEquals("", MapSheetGuard.notice(true, true))
        assertEquals("用这个位置", MapSheetGuard.confirmLabel(true, true))
        assertNotNull("有坐标时运行时必须放行", MapSheetGuard.screen(imageLoaded = true, picked = picked))
    }

    @Test
    fun `红证明_两个开关都必须真的读入参_不是恒真恒假`() {
        // 如果 chipsEnabled / confirmEnabled 退化成常量，这两组断言会立刻失败。
        assertTrue(MapSheetGuard.chipsEnabled(true))
        assertFalse(MapSheetGuard.chipsEnabled(false))
        assertTrue(MapSheetGuard.confirmEnabled(true, 1))
        assertFalse(MapSheetGuard.confirmEnabled(true, null))
        assertFalse(MapSheetGuard.confirmEnabled(false, 1))
        // 文案也不能恒为同一句。
        assertTrue(MapSheetGuard.notice(false, true) != MapSheetGuard.notice(true, false))
        assertTrue(MapSheetGuard.notice(true, false) != MapSheetGuard.notice(true, true))
    }

    @Test
    fun `两条链路都提交地图原始点_界面不做基准面转换`() {
        // #188：手动选点与内置楼栋统一基准，CampusMap 出口原样吐地图原始点。
        for (point in CampusMap.points) {
            val submitted = CampusMap.coordsOf(point)
            val shift = CampusMap.distanceMeters(
                point.latitude, point.longitude,
                submitted.latitude, submitted.longitude,
            )
            assertTrue(point.name + " 的选点坐标必须就是地图原始点，实际偏移 " + shift, shift < 1.0)
        }
        // 有实签覆盖点的楼栋提交覆盖点；没有覆盖的直接提交地图原始点。
        // 两条路径都不做 GCJ→WGS 转换：原始点偏移 <1m，覆盖点逐位相等。
        for (building: Building in BuildingRegistry.all) {
            val coords = building.coords()
            val override = building.submitOverride
            if (override != null) {
                assertEquals(building.name + " 必须提交实签覆盖点", override.latitude, coords.latitude, 0.0)
                assertEquals(building.name + " 必须提交实签覆盖点", override.longitude, coords.longitude, 0.0)
            } else {
                val raw = CampusMap.distanceMeters(
                    building.latitude, building.longitude, coords.latitude, coords.longitude,
                )
                assertTrue(building.name + " 没有覆盖时必须就是地图原始点，实际偏移 " + raw, raw < 1.0)
            }
        }
        // 2026-12-08 BX-109 已反证博学楼原始点不可提交：本次必须真的离它 300m 以上。
        val bx = BuildingRegistry.all.first { it.name == "博学楼" }
        val bxRaw = CampusMap.distanceMeters(
            bx.latitude, bx.longitude, bx.coords().latitude, bx.coords().longitude,
        )
        assertTrue("博学楼必须使用实测覆盖点，实际仍贴原始点 " + bxRaw + " m", bxRaw > 300.0)
    }
}
