package edu.swun.aci.app.ui.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 二级页预测性返回状态交接：松手提交必须从手势当前进度继续，不能把退出页面
 * 打回 `translationX=0 / alpha=1` 再重播退场。取消平滑回到 0，顶部返回按钮从 0 起步。
 */
class SecondaryBackMotionTest {

    private val child = SecondaryFrame(MeSub.SEMESTER_INSIGHT, 2)
    private val parent = SecondaryFrame(MeSub.TCONFIG, 1)

    private data class Visual(val offset: Float, val opacity: Float)

    /**
     * 把状态机持有的退出起始进度与 Shared Axis 退场转场合成的可观察画面。
     * 归一化屏宽为 1：退场位移 = 手势位移 + 0.82 × 缓动进度；透明度 = 手势透明度 × (1 - 缓动进度)。
     */
    private fun exitTimeline(
        snapshot: SecondaryBackSnapshot,
        frame: SecondaryFrame,
        samples: Int = 30,
    ): List<Visual> {
        val baseOffset = snapshot.offsetFractionFor(frame)
        val baseOpacity = snapshot.opacityFor(frame)
        val slideFraction = 1f - NavMotionTokens.SharedAxisOutgoingShiftFraction
        return (0..samples).map { index ->
            val t = index.toFloat() / samples
            val eased = NavMotionEasing.transform(t)
            Visual(
                offset = baseOffset + slideFraction * eased,
                opacity = baseOpacity * (1f - eased),
            )
        }
    }

    private fun assertCommitNeverFlashesBack(progress: Float) {
        val motion = SecondaryBackMotion()
        motion.updateDrag(child, progress)
        val beforeCommit = motion.snapshot
        val beforeOffset = beforeCommit.offsetFractionFor(child)
        val beforeOpacity = beforeCommit.opacityFor(child)
        assertEquals(progress, beforeCommit.progressFor(child), 0.0001f)
        assertEquals(1f - progress, beforeOpacity, 0.0001f)

        motion.commit(child)
        val committed = motion.snapshot
        assertEquals(child, committed.exitingFrame)
        assertEquals(progress, committed.exitingProgress, 0.0001f)
        assertEquals(progress, committed.offsetFractionFor(child), 0.0001f)
        assertEquals(1f - progress, committed.opacityFor(child), 0.0001f)
        assertEquals(SecondaryBackPhase.IDLE, committed.phase)

        val timeline = exitTimeline(committed, child)
        for (index in 1 until timeline.size) {
            val previous = timeline[index - 1]
            val current = timeline[index]
            assertTrue("位移必须单调向右：$previous -> $current", current.offset >= previous.offset - 0.0001f)
            assertTrue("透明度必须单调淡出：$previous -> $current", current.opacity <= previous.opacity + 0.0001f)
            // 绝对不能闪回原点或全不透明。
            assertTrue("提交后位移不能回到 0：$current", current.offset >= progress - 0.0001f)
            assertTrue("提交后透明度不能回到 1：$current", current.opacity <= 1f - progress + 0.0001f)
        }
        assertEquals(beforeOffset, timeline.first().offset, 0.0001f)
        assertEquals(beforeOpacity, timeline.first().opacity, 0.0001f)
        assertTrue("退场结束透明度应归零", timeline.last().opacity <= 0.0001f)
        assertTrue("退场结束页面应移出屏外或完全透明", timeline.last().offset >= 1f || timeline.last().opacity <= 0.0001f)
    }

    @Test
    fun 快速轻扫从部分进度提交_退出位移与透明度连续单调不回零() {
        assertCommitNeverFlashesBack(0.25f)
    }

    @Test
    fun 慢速拖到接近完成再提交_不闪回原点也不闪现全不透明() {
        assertCommitNeverFlashesBack(0.95f)
    }

    @Test
    fun 提交过程中父页面不继承子页面的退出位移() {
        val motion = SecondaryBackMotion()
        motion.updateDrag(child, 0.4f)
        motion.commit(child)
        val snapshot = motion.snapshot
        assertEquals(0.4f, snapshot.offsetFractionFor(child), 0.0001f)
        assertEquals(0f, snapshot.offsetFractionFor(parent), 0.0001f)
        assertEquals(0f, snapshot.progressFor(parent), 0.0001f)
        assertEquals(1f, snapshot.opacityFor(parent), 0.0001f)
    }

    @Test
    fun 取消手势平滑回到0_进度不回跳超过当前值() {
        val motion = SecondaryBackMotion()
        motion.updateDrag(child, 0.6f)
        assertTrue(motion.cancelDrag(child))
        val cancelling = motion.snapshot
        assertEquals(SecondaryBackPhase.CANCELLING, cancelling.phase)
        assertEquals(0.6f, cancelling.progressFor(child), 0.0001f)
        assertEquals(0.4f, cancelling.opacityFor(child), 0.0001f)

        var previousProgress = cancelling.progressFor(child)
        var previousOpacity = cancelling.opacityFor(child)
        var frames = 0
        var after = motion.snapshot
        while (after.phase == SecondaryBackPhase.CANCELLING && frames < 120) {
            motion.advance(16f)
            after = motion.snapshot
            val currentProgress = after.progressFor(child)
            val currentOpacity = after.opacityFor(child)
            assertTrue("取消回弹进度不能反增：$previousProgress -> $currentProgress", currentProgress <= previousProgress + 0.0001f)
            assertTrue("取消回弹透明度不能反降：$previousOpacity -> $currentOpacity", currentOpacity >= previousOpacity - 0.0001f)
            previousProgress = currentProgress
            previousOpacity = currentOpacity
            frames++
        }
        assertEquals(SecondaryBackPhase.IDLE, after.phase)
        assertNull(after.frame)
        assertEquals(0f, after.progressFor(child), 0.0001f)
        assertEquals(1f, after.opacityFor(child), 0.0001f)
    }

    @Test
    fun 顶部返回按钮从0起步_走同一状态机并单调退出() {
        val motion = SecondaryBackMotion()
        motion.commit(child)
        val committed = motion.snapshot
        assertEquals(child, committed.exitingFrame)
        assertEquals(0f, committed.offsetFractionFor(child), 0.0001f)
        assertEquals(1f, committed.opacityFor(child), 0.0001f)

        val timeline = exitTimeline(committed, child)
        for (index in 1 until timeline.size) {
            val previous = timeline[index - 1]
            val current = timeline[index]
            assertTrue("按钮返回位移必须单调向右：$previous -> $current", current.offset >= previous.offset - 0.0001f)
            assertTrue("按钮返回透明度必须单调淡出：$previous -> $current", current.opacity <= previous.opacity + 0.0001f)
        }
        assertEquals(0f, timeline.first().offset, 0.0001f)
        assertEquals(1f, timeline.first().opacity, 0.0001f)
        assertTrue(timeline.last().opacity <= 0.0001f)
    }

    @Test
    fun 所有二级页提交都保留当前进度() {
        for (sub in MeSub.entries) {
            val motion = SecondaryBackMotion()
            val frame = SecondaryFrame(sub, 1)
            motion.updateDrag(frame, 0.25f)
            motion.commit(frame)
            val snapshot = motion.snapshot
            assertEquals("$sub 提交后退出帧错误", frame, snapshot.exitingFrame)
            assertEquals("$sub 提交后进度被归零", 0.25f, snapshot.offsetFractionFor(frame), 0.0001f)
            assertEquals("$sub 提交后透明度闪回 1", 0.75f, snapshot.opacityFor(frame), 0.0001f)
        }
    }

    @Test
    fun 退场结束清理与目标帧同步不会误伤提交中的退场帧() {
        val motion = SecondaryBackMotion()
        motion.updateDrag(child, 0.5f)
        motion.commit(child)
        // 提交后目标变成父页：保留子页退场进度。
        motion.onTargetFrame(parent)
        assertEquals(child, motion.snapshot.exitingFrame)
        assertEquals(0.5f, motion.snapshot.exitingProgress, 0.0001f)
        // 同一帧重新进入时才清掉过期退场进度。
        motion.onTargetFrame(child)
        assertNull(motion.snapshot.exitingFrame)
        assertEquals(0f, motion.snapshot.progressFor(child), 0.0001f)

        // 正常退场结束后清理。
        val second = SecondaryBackMotion()
        second.updateDrag(child, 0.3f)
        second.commit(child)
        second.retireExiting(child)
        assertNull(second.snapshot.exitingFrame)
        assertFalse(second.snapshot.progressFor(child) > 0f)
    }

    @Test
    fun 外部切走页面时丢弃残留拖拽进度() {
        val motion = SecondaryBackMotion()
        motion.updateDrag(child, 0.4f)
        motion.onTargetFrame(null)
        val snapshot = motion.snapshot
        assertEquals(SecondaryBackPhase.IDLE, snapshot.phase)
        assertEquals(0f, snapshot.progressFor(child), 0.0001f)
    }

    @Test
    fun 缓动函数端点与单调性正确() {
        assertEquals(0f, NavMotionEasing.transform(0f), 0.0001f)
        assertEquals(1f, NavMotionEasing.transform(1f), 0.0001f)
        var previous = 0f
        for (index in 1..20) {
            val current = NavMotionEasing.transform(index / 20f)
            assertTrue(current >= previous)
            previous = current
        }
        assertEquals(1f, previous, 0.0001f)
    }
}
