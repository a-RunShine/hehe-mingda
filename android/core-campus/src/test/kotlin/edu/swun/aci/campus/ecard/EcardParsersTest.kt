package edu.swun.aci.campus.ecard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EcardParsersTest {

    @Test
    fun `menu parser extracts balance and bill entries and ignores extra fields`() {
        val raw = """
            {
              "code": 0,
              "list": [
                {"id": "1", "name": "余额信息", "seq": 1, "icon": "a.png", "url": "https://ykth5.swun.edu.cn/menu/menu.do?menu=data"},
                {"id": "2", "name": "账单查询", "seq": 2, "icon": "b.png", "url": "https://ykth5.swun.edu.cn/menu/menu.do?menu=bill"},
                {"id": "3", "name": "无链接项", "seq": 3, "url": "  "}
              ]
            }
        """.trimIndent()

        val entries = EcardMenuParser.parse(raw)
        assertEquals(2, entries.size)
        assertEquals("https://ykth5.swun.edu.cn/menu/menu.do?menu=data", EcardMenuParser.findBalanceEntry(entries)?.url)
        assertEquals("https://ykth5.swun.edu.cn/menu/menu.do?menu=bill", EcardMenuParser.findBillEntry(entries)?.url)
    }

    @Test
    fun `menu parser returns empty list on malformed json`() {
        assertTrue(EcardMenuParser.parse("not-json").isEmpty())
        assertTrue(EcardMenuParser.parse("{}").isEmpty())
    }

    @Test
    fun `balance html parser reads balance and status and ignores pii fields`() {
        val html = """
            <form id="dataForm">
              <div class="list-item">
                <p>用户编号：<input class="input-border-none" value="0000000000" type="text" readonly="readonly"></p>
                <p>用户姓名：<input class="input-border-none" value="演示同学" type="text" readonly="readonly"></p>
                <p>所属部门：<input class="input-border-none" value="演示学院" type="text" readonly="readonly"></p>
                <p>用户性别：<input class="input-border-none" value="保密" type="text" readonly="readonly"></p>
                <p>帐户状态：<input class="input-border-none" value="正常" type="text" readonly="readonly"></p>
                <p>账户余额：<input class="input-border-none" value="12.34元" type="text" readonly="readonly"></p>
              </div>
            </form>
        """.trimIndent()

        val summary = EcardBalanceHtmlParser.parse(html, fetchedAtMillis = 123456L)
        assertNotNull(summary)
        assertEquals(1234L, summary?.balanceFen)
        assertEquals("正常", summary?.statusText)
        assertEquals(123456L, summary?.fetchedAtMillis)
    }

    @Test
    fun `balance html parser supports negative zero integer and variant spelling`() {
        val negative = EcardBalanceHtmlParser.parse(
            """<p>帐户余额：<input value="-3.5元" readonly></p>""",
            1L,
        )
        assertEquals(-350L, negative?.balanceFen)
        assertNull(negative?.statusText)

        val zero = EcardBalanceHtmlParser.parse(
            """<p>账户余额：<input value="0元" readonly></p>""",
            2L,
        )
        assertEquals(0L, zero?.balanceFen)

        val integer = EcardBalanceHtmlParser.parse(
            """<p>账户余额：<input value="100元" readonly></p>""",
            3L,
        )
        assertEquals(10000L, integer?.balanceFen)
    }

    @Test
    fun `balance html parser returns null on missing or invalid balance`() {
        assertNull(EcardBalanceHtmlParser.parse("", 1L))
        assertNull(EcardBalanceHtmlParser.parse("<p>无余额字段</p>", 1L))
        assertNull(EcardBalanceHtmlParser.parse("""<p>账户余额：<input value="abc元"></p>""", 1L))
    }

    @Test
    fun `bill parser maps transactions and uses BigDecimal precision`() {
        val raw = """
            {
              "bill": [
                {
                  "area": "演示食堂",
                  "clientNo": "101",
                  "consumeAmount": "19.99",
                  "consumeTime": "2026-12-20 12:15:00",
                  "generalOperateTypeName": "消费",
                  "tradeBranchName": "演示窗口",
                  "extraField": "ignored"
                }
              ]
            }
        """.trimIndent()

        val result = EcardBillParser.parse(raw)
        assertTrue(result.isSuccess)
        val items = result.getOrThrow()
        assertEquals(1, items.size)
        assertEquals("演示食堂", items[0].area)
        assertEquals("101", items[0].clientNo)
        assertEquals(1999L, items[0].consumeAmountFen)
        assertEquals("2026-12-20 12:15:00", items[0].consumeTime)
        assertEquals("消费", items[0].operateTypeName)
        assertEquals("演示窗口", items[0].tradeBranchName)
    }

    @Test
    fun `bill parser rejects malformed rows rather than reporting false empty or partial success`() {
        assertTrue(EcardBillParser.parse("""{"bill":[null]}""").isFailure)
        assertTrue(EcardBillParser.parse("""{"bill":[{}]}""").isFailure)
        assertTrue(EcardBillParser.parse("""{"bill":[{"consumeAmount":"bad"}]}""").isFailure)
        assertTrue(EcardBillParser.parse("""{"bill":[{"consumeAmount":"12.34"},{"consumeAmount":"bad"}]}""").isFailure)
    }

    @Test
    fun `bill parser handles empty bill list and malformed json`() {
        val empty = EcardBillParser.parse("""{"bill": []}""")
        assertTrue(empty.isSuccess)
        assertTrue(empty.getOrThrow().isEmpty())

        assertTrue(EcardBillParser.parse("").isFailure)
        assertTrue(EcardBillParser.parse("invalid").isFailure)
        assertTrue(EcardBillParser.parse("""{"other": []}""").isFailure)
    }
}
