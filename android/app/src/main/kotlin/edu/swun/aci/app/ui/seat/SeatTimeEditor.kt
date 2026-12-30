package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.SubNote
import edu.swun.aci.seat.SeatAreas
import edu.swun.aci.seat.SeatRules

/** Uncommitted input. A sheet never mutates its caller until Apply. */
internal data class SeatTimeDraft(
    val useNow: Boolean,
    val autoEnd: Boolean,
    val startMinute: Int,
    val endMinute: Int,
    val areaIds: Set<String>,
) {
    private val allAreas: Set<String> get() = SeatAreas.ALL.map { it.id }.toSet()
    fun start(now: Int): Int = if (useNow) earliest(now) else startMinute
    fun valid(now: Int): Boolean = start(now) >= now && endMinute > start(now) &&
        (!useNow || FinderWindow.defaultEnd(now) != null)
    fun selectNow(now: Int) = copy(useNow = true, autoEnd = true,
        endMinute = FinderWindow.defaultEnd(now) ?: SeatRules.DEFAULT_CLOSE_MINUTE)
    fun selectCustom(now: Int) = copy(useNow = false, autoEnd = false, startMinute = earliest(now))
    fun selectAll() = copy(areaIds = allAreas)
    fun toggle(area: String) = copy(areaIds = when {
        areaIds == allAreas -> setOf(area)
        area !in areaIds -> areaIds + area
        areaIds.size > 1 -> areaIds - area
        else -> areaIds
    })
    private fun earliest(now: Int): Int =
        ((now + SeatRules.SLOT_MINUTES - 1) / SeatRules.SLOT_MINUTES * SeatRules.SLOT_MINUTES)
            .coerceIn(SeatRules.DEFAULT_OPEN_MINUTE, SeatRules.DEFAULT_CLOSE_MINUTE - SeatRules.SLOT_MINUTES)
}

@Composable
internal fun SeatTimeEditor(draft: SeatTimeDraft, now: Int, allowNow: Boolean = true, onChange: (SeatTimeDraft) -> Unit) {
    val today = draft.areaIds.isNotEmpty()
    var showCustomAreas by remember { mutableStateOf(today && draft.areaIds.size < SeatAreas.ALL.size) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (today && allowNow) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FinderPill("从现在开始", draft.useNow) { onChange(draft.selectNow(now)) }
            FinderPill("自定时段", !draft.useNow) { onChange(draft.selectCustom(now)) }
        }
        if (!draft.useNow) FinderTime("从", draft.startMinute,
            SeatRules.DEFAULT_OPEN_MINUTE, draft.endMinute - SeatRules.SLOT_MINUTES) {
            onChange(draft.copy(startMinute = it))
        }
        FinderTime("到", draft.endMinute,
            draft.start(now) + SeatRules.SLOT_MINUTES, SeatRules.DEFAULT_CLOSE_MINUTE) {
            onChange(draft.copy(endMinute = it, autoEnd = false))
        }
        if (today) {
            Text("查询范围", color = AppColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FinderPill("全部五区", !showCustomAreas) {
                    showCustomAreas = false
                    onChange(draft.selectAll())
                }
                FinderPill("自选区域", showCustomAreas) { showCustomAreas = true }
            }
            if (showCustomAreas) {
                SeatAreas.ALL.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        pair.forEach { area -> FinderPill(area.shortName, area.id in draft.areaIds) {
                            onChange(draft.toggle(area.id))
                        } }
                    }
                }
            }
            if (!draft.valid(now)) SubNote("请选择尚未开始、长度至少半小时的学习时段。")
        }
        SubNote("确认后才会应用改动。")
    }
}
