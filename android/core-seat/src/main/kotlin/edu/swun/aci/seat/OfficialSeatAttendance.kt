package edu.swun.aci.seat

import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 同一进程的预约写入和只读履约回填不能互相覆盖按日账本。 */
internal val seatLedgerGate = Mutex()

/** 自动签到与页面「立即签到」共用同一把串行门：同一时刻最多一次签到提交，绝不双发。 */
internal val seatCheckInGate = Mutex()

/** 单次状态推进产物（#116 S13：用显式 `segmentsToCancel` 替代隐式布尔标志）。 */
internal data class EntryUpdate(
    val entry: SeatAttendanceRecord,
    val outcome: AttendanceRunOutcome,
    val note: SeatNotification? = null,
    val segmentsToCancel: List<ReservationSegment> = emptyList(),
    val alertReason: SeatCheckInEngine.AttendanceAlertReason? = null,
)

/** 某一天的签到 / 签退处理上下文（#116 S13：替代原 `DateContext`）。 */
internal class DayAttendanceContext(
    val date: LocalDate,
    val ledgerRecord: SeatLedgerRecord?,
    val merged: MergedAttendanceInput,
    private val read: SeatReadPort,
    private val snapshotStore: SeatOfficialSnapshotStore,
    private val now: LocalDateTime,
    initialList: SeatReservationsResult? = null,
) {
    val attendance: MutableList<SeatAttendanceRecord> = merged.attendance.toMutableList()
    val officialAttendance: MutableList<SeatAttendanceRecord> =
        snapshotStore.load(date)?.attendance.orEmpty().toMutableList()
    val cancellations: MutableSet<ReservationSegment> = mutableSetOf()
    val notes: MutableList<SeatNotification> = mutableListOf()
    var ledgerChanged: Boolean = false
    var snapshotChanged: Boolean = false
    private var cachedList: SeatReservationsResult? = initialList

    suspend fun reservations(targetDate: LocalDate): SeatReservationsResult {
        cachedList?.let { return it }
        return refreshReservations(targetDate)
    }

    suspend fun refreshReservations(targetDate: LocalDate): SeatReservationsResult {
        val fresh = read.myReservations(targetDate)
        cachedList = fresh
        if (fresh is SeatReservationsResult.Success && fresh.completePage && fresh.date == targetDate) {
            snapshotStore.recordOfficialList(targetDate, fresh, now)
        }
        return fresh
    }

    fun apply(
        group: SeatAttendanceGroup,
        groups: List<SeatAttendanceGroup>,
        update: EntryUpdate,
    ) {
        val officialOnly = merged.isOfficialOnly(group)
        val targetList = if (officialOnly) officialAttendance else attendance
        val prior = SeatAttendancePlanner.matchingRecord(targetList, group, groups)
        val entry = update.entry
        val baseline = SeatAttendanceRecord.of(group).copy(roomId = group.room.id.takeIf { it > 0 })
        val unchanged = if (prior == null) entry == baseline else prior == entry
        if (unchanged && update.segmentsToCancel.isEmpty()) return

        if (prior != null) {
            targetList.removeAll { it.roomId == prior.roomId && it.matches(group) }
        } else {
            targetList.removeAll { it.matches(group) && (it.roomId == null || it.roomId == group.room.id) }
        }
        targetList += entry
        if (officialOnly) {
            snapshotChanged = true
        } else {
            ledgerChanged = true
        }
        if (update.segmentsToCancel.isNotEmpty() && !officialOnly) {
            cancellations += update.segmentsToCancel
        }
        if (update.note != null) notes += update.note
    }

    fun detailOf(group: SeatAttendanceGroup): String? {
        val source = if (merged.isOfficialOnly(group)) officialAttendance else attendance
        return SeatAttendancePlanner.matchingRecord(source, group, listOf(group))?.checkInDetail
            ?: source.lastOrNull { it.matches(group) }?.checkInDetail
    }
}

internal fun groupRangeText(group: SeatAttendanceGroup): String =
    "${SeatRules.formatMinute(group.startMinute)}–${SeatRules.formatMinute(group.endMinute)}"

/**
 * 图书馆座位签到 / 签退的协调入口（#116 S5 职责拆分后的瘦外观）。
 *
 * - 签到逻辑在 [SeatCheckInEngine]；
 * - 签退观察与只读刷新在 [SeatCheckOutObserver]；
 * - 只存在于校方列表的待履约记录存储在只读 [SeatOfficialSnapshotStore]，不写进预约账本。
 */
internal class OfficialSeatAttendance(
    private val read: SeatReadPort,
    private val ledger: SeatLedgerStore,
    private val notify: suspend (SeatNotification) -> Unit,
    private val write: SeatWritePort? = null,
    snapshotPort: SeatOfficialSnapshotPort = InMemorySeatOfficialSnapshotPort(),
) {
    private val snapshotStore = SeatOfficialSnapshotStore(snapshotPort)
    private val checkInEngine = SeatCheckInEngine(write)
    private val checkOutObserver = SeatCheckOutObserver()

    /**
     * 自动到点入口：检查点 + 到期签到 / 签退观察，一次处理所有到期连续组（写入串行）。
     *
     * [resumeBlocked] 为 true 时（回到前台 / 重新登录后）才重试此前因会话过期、风控或无法核实
     * 而停在「待按校方提示」的连续组；定时唤醒不会盲目重复提交。
     */
    suspend fun advance(now: LocalDateTime, resumeBlocked: Boolean = false): AttendanceRunOutcome {
        if (!seatCheckInGate.tryLock()) return AttendanceRunOutcome.Idle("正在签到中，本次不重复执行")
        try {
            return seatLedgerGate.withLock { advanceLocked(now, resumeBlocked) }
        } finally {
            seatCheckInGate.unlock()
        }
    }

    /** 页面「立即签到」手动入口：必须显式指定 [target]，与自动共用串行门。 */
    suspend fun checkInNow(now: LocalDateTime, target: SeatCheckInTarget): SeatManualCheckInOutcome {
        if (!seatCheckInGate.tryLock()) return SeatManualCheckInOutcome.Busy()
        try {
            return seatLedgerGate.withLock { checkInNowLocked(now, target) }
        } finally {
            seatCheckInGate.unlock()
        }
    }

    /** 只读刷新（页面「核对学校签到状态」与到馆围栏）：不提交任何签到或签退。 */
    suspend fun refresh(now: LocalDateTime, requested: LocalDate? = null): AttendanceRunOutcome =
        seatLedgerGate.withLock {
            val today = now.toLocalDate()
            val window = ledger.loadAround(today, requested)
            if (window is SeatLedgerWindow.Corrupt) {
                notify(SeatNotificationComposer.ledgerCorrupt(window.date, window.reason))
                return@withLock AttendanceRunOutcome.NeedsHuman("预约账本损坏，未查询校方状态")
            }
            val records = (window as SeatLedgerWindow.Loaded).records
            val snapshots = if (requested != null) {
                snapshotStore.load(requested)?.let { mapOf(requested to it) }.orEmpty()
            } else {
                snapshotStore.loadAround(today)
            }
            val dates = (records.keys + snapshots.keys).distinct().sorted()
            val outcomes = mutableListOf<AttendanceRunOutcome>()
            for (date in dates) {
                val record = records[date]
                val merged = SeatOfficialSnapshotStore.mergeCandidates(
                    date = date,
                    ledgerSegments = record?.segments.orEmpty(),
                    ledgerAttendance = record?.attendance.orEmpty(),
                    snapshot = snapshots[date],
                )
                val ctx = DayAttendanceContext(date, record, merged, read, snapshotStore, now)
                val groups = SeatAttendancePlanner.groups(merged.segments, merged.attendance)
                for (group in groups) {
                    val updates = checkOutObserver.refreshGroup(
                        ctx = ctx,
                        group = group,
                        groups = groups,
                        now = now,
                        explicitDate = requested != null,
                    )
                    for (update in updates) {
                        ctx.apply(group, groups, update)
                        outcomes += update.outcome
                    }
                }
                persist(ctx, now)
                ctx.notes.forEach { notify(it) }
            }
            pickOutcome(outcomes)
        }

    // ------------------------------------------------------------------
    // 自动到点
    // ------------------------------------------------------------------

    private suspend fun advanceLocked(now: LocalDateTime, resumeBlocked: Boolean): AttendanceRunOutcome {
        val today = now.toLocalDate()
        val window = ledger.loadAround(today)
        if (window is SeatLedgerWindow.Corrupt) {
            notify(SeatNotificationComposer.ledgerCorrupt(window.date, window.reason))
            return AttendanceRunOutcome.NeedsHuman("预约账本损坏，未执行签到")
        }
        val records = (window as SeatLedgerWindow.Loaded).records
        val snapshots = snapshotStore.loadAround(today)
        val dates = (records.keys + snapshots.keys).distinct().sorted()
        val outcomes = mutableListOf<AttendanceRunOutcome>()

        for (date in dates) {
            val record = records[date]
            val initialSnapshot = snapshots[date]
            val initialMerged = SeatOfficialSnapshotStore.mergeCandidates(
                date = date,
                ledgerSegments = record?.segments.orEmpty(),
                ledgerAttendance = record?.attendance.orEmpty(),
                snapshot = initialSnapshot,
            )
            var ctx = DayAttendanceContext(date, record, initialMerged, read, snapshotStore, now)
            val baseGroups = SeatAttendancePlanner.groups(initialMerged.segments, initialMerged.attendance)
            if (baseGroups.none { needsAutoWork(it, now, resumeBlocked) }) continue

            // 若有需要读取校方列表的动作，先读一次并合并快照中新出现的待履约预约（#116 A1）。
            val groups = if (baseGroups.any { needsOfficialRead(it, now) }) {
                val fresh = ctx.reservations(date)
                if (fresh is SeatReservationsResult.Success && fresh.completePage && fresh.date == date) {
                    val refreshedMerged = SeatOfficialSnapshotStore.mergeCandidates(
                        date = date,
                        ledgerSegments = record?.segments.orEmpty(),
                        ledgerAttendance = record?.attendance.orEmpty(),
                        snapshot = snapshotStore.load(date),
                    )
                    ctx = DayAttendanceContext(date, record, refreshedMerged, read, snapshotStore, now, initialList = fresh)
                    SeatAttendancePlanner.groups(refreshedMerged.segments, refreshedMerged.attendance)
                } else {
                    baseGroups
                }
            } else {
                baseGroups
            }

            for (group in groups) {
                if (!needsAutoWork(group, now, resumeBlocked)) continue
                checkInEngine.handleCheckIn(ctx, group, groups, now, manual = false)?.let { update ->
                    ctx.apply(group, groups, update)
                    outcomes += update.outcome
                }
                if (!ctx.merged.isOfficialOnly(group)) {
                    checkOutObserver.handleCheckOut(ctx, group, groups, now)?.let { update ->
                        ctx.apply(group, groups, update)
                        outcomes += update.outcome
                    }
                }
            }
            persist(ctx, now)
            ctx.notes.forEach { notify(it) }
        }
        return pickOutcome(outcomes)
    }

    // ------------------------------------------------------------------
    // 页面手动入口
    // ------------------------------------------------------------------

    private suspend fun checkInNowLocked(now: LocalDateTime, target: SeatCheckInTarget): SeatManualCheckInOutcome {
        val today = now.toLocalDate()
        val window = ledger.loadAround(today)
        if (window is SeatLedgerWindow.Corrupt) {
            notify(SeatNotificationComposer.ledgerCorrupt(window.date, window.reason))
            return SeatManualCheckInOutcome.Failed(null, null, null, "预约账本损坏，无法签到")
        }
        val records = (window as SeatLedgerWindow.Loaded).records
        val snapshot = snapshotStore.load(target.date)
        val record = records[target.date]
        val merged = SeatOfficialSnapshotStore.mergeCandidates(
            date = target.date,
            ledgerSegments = record?.segments.orEmpty(),
            ledgerAttendance = record?.attendance.orEmpty(),
            snapshot = snapshot,
        )
        val ctx = DayAttendanceContext(target.date, record, merged, read, snapshotStore, now)
        val groups = SeatAttendancePlanner.groups(merged.segments, merged.attendance)
        val group = groups.firstOrNull { target.identity.matches(it) }
            ?: return SeatManualCheckInOutcome.NotNeeded("当前没有可签到的预约")

        val slot = groupRangeText(group)
        val inWindow = SeatAttendancePlanner.checkInWindow(group)
        if (inWindow.isPending(now)) {
            return SeatManualCheckInOutcome.OutOfWindow(
                group.date, group.seat, slot, "还没到签到窗口，稍后再试",
            )
        }
        if (inWindow.isExpired(now) || group.checkInStatus == CheckInStatus.MISSED) {
            return SeatManualCheckInOutcome.OutOfWindow(
                group.date, group.seat, slot, "签到窗口已过（${inWindow.formatClock()}）",
            )
        }
        if (group.checkInStatus == CheckInStatus.CHECKED_IN) {
            return SeatManualCheckInOutcome.NotNeeded("已签到，无需重复签到")
        }
        if (group.checkInStatus == CheckInStatus.CHECK_IN_FAILED) {
            val detail = ctx.detailOf(group) ?: "此前签到失败"
            return SeatManualCheckInOutcome.Failed(group.date, group.seat, slot, detail)
        }
        if (group.checkInStatus == CheckInStatus.CHECKED_IN_UNVERIFIED) {
            val detail = ctx.detailOf(group) ?: "签到请求已提交，窗口内正在核验校方记录"
            return SeatManualCheckInOutcome.Unverified(group.date, group.seat, slot, detail)
        }

        val update = checkInEngine.handleCheckIn(ctx, group, groups, now, manual = true)
            ?: return SeatManualCheckInOutcome.NotNeeded("当前没有需要立即执行的签到")
        ctx.apply(group, groups, update)
        persist(ctx, now)
        ctx.notes.forEach { notify(it) }

        val entry = update.entry
        val detail = entry.checkInDetail?.takeIf { it.isNotBlank() }
        return when (entry.checkInStatus) {
            CheckInStatus.CHECKED_IN -> SeatManualCheckInOutcome.CheckedIn(
                group.date, group.seat, slot, detail ?: "校方记录已确认签到",
            )
            CheckInStatus.CHECKED_IN_UNVERIFIED -> SeatManualCheckInOutcome.Unverified(
                group.date, group.seat, slot, detail ?: "签到结果待核验",
            )
            CheckInStatus.OFFICIAL_ACTION_REQUIRED, CheckInStatus.STATUS_UNKNOWN -> when (update.alertReason) {
                SeatCheckInEngine.AttendanceAlertReason.SESSION_EXPIRED ->
                    SeatManualCheckInOutcome.SessionExpired(
                        group.date, group.seat, slot, detail ?: "超星登录已过期，请重新登录后重试",
                    )
                SeatCheckInEngine.AttendanceAlertReason.RISK_BLOCKED ->
                    SeatManualCheckInOutcome.RiskBlocked(
                        group.date, group.seat, slot, detail ?: "遇到安全验证，请打开学习通处理后再试",
                    )
                else -> SeatManualCheckInOutcome.Failed(
                    group.date, group.seat, slot, detail ?: "需要按校方提示处理",
                )
            }
            CheckInStatus.CHECK_IN_FAILED -> SeatManualCheckInOutcome.Failed(
                group.date, group.seat, slot, detail ?: "签到失败",
            )
            CheckInStatus.MISSED -> SeatManualCheckInOutcome.OutOfWindow(
                group.date, group.seat, slot, "签到窗口已过",
            )
            else -> {
                val retry = update.outcome as? AttendanceRunOutcome.RetryLater
                SeatManualCheckInOutcome.RetryableFailed(
                    date = group.date,
                    seat = group.seat,
                    timeRange = slot,
                    message = detail ?: retry?.reason ?: "签到未完成，请稍后重试",
                    retryAt = retry?.retryAt,
                )
            }
        }
    }

    private fun needsAutoWork(group: SeatAttendanceGroup, now: LocalDateTime, resumeBlocked: Boolean): Boolean =
        checkInEngine.needsAutoWork(group, now, resumeBlocked) || checkOutObserver.needsAutoWork(group, now)

    private fun needsOfficialRead(group: SeatAttendanceGroup, now: LocalDateTime): Boolean =
        checkInEngine.needsOfficialRead(group, now) || checkOutObserver.needsOfficialRead(group, now)

    private fun persist(ctx: DayAttendanceContext, now: LocalDateTime) {
        val record = ctx.ledgerRecord
        if (record != null && (ctx.ledgerChanged || ctx.cancellations.isNotEmpty())) {
            ledger.save(
                record.copy(
                    attendance = ctx.attendance,
                    segments = record.segments.map {
                        if (it in ctx.cancellations) it.copy(status = SegmentStatus.CANCELLED) else it
                    },
                    updatedAt = now,
                ),
            )
        }
        if (ctx.snapshotChanged) {
            snapshotStore.saveAttendance(ctx.date, ctx.officialAttendance, now)
        }
    }

    private fun pickOutcome(outcomes: List<AttendanceRunOutcome>): AttendanceRunOutcome =
        outcomes.firstOrNull { it is AttendanceRunOutcome.CheckedIn }
            ?: outcomes.firstOrNull { it is AttendanceRunOutcome.CheckedOut }
            ?: outcomes.firstOrNull { it is AttendanceRunOutcome.RetryLater }
            ?: outcomes.firstOrNull { it is AttendanceRunOutcome.Unverified }
            ?: outcomes.firstOrNull { it is AttendanceRunOutcome.Failed }
            ?: outcomes.firstOrNull { it is AttendanceRunOutcome.Missed }
            ?: outcomes.firstOrNull { it is AttendanceRunOutcome.NeedsHuman }
            ?: AttendanceRunOutcome.Idle("没有需要执行的签到 / 签退动作")
}
