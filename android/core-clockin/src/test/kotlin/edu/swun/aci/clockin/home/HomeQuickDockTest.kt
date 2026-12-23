package edu.swun.aci.clockin.home

import edu.swun.aci.campus.bus.BusDaySchedule
import edu.swun.aci.campus.bus.BusDayType
import edu.swun.aci.campus.bus.BusDirection
import edu.swun.aci.campus.bus.BusSchedule
import edu.swun.aci.campus.bus.BusBoardProjector
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** 首页五图标坞的纯契约（#356）：顺序固定、副文案来自只读事实、不编造实时数字。 */
class HomeQuickDockTest {

    private val banner = ClassroomDutyFacts(
        enabled = true,
        status = ClassroomStatus.WAITING,
        coursesKnown = true,
    )
    private val clock = ClockInFacts(enabled = true, status = ClockInStatus.READY)

    private val schedule = BusSchedule(
        days = listOf(
            BusDaySchedule(
                BusDirection.AIRPORT_TO_WUHOU,
                BusDayType.WEEKDAY,
                listOf(LocalTime.of(7, 30), LocalTime.of(9, 0), LocalTime.of(12, 0)),
            ),
        ),
    )

    private fun busAt(hour: Int, minute: Int) = BusBoardProjector.project(
        schedule = schedule,
        direction = BusDirection.AIRPORT_TO_WUHOU,
        dayType = BusDayType.WEEKDAY,
        now = LocalDateTime.of(2026, 12, 8, hour, minute),
    )

    @Test
    @DisplayName("固定六项、顺序固定（对称 2×3）")
    fun 六项顺序() {
        val items = HomeQuickDock.project(HomeDockFacts())
        assertEquals(
            listOf(
                DockId.BUS,
                DockId.ROOMS,
                DockId.SCORES,
                DockId.CALENDAR,
                DockId.CARD,
                DockId.EXAMS,
            ),
            items.map { it.id },
        )
    }

    @Test
    @DisplayName("校车副文案来自 board：下一班剩余分钟")
    fun 校车下一班() {
        val item = HomeQuickDock.project(HomeDockFacts(bus = busAt(8, 50)))
            .first { it.id == DockId.BUS }
        assertEquals("10 分钟后", item.subtitle)
    }

    @Test
    @DisplayName("深夜收班时校车写明日首班")
    fun 校车深夜() {
        val item = HomeQuickDock.project(HomeDockFacts(bus = busAt(23, 0)))
            .first { it.id == DockId.BUS }
        assertEquals("明日07:30", item.subtitle)
    }

    @Test
    @DisplayName("校车没有数据时不编造班次")
    fun 校车无数据() {
        val item = HomeQuickDock.project(HomeDockFacts(bus = null))
            .first { it.id == DockId.BUS }
        assertEquals("看时刻", item.subtitle)
    }

    @Test
    @DisplayName("校历副文案来自统一周次")
    fun 校历周次() {
        val item = HomeQuickDock.project(HomeDockFacts(calendarWeek = 15))
            .first { it.id == DockId.CALENDAR }
        assertEquals("第15周", item.subtitle)
    }

    @Test
    @DisplayName("空教室与成绩没有假实时数字")
    fun 空教室成绩无数字() {
        val items = HomeQuickDock.project(HomeDockFacts(calendarWeek = 15))
        val rooms = items.first { it.id == DockId.ROOMS }
        val scores = items.first { it.id == DockId.SCORES }
        listOf(rooms, scores).forEach { item ->
            assertFalse(item.subtitle.any { it.isDigit() }, "${item.id} 的副文案不该有数字：${item.subtitle}")
        }
    }

    @Test
    @DisplayName("一卡通入口可点且不发请求（取数在二级页）")
    fun 一卡通入口可点() {
        val item = HomeQuickDock.project(HomeDockFacts()).first { it.id == DockId.CARD }
        assertEquals("查余额", item.subtitle)
        assertTrue(item.enabled)
        assertFalse(item.fetches)
    }

    @Test
    @DisplayName("六个入口都可点且不发请求（取数在二级页）")
    fun 六项可点() {
        HomeQuickDock.project(HomeDockFacts()).forEach {
            assertTrue(it.enabled, "${it.id} 应该可点")
            assertFalse(it.fetches, "${it.id} 首页点击不该发请求")
        }
    }
}
