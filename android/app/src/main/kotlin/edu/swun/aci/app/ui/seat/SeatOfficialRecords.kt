package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.horizontalScroll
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
    onBookObserved: (LocalDate, Int, SeatRecordBook?) -> Unit = { _, _, _ -> }) {
    val report by rememberUpdatedState(onBookObserved)
    var revision by remember { mutableIntStateOf(0) }
    var book by remember(desk, today, sessionRevision, revision) { mutableStateOf<SeatRecordBook?>(null) }
    var failed by remember(desk, today, sessionRevision, revision) { mutableStateOf(false) }
    var date by remember(today) { mutableStateOf<LocalDate?>(today) }
    var chosen by remember(today) { mutableStateOf(false) }
    LaunchedEffect(desk, today, sessionRevision, revision) {
        try {
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { desk.loadReservationBook(today) }
            book = result
            report(today, sessionRevision, result)
            if (!chosen && today !in result.dates && result.dates.isNotEmpty()) {
                date = result.dates.filter { it >= today }.minOrNull() ?: result.dates.first()
            } else if (!chosen && result.dates.isEmpty() && result.officialOn(null).isNotEmpty()) {
                date = null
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
            } else SeatRecordList(index, today, date, onChoose = { date = it; chosen = true },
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
            if (shown.isNotEmpty()) {
                SubSection("学习通预约")
                SubCard {
                    shown.forEachIndexed { i, item ->
                        val room = item.roomId?.let { SeatAreas.byRoomIdOrNull(it)?.shortName } ?: item.roomName
                        val title = listOfNotNull(room, item.seat?.let { "${it}号座" }).joinToString(" · ").ifBlank { "座位信息不全" }
                        val status = item.statusLabel.takeUnless { it == "未知" } ?: item.statusName ?: "校方状态待核实"
                        SubRow(title, "${item.timeLabel()} · $status", divider = i != 0)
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
