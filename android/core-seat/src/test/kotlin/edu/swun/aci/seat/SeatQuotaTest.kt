package edu.swun.aci.seat

import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class SeatQuotaTest {
    private val date = LocalDate.of(2026, 12, 29)
    private val room = SeatRooms.NAN_GUAN_2F_B
    private fun row(id: String?, status: Int, roomId: Int = room.id, date: LocalDate = this.date) =
        SeatReservationRecord(id, "001", 480, 840, date, status, roomId)
    private fun local(id: String?, roomId: Int = room.id) =
        ReservationSegment(date, SeatRoom(roomId, "test"), "001", 480, 840, status = SegmentStatus.RESERVED, reserveId = id)

    @Test
    fun `仅有效订单计数且本地服务端同ID不重复_已完成与取消不占额度`() {
        val records = listOf(
            row("A", SeatReservationRecord.STATUS_PENDING),
            row("A", SeatReservationRecord.STATUS_PENDING),
            row("B", SeatReservationRecord.STATUS_CANCELLED),
            row("C", SeatReservationRecord.STATUS_FINISHED),
            row("D", SeatReservationRecord.STATUS_TEMP_LEAVE),
            row("E", SeatReservationRecord.STATUS_IN_USE, date = date.plusDays(1)),
        )
        val result = SeatQuota.from(date, SeatReservationsResult.Success(date, records), listOf(local("A"), local("B"), local("L")))
        assertEquals(SeatQuota.Known(3), result)
    }

    @Test
    fun `ID缺失才使用完整复合身份_不同区同号不合并_不同服务器ID不合并`() {
        val records = listOf(
            row(null, SeatReservationRecord.STATUS_PENDING),
            row("A", SeatReservationRecord.STATUS_PENDING),
            row("B", SeatReservationRecord.STATUS_PENDING),
        )
        val result = SeatQuota.from(date, SeatReservationsResult.Success(date, records), listOf(local(null, 9988)))
        assertEquals(SeatQuota.Known(3), result)
    }

    @Test
    fun `无ID本地成功段不因相同时间旧取消单释放额度`() {
        val rows = listOf(row("OLD", SeatReservationRecord.STATUS_CANCELLED))
        assertEquals(SeatQuota.Known(1), SeatQuota.from(date, SeatReservationsResult.Success(date, rows), listOf(local(null))))
    }

    @Test
    fun `查询页满100条或坏条目时不能当完整空列表`() = runTest {
        val elements = listOf("null", (1..100).joinToString(",") {
            """{"id":"R$it","day":"2026-12-29","seatNum":"001","startTime":"08:00","endTime":"09:00","status":7}"""
        })
        for (body in elements) {
            val adapter = ChaoxingSeatReadAdapter(
                cookieHeader = { "UID=fixture" },
                httpGet = { _, _ -> SeatHttpResponse(200, """{"success":true,"data":{"reserveList":[$body]}}""") },
            )
            val list = assertInstanceOf(SeatReservationsResult.Success::class.java, adapter.reservationsForQuota(date))
            assertFalse(list.completePage)
            assertInstanceOf(SeatQuota.Unknown::class.java, SeatQuota.from(date, list, emptyList()))
        }
    }
}
