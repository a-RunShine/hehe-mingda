package edu.swun.aci.seat

import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChaoxingSeatReadAdapterTest {

    private val date = LocalDate.of(2026, 12, 29)

    @Test
    fun `getusedtimes地址与真实契约一致且只读`() {
        assertEquals(
            "https://office.chaoxing.com/front/apps/seat/select?id=12611&day=2026-12-29",
            ChaoxingSeatEndpoints.entryUrl(12611, date),
        )
        // 真实契约：/data/apps/seat/getusedtimes（没有多一层 /seat/）
        assertEquals(
            "https://office.chaoxing.com/data/apps/seat/getusedtimes?roomId=12611&seatNum=001&day=2026-12-29",
            ChaoxingSeatEndpoints.usedTimesUrl(12611, "001", date),
        )
        assertTrue(!ChaoxingSeatEndpoints.usedTimesUrl(12611, "001", date).contains("/data/apps/seat/seat/"))
        // 阶段 1 只构造只读 GET 地址，不出现写操作路径。
        val url = ChaoxingSeatEndpoints.usedTimesUrl(12611, "001", date)
        assertTrue(url.startsWith("https://office.chaoxing.com/data/apps/seat/"))
        assertTrue(!url.contains("submit") && !url.contains("cancel") && !url.contains("sign"))
    }

    @Test
    fun `没有超星Cookie时不发请求直接返回会话过期`() = runTest {
        var calls = 0
        val adapter = ChaoxingSeatReadAdapter(
            cookieHeader = { null },
            httpGet = { _, _ -> calls++; SeatHttpResponse(200, "{}") },
        )
        val result = adapter.readDay(SeatDayRequest(12611, date, listOf("001")))
        assertTrue(result is SeatReadResult.SessionExpired)
        assertEquals(0, calls)
    }

    @Test
    fun `成功解析真实getusedtimes的毫秒时间戳对并换算成可用格`() = runTest {
        // 2026-12-29 08:00–09:30 Asia/Shanghai
        val usedRange = """{"success":true,"data":[[1798502400000,1798507800000]]}"""
        val empty = """{"success":true,"data":[]}"""
        val adapter = ChaoxingSeatReadAdapter(
            cookieHeader = { "UID=secret" },
            httpGet = { url, _ ->
                if (url.contains("getusedtimes") && url.contains("seatNum=001")) {
                    SeatHttpResponse(200, usedRange)
                } else {
                    SeatHttpResponse(200, empty)
                }
            },
        )
        val result = adapter.readDay(SeatDayRequest(12611, date, listOf("001", "002")))
        val success = result as SeatReadResult.Success
        assertEquals(12611, success.roomId)
        assertEquals(date, success.date)
        val first = success.availabilities.first { it.seat == "001" }
        assertEquals(false, first.isAvailableAtSlot(16)) // 08:00–08:30
        assertEquals(false, first.isAvailableAtSlot(17)) // 08:30–09:00
        assertEquals(false, first.isAvailableAtSlot(18)) // 09:00–09:30
        assertEquals(true, first.isAvailableAtSlot(19)) // 09:30–10:00
        val second = success.availabilities.first { it.seat == "002" }
        assertTrue(second.isFullyAvailable())
    }

    @Test
    fun `HTTP401与登录HTML都归为会话过期`() = runTest {
        val unauthorized = ChaoxingSeatReadAdapter(
            cookieHeader = { "UID=secret" },
            httpGet = { _, _ -> SeatHttpResponse(401, "unauthorized") },
        )
        assertTrue(unauthorized.readDay(SeatDayRequest(12611, date, listOf("001"))) is SeatReadResult.SessionExpired)

        val loginPage = ChaoxingSeatReadAdapter(
            cookieHeader = { "UID=secret" },
            httpGet = { _, _ -> SeatHttpResponse(200, "<html>请先登录 统一身份认证</html>") },
        )
        assertTrue(loginPage.readDay(SeatDayRequest(12611, date, listOf("001"))) is SeatReadResult.SessionExpired)

        val redirect = ChaoxingSeatReadAdapter(
            cookieHeader = { "UID=secret" },
            httpGet = { _, _ -> SeatHttpResponse(302, "", location = "https://passport2.chaoxing.com/login") },
        )
        // 跳到同属超星域的 passport 页不算过期；核心仍按响应体分类。
        assertTrue(redirect.readDay(SeatDayRequest(12611, date, listOf("001"))) is SeatReadResult.BusinessError)
    }

    @Test
    fun `网络失败返回传输失败_业务错误返回业务错误`() = runTest {
        val transport = ChaoxingSeatReadAdapter(
            cookieHeader = { "UID=secret" },
            httpGet = { _, _ -> SeatHttpResponse(0) },
        )
        assertTrue(transport.readDay(SeatDayRequest(12611, date, listOf("001"))) is SeatReadResult.TransportFailed)

        val business = ChaoxingSeatReadAdapter(
            cookieHeader = { "UID=secret" },
            httpGet = { _, _ -> SeatHttpResponse(200, """{"success":false,"msg":"系统繁忙"}""") },
        )
        val result = business.readDay(SeatDayRequest(12611, date, listOf("001")))
        val error = result as SeatReadResult.BusinessError
        assertTrue(error.message.contains("系统繁忙"))
    }

    @Test
    fun `getusedtimes失败直接返回明确错误_不再回退到seatgrid`() = runTest {
        val requested = mutableListOf<String>()
        val adapter = ChaoxingSeatReadAdapter(
            cookieHeader = { "UID=secret" },
            httpGet = { url, _ ->
                requested += url
                SeatHttpResponse(200, """{"success":false,"msg":"接口不存在"}""")
            },
        )
        val result = adapter.readDay(SeatDayRequest(12611, date, listOf("001", "002")))
        assertTrue(result is SeatReadResult.BusinessError)
        assertEquals(1, requested.size)
        assertTrue(requested.single().contains("/data/apps/seat/getusedtimes"))
        assertTrue(requested.none { it.contains("seatgrid") })
    }

    @Test
    fun `候选为空时返回空成功列表`() = runTest {
        val adapter = ChaoxingSeatReadAdapter(
            cookieHeader = { "UID=secret" },
            httpGet = { _, _ -> SeatHttpResponse(200, "{}") },
        )
        val result = adapter.readDay(SeatDayRequest(12611, date, emptyList()))
        assertEquals(SeatReadResult.Success(12611, date, emptyList<SeatAvailability>()), result)
    }

    @Test
    fun `预约列表地址使用真实契约并宽松解析脱敏样本`() = runTest {
        assertEquals(
            "https://office.chaoxing.com/data/apps/seat/reservelist?indexId=0&pageSize=100&type=-1",
            ChaoxingSeatEndpoints.reserveListUrl(),
        )
        val sample = """
            {
              "success": true,
              "data": {
                "reserveList": [
                  {"id":"R0001","seatNum":"001","startTime":"08:00","endTime":"14:00","day":"2026-12-29"},
                  {"reserveId":"R0002","seatNum":"7","startTime":"2026-12-29 14:00:00","endTime":"2026-12-29 18:00:00"}
                ]
              }
            }
        """.trimIndent()
        val requests = mutableListOf<String>()
        val adapter = ChaoxingSeatReadAdapter(
            cookieHeader = { "UID=secret" },
            httpGet = { url, _ ->
                requests += url
                SeatHttpResponse(200, sample)
            },
        )
        val result = adapter.myReservations(date)
        val success = result as SeatReservationsResult.Success
        assertEquals(date, success.date)
        assertEquals(2, success.reservations.size)
        assertEquals("R0001", success.reservations[0].reserveId)
        assertEquals("001", success.reservations[0].seat)
        assertEquals(8 * 60, success.reservations[0].startMinute)
        assertEquals(14 * 60, success.reservations[0].endMinute)
        // "7" 规范成 "007"，保留前导零
        assertEquals("007", success.reservations[1].seat)
        assertEquals(14 * 60, success.reservations[1].startMinute)
        assertEquals(18 * 60, success.reservations[1].endMinute)
        assertEquals(1, requests.size)
        assertTrue(requests.single().contains("/data/apps/seat/reservelist?indexId=0&pageSize=100&type=-1"))
    }

    @Test
    fun `预约列表的会话过期_传输失败_业务错误显式分类`() = runTest {
        val expired = ChaoxingSeatReadAdapter(
            cookieHeader = { "UID=secret" },
            httpGet = { _, _ -> SeatHttpResponse(401, "unauthorized") },
        )
        assertTrue(expired.myReservations(date) is SeatReservationsResult.SessionExpired)

        val transport = ChaoxingSeatReadAdapter(
            cookieHeader = { "UID=secret" },
            httpGet = { _, _ -> SeatHttpResponse(0) },
        )
        assertTrue(transport.myReservations(date) is SeatReservationsResult.TransportFailed)

        val missingList = ChaoxingSeatReadAdapter(
            cookieHeader = { "UID=secret" },
            httpGet = { _, _ -> SeatHttpResponse(200, """{"success":true,"data":{}}""") },
        )
        val business = missingList.myReservations(date)
        assertTrue(business is SeatReservationsResult.BusinessError)
        assertTrue((business as SeatReservationsResult.BusinessError).message.contains("reserveList"))
    }
}
