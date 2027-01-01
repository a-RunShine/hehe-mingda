package edu.swun.aci.campus.exams

import java.time.LocalDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class JwxtExamPayloadParserTest {

    @Test
    fun explicitEmptyArrayIsTheOnlyConfirmedEmptySchedule() {
        val result = JwxtExamPayloadParser.parse("2026-2027-1", """{"items":[]}""")
        assertEquals(ExamFetch.Ok(emptyList()), result)
    }

    @Test
    fun nonEmptyButUnreadableExamRowsCannotClaimNoExams() {
        for (row in listOf("null", "42", "{}", """{"kcmc":" "}""", """{"kcmc":{"label":"x"}}""")) {
            val result = JwxtExamPayloadParser.parse("2026-2027-1", """{"items":[$row]}""")
            assertTrue(result is ExamFetch.TransportFailed, "unreadable row must be retryable: $row → $result")
        }
    }

    @Test
    fun unreadableRowMustNotSilentlyDropOneExamFromAnApparentlyCompleteList() {
        val result = JwxtExamPayloadParser.parse("2026-2027-1", """{"items":[{"kcmc":"高数"},{}]}""")
        assertTrue(result is ExamFetch.TransportFailed, "mixed response cannot claim a complete schedule: $result")
    }

    @Test
    @DisplayName("正常解析正方 items 数组并去掉校区冗余后缀")
    fun parseNormalPayload() {
        val raw = """
            {
              "items": [
                {
                  "kcmc": "高等数学",
                  "kssj": "2027-01-05(09:00-11:00)",
                  "cdmc": "BX-504",
                  "cdxqmc": "航空港校区",
                  "zwh": "05",
                  "ksfs": "笔试",
                  "ksmc": "2026-2027-1期末考试",
                  "kch": "MATH101",
                  "cxbj": "否",
                  "bz": "带计算器"
                }
              ]
            }
        """.trimIndent()

        val result = JwxtExamPayloadParser.parse("2026-2027-1", raw)
        assertTrue(result is ExamFetch.Ok)
        val item = (result as ExamFetch.Ok).items.single()
        assertEquals("高等数学", item.courseName)
        assertEquals("2026-2027-1", item.termId)
        assertEquals("2027-01-05(09:00-11:00)", item.timeText)
        assertEquals(LocalDateTime.of(2027, 1, 5, 9, 0), item.startAt)
        assertEquals(LocalDateTime.of(2027, 1, 5, 11, 0), item.endAt)
        assertEquals("BX-504", item.location)
        assertEquals("航空港", item.campus)
        assertEquals("05", item.seatNumber)
        assertEquals("笔试", item.examMode)
        assertEquals("2026-2027-1期末考试", item.examName)
        assertEquals("MATH101", item.courseCode)
        assertFalse(item.isRetake)
        assertEquals("带计算器", item.remark)
    }

    @Test
    @DisplayName("时间格式异常时保留原文且不崩溃")
    fun parseMalformedTimeKeepsRawText() {
        val raw = """{"items":[{"kcmc":"大学英语","kssj":"待定（第18周）","xqmc":"武侯校区"}]}"""
        val result = JwxtExamPayloadParser.parse("2026-2027-1", raw) as ExamFetch.Ok
        val item = result.items.single()
        assertEquals("待定（第18周）", item.timeText)
        assertNull(item.startAt)
        assertNull(item.endAt)
        assertEquals("武侯", item.campus)
    }

    @Test
    @DisplayName("缺失可选字段与重修标记解析")
    fun parseMissingFieldsAndRetake() {
        val raw = """
            {
              "items": [
                {"kcmc": "数据结构", "cxbj": "是"},
                {"kcmc": "操作系统", "cxbj": "1"}
              ]
            }
        """.trimIndent()
        val result = JwxtExamPayloadParser.parse("2026-2027-1", raw) as ExamFetch.Ok
        assertEquals(2, result.items.size)
        assertTrue(result.items[0].isRetake)
        assertEquals("", result.items[0].seatNumber)
        assertTrue(result.items[1].isRetake)
    }

    @Test
    @DisplayName("非法 JSON 返回 TransportFailed 而不是空数据")
    fun parseInvalidJsonReturnsTransportFailed() {
        val result = JwxtExamPayloadParser.parse("2026-2027-1", "{bad json")
        assertTrue(result is ExamFetch.TransportFailed)
    }

    @Test
    @DisplayName("缺少 items 字段返回 NoData")
    fun parseMissingItemsReturnsNoData() {
        val result = JwxtExamPayloadParser.parse("2026-2027-1", """{"other":[]}""")
        assertEquals(ExamFetch.NoData, result)
    }
}
