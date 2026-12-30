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

    private val thirdPage = "https://office.chaoxing.com/front/third/apps/seat/select?id=12611&day=2026-12-29&backLevel=2"

    private val thirdRoomUrl = "https://office.chaoxing.com/data/apps/seat/room/info"
    private val riskConfigUrl = "https://office.chaoxing.com/data/apps/seat/risk/check/config"
    private val submitUrl = "https://office.chaoxing.com/data/apps/seat/submit"
    private val officialThirdPage = """
        <html><body>
        <input name="submit_enc" value="synthetic-page-salt">
        <script>
        var deptIdEnc = '';
        var fidEnc = '';
        // 正常模板包含安全验证和风控配置文案
        </script>
        <!-- 风控配置的静态说明 -->
        <script src="https://office-static.chaoxing.com/r/staticreserve/js/src/front/apps/seat/submit/third/seat_select_third.js"></script>
        </body></html>
    """.trimIndent()

    private fun officialRoomBody(security: String = "0", dept: String = "123", roomId: Int = 12611) = """
        {"success":true,"data":{
          "seatRoom":{"id":$roomId,"capacity":540,"day":"2026-12-29","isOpen":0,
             "startTime":0,"endTime":50400000,"seatPauseDate":{"dateJson":"[]"}},
          "seatConfig":{"timeType":0,"timeUnit":30,"securityVerify":$security,"deptId":$dept},
          "seatAttributes":[],"commonPauseTimes":[],"seatIntervalMap":{},"groupedReservesMap":{}
        }}
    """.trimIndent()

    private fun riskBody(flag: String = "false") = """{"success":true,"data":{"riskCheckOpen":$flag}}"""
    private val thirdSuccess = """{"success":true,"data":{"payUrl":"","seatReserve":{"id":"R-test"}}}"""

    private fun thirdFlow(
        html: String = officialThirdPage,
        room: SeatHttpResponse = SeatHttpResponse(200, officialRoomBody()),
        risk: SeatHttpResponse = SeatHttpResponse(200, riskBody()),
        submitted: SeatHttpResponse = SeatHttpResponse(200, thirdSuccess),
    ) = Recorder { request ->
        when (request.url) {
            selectUrl -> SeatHttpResponse(302, location = thirdPage)
            thirdPage -> SeatHttpResponse(200, html)
            thirdRoomUrl -> room
            riskConfigUrl -> risk
            submitUrl -> submitted
            else -> error("unexpected request")
        }
    }

    @Test
    fun `官方第三方页面明确无验证码与无风控才按官方空字段提交一次`() = runTest {
        val transport = thirdFlow()
        assertEquals(SeatWriteResult.Ok("R-test"), adapter(transport).reserve(segment))
        assertEquals(listOf("GET", "GET", "POST", "POST", "POST"), transport.requests.map { it.method })
        assertEquals(listOf(selectUrl, thirdPage, thirdRoomUrl, riskConfigUrl, submitUrl), transport.requests.map { it.url })
        assertTrue(transport.requests[2].body.orEmpty().contains("id=12611"))
        assertTrue(transport.requests[2].body.orEmpty().contains("toDay=2026-12-29"))
        assertTrue(transport.requests[2].body.orEmpty().contains("fidEnc="))
        assertEquals("appType=0&appId=123", transport.requests[3].body)
        val submit = transport.requests.last()
        assertEquals(thirdPage, submit.headers["Referer"])
        val fields = mapOf(
            "deptIdEnc" to "", "roomId" to "12611", "day" to "2026-12-29", "startTime" to "08:00",
            "endTime" to "14:00", "seatNum" to "001", "captcha" to "", "wyToken" to "",
        )
        val data = submit.body.orEmpty().split('&').associate {
            val pair = it.split('=', limit = 2)
            java.net.URLDecoder.decode(pair[0], "UTF-8") to java.net.URLDecoder.decode(pair[1], "UTF-8")
        }
        assertEquals(fields + ("enc" to ChaoxingSeatSignature.enc(fields, "synthetic-page-salt")), data)
    }

    @Test
    fun `相对同站白名单选座跳转可以跟随而动态校验参数缺失须进官方页面`() = runTest {
        val transport = Recorder { request ->
            when (request.url) {
                selectUrl -> SeatHttpResponse(302, location = "/front/third/apps/seat/select?day=2026-12-29&backLevel=2&id=12611")
                "https://office.chaoxing.com/front/third/apps/seat/select?day=2026-12-29&backLevel=2&id=12611" ->
                    SeatHttpResponse(200, """<html><body><input name="submit_enc" value="synthetic"></body></html>""")
                else -> error("未核实的页面不应继续请求")
            }
        }
        val result = adapter(transport).reserve(segment)
        assertTrue(result is SeatWriteResult.NeedsHuman)
        assertTrue((result as SeatWriteResult.NeedsHuman).message.contains("官方页面"))
        assertEquals(listOf("GET", "GET"), transport.requests.map { it.method })
    }

    @Test
    fun `官方风险配置启用缺失类型不符或查询失败都必须停在提交之前`() = runTest {
        val risks = listOf(
            SeatHttpResponse(200, riskBody("true")),
            SeatHttpResponse(200, riskBody("\"false\"")),
            SeatHttpResponse(200, riskBody("null")),
            SeatHttpResponse(200, """{"success":true,"data":{}}"""),
            SeatHttpResponse(200, """{"success":false,"data":{"riskCheckOpen":false}}"""),
            SeatHttpResponse(503),
        )
        for (response in risks) {
            val transport = thirdFlow(risk = response)
            assertTrue(adapter(transport).reserve(segment) is SeatWriteResult.NeedsHuman)
            assertEquals(listOf(selectUrl, thirdPage, thirdRoomUrl, riskConfigUrl), transport.requests.map { it.url })
        }
    }

    @Test
    fun `房间安全验证启用或房间身份配置不完整禁止直接预约`() = runTest {
        val rooms = listOf(
            SeatHttpResponse(200, officialRoomBody(security = "1")),
            SeatHttpResponse(200, officialRoomBody(security = "\"0\"")),
            SeatHttpResponse(200, officialRoomBody(security = "null")),
            SeatHttpResponse(200, officialRoomBody(dept = "null")),
            SeatHttpResponse(200, officialRoomBody(roomId = 11107)),
            SeatHttpResponse(200, officialRoomBody().replace("\"securityVerify\":0,", "")),
            SeatHttpResponse(500),
        )
        for (response in rooms) {
            val transport = thirdFlow(room = response)
            assertTrue(adapter(transport).reserve(segment) is SeatWriteResult.NeedsHuman)
            assertEquals(listOf(selectUrl, thirdPage, thirdRoomUrl), transport.requests.map { it.url })
        }
    }

    @Test
    fun `官方页面含明确挑战或签名上下文缺失必须停止而不是推测空字段`() = runTest {
        val pages = listOf(
            officialThirdPage + "<div>请完成安全验证</div>",
            officialThirdPage.replace("var deptIdEnc = '';", ""),
            officialThirdPage.replace("name=\"submit_enc\"", "name=\"not_submit_enc\""),
            officialThirdPage.replace("seat_select_third.js", "other.js"),
            officialThirdPage.replace("var deptIdEnc = '';", "var deptIdEnc = ''; var deptIdEnc = 'conflict';"),
            officialThirdPage.replace("var fidEnc = '';", "var fidEnc = ''; var fidEnc = 'conflict';"),
            officialThirdPage.replace("var fidEnc = '';", "var fidEnc = ''; var wyToken = 'challenge';"),
        )
        for (page in pages) {
            val transport = thirdFlow(html = page)
            assertTrue(adapter(transport).reserve(segment) is SeatWriteResult.NeedsHuman)
            assertEquals(listOf(selectUrl, thirdPage), transport.requests.map { it.url })
        }
    }


    private val inertValidatorTitle =
        """<div class="number_validator_pop" v-show="captchaShow">
            <div class="number_validator_top">{{ ${'$'}t('预约前安全验证') }}<span class="close" @click="captchaShow = false"></span></div>
            <img v-bind:src="captchaUrl">
            </div>"""

    @Test
    fun `官方初始隐藏验证码标题不是现行挑战且仍须最新两项明确关闭配置`() = runTest {
        val page = officialThirdPage.replace("var deptIdEnc = '';\nvar fidEnc = '';", "var other = 1, deptIdEnc = '', fidEnc = 'explicit-context';") +
            inertValidatorTitle
        val transport = thirdFlow(html = page)
        assertEquals(SeatWriteResult.Ok("R-test"), adapter(transport).reserve(segment))
        assertEquals(listOf(selectUrl, thirdPage, thirdRoomUrl, riskConfigUrl, submitUrl), transport.requests.map { it.url })
        assertTrue(transport.requests[2].body.orEmpty().contains("fidEnc=explicit-context"))
        val riskEnabled = thirdFlow(html = page, risk = SeatHttpResponse(200, riskBody("true")))
        assertTrue(adapter(riskEnabled).reserve(segment) is SeatWriteResult.NeedsHuman)
        assertEquals(listOf(selectUrl, thirdPage, thirdRoomUrl, riskConfigUrl), riskEnabled.requests.map { it.url })
        val captchaEnabled = thirdFlow(html = page, room = SeatHttpResponse(200, officialRoomBody(security = "1")))
        assertTrue(adapter(captchaEnabled).reserve(segment) is SeatWriteResult.NeedsHuman)
        assertEquals(listOf(selectUrl, thirdPage, thirdRoomUrl), captchaEnabled.requests.map { it.url })
    }

    @Test
    fun `已确认同一初始隐藏标题在空关闭按钮之后同样只过滤静态标题`() = runTest {
        val fragment = """<div class="number_validator_pop" v-show="captchaShow">
            <div class="number_validator_top"><span class="close" @click="captchaShow = false"></span>安全验证</div>
            </div>"""
        val transport = thirdFlow(html = officialThirdPage + fragment)
        assertEquals(SeatWriteResult.Ok("R-test"), adapter(transport).reserve(segment))
        assertEquals(listOf(selectUrl, thirdPage, thirdRoomUrl, riskConfigUrl, submitUrl), transport.requests.map { it.url })
    }

    @Test
    fun `只有经验证的隐藏标题例外而活动未知或其它安全提示仍拒绝提交`() = runTest {
        val badTitles = listOf(
            inertValidatorTitle.replace("v-show=\"captchaShow\"", ""),
            inertValidatorTitle.replace("v-show=\"captchaShow\"", "v-show=\"true\""),
            inertValidatorTitle.replace("v-show=\"captchaShow\"", "style=\"display:none\""),
            inertValidatorTitle.replace("v-show=\"captchaShow\"", "v-if=\"captchaShow\""),
            inertValidatorTitle.replace("number_validator_pop", "other_pop"),
            inertValidatorTitle.replace("number_validator_top", "other_top"),
            inertValidatorTitle.replace("class=\"close\" @click=\"captchaShow = false\"", "class=\"close\""),
            inertValidatorTitle.replace("</span>", "actual challenge</span>"),
            inertValidatorTitle.replace("class=\"number_validator_top\"", "class=\"number_validator_top\" title=\"extra\""),
            inertValidatorTitle.replace("预约前安全验证", "请安全验证"),
            inertValidatorTitle.replace("预约前安全验证", "请立即完成安全验证"),
            inertValidatorTitle + "<div>{{ ${'$'}t('预约前安全验证') }}</div>",
            inertValidatorTitle + "<div>请完成验证</div>",
            inertValidatorTitle.replace("<img v-bind:src=\"captchaUrl\">", "<img v-bind:src=\"captchaUrl\"><div>安全验证失败</div>"),
        )
        for (fragment in badTitles) {
            val transport = thirdFlow(html = officialThirdPage + fragment)
            assertTrue(adapter(transport).reserve(segment) is SeatWriteResult.NeedsHuman)
            assertEquals(listOf(selectUrl, thirdPage), transport.requests.map { it.url })
        }
    }

    @Test
    fun `页面逗号及独立赋值的明确空机构字段与非空fid上下文按原值使用`() = runTest {
        val variants = listOf(
            "var other = 1, deptIdEnc = '', fidEnc = 'explicit-context';",
            "deptIdEnc = ''; fidEnc = 'explicit-context';",
        )
        for (declarations in variants) {
            val page = officialThirdPage.replace("var deptIdEnc = '';\nvar fidEnc = '';", declarations)
            val transport = thirdFlow(html = page)
            assertEquals(SeatWriteResult.Ok("R-test"), adapter(transport).reserve(segment))
            assertTrue(transport.requests[2].body.orEmpty().contains("fidEnc=explicit-context"))
            assertTrue(transport.requests.last().body.orEmpty().contains("deptIdEnc="))
        }
    }

    @Test
    fun `注释字符串属性或冲突动态赋值不能当作页面明示机构字段`() = runTest {
        val invalid = listOf(
            "// var deptIdEnc = '';",
            "/* var deptIdEnc = ''; */",
            """var text = "var deptIdEnc = '';";""",
            "other.deptIdEnc = '';",
            "var other = 1, deptIdEnc = ''; deptIdEnc = 'conflict';",
            "var other = 1, deptIdEnc = ''; deptIdEnc = getValue();",
            "var other = 1, deptIdEnc = ''; fidEnc = 'one'; fidEnc = 'two';",
        )
        for (assignment in invalid) {
            val page = officialThirdPage.replace("var deptIdEnc = '';\nvar fidEnc = '';", assignment)
            val transport = thirdFlow(html = page)
            assertTrue(adapter(transport).reserve(segment) is SeatWriteResult.NeedsHuman)
            assertEquals(listOf(selectUrl, thirdPage), transport.requests.map { it.url })
        }
    }

    @Test
    fun `已证实官方第三页的唯一id隐藏签名盐没有name时仍按原值签名`() = runTest {
        val page = officialThirdPage.replace(
            "name=\"submit_enc\"", "id=\"submit_enc\" type=\"hidden\"",
        )
        val transport = thirdFlow(html = page)
        assertEquals(SeatWriteResult.Ok("R-test"), adapter(transport).reserve(segment))
        assertEquals(listOf(selectUrl, thirdPage, thirdRoomUrl, riskConfigUrl, submitUrl), transport.requests.map { it.url })
        val body = transport.requests.last().body.orEmpty()
        val fields = mapOf(
            "deptIdEnc" to "", "roomId" to "12611", "day" to "2026-12-29", "startTime" to "08:00",
            "endTime" to "14:00", "seatNum" to "001", "captcha" to "", "wyToken" to "",
        )
        assertTrue(body.contains("enc=" + ChaoxingSeatSignature.enc(fields, "synthetic-page-salt")))
    }

    @Test
    fun `第三页签名盐缺失为空重复冲突或id非隐藏字段一律停止`() = runTest {
        val pages = listOf(
            officialThirdPage + """<input id="submit_enc" type="hidden" value="synthetic-page-salt">""",
            officialThirdPage.replace("name=\"submit_enc\"", "id=\"submit_enc\" name=\"other\" type=\"hidden\""),
            officialThirdPage.replace("name=\"submit_enc\"", "id=\"submit_enc\" type=\"text\""),
            officialThirdPage.replace("name=\"submit_enc\"", "id=\"submit_enc\" type=\"hidden\"")
                .replace("value=\"synthetic-page-salt\"", "value=\"\""),
        )
        for (page in pages) {
            val transport = thirdFlow(html = page)
            assertTrue(adapter(transport).reserve(segment) is SeatWriteResult.NeedsHuman)
            assertEquals(listOf(selectUrl, thirdPage), transport.requests.map { it.url })
        }
    }

    @Test
    fun `官方返回支付跳转不能被当作已经预约成功`() = runTest {
        val transport = thirdFlow(submitted = SeatHttpResponse(200, """{"success":true,"data":{"payUrl":"https://example.invalid/pay","seatReserve":{}}}"""))
        assertTrue(adapter(transport).reserve(segment) is SeatWriteResult.NeedsHuman)
        assertEquals(1, transport.requests.count { it.url == submitUrl })
    }

    @Test
    fun `同站跳转也不能改变用户确认的阅览室日期或路径并不得携带新增参数`() = runTest {
        val unsafe = listOf(
            thirdPage.replace("https://", "http://"),
            thirdPage.replace("office.chaoxing.com", "example.invalid"),
            thirdPage.replace("office.chaoxing.com", "office.chaoxing.com:444"),
            thirdPage.replace("office.chaoxing.com", "other@office.chaoxing.com"),
            thirdPage.replace("/front/third/apps/seat/select", "/data/apps/seat/submit"),
            thirdPage.replace("id=12611", "id=11107"),
            thirdPage.replace("2026-12-29", "2026-12-30"),
            thirdPage.replace("backLevel=2", "backLevel=1"),
            thirdPage + "&unknown=1",
            thirdPage + "&id=12611",
            thirdPage + "#fragment",
            thirdPage.substringBefore('?'),
        )
        for (location in unsafe) {
            val transport = Recorder { SeatHttpResponse(302, location = location) }
            assertFalse(adapter(transport).reserve(segment) is SeatWriteResult.Ok)
            assertEquals(1, transport.requests.size)
        }
    }

    @Test
    fun `选座页循环重定向停止且不访问提交地址`() = runTest {
        val transport = Recorder { request ->
            when (request.url) {
                selectUrl -> SeatHttpResponse(302, location = thirdPage)
                thirdPage -> SeatHttpResponse(302, location = selectUrl)
                else -> error("不应发预约请求")
            }
        }
        assertFalse(adapter(transport).reserve(segment) is SeatWriteResult.Ok)
        assertEquals(listOf(selectUrl, thirdPage), transport.requests.map { it.url })
    }

    @Test
    fun `跳转后即便签名字段存在也不能绕过官方安全提示且不提交`() = runTest {
        val transport = Recorder { request ->
            when (request.url) {
                selectUrl -> SeatHttpResponse(302, location = thirdPage)
                thirdPage -> SeatHttpResponse(200, signedPage + "<div>请完成安全验证</div>")
                else -> error("不应发预约请求")
            }
        }
        assertTrue(adapter(transport).reserve(segment) is SeatWriteResult.NeedsHuman)
        assertEquals(listOf(selectUrl, thirdPage), transport.requests.map { it.url })
    }

    @Test
    fun `实际提交响应重定向无论目标为何都不得再次发请求`() = runTest {
        val transport = Recorder { request ->
            if (request.url == selectUrl) SeatHttpResponse(200, signedPage)
            else SeatHttpResponse(302, location = thirdPage)
        }
        assertFalse(adapter(transport).reserve(segment) is SeatWriteResult.Ok)
        assertEquals(listOf("GET", "POST"), transport.requests.map { it.method })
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
    fun `取消走真实路径_签到签退已实现不再返回未实现`() = runTest {
        val transport = Recorder { SeatHttpResponse(200, """{"success":true}""") }
        val write = adapter(transport)
        assertEquals(SeatWriteResult.Ok(null), write.cancel("R-001"))
        assertEquals(1, transport.requests.size)
        assertEquals(
            "https://office.chaoxing.com/data/apps/seat/cancel?id=R-001",
            transport.requests[0].url,
        )

        val before = transport.requests.size
        val checkIn = write.checkIn(segment.copy(reserveId = "R-001"))
        val checkOut = write.checkOut(segment.copy(reserveId = "R-001"))
        assertEquals(SeatWriteResult.Ok(null), checkIn)
        assertEquals(SeatWriteResult.Ok(null), checkOut)
        assertEquals(before + 2, transport.requests.size)
        assertTrue(transport.requests.none { it.url.contains("NOT_IMPLEMENTED") })
    }

    private val reservedSegment = segment.copy(reserveId = "R-001")
    private val operationUrl = "https://office.chaoxing.com/front/apps/seat/code?id=12611&seatNum=001"

    @Test
    fun `签到走真实路径_sign带Cookie与Referer且不发页面token或签名`() = runTest {
        assertEquals(operationUrl, ChaoxingSeatWriteAdapter.operationPageUrl(12611, "001"))
        val transport = Recorder { SeatHttpResponse(200, """{"success":true,"msg":"签到成功"}""") }
        val result = adapter(transport).checkIn(reservedSegment)
        assertEquals(SeatWriteResult.Ok(null), result)
        val request = transport.requests.single()
        assertEquals("GET", request.method)
        assertEquals("https://office.chaoxing.com/data/apps/seat/sign?id=R-001", request.url)
        assertEquals(operationUrl, request.headers["Referer"])
        assertEquals("UID=secret", request.headers["Cookie"])
        assertEquals(null, request.body)
        assertFalse(request.url.contains("token"))
        assertFalse(request.url.contains("captcha"))
        assertFalse(request.url.contains("enc="))
    }

    @Test
    fun `签退走真实路径_signback带Cookie与Referer且不重复发参数`() = runTest {
        val transport = Recorder { SeatHttpResponse(200, """{"success":true,"msg":"签退成功"}""") }
        val result = adapter(transport).checkOut(reservedSegment)
        assertEquals(SeatWriteResult.Ok(null), result)
        val request = transport.requests.single()
        assertEquals("GET", request.method)
        assertEquals("https://office.chaoxing.com/data/apps/seat/signback?id=R-001", request.url)
        assertEquals(operationUrl, request.headers["Referer"])
        assertEquals("UID=secret", request.headers["Cookie"])
        assertFalse(request.url.contains("sign?"))
    }

    @Test
    fun `签到签退响应按信封分类_成功与业务消息保留原文`() = runTest {
        val successShapes = listOf(
            """{"success":true,"msg":"签到成功"}""",
            """{"success":true,"data":null}""",
            """{"result":1,"msg":"ok"}""",
        )
        for (body in successShapes) {
            val transport = Recorder { SeatHttpResponse(200, body) }
            assertEquals(SeatWriteResult.Ok(null), adapter(transport).checkIn(reservedSegment))
        }

        val notYet = Recorder { SeatHttpResponse(200, """{"success":false,"msg":"还未到签到时间"}""") }
        val notYetResult = adapter(notYet).checkIn(reservedSegment) as SeatWriteResult.BusinessError
        assertTrue(notYetResult.message.contains("还未到签到时间"))

        val already = Recorder { SeatHttpResponse(200, """{"success":false,"msg":"您已经签到过了"}""") }
        val alreadyResult = adapter(already).checkIn(reservedSegment) as SeatWriteResult.BusinessError
        assertTrue(alreadyResult.message.contains("已经签到"))

        val alreadyOut = Recorder { SeatHttpResponse(200, """{"success":false,"msg":"已经签退"}""") }
        val alreadyOutResult = adapter(alreadyOut).checkOut(reservedSegment) as SeatWriteResult.BusinessError
        assertTrue(alreadyOutResult.message.contains("已经签退"))

        val noReserve = Recorder { SeatHttpResponse(200, """{"success":false,"msg":"预约不存在"}""") }
        val noReserveResult = adapter(noReserve).checkIn(reservedSegment) as SeatWriteResult.BusinessError
        assertTrue(noReserveResult.message.contains("预约不存在"))

        val broken = Recorder { SeatHttpResponse(200, """{"success":true,"data":""") }
        assertTrue(adapter(broken).checkIn(reservedSegment) is SeatWriteResult.BusinessError)
    }

    @Test
    fun `签到风控_会话过期_传输失败与解析失败显式分类`() = runTest {
        val risk = Recorder { SeatHttpResponse(200, """{"success":false,"msg":"需要完成安全验证"}""") }
        val riskResult = adapter(risk).checkIn(reservedSegment) as SeatWriteResult.NeedsHuman
        assertTrue(riskResult.message.contains("安全验证"))

        val captchaPage = Recorder { SeatHttpResponse(200, "<html><body>请完成验证后继续</body></html>") }
        assertTrue(adapter(captchaPage).checkIn(reservedSegment) is SeatWriteResult.NeedsHuman)

        val loginRedirect = Recorder {
            SeatHttpResponse(302, "", location = "https://passport2.chaoxing.com/login")
        }
        assertTrue(adapter(loginRedirect).checkIn(reservedSegment) is SeatWriteResult.SessionExpired)

        val loginHtml = Recorder {
            SeatHttpResponse(200, "<html><body><form>请输入密码详情</form>统一身份认证</body></html>")
        }
        assertTrue(adapter(loginHtml).checkOut(reservedSegment) is SeatWriteResult.SessionExpired)

        val online = Recorder { SeatHttpResponse(0) }
        assertTrue(adapter(online).checkIn(reservedSegment) is SeatWriteResult.TransportFailed)
    }

    @Test
    fun `签到缺少Cookie或预约编号时不发请求`() = runTest {
        val noCookie = Recorder { SeatHttpResponse(200, """{"success":true}""") }
        assertTrue(adapter(noCookie, cookie = null).checkIn(reservedSegment) is SeatWriteResult.SessionExpired)
        assertTrue(noCookie.requests.isEmpty())

        val noId = Recorder { SeatHttpResponse(200, """{"success":true}""") }
        val result = adapter(noId).checkIn(segment)
        assertTrue(result is SeatWriteResult.BusinessError)
        assertTrue(noId.requests.isEmpty())
    }
}
