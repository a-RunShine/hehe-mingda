package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.Canvas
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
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
internal data class ReceiptAttendanceRow(val range: String, val title: String, val detail: String, val tone: ReceiptTone)
internal data class SeatBookingReceiptUi(
    val kind: ReceiptKind,
    val date: LocalDate?,
    val dateLabel: String?,
    val roomLabel: String?,
    val seatLabel: String?,
    val summary: String,
    val slots: List<ReceiptSlot>,
    val attendanceRows: List<ReceiptAttendanceRow>,
) {
    val title: String get() = kind.title
    val blocksResubmit: Boolean get() = kind.blocksResubmit
    val showOnFinder: Boolean get() = kind != ReceiptKind.EXPIRED
    fun isInactiveHistory(hasCurrentAttempt: Boolean): Boolean =
        kind == ReceiptKind.CANCELLED || (kind == ReceiptKind.NO_ACTIVE && !hasCurrentAttempt)
}

private fun dateLabel(date: LocalDate, today: LocalDate): String {
    val relative = when (date) { today -> "今天 · "; today.plusDays(1) -> "明天 · "; else -> "" }
    return "${relative}${date.monthValue}月${date.dayOfMonth}日"
}

/** A selected candidate is not an accepted booking, even if a previous run chose the same seat. */
internal fun bookingReceipt(
    attempt: DayPlan? = null,
    outcome: BookingRunOutcome? = null,
    ledger: SeatTodayResult? = null,
    attendance: SeatAttendanceStatus? = null,
    submitting: Boolean = false,
    now: LocalDateTime,
    attemptStartedAt: LocalDateTime? = null,
): SeatBookingReceiptUi? {
    val record = (ledger as? SeatTodayResult.Present)?.record
    val historical = !submitting && outcome == null && attempt == null
    if (historical && record == null && ledger !is SeatTodayResult.Corrupt) return null
    val plan = if (historical) record?.toPlan() else (outcome as? BookingRunOutcome.Planned)?.plan ?: attempt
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
            seg.date == requested.date && seg.room.id == requested.room.id && seg.seat == requested.seat &&
                seg.startMinute == requested.startMinute && seg.endMinute == requested.endMinute
        } }
        saved.copy(segments = scoped, uncovered = saved.uncovered.filter { gap ->
            gap.startMinute >= attempt!!.studyPeriod.startMinute && gap.endMinute <= attempt.studyPeriod.endMinute
        }).takeIf { scoped.isNotEmpty() }
    }
    val returnedPlan = (outcome as? BookingRunOutcome.Planned)?.plan
    val persisted = record?.toPlan()?.let { day ->
        if (returnedPlan == null) day else day.copy(segments = day.segments.filter { saved ->
            returnedPlan.segments.any { it.date == saved.date && it.seat == saved.seat &&
                it.room.id == saved.room.id && it.startMinute == saved.startMinute && it.endMinute == saved.endMinute }
        }, uncovered = day.uncovered.filter { gap -> gap.startMinute >= returnedPlan.studyPeriod.startMinute &&
            gap.endMinute <= returnedPlan.studyPeriod.endMinute })
    }
    val sameReservation = returnedPlan != null && persisted != null &&
        returnedPlan.date == persisted.date && returnedPlan.room.id == persisted.room.id &&
        returnedPlan.seat == persisted.seat && returnedPlan.studyPeriod == persisted.studyPeriod &&
        returnedPlan.segments.size == persisted.segments.size &&
        returnedPlan.segments.zip(persisted.segments).all { (result, saved) ->
            result.date == saved.date && result.room.id == saved.room.id && result.seat == saved.seat &&
                result.startMinute == saved.startMinute && result.endMinute == saved.endMinute &&
                (result.reserveId.isNullOrBlank() || result.reserveId == saved.reserveId) &&
                (result.status != SegmentStatus.RESERVED || saved.status in setOf(SegmentStatus.RESERVED, SegmentStatus.CANCELLED))
        } && (returnedPlan.segments.any { !it.reserveId.isNullOrBlank() } ||
            (attemptStartedAt != null && !record.updatedAt.isBefore(attemptStartedAt)))
    val evidence = when {
        submitting -> null
        sameReservation -> persisted
        outcome is BookingRunOutcome.Planned -> outcome.plan
        interruptedRecord != null -> interruptedRecord.toPlan()
        historical -> plan
        else -> null
    }
    val segments = evidence?.segments.orEmpty()
    val confirmed = segments.count { it.status == SegmentStatus.RESERVED }
    val cancelled = segments.count { it.status == SegmentStatus.CANCELLED }
    val unknown = segments.count { it.status == SegmentStatus.SUBMITTING || it.status == SegmentStatus.RESERVED_UNVERIFIED }
    val allFailed = segments.isNotEmpty() && segments.all { it.status == SegmentStatus.FAILED || it.status == SegmentStatus.UNCOVERED }
    fun elapsed(segment: ReservationSegment): Boolean =
        !now.isBefore(segment.date.atStartOfDay().plusMinutes(segment.endMinute.toLong()))
    // Expiration is only a presentation fact. It is not a school checkout, cancellation or no-show result.
    val hasElapsedBooking = segments.isNotEmpty() && (confirmed > 0 || unknown > 0) && segments.all(::elapsed)
    val kind = when {
        submitting -> ReceiptKind.SUBMITTING
        outcome == BookingRunOutcome.AlreadyRunning -> ReceiptKind.ALREADY_RUNNING
        hasElapsedBooking -> ReceiptKind.EXPIRED
        outcome is BookingRunOutcome.NeedsHuman && confirmed > 0 -> ReceiptKind.PARTIAL
        outcome is BookingRunOutcome.NeedsHuman -> ReceiptKind.NEEDS_HUMAN
        outcome is BookingRunOutcome.Disabled -> ReceiptKind.DISABLED
        outcome is BookingRunOutcome.NoSeat -> ReceiptKind.NO_SEAT
        outcome is BookingRunOutcome.QueryFailed -> ReceiptKind.QUERY_FAILED
        historical && ledger is SeatTodayResult.Corrupt -> ReceiptKind.UNREADABLE
        historical && record?.status == SeatLedgerRunStatus.NEEDS_HUMAN && confirmed == 0 -> ReceiptKind.NEEDS_HUMAN
        confirmed > 0 && confirmed == segments.size && evidence?.uncovered.isNullOrEmpty() -> ReceiptKind.CONFIRMED
        confirmed > 0 -> ReceiptKind.PARTIAL
        cancelled > 0 && cancelled == segments.size -> ReceiptKind.CANCELLED
        unknown > 0 -> ReceiptKind.UNVERIFIED
        cancelled > 0 && segments.all { it.status in setOf(SegmentStatus.CANCELLED, SegmentStatus.FAILED, SegmentStatus.UNCOVERED) } -> ReceiptKind.NO_ACTIVE
        historical && record?.status == SeatLedgerRunStatus.NO_SEAT -> ReceiptKind.NO_SEAT
        allFailed -> ReceiptKind.FAILED
        else -> ReceiptKind.UNVERIFIED
    }
    val summary = when (kind) {
        ReceiptKind.SUBMITTING -> "正在等待学校返回结果，请勿重复提交。"
        ReceiptKind.CONFIRMED -> ""
        ReceiptKind.EXPIRED -> "这是历史预约，原预约时段已过。实际签到、签退或违约结果以学习通预约记录为准。"
        ReceiptKind.CANCELLED -> "学校记录已确认取消，无需为已取消的时段签到。"
        ReceiptKind.NO_ACTIVE -> "部分时段已取消，其他时段未约成。"
        ReceiptKind.PARTIAL -> "${confirmed} 段已确认" + when {
            interruptedRecord != null || (historical && record?.status == SeatLedgerRunStatus.NEEDS_HUMAN) ->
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
            segments.forEach { segment ->
                val (label, tone) = when (segment.status) {
                    SegmentStatus.RESERVED -> if (elapsed(segment)) "时段已过" to ReceiptTone.NEUTRAL else "已确认" to ReceiptTone.OK
                    SegmentStatus.CANCELLED -> "已取消" to ReceiptTone.NEUTRAL
                    SegmentStatus.RESERVED_UNVERIFIED, SegmentStatus.SUBMITTING -> if (elapsed(segment)) "时段已过 · 待核验" to ReceiptTone.NOTICE else "待核验" to ReceiptTone.NOTICE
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
        record != null && (historical || sameReservation || interruptedRecord != null) && evidence != null ->
            // Use only the matched receipt's segments, never the whole day for a fresh request.
            SeatAttendancePlanner.project(evidence.segments, record.attendance, now).map(::attendanceReceiptRow)
        else -> SeatAttendancePlanner.project(segments, emptyList(), now).map { view ->
            ReceiptAttendanceRow(view.timeRangeText, "签到状态待核对",
                "${referenceWindow(view, checkIn = true)}。只确认了预约，到馆后按校方提示办理。", ReceiptTone.NEUTRAL)
        }
    }
    return SeatBookingReceiptUi(kind, date, date?.let { dateLabel(it, now.toLocalDate()) }, plan?.room?.name,
        plan?.seat?.takeIf(String::isNotBlank), summary, rows, attendanceRows)
}

// A separate, evidence-based status. Never use the booking receipt or an elapsed timer as proof of attendance.
internal fun attendanceReceiptRow(view: SeatAttendanceGroupView): ReceiptAttendanceRow {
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
            Triple("已签到", "此时段已有签到记录。", ReceiptTone.OK)
        view.checkInStatus == CheckInStatus.CHECKED_IN_UNVERIFIED ->
            Triple("签到待核验", "尚未确认签到成功，请核对学校记录。", ReceiptTone.NOTICE)
        view.checkInStatus == CheckInStatus.CHECK_IN_FAILED ->
            Triple("签到失败", "请核对学校记录；已到馆但无法办理时请联系馆员。", ReceiptTone.ERROR)
        view.checkInStatus == CheckInStatus.OFFICIAL_ACTION_REQUIRED ->
            Triple("到馆后签到", "校方记录仍待履约。到馆后按现场提示签到；不去请尽早尝试正常取消；如被拒，请联系图书馆老师。", ReceiptTone.NOTICE)
        view.checkInStatus == CheckInStatus.STATUS_UNKNOWN ->
            Triple("签到状态待核对", "尚未核实校方签到状态，请查看学习通，必要时联系馆员。", ReceiptTone.NOTICE)
        view.checkInStatus == CheckInStatus.MISSED ->
            Triple("签到状态待核对", "参考窗口已过，本机没有签到成功记录。请核对学习通。", ReceiptTone.NOTICE)
        view.checkInStatus == CheckInStatus.WINDOW_OPEN ->
            Triple("到馆后签到", "请到馆按现场提示签到；不去请尽早尝试正常取消；如被拒，请联系图书馆老师。", ReceiptTone.LIVE)
        else -> Triple("等待签到", "尚未到签到参考窗口。到馆后按学校要求办理。", ReceiptTone.NEUTRAL)
    }
    val window = when {
        view.checkOutStatus == CheckOutStatus.CHECKED_OUT -> null
        view.checkInStatus == CheckInStatus.CHECKED_IN -> referenceWindow(view, checkIn = false)
        else -> referenceWindow(view, checkIn = true)
    }
    return ReceiptAttendanceRow(view.timeRangeText, title, listOfNotNull(window, detail).joinToString("。"), tone)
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
    return "本机${if (checkIn) "签到" else "签退"}参考：${wallClock(window.startMinute)}–${wallClock(window.endMinute)}"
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

@Composable
internal fun SeatBookingReceipt(
    receipt: SeatBookingReceiptUi,
    modifier: Modifier = Modifier,
    onRefresh: (() -> Unit)? = null,
    onOfficial: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    refreshing: Boolean = false,
) {
    SeatReceiptResumeRefresh(onRefresh)
    val tone = receipt.kind.tone
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(AppColors.Card)) {
        Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("预约回执", color = AppColors.Ink3, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                receipt.dateLabel?.let { Text(" /  $it", color = AppColors.Ink2, fontSize = 12.sp) }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(36.dp).background(tone.tint, CircleShape), contentAlignment = Alignment.Center) {
                    if (receipt.kind == ReceiptKind.SUBMITTING) CircularProgressIndicator(
                        Modifier.size(20.dp), color = tone.ink, strokeWidth = 2.dp)
                    else LineSvgIcon(tone.icon, tone.ink, size = 21.dp)
                }
                Text(receipt.title, Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite },
                    color = AppColors.Ink, fontWeight = FontWeight.Bold, fontSize = 23.sp, lineHeight = 29.sp)
            }
            if (receipt.summary.isNotEmpty()) Text(receipt.summary, color = AppColors.Ink2, fontSize = 14.sp, lineHeight = 20.sp)
            if (receipt.roomLabel != null) Row(horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().background(AppColors.Cell,
                    RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 9.dp)) {
                if (receipt.seatLabel != null) Text("${receipt.seatLabel} 号", color = AppColors.Ink,
                    fontSize = 22.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold)
                Text(receipt.roomLabel, Modifier.weight(1f), color = AppColors.Ink2, fontSize = 14.sp, lineHeight = 19.sp)
            }
            receipt.slots.forEach { slot ->
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(slot.range, modifier = Modifier.weight(1f), color = AppColors.Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        Text(slot.label, color = slot.tone.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                    slot.detail?.let { Text(it, color = AppColors.Ink2, fontSize = 13.sp, lineHeight = 18.sp) }
                }
            }
        }
        if (receipt.attendanceRows.isNotEmpty()) {
            val divider = AppColors.Line
            Canvas(Modifier.fillMaxWidth().height(1.dp)) {
                drawLine(divider, Offset.Zero, Offset(size.width, 0f), strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())))
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                receipt.attendanceRows.forEach { row ->
                    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(24.dp).background(row.tone.tint, CircleShape), contentAlignment = Alignment.Center) {
                            LineSvgIcon(row.tone.icon, row.tone.ink, size = 15.dp)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(row.title, color = row.tone.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            val prefix = if (receipt.attendanceRows.size > 1) "${row.range} · " else ""
                            Text(prefix + row.detail, color = AppColors.Ink2, fontSize = 13.sp, lineHeight = 19.sp)
                        }
                    }
                }
            }
        }
        if (receipt.kind != ReceiptKind.SUBMITTING) {
            if (onOfficial != null) TextButton(onClick = onOfficial, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("打开学校页面", color = AppColors.PrimaryInk, fontWeight = FontWeight.SemiBold)
            }
            if (onDismiss != null || onRefresh != null) Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween) {
                onRefresh?.let { TextButton({ it() }, Modifier.heightIn(min = 48.dp), enabled = !refreshing) {
                    Text(if (refreshing) "正在核对…" else "核对学校签到状态",
                        color = if (refreshing) AppColors.Ink3 else AppColors.PrimaryInk, fontSize = 13.sp)
                } }
                onDismiss?.let { TextButton({ it() }, Modifier.heightIn(min = 48.dp)) {
                    Text("收起回执", color = AppColors.Ink2, fontSize = 13.sp)
                } }
            }
        }
    }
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
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        FinderLink("打开学习通办理") { onOpen() }
        Text(if (unavailable) "未检测到学习通或暂时无法打开，请手动进入学校预约平台。"
            else "到馆后按学习通「我的预约」提示办理，返回 Hehe 自动核验学校状态。",
            modifier = Modifier.padding(horizontal = 4.dp), color = AppColors.Ink2, fontSize = 12.sp, lineHeight = 17.sp)
        // The parent finder slot owns reflow here; don't animate the same height twice.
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
