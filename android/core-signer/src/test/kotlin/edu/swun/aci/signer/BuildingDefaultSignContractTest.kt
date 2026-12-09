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
    @DisplayName("#341 / #345 提交点按实签/用户确认证据逐栋决定：BS/BX 与 7 组用户点覆盖，M/H 保持原有结论")
    fun knownBuildingCoordinatesUseVerifiedSubmitPoints() {
        val registry = RoomRegistry.builtIn()

        // 2026-12-08 08:30 BX-109 提交原始点 30.5660859,103.9718406 被判 NOT_IN_SCOPE；
        // 2026-11-26 同一门线性代数用 30.568142,103.969406 实签成功。
        val bx = BuildingRegistry.all.first { it.name == "博学楼" }
        val bxCoords = registry.verdict("BX-210", allowFallback = false).coords!!
        assertEquals(30.568142, bxCoords.latitude, 1e-9, "博学楼必须提交 2026-11-26 实签点")
        assertEquals(103.969406, bxCoords.longitude, 1e-9, "博学楼必须提交 2026-11-26 实签点")
        assertEquals(bx.submitLatitude, bxCoords.latitude, 1e-12)
        assertEquals(bx.submitLongitude, bxCoords.longitude, 1e-12)
        assertTrue(
            CampusMap.distanceMeters(bx.latitude, bx.longitude, bxCoords.latitude, bxCoords.longitude) > 300.0,
            "2026-12-08 BX-109 已反证博学楼原始点不可提交",
        )

        // 2026-11-25 08:30 BS-241 实签用的是 30.567822,103.97127；原始点离它 294 m。
        val bs = BuildingRegistry.all.first { it.name == "博识楼" }
        val bsCoords = registry.verdict("BS-241", allowFallback = false).coords!!
        assertEquals(30.567822, bsCoords.latitude, 1e-9, "博识楼必须提交 2026-11-25 实签点")
        assertEquals(103.97127, bsCoords.longitude, 1e-9, "博识楼必须提交 2026-11-25 实签点")
        assertEquals(bs.submitLatitude, bsCoords.latitude, 1e-12)
        assertEquals(bs.submitLongitude, bsCoords.longitude, 1e-12)
        assertTrue(
            CampusMap.distanceMeters(bs.latitude, bs.longitude, bsCoords.latitude, bsCoords.longitude) > 250.0,
            "博识楼原始点与实签点差 294 m",
        )

        // 2026-12-08 用户提供的 7 组实际可签点：按楼栋逐项落到 submitOverride。
        val userProvided = listOf(
            Triple("博闻楼", "BW-201", 30.568222 to 103.96968),
            Triple("智远楼", "ZY-301", 30.565598 to 103.966995),
            Triple("电子信息学院", "JZ-105", 30.568842 to 103.970604),
            Triple("神韵楼", "SY-201", 30.565691 to 103.9718),
            Triple("舞韵楼", "WY-101", 30.56525 to 103.97188),
            Triple("琴韵楼", "QY-103", 30.565195 to 103.97135),
            Triple("群言堂", "群言堂", 30.564669 to 103.96982),
        )
        for ((name, sample, expected) in userProvided) {
            val building = BuildingRegistry.all.first { it.name == name }
            val coords = registry.verdict(sample, allowFallback = false).coords!!
            assertEquals(expected.first, coords.latitude, 1e-9, "$name 纬度")
            assertEquals(expected.second, coords.longitude, 1e-9, "$name 经度")
            assertEquals(building.submitLatitude, coords.latitude, 1e-12, "$name 纬度必须走 submitOverride")
            assertEquals(building.submitLongitude, coords.longitude, 1e-12, "$name 经度必须走 submitOverride")
            assertTrue(
                CampusMap.distanceMeters(
                    building.latitude, building.longitude, coords.latitude, coords.longitude,
                ) > 1.0,
                "$name 必须与地图原始点不同",
            )
        }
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
