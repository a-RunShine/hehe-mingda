package edu.swun.aci.signer

import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * #209：位置判定的行为等价验收（真实课表重放）。
 *
 * 基线来自重构前的 `origin/main@61b1301`，在那个提交上用旧的
 * `decide()` / `allows()` / `confirmationsOf()` / `resolveLocation()` 把每个地点压成
 * `verdict_replay_baseline.json`（fixture：`fix11_union.json`，15 处真实地点 + 合成边界，
 * 地点 × 兜底开/关共 80 条）。本测试用重构后的 [RoomRegistry.verdict] 重算同一批输入，
 * 逐字段比对，任何差异都会带上地点、字段、基线值与新值一起报出。
 *
 * 覆盖 #203 冻结的边界：15 处内置教学楼/场馆、7 处手动绑定、未匹配、待配、旧未确认教室、
 * 兜底开/关、空地点。
 */
class VerdictReplayTest {

    private val fixture = ContractFixtures.loadAndroid("fix11_union.json")
    private val baseline = ContractFixtures.loadAndroid("verdict_replay_baseline.json")

    // ---- 与基线生成器完全一致的输入 ------------------------------------------

    /** 真实课表：fix11 的 theory 与 courseInfo 并集后，所有去空白地点名。 */
    private fun realLocations(): List<String> {
        val theory = ScheduleJson.parseCourses(fixture.arr("theory"))
        val info = JsonPlain.toPlain(fixture["courseInfo"])
        val union = CourseSchedulePlanner.unionWithCourseInfo(
            SemesterSchedule(theorySchedule = theory, changeSchedule = emptyList()),
            info,
        )
        return union.schedule.items().map { trim(it.jasmc) }.filter { it.isNotEmpty() }
    }

    private fun sampleFor(building: Building): String = VerdictFixture.sampleFor(building)

    private val manualPoints: List<Pair<String, SignCoordinates>> = VerdictFixture.manualPoints

    /**
     * 两次运行共用同一份配置。
     *
     * 手动绑定不设 `buildingName`：旧的 [RoomDecision.Matched] 不携带楼名，规范值就是 null；
     * 这里对齐到同一口径，让重放比较的是判定字段本身（带标签的绑定另由 RoomVerdictMatrixTest 覆盖）。
     */
    private fun registry(): RoomRegistry = RoomRegistry.of(
        rooms = listOf(
            RoomRule.Configured("ASLX1109", latitude = 30.5684, longitude = 103.9708, verified = true),
            RoomRule.Pending("ZX-101"),
        ),
        fallback = FallbackRule(enabled = true, latitude = 30.1, longitude = 103.1, accuracy = 25),
        confirmedRooms = emptySet(),
        // 重放口径写空楼名：旧 [RoomDecision.Matched] 不携带楼名，规范值是 null。
        manualBindings = VerdictFixture.manualBindings(),
    )

    /** 真实课表地点 + 合成边界地点，去重后排序。 */
    private fun locations(): List<String> {
        val all = LinkedHashSet<String>()
        all += realLocations()
        all += BuildingRegistry.all.map { sampleFor(it) }
        all += manualPoints.map { it.first }
        all += listOf("TY-101", "ZX-101", "ASLX1109", "")
        return all.sorted()
    }

    private fun trim(location: String?): String =
        location?.trim { it.isWhitespace() || it == '\u00a0' || it == '\u3000' }.orEmpty()

    // ---- 规范 schema ----------------------------------------------------------

    private data class Canon(
        val location: String,
        val allowFallback: Boolean,
        val source: String,
        val canSign: Boolean,
        val coords: SignCoordinates?,
        val displayName: String,
        val buildingName: String?,
        val rejectReason: String?,
        val suggestion: LocationRuleSpec?,
        val confirmed: Boolean,
        val verified: Boolean,
        val binding: LocationRuleSpec?,
    )

    private fun newCanon(registry: RoomRegistry, raw: String, allowFallback: Boolean): Canon {
        val verdict = registry.verdict(raw, allowFallback)
        return Canon(
            location = verdict.rawLocation,
            allowFallback = allowFallback,
            source = verdict.source.name,
            canSign = verdict.canSign,
            coords = verdict.coords,
            displayName = verdict.displayName,
            buildingName = verdict.buildingName,
            rejectReason = verdict.rejectReason?.name,
            suggestion = verdict.suggestion,
            confirmed = verdict.confirmed,
            verified = verdict.verified,
            binding = verdict.binding,
        )
    }

    // ---- 重放 ----------------------------------------------------------------

    @Test
    @DisplayName("真实课表重放：每个地点 × 兜底开/关的判定与重构前逐字段一致")
    fun replayMatchesBaseline() {
        assertEquals("fix11_union.json", baseline.str("fixture"), "基线 JSON 绑定的 fixture 变了")
        assertEquals("61b1301", baseline.str("baselineCommit"), "基线提交变了")
        assertEquals(1, baseline.int("schemaVersion"), "基线 schema 版本变了")

        val derivedLocations = locations()
        val baselineCases = baseline.arr("cases").map { it as JsonObject }

        // 基线头部的数字必须能被重算（CODING_STANDARDS #6）：真实课表地点数、
        // 重放地点总数与 case 数都从当前输入重新推导，不允许留下没人验证的数字。
        // realLocationCount 记的是去重后的地点数（同一间教室可能被多门课使用），
        // 与真实课表的排课条数不是一回事。
        assertEquals(
            baseline.int("realLocationCount"),
            realLocations().distinct().size,
            "基线 realLocationCount 与 fixture 实际解析出的真实地点数不一致",
        )
        assertEquals(
            baseline.int("locationCount"),
            derivedLocations.size,
            "基线 locationCount 与实际重放地点数不一致",
        )
        assertEquals(
            baseline.int("caseCount"),
            baselineCases.size,
            "基线 caseCount 与 cases 实际条数不一致",
        )

        // 两次运行必须看到同一批地点；集合不等说明 fixture 解析/合并在两个提交间变了。
        assertEquals(
            derivedLocations.toSet(),
            baselineCases.map { it.str("location") }.toSet(),
            "重放地点集合与基线不一致（fixture 或合成集变化）",
        )
        assertEquals(derivedLocations.size * 2, baselineCases.size, "基线 case 数应为 地点数 × 2")

        val index = baselineCases.associateBy { it.str("location") to it.boolean("allowFallback") }
        val registry = registry()
        val diffs = mutableListOf<String>()
        val actualByKey = LinkedHashMap<Pair<String, Boolean>, Canon>()

        // #341 / #345 有意变更：基线来自 61b1301。2026-12-08 起，凡是
        // BuildingRegistry 带 submitOverride 的楼栋（BS/BX/BW/M/ZY/JZ/SY/WY/QY/群言堂）
        // 都改用了实测或用户确认点；这些地点只有 coords 两字段与基线不同，其余字段
        // 仍必须逐字段一致。取证见 docs/investigation/bx109-not-in-scope-2026-12-08.md
        // 与 docs/investigation/builtin-default-points-2026-12-08.md。
        for (location in derivedLocations) {
            for (allowFallback in listOf(false, true)) {
                val expected = index[location to allowFallback]
                    ?: error("基线缺少 case：地点「$location」兜底=$allowFallback")
                val actual = newCanon(registry, location, allowFallback)
                actualByKey[location to allowFallback] = actual
                val caseDiffs = compare(expected, actual)
                val building = BuildingRegistry.match(location)
                val intentional = building
                    ?.takeIf { it.submitOverride != null && actual.source == RoomVerdictSource.BUILDING_PREFIX.name }
                    ?.submitOverride
                if (intentional == null) {
                    diffs += caseDiffs
                } else {
                    assertEquals(intentional.latitude, actual.coords!!.latitude, 0.0, "$location 的 #341 覆盖纬度")
                    assertEquals(intentional.longitude, actual.coords.longitude, 0.0, "$location 的 #341 覆盖经度")
                    diffs += caseDiffs.filterNot {
                        it.contains("字段 coords.latitude") || it.contains("字段 coords.longitude")
                    }
                }
            }
        }

        assertTrue(
            diffs.isEmpty(),
            "重放发现 " + diffs.size + " 处差异（重构前后判定不一致）：\n" + diffs.joinToString("\n"),
        )

        assertBoundaries(actualByKey)
    }

    @Test
    @DisplayName("自证会红：注入差异后比较必须报出地点与字段")
    fun comparisonDetectsInjectedDifference() {
        val registry = registry()
        val cases = baseline.arr("cases").map { it as JsonObject }
        fun expectedAt(location: String, allowFallback: Boolean): JsonObject =
            cases.single { it.str("location") == location && it.boolean("allowFallback") == allowFallback }

        // 未注入：真实结果与基线一致，比较必须为空。
        // 用没有覆盖的慧智楼代表名：覆盖楼栋已经有意改过坐标，不再适合做零差异样本。
        val base = expectedAt("H-101", false)
        val actual = newCanon(registry, "H-101", false)
        assertTrue(compare(base, actual).isEmpty(), "未注入时不应有差异")

        // 逐字段注入一个必被抓的差异，断言消息同时带上字段与地点。
        val injected = listOf(
            "canSign" to actual.copy(canSign = !actual.canSign),
            "coords.latitude" to actual.copy(
                coords = actual.coords!!.copy(latitude = actual.coords.latitude + 0.001),
            ),
            "source" to actual.copy(source = "FALLBACK"),
            "displayName" to actual.copy(displayName = actual.displayName + "X"),
            "verified" to actual.copy(verified = !actual.verified),
        )
        for ((field, mutated) in injected) {
            val diffs = compare(base, mutated)
            assertTrue(diffs.any { it.contains("字段 $field") }, "注入 $field 差异未被抓到，实际：$diffs")
            assertTrue(diffs.any { it.contains("H-101") }, "差异消息必须带地点，实际：$diffs")
        }

        // 规则对象（suggestion / binding）的差异也要能抓到。
        val suggestionBase = expectedAt("TY-101", false)
        val suggestionActual = newCanon(registry, "TY-101", false)
        val suggestionMutated = suggestionActual.copy(
            suggestion = suggestionActual.suggestion!!.copy(key = "ZZ"),
        )
        assertTrue(
            compare(suggestionBase, suggestionMutated).any { it.contains("suggestion.key") },
            "注入 suggestion.key 差异未被抓到",
        )

        val manualLocation = manualPoints.first().first
        val bindingBase = expectedAt(manualLocation, false)
        val bindingActual = newCanon(registry, manualLocation, false)
        val bindingMutated = bindingActual.copy(
            binding = bindingActual.binding!!.copy(key = "别的名字"),
        )
        assertTrue(
            compare(bindingBase, bindingMutated).any { it.contains("binding.key") },
            "注入 binding.key 差异未被抓到",
        )
    }

    /**
     * 纯比较：返回全部差异；空列表 = 逐字段一致。
     *
     * [comparisonDetectsInjectedDifference] 注入必被抓的样本，证明它确实会红。
     */
    private fun compare(expected: JsonObject, actual: Canon): List<String> {
        val location = expected.str("location")
        val allowFallback = expected.boolean("allowFallback")
        val diffs = mutableListOf<String>()
        fun fail(field: String, before: Any?, after: Any?) {
            diffs += "地点「$location」兜底=$allowFallback 字段 $field：基线=$before 新值=$after"
        }

        if (expected.str("source") != actual.source) fail("source", expected.str("source"), actual.source)
        if (expected.boolean("canSign") != actual.canSign) {
            fail("canSign", expected.boolean("canSign"), actual.canSign)
        }
        compareCoords(expected.optObj("coords"), actual.coords, ::fail)
        if (expected.str("displayName") != actual.displayName) {
            fail("displayName", expected.str("displayName"), actual.displayName)
        }
        if (expected.optStr("buildingName") != actual.buildingName) {
            fail("buildingName", expected.optStr("buildingName"), actual.buildingName)
        }
        if (expected.optStr("rejectReason") != actual.rejectReason) {
            fail("rejectReason", expected.optStr("rejectReason"), actual.rejectReason)
        }
        compareRule(
            field = "suggestion",
            expected = expected.optObj("suggestion"),
            actual = actual.suggestion,
            withSample = true,
            fail = ::fail,
        )
        if (expected.boolean("confirmed") != actual.confirmed) {
            fail("confirmed", expected.boolean("confirmed"), actual.confirmed)
        }
        if (expected.boolean("verified") != actual.verified) {
            fail("verified", expected.boolean("verified"), actual.verified)
        }
        compareRule(
            field = "binding",
            expected = expected.optObj("binding"),
            actual = actual.binding,
            withSample = false,
            fail = ::fail,
        )
        return diffs
    }

    private fun compareCoords(
        expected: JsonObject?,
        actual: SignCoordinates?,
        fail: (String, Any?, Any?) -> Unit,
    ) {
        if (expected == null || actual == null) {
            if (expected != null || actual != null) fail("coords", expected, actual)
            return
        }
        if (expected.double("latitude") != actual.latitude) {
            fail("coords.latitude", expected.double("latitude"), actual.latitude)
        }
        if (expected.double("longitude") != actual.longitude) {
            fail("coords.longitude", expected.double("longitude"), actual.longitude)
        }
        if (expected.int("accuracy") != actual.accuracy) {
            fail("coords.accuracy", expected.int("accuracy"), actual.accuracy)
        }
    }

    private fun compareRule(
        field: String,
        expected: JsonObject?,
        actual: LocationRuleSpec?,
        withSample: Boolean,
        fail: (String, Any?, Any?) -> Unit,
    ) {
        if (expected == null || actual == null) {
            if (expected != null || actual != null) fail(field, expected, actual)
            return
        }
        if (expected.str("kind") != actual.kind.name) fail("$field.kind", expected.str("kind"), actual.kind.name)
        if (expected.str("key") != actual.key) fail("$field.key", expected.str("key"), actual.key)
        if (withSample && expected.str("sample") != actual.sampleLocation) {
            fail("$field.sample", expected.str("sample"), actual.sampleLocation)
        }
    }

    /** 冻结边界的显式断言：15 + 7、兜底开关、待配、旧未确认、空地点。 */
    private fun assertBoundaries(actual: Map<Pair<String, Boolean>, Canon>) {
        fun at(location: String, allowFallback: Boolean): Canon =
            actual[location to allowFallback] ?: error("缺少结果：地点「$location」兜底=$allowFallback")

        // 15 处内置：每栋取一个代表教室，两档兜底都应为内置来源且可签。
        assertEquals(15, BuildingRegistry.all.size, "内置点位必须仍是 15 处")
        for (building in BuildingRegistry.all) {
            val location = sampleFor(building)
            for (allowFallback in listOf(false, true)) {
                val canon = at(location, allowFallback)
                assertEquals(RoomVerdictSource.BUILDING_PREFIX.name, canon.source, "$location 内置来源")
                assertTrue(canon.canSign, "$location 可签")
                assertEquals(building.name, canon.buildingName, "$location 楼栋名")
                assertEquals(building.coords().latitude, canon.coords!!.latitude, 0.0, location)
                assertEquals(building.coords().longitude, canon.coords.longitude, 0.0, location)
            }
        }

        // 7 处手动绑定：两档兜底都应为手动来源、可签、取绑定坐标。
        assertEquals(7, manualPoints.size, "手动绑定点位必须仍是 7 处")
        manualPoints.forEachIndexed { index, (location, coords) ->
            for (allowFallback in listOf(false, true)) {
                val canon = at(location, allowFallback)
                assertEquals(RoomVerdictSource.MANUAL_BINDING.name, canon.source, "$location 手动来源")
                assertTrue(canon.canSign, "$location 可签")
                assertEquals(coords.latitude, canon.coords!!.latitude, 0.0, location)
                assertEquals(coords.longitude, canon.coords.longitude, 0.0, location)
                assertEquals(index % 2 == 0, canon.verified, "$location verified")
                assertTrue(canon.confirmed, "$location 手动绑定视为已确认")
                assertEquals(LocationBindingKind.EXACT_NAME.name, canon.binding!!.kind.name, location)
            }
        }

        // 兜底开关：未匹配地点关闭时拒签，打开时走兜底。
        val unmatchedOff = at("TY-101", false)
        assertEquals(RoomVerdictSource.UNMATCHED.name, unmatchedOff.source)
        assertFalse(unmatchedOff.canSign)
        assertNull(unmatchedOff.coords)
        assertEquals(RoomRejectReason.UNMATCHED.name, unmatchedOff.rejectReason)
        assertEquals(LocationBindingKind.PREFIX, unmatchedOff.suggestion!!.kind)
        assertEquals("TY", unmatchedOff.suggestion.key)

        val unmatchedOn = at("TY-101", true)
        assertEquals(RoomVerdictSource.FALLBACK.name, unmatchedOn.source)
        assertTrue(unmatchedOn.canSign)
        assertEquals(30.1, unmatchedOn.coords!!.latitude, 0.0)
        assertEquals(103.1, unmatchedOn.coords.longitude, 0.0)
        assertEquals(25, unmatchedOn.coords.accuracy)

        // 待配优先于兜底：两档都拒签。
        for (allowFallback in listOf(false, true)) {
            val pending = at("ZX-101", allowFallback)
            assertEquals(RoomVerdictSource.UNMATCHED.name, pending.source)
            assertFalse(pending.canSign, "待配兜底=$allowFallback 仍拒签")
            assertNull(pending.coords)
            assertEquals(RoomRejectReason.PENDING_ROOM.name, pending.rejectReason)
            assertEquals(LocationBindingKind.PREFIX, pending.suggestion!!.kind)
        }

        // 旧未确认教室：保留坐标展示，两档都拒签。
        for (allowFallback in listOf(false, true)) {
            val legacy = at("ASLX1109", allowFallback)
            assertEquals(RoomVerdictSource.ROOM_TABLE.name, legacy.source)
            assertFalse(legacy.canSign, "旧未确认教室兜底=$allowFallback 仍拒签")
            assertEquals(30.5684, legacy.coords!!.latitude, 0.0)
            assertEquals(RoomRejectReason.UNCONFIRMED_LEGACY.name, legacy.rejectReason)
            assertNull(legacy.suggestion)
        }

        // 空地点：关闭时未匹配无建议；打开时沿用旧行为走兜底。
        val blankOff = at("", false)
        assertEquals(RoomVerdictSource.UNMATCHED.name, blankOff.source)
        assertFalse(blankOff.canSign)
        assertEquals(RoomRejectReason.UNMATCHED.name, blankOff.rejectReason)
        assertNull(blankOff.suggestion)
        assertEquals("", blankOff.displayName)

        val blankOn = at("", true)
        assertEquals(RoomVerdictSource.FALLBACK.name, blankOn.source)
        assertTrue(blankOn.canSign)
    }
}
