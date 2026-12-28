package edu.swun.aci.seat

import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SeatJsonParserTest {

    private val date = LocalDate.of(2026, 12, 29)

    @Test
    fun `识别成功_会话过期_业务错误三种信封`() {
        assertTrue(SeatJsonParser.classify("""{"code":0,"msg":"success","data":{}}""") is SeatJsonParser.Envelope.Ok)
        assertTrue(SeatJsonParser.classify("""{"result":1,"data":[]}""") is SeatJsonParser.Envelope.Ok)
        assertTrue(SeatJsonParser.classify("""{"success":true,"data":[]}""") is SeatJsonParser.Envelope.Ok)
        assertTrue(SeatJsonParser.classify("""[{"seatNum":"001"}]""") is SeatJsonParser.Envelope.Ok)

        val expired = SeatJsonParser.classify("""{"code":401,"msg":"未登录"}""")
        assertTrue(expired is SeatJsonParser.Envelope.SessionExpired)

        val expiredByMessage = SeatJsonParser.classify("""{"success":false,"msg":"登录已过期，请重新登录"}""")
        assertTrue(expiredByMessage is SeatJsonParser.Envelope.SessionExpired)

        val business = SeatJsonParser.classify("""{"code":500,"msg":"系统繁忙"}""")
        val biz = assertInstanceOf(SeatJsonParser.Envelope.BusinessError::class.java, business)
        assertEquals("500", biz.code)
        assertEquals("系统繁忙", biz.message)

        val http = SeatJsonParser.classify("", httpStatus = 403)
        assertTrue(http is SeatJsonParser.Envelope.SessionExpired)
        val notFound = SeatJsonParser.classify("not found", httpStatus = 404)
        assertTrue(notFound is SeatJsonParser.Envelope.BusinessError)
    }

    @Test
    fun `非JSON登录页HTML判为会话过期_普通错误页判为业务错误`() {
        val loginHtml = "<html><body><form action=\"/login\"><input name=\"password\">统一身份认证 登录</form></body></html>"
        assertTrue(SeatJsonParser.classify(loginHtml) is SeatJsonParser.Envelope.SessionExpired)
        val errorHtml = "<html><body>404 Not Found</body></html>"
        assertTrue(SeatJsonParser.classify(errorHtml) is SeatJsonParser.Envelope.BusinessError)
    }

    @Test
    fun `解析真实getusedtimes的毫秒时间戳成对数组`() {
        // 2026-12-29 08:00–09:30 Asia/Shanghai
        val body = """{"success":true,"data":[[1798502400000,1798507800000]]}"""
        val parsed = assertInstanceOf(
            SeatJsonParser.UsedTimesParse.Ok::class.java,
            SeatJsonParser.parseUsedTimes(body, "001", date),
        )
        assertEquals(listOf(MinuteRange(480, 570)), parsed.used)
    }

    @Test
    fun `毫秒时间戳也接受字符串数字并合并相邻区间`() {
        val body = """{"success":true,"data":[["1798502400000","1798506000000"],["1798506000000","1798507800000"]]}"""
        val parsed = assertInstanceOf(
            SeatJsonParser.UsedTimesParse.Ok::class.java,
            SeatJsonParser.parseUsedTimes(body, "001", date),
        )
        assertEquals(listOf(MinuteRange(480, 570)), parsed.used)
    }

    @Test
    fun `毫秒时间戳跨天按查询日裁剪`() {
        // 2026-12-28 23:30 -> 2026-12-29 01:00 Asia/Shanghai
        val body = """{"success":true,"data":[[1798471800000,1798477200000]]}"""
        val on29 = assertInstanceOf(
            SeatJsonParser.UsedTimesParse.Ok::class.java,
            SeatJsonParser.parseUsedTimes(body, "001", LocalDate.of(2026, 12, 29)),
        )
        assertEquals(listOf(MinuteRange(0, 60)), on29.used)

        val on28 = assertInstanceOf(
            SeatJsonParser.UsedTimesParse.Ok::class.java,
            SeatJsonParser.parseUsedTimes(body, "001", LocalDate.of(2026, 12, 28)),
        )
        assertEquals(listOf(MinuteRange(1410, 1440)), on28.used)
    }

    @Test
    fun `毫秒时间戳部分覆盖向下取整起点向上取整终点`() {
        // 08:00:30 -> 08:59:30 Asia/Shanghai
        val body = """{"success":true,"data":[[1798502430000,1798505970000]]}"""
        val parsed = assertInstanceOf(
            SeatJsonParser.UsedTimesParse.Ok::class.java,
            SeatJsonParser.parseUsedTimes(body, "001", date),
        )
        assertEquals(listOf(MinuteRange(480, 540)), parsed.used)
    }

    @Test
    fun `毫秒时间戳缺少查询日期时返回业务错误而不是当成未占用`() {
        val body = """{"success":true,"data":[[1798502400000,1798507800000]]}"""
        val parsed = SeatJsonParser.parseUsedTimes(body, "001")
        val error = assertInstanceOf(SeatJsonParser.UsedTimesParse.BusinessError::class.java, parsed)
        assertTrue(error.message.contains("查询日期"))
    }

    @Test
    fun `空数据数组表示全天未占用`() {
        val parsed = assertInstanceOf(
            SeatJsonParser.UsedTimesParse.Ok::class.java,
            SeatJsonParser.parseUsedTimes("""{"success":true,"data":[]}""", "001", date),
        )
        assertTrue(parsed.used.isEmpty())
    }

    @Test
    fun `保留兼容形状_HHmm字符串与startTime对象`() {
        val body = """
            {"code":0,"msg":"success","data":[
              {"startTime":"08:00","endTime":"09:00"},
              {"start":"10:30:00","end":"11:30:00"}
            ]}
        """.trimIndent()
        val parsed = assertInstanceOf(SeatJsonParser.UsedTimesParse.Ok::class.java, SeatJsonParser.parseUsedTimes(body, "001"))
        assertEquals(
            listOf(MinuteRange(480, 540), MinuteRange(630, 690)),
            parsed.used,
        )

        val nested = """{"result":1,"data":{"seatNum":"001","times":[{"beginTime":"13:00","endTime":"14:30"}]}}"""
        val nestedParsed = assertInstanceOf(SeatJsonParser.UsedTimesParse.Ok::class.java, SeatJsonParser.parseUsedTimes(nested, "001"))
        assertEquals(listOf(MinuteRange(780, 870)), nestedParsed.used)

        val strings = """{"code":0,"data":{"usedTimes":["15:00~16:00","16:00-16:30"]}}"""
        val stringParsed = assertInstanceOf(SeatJsonParser.UsedTimesParse.Ok::class.java, SeatJsonParser.parseUsedTimes(strings, "001"))
        assertEquals(listOf(MinuteRange(900, 990)), stringParsed.used)
    }

    @Test
    fun `解析座位号作键与纯分钟数时间`() {
        val body = """{"code":0,"data":{"001":[{"start":480,"end":600}],"002":["09:00-10:00"]}}"""
        val first = assertInstanceOf(SeatJsonParser.UsedTimesParse.Ok::class.java, SeatJsonParser.parseUsedTimes(body, "001"))
        assertEquals(listOf(MinuteRange(480, 600)), first.used)
        val second = assertInstanceOf(SeatJsonParser.UsedTimesParse.Ok::class.java, SeatJsonParser.parseUsedTimes(body, "002"))
        assertEquals(listOf(MinuteRange(540, 600)), second.used)
    }

    @Test
    fun `解析used标记`() {
        val full = assertInstanceOf(
            SeatJsonParser.UsedTimesParse.Ok::class.java,
            SeatJsonParser.parseUsedTimes("""{"code":0,"data":[{"used":true}]}""", "001"),
        )
        assertEquals(listOf(MinuteRange(0, 1440)), full.used)
    }

    @Test
    fun `解析getusedtimes的会话过期与业务错误`() {
        val expired = SeatJsonParser.parseUsedTimes("""{"code":401,"msg":"未登录"}""", "001")
        assertInstanceOf(SeatJsonParser.UsedTimesParse.SessionExpired::class.java, expired)
        val biz = SeatJsonParser.parseUsedTimes("""{"code":500,"msg":"系统繁忙"}""", "001")
        assertInstanceOf(SeatJsonParser.UsedTimesParse.BusinessError::class.java, biz)
        val malformed = SeatJsonParser.parseUsedTimes("<html>oops</html>", "001")
        assertInstanceOf(SeatJsonParser.UsedTimesParse.BusinessError::class.java, malformed)
    }

    @Test
    fun `时间文本解析覆盖常见形态`() {
        assertEquals(480, SeatJsonParser.parseTimeToMinute("08:00"))
        assertEquals(480, SeatJsonParser.parseTimeToMinute("08:00:00"))
        assertEquals(480, SeatJsonParser.parseTimeToMinute("0800"))
        assertEquals(480, SeatJsonParser.parseTimeToMinute("800"))
        assertEquals(480, SeatJsonParser.parseTimeToMinute("480"))
        assertEquals(480, SeatJsonParser.parseTimeToMinute("2026-12-29T08:00:00"))
        assertEquals(870, SeatJsonParser.parseTimeToMinute("14:30"))
        assertEquals(1440, SeatJsonParser.parseTimeToMinute("24:00"))
        assertNull(SeatJsonParser.parseTimeToMinute("abc"))
        assertNull(SeatJsonParser.parseTimeToMinute("25:00"))
    }

    @Test
    fun `时间段文本解析覆盖连字符与波浪号`() {
        assertEquals(MinuteRange(480, 540), SeatJsonParser.parseTimeRangeString("08:00-09:00"))
        assertEquals(MinuteRange(480, 540), SeatJsonParser.parseTimeRangeString("08:00 ~ 09:00"))
        assertEquals(MinuteRange(480, 540), SeatJsonParser.parseTimeRangeString("08:00 至 09:00"))
        assertEquals(MinuteRange(1380, 1440), SeatJsonParser.parseTimeRangeString("23:00-00:00"))
        assertNull(SeatJsonParser.parseTimeRangeString("09:00-08:00"))
        assertNull(SeatJsonParser.parseTimeRangeString("08:00"))
    }

    @Test
    fun `由已占用区间生成可用性_占用的30分钟格不可用`() {
        val used = listOf(MinuteRange(480, 570)) // 08:00–09:30
        val availability = SeatAvailability.fromUsedIntervals("001", used)
        assertEquals(false, availability.isAvailableAtSlot(16)) // 08:00–08:30
        assertEquals(false, availability.isAvailableAtSlot(17)) // 08:30–09:00
        assertEquals(false, availability.isAvailableAtSlot(18)) // 09:00–09:30
        assertEquals(true, availability.isAvailableAtSlot(19)) // 09:30–10:00
        assertEquals(false, availability.isFullyAvailable())
        assertTrue(SeatAvailability.allDay("001").isFullyAvailable())
    }

    @Test
    fun `会话状态由Cookie与实际探测共同判定`() {
        val success = SeatReadResult.Success(12611, date, emptyList())
        assertEquals(SeatSessionState.NOT_LOGGED_IN, SeatSessionEvaluator.evaluate(false, success))
        assertEquals(SeatSessionState.CONNECTED, SeatSessionEvaluator.evaluate(true, success))
        assertEquals(
            SeatSessionState.EXPIRED,
            SeatSessionEvaluator.evaluate(true, SeatReadResult.SessionExpired("x")),
        )
        assertEquals(
            SeatSessionState.CHECK_FAILED,
            SeatSessionEvaluator.evaluate(true, SeatReadResult.TransportFailed("x")),
        )
        assertEquals(SeatSessionState.CHECK_FAILED, SeatSessionEvaluator.evaluate(true, null))
    }
}
