package edu.swun.aci.seat

import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.time.LocalDate
import kotlinx.coroutines.CancellationException

/** 一次只读 GET 的响应（状态码 0 表示网络层失败）。 */
data class SeatHttpResponse(
    val statusCode: Int,
    val body: String = "",
    val location: String? = null,
)

/**
 * 只读 HTTP 传输端口：生产用 `HttpURLConnection` + `CookieManager`，测试用假实现。
 *
 * 只发 GET；cookieHeader 由调用方从会话存储取出传入，实现方不解析 Cookie 内容。
 */
fun interface SeatHttpGet {
    suspend fun get(url: String, cookieHeader: String?): SeatHttpResponse
}

/** 超星只读接口的路径（阶段 1 只读；写接口不在这里）。 */
internal object ChaoxingSeatEndpoints {
    const val BASE: String = "https://office.chaoxing.com"
    const val ENTRY: String = "$BASE/front/apps/seat/select"
    const val ROOM_INFO: String = "$BASE/data/apps/seat/room/info"
    const val USED_SEAT_NUMS: String = "$BASE/data/apps/seat/seat/getusedseatnums"
    const val USED_TIMES: String = "$BASE/data/apps/seat/seat/getusedtimes"
    const val SEAT_GRID: String = "$BASE/data/apps/seat/seat/seatgrid"

    fun entryUrl(roomId: Int, date: LocalDate): String = "$ENTRY?id=$roomId&day=$date"

    fun roomInfoUrl(roomId: Int): String = "$ROOM_INFO?roomId=$roomId"

    fun usedTimesUrl(roomId: Int, seat: String, date: LocalDate): String =
        "$USED_TIMES?roomId=$roomId&seatNum=${encode(seat)}&day=$date"

    fun seatGridUrl(roomId: Int, date: LocalDate): String =
        "$SEAT_GRID?roomId=$roomId&day=$date"

    fun usedSeatNumsUrl(roomId: Int, date: LocalDate, startMinute: Int, endMinute: Int): String =
        "$USED_SEAT_NUMS?roomId=$roomId&day=$date" +
            "&startTime=${encode(SeatRules.formatMinute(startMinute))}" +
            "&endTime=${encode(SeatRules.formatMinute(endMinute))}"

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())
}

/**
 * 超星只读座位查询的真实适配器（实现 [SeatReadPort]）。
 *
 * 负责拼只读 GET 地址、带会话 Cookie、按 [SeatJsonParser] 宽松解析并转成显式分类；
 * 网络与 Cookie 容器从构造参数注入。**不发任何写请求**（提交 / 取消 / 签到 / 签退）。
 * 日志只写接口名与状态码，不写 Cookie、学号或完整响应。
 */
class ChaoxingSeatReadAdapter(
    private val cookieHeader: () -> String?,
    private val httpGet: SeatHttpGet,
    private val log: (String) -> Unit = {},
) : SeatReadPort {

    override suspend fun readDay(request: SeatDayRequest): SeatReadResult {
        if (cookieHeader().isNullOrBlank()) {
            return SeatReadResult.SessionExpired("还没有登录超星，请先完成学校统一认证")
        }
        val seats = request.candidateSeats.distinct()
        if (seats.isEmpty()) return SeatReadResult.Success(request.roomId, request.date, emptyList())

        // 首选：按候选座位逐个查 getusedtimes（字段解析宽松）。
        val availabilities = mutableListOf<SeatAvailability>()
        var firstBusinessError: SeatReadResult.BusinessError? = null
        for (seat in seats) {
            val url = ChaoxingSeatEndpoints.usedTimesUrl(request.roomId, seat, request.date)
            when (val result = fetchUsedTimes(url, seat, request.roomId, request.date)) {
                is SeatReadResult.SessionExpired -> return result
                is SeatReadResult.TransportFailed -> return result
                is SeatReadResult.BusinessError -> {
                    firstBusinessError = firstBusinessError ?: result
                    break
                }
                is SeatReadResult.Success -> {
                    val availability = result.availabilities.firstOrNull { it.seat == seat }
                    if (availability != null) availabilities += availability
                }
            }
        }
        if (firstBusinessError == null && availabilities.size == seats.size) {
            return SeatReadResult.Success(request.roomId, request.date, availabilities)
        }

        // 回退：getusedtimes 不可用时，尝试一次整间 seatgrid。
        val gridUrl = ChaoxingSeatEndpoints.seatGridUrl(request.roomId, request.date)
        val gridResult = fetchGrid(gridUrl, request.roomId, request.date, seats)
        if (gridResult is SeatReadResult.Success) return gridResult
        if (gridResult is SeatReadResult.SessionExpired || gridResult is SeatReadResult.TransportFailed) {
            return gridResult
        }
        return firstBusinessError ?: gridResult
    }

    private suspend fun fetchUsedTimes(
        url: String,
        seat: String,
        roomId: Int,
        date: LocalDate,
    ): SeatReadResult {
        val response = httpGet.get(url, cookieHeader())
        log("getusedtimes status=${response.statusCode}")
        if (response.statusCode == 0) {
            return SeatReadResult.TransportFailed("网络连接失败，请检查网络后重试")
        }
        if (redirectedAwayFromChaoxing(response)) {
            return SeatReadResult.SessionExpired("超星登录已过期，请重新登录")
        }
        return when (val envelope = SeatJsonParser.classify(response.body, response.statusCode)) {
            is SeatJsonParser.Envelope.SessionExpired -> SeatReadResult.SessionExpired(envelope.message)
            is SeatJsonParser.Envelope.BusinessError -> SeatReadResult.BusinessError(envelope.code, envelope.message)
            SeatJsonParser.Envelope.Ok -> {
                when (val parsed = SeatJsonParser.parseUsedTimes(response.body, seat)) {
                    is SeatJsonParser.UsedTimesParse.Ok -> SeatReadResult.Success(
                        roomId = roomId,
                        date = date,
                        availabilities = listOf(SeatAvailability.fromUsedIntervals(seat, parsed.used)),
                    )
                    is SeatJsonParser.UsedTimesParse.SessionExpired -> SeatReadResult.SessionExpired(parsed.message)
                    is SeatJsonParser.UsedTimesParse.BusinessError -> SeatReadResult.BusinessError(parsed.code, parsed.message)
                }
            }
        }
    }

    private suspend fun fetchGrid(
        url: String,
        roomId: Int,
        date: LocalDate,
        seats: List<String>,
    ): SeatReadResult {
        val response = httpGet.get(url, cookieHeader())
        log("seatgrid status=${response.statusCode}")
        if (response.statusCode == 0) {
            return SeatReadResult.TransportFailed("网络连接失败，请检查网络后重试")
        }
        if (redirectedAwayFromChaoxing(response)) {
            return SeatReadResult.SessionExpired("超星登录已过期，请重新登录")
        }
        return when (val parsed = SeatJsonParser.parseSeatGrid(response.body, seats)) {
            is SeatJsonParser.SeatGridParse.SessionExpired -> SeatReadResult.SessionExpired(parsed.message)
            is SeatJsonParser.SeatGridParse.BusinessError -> SeatReadResult.BusinessError(parsed.code, parsed.message)
            is SeatJsonParser.SeatGridParse.Ok -> SeatReadResult.Success(
                roomId = roomId,
                date = date,
                availabilities = seats.map { seat ->
                    SeatAvailability.fromUsedIntervals(seat, parsed.usedBySeat[seat].orEmpty())
                },
            )
        }
    }

    private fun redirectedAwayFromChaoxing(response: SeatHttpResponse): Boolean {
        if (response.statusCode !in 300..399) return false
        val host = runCatching { URI(response.location.orEmpty()).host }.getOrNull() ?: return false
        return !ChaoxingCookies.isAllowedHost(host)
    }
}
