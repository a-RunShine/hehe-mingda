package edu.swun.aci.seat

import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SeatRoomRulesTest {
    private val date = LocalDate.of(2026, 12, 29)
    private val clockDay = date.minusDays(1)
    private fun templateMinute(minute: Int) =
        clockDay.atStartOfDay(SeatRules.SHANGHAI_ZONE).plusMinutes(minute.toLong()).toInstant().toEpochMilli()
    private fun roomBody(
        pause: String = "[]",
        timeType: Int = 0,
        timeUnit: Int = 30,
        isOpen: Int = 0,
        extra: String = "",
    ) = """
        {"success":true,"data":{
          "seatRoom":{"id":9988,"capacity":312,"isOpen":$isOpen,"day":"$date",
             "startTime":${templateMinute(480)},"endTime":${templateMinute(1320)},
             "seatPauseDate":{"dateJson":"[]"},"seatSpecialTime":{"metadata":true}},
          "seatConfig":{"timeType":$timeType,"timeUnit":$timeUnit,"reserveDuration":6},
          "seatAttributes":[],"seatIntervalMap":{},"groupedReservesMap":{}$extra,
          "commonPauseTimes":$pause
        }}
    """.trimIndent()

    @Test
    fun `普通半小时模式的暂停日期元数据非空但当天无暂停时可以查座`() {
        val known = assertInstanceOf(
            SeatJsonParser.RoomInfoParse.Ok::class.java,
            SeatJsonParser.parseRoomInfo(roomBody(), 9988, date),
        ).availability
        assertEquals(480, known.openMinute)
        assertEquals(1320, known.closeMinute)
        assertTrue(known.isFree("001", 480, 510))
        assertFalse(known.isFree("001", 1320, 1350))
    }

    @Test
    fun `普通模式公共暂停精确阻塞全区且不拼接可用段`() {
        val room = assertInstanceOf(SeatJsonParser.RoomInfoParse.Ok::class.java,
            SeatJsonParser.parseRoomInfo(roomBody(pause = "[[${templateMinute(600)},${templateMinute(660)}]]"), 9988, date),
        ).availability
        assertEquals(listOf(MinuteRange(600, 660)), room.roomUnavailable)
        assertTrue(room.isFree("001", 570, 600))
        assertFalse(room.isFree("001", 600, 630))
        assertFalse(room.isFree("128", 630, 660))
        assertTrue(room.isFree("128", 660, 690))
        assertFalse(room.isFreeInAnySeat(600, 630))
        val result = SeatFiveAreaPlanner.planToday(
            TodayQueryRequest(date = date, startMinute = 480, endMinute = 960, areaIds = listOf(room.areaId)),
            listOf(room),
        )
        assertTrue(result.full.isEmpty())
        assertEquals(600, result.partial.first().endMinute)
    }

    @Test
    fun `普通模式短整数时间模板遵循官方moment当地钟点而非默认时间`() {
        val short = roomBody().replace(templateMinute(480).toString(), "10800000")
            .replace(templateMinute(1320).toString(), "50400000")
        val room = assertInstanceOf(SeatJsonParser.RoomInfoParse.Ok::class.java,
            SeatJsonParser.parseRoomInfo(short, 9988, date),
        ).availability
        assertEquals(660, room.openMinute)
        assertEquals(1320, room.closeMinute)
        assertFalse(room.isFree("001", 630, 660))
        assertTrue(room.isFree("001", 660, 690))
    }

    @Test
    fun `暂停列表丢失或格式异常以及不支持模式仍明确未知`() {
        val bad = listOf(
            roomBody().replace(Regex(""",\s*"commonPauseTimes":\[\]"""), ""),
            roomBody(pause = "{}"),
            roomBody(pause = "[[123]]"),
            roomBody(pause = "[[\"bad\",\"bad\"]]"),
            roomBody(pause = "[[${templateMinute(630)},${templateMinute(600)}]]"),
            roomBody(timeType = 1),
            roomBody(timeUnit = 15),
            roomBody().replace(templateMinute(1320).toString(), templateMinute(420).toString()),
        )
        for (body in bad) {
            assertInstanceOf(SeatJsonParser.RoomInfoParse.Unknown::class.java,
                SeatJsonParser.parseRoomInfo(body, 9988, date))
        }
    }

    @Test
    fun `官方关闭状态仍然禁止所有时段`() {
        val room = assertInstanceOf(SeatJsonParser.RoomInfoParse.Ok::class.java,
            SeatJsonParser.parseRoomInfo(roomBody(isOpen = 1), 9988, date),
        ).availability
        assertTrue(room.closed)
        assertFalse(room.isFree("001", 480, 510))
    }
}
