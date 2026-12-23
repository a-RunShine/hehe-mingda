package edu.swun.aci.campus.exams

import java.time.LocalDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class ExamBoardProjectorTest {

    private val now = LocalDateTime.of(2027, 1, 5, 10, 0)

    private fun exam(name: String, start: LocalDateTime?, end: LocalDateTime?) = ExamItem(
        courseName = name,
        termId = "2026-2027-1",
        timeText = "",
        startAt = start,
        endAt = end,
    )

    @Test
    @DisplayName("待考课程按开始时间升序，已考完课程自动沉底并标记 isPast")
    fun sortUpcomingFirstAndPastBottom() {
        val items = listOf(
            exam("已考课程", LocalDateTime.of(2027, 1, 4, 9, 0), LocalDateTime.of(2027, 1, 4, 11, 0)),
            exam("三天后", LocalDateTime.of(2027, 1, 8, 9, 0), LocalDateTime.of(2027, 1, 8, 11, 0)),
            exam("明天考", LocalDateTime.of(2027, 1, 6, 9, 0), LocalDateTime.of(2027, 1, 6, 11, 0)),
            exam("今天考", LocalDateTime.of(2027, 1, 5, 14, 0), LocalDateTime.of(2027, 1, 5, 16, 0)),
            exam("时间待定", null, null),
        )

        val projected = ExamBoardProjector.project(items, now)
        assertEquals(
            listOf("今天考", "明天考", "三天后", "时间待定", "已考课程"),
            projected.map { it.item.courseName },
        )
        assertEquals("今天", projected[0].countdownLabel)
        assertFalse(projected[0].isPast)
        assertEquals("明天", projected[1].countdownLabel)
        assertEquals("3 天", projected[2].countdownLabel)
        assertEquals("", projected[3].countdownLabel)
        assertTrue(projected[4].isPast)
        assertEquals("已考", projected[4].countdownLabel)
    }
}
