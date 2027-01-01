package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.LineIcons
import edu.swun.aci.app.ui.app.LineSvgIcon
import edu.swun.aci.app.ui.app.motion.ReflowSlot
import edu.swun.aci.app.ui.app.motion.reflowSize
import edu.swun.aci.seat.*
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

internal enum class ReceiptTone { NEUTRAL, LIVE, OK, NOTICE, ERROR }
internal enum class ReceiptKind(val title: String, val tone: ReceiptTone, val blocksResubmit: Boolean = true) {
    SUBMITTING("正在提交预约", ReceiptTone.LIVE),
    CONFIRMED("预约成功", ReceiptTone.OK),
    EXPIRED("预约时段已结束", ReceiptTone.NEUTRAL, false),
    CANCELLED("预约已取消", ReceiptTone.NEUTRAL, false),
    NO_ACTIVE("没有仍有效的预约", ReceiptTone.NEUTRAL, false),
    PARTIAL("部分预约成功", ReceiptTone.NOTICE),
    UNVERIFIED("预约结果待核验", ReceiptTone.NOTICE),
    NEEDS_HUMAN("需要人工核对", ReceiptTone.NOTICE),
    UNREADABLE("本机记录无法读取", ReceiptTone.ERROR),
    ALREADY_RUNNING("已有预约正在提交", ReceiptTone.LIVE),
    NO_SEAT("没有约到座位", ReceiptTone.NEUTRAL, false),
    FAILED("预约失败", ReceiptTone.ERROR, false),
    DISABLED("未执行自动预约", ReceiptTone.NEUTRAL, false),
    QUERY_FAILED("未能完成查询", ReceiptTone.ERROR),
}
internal data class ReceiptSlot(val range: String, val label: String, val tone: ReceiptTone, val detail: String? = null)
internal data class ReceiptAttendanceRow(
    val range: String,
    val title: String,
    val detail: String,
    val tone: ReceiptTone,
    /** 只有窗口内且仍需签到的连续组才有：页面据此显示「立即签到」。 */
    val checkInTarget: SeatCheckInTarget? = null,
) {
    val canCheckInNow: Boolean get() = checkInTarget != null
}
internal data class SeatBookingReceiptUi(
    val kind: ReceiptKind,
    val date: LocalDate?,
    val dateLabel: String?,
    val roomLabel: String?,
    val seatLabel: String?,
    val summary: String,
    val slots: List<ReceiptSlot>,
    val attendanceRows: List<ReceiptAttendanceRow>,
    val requiresReconciliation: Boolean,
) {
    val title: String get() = if (kind == ReceiptKind.CONFIRMED && requiresReconciliation) "预约已确认 · 待收尾" else kind.title
    val blocksResubmit: Boolean get() = requiresReconciliation || kind.blocksResubmit
    val showOnFinder: Boolean get() = kind != ReceiptKind.EXPIRED || requiresReconciliation
    fun isInactiveHistory(hasCurrentAttempt: Boolean): Boolean =
        !requiresReconciliation && (kind == ReceiptKind.CANCELLED || (kind == ReceiptKind.NO_ACTIVE && !hasCurrentAttempt))
}

private fun dateLabel(date: LocalDate, today: LocalDate): String {
    val relative = when (date) { today -> "今天 · "; today.plusDays(1) -> "明天 · "; else -> "" }
    return "${relative}${date.monthValue}月${date.dayOfMonth}日"
}

/** Projection only: never write a school response back into the booking or attendance ledger here. */
private data class ReceiptProof(
    val segment: ReservationSegment,
    val official: SeatReservationRecord? = null,
    val deviceOnly: Boolean = false,
)

private fun ReservationSegment.proof(book: SeatRecordBook?, currentProofRequired: Boolean): ReceiptProof {
    if (status != SegmentStatus.RESERVED && status != SegmentStatus.RESERVED_UNVERIFIED && status != SegmentStatus.CANCELLED)
        return ReceiptProof(this)
    val row = book?.verifiedReceiptRow(this)
    return when {
        row?.isCancelledStatus == true -> ReceiptProof(copy(status = SegmentStatus.CANCELLED, failureReason = null), row)
        row != null && status != SegmentStatus.CANCELLED -> ReceiptProof(copy(status = SegmentStatus.RESERVED, failureReason = null), row)
        row != null -> ReceiptProof(copy(status = SegmentStatus.RESERVED_UNVERIFIED), deviceOnly = true)
        status == SegmentStatus.RESERVED && (currentProofRequired || book != null) ->
            ReceiptProof(copy(status = SegmentStatus.RESERVED_UNVERIFIED), deviceOnly = true)
        else -> ReceiptProof(this)
    }
}

private fun ReservationSegment.isSameSlot(other: ReservationSegment) =
    date == other.date && room.id == other.room.id && seat == other.seat &&
        startMinute == other.startMinute && endMinute == other.endMinute

private fun DayPlan.describes(request: DayPlan): Boolean =
    date == request.date && room.id == request.room.id && seat == request.seat && studyPeriod == request.studyPeriod &&
        segments.isNotEmpty() && segments.size == request.segments.size &&
        request.segments.all { wanted -> segments.count { it.isSameSlot(wanted) } == 1 }

/** A selected candidate is not an accepted booking, even if a previous run chose the same seat. */
internal fun bookingReceipt(
    attempt: DayPlan? = null,
    outcome: BookingRunOutcome? = null,
    ledger: SeatTodayResult? = null,
    attendance: SeatAttendanceStatus? = null,
    submitting: Boolean = false,
    now: LocalDateTime,
    attemptStartedAt: LocalDateTime? = null,
    officialBook: SeatRecordBook? = null,
    requireOfficialEvidence: Boolean = false,
): SeatBookingReceiptUi? {
    val record = (ledger as? SeatTodayResult.Present)?.record
    val historical = !submitting && outcome == null && attempt == null
    if (historical && record == null && ledger !is SeatTodayResult.Corrupt) return null
    val claimed = outcome as? BookingRunOutcome.Planned
    val returnedPlan = claimed?.plan?.takeIf { it.date == claimed.date && (attempt == null || it.describes(attempt)) }
    val plan = if (historical) record?.toPlan() else returnedPlan ?: attempt
    val date = plan?.date ?: when (outcome) {
        is BookingRunOutcome.NoSeat -> outcome.date
        is BookingRunOutcome.Disabled -> outcome.date
        is BookingRunOutcome.QueryFailed -> outcome.date
        else -> null
    }
    // A ledger read runs independently of submission. Never graft its old successes onto a new attempt.
    val interruptedRecord = record?.takeIf {
        outcome is BookingRunOutcome.NeedsHuman && attempt != null && attemptStartedAt != null &&
            !it.updatedAt.isBefore(attemptStartedAt) && it.status == SeatLedgerRunStatus.NEEDS_HUMAN &&
            it.date == attempt.date && it.room.id == attempt.room.id && it.seat == attempt.seat &&
            it.studyPeriod == attempt.studyPeriod
    }?.let { saved ->
        val scoped = saved.segments.filter { seg -> attempt!!.segments.any { requested ->
            seg.isSameSlot(requested)
        } }
        saved.copy(segments = scoped, uncovered = saved.uncovered.filter { gap ->
            gap.startMinute >= attempt!!.studyPeriod.startMinute && gap.endMinute <= attempt.studyPeriod.endMinute
        }).takeIf { scoped.isNotEmpty() }
    }
    val persisted = record?.toPlan()?.let { day ->
        if (returnedPlan == null) day else day.copy(segments = day.segments.filter { saved ->
            returnedPlan.segments.any { it.isSameSlot(saved) }
        }, uncovered = day.uncovered.filter { gap -> gap.startMinute >= returnedPlan.studyPeriod.startMinute &&
            gap.endMinute <= returnedPlan.studyPeriod.endMinute })
    }
    val sameReservation = returnedPlan != null && persisted != null &&
        returnedPlan.date == persisted.date && returnedPlan.room.id == persisted.room.id &&
        returnedPlan.seat == persisted.seat && returnedPlan.studyPeriod == persisted.studyPeriod &&
        returnedPlan.segments.size == persisted.segments.size &&
        returnedPlan.segments.zip(persisted.segments).all { (result, saved) ->
            result.isSameSlot(saved) &&
                (if (!result.reserveId.isNullOrBlank()) result.reserveId == saved.reserveId
                 else saved.reserveId.isNullOrBlank() && attemptStartedAt != null && !record.updatedAt.isBefore(attemptStartedAt)) &&
                (result.status != SegmentStatus.RESERVED || saved.status in setOf(SegmentStatus.RESERVED, SegmentStatus.CANCELLED))
        } && returnedPlan.segments.isNotEmpty()
    val evidence = when {
        submitting -> null
        sameReservation -> persisted
        outcome is BookingRunOutcome.Planned -> returnedPlan
        interruptedRecord != null -> interruptedRecord.toPlan()
        historical -> plan
        else -> null
    }
    val proofs = evidence?.segments.orEmpty().map { it.proof(officialBook, historical || requireOfficialEvidence) }
    val segments = proofs.map { it.segment }
    val finished = proofs.filter { it.official?.isFinishedStatus == true }.map { it.segment }.toSet()
    val confirmed = segments.count { it.status == SegmentStatus.RESERVED }
    val cancelled = segments.count { it.status == SegmentStatus.CANCELLED }
    val unknown = segments.count { it.status == SegmentStatus.SUBMITTING || it.status == SegmentStatus.RESERVED_UNVERIFIED }
    val allFailed = segments.isNotEmpty() && segments.all { it.status == SegmentStatus.FAILED || it.status == SegmentStatus.UNCOVERED }
    fun elapsed(segment: ReservationSegment): Boolean =
        !now.isBefore(segment.date.atStartOfDay().plusMinutes(segment.endMinute.toLong()))
    // Expiration is only a presentation fact. It is not a school checkout, cancellation or no-show result.
    val hasElapsedBooking = segments.isNotEmpty() && (confirmed > 0 || unknown > 0) && segments.all { elapsed(it) || it in finished }
    val interrupted = outcome is BookingRunOutcome.NeedsHuman || historical && record?.status == SeatLedgerRunStatus.NEEDS_HUMAN
    val coveredAttempt = attempt == null || attempt.segments.all { wanted -> proofs.any { proof ->
        proof.segment.isSameSlot(wanted)
    } }
    val interruptionPending = interrupted && !(proofs.isNotEmpty() && proofs.all { it.official != null } && coveredAttempt)
    val kind = when {
        submitting -> ReceiptKind.SUBMITTING
        outcome == BookingRunOutcome.AlreadyRunning -> ReceiptKind.ALREADY_RUNNING
        hasElapsedBooking -> ReceiptKind.EXPIRED
        interruptionPending && confirmed > 0 -> ReceiptKind.PARTIAL
        interruptionPending && outcome is BookingRunOutcome.NeedsHuman -> ReceiptKind.NEEDS_HUMAN
        outcome is BookingRunOutcome.Disabled -> ReceiptKind.DISABLED
        outcome is BookingRunOutcome.NoSeat -> ReceiptKind.NO_SEAT
        outcome is BookingRunOutcome.QueryFailed -> ReceiptKind.QUERY_FAILED
        historical && ledger is SeatTodayResult.Corrupt -> ReceiptKind.UNREADABLE
        interruptionPending && confirmed == 0 -> ReceiptKind.NEEDS_HUMAN
        confirmed > 0 && confirmed == segments.size && evidence?.uncovered.isNullOrEmpty() -> ReceiptKind.CONFIRMED
        confirmed > 0 -> ReceiptKind.PARTIAL
        cancelled > 0 && cancelled == segments.size -> ReceiptKind.CANCELLED
        unknown > 0 -> ReceiptKind.UNVERIFIED
        cancelled > 0 && segments.all { it.status in setOf(SegmentStatus.CANCELLED, SegmentStatus.FAILED, SegmentStatus.UNCOVERED) } -> ReceiptKind.NO_ACTIVE
        historical && record?.status == SeatLedgerRunStatus.NO_SEAT -> ReceiptKind.NO_SEAT
        allFailed -> ReceiptKind.FAILED
        else -> ReceiptKind.UNVERIFIED
    }
    val localBlock = record?.takeIf { it.date == date }?.manualBookingAdmission?.blockReason
    val summary = when (kind) {
        ReceiptKind.SUBMITTING -> "正在等待学校返回结果，请勿重复提交。"
        ReceiptKind.CONFIRMED -> if (localBlock == null) "" else
            "学校已确认时段；本机上次提交仍待处理，暂不能添加时段。"
        ReceiptKind.EXPIRED -> if (finished.isNotEmpty() && segments.all { it in finished }) "学校记录显示预约已结束。" else "这是历史预约，原预约时段已过。实际签到、签退或违约结果以学习通预约记录为准。"
        ReceiptKind.CANCELLED -> if (proofs.isNotEmpty() && proofs.all { it.official?.isCancelledStatus == true })
            "学校记录已确认取消，无需为已取消的时段签到。"
        else "本机记录显示已取消；最新学校状态以学习通预约记录为准。"
        ReceiptKind.NO_ACTIVE -> "部分时段已取消，其他时段未约成。"
        ReceiptKind.PARTIAL -> "${confirmed} 段已确认" + when {
            interruptionPending ->
                "，其余时段需到学习通核对，请勿重复预约。"
            cancelled > 0 && unknown > 0 -> "，${cancelled} 段已取消；另有 ${unknown} 段待核对。"
            cancelled > 0 -> "，${cancelled} 段已取消。"
            unknown > 0 -> "，${unknown} 段待核验。请先核对，不要重复预约。"
            segments.any { it.status == SegmentStatus.PLANNED } -> "，其余待确认。"
            else -> "，其余时段未约到。"
        }
        ReceiptKind.UNVERIFIED -> "请先在学习通「我的预约」核对，不要重复提交。"
        ReceiptKind.UNREADABLE -> "请在学习通「我的预约」核对后再安排座位。"
        ReceiptKind.ALREADY_RUNNING -> "此次没有重复提交。请稍后刷新记录。"
        ReceiptKind.NEEDS_HUMAN -> listOfNotNull((outcome as? BookingRunOutcome.NeedsHuman)?.reason
            ?: record?.message, "请先核对学习通「我的预约」，不要重复提交。").distinct().joinToString(" ")
        ReceiptKind.NO_SEAT -> (outcome as? BookingRunOutcome.NoSeat)?.reason?.message ?: "当前没有可用座位，可调整时段再查。"
        ReceiptKind.FAILED -> "所列时段没有预约成功。"
        ReceiptKind.DISABLED -> "自动预约未开启，本次没有提交。"
        ReceiptKind.QUERY_FAILED -> (outcome as? BookingRunOutcome.QueryFailed)?.message ?: "请先核对学校预约记录。"
    }
    val rows = buildList<Pair<Int, ReceiptSlot>> {
        if (evidence == null && plan != null) {
            plan.segments.forEach { add(it.startMinute to ReceiptSlot(it.timeRangeText, "所选时段", ReceiptTone.NEUTRAL)) }
        } else {
            proofs.forEach { proof ->
                val segment = proof.segment
                val (label, tone) = when (segment.status) {
                    SegmentStatus.RESERVED -> if (segment in finished) "校方已结束" to ReceiptTone.NEUTRAL else if (elapsed(segment)) "时段已过" to ReceiptTone.NEUTRAL else "已确认" to ReceiptTone.OK
                    SegmentStatus.CANCELLED -> "已取消" to ReceiptTone.NEUTRAL
                    SegmentStatus.RESERVED_UNVERIFIED, SegmentStatus.SUBMITTING -> if (elapsed(segment)) "时段已过 · 待核验" to ReceiptTone.NOTICE else (if (proof.deviceOnly) "本机待核验" else "待核验") to ReceiptTone.NOTICE
                    SegmentStatus.PLANNED -> "未确认" to ReceiptTone.NEUTRAL
                    SegmentStatus.FAILED -> "失败" to ReceiptTone.ERROR
                    SegmentStatus.UNCOVERED -> "未覆盖" to ReceiptTone.NEUTRAL
                }
                val detail = listOfNotNull(
                    "${segment.room.name} · ${segment.seat} 号".takeIf { segment.room != plan?.room || segment.seat != plan.seat },
                    segment.failureReason?.takeIf(String::isNotBlank),
                ).joinToString(" · ").ifEmpty { null }
                add(segment.startMinute to ReceiptSlot(segment.timeRangeText, label, tone, detail))
            }
            evidence?.uncovered.orEmpty().forEach { gap ->
                if (segments.none { it.startMinute == gap.startMinute && it.endMinute == gap.endMinute &&
                        it.status in setOf(SegmentStatus.FAILED, SegmentStatus.UNCOVERED, SegmentStatus.CANCELLED) }) {
                    add(gap.startMinute to ReceiptSlot(gap.timeRangeText, "未覆盖", ReceiptTone.NEUTRAL, gap.reason.label))
                }
            }
        }
    }.sortedBy { it.first }.map { it.second }

    val attendanceRows = when {
        kind == ReceiptKind.EXPIRED || confirmed == 0 -> emptyList()
        attendance is SeatAttendanceStatus.Corrupt -> listOf(ReceiptAttendanceRow("", "签到记录无法读取",
            "到馆后在学校页面核对签到状态。", ReceiptTone.NOTICE))
        proofs.any { it.official != null } -> proofs.filter {
            it.segment.status == SegmentStatus.RESERVED && it.segment !in finished && it.official != null
        }.flatMap { proof ->
            val row = requireNotNull(proof.official)
            if (row.isCheckedInStatus) listOf(ReceiptAttendanceRow(proof.segment.timeRangeText, row.statusLabel,
                "学习通本次返回的签到状态。", ReceiptTone.LIVE))
            else {
                val existing = (attendance as? SeatAttendanceStatus.Present)?.findGroupFor(proof.segment)
                if (existing != null) listOf(attendanceReceiptRow(existing))
                else SeatAttendancePlanner.project(listOf(proof.segment), emptyList(), now).map(::attendanceReceiptRow)
            }
        }
        record != null && (historical || sameReservation || interruptedRecord != null) && evidence != null ->
            // Use only the matched receipt's segments, never the whole day for a fresh request.
            SeatAttendancePlanner.project(segments, record.attendance, now).map(::attendanceReceiptRow)
        else -> SeatAttendancePlanner.project(segments, emptyList(), now).map { view ->
            ReceiptAttendanceRow(
                range = view.timeRangeText,
                title = if (view.canCheckInNow) "签到窗口开放" else "签到状态待核对",
                detail = if (view.canCheckInNow) {
                    "${referenceWindow(view, checkIn = true)}。可点「立即签到」；应用也会在窗口内自动尝试。"
                } else {
                    "${referenceWindow(view, checkIn = true)}。到窗口内会自动签到，也可在学习通核对状态。"
                },
                tone = if (view.canCheckInNow) ReceiptTone.LIVE else ReceiptTone.NEUTRAL,
                checkInTarget = view.checkInTarget(),
            )
        }
    }
    val requiresReconciliation = localBlock != null || when (kind) {
        ReceiptKind.SUBMITTING, ReceiptKind.UNVERIFIED, ReceiptKind.NEEDS_HUMAN,
        ReceiptKind.UNREADABLE, ReceiptKind.ALREADY_RUNNING -> true
        ReceiptKind.PARTIAL -> unknown > 0 || interruptionPending
        else -> false
    }
    val summaryWithLocalGuard = if (localBlock != null && kind in setOf(ReceiptKind.EXPIRED, ReceiptKind.CANCELLED, ReceiptKind.NO_ACTIVE))
        "$summary 本机提交仍待处理，暂不能添加时段。" else summary
    return SeatBookingReceiptUi(kind, date, date?.let { dateLabel(it, now.toLocalDate()) }, plan?.room?.name,
        plan?.seat?.takeIf(String::isNotBlank), summaryWithLocalGuard, rows, attendanceRows, requiresReconciliation)
}

// A separate, evidence-based status. Never use the booking receipt or an elapsed timer as proof of attendance.
internal fun attendanceReceiptRow(view: SeatAttendanceGroupView): ReceiptAttendanceRow {
    val detailFromLedger = view.detail?.takeIf { it.isNotBlank() }
    val (title, detail, tone) = when {
        view.checkOutStatus == CheckOutStatus.CHECKED_OUT ->
            Triple("预约已结束", "校方记录显示此时段已结束。", ReceiptTone.OK)
        view.checkOutStatus == CheckOutStatus.CHECKED_OUT_UNVERIFIED ->
            Triple("签退待核验", "尚未确认签退成功，请核对学校记录。", ReceiptTone.NOTICE)
        view.checkInStatus == CheckInStatus.CHECKED_IN && view.checkOutStatus == CheckOutStatus.OFFICIAL_ACTION_REQUIRED ->
            Triple("已签到 · 待签退", "离馆时请按校方提示办理签退。", ReceiptTone.LIVE)
        view.checkInStatus == CheckInStatus.CHECKED_IN && view.checkOutStatus == CheckOutStatus.STATUS_UNKNOWN ->
            Triple("已签到 · 签退待核对", "请在学习通查看签退状态。", ReceiptTone.NOTICE)
        view.checkInStatus == CheckInStatus.CHECKED_IN && view.checkOutStatus == CheckOutStatus.WINDOW_OPEN ->
            Triple("已签到 · 签退提醒", "离馆时按学校现场要求办理。", ReceiptTone.LIVE)
        view.checkInStatus == CheckInStatus.CHECKED_IN && view.checkOutStatus == CheckOutStatus.CHECK_OUT_FAILED ->
            Triple("已签到 · 签退失败", "请在学校页面核对签退状态。", ReceiptTone.ERROR)
        view.checkInStatus == CheckInStatus.CHECKED_IN && view.checkOutStatus == CheckOutStatus.MISSED ->
            Triple("已签到 · 签退待核对", "签退参考时段已过，请核对学校记录。", ReceiptTone.NOTICE)
        view.checkInStatus == CheckInStatus.CHECKED_IN ->
            Triple("已签到", detailFromLedger ?: "校方记录已确认签到。", ReceiptTone.OK)
        view.checkInStatus == CheckInStatus.CHECKED_IN_UNVERIFIED ->
            Triple("签到待核验", detailFromLedger ?: "签到请求已提交，尚未确认成功；窗口内继续核验，无需重复提交。", ReceiptTone.NOTICE)
        view.checkInStatus == CheckInStatus.CHECK_IN_FAILED ->
            Triple("签到失败", detailFromLedger ?: "请核对学校记录；已到馆但无法办理时请联系馆员。", ReceiptTone.ERROR)
        view.checkInStatus == CheckInStatus.OFFICIAL_ACTION_REQUIRED ->
            Triple("待按校方提示", detailFromLedger ?: "校方记录仍待履约或需要你处理：请点「立即签到」重试，或打开学习通处理。", ReceiptTone.NOTICE)
        view.checkInStatus == CheckInStatus.STATUS_UNKNOWN ->
            Triple("签到状态待核对", detailFromLedger ?: "尚未核实校方签到状态，请查看学习通，必要时联系馆员。", ReceiptTone.NOTICE)
        view.checkInStatus == CheckInStatus.MISSED ->
            Triple("已错过签到", detailFromLedger ?: "签到窗口已过，本机没有签到成功记录。请核对学习通，可能违约。", ReceiptTone.ERROR)
        view.checkInStatus == CheckInStatus.WINDOW_OPEN ->
            Triple("签到窗口开放", "可点「立即签到」；应用也会在窗口内自动尝试。", ReceiptTone.LIVE)
        else -> Triple("等待签到", "在签到窗口内会自动签到；窗口开放后也可以点「立即签到」。", ReceiptTone.NEUTRAL)
    }
    val window = when {
        view.checkOutStatus == CheckOutStatus.CHECKED_OUT -> null
        view.checkInStatus == CheckInStatus.CHECKED_IN -> referenceWindow(view, checkIn = false)
        else -> referenceWindow(view, checkIn = true)
    }
    return ReceiptAttendanceRow(
        range = view.timeRangeText,
        title = title,
        detail = listOfNotNull(window, detail).joinToString("。"),
        tone = tone,
        checkInTarget = view.checkInTarget(),
    )
}

private val receiptTime = DateTimeFormatter.ofPattern("HH:mm")

private fun referenceWindow(view: SeatAttendanceGroupView, checkIn: Boolean): String {
    // Ask the domain for the window; this receipt does not define the school's policy.
    val window = if (checkIn) view.checkInReferenceWindow else view.checkOutReferenceWindow
    fun wallClock(minute: Int): String {
        val at = SeatAttendancePlanner.minuteOfDay(view.date, minute)
        val prefix = if (at.toLocalDate() == view.date) "" else "${at.monthValue}月${at.dayOfMonth}日 "
        return prefix + at.format(receiptTime)
    }
    return if (checkIn) "签到窗口：${wallClock(window.startMinute)}–${wallClock(window.endMinute)}"
    else "签退参考：${wallClock(window.startMinute)}–${wallClock(window.endMinute)}"
}

private val ReceiptTone.ink: Color get() = when (this) {
    ReceiptTone.OK -> AppColors.OkInk
    ReceiptTone.NOTICE -> AppColors.WarnInk
    ReceiptTone.LIVE -> AppColors.LiveInk
    ReceiptTone.ERROR -> AppColors.BadInk
    ReceiptTone.NEUTRAL -> AppColors.Ink2
}
private val ReceiptTone.tint: Color get() = when (this) {
    ReceiptTone.OK -> AppColors.OkBg
    ReceiptTone.NOTICE -> AppColors.WarnBg
    ReceiptTone.LIVE -> AppColors.LiveBg
    ReceiptTone.ERROR -> AppColors.BadBg
    ReceiptTone.NEUTRAL -> AppColors.Cell
}
private val ReceiptTone.icon: String get() = when (this) {
    ReceiptTone.OK -> "M4.5 12.5l5 5L20 6.8"
    ReceiptTone.NOTICE -> "M12 4v9M12 17v1"
    ReceiptTone.ERROR -> LineIcons.CLOSE
    else -> LineIcons.CLOCK
}

private fun SeatManualCheckInOutcome.tone(): ReceiptTone = when (this) {
    is SeatManualCheckInOutcome.CheckedIn -> ReceiptTone.OK
    is SeatManualCheckInOutcome.Unverified,
    is SeatManualCheckInOutcome.SessionExpired,
    is SeatManualCheckInOutcome.RiskBlocked,
    is SeatManualCheckInOutcome.RetryableFailed,
    is SeatManualCheckInOutcome.OutOfWindow,
    -> ReceiptTone.NOTICE
    is SeatManualCheckInOutcome.Failed -> ReceiptTone.ERROR
    is SeatManualCheckInOutcome.NotNeeded,
    is SeatManualCheckInOutcome.Busy,
    -> ReceiptTone.NEUTRAL
}

@Composable
internal fun SeatBookingReceipt(
    receipt: SeatBookingReceiptUi,
    modifier: Modifier = Modifier,
    onRefresh: (() -> Unit)? = null,
    onOfficial: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    refreshing: Boolean = false,
    initiallyCollapsed: Boolean = false,
    onCheckIn: ((SeatCheckInTarget) -> Unit)? = null,
    checkInSubmitting: SeatCheckInTarget? = null,
    attendanceNotice: String? = null,
    checkInOutcome: SeatManualCheckInOutcome? = null,
) {
    SeatReceiptResumeRefresh(onRefresh)
    val tone = receipt.kind.tone
    val shape = RoundedCornerShape(18.dp)
    val reveal = rememberSaveable(initiallyCollapsed, receipt.date, receipt.roomLabel, receipt.seatLabel,
        receipt.kind, receipt.slots) { mutableStateOf(!initiallyCollapsed) }
    val hasDetails = receipt.roomLabel != null || receipt.slots.isNotEmpty() || receipt.attendanceRows.isNotEmpty() ||
        onRefresh != null || onOfficial != null || onDismiss != null
    Column(modifier.fillMaxWidth().clip(shape).background(AppColors.Card).border(1.dp, AppColors.Line, shape)
        .reflowSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(32.dp).background(tone.tint, CircleShape), contentAlignment = Alignment.Center) {
                if (receipt.kind == ReceiptKind.SUBMITTING) CircularProgressIndicator(
                    Modifier.size(18.dp), color = tone.ink, strokeWidth = 2.dp)
                else LineSvgIcon(tone.icon, tone.ink, size = 18.dp)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(listOfNotNull("预约回执", receipt.dateLabel).joinToString(" · "),
                    color = AppColors.Ink2, fontSize = 12.sp, lineHeight = 16.sp)
                Text(receipt.title, Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite },
                    color = AppColors.Ink, fontWeight = FontWeight.Bold, fontSize = 19.sp, lineHeight = 24.sp)
            }
        }
        if (receipt.summary.isNotBlank()) Text(receipt.summary, color = AppColors.Ink2, fontSize = 14.sp, lineHeight = 20.sp)
        if (initiallyCollapsed && hasDetails) {
            SeatAgendaAction(if (reveal.value) "收起时段明细" else "查看时段明细",
                if (reveal.value) "M6 15l6-6 6 6" else LineIcons.CHEVRON_DOWN, Modifier.fillMaxWidth()) {
                reveal.value = !reveal.value
            }
        }
        if (reveal.value) {
            if (receipt.roomLabel != null || receipt.slots.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AppColors.Cell)
                    .padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    receipt.roomLabel?.let { room ->
                        Column {
                            receipt.seatLabel?.let { seat ->
                                Text("${seat} 号", color = AppColors.Ink, fontSize = 17.sp, lineHeight = 22.sp,
                                    fontWeight = FontWeight.Bold)
                            }
                            Text(room, color = AppColors.Ink2, fontSize = 13.sp, lineHeight = 18.sp)
                        }
                    }
                    receipt.slots.forEachIndexed { index, slot ->
                        if (index > 0 || receipt.roomLabel != null) ReceiptRule()
                        Column {
                            SeatAdaptivePair(
                                leading = { m -> Text(slot.range, m, color = AppColors.Ink, fontSize = 15.sp,
                                    lineHeight = 21.sp, fontWeight = FontWeight.SemiBold) },
                                trailing = { m -> Text(slot.label, m, color = slot.tone.ink,
                                    fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium) })
                            slot.detail?.takeIf(String::isNotBlank)?.let {
                                Text(it, color = AppColors.Ink2, fontSize = 13.sp, lineHeight = 18.sp)
                            }
                        }
                    }
                }
            }
            if (receipt.attendanceRows.isNotEmpty()) {
                Text("到馆与签到", Modifier.semantics { heading() }, color = AppColors.Ink2,
                    fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold)
                receipt.attendanceRows.forEach { row ->
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.size(22.dp).background(row.tone.tint, CircleShape), contentAlignment = Alignment.Center) {
                                LineSvgIcon(row.tone.icon, row.tone.ink, size = 14.dp)
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(row.title, color = row.tone.ink, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
                                val prefix = if (receipt.attendanceRows.size > 1) "${row.range} · " else ""
                                Text(prefix + row.detail, color = AppColors.Ink2, fontSize = 13.sp, lineHeight = 18.sp)
                            }
                        }
                        val target = row.checkInTarget
                        ReflowSlot(visible = target != null && onCheckIn != null, modifier = Modifier.fillMaxWidth()) {
                            if (target != null && onCheckIn != null) {
                                val busy = checkInSubmitting != null
                                SeatAgendaAction(
                                    text = if (checkInSubmitting == target) "正在签到…" else "立即签到",
                                    icon = LineIcons.CLOCK,
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = !busy,
                                    onClick = { onCheckIn(target) },
                                )
                            }
                        }
                    }
                }
                val noticeText = checkInOutcome?.message ?: attendanceNotice
                val noticeTone = checkInOutcome?.tone() ?: ReceiptTone.NEUTRAL
                ReflowSlot(visible = !noticeText.isNullOrBlank(), modifier = Modifier.fillMaxWidth()) {
                    noticeText?.takeIf(String::isNotBlank)?.let { message ->
                        Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            color = noticeTone.ink, fontSize = 13.sp, lineHeight = 18.sp)
                    }
                }
            }
            if (receipt.kind != ReceiptKind.SUBMITTING) {
                onOfficial?.let { SeatAgendaAction("打开学校页面", LineIcons.DOOR, Modifier.fillMaxWidth(), onClick = it) }
                onRefresh?.let { refresh -> SeatAgendaAction(if (refreshing) "正在核对…" else "核对学校签到状态", LineIcons.CLOCK,
                    Modifier.fillMaxWidth(), enabled = !refreshing, onClick = refresh) }
                onDismiss?.let { TextButton(it, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("收起回执", color = AppColors.Ink2, fontSize = 13.sp)
                } }
            }
        }
    }
}

@Composable
private fun ReceiptRule() {
    Spacer(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
}

/** A closed booking is history, not the current finding workflow. Its full receipt lives in records. */
@Composable
internal fun SeatPastReceiptStrip(receipt: SeatBookingReceiptUi, onRecords: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(AppColors.Card).border(1.dp, AppColors.Line, shape)
        .clickable(role = Role.Button, onClick = onRecords).heightIn(min = 56.dp)
        .padding(horizontal = 12.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(28.dp).background(AppColors.Cell, CircleShape), contentAlignment = Alignment.Center) {
            LineSvgIcon(LineIcons.CLOCK, AppColors.Ink2, size = 17.dp)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(receipt.title, color = AppColors.Ink2, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            val first = receipt.slots.firstOrNull()?.range
            val extra = (receipt.slots.size - 1).takeIf { it > 0 }?.let { "另 $it 段" }
            Text(listOfNotNull(first, receipt.seatLabel?.let { "$it 号" }, extra).joinToString(" · ").ifEmpty { "查看历史记录" },
                color = AppColors.Ink3, fontSize = 12.sp)
        }
        LineSvgIcon(LineIcons.CHEVRON_RIGHT, AppColors.Ink3, size = 15.dp)
    }
}

@Composable
internal fun OfficialAppAction(unavailable: Boolean, onOpen: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(AppColors.Card).border(1.dp, AppColors.Line, shape)
        .padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("到馆办理", Modifier.semantics { heading() }, color = AppColors.Ink,
            fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold)
        SeatAgendaAction("打开学习通办理", LineIcons.DOOR, Modifier.fillMaxWidth(), onClick = onOpen)
        if (unavailable) Text("未能打开学习通，请在学习通「我的预约」办理。",
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = AppColors.WarnInk,
            fontSize = 13.sp, lineHeight = 18.sp)
        SeatArrivalSetup(reflowEnabled = false)
    }
}

/** A real return to the foreground triggers the receipt's existing read-only refresh. */
@Composable
internal fun SeatReceiptResumeRefresh(onRefresh: (() -> Unit)?) {
    val owner = LocalLifecycleOwner.current
    val refresh = rememberUpdatedState(onRefresh)
    DisposableEffect(owner) {
        var paused = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> paused = true
                Lifecycle.Event.ON_RESUME -> if (paused) {
                    paused = false
                    refresh.value?.invoke()
                }
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
}
