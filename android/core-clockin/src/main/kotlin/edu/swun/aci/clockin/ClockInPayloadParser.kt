package edu.swun.aci.clockin

import java.time.LocalTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 公寓接口回包的纯 JVM 解析（`getClockTimeRange` / `getNeedClockStatus`）。
 *
 * 真实服务端的字段名仍可能变化：保留原来的保守启发式（key 含 start/begin/end/stop/finish，
 * 或回包里所有 `HH:mm(:ss)` 的最早/最晚），但把「服务端明确返回空数据（今天没有时段）」
 * 与「返回了非空数据却启发式解析不出起止时间」分开。后者是解析失败，调用方必须归为
 * `WINDOW_NOT_PUBLISHED` 继续轮询重试，**绝不能直接按 `WINDOW_ABSENT` 停止轮询**。
 */
object ClockInPayloadParser {

    /** 时段回包解析结果。 */
    sealed class WindowParseResult {
        /** 解析出当天时段。 */
        data class Published(val window: ClockInWindow) : WindowParseResult()

        /** 服务端明确返回了空数据（`data` 为 null / 空对象 / 空数组 / 空白字符串）。 */
        data object Absent : WindowParseResult()

        /** 回包非空但无法解析出起止时间：属于临时失败，应继续重试。 */
        data class ParseFailed(val detail: String) : WindowParseResult()
    }

    /**
     * 把解析结果转成网关契约：`Published` → 时段；`Absent` → null（今天无时段）；
     * `ParseFailed` → 抛 [ClockInWindowUnavailable]（模块归为 `WINDOW_NOT_PUBLISHED` 可重试）。
     */
    fun WindowParseResult.toGatewayOutcome(): ClockInWindow? = when (this) {
        is WindowParseResult.Published -> window
        WindowParseResult.Absent -> null
        is WindowParseResult.ParseFailed ->
            throw ClockInWindowUnavailable("时段回包无法识别：$detail")
    }

    private val TIME = Regex("(\\d{1,2}):(\\d{2})")

    private val START_KEYS = listOf("start", "begin")
    private val END_KEYS = listOf("end", "stop", "finish")

    fun parseWindow(raw: String): WindowParseResult {
        val root = parseObject(raw) ?: return WindowParseResult.ParseFailed("时段回包不是合法 JSON 对象")
        val body = bodyOf(root)
        // 服务端明确返回空 data：今天没有晚打卡时段（周末 / 节假日）。
        // 先于启发式判断，避免把顶层无关时间字段（例如服务器时间）误当成时段。
        if (body.containsKey("data") && isExplicitEmpty(body["data"]!!)) {
            return WindowParseResult.Absent
        }
        val start = findTimeByKey(body, START_KEYS)
        val end = findTimeByKey(body, END_KEYS)
        if (start != null && end != null) {
            return WindowParseResult.Published(ClockInWindow(start, end))
        }
        // 字段名不可识别时，退而求其次：把回包里所有 HH:mm(:ss) 取最早与最晚。
        val times = mutableListOf<LocalTime>()
        collectTimes(body, times)
        if (times.size >= 2) {
            val startFallback = times.minOrNull()
            val endFallback = times.maxOrNull()
            if (startFallback != null && endFallback != null && endFallback.isAfter(startFallback)) {
                return WindowParseResult.Published(ClockInWindow(startFallback, endFallback))
            }
        }
        return WindowParseResult.ParseFailed("时段回包非空但无法解析起止时间")
    }

    fun parseStatus(raw: String): ClockInStatusFacts? {
        val root = parseObject(raw) ?: return null
        val body = bodyOf(root)
        val need = findBoolean(body, "isneedclock") ?: findBoolean(body, "needclock")
        val done = findBoolean(body, "isclock") ?: findBoolean(body, "clocked")
        if (need == null || done == null) return null
        return ClockInStatusFacts(isNeedClock = need, isClock = done)
    }

    private fun parseObject(raw: String): JsonObject? =
        runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject

    private fun bodyOf(root: JsonObject): JsonObject =
        root["json"] as? JsonObject ?: root

    private fun isExplicitEmpty(element: JsonElement): Boolean = when (element) {
        is JsonNull -> true
        is JsonObject -> element.isEmpty()
        is JsonArray -> element.isEmpty()
        is JsonPrimitive -> element.isString && element.content.isBlank()
    }

    private fun findBoolean(json: JsonObject, normalizedKey: String): Boolean? {
        for (name in json.keys) {
            val normalized = name.lowercase().replace("_", "")
            if (normalized == normalizedKey) {
                return booleanValue(json[name]!!)
            }
        }
        for (name in json.keys) {
            when (val value = json[name]) {
                is JsonObject -> findBoolean(value, normalizedKey)?.let { return it }
                is JsonArray -> for (item in value) {
                    (item as? JsonObject)?.let { findBoolean(it, normalizedKey)?.let { found -> return found } }
                }
                else -> Unit
            }
        }
        return null
    }

    private fun booleanValue(element: JsonElement): Boolean? {
        if (element is JsonNull) return null
        val primitive = element as? JsonPrimitive ?: return null
        if (primitive.isString) {
            return primitive.content.equals("true", ignoreCase = true) || primitive.content == "1"
        }
        return when (primitive.content) {
            "true" -> true
            "false" -> false
            else -> primitive.content.toDoubleOrNull()?.let { it.toInt() != 0 }
        }
    }

    private fun findTimeByKey(json: JsonObject, keyParts: List<String>): LocalTime? {
        for (name in json.keys) {
            val normalized = name.lowercase()
            if (keyParts.none { normalized.contains(it) }) continue
            val text = optString(json[name]!!)
            parseTime(text)?.let { return it }
        }
        for (name in json.keys) {
            when (val value = json[name]) {
                is JsonObject -> findTimeByKey(value, keyParts)?.let { return it }
                is JsonArray -> for (item in value) {
                    (item as? JsonObject)?.let { findTimeByKey(it, keyParts)?.let { found -> return found } }
                }
                else -> Unit
            }
        }
        return null
    }

    private fun collectTimes(json: JsonObject, out: MutableList<LocalTime>) {
        for (name in json.keys) {
            when (val value = json[name]) {
                is JsonPrimitive -> if (value.isString) parseTime(value.content)?.let { out.add(it) }
                is JsonObject -> collectTimes(value, out)
                is JsonArray -> for (item in value) {
                    if (item is JsonPrimitive && item.isString) parseTime(item.content)?.let { out.add(it) }
                    if (item is JsonObject) collectTimes(item, out)
                }
                else -> Unit
            }
        }
    }

    private fun optString(element: JsonElement): String = when (element) {
        is JsonNull -> ""
        is JsonPrimitive -> element.content
        else -> ""
    }

    private fun parseTime(raw: String): LocalTime? {
        val match = TIME.find(raw) ?: return null
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: return null
        if (hour > 23 || minute > 59) return null
        return LocalTime.of(hour, minute)
    }
}
