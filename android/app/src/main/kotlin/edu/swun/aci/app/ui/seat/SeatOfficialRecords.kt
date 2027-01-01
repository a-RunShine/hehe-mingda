package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.LineIcons
import edu.swun.aci.app.ui.app.LineSvgIcon
import edu.swun.aci.app.ui.app.SubCard
import edu.swun.aci.app.ui.app.SubNote
import edu.swun.aci.app.ui.app.SubRow
import edu.swun.aci.app.ui.app.motion.ReflowSlot
import edu.swun.aci.seat.*
import java.time.LocalDate

private fun SeatReservationRecord.timeLabel(): String {
    val start = startMinute
    val end = endMinute
    return if (start != null && end != null && start in 0 until end && end <= SeatRules.MINUTES_PER_DAY)
        "${SeatRules.formatMinute(start)}–${SeatRules.formatMinute(end)}" else "时段未提供"
}

/** Entering this page, returning from the official app or refreshing makes one read-only list request. */
@Composable
internal fun SeatOfficialRecords(desk: SeatDesk, today: LocalDate, sessionRevision: Int, onConnect: () -> Unit,
    onBookObserved: (LocalDate, Int, SeatRecordBook?) -> Unit = { _, _, _ -> },
    onDateObserved: (LocalDate?) -> Unit = {}) {
    val report by rememberUpdatedState(onBookObserved)
    var revision by remember { mutableIntStateOf(0) }
    var book by remember(desk, today, sessionRevision, revision) { mutableStateOf<SeatRecordBook?>(null) }
    var failed by remember(desk, today, sessionRevision, revision) { mutableStateOf(false) }
    var date by remember(today) { mutableStateOf<LocalDate?>(today) }
    var chosen by remember(today) { mutableStateOf(false) }
    val reportDate by rememberUpdatedState(onDateObserved)
    LaunchedEffect(date) { reportDate(date) }
    LaunchedEffect(desk, today, sessionRevision, revision) {
        try {
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { desk.loadReservationBook(today) }
            book = result
            report(today, sessionRevision, result)
            if (!chosen && today !in result.dates && result.dates.isNotEmpty()) {
                date = result.dates.filter { it >= today }.minOrNull() ?: result.dates.first()
                reportDate(date)
            } else if (!chosen && result.dates.isEmpty() && result.officialOn(null).isNotEmpty()) {
                date = null
                reportDate(date)
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { failed = true; report(today, sessionRevision, null) }
    }
    SeatReceiptResumeRefresh { revision++ }
    ReflowSlot(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val index = book
            if (index == null) {
                SubNote(if (failed) "预约记录未能读取。" else "正在读取学习通预约…")
                if (failed) FinderLink("重试") { revision++ }
            } else SeatRecordList(index, today, date, onChoose = { date = it; chosen = true; reportDate(it) },
                onConnect = onConnect, onRetry = { revision++ })
        }
    }
}

@Composable
private fun SeatRecordList(index: SeatRecordBook, today: LocalDate, date: LocalDate?, onChoose: (LocalDate?) -> Unit,
    onConnect: () -> Unit, onRetry: () -> Unit) {
    val shown = index.officialOn(date)
    val selected = date
    val local = if (selected != null) index.localOn(selected) else SeatTodayResult.Missing
    RecordDateCard(index, today, date, onChoose, onRetry)
    when (val result = index.school) {
        is SeatReservationsResult.SessionExpired -> {
            SubNote("图书馆登录未连接或已过期，暂时看不到学习通记录。")
            FinderLink("连接图书馆账号", onConnect)
        }
        is SeatReservationsResult.TransportFailed, is SeatReservationsResult.BusinessError -> {
            SubNote("学习通预约未能读取，当前状态待核对。")
            FinderLink("重试", onRetry)
        }
        is SeatReservationsResult.Success -> {
            if (!result.completePage) SubNote("学校列表可能还有其他记录，这里只显示已读到的部分。")
            val (active, archive) = shown.partition {
                date != null && date >= today && (it.status == SeatReservationRecord.STATUS_PENDING || it.isCheckedInStatus)
            }
            if (active.isNotEmpty()) {
                RecordHeading("当前预约")
                active.forEach { OfficialSeatCard(it) }
            } else if (archive.isEmpty() && result.completePage) {
                val unequivocallyEmpty = date != null && result.date == date && index.officialOn(null).isEmpty() &&
                    local == SeatTodayResult.Missing
                RecordHeading("当前预约")
                Row(recordCard().padding(horizontal = 15.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                    RecordGlyph(LineIcons.CAL, tinted = false)
                    Text(if (unequivocallyEmpty) "当天暂无预约" else "学习通列表中未见当天记录",
                        color = AppColors.Ink2, fontSize = 15.sp)
                }
            }
            if (archive.isNotEmpty()) {
                RecordHeading("其他记录")
                Column(recordCard().padding(horizontal = 14.dp)) {
                    archive.forEachIndexed { i, item ->
                        if (i > 0) Spacer(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
                        ArchivedRecord(item)
                    }
                }
            }
        }
    }
    when (local) {
        SeatTodayResult.Missing -> Unit
        is SeatTodayResult.Corrupt -> SubNote("这一天的本机回执无法读取。")
        is SeatTodayResult.Present -> {
            RecordHeading("仅在本机的回执")
            SubNote("这是提交时的记录，不代表校方目前仍保留座位。")
            val record = local.record
            SubCard {
                if (record.segments.isEmpty()) SubRow(record.status?.label ?: "未确认", record.message)
                else record.segments.forEachIndexed { i, segment ->
                    SubRow("${segment.room.name} · ${segment.seat}号座", "${segment.timeRangeText} · ${segment.status.label}", divider = i != 0)
                }
            }
        }
    }
}

@Composable
private fun recordCard(): Modifier {
    val shape = RoundedCornerShape(18.dp)
    return Modifier.fillMaxWidth().clip(shape).background(AppColors.Card).border(1.dp, AppColors.Line, shape)
}

@Composable
private fun RecordDateCard(index: SeatRecordBook, today: LocalDate, date: LocalDate?,
    onChoose: (LocalDate?) -> Unit, onRetry: () -> Unit) {
    val days = listOf(today, today.plusDays(1))
    val otherDays = index.dates.filter { it !in days }
    var menu by remember { mutableStateOf(false) }
    Column(recordCard()) {
        SeatUnderlineTabs(listOf("今天", "明天"), days.indexOf(date), enabled = true, shortLine = true,
            tagPrefix = "seat-records-date") { onChoose(days[it]) }
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
        SeatAdaptivePair(modifier = Modifier.padding(horizontal = 14.dp), leading = { m ->
            Box(m) {
                Row(Modifier.clickable(role = Role.Button, onClickLabel = "更多日期与刷新") { menu = true }
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LineSvgIcon(LineIcons.CAL, AppColors.Ink2, size = 16.dp)
                    Text(when {
                        date == null -> "日期待核实"
                        date.year != today.year -> "${date.year}年${date.monthValue}月${date.dayOfMonth}日"
                        else -> "${date.monthValue}月${date.dayOfMonth}日"
                    }, color = AppColors.Ink, fontSize = 14.sp)
                    LineSvgIcon(LineIcons.CHEVRON_DOWN, AppColors.Ink2, size = 12.dp)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, modifier = Modifier.heightIn(max = 280.dp)) {
                    DropdownMenuItem(text = { Text("刷新学习通记录") }, onClick = { menu = false; onRetry() })
                    otherDays.forEach { day ->
                        DropdownMenuItem(text = { Text(day.toString()) }, onClick = { menu = false; onChoose(day) })
                    }
                    if (index.officialOn(null).isNotEmpty())
                        DropdownMenuItem(text = { Text("日期待核实") }, onClick = { menu = false; onChoose(null) })
                }
            }
        }, trailing = { m ->
            val remaining = date?.let(index::remainingQuota)
            Text(remaining?.let { "已占 ${SeatRules.MAX_SIMULTANEOUS_RESERVATIONS - it} / ${SeatRules.MAX_SIMULTANEOUS_RESERVATIONS} 笔" }
                ?: "余量待核对", m.padding(vertical = 6.dp), color = AppColors.Ink2, fontSize = 14.sp)
        })
    }
}

@Composable
private fun RecordHeading(label: String) {
    Text(label, Modifier.padding(start = 2.dp, top = 10.dp, bottom = 2.dp).semantics { heading() },
        color = AppColors.Ink, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold)
}

private const val RECORD_CHAIR = "M5 11V5a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2v6M5 11a2 2 0 0 0-2 2v2a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-2a2 2 0 0 0-2-2ZM6 17v4M18 17v4"
private const val RECORD_CHECK = "M4 12l5 5L20 6"

@Composable
private fun RecordGlyph(path: String, tinted: Boolean) {
    Box(Modifier.size(44.dp).background(if (tinted) AppColors.PrimarySoft else AppColors.Cell, RoundedCornerShape(14.dp)),
        contentAlignment = Alignment.Center) {
        LineSvgIcon(path, if (tinted) AppColors.PrimaryInk else AppColors.Ink2, size = 24.dp)
    }
}

private val SeatReservationRecord.displaySeat: String get() = seat?.takeIf(String::isNotBlank)?.let { "$it 号" } ?: "座号待核实"
private val SeatReservationRecord.displayArea: String get() =
    roomId?.let { SeatAreas.byRoomIdOrNull(it)?.shortName } ?: roomName?.takeIf(String::isNotBlank) ?: "区域待核实"

@Composable
private fun RecordState(item: SeatReservationRecord, pill: Boolean, modifier: Modifier) {
    val (ink, fill) = when (item.status) {
        SeatReservationRecord.STATUS_PENDING, SeatReservationRecord.STATUS_IN_USE, SeatReservationRecord.STATUS_FINISHED ->
            AppColors.OkInk to AppColors.OkBg
        SeatReservationRecord.STATUS_TEMP_LEAVE, SeatReservationRecord.STATUS_SUPERVISED, null ->
            AppColors.WarnInk to AppColors.WarnBg
        else -> AppColors.Ink2 to AppColors.Cell
    }
    Row(modifier.then(if (pill) Modifier.background(fill, RoundedCornerShape(50)).padding(horizontal = 8.dp, vertical = 4.dp)
        else Modifier), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        // The check icon means the school returned this booking/status; only the text states attendance.
        if (item.status == SeatReservationRecord.STATUS_PENDING || item.isFinishedStatus ||
            item.status == SeatReservationRecord.STATUS_IN_USE) LineSvgIcon(RECORD_CHECK, ink, size = 15.dp)
        val status = item.statusLabel.takeUnless { it == "未知" }
            ?: item.statusName?.takeIf(String::isNotBlank)?.let { "待核实 · $it" } ?: "校方状态待核实"
        Text(status, color = ink, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun OfficialSeatCard(item: SeatReservationRecord) {
    Column(recordCard()) {
        SeatAdaptivePair(Modifier.background(AppColors.Cell.copy(alpha = .45f)).padding(horizontal = 14.dp, vertical = 12.dp),
            leading = { m -> Text(item.timeLabel(), m, color = AppColors.Ink, fontSize = 23.sp, lineHeight = 28.sp,
                letterSpacing = (-.45).sp, fontWeight = FontWeight.Bold) },
            trailing = { m -> RecordState(item, pill = true, modifier = m) })
        val divider = AppColors.Line
        Canvas(Modifier.fillMaxWidth().height(1.dp)) {
            drawLine(divider, Offset.Zero, Offset(size.width, 0f), strokeWidth = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())))
        }
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RecordGlyph(RECORD_CHAIR, tinted = true)
            Column {
                Text(item.displaySeat, color = AppColors.Ink, fontSize = 18.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold)
                Text(item.displayArea, color = AppColors.Ink2, fontSize = 13.sp, lineHeight = 18.sp)
            }
        }
    }
}

@Composable
private fun ArchivedRecord(item: SeatReservationRecord) {
    SeatAdaptivePair(Modifier.padding(vertical = 12.dp), leading = { m ->
        Column(m) {
            Text(buildAnnotatedString {
                withStyle(SpanStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold)) { append(item.displaySeat) }
                append("  ")
                withStyle(SpanStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium)) { append(item.displayArea) }
            }, color = AppColors.Ink, lineHeight = 21.sp)
            Text(item.timeLabel(), color = AppColors.Ink2, fontSize = 13.sp, lineHeight = 18.sp)
        }
    }, trailing = { m -> RecordState(item, pill = false, modifier = m) })
}
