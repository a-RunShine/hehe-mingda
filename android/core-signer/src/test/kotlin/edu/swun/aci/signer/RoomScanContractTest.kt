package edu.swun.aci.signer

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.util.stream.Stream

/**
 * 教室级定位契约（#98）：精确匹配、待配扫描与坐标纠偏。
 *
 * fixture 是**安卓自有**的 `core-signer/src/test/resources/contract/room_scan_cases.json`：
 * Python 侧仍按片区定位，两端不再对账，所以这份向量随模块走，不进共享目录。
 */
class RoomScanContractTest {

    private val fixture = ContractFixtures.loadAndroid("room_scan_cases.json")

    @Test
    @DisplayName("教室来源只认 jasmc，jasdm 形态正则与契约一致")
    fun roomSourceIsJasmcOnly() {
        assertEquals("jasmc", fixture.str("roomSource"))
        assertEquals("^[A-Z]{2,}\\d{2,}$", fixture.str("jasdmShapePattern"))
        for (location in listOf("ASLM0222", "BSJK0012", "ASLX1109")) {
            assertTrue(RoomRegistry.looksLikeJasdm(location), location + " 应被判为 jasdm 形态")
        }
        for (location in listOf("BX-109", "M-222", "群言堂", "N9-101")) {
            assertTrue(!RoomRegistry.looksLikeJasdm(location), location + " 不该被判为 jasdm 形态")
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("matchCases")
    @DisplayName("match：精确相等、大小写不敏感、同前缀不猜楼、jasdm 默认拒绝")
    fun matchMatchesContract(name: String, location: String, source: String, expectedRoomName: String?) {
        val registry = syntheticRegistry()
        val channel = if (source == "jasdm") RoomSource.JASDM else RoomSource.JASMC
        assertEquals(expectedRoomName, registry.match(location, channel)?.jasmc, name)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fallbackCases")
    @DisplayName("verdict：兜底启用 / 显式拒绝（同一判定值说清能不能签与坐标）")
    fun fallbackMatchesContract(name: String, location: String, allowFallback: Boolean, fallbackEnabled: Boolean, expectedRoomName: String?, expectedLatitude: Double?, expectedLongitude: Double?, expectedAccuracy: Int?) {
        val base = syntheticRegistry()
        val registry = RoomRegistry.of(
            rooms = base.rooms,
            fallback = base.fallback.copy(enabled = fallbackEnabled),
            confirmedRooms = base.confirmedRooms,
        )
        val verdict = registry.verdict(location, allowFallback = allowFallback)
        if (expectedRoomName == null) {
            // 期望拒签：已知楼栋以外都没有坐标，判定必须明确说不可签。
            assertFalse(verdict.canSign, name + "：期望有坐标，实际显式拒绝")
            assertNull(verdict.coords, name + "：拒签时不能给出坐标")
        } else if (expectedRoomName == "fallback") {
            assertEquals(RoomVerdictSource.FALLBACK, verdict.source, name)
            assertTrue(verdict.canSign, name)
            assertEquals(expectedLatitude!!, verdict.coords!!.latitude, 0.0, name)
            assertEquals(expectedLongitude!!, verdict.coords.longitude, 0.0, name)
            assertEquals(expectedAccuracy!!, verdict.coords.accuracy, name)
        } else {
            assertEquals(expectedRoomName, verdict.displayName, name)
            assertTrue(verdict.canSign, name)
            assertEquals(expectedLatitude!!, verdict.coords!!.latitude, 0.0, name)
            assertEquals(expectedLongitude!!, verdict.coords.longitude, 0.0, name)
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("builtinCases")
    @DisplayName("楼栋匹配通道：前缀与中文名/别名全等命中（夹具向量，不是出厂表）")
    fun prefixAndAliasMatchingContract(name: String, location: String, expectedRoomName: String?) {
        assertEquals(expectedRoomName, SampleRooms.registry().match(location)?.jasmc, name)
    }

    @Test
    @DisplayName("出厂教室表必须为空 —— 没有内置坐标，就没有可盲签的点")
    fun builtInTableMustBeEmpty() {
        // 2026-12-01 拍板删掉 25 间内置教室：那些坐标是旧 4 片区点摊下来的，
        // 与楼体实际位置差 57~327m。这里钉住「出厂表为空」这个事实：
        // 一旦有人把内置坐标加回来，这条立刻红。
        assertEquals(
            emptyList<RoomRule>(),
            RoomRegistry.builtIn().rooms,
            "出厂表又长出坐标了 —— 有内置点就会盲签，违背 #98「宁可签不上，不可签错」",
        )
        assertEquals(
            emptySet<String>(),
            RoomRegistry.builtIn().confirmedRooms,
            "出厂状态一间都不该是已确认的",
        )
        // 空表 + 未确认：教室表里没有任何条目，所以不会有可签的旧教室。
        // 已知楼栋改走内置来源（#152 的楼栋估算），未知地点仍然拒签。
        val registry = RoomRegistry.builtIn()
        for (name in listOf("BX-202", "BS-217", "BW-102", "BX-309")) {
            val verdict = registry.verdict(name, allowFallback = false)
            assertEquals(RoomVerdictSource.BUILDING_PREFIX, verdict.source, name)
            assertTrue(verdict.canSign, name + " 命中已知楼栋，必须放行")
        }
        val gym = registry.verdict("体育馆", allowFallback = false)
        assertFalse(gym.canSign, "体育馆不在楼栋表里，必须继续拒签")
        assertEquals(RoomRejectReason.UNMATCHED, gym.rejectReason)
    }

    // ------------------------------------------------------------------
    // #152：已知楼栋开箱即用、未知地点与教室代码照旧拦截、单间覆盖优先
    // ------------------------------------------------------------------

    @Test
    @DisplayName("#152 冷启动空配置：15 个已知楼栋/场馆全部可直接签，提交各楼栋的实测提交点")
    fun knownBuildingsSignOutOfTheBoxOnColdStart() {
        val registry = RoomRegistry.builtIn()
        val samples = listOf(
            "BX-210" to "博学楼",
            "BS-241" to "博识楼",
            "群言堂" to "群言堂",
            "田径场（南区）" to "南区看台东",
            "JWY-201" to "敬文园南楼",
            "M-222" to "明德楼",
        )
        for ((room, buildingName) in samples) {
            val verdict = registry.verdict(room, allowFallback = false)
            assertTrue(verdict.canSign, room + " 冷启动必须能签，实际 " + verdict)
            assertEquals(RoomVerdictSource.BUILDING_PREFIX, verdict.source, room)
            assertEquals(buildingName, verdict.buildingName, room + " 的楼栋")
            // 红证明：提交坐标必须取楼栋的提交点。有实测/用户确认覆盖的楼栋
            // 允许与地图原始点有实测差；没有覆盖的楼栋必须就是原始点。
            // 取证与验证边界见 docs/investigation/m222-not-in-scope-2026-12-04.md
            // 与 docs/investigation/bx109-not-in-scope-2026-12-08.md。
            val building = BuildingRegistry.all.first { it.name == buildingName }
            assertEquals(building.submitLatitude, verdict.coords!!.latitude, 1e-12, room + " 纬度不是提交点")
            assertEquals(building.submitLongitude, verdict.coords.longitude, 1e-12, room + " 经度不是提交点")
            val toRaw = CampusMap.distanceMeters(
                building.latitude, building.longitude,
                verdict.coords.latitude, verdict.coords.longitude,
            )
            if (building.submitOverride == null) {
                assertTrue(
                    toRaw < 100.0,
                    room + " 没有实测覆盖时，提交点不能离地图原始点 100 米以上（本次 $toRaw m）",
                )
            } else {
                assertTrue(
                    toRaw > 1.0,
                    room + " 有实测覆盖时必须真的使用覆盖点，不能回落到地图原始点（本次 $toRaw m）",
                )
            }
        }
    }

    @Test
    @DisplayName("#152 15 个楼栋/场馆一个不能漏：前缀、中文名与别名都算直签")
    fun allFifteenBuildingsAreAllowed() {
        val registry = RoomRegistry.builtIn()
        for (building in BuildingRegistry.all) {
            val probe = if (building.prefix.isNotEmpty()) building.prefix + "-101" else building.name
            assertTrue(
                registry.verdict(probe, allowFallback = false).canSign,
                building.name + "（" + probe + "）没有被放行",
            )
        }
        assertEquals(15, BuildingRegistry.all.size, "已知楼栋必须正好 15 个")
    }

    @Test
    @DisplayName("#160 内置 15 栋永远优先：SampleRooms 与确认记录不覆盖楼栋坐标")
    fun knownBuildingAlwaysWinsOverLegacyRoomTable() {
        // #152 曾让 confirmedRooms 里的 BX-202 单间坐标覆盖楼栋估算；#160 明确推翻该条，
        // 命中 15 栋时一律走预设楼栋 WGS-84 坐标并忽略历史单间配置/确认记录。
        val base = SampleRooms.registry()
        assertEquals(RoomVerdictSource.BUILDING_PREFIX, base.verdict("BX-202", allowFallback = false).source)
        val confirmed = RoomRegistry.of(
            rooms = base.rooms,
            fallback = base.fallback,
            confirmedRooms = setOf("bx-202", "bs-241"),
        )
        val bx = BuildingRegistry.all.first { it.name == "博学楼" }
        val verdict = confirmed.verdict("BX-202", allowFallback = false)
        assertEquals(RoomVerdictSource.BUILDING_PREFIX, verdict.source, "内置楼栋必须胜过历史单间，实际 $verdict")
        assertEquals("博学楼", verdict.buildingName)
        assertEquals(bx.submitLatitude, verdict.coords!!.latitude, 1e-12)
        assertEquals(bx.submitLongitude, verdict.coords.longitude, 1e-12)
    }

    @Test
    @DisplayName("#152 未知地点与教室代码照旧拒签，并区分出「认不出楼栋」这一档")
    fun unknownAndCodeShapedLocationsStayBlocked() {
        val registry = RoomRegistry.builtIn()
        for (name in listOf("TY-101", "未知教室", "QQ-101")) {
            val verdict = registry.verdict(name, allowFallback = false)
            assertFalse(verdict.canSign, name + " 认不出楼栋，必须拒签")
            assertEquals(RoomRejectReason.UNMATCHED, verdict.rejectReason, name)
        }
        for (code in listOf("ASLX1109", "ASLM0222")) {
            val verdict = registry.verdict(code, allowFallback = false)
            assertFalse(verdict.canSign, code + " 是教室代码形态，必须拒签")
            assertEquals(RoomRejectReason.UNMATCHED, verdict.rejectReason, code)
        }
    }

    @Test
    @DisplayName("#152 确认清单不再把已知楼栋算作待办，canSign 与真实判定同源")
    fun confirmationRowsMarkKnownBuildingsAsAllowed() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                CourseScheduleItem(kcm = "课A", jasmc = "BX-210"),
                CourseScheduleItem(kcm = "课B", jasmc = "TY-101"),
            ),
        )
        val rows = RoomRegistry.builtIn().scanRoomVerdicts(schedule)
        val bx = rows.first { it.displayName == "BX-210" }
        assertTrue(bx.canSign, "已知楼栋开箱即用，不该被算成待定位")
        assertFalse(bx.confirmed, "但用户确实没点过图")
        assertEquals(RoomVerdictSource.BUILDING_PREFIX, bx.source)
        val ty = rows.first { it.displayName == "TY-101" }
        assertFalse(ty.canSign, "未知地点仍然不可签")
        assertNull(ty.coords, "未知地点没有坐标")
    }

    @Test
    @DisplayName("待配教室命中时拒绝盲签，并把教室名原样交出去")
    fun pendingRoomBlocksBlindSign() {
        val registry = RoomRegistry.of(
            rooms = listOf(RoomRule.Pending(jasmc = "TY-101")),
            fallback = FallbackRule(enabled = true, latitude = 30.0, longitude = 103.0),
        )
        val verdict = registry.verdict("TY-101", allowFallback = true)
        assertFalse(verdict.canSign, "待配教室必须拒绝盲签，实际 " + verdict)
        assertEquals(RoomRejectReason.PENDING_ROOM, verdict.rejectReason)
        assertEquals("TY-101", verdict.displayName)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("scanCases")
    @DisplayName("自动扫描：未登记地点逐个列出（含无分隔符代码），仅忽略空白")
    fun scanMatchesContract(name: String, theory: List<CourseScheduleItem>, change: List<CourseScheduleItem>, expected: List<String>) {
        val got = SampleRooms.registry().scanPendingRooms(SemesterSchedule(theory, change))
        assertEquals(expected, got, name)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("coordCases")
    @DisplayName("gcjToWgs / wgsToGcj / offsetMeters：与原型 Mars-datum 常数逐位一致")
    fun coordMatchesContract(name: String, lat: Double, lng: Double, expectedLat: Double, expectedLng: Double, expectedOffset: Double) {
        val wgs = CoordTransform.gcjToWgs(lat, lng)
        assertEquals(expectedLat, wgs.latitude, TOLERANCE, name + " / gcjToWgs.lat")
        assertEquals(expectedLng, wgs.longitude, TOLERANCE, name + " / gcjToWgs.lng")
        val offset = CoordTransform.offsetMeters(lat, lng, wgs.latitude, wgs.longitude)
        assertEquals(expectedOffset, offset, 0.05, name + " / offsetMeters")
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("wgsCases")
    @DisplayName("wgsToGcj：与原型同一套常数算出的期望值逐位一致")
    fun wgsToGcjMatchesContract(name: String, lat: Double, lng: Double, expectedLat: Double, expectedLng: Double) {
        val gcj = CoordTransform.wgsToGcj(lat, lng)
        assertEquals(expectedLat, gcj.latitude, TOLERANCE, name + " / wgsToGcj.lat")
        assertEquals(expectedLng, gcj.longitude, TOLERANCE, name + " / wgsToGcj.lng")
    }

    @Test
    @DisplayName("境外坐标原样返回，境内偏移在 300~800 米量级")
    fun outOfChinaPassthrough() {
        val tokyo = CoordTransform.gcjToWgs(35.6812, 139.7671)
        assertEquals(35.6812, tokyo.latitude, 0.0)
        assertEquals(139.7671, tokyo.longitude, 0.0)
        val campus = CoordTransform.gcjToWgs(30.56815, 103.96942)
        val offset = CoordTransform.offsetMeters(30.56815, 103.96942, campus.latitude, campus.longitude)
        assertTrue(offset in 300.0..800.0, "境内纠偏偏移应在 300~800 米量级，实际 " + offset)
    }

    @Test
    @DisplayName("契约向量不是空集合（防止契约被清空）")
    fun fixtureIsNotEmpty() {
        assertTrue(fixture.arr("syntheticMatchCases").size >= 10)
        assertTrue(fixture.arr("fallbackCases").size >= 4)
        assertTrue(fixture.arr("autoScanCases").size >= 4)
        assertTrue(fixture.arr("builtInRooms").size >= 20)
        assertTrue(fixture.obj("coordTransform").arr("cases").size >= 5)
    }

    private fun syntheticRegistry(): RoomRegistry {
        val synthetic = fixture.obj("syntheticConfig")
        val rooms = synthetic.arr("rooms").map { element ->
            val obj = element as JsonObject
            RoomRule.Configured(
                jasmc = obj.str("jasmc"),
                jasdm = obj.optStr("jasdm").orEmpty(),
                latitude = obj.double("latitude"),
                longitude = obj.double("longitude"),
                accuracy = obj.int("accuracy"),
                verified = obj.boolean("verified"),
            )
        }
        val fallbackJson = synthetic.obj("fallback")
        val fallback = FallbackRule(
            enabled = fallbackJson.boolean("enabled"),
            latitude = fallbackJson.double("latitude"),
            longitude = fallbackJson.double("longitude"),
            accuracy = fallbackJson.int("accuracy"),
        )
        return RoomRegistry.of(rooms, fallback, confirmedRooms = rooms.map { it.jasmc }.toSet())
    }

    // ------------------------------------------------------------------
    // 字母前缀 -> 楼栋（用户 2026-12-01 给的 11 条对照）与「确认后才签」
    // ------------------------------------------------------------------

    @Test
    @DisplayName("楼栋表与契约逐字段一致（前缀 / 中文名 / 别名 / buildings.js 坐标）")
    fun buildingTableMatchesFixture() {
        val expected = fixture.arr("buildings").map { it as JsonObject }
        val actual = BuildingRegistry.all
        assertEquals(expected.size, actual.size, "楼栋数量与契约不一致")
        expected.forEachIndexed { index, want ->
            val got = actual[index]
            assertEquals(want.str("prefix"), got.prefix, "第 " + index + " 个点位的前缀")
            assertEquals(want.str("name"), got.name, got.name + " 的名字")
            assertEquals(want.double("latitude"), got.latitude, got.name + " 的纬度")
            assertEquals(want.double("longitude"), got.longitude, got.name + " 的经度")
            val aliases = (want["aliases"] as? kotlinx.serialization.json.JsonArray)
                ?.map { (it as JsonPrimitive).content }.orEmpty()
            assertEquals(aliases, got.aliases, got.name + " 的别名")
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("prefixCases")
    @DisplayName("前缀查楼栋：大小写不敏感、前缀全等、中文与未知前缀不猜")
    fun prefixMatchesContract(name: String, location: String, expectedBuilding: String?) {
        assertEquals(expectedBuilding, BuildingRegistry.match(location)?.name, name)
    }

    @Test
    @DisplayName("#160 已知楼栋无论历史确认与否均走预设楼栋坐标")
    fun knownBuildingIgnoresConfirmationState() {
        // #152 曾让确认后的 BX-202 走旧的可签单间路径；#160 收口为内置 15 栋不可被历史确认覆盖。
        val unconfirmed = SampleRooms.registry()
        val estimate = unconfirmed.verdict("BX-202", allowFallback = true)
        assertTrue(estimate.canSign, "已知楼栋未确认也要能签，实际 " + estimate)
        assertEquals(RoomVerdictSource.BUILDING_PREFIX, estimate.source)
        assertEquals("博学楼", estimate.buildingName)

        val confirmed = RoomRegistry.of(
            rooms = unconfirmed.rooms,
            fallback = unconfirmed.fallback,
            confirmedRooms = setOf(" bx-202 "),
        )
        val stillBuilding = confirmed.verdict("BX-202", allowFallback = false)
        assertTrue(stillBuilding.canSign, "即使旧记录写过确认，内置楼栋仍须走预设点，实际 " + stillBuilding)
        assertEquals(RoomVerdictSource.BUILDING_PREFIX, stillBuilding.source)
        assertEquals("博学楼", stillBuilding.buildingName)
    }

    @Test
    @DisplayName("没有覆盖的已知楼栋教室按前缀落到楼栋坐标，直接提交地图原始 WGS-84 点")
    fun prefixProposalUsesBuildingEstimate() {
        // 心韵楼还没有实测/用户确认覆盖点，用来看「没有 submitOverride 时回退原始点」。
        val verdict = SampleRooms.registry().verdict("XY-301", allowFallback = true)
        assertTrue(verdict.canSign, "已知楼栋必须放行，实际 " + verdict)
        assertEquals(RoomVerdictSource.BUILDING_PREFIX, verdict.source)
        assertEquals("XY-301", verdict.displayName)
        assertEquals("心韵楼", verdict.buildingName)
        // 2026-12-04 实签反证后：地图原始点就是可提交的 WGS-84，不再做 GCJ→WGS 纠偏。
        assertEquals(30.5648323, verdict.coords!!.latitude, 1e-9)
        assertEquals(103.9712397, verdict.coords.longitude, 1e-9)
        assertTrue(
            CampusMap.distanceMeters(
                30.5648323, 103.9712397,
                verdict.coords.latitude, verdict.coords.longitude,
            ) < 1.0,
            "提交点必须是地图原始点，不能再平移 367 米",
        )
    }

    @Test
    @DisplayName("前缀查不到楼栋时不猜：兜底开着走兜底，关着拒绝盲签")
    fun unknownPrefixDoesNotGuess() {
        val registry = SampleRooms.registry()
        val withFallback = registry.verdict("QQ-101", allowFallback = true)
        assertEquals(RoomVerdictSource.FALLBACK, withFallback.source, "未知前缀 + 允许兜底 -> 兜底")
        assertTrue(withFallback.canSign)
        val withoutFallback = registry.verdict("QQ-101", allowFallback = false)
        assertEquals(RoomVerdictSource.UNMATCHED, withoutFallback.source, "未知前缀 + 禁兜底 -> 拒绝盲签")
        assertFalse(withoutFallback.canSign)
        assertNull(BuildingRegistry.match("MY-101"), "MY 不该因为 M 在册就被当成明德楼")
    }

    @Test
    @DisplayName("确认清单覆盖课表全部教室，含内置未确认与前缀推测")
    fun confirmationScanCoversWholeSchedule() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                CourseScheduleItem(kcm = "课A", jasmc = "BX-202"),
                CourseScheduleItem(kcm = "课B", jasmc = "zy-301"),
                CourseScheduleItem(kcm = "课C", jasmc = "QQ-101"),
            ),
        )
        val rows = SampleRooms.registry().scanRoomVerdicts(schedule)
        assertEquals(listOf("BX-202", "QQ-101", "zy-301"), rows.map { it.displayName })
        assertTrue(rows.none { it.confirmed }, "内置表默认一间都没确认")
        // 未确认的已知楼栋不以「教室表里的旧坐标」为准，而是落到内置楼栋坐标（#152）。
        assertEquals(RoomVerdictSource.BUILDING_PREFIX, rows[0].source)
        assertEquals(RoomVerdictSource.UNMATCHED, rows[1].source)
        assertNull(rows[1].coords, "未知楼栋没有坐标，只能地图选点")
        assertEquals(RoomVerdictSource.BUILDING_PREFIX, rows[2].source)
        assertEquals("智远楼", rows[2].buildingName)
    }

    companion object {

        private const val TOLERANCE = 1e-9

        private val fixture = ContractFixtures.loadAndroid("room_scan_cases.json")

        private fun course(element: kotlinx.serialization.json.JsonElement): CourseScheduleItem {
            val obj = element as JsonObject
            return CourseScheduleItem(
                kcm = obj.optStr("kcm").orEmpty(),
                kbid = obj.optStr("kbid").orEmpty(),
                jxbid = obj.optStr("jxbid").orEmpty(),
                kssj = obj.optStr("kssj").orEmpty(),
                jssj = obj.optStr("jssj").orEmpty(),
                jasmc = obj.optStr("jasmc").orEmpty(),
                jasdm = obj.optStr("jasdm"),
            )
        }

        @JvmStatic
        fun matchCases(): Stream<Arguments> = fixture.arr("syntheticMatchCases").map { element ->
            val case = element as JsonObject
            Arguments.of(
                case.str("name"),
                case.str("location"),
                case.optStr("source") ?: "jasmc",
                case.obj("expected").optStr("roomName"),
            )
        }.stream()

        @JvmStatic
        fun fallbackCases(): Stream<Arguments> = fixture.arr("fallbackCases").map { element ->
            val case = element as JsonObject
            val expected = case.obj("expected")
            Arguments.of(
                case.str("name"),
                case.str("location"),
                case.boolean("allowFallback"),
                case.boolean("fallbackEnabled"),
                expected.optStr("roomName"),
                expected.optDouble("latitude"),
                expected.optDouble("longitude"),
                expected.optInt("accuracy"),
            )
        }.stream()

        @JvmStatic
        fun prefixCases(): Stream<Arguments> = fixture.arr("prefixCases").map { element ->
            val case = element as JsonObject
            Arguments.of(case.str("name"), case.str("location"), case.optStr("expectedBuilding"))
        }.stream()

        @JvmStatic
        fun builtinCases(): Stream<Arguments> = fixture.arr("builtinRoomCases").map { element ->
            val case = element as JsonObject
            Arguments.of(
                case.str("name"),
                case.str("location"),
                case.obj("expected").optStr("roomName"),
            )
        }.stream()

        @JvmStatic
        fun scanCases(): Stream<Arguments> = fixture.arr("autoScanCases").map { element ->
            val case = element as JsonObject
            val schedule = case.obj("schedule")
            val theory = (schedule["theorySchedule"] as? kotlinx.serialization.json.JsonArray)
                ?.map { course(it) } ?: emptyList()
            val change = (schedule["changeSchedule"] as? kotlinx.serialization.json.JsonArray)
                ?.map { course(it) } ?: emptyList()
            val expected = case.obj("expected").arr("pendingRooms")
                .map { (it as JsonPrimitive).content }
            Arguments.of(case.str("name"), theory, change, expected)
        }.stream()

        @JvmStatic
        fun coordCases(): Stream<Arguments> = fixture.obj("coordTransform").arr("cases").map { element ->
            val case = element as JsonObject
            val expected = case.obj("expectedGcjToWgs")
            Arguments.of(
                case.str("name"),
                (case["lat"] as JsonPrimitive).content.toDouble(),
                (case["lng"] as JsonPrimitive).content.toDouble(),
                (expected["lat"] as JsonPrimitive).content.toDouble(),
                (expected["lng"] as JsonPrimitive).content.toDouble(),
                (case["expectedOffsetMeters"] as JsonPrimitive).content.toDouble(),
            )
        }.stream()

        @JvmStatic
        fun wgsCases(): Stream<Arguments> = fixture.obj("coordTransform").arr("cases").map { element ->
            val case = element as JsonObject
            val expected = case.obj("expectedWgsToGcj")
            Arguments.of(
                case.str("name"),
                (case["lat"] as JsonPrimitive).content.toDouble(),
                (case["lng"] as JsonPrimitive).content.toDouble(),
                (expected["lat"] as JsonPrimitive).content.toDouble(),
                (expected["lng"] as JsonPrimitive).content.toDouble(),
            )
        }.stream()
    }
}
