package edu.swun.aci.campus.calendar

import java.time.DayOfWeek
import java.time.LocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 从教务回传的学期日历解析出 [CalendarTerm]（#354）。
 *
 * ## 来源口径
 *
 * 真机 `schedule/school/time`（原型标注的 `getXnXq.do`）回传的 `calendar` 对象形如：
 *
 * ```json
 * {
 *   "xnxqdm": "2026-2027-1",
 *   "xnxqmc": "2026-2027学年 秋季学期",
 *   "maxWeekNum": 20,
 *   "todayWeekNum": 13,
 *   "weekCalendar": ["2026-11-23:周一", "...", "2026-11-29:周日"]
 * }
 * ```
 *
 * 关键点：它给的是「本周周一的日期 + 今天第几周」，不是学期起始日。学期第 1 周周一
 * 由 `weekCalendar[0] - (todayWeekNum - 1) * 7 天` 反推，**不靠猜 9 月 1 日**。
 * 这与原型 §数据口径（秋季 2026-08-31 起 20 周）一致。
 *
 * 缺字段、日期解析不了、周次越界都返回 [CalendarParseResult.Malformed]，
 * 不静默兜底成第 1 周 —— 那会把「数据坏了」显示成「学期刚开学」。
 */
object CalendarSourceParser {

    /** 解析结果：要么是一个可用学期，要么是一条可解释的坏响应。 */
    sealed interface CalendarParseResult {
        data class Parsed(val term: CalendarTerm) : CalendarParseResult
        data class Malformed(val detail: String) : CalendarParseResult
    }

    /**
     * @param calendar 学期日历对象（含 `xnxqdm` / `maxWeekNum` / `todayWeekNum` / `weekCalendar`）
     * @param termNameFallback 顶层 `termName` 之类的外层名字；`xnxqmc` 缺失时用它
     */
    fun parseCalendar(
        calendar: JsonObject,
        termNameFallback: String? = null,
    ): CalendarParseResult {
        val termId = calendar.string("xnxqdm")
            ?: return CalendarParseResult.Malformed("缺少 xnxqdm，无法确定学期")
        val weeks = calendar.int("maxWeekNum")
            ?: return CalendarParseResult.Malformed("缺少 maxWeekNum，无法确定总周数")
        if (weeks !in 1..edu.swun.aci.signer.TeachingWeek.MAX_TEACHING_WEEK) {
            return CalendarParseResult.Malformed(
                "maxWeekNum=$weeks 超出 1–${edu.swun.aci.signer.TeachingWeek.MAX_TEACHING_WEEK}",
            )
        }
        val todayWeek = calendar.int("todayWeekNum")
            ?: return CalendarParseResult.Malformed("缺少 todayWeekNum，无法反推学期起始日")
        if (todayWeek !in 1..weeks) {
            return CalendarParseResult.Malformed("todayWeekNum=$todayWeek 不在 1–$weeks")
        }
        val weekCalendar = (calendar["weekCalendar"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.content?.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        if (weekCalendar.isEmpty()) {
            return CalendarParseResult.Malformed("weekCalendar 为空，无法反推学期起始日")
        }
        val firstDate = weekCalendar.first().substringBefore(':').trim()
        val firstMonday = parseDate(firstDate)
            ?: return CalendarParseResult.Malformed("weekCalendar 首项不是日期：$firstDate")
        // 一周日历的第一项在真机上是周一；不是的话按所在周的周一归一，避免整列错位。
        val start = firstMonday
            .minusDays((todayWeek - 1) * 7L)
            .with(DayOfWeek.MONDAY)
        val name = calendar.string("xnxqmc")
            ?: termNameFallback?.trim()?.takeIf { it.isNotEmpty() }
            ?: termId
        return CalendarParseResult.Parsed(
            CalendarTerm(
                id = termId,
                name = name,
                start = start,
                weeks = weeks,
            ),
        )
    }

    /**
     * 把两份来源拼成一个校历：本学期 + 下学期（可选）。
     *
     * 只有同时知道下一学期起始日，寒暑假才会被算进覆盖范围；否则覆盖范围在
     * 本学期最后一天结束，超出后详情显示「不在校历范围内」。
     */
    fun sourceOf(
        term: CalendarTerm,
        nextTerm: CalendarTerm? = null,
        holidays: List<CalendarHoliday> = emptyList(),
        labels: List<CalendarLabel> = emptyList(),
    ): CalendarSource {
        val withNext = if (nextTerm == null) term else term.copy(nextStart = nextTerm.start)
        return CalendarSource(
            terms = listOfNotNull(withNext, nextTerm),
            holidays = holidays,
            labels = labels,
        )
    }

    private fun parseDate(text: String): LocalDate? =
        runCatching { LocalDate.parse(text) }.getOrNull()

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.content?.trim()?.toIntOrNull()
}
