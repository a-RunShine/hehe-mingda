package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * #204：位置判定单一值 [RoomVerdict] 的黄金判定矩阵。
 *
 * [RoomVerdict] 是唯一的位置判定入口；矩阵逐条锁死来源、可签性、坐标、楼栋名、拒签原因
 * 与绑定建议，使「行为不变」可以脱离真机证明。
 *
 * 覆盖：内置 15 处、手动绑定 7 处、未匹配（兜底开/关）、待配、旧未确认教室、空地点。
 */
class RoomVerdictMatrixTest {

    // ---- 夹具（唯一来源见 [VerdictFixture]） ---------------------------------

    private fun sampleFor(building: Building): String = VerdictFixture.sampleFor(building)

    private val manualPoints: List<Pair<String, SignCoordinates>> = VerdictFixture.manualPoints

    private fun manuallyBoundRegistry(): RoomRegistry = RoomRegistry.of(
        rooms = emptyList(),
        // 矩阵口径保留楼名，用来验证界面能展示它（重放口径用空串，见 [VerdictFixture]）。
        manualBindings = VerdictFixture.manualBindings { it },
    )

    private val enabledFallback = FallbackRule(
        enabled = true,
        latitude = 30.1,
        longitude = 103.1,
        accuracy = 25,
    )

    // ---- 15 处内置 ------------------------------------------------------------

    @Test
    @DisplayName("黄金矩阵：15 处内置教学楼/场馆全部为内置来源、可签、取楼栋提交坐标")
    fun allFifteenBuiltIns() {
        val registry = RoomRegistry.builtIn()
        assertEquals(15, BuildingRegistry.all.size, "内置点位必须仍是 15 处")

        for (building in BuildingRegistry.all) {
            val location = sampleFor(building)
            val verdict = registry.verdict(location, allowFallback = false)

            assertEquals(RoomVerdictSource.BUILDING_PREFIX, verdict.source, location)
            assertTrue(verdict.canSign, location)
            assertEquals(building.name, verdict.buildingName, location)
            assertEquals(building.coords().latitude, verdict.coords!!.latitude, 0.0, location)
            assertEquals(building.coords().longitude, verdict.coords.longitude, 0.0, location)
            assertEquals(building.coords().accuracy, verdict.coords.accuracy, location)
            assertNull(verdict.rejectReason, location)
            assertNull(verdict.suggestion, location)
            assertNull(verdict.binding, location)
            assertFalse(verdict.verified, location)
            assertFalse(verdict.confirmed, location)
            assertEquals(location, verdict.displayName, location)
        }
    }

    @Test
    @DisplayName("黄金矩阵：坐标基准按实签/用户确认证据逐栋冻结（10 个覆盖点 + H 原始点）")
    fun adrCoordinatesFrozen() {
        val registry = RoomRegistry.builtIn()
        val expected = listOf(
            Triple("BS-241", 30.567822 to 103.97127, "博识楼"),
            Triple("BX-210", 30.568142 to 103.969406, "博学楼"),
            Triple("BW-201", 30.568222 to 103.96968, "博闻楼"),
            Triple("M-222", 30.565224 to 103.968895, "明德楼"),
            Triple("H-302", 30.565329 to 103.968814, "慧智楼"),
            Triple("ZY-301", 30.565598 to 103.966995, "智远楼"),
            Triple("JZ-105", 30.568842 to 103.970604, "电子信息学院"),
            Triple("SY-201", 30.565691 to 103.9718, "神韵楼"),
            Triple("WY-101", 30.56525 to 103.97188, "舞韵楼"),
            Triple("QY-103", 30.565195 to 103.97135, "琴韵楼"),
            Triple("群言堂", 30.564669 to 103.96982, "群言堂"),
        )
        for ((sample, coords, name) in expected) {
            val verdict = registry.verdict(sample, allowFallback = false)
            assertEquals(name, verdict.buildingName, sample)
            assertEquals(coords.first, verdict.coords!!.latitude, 0.0, sample)
            assertEquals(coords.second, verdict.coords.longitude, 0.0, sample)
        }
    }

    // ---- 7 处手动绑定 ---------------------------------------------------------

    @Test
    @DisplayName("黄金矩阵：7 处手动绑定全部为手动来源、可签、取绑定坐标")
    fun sevenManualBindings() {
        val registry = manuallyBoundRegistry()
        assertEquals(7, manualPoints.size)

        manualPoints.forEachIndexed { index, (location, expected) ->
            val verdict = registry.verdict(location, allowFallback = false)

            assertEquals(RoomVerdictSource.MANUAL_BINDING, verdict.source, location)
            assertTrue(verdict.canSign, location)
            assertEquals(location, verdict.buildingName, location)
            assertEquals(expected.latitude, verdict.coords!!.latitude, 0.0, location)
            assertEquals(expected.longitude, verdict.coords.longitude, 0.0, location)
            assertEquals(expected.accuracy, verdict.coords.accuracy, location)
            assertNull(verdict.rejectReason, location)
            assertNull(verdict.suggestion, location)
            assertEquals(index % 2 == 0, verdict.verified, location)
            assertTrue(verdict.confirmed, "$location 手动绑定视为已确认")
            assertEquals(location, verdict.displayName, location)
            assertEquals(LocationBindingKind.EXACT_NAME, verdict.binding!!.kind, location)
            assertEquals(location, verdict.binding.key, location)
        }
    }

    // ---- 未匹配 / 兜底 --------------------------------------------------------

    @Test
    @DisplayName("黄金矩阵：未匹配且兜底关闭 -> 拒签、无坐标、建议前缀绑定")
    fun unmatchedWithoutFallback() {
        val registry = RoomRegistry.of(rooms = emptyList())
        val verdict = registry.verdict("TY-101", allowFallback = true)

        assertEquals(RoomVerdictSource.UNMATCHED, verdict.source)
        assertFalse(verdict.canSign)
        assertNull(verdict.coords)
        assertNull(verdict.buildingName)
        assertEquals(RoomRejectReason.UNMATCHED, verdict.rejectReason)
        assertEquals(LocationBindingKind.PREFIX, verdict.suggestion!!.kind)
        assertEquals("TY", verdict.suggestion.key)
        assertEquals("TY-101", verdict.displayName)
        assertNull(verdict.binding, "未匹配不带命中规则")
        assertFalse(verdict.verified)
        assertFalse(verdict.confirmed)
    }

    @Test
    @DisplayName("黄金矩阵：未匹配但兜底开启且允许 -> 兜底来源、可签、取兜底坐标")
    fun unmatchedWithFallbackAllowed() {
        val registry = RoomRegistry.of(rooms = emptyList(), fallback = enabledFallback)
        val verdict = registry.verdict("TY-101", allowFallback = true)

        assertEquals(RoomVerdictSource.FALLBACK, verdict.source)
        assertTrue(verdict.canSign)
        assertEquals(30.1, verdict.coords!!.latitude, 0.0)
        assertEquals(103.1, verdict.coords.longitude, 0.0)
        assertEquals(25, verdict.coords.accuracy)
        assertNull(verdict.buildingName)
        assertNull(verdict.rejectReason)
        assertNull(verdict.suggestion, "兜底可签时不再提示绑定建议")
        assertEquals("TY-101", verdict.displayName)
    }

    @Test
    @DisplayName("黄金矩阵：兜底开启但用户不允许 -> 与兜底关闭同判拒签")
    fun fallbackEnabledButNotAllowed() {
        val registry = RoomRegistry.of(rooms = emptyList(), fallback = enabledFallback)
        val verdict = registry.verdict("TY-101", allowFallback = false)

        assertEquals(RoomVerdictSource.UNMATCHED, verdict.source)
        assertFalse(verdict.canSign)
        assertNull(verdict.coords)
        assertEquals(RoomRejectReason.UNMATCHED, verdict.rejectReason)
        assertEquals("TY", verdict.suggestion!!.key)
    }

    // ---- 待配 ----------------------------------------------------------------

    @Test
    @DisplayName("黄金矩阵：待配教室 -> 拒签、无坐标、原因为待配、建议前缀绑定")
    fun pendingRoom() {
        val registry = RoomRegistry.of(rooms = listOf(RoomRule.Pending("TY-101")))
        val verdict = registry.verdict("TY-101", allowFallback = false)

        assertEquals(RoomVerdictSource.UNMATCHED, verdict.source)
        assertFalse(verdict.canSign)
        assertNull(verdict.coords)
        assertNull(verdict.buildingName)
        assertEquals(RoomRejectReason.PENDING_ROOM, verdict.rejectReason)
        assertEquals(LocationBindingKind.PREFIX, verdict.suggestion!!.kind)
        assertEquals("TY", verdict.suggestion.key)
        assertEquals("TY-101", verdict.displayName)
        assertNull(verdict.binding, "待配教室不带命中规则")
        assertFalse(verdict.confirmed)
    }

    @Test
    @DisplayName("黄金矩阵：待配优先于兜底，即使兜底开启也不签")
    fun pendingRoomBeatsFallback() {
        val registry = RoomRegistry.of(
            rooms = listOf(RoomRule.Pending("TY-101")),
            fallback = enabledFallback,
        )
        val verdict = registry.verdict("TY-101", allowFallback = true)

        assertEquals(RoomRejectReason.PENDING_ROOM, verdict.rejectReason)
        assertFalse(verdict.canSign)
        assertNull(verdict.coords)
    }

    // ---- 旧未确认教室 --------------------------------------------------------

    @Test
    @DisplayName("黄金矩阵：旧教室表未确认 -> 保留坐标展示、拒签、原因为旧单间未确认")
    fun legacyUnconfirmedRoom() {
        val registry = RoomRegistry.of(
            rooms = listOf(
                RoomRule.Configured("ASLX1109", latitude = 30.5684, longitude = 103.9708, verified = true),
            ),
            confirmedRooms = emptySet(),
        )
        val verdict = registry.verdict("ASLX1109", allowFallback = false)

        assertEquals(RoomVerdictSource.ROOM_TABLE, verdict.source)
        assertFalse(verdict.canSign)
        assertEquals(30.5684, verdict.coords!!.latitude, 0.0)
        assertEquals(103.9708, verdict.coords.longitude, 0.0)
        assertNull(verdict.buildingName)
        assertEquals(RoomRejectReason.UNCONFIRMED_LEGACY, verdict.rejectReason)
        assertNull(verdict.suggestion)
        assertNull(verdict.binding, "旧单间未确认不带命中规则")
        assertTrue(verdict.verified)
        assertFalse(verdict.confirmed)
        assertEquals("ASLX1109", verdict.displayName)
    }

    @Test
    @DisplayName("黄金矩阵：旧教室确认后转为手动来源并可签")
    fun legacyConfirmedRoomBecomesSignable() {
        val registry = RoomRegistry.of(
            rooms = listOf(
                RoomRule.Configured("ASLX1109", latitude = 30.5684, longitude = 103.9708, verified = true),
            ),
            confirmedRooms = setOf("ASLX1109"),
        )
        val verdict = registry.verdict("ASLX1109", allowFallback = false)

        assertEquals(RoomVerdictSource.MANUAL_BINDING, verdict.source)
        assertTrue(verdict.canSign)
        assertTrue(verdict.confirmed)
        assertNull(verdict.rejectReason)
        assertNull(verdict.suggestion)
        assertEquals(LocationBindingKind.EXACT_NAME, verdict.binding!!.kind)
        assertEquals("ASLX1109", verdict.binding.key)
        assertEquals(30.5684, verdict.coords!!.latitude, 0.0)
    }

    // ---- 空地点 --------------------------------------------------------------

    @Test
    @DisplayName("黄金矩阵：空地点 -> 未匹配来源、拒签、无建议（兜底关闭）")
    fun blankLocation() {
        val registry = RoomRegistry.builtIn()
        for (blank in listOf("", "   ", "　")) {
            val verdict = registry.verdict(blank, allowFallback = false)
            assertEquals(RoomVerdictSource.UNMATCHED, verdict.source, "blank=[$blank]")
            assertFalse(verdict.canSign, "blank=[$blank]")
            assertNull(verdict.coords, "blank=[$blank]")
            assertEquals(RoomRejectReason.UNMATCHED, verdict.rejectReason, "blank=[$blank]")
            assertNull(verdict.suggestion, "blank=[$blank]")
            assertNull(verdict.buildingName, "blank=[$blank]")
            assertEquals("", verdict.displayName, "blank=[$blank]")
        }
    }

    @Test
    @DisplayName("黄金矩阵：空地点在兜底开启且允许时沿用旧行为走兜底")
    fun blankLocationWithFallback() {
        val registry = RoomRegistry.of(rooms = emptyList(), fallback = enabledFallback)
        val verdict = registry.verdict("", allowFallback = true)

        assertEquals(RoomVerdictSource.FALLBACK, verdict.source)
        assertTrue(verdict.canSign)
        assertEquals(30.1, verdict.coords!!.latitude, 0.0)
    }

    // ---- 界面只读投影（#206） ---------------------------------------------------

    @Test
    @DisplayName("扫课表：scanRoomVerdicts 按输入名去重、按展示名排序，并保持判定字段")
    fun scanRoomVerdictsDedupesAndSorts() {
        val registry = RoomRegistry.of(
            rooms = listOf(
                RoomRule.Configured("ASLX1109", latitude = 30.5684, longitude = 103.9708, verified = true),
                RoomRule.Configured("ASLX1108", latitude = 30.5683, longitude = 103.9707, verified = false),
                RoomRule.Pending("TY-101"),
            ),
            confirmedRooms = setOf("ASLX1109"),
        )
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                CourseScheduleItem(kcm = "a", jasmc = "TY-101"),
                CourseScheduleItem(kcm = "b", jasmc = "ASLX1109"),
                CourseScheduleItem(kcm = "c", jasmc = "ASLX1108"),
                CourseScheduleItem(kcm = "d", jasmc = "BS-241"),
                CourseScheduleItem(kcm = "e", jasmc = " ty-101 "),
            ),
        )

        val verdicts = registry.scanRoomVerdicts(schedule)

        // 按输入名去重、按展示名排序，五节课收敛成四行。
        assertEquals(listOf("ASLX1108", "ASLX1109", "BS-241", "TY-101"), verdicts.map { it.displayName })
        assertEquals(
            listOf(
                RoomVerdictSource.ROOM_TABLE, // ASLX1108：旧单间未确认
                RoomVerdictSource.MANUAL_BINDING, // ASLX1109：旧单间已确认 -> 命中仅原名规则
                RoomVerdictSource.BUILDING_PREFIX, // BS-241：内置
                RoomVerdictSource.UNMATCHED, // TY-101：待配
            ),
            verdicts.map { it.source },
        )
        assertEquals(
            listOf(false, true, true, false),
            verdicts.map { it.canSign },
        )
        assertEquals(
            listOf<Pair<LocationBindingKind?, String?>?>(
                null, // ASLX1108：旧单间未确认
                LocationBindingKind.EXACT_NAME to "ASLX1109", // 旧单间已确认 -> 命中仅原名规则
                null, // BS-241：内置
                null, // TY-101：待配
            ),
            verdicts.map { verdict -> verdict.binding?.let { it.kind to it.key } },
        )
    }
}
