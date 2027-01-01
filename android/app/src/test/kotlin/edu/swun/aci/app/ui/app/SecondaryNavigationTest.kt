package edu.swun.aci.app.ui.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 二级页导航深模块的行为单测（[SecondaryNavModel]）。
 *
 * 覆盖所有进出路径：列表进入、栈内深入、按钮返回、预测性返回手势（慢滑 / 快滑 /
 * 取消）、退场中途重开同一项 / 改开另一项、快速连点不同项、减弱动画直切。
 * 只断言对外可观察画面（每帧的横向偏移与不透明度），不测内部字段。
 */
class SecondaryNavigationTest {

    private val frameA = SecondaryFrame(MeSub.ACCOUNT, 1)
    private val frameB = SecondaryFrame(MeSub.APPEARANCE, 1)
    private val parentFrame = SecondaryFrame(MeSub.TCONFIG, 1)
    private val childFrame = SecondaryFrame(MeSub.INSIGHT, 2)
    private val epsilon = 0.0001f

    private fun settle(model: SecondaryNavModel, stepMs: Float = 16f): List<SecondaryScene> {
        val scenes = mutableListOf(model.scene())
        var guard = 0
        while (model.scene().animating && !model.scene().gestureActive && guard < 200) {
            model.advance(stepMs)
            scenes += model.scene()
            guard++
        }
        assertTrue("转场没有在有限帧内收敛", guard < 200)
        assertFalse("转场结束后不应还需要帧", model.scene().animating)
        return scenes
    }

    private fun SecondaryScene.page(frame: SecondaryFrame): SecondaryPageVisual =
        pages.filter { it.frame == frame }.single()

    private fun List<SecondaryScene>.valuesOf(frame: SecondaryFrame): List<SecondaryPageVisual> =
        mapNotNull { scene -> scene.pages.firstOrNull { it.frame == frame } }

    private fun assertSceneValid(scene: SecondaryScene) {
        assertEquals(
            "同一帧里不能出现重复页面",
            scene.pages.size,
            scene.pages.map { it.frame }.toSet().size,
        )
        scene.pages.forEach { page ->
            assertTrue("偏移越界：$page", page.offsetFraction in -1.0001f..1.0001f)
            assertEquals("转场中页面必须保持不透明：$page", 1f, page.alpha, epsilon)
        }
        if (!scene.animating && !scene.gestureActive) {
            val target = scene.target
            if (target == null) {
                assertEquals(emptyList<SecondaryPageVisual>(), scene.pages)
            } else {
                assertEquals(listOf(SecondaryPageVisual(target, 0f, 1f)), scene.pages)
            }
        }
    }

    private fun assertMonotonic(values: List<Float>, increasing: Boolean, label: String) {
        for (index in 1 until values.size) {
            val previous = values[index - 1]
            val current = values[index]
            if (increasing) {
                assertTrue("$label 不应回退：$previous -> $current", current >= previous - epsilon)
            } else {
                assertTrue("$label 不应回退：$previous -> $current", current <= previous + epsilon)
            }
        }
    }

    @Test
    fun `列表进入从右侧滑入_返回向右滑出且全程不透明`() {
        val model = SecondaryNavModel()
        model.open(MeSub.ACCOUNT)
        val enterStart = model.scene()
        assertSceneValid(enterStart)
        assertEquals(frameA, enterStart.target)
        assertTrue(enterStart.animating)
        assertEquals(SecondaryPageVisual(frameA, 1f, 1f), enterStart.page(frameA))

        val enter = settle(model)
        enter.forEach(::assertSceneValid)
        assertEquals(SecondaryPageVisual(frameA, 0f, 1f), enter.last().pages.single())
        assertMonotonic(enter.valuesOf(frameA).map { it.offsetFraction }, increasing = false, "进入位移")

        model.pop()
        val exitStart = model.scene()
        assertSceneValid(exitStart)
        assertNull(exitStart.target)
        assertEquals(SecondaryPageVisual(frameA, 0f, 1f), exitStart.page(frameA))
        val exit = settle(model)
        exit.forEach(::assertSceneValid)
        assertTrue(exit.last().pages.isEmpty())
        assertMonotonic(exit.valuesOf(frameA).map { it.offsetFraction }, increasing = true, "返回位移")
    }

    @Test
    fun `二次确认重复点同一项不重播动画`() {
        val model = SecondaryNavModel()
        model.open(MeSub.ACCOUNT)
        settle(model)
        val stable = model.scene()
        model.open(MeSub.ACCOUNT)
        assertEquals(stable, model.scene())
        assertFalse(model.scene().animating)
    }

    @Test
    fun `栈内深入前进_返回镜像且父页与子页同时连续`() {
        val model = SecondaryNavModel()
        model.open(MeSub.TCONFIG)
        settle(model)
        model.push(MeSub.INSIGHT)

        val forwardStart = model.scene()
        assertSceneValid(forwardStart)
        assertEquals(childFrame, forwardStart.target)
        assertEquals(SecondaryPageVisual(parentFrame, 0f, 1f), forwardStart.page(parentFrame))
        assertEquals(SecondaryPageVisual(childFrame, 1f, 1f), forwardStart.page(childFrame))

        val forward = settle(model)
        forward.forEach(::assertSceneValid)
        assertEquals(listOf(SecondaryPageVisual(childFrame, 0f, 1f)), forward.last().pages)
        assertMonotonic(forward.valuesOf(parentFrame).map { it.offsetFraction }, increasing = false, "父页左移")
        assertMonotonic(forward.valuesOf(childFrame).map { it.offsetFraction }, increasing = false, "子页进入位移")

        model.pop()
        val backStart = model.scene()
        assertSceneValid(backStart)
        assertEquals(parentFrame, backStart.target)
        // 返回是前进的镜像：父页从左侧进入，子页向右退出。
        assertEquals(SecondaryPageVisual(parentFrame, -1f, 1f), backStart.page(parentFrame))
        assertEquals(SecondaryPageVisual(childFrame, 0f, 1f), backStart.page(childFrame))
        // 子页画在父页上方，退场页覆盖进入页。
        assertEquals(listOf(parentFrame, childFrame), backStart.pages.map { it.frame })

        val back = settle(model)
        back.forEach(::assertSceneValid)
        assertEquals(listOf(SecondaryPageVisual(parentFrame, 0f, 1f)), back.last().pages)
        assertMonotonic(back.valuesOf(parentFrame).map { it.offsetFraction }, increasing = true, "父页回正")
        assertMonotonic(back.valuesOf(childFrame).map { it.offsetFraction }, increasing = true, "子页右退")
    }

    @Test
    fun `快速连点不同项_只保留最后一项且画面不跳变`() {
        val model = SecondaryNavModel()
        model.open(MeSub.ACCOUNT)
        model.advance(80f)
        val beforeSecond = model.scene()
        assertSceneValid(beforeSecond)
        val aMid = beforeSecond.page(frameA)
        assertTrue("第一项应还在进场途中", aMid.offsetFraction > 0.02f)

        model.open(MeSub.APPEARANCE)
        val afterSecond = model.scene()
        assertSceneValid(afterSecond)
        assertEquals(frameB, afterSecond.target)
        // 已存在的页从当前画面继续，不跳回起点。
        assertEquals(aMid, afterSecond.page(frameA))
        assertEquals(SecondaryPageVisual(frameB, 1f, 1f), afterSecond.page(frameB))

        model.advance(64f)
        val beforeThird = model.scene()
        model.open(MeSub.ABOUT)
        val afterThird = model.scene()
        assertSceneValid(afterThird)
        assertEquals(SecondaryFrame(MeSub.ABOUT, 1), afterThird.target)
        // 仍在画面里的页保持连续，新目标从右侧进入。
        beforeThird.pages.forEach { visual ->
            if (visual.frame != SecondaryFrame(MeSub.ABOUT, 1)) {
                assertEquals(visual, afterThird.page(visual.frame))
            }
        }
        assertEquals(
            SecondaryPageVisual(SecondaryFrame(MeSub.ABOUT, 1), 1f, 1f),
            afterThird.page(SecondaryFrame(MeSub.ABOUT, 1)),
        )

        val done = settle(model)
        done.forEach(::assertSceneValid)
        assertEquals(
            listOf(SecondaryPageVisual(SecondaryFrame(MeSub.ABOUT, 1), 0f, 1f)),
            done.last().pages,
        )
        assertTrue(done.last().pages.none { it.frame == frameA || it.frame == frameB })
    }

    @Test
    fun `退场中途立刻重开同一项_从当前进度平滑回位`() {
        val model = SecondaryNavModel()
        model.open(MeSub.ACCOUNT)
        settle(model)
        model.pop()
        model.advance(104f)
        val exiting = model.scene()
        assertSceneValid(exiting)
        val mid = exiting.page(frameA)
        assertTrue("退场应有可见位移", mid.offsetFraction > 0.1f)
        
        model.open(MeSub.ACCOUNT)
        val reopened = model.scene()
        assertSceneValid(reopened)
        assertEquals(frameA, reopened.target)
        assertEquals("重开同一项不能跳回起点", mid, reopened.page(frameA))
        assertTrue(reopened.animating)

        val timeline = settle(model)
        timeline.forEach(::assertSceneValid)
        assertEquals(listOf(SecondaryPageVisual(frameA, 0f, 1f)), timeline.last().pages)
        // 位移单调向回（向右偏移越来越小），全程保持不透明。
        assertMonotonic(timeline.valuesOf(frameA).map { it.offsetFraction }, increasing = false, "重开位移")
    }

    @Test
    fun `退场中途立刻改开另一项_旧页退干净新页完整落位`() {
        val model = SecondaryNavModel()
        model.open(MeSub.ACCOUNT)
        settle(model)
        model.pop()
        model.advance(104f)
        val exiting = model.scene()
        val oldMid = exiting.page(frameA)
        assertTrue(oldMid.offsetFraction > 0.1f)

        model.open(MeSub.APPEARANCE)
        val retargeted = model.scene()
        assertSceneValid(retargeted)
        assertEquals(frameB, retargeted.target)
        assertEquals("旧页应从当前退场进度继续", oldMid, retargeted.page(frameA))
        assertEquals(SecondaryPageVisual(frameB, 1f, 1f), retargeted.page(frameB))

        val timeline = settle(model)
        timeline.forEach(::assertSceneValid)
        assertEquals(listOf(SecondaryPageVisual(frameB, 0f, 1f)), timeline.last().pages)
        assertMonotonic(timeline.valuesOf(frameA).map { it.offsetFraction }, increasing = true, "旧页继续右退")
        assertMonotonic(timeline.valuesOf(frameB).map { it.offsetFraction }, increasing = false, "新页进入位移")
    }

    @Test
    fun `慢滑返回_手势画面联动父页并原进度提交退场`() {
        val model = SecondaryNavModel()
        model.open(MeSub.TCONFIG)
        settle(model)
        model.push(MeSub.INSIGHT)
        settle(model)

        val slows = listOf(0.05f, 0.18f, 0.36f, 0.58f, 0.77f, 0.92f)
        for (progress in slows) {
            model.drag(progress)
            val scene = model.scene()
            assertSceneValid(scene)
            assertTrue(scene.gestureActive)
            assertEquals(childFrame, scene.target)
            assertEquals(SecondaryPageVisual(childFrame, progress, 1f), scene.page(childFrame))
            // 拖得越深，父页越从左侧露出来。
            assertEquals(
                SecondaryPageVisual(parentFrame, -(1f - progress), 1f),
                scene.page(parentFrame),
            )
            assertEquals(listOf(parentFrame, childFrame), scene.pages.map { it.frame })
        }

        val beforeCommit = model.scene()
        model.commitDrag()
        val committed = model.scene()
        assertSceneValid(committed)
        assertFalse(committed.gestureActive)
        assertTrue(committed.animating)
        assertEquals(parentFrame, committed.target)
        assertEquals("提交不能闪回位移起点", beforeCommit.page(childFrame), committed.page(childFrame))
        assertEquals("提交不能闪回父页画面起点", beforeCommit.page(parentFrame), committed.page(parentFrame))

        val timeline = settle(model)
        timeline.forEach(::assertSceneValid)
        assertEquals(listOf(SecondaryPageVisual(parentFrame, 0f, 1f)), timeline.last().pages)
        assertMonotonic(timeline.valuesOf(childFrame).map { it.offsetFraction }, increasing = true, "提交后子页继续右退")
        assertMonotonic(timeline.valuesOf(parentFrame).map { it.offsetFraction }, increasing = true, "提交后父页继续回正")
    }

    @Test
    fun `进场中途开始返回手势_从当前位移接管不跳回起点`() {
        val model = SecondaryNavModel()
        model.open(MeSub.ACCOUNT)
        model.advance(96f)
        val entering = model.scene()
        val mid = entering.page(frameA)
        assertTrue("应还在进场途中", mid.offsetFraction > 0.02f)

        // 系统首个手势事件通常接近 0，但页面此刻已经滑入一段距离，不能跳回起点。
        model.drag(0.01f)
        val takenOver = model.scene()
        assertSceneValid(takenOver)
        assertTrue(takenOver.gestureActive)
        assertEquals(mid, takenOver.page(frameA))

        // 继续拖动时按事件增量推进。
        model.drag(0.21f)
        val dragged = model.scene()
        assertValidHandover(dragged, mid, expectedDelta = 0.2f)
    }

    private fun assertValidHandover(scene: SecondaryScene, mid: SecondaryPageVisual, expectedDelta: Float) {
        val page = scene.page(frameA)
        assertEquals((mid.offsetFraction + expectedDelta).coerceAtMost(1f), page.offsetFraction, epsilon)
        assertEquals(1f, page.alpha, epsilon)
    }

    @Test
    fun `快滑从低进度提交_同样连续退出并回到主壳`() {
        val model = SecondaryNavModel()
        model.open(MeSub.ACCOUNT)
        settle(model)

        model.drag(0.08f)
        val before = model.scene()
        assertSceneValid(before)
        assertEquals(SecondaryPageVisual(frameA, 0.08f, 1f), before.page(frameA))
        model.commitDrag()
        val committed = model.scene()
        assertSceneValid(committed)
        assertNull(committed.target)
        assertEquals(before.page(frameA), committed.page(frameA))

        var previousOffset = committed.page(frameA).offsetFraction
        val timeline = settle(model)
        timeline.forEach(::assertSceneValid)
        for (page in timeline.valuesOf(frameA)) {
            assertTrue("快滑提交后位移不能回跳", page.offsetFraction >= previousOffset - epsilon)
            assertEquals("快滑提交后页面必须保持不透明", 1f, page.alpha, epsilon)
            previousOffset = page.offsetFraction
        }
        assertTrue(timeline.last().pages.isEmpty())
    }

    @Test
    fun `取消手势平滑回到全屏且进度不回跳`() {
        val model = SecondaryNavModel()
        model.open(MeSub.TCONFIG)
        settle(model)
        model.push(MeSub.INSIGHT)
        settle(model)

        model.drag(0.6f)
        model.cancelDrag()
        val cancelling = model.scene()
        assertSceneValid(cancelling)
        assertFalse(cancelling.gestureActive)
        assertTrue(cancelling.animating)
        assertEquals(childFrame, cancelling.target)
        val cancellingChild = cancelling.page(childFrame)
        assertEquals(0.6f, cancellingChild.offsetFraction, epsilon)
        assertEquals(1f, cancellingChild.alpha, epsilon)
        val cancellingParent = cancelling.page(parentFrame)
        assertEquals(-0.4f, cancellingParent.offsetFraction, epsilon)
        assertEquals(1f, cancellingParent.alpha, epsilon)

        val timeline = settle(model)
        timeline.forEach(::assertSceneValid)
        assertEquals(listOf(SecondaryPageVisual(childFrame, 0f, 1f)), timeline.last().pages)
        assertMonotonic(timeline.valuesOf(childFrame).map { it.offsetFraction }, increasing = false, "取消回正位移")
        assertMonotonic(timeline.valuesOf(parentFrame).map { it.offsetFraction }, increasing = false, "父页退回左侧")
    }

    @Test
    fun `零进度取消直接落位不产生空转场`() {
        val model = SecondaryNavModel()
        model.open(MeSub.ACCOUNT)
        settle(model)
        model.drag(0f)
        model.cancelDrag()
        val scene = model.scene()
        assertSceneValid(scene)
        assertFalse(scene.animating)
        assertEquals(listOf(SecondaryPageVisual(frameA, 0f, 1f)), scene.pages)
    }

    @Test
    fun `手势拖动中按返回按钮按当前进度提交不回到全屏`() {
        val model = SecondaryNavModel()
        model.open(MeSub.TCONFIG)
        settle(model)
        model.push(MeSub.INSIGHT)
        settle(model)
        model.drag(0.45f)
        val dragging = model.scene()
        model.pop()
        val committed = model.scene()
        assertSceneValid(committed)
        assertEquals(parentFrame, committed.target)
        assertEquals(dragging.page(childFrame), committed.page(childFrame))
        assertEquals(dragging.page(parentFrame), committed.page(parentFrame))
        settle(model)
        assertEquals(parentFrame, model.scene().target)
    }

    @Test
    fun `转场中途再次返回_逐层弹出不留幽灵页`() {
        val model = SecondaryNavModel()
        model.open(MeSub.TCONFIG)
        settle(model)
        model.push(MeSub.INSIGHT)
        settle(model)
        model.pop()
        model.advance(56f)
        assertEquals(MeSub.TCONFIG, model.target?.sub)
        model.pop()
        assertNull(model.target)
        val timeline = settle(model)
        timeline.forEach(::assertSceneValid)
        assertTrue(timeline.last().pages.isEmpty())
        assertFalse(model.scene().animating)
    }

    @Test
    fun `转场中途清空_立刻无残影且不再占用帧`() {
        val model = SecondaryNavModel()
        model.open(MeSub.ACCOUNT)
        model.advance(80f)
        assertTrue(model.scene().animating)
        model.clear()
        val scene = model.scene()
        assertSceneValid(scene)
        assertNull(scene.target)
        assertTrue(scene.pages.isEmpty())
        assertFalse(scene.animating)
        assertFalse(model.advance(16f))
    }

    @Test
    fun `减弱动画时进入切换返回清空全部直切`() {
        val model = SecondaryNavModel(reducedMotion = true)
        model.open(MeSub.TCONFIG)
        var scene = model.scene()
        assertSceneValid(scene)
        assertFalse(scene.animating)
        assertEquals(listOf(SecondaryPageVisual(parentFrame, 0f, 1f)), scene.pages)

        model.push(MeSub.INSIGHT)
        scene = model.scene()
        assertSceneValid(scene)
        assertFalse(scene.animating)
        assertEquals(listOf(SecondaryPageVisual(childFrame, 0f, 1f)), scene.pages)

        // 减弱动画下手势不驱动位移，直接按返回。
        model.drag(0.5f)
        scene = model.scene()
        assertFalse(scene.gestureActive)
        assertEquals(listOf(SecondaryPageVisual(childFrame, 0f, 1f)), scene.pages)

        model.pop()
        scene = model.scene()
        assertSceneValid(scene)
        assertFalse(scene.animating)
        assertEquals(listOf(SecondaryPageVisual(parentFrame, 0f, 1f)), scene.pages)

        model.pop()
        scene = model.scene()
        assertSceneValid(scene)
        assertFalse(scene.animating)
        assertTrue(scene.pages.isEmpty())

        model.open(MeSub.ACCOUNT)
        model.clear()
        assertTrue(model.scene().pages.isEmpty())
        assertFalse(model.scene().animating)
    }

    @Test
    fun `所有二级页入口都走同一套进入与返回路径`() {
        for (sub in MeSub.entries) {
            val model = SecondaryNavModel()
            model.open(sub)
            val entered = settle(model)
            entered.forEach(::assertSceneValid)
            val frame = SecondaryFrame(sub, 1)
            assertMonotonic(entered.valuesOf(frame).map { it.offsetFraction }, increasing = false, "$sub 进入位移")
            assertEquals(listOf(SecondaryPageVisual(frame, 0f, 1f)), entered.last().pages)

            model.pop()
            val exited = settle(model)
            exited.forEach(::assertSceneValid)
            assertTrue("$sub 返回后应为空壳", exited.last().pages.isEmpty())
            assertNull(exited.last().target)
        }
    }

    @Test
    fun `advance 忽略非有限与负增量且不被 NaN 污染`() {
        val model = SecondaryNavModel()
        model.open(MeSub.ACCOUNT)
        for (delta in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -50f, 0f)) {
            assertTrue("转场中 advance($delta) 应继续要帧", model.advance(delta))
            val offset = model.scene().page(frameA).offsetFraction
            assertTrue("advance($delta) 后偏移必须是有限值：$offset", offset.isFinite())
            assertEquals("advance($delta) 不应改变画面", 1f, offset, epsilon)
        }
        // 坏增量不会卡死状态机：后续正常帧仍把它推到终点。
        val timeline = settle(model)
        timeline.forEach(::assertSceneValid)
        assertEquals(listOf(SecondaryPageVisual(frameA, 0f, 1f)), timeline.last().pages)
        assertFalse(model.advance(16f))
    }

    @Test
    fun `大帧间隔一次收尾后快速重定目标仍收敛`() {
        val model = SecondaryNavModel()
        model.open(MeSub.ACCOUNT)
        assertFalse("单帧给足时长应直接收尾", model.advance(10_000f))
        assertFalse(model.scene().animating)
        assertEquals(listOf(SecondaryPageVisual(frameA, 0f, 1f)), model.scene().pages)

        // 掉帧后立刻连点不同二级页：目标是最后一个且最终不留幽灵页。
        model.open(MeSub.TCONFIG)
        assertTrue(model.advance(80f))
        model.push(MeSub.INSIGHT)
        assertFalse(model.advance(10_000f))
        assertFalse(model.scene().animating)
        model.open(MeSub.APPEARANCE)
        val done = settle(model)
        done.forEach(::assertSceneValid)
        assertEquals(
            listOf(SecondaryPageVisual(SecondaryFrame(MeSub.APPEARANCE, 1), 0f, 1f)),
            done.last().pages,
        )
    }

    @Test
    fun `空栈与合法边界动作没有副作用`() {
        val model = SecondaryNavModel()
        model.pop()
        model.clear()
        model.cancelDrag()
        model.commitDrag()
        assertFalse(model.advance(16f))
        val scene = model.scene()
        assertNull(scene.target)
        assertTrue(scene.pages.isEmpty())
        assertFalse(scene.animating)

        model.open(MeSub.ACCOUNT)
        settle(model)
        model.drag(2f)
        assertEquals(1f, model.scene().page(frameA).offsetFraction, epsilon)
        model.drag(-1f)
        assertEquals(0f, model.scene().page(frameA).offsetFraction, epsilon)
        model.commitDrag()
        settle(model)
        assertNull(model.target)
        assertTrue(model.scene().pages.isEmpty())
    }

    @Test
    fun `父页标题按当前栈深度给出`() {
        val model = SecondaryNavModel()
        assertEquals(null, model.parentTitleAt(1))
        model.open(MeSub.TCONFIG)
        settle(model)
        model.push(MeSub.INSIGHT)
        settle(model)
        assertEquals(MeSub.TCONFIG.title, model.parentTitleAt(2))
        assertEquals(null, model.parentTitleAt(1))
        assertNull(model.parentTitleAt(4))
        model.pop()
        settle(model)
        assertEquals(null, model.parentTitleAt(1))
    }

    @Test
    fun `首页校园三入口与我的二级页共用同一套进入与返回转场`() {
        for (campus in SecondaryPage.Campus.entries) {
            val model = SecondaryNavModel()
            model.open(campus)
            val frame = SecondaryFrame(campus, 1)
            val enterStart = model.scene()
            assertSceneValid(enterStart)
            assertEquals(frame, enterStart.target)
            assertTrue("$campus 应走转场而不是直切", enterStart.animating)
            assertEquals(SecondaryPageVisual(frame, 1f, 1f), enterStart.page(frame))

            val enter = settle(model)
            enter.forEach(::assertSceneValid)
            assertMonotonic(enter.valuesOf(frame).map { it.offsetFraction }, increasing = false, "$campus 进入位移")
            assertEquals(listOf(SecondaryPageVisual(frame, 0f, 1f)), enter.last().pages)

            model.pop()
            val exitStart = model.scene()
            assertSceneValid(exitStart)
            assertNull(exitStart.target)
            assertEquals(SecondaryPageVisual(frame, 0f, 1f), exitStart.page(frame))
            val exit = settle(model)
            exit.forEach(::assertSceneValid)
            assertTrue("$campus 返回后应回到主壳", exit.last().pages.isEmpty())
            assertMonotonic(exit.valuesOf(frame).map { it.offsetFraction }, increasing = true, "$campus 返回位移")
        }
    }

    @Test
    fun `校园页返回按钮标签是首页且慢滑返回按原进度提交`() {
        val model = SecondaryNavModel()
        val campus = SecondaryPage.Campus.EMPTY_ROOMS
        val frame = SecondaryFrame(campus, 1)
        model.open(campus)
        settle(model)
        assertEquals("首页", model.backLabelFor(frame))

        model.drag(0.42f)
        val dragging = model.scene()
        assertSceneValid(dragging)
        assertTrue(dragging.gestureActive)
        assertEquals(SecondaryPageVisual(frame, 0.42f, 1f), dragging.page(frame))
        model.commitDrag()
        val committed = model.scene()
        assertSceneValid(committed)
        assertNull(committed.target)
        assertEquals(dragging.page(frame), committed.page(frame))
        val timeline = settle(model)
        timeline.forEach(::assertSceneValid)
        assertTrue(timeline.last().pages.isEmpty())
        assertMonotonic(timeline.valuesOf(frame).map { it.offsetFraction }, increasing = true, "校园页提交后右退")
    }

    @Test
    fun `校园页转场中途改开另一入口不跳变且减弱动画直切`() {
        val model = SecondaryNavModel()
        model.open(SecondaryPage.Campus.SCORES)
        model.advance(96f)
        val mid = model.scene()
        assertTrue(mid.animating)
        model.open(SecondaryPage.Campus.CALENDAR)
        val retargeted = model.scene()
        assertSceneValid(retargeted)
        assertEquals(SecondaryFrame(SecondaryPage.Campus.CALENDAR, 1), retargeted.target)
        assertEquals(mid.page(SecondaryFrame(SecondaryPage.Campus.SCORES, 1)), retargeted.page(SecondaryFrame(SecondaryPage.Campus.SCORES, 1)))
        val done = settle(model)
        done.forEach(::assertSceneValid)
        assertEquals(
            listOf(SecondaryPageVisual(SecondaryFrame(SecondaryPage.Campus.CALENDAR, 1), 0f, 1f)),
            done.last().pages,
        )

        val reduced = SecondaryNavModel(reducedMotion = true)
        reduced.open(SecondaryPage.Campus.CALENDAR)
        assertFalse(reduced.scene().animating)
        assertEquals(
            listOf(SecondaryPageVisual(SecondaryFrame(SecondaryPage.Campus.CALENDAR, 1), 0f, 1f)),
            reduced.scene().pages,
        )
        reduced.drag(0.5f)
        assertFalse(reduced.scene().gestureActive)
        reduced.pop()
        assertTrue(reduced.scene().pages.isEmpty())
    }

    @Test
    fun `校车与校园页各自独立打开且返回都回到首页`() {
        val model = SecondaryNavModel()
        model.open(MeSub.BUS)
        settle(model)
        assertEquals("首页", model.backLabelFor(SecondaryFrame(MeSub.BUS, 1)))
        model.open(SecondaryPage.Campus.EMPTY_ROOMS)
        settle(model)
        assertEquals(listOf(SecondaryPage.Campus.EMPTY_ROOMS), model.stackSnapshot)
        assertEquals("首页", model.backLabelFor(SecondaryFrame(SecondaryPage.Campus.EMPTY_ROOMS, 1)))
        model.pop()
        settle(model)
        assertNull(model.target)
    }

    @Test
    fun `释放九成以上的拖动只推进剩余距离且先提交目标`() {
        val model = SecondaryNavModel()
        model.open(MeSub.TCONFIG)
        settle(model)
        model.push(MeSub.INSIGHT)
        settle(model)
        model.drag(0.92f)
        val release = model.scene()
        model.commitDrag()
        assertEquals(parentFrame, model.target)
        assertEquals(release.pages, model.scene().pages)
        assertTrue(model.advance(8f))
        assertTrue(model.scene().page(childFrame).offsetFraction > 0.92f)
        assertFalse("最后 8% 不应再等完整退场", model.advance(12f))
        assertEquals(listOf(SecondaryPageVisual(parentFrame, 0f, 1f)), model.scene().pages)
    }

    @Test
    fun `子页进场被手势接手时父页和子页的位置都连续`() {
        val model = SecondaryNavModel()
        model.open(MeSub.TCONFIG)
        settle(model)
        model.push(MeSub.INSIGHT)
        model.advance(80f)
        val pixels = model.scene().pages
        model.drag(0.01f)
        assertEquals("视觉接管不能挪动父页", pixels, model.scene().pages)
        model.drag(0.22f)
        val beforeCancel = model.scene().pages
        model.cancelDrag()
        assertEquals(beforeCancel, model.scene().pages)
        assertEquals(childFrame, model.target)
        settle(model)
    }

    @Test
    fun `第二次返回在子页尚未退完时接手不会让正在画的子页消失`() {
        val model = SecondaryNavModel()
        model.open(MeSub.TCONFIG)
        settle(model)
        model.push(MeSub.INSIGHT)
        settle(model)
        model.pop()
        model.advance(32f)
        val pixels = model.scene().pages
        model.drag(0.01f)
        assertEquals(pixels, model.scene().pages)
        model.drag(0.21f)
        val dragged = model.scene().pages
        model.commitDrag()
        assertNull(model.target)
        assertEquals(dragged, model.scene().pages)
        settle(model)
        assertTrue(model.scene().pages.isEmpty())
    }

    @Test
    fun `动态开启减弱动画在同一动作清场不需要下一帧且不提交未完成手势`() {
        val model = SecondaryNavModel()
        model.open(MeSub.TCONFIG)
        model.reducedMotion = true
        assertFalse(model.scene().animating)
        assertEquals(listOf(SecondaryPageVisual(parentFrame, 0f, 1f)), model.scene().pages)
        model.reducedMotion = false
        model.push(MeSub.INSIGHT)
        settle(model)
        model.drag(.4f)
        model.reducedMotion = true
        assertFalse(model.scene().gestureActive)
        assertFalse(model.scene().animating)
        assertEquals(childFrame, model.target)
        model.pop()
        assertEquals(listOf(SecondaryPageVisual(parentFrame, 0f, 1f)), model.scene().pages)
    }

    @Test
    fun `非有限手势样本不改变页面或破坏返回`() {
        val model = SecondaryNavModel()
        model.open(MeSub.ACCOUNT)
        settle(model)
        val original = model.scene()
        model.drag(Float.NaN)
        assertEquals(original, model.scene())
        model.drag(0.3f)
        val intermediate = model.scene()
        model.drag(Float.POSITIVE_INFINITY)
        assertEquals(intermediate, model.scene())
        model.cancelDrag()
        settle(model)
        assertEquals(original, model.scene())
    }

    @Test
    fun `快速重新打开可见旧页不交换画面层级`() {
        val model = SecondaryNavModel()
        model.open(MeSub.ACCOUNT)
        model.advance(32f)
        model.open(MeSub.SEAT)
        model.advance(32f)
        val before = model.scene().pages
        assertEquals(
            listOf(frameA, SecondaryFrame(MeSub.SEAT, 1)),
            before.map { it.frame },
        )
        assertTrue(before.all { it.offsetFraction in 0f..0.99f })

        model.open(MeSub.ACCOUNT)
        assertEquals(frameA, model.target)
        // At this instant position and painter order must both be unchanged.
        assertEquals(before, model.scene().pages)
        settle(model)
        assertEquals(listOf(SecondaryPageVisual(frameA, 0f, 1f)), model.scene().pages)
    }
}
