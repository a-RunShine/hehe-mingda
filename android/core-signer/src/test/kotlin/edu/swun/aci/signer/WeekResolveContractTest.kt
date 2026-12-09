package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlinx.serialization.json.JsonObject
import java.util.stream.Stream

/** 教学周解析共享契约（fixture: `tests/fixtures/contract/week_resolve_cases.json`）。 */
class WeekResolveContractTest {

    @Test
    @DisplayName("周次契约来源枚举必须恰好是三种")
    fun sourceValuesMatchEnum() {
        val declared = fixture.arr("sourceValues").map { (it as kotlinx.serialization.json.JsonPrimitive).content }
        assertEquals(WeekResolution.Source.entries.map { it.name }, declared)
    }

    @Test
    @DisplayName("契约用例不是空集合（防止契约被清空）")
    fun fixtureIsNotEmpty() {
        assertNotNull(fixture.arr("cases"))
        assertTrue(fixture.arr("cases").size >= 20)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    @DisplayName("resolveCourseWeeks：单双周 / 区间 / 混写 / 位图兜底 / 非法分段")
    fun resolveMatchesContract(name: String, zcmc: String?, skzc: String?, expected: ExpectedWeeks) {
        val got = WeekResolver.resolve(
            CourseScheduleItem(kcm = "合成课程", kbid = "KB-W", jxbid = "JXB-W", zcmc = zcmc, skzc = skzc),
        )
        assertEquals(expected.weeks, got.weeks.sorted(), name)
        assertEquals(expected.hadWarning, got.warnings.isNotEmpty(), name + " / 告警可见性")
        assertEquals(expected.source, got.source.name, name + " / 周次来源")
    }

    @Test
    @DisplayName("告警文案带课表定位，但绝不带身份字段")
    fun warningsCarryScheduleIdentityOnly() {
        val resolution = WeekResolver.resolve(
            CourseScheduleItem(kcm = "合成课程", kbid = "KB-W", jxbid = "JXB-W", zcmc = "0周"),
        )
        assertTrue(resolution.warnings.isNotEmpty())
        val joined = resolution.warnings.joinToString(" | ")
        assertTrue(joined.contains("KB-W"), joined)
        assertTrue(joined.contains("JXB-W"), joined)
        for (forbidden in listOf("xh", "xm", "209900000001")) {
            assertTrue(!joined.contains(forbidden), "告警里出现了身份字段 " + forbidden + "：" + joined)
        }
    }

    /** fixture 里的一条期望值。 */
    data class ExpectedWeeks(val weeks: List<Int>, val hadWarning: Boolean, val source: String)

    companion object {

        private val fixture = ContractFixtures.load("week_resolve_cases.json")

        @JvmStatic
        fun cases(): Stream<Arguments> = fixture.arr("cases").map { element ->
            val case = element as JsonObject
            val expected = case.obj("expected")
            Arguments.of(
                case.str("name"),
                case.optStr("zcmc"),
                case.optStr("skzc"),
                ExpectedWeeks(
                    weeks = expected.arr("weeks").map { (it as kotlinx.serialization.json.JsonPrimitive).content.toInt() },
                    hadWarning = expected.boolean("hadWarning"),
                    source = expected.str("source"),
                ),
            )
        }.stream()
    }
}
