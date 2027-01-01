package edu.swun.aci.seat

import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 校方只读预约列表的本机快照端口（#116 A1）。
 *
 * 只保存从校方 `reservelist` 读到的预约记录与只存在于校方列表的连续组的签到状态，
 * 绝不写进 `seat_ledger` 预约账本；不含 Cookie、口令或学号。
 */
interface SeatOfficialSnapshotPort {
    fun savedDates(): Set<LocalDate> = emptySet()
    fun readRaw(date: LocalDate): String?
    fun writeRaw(date: LocalDate, raw: String)
}

/** 内存快照实现：供未注入持久化端口的 JVM 测试复用，保证跨轮重试与状态投影一致。 */
class InMemorySeatOfficialSnapshotPort : SeatOfficialSnapshotPort {
    private val rawByDate = mutableMapOf<LocalDate, String>()

    override fun savedDates(): Set<LocalDate> = rawByDate.keys.toSet()

    override fun readRaw(date: LocalDate): String? = rawByDate[date]

    override fun writeRaw(date: LocalDate, raw: String) {
        rawByDate[date] = raw
    }
}

/** 某一天的校方只读预约快照（与本机预约账本分离）。 */
data class SeatOfficialSnapshot(
    val date: LocalDate,
    val updatedAt: LocalDateTime,
    val reservations: List<SeatReservationRecord>,
    val attendance: List<SeatAttendanceRecord> = emptyList(),
)

/** 快照编解码：显式 schemaVersion，只存结构化字段。 */
internal object SeatOfficialSnapshotCodec {
    private const val SCHEMA_VERSION: Int = 1
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class ReservationDto(
        val reserveId: String? = null,
        val seat: String? = null,
        val startMinute: Int? = null,
        val endMinute: Int? = null,
        val date: String? = null,
        val status: Int? = null,
        val roomId: Int? = null,
        val roomName: String? = null,
        val statusName: String? = null,
    )

    @Serializable
    private data class AttendanceDto(
        val date: String,
        val roomId: Int? = null,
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
    )

    @Serializable
    private data class SnapshotDto(
        val schemaVersion: Int,
        val date: String,
        val updatedAt: String,
        val reservations: List<ReservationDto> = emptyList(),
        val attendance: List<AttendanceDto> = emptyList(),
    )

    fun encode(snapshot: SeatOfficialSnapshot): String = json.encodeToString(
        SnapshotDto(
            schemaVersion = SCHEMA_VERSION,
            date = snapshot.date.toString(),
            updatedAt = snapshot.updatedAt.toString(),
            reservations = snapshot.reservations.map {
                ReservationDto(
                    reserveId = it.reserveId,
                    seat = it.seat,
                    startMinute = it.startMinute,
                    endMinute = it.endMinute,
                    date = it.date?.toString(),
                    status = it.status,
                    roomId = it.roomId,
                    roomName = it.roomName,
                    statusName = it.statusName,
                )
            },
            attendance = snapshot.attendance.map {
                AttendanceDto(
                    date = it.date.toString(),
                    roomId = it.roomId,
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
                )
            },
        ),
    )

    fun decode(raw: String?): SeatOfficialSnapshot? {
        if (raw.isNullOrBlank()) return null
        val dto = runCatching { json.decodeFromString<SnapshotDto>(raw) }.getOrNull() ?: return null
        if (dto.schemaVersion != SCHEMA_VERSION) return null
        val date = runCatching { LocalDate.parse(dto.date) }.getOrNull() ?: return null
        val updatedAt = runCatching { LocalDateTime.parse(dto.updatedAt) }.getOrNull() ?: return null
        val reservations = dto.reservations.map {
            SeatReservationRecord(
                reserveId = it.reserveId,
                seat = it.seat,
                startMinute = it.startMinute,
                endMinute = it.endMinute,
                date = it.date?.let { d -> runCatching { LocalDate.parse(d) }.getOrNull() },
                status = it.status,
                roomId = it.roomId,
                roomName = it.roomName,
                statusName = it.statusName,
            )
        }
        val attendance = dto.attendance.mapNotNull { item ->
            val itemDate = runCatching { LocalDate.parse(item.date) }.getOrNull() ?: return@mapNotNull null
            val checkIn = CheckInStatus.entries.firstOrNull { it.name == item.checkInStatus } ?: return@mapNotNull null
            val checkOut = CheckOutStatus.entries.firstOrNull { it.name == item.checkOutStatus } ?: return@mapNotNull null
            SeatAttendanceRecord(
                date = itemDate,
                roomId = item.roomId,
                seat = item.seat,
                groupStartMinute = item.groupStartMinute,
                groupEndMinute = item.groupEndMinute,
                checkInStatus = checkIn,
                checkOutStatus = checkOut,
                checkInDetail = item.checkInDetail,
                checkOutDetail = item.checkOutDetail,
                checkInRetryAt = item.checkInRetryAt?.let { t -> runCatching { LocalDateTime.parse(t) }.getOrNull() },
                checkOutRetryAt = item.checkOutRetryAt?.let { t -> runCatching { LocalDateTime.parse(t) }.getOrNull() },
                checkInAlerted = item.checkInAlerted,
                checkInMissedAlerted = item.checkInMissedAlerted,
                checkOutAlerted = item.checkOutAlerted,
            )
        }
        return SeatOfficialSnapshot(date, updatedAt, reservations, attendance)
    }
}

/**
 * 校方只读快照存储与合并助手。
 *
 * 把「只存在于校方列表的待履约记录」以只读合成段形式并入到点调度、页面投影与执行候选，
 * 不写进 `seat_ledger`，也不按 30 分钟格对齐或 `roomId` 缺失静默丢弃记录（#116 A1 / C4）。
 */
class SeatOfficialSnapshotStore(private val port: SeatOfficialSnapshotPort) {

    fun load(date: LocalDate): SeatOfficialSnapshot? =
        SeatOfficialSnapshotCodec.decode(port.readRaw(date))?.takeIf { it.date == date }

    fun loadAround(today: LocalDate): Map<LocalDate, SeatOfficialSnapshot> =
        listOf(today.minusDays(1), today, today.plusDays(1))
            .mapNotNull { date -> load(date)?.let { date to it } }
            .toMap()

    /**
     * 更新某一天的只读预约列表快照，同时保留已有签到状态记录。
     * 仅在 `completePage == true` 时写入，避免分页截断数据覆盖已有候选。
     */
    fun recordOfficialList(
        date: LocalDate,
        list: SeatReservationsResult.Success,
        now: LocalDateTime,
    ) {
        if (!list.completePage || list.date != date) return
        val existing = load(date)
        val snapshot = SeatOfficialSnapshot(
            date = date,
            updatedAt = now,
            reservations = list.reservations,
            attendance = existing?.attendance.orEmpty(),
        )
        port.writeRaw(date, SeatOfficialSnapshotCodec.encode(snapshot))
    }

    /** 保存仅存在于校方快照的连续组签到状态（不碰预约账本）。 */
    fun saveAttendance(
        date: LocalDate,
        attendance: List<SeatAttendanceRecord>,
        now: LocalDateTime,
    ) {
        val existing = load(date) ?: return
        if (existing.attendance == attendance) return
        port.writeRaw(
            date,
            SeatOfficialSnapshotCodec.encode(existing.copy(attendance = attendance, updatedAt = now)),
        )
    }

    companion object {
        /** 官方记录缺 roomId 且无法按名称解析时的占位编号（不写进预约账本）。 */
        const val UNKNOWN_ROOM_ID: Int = 0

        /**
         * 把本机账本与校方快照合并为到点调度 / 投影 / 执行共用的只读视图。
         *
         * 校方列表中待履约（或尚有未终态签到状态）的记录会以只读 `RESERVED` 合成段加入，
         * 不按 30 分钟格过滤，也不因 `roomId` 缺失而静默丢弃。
         */
        fun mergeCandidates(
            date: LocalDate,
            ledgerSegments: List<ReservationSegment>,
            ledgerAttendance: List<SeatAttendanceRecord>,
            snapshot: SeatOfficialSnapshot?,
        ): MergedAttendanceInput {
            if (snapshot == null) {
                return MergedAttendanceInput(ledgerSegments, ledgerAttendance, emptySet())
            }
            val synthetic = mutableListOf<ReservationSegment>()
            val officialIds = mutableSetOf<String>()
            for (row in snapshot.reservations) {
                val trackedBySnapshot = row.isCheckedInStatus || snapshot.attendance.any { att ->
                    val seg = toSyntheticSegment(row, date) ?: return@any false
                    att.identity.matches(SeatGroupIdentity.ofSegment(seg))
                }
                if (row.status != SeatReservationRecord.STATUS_PENDING && !trackedBySnapshot) continue
                if (ledgerSegments.any { seg -> segmentMatchesRow(seg, row, date) }) continue
                val seg = toSyntheticSegment(row, date) ?: continue
                if (synthetic.any { sameSynthetic(it, seg) }) continue
                synthetic += seg
                seg.reserveId?.let { officialIds += it }
            }
            if (synthetic.isEmpty()) {
                return MergedAttendanceInput(ledgerSegments, ledgerAttendance, emptySet())
            }
            return MergedAttendanceInput(
                segments = ledgerSegments + synthetic,
                attendance = ledgerAttendance + snapshot.attendance,
                officialOnlyKeys = synthetic.map { SeatGroupIdentity.ofSegment(it) }.toSet(),
            )
        }

        internal fun toSyntheticSegment(row: SeatReservationRecord, fallbackDate: LocalDate): ReservationSegment? {
            val rowDate = row.date ?: fallbackDate
            if (rowDate != fallbackDate) return null
            val seat = row.seat?.let { SeatNumbers.normalizeOrNull(it) } ?: return null
            val start = row.startMinute ?: return null
            val end = row.endMinute ?: return null
            if (start !in 0 until end || end > SeatRules.MINUTES_PER_DAY) return null
            val resolvedRoom = resolveRoom(row.roomId, row.roomName)
            val id = row.reserveId?.trim()?.takeIf { it.isNotEmpty() }
            return ReservationSegment(
                date = rowDate,
                room = resolvedRoom,
                seat = seat,
                startMinute = start,
                endMinute = end,
                reserveId = id,
                status = SegmentStatus.RESERVED,
                isOfficialReadOnly = true,
            )
        }

        private fun resolveRoom(roomId: Int?, roomName: String?): SeatRoom {
            if (roomId != null && roomId > 0) {
                val label = roomName?.takeIf { it.isNotBlank() }
                    ?: SeatAreas.byRoomIdOrNull(roomId)?.shortName
                    ?: "图书馆座位"
                return SeatRoom(roomId, label)
            }
            val cleanedName = roomName?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanedName != null) {
                val area = SeatAreas.ALL.firstOrNull {
                    it.room.name == cleanedName || it.shortName == cleanedName || cleanedName.contains(it.shortName)
                }
                if (area != null) return SeatRoom(area.roomId, cleanedName)
                return SeatRoom(UNKNOWN_ROOM_ID, cleanedName)
            }
            return SeatRoom(UNKNOWN_ROOM_ID, "图书馆座位")
        }

        internal fun segmentMatchesRow(segment: ReservationSegment, row: SeatReservationRecord, date: LocalDate): Boolean {
            val segId = segment.reserveId?.trim()?.takeIf { it.isNotEmpty() }
            val rowId = row.reserveId?.trim()?.takeIf { it.isNotEmpty() }
            if (segId != null && rowId != null) return segId == rowId
            val seat = row.seat?.let { SeatNumbers.normalizeOrNull(it) }
            val roomOk = row.roomId == null || segment.room.id == UNKNOWN_ROOM_ID || row.roomId == segment.room.id
            return segment.date == date && (row.date == null || row.date == date) &&
                roomOk && seat == segment.seat && row.startMinute == segment.startMinute && row.endMinute == segment.endMinute
        }

        private fun sameSynthetic(a: ReservationSegment, b: ReservationSegment): Boolean {
            if (a.reserveId != null && b.reserveId != null) return a.reserveId == b.reserveId
            return SeatGroupIdentity.ofSegment(a).matches(SeatGroupIdentity.ofSegment(b))
        }
    }
}

/** 合并本机账本与校方只读快照后的输入（不回写预约账本）。 */
data class MergedAttendanceInput(
    val segments: List<ReservationSegment>,
    val attendance: List<SeatAttendanceRecord>,
    val officialOnlyKeys: Set<SeatGroupIdentity>,
) {
    fun isOfficialOnly(group: SeatAttendanceGroup): Boolean =
        group.segments.isNotEmpty() && group.segments.all { it.isOfficialReadOnly }
}
