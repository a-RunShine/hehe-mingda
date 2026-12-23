package edu.swun.aci.signer

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 身份条要显示的三样东西：姓名 / 学号 / 班级。
 *
 * 它**只给界面用**：通知、日事件、运行日志与账本一律不接收这个对象 ——
 * 那些通道只吃 [RedactedSummary] 脱敏后的文本（判据见 AGENTS.md 与 [RedactedSummary]）。
 * 也就是说「我的」页能显示姓名，不等于姓名可以进日志。
 */
data class StudentProfile(
    val name: String,
    val studentId: String? = null,
    val className: String? = null,
    /** 入学年份（`xznjdm` 优先、`xznj` 兜底，4 位如 2024）；解析不出就是 null。 */
    val admissionYear: Int? = null,
) {
    /** 头像里那个字：姓名的第一个字（原型 `.ava` 就是取首字）。 */
    val initial: String get() = name.take(1)

    /**
     * 副行：`学号 · 班级`，缺哪个就少哪段（原型 `.m2` 的形态）。
     *
     * 为什么不让调用方自己拼：拼接规则只该有一处实现，否则「有班级没学号」
     * 这种半残状态会在两个页面里拼出两种样子。
     */
    val subtitle: String
        get() = listOfNotNull(
            studentId?.takeIf { it.isNotBlank() },
            className?.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
}

/**
 * `GET /jwmobile/biz/user/info` 的**只读**解析器。
 *
 * 字段名按教务真实响应走：`{"data":{"xm":"测试同学","xh":"209900000001","className":"软件工程2401"}}`。
 * 行政班按候选键顺序取第一个非空值：`bjmc`、`bjname`、`className`、`classname`、`bj`、`xzbj`。
 * 真机响应用的是 `className`；排在它前面的键如果同时有值，会先命中。
 * 一个都没命中就留空，绝不拿学号、专业（`zymc`）或学院去猜班级。
 * 也容忍没有 `data` 包装的平铺结构。
 *
 * 三条硬约束：
 *  1. **不抛异常**：这是登录成功后的附加请求，解析炸掉不能把同步判成失败；
 *  2. **不落日志**：任何分支都不打印原始 body；
 *  3. **不信任长度**：姓名按 1–12 字裁，超长/空白/控制字符一律当无效。
 */
object StudentProfileParser {

    private val NAME_KEYS = listOf("xm", "realName", "realname", "studentName")
    private val ID_KEYS = listOf("xh", "studentId", "studentNo")
    private val CLASS_KEYS = listOf("bjmc", "bjname", "className", "classname", "bj", "xzbj")
    private val ADMISSION_YEAR_KEYS = listOf("xznjdm", "xznj")
    private val ADMISSION_YEAR_RANGE = 2015..2035

    private const val MAX_NAME_LENGTH = 12
    private const val MAX_CLASS_LENGTH = 24
    private const val MAX_ID_LENGTH = 24

    /** 姓名里允许出现的字符：中英文、少数民族姓名的间隔号、少量符号。 */
    private val NAME_ALLOWED = Regex("""[\u4e00-\u9fa5A-Za-z·•.\-\s]""")

    fun parse(body: JsonObject?): StudentProfile? {
        if (body == null) return null
        val identity = identityObject(body) ?: return null
        val name = firstText(identity, NAME_KEYS)?.let(::cleanName) ?: return null
        return StudentProfile(
            name = name,
            studentId = firstText(identity, ID_KEYS)?.let(::cleanId),
            className = firstText(identity, CLASS_KEYS)?.let(::cleanClass),
            admissionYear = parseAdmissionYear(identity),
        )
    }

    /** 优先 `xznjdm`（4 位年份），为空/无效再试 `xznj`（如 `2024级` 提取 4 位年份）。 */
    private fun parseAdmissionYear(identity: JsonObject): Int? {
        for (key in ADMISSION_YEAR_KEYS) {
            val raw = (identity[key] as? JsonPrimitive)?.content?.trim().orEmpty()
            if (raw.isEmpty() || raw.equals("null", ignoreCase = true)) continue
            val year = Regex("""(?<!\d)(\d{4})(?!\d)""").find(raw)?.groupValues?.get(1)?.toIntOrNull()
            if (year != null && year in ADMISSION_YEAR_RANGE) return year
        }
        return null
    }

    /**
     * 身份字段所在的对象：优先 `data`，没有就退到根。
     *
     * 为什么允许回退：`user/info` 在部分环境（含本地桩）是平铺返回的，
     * 直接要求 `data` 会让「明明有姓名」的情况静默变成「取不到姓名」。
     */
    private fun identityObject(body: JsonObject): JsonObject? {
        val data = body["data"]
        if (data is JsonObject) {
            // data 里若一个身份键都没有，再退回根看看
            val hasIdentity = NAME_KEYS.any { data.containsKey(it) }
            if (hasIdentity) return data
        }
        return body
    }

    private fun firstText(obj: JsonObject, keys: List<String>): String? {
        for (key in keys) {
            val primitive = obj[key] as? JsonPrimitive ?: continue
            val text = primitive.content.trim()
            if (text.isNotEmpty() && !text.equals("null", ignoreCase = true)) return text
        }
        return null
    }

    /** 姓名的清洗：只留安全字符、去掉所有空白、限长；不合法就返回 null。 */
    private fun cleanName(raw: String): String? {
        val kept = raw.filter { NAME_ALLOWED.matches(it.toString()) }.replace(Regex("""\s+"""), "")
        if (kept.isEmpty() || kept.length > MAX_NAME_LENGTH) return null
        // 全是标点（如 "-" "··"）不是名字
        if (kept.none { it.isLetter() }) return null
        return kept
    }

    private fun cleanId(raw: String): String? {
        val kept = raw.filter { it.isLetterOrDigit() }
        if (kept.length !in 4..MAX_ID_LENGTH) return null
        return kept
    }

    private fun cleanClass(raw: String): String? {
        val kept = raw.replace(Regex("""\s+"""), " ").trim()
        if (kept.isEmpty() || kept.length > MAX_CLASS_LENGTH) return null
        if (kept.equals("null", ignoreCase = true)) return null
        return kept
    }
}

/**
 * 入学前学期过滤（全站统一口径）。
 *
 * - 年级优先取 [StudentProfile.admissionYear]；为空时降级取 8 位以上纯数字学号前 4 位
 *   （合理范围 [2015, 2035]）。
 * - 仅保留起始学年 `>= 入学年份` 的学期（`2024` 级保留 `2024-2025-1` 及之后）。
 * - 解析不出合法年份，或过滤后为空时回退原列表，绝不误藏真实学期。
 *
 * 学期 id 形态为 `YYYY-YYYY-N`；其它形态按「解析不出起始学年」忽略，不参与裁剪。
 */
fun filterTermsByAdmissionYear(
    terms: List<String>,
    admissionYear: Int?,
    fallbackUsername: String?,
): List<String> {
    val year = resolveAdmissionYear(admissionYear, fallbackUsername) ?: return terms
    val kept = terms.filter { termId ->
        // 非标准形态不参与裁剪：认不出起始学年就保留，避免误藏真实学期。
        val start = termStartYear(termId) ?: return@filter true
        start >= year
    }
    return kept.ifEmpty { terms }
}

/** 解析出合法入学年份；非法值视为没有。 */
fun resolveAdmissionYear(admissionYear: Int?, fallbackUsername: String?): Int? {
    if (admissionYear != null && admissionYear in 2015..2035) return admissionYear
    val username = fallbackUsername?.trim().orEmpty()
    if (username.length < 8 || !username.all { it.isDigit() }) return null
    val candidate = username.take(4).toIntOrNull() ?: return null
    return candidate.takeIf { it in 2015..2035 }
}

private fun termStartYear(termId: String): Int? {
    val match = Regex("""^\s*(\d{4})-\d{4}-\d+\s*$""").matchEntire(termId) ?: return null
    return match.groupValues[1].toIntOrNull()
}
