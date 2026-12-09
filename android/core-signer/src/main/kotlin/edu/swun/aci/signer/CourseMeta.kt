package edu.swun.aci.signer

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 一门课的教务元数据：学分与学时。
 *
 * 来源：`schedule/queryCourseInfo`（真机实测 2026-12-01，`{"xnxqdm":term,"skzc":0}`）。
 * 该响应只有 `kch/kcm/xf/xs` 与排课明细，没有教师姓名。
 * 教师姓名来自 `schedule/queryScheduleDetail` 的 `teacherInfo[].xm`，不在这里解析，也不编造。
 */
data class CourseMeta(
    val kch: String,
    val kcm: String,
    val credits: Double,
    val hours: Int,
)

/** `queryCourseInfo` 解析：容错、只用真实字段，不猜键名。 */
object CourseMetaParser {

    fun parse(body: JsonObject?): List<CourseMeta> {
        val data = body?.get("data")
        val items = when (data) {
            is JsonArray -> data
            is JsonObject -> (data["list"] as? JsonArray).orEmpty()
            else -> return emptyList()
        }
        val out = LinkedHashMap<String, CourseMeta>()
        for (entry in items) {
            val obj = entry as? JsonObject ?: continue
            val kch = ScheduleJson.stringField(obj, "kch").orEmpty()
            val kcm = ScheduleJson.stringField(obj, "kcm").orEmpty()
            if (kch.isEmpty() && kcm.isEmpty()) continue
            val credits = doubleField(obj, "xf")
            // 分组形态：xf 在外层，明细 list 里也有；取到哪个用哪个。
            val nested = (obj["list"] as? JsonArray)?.firstOrNull() as? JsonObject
            val resolved = credits ?: nested?.let { doubleField(it, "xf") } ?: continue
            val hours = ScheduleJson.lenientIntField(obj, "xs")
                ?: nested?.let { ScheduleJson.lenientIntField(it, "xs") }
                ?: 0
            val key = kch.ifEmpty { kcm }
            // 同一门课多个教学班：学分是课程级属性，取最大值即可（不会相加）。
            val prev = out[key]
            out[key] = if (prev == null || resolved > prev.credits) {
                CourseMeta(kch = kch, kcm = kcm, credits = resolved, hours = hours)
            } else {
                prev
            }
        }
        return out.values.toList()
    }

    /** 教学系统里同名课可能带「(14)」这类班号后缀，按去掉后缀的名字再建一份索引。 */
    fun creditsByCourseName(metas: List<CourseMeta>): Map<String, Double> {
        val out = LinkedHashMap<String, Double>()
        for (meta in metas) {
            if (meta.kcm.isEmpty()) continue
            out[meta.kcm] = meta.credits
            val bare = meta.kcm.replace(Regex("""[（(]\d+[)）]\s*$"""), "").trim()
            if (bare.isNotEmpty()) out.putIfAbsent(bare, meta.credits)
        }
        return out
    }

    private fun doubleField(obj: JsonObject, key: String): Double? {
        val value = obj[key] as? JsonPrimitive ?: return null
        val text = value.content.trim()
        if (text.isEmpty()) return null
        return text.toDoubleOrNull()
    }
}
