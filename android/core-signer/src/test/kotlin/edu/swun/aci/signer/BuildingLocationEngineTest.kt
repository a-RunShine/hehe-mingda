package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * #160：教学楼位置判定引擎（15 预设优先 + 手动前缀/原名规则 + 整学期未匹配扫描）。
 */
class BuildingLocationEngineTest {

    @Test
    @DisplayName("canonicalPrefixOf：只从「连续 ASCII 字母 + (- 或空白) + 后续字符」提取规范化前缀")
    fun canonicalPrefixExtraction() {
        assertEquals("TY", RoomRegistry.canonicalPrefixOf("TY-101"))
        assertEquals("TY", RoomRegistry.canonicalPrefixOf("TY 203"))
        assertEquals("TY", RoomRegistry.canonicalPrefixOf("  ty-203  "))
        assertEquals("TY", RoomRegistry.canonicalPrefixOf("ty\t203"))
        assertEquals("TY", RoomRegistry.canonicalPrefixOf("TY　203"))
        assertEquals("TY", RoomRegistry.canonicalPrefixOf("TY - 203"))
        assertEquals("TY", RoomRegistry.canonicalPrefixOf("TY- 203"))
        assertEquals("TY", RoomRegistry.canonicalPrefixOf("　TY-101　"))

        assertNull(RoomRegistry.canonicalPrefixOf("ASLX1109"), "无分隔符代码不得提取成前缀规则")
        assertNull(RoomRegistry.canonicalPrefixOf("TY101"), "无分隔符不得提取成前缀规则")
        assertNull(RoomRegistry.canonicalPrefixOf("体育馆"), "纯中文不得提取前缀")
        assertNull(RoomRegistry.canonicalPrefixOf("TY-"), "分隔符后无后续字符不得提取前缀")
        assertNull(RoomRegistry.canonicalPrefixOf("TY"), "只有字母无分隔符与后续字符不得提取前缀")
        assertNull(RoomRegistry.canonicalPrefixOf("N9-101"), "数字截断后不是纯字母前缀+分隔符")
        assertNull(RoomRegistry.canonicalPrefixOf("   "))
    }

    @Test
    @DisplayName("bindingRuleOf：带分隔符出 PREFIX 键，纯中文与无分隔符代码出 EXACT_NAME 键")
    fun bindingRuleGranularity() {
        val ty1 = RoomRegistry.bindingRuleOf("TY-101")!!
        assertEquals(LocationBindingKind.PREFIX, ty1.kind)
        assertEquals("TY", ty1.key)
        assertEquals("TY-101", ty1.sampleLocation)

        val ty2 = RoomRegistry.bindingRuleOf("ty 203")!!
        assertEquals(LocationBindingKind.PREFIX, ty2.kind)
        assertEquals("TY", ty2.key)

        val gym = RoomRegistry.bindingRuleOf("体育馆")!!
        assertEquals(LocationBindingKind.EXACT_NAME, gym.kind)
        assertEquals("体育馆", gym.key)

        val code = RoomRegistry.bindingRuleOf("aslx1109")!!
        assertEquals(LocationBindingKind.EXACT_NAME, code.kind)
        assertEquals("ASLX1109", code.key)

        val parens = RoomRegistry.bindingRuleOf("学生活动中心（东）")!!
        assertEquals(LocationBindingKind.EXACT_NAME, parens.kind)
        assertEquals("学生活动中心(东)", parens.key)

        assertNull(RoomRegistry.bindingRuleOf("  "))
    }

    @Test
    @DisplayName("7 处刻意保留手选点位在无手动规则时全部保持未匹配且拒签")
    fun sevenCampusPointsStayUnmatchedWithoutManualRules() {
        val registry = RoomRegistry.builtIn()
        val unmappedPoints = listOf(
            "博才楼", "建筑学院", "体育馆", "室内运动中心", "南区看台西", "北区看台", "风雨球场",
        )
        for (point in unmappedPoints) {
            val verdict = registry.verdict(point, allowFallback = false)
            assertEquals(RoomVerdictSource.UNMATCHED, verdict.source, "$point 不得被自动猜中，实际 $verdict")
            assertEquals(RoomRejectReason.UNMATCHED, verdict.rejectReason, point)
            assertFalse(verdict.canSign, "$point 无手动绑定时必须拒签，实际 $verdict")
        }
    }

    @Test
    @DisplayName("存在 TY 前缀规则后，TY-101 / TY-203 / ty 203 全部通过，但 TYX-101 与 TY203 不误命中")
    fun prefixRuleMatchesSiblingsWithSeparatorOnly() {
        val registry = RoomRegistry.of(
            rooms = emptyList(),
            manualBindings = listOf(
                LocationBinding(
                    kind = LocationBindingKind.PREFIX,
                    key = "ty",
                    buildingName = "体育馆",
                    latitude = 30.5691,
                    longitude = 103.9615,
                ),
            ),
        )
        for (room in listOf("TY-101", "TY-203", "ty 203", "TY 305")) {
            val verdict = registry.verdict(room, allowFallback = false)
            assertEquals(RoomVerdictSource.MANUAL_BINDING, verdict.source, "$room 必须命中 TY 前缀规则，实际 $verdict")
            assertTrue(verdict.canSign, "$room 必须可签，实际 $verdict")
            assertEquals(30.5691, verdict.coords!!.latitude, 0.0)
            assertEquals(103.9615, verdict.coords.longitude, 0.0)
        }
        for (unrelated in listOf("TYX-101", "T-101", "TY203")) {
            val verdict = registry.verdict(unrelated, allowFallback = false)
            assertEquals(RoomVerdictSource.UNMATCHED, verdict.source, "$unrelated 不得误命中 TY 前缀规则，实际 $verdict")
            assertFalse(verdict.canSign)
        }
    }

    @Test
    @DisplayName("体育馆与 ASLX1109 仅原名绑定：只匹配自身规范化原名，ASLX1108 不误命中")
    fun exactNameBindingMatchesNormalizedNameOnly() {
        val registry = RoomRegistry.of(
            rooms = emptyList(),
            manualBindings = listOf(
                LocationBinding(
                    kind = LocationBindingKind.EXACT_NAME,
                    key = "体育馆",
                    buildingName = "体育馆",
                    latitude = 30.5691,
                    longitude = 103.9615,
                ),
                LocationBinding(
                    kind = LocationBindingKind.EXACT_NAME,
                    key = "ASLX1109",
                    buildingName = "博识楼",
                    latitude = 30.5684,
                    longitude = 103.9708,
                ),
                LocationBinding(
                    kind = LocationBindingKind.EXACT_NAME,
                    key = "学生活动中心（东）",
                    buildingName = "同辉堂",
                    latitude = 30.5676,
                    longitude = 103.9675,
                ),
            ),
        )
        val gymVerdict = registry.verdict("体育馆", allowFallback = false)
        assertTrue(gymVerdict.canSign)
        assertEquals(RoomVerdictSource.MANUAL_BINDING, gymVerdict.source)
        assertTrue(registry.verdict(" 体育馆 ", allowFallback = false).canSign)
        assertFalse(registry.verdict("体育馆副馆", allowFallback = false).canSign)

        assertTrue(registry.verdict("ASLX1109", allowFallback = false).canSign)
        assertTrue(registry.verdict("aslx1109", allowFallback = false).canSign)
        assertFalse(registry.verdict("ASLX1108", allowFallback = false).canSign)

        assertTrue(registry.verdict("学生活动中心(东)", allowFallback = false).canSign)
    }

    @Test
    @DisplayName("内置 15 栋即使用户配置里混入手动规则或旧单间坐标也永远不被覆盖")
    fun predefinedFifteenAlwaysWinOverManualRulesAndLegacyRooms() {
        val bs = BuildingRegistry.all.first { it.name == "博识楼" }
        val qyt = BuildingRegistry.all.first { it.name == "群言堂" }
        val registry = RoomRegistry.of(
            rooms = listOf(
                RoomRule.Configured("BS-241", latitude = 30.1, longitude = 103.1, verified = true),
            ),
            confirmedRooms = setOf("BS-241"),
            manualBindings = listOf(
                LocationBinding(
                    kind = LocationBindingKind.PREFIX,
                    key = "BS",
                    buildingName = "错误楼",
                    latitude = 30.2,
                    longitude = 103.2,
                ),
                LocationBinding(
                    kind = LocationBindingKind.EXACT_NAME,
                    key = "群言堂",
                    buildingName = "错误楼",
                    latitude = 30.3,
                    longitude = 103.3,
                ),
            ),
        )
        val bsVerdict = registry.verdict("BS-241", allowFallback = false)
        assertEquals(RoomVerdictSource.BUILDING_PREFIX, bsVerdict.source)
        assertEquals("博识楼", bsVerdict.buildingName)
        assertEquals(bs.submitLatitude, bsVerdict.coords!!.latitude, 1e-12)
        assertEquals(bs.submitLongitude, bsVerdict.coords.longitude, 1e-12)

        val qytVerdict = registry.verdict("群言堂", allowFallback = false)
        assertEquals(RoomVerdictSource.BUILDING_PREFIX, qytVerdict.source)
        assertEquals("群言堂", qytVerdict.buildingName)
        assertEquals(qyt.submitLatitude, qytVerdict.coords!!.latitude, 1e-12)
        assertEquals(qyt.submitLongitude, qytVerdict.coords.longitude, 1e-12)
    }

    @Test
    @DisplayName("整学期扫描：检出 7 处未收录点位 + TY-101 + ASLX1109 及建议粒度，并按楼去重已自动匹配楼栋")
    fun wholeSemesterScanDetectsUnmatchedAndDedupesBuiltins() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                CourseScheduleItem(kcm = "课1", jasmc = "BS-241", skxq = 1, zcmc = "1周"),
                CourseScheduleItem(kcm = "课2", jasmc = "bs-226", skxq = 2, zcmc = "5周"),
                CourseScheduleItem(kcm = "课3", jasmc = "田径场（南区）", skxq = 3, zcmc = "10周"),
                CourseScheduleItem(kcm = "课4", jasmc = "TY-101", skxq = 4, zcmc = "16周"),
                CourseScheduleItem(kcm = "课5", jasmc = "ASLX1109", skxq = 5, zcmc = "20周"),
                CourseScheduleItem(kcm = "课6", jasmc = "博才楼", skxq = 6, zcmc = "20周"),
                CourseScheduleItem(kcm = "课7", jasmc = "建筑学院", skxq = 7, zcmc = "20周"),
                CourseScheduleItem(kcm = "课8", jasmc = "体育馆", skxq = 4, zcmc = "1-16周"),
                CourseScheduleItem(kcm = "课9", jasmc = "   ", skxq = 1, zcmc = "1周"),
            ),
            changeSchedule = listOf(
                CourseScheduleItem(kcm = "调1", jasmc = "南区看台东", skxq = 4, zcmc = "12周"),
                CourseScheduleItem(kcm = "调2", jasmc = "室内运动中心", skxq = 5, zcmc = "14周"),
                CourseScheduleItem(kcm = "调3", jasmc = "南区看台西", skxq = 6, zcmc = "15周"),
                CourseScheduleItem(kcm = "调4", jasmc = "北区看台", skxq = 7, zcmc = "16周"),
                CourseScheduleItem(kcm = "调5", jasmc = "风雨球场", skxq = 7, zcmc = "18周"),
                CourseScheduleItem(kcm = "调6", jasmc = "ty-101", skxq = 2, zcmc = "19周"),
            ),
        )
        // 即使自动值守关闭，也不影响整学期扫描。
        val coldConfig = SignerConfig.builtIn().copy(dutyEnabled = false)
        val scan = coldConfig.roomRegistry().scanSemesterLocations(schedule)

        assertTrue(scan.hasUnmatched)
        assertEquals(
            setOf("TY-101", "ASLX1109", "博才楼", "建筑学院", "体育馆", "室内运动中心", "南区看台西", "北区看台", "风雨球场"),
            scan.unmatched.map { it.originalName }.toSet(),
        )
        val ty = scan.unmatched.single { it.originalName == "TY-101" }
        assertEquals(LocationBindingKind.PREFIX, ty.suggestedRule.kind)
        assertEquals("TY", ty.suggestedRule.key)
        assertEquals(2, ty.courseCount, "TY-101 与 ty-101 应合并计数")

        val aslx = scan.unmatched.single { it.originalName == "ASLX1109" }
        assertEquals(LocationBindingKind.EXACT_NAME, aslx.suggestedRule.kind)
        assertEquals("ASLX1109", aslx.suggestedRule.key)

        for (venue in listOf("博才楼", "建筑学院", "体育馆", "室内运动中心", "南区看台西", "北区看台", "风雨球场")) {
            val row = scan.unmatched.single { it.originalName == venue }
            assertEquals(LocationBindingKind.EXACT_NAME, row.suggestedRule.kind, venue)
        }

        // 只包含课表里实际用到的 2 栋预设楼栋，并且合并同类项（BS-241 + bs-226 -> 博识楼；田径场（南区）+ 南区看台东 -> 南区看台东）。
        assertEquals(listOf("博识楼", "南区看台东"), scan.matchedBuildings.map { it.building.name })
        val bs = scan.matchedBuildings.single { it.building.name == "博识楼" }
        assertEquals(listOf("BS-241", "bs-226"), bs.locations)
        assertEquals(2, bs.courseCount)
        val southEast = scan.matchedBuildings.single { it.building.name == "南区看台东" }
        assertEquals(2, southEast.courseCount)
    }

    @Test
    @DisplayName("整学期扫描在绑定 TY 前缀与 ASLX1109 原名后实时收敛，未绑定的 ASLX1108 仍留在未匹配")
    fun wholeSemesterScanUpdatesAfterManualBindings() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                CourseScheduleItem(kcm = "课1", jasmc = "TY-101"),
                CourseScheduleItem(kcm = "课2", jasmc = "TY 203"),
                CourseScheduleItem(kcm = "课3", jasmc = "ASLX1109"),
                CourseScheduleItem(kcm = "课4", jasmc = "ASLX1108"),
                CourseScheduleItem(kcm = "课5", jasmc = "BX-109"),
            ),
        )
        val boundConfig = SignerConfig.builtIn().copy(
            dutyEnabled = false,
            manualBindings = listOf(
                LocationBinding(
                    kind = LocationBindingKind.PREFIX,
                    key = "TY",
                    buildingName = "体育馆",
                    latitude = 30.5691,
                    longitude = 103.9615,
                ),
                LocationBinding(
                    kind = LocationBindingKind.EXACT_NAME,
                    key = "ASLX1109",
                    buildingName = "博识楼",
                    latitude = 30.5684,
                    longitude = 103.9708,
                ),
            ),
        )
        val scan = boundConfig.roomRegistry().scanSemesterLocations(schedule)
        assertEquals(listOf("ASLX1108"), scan.unmatched.map { it.originalName })
        assertEquals(setOf("TY-101", "TY 203", "ASLX1109"), scan.manualMatched.map { it.originalName }.toSet())
        assertEquals(listOf("博学楼"), scan.matchedBuildings.map { it.building.name })
    }

    @Test
    @DisplayName("红证明：判定与配置指纹必须对实际输入敏感，而非恒放行或忽略手动绑定变更")
    fun redProofEngineAndVersionAreInputSensitive() {
        val emptyRegistry = RoomRegistry.builtIn()
        assertEquals(RoomVerdictSource.BUILDING_PREFIX, emptyRegistry.verdict("BS-241", allowFallback = false).source)
        // 把前缀从 BS 改成未知前缀 TY，结果必须立刻从内置来源切为未匹配。
        assertEquals(RoomVerdictSource.UNMATCHED, emptyRegistry.verdict("TY-241", allowFallback = false).source)

        val base = SignerConfig.builtIn()
        val withBinding = base.copy(
            manualBindings = listOf(
                LocationBinding(
                    kind = LocationBindingKind.PREFIX,
                    key = "TY",
                    buildingName = "体育馆",
                    latitude = 30.5691,
                    longitude = 103.9615,
                ),
            ),
        )
        assertTrue(base.roomVersion() != withBinding.roomVersion(), "新增手动绑定后 roomVersion 必须变化以解除告警节流")
    }
}
