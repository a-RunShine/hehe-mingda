package edu.swun.aci.campus.exams

import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** 期末考试列表的一行展示投影。 */
data class ExamBoardItem(
    val item: ExamItem,
    val isPast: Boolean,
    val countdownLabel: String,
)

/**
 * 期末考试排序与倒计时投影（纯函数）。
 *
 * - 待考课程（`endAt == null || endAt.isAfter(now)`）排前面，按 `startAt` 升序；
 * - 已考完课程（`endAt != null && !endAt.isAfter(now)`）自动沉底并标记 `isPast = true`；
 * - 倒计时胶囊短文案：`今天` / `明天` / `N 天` / `已考`。
 */
object ExamBoardProjector {

    fun project(items: List<ExamItem>, now: LocalDateTime): List<ExamBoardItem> {
        val (past, upcoming) = items.partition { it.endAt != null && !it.endAt.isAfter(now) }
        val sortedUpcoming = upcoming.sortedWith(
            compareBy<ExamItem>({ it.startAt == null }, { it.startAt }, { it.courseName }),
        )
        val sortedPast = past.sortedWith(
            compareBy<ExamItem>({ it.startAt == null }, { it.startAt }, { it.courseName }),
        )
        return sortedUpcoming.map { item ->
            ExamBoardItem(
                item = item,
                isPast = false,
                countdownLabel = countdownLabel(item, now),
            )
        } + sortedPast.map { item ->
            ExamBoardItem(
                item = item,
                isPast = true,
                countdownLabel = "已考",
            )
        }
    }

    private fun countdownLabel(item: ExamItem, now: LocalDateTime): String {
        val start = item.startAt ?: return ""
        val days = ChronoUnit.DAYS.between(now.toLocalDate(), start.toLocalDate())
        return when {
            days <= 0L -> "今天"
            days == 1L -> "明天"
            else -> "$days 天"
        }
    }
}
