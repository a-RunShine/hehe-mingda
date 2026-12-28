package edu.swun.aci.seat

import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SeatPlannerTest {

    private val date = LocalDate.of(2026, 12, 29)
    private val room = SeatRooms.NAN_GUAN_2F_B
    private val period = StudyPeriod(8 * 60, 18 * 60) // 08:00–18:00

    private fun prefs(
        candidates: List<String>,
        studyPeriod: StudyPeriod? = period,
        enabled: Boolean = true,
    ) = SeatPreferences(
        enabled = enabled,
        room = room,
        candidateSeats = candidates,
        studyPeriod = studyPeriod,
    )

    private fun slots(fromMinute: Int, toMinute: Int): Set<Int> =
        (fromMinute / 30 until toMinute / 30).toSet()

    private fun available(seat: String, ranges: List<Pair<Int, Int>>): SeatAvailability =
        SeatAvailability(seat, ranges.flatMap { slots(it.first, it.second) }.toSet())

    private fun planned(outcome: SeatPlanOutcome): DayPlan {
        assertInstanceOf(SeatPlanOutcome.Planned::class.java, outcome)
        return (outcome as SeatPlanOutcome.Planned).plan
    }

    @Test
    fun `能覆盖整个学习时段的座位优先于偏好更靠前但只能部分覆盖的座位`() {
        val outcome = SeatPlanner.plan(
            date,
            prefs(listOf("001", "002")),
            listOf(
                available("001", listOf(8 * 60 to 12 * 60)),
                available("002", listOf(8 * 60 to 18 * 60)),
            ),
        )
        val plan = planned(outcome)
        assertEquals("002", plan.seat)
        assertEquals(2, plan.segments.size)
        assertEquals(8 * 60, plan.segments[0].startMinute)
        assertEquals(14 * 60, plan.segments[0].endMinute)
        assertEquals(14 * 60, plan.segments[1].startMinute)
        assertEquals(18 * 60, plan.segments[1].endMinute)
        assertTrue(plan.uncovered.isEmpty())
        assertTrue(plan.isBackToBack)
    }

    @Test
    fun `多个座位都能覆盖整个时段时按候选顺序选靠前的`() {
        val outcome = SeatPlanner.plan(
            date,
            prefs(listOf("010", "002", "001")),
            listOf(
                available("001", listOf(8 * 60 to 18 * 60)),
                available("002", listOf(8 * 60 to 18 * 60)),
                available("010", listOf(8 * 60 to 18 * 60)),
            ),
        )
        assertEquals("010", planned(outcome).seat)
    }

    @Test
    fun `无人覆盖整个时段时选连续可用最长者_并列按候选顺序`() {
        val longestLater = SeatPlanner.plan(
            date,
            prefs(listOf("001", "002")),
            listOf(
                available("001", listOf(8 * 60 to 12 * 60, 13 * 60 to 15 * 60)), // 最长 4h
                available("002", listOf(8 * 60 to 14 * 60)), // 最长 6h
            ),
        )
        assertEquals("002", planned(longestLater).seat)

        val tie = SeatPlanner.plan(
            date,
            prefs(listOf("001", "002")),
            listOf(
                available("001", listOf(8 * 60 to 11 * 60)),
                available("002", listOf(12 * 60 to 15 * 60)),
            ),
        )
        val tiePlan = planned(tie)
        assertEquals("001", tiePlan.seat)
        // 只订最长连续段，前后不可用部分记入未覆盖
        assertEquals(1, tiePlan.segments.size)
        assertEquals(8 * 60, tiePlan.segments[0].startMinute)
        assertEquals(11 * 60, tiePlan.segments[0].endMinute)
        assertEquals(
            listOf(
                UncoveredInterval(11 * 60, 18 * 60, UncoveredReason.NOT_AVAILABLE),
            ),
            tiePlan.uncovered,
        )
    }

    @Test
    fun `不换座也不拼接断层_只订最长连续段`() {
        val outcome = SeatPlanner.plan(
            date,
            prefs(listOf("001", "002")),
            listOf(
                available("001", listOf(8 * 60 to 10 * 60, 13 * 60 to 16 * 60)), // 最长 3h
                available("002", listOf(9 * 60 to 12 * 60)), // 最长 3h，但候选靠后
            ),
        )
        val plan = planned(outcome)
        assertEquals("001", plan.seat)
        assertEquals(1, plan.segments.size)
        assertEquals(13 * 60, plan.segments[0].startMinute)
        assertEquals(16 * 60, plan.segments[0].endMinute)
        assertTrue(plan.segments.all { it.seat == "001" })
        assertEquals(
            listOf(
                UncoveredInterval(8 * 60, 13 * 60, UncoveredReason.NOT_AVAILABLE),
                UncoveredInterval(16 * 60, 18 * 60, UncoveredReason.NOT_AVAILABLE),
            ),
            plan.uncovered,
        )
    }

    @Test
    fun `没有可用座位时明确返回不可用原因`() {
        val outcome = SeatPlanner.plan(
            date,
            prefs(listOf("001", "002")),
            listOf(
                available("001", emptyList()),
                available("002", listOf(6 * 60 to 8 * 60)), // 学习时段外
            ),
        )
        val noSeat = assertInstanceOf(SeatPlanOutcome.NoUsableSeat::class.java, outcome)
        assertEquals(NoSeatReason.NO_AVAILABILITY, noSeat.reason)
    }

    @Test
    fun `偏好无效时返回具体错误而不是空计划`() {
        val outcome = SeatPlanner.plan(date, prefs(emptyList()), emptyList())
        val invalid = assertInstanceOf(SeatPlanOutcome.Invalid::class.java, outcome)
        assertEquals(listOf(SeatPreferenceError.EMPTY_CANDIDATES), invalid.errors)

        val duplicate = SeatPlanner.plan(date, prefs(listOf("001", "001")), emptyList())
        val dupInvalid = assertInstanceOf(SeatPlanOutcome.Invalid::class.java, duplicate)
        assertTrue(dupInvalid.errors.contains(SeatPreferenceError.DUPLICATE_SEAT))

        val badSeat = SeatPlanner.plan(date, prefs(listOf("1")), emptyList())
        val badInvalid = assertInstanceOf(SeatPlanOutcome.Invalid::class.java, badSeat)
        assertTrue(badInvalid.errors.contains(SeatPreferenceError.INVALID_SEAT_NUMBER))
    }

    @Test
    fun `恰好6小时只切一段`() {
        val outcome = SeatPlanner.plan(
            date,
            prefs(listOf("001"), StudyPeriod(9 * 60, 15 * 60)),
            listOf(available("001", listOf(9 * 60 to 15 * 60))),
        )
        val plan = planned(outcome)
        assertEquals(1, plan.segments.size)
        assertEquals(360, plan.segments[0].durationMinutes)
        assertTrue(plan.uncovered.isEmpty())
    }

    @Test
    fun `跨6小时按30分钟对齐切成首尾相接的多段`() {
        val outcome = SeatPlanner.plan(
            date,
            prefs(listOf("001"), StudyPeriod(9 * 60, 22 * 60)),
            listOf(available("001", listOf(9 * 60 to 22 * 60))),
        )
        val plan = planned(outcome)
        assertEquals(3, plan.segments.size)
        assertEquals(listOf(9 * 60 to 15 * 60, 15 * 60 to 21 * 60, 21 * 60 to 22 * 60),
            plan.segments.map { it.startMinute to it.endMinute })
        assertEquals(listOf(360, 360, 60), plan.segments.map { it.durationMinutes })
        assertTrue(plan.segments.all { it.status == SegmentStatus.PLANNED })
        assertTrue(plan.segments.all { it.date == date && it.room == room && it.seat == "001" })
        assertTrue(plan.uncovered.isEmpty())
        assertTrue(plan.isBackToBack)
    }

    @Test
    fun `全天同座最多切成4段且刚好覆盖24小时`() {
        val fullDay = StudyPeriod(0, 24 * 60)
        val outcome = SeatPlanner.plan(
            date,
            prefs(listOf("001"), fullDay),
            listOf(available("001", listOf(0 to 24 * 60))),
        )
        val plan = planned(outcome)
        assertEquals(4, plan.segments.size)
        assertEquals(listOf(360, 360, 360, 360), plan.segments.map { it.durationMinutes })
        assertEquals(0, plan.segments.first().startMinute)
        assertEquals(24 * 60, plan.segments.last().endMinute)
        assertTrue(plan.uncovered.isEmpty())
        assertTrue(plan.isBackToBack)
    }

    @Test
    fun `超过段数上限时只保留前几段_其余标为超过上限`() {
        // 单日 24 小时在 6 小时上限下最多 4 段；这里用更小的 maxSegments 验证截断逻辑本身。
        val split = SeatPlanner.splitIntoReservations(
            date = date,
            room = room,
            seat = "001",
            runStartMinute = 8 * 60,
            runEndMinute = 22 * 60,
            maxSegments = 2,
        )
        assertEquals(2, split.segments.size)
        assertEquals(20 * 60, split.truncatedAtMinute)
        assertEquals(listOf(8 * 60 to 14 * 60, 14 * 60 to 20 * 60),
            split.segments.map { it.startMinute to it.endMinute })

        val uncovered = SeatPlanner.uncoveredWithin(
            period = StudyPeriod(8 * 60, 22 * 60),
            segments = split.segments,
            chosenRun = 8 * 60 to 22 * 60,
        )
        assertEquals(
            listOf(UncoveredInterval(20 * 60, 22 * 60, UncoveredReason.OVER_SEGMENT_LIMIT)),
            uncovered,
        )
    }

    @Test
    fun `超过4段时第5段及之后记入未覆盖`() {
        // 构造 30 小时？单日不允许；这里用 24 小时 + maxSegments=3 验证「前 3 段保留、尾部未覆盖」。
        val split = SeatPlanner.splitIntoReservations(
            date = date,
            room = room,
            seat = "001",
            runStartMinute = 0,
            runEndMinute = 24 * 60,
            maxSegments = 3,
        )
        val uncovered = SeatPlanner.uncoveredWithin(
            period = StudyPeriod(0, 24 * 60),
            segments = split.segments,
            chosenRun = 0 to 24 * 60,
        )
        assertEquals(3, split.segments.size)
        assertEquals(
            listOf(UncoveredInterval(18 * 60, 24 * 60, UncoveredReason.OVER_SEGMENT_LIMIT)),
            uncovered,
        )
    }

    @Test
    fun `学习时段未对齐或空时段返回明确错误`() {
        val invalidPeriod = SeatPreferences(
            room = room,
            candidateSeats = listOf("001"),
            studyPeriod = null,
        )
        val outcome = SeatPlanner.plan(date, invalidPeriod, emptyList())
        val invalid = assertInstanceOf(SeatPlanOutcome.Invalid::class.java, outcome)
        assertEquals(listOf(SeatPreferenceError.NO_STUDY_PERIOD), invalid.errors)
    }

    @Test
    fun `开关关闭时仍能计算预览方案`() {
        val outcome = SeatPlanner.plan(
            date,
            prefs(listOf("001"), enabled = false),
            listOf(available("001", listOf(8 * 60 to 18 * 60))),
        )
        val plan = planned(outcome)
        assertEquals("001", plan.seat)
        assertEquals(2, plan.segments.size)
    }

    @Test
    fun `可用性缺少候选座位时按不可用处理`() {
        val outcome = SeatPlanner.plan(date, prefs(listOf("001")), emptyList())
        assertInstanceOf(SeatPlanOutcome.NoUsableSeat::class.java, outcome)
    }

    @Test
    fun `候选顺序与可用性输入顺序无关`() {
        val outcome = SeatPlanner.plan(
            date,
            prefs(listOf("002", "001")),
            listOf(
                available("001", listOf(8 * 60 to 18 * 60)),
                available("002", listOf(8 * 60 to 18 * 60)),
            ),
        )
        assertEquals("002", planned(outcome).seat)
    }

    @Test
    fun `部分覆盖时未覆盖区间与预约段首尾衔接且无重叠`() {
        val outcome = SeatPlanner.plan(
            date,
            prefs(listOf("001")),
            listOf(available("001", listOf(10 * 60 to 16 * 60))),
        )
        val plan = planned(outcome)
        assertEquals(1, plan.segments.size)
        assertEquals(10 * 60, plan.segments[0].startMinute)
        assertEquals(16 * 60, plan.segments[0].endMinute)
        assertEquals(
            listOf(
                UncoveredInterval(8 * 60, 10 * 60, UncoveredReason.NOT_AVAILABLE),
                UncoveredInterval(16 * 60, 18 * 60, UncoveredReason.NOT_AVAILABLE),
            ),
            plan.uncovered,
        )
        assertEquals(plan.studyPeriod.durationMinutes, plan.totalReservedMinutes + plan.totalUncoveredMinutes)
        assertFalse(plan.coveredWholePeriod)
    }
}
