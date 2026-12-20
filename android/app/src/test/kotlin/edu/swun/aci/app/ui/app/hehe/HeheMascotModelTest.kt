package edu.swun.aci.app.ui.app.hehe

import edu.swun.aci.app.ui.app.HomeTodayPhase
import edu.swun.aci.clockin.LateCheckInUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

/** 小脸表情映射与连点彩蛋状态机的纯 JVM 契约。 */
class HeheMascotModelTest {

    @Test
    fun `登录页表情按账号密码焦点与显隐切换`() {
        assertEquals(
            HeheExpression.SMIRK,
            HeheMascotMapper.forLogin(false, false, false),
        )
        assertEquals(
            HeheExpression.PEEK_LEFT,
            HeheMascotMapper.forLogin(true, false, false),
        )
        assertEquals(
            HeheExpression.SHY_CLOSED,
            HeheMascotMapper.forLogin(false, true, false),
        )
        assertEquals(
            HeheExpression.PEEK_RIGHT,
            HeheMascotMapper.forLogin(false, true, true),
        )
        // 密码聚焦优先于账号聚焦，避免两边同时聚焦时来回跳。
        assertEquals(
            HeheExpression.SHY_CLOSED,
            HeheMascotMapper.forLogin(true, true, false),
        )
    }

    @Test
    fun `首页今日区按诚实相位换表情，有课时不画小脸`() {
        assertEquals(HeheExpression.SMIRK, HeheMascotMapper.forHomeEmpty(HomeTodayPhase.NOT_SYNCED))
        assertEquals(HeheExpression.PEEK_RIGHT, HeheMascotMapper.forHomeEmpty(HomeTodayPhase.SYNCING))
        assertEquals(HeheExpression.RAISED_BROW, HeheMascotMapper.forHomeEmpty(HomeTodayPhase.SYNC_FAILED))
        assertEquals(HeheExpression.CHILL_SMIRK, HeheMascotMapper.forHomeEmpty(HomeTodayPhase.NO_CLASS_TODAY))
        assertNull(HeheMascotMapper.forHomeEmpty(HomeTodayPhase.HAS_CLASS))
    }

    @Test
    fun `晚打卡五态严格按状态枚举映射`() {
        assertEquals(HeheExpression.HAPPY_MOON, HeheMascotMapper.forLateCheckIn(LateCheckInUiState.DONE))
        assertEquals(HeheExpression.CHILL_SMIRK, HeheMascotMapper.forLateCheckIn(LateCheckInUiState.NOT_YET))
        assertEquals(HeheExpression.SMIRK, HeheMascotMapper.forLateCheckIn(LateCheckInUiState.READY))
        assertEquals(
            HeheExpression.RAISED_BROW,
            HeheMascotMapper.forLateCheckIn(LateCheckInUiState.VERIFY_REQUIRED),
        )
        assertEquals(HeheExpression.BLINK, HeheMascotMapper.forLateCheckIn(LateCheckInUiState.CLOSED))
    }

    @Test
    fun `首页问候小脸按今天没课、全上完和晚打卡时段映射`() {
        // 今天没课：躺平偷笑优先于一切。
        assertEquals(
            HeheExpression.CHILL_SMIRK,
            HeheMascotMapper.forHomeGreeting(
                LocalTime.of(10, 0),
                HomeTodayPhase.NO_CLASS_TODAY,
                allDone = false,
            ),
        )
        // 今天的课全上完 / 已完成：月牙笑。
        assertEquals(
            HeheExpression.HAPPY_MOON,
            HeheMascotMapper.forHomeGreeting(
                LocalTime.of(10, 0),
                HomeTodayPhase.HAS_CLASS,
                allDone = true,
            ),
        )
        // 晚打卡时段（21:00–22:29）：安静偷笑。
        assertEquals(
            HeheExpression.SMIRK,
            HeheMascotMapper.forHomeGreeting(
                LocalTime.of(21, 0),
                HomeTodayPhase.HAS_CLASS,
                allDone = false,
            ),
        )
        assertEquals(
            HeheExpression.SMIRK,
            HeheMascotMapper.forHomeGreeting(
                LocalTime.of(22, 29),
                HomeTodayPhase.HAS_CLASS,
                allDone = false,
            ),
        )
        // 其他时段同样保持偷笑。
        assertEquals(
            HeheExpression.SMIRK,
            HeheMascotMapper.forHomeGreeting(
                LocalTime.of(15, 30),
                HomeTodayPhase.HAS_CLASS,
                allDone = false,
            ),
        )
    }

    @Test
    fun `空闲教室空态固定挑眉小脸`() {
        assertEquals(HeheExpression.RAISED_BROW, HeheMascotMapper.forEmptyRoomsEmpty())
    }

    @Test
    fun `连点彩蛋按五阶推进并循环隐藏短句`() {
        var state = HeheTapEasterEggState()
        val expected = listOf(
            HeheExpression.PEEK_LEFT to "嗯？干嘛戳我",
            HeheExpression.PEEK_RIGHT to "再戳一下试试",
            HeheExpression.SHY_CLOSED to "别戳了，再戳要晕了",
            HeheExpression.RAISED_BROW to "课表看完了吗",
            HeheExpression.HAPPY_MOON to "嘿嘿，抓到隐藏表情了",
            HeheExpression.HAPPY_MOON to "民大,Hehe 祝你少早八",
            HeheExpression.HAPPY_MOON to "晚打卡 21:30 见",
            HeheExpression.HAPPY_MOON to "嘿嘿，抓到隐藏表情了",
        )
        var now = 10_000L
        expected.forEachIndexed { index, pair ->
            state = HeheTapEasterEggReducer.onTap(state, now)
            assertEquals(index + 1, state.tapCount)
            assertEquals(pair.first, state.expression)
            assertEquals(pair.second, state.message)
            now += 600L
        }
    }

    @Test
    fun `350毫秒内重复点击不推进连击或表情`() {
        val first = HeheTapEasterEggReducer.onTap(HeheTapEasterEggState(), 1_000L)
        assertTrue(first.hapticNow)
        val blocked = HeheTapEasterEggReducer.onTap(first, 1_349L)
        assertEquals(1, blocked.tapCount)
        assertEquals(HeheExpression.PEEK_LEFT, blocked.expression)
        assertEquals("嗯？干嘛戳我", blocked.message)
        assertFalse(blocked.hapticNow)
        assertEquals(first.lastTapAtMs, blocked.lastTapAtMs)
        assertEquals(first.lastHapticAtMs, blocked.lastHapticAtMs)

        val allowed = HeheTapEasterEggReducer.onTap(blocked, 1_350L)
        assertEquals(2, allowed.tapCount)
        assertEquals(HeheExpression.PEEK_RIGHT, allowed.expression)
    }

    @Test
    fun `超过3500毫秒无点击重置连击数`() {
        val first = HeheTapEasterEggReducer.onTap(HeheTapEasterEggState(), 2_000L)
        val second = HeheTapEasterEggReducer.onTap(first, 2_500L)
        assertEquals(2, second.tapCount)
        // 3500ms 整仍算连续，超过才重置。
        val boundary = HeheTapEasterEggReducer.onTap(second, 2_500L + 3_500L)
        assertEquals(3, boundary.tapCount)
        val reset = HeheTapEasterEggReducer.onTap(boundary, 2_500L + 3_500L + 3_501L)
        assertEquals(1, reset.tapCount)
        assertEquals(HeheExpression.PEEK_LEFT, reset.expression)
    }

    @Test
    fun `触觉反馈有独立600毫秒冷却`() {
        val first = HeheTapEasterEggReducer.onTap(HeheTapEasterEggState(), 5_000L)
        assertTrue(first.hapticNow)
        // 350ms 后可推进到第 2 阶，但仍在触觉 600ms 冷却内。
        val second = HeheTapEasterEggReducer.onTap(first, 5_400L)
        assertEquals(2, second.tapCount)
        assertFalse(second.hapticNow)
        assertEquals(5_000L, second.lastHapticAtMs)
        // 600ms 整恢复触觉：两次点击间隔 600ms 才推进到第 2 阶。
        val exact = HeheTapEasterEggReducer.onTap(first, 5_600L)
        assertEquals(2, exact.tapCount)
        assertTrue(exact.hapticNow)
        assertEquals(5_600L, exact.lastHapticAtMs)

        // 400ms 推进第 2 阶但触觉仍在冷却；再过 350ms（距首次 750ms）推进第 3 阶并恢复触觉。
        val cooled = HeheTapEasterEggReducer.onTap(first, 5_400L)
        assertEquals(2, cooled.tapCount)
        assertFalse(cooled.hapticNow)
        assertEquals(5_000L, cooled.lastHapticAtMs)
        val third = HeheTapEasterEggReducer.onTap(cooled, 5_750L)
        assertEquals(3, third.tapCount)
        assertTrue(third.hapticNow)
        assertEquals(5_750L, third.lastHapticAtMs)
    }
}
