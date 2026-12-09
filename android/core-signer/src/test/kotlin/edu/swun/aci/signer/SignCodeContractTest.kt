package edu.swun.aci.signer

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.util.stream.Stream

/** 签到码与 TOTP 共享契约（fixture: `tests/fixtures/contract/sign_code_cases.json`）。 */
class SignCodeContractTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("codeCases")
    @DisplayName("resolveSignCode：GENERAL / SCAN / NUMBER 的 code 与来源")
    fun resolveMatchesContract(name: String, signinType: String, detail: Map<String, Any?>, activityId: String, expected: String, expectedSource: String) {
        val got = SignCodeResolver.resolve(
            signinType = signinType,
            detail = detail,
            activityId = activityId,
            epochSeconds = TOTP_EPOCH,
        )
        assertEquals(expected, got.code, name + " / code")
        assertEquals(expectedSource, got.source.name, name + " / source")
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("totpCases")
    @DisplayName("TOTP：RFC 6238 HMAC-SHA1 4 位零填充，周期来自 refreshInterval")
    fun totpMatchesContract(name: String, secret: String, period: Int, epochSeconds: Long, expected: String) {
        val got = Totp.generate(secret, period, epochSeconds)
        assertEquals(expected, got, name)
        assertEquals(4, got.length, name + " / 必须是 4 位")
        assertTrue(got.all { it.isDigit() }, name + " / 必须全是数字：" + got)
    }

    @Test
    @DisplayName("TOTP 在同一时间片内相同、跨时间片改变（不是恒等式）")
    fun totpIsStableWithinPeriodAndChangesAcross() {
        val secret = fixture.str("testOnlySecret")
        val base = 1764115200L
        assertEquals(Totp.generate(secret, 30, base), Totp.generate(secret, 30, base + 29))
        val across = (1..10).map { Totp.generate(secret, 30, base + 30L * it) }.toSet()
        assertTrue(across.size > 1, "十个连续时间片全都相同 —— 这不像哈希：" + across)
    }

    @Test
    @DisplayName("提交体字段固定为 activityId/accuracy/latitude/longitude/code/mac")
    fun signRequestFields() {
        for (case in fixture.arr("signRequestCases")) {
            val obj = case as JsonObject
            val expected = obj.obj("expected")
            val room = obj.optObj("room") ?: obj.obj("region")
            val resolved = SignCodeResolver.resolve(
                signinType = obj.str("signinType"),
                detail = plain(obj.obj("detail")) as Map<String, Any?>,
                activityId = obj.str("activityId"),
                epochSeconds = TOTP_EPOCH,
            )
            val payload = SignRequestBuilder.build(
                activityId = obj.str("activityId"),
                code = resolved.code,
                coords = SignCoordinates(
                    latitude = (room["latitude"] as JsonPrimitive).content.toDouble(),
                    longitude = (room["longitude"] as JsonPrimitive).content.toDouble(),
                    accuracy = (room["accuracy"] as JsonPrimitive).content.toInt(),
                ),
                deviceId = obj.str("deviceId"),
            )
            assertEquals(plain(expected), payload, obj.str("name"))
        }
    }

    @Test
    @DisplayName("checkAllowSign 查询串：参数名、顺序与可选参数逐字一致")
    fun checkAllowSignQuery() {
        for (case in fixture.arr("checkAllowSignCases")) {
            val obj = case as JsonObject
            val courseJson = obj.obj("course")
            val course = CourseScheduleItem(
                kbid = courseJson.text("kbid"),
                jxbid = courseJson.text("jxbid"),
                skxq = courseJson.optInt("skxq") ?: 0,
                ksjc = courseJson.text("ksjc"),
                jsjc = courseJson.text("jsjc"),
            )
            val coordsJson = obj.optObj("coords")
            val coords = coordsJson?.let {
                SignCoordinates(
                    latitude = (it["latitude"] as JsonPrimitive).content.toDouble(),
                    longitude = (it["longitude"] as JsonPrimitive).content.toDouble(),
                    accuracy = (it["accuracy"] as JsonPrimitive).content.toInt(),
                )
            }
            val got = SignRequestBuilder.checkAllowSignQuery(
                course = course,
                week = obj.int("week"),
                coords = coords,
                activityId = obj.optStr("activityId"),
            )
            assertEquals(obj.str("expected"), got, obj.str("name"))
        }
    }

    @Test
    @DisplayName("契约向量不是空集合（防止契约被清空）")
    fun fixtureIsNotEmpty() {
        assertNotNull(fixture.arr("codeCases"))
        assertTrue(fixture.arr("codeCases").size >= 15)
        assertTrue(fixture.arr("totpCases").size >= 6)
    }

    companion object {

        /** 契约里的固定时间片（TOTP 只依赖它，不读墙钟）。 */
        private const val TOTP_EPOCH: Long = 1764115200L

        private val fixture = ContractFixtures.load("sign_code_cases.json")

        private fun plain(element: kotlinx.serialization.json.JsonElement?): Any? = JsonPlain.toPlain(element)

        @JvmStatic
        fun codeCases(): Stream<Arguments> = fixture.arr("codeCases").map { element ->
            val case = element as JsonObject
            val expected = case.obj("expected")
            Arguments.of(
                case.str("name"),
                case.str("signinType"),
                plain(case.obj("detail")) as Map<String, Any?>,
                case.str("activityId"),
                expected.str("code"),
                expected.str("source"),
            )
        }.stream()

        @JvmStatic
        fun totpCases(): Stream<Arguments> = fixture.arr("totpCases").map { element ->
            val case = element as JsonObject
            Arguments.of(
                case.str("name"),
                case.str("secret"),
                case.int("periodSeconds"),
                case.int("epochSeconds").toLong(),
                case.str("expected"),
            )
        }.stream()
    }
}
