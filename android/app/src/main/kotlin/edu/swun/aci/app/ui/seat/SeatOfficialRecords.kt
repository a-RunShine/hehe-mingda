package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.LineIcons
import edu.swun.aci.app.ui.app.LineSvgIcon
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import edu.swun.aci.app.ui.app.motion.ReflowSlot
import edu.swun.aci.app.ui.app.SubCard
import edu.swun.aci.app.ui.app.SubNote
import edu.swun.aci.app.ui.app.SubRow
import edu.swun.aci.app.ui.app.SubSection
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
    val tomorrow = today.plusDays(1)
    val otherDays = index.dates.filter { it != today && it != tomorrow }
    val undated = index.officialOn(null).isNotEmpty()
    var datesOpen by remember { mutableStateOf(false) }
    fun select(day: LocalDate?) { onChoose(day); datesOpen = false }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(today to "今天", tomorrow to "明天").forEach { (day, prefix) ->
            FinderPill("$prefix ${day.monthValue}/${day.dayOfMonth}", date == day) { select(day) }
        }
        if (otherDays.isNotEmpty() || undated) Box {
            val selected = date
            val viewingOther = selected != today && selected != tomorrow
            val label = when {
                selected == null -> "日期待核实"
                viewingOther -> selected.toString()
                else -> "更多日期"
            }
            FinderPill("$label ▾", viewingOther) { datesOpen = true }
            DropdownMenu(expanded = datesOpen, onDismissRequest = { datesOpen = false }, modifier = Modifier.heightIn(max = 280.dp)) {
                otherDays.forEach { day ->
                    DropdownMenuItem(text = { Text(day.toString()) }, onClick = { select(day) })
                }
                if (undated) DropdownMenuItem(text = { Text("日期待核实") }, onClick = { select(null) })
            }
        }
    }
    val shown = index.officialOn(date)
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
            if (shown.isEmpty() && result.completePage) SubNote("学习通返回的列表里没有这一天的预约。")
            date?.let { day ->
                val quota = index.remainingQuota(day)
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AppColors.Card)
                    .padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    LineSvgIcon(LineIcons.CAL, AppColors.Ink2, size = 16.dp)
                    Text("${day.monthValue}月${day.dayOfMonth}日", Modifier.weight(1f).padding(start = 6.dp),
                        color = AppColors.Ink, fontSize = 14.sp)
                    Text(quota?.let { "已占 ${SeatRules.MAX_SIMULTANEOUS_RESERVATIONS - it} / ${SeatRules.MAX_SIMULTANEOUS_RESERVATIONS} 笔" }
                        ?: "余量待核对", color = AppColors.Ink2, fontSize = 12.sp)
                }
            }
            if (shown.isNotEmpty()) {
                Text("学习通预约", color = AppColors.Ink2, fontSize = 12.sp)
                val (current, other) = shown.partition { (date == null || date >= today) && (it.status == SeatReservationRecord.STATUS_PENDING || it.isCheckedInStatus) }
                if (current.isNotEmpty()) {
                    Text("当前预约", color = AppColors.Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    current.forEach { item -> OfficialSeatCard(item) }
                }
                if (other.isNotEmpty()) {
                    Text("其他记录", color = AppColors.Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    SubCard {
                        other.forEachIndexed { i, item ->
                            val room = item.roomId?.let { SeatAreas.byRoomIdOrNull(it)?.shortName } ?: item.roomName
                            val title = listOfNotNull(room, item.seat?.let { "${it}号座" }).joinToString(" · ").ifBlank { "座位信息不全" }
                            val status = item.statusLabel.takeUnless { it == "未知" } ?: item.statusName ?: "校方状态待核实"
                            SubRow(title, "${item.timeLabel()} · $status", divider = i != 0)
                        }
                    }
                }
            }
            FinderLink("刷新学习通记录", onRetry)
        }
    }
    val selected = date
    if (selected != null) when (val local = index.localOn(selected)) {
        SeatTodayResult.Missing -> Unit
        is SeatTodayResult.Corrupt -> SubNote("这一天的本机回执无法读取。")
        is SeatTodayResult.Present -> {
            SubSection("仅在本机的回执")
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

/** Rendering only. No inference about successful attendance from local receipts. */
@Composable
private fun OfficialSeatCard(item: SeatReservationRecord) {
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(AppColors.Card).border(1.dp, AppColors.Line, shape)
        .padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SeatAdaptivePair(
            leading = { m -> Text(item.timeLabel(), m, color = AppColors.Ink, fontSize = 19.sp,
                fontWeight = FontWeight.Bold) },
            trailing = { m ->
                val ink = if (item.isCheckedInStatus) AppColors.OkInk else AppColors.Ink2
                val fill = if (item.isCheckedInStatus) AppColors.OkBg else AppColors.Raised
                Text(item.statusLabel, m.background(fill, RoundedCornerShape(8.dp)).padding(6.dp),
                    color = ink, fontSize = 12.sp)
            })
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LineSvgIcon(LineIcons.PIN, AppColors.PrimaryInk, size = 20.dp)
            Column {
                Text(item.seat?.let { "${it}号座" } ?: "座位信息待核实", color = AppColors.Ink,
                    fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text(item.roomId?.let { SeatAreas.byRoomIdOrNull(it)?.shortName } ?: item.roomName ?: "区域待核实",
                    color = AppColors.Ink2, fontSize = 13.sp)
            }
        }
    }
}
