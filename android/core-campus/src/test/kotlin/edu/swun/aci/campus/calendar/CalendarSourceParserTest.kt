package edu.swun.aci.campus.calendar

import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 学期日历来源解析（#354）。
 *
 * 真机只给「本周周一 + 今天第几周」，学期起始日必须反推。这里钉住反推公式，
 * 也钉住「缺字段就报 Malformed，不静默兜底成第 1 周」。
 */
class CalendarSourceParserTest {

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject

    private val sample = obj(
        """
        {
          "xnxqdm": "2026-2027-1",
          "xnxqmc": "2026-2027学年 秋季学期",
          "maxWeekNum": 20,
          "todayWeekNum": 13,
          "weekCalendar": [
            "2026-11-23:周一",
            "2026-11-24:周二",
            "2026-11-25:周三",
            "2026-11-26:周四",
            "2026-11-27:周五",
            "2026-11-28:周六",
            "2026-11-29:周日"
          ]
        }
        """.trimIndent(),
    )

    @Test
    @DisplayName("从本周周一与今天第几周反推学期起始日")
    fun derivesTermStartFromWeekCalendar() {
        val parsed = CalendarSourceParser.parseCalendar(sample)
        assertTrue(parsed is CalendarSourceParser.CalendarParseResult.Parsed, "实际 $parsed")
        val term = (parsed as CalendarSourceParser.CalendarParseResult.Parsed).term
        assertEquals("2026-2027-1", term.id)
        assertEquals("2026-2027学年 秋季学期", term.name)
        assertEquals(LocalDate.parse("2026-08-31"), term.start)
        assertEquals(20, term.weeks)
        assertEquals(LocalDate.parse("2027-01-17"), term.end)
        assertEquals(LocalDate.parse("2027-01-11"), term.examStart)
        assertEquals(LocalDate.parse("2027-01-10"), term.teachEnd)
    }

    @Test
    @DisplayName("周一日历首项不是周一时按所在周归一，不把整列周次错位")
    fun normalizesFirstWeekdayToMonday() {
        val tuesdayFirst = obj(
            """
            {
              "xnxqdm": "2026-2027-1",
              "xnxqmc": "秋季",
              "maxWeekNum": 20,
              "todayWeekNum": 13,
              "weekCalendar": ["2026-11-24:周二"]
            }
            """.trimIndent(),
        )
        val parsed = CalendarSourceParser.parseCalendar(tuesdayFirst)
        val term = (parsed as CalendarSourceParser.CalendarParseResult.Parsed).term
        assertEquals(LocalDate.parse("2026-08-31"), term.start)
    }

    @Test
    @DisplayName("缺字段 / 周次越界 / 日期坏掉都返回 Malformed，不兜底成第 1 周")
    fun malformedInputsAreRejected() {
        val cases = listOf(
            """{"xnxqmc":"秋季","maxWeekNum":20,"todayWeekNum":1,"weekCalendar":["2026-08-31:周一"]}""",
            """{"xnxqdm":"x","xnxqmc":"秋季","todayWeekNum":1,"weekCalendar":["2026-08-31:周一"]}""",
            """{"xnxqdm":"x","xnxqmc":"秋季","maxWeekNum":20,"weekCalendar":["2026-08-31:周一"]}""",
            """{"xnxqdm":"x","xnxqmc":"秋季","maxWeekNum":20,"todayWeekNum":0,"weekCalendar":["2026-08-31:周一"]}""",
            """{"xnxqdm":"x","xnxqmc":"秋季","maxWeekNum":20,"todayWeekNum":21,"weekCalendar":["2026-08-31:周一"]}""",
            """{"xnxqdm":"x","xnxqmc":"秋季","maxWeekNum":31,"todayWeekNum":1,"weekCalendar":["2026-08-31:周一"]}""",
            """{"xnxqdm":"x","xnxqmc":"秋季","maxWeekNum":20,"todayWeekNum":1,"weekCalendar":[]}""",
            """{"xnxqdm":"x","xnxqmc":"秋季","maxWeekNum":20,"todayWeekNum":1,"weekCalendar":["not-a-date"]}""",
        )
        cases.forEach { text ->
            val parsed = CalendarSourceParser.parseCalendar(obj(text))
            assertTrue(
                parsed is CalendarSourceParser.CalendarParseResult.Malformed,
                "应报 Malformed：$text -> $parsed",
            )
        }
    }

    @Test
    @DisplayName("xnxqmc 缺失时用外层 termName 兜底名字，但学期 id 仍必须来自 xnxqdm")
    fun termNameFallback() {
        val noName = obj(
            """{"xnxqdm":"2026-2027-1","maxWeekNum":20,"todayWeekNum":1,"weekCalendar":["2026-08-31:周一"]}""",
        )
        val parsed = CalendarSourceParser.parseCalendar(noName, termNameFallback = "2026-2027学年 秋季学期")
        val term = (parsed as CalendarSourceParser.CalendarParseResult.Parsed).term
        assertEquals("2026-2027学年 秋季学期", term.name)
        assertEquals("2026-2027-1", term.id)
    }

    @Test
    @DisplayName("两学期拼装后，下一学期开学日成为前一学期的覆盖终点")
    fun sourceOfChainsNextStart() {
        val parsed = CalendarSourceParser.parseCalendar(sample)
        val autumn = (parsed as CalendarSourceParser.CalendarParseResult.Parsed).term
        val spring = CalendarTerm(
            id = "2026-2027-2",
            name = "2026–2027 春季学期",
            start = LocalDate.parse("2027-02-22"),
            weeks = 20,
            nextStart = LocalDate.parse("2027-08-30"),
        )
        val source = CalendarSourceParser.sourceOf(autumn, spring)
        assertEquals(LocalDate.parse("2027-02-22"), source.orderedTerms.first().nextStart)
        assertEquals(LocalDate.parse("2027-08-29"), source.coverageEnd)
        assertTrue(source.covers(LocalDate.parse("2027-08-01")))
        assertTrue(!source.covers(LocalDate.parse("2027-08-30")))
    }
}
