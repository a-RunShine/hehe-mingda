package edu.swun.aci.clockin

import java.time.LocalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** 时段 / 状态回包解析的纯 JVM 契约。 */
class ClockInPayloadParserTest {

    private val window = ClockInWindow(LocalTime.of(21, 30), LocalTime.of(23, 25))

    @Test
    @DisplayName("标准字段：data 里的 startTime / endTime 解析为当天时段")
    fun 标准字段() {
        val raw = """
            {"code":0,"msg":"success","data":{"startTime":"21:30","endTime":"23:25"}}
        """.trimIndent()
        assertEquals(
            ClockInPayloadParser.WindowParseResult.Published(window),
            ClockInPayloadParser.parseWindow(raw),
        )
    }

    @Test
    @DisplayName("嵌套与多时间字段：按 start/end 键提取，不拿其它时间当起止")
    fun 嵌套与多时间字段() {
        val raw = """
            {"code":0,"data":{"serverTime":"08:00:00","list":[{"beginTime":"21:30:00","finishTime":"23:25:00"}]}}
        """.trimIndent()
        assertEquals(
            ClockInPayloadParser.WindowParseResult.Published(window),
            ClockInPayloadParser.parseWindow(raw),
        )
    }

    @Test
    @DisplayName("字段名未知：回包里所有时间的早晚两个作为起止")
    fun 字段名未知兜底() {
        val raw = """
            {"code":0,"data":{"t1":"21:30","t2":"23:25","t3":"22:00"}}
        """.trimIndent()
        assertEquals(
            ClockInPayloadParser.WindowParseResult.Published(window),
            ClockInPayloadParser.parseWindow(raw),
        )
    }

    @Test
    @DisplayName("服务端明确返回空 data：Absent（今天没有时段）")
    fun 明确空数据() {
        for (raw in listOf(
            """{"code":0,"data":null}""",
            """{"code":0,"data":{}}""",
            """{"code":0,"data":[]}""",
            """{"code":0,"data":""}""",
        )) {
            assertEquals(
                ClockInPayloadParser.WindowParseResult.Absent,
                ClockInPayloadParser.parseWindow(raw),
                "空数据应判 Absent：$raw",
            )
        }
    }

    @Test
    @DisplayName("code == 0 但回包非空且无法解析起止：ParseFailed，绝不按 Absent 停止轮询")
    fun 非空未知格式解析失败() {
        for (raw in listOf(
            """{"code":0,"data":{"nextOpen":"待公布"}}""",
            """{"code":0,"data":{"clockRange":"21:30"}}""",
            """{"code":0,"data":{"token":"abc"}}""",
            """{"code":0,"data":"not-json-shape"}""",
        )) {
            val result = ClockInPayloadParser.parseWindow(raw)
            assertTrue(
                result is ClockInPayloadParser.WindowParseResult.ParseFailed,
                "非空但解析不到起止应判 ParseFailed，实际 $result：$raw",
            )
        }
    }

    @Test
    @DisplayName("非法 JSON 也归 ParseFailed，不抛异常")
    fun 非法JSON() {
        val result = ClockInPayloadParser.parseWindow("not-json")
        assertTrue(result is ClockInPayloadParser.WindowParseResult.ParseFailed)
    }

    @Test
    @DisplayName("网关契约：Published 给时段，空数据给 null，解析失败抛 ClockInWindowUnavailable")
    fun 网关契约() {
        with(ClockInPayloadParser) {
            assertEquals(
                window,
                parseWindow("""{"code":0,"data":{"startTime":"21:30","endTime":"23:25"}}""")
                    .toGatewayOutcome(),
            )
            assertNull(
                parseWindow("""{"code":0,"data":null}""").toGatewayOutcome(),
            )
            try {
                parseWindow("""{"code":0,"data":{"nextOpen":"待公布"}}""").toGatewayOutcome()
                org.junit.jupiter.api.Assertions.fail("解析失败必须抛出可重试的异常，不能返回 null")
            } catch (expected: ClockInWindowUnavailable) {
                assertTrue(expected.message.orEmpty().contains("无法识别"))
            }
        }
    }

    @Test
    @DisplayName("状态字段：isNeedClock / isClock 与下划线、字符串、数字变体")
    fun 状态解析() {
        assertEquals(
            ClockInStatusFacts(isNeedClock = true, isClock = false),
            ClockInPayloadParser.parseStatus("""{"code":0,"data":{"isNeedClock":true,"isClock":false}}"""),
        )
        assertEquals(
            ClockInStatusFacts(isNeedClock = false, isClock = true),
            ClockInPayloadParser.parseStatus("""{"json":{"need_clock":"0","clocked":"1"}}"""),
        )
        assertEquals(
            ClockInStatusFacts(isNeedClock = true, isClock = true),
            ClockInPayloadParser.parseStatus("""{"data":{"isneedclock":1,"isclock":1}}"""),
        )
    }

    @Test
    @DisplayName("状态字段缺失：返回 null，不猜默认值")
    fun 状态字段缺失() {
        assertNull(ClockInPayloadParser.parseStatus("""{"code":0,"data":{"isClock":true}}"""))
        assertNull(ClockInPayloadParser.parseStatus("""{"code":0,"data":{}}"""))
        assertNull(ClockInPayloadParser.parseStatus("not-json"))
    }
}
