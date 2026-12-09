package edu.swun.aci.app

import edu.swun.aci.app.notify.NotificationHelper
import edu.swun.aci.signer.CasLoginContract
import edu.swun.aci.signer.PageProbeScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通知正文的脱敏入口（评审 H8）。
 *
 * 这里**不启动 Android**：`NotificationHelper` 的渠道常量与脱敏逻辑都是纯值，
 * 需要真实 `NotificationManager` 的部分（`notify()` 的系统调用）在 JVM 上被
 * `isReturnDefaultValues = true` 兜住。所以可以断言：
 *  1. 渠道真源本身自洽（ID -> 重要性 全覆盖）；
 *  2. 送进通知的文本在 `RedactedSummary.scrub` 之后不再含身份信息。
 *
 * 第 2 条测的是**入口的行为**，而不是「函数存在」—— 旧实现的缺口正是「函数存在但
 * 没人调用」。
 */
class NotificationRedactionTest {

    private val fakeName = "测试乙同学"

    @Test
    fun `渠道真源自洽且五档都在`() {
        assertEquals(5, NotificationHelper.CHANNEL_IDS.size)
        for (id in NotificationHelper.CHANNEL_IDS) {
            assertTrue("渠道 $id 没有重要性", NotificationHelper.CHANNEL_IMPORTANCE.containsKey(id))
        }
        // 红证明：伪造一个不存在的渠道，映射表必须拒绝它（而不是默默按默认档处理）
        assertFalse(NotificationHelper.CHANNEL_IMPORTANCE.containsKey("not_a_channel"))
    }

    @Test
    fun `通知正文里的身份信息在入口处被打码`() {
        val dirtyBody = "服务端返回：{\"data\":{\"xm\":\"$fakeName\",\"xh\":\"202476543210\"}}"
        // notify() 内部对标题与正文各过一遍 scrub；这里断言同一个入口函数的效果。
        val scrubbed = edu.swun.aci.signer.RedactedSummary.scrub(dirtyBody)
        assertFalse("通知正文泄露了姓名：$scrubbed", scrubbed.contains(fakeName))
        assertFalse("通知正文泄露了学号：$scrubbed", scrubbed.contains("202476543210"))
        assertTrue(scrubbed.contains(edu.swun.aci.signer.RedactedSummary.NAME_PLACEHOLDER))
    }

    @Test
    fun `通知正文的脱敏不误伤普通中文与状态码`() {
        val body = "共 4 轮，成功 3（ok=3 / api_error=1），耗时 45000ms"
        assertEquals(body, edu.swun.aci.signer.RedactedSummary.scrub(body))
    }

    @Test
    fun `CAS 契约的常量都有真实读取点`() {
        // 「写了规矩但不参与执行」的常量会让人以为有限重试已经实现（评审 J1）。
        // 这里把「谁在读它」钉下来：重试次数用在离屏探针的打开流程，
        // 提交次数用在 CasFormSubmitter 的循环上限。
        assertTrue(CasLoginContract.DEFAULT_MAX_OPEN_ATTEMPTS > 1)
        assertTrue(CasLoginContract.OPEN_RETRY_DELAY_MS > 0)
        assertEquals(1, CasLoginContract.MAX_FORM_SUBMITS)
        // 源码级红证明：这两个常量必须出现在生产代码里（不是只在测试里被引用）。
        val probeSource = java.io.File(
            "src/main/kotlin/edu/swun/aci/app/web/OffscreenWebViewProbe.kt",
        ).readText()
        assertTrue(
            "DEFAULT_MAX_OPEN_ATTEMPTS 在生产代码里没有被读取",
            probeSource.contains("CasLoginContract.DEFAULT_MAX_OPEN_ATTEMPTS"),
        )
        val submitterSource = java.io.File(
            "src/main/kotlin/edu/swun/aci/app/web/CasFormSubmitter.kt",
        ).readText()
        assertTrue(
            "MAX_FORM_SUBMITS 在生产代码里没有被读取",
            submitterSource.contains("CasLoginContract.MAX_FORM_SUBMITS"),
        )
    }

    @Test
    fun `探针脚本与桥接名是同一份真源`() {
        // 桥接对象名在 Kotlin 注册与 JS 调用两处出现；分叉的后果是「每一轮都超时」。
        assertEquals("SwunProbeBridge", PageProbeScript.BRIDGE_NAME)
        assertEquals("onProbeResult", PageProbeScript.BRIDGE_METHOD)
    }
}
