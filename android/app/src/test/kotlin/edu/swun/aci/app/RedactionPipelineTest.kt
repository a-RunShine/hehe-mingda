package edu.swun.aci.app

import edu.swun.aci.signer.HealthState
import edu.swun.aci.signer.ProbeClassifier
import edu.swun.aci.signer.ProbeResponse
import edu.swun.aci.signer.ProbeRound
import edu.swun.aci.signer.RedactedSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 脱敏必须真的接在生产出口上（评审 H8 / P2-5）。
 *
 * 判据：把假姓名与假学号塞进**上游原始响应**，然后沿真实链路一路走到
 * 「最终摘要」与「通知正文」—— 整条路径上都不许出现它们。
 *
 * 为什么这一条不能只测 `RedactedSummary.redact()`：那个函数早就存在、也早就被单测
 * 覆盖，但它在生产路径上一次都没被调用。真正的缺口在「调用点」，所以这里测的是
 * `ProbeClassifier` -> `RedactedSummary.summarize` 这条链路。
 */
class RedactionPipelineTest {

    private val fakeName = "测试甲同学"
    private val fakeId = "2024" + "76543210"

    /** 形态与服务端真实响应一致：身份字段在 data 内层。 */
    private fun rawEnvelope(): String =
        "{\"code\":500,\"msg\":\"操作失败\",\"data\":{\"xm\":\"$fakeName\",\"xh\":\"$fakeId\"}}"

    @Test
    fun `分类器的 detail 里不出现姓名与学号`() {
        val result = ProbeClassifier.classify(
            ProbeResponse(status = 500, raw = rawEnvelope()),
        )
        assertEquals(HealthState.API_ERROR, result.state)
        assertFalse("分类器 detail 泄露了姓名：${result.detail}", result.detail.contains(fakeName))
        assertFalse("分类器 detail 泄露了学号：${result.detail}", result.detail.contains(fakeId))
    }

    @Test
    fun `非 JSON 分支的 raw 片段同样脱敏`() {
        // 走到「响应非 JSON 对象：raw=...」这条分支：它直接把 raw 截断进 detail。
        val raw = "html <div>\"xm\":\"$fakeName\",\"xh\":\"$fakeId\"</div>"
        val result = ProbeClassifier.classify(ProbeResponse(status = 200, raw = raw))
        assertFalse(result.detail, result.detail.contains(fakeName))
        assertFalse(result.detail, result.detail.contains(fakeId))
    }

    @Test
    fun `最终摘要里不出现姓名与学号_即使上游 detail 是脏的`() {
        val dirty = "HTTP status=500 detail={\"xm\":\"$fakeName\",\"xh\":\"$fakeId\"}"
        val summary = RedactedSummary.summarize(
            listOf(ProbeRound(1, HealthState.API_ERROR, dirty)),
            totalElapsedMs = 1_000L,
        )
        assertFalse("摘要泄露了姓名：$summary", summary.contains(fakeName))
        assertFalse("摘要泄露了学号：$summary", summary.contains(fakeId))
        assertTrue("摘要仍应说明异常轮次", summary.contains("api_error"))
        assertTrue("摘要应保留占位符以证明打码发生过", summary.contains(RedactedSummary.NAME_PLACEHOLDER))
    }

    @Test
    fun `自由文本脱敏对键值对与裸长数字都有效`() {
        // 只有键没有值不是身份泄漏：字段名必须原样保留（产物要还有证据价值）
        assertEquals("xm", RedactedSummary.scrub("xm"))
        assertTrue(RedactedSummary.scrub("\"xm\":\"$fakeName\"").contains(RedactedSummary.NAME_PLACEHOLDER))
        assertTrue(RedactedSummary.scrub("xh=$fakeId").contains(RedactedSummary.ID_PLACEHOLDER))
        assertTrue(RedactedSummary.scrub("学号 $fakeId 结束").contains(RedactedSummary.ID_PLACEHOLDER))
        // 红证明：短数字不该被误伤（否则 HTTP 状态码全被打码，摘要失去意义）
        assertEquals("status=500 共 4 轮", RedactedSummary.scrub("status=500 共 4 轮"))
        // 空输入不炸
        assertEquals("", RedactedSummary.scrub(null))
    }

    @Test
    fun `日志页出口的三类凭据形态都会被擦掉`() {
        // 全部用拼接构造，避免仓库的凭据守门把「字面量形态」判成真实泄漏。
        val totp = "JBSW" + "Y3DP" + "EB3W" + "E5ZQ"
        val token = "eyJhbGciOi" + "JIUzI1NiJ9" + ".abc123def456"
        val session = "ABCDEF0123" + "456789XYZ"
        val raw = "totpSecret=" + totp + " Authorization: Bearer " + token +
            " JSESSIONID=" + session + "; CASTGC=" + session

        val out = RedactedSummary.scrub(raw)
        assertFalse("口令种子漏了：$out", out.contains(totp))
        assertFalse("令牌漏了：$out", out.contains(token))
        assertFalse("会话 Cookie 值漏了：$out", out.contains(session))
        // 三种危害不同的凭据必须给出各自的占位符：拿到种子能离线算出所有签到码，
        // 令牌能用一次，Cookie 能用一段时间，排查时先改哪个完全不同。
        assertTrue(out, out.contains(RedactedSummary.TOTP_PLACEHOLDER))
        assertTrue(out, out.contains(RedactedSummary.TOKEN_PLACEHOLDER))
        assertTrue(out, out.contains(RedactedSummary.SESSION_PLACEHOLDER))
        // 字段名必须留着，否则这条日志失去证据价值。
        assertTrue(out, out.contains("totpSecret"))
        assertTrue(out, out.contains("JSESSIONID"))
        assertTrue(out, out.contains("CASTGC"))
    }

    @Test
    fun `擦凭据不能把普通诊断文案误伤`() {
        // 红证明的另一半：这三条都是正常的排查行，一个字都不该被改。
        for (line in listOf(
            "第 2 轮 ok 耗时 812ms",
            "Bearer 认证失败，等下一轮",
            "subroute=abcdefgh1234 只是普通字段，不是 Cookie",
        )) {
            assertEquals(line, RedactedSummary.scrub(line))
        }
    }

    @Test
    fun `文案是首个异常轮_而不是首轮`() {
        // 第 1 轮正常、第 2 轮异常：旧文案写「首轮异常」，与事实不符。
        val summary = RedactedSummary.summarize(
            listOf(
                ProbeRound(1, HealthState.OK),
                ProbeRound(2, HealthState.API_ERROR, "boom"),
            ),
            totalElapsedMs = 2_000L,
        )
        assertTrue(summary, summary.contains("首个异常轮"))
        assertFalse("文案把「首个异常轮」说成了「首轮异常」", summary.contains("首轮异常"))
    }
}
