package edu.swun.aci.seat

import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * 超星只读座位接口的宽松解析（Issue #107 阶段 1）。
 *
 * `getusedtimes` 的真实响应形状是 `{"success":true,"data":[[startEpochMillis,endEpochMillis], ...]}`：
 * 成对的毫秒时间戳按查询日所在时区（默认 Asia/Shanghai）裁剪并换算成当天分钟区间。
 * 同时保留对 `HH:mm-HH:mm` 字符串与 `startTime`/`endTime` 对象的兼容解析。
 * 解析失败不抛异常，统一转成显式分类；样本单测全部使用脱敏假数据。
 *
 * 阶段 1 只读：这里没有任何提交 / 取消 / 签到 / 签退的请求构造。
 */
internal object SeatJsonParser {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val OK_CODES = setOf("0", "200", "success", "ok", "true")
    private val AUTH_CODES = setOf("401", "403", "not_login", "unlogin", "unauthorized")

    private val SEAT_KEYS = listOf("seatNum", "seatNo", "seatNumber", "seat", "num", "no", "name")
    private val START_KEYS = listOf("startTime", "start", "beginTime", "begin", "start_time", "startMinute")
    private val END_KEYS = listOf("endTime", "end", "end_time", "endMinute")
    private val LIST_KEYS = listOf(
        "times", "usedTimes", "usedTimeList", "timeList", "list", "records", "items", "seatTimes",
    )

    /** 毫秒时间戳的下限（约 2001-09），用来与分钟数 / HHmm 区分。 */
    private const val EPOCH_MS_THRESHOLD: Long = 1_000_000_000_000L

    sealed interface Envelope {
        data object Ok : Envelope
        data class SessionExpired(val message: String) : Envelope
        data class BusinessError(val code: String?, val message: String) : Envelope
    }

    sealed interface UsedTimesParse {
        data class Ok(val used: List<MinuteRange>) : UsedTimesParse
        data class SessionExpired(val message: String) : UsedTimesParse
        data class BusinessError(val code: String?, val message: String) : UsedTimesParse
    }

    sealed interface ReservationsParse {
        data class Ok(val reservations: List<SeatReservationRecord>, val completePage: Boolean) : ReservationsParse
        data class SessionExpired(val message: String) : ReservationsParse
        data class BusinessError(val code: String?, val message: String) : ReservationsParse
    }

    /**
     * 判断响应信封：成功 / 会话过期 / 业务错误。
     *
     * 非 JSON 的登录页 HTML 也归到会话过期，交给上层给「重新登录」入口。
     */
    fun classify(body: String, httpStatus: Int = 200): Envelope {
        if (httpStatus == 401 || httpStatus == 403) {
            return Envelope.SessionExpired("登录状态已失效（HTTP $httpStatus）")
        }
        if (httpStatus !in 200..299) {
            return Envelope.BusinessError(httpStatus.toString(), "服务返回 HTTP $httpStatus")
        }
        val text = body.trim()
        if (text.isEmpty()) return Envelope.BusinessError(null, "服务返回了空响应")
        // 先挡 HTML：宽松 JSON 解析会把 `<html>...` 当成字符串字面量。
        if (text.startsWith("<")) {
            return if (looksLikeLoginPage(text)) {
                Envelope.SessionExpired("超星登录已过期，请重新登录")
            } else {
                Envelope.BusinessError(null, "服务返回了网页而不是数据")
            }
        }
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull()
            ?: return if (looksLikeLoginPage(text)) {
                Envelope.SessionExpired("超星登录已过期，请重新登录")
            } else {
                Envelope.BusinessError(null, "响应不是有效的 JSON")
            }
        if (root is JsonArray || root is JsonPrimitive) return Envelope.Ok
        val obj = root as? JsonObject ?: return Envelope.Ok

        val msg = firstString(obj, listOf("msg", "message", "errorMsg", "errMsg", "info", "tip", "error")).orEmpty()
        val code = firstString(obj, listOf("code", "status", "errorCode", "errcode", "resultCode"))
        val result = firstString(obj, listOf("result"))
        val success = obj["success"]?.let { (it as? JsonPrimitive)?.booleanOrNull }

        if (code != null) {
            val lower = code.lowercase()
            if (lower in OK_CODES) return Envelope.Ok
            if (lower in AUTH_CODES || isAuthMessage(msg)) {
                return Envelope.SessionExpired(msg.ifBlank { "超星登录已过期，请重新登录" })
            }
            return Envelope.BusinessError(code, msg.ifBlank { "服务返回错误码 $code" })
        }
        if (result != null) {
            val lower = result.lowercase()
            if (lower == "1" || lower == "true" || lower in OK_CODES) return Envelope.Ok
            if (lower in AUTH_CODES || isAuthMessage(msg)) {
                return Envelope.SessionExpired(msg.ifBlank { "超星登录已过期，请重新登录" })
            }
            return Envelope.BusinessError(result, msg.ifBlank { "服务返回 result=$result" })
        }
        if (success == false) {
            return if (isAuthMessage(msg)) {
                Envelope.SessionExpired(msg.ifBlank { "超星登录已过期，请重新登录" })
            } else {
                Envelope.BusinessError(null, msg.ifBlank { "请求失败" })
            }
        }
        if (isAuthMessage(msg) && obj["data"] == null) {
            return Envelope.SessionExpired(msg)
        }
        return Envelope.Ok
    }

    sealed interface RoomInfoParse {
        data class Ok(val availability: AreaDayAvailability.Known) : RoomInfoParse
        data class SessionExpired(val message: String) : RoomInfoParse
        data class BusinessError(val code: String?, val message: String) : RoomInfoParse
        data class Unknown(val reason: AreaUnknownReason, val detail: String) : RoomInfoParse
    }

    /**
     * 解析整间阅览室当天占用（`POST /data/apps/seat/room/info`，`queryReserve=true`）。
     *
     * 成功必须同时具备：`data.seatRoom`（`isOpen` / 容量与注册表一致）、`data.seatConfig`、
     * `data.groupedReservesMap`（对象；空对象表示当天无预约记录）。响应缺字段、日期不符、
     * 普通 30 分钟模式按官方页使用 commonPauseTimes；未知模式、坏暂停区间或坏座位条目返回 [RoomInfoParse.Unknown]，
     * 绝不补成空占用。
     */
    fun parseRoomInfo(
        body: String,
        roomId: Int,
        date: LocalDate,
        zone: ZoneId = SeatRules.SHANGHAI_ZONE,
        fetchedAt: java.time.LocalDateTime? = null,
    ): RoomInfoParse {
        when (val env = classify(body)) {
            is Envelope.SessionExpired -> return RoomInfoParse.SessionExpired(env.message)
            is Envelope.BusinessError -> return RoomInfoParse.BusinessError(env.code, env.message)
            Envelope.Ok -> Unit
        }
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull()
            ?: return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "响应不是有效的 JSON")
        val data = (root as? JsonObject)?.get("data") as? JsonObject
            ?: return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "响应缺少 data")
        val area = SeatAreas.byRoomIdOrNull(roomId)
            ?: return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "未知阅览室 $roomId")
        val seatRoom = data["seatRoom"] as? JsonObject
            ?: return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "响应缺少 seatRoom")
        val seatConfig = data["seatConfig"] as? JsonObject
            ?: return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "响应缺少 seatConfig")

        val dayText = firstString(seatRoom, listOf("day", "toDay", "date"))
            ?: firstString(data, listOf("day", "toDay", "date"))
        if (dayText != null && dayText.take(10) != date.toString()) {
            return RoomInfoParse.Unknown(AreaUnknownReason.DATE_MISMATCH, "响应日期 $dayText 与请求 $date 不一致")
        }

        val isOpenRaw = firstString(seatRoom, listOf("isOpen")) ?: firstString(data, listOf("isOpen"))
            ?: return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "响应缺少 isOpen")
        val isOpen = isOpenRaw.toIntOrNull()?.takeIf { it == 0 || it == 1 }
            ?: return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "isOpen 无法解析")
        val capacity = firstString(seatRoom, listOf("capacity", "seatCount"))?.toIntOrNull()
            ?: return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "响应缺少 capacity")
        if (capacity != area.capacity) {
            return RoomInfoParse.Unknown(
                AreaUnknownReason.MISSING_FIELD,
                "响应容量 $capacity 与注册表 ${area.capacity} 不一致",
            )
        }
        val modeValue = seatConfig["timeType"]
        val ordinaryMode = modeValue is JsonPrimitive && !modeValue.isString && modeValue.contentOrNull == "0"
        val roomUnavailable: List<MinuteRange>
        val ordinaryOpening: MinuteRange?
        if (ordinaryMode) {
            if (firstString(seatConfig, listOf("timeUnit")) != SeatRules.SLOT_MINUTES.toString()) {
                return RoomInfoParse.Unknown(AreaUnknownReason.UNSUPPORTED, "当前不支持此预约时间粒度")
            }
            // Official seat_select.js timeType===0 uses seatRoom start/end + commonPauseTimes.
            // seatPauseDate/dateJson, seatIntervalMap and seatSpecialTime are metadata here,
            // not a whole-room closure. The server-projected commonPauseTimes is authoritative.
            ordinaryOpening = parseOrdinaryOpening(seatRoom["startTime"], seatRoom["endTime"], zone)
                ?: return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "普通预约开放时间无法核实")
            roomUnavailable = parseOrdinaryPauseTimes(data["commonPauseTimes"], zone)
                ?: return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "普通预约暂停时间无法核实")
        } else {
            if (modeValue != null) {
                return RoomInfoParse.Unknown(AreaUnknownReason.UNSUPPORTED, "当前不支持此特殊预约模式")
            }
            // Preserve older minimal fixtures, but never assume away nonempty special metadata.
            for (key in listOf("seatIntervalMap", "seatPauseDate", "seatSpecialTime", "commonPauseTimes")) {
                if (hasNonEmptyValue(data[key]) || hasNonEmptyValue(seatRoom[key])) {
                    return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "暂停/特殊规则尚未支持：$key")
                }
            }
            roomUnavailable = emptyList()
            ordinaryOpening = null
        }

        val unusable = mutableSetOf<String>()
        val attributes = data["seatAttributes"]
        if (attributes is JsonArray) {
            for (element in attributes) {
                val obj = element as? JsonObject ?: continue
                val seat = firstString(obj, SEAT_KEYS)?.let { SeatNumbers.normalizeOrNull(it) } ?: continue
                if (!area.isValidSeat(seat)) {
                    return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "座位属性座位号越界：$seat")
                }
                val reserve = firstString(obj, listOf("isReserve", "reserve"))
                if (reserve == "0" || reserve.equals("false", ignoreCase = true)) unusable += seat
            }
        } else if (attributes != null && attributes !is JsonNull) {
            return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "seatAttributes 形状无法识别")
        }

        val usedMapElement = data["groupedReservesMap"]
            ?: return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "响应缺少 groupedReservesMap")
        if (usedMapElement is JsonNull) {
            return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "groupedReservesMap 为 null")
        }
        val usedMapObj = usedMapElement as? JsonObject
            ?: return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "groupedReservesMap 不是对象")
        val seatUsed = linkedMapOf<String, List<MinuteRange>>()
        for ((rawSeat, value) in usedMapObj) {
            val seat = SeatNumbers.normalizeOrNull(rawSeat)
                ?: return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "占用表座位号无法解析：$rawSeat")
            if (!area.isValidSeat(seat)) {
                return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "占用表座位号越界：$seat")
            }
            if (value is JsonNull) continue
            val ranges = mutableListOf<MinuteRange>()
            val items = value as? JsonArray
                ?: return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "座位 $seat 的占用不是数组")
            for (entry in items) {
                val obj = entry as? JsonObject
                    ?: return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "座位 $seat 的占用项不是对象")
                val startRaw = firstString(obj, listOf("startTime", "start"))
                    ?: return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "座位 $seat 的占用缺少 startTime")
                val endRaw = firstString(obj, listOf("endTime", "end"))
                    ?: return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "座位 $seat 的占用缺少 endTime")
                val startMs = startRaw.toLongOrNull()
                val endMs = endRaw.toLongOrNull()
                if (startMs != null && endMs != null && startMs >= EPOCH_MS_THRESHOLD && endMs >= EPOCH_MS_THRESHOLD) {
                    addEpochRange(ranges, startMs, endMs, date, zone)
                } else {
                    val pair = resolveRange(startRaw, endRaw)
                        ?: return RoomInfoParse.Unknown(
                            AreaUnknownReason.MISSING_FIELD,
                            "座位 $seat 的占用时间无法解析",
                        )
                    addRange(ranges, pair.first, pair.second)
                }
            }
            if (ranges.isNotEmpty()) {
                seatUsed[seat] = normalizeRanges(ranges)
            }
        }

        val openMinute = ordinaryOpening?.startMinute
            ?: parseOpenClose(data, seatRoom, seatConfig, listOf("openTime", "startTime", "openMinute"))
            ?: SeatRules.DEFAULT_OPEN_MINUTE
        val closeMinute = ordinaryOpening?.endMinute
            ?: parseOpenClose(data, seatRoom, seatConfig, listOf("closeTime", "endTime", "closeMinute"))
            ?: SeatRules.DEFAULT_CLOSE_MINUTE
        val safeOpen = openMinute.coerceIn(0, SeatRules.MINUTES_PER_DAY)
        val safeClose = closeMinute.coerceIn(0, SeatRules.MINUTES_PER_DAY)
        if (safeOpen >= safeClose) {
            return RoomInfoParse.Unknown(AreaUnknownReason.MISSING_FIELD, "开放时间无效")
        }

        return RoomInfoParse.Ok(
            AreaDayAvailability.Known(
                areaId = area.id,
                date = date,
                roomId = roomId,
                seatUsed = seatUsed,
                unusableSeats = unusable,
                closed = isOpen == 1,
                openMinute = safeOpen,
                closeMinute = safeClose,
                fetchedAt = fetchedAt,
                roomUnavailable = roomUnavailable,
            ),
        )
    }

    /** A numeric moment(value) is epoch milliseconds, including short 1970 clock templates. */
    private fun parseOfficialMoment(value: JsonElement?, zone: ZoneId): java.time.ZonedDateTime? {
        val primitive = value as? JsonPrimitive ?: return null
        if (!primitive.isString) {
            val ms = primitive.contentOrNull?.toLongOrNull() ?: return null
            return runCatching { java.time.Instant.ofEpochMilli(ms).atZone(zone) }.getOrNull()
        }
        val text = primitive.contentOrNull ?: return null
        return runCatching { java.time.Instant.parse(text).atZone(zone) }.getOrNull()
            ?: runCatching { java.time.LocalDateTime.parse(text.replace(' ', 'T')).atZone(zone) }.getOrNull()
    }

    private data class OrdinaryClockSpan(val start: Int, val duration: Int)

    private fun parseOrdinaryClockSpan(startValue: JsonElement?, endValue: JsonElement?, zone: ZoneId): OrdinaryClockSpan? {
        val start = parseOfficialMoment(startValue, zone) ?: return null
        val end = parseOfficialMoment(endValue, zone) ?: return null
        val elapsed = java.time.Duration.between(start.toInstant(), end.toInstant())
        if (elapsed.isZero || elapsed.isNegative || elapsed.nano != 0 || elapsed.seconds % 60L != 0L) return null
        val minutes = elapsed.toMinutes()
        // Current planner only represents whole half-hour slots; fail closed on other configurations.
        val first = start.hour * 60 + start.minute
        if (start.second != 0 || start.nano != 0 || !SeatRules.isSlotAligned(first) || minutes % SeatRules.SLOT_MINUTES != 0L) return null
        return OrdinaryClockSpan(first, minutes.coerceAtMost(SeatRules.MINUTES_PER_DAY.toLong() * 2).toInt())
    }

    private fun parseOrdinaryOpening(start: JsonElement?, end: JsonElement?, zone: ZoneId): MinuteRange? {
        val span = parseOrdinaryClockSpan(start, end, zone) ?: return null
        val last = span.start + span.duration
        if (last > SeatRules.MINUTES_PER_DAY) return null
        return MinuteRange(span.start, last)
    }

    /**
     * Official ordinary mode creates HH:mm slots from each projected pause pair.
     * Their date may be a clock template, not the requested day; use the same local-clock rule.
     */
    private fun parseOrdinaryPauseTimes(value: JsonElement?, zone: ZoneId): List<MinuteRange>? {
        val pairs = value as? JsonArray ?: return null
        val ranges = mutableListOf<MinuteRange>()
        for (entry in pairs) {
            val pair = entry as? JsonArray ?: return null
            if (pair.size != 2) return null
            val span = parseOrdinaryClockSpan(pair[0], pair[1], zone) ?: return null
            if (span.duration >= SeatRules.MINUTES_PER_DAY) {
                ranges += MinuteRange(0, SeatRules.MINUTES_PER_DAY)
                continue
            }
            val last = span.start + span.duration
            ranges += MinuteRange(span.start, minOf(last, SeatRules.MINUTES_PER_DAY))
            if (last > SeatRules.MINUTES_PER_DAY) {
                ranges += MinuteRange(0, last - SeatRules.MINUTES_PER_DAY)
            }
        }
        return normalizeRanges(ranges)
    }

    private fun hasNonEmptyValue(element: JsonElement?): Boolean = when (element) {
        null, is JsonNull -> false
        is JsonObject -> element.isNotEmpty()
        is JsonArray -> element.isNotEmpty()
        is JsonPrimitive -> {
            val text = element.contentOrNull?.trim().orEmpty()
            text.isNotEmpty() && text != "0" && !text.equals("false", ignoreCase = true)
        }
    }

    private fun parseOpenClose(
        data: JsonObject,
        seatRoom: JsonObject,
        seatConfig: JsonObject,
        keys: List<String>,
    ): Int? {
        val raw = firstString(data, keys) ?: firstString(seatRoom, keys) ?: firstString(seatConfig, keys)
            ?: return null
        return parseTimeToMinute(raw)
    }

    /**
     * 解析单个座位的已占用时间段（`getusedtimes` 响应）。
     *
     * 成功时返回当天 0..1440 内合并后的已占用区间；空列表表示全天未占用。
     * 毫秒时间戳区间必须提供 [date] 才能换算成当天分钟；跨天 / 部分覆盖按 [date] 裁剪，
     * 时区默认 [SeatRules.SHANGHAI_ZONE]。
     */
    fun parseUsedTimes(
        body: String,
        seat: String,
        date: LocalDate? = null,
        zone: ZoneId = SeatRules.SHANGHAI_ZONE,
    ): UsedTimesParse {
        val env = classify(body)
        when (env) {
            is Envelope.SessionExpired -> return UsedTimesParse.SessionExpired(env.message)
            is Envelope.BusinessError -> return UsedTimesParse.BusinessError(env.code, env.message)
            Envelope.Ok -> Unit
        }
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull()
            ?: return UsedTimesParse.BusinessError(null, "响应不是有效的 JSON")
        val data = unwrapData(root)
        val ranges = mutableListOf<MinuteRange>()
        val error = collectUsedRanges(data, seat, date, zone, ranges)
        if (error != null) return UsedTimesParse.BusinessError(null, error)
        return UsedTimesParse.Ok(normalizeRanges(ranges))
    }

    /**
     * 解析「我的预约」列表（`/data/apps/seat/reservelist`）。
     *
     * 真实契约：`data.reserveList` 数组，条目含 `id` / `seatNum` / `startTime` / `endTime` 等。
     * 解析边界宽松：缺字段的条目保留为 null，由匹配器保守地归为「无法确认」，
     * 避免把坏条目当成「服务端不存在这条预约」而重复提交。
     */
    fun parseReservations(
        body: String,
        date: LocalDate,
        zone: ZoneId = SeatRules.SHANGHAI_ZONE,
    ): ReservationsParse {
        val env = classify(body)
        when (env) {
            is Envelope.SessionExpired -> return ReservationsParse.SessionExpired(env.message)
            is Envelope.BusinessError -> return ReservationsParse.BusinessError(env.code, env.message)
            Envelope.Ok -> Unit
        }
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull()
            ?: return ReservationsParse.BusinessError(null, "预约列表响应不是有效的 JSON")
        val data = unwrapData(root)
        val list = reserveListArray(data)
            ?: return ReservationsParse.BusinessError(null, "预约列表响应缺少 reserveList")
        val records = list.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            parseReservationEntry(obj, date, zone)
        }
        // The documented request asks for 100 records. A full page or a skipped row
        // is not complete evidence for quota; leave matching/verification semantics unchanged.
        val pages = listOfNotNull(root as? JsonObject, data as? JsonObject)
        val more = pages.any { obj ->
            listOf("hasMore", "hasNext").any { key -> isTruthy(obj[key]) } ||
                firstString(obj, listOf("totalCount", "total"))?.toIntOrNull()?.let { it > list.size } == true
        }
        return ReservationsParse.Ok(records, completePage = !more && list.size < 100 && records.size == list.size)
    }

    private fun reserveListArray(data: JsonElement): JsonArray? {
        if (data is JsonArray) return data
        val obj = data as? JsonObject ?: return null
        val keys = listOf("reserveList", "reserve_list", "list", "records", "reservations", "items")
        for (key in keys) {
            val value = obj[key]
            if (value is JsonArray) return value
        }
        return null
    }

    private fun parseReservationEntry(
        obj: JsonObject,
        date: LocalDate,
        zone: ZoneId,
    ): SeatReservationRecord {
        val id = firstString(obj, listOf("id", "reserveId", "reserve_id", "reservationId", "orderId"))
        val rawSeat = firstString(obj, SEAT_KEYS)
        val seat = rawSeat?.let { SeatNumbers.normalizeOrNull(it) ?: it.trim() }?.takeIf { it.isNotEmpty() }
        val dayText = firstString(obj, listOf("day", "date", "reserveDate", "reserve_day", "startDay"))
        val explicitDate = dayText?.let { text ->
            runCatching { LocalDate.parse(text.take(10)) }.getOrNull()
        }
        val startRaw = firstString(obj, START_KEYS)
        val endRaw = firstString(obj, END_KEYS)
        val dateFromStart = reservationDateFromStart(startRaw, zone)
        val entryDate = when {
            dayText != null && explicitDate == null -> null
            explicitDate != null && dateFromStart != null && explicitDate != dateFromStart -> null
            else -> explicitDate ?: dateFromStart
        }
        val startMinute = parseReservationMinute(startRaw, entryDate ?: date, zone, isEnd = false)
        val endMinute = parseReservationMinute(endRaw, entryDate ?: date, zone, isEnd = true)
        val rawStatus = firstString(obj, listOf("status", "reserveStatus", "reserve_status", "state", "orderStatus"))
        val status = parseReservationStatus(rawStatus)
        val statusName = firstString(obj, listOf("statusName", "reserveStatusName", "statusStr"))
            ?: rawStatus?.takeIf { it.toIntOrNull() == null }
        val roomId = firstString(obj, listOf("roomId", "room_id", "roomid"))?.toIntOrNull()
        return SeatReservationRecord(
            reserveId = id,
            seat = seat,
            roomId = roomId,
            startMinute = startMinute,
            endMinute = endMinute,
            date = entryDate,
            status = status,
            roomName = firstString(obj, listOf("roomName", "roomname", "room_name"))?.take(80),
            statusName = statusName?.take(32),
        )
    }

    private fun reservationDateFromStart(raw: String?, zone: ZoneId): LocalDate? {
        val text = raw?.trim() ?: return null
        val epoch = text.toLongOrNull()
        if (epoch != null && epoch >= EPOCH_MS_THRESHOLD) {
            return runCatching { java.time.Instant.ofEpochMilli(epoch).atZone(zone).toLocalDate() }.getOrNull()
        }
        // A full timestamp in the existing fixture contains its own date; HH:mm does not.
        if (text.length <= 10) return null
        return runCatching { LocalDate.parse(text.take(10)) }.getOrNull()
    }

    /** 宽松解析服务端预约状态：数字码与中文标签都接受，未知值返回 null。 */
    private fun parseReservationStatus(raw: String?): Int? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        text.toIntOrNull()?.let { return it }
        return when (text) {
            "待履约" -> SeatReservationRecord.STATUS_PENDING
            "学习中", "使用中", "已签到" -> SeatReservationRecord.STATUS_IN_USE
            "已履约", "已结束", "已完成", "已签退" -> SeatReservationRecord.STATUS_FINISHED
            "暂离" -> SeatReservationRecord.STATUS_TEMP_LEAVE
            "被监督" -> SeatReservationRecord.STATUS_SUPERVISED
            "已取消", "已退座" -> SeatReservationRecord.STATUS_CANCELLED
            else -> null
        }
    }

    private fun parseReservationMinute(
        raw: String?,
        date: LocalDate,
        zone: ZoneId,
        isEnd: Boolean,
    ): Int? {
        if (raw == null) return null
        val text = raw.trim()
        if (text.isEmpty()) return null
        val numeric = text.toLongOrNull()
        if (numeric != null && numeric >= EPOCH_MS_THRESHOLD) {
            val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
            val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            if (numeric < dayStart || numeric > dayEnd) return null
            val delta = numeric - dayStart
            val minute = if (isEnd) ((delta + 59_999L) / 60_000L).toInt() else (delta / 60_000L).toInt()
            return minute.coerceIn(0, SeatRules.MINUTES_PER_DAY)
        }
        return parseTimeToMinute(text)
    }

    // ------------------------------------------------------------------
    // 内部解析
    // ------------------------------------------------------------------

    private fun unwrapData(root: JsonElement): JsonElement {
        if (root is JsonObject) {
            val data = root["data"]
            if (data != null && data !is JsonNull) return data
            val result = root["result"]
            if (result is JsonObject || result is JsonArray) return result
        }
        return root
    }

    /** 返回错误文案（null 表示成功）。 */
    private fun collectUsedRanges(
        element: JsonElement?,
        seat: String,
        date: LocalDate?,
        zone: ZoneId,
        out: MutableList<MinuteRange>,
    ): String? {
        when (element) {
            null, is JsonNull -> return null
            is JsonArray -> {
                parseEpochPair(element)?.let { pair ->
                    val queryDate = date
                        ?: return "缺少查询日期，无法解析毫秒时间戳区间"
                    addEpochRange(out, pair.first, pair.second, queryDate, zone)
                    return null
                }
                for (item in element) {
                    collectUsedRanges(item, seat, date, zone, out)?.let { return it }
                }
                return null
            }
            is JsonPrimitive -> {
                val text = element.contentOrNull?.trim().orEmpty()
                if (text.isNotEmpty()) parseTimeRangeString(text)?.let { out += it }
                return null
            }
            is JsonObject -> {
                // 座位号作键：{"001": [[startMs, endMs]]}
                val seatKey = element.keys.firstOrNull { SeatNumbers.normalizeOrNull(it) == seat }
                if (seatKey != null) {
                    return collectUsedRanges(element[seatKey], seat, date, zone, out)
                }
                val nested = LIST_KEYS.firstNotNullOfOrNull { key -> element[key]?.takeIf { it !is JsonNull } }
                if (nested != null && (nested is JsonArray || nested is JsonObject)) {
                    // 有的响应同时带 startTime/endTime 与 times：嵌套优先，避免重复。
                    return collectUsedRanges(nested, seat, date, zone, out)
                }
                val entrySeat = firstString(element, SEAT_KEYS)?.let { SeatNumbers.normalizeOrNull(it) }
                if (entrySeat != null && entrySeat != seat) return null

                val startRaw = firstString(element, START_KEYS)
                val endRaw = firstString(element, END_KEYS)
                val resolved = resolveRange(startRaw, endRaw)
                if (resolved != null) {
                    addRange(out, resolved.first, resolved.second)
                    return null
                }
                val usedFlag = element["used"]?.let { (it as? JsonPrimitive)?.booleanOrNull }
                    ?: element["occupied"]?.let { (it as? JsonPrimitive)?.booleanOrNull }
                if (usedFlag == true) {
                    addRange(out, 0, SeatRules.MINUTES_PER_DAY)
                    return null
                }
                // 时间作键：{"08:00": true} / {"08:00": "1"} / {"08:00": 1}
                val timeKeys = element.keys.filter { parseTimeToMinute(it) != null }
                if (timeKeys.isNotEmpty()) {
                    for (key in timeKeys) {
                        if (isTruthy(element[key])) {
                            val startMinute = parseTimeToMinute(key) ?: continue
                            addRange(
                                out,
                                startMinute,
                                minOf(startMinute + SeatRules.SLOT_MINUTES, SeatRules.MINUTES_PER_DAY),
                            )
                        }
                    }
                }
                return null
            }
        }
    }

    /** 真实 `getusedtimes` 的 `data` 元素：`[startEpochMillis, endEpochMillis]`（数字或数字字符串）。 */
    private fun parseEpochPair(element: JsonArray): Pair<Long, Long>? {
        if (element.size != 2) return null
        val start = (element[0] as? JsonPrimitive)?.contentOrNull?.trim()?.toLongOrNull() ?: return null
        val end = (element[1] as? JsonPrimitive)?.contentOrNull?.trim()?.toLongOrNull() ?: return null
        if (start < EPOCH_MS_THRESHOLD || end < EPOCH_MS_THRESHOLD) return null
        return start to end
    }

    /**
     * 把毫秒时间戳区间按 [date] 在 [zone] 的当天裁剪并换算成分钟区间。
     *
     * 起点向下取整、终点向上取整，保证部分覆盖的 30 分钟格也会被标记为已占用。
     */
    private fun addEpochRange(
        out: MutableList<MinuteRange>,
        startMs: Long,
        endMs: Long,
        date: LocalDate,
        zone: ZoneId,
    ) {
        if (endMs <= startMs) return
        val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val clippedStart = maxOf(startMs, dayStart)
        val clippedEnd = minOf(endMs, dayEnd)
        if (clippedStart >= clippedEnd) return
        val startMinute = ((clippedStart - dayStart) / 60_000L).toInt()
        val endMinute = (((clippedEnd - dayStart) + 59_999L) / 60_000L).toInt()
        addRange(out, startMinute, endMinute)
    }

    private fun firstString(obj: JsonObject, keys: List<String>): String? {
        for (key in keys) {
            val value = obj[key] as? JsonPrimitive ?: continue
            val text = value.contentOrNull?.trim().orEmpty()
            if (text.isNotEmpty()) return text
        }
        return null
    }

    private fun isTruthy(element: JsonElement?): Boolean {
        val primitive = element as? JsonPrimitive ?: return false
        primitive.booleanOrNull?.let { return it }
        val text = primitive.contentOrNull?.trim()?.lowercase().orEmpty()
        return text in setOf("1", "true", "yes", "used", "occupied", "已占用", "占用")
    }

    private fun addRange(out: MutableList<MinuteRange>, start: Int, end: Int) {
        val s = start.coerceIn(0, SeatRules.MINUTES_PER_DAY)
        val e = end.coerceIn(0, SeatRules.MINUTES_PER_DAY)
        if (s < e) out += MinuteRange(s, e)
    }

    private fun normalizeRanges(ranges: List<MinuteRange>): List<MinuteRange> {
        if (ranges.isEmpty()) return emptyList()
        val sorted = ranges.sortedWith(compareBy<MinuteRange> { it.startMinute }.thenBy { it.endMinute })
        val merged = mutableListOf<MinuteRange>()
        var current = sorted.first()
        for (next in sorted.drop(1)) {
            if (next.startMinute <= current.endMinute) {
                if (next.endMinute > current.endMinute) {
                    current = MinuteRange(current.startMinute, next.endMinute)
                }
            } else {
                merged += current
                current = next
            }
        }
        merged += current
        return merged
    }

    /**
     * 同时兼容 `HH:mm` 与纯分钟数两种写法。
     *
     * 例如 `{"start":480,"end":600}` 两个值都可能是分钟数（08:00–10:00），而
     * `{"start":"0800","end":"0900"}` 是 HHmm；这里按「能构成合法先后区间」优先选择。
     */
    private fun resolveRange(startRaw: String?, endRaw: String?): Pair<Int, Int>? {
        if (startRaw == null || endRaw == null) return null
        val starts = timeCandidates(startRaw)
        val ends = timeCandidates(endRaw)
        for (s in starts) {
            for (e0 in ends) {
                val e = if (e0 == 0 && s > 0) SeatRules.MINUTES_PER_DAY else e0
                if (s in 0..SeatRules.MINUTES_PER_DAY && e in 0..SeatRules.MINUTES_PER_DAY && s < e) {
                    return s to e
                }
            }
        }
        return null
    }

    private fun timeCandidates(raw: String): List<Int> {
        val result = linkedSetOf<Int>()
        parseTimeToMinute(raw)?.let { result += it }
        val digits = Regex("""^\d{1,4}$""").matchEntire(raw.trim())
        if (digits != null) {
            raw.trim().toIntOrNull()?.takeIf { it in 0..SeatRules.MINUTES_PER_DAY }?.let { result += it }
        }
        return result.toList()
    }

    /** 解析 "08:00-09:00" / "08:00~09:00" / "08:00 至 09:00" 这类时间段文本。 */
    fun parseTimeRangeString(text: String): MinuteRange? {
        val parts = text.trim().split(Regex("""\s*(?:-|~|—|–|至|到)\s*"""))
        if (parts.size < 2) return null
        val start = parseTimeToMinute(parts[0]) ?: return null
        var end = parseTimeToMinute(parts[1]) ?: return null
        if (end == 0 && start > 0) end = SeatRules.MINUTES_PER_DAY
        if (start >= end) return null
        if (start !in 0..SeatRules.MINUTES_PER_DAY || end !in 0..SeatRules.MINUTES_PER_DAY) return null
        return MinuteRange(start, end)
    }

    /** 解析时间文本为当天分钟数；支持 HH:mm[:ss]、HHmm、ISO 日期时间与纯分钟数。 */
    fun parseTimeToMinute(raw: String): Int? {
        var text = raw.trim()
        if (text.isEmpty()) return null
        // ISO 或 "2026-12-29 08:00:00"：取时间部分
        if (text.contains('T')) text = text.substringAfter('T')
        if (text.contains(' ')) text = text.substringAfterLast(' ')
        text = text.substringBefore('.')
        val colon = Regex("""^(\d{1,2}):(\d{2})(?::(\d{2}))?$""").matchEntire(text)
        if (colon != null) {
            val h = colon.groupValues[1].toIntOrNull() ?: return null
            val m = colon.groupValues[2].toIntOrNull() ?: return null
            if (m !in 0..59) return null
            if (h == 24 && m == 0) return SeatRules.MINUTES_PER_DAY
            if (h !in 0..23) return null
            return h * 60 + m
        }
        val digits = Regex("""^\d{1,4}$""").matchEntire(text)
        if (digits != null) {
            val number = text.toIntOrNull() ?: return null
            if (text.length == 4) {
                val h = number / 100
                val m = number % 100
                if (h in 0..24 && m in 0..59 && !(h == 24 && m != 0)) return h * 60 + m
            } else if (text.length == 3 && text[0] != '0') {
                val h = number / 100
                val m = number % 100
                if (h in 0..24 && m in 0..59) return h * 60 + m
            }
            // 纯分钟数（如 480 = 08:00）
            if (number in 0..SeatRules.MINUTES_PER_DAY) return number
            if (number in 0..24) return number * 60
        }
        return null
    }

    private fun isAuthMessage(message: String): Boolean {
        val lower = message.lowercase()
        if (lower.isBlank()) return false
        val keywords = listOf(
            "未登录", "登录失效", "登录已过期", "登录过期", "重新登录", "会话失效", "会话过期",
            "session expired", "not login", "not logged", "please login", "unauthorized",
        )
        return keywords.any { lower.contains(it) }
    }

    private fun looksLikeLoginPage(body: String): Boolean {
        val lower = body.lowercase()
        val markers = listOf(
            "passport2.chaoxing.com",
            "authserver.swun.edu.cn",
            "统一身份认证",
            "please login",
            "用户登录",
        )
        if (markers.any { lower.contains(it) }) return true
        val hasPassword = lower.contains("password") || lower.contains("密码")
        val hasForm = lower.contains("<form") || lower.contains("login")
        return hasPassword && hasForm
    }
}
