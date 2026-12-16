package edu.swun.aci.campus.scores

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 成绩概览的计算口径（#353）。
 *
 * 只从**已公布**课程算均分 / 总学分 / 90 分以上：`score == null` 的课程表示还没出分，
 * 它既不参与统计，也不能被当成 0 分。术语学期未公布时整张 board 都不出数字。
 *
 * 红证明：把 `publishedCourses` 改成 `courses`（把未出分当 0 分），前三条断言会红；
 * 把 `published = false` 分支删掉，未公布学期会算出均分，相应断言会红。
 */
class ScoreBoardTest {

    private val term = ScoreTerm(id = "2026-2027-1", name = "2026-2027 第一学期")

    private fun course(name: String, credits: Double, score: Double?) =
        ScoreCourse(name = name, category = "必修", credits = credits, score = score)

    @Test
    fun `未出分的课程不参与均分与学分统计`() {
        val board = ScoreBoard.of(
            term = term,
            published = true,
            courses = listOf(
                course("高等数学 A", 5.0, 92.0),
                course("数据结构", 4.0, 89.0),
                course("计算机网络", 3.0, null),
            ),
        )

        // (92×5 + 89×4) / (5+4) = 816 / 9 = 90.666…
        assertEquals(816.0 / 9.0, board.average!!, 1e-9)
        assertEquals(9.0, board.totalCredits, 1e-9)
        assertEquals(1, board.above90)
        assertEquals(1, board.pendingCount)
    }

    @Test
    fun `未出分不会被当成 0 分拉低均分`() {
        val board = ScoreBoard.of(
            term = term,
            published = true,
            courses = listOf(
                course("高等数学 A", 5.0, 90.0),
                course("大学物理", 5.0, null),
            ),
        )

        assertEquals(90.0, board.average!!, 1e-9)
        assertEquals(5.0, board.totalCredits, 1e-9)
        assertEquals(1, board.publishedCourses.size)
        assertEquals(1, board.pendingCount)
    }

    @Test
    fun `整学期未公布时概览是空的而不是 0`() {
        val board = ScoreBoard.of(
            term = term,
            published = false,
            courses = listOf(course("高等数学 A", 5.0, 92.0)),
        )

        assertFalse(board.published)
        assertNull(board.average)
        assertEquals(0.0, board.totalCredits, 1e-9)
        assertEquals(0, board.above90)
        assertTrue(board.publishedCourses.isEmpty())
        // 整学期未公布时，载荷里带的课程一门都还没出分。
        assertEquals(1, board.pendingCount)
    }

    @Test
    fun `空成绩与全部未出分都返回空概览`() {
        val empty = ScoreBoard.of(term, published = true, courses = emptyList())
        assertNull(empty.average)
        assertEquals(0.0, empty.totalCredits, 1e-9)
        assertEquals(0, empty.above90)
        assertEquals(0, empty.pendingCount)

        val allPending = ScoreBoard.of(
            term,
            published = true,
            courses = listOf(course("高等数学 A", 5.0, null), course("数据结构", 4.0, null)),
        )
        assertNull(allPending.average)
        assertEquals(0.0, allPending.totalCredits, 1e-9)
        assertEquals(0, allPending.above90)
        assertEquals(2, allPending.pendingCount)
    }

    @Test
    fun `90 分以上按含 90 的边界计数`() {
        val board = ScoreBoard.of(
            term = term,
            published = true,
            courses = listOf(
                course("A", 1.0, 90.0),
                course("B", 1.0, 89.9),
                course("C", 1.0, 95.0),
                course("D", 1.0, 59.0),
            ),
        )

        assertEquals(2, board.above90)
        // 不及格课程仍是已公布课程，参与均分；这里只断言概览不吞掉它。
        assertEquals(4, board.publishedCourses.size)
    }

    @Test
    fun `零学分课程全部时退回简单平均`() {
        val board = ScoreBoard.of(
            term = term,
            published = true,
            courses = listOf(course("讲座 A", 0.0, 80.0), course("讲座 B", 0.0, 100.0)),
        )

        assertEquals(90.0, board.average!!, 1e-9)
        assertEquals(0.0, board.totalCredits, 1e-9)
    }

    @Test
    fun `等级成绩算已出分但不参与加权平均`() {
        val board = ScoreBoard.of(
            term = term,
            published = true,
            courses = listOf(
                ScoreCourse("高等数学 A", "必修", 5.0, 92.0),
                ScoreCourse("体育", "必修", 1.0, null, grade = "优"),
                ScoreCourse("军事理论", "必修", 2.0, null, grade = "合格"),
            ),
        )

        // 等级课不进均分，但不被当成未出分，也不被当 0 分拉低均分。
        assertEquals(92.0, board.average!!, 1e-9)
        assertEquals(8.0, board.totalCredits, 1e-9)
        assertEquals(1, board.above90)
        assertEquals(0, board.pendingCount)
        assertEquals(3, board.publishedCourses.size)
    }

    @Test
    fun `只有等级成绩时均分为空但课程仍算已出分`() {
        val board = ScoreBoard.of(
            term = term,
            published = true,
            courses = listOf(
                ScoreCourse("体育", "必修", 1.0, null, grade = "优"),
            ),
        )

        assertNull(board.average)
        assertEquals(0, board.pendingCount)
        assertEquals(1, board.publishedCourses.size)
    }
}
