package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 桥接整包的解释器：**user 与 cal 两段都必须真的被消费**。
 *
 * 旧实现只读 `user` 段，`cal`（`schedule/school/time`）的结果被整个丢掉 ——
 * 于是「两条都探」只写在注释与 README 里。这些用例钉住「cal 真的参与了判定」。
 */
class ProbeEnvelopeTest {

    private fun userSegment(status: Int, json: Map<String, Any?>? = null): Map<String, Any?> =
        mapOf("status" to status, "json" to json, "raw" to null, "exc" to null)

    private fun calSegment(status: Int, json: Map<String, Any?>? = null): Map<String, Any?> =
        mapOf("status" to status, "json" to json, "raw" to null, "exc" to null)

    private val okUserJson: Map<String, Any?> = mapOf(
        "code" to 200,
        "data" to mapOf<String, Any?>("usertype" to "1", "xh" to "TEST-STUDENT-ID"),
    )
    private val okCalJson: Map<String, Any?> = mapOf("code" to 200, "data" to mapOf<String, Any?>("zc" to "8"))

    @Test
    @DisplayName("user 与 cal 都正常 -> ok")
    fun bothSegmentsOk() {
        val envelope = mapOf<String, Any?>(
            PageProbeScript.SEGMENT_USER to userSegment(200, okUserJson),
            PageProbeScript.SEGMENT_CAL to calSegment(200, okCalJson),
        )
        val result = ProbeEnvelope.combine(envelope)
        assertEquals(HealthState.OK, result.state, result.detail)
        assertEquals("", result.detail)
    }

    @Test
    @DisplayName("user 正常但 cal 是 500 -> 不能算健康（旧实现会把 cal 整个丢掉）")
    fun calFailureIsNotHealthy() {
        val envelope = mapOf<String, Any?>(
            PageProbeScript.SEGMENT_USER to userSegment(200, okUserJson),
            PageProbeScript.SEGMENT_CAL to calSegment(500),
        )
        val result = ProbeEnvelope.combine(envelope)
        assertEquals(HealthState.API_ERROR, result.state)
        assertTrue(result.detail.contains("cal"), result.detail)
        assertTrue(result.detail.contains("api_error"), result.detail)
    }

    @Test
    @DisplayName("user 正常但 cal 缺失 -> 显式 api_error，不是静默 ok")
    fun missingCalSegmentIsExplicitError() {
        val envelope = mapOf<String, Any?>(PageProbeScript.SEGMENT_USER to userSegment(200, okUserJson))
        val result = ProbeEnvelope.combine(envelope)
        assertEquals(HealthState.API_ERROR, result.state)
        assertTrue(result.detail.contains("cal"), result.detail)
    }

    @Test
    @DisplayName("user 段缺失 -> api_error（回传结构坏了，不是会话问题）")
    fun missingUserSegmentIsApiError() {
        val result = ProbeEnvelope.combine(mapOf<String, Any?>())
        assertEquals(HealthState.API_ERROR, result.state)
        assertTrue(result.detail.contains("user"), result.detail)
    }

    @Test
    @DisplayName("user 是 302 -> session_expired，且 detail 里能看到 cal 的形态")
    fun userSessionExpiredCarriesCalShape() {
        val envelope = mapOf<String, Any?>(
            PageProbeScript.SEGMENT_USER to userSegment(302),
            PageProbeScript.SEGMENT_CAL to calSegment(200, okCalJson),
        )
        val result = ProbeEnvelope.combine(envelope)
        assertEquals(HealthState.SESSION_EXPIRED, result.state)
        assertTrue(result.detail.contains("cal=ok"), result.detail)
    }

    @Test
    @DisplayName("工号/学号缺失（requireUser）时判 session_expired，而不是 ok")
    fun requireUserIsHonored() {
        val thin = mapOf<String, Any?>("code" to 200, "data" to mapOf<String, Any?>())
        val envelope = mapOf<String, Any?>(
            PageProbeScript.SEGMENT_USER to userSegment(200, thin),
            PageProbeScript.SEGMENT_CAL to calSegment(200, okCalJson),
        )
        assertEquals(HealthState.SESSION_EXPIRED, ProbeEnvelope.combine(envelope).state)
        // 红证明：把 requireUser 关掉时同一份输入是 ok —— 证明上面那条不是恒真。
        assertEquals(HealthState.OK, ProbeEnvelope.combine(envelope, requireUser = false).state)
    }

    @Test
    @DisplayName("分段解析：status 是字符串数字也要认；分段缺失返回 null")
    fun segmentParsing() {
        val envelope = mapOf<String, Any?>(
            "user" to mapOf<String, Any?>("status" to "412", "json" to null, "raw" to null),
        )
        val segment = ProbeEnvelope.segment(envelope, "user")
        assertEquals(412, segment?.status)
        assertNull(ProbeEnvelope.segment(envelope, "cal"))
        assertNull(ProbeEnvelope.segment(null, "user"))
    }

    @Test
    @DisplayName("classify 出来的 detail 里不出现姓名/学号（cal 失败带原文时也一样）")
    fun detailIsRedacted() {
        val envelope = mapOf<String, Any?>(
            PageProbeScript.SEGMENT_USER to userSegment(200, okUserJson),
            PageProbeScript.SEGMENT_CAL to mapOf<String, Any?>(
                "status" to 500,
                "raw" to "boom xm=\"张三\" xh=202400000001",
                "json" to null,
            ),
        )
        val detail = ProbeEnvelope.combine(envelope).detail
        assertFalse(detail.contains("张三"), detail)
    }
}
