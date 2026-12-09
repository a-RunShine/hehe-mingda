package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/**
 * 四态分类的契约测试。逐条对齐 `tools/signer.py:classify_probe_response`
 * （Python 侧的 sample 在 `tools/test_poll_outcome.py`）。
 *
 * 这些用例是「iOS/Android/Python 三端行为一致」的唯一证据：只要有一端改了判定，
 * 这里必须红。
 */
class ProbeClassifierTest {

    @Test
    @DisplayName("HTTP 412 判为瑞数拦截（可重试，不是会话失效）")
    fun http412IsRushiBlocked() {
        val r = ProbeClassifier.classify(ProbeResponse(status = 412))
        assertEquals(HealthState.RUSHI_BLOCKED, r.state)
        assertTrue(r.state.retryable)
        assertFalse(r.state.needsHuman)
    }

    @Test
    @DisplayName("HTTP 400 空体判为瑞数拦截（指纹不匹配）")
    fun emptyBody400IsRushiBlocked() {
        assertEquals(
            HealthState.RUSHI_BLOCKED,
            ProbeClassifier.classify(ProbeResponse(status = 400, raw = "")).state,
        )
        assertEquals(
            HealthState.RUSHI_BLOCKED,
            ProbeClassifier.classify(ProbeResponse(status = 400, raw = "   ")).state,
        )
    }

    @Test
    @DisplayName("400 但正文非空 -> 不是空体，不能误判成瑞数拦截")
    fun nonEmptyBody400IsNotRushiBlocked() {
        val r = ProbeClassifier.classify(ProbeResponse(status = 400, raw = "bad request"))
        assertEquals(HealthState.API_ERROR, r.state)
    }

    @Test
    @DisplayName("fetch 传输层异常（status=-1 / null）判为瑞数拦截并带上 exc")
    fun fetchExceptionIsRushiBlocked() {
        val r = ProbeClassifier.classify(
            ProbeResponse(status = -1, exc = "TypeError: Failed to fetch"),
        )
        assertEquals(HealthState.RUSHI_BLOCKED, r.state)
        assertTrue(r.detail.contains("Failed to fetch"))

        assertEquals(
            HealthState.RUSHI_BLOCKED,
            ProbeClassifier.classify(ProbeResponse(status = null)).state,
        )
    }

    @ParameterizedTest(name = "HTTP {0} -> {1}")
    @MethodSource("authFailureStatuses")
    fun redirectAndAuthStatusesAreSessionExpired(status: Int) {
        assertEquals(
            HealthState.SESSION_EXPIRED,
            ProbeClassifier.classify(ProbeResponse(status = status, raw = "")).state,
        )
    }

    @Test
    @DisplayName("跳回 CAS 登录页（HTML）即使 200 也是会话失效")
    fun htmlLoginPageIsSessionExpired() {
        for (body in listOf(
            "<html><body>login</body></html>",
            "  <!DOCTYPE html><form id=\"login_submit\">",
            "Redirecting to https://authserver.swun.edu.cn/authserver/login",
        )) {
            val r = ProbeClassifier.classify(ProbeResponse(status = 200, raw = body))
            assertEquals(HealthState.SESSION_EXPIRED, r.state, body)
        }
    }

    @Test
    @DisplayName("loginOutFlag=1（数字/字符串/嵌套 data）一律判会话失效")
    fun loginOutFlagIsSessionExpired() {
        val cases = listOf(
            mapOf<String, Any?>("loginOutFlag" to 1),
            mapOf<String, Any?>("loginOutFlag" to "1"),
            mapOf<String, Any?>("data" to mapOf<String, Any?>("loginOutFlag" to 1)),
            mapOf<String, Any?>("code" to 200, "data" to mapOf<String, Any?>("loginOutFlag" to "1")),
        )
        for (json in cases) {
            val r = ProbeClassifier.classify(ProbeResponse(status = 200, json = json))
            assertEquals(HealthState.SESSION_EXPIRED, r.state, json.toString())
        }
    }

    @Test
    @DisplayName("loginOutFlag=0 不是失效（别把正常响应误判）")
    fun loginOutFlagZeroIsNotExpired() {
        val json = mapOf<String, Any?>("loginOutFlag" to 0, "code" to 200)
        assertEquals(HealthState.OK, ProbeClassifier.classify(ProbeResponse(200, json)).state)
    }

    @ParameterizedTest(name = "业务 code {0} -> {1}")
    @MethodSource("businessCodes")
    fun businessCodesMapCorrectly(code: Int, expected: HealthState) {
        val json = mapOf<String, Any?>("code" to code, "msg" to "x")
        assertEquals(expected, ProbeClassifier.classify(ProbeResponse(200, json)).state)
    }

    @Test
    @DisplayName("requireUser 时缺 usertype/xh 判会话失效（未登录）")
    fun missingUserFieldsIsSessionExpired() {
        val bad = mapOf<String, Any?>("code" to 200, "data" to mapOf<String, Any?>("foo" to "bar"))
        assertEquals(
            HealthState.SESSION_EXPIRED,
            ProbeClassifier.classify(ProbeResponse(200, bad, requireUser = true)).state,
        )
    }

    @Test
    @DisplayName("requireUser 且只有 usertype 或只有 xh 也算有效（与 Python 侧的 or 一致）")
    fun partialUserFieldsIsOk() {
        val onlyType = mapOf<String, Any?>("data" to mapOf<String, Any?>("usertype" to "2"))
        assertEquals(
            HealthState.OK,
            ProbeClassifier.classify(ProbeResponse(200, onlyType, requireUser = true)).state,
        )
        val onlyId = mapOf<String, Any?>("data" to mapOf<String, Any?>("xh" to "x"))
        assertEquals(
            HealthState.OK,
            ProbeClassifier.classify(ProbeResponse(200, onlyId, requireUser = true)).state,
        )
    }

    @Test
    @DisplayName("data 是空对象时必须判失效，不能回退到顶层（与 Python 的 isinstance 判定一致）")
    fun emptyDataObjectDoesNotFallBackToTopLevel() {
        // 已登出的真实形态：data={} 但顶层还残留着上一次的 usertype。
        // 写成 dataField(json).ifEmpty { json } 会把它判成 OK —— 一个已登出的会话被判成健康。
        val json = mapOf<String, Any?>(
            "code" to 200,
            "usertype" to "1",
            "data" to emptyMap<String, Any?>(),
        )
        assertEquals(
            HealthState.SESSION_EXPIRED,
            ProbeClassifier.classify(ProbeResponse(200, json, requireUser = true)).state,
        )
    }

    @Test
    @DisplayName("完全没有 data 键时才回退到顶层")
    fun missingDataKeyFallsBackToTopLevel() {
        val json = mapOf<String, Any?>("code" to 200, "usertype" to "2")
        assertEquals(
            HealthState.OK,
            ProbeClassifier.classify(ProbeResponse(200, json, requireUser = true)).state,
        )
    }

    @Test
    @DisplayName("user/info 的 usertype 在 data 内层时也要认得（真实结构）")
    fun userFieldsInsideDataAreRecognized() {
        val ok = mapOf<String, Any?>(
            "code" to 200,
            "data" to mapOf<String, Any?>("usertype" to "1", "xh" to "placeholder-id"),
        )
        assertEquals(
            HealthState.OK,
            ProbeClassifier.classify(ProbeResponse(200, ok, requireUser = true)).state,
        )
    }

    @Test
    @DisplayName("detail 里绝不能出现姓名或学号（脱敏是分类器自身的责任）")
    fun detailNeverLeaksIdentity() {
        val json = mapOf<String, Any?>(
            "code" to 500,
            "msg" to "fail for 测试姓名 学号示例",
            "data" to mapOf<String, Any?>("xm" to "测试姓名", "xh" to "学号示例"),
        )
        val r = ProbeClassifier.classify(ProbeResponse(200, json))
        // 分类器只透传 msg；调用方拿 detail 时仍要走 RedactedSummary。
        assertTrue(r.detail.isNotBlank())
        assertFalse(r.detail.contains("xm"))
    }

    @Test
    @DisplayName("非 JSON 的 200 响应是 API 错误，不是会话失效")
    fun nonJson200IsApiError() {
        val r = ProbeClassifier.classify(ProbeResponse(200, raw = "not json at all"))
        assertEquals(HealthState.API_ERROR, r.state)
    }

    @Test
    @DisplayName("其余非 200（500/502）是 API 错误")
    fun otherStatusesAreApiError() {
        assertEquals(
            HealthState.API_ERROR,
            ProbeClassifier.classify(ProbeResponse(500, raw = "boom")).state,
        )
        assertEquals(
            HealthState.API_ERROR,
            ProbeClassifier.classify(ProbeResponse(502, json = mapOf<String, Any?>("a" to 1))).state,
        )
    }

    @Test
    @DisplayName("四态 wire 值与 Python 侧字符串一致（跨端契约）")
    fun wireValuesMatchPython() {
        assertEquals("ok", HealthState.OK.wire)
        assertEquals("rushi_blocked", HealthState.RUSHI_BLOCKED.wire)
        assertEquals("session_expired", HealthState.SESSION_EXPIRED.wire)
        assertEquals("api_error", HealthState.API_ERROR.wire)
        assertEquals(4, HealthState.entries.size)
    }

    companion object {
        @JvmStatic
        fun authFailureStatuses(): List<Arguments> = listOf(301, 302, 401, 403).map { Arguments.of(it) }

        @JvmStatic
        fun businessCodes(): List<Arguments> = listOf(
            Arguments.of(401, HealthState.SESSION_EXPIRED),
            Arguments.of(403, HealthState.SESSION_EXPIRED),
            Arguments.of(500, HealthState.API_ERROR),
            Arguments.of(200, HealthState.OK),
            Arguments.of(0, HealthState.API_ERROR),
        )
    }
}
