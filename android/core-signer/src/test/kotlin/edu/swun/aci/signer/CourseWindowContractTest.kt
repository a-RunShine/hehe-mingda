package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.stream.Stream

/** 可签时段与排期共享契约（fixture: `tests/fixtures/contract/course_window_cases.json`）。 */
class CourseWindowContractTest {

    private val fixture = ContractFixtures.load("course_window_cases.json")

    private val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    @Test
    @DisplayName("契约配置的 beforeMinutes / afterMinutes 与 Python config 一致")
    fun windowConfigMatchesSharedConfig() {
        val config = fixture.obj("windowConfig")
        assertEquals(10, config.int("beforeMinutes"))
        assertEquals(5, config.int("afterMinutes"))
        assertEquals(config.int("beforeMinutes"), CourseSchedulePlanner.DEFAULT_BEFORE_MINUTES)
        assertEquals(config.int("afterMinutes"), CourseSchedulePlanner.DEFAULT_AFTER_MINUTES)
    }

    @Test
    @DisplayName("computeCases / spanCases / enrichCases 都不是空集合（防止契约被清空）")
    fun fixtureIsNotEmpty() {
        assertNotNull(fixture.arr("computeCases"))
        assert(fixture.arr("computeCases").size >= 10)
        assert(fixture.arr("spanCases").size >= 5)
        assert(fixture.arr("enrichCases").size >= 4)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("computeCases")
    @DisplayName("computeCourseWindow：缓冲分钟、边界等号、跨零点、非法时间 -> null")
    fun computeWindowMatchesContract(name: String, course: CourseScheduleItem, now: LocalDateTime, expected: CourseWindow?) {
        val got = CourseSchedulePlanner.computeWindow(course, now)
        assertEquals(expected, got, name)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("spanCases")
    @DisplayName("buildWindowSpans：排序、按可签时段合并、合并后才施加 wakeLead、输出字段白名单")
    fun buildWindowSpansMatchesContract(name: String, courses: List<CourseScheduleItem>, now: LocalDateTime, wakeLead: Int, mergeGap: Int, expected: List<WindowSpan>) {
        val got = CourseSchedulePlanner.buildWindowSpans(
            courses, now,
            wakeLeadMinutes = wakeLead,
            mergeGapMinutes = mergeGap,
            // 出厂配置的教室表是空的（内置表已删），窗口里的 room 字段只有查表才有值，
            // 所以这里显式给一张有内容的夹具表，断言的 SpanCourse.room 才不是 null。
            registry = SampleRooms.registry(),
        )
        assertEquals(expected, got, name)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("enrichCases")
    @DisplayName("enrichCoursesWithInfo：四键 / jxbid / kch+kxh 三级命中，未命中保留原时段")
    fun enrichCoursesMatchesContract(
        name: String,
        courses: List<CourseScheduleItem>,
        info: List<Map<String, Any?>>,
        expected: List<CourseScheduleItem>,
        expectedUnmatched: Int,
    ) {
        val got = CourseSchedulePlanner.enrichCourses(courses, info)
        assertEquals(expected.map { it.toTimes() }, got.courses.map { it.toTimes() }, name)
        assertEquals(expectedUnmatched, got.unmatchedKeys.size, name + " / 未匹配数量")
    }

    /** `CourseScheduleItem` 的时段字符串（唯一被 enrich 改写的字段）。 */
    private fun CourseScheduleItem.toTimes(): Pair<String, String> = kssj to jssj

    companion object {

        private val FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

        private val fixture = ContractFixtures.load("course_window_cases.json")

        private fun parseLocal(text: String): LocalDateTime = LocalDateTime.parse(text, FORMAT)

        private fun course(json: kotlinx.serialization.json.JsonObject): CourseScheduleItem =
            CourseScheduleItem(
                kcm = json.optStr("kcm").orEmpty(),
                kbid = json.optStr("kbid").orEmpty(),
                jxbid = json.optStr("jxbid").orEmpty(),
                kssj = json.optStr("kssj").orEmpty(),
                jssj = json.optStr("jssj").orEmpty(),
                jasmc = json.optStr("jasmc").orEmpty(),
                skxq = json.optInt("skxq") ?: 0,
                ksjc = json.text("ksjc"),
                jsjc = json.text("jsjc"),
                kch = json.text("kch"),
                kxh = json.text("kxh"),
            )

        private fun window(json: kotlinx.serialization.json.JsonObject?): CourseWindow? {
            if (json == null) return null
            return CourseWindow(parseLocal(json.str("start")), parseLocal(json.str("stop")))
        }

        @JvmStatic
        fun computeCases(): Stream<org.junit.jupiter.params.provider.Arguments> =
            fixture.arr("computeCases").map { element ->
                val case = element as kotlinx.serialization.json.JsonObject
                val expected = case.optObj("expected")
                org.junit.jupiter.params.provider.Arguments.of(
                    case.str("name"),
                    course(case.obj("course")),
                    parseLocal(case.str("now")),
                    window(expected),
                )
            }.stream()

        @JvmStatic
        fun spanCases(): Stream<org.junit.jupiter.params.provider.Arguments> =
            fixture.arr("spanCases").map { element ->
                val case = element as kotlinx.serialization.json.JsonObject
                val courses = case.arr("courses").map { course(it as kotlinx.serialization.json.JsonObject) }
                val expected = case.arr("expected").map { span ->
                    val obj = span as kotlinx.serialization.json.JsonObject
                    WindowSpan(
                        wakeAt = parseLocal(obj.str("wakeAt")),
                        stopAt = parseLocal(obj.str("stopAt")),
                        courses = obj.arr("courses").map { courseEntry ->
                            val entry = courseEntry as kotlinx.serialization.json.JsonObject
                            SpanCourse(
                                kcm = entry.optStr("kcm").orEmpty(),
                                kbid = entry.optStr("kbid").orEmpty(),
                                jxbid = entry.optStr("jxbid").orEmpty(),
                                kssj = entry.optStr("kssj").orEmpty(),
                                jssj = entry.optStr("jssj").orEmpty(),
                                jasmc = entry.optStr("jasmc").orEmpty(),
                                // Python 侧向量仍写 region（片区 id）；安卓的 room 就是命中的教室名。
                                room = entry.optStr("room") ?: entry.optStr("jasmc"),
                            )
                        },
                    )
                }
                org.junit.jupiter.params.provider.Arguments.of(
                    case.str("name"), courses, parseLocal(case.str("now")),
                    case.int("wakeLeadMinutes"), case.int("mergeGapMinutes"), expected,
                )
            }.stream()

        @JvmStatic
        fun enrichCases(): Stream<org.junit.jupiter.params.provider.Arguments> =
            fixture.arr("enrichCases").map { element ->
                val case = element as kotlinx.serialization.json.JsonObject
                val courses = case.arr("courses").map { course(it as kotlinx.serialization.json.JsonObject) }
                val info = case.arr("courseInfo").map { it.toPlainValue() as Map<String, Any?> }
                val expected = case.arr("expected").map { course(it as kotlinx.serialization.json.JsonObject) }
                org.junit.jupiter.params.provider.Arguments.of(
                    case.str("name"), courses, info, expected, case.int("expectedUnmatchedCount"),
                )
            }.stream()
    }
}
