package edu.swun.aci.seat

import java.time.LocalDate

/** 今天找座结果分组：同座覆盖全程 / 从起点连续可坐 / 起点不可坐但稍后有空段。 */
enum class TodayCandidateKind(val label: String) {
    FULL("同座全程"),
    PARTIAL("从起点连续"),
    LATER("稍后空闲"),
}

/** 今天找座的一条候选结果。 */
data class TodaySeatCandidate(
    val key: SeatKey,
    val kind: TodayCandidateKind,
    val startMinute: Int,
    val endMinute: Int,
    val segments: List<ReservationSegment>,
    val uncovered: List<UncoveredInterval>,
    val favorite: Boolean,
    val areaOrder: Int,
) {
    val durationMinutes: Int get() = (endMinute - startMinute).coerceAtLeast(0)
    val startText: String get() = SeatRules.formatMinute(startMinute)
    val endText: String get() = SeatRules.formatMinute(endMinute)
    val timeRangeText: String get() = "$startText–$endText"
    val quotaLimited: Boolean
        get() = uncovered.any { it.reason == UncoveredReason.OVER_SEGMENT_LIMIT }
}

/** 今天找座请求：`nowMinute != null` 表示按「现在」查询。 */
data class TodayQueryRequest(
    val date: LocalDate,
    val endMinute: Int,
    val startMinute: Int = SeatRules.DEFAULT_OPEN_MINUTE,
    val areaIds: List<String> = SeatAreas.ALL.map { it.id },
    val favoriteKeys: Set<SeatKey> = emptySet(),
    val nowMinute: Int? = null,
)

/** 今天找座结果：全程 / 从起点连续 / 稍后空闲分开列，未知区域单独列出。 */
data class TodaySearchResult(
    val date: LocalDate,
    val window: StudyPeriod,
    val effectiveStartMinute: Int,
    val full: List<TodaySeatCandidate>,
    val partial: List<TodaySeatCandidate>,
    val later: List<TodaySeatCandidate>,
    val unknownAreas: List<AreaDayAvailability.Unknown>,
    val knownAreas: List<String>,
    val existingReservedCount: Int,
    val remainingQuota: Int,
    val nowNotBookableReason: String? = null,
) {
    val all: List<TodaySeatCandidate> get() = full + partial + later
}

/** 明天预约 / 确认方案的规划结果。 */
sealed interface ReservationPlanOutcome {
    data class Planned(
        val plan: DayPlan,
        val chosen: SeatKey,
        val fullCover: Boolean,
        val runStartMinute: Int,
        val runEndMinute: Int,
        val unknownAreas: List<AreaDayAvailability.Unknown>,
        val existingReservedCount: Int,
        val remainingQuota: Int,
    ) : ReservationPlanOutcome

    data class NoUsableSeat(
        val date: LocalDate,
        val studyPeriod: StudyPeriod,
        val reason: NoSeatReason,
        val unknownAreas: List<AreaDayAvailability.Unknown> = emptyList(),
    ) : ReservationPlanOutcome

    data class Invalid(val errors: List<SeatPreferenceError>) : ReservationPlanOutcome
}

/** 「现在」起点的半小时格校验：先看当前半小时能否预约，不能就不把下个时段标成现在。 */
object SeatNowClock {

    sealed interface Resolution {
        data class StartAt(val startMinute: Int) : Resolution
        data class NotBookable(val reason: String) : Resolution
    }

    /**
     * @param nowMinute 当前时刻的当天分钟（0..1439）
     * @param canBookSlot 某个 30 分钟格开始时刻是否可预约（至少一个所选区域有可用座位且在开放时间内）
     */
    fun resolve(nowMinute: Int, canBookSlot: (slotStartMinute: Int) -> Boolean): Resolution {
        val minute = nowMinute.coerceIn(0, SeatRules.MINUTES_PER_DAY - 1)
        val currentSlot = SeatRules.slotStartMinute(SeatRules.slotOf(minute))
        val onBoundary = minute == currentSlot
        if (!canBookSlot(currentSlot)) {
            return Resolution.NotBookable("当前半小时不可预约，请选择具体开始时间")
        }
        if (onBoundary) return Resolution.StartAt(currentSlot)
        val nextSlot = currentSlot + SeatRules.SLOT_MINUTES
        if (nextSlot >= SeatRules.MINUTES_PER_DAY) {
            return Resolution.NotBookable("今天已没有下一个可预约时段")
        }
        // 已过去的分钟不计入时长：起点落在下一个半小时格；当前半小时不可约时绝不这样标成「现在」。
        return Resolution.StartAt(nextSlot)
    }
}

/**
 * 五区查座与预约规划的唯一纯函数实现。
 *
 * 规则与验收示例逐条对应：
 * - 今天找座：从指定起点算同座连续时长，遇到占用 / 不可用 / 未知 / 闭馆 / 目标结束即停；
 *   全程优先，其次连续最长，同等条件已收藏优先，再按区域与座号稳定排序；
 *   起点被占的座位另列「稍后空闲」，不拼接空档。
 * - 明天预约：五区共用的有序候选列表；先选同座覆盖全程的（按候选顺序），
 *   否则取目标窗口里最长连续时段（同长按候选顺序）；只订一个座位，不自动换座。
 * - 两种模式共用：每段 ≤ 6 小时、首尾相接、同时最多 4 段（含已有预约），额度不足显示缺口。
 * - 未知区域绝不当空闲，也不参与排序。
 */
object SeatFiveAreaPlanner {

    fun planToday(
        request: TodayQueryRequest,
        availabilities: List<AreaDayAvailability>,
        existingReservedCount: Int = 0,
    ): TodaySearchResult {
        val byArea = availabilities.associateBy { it.areaId }
        val selected = request.areaIds.distinct().mapNotNull { SeatAreas.byIdOrNull(it) }
        val unknown = mutableListOf<AreaDayAvailability.Unknown>()
        val known = mutableListOf<String>()
        for (area in selected) {
            when (val value = byArea[area.id]) {
                is AreaDayAvailability.Unknown -> unknown += value
                is AreaDayAvailability.Known -> known += area.id
                null -> unknown += AreaDayAvailability.Unknown(
                    area.id,
                    request.date,
                    AreaUnknownReason.MISSING_FIELD,
                    "未取得该区域查询结果",
                )
            }
        }

        val remainingQuota = (SeatRules.MAX_SIMULTANEOUS_RESERVATIONS - existingReservedCount).coerceAtLeast(0)
        val endMinute = request.endMinute.coerceIn(0, SeatRules.MINUTES_PER_DAY)

        fun canBookSlot(slotStart: Int): Boolean {
            if (slotStart < 0 || slotStart + SeatRules.SLOT_MINUTES > SeatRules.MINUTES_PER_DAY) return false
            for (area in selected) {
                val avail = byArea[area.id] as? AreaDayAvailability.Known ?: continue
                if (avail.closed) continue
                if (avail.isFreeInAnySeat(slotStart, slotStart + SeatRules.SLOT_MINUTES)) return true
            }
            return false
        }

        val requestedStart: Int
        if (request.nowMinute != null) {
            when (val resolved = SeatNowClock.resolve(request.nowMinute, ::canBookSlot)) {
                is SeatNowClock.Resolution.NotBookable -> {
                    val window = StudyPeriod.ofOrNull(
                        alignFloor(request.nowMinute),
                        maxOf(alignCeil(request.nowMinute), alignFloor(request.nowMinute) + SeatRules.SLOT_MINUTES)
                            .coerceAtMost(SeatRules.MINUTES_PER_DAY),
                    ) ?: StudyPeriod(SeatRules.DEFAULT_OPEN_MINUTE, SeatRules.DEFAULT_CLOSE_MINUTE)
                    return TodaySearchResult(
                        date = request.date,
                        window = window,
                        effectiveStartMinute = alignCeil(request.nowMinute),
                        full = emptyList(),
                        partial = emptyList(),
                        later = emptyList(),
                        unknownAreas = unknown,
                        knownAreas = known,
                        existingReservedCount = existingReservedCount,
                        remainingQuota = remainingQuota,
                        nowNotBookableReason = resolved.reason,
                    )
                }
                is SeatNowClock.Resolution.StartAt -> requestedStart = resolved.startMinute
            }
        } else {
            requestedStart = request.startMinute
        }

        val window = StudyPeriod.ofOrNull(requestedStart, endMinute)
            ?: StudyPeriod(
                alignFloor(requestedStart),
                maxOf(alignCeil(requestedStart), alignFloor(requestedStart) + SeatRules.SLOT_MINUTES)
                    .coerceAtMost(SeatRules.MINUTES_PER_DAY),
            )

        val full = mutableListOf<TodaySeatCandidate>()
        val partial = mutableListOf<TodaySeatCandidate>()
        val later = mutableListOf<TodaySeatCandidate>()
        val favorites = request.favoriteKeys

        for (area in selected) {
            val avail = byArea[area.id] as? AreaDayAvailability.Known ?: continue
            if (avail.closed) continue
            val areaOrder = SeatAreas.ALL.indexOf(area)
            for (point in area.points) {
                val seat = point.seatNum
                if (seat in avail.unusableSeats) continue
                val candidate = evaluateToday(
                    date = request.date,
                    area = area,
                    areaOrder = areaOrder,
                    seat = seat,
                    window = window,
                    avail = avail,
                    favorite = SeatKey(area.roomId, seat) in favorites,
                    remainingQuota = remainingQuota,
                ) ?: continue
                when (candidate.kind) {
                    TodayCandidateKind.FULL -> full += candidate
                    TodayCandidateKind.PARTIAL -> partial += candidate
                    TodayCandidateKind.LATER -> later += candidate
                }
            }
        }

        val stable = compareBy<TodaySeatCandidate> { it.favorite.not() }
            .thenBy { it.areaOrder }
            .thenBy { it.key.seatNum }
        full.sortWith(stable)
        partial.sortWith(
            compareByDescending<TodaySeatCandidate> { it.durationMinutes }
                .thenBy { it.favorite.not() }
                .thenBy { it.areaOrder }
                .thenBy { it.key.seatNum },
        )
        later.sortWith(
            compareBy<TodaySeatCandidate> { it.startMinute }
                .thenByDescending { it.durationMinutes }
                .thenBy { it.favorite.not() }
                .thenBy { it.areaOrder }
                .thenBy { it.key.seatNum },
        )

        return TodaySearchResult(
            date = request.date,
            window = window,
            effectiveStartMinute = window.startMinute,
            full = full,
            partial = partial,
            later = later,
            unknownAreas = unknown,
            knownAreas = known,
            existingReservedCount = existingReservedCount,
            remainingQuota = remainingQuota,
        )
    }

    fun planReservation(
        date: LocalDate,
        studyPeriod: StudyPeriod,
        candidates: List<SeatKey>,
        availabilities: List<AreaDayAvailability>,
        existingReservedCount: Int = 0,
    ): ReservationPlanOutcome {
        if (candidates.isEmpty()) {
            return ReservationPlanOutcome.Invalid(listOf(SeatPreferenceError.EMPTY_CANDIDATES))
        }
        val errors = mutableListOf<SeatPreferenceError>()
        if (candidates.size != candidates.toSet().size) errors += SeatPreferenceError.DUPLICATE_SEAT
        for (key in candidates) {
            val area = SeatAreas.byRoomIdOrNull(key.roomId)
            if (area == null) {
                errors += SeatPreferenceError.INVALID_AREA
            } else if (!SeatNumbers.isValidFor(area, key.seatNum)) {
                errors += SeatPreferenceError.INVALID_SEAT_NUMBER
            }
        }
        if (errors.isNotEmpty()) return ReservationPlanOutcome.Invalid(errors.distinct())

        val byArea = availabilities.associateBy { it.areaId }
        val unknown = mutableListOf<AreaDayAvailability.Unknown>()
        for (key in candidates) {
            val area = SeatAreas.requireByRoomId(key.roomId)
            when (val value = byArea[area.id]) {
                is AreaDayAvailability.Unknown -> if (unknown.none { it.areaId == area.id }) unknown += value
                is AreaDayAvailability.Known -> Unit
                null -> if (unknown.none { it.areaId == area.id }) {
                    unknown += AreaDayAvailability.Unknown(
                        area.id,
                        date,
                        AreaUnknownReason.MISSING_FIELD,
                        "未取得该区域查询结果",
                    )
                }
            }
        }

        val remainingQuota = (SeatRules.MAX_SIMULTANEOUS_RESERVATIONS - existingReservedCount).coerceAtLeast(0)
        data class Evaluated(
            val key: SeatKey,
            val index: Int,
            val area: SeatArea,
            val full: Boolean,
            val runStart: Int,
            val runEnd: Int,
        )

        val evaluated = mutableListOf<Evaluated>()
        candidates.forEachIndexed { index, key ->
            val area = SeatAreas.requireByRoomId(key.roomId)
            val avail = byArea[area.id] as? AreaDayAvailability.Known ?: return@forEachIndexed
            if (avail.closed) return@forEachIndexed
            if (key.seatNum in avail.unusableSeats) return@forEachIndexed
            // 目标窗口与开放时间取交集；窗内完全不可用则跳过。
            val effectiveStart = maxOf(studyPeriod.startMinute, avail.openMinute)
            val effectiveEnd = minOf(studyPeriod.endMinute, avail.closeMinute)
            if (effectiveStart >= effectiveEnd) return@forEachIndexed
            var bestStart = -1
            var bestEnd = -1
            var cursor = effectiveStart
            var runStart: Int? = null
            while (cursor <= effectiveEnd) {
                val free = cursor < effectiveEnd && avail.isFree(key.seatNum, cursor, cursor + SeatRules.SLOT_MINUTES)
                if (free) {
                    if (runStart == null) runStart = cursor
                } else {
                    val start = runStart
                    if (start != null) {
                        val dur = cursor - start
                        if (dur > bestEnd - bestStart) {
                            bestStart = start
                            bestEnd = cursor
                        }
                        runStart = null
                    }
                }
                cursor += SeatRules.SLOT_MINUTES
            }
            if (bestEnd <= bestStart) return@forEachIndexed
            val full = effectiveStart <= studyPeriod.startMinute &&
                effectiveEnd >= studyPeriod.endMinute &&
                bestStart == effectiveStart &&
                bestEnd == effectiveEnd
            evaluated += Evaluated(key, index, area, full, bestStart, bestEnd)
        }

        if (evaluated.isEmpty()) {
            return ReservationPlanOutcome.NoUsableSeat(date, studyPeriod, NoSeatReason.NO_AVAILABILITY, unknown)
        }
        val chosen = evaluated.firstOrNull { it.full }
            ?: evaluated.sortedWith(
                compareByDescending<Evaluated> { it.runEnd - it.runStart }.thenBy { it.index },
            ).first()
        val split = SeatPlanner.splitIntoReservations(
            date = date,
            room = chosen.area.room,
            seat = chosen.key.seatNum,
            runStartMinute = chosen.runStart,
            runEndMinute = chosen.runEnd,
            maxSegments = remainingQuota,
        )
        val uncovered = SeatPlanner.uncoveredWithin(
            period = studyPeriod,
            segments = split.segments,
            chosenRun = chosen.runStart to chosen.runEnd,
        )
        val plan = DayPlan(
            date = date,
            room = chosen.area.room,
            seat = chosen.key.seatNum,
            studyPeriod = studyPeriod,
            segments = split.segments,
            uncovered = uncovered,
        )
        return ReservationPlanOutcome.Planned(
            plan = plan,
            chosen = chosen.key,
            fullCover = uncovered.isEmpty() && split.truncatedAtMinute == null,
            runStartMinute = chosen.runStart,
            runEndMinute = chosen.runEnd,
            unknownAreas = unknown,
            existingReservedCount = existingReservedCount,
            remainingQuota = remainingQuota,
        )
    }

    private fun evaluateToday(
        date: LocalDate,
        area: SeatArea,
        areaOrder: Int,
        seat: String,
        window: StudyPeriod,
        avail: AreaDayAvailability.Known,
        favorite: Boolean,
        remainingQuota: Int,
    ): TodaySeatCandidate? {
        val effectiveStart = maxOf(window.startMinute, avail.openMinute)
        val effectiveEnd = minOf(window.endMinute, avail.closeMinute)
        if (effectiveStart >= effectiveEnd) return null
        val key = SeatKey(area.roomId, seat)

        // 从指定起点连续：遇到占用 / 不可用 / 闭馆 / 目标结束即停。
        if (avail.isFree(seat, effectiveStart, effectiveStart + SeatRules.SLOT_MINUTES) && effectiveStart < effectiveEnd) {
            var cursor = effectiveStart
            while (cursor < effectiveEnd && avail.isFree(seat, cursor, cursor + SeatRules.SLOT_MINUTES)) {
                cursor += SeatRules.SLOT_MINUTES
            }
            val kind = if (cursor >= effectiveEnd) TodayCandidateKind.FULL else TodayCandidateKind.PARTIAL
            return buildCandidate(date, area, areaOrder, key, kind, effectiveStart, cursor, window, favorite, remainingQuota)
        }

        // 起点被占：找最早出现的一段连续空闲，不拼接断档。
        var cursor = effectiveStart
        var runStart: Int? = null
        while (cursor < effectiveEnd) {
            val free = avail.isFree(seat, cursor, cursor + SeatRules.SLOT_MINUTES)
            if (free) {
                if (runStart == null) runStart = cursor
            } else if (runStart != null) {
                break
            }
            cursor += SeatRules.SLOT_MINUTES
        }
        val start = runStart ?: return null
        val end = cursor.coerceAtMost(effectiveEnd)
        if (end <= start) return null
        return buildCandidate(date, area, areaOrder, key, TodayCandidateKind.LATER, start, end, window, favorite, remainingQuota)
    }

    private fun buildCandidate(
        date: LocalDate,
        area: SeatArea,
        areaOrder: Int,
        key: SeatKey,
        kind: TodayCandidateKind,
        start: Int,
        end: Int,
        window: StudyPeriod,
        favorite: Boolean,
        remainingQuota: Int,
    ): TodaySeatCandidate {
        val split = SeatPlanner.splitIntoReservations(
            date = date,
            room = area.room,
            seat = key.seatNum,
            runStartMinute = start,
            runEndMinute = end,
            maxSegments = remainingQuota,
        )
        val uncovered = SeatPlanner.uncoveredWithin(
            period = window,
            segments = split.segments,
            chosenRun = start to end,
        )
        return TodaySeatCandidate(
            key = key,
            kind = kind,
            startMinute = start,
            endMinute = end,
            segments = split.segments,
            uncovered = uncovered,
            favorite = favorite,
            areaOrder = areaOrder,
        )
    }

    private fun alignFloor(minute: Int): Int =
        (minute.coerceIn(0, SeatRules.MINUTES_PER_DAY) / SeatRules.SLOT_MINUTES) * SeatRules.SLOT_MINUTES

    private fun alignCeil(minute: Int): Int {
        val clamped = minute.coerceIn(0, SeatRules.MINUTES_PER_DAY)
        val floor = alignFloor(clamped)
        return if (clamped == floor) floor else (floor + SeatRules.SLOT_MINUTES).coerceAtMost(SeatRules.MINUTES_PER_DAY)
    }
}

/** 某区域已知占用里是否还有任意一个可预约座位在 [start, end) 空闲。 */
internal fun AreaDayAvailability.Known.isFreeInAnySeat(startMinute: Int, endMinute: Int): Boolean {
    if (closed) return false
    if (startMinute < openMinute || endMinute > closeMinute) return false
    for (point in area.points) {
        if (point.seatNum in unusableSeats) continue
        if (isFree(point.seatNum, startMinute, endMinute)) return true
    }
    return false
}
