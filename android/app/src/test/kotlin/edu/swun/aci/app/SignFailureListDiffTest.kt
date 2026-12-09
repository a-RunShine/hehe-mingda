package edu.swun.aci.app.ui.app

import edu.swun.aci.signer.SignFailure
import edu.swun.aci.signer.SignFailureReason
import edu.swun.aci.signer.SignFailureSource
import edu.swun.aci.signer.SignFailureStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 失败列表的插入位置与差异（#240）。
 *
 * 只断言纯规则：哪些行是新插入、插入到第几位、同一活动再次失败算原地更新、
 * 同一门课的新活动算新记录、已解决 / 已过期不进入列表。动画本身不在这里测。
 */
class SignFailureListDiffTest {

    private val now = 1_766_000_000_000L

    private fun row(
        activityId: String,
        courseName: String = "计算机组成原理(02)",
        courseTime: String = "08:30-10:05",
        reason: SignFailureReason = SignFailureReason.OUT_OF_SCOPE,
        occurredAt: Long = now - 60_000,
        expiresAt: Long = now + 600_000,
        detail: String = "status=200 code=500",
    ): SignFailureRow = SignFailureRow(
        activityId = activityId,
        reason = reason,
        courseName = courseName,
        roomName = "BX-109",
        courseTime = courseTime,
        reasonSummary = SignFailureProjector.reasonSummary(reason),
        reasonText = SignFailureProjector.reasonText(reason),
        detail = detail,
        occurredAtEpochMillis = occurredAt,
        expiresAtEpochMillis = expiresAt,
        primaryLabel = "去签到",
        primaryAction = SignFailureAction.OPEN_JWC,
    )

    @Test
    fun baselineMarksEverythingUnchangedSoOpeningDoesNotAnimate() {
        val rows = listOf(row("a"), row("b", courseTime = "10:20-11:55"))
        val diff = SignFailureListDiff.baseline(rows)

        assertEquals(0, diff.insertedCount)
        assertTrue(diff.updatedActivityIds.isEmpty())
        assertNull(diff.scrollTargetIndex)
        assertTrue(diff.entries.all { it.change == SignFailureRowChange.UNCHANGED })
    }

    @Test
    fun earlierFailureIsInsertedAtItsTimeOrderedPosition() {
        val previous = listOf(
            row("early", courseTime = "08:30-10:05"),
            row("late", courseTime = "14:00-15:35"),
        )
        val current = listOf(
            row("early", courseTime = "08:30-10:05"),
            row("middle", courseTime = "10:20-11:55"),
            row("late", courseTime = "14:00-15:35"),
        )

        val diff = SignFailureListDiffPolicy.diff(previous, current)

        assertEquals("较早的失败插到中间，不是永远追加", listOf(1), diff.insertedIndexes)
        assertEquals(1, diff.insertedCount)
        assertEquals(1, diff.scrollTargetIndex)
        assertEquals(SignFailureRowChange.INSERTED, diff.changeOf("middle"))
        assertEquals(SignFailureRowChange.UNCHANGED, diff.changeOf("early"))
        assertEquals(SignFailureRowChange.UNCHANGED, diff.changeOf("late"))
        assertTrue(diff.updatedActivityIds.isEmpty())
    }

    @Test
    fun laterFailureIsInsertedAtTheEnd() {
        val previous = listOf(row("early", courseTime = "08:30-10:05"))
        val current = listOf(
            row("early", courseTime = "08:30-10:05"),
            row("late", courseTime = "14:00-15:35"),
        )

        val diff = SignFailureListDiffPolicy.diff(previous, current)

        assertEquals(listOf(1), diff.insertedIndexes)
        assertEquals(SignFailureRowChange.INSERTED, diff.changeOf("late"))
    }

    @Test
    fun twoNewRowsGetBothPositionsAndScrollToTheLowest() {
        val previous = listOf(row("early", courseTime = "08:30-10:05"))
        val current = listOf(
            row("earliest", courseTime = "08:00-08:45"),
            row("early", courseTime = "08:30-10:05"),
            row("late", courseTime = "14:00-15:35"),
        )

        val diff = SignFailureListDiffPolicy.diff(previous, current)

        assertEquals(listOf(0, 2), diff.insertedIndexes)
        assertEquals("一次插入多条时滚到最靠下的一条", 2, diff.scrollTargetIndex)
    }

    @Test
    fun sameActivityAgainIsAnInPlaceUpdateNotANewRow() {
        val previous = listOf(row("act-1", occurredAt = now - 120_000))
        // 同一活动重试：文字可以完全一样，只有发生时间变了。
        val current = listOf(row("act-1", occurredAt = now - 60_000))

        val diff = SignFailureListDiffPolicy.diff(previous, current)

        assertEquals("同一节课再失败不新增行", 0, diff.insertedCount)
        assertEquals(listOf("act-1"), diff.updatedActivityIds)
        assertEquals(SignFailureRowChange.UPDATED, diff.changeOf("act-1"))
        assertNull(diff.scrollTargetIndex)
        assertEquals("行数不变，布局不变", 1, diff.entries.size)
    }

    @Test
    fun identicalRetryRecordIsUnchanged() {
        val previous = listOf(row("act-1"))
        val current = listOf(row("act-1"))

        val diff = SignFailureListDiffPolicy.diff(previous, current)

        assertEquals(0, diff.insertedCount)
        assertTrue(diff.updatedActivityIds.isEmpty())
        assertEquals(SignFailureRowChange.UNCHANGED, diff.changeOf("act-1"))
    }

    @Test
    fun newSignActivityForTheSameCourseCountsAsANewRow() {
        val previous = listOf(row("act-1", courseName = "大学英语"))
        val current = listOf(
            row("act-1", courseName = "大学英语"),
            row("act-2", courseName = "大学英语", courseTime = "10:20-11:55"),
        )

        val diff = SignFailureListDiffPolicy.diff(previous, current)

        assertEquals("同一门课的新签到活动是新记录（#220 第 10 节）", listOf(1), diff.insertedIndexes)
        assertEquals(SignFailureRowChange.INSERTED, diff.changeOf("act-2"))
    }

    @Test
    fun removedRowsLeaveNoEntryAndDoNotAnimate() {
        val previous = listOf(row("a"), row("resolved"), row("expired"))
        val current = listOf(row("a"))

        val diff = SignFailureListDiffPolicy.diff(previous, current)

        assertEquals(0, diff.insertedCount)
        assertTrue(diff.updatedActivityIds.isEmpty())
        assertEquals(listOf("a"), diff.entries.map { it.row.activityId })
    }

    @Test
    fun projectorFiltersResolvedExpiredAndManualTestBeforeTheDiff() {
        fun failure(
            activityId: String,
            status: SignFailureStatus = SignFailureStatus.OPEN,
            source: SignFailureSource = SignFailureSource.AUTO,
            expiresAt: Long = now + 600_000,
            courseTime: String = "08:30-10:05",
        ) = SignFailure(
            activityId = activityId,
            courseName = "大学物理",
            roomName = "BX-201",
            courseTime = courseTime,
            occurredAtEpochMillis = now - 60_000,
            expiresAtEpochMillis = expiresAt,
            reason = SignFailureReason.OUT_OF_SCOPE,
            status = status,
            source = source,
        )

        val projection = SignFailureProjector.project(
            SignFailureFacts(
                failures = listOf(
                    failure("open", courseTime = "08:30-10:05"),
                    // 下面这些都已不可见：不能让它们成为插入动画的目标。
                    failure("resolved", status = SignFailureStatus.RESOLVED),
                    failure("expired", status = SignFailureStatus.EXPIRED),
                    failure("expired-by-time", expiresAt = now - 1),
                    failure("manual", source = SignFailureSource.MANUAL_TEST),
                ),
                nowEpochMillis = now,
            ),
        )

        val diff = SignFailureListDiffPolicy.diff(emptyList(), projection.list.rows)

        assertEquals(listOf("open"), projection.list.rows.map { it.activityId })
        assertEquals(listOf(0), diff.insertedIndexes)
        assertEquals(1, diff.insertedCount)
    }
}
