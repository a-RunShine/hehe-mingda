package edu.swun.aci.app.ui.campus.exams

import edu.swun.aci.app.ui.app.motion.reflowPlacementSpec
import edu.swun.aci.app.ui.app.motion.ReflowSlot
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.data.ScheduleTermCatalog
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.SecondaryTopBar
import edu.swun.aci.campus.exams.ExamBoardItem
import edu.swun.aci.campus.exams.ExamBoardProjector
import edu.swun.aci.campus.exams.ExamFetch
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

private val DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd")
private val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

sealed class ExamScreenState {
    data object Loading : ExamScreenState()
    data class Loaded(val fetch: ExamFetch) : ExamScreenState()
}

@Composable
fun ExamScheduleScreen(
    terms: List<String>,
    selectedTermId: String,
    state: ExamScreenState,
    onSelectTerm: (String) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    now: LocalDateTime = LocalDateTime.now(),
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(AppColors.Page)
            .statusBarsPadding(),
    ) {
        SecondaryTopBar(
            title = "期末考试",
            backLabel = "首页",
            onBack = onBack,
        )

        ReflowSlot(visible = terms.isNotEmpty()) {
            TermPillRow(
                terms = terms,
                selectedTermId = selectedTermId,
                onSelectTerm = onSelectTerm,
            )
        }

        when (state) {
            ExamScreenState.Loading -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        color = AppColors.Primary,
                        strokeWidth = 2.5.dp,
                    )
                }
            }
            is ExamScreenState.Loaded -> when (val fetch = state.fetch) {
                is ExamFetch.Ok -> {
                    val boardItems = remember(fetch.items, now.toLocalDate(), now.hour, now.minute) {
                        ExamBoardProjector.project(fetch.items, now)
                    }
                    if (boardItems.isEmpty()) {
                        ExamMessageState(
                            message = "本学期暂无考试安排",
                            actionLabel = null,
                            onAction = null,
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            item { Spacer(Modifier.height(4.dp)) }
                            items(
                                items = boardItems,
                                key = { "${it.item.courseCode}-${it.item.courseName}-${it.item.timeText}" },
                            ) { boardItem ->
                                ExamCard(boardItem, modifier = Modifier.animateItem(
                                    fadeInSpec = null, placementSpec = reflowPlacementSpec(), fadeOutSpec = null,
                                ))
                            }
                            item { Spacer(Modifier.height(24.dp)) }
                        }
                    }
                }
                ExamFetch.NoData -> ExamMessageState(
                    message = "暂未取得考试安排",
                    actionLabel = "重试",
                    onAction = onRetry,
                )
                is ExamFetch.SessionExpired -> ExamMessageState(
                    message = "校园会话已失效，请重新验证后重试",
                    actionLabel = "重试",
                    onAction = onRetry,
                )
                is ExamFetch.TransportFailed -> ExamMessageState(
                    message = fetch.detail.ifBlank { "获取考试安排失败，请稍后重试" },
                    actionLabel = "重试",
                    onAction = onRetry,
                )
            }
        }
    }
}

@Composable
private fun TermPillRow(
    terms: List<String>,
    selectedTermId: String,
    onSelectTerm: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        terms.forEach { termId ->
            val selected = termId == selectedTermId
            val shape = RoundedCornerShape(16.dp)
            Box(
                modifier = Modifier
                    .clip(shape)
                    .background(if (selected) AppColors.Primary else AppColors.Card)
                    .border(
                        width = 1.dp,
                        color = if (selected) AppColors.Primary else AppColors.CardLine,
                        shape = shape,
                    )
                    .clickable { onSelectTerm(termId) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = ScheduleTermCatalog.labelFor(termId),
                    color = if (selected) AppColors.OnPrimary else AppColors.Ink2,
                    fontSize = 12.5.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ExamCard(boardItem: ExamBoardItem, modifier: Modifier = Modifier) {
    val item = boardItem.item
    val shape = RoundedCornerShape(18.dp)
    val timeLabel = if (item.startAt != null && item.endAt != null) {
        "${item.startAt!!.format(DATE_FMT)}  ${item.startAt!!.format(TIME_FMT)}–${item.endAt!!.format(TIME_FMT)}"
    } else {
        item.timeText
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (boardItem.isPast) 0.55f else 1f)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = item.courseName,
                color = AppColors.Ink,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (boardItem.countdownLabel.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                val pillBg = if (boardItem.isPast) AppColors.Page else AppColors.PrimarySoft
                val pillInk = if (boardItem.isPast) AppColors.Ink4 else AppColors.PrimaryInk
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(pillBg)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = boardItem.countdownLabel,
                        color = pillInk,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }

        if (timeLabel.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = timeLabel,
                color = AppColors.Ink2,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (item.location.isNotBlank() || item.campus.isNotBlank() || item.seatNumber.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(thickness = 1.dp, color = AppColors.Line)
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (item.location.isNotBlank()) {
                        Text(
                            text = item.location,
                            color = AppColors.Ink,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (item.campus.isNotBlank()) {
                        if (item.location.isNotBlank()) Spacer(Modifier.width(8.dp))
                        Text(
                            text = item.campus,
                            color = AppColors.Ink4,
                            fontSize = 12.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                val seatLabel = formatExamSeatLabel(item.seatNumber)
                if (seatLabel.isNotEmpty()) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(AppColors.Page)
                            .border(1.dp, AppColors.CardLine, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = seatLabel,
                            color = AppColors.Ink,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExamMessageState(
    message: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = message,
            color = AppColors.Ink3,
            fontSize = 14.sp,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(16.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(AppColors.Primary)
                    .clickable(onClick = onAction)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            ) {
                Text(
                    text = actionLabel,
                    color = AppColors.OnPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

internal fun formatExamSeatLabel(rawSeat: String): String {
    val trimmed = rawSeat.trim()
    if (trimmed.isEmpty()) return ""
    return if (trimmed.contains("号") || trimmed.contains("座")) trimmed else "$trimmed 号座"
}
