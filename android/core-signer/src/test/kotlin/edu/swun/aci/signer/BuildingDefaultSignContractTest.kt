package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * #152：已知楼栋开箱即用、真正未知的地点才拦截。
 *
 * 这份契约只看公开端口 [RoomRegistry.verdict] 的答案（能不能签、坐标是哪）。
 * 基线（#98 规则）会把 `BX-210` / `群言堂` 判成未确认并拒签；改完之后同一份断言必须绿。
 */
class BuildingDefaultSignContractTest {

    /** 「可签」= [RoomVerdict.canSign]。 */
    private fun signable(verdict: RoomVerdict): Boolean = verdict.canSign

    @Test
    @DisplayName("#152 冷启动空配置：已知楼栋/场馆直接可签，不需要先在地图上逐间确认")
    fun knownBuildingsAreSignableOnColdStart() {
        val registry = RoomRegistry.builtIn()
        // 冷启动的真实形态：教室表为空、没有兜底点、一间都没确认。
        assertTrue(registry.rooms.isEmpty(), "冷启动教室表必须为空")
        assertTrue(registry.confirmedRooms.isEmpty(), "冷启动一间都不该是已确认的")
        val samples = listOf(
            "BX-210", "BS-241", "BW-102", "M-222", "H-302", "ZY-301", "JZ-105",
            "SY-201", "WY-101", "XY-102", "QY-103", "JWY-201", "敬文园",
            "群言堂", "同辉堂", "田径场（南区）",
        )
        for (room in samples) {
            val verdict = registry.verdict(room, allowFallback = false)
            assertTrue(signable(verdict), room + " 冷启动必须能签，实际 " + verdict)
        }
    }

    @Test
    @DisplayName("#152 真正未知的地点与 jasdm 形态：仍然拒签，绝不放行")
    fun unknownAndCodeShapedLocationsAreStillBlocked() {
        val registry = RoomRegistry.builtIn()
        for (room in listOf("TY-101", "未知教室", "QQ-101", "MY-101")) {
            assertFalse(
                signable(registry.verdict(room, allowFallback = false)),
                room + " 认不出楼栋，必须拒签",
            )
        }
        for (code in listOf("ASLX1109", "ASLM0222", "BSJK0012")) {
            assertFalse(
                signable(registry.verdict(code, allowFallback = false)),
                code + " 是教室代码形态，必须拒签",
            )
        }
    }

    @Test
    @DisplayName("#160 预设 15 栋不可被历史单间坐标或确认记录覆盖（含 BS-241 / BS / BX-210）")
    fun predefinedBuildingsIgnoreLegacyRoomOverrides() {
        // #152 曾允许已确认单间坐标优先于楼栋估算；#160 收口到教学楼粒度，明确推翻该条：
        // 只要命中内置 15 栋/场馆，永远返回预设楼栋 WGS-84 坐标，历史单间覆盖与确认记录一律忽略。
        val bx = BuildingRegistry.all.first { it.name == "博学楼" }
        val bs = BuildingRegistry.all.first { it.name == "博识楼" }
        val legacyOverrides = listOf(
            RoomRule.Configured(
                jasmc = "BX-210",
                latitude = 30.5661, longitude = 103.9718, accuracy = 20, verified = true,
            ),
            RoomRule.Configured(
                jasmc = "BS-241",
                latitude = 30.567822, longitude = 103.97127, accuracy = 30, verified = true,
            ),
            RoomRule.Configured(
                jasmc = "BS",
                latitude = 30.5000, longitude = 103.9000, accuracy = 15, verified = true,
            ),
        )
        val registry = RoomRegistry.of(
            rooms = legacyOverrides,
            fallback = FallbackRule(),
            confirmedRooms = setOf("bx-210", "BS-241", "BS"),
        )
        val bxVerdict = registry.verdict("BX-210", allowFallback = false)
        assertTrue(bxVerdict.canSign, "内置楼栋必须忽略单间覆盖，实际 " + bxVerdict)
        assertEquals(RoomVerdictSource.BUILDING_PREFIX, bxVerdict.source)
        assertEquals("博学楼", bxVerdict.buildingName)
        assertEquals(bx.submitLatitude, bxVerdict.coords!!.latitude, 1e-12)
        assertEquals(bx.submitLongitude, bxVerdict.coords.longitude, 1e-12)

        for (probe in listOf("BS-241", "BS")) {
            val bsVerdict = registry.verdict(probe, allowFallback = false)
            assertTrue(bsVerdict.canSign, "$probe 必须使用预设博识楼坐标，实际 $bsVerdict")
            assertEquals(RoomVerdictSource.BUILDING_PREFIX, bsVerdict.source)
            assertEquals("博识楼", bsVerdict.buildingName)
            assertEquals(bs.submitLatitude, bsVerdict.coords!!.latitude, 1e-12)
            assertEquals(bs.submitLongitude, bsVerdict.coords.longitude, 1e-12)
        }
    }

    @Test
    @DisplayName("#152 内置楼栋直接提交地图原始 WGS-84 坐标，不再做 GCJ-02 -> WGS-84 纠偏")
    fun knownBuildingCoordinatesUseTheMapPointAsIs() {
        val building = BuildingRegistry.all.first { it.name == "博学楼" }
        val registry = RoomRegistry.builtIn()
        val verdict = registry.verdict("BX-210", allowFallback = false)
        val coords = verdict.coords
        assertTrue(coords != null, "已知楼栋必须给出坐标，实际 " + verdict)
        assertEquals(building.submitLatitude, coords!!.latitude, 1e-12)
        assertEquals(building.submitLongitude, coords.longitude, 1e-12)
        assertTrue(
            CampusMap.distanceMeters(
                building.latitude, building.longitude, coords.latitude, coords.longitude,
            ) < 1.0,
            "博学楼没有用户覆盖点，提交点必须就是地图原始点",
        )
    }

    @Test
    @DisplayName("2026-12-04 实签点：明德楼提交用户确认的 WGS-84 点，不再偏 367 米")
    fun mingdeSubmitsConfirmedWgsPoint() {
        val m = BuildingRegistry.all.first { it.name == "明德楼" }
        val verdict = RoomRegistry.builtIn().verdict("M-222", allowFallback = false)
        assertTrue(verdict.canSign, "M-222 必须命中内置明德楼，实际 " + verdict)
        assertEquals("明德楼", verdict.buildingName)
        val coords = verdict.coords!!
        assertEquals(30.565224, coords.latitude, 1e-9, "必须提交用户实签确认的纬度")
        assertEquals(103.968895, coords.longitude, 1e-9, "必须提交用户实签确认的经度")
        val toOldConverted = CampusMap.distanceMeters(
            coords.latitude, coords.longitude,
            30.56833228270173, 103.96696222160865,
        )
        assertTrue(toOldConverted > 350.0, "不能再回到 2026-12-04 被拒的纠偏点，实际相差 $toOldConverted m")
        val toRaw = CampusMap.distanceMeters(
            coords.latitude, coords.longitude, m.latitude, m.longitude,
        )
        assertTrue(toRaw < 100.0, "用户点应贴在地图原始点附近（本次 $toRaw m）")
    }

    @Test
    @DisplayName("2026-12-04 H-302 实签：慧智楼原始点直接提交，不再纠偏")
    fun huizhiSubmitsRawMapPoint() {
        val h = BuildingRegistry.all.first { it.name == "慧智楼" }
        val verdict = RoomRegistry.builtIn().verdict("H-302", allowFallback = false)
        assertTrue(verdict.canSign, "H-302 必须命中内置慧智楼，实际 " + verdict)
        assertEquals("慧智楼", verdict.buildingName)
        val coords = verdict.coords!!
        assertEquals(30.565329, coords.latitude, 1e-9, "必须提交慧智楼地图原始纬度")
        assertEquals(103.968814, coords.longitude, 1e-9, "必须提交慧智楼地图原始经度")
        assertEquals(h.submitLatitude, coords.latitude, 1e-12)
        assertEquals(h.submitLongitude, coords.longitude, 1e-12)
        assertTrue(
            CampusMap.distanceMeters(h.latitude, h.longitude, coords.latitude, coords.longitude) < 1.0,
            "慧智楼没有覆盖点，提交点必须就是地图原始点",
        )
        val toOldConverted = CampusMap.distanceMeters(
            coords.latitude, coords.longitude, 30.5680404, 103.9666215,
        )
        assertTrue(toOldConverted > 350.0, "不能再回到旧纠偏点，实际相差 $toOldConverted m")
    }

    @Test
    @DisplayName("#160 待配清单不再排除无分隔符教室代码（ASLX1109 可被扫描并仅精确绑定）")
    fun pendingScanSkipsKnownBuildings() {
        // #152 曾把 ASLX1109 等无分隔符代码过滤掉；#160 推翻该限制：已知 15 栋仍跳过，
        // 但 ASLX1109 与 TY-101 都进入待配/未匹配扫描结果。
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                CourseScheduleItem(kcm = "课A", jasmc = "BX-210"),
                CourseScheduleItem(kcm = "课B", jasmc = "群言堂"),
                CourseScheduleItem(kcm = "课C", jasmc = "TY-101"),
                CourseScheduleItem(kcm = "课D", jasmc = "ASLX1109"),
            ),
        )
        val pending = RoomRegistry.builtIn().scanPendingRooms(schedule)
        assertEquals(listOf("ASLX1109", "TY-101"), pending, "已知楼栋跳过；未知前缀与无分隔符代码都应被扫出")
    }
}
