package edu.swun.aci.app

import edu.swun.aci.app.web.ProbeChannel
import edu.swun.aci.app.web.ProbeReply
import edu.swun.aci.app.web.parseRawProbePayload
import edu.swun.aci.signer.PageTransport
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 桥接回传 JSON -> [edu.swun.aci.signer.RawProbeResponse] 的解析契约（纯 JVM）。
 *
 * 为什么必须逐态分测：把「拿到业务响应」与「拿不到状态码」压成同一个 -1，
 * 会让 412 与超时变成同一件事，弱网络也会被当成业务结论。
 */
class PageTransportTest {

    @Test
    fun `OK 回传解析出状态码与 JSON 对象体`() {
        val response = parseRawProbePayload(
            """{"status":200,"json":{"code":200,"data":{"activityId":"a1"}},"raw":null,"exc":null}""",
        )
        assertEquals(200, response.status)
        assertEquals("a1", (response.body?.get("data") as? kotlinx.serialization.json.JsonObject)
            ?.get("activityId")?.let { (it as JsonPrimitive).content })
        assertNull(response.raw)
        assertNull(response.exc)
        assertFalse(response.redirected)
    }

    @Test
    fun `非 JSON 的 raw 响应保留原文且 body 为 null`() {
        val raw = "<html>412</html>"
        val response = parseRawProbePayload(
            "{\"status\":412,\"json\":null,\"raw\":\"<html>412</html>\",\"exc\":null}",
        )
        assertEquals(412, response.status)
        assertNull(response.body)
        assertEquals(raw, response.raw)
    }

    @Test
    fun `json 是数组或标量时按 null 处理_不伪装成业务体`() {
        for (jsonLiteral in listOf("[1,2]", "\"text\"", "3")) {
            val response = parseRawProbePayload(
                "{\"status\":200,\"json\":" + jsonLiteral + ",\"raw\":null}",
            )
            assertEquals(200, response.status)
            assertNull("非对象的 json 不该成为 body：" + jsonLiteral, response.body)
        }
    }

    @Test
    fun `桥接回传不是合法 JSON 时显式失败_不是静默空响应`() {
        val response = parseRawProbePayload("not-json")
        assertEquals(PageTransport.TRANSPORT_FAILURE_STATUS, response.status)
        assertNull(response.body)
        assertTrue(response.raw!!.contains("JSON"))
        assertTrue(response.exc!!.contains("not-json"))
    }

    @Test
    fun `二次导航回传 Redirected_状态是转运失败哨兵且带 redirected 标记`() {
        val response = ProbeChannel(timeoutMs = 1_000L).rawResponseOf(
            ProbeReply.Redirected("https://ktkq.swun.edu.cn/jwmobile/index"),
        )
        assertEquals(PageTransport.TRANSPORT_FAILURE_STATUS, response.status)
        assertNull(response.body)
        assertTrue(response.redirected)
        assertTrue(response.raw!!.contains("二次导航"))
    }

    @Test
    fun `超时回传不是业务失败_原文说清等了多少秒`() {
        val response = ProbeChannel(timeoutMs = 1_000L).rawResponseOf(ProbeReply.Timeout(25L))
        assertEquals(PageTransport.TRANSPORT_FAILURE_STATUS, response.status)
        assertNull(response.body)
        assertFalse(response.redirected)
        assertTrue(response.raw!!.contains("25"))
        assertEquals("timeout", response.exc)
    }

    @Test
    fun `通道清空回传 Cancelled_与超时区分`() {
        val response = ProbeChannel(timeoutMs = 1_000L).rawResponseOf(ProbeReply.Cancelled)
        assertEquals(PageTransport.TRANSPORT_FAILURE_STATUS, response.status)
        assertNull(response.body)
        assertEquals("cancelled", response.exc)
    }

    @Test
    fun `有效回传经 rawResponseOf 走同一条解析路径`() {
        val response = ProbeChannel(timeoutMs = 1_000L).rawResponseOf(
            ProbeReply.Payload("""{"status":200,"json":{"code":200},"raw":null,"exc":null}"""),
        )
        assertEquals(200, response.status)
        assertTrue(response.body != null)
    }

    @Test
    fun `回传缺少 status 时也是显式失败`() {
        val response = parseRawProbePayload("""{"json":{"a":1}}""")
        assertEquals(PageTransport.TRANSPORT_FAILURE_STATUS, response.status)
        assertNull(response.body)
        assertTrue(response.raw!!.contains("status"))
    }

    @Test
    fun `exc 字段非字符串时按 null 处理`() {
        val response = parseRawProbePayload("""{"status":-1,"exc":{"nested":1}}""")
        assertEquals(-1, response.status)
        assertNull(response.exc)
    }

    @Test
    fun `转运失败哨兵与 Python 的 -1 一致`() {
        assertEquals(-1, PageTransport.TRANSPORT_FAILURE_STATUS)
    }
}
