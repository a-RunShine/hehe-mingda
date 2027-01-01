package edu.swun.aci.app.ui.app

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.data.BrowsingUiState
import edu.swun.aci.app.data.ScheduleBrowsingCoordinator
import edu.swun.aci.app.data.ScheduleTermChoice
import edu.swun.aci.app.data.TermBrowserState
import edu.swun.aci.app.ui.app.popup.BottomSheetRequest

/**
 * 学期切换弹层（Spec #53 第一期）。
 *
 * 复用统一弹窗系统的 [BottomSheetRequest]：遮罩、滑入滑出、返回键与焦点全由宿主负责。
 * 这里只描述内容：可选学期列表（标注「当前在读」）、浏览状态、以及「刷新该学期课表」。
 * 布局与视觉细节由第二期 UI 线继续打磨；这一期先把状态与动作接对。
 */

/** 浏览状态的大白话说明；没有可说的（Idle 或正在展示正常课表）返回 null。 */
fun browsingStatusText(browsing: BrowsingUiState): String? = when (browsing) {
    BrowsingUiState.Idle -> null
    is BrowsingUiState.Loading -> "正在拉取该学期课表…"
    is BrowsingUiState.Loaded -> if (browsing.weekFailures.isEmpty()) {
        null
    } else {
        "有 " + browsing.weekFailures.size + " 周没拿到教务数据：第 " +
            browsing.weekFailures.joinToString("、") { it.week.toString() } + " 周（" +
            browsing.weekFailures.distinctBy { it.stateWire }
                .joinToString("、") { ScheduleBrowsingCoordinator.failureLabel(it.stateWire) } + "）"
    }
    is BrowsingUiState.EmptyUnpublished -> "教务还没排这个学期的课，或尚未开放。可以稍后点「刷新该学期课表」再试。"
    is BrowsingUiState.Error -> browsing.message
}

/** 当前正在浏览（Loading / Loaded / Empty / Error）的学期代号；Idle 为空。 */
fun browsingTermIdOf(browsing: BrowsingUiState): String? = when (browsing) {
    BrowsingUiState.Idle -> null
    is BrowsingUiState.Loading -> browsing.termId
    is BrowsingUiState.Loaded -> browsing.termId
    is BrowsingUiState.EmptyUnpublished -> browsing.termId
    is BrowsingUiState.Error -> browsing.termId
}

fun scheduleTermPickerRequest(
    state: () -> TermBrowserState,
    onSelect: (String) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit = {},
): BottomSheetRequest {
    return BottomSheetRequest(
        objectId = "schedule.term-picker",
        title = "切换学期",
        subtitle = "只是看别的学期课表；自动值守、首页今日课表与小组件仍按在读学期。",
        onDismiss = onDismiss,
        content = {
            val current = state()
            ScheduleTermPickerBody(
                choices = current.termChoices,
                browsing = current.browsing,
                activeTermId = current.activeTermId,
                onSelect = onSelect,
                onRefresh = onRefresh,
            )
        },
    )
}

@Composable
private fun ScheduleTermPickerBody(
    choices: List<ScheduleTermChoice>,
    browsing: BrowsingUiState,
    activeTermId: String,
    onSelect: (String) -> Unit,
    onRefresh: () -> Unit,
) {
    val previewed = browsingTermIdOf(browsing)
    val status = browsingStatusText(browsing)
    if (status != null) {
        Text(
            status,
            color = if (browsing is BrowsingUiState.Error) AppColors.BadInk else AppColors.Ink3,
            fontSize = 12.sp,
            lineHeight = 19.sp,
            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
        )
    }
    val shown = choices.ifEmpty {
        if (activeTermId.isBlank()) emptyList() else listOf(
            ScheduleTermChoice(
                id = activeTermId,
                label = if (activeTermId.isBlank()) "本学期" else activeTermId,
                isActive = true,
            ),
        )
    }
    if (shown.isEmpty()) {
        Text(
            "暂未取得学期列表",
            color = AppColors.Ink3,
            fontSize = 13.sp,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        )
    } else SubCard {
        shown.forEachIndexed { index, choice ->
            val isPreviewingThis = previewed == choice.id
            SubRow(
                title = if (choice.isActive) choice.label + "（当前在读）" else choice.label,
                subtitle = when {
                    choice.isActive && isPreviewingThis -> "正在浏览在读学期"
                    choice.isActive -> "自动值守按这个学期"
                    isPreviewingThis -> "正在预览这个学期"
                    choice.isNextTerm -> "下一学期 · 点开查看或查询教务"
                    choice.cached -> "已缓存，点开即看"
                    else -> "未缓存，点开后自动拉取"
                },
                divider = index > 0,
                onClick = { onSelect(choice.id) },
            ) {
                if (isPreviewingThis) {
                    Text(
                        "预览中",
                        color = AppColors.PrimaryDeep,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    val refreshable = previewed ?: activeTermId
    if (refreshable.isNotBlank() && browsing !is BrowsingUiState.Loading) {
        SubButton(
            text = "刷新该学期课表",
            primary = true,
            onClick = onRefresh,
        )
    }
}
