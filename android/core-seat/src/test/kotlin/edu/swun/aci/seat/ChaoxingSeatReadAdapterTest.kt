package edu.swun.aci.seat

import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChaoxingSeatReadAdapterTest {

    private val date = LocalDate.of(2026, 12, 29)

    @Test
    fun `接口地址只指向超星且带房间与日期`() {
        assertEquals(
            "https://office.chaoxing.com/front/apps/seat/select?id=12611&day=2026-12-29",
            ChaoxingSeatEndpoints.entryUrl(12611, date),
        )
        assertEquals(
            "https://office.chaoxing.com/data/apps/seat/seat/getusedtimes?roomId=12611&seatNum=001&day=2026-12-29",
            ChaoxingSeatEndpoints.usedTimesUrl(12611, "001", date),
        )
        assertEquals(
            "https://office.chaoxing.com/data/apps/seat/seat/seatgrid?roomId=12611&day=2026-12-29",
            ChaoxingSeatEndpoints.seatGridUrl(12611, date),
        )
        assertEquals(
            "https://office.chaoxing.com/data/apps/seat/seat/getusedseatnums?roomId=12611&day=2026-12-29&startTime=08%3A00&endTime=18%3A00",
            ChaoxingSeatEndpoints.usedSeatNumsUrl(12611, date, 480, 1080),
        )
        val all = listOf(
            ChaoxingSeatEndpoints.roomInfoUrl(12611),
            ChaoxingSeatEndpoints.usedTimesUrl(12611, "001", date),
            ChaoxingSeatEndpoints.seatGridUrl(12611, date),
            ChaoxingSeatEndpoints.usedSeatNumsUrl(12611, date, 480, 1080),
        )
        assertTrue(all.all { it.startsWith("https://office.chaoxing.com/") })
        assertTrue(all.none { it.contains("submit") || it.contains("cancel") || it.contains("sign") })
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
    fun `成功解析getusedtimes并换算成可用格`() = runTest {
        val adapter = ChaoxingSeatReadAdapter(
            cookieHeader = { "UID=secret" },
            httpGet = { url, _ ->
                if (url.contains("getusedtimes") && url.contains("seatNum=001")) {
                    SeatHttpResponse(200, """{"code":0,"data":[{"startTime":"08:00","endTime":"09:00"}]}""")
                } else {
                    SeatHttpResponse(200, """{"code":0,"data":[]}""")
                }
            },
        )
        val result = adapter.readDay(SeatDayRequest(12611, date, listOf("001", "002")))
        val success = result as SeatReadResult.Success
        assertEquals(12611, success.roomId)
        assertEquals(date, success.date)
        val first = success.availabilities.first { it.seat == "001" }
        assertEquals(false, first.isAvailableAtSlot(16))
        assertEquals(false, first.isAvailableAtSlot(17))
        assertEquals(true, first.isAvailableAtSlot(18))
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
            httpGet = { _, _ -> SeatHttpResponse(200, """{"code":500,"msg":"系统繁忙"}""") },
        )
        val result = business.readDay(SeatDayRequest(12611, date, listOf("001")))
        val error = result as SeatReadResult.BusinessError
        assertEquals("500", error.code)
    }

    @Test
    fun `getusedtimes不可用时回退到seatgrid`() = runTest {
        val adapter = ChaoxingSeatReadAdapter(
            cookieHeader = { "UID=secret" },
            httpGet = { url, _ ->
                when {
                    url.contains("getusedtimes") ->
                        SeatHttpResponse(200, """{"code":404,"msg":"接口不存在"}""")
                    url.contains("seatgrid") ->
                        SeatHttpResponse(200, """{"code":0,"data":{"08:00":["001"]}}""")
                    else -> SeatHttpResponse(404)
                }
            },
        )
        val result = adapter.readDay(SeatDayRequest(12611, date, listOf("001", "002")))
        val success = result as SeatReadResult.Success
        val first = success.availabilities.first { it.seat == "001" }
        assertEquals(false, first.isAvailableAtSlot(16))
        val second = success.availabilities.first { it.seat == "002" }
        assertTrue(second.isFullyAvailable())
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
}
