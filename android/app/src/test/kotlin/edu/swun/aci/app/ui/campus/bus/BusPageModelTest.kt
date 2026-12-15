package edu.swun.aci.app.ui.campus.bus

import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.bus.BusBoard
import edu.swun.aci.campus.bus.BusBoardProjector
import edu.swun.aci.campus.bus.BusDaySchedule
import edu.swun.aci.campus.bus.BusDayType
import edu.swun.aci.campus.bus.BusDirection
import edu.swun.aci.campus.bus.BusQuery
import edu.swun.aci.campus.bus.BusSchedule
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Duration
import java.time.LocalTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 页面层只做「board → 文案」的一次映射：所有下一班 / 剩余分钟 / 末班数字都来自 board，
 * 这里不重新推算，也不为任何一态编造下一班。
 */
class BusPageModelTest {

    @Test
    fun freshBoardMapsNextTimeAndCountdown() {
        val view = busPageView(Readout.Fresh(board(at(7, 7))))

        val content = view as BusPageView.Content
        assertNull(content.staleText)
        val hero = content.model.hero!!
        assertEquals("07:30", hero.nextTime)
        assertEquals("23 分钟后发车", hero.countdown)
        assertEquals("待发车", hero.stateLabel)
        assertEquals("下一班 · 航空港 → 武侯", hero.caption)
        assertEquals("共 3 班 · 工作日（周一至周五）", content.model.totalText)
        assertEquals(
            listOf(BusRowTone.NEXT, BusRowTone.UPCOMING, BusRowTone.UPCOMING),
            content.model.rows.map { it.tone },
        )
        assertEquals("还有 23 分钟", content.model.rows.first().middle)
        assertEquals("下一班", content.model.rows.first().status)
    }

    @Test
    fun departedRowsAreDepartedAndNextStaysNext() {
        val model = (busPageView(Readout.Fresh(board(at(8, 10))) ) as BusPageView.Content).model
        val rows = model.rows

        assertEquals(
            listOf(BusRowTone.DEPARTED, BusRowTone.DEPARTED, BusRowTone.NEXT),
            rows.map { it.tone },
        )
        assertEquals("已发车", rows.first().status)
        assertEquals("已经走了", rows.first().middle)
        assertEquals("22:30", model.hero?.nextTime)
    }

    @Test
    fun endedMapsTomorrowFirstWithDate() {
        val model = (busPageView(Readout.Fresh(board(at(23, 0)))) as BusPageView.Content).model

        assertNull("末班后不能还显示一个过去的下一班", model.hero?.nextTime)
        assertEquals("今日已收班", model.hero?.stateLabel)
        assertEquals("今日班次已结束", model.hero?.endedTitle)
        assertTrue(
            "明日首班必须带日期：${model.hero?.endedDetail}",
            model.hero?.endedDetail?.contains("12月8日") == true,
        )
        assertTrue(model.hero?.endedDetail?.contains("07:30") == true)
        assertEquals("12月8日", model.tomorrow?.date)
        assertEquals("07:30", model.tomorrow?.time)
    }

    @Test
    fun emptyScheduleMapsToEmptyCopy() {
        val empty = BusSchedule(days = emptyList())
        val board = BusBoardProjector.project(
            empty,
            BusDirection.AIRPORT_TO_WUHOU,
            BusDayType.WEEKDAY,
            LocalDateTime.of(LocalDate.of(2026, 12, 7), LocalTime.of(9, 0)),
        )
        val model = (busPageView(Readout.Fresh(board)) as BusPageView.Content).model

        assertNull(model.hero)
        assertTrue(model.rows.isEmpty())
        assertEquals("今日暂无校车班次", model.empty?.title)
        assertEquals("可切换工作日 / 双休日查看不同班次", model.empty?.detail)
    }

    @Test
    fun liveStateWording() {
        val model = (busPageView(Readout.Fresh(board(at(7, 20)))) as BusPageView.Content).model

        assertEquals("即将发车", model.hero?.stateLabel)
        assertEquals("10 分钟后发车", model.hero?.countdown)
    }

    @Test
    fun staleKeepsBoardAndAddsAge() {
        val content = busPageView(Readout.Stale(board(at(7, 7)), Duration.ofMinutes(45))) as BusPageView.Content

        assertEquals("数据较旧 · 45 分钟前", content.staleText)
        assertNotNull("Stale 仍然要能看到旧数据", content.model.hero?.nextTime)
    }

    @Test
    fun missingIsNoticeNotFabricatedBoard() {
        val view = busPageView(Readout.Missing(ReadoutReason.NO_DATA))

        assertTrue("Missing 不能映射成 content：$view", view is BusPageView.Notice)
        val notice = view as BusPageView.Notice
        assertEquals("还没同步到校车时刻", notice.title)
        assertEquals(BusNoticeAction.SYNC, notice.action)
    }

    @Test
    fun failedStatesHaveDistinctActions() {
        val session = busPageView(Readout.Failed(ReadoutReason.SESSION)) as BusPageView.Notice
        val transport = busPageView(Readout.Failed(ReadoutReason.TRANSPORT)) as BusPageView.Notice

        assertEquals(BusNoticeAction.VERIFY, session.action)
        assertEquals("需要重新验证校园账号", session.title)
        assertEquals(BusNoticeAction.RETRY, transport.action)
        assertEquals("校车时刻获取失败", transport.title)
        assertTrue("会话失败与传输失败不能共用一套文案", session.title != transport.title)
    }

    @Test
    fun staleCannotMasqueradeAsFresh() {
        val stale = busPageView(Readout.Stale(board(at(7, 7)), Duration.ofMinutes(45))) as BusPageView.Content
        val fresh = busPageView(Readout.Fresh(board(at(7, 7)))) as BusPageView.Content

        assertNotNull(stale.staleText)
        assertNull(fresh.staleText)
        assertTrue("Stale 与 Fresh 必须能区分", stale.staleText != fresh.staleText)
    }

    @Test
    fun travelLastAndWeekendNote() {
        val schedule = schedule(
            BusDayType.WEEKEND_HOLIDAY to listOf("08:00", "22:00"),
            travelMinutes = mapOf(BusDayType.WEEKEND_HOLIDAY to 28),
        )
        val board = BusBoardProjector.project(
            schedule,
            BusDirection.AIRPORT_TO_WUHOU,
            BusDayType.WEEKEND_HOLIDAY,
            LocalDateTime.of(LocalDate.of(2026, 12, 12), LocalTime.of(7, 0)),
        )
        val model = (busPageView(Readout.Fresh(board)) as BusPageView.Content).model

        assertEquals("约 28 分钟车程", model.hero?.travelText)
        assertEquals("末班 22:00", model.hero?.lastText)
        assertTrue("实际 ${model.note}", model.note?.contains("双休日 / 节假日") == true)
    }

    @Test
    fun loadBusReadoutMapsIoExceptionToTransport() = runBlocking {
        val result = loadBusReadout(
            loader = BusBoardLoader { throw IOException("network down") },
            query = BusQuery(BusDirection.AIRPORT_TO_WUHOU, BusDayType.WEEKDAY, LocalDateTime.of(2026, 12, 7, 8, 0)),
        )
        assertEquals(ReadoutReason.TRANSPORT, (result as Readout.Failed).reason)
    }

    @Test
    fun loadBusReadoutMapsNonIoExceptionToCorrupt() = runBlocking {
        val result = loadBusReadout(
            loader = BusBoardLoader { throw IllegalStateException("bad payload") },
            query = BusQuery(BusDirection.AIRPORT_TO_WUHOU, BusDayType.WEEKDAY, LocalDateTime.of(2026, 12, 7, 8, 0)),
        )
        assertEquals(ReadoutReason.CORRUPT, (result as Readout.Failed).reason)
    }

    @Test
    fun loadBusReadoutRethrowsCancellation() = runBlocking {
        var rethrown = false
        try {
            loadBusReadout(
                loader = BusBoardLoader { throw CancellationException("cancelled") },
                query = BusQuery(BusDirection.AIRPORT_TO_WUHOU, BusDayType.WEEKDAY, LocalDateTime.of(2026, 12, 7, 8, 0)),
            )
        } catch (_: CancellationException) {
            rethrown = true
        }
        assertTrue("CancellationException 必须继续抛出", rethrown)
    }

    private fun board(now: LocalTime): BusBoard = BusBoardProjector.project(
        schedule(BusDayType.WEEKDAY to listOf("07:30", "08:00", "22:30")),
        BusDirection.AIRPORT_TO_WUHOU,
        BusDayType.WEEKDAY,
        LocalDateTime.of(LocalDate.of(2026, 12, 7), now),
    )

    private fun schedule(
        vararg days: Pair<BusDayType, List<String>>,
        travelMinutes: Map<BusDayType, Int> = emptyMap(),
    ): BusSchedule = BusSchedule(
        days = days.flatMap { (dayType, times) ->
            val parsed = times.map { LocalTime.parse(it) }
            BusDirection.entries.map { BusDaySchedule(it, dayType, parsed) }
        },
        travelMinutes = travelMinutes,
    )

    private fun at(hour: Int, minute: Int): LocalTime = LocalTime.of(hour, minute)
}
