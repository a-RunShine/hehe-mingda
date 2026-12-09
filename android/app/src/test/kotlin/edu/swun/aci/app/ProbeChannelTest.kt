package edu.swun.aci.app

import edu.swun.aci.app.web.ProbeChannel
import edu.swun.aci.app.web.ProbeReply
import edu.swun.aci.signer.PageProbeScript
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ProbeChannel] 的请求号配对与生命周期单测（纯 JVM）。
 *
 * 2026-11-27 真机 25 秒超时的根因是调用方与 `request()` 各调了一次 `nextRequestId()`，
 * 导致注入 JS 的 `rid` 与 `pendingProbes` 里的键永远错位。这里直接把真实生成出来的
 * GET/POST 脚本里的 `rid` 抽出来回投给 `deliver()`，保证两端必须用同一个 `requestId`。
 */
class ProbeChannelTest {

    /** 从脚本尾部实参里抽出 `probe-...` 的 requestId，模拟浏览器执行后回调桥接。 */
    private fun extractInjectedRequestId(script: String): String {
        val match = Regex("'(probe-\\d+-\\d+)'").find(script)
        assertNotNull("生成的脚本里找不到注入的 requestId：$script", match)
        return match!!.groupValues[1]
    }

    @Test
    fun `GET探针注入的requestId与pending等待表严格一致_能立刻收到回传`() = runBlocking {
        val channel = ProbeChannel(timeoutMs = 1_000L)
        val expected = """{"user":{"status":200},"cal":{"status":200}}"""
        val reply = channel.dispatch(
            fromUrl = "https://ktkq.swun.edu.cn/jwmobile/index",
            buildScript = { rid -> PageProbeScript.buildFetchAllScript(PageProbeScript.defaultCalls(), rid) },
            evaluate = { script ->
                val rid = extractInjectedRequestId(script)
                assertTrue("桥接按脚本里的 requestId 投递却未命中 pending", channel.deliver(rid, expected))
            },
        )
        assertEquals(ProbeReply.Payload(expected), reply)
        assertFalse("回传完成后 pending 表仍有残留", channel.hasPending())
    }

    @Test
    fun `POST课表探针注入的requestId与pending等待表严格一致`() = runBlocking {
        val channel = ProbeChannel(timeoutMs = 1_000L)
        val expected = """{"qs":{"status":200,"json":{"code":200,"data":{"theorySchedule":[]}}}}"""
        val reply = channel.dispatch(
            fromUrl = "https://ktkq.swun.edu.cn/jwmobile/index",
            buildScript = { rid -> PageProbeScript.buildScheduleQueryScript("2026-2027-1", 13, rid) },
            evaluate = { script ->
                val rid = extractInjectedRequestId(script)
                assertTrue("POST 课表探针回传未命中 pending", channel.deliver(rid, expected))
            },
        )
        assertEquals(ProbeReply.Payload(expected), reply)
    }

    @Test
    fun `requestId错位时deliver返回false且等待方按超时收口`() = runBlocking {
        val channel = ProbeChannel(timeoutMs = 80L)
        val reply = channel.dispatch(
            fromUrl = "https://ktkq.swun.edu.cn/jwmobile/index",
            buildScript = { rid -> PageProbeScript.buildFetchAllScript(PageProbeScript.defaultCalls(), rid) },
            evaluate = {
                assertFalse(channel.deliver("probe-wrong-id", "{}"))
            },
        )
        assertTrue("期望 Timeout，实际是 $reply", reply is ProbeReply.Timeout)
        assertFalse("超时后 pending 表必须清理干净", channel.hasPending())
    }

    @Test
    fun `页面二次刷新中止等待并立刻返回Redirected`() = runBlocking {
        val channel = ProbeChannel(timeoutMs = 5_000L)
        val deferred = async {
            channel.dispatch(
                fromUrl = "https://ktkq.swun.edu.cn/jwmobile/index",
                buildScript = { rid -> PageProbeScript.buildFetchAllScript(PageProbeScript.defaultCalls(), rid) },
                evaluate = {
                    channel.abortAllForRedirect("https://ktkq.swun.edu.cn/jwmobile/index")
                },
            )
        }
        val reply = deferred.await()
        assertEquals(ProbeReply.Redirected("https://ktkq.swun.edu.cn/jwmobile/index"), reply)
        assertFalse(channel.hasPending())
    }

    @Test
    fun `通道清空后等待方立刻拿到Cancelled而不是干等超时`() = runBlocking {
        val channel = ProbeChannel(timeoutMs = 5_000L)
        val reply = channel.dispatch(
            fromUrl = "https://ktkq.swun.edu.cn/jwmobile/index",
            buildScript = { rid -> PageProbeScript.buildFetchAllScript(PageProbeScript.defaultCalls(), rid) },
            evaluate = { channel.clear() },
        )
        assertEquals(ProbeReply.Cancelled, reply)
        assertFalse(channel.hasPending())
    }
}
