package edu.swun.aci.seat

import java.net.URI
import java.net.URLEncoder
import java.time.LocalDate
import java.time.ZoneId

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

/**
 * 只读 POST 表单传输端口：生产用 `HttpURLConnection` + `CookieManager`，测试用假实现。
 * 只用于官方 `room/info` 整房查询；不发任何写请求。
 */
fun interface SeatHttpPost {
    suspend fun post(url: String, formBody: String, cookieHeader: String?): SeatHttpResponse
}

/**
 * 超星只读座位接口的真实路径（Issue #107 阶段 1）。
 *
 * 真实契约（2026-12-28 复核）：
 * - `getusedtimes`：GET `https://office.chaoxing.com/data/apps/seat/getusedtimes?roomId=...&seatNum=...&day=YYYY-MM-DD`；
 * - `getusedseatnums` 与 `room/info` 是 POST 且当前阶段用不到，不在这里保留；
 * - `seatgrid` 是 `/data/apps/seat/seatgrid/roomid?roomId=...`，返回座位布局 `data.seatDatas`，
 *   不是某日期的占用状态，不能当作可用性回退；已移除。
 */
internal object ChaoxingSeatEndpoints {
    const val BASE: String = "https://office.chaoxing.com"
    const val ENTRY: String = "$BASE/front/apps/seat/select"
    const val USED_TIMES: String = "$BASE/data/apps/seat/getusedtimes"
    const val RESERVE_LIST: String = "$BASE/data/apps/seat/reservelist"
    const val ROOM_INFO: String = "$BASE/data/apps/seat/room/info"

    fun entryUrl(roomId: Int, date: LocalDate): String = "$ENTRY?id=$roomId&day=$date"

    fun usedTimesUrl(roomId: Int, seat: String, date: LocalDate): String =
        "$USED_TIMES?roomId=$roomId&seatNum=${encode(seat)}&day=$date"

    /** 真实契约：GET `/data/apps/seat/reservelist?indexId=0&pageSize=100&type=-1`。 */
    fun reserveListUrl(): String = "$RESERVE_LIST?indexId=0&pageSize=100&type=-1"

    /** 整房当天占用：`POST room/info` 表单（`queryReserve=true`）。 */
    fun roomInfoForm(roomId: Int, date: LocalDate): String =
        "id=$roomId&toDay=$date&fidEnc=&queryReserve=true"

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())
}

/**
 * 超星只读座位查询的真实适配器（实现 [SeatReadPort]）。
 *
 * 只调用 `getusedtimes`（GET）：拼地址、带会话 Cookie、按 [SeatJsonParser] 宽松解析并转成
 * 显式分类。主路径失败就返回明确错误，不再用 `seatgrid` 之类不含占用信息的接口兜底。
 * **不发任何写请求**（提交 / 取消 / 签到 / 签退）。日志只写接口名与状态码，不写 Cookie、
 * 学号或完整响应。
 */
class ChaoxingSeatReadAdapter(
    private val cookieHeader: () -> String?,
    private val httpGet: SeatHttpGet,
    private val log: (String) -> Unit = {},
    private val zone: ZoneId = SeatRules.SHANGHAI_ZONE,
    private val httpPost: SeatHttpPost? = null,
    private val clock: () -> java.time.LocalDateTime = { java.time.LocalDateTime.now() },
) : SeatReadPort {

    /**
     * 五区整房查询：一次 `POST room/info` 拿 `groupedReservesMap`，本地换算占用区间。
     * 无 POST 端口时退回默认的逐座路径（仅兼容旧装配）；响应缺字段/日期不符/坏条目都返回 Unknown。
     */
    override suspend fun readAreaDay(request: SeatAreaDayRequest): RoomDayReadResult {
        val post = httpPost ?: return super.readAreaDay(request)
        val area = SeatAreas.byRoomIdOrNull(request.roomId) ?: return RoomDayReadResult.Unknown(
            AreaDayAvailability.Unknown(
                areaId = "room-${request.roomId}",
                date = request.date,
                reason = AreaUnknownReason.UNSUPPORTED,
                detail = "未知阅览室 ${request.roomId}",
            ),
        )
        if (cookieHeader().isNullOrBlank()) {
            return RoomDayReadResult.Unknown(
                AreaDayAvailability.Unknown(
                    area.id,
                    request.date,
                    AreaUnknownReason.SESSION_EXPIRED,
                    "还没有登录超星，请先完成学校统一认证",
                ),
            )
        }
        val response = post.post(
            ChaoxingSeatEndpoints.ROOM_INFO,
            ChaoxingSeatEndpoints.roomInfoForm(request.roomId, request.date),
            cookieHeader(),
        )
        log("room/info room=${request.roomId} status=${response.statusCode}")
        if (response.statusCode == 0) {
            return unknown(area.id, request.date, AreaUnknownReason.TRANSPORT_FAILED, "网络连接失败，请检查网络后重试")
        }
        if (redirectedAwayFromChaoxing(response)) {
            return unknown(area.id, request.date, AreaUnknownReason.SESSION_EXPIRED, "超星登录已过期，请重新登录")
        }
        if (response.statusCode !in 200..299) {
            return unknown(area.id, request.date, AreaUnknownReason.BUSINESS_ERROR, "服务返回 HTTP ${response.statusCode}")
        }
        return when (val parsed = SeatJsonParser.parseRoomInfo(response.body, request.roomId, request.date, zone, clock())) {
            is SeatJsonParser.RoomInfoParse.Ok -> RoomDayReadResult.Known(parsed.availability)
            is SeatJsonParser.RoomInfoParse.SessionExpired ->
                unknown(area.id, request.date, AreaUnknownReason.SESSION_EXPIRED, parsed.message)
            is SeatJsonParser.RoomInfoParse.BusinessError ->
                unknown(area.id, request.date, AreaUnknownReason.BUSINESS_ERROR, parsed.message)
            is SeatJsonParser.RoomInfoParse.Unknown ->
                unknown(area.id, request.date, parsed.reason, parsed.detail)
        }
    }

    private fun unknown(
        areaId: String,
        date: LocalDate,
        reason: AreaUnknownReason,
        detail: String,
    ): RoomDayReadResult = RoomDayReadResult.Unknown(
        AreaDayAvailability.Unknown(areaId, date, reason, detail),
    )

    override suspend fun readDay(request: SeatDayRequest): SeatReadResult {
        if (cookieHeader().isNullOrBlank()) {
            return SeatReadResult.SessionExpired("还没有登录超星，请先完成学校统一认证")
        }
        val seats = request.candidateSeats.distinct()
        if (seats.isEmpty()) return SeatReadResult.Success(request.roomId, request.date, emptyList())

        val availabilities = mutableListOf<SeatAvailability>()
        for (seat in seats) {
            val url = ChaoxingSeatEndpoints.usedTimesUrl(request.roomId, seat, request.date)
            when (val result = fetchUsedTimes(url, seat, request.roomId, request.date)) {
                is SeatReadResult.SessionExpired -> return result
                is SeatReadResult.TransportFailed -> return result
                is SeatReadResult.BusinessError -> return result
                is SeatReadResult.Success -> {
                    val availability = result.availabilities.firstOrNull { it.seat == seat }
                    if (availability != null) availabilities += availability
                }
            }
        }
        return SeatReadResult.Success(request.roomId, request.date, availabilities)
    }

    /** 查询某日「我的预约」列表（核验提交结果 / 补全 reserveId 用）。只发 GET。 */
    override suspend fun myReservations(date: LocalDate): SeatReservationsResult {
        if (cookieHeader().isNullOrBlank()) {
            return SeatReservationsResult.SessionExpired("还没有登录超星，请先完成学校统一认证")
        }
        val response = httpGet.get(ChaoxingSeatEndpoints.reserveListUrl(), cookieHeader())
        log("reservelist status=${response.statusCode}")
        if (response.statusCode == 0) {
            return SeatReservationsResult.TransportFailed("网络连接失败，请检查网络后重试")
        }
        if (redirectedAwayFromChaoxing(response)) {
            return SeatReservationsResult.SessionExpired("超星登录已过期，请重新登录")
        }
        return when (val envelope = SeatJsonParser.classify(response.body, response.statusCode)) {
            is SeatJsonParser.Envelope.SessionExpired ->
                SeatReservationsResult.SessionExpired(envelope.message)
            is SeatJsonParser.Envelope.BusinessError ->
                SeatReservationsResult.BusinessError(envelope.code, envelope.message)
            SeatJsonParser.Envelope.Ok -> when (
                val parsed = SeatJsonParser.parseReservations(response.body, date, zone)
            ) {
                is SeatJsonParser.ReservationsParse.Ok ->
                    SeatReservationsResult.Success(date, parsed.reservations, parsed.completePage)
                is SeatJsonParser.ReservationsParse.SessionExpired ->
                    SeatReservationsResult.SessionExpired(parsed.message)
                is SeatJsonParser.ReservationsParse.BusinessError ->
                    SeatReservationsResult.BusinessError(parsed.code, parsed.message)
            }
        }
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
                when (val parsed = SeatJsonParser.parseUsedTimes(response.body, seat, date, zone)) {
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

    private fun redirectedAwayFromChaoxing(response: SeatHttpResponse): Boolean {
        if (response.statusCode !in 300..399) return false
        val host = runCatching { URI(response.location.orEmpty()).host }.getOrNull() ?: return false
        return !ChaoxingCookies.isAllowedHost(host)
    }
}
