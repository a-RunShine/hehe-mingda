package edu.swun.aci.campus.exams

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * 正方 JWXT 期末考试查询载荷解析器。
 *
 * 对应接口：`POST /jwglxt/kwgl/kscx_cxXsksxxIndex.html?doType=query&gnmkdm=N358105`
 */
object JwxtExamPayloadParser {

    private val jsonCodec = Json { ignoreUnknownKeys = true }

    // 支持如：2027-01-05(09:00-11:00)、2027-01-05 (09:00–11:00)、2027-01-05（09:00~11:00）
    private val TIME_RANGE_REGEX = Regex(
        """(\d{4}-\d{2}-\d{2})\s*[（(]\s*(\d{1,2}:\d{2})\s*[-–~]\s*(\d{1,2}:\d{2})\s*[)）]""",
    )

    fun parse(termId: String, rawJson: String): ExamFetch {
        val text = rawJson.trim()
        if (text.isEmpty()) return ExamFetch.NoData
        val obj = try {
            jsonCodec.parseToJsonElement(text).jsonObject
        } catch (e: SerializationException) {
            return ExamFetch.TransportFailed("考试数据解析失败: ${e.message ?: "非法 JSON"}")
        } catch (e: IllegalArgumentException) {
            return ExamFetch.TransportFailed("考试数据格式异常: ${e.message ?: "非法结构"}")
        }
        return parse(termId, obj)
    }

    fun parse(termId: String, json: JsonObject?): ExamFetch {
        if (json == null) return ExamFetch.NoData
        val itemsArray = json["items"] as? JsonArray ?: return ExamFetch.NoData
        val result = ArrayList<ExamItem>(itemsArray.size)
        for (element in itemsArray) {
            val row = element as? JsonObject ?: return unreadableRows()
            val courseName = row.str("kcmc")
            if (courseName.isEmpty()) return unreadableRows()
            val timeText = row.str("kssj")
            val (startAt, endAt) = parseTimeRange(timeText)
            val rawCampus = row.str("cdxqmc").ifEmpty { row.str("xqmc") }
            val campus = rawCampus.removeSuffix("校区").trim()
            val retakeRaw = row.str("cxbj")
            result += ExamItem(
                courseName = courseName,
                termId = termId,
                timeText = timeText,
                startAt = startAt,
                endAt = endAt,
                location = row.str("cdmc"),
                campus = campus,
                seatNumber = row.str("zwh"),
                examMode = row.str("ksfs"),
                examName = row.str("ksmc"),
                courseCode = row.str("kch"),
                isRetake = retakeRaw == "是" || retakeRaw == "1",
                remark = row.str("bz"),
            )
        }
        return ExamFetch.Ok(result)
    }

    private fun unreadableRows() = ExamFetch.TransportFailed("考试安排未能完整读取，请重试")

    internal fun parseTimeRange(raw: String): Pair<LocalDateTime?, LocalDateTime?> {
        val match = TIME_RANGE_REGEX.find(raw.trim()) ?: return null to null
        val date = runCatching { LocalDate.parse(match.groupValues[1]) }.getOrNull() ?: return null to null
        val start = parseLocalTime(match.groupValues[2]) ?: return null to null
        val end = parseLocalTime(match.groupValues[3]) ?: return null to null
        return LocalDateTime.of(date, start) to LocalDateTime.of(date, end)
    }

    private fun parseLocalTime(text: String): LocalTime? {
        val parts = text.split(':')
        if (parts.size != 2) return null
        val hour = parts[0].toIntOrNull() ?: return null
        val minute = parts[1].toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return LocalTime.of(hour, minute)
    }

    private fun JsonObject.str(key: String): String {
        val value = (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        return if (value.equals("null", ignoreCase = true)) "" else value
    }
}
