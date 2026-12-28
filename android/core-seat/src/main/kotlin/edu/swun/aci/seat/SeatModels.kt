package edu.swun.aci.seat

import java.time.LocalDate

/** 阅览室：首期只用 [SeatRooms.NAN_GUAN_2F_B]，模型保留通用 id / 名称。 */
data class SeatRoom(val id: Int, val name: String)

object SeatRooms {
    val NAN_GUAN_2F_B: SeatRoom = SeatRoom(
        id = SeatRules.FIRST_ROOM_ID,
        name = SeatRules.FIRST_ROOM_NAME,
    )
}

/**
 * 座位号规则：保留前导零字符串（"001"–"540"），不转成数字比较。
 *
 * 界面输入允许用户只敲 "1"（会规范成 "001"），但模型与存储里始终是三位字符串，
 * 避免把 001 显示成 1。
 */
object SeatNumbers {

    private val DIGITS = Regex("""^\d{1,3}$""")

    /** 把用户输入规范成三位座位号；越界或非数字返回 null。 */
    fun normalizeOrNull(raw: String): String? {
        val trimmed = raw.trim()
        if (!DIGITS.matches(trimmed)) return null
        val number = trimmed.toIntOrNull() ?: return null
        if (number !in SeatRules.SEAT_NUMBER_MIN..SeatRules.SEAT_NUMBER_MAX) return null
        return number.toString().padStart(SeatRules.SEAT_NUMBER_DIGITS, '0')
    }

    /** 是否已经是规范的三位座位号。 */
    fun isValid(raw: String): Boolean = normalizeOrNull(raw) == raw

    /** 001–540 的全部规范座位号，供调试或界面提示用。 */
    fun all(): List<String> = (SeatRules.SEAT_NUMBER_MIN..SeatRules.SEAT_NUMBER_MAX)
        .map { it.toString().padStart(SeatRules.SEAT_NUMBER_DIGITS, '0') }

    /** 展示时原样返回（包括前导零）。 */
    fun display(raw: String): String = raw
}

/** 学习时段：单段连续、30 分钟对齐、0..1440 分钟。 */
data class StudyPeriod(val startMinute: Int, val endMinute: Int) {
    init {
        require(startMinute in 0..SeatRules.MINUTES_PER_DAY) { "学习时段起点越界" }
        require(endMinute in 0..SeatRules.MINUTES_PER_DAY) { "学习时段终点越界" }
        require(startMinute < endMinute) { "学习时段起点必须早于终点" }
        require(SeatRules.isSlotAligned(startMinute)) { "学习时段起点必须 30 分钟对齐" }
        require(SeatRules.isSlotAligned(endMinute)) { "学习时段终点必须 30 分钟对齐" }
    }

    val durationMinutes: Int get() = endMinute - startMinute

    /** 覆盖的 30 分钟格下标区间（含起点、不含终点）。 */
    val startSlot: Int get() = startMinute / SeatRules.SLOT_MINUTES
    val endSlotExclusive: Int get() = endMinute / SeatRules.SLOT_MINUTES

    val startText: String get() = SeatRules.formatMinute(startMinute)
    val endText: String get() = SeatRules.formatMinute(endMinute)

    fun containsSlot(slot: Int): Boolean = slot in startSlot until endSlotExclusive

    companion object {
        /** 默认学习时段：08:00–18:00（10 小时，30 分钟对齐）。 */
        val DEFAULT: StudyPeriod = StudyPeriod(8 * 60, 18 * 60)

        fun ofOrNull(startMinute: Int, endMinute: Int): StudyPeriod? {
            if (startMinute !in 0..SeatRules.MINUTES_PER_DAY) return null
            if (endMinute !in 0..SeatRules.MINUTES_PER_DAY) return null
            if (startMinute >= endMinute) return null
            if (!SeatRules.isSlotAligned(startMinute) || !SeatRules.isSlotAligned(endMinute)) return null
            return runCatching { StudyPeriod(startMinute, endMinute) }.getOrNull()
        }

        fun parseOrNull(startText: String, endText: String): StudyPeriod? {
            val start = SeatRules.parseMinute(startText) ?: return null
            val end = SeatRules.parseMinute(endText) ?: return null
            return ofOrNull(start, end)
        }
    }
}

/** 座位偏好：总开关、阅览室、有序候选座位、学习时段。 */
data class SeatPreferences(
    val enabled: Boolean = false,
    val room: SeatRoom = SeatRooms.NAN_GUAN_2F_B,
    val candidateSeats: List<String> = emptyList(),
    val studyPeriod: StudyPeriod? = StudyPeriod.DEFAULT,
) {
    companion object {
        /** 缺失偏好时的默认值：开关关闭、南馆 2F-B、没有候选座位、默认时段。 */
        val DEFAULT: SeatPreferences = SeatPreferences()
    }
}

/** 偏好校验失败原因：每种原因都单独可辨，不压成一个模糊布尔值。 */
enum class SeatPreferenceError(val message: String) {
    NO_STUDY_PERIOD("还没有设置学习时段"),
    STUDY_PERIOD_NOT_ALIGNED("学习时段必须按 30 分钟对齐"),
    STUDY_PERIOD_OUT_OF_RANGE("学习时段必须在 00:00 到 24:00 之间"),
    STUDY_PERIOD_TOO_SHORT("学习时段开始时间必须早于结束时间"),
    EMPTY_CANDIDATES("请先添加至少一个候选座位"),
    INVALID_SEAT_NUMBER("座位号必须在 001–540 之间"),
    DUPLICATE_SEAT("候选座位里有重复座位号"),
    INVALID_ROOM("阅览室信息无效"),
}

internal object SeatPreferencesValidator {

    /** 校验偏好；[requireCandidates] 为 true 时用于预览 / 执行，false 时用于保存。 */
    fun validate(preferences: SeatPreferences, requireCandidates: Boolean = true): List<SeatPreferenceError> {
        val errors = mutableListOf<SeatPreferenceError>()
        if (preferences.room.id <= 0 || preferences.room.name.isBlank()) {
            errors += SeatPreferenceError.INVALID_ROOM
        }
        val period = preferences.studyPeriod
        if (period == null) {
            errors += SeatPreferenceError.NO_STUDY_PERIOD
        } else {
            validateStudyPeriod(period.startMinute, period.endMinute).forEach { errors += it }
        }
        val candidates = preferences.candidateSeats
        if (requireCandidates && candidates.isEmpty()) {
            errors += SeatPreferenceError.EMPTY_CANDIDATES
        }
        if (candidates.any { !SeatNumbers.isValid(it) }) {
            errors += SeatPreferenceError.INVALID_SEAT_NUMBER
        }
        if (candidates.size != candidates.toSet().size) {
            errors += SeatPreferenceError.DUPLICATE_SEAT
        }
        return errors
    }

    /** 校验原始起止分钟（供存储解码时严格判断，不依赖已构造的 [StudyPeriod]）。 */
    fun validateStudyPeriod(startMinute: Int, endMinute: Int): List<SeatPreferenceError> {
        val errors = mutableListOf<SeatPreferenceError>()
        if (startMinute !in 0..SeatRules.MINUTES_PER_DAY || endMinute !in 0..SeatRules.MINUTES_PER_DAY) {
            errors += SeatPreferenceError.STUDY_PERIOD_OUT_OF_RANGE
        }
        if (!SeatRules.isSlotAligned(startMinute) || !SeatRules.isSlotAligned(endMinute)) {
            errors += SeatPreferenceError.STUDY_PERIOD_NOT_ALIGNED
        }
        if (startMinute >= endMinute) {
            errors += SeatPreferenceError.STUDY_PERIOD_TOO_SHORT
        }
        return errors
    }
}

/** 一个候选座位在 30 分钟格上的可用性（格下标 0..47，对应 00:00–24:00）。 */
data class SeatAvailability(
    val seat: String,
    val availableSlotIndices: Set<Int>,
) {
    fun isAvailableAtSlot(slot: Int): Boolean = slot in availableSlotIndices

    /** 全天所有格都可用。 */
    fun isFullyAvailable(): Boolean =
        availableSlotIndices.containsAll((0 until SeatRules.SLOT_COUNT).toSet())

    companion object {
        fun allDay(seat: String): SeatAvailability =
            SeatAvailability(seat, (0 until SeatRules.SLOT_COUNT).toSet())

        /** 由「已占用时间段」生成全天可用性（未占用的格即可用）。 */
        fun fromUsedIntervals(seat: String, used: List<MinuteRange>): SeatAvailability {
            val available = (0 until SeatRules.SLOT_COUNT).filter { slot ->
                val slotStart = slot * SeatRules.SLOT_MINUTES
                val slotEnd = slotStart + SeatRules.SLOT_MINUTES
                used.none { it.startMinute < slotEnd && it.endMinute > slotStart }
            }.toSet()
            return SeatAvailability(seat, available)
        }
    }
}

/** 一天内的一段分钟区间（[startMinute], [endMinute]），半开区间。 */
data class MinuteRange(val startMinute: Int, val endMinute: Int) {
    init {
        require(startMinute in 0..SeatRules.MINUTES_PER_DAY) { "区间起点越界" }
        require(endMinute in 0..SeatRules.MINUTES_PER_DAY) { "区间终点越界" }
        require(startMinute < endMinute) { "区间起点必须早于终点" }
    }

    val durationMinutes: Int get() = endMinute - startMinute
    val startText: String get() = SeatRules.formatMinute(startMinute)
    val endText: String get() = SeatRules.formatMinute(endMinute)
}

/** 预约段状态：至少区分计划中、提交中、已预约待核验、已预约、失败、未覆盖。 */
enum class SegmentStatus(val label: String) {
    PLANNED("计划中"),
    SUBMITTING("提交中"),
    RESERVED_UNVERIFIED("已预约待核验"),
    RESERVED("已预约"),
    FAILED("失败"),
    UNCOVERED("未覆盖"),
}

/** 一个预约段（或未覆盖段）的完整数据形状。 */
data class ReservationSegment(
    val date: LocalDate,
    val room: SeatRoom,
    val seat: String,
    val startMinute: Int,
    val endMinute: Int,
    val reserveId: String? = null,
    val status: SegmentStatus = SegmentStatus.PLANNED,
    val failureReason: String? = null,
) {
    init {
        require(SeatRules.isSlotAligned(startMinute) && SeatRules.isSlotAligned(endMinute)) {
            "预约段必须 30 分钟对齐"
        }
        require(startMinute < endMinute) { "预约段起点必须早于终点" }
    }

    val durationMinutes: Int get() = endMinute - startMinute
    val durationHoursText: String
        get() {
            val h = durationMinutes / 60
            val m = durationMinutes % 60
            return when {
                h > 0 && m > 0 -> "${h} 小时 ${m} 分钟"
                h > 0 -> "${h} 小时"
                else -> "${m} 分钟"
            }
        }
    val startText: String get() = SeatRules.formatMinute(startMinute)
    val endText: String get() = SeatRules.formatMinute(endMinute)
    val timeRangeText: String get() = "$startText–$endText"
}

/** 未覆盖原因：不可用 / 超过 4 段上限。 */
enum class UncoveredReason(val label: String) {
    NOT_AVAILABLE("该时段没有可用座位"),
    OVER_SEGMENT_LIMIT("超过同时 4 段预约上限"),
    BOOKING_FAILED("该时段预约失败"),
}

/** 学习时段内未被任何预约段覆盖的一段。 */
data class UncoveredInterval(
    val startMinute: Int,
    val endMinute: Int,
    val reason: UncoveredReason,
) {
    val durationMinutes: Int get() = endMinute - startMinute
    val startText: String get() = SeatRules.formatMinute(startMinute)
    val endText: String get() = SeatRules.formatMinute(endMinute)
    val timeRangeText: String get() = "$startText–$endText"
}

/** 当日计划：选中的座位、按时间顺序的预约段与未覆盖时段。 */
data class DayPlan(
    val date: LocalDate,
    val room: SeatRoom,
    val seat: String,
    val studyPeriod: StudyPeriod,
    val segments: List<ReservationSegment>,
    val uncovered: List<UncoveredInterval>,
) {
    val totalReservedMinutes: Int get() = segments.sumOf { it.durationMinutes }
    val totalUncoveredMinutes: Int get() = uncovered.sumOf { it.durationMinutes }
    val coveredWholePeriod: Boolean get() = uncovered.isEmpty()

    /** 首尾相接、时间顺序的预约段。 */
    val isBackToBack: Boolean
        get() = segments.zipWithNext().all { (a, b) -> a.endMinute == b.startMinute } &&
            segments.all { it.seat == seat && it.room == room }
}

/** 选座分段的结果：计划、无可用座位或偏好无效。 */
sealed interface SeatPlanOutcome {
    data class Planned(val plan: DayPlan) : SeatPlanOutcome

    data class NoUsableSeat(
        val date: LocalDate,
        val room: SeatRoom,
        val studyPeriod: StudyPeriod,
        val reason: NoSeatReason,
    ) : SeatPlanOutcome

    data class Invalid(
        val date: LocalDate,
        val errors: List<SeatPreferenceError>,
    ) : SeatPlanOutcome
}

enum class NoSeatReason(val message: String) {
    NO_AVAILABILITY("学习时段内没有可用座位"),
    NO_CANDIDATES("没有候选座位"),
}

/** 签到状态（阶段 1 只定义模型与纯逻辑，不接执行）。 */
enum class CheckInStatus(val label: String) {
    NOT_YET_WINDOW("未到窗口"),
    WINDOW_OPEN("窗口开放"),
    CHECKED_IN_UNVERIFIED("已签到待核验"),
    CHECKED_IN("已签到"),
    CHECK_IN_FAILED("签到失败"),
    MISSED("错过"),
}

/** 签退状态（阶段 1 只定义模型与纯逻辑，不接执行）。 */
enum class CheckOutStatus(val label: String) {
    NOT_DUE("未到时间"),
    WINDOW_OPEN("窗口开放"),
    CHECKED_OUT_UNVERIFIED("已签退待核验"),
    CHECKED_OUT("已签退"),
    CHECK_OUT_FAILED("签退失败"),
    MISSED("错过"),
}

/** 一段签到 / 签退弹性窗口（分钟数可落在 0..1440 之外，表示跨日边界）。 */
data class MinuteWindow(val startMinute: Int, val endMinute: Int) {
    val durationMinutes: Int get() = endMinute - startMinute

    fun contains(nowMinute: Int): Boolean = nowMinute in startMinute..endMinute

    fun statusAt(nowMinute: Int): WindowPosition = when {
        nowMinute < startMinute -> WindowPosition.BEFORE
        nowMinute > endMinute -> WindowPosition.AFTER
        else -> WindowPosition.INSIDE
    }
}

enum class WindowPosition { BEFORE, INSIDE, AFTER }

/**
 * 签到 / 签退窗口与状态迁移的纯逻辑。
 *
 * 默认弹性窗口为开始 / 结束前后各 20 分钟（方向以实测为准，这里集中一处便于阶段 3 回填）。
 */
object AttendanceWindows {

    fun checkInWindow(segment: ReservationSegment): MinuteWindow = MinuteWindow(
        startMinute = segment.startMinute - SeatRules.FLEX_WINDOW_MINUTES,
        endMinute = segment.startMinute + SeatRules.FLEX_WINDOW_MINUTES,
    )

    fun checkOutWindow(segment: ReservationSegment): MinuteWindow = MinuteWindow(
        startMinute = segment.endMinute - SeatRules.FLEX_WINDOW_MINUTES,
        endMinute = segment.endMinute + SeatRules.FLEX_WINDOW_MINUTES,
    )

    /** 由当前时刻与已有结果推出签到状态；未到窗口 / 窗口开放 / 错过 / 已签到。 */
    fun checkInStatusAt(
        nowMinute: Int,
        segment: ReservationSegment,
        alreadyCheckedIn: Boolean = false,
    ): CheckInStatus {
        if (alreadyCheckedIn) return CheckInStatus.CHECKED_IN
        return when (checkInWindow(segment).statusAt(nowMinute)) {
            WindowPosition.BEFORE -> CheckInStatus.NOT_YET_WINDOW
            WindowPosition.INSIDE -> CheckInStatus.WINDOW_OPEN
            WindowPosition.AFTER -> CheckInStatus.MISSED
        }
    }

    /** 由当前时刻与已有结果推出签退状态；未到时间 / 窗口开放 / 错过 / 已签退。 */
    fun checkOutStatusAt(
        nowMinute: Int,
        segment: ReservationSegment,
        alreadyCheckedOut: Boolean = false,
    ): CheckOutStatus {
        if (alreadyCheckedOut) return CheckOutStatus.CHECKED_OUT
        return when (checkOutWindow(segment).statusAt(nowMinute)) {
            WindowPosition.BEFORE -> CheckOutStatus.NOT_DUE
            WindowPosition.INSIDE -> CheckOutStatus.WINDOW_OPEN
            WindowPosition.AFTER -> CheckOutStatus.MISSED
        }
    }
}
