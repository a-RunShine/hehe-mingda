package edu.swun.aci.campus.scores

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * 成绩接口载荷 → [ScoreFetch]。解析是「来源」这一道接缝：网络实现可以换，
 * 但字段语义必须稳定。
 *
 * 兼容两种字段写法：正方常见的 `kcmc / kclb / xf / cj` 与网关 camelCase
 * （`courseName / courseType / credit / score`）。真实成绩接口尚未抓包定稿，
 * 这里只固定语义，不把某一种拼写当成唯一契约。
 *
 * 四条不变式：
 * - `score` 缺失、空串、`-`、`未出分` 都是 `null`，**不是 0**；
 * - 五级制 / 两级制 / 字母等级等非空文字成绩保留在 `grade`，算「已出分」，
 *   但不强行折算成数字参与加权平均；
 * - 没有成绩列表（或列表存在但一条都解析不出来）是 [ScoreFetch.NoData]，
 *   不是「空成绩」；
 * - 明确 `published = false` 且列表为空是正常的未公布学期。
 */
object ScorePayloadParser {

    fun parse(term: ScoreTerm, payload: JsonObject?): ScoreFetch {
        if (payload == null) return ScoreFetch.NoData
        val data = payload["data"] as? JsonObject
        val items = arrayOf("items", "list")
            .firstNotNullOfOrNull { key ->
                (payload[key] as? JsonArray) ?: (data?.get(key) as? JsonArray)
            }
            ?: return ScoreFetch.NoData

        val published = booleanOf(payload["published"])
            ?: data?.let { booleanOf(it["published"]) }
            ?: booleanOf(payload["sfg"])
            ?: data?.let { booleanOf(it["sfg"]) }

        val courses = items.mapNotNull { element ->
            parseCourse(element as? JsonObject ?: return@mapNotNull null)
        }
        if (items.isNotEmpty() && courses.isEmpty()) return ScoreFetch.NoData
        if (items.isEmpty() && published == null) return ScoreFetch.NoData

        return ScoreFetch.Ok(
            published = published ?: true,
            courses = courses,
        )
    }

    private fun parseCourse(obj: JsonObject): ScoreCourse? {
        val name = textOf(obj, "courseName", "kcmc", "name").orEmpty()
        if (name.isBlank()) return null
        val category = textOf(obj, "courseType", "kclb", "kcxz", "type").orEmpty()
        val credits = doubleOf(obj, "credit", "xf") ?: 0.0
        val rawScore = firstOf(obj, "score", "cj")
        val numeric = rawScore?.let { numberOrNull(it) }
        val grade = if (numeric == null) rawScore?.let { gradeOrNull(it) } else null
        return ScoreCourse(
            name = name,
            category = category,
            credits = credits,
            score = numeric,
            grade = grade,
        )
    }

    private fun textOf(obj: JsonObject, vararg keys: String): String? =
        keys.firstNotNullOfOrNull { key ->
            (obj[key] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
        }

    private fun doubleOf(obj: JsonObject, vararg keys: String): Double? =
        keys.firstNotNullOfOrNull { key -> numberOrNull(obj[key]) }

    private fun firstOf(obj: JsonObject, vararg keys: String): JsonPrimitive? =
        keys.firstNotNullOfOrNull { key ->
            (obj[key] as? JsonPrimitive)?.takeIf { it.content.isNotBlank() }
        }

    private fun numberOrNull(element: kotlinx.serialization.json.JsonElement?): Double? {
        val primitive = element as? JsonPrimitive ?: return null
        val text = primitive.content.trim()
        if (isPendingText(text)) return null
        return text.toDoubleOrNull() ?: primitive.doubleOrNull
    }

    /** 非空、非占位符的文字成绩（如「优」「合格」「A」「F」）保留为等级。 */
    private fun gradeOrNull(element: kotlinx.serialization.json.JsonElement?): String? {
        val primitive = element as? JsonPrimitive ?: return null
        val text = primitive.content.trim()
        if (isPendingText(text)) return null
        return text
    }

    private fun isPendingText(text: String): Boolean =
        text.isEmpty() || text == "-" || text == "—" || text == "未出分" || text == "暂无"

    private fun booleanOf(element: kotlinx.serialization.json.JsonElement?): Boolean? {
        val primitive = element as? JsonPrimitive ?: return null
        return when (primitive.content.trim().lowercase()) {
            "true", "1", "是" -> true
            "false", "0", "否" -> false
            else -> primitive.booleanOrNull
        }
    }
}
