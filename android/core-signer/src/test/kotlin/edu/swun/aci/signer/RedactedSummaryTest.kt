package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 批量探针结果摘要的脱敏契约。
 *
 * 判据：**这份摘要能不能直接贴给协作者看**。不能，就是漏了。
 * 通知正文、日志、诊断导出全部走这里，所以姓名与学号一个都不许出现。
 */
class RedactedSummaryTest {

    private val fakeName = "测试姓名甲"
    private val fakeId = "2024" + "00000001"

    @Test
    @DisplayName("摘要如实统计四态，但绝不包含姓名/学号")
    fun summaryIsAggregateOnly() {
        val rounds = listOf(
            ProbeRound(1, HealthState.RUSHI_BLOCKED, "HTTP 412 瑞数挑战未通过"),
            ProbeRound(2, HealthState.OK),
            ProbeRound(3, HealthState.OK),
            ProbeRound(4, HealthState.SESSION_EXPIRED, "loginOutFlag=1"),
        )
        val summary = RedactedSummary.summarize(rounds, totalElapsedMs = 45_000L)

        assertTrue(summary.contains("共 4 轮"))
        assertTrue(summary.contains("成功 2"))
        assertTrue(summary.contains("rushi_blocked=1"))
        assertTrue(summary.contains("session_expired=1"))
        assertTrue(summary.contains("45000ms"))
        assertFalse(summary.contains(fakeName), summary)
        assertFalse(summary.contains(fakeId), summary)
    }

    @Test
    @DisplayName("零轮次也要有说法（不能返回空串让通知栏一片空白）")
    fun emptyRounds() {
        assertEquals("共 0 轮：没有执行任何探测", RedactedSummary.summarize(emptyList(), 0L))
    }

    @Test
    @DisplayName("首轮异常要能一眼看到，但 detail 截断到 120 字")
    fun worstRoundDetailIsTruncated() {
        val longDetail = "x".repeat(500)
        val summary = RedactedSummary.summarize(
            listOf(ProbeRound(1, HealthState.API_ERROR, longDetail)), 0L,
        )
        assertTrue(summary.contains("api_error"))
        assertTrue(summary.length < 400, "detail 没截断：${summary.length}")
    }

    @Test
    @DisplayName("递归脱敏：data 内层的 xm/xh 也要打码，其余字段原样保留")
    fun redactIsRecursive() {
        val payload: Map<String, Any?> = mapOf(
            "code" to 200,
            "data" to mapOf<String, Any?>(
                "xm" to fakeName,
                "xh" to fakeId,
                "usertype" to "1",
                "nested" to listOf(mapOf<String, Any?>("xm" to fakeName)),
            ),
        )
        val redacted = RedactedSummary.redact(payload)
        val text = redacted.toString()

        assertFalse(text.contains(fakeName), text)
        assertFalse(text.contains(fakeId), text)
        assertTrue(text.contains(RedactedSummary.NAME_PLACEHOLDER), text)
        assertTrue(text.contains(RedactedSummary.ID_PLACEHOLDER), text)
        // 结构必须保留（否则产物失去证据价值）
        assertTrue(text.contains("usertype"), text)
        assertTrue(text.contains("code"), text)
    }

    @Test
    @DisplayName("脱敏判据本身要能红：没脱敏的 payload 必须被判为泄露")
    fun leakDetectorCanGoRed() {
        val raw = mapOf<String, Any?>("data" to mapOf<String, Any?>("xm" to fakeName))
        assertTrue(RedactedSummary.leaksIdentity(raw.toString(), listOf(fakeName)))
        val redacted = RedactedSummary.redact(raw).toString()
        assertFalse(RedactedSummary.leaksIdentity(redacted, listOf(fakeName)))
    }

    @Test
    @DisplayName("标量与非字典输入不炸")
    fun scalarInputsAreSafe() {
        assertEquals(null, RedactedSummary.redact(null))
        assertEquals("plain", RedactedSummary.redact("plain"))
        assertEquals(42, RedactedSummary.redact(42))
        assertEquals(emptyList<Any?>(), RedactedSummary.redact(emptyList<Any?>()))
    }
}
