package edu.swun.aci.seat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * 超星座位数据接口的宽松解析（Issue #107 阶段 1）。
 *
 * 真实字段尚未在真机回填，所以解析边界刻意宽松：同一个语义支持几种常见形状
 * （`data` 数组 / 对象 / `times` 嵌套 / `HH:mm` 或分钟数 / 座位号作键 / 时间作键的网格）。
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
    private val WRAPPER_KEYS = listOf(
        "seatList", "list", "seats", "records", "items", "grid", "seatMap", "data", "result",
        "usedSeatNums", "usedSeats", "seatNums", "seatNos",
    )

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

    sealed interface SeatGridParse {
        data class Ok(val usedBySeat: Map<String, List<MinuteRange>>) : SeatGridParse
        data class SessionExpired(val message: String) : SeatGridParse
        data class BusinessError(val code: String?, val message: String) : SeatGridParse
    }

    sealed interface UsedSeatNumsParse {
        data class Ok(val seats: Set<String>) : UsedSeatNumsParse
        data class SessionExpired(val message: String) : UsedSeatNumsParse
        data class BusinessError(val code: String?, val message: String) : UsedSeatNumsParse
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

    /**
     * 解析单个座位的已占用时间段（`getusedtimes` 一类响应）。
     *
     * 成功时返回当天 0..1440 内合并后的已占用区间；空列表表示全天未占用。
     */
    fun parseUsedTimes(body: String, seat: String): UsedTimesParse {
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
        collectUsedRanges(data, seat, ranges)
        return UsedTimesParse.Ok(normalizeRanges(ranges))
    }

    /**
     * 解析整间阅览室的座位网格（`seatgrid` 一类响应）。
     *
     * 支持「时间 → 已占用座位列表」「座位号 → 已占用时间段」「座位条目数组」等形状；
     * 返回的 map 只包含响应里明确出现的座位，调用方按候选列表补全。
     */
    fun parseSeatGrid(body: String, candidates: List<String> = emptyList()): SeatGridParse {
        val env = classify(body)
        when (env) {
            is Envelope.SessionExpired -> return SeatGridParse.SessionExpired(env.message)
            is Envelope.BusinessError -> return SeatGridParse.BusinessError(env.code, env.message)
            Envelope.Ok -> Unit
        }
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull()
            ?: return SeatGridParse.BusinessError(null, "响应不是有效的 JSON")
        val data = unwrapData(root)
        val result = linkedMapOf<String, MutableList<MinuteRange>>()
        collectGrid(data, result)
        val filtered = if (candidates.isEmpty()) {
            result
        } else {
            result.filterKeys { it in candidates }
        }
        return SeatGridParse.Ok(filtered.mapValues { normalizeRanges(it.value) })
    }

    /** 解析 `getusedseatnums` 一类响应：返回某个查询时段内已被占用的座位号集合。 */
    fun parseUsedSeatNums(body: String): UsedSeatNumsParse {
        val env = classify(body)
        when (env) {
            is Envelope.SessionExpired -> return UsedSeatNumsParse.SessionExpired(env.message)
            is Envelope.BusinessError -> return UsedSeatNumsParse.BusinessError(env.code, env.message)
            Envelope.Ok -> Unit
        }
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull()
            ?: return UsedSeatNumsParse.BusinessError(null, "响应不是有效的 JSON")
        val seats = linkedSetOf<String>()
        collectSeatNums(unwrapData(root), seats)
        return UsedSeatNumsParse.Ok(seats)
    }

    /** 解析房间信息里的阅览室名称（解析不到返回 null，不编造）。 */
    fun parseRoomName(body: String): String? {
        if (classify(body) !is Envelope.Ok) return null
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull() ?: return null
        return findRoomName(unwrapData(root)) ?: findRoomName(root)
    }

    // ------------------------------------------------------------------
    // 内部解析
    // ------------------------------------------------------------------

    private fun unwrapData(root: JsonElement): JsonElement {
        if (root is JsonObject) {
            val data = root["data"]
            if (data != null && data !is JsonNull) return data
            val result = root["result"]
            if (result != null && result is JsonObject || result is JsonArray) return result
        }
        return root
    }

    private fun collectUsedRanges(element: JsonElement?, seat: String, out: MutableList<MinuteRange>) {
        when (element) {
            null, is JsonNull -> Unit
            is JsonArray -> element.forEach { collectUsedRanges(it, seat, out) }
            is JsonPrimitive -> {
                val text = element.contentOrNull?.trim().orEmpty()
                if (text.isNotEmpty()) parseTimeRangeString(text)?.let { out += it }
            }
            is JsonObject -> {
                // 座位号作键：{"001": ["08:00-09:00"]}
                val seatKey = element.keys.firstOrNull { SeatNumbers.normalizeOrNull(it) == seat }
                if (seatKey != null) {
                    collectUsedRanges(element[seatKey], seat, out)
                    return
                }
                val nested = LIST_KEYS.firstNotNullOfOrNull { key -> element[key]?.takeIf { it !is JsonNull } }
                if (nested != null && (nested is JsonArray || nested is JsonObject)) {
                    collectUsedRanges(nested, seat, out)
                    // 有的响应同时带 startTime/endTime 与 times：避免重复，嵌套优先。
                    return
                }
                val entrySeat = firstString(element, SEAT_KEYS)?.let { SeatNumbers.normalizeOrNull(it) }
                if (entrySeat != null && entrySeat != seat) return

                val startRaw = firstString(element, START_KEYS)
                val endRaw = firstString(element, END_KEYS)
                val resolved = resolveRange(startRaw, endRaw)
                if (resolved != null) {
                    addRange(out, resolved.first, resolved.second)
                    return
                }
                val usedFlag = element["used"]?.let { (it as? JsonPrimitive)?.booleanOrNull }
                    ?: element["occupied"]?.let { (it as? JsonPrimitive)?.booleanOrNull }
                if (usedFlag == true) {
                    addRange(out, 0, SeatRules.MINUTES_PER_DAY)
                    return
                }
                // 时间作键：{"08:00": true} / {"08:00": "1"} / {"08:00": 1}
                val timeKeys = element.keys.filter { parseTimeToMinute(it) != null }
                if (timeKeys.isNotEmpty()) {
                    for (key in timeKeys) {
                        if (isTruthy(element[key])) {
                            val startMinute = parseTimeToMinute(key) ?: continue
                            addRange(out, startMinute, minOf(startMinute + SeatRules.SLOT_MINUTES, SeatRules.MINUTES_PER_DAY))
                        }
                    }
                }
            }
        }
    }

    private fun collectGrid(element: JsonElement?, out: MutableMap<String, MutableList<MinuteRange>>) {
        when (element) {
            null, is JsonNull -> Unit
            is JsonArray -> element.forEach { collectGrid(it, out) }
            is JsonPrimitive -> {
                // 网格直接给座位号列表：视作整段查询时间都被占用（保守处理）。
                val seat = SeatNumbers.normalizeOrNull(element.contentOrNull.orEmpty())
                if (seat != null) out.getOrPut(seat) { mutableListOf() }.add(MinuteRange(0, SeatRules.MINUTES_PER_DAY))
            }
            is JsonObject -> {
                // 1) 座位号作键：{"001": ["08:00-09:00"]}（必须先于时间判断：三位数字也可能被当成 HHmm）
                val seatKeys = element.keys.filter { SeatNumbers.normalizeOrNull(it) != null }
                if (seatKeys.isNotEmpty() && seatKeys.size == element.size) {
                    for (key in seatKeys) {
                        val seat = SeatNumbers.normalizeOrNull(key) ?: continue
                        val ranges = mutableListOf<MinuteRange>()
                        collectUsedRanges(element[key], seat, ranges)
                        if (ranges.isNotEmpty()) out.getOrPut(seat) { mutableListOf() }.addAll(ranges)
                    }
                    return
                }
                // 2) 时间作键：{"08:00": ["001","002"]} / {"08:00": {"001": 1}}
                val timeKeys = element.keys.filter { parseTimeToMinute(it) != null }
                if (timeKeys.isNotEmpty()) {
                    for (key in timeKeys) {
                        val start = parseTimeToMinute(key) ?: continue
                        val end = minOf(start + SeatRules.SLOT_MINUTES, SeatRules.MINUTES_PER_DAY)
                        collectSeatsAtTime(element[key], start, end, out)
                    }
                    return
                }
                // 3) 座位条目：{"seatNum":"001","usedTimes":[...]}
                val entrySeat = firstString(element, SEAT_KEYS)?.let { SeatNumbers.normalizeOrNull(it) }
                if (entrySeat != null) {
                    val ranges = mutableListOf<MinuteRange>()
                    collectUsedRanges(element, entrySeat, ranges)
                    if (ranges.isNotEmpty()) out.getOrPut(entrySeat) { mutableListOf() }.addAll(ranges)
                    return
                }
                // 4) 包装字段
                val wrapper = WRAPPER_KEYS.firstNotNullOfOrNull { key -> element[key]?.takeIf { it !is JsonNull } }
                if (wrapper != null) collectGrid(wrapper, out)
            }
        }
    }

    private fun collectSeatsAtTime(
        element: JsonElement?,
        start: Int,
        end: Int,
        out: MutableMap<String, MutableList<MinuteRange>>,
    ) {
        when (element) {
            null, is JsonNull -> Unit
            is JsonArray -> element.forEach { item ->
                when (item) {
                    is JsonPrimitive -> {
                        val seat = SeatNumbers.normalizeOrNull(item.contentOrNull.orEmpty())
                        if (seat != null) out.getOrPut(seat) { mutableListOf() }.add(MinuteRange(start, end))
                    }
                    is JsonObject -> {
                        val seat = firstString(item, SEAT_KEYS)?.let { SeatNumbers.normalizeOrNull(it) }
                        if (seat != null) {
                            val ranges = mutableListOf<MinuteRange>()
                            collectUsedRanges(item, seat, ranges)
                            if (ranges.isNotEmpty()) {
                                out.getOrPut(seat) { mutableListOf() }.addAll(ranges)
                            } else if (isTruthy(item) || item["status"] != null) {
                                out.getOrPut(seat) { mutableListOf() }.add(MinuteRange(start, end))
                            }
                        }
                    }
                    else -> Unit
                }
            }
            is JsonObject -> {
                for ((key, value) in element) {
                    val seat = SeatNumbers.normalizeOrNull(key) ?: continue
                    if (isTruthy(value)) out.getOrPut(seat) { mutableListOf() }.add(MinuteRange(start, end))
                }
            }
            is JsonPrimitive -> {
                val seat = SeatNumbers.normalizeOrNull(element.contentOrNull.orEmpty())
                if (seat != null) out.getOrPut(seat) { mutableListOf() }.add(MinuteRange(start, end))
            }
        }
    }

    private fun collectSeatNums(element: JsonElement?, out: MutableSet<String>) {
        when (element) {
            null, is JsonNull -> Unit
            is JsonArray -> element.forEach { collectSeatNums(it, out) }
            is JsonPrimitive -> {
                SeatNumbers.normalizeOrNull(element.contentOrNull.orEmpty())?.let { out += it }
            }
            is JsonObject -> {
                val entrySeat = firstString(element, SEAT_KEYS)?.let { SeatNumbers.normalizeOrNull(it) }
                if (entrySeat != null) {
                    out += entrySeat
                    return
                }
                val wrapper = WRAPPER_KEYS.firstNotNullOfOrNull { key -> element[key]?.takeIf { it !is JsonNull } }
                if (wrapper != null) {
                    collectSeatNums(wrapper, out)
                    return
                }
                element.keys.forEach { key -> SeatNumbers.normalizeOrNull(key)?.let { out += it } }
            }
        }
    }

    private fun findRoomName(element: JsonElement?): String? {
        when (element) {
            null, is JsonNull -> return null
            is JsonPrimitive -> return element.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            is JsonObject -> {
                val direct = firstString(element, listOf("roomName", "name", "title", "seatRoomName"))
                if (direct != null) return direct.trim().takeIf { it.isNotEmpty() }
                for (key in listOf("room", "roomInfo", "info", "data", "result")) {
                    val nested = element[key]
                    if (nested != null) findRoomName(nested)?.let { return it }
                }
            }
            else -> Unit
        }
        return null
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
        val keywords = listOf("未登录", "登录失效", "登录已过期", "登录过期", "重新登录", "会话失效", "会话过期", "session expired", "not login", "not logged", "please login", "unauthorized")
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
