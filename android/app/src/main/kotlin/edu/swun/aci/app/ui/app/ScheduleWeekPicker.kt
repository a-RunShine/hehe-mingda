package edu.swun.aci.app.ui.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.popup.BottomSheetRequest

/**
 * 周次索引传送弹层（Spec #53 期后打磨）：点顶栏「第 X 周 ⌄」打开。
 *
 * 复用统一弹窗系统的 [BottomSheetRequest]：遮罩、滑入滑出、返回键与焦点全由宿主负责。
 * 内容只列 1..maxWeek，每周一格：本周带「本周」徽标、正在看的周带「当前查看」徽标与
 * 选中底色；点任意一格立即跳到该周并关闭弹层。
 */

const val SCHEDULE_WEEK_PICKER_OBJECT_ID = "schedule.week-picker"

/** 每行放 4 格，18–20 周的学期也只需要 5 行，弹层仍盖不满半屏。 */
internal const val WEEK_PICKER_COLUMNS = 4

fun scheduleWeekPickerRequest(
    maxWeek: Int,
    viewingWeek: Int,
    currentWeek: Int,
    isPreviewingOtherTerm: Boolean,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit = {},
): BottomSheetRequest {
    val entries = weekPickerEntries(
        maxWeek = maxWeek,
        viewingWeek = viewingWeek,
        currentWeek = currentWeek,
        isPreviewingOtherTerm = isPreviewingOtherTerm,
    )
    return BottomSheetRequest(
        objectId = SCHEDULE_WEEK_PICKER_OBJECT_ID,
        title = "跳转到周次",
        subtitle = if (isPreviewingOtherTerm) {
            "当前预览的学期没有「本周」，直接选要看的周。"
        } else {
            "点任意一周立即跳转；带「本周」徽标的是现在正在上的那一周。"
        },
        onDismiss = onDismiss,
        content = {
            WeekPickerGrid(entries = entries, onSelect = onSelect)
        },
    )
}

@Composable
private fun WeekPickerGrid(
    entries: List<WeekPickerEntry>,
    onSelect: (Int) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        entries.chunked(WEEK_PICKER_COLUMNS).forEach { rowEntries ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowEntries.forEach { entry ->
                    WeekPickerCell(
                        entry = entry,
                        onClick = { onSelect(entry.week) },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(WEEK_PICKER_COLUMNS - rowEntries.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun WeekPickerCell(
    entry: WeekPickerEntry,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier = modifier
            .height(58.dp)
            .clip(shape)
            .background(if (entry.isViewing) AppColors.PrimarySoft else AppColors.Raised)
            .border(
                width = 1.dp,
                color = if (entry.isViewing) AppColors.Primary else AppColors.Line,
                shape = shape,
            )
            .androidClickable(onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            "第 ${entry.week} 周",
            color = if (entry.isViewing) AppColors.PrimaryInk else AppColors.Ink2,
            fontSize = 12.5.sp,
            lineHeight = 16.sp,
            fontWeight = if (entry.isViewing) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
        if (entry.isCurrentWeek || entry.isViewing) {
            Spacer(Modifier.height(2.dp))
            val badge = when {
                entry.isCurrentWeek && entry.isViewing -> "本周 · 当前查看"
                entry.isCurrentWeek -> "本周"
                else -> "当前查看"
            }
            Text(
                badge,
                color = if (entry.isViewing) AppColors.PrimaryDeep else AppColors.PrimaryInk,
                fontSize = 8.5.sp,
                lineHeight = 10.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                textAlign = TextAlign.Center,
            )
        }
    }
}
