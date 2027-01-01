package edu.swun.aci.app.ui.app

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导航动效策略令牌（Spec #41）：时长落在 180–260ms、低过冲弹簧、
 * 顶层 Fade Through / 二级页水平 Shared Axis 选型、减弱动画直接切换、
 * 胶囊物理状态在连续打断下目标可切换并收敛。
 */
class NavMotionPolicyTest {

    @Test
    fun `顶层三页切换选 Fade Through 且时长落在 180 到 260 毫秒`() {
        val spec = NavMotionPolicy.topTab(reducedMotion = false)
        assertEquals(NavMotionKind.FADE_THROUGH, spec.kind)
        assertTrue("进入时长 ${spec.enterMs} 应在 180–260ms", spec.enterMs in 180..260)
        assertTrue("退出时长 ${spec.exitMs} 应在 180–260ms", spec.exitMs in 180..260)
        assertEquals(0, spec.direction)
    }

    @Test
    fun `二级页进入与返回都是水平 Shared Axis 且方向镜像`() {
        val forward = NavMotionPolicy.secondaryPage(reducedMotion = false, forward = true)
        val back = NavMotionPolicy.secondaryPage(reducedMotion = false, forward = false)
        assertEquals(NavMotionKind.SHARED_AXIS_X, forward.kind)
        assertEquals(NavMotionKind.SHARED_AXIS_X, back.kind)
        assertEquals(1, forward.direction)
        assertEquals(-1, back.direction)
        assertTrue(forward.enterMs in 180..260)
        assertTrue(back.exitMs in 180..260)
        // 往返时长对称，返回是前进的镜像。
        assertEquals(forward.enterMs, back.exitMs)
        assertEquals(forward.exitMs, back.enterMs)
    }

    @Test
    fun `减弱动画时顶层与二级页统一直接切换`() {
        val top = NavMotionPolicy.topTab(reducedMotion = true)
        val forward = NavMotionPolicy.secondaryPage(reducedMotion = true, forward = true)
        val back = NavMotionPolicy.secondaryPage(reducedMotion = true, forward = false)
        for (spec in listOf(top, forward, back)) {
            assertEquals(NavMotionKind.INSTANT, spec.kind)
            assertEquals(0, spec.enterMs)
            assertEquals(0, spec.exitMs)
            assertEquals(1f, spec.enterScale, 0.0001f)
        }
    }

    @Test
    fun `胶囊弹簧是低过冲的欠阻尼参数`() {
        val stiffness = NavMotionTokens.PillStiffness
        val damping = NavMotionTokens.PillDamping
        val dampingRatio = damping / (2f * kotlin.math.sqrt(stiffness))
        assertTrue("阻尼比 $dampingRatio 应在 0.7–1.0（低回弹、不抖）", dampingRatio in 0.7f..1.0f)
        // 过冲量：欠阻尼弹簧第一次过冲不超过目标距离的 15%。
        val overshoot = kotlin.math.exp(-dampingRatio * kotlin.math.PI / kotlin.math.sqrt(1f - dampingRatio * dampingRatio))
        assertTrue("首次过冲 $overshoot 应小于 0.15", overshoot < 0.15f)
    }

    @Test
    fun `胶囊底块能收敛到目标`() {
        val spring = PillSpring(0f)
        spring.retarget(2f)
        repeat(600) { spring.step(1f / 60f) }
        assertTrue(spring.settled())
        assertEquals(2f, spring.position, 0.01f)
    }

    @Test
    fun `掉帧时大帧间隔不会把弹簧积分发散成 NaN`() {
        val spring = PillSpring(0f)
        spring.retarget(1f)
        // 慢设备 / 卡顿帧：runPillFrames 把 dt 上限钳到 0.05 秒。
        repeat(600) { spring.step(0.05f) }
        assertFalse("位置不应是 NaN", spring.position.isNaN())
        assertFalse("速度不应是 NaN", spring.velocity.isNaN())
        assertTrue(spring.settled())
        assertEquals(1f, spring.position, 0.01f)
    }

    @Test
    fun `快速连续点击时目标可无缝改写且位置速度连续`() {
        val spring = PillSpring(0f)
        spring.retarget(2f)
        repeat(8) { spring.step(1f / 60f) }
        val posBefore = spring.position
        val velBefore = spring.velocity
        assertTrue("应该已经离开起点", posBefore > 0f)
        // 半路改目标到 1：位置和速度不重置，从脚下继续。
        spring.retarget(1f)
        assertEquals(posBefore, spring.position, 0.0001f)
        assertEquals(velBefore, spring.velocity, 0.0001f)
        repeat(600) { spring.step(1f / 60f) }
        assertTrue(spring.settled())
        assertEquals(1f, spring.position, 0.01f)
    }

    @Test
    fun `非有限或非正帧间隔不推进弹簧也不产生 NaN`() {
        val spring = PillSpring(0f)
        spring.retarget(1f)
        for (dt in listOf(0f, -0.1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            spring.step(dt)
            assertTrue("位置应为有限值（dt=$dt）：${spring.position}", spring.position.isFinite())
            assertTrue("速度应为有限值（dt=$dt）：${spring.velocity}", spring.velocity.isFinite())
            assertEquals("非法 dt=$dt 不应改写位置", 0f, spring.position, 0f)
            assertEquals("非法 dt=$dt 不应改写速度", 0f, spring.velocity, 0f)
        }
        // 忽略坏帧后，后续正常帧仍要能收敛到目标。
        repeat(600) { spring.step(1f / 60f) }
        assertTrue(spring.settled())
        assertEquals(1f, spring.position, 0.01f)
    }

    @Test
    fun `超大有限帧间隔被钳位且不把弹簧积分发散`() {
        for (dt in listOf(1f, 10f, 60f, Float.MAX_VALUE)) {
            val spring = PillSpring(0f)
            spring.retarget(1f)
            spring.step(dt)
            assertTrue("位置应为有限值（dt=$dt）：${spring.position}", spring.position.isFinite())
            assertTrue("速度应为有限值（dt=$dt）：${spring.velocity}", spring.velocity.isFinite())
            assertTrue("位置不应被单帧打飞（dt=$dt）：${spring.position}", abs(spring.position) < 4f)
            assertFalse(
                "单帧超大 dt 应钳到 0.25 秒上限而不是一次推完整段物理（dt=$dt）",
                spring.settled(),
            )
        }
        val spring = PillSpring(0f)
        spring.retarget(1f)
        repeat(600) { spring.step(1f / 60f) }
        assertTrue(spring.settled())
        assertEquals(1f, spring.position, 0.01f)
    }

    @Test
    fun `掉帧后快速连续改目标仍收敛且位置速度连续`() {
        val spring = PillSpring(0f)
        spring.retarget(2f)
        spring.step(10f)
        val posBefore = spring.position
        val velBefore = spring.velocity
        assertTrue(posBefore.isFinite() && velBefore.isFinite())
        spring.retarget(0f)
        assertEquals(posBefore, spring.position, 0f)
        assertEquals(velBefore, spring.velocity, 0f)
        spring.retarget(2f)
        spring.retarget(1f)
        spring.step(Float.NaN)
        assertEquals(posBefore, spring.position, 0f)
        repeat(600) { spring.step(1f / 60f) }
        assertTrue(spring.settled())
        assertEquals(1f, spring.position, 0.01f)
    }

    @Test
    fun `拖拽期间弹簧不抢位置_释放后回到目标`() {
        val spring = PillSpring(0f)
        spring.grab(0.4f)
        spring.dragTo(0.8f, 3f)
        spring.step(1f / 60f)
        assertEquals(0.8f, spring.position, 0.0001f)
        assertFalse(spring.settled())
        spring.release(2f)
        repeat(600) { spring.step(1f / 60f) }
        assertTrue(spring.settled())
        assertEquals(2f, spring.position, 0.01f)
        assertTrue(abs(spring.velocity) < 0.001f)
    }

    @Test
    fun `拖拽到半路后调用 to 或 releaseTo 必须释放拖拽态并收敛到目标档位`() {
        val nav = PillNavState(1f)
        nav.grab(1f)
        nav.dragTo(1.5f, 0f)
        assertTrue("grab 后应处于拖拽态", nav.drag)
        // 旧 bug：to() 只调 spring.retarget() 不释放 spring.dragging，导致胶囊永远停在 1.5。
        nav.to(2f)
        assertFalse("to() 必须同步释放底层弹簧拖拽态", nav.drag)
        repeat(600) { nav.step(1f / 60f) }
        assertTrue("释放后应能收敛", nav.settled())
        assertEquals(2f, nav.v, 0.01f)
    }

    @Test
    fun `长按不拖松手与拖到 1_4 取消均能回到原整数档位`() {
        // 长按不拖就松手
        val hold = PillNavState(1f)
        hold.grab(1f)
        hold.releaseTo(1f)
        assertFalse(hold.drag)
        repeat(600) { hold.step(1f / 60f) }
        assertTrue(hold.settled())
        assertEquals(1f, hold.v, 0.01f)

        // 拖到 1.4 取消（回到原档位 1）
        val cancel = PillNavState(1f)
        cancel.grab(1f)
        cancel.dragTo(1.4f, 0f)
        cancel.releaseTo(1f)
        assertFalse(cancel.drag)
        repeat(600) { cancel.step(1f / 60f) }
        assertTrue(cancel.settled())
        assertEquals(1f, cancel.v, 0.01f)
    }

    @Test
    fun `jumpTo 在拖拽途中调用也会释放拖拽态并立刻落位`() {
        val nav = PillNavState(0f)
        nav.grab(0f)
        nav.dragTo(1.5f, 2f)
        nav.jumpTo(1f)
        assertFalse(nav.drag)
        assertEquals(1f, nav.v, 0f)
        assertEquals(0f, nav.vel, 0f)
        assertTrue(nav.settled())
    }

    @Test
    fun `首屏落定后不在课表时就在后台预热课表页`() {
        assertTrue(shouldPreWarmSchedule(MainTab.HOME, ScheduleFirstEntryPreWarmDelayMs))
        assertTrue(shouldPreWarmSchedule(MainTab.HOME, ScheduleFirstEntryPreWarmDelayMs + 500))
        assertTrue(shouldPreWarmSchedule(MainTab.ME, ScheduleFirstEntryPreWarmDelayMs))
        // 还没等满延迟（首屏可能仍在冷启动）不预热，避免抢主线程。
        assertFalse(shouldPreWarmSchedule(MainTab.HOME, ScheduleFirstEntryPreWarmDelayMs - 1))
        // 已经停在课表说明它已组合，不再重复预热；页签事实为空时不预热。
        assertFalse(shouldPreWarmSchedule(MainTab.SCHEDULE, ScheduleFirstEntryPreWarmDelayMs))
        assertFalse(shouldPreWarmSchedule(null, ScheduleFirstEntryPreWarmDelayMs))
    }

    @Test
    fun `取消的拖动不能再改变新目标或在松手时发出选择`() {
        for (instant in listOf(false, true)) {
            val nav = PillNavState(0f)
            nav.grab(0f)
            nav.dragTo(0.4f, 4f)
            if (instant) nav.jumpTo(2f) else nav.releaseTo(2f)
            nav.step(1f / 60f)
            val position = nav.v
            val velocity = nav.vel
            nav.dragTo(1.2f, -4f) // A late event from the original, now cancelled pointer.
            assertEquals(position, nav.v, 0f)
            assertEquals(velocity, nav.vel, 0f)
            assertEquals(2f, nav.target, 0f)
            assertNull(nav.finishDrag())
            repeat(600) { nav.step(1f / 60f) }
            assertEquals(2f, nav.v, 0.001f)
            nav.grab(nav.v)
            nav.dragTo(0.2f, -4f)
            assertEquals(MainTab.HOME, nav.finishDrag())
            assertNull("重复松手不能再发一次选择", nav.finishDrag())
        }
    }
}
