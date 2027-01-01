package edu.swun.aci.app.ui.campus.scores

import edu.swun.aci.app.ui.app.Palettes
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.scores.ScoreBoard
import edu.swun.aci.campus.scores.ScoreCourse
import edu.swun.aci.campus.scores.ScoreTerm
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 成绩页的「board → 文案」一次映射（#353）。
 *
 * 页面不重算均分 / 学分 / 门数：所有数字都来自 [ScoreBoard]，这里只断言投影出口。
 * 四态必须各说各话：`Missing` 不显示空成绩、`Stale` 必须标「数据较旧」、
 * `Failed` 按原因给验证或重试，不能伪装成空态。
 *
 * 红证明：
 * - 把 `Missing` 映射成 `Fresh(空 board)` 的空态 → 「没有数据时是重新同步而不是
 *   『尚未公布』」测试红；
 * - 把 `Stale` 当 `Fresh` → 「过期数据显示数据较旧与刷新」测试红。
 */
class ScoresPageProjectionTest {

    private val autumn = ScoreTerm("2026-2027-1", "2026-2027 第一学期")
    private val spring = ScoreTerm("2025-2026-2", "2025-2026 第二学期")
    private val terms = listOf(autumn, spring)

    private val board = ScoreBoard.of(
        term = autumn,
        published = true,
        courses = listOf(
            ScoreCourse("高等数学 A", "必修", 5.0, 92.0),
            ScoreCourse("数据结构", "必修", 4.0, 89.0),
            ScoreCourse("计算机网络", "必修", 3.0, null),
        ),
    )

    private fun project(
        readout: Readout<ScoreBoard>,
        selectedTermId: String = autumn.id,
        blurred: Boolean = false,
    ) = ScoresPageProjector.project(readout, terms, selectedTermId, blurred)

    @Test
    fun `已公布成绩给出概览与逐门行_未出分课程不进统计`() {
        val ui = project(Readout.Fresh(board))

        assertEquals(ScoresPhase.CONTENT, ui.phase)
        assertEquals(ScoresOverview("90.7", "9", "1"), ui.overview)
        assertEquals(3, ui.rows.size)
        assertEquals(
            ScoreRow("高等数学 A", "必修 · 已通过", "5 学分", "92", ScoreTone.HIGH),
            ui.rows[0],
        )
        assertEquals(ScoreTone.MID, ui.rows[1].tone)
        assertEquals(ScoreRow("计算机网络", "必修 · 未出分", "3 学分", "—", ScoreTone.PENDING), ui.rows[2])
        assertNull(ui.notice)
        assertNull(ui.action)
        assertNull(ui.emptyTitle)
    }

    @Test
    fun `未公布学期显示尚未公布与出分提醒而不是 0 分`() {
        val unpublished = ScoreBoard.of(autumn, published = false, courses = emptyList())
        val ui = project(Readout.Fresh(unpublished))

        assertEquals(ScoresPhase.NOT_PUBLISHED, ui.phase)
        assertNull(ui.overview)
        assertTrue(ui.rows.isEmpty())
        assertEquals("本学期成绩尚未公布", ui.emptyTitle)
        assertEquals("老师还在录入，成绩公布后会出现在这里", ui.emptyBody)
        assertEquals(ScoresAction(ScoresActionKind.REMIND, "出分后提醒我"), ui.action)
    }

    @Test
    fun `没有数据时是重新同步而不是尚未公布`() {
        val ui = project(Readout.Missing(ReadoutReason.NO_DATA))

        assertEquals(ScoresPhase.NO_DATA, ui.phase)
        assertNull(ui.overview)
        assertTrue(ui.rows.isEmpty())
        assertEquals("暂未同步到成绩数据", ui.emptyTitle)
        assertEquals(ScoresAction(ScoresActionKind.SYNC, "重新同步"), ui.action)
        // 红证明的锚点：它绝不能长得像「未公布」。
        assertNotEquals("本学期成绩尚未公布", ui.emptyTitle)
    }

    @Test
    fun `缓存损坏是显式失败而不是没有数据`() {
        val ui = project(Readout.Missing(ReadoutReason.CORRUPT))

        assertEquals(ScoresPhase.DATA_CORRUPT, ui.phase)
        assertEquals("本地成绩缓存损坏", ui.emptyTitle)
        assertEquals(ScoresAction(ScoresActionKind.SYNC, "重新同步"), ui.action)
        assertNotEquals("暂未同步到成绩数据", ui.emptyTitle)
    }

    @Test
    fun `过期数据显示数据较旧与刷新入口`() {
        val ui = project(Readout.Stale(board, Duration.ofMinutes(3)))

        assertEquals(ScoresPhase.STALE_CONTENT, ui.phase)
        assertEquals("数据较旧", ui.notice)
        assertEquals(ScoresAction(ScoresActionKind.REFRESH, "刷新"), ui.action)
        assertEquals(ScoresOverview("90.7", "9", "1"), ui.overview)
        assertNotEquals(ScoresPhase.CONTENT, ui.phase)
    }

    @Test
    fun `过期且未公布时仍标数据较旧并给刷新而不是出分提醒`() {
        val unpublished = ScoreBoard.of(autumn, published = false, courses = emptyList())
        val ui = project(Readout.Stale(unpublished, Duration.ofMinutes(3)))

        assertEquals("数据较旧", ui.notice)
        assertEquals(ScoresAction(ScoresActionKind.REFRESH, "刷新"), ui.action)
        assertEquals("本学期成绩尚未公布", ui.emptyTitle)
    }

    @Test
    fun `会话失效给统一验证卡_网络失败给重试`() {
        val session = project(Readout.Failed(ReadoutReason.SESSION))
        assertEquals(ScoresPhase.SESSION_EXPIRED, session.phase)
        assertEquals("需要重新验证校园账号", session.emptyTitle)
        assertEquals(ScoresAction(ScoresActionKind.VERIFY, "去验证"), session.action)

        val transport = project(Readout.Failed(ReadoutReason.TRANSPORT))
        assertEquals(ScoresPhase.TRANSPORT_FAILED, transport.phase)
        assertEquals("成绩没取到", transport.emptyTitle)
        assertEquals(ScoresAction(ScoresActionKind.RETRY, "重试"), transport.action)

        assertNotEquals(session.emptyTitle, transport.emptyTitle)
        assertNotEquals(session.action, transport.action)
    }

    @Test
    fun `四态标题与动作两两不同`() {
        val states = listOf(
            project(Readout.Missing(ReadoutReason.NO_DATA)),
            project(Readout.Failed(ReadoutReason.SESSION)),
            project(Readout.Failed(ReadoutReason.TRANSPORT)),
            project(Readout.Fresh(ScoreBoard.of(autumn, published = false, courses = emptyList()))),
        )
        assertEquals(4, states.map { it.emptyTitle }.toSet().size)
        assertEquals(4, states.map { it.action }.toSet().size)
    }

    @Test
    fun `模糊只改显示_投影出的数字与底层 board 都不变`() {
        val fresh = Readout.Fresh(board)
        val visible = project(fresh, blurred = false)
        val hidden = project(fresh, blurred = true)

        assertEquals(visible.phase, hidden.phase)
        assertEquals(visible.overview, hidden.overview)
        assertEquals(visible.rows, hidden.rows)
        assertEquals(false, visible.blurred)
        assertEquals(true, hidden.blurred)
        // 输入 board 是不可变值，投影不持有可写引用；再算一次仍是同一份数字。
        assertEquals(board, ScoreBoard.of(autumn, published = true, courses = board.courses))
    }

    @Test
    fun `隐藏时数字显示为占位点_恢复后原文返回`() {
        assertEquals("•••", maskedScore("90.7", hidden = true))
        assertEquals("•••", maskedScore("92", hidden = true))
        assertEquals("90.7", maskedScore("90.7", hidden = false))
        assertEquals("92", maskedScore("92", hidden = false))
    }

    @Test
    fun `学期 chip 标记当前选中项并保持原顺序`() {
        val ui = project(Readout.Missing(ReadoutReason.NO_DATA), selectedTermId = spring.id)

        assertEquals(
            listOf(
                ScoresChip(autumn.id, autumn.name, selected = false),
                ScoresChip(spring.id, spring.name, selected = true),
            ),
            ui.chips,
        )
    }

    @Test
    fun `从校历或首页进入时默认落在当前学期`() {
        assertEquals(autumn, defaultScoresTerm(terms, currentTermId = autumn.id))
        assertEquals(spring, defaultScoresTerm(terms, currentTermId = spring.id))
        // 当前学期不在两个 chip 里时退回第一项，不让页面空着。
        assertEquals(autumn, defaultScoresTerm(terms, currentTermId = "2024-2025-1"))
        assertNull(defaultScoresTerm(emptyList(), currentTermId = autumn.id))
    }

    @Test
    fun `分数档位按 90 与 60 两个边界划分`() {
        assertEquals(ScoreTone.HIGH, scoreTone(90.0))
        assertEquals(ScoreTone.MID, scoreTone(89.9))
        assertEquals(ScoreTone.LOW, scoreTone(59.9))
        assertEquals(ScoreTone.PENDING, scoreTone(null))
    }

    @Test
    fun `分数档位颜色两套主题都来自语义色`() {
        for ((name, p) in listOf("浅色" to Palettes.Light, "深色" to Palettes.Dark)) {
            assertEquals(name, p.status.ok, scoreToneColor(ScoreTone.HIGH, p))
            assertEquals(name, p.surface.ink, scoreToneColor(ScoreTone.MID, p))
            assertEquals(name, p.status.bad, scoreToneColor(ScoreTone.LOW, p))
            assertEquals(name, p.surface.ink4, scoreToneColor(ScoreTone.PENDING, p))
        }
    }

    @Test
    fun `学分与均分的显示格式不拖尾零`() {
        assertEquals("5 学分", creditsText(5.0))
        assertEquals("3.5 学分", creditsText(3.5))
        assertEquals("0 学分", creditsText(0.0))
        assertEquals("90.7", averageText(816.0 / 9.0))
        assertEquals("90.0", averageText(90.0))
    }

    @Test
    fun `等级制成绩在列表与投影中展示等级文本并算已出分`() {
        val graded = ScoreBoard.of(
            term = autumn,
            published = true,
            courses = listOf(
                ScoreCourse("高等数学 A", "必修", 5.0, 92.0),
                ScoreCourse("体育", "必修", 1.0, null, grade = "优"),
                ScoreCourse("军事理论", "必修", 2.0, null, grade = "不合格"),
                ScoreCourse("英语口语", "选修", 2.0, null, grade = "A"),
            ),
        )
        val ui = project(Readout.Fresh(graded))

        assertEquals(ScoresPhase.CONTENT, ui.phase)
        assertEquals(4, ui.rows.size)
        assertEquals(
            ScoreRow("体育", "必修 · 已通过", "1 学分", "优", ScoreTone.MID),
            ui.rows[1],
        )
        assertEquals(
            ScoreRow("军事理论", "必修 · 未通过", "2 学分", "不合格", ScoreTone.LOW),
            ui.rows[2],
        )
        assertEquals(ScoreRow("英语口语", "选修 · 已通过", "2 学分", "A", ScoreTone.MID), ui.rows[3])
        // 等级课不算未出分，也不把 0 分带进均分。
        assertEquals("92.0", ui.overview?.average)
        assertEquals("10", ui.overview?.credits)
    }

    @Test fun gradeOnlyAverageIsUnknownButARealZeroStillExists() {
        val grade = ScoreBoard.of(autumn, true, listOf(ScoreCourse("等级示例", "必修", 1.0, null, "合格")))
        val noAverage = project(Readout.Fresh(grade))
        assertEquals("—", noAverage.overview?.average)
        assertNull(noAverage.averageFraction)
        val zero = grade.copy(courses = listOf(ScoreCourse("真实零分", "必修", 1.0, 0.0)))
        val zeroUi = project(Readout.Fresh(zero))
        assertEquals("0.0", zeroUi.overview?.average)
        assertEquals(0f, zeroUi.averageFraction)
    }

    @Test fun pendingReadoutUsesOnlyMatchingKnownCoursesAndNotEmptyCache() {
        fun pending(readout: Readout<ScoreBoard>) =
            ScoresPageProjector.project(readout, terms, autumn.id, false, refreshing = true)
        val missing = pending(Readout.Missing(ReadoutReason.NO_DATA))
        assertEquals(ScoresPhase.LOADING, missing.phase)
        assertNull(missing.action)
        assertNull(missing.averageFraction)
        val matching = pending(Readout.Fresh(board))
        assertEquals("正在更新 · 暂显示已保存成绩", matching.notice)
        assertEquals(3, matching.rows.size)
        assertNull(matching.action)
        val wrong = pending(Readout.Fresh(board.copy(term = spring)))
        assertEquals(ScoresPhase.LOADING, wrong.phase)
        assertTrue(wrong.rows.isEmpty())
    }

    @Test fun completedWrongTermCannotDisplayOtherTermScores() {
        val ui = project(Readout.Fresh(board.copy(term = spring)))
        assertEquals(ScoresPhase.TRANSPORT_FAILED, ui.phase)
        assertTrue(ui.rows.isEmpty())
        assertEquals(ScoresActionKind.RETRY, ui.action?.kind)
    }
}
