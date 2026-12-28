package edu.swun.aci.seat

import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChaoxingSeatWriteAdapterTest {

    private val date = LocalDate.of(2026, 12, 29)
    private val segment = ReservationSegment(
        date = date,
        room = SeatRooms.NAN_GUAN_2F_B,
        seat = "001",
        startMinute = 8 * 60,
        endMinute = 14 * 60,
    )

    private val selectUrl = "https://office.chaoxing.com/front/apps/seat/select?id=12611&day=2026-12-29&backLevel=2"

    private val legacyPage = """
        <html><body><script>var seatConfig = { token: 'legacy-token-001' };</script></body></html>
    """.trimIndent()

    private val signedPage = """
        <html><body>
        <form id="submitForm">
          <input type="hidden" name="deptIdEnc" value="enc-dept-001">
          <input type="hidden" name="wyToken" value="wy-token-001">
          <input type="hidden" name="submit_enc" value="salt-001">
          <input type="hidden" name="pageToken" value="page-token-9">
        </form>
        </body></html>
    """.trimIndent()

    private class Recorder(private val responder: (SeatHttpRequest) -> SeatHttpResponse) : SeatHttpTransport {
        val requests = mutableListOf<SeatHttpRequest>()
        override suspend fun execute(request: SeatHttpRequest): SeatHttpResponse {
            requests += request
            return responder(request)
        }
    }

    private fun adapter(
        recorder: Recorder,
        cookie: String? = "UID=secret",
    ): ChaoxingSeatWriteAdapter = ChaoxingSeatWriteAdapter(cookieHeader = { cookie }, http = recorder)

    @Test
    fun `旧版选座页使用 GET submit 与 token 参数`() = runTest {
        val transport = Recorder { request ->
            when {
                request.method == "GET" && request.url == selectUrl -> SeatHttpResponse(200, legacyPage)
                request.url.contains("/data/apps/seat/submit") ->
                    SeatHttpResponse(200, """{"success":true,"data":{"reserveId":"R-LEGACY-1"}}""")
                else -> SeatHttpResponse(404, "unexpected")
            }
        }
        val result = adapter(transport).reserve(segment)
        assertEquals(SeatWriteResult.Ok("R-LEGACY-1"), result)
        assertEquals(2, transport.requests.size)
        val select = transport.requests[0]
        assertEquals("GET", select.method)
        assertEquals(selectUrl, select.url)
        val submit = transport.requests[1]
        assertEquals("GET", submit.method)
        assertEquals(
            "https://office.chaoxing.com/data/apps/seat/submit" +
                "?roomId=12611&startTime=08%3A00&endTime=14%3A00&day=2026-12-29&seatNum=001&token=legacy-token-001",
            submit.url,
        )
        assertEquals(selectUrl, submit.headers["Referer"])
        assertFalse(submit.url.contains("captcha"))
        assertFalse(submit.url.contains("enc="))
    }

    @Test
    fun `新版选座页使用 POST 表单与 md5 签名_签名字段与盐固定`() = runTest {
        val transport = Recorder { request ->
            when {
                request.method == "GET" && request.url == selectUrl -> SeatHttpResponse(200, signedPage)
                request.method == "POST" && request.url == "https://office.chaoxing.com/data/apps/seat/submit" ->
                    SeatHttpResponse(200, """{"success":true,"id":"R-SIGNED-1"}""")
                else -> SeatHttpResponse(404, "unexpected")
            }
        }
        val result = adapter(transport).reserve(segment)
        assertEquals(SeatWriteResult.Ok("R-SIGNED-1"), result)
        assertEquals(2, transport.requests.size)
        val submit = transport.requests[1]
        assertEquals("POST", submit.method)
        assertEquals("https://office.chaoxing.com/data/apps/seat/submit", submit.url)
        assertEquals("application/x-www-form-urlencoded; charset=UTF-8", submit.contentType)
        assertEquals(selectUrl, submit.headers["Referer"])
        val body = submit.body.orEmpty()
        // 脱敏样本签名值锁定：方括号 [key=value] 直接拼接 + [salt]，整体 md5 小写 hex。
        assertTrue(body.contains("enc=56e3059949d7d62cdc2ab8c764eea5e8"))
        assertTrue(body.contains("deptIdEnc=enc-dept-001"))
        assertTrue(body.contains("wyToken=wy-token-001"))
        assertTrue(body.contains("seatNum=001"))
        assertTrue(body.contains("captcha="))
        assertTrue(body.contains("startTime=08%3A00"))
        assertTrue(body.contains("endTime=14%3A00"))
        assertTrue(body.contains("pageToken=page-token-9"))
    }

    @Test
    fun `新版签名原文字段按字母序方括号拼接并以方括号盐结尾`() {
        val fields = mapOf(
            "wyToken" to "wy-token-001",
            "startTime" to "08:00",
            "seatNum" to "001",
            "roomId" to "12611",
            "endTime" to "14:00",
            "deptIdEnc" to "enc-dept-001",
            "day" to "2026-12-29",
            "captcha" to "",
        )
        val plaintext = ChaoxingSeatSignature.plaintext(fields, "salt-001")
        assertEquals(
            "[captcha=][day=2026-12-29][deptIdEnc=enc-dept-001][endTime=14:00]" +
                "[roomId=12611][seatNum=001][startTime=08:00][wyToken=wy-token-001][salt-001]",
            plaintext,
        )
        assertEquals(
            ChaoxingSeatSignature.md5Hex(plaintext),
            ChaoxingSeatSignature.enc(fields, "salt-001"),
        )
        assertEquals("56e3059949d7d62cdc2ab8c764eea5e8", ChaoxingSeatSignature.enc(fields, "salt-001"))
    }

    @Test
    fun `成功响应优先取data_seatReserve_id_无id时仍返回Ok空`() = runTest {
        val withSeatReserve = Recorder { request ->
            when {
                request.url.contains("/front/apps/seat/select") -> SeatHttpResponse(200, legacyPage)
                request.url.contains("/data/apps/seat/submit") -> SeatHttpResponse(
                    200,
                    """{"success":true,"data":{"seatReserve":{"id":"R-SEAT-1","seatNum":"001"}}}""",
                )
                else -> SeatHttpResponse(404, "")
            }
        }
        assertEquals(SeatWriteResult.Ok("R-SEAT-1"), adapter(withSeatReserve).reserve(segment))

        val noSeatReserveId = Recorder { request ->
            when {
                request.url.contains("/front/apps/seat/select") -> SeatHttpResponse(200, legacyPage)
                request.url.contains("/data/apps/seat/submit") -> SeatHttpResponse(
                    200,
                    """{"success":true,"data":{"seatReserve":{}}}""",
                )
                else -> SeatHttpResponse(404, "")
            }
        }
        // 成功但没有预约编号：仍是成功 Ok(null)，交给编排用预约列表核验补全，不误判失败。
        assertEquals(SeatWriteResult.Ok(null), adapter(noSeatReserveId).reserve(segment))
    }

    @Test
    fun `无法识别的选座页明确返回业务错误且不乱发提交请求`() = runTest {
        val transport = Recorder { SeatHttpResponse(200, "<html><body>选座页已改版</body></html>") }
        val result = adapter(transport).reserve(segment)
        val error = result as SeatWriteResult.BusinessError
        assertTrue(error.message.contains("无法识别提交格式"))
        assertEquals(1, transport.requests.size)
        assertEquals("GET", transport.requests.single().method)
    }

    @Test
    fun `风控与验证码响应转 NeedsHuman 不重试`() = runTest {
        val captchaPage = Recorder { request ->
            if (request.method == "GET") SeatHttpResponse(200, signedPage)
            else SeatHttpResponse(200, "<html><body>请完成安全验证后继续</body></html>")
        }
        val pageResult = adapter(captchaPage).reserve(segment)
        assertTrue(pageResult is SeatWriteResult.NeedsHuman)
        assertTrue((pageResult as SeatWriteResult.NeedsHuman).message.contains("安全验证"))

        val captchaJson = Recorder { request ->
            if (request.method == "GET") SeatHttpResponse(200, signedPage)
            else SeatHttpResponse(200, """{"success":false,"msg":"需要验证码"}""")
        }
        val jsonResult = adapter(captchaJson).reserve(segment)
        assertTrue(jsonResult is SeatWriteResult.NeedsHuman)
        assertTrue((jsonResult as SeatWriteResult.NeedsHuman).message.contains("验证码"))
    }

    @Test
    fun `选座页与提交响应的会话过期_传输失败_业务拒绝显式分类`() = runTest {
        val loginRedirect = Recorder {
            SeatHttpResponse(302, "", location = "https://passport2.chaoxing.com/login")
        }
        assertTrue(adapter(loginRedirect).reserve(segment) is SeatWriteResult.SessionExpired)
        assertEquals(1, loginRedirect.requests.size)

        val loginHtml = Recorder {
            SeatHttpResponse(200, "<html><body><form>请输入密码详情</form>统一身份认证</body></html>")
        }
        assertTrue(adapter(loginHtml).reserve(segment) is SeatWriteResult.SessionExpired)

        val offline = Recorder { SeatHttpResponse(0) }
        assertTrue(adapter(offline).reserve(segment) is SeatWriteResult.TransportFailed)

        val submitOffline = Recorder { request ->
            if (request.url.contains("/front/apps/seat/select")) SeatHttpResponse(200, legacyPage) else SeatHttpResponse(0)
        }
        assertTrue(adapter(submitOffline).reserve(segment) is SeatWriteResult.TransportFailed)

        val occupied = Recorder { request ->
            if (request.url.contains("/front/apps/seat/select")) SeatHttpResponse(200, legacyPage)
            else SeatHttpResponse(200, """{"success":false,"msg":"该座位已被占用"}""")
        }
        val rejected = adapter(occupied).reserve(segment)
        val error = rejected as SeatWriteResult.BusinessError
        assertTrue(error.message.contains("已被占用"))
    }

    @Test
    fun `没有 Cookie 时不发任何请求`() = runTest {
        val transport = Recorder { SeatHttpResponse(200, "") }
        assertTrue(adapter(transport, cookie = null).reserve(segment) is SeatWriteResult.SessionExpired)
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `取消走真实路径_签到签退阶段2显式未实现且不发请求`() = runTest {
        val transport = Recorder { SeatHttpResponse(200, """{"success":true}""") }
        val write = adapter(transport)
        assertEquals(SeatWriteResult.Ok(null), write.cancel("R-001"))
        assertEquals(1, transport.requests.size)
        assertEquals(
            "https://office.chaoxing.com/data/apps/seat/cancel?id=R-001",
            transport.requests[0].url,
        )

        val before = transport.requests.size
        val checkIn = write.checkIn(segment) as SeatWriteResult.BusinessError
        assertEquals("NOT_IMPLEMENTED", checkIn.code)
        val checkOut = write.checkOut(segment) as SeatWriteResult.BusinessError
        assertEquals("NOT_IMPLEMENTED", checkOut.code)
        assertEquals(before, transport.requests.size)
    }
}
