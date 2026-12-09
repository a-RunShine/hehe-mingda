package edu.swun.aci.signer

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** JSON 元素转普通 Map/List，保留 Int/Long 与 Double 区分。 */
internal object JsonPlain {

    fun toPlainMap(obj: JsonObject): Map<String, Any?> =
        obj.entries.associate { (key, value) -> key to toPlain(value) }

    fun toPlain(element: JsonElement?): Any? = when (element) {
        null, is JsonNull -> null
        is JsonPrimitive -> when {
            element.isString -> element.content
            element.content == "true" -> true
            element.content == "false" -> false
            else -> element.content.toIntOrNull() ?: element.content.toLongOrNull()
                ?: element.content.toDoubleOrNull() ?: element.content
        }
        is JsonObject -> toPlainMap(element)
        is JsonArray -> element.map { toPlain(it) }
    }
}

/** schedule/querySchedule 与 queryCourseInfo 解析；缺 data 对象时返回 [ScheduleParseResult.Malformed]。 */
internal object ScheduleJson {

    /** querySchedule 解析结果：要么是一个可用的课表，要么是一条可解释的坏响应。 */
    sealed class ScheduleParseResult {
        data class Parsed(val schedule: SemesterSchedule) : ScheduleParseResult()
        data class Malformed(val detail: String) : ScheduleParseResult()
    }

    fun parseSchedule(body: JsonObject?): ScheduleParseResult {
        val data = body?.get("data")
        if (data == null) {
            return ScheduleParseResult.Malformed(
                "schedule/querySchedule 缺少 data（status 200 但没有课表体，绝不当作今日无课）",
            )
        }
        if (data !is JsonObject) {
            return ScheduleParseResult.Malformed(
                "schedule/querySchedule 的 data 不是对象：" + typeName(data),
            )
        }
        val theory = data["theorySchedule"]
        val change = data["changeSchedule"]
        if (theory != null && theory !is JsonArray) {
            return ScheduleParseResult.Malformed("theorySchedule 不是数组：" + typeName(theory))
        }
        if (change != null && change !is JsonArray) {
            return ScheduleParseResult.Malformed("changeSchedule 不是数组：" + typeName(change))
        }
        return ScheduleParseResult.Parsed(
            SemesterSchedule(
                theorySchedule = parseCourses(theory),
                changeSchedule = parseCourses(change),
            ),
        )
    }

    fun parseCourses(element: JsonElement?): List<CourseScheduleItem> {
        val items = element as? JsonArray ?: return emptyList()
        return items.mapNotNull { entry ->
            val obj = entry as? JsonObject ?: return@mapNotNull null
            CourseScheduleItem(
                kcm = stringField(obj, "kcm").orEmpty(),
                kbid = stringField(obj, "kbid").orEmpty(),
                jxbid = stringField(obj, "jxbid").orEmpty(),
                kssj = stringField(obj, "kssj").orEmpty(),
                jssj = stringField(obj, "jssj").orEmpty(),
                jasmc = stringField(obj, "jasmc").orEmpty(),
                jasdm = stringField(obj, "jasdm"),
                // 星期字段偶尔回浮点串（"4.0"），严格 int 会让这条静默不属于任何一天。
                skxq = lenientIntField(obj, "skxq") ?: 0,
                ksjc = stringField(obj, "ksjc").orEmpty(),
                jsjc = stringField(obj, "jsjc").orEmpty(),
                kch = stringField(obj, "kch").orEmpty(),
                kxh = stringField(obj, "kxh").orEmpty(),
                zcmc = stringField(obj, "zcmc"),
                skzc = stringField(obj, "skzc"),
                jxblx = stringField(obj, "jxblx"),
                // querySchedule / queryCourseInfo 没有教师键；真实姓名由
                // queryScheduleDetail 的 teacherInfo[].xm 回填（见 [teacherNames]）。
                jsxm = stringField(obj, "jsxm").orEmpty().trim(),
            )
        }
    }

    /**
     * `schedule/queryScheduleDetail` 的教师姓名：`data.teacherInfo[].xm`。
     *
     * 多人去重后用「、」连接。没有 teacherInfo、姓名全空、或 data 不是对象时返回空串。
     * 请求体是 `jxbid` / `kbid` / `jxblx` / `wid`（`wid` 传空串）。
     */
    fun teacherNames(body: JsonObject?): String {
        val data = dataObjectOrEmpty(body)
        val list = data["teacherInfo"] as? JsonArray ?: return ""
        return list.mapNotNull { entry ->
            val obj = entry as? JsonObject ?: return@mapNotNull null
            stringField(obj, "xm")?.trim()?.takeIf { it.isNotEmpty() }
        }.distinct().joinToString("、")
    }

    /** 取 `data` 对象；缺失或非对象返回空对象（不回退顶层）。 */
    fun dataObjectOrEmpty(body: JsonObject?): JsonObject =
        body?.get("data") as? JsonObject ?: JsonObject(emptyMap())

    fun stringField(obj: JsonObject, key: String): String? {
        val value = obj[key] as? JsonPrimitive ?: return null
        return value.content
    }

    fun intField(obj: JsonObject, key: String): Int? {
        val value = obj[key] as? JsonPrimitive ?: return null
        return value.content.toIntOrNull()
    }

    /**
     * 宽松整型解析：接受整数与整值浮点/文本（如 `"13.0"`），其余返回 null。
     *
     * `todayWeekNum` 与 `skxq` 共用：两个字段都是「看起来是整数、实际可能带小数点」的教务输出。
     */
    fun lenientIntField(obj: JsonObject, key: String): Int? {
        val value = obj[key] as? JsonPrimitive ?: return null
        val text = value.content.trim()
        if (text.isEmpty()) return null
        text.toIntOrNull()?.let { return it }
        val asDouble = text.toDoubleOrNull() ?: return null
        if (!asDouble.isFinite() || asDouble != Math.floor(asDouble)) return null
        if (asDouble < Int.MIN_VALUE || asDouble > Int.MAX_VALUE) return null
        return asDouble.toInt()
    }

    private fun typeName(value: Any?): String = value?.let { it::class.simpleName } ?: "null"
}
