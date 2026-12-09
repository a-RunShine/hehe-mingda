package edu.swun.aci.signer

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.util.stream.Stream

/** 健康分类、签到详情与活动选择共享契约（fixture: `tests/fixtures/contract/probe_classify_cases.json`）。 */
class ProbeClassifyContractTest {

    @Test
    @DisplayName("四态枚举的线上值与契约声明一致")
    fun healthStatesMatchFixture() {
        val declared = fixture.arr("healthStates").map { (it as JsonPrimitive).content }
        assertEquals(HealthState.entries.map { it.name }, declared)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("probeCases")
    @DisplayName("classifyProbeResponse：11 条优先级分支逐条对齐")
    fun probeMatchesContract(name: String, response: ProbeResponse, expected: String) {
        val got = ProbeClassifier.classify(response)
        assertEquals(expected, got.state.name, name + " / " + got.detail)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("detailCases")
    @DisplayName("querySigninDetail：SIGNED / UNSIGNED / INVALID（布尔 true 陷阱 fail closed）")
    fun signinDetailMatchesContract(name: String, data: Any?, ok: Boolean, err: String, expected: SigninDetailVerdict) {
        val got = SigninDetail.normalize(data, ok = ok, err = err)
        assertEquals(expected.state, SigninDetail.stateNameOf(got), name)
        assertEquals(expected.signStatus, got.signStatus, name)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("lessonCases")
    @DisplayName("queryCurrentLesson：isEnd != true 里取 createTime 最新")
    fun lessonMatchesContract(name: String, data: Any?, expectedActivityId: String?) {
        val got = CurrentActivitySelector.select(data)
        assertEquals(expectedActivityId, got?.activityId, name)
    }

    /** fixture 里的 querySigninDetail 期望值。 */
    data class SigninDetailVerdict(val state: String, val signStatus: Int?)

    companion object {

        private val fixture = ContractFixtures.load("probe_classify_cases.json")

        private fun plain(element: JsonElement?): Any? = JsonPlain.toPlain(element)

        @JvmStatic
        fun probeCases(): Stream<Arguments> = fixture.arr("probeCases").map { element ->
            val case = element as JsonObject
            val response = case.obj("response")
            val statusElement = response["status"]
            val status = if (statusElement == null || statusElement is JsonNull) null else (statusElement as JsonPrimitive).content.toInt()
            val probe = ProbeResponse(
                status = status,
                json = (response["json"] as? JsonObject)?.let { plain(it) as Map<String, Any?> },
                raw = (response["raw"] as? JsonPrimitive)?.takeIf { it.isString }?.content,
                exc = (response["exc"] as? JsonPrimitive)?.takeIf { it.isString }?.content,
                requireUser = case.boolean("requireUser"),
            )
            Arguments.of(case.str("name"), probe, case.obj("expected").str("state"))
        }.stream()

        @JvmStatic
        fun detailCases(): Stream<Arguments> = fixture.arr("signinDetailCases").map { element ->
            val case = element as JsonObject
            val expected = case.obj("expected")
            Arguments.of(
                case.str("name"),
                plain(case["data"]),
                case.boolean("ok"),
                case.optStr("error").orEmpty(),
                SigninDetailVerdict(
                    state = expected.str("state"),
                    signStatus = expected.optInt("signStatus"),
                ),
            )
        }.stream()

        @JvmStatic
        fun lessonCases(): Stream<Arguments> = fixture.arr("lessonCases").map { element ->
            val case = element as JsonObject
            Arguments.of(
                case.str("name"),
                plain(case["data"]),
                case.obj("expected").optStr("activityId"),
            )
        }.stream()
    }
}
