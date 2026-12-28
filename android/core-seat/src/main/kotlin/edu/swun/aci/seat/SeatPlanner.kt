package edu.swun.aci.seat

import java.time.LocalDate

/**
 * 选座与分段的唯一纯函数实现（Issue #107 阶段 1）。
 *
 * 规则（与规格逐条对应）：
 * 1. 在候选座位中，优先选能覆盖**整个学习时段**且候选顺序靠前的座位；
 * 2. 否则选学习时段内**连续可用时长最长**的座位（并列按候选顺序）；
 * 3. 只订该座位最长的那一段连续时间，不换座、不拼接有断层的同一座位；
 * 4. 把连续段按时间顺序切成首尾相接、每段 ≤ 6 小时、30 分钟对齐的预约段；
 * 5. 总段数超过 4 时只保留前 4 段，其余记入未覆盖；学习时段里没被选中的部分也记入未覆盖。
 *
 * 不依赖网络、Android 或系统时钟：日期、偏好与可用性全部由调用方传入。
 */
object SeatPlanner {

    /**
     * 根据偏好与每个候选座位在 30 分钟格上的可用性计算当日计划。
     *
     * 偏好里的 `enabled` 不参与计算：预览在开关关闭时也要能看方案。
     */
    fun plan(
        date: LocalDate,
        preferences: SeatPreferences,
        availability: List<SeatAvailability>,
    ): SeatPlanOutcome {
        val errors = SeatPreferencesValidator.validate(preferences, requireCandidates = true)
        if (errors.isNotEmpty()) return SeatPlanOutcome.Invalid(date, errors)

        val period = preferences.studyPeriod ?: return SeatPlanOutcome.Invalid(
            date,
            listOf(SeatPreferenceError.NO_STUDY_PERIOD),
        )
        val candidates = preferences.candidateSeats
        val bySeat = availabilityMap(availability)

        val runs = candidates.mapIndexedNotNull { index, seat ->
            longestRun(seat, index, period, bySeat[seat] ?: emptySet())
        }
        if (runs.isEmpty()) {
            return SeatPlanOutcome.NoUsableSeat(date, preferences.room, period, NoSeatReason.NO_AVAILABILITY)
        }

        val periodSlots = period.endSlotExclusive - period.startSlot
        val fullCover = runs.firstOrNull { it.slotCount == periodSlots }
        val chosen = fullCover ?: runs.sortedWith(
            compareByDescending<CandidateRun> { it.slotCount }
                .thenBy { it.candidateIndex }
                .thenBy { it.startSlot },
        ).first()

        val runStartMinute = SeatRules.slotStartMinute(chosen.startSlot)
        val runEndMinute = SeatRules.slotStartMinute(chosen.endSlotExclusive)

        val split = splitIntoReservations(
            date = date,
            room = preferences.room,
            seat = chosen.seat,
            runStartMinute = runStartMinute,
            runEndMinute = runEndMinute,
        )
        val uncovered = uncoveredWithin(
            period = period,
            segments = split.segments,
            chosenRun = runStartMinute to runEndMinute,
        )
        return SeatPlanOutcome.Planned(
            DayPlan(
                date = date,
                room = preferences.room,
                seat = chosen.seat,
                studyPeriod = period,
                segments = split.segments,
                uncovered = uncovered,
            ),
        )
    }

    /** 一段连续可用时间的切分结果：保留的段与因超过 4 段上限被截掉的起点（没有则为 null）。 */
    data class SplitResult(
        val segments: List<ReservationSegment>,
        val truncatedAtMinute: Int?,
    )

    /**
     * 把 [runStartMinute], [runEndMinute] 的连续段按时间顺序切成首尾相接、
     * 每段 ≤ 6 小时、30 分钟对齐的预约段；最多 [maxSegments] 段。
     */
    internal fun splitIntoReservations(
        date: LocalDate,
        room: SeatRoom,
        seat: String,
        runStartMinute: Int,
        runEndMinute: Int,
        maxSegments: Int = SeatRules.MAX_SIMULTANEOUS_RESERVATIONS,
    ): SplitResult {
        require(runStartMinute in 0..SeatRules.MINUTES_PER_DAY) { "连续段起点越界" }
        require(runEndMinute in 0..SeatRules.MINUTES_PER_DAY) { "连续段终点越界" }
        require(SeatRules.isSlotAligned(runStartMinute) && SeatRules.isSlotAligned(runEndMinute)) {
            "连续段必须 30 分钟对齐"
        }
        require(runStartMinute <= runEndMinute) { "连续段终点不能早于起点" }
        val segments = mutableListOf<ReservationSegment>()
        var cursor = runStartMinute
        while (cursor < runEndMinute && segments.size < maxSegments) {
            val end = minOf(cursor + SeatRules.MAX_RESERVATION_MINUTES, runEndMinute)
            segments += ReservationSegment(
                date = date,
                room = room,
                seat = seat,
                startMinute = cursor,
                endMinute = end,
                status = SegmentStatus.PLANNED,
            )
            cursor = end
        }
        val truncatedAt = if (cursor < runEndMinute) cursor else null
        return SplitResult(segments = segments, truncatedAtMinute = truncatedAt)
    }

    /**
     * 学习时段内未被 [segments] 覆盖的部分。
     *
     * 落在已选连续段内、但被 4 段上限截掉的部分标为 [UncoveredReason.OVER_SEGMENT_LIMIT]；
     * 其余（学习时段里本来就没选中的前后段）标为 [UncoveredReason.NOT_AVAILABLE]。
     */
    internal fun uncoveredWithin(
        period: StudyPeriod,
        segments: List<ReservationSegment>,
        chosenRun: Pair<Int, Int>? = null,
    ): List<UncoveredInterval> {
        val result = mutableListOf<UncoveredInterval>()
        var openStart: Int? = null
        var openReason: UncoveredReason? = null

        fun flush(endMinute: Int) {
            val start = openStart
            val reason = openReason
            if (start != null && reason != null && start < endMinute) {
                result += UncoveredInterval(start, endMinute, reason)
            }
            openStart = null
            openReason = null
        }

        for (slot in period.startSlot until period.endSlotExclusive) {
            val slotStart = slot * SeatRules.SLOT_MINUTES
            val slotEnd = slotStart + SeatRules.SLOT_MINUTES
            val covered = segments.any { it.startMinute <= slotStart && it.endMinute >= slotEnd }
            if (covered) {
                flush(slotStart)
                continue
            }
            val reason = if (chosenRun != null && slotStart >= chosenRun.first && slotEnd <= chosenRun.second) {
                UncoveredReason.OVER_SEGMENT_LIMIT
            } else {
                UncoveredReason.NOT_AVAILABLE
            }
            if (openReason == reason) continue
            flush(slotStart)
            openStart = slotStart
            openReason = reason
        }
        flush(period.endMinute)
        return result
    }

    private data class CandidateRun(
        val seat: String,
        val candidateIndex: Int,
        val startSlot: Int,
        val endSlotExclusive: Int,
    ) {
        val slotCount: Int get() = endSlotExclusive - startSlot
    }

    private fun availabilityMap(list: List<SeatAvailability>): Map<String, Set<Int>> {
        val map = linkedMapOf<String, MutableSet<Int>>()
        for (item in list) {
            map.getOrPut(item.seat) { mutableSetOf() }.addAll(item.availableSlotIndices)
        }
        return map
    }

    /** 一个候选座位在学习时段内最长的一段连续可用格；并列取最早开始的一段。 */
    private fun longestRun(
        seat: String,
        candidateIndex: Int,
        period: StudyPeriod,
        availableSlots: Set<Int>,
    ): CandidateRun? {
        var best: CandidateRun? = null
        var runStart: Int? = null
        for (slot in period.startSlot..period.endSlotExclusive) {
            val available = slot < period.endSlotExclusive && slot in availableSlots
            if (available) {
                if (runStart == null) runStart = slot
                continue
            }
            val start = runStart ?: continue
            val run = CandidateRun(seat, candidateIndex, start, slot)
            if (best == null || run.slotCount > best.slotCount) best = run
            runStart = null
        }
        return best
    }
}
