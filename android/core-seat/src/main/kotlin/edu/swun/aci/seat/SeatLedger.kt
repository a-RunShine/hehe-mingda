package edu.swun.aci.seat

import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 预约账本的存储端口：按目标日保存原始 JSON。生产用独立 SharedPreferences 文件，测试用内存实现。 */
interface SeatLedgerPort {
    fun savedDates(): Set<LocalDate> = emptySet()
    /** 返回该目标日的原始 JSON；null 表示从未写入（缺失），空串表示存在但为空（损坏）。 */
    fun readRaw(date: LocalDate): String?
    fun writeRaw(date: LocalDate, raw: String)
}

/** 账本加载结果：严格区分「缺失」与「损坏」。 */
sealed interface SeatLedgerLoad {
    data object Missing : SeatLedgerLoad
    data class Loaded(val record: SeatLedgerRecord) : SeatLedgerLoad
    data class Corrupt(val reason: String) : SeatLedgerLoad
}

/** 一次预约执行的总体结果（只写结构化枚举与文案，不写任何凭据 / Cookie / 学号）。 */
enum class SeatLedgerRunStatus(val label: String) {
    SUCCESS("全部预约成功"),
    PARTIAL("部分成功"),
    FAILED("预约失败"),
    NO_SEAT("没有可用座位"),
    NEEDS_HUMAN("需要人工处理"),
}

/** 一次提交 / 核验尝试的结果分类。 */
enum class SeatAttemptOutcome {
    SUBMITTED,
    BUSINESS_REJECTED,
    TRANSPORT_FAILED,
    SESSION_EXPIRED,
    RISK_BLOCKED,
    VERIFIED_FOUND,
    VERIFIED_ABSENT,
    VERIFY_FAILED,
    ;

    /** 是否算一次真正的提交请求（用于「本轮最多补提一次」的计数）。 */
    val countsAsSubmit: Boolean
        get() = this == SUBMITTED ||
            this == BUSINESS_REJECTED ||
            this == TRANSPORT_FAILED ||
            this == SESSION_EXPIRED ||
            this == RISK_BLOCKED
}

/** 一次提交尝试或核验动作的记录。 */
data class SeatSubmitAttempt(
    val at: LocalDateTime,
    val seat: String,
    val startMinute: Int,
    val endMinute: Int,
    val outcome: SeatAttemptOutcome,
    val detail: String? = null,
    val reserveId: String? = null,
    val roomId: Int? = null,
)

/**
 * 某个目标日的预约账本：选座计划、每段状态与 reserveId、提交尝试与最终结果。
 *
 * 仅保存结构化座位与状态数据；不含 Cookie、口令或学号。
 */
data class SeatLedgerRecord(
    val date: LocalDate,
    val room: SeatRoom,
    val seat: String? = null,
    val studyPeriod: StudyPeriod,
    val segments: List<ReservationSegment> = emptyList(),
    val uncovered: List<UncoveredInterval> = emptyList(),
    val attempts: List<SeatSubmitAttempt> = emptyList(),
    val status: SeatLedgerRunStatus? = null,
    val message: String? = null,
    val completed: Boolean = false,
    val updatedAt: LocalDateTime,
    /** 阶段 3 写入的签到 / 签退状态；调度只读不写，空表示全部未完成。 */
    val attendance: List<SeatAttendanceRecord> = emptyList(),
) {
    val hasReserved: Boolean get() = segments.any { it.status == SegmentStatus.RESERVED }

    val pendingSegments: List<ReservationSegment>
        get() = segments.filter { it.status.isPending }

    fun toPlan(): DayPlan = DayPlan(
        date = date,
        room = room,
        seat = seat.orEmpty(),
        studyPeriod = studyPeriod,
        segments = segments,
        uncovered = uncovered,
    )

    /** 某个时段已经发起过多少次提交（用于判断是否还能补提一次）。 */
    fun submitCountFor(segment: ReservationSegment): Int = attempts.count {
        it.outcome.countsAsSubmit && (it.roomId == null || it.roomId == segment.room.id) &&
            it.seat == segment.seat &&
            it.startMinute == segment.startMinute &&
            it.endMinute == segment.endMinute
    }
}

internal val SegmentStatus.isPending: Boolean
    get() = this == SegmentStatus.PLANNED ||
        this == SegmentStatus.SUBMITTING ||
        this == SegmentStatus.RESERVED_UNVERIFIED

internal val SegmentStatus.isTerminal: Boolean
    get() = this == SegmentStatus.RESERVED || this == SegmentStatus.CANCELLED ||
        this == SegmentStatus.FAILED ||
        this == SegmentStatus.UNCOVERED

/** 计入「同时最多 4 笔」的预约段：已订、待核验或正在提交。 */
internal val SegmentStatus.countsTowardsQuota: Boolean
    get() = this == SegmentStatus.RESERVED ||
        this == SegmentStatus.RESERVED_UNVERIFIED ||
        this == SegmentStatus.SUBMITTING

/** 账本写入与加载的编解码（模块内部实现）。 */
internal object SeatLedgerCodec {

    const val SCHEMA_VERSION: Int = 1

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class SegmentDto(
        val date: String,
        val roomId: Int,
        val roomName: String,
        val seat: String,
        val startMinute: Int,
        val endMinute: Int,
        val reserveId: String? = null,
        val status: String,
        val failureReason: String? = null,
    )

    @Serializable
    private data class UncoveredDto(
        val startMinute: Int,
        val endMinute: Int,
        val reason: String,
    )

    @Serializable
    private data class AttemptDto(
        val at: String,
        val seat: String,
        val startMinute: Int,
        val endMinute: Int,
        val outcome: String,
        val detail: String? = null,
        val reserveId: String? = null,
        val roomId: Int? = null,
    )

    @Serializable
    private data class LedgerDto(
        val schemaVersion: Int,
        val date: String,
        val roomId: Int,
        val roomName: String,
        val seat: String? = null,
        val studyStartMinute: Int,
        val studyEndMinute: Int,
        val segments: List<SegmentDto> = emptyList(),
        val uncovered: List<UncoveredDto> = emptyList(),
        val attempts: List<AttemptDto> = emptyList(),
        val status: String? = null,
        val message: String? = null,
        val completed: Boolean,
        val updatedAt: String,
        val attendance: List<AttendanceDto> = emptyList(),
    )

    @Serializable
    private data class AttendanceDto(
        val date: String,
        val seat: String,
        val groupStartMinute: Int,
        val groupEndMinute: Int,
        val checkInStatus: String,
        val checkOutStatus: String,
        val checkInDetail: String? = null,
        val checkOutDetail: String? = null,
        val checkInRetryAt: String? = null,
        val checkOutRetryAt: String? = null,
        val checkInAlerted: Boolean = false,
        val checkInMissedAlerted: Boolean = false,
        val checkOutAlerted: Boolean = false,
        val roomId: Int? = null,
    )

    fun encode(record: SeatLedgerRecord): String = json.encodeToString(
        LedgerDto(
            schemaVersion = SCHEMA_VERSION,
            date = record.date.toString(),
            roomId = record.room.id,
            roomName = record.room.name,
            seat = record.seat,
            studyStartMinute = record.studyPeriod.startMinute,
            studyEndMinute = record.studyPeriod.endMinute,
            segments = record.segments.map {
                SegmentDto(
                    date = it.date.toString(),
                    roomId = it.room.id,
                    roomName = it.room.name,
                    seat = it.seat,
                    startMinute = it.startMinute,
                    endMinute = it.endMinute,
                    reserveId = it.reserveId,
                    status = it.status.name,
                    failureReason = it.failureReason,
                )
            },
            uncovered = record.uncovered.map {
                UncoveredDto(it.startMinute, it.endMinute, it.reason.name)
            },
            attempts = record.attempts.map {
                AttemptDto(
                    roomId = it.roomId,
                    at = it.at.toString(),
                    seat = it.seat,
                    startMinute = it.startMinute,
                    endMinute = it.endMinute,
                    outcome = it.outcome.name,
                    detail = it.detail,
                    reserveId = it.reserveId,
                )
            },
            status = record.status?.name,
            message = record.message,
            completed = record.completed,
            updatedAt = record.updatedAt.toString(),
            attendance = record.attendance.map {
                AttendanceDto(
                    date = it.date.toString(),
                    seat = it.seat,
                    groupStartMinute = it.groupStartMinute,
                    groupEndMinute = it.groupEndMinute,
                    checkInStatus = it.checkInStatus.name,
                    checkOutStatus = it.checkOutStatus.name,
                    checkInDetail = it.checkInDetail,
                    checkOutDetail = it.checkOutDetail,
                    checkInRetryAt = it.checkInRetryAt?.toString(),
                    checkOutRetryAt = it.checkOutRetryAt?.toString(),
                    checkInAlerted = it.checkInAlerted,
                    checkInMissedAlerted = it.checkInMissedAlerted,
                    checkOutAlerted = it.checkOutAlerted,
                    roomId = it.roomId,
                )
            },
        ),
    )

    fun decode(raw: String?): SeatLedgerLoad {
        if (raw == null) return SeatLedgerLoad.Missing
        if (raw.isBlank()) return SeatLedgerLoad.Corrupt("预约账本内容为空")
        val dto = try {
            json.decodeFromString<LedgerDto>(raw)
        } catch (_: Exception) {
            return SeatLedgerLoad.Corrupt("预约账本损坏，无法解析")
        }
        if (dto.schemaVersion != SCHEMA_VERSION) {
            return SeatLedgerLoad.Corrupt("不支持的账本版本：${dto.schemaVersion}")
        }
        val date = parseDate(dto.date) ?: return SeatLedgerLoad.Corrupt("账本日期无效")
        if (dto.roomId <= 0 || dto.roomName.isBlank()) {
            return SeatLedgerLoad.Corrupt("账本阅览室信息无效")
        }
        val room = SeatRoom(dto.roomId, dto.roomName)
        if (dto.seat != null && !SeatNumbers.isValid(dto.seat)) {
            return SeatLedgerLoad.Corrupt("账本座位号无效")
        }
        val periodErrors = SeatPreferencesValidator.validateStudyPeriod(
            dto.studyStartMinute,
            dto.studyEndMinute,
        )
        if (periodErrors.isNotEmpty()) return SeatLedgerLoad.Corrupt("账本学习时段无效")
        val period = StudyPeriod.ofOrNull(dto.studyStartMinute, dto.studyEndMinute)
            ?: return SeatLedgerLoad.Corrupt("账本学习时段无效")
        val segments = mutableListOf<ReservationSegment>()
        for (item in dto.segments) {
            val segDate = parseDate(item.date) ?: return SeatLedgerLoad.Corrupt("账本预约段日期无效")
            if (segDate != date) return SeatLedgerLoad.Corrupt("账本预约段不属于目标日")
            if (item.roomId <= 0 || item.roomName.isBlank()) {
                return SeatLedgerLoad.Corrupt("账本预约段阅览室无效")
            }
            if (!SeatNumbers.isValid(item.seat)) {
                return SeatLedgerLoad.Corrupt("账本预约段座位号无效")
            }
            if (item.startMinute !in 0..SeatRules.MINUTES_PER_DAY ||
                item.endMinute !in 0..SeatRules.MINUTES_PER_DAY ||
                item.startMinute >= item.endMinute ||
                !SeatRules.isSlotAligned(item.startMinute) ||
                !SeatRules.isSlotAligned(item.endMinute)
            ) {
                return SeatLedgerLoad.Corrupt("账本预约段时间无效")
            }
            val status = enumOrNull<SegmentStatus>(item.status)
                ?: return SeatLedgerLoad.Corrupt("账本预约段状态无效")
            segments += ReservationSegment(
                date = segDate,
                room = SeatRoom(item.roomId, item.roomName),
                seat = item.seat,
                startMinute = item.startMinute,
                endMinute = item.endMinute,
                reserveId = item.reserveId,
                status = status,
                failureReason = item.failureReason,
            )
        }
        val uncovered = mutableListOf<UncoveredInterval>()
        for (item in dto.uncovered) {
            if (item.startMinute !in 0..SeatRules.MINUTES_PER_DAY ||
                item.endMinute !in 0..SeatRules.MINUTES_PER_DAY ||
                item.startMinute >= item.endMinute
            ) {
                return SeatLedgerLoad.Corrupt("账本未覆盖时段无效")
            }
            val reason = enumOrNull<UncoveredReason>(item.reason)
                ?: return SeatLedgerLoad.Corrupt("账本未覆盖原因无效")
            uncovered += UncoveredInterval(item.startMinute, item.endMinute, reason)
        }
        val attempts = mutableListOf<SeatSubmitAttempt>()
        for (item in dto.attempts) {
            val at = parseDateTime(item.at) ?: return SeatLedgerLoad.Corrupt("账本尝试时间无效")
            val outcome = enumOrNull<SeatAttemptOutcome>(item.outcome)
                ?: return SeatLedgerLoad.Corrupt("账本尝试结果无效")
            if (item.startMinute !in 0..SeatRules.MINUTES_PER_DAY ||
                item.endMinute !in 0..SeatRules.MINUTES_PER_DAY ||
                item.startMinute >= item.endMinute
            ) {
                return SeatLedgerLoad.Corrupt("账本尝试时段无效")
            }
            if (item.roomId != null && item.roomId <= 0) return SeatLedgerLoad.Corrupt("账本尝试阅览室无效")
            attempts += SeatSubmitAttempt(
                roomId = item.roomId,
                at = at,
                seat = item.seat,
                startMinute = item.startMinute,
                endMinute = item.endMinute,
                outcome = outcome,
                detail = item.detail,
                reserveId = item.reserveId,
            )
        }
        val status = dto.status?.let { rawStatus ->
            enumOrNull<SeatLedgerRunStatus>(rawStatus)
                ?: return SeatLedgerLoad.Corrupt("账本结果状态无效")
        }
        val updatedAt = parseDateTime(dto.updatedAt)
            ?: return SeatLedgerLoad.Corrupt("账本更新时间无效")
        val attendance = mutableListOf<SeatAttendanceRecord>()
        for (item in dto.attendance) {
            val itemDate = parseDate(item.date) ?: return SeatLedgerLoad.Corrupt("账本到点任务日期无效")
            if (itemDate != date) return SeatLedgerLoad.Corrupt("账本到点任务不属于目标日")
            if (item.roomId != null && item.roomId <= 0) return SeatLedgerLoad.Corrupt("账本到点任务阅览室无效")
            if (!SeatNumbers.isValid(item.seat)) {
                return SeatLedgerLoad.Corrupt("账本到点任务座位号无效")
            }
            if (item.groupStartMinute !in 0..SeatRules.MINUTES_PER_DAY ||
                item.groupEndMinute !in 0..SeatRules.MINUTES_PER_DAY ||
                item.groupStartMinute >= item.groupEndMinute
            ) {
                return SeatLedgerLoad.Corrupt("账本到点任务时间段无效")
            }
            val checkIn = enumOrNull<CheckInStatus>(item.checkInStatus)
                ?: return SeatLedgerLoad.Corrupt("账本签到状态无效")
            val checkOut = enumOrNull<CheckOutStatus>(item.checkOutStatus)
                ?: return SeatLedgerLoad.Corrupt("账本签退状态无效")
            val checkInRetryAt = item.checkInRetryAt?.let { text ->
                parseDateTime(text) ?: return SeatLedgerLoad.Corrupt("账本签到重试时间无效")
            }
            val checkOutRetryAt = item.checkOutRetryAt?.let { text ->
                parseDateTime(text) ?: return SeatLedgerLoad.Corrupt("账本签退重试时间无效")
            }
            attendance += SeatAttendanceRecord(
                date = itemDate,
                seat = item.seat,
                groupStartMinute = item.groupStartMinute,
                groupEndMinute = item.groupEndMinute,
                checkInStatus = checkIn,
                checkOutStatus = checkOut,
                checkInDetail = item.checkInDetail,
                checkOutDetail = item.checkOutDetail,
                checkInRetryAt = checkInRetryAt,
                checkOutRetryAt = checkOutRetryAt,
                checkInAlerted = item.checkInAlerted,
                checkInMissedAlerted = item.checkInMissedAlerted,
                checkOutAlerted = item.checkOutAlerted,
                roomId = item.roomId,
            )
        }
        return SeatLedgerLoad.Loaded(
            SeatLedgerRecord(
                date = date,
                room = room,
                seat = dto.seat,
                studyPeriod = period,
                segments = segments,
                uncovered = uncovered,
                attempts = attempts,
                status = status,
                message = dto.message,
                completed = dto.completed,
                updatedAt = updatedAt,
                attendance = attendance,
            ),
        )
    }

    private inline fun <reified T : Enum<T>> enumOrNull(name: String): T? =
        enumValues<T>().firstOrNull { it.name == name }

    private fun parseDate(text: String): LocalDate? =
        runCatching { LocalDate.parse(text) }.getOrNull()

    private fun parseDateTime(text: String): LocalDateTime? =
        runCatching { LocalDateTime.parse(text) }.getOrNull()
}

/** 昨天 / 今天 / 明天三日账本批量加载结果（#116 S7 统一收口）。 */
sealed interface SeatLedgerWindow {
    data class Loaded(val records: Map<LocalDate, SeatLedgerRecord>) : SeatLedgerWindow
    data class Corrupt(val date: LocalDate, val reason: String) : SeatLedgerWindow
}

/** 账本存储的模块内部实现；外部只通过 [SeatDesk] / 自动化编排读写。 */
class SeatLedgerStore(private val port: SeatLedgerPort) {

    fun load(date: LocalDate): SeatLedgerLoad = when (val loaded = SeatLedgerCodec.decode(port.readRaw(date))) {
        is SeatLedgerLoad.Loaded -> if (loaded.record.date == date) loaded
            else SeatLedgerLoad.Corrupt("账本与查询目标日期不一致")
        else -> loaded
    }

    fun loadAround(today: LocalDate, requested: LocalDate? = null): SeatLedgerWindow {
        val dates = listOf(today.minusDays(1), today, today.plusDays(1))
            .filter { requested == null || it == requested }
        val records = LinkedHashMap<LocalDate, SeatLedgerRecord>()
        for (date in dates) {
            when (val loaded = load(date)) {
                is SeatLedgerLoad.Corrupt -> return SeatLedgerWindow.Corrupt(date, loaded.reason)
                SeatLedgerLoad.Missing -> Unit
                is SeatLedgerLoad.Loaded -> records[date] = loaded.record
            }
        }
        return SeatLedgerWindow.Loaded(records)
    }

    fun save(record: SeatLedgerRecord) {
        port.writeRaw(record.date, SeatLedgerCodec.encode(record))
    }
}
