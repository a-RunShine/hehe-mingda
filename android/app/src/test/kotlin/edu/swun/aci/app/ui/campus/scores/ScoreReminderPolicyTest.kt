package edu.swun.aci.app.ui.campus.scores

import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.scores.ScoreBoard
import edu.swun.aci.campus.scores.ScoreCourse
import edu.swun.aci.campus.scores.ScoreTerm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 「出分后提醒我」的收口：只有关注的学期真的取到已公布成绩时才提示。
 */
class ScoreReminderPolicyTest {

    private val term = ScoreTerm("2026-2027-1", "2026-2027 第一学期")

    @Test
    fun `关注学期出分后才提示`() {
        val published = ScoreBoard.of(
            term = term,
            published = true,
            courses = listOf(ScoreCourse("高等数学", "必修", 4.0, 92.0)),
        )
        assertEquals(
            ScoreReminderPolicy.PUBLISHED_MESSAGE,
            ScoreReminderPolicy.notice(term.id, term.id, Readout.Fresh(published)),
        )
    }

    @Test
    fun `未出分、加载失败或不是关注学期时不提示`() {
        val unpublished = ScoreBoard.of(term, published = false, courses = emptyList())
        assertNull(ScoreReminderPolicy.notice(term.id, term.id, Readout.Fresh(unpublished)))
        assertNull(ScoreReminderPolicy.notice(term.id, term.id, Readout.Missing(ReadoutReason.NO_DATA)))
        assertNull(ScoreReminderPolicy.notice(term.id, "2025-2026-2", Readout.Fresh(unpublished)))
        assertNull(ScoreReminderPolicy.notice("", term.id, Readout.Fresh(unpublished)))
    }
}
