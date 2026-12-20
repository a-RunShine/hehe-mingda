package edu.swun.aci.app.ui.app.hehe

import edu.swun.aci.app.ui.app.HomeTodayPhase
import edu.swun.aci.clockin.LateCheckInUiState
import java.time.LocalTime

/**
 * 民大,Hehe 小脸的 8 种表情。
 *
 * 纯数据枚举，既供 Canvas 组件选择静态姿态，也供状态映射与点击彩蛋直接断言。
 */
enum class HeheExpression {
    SMIRK,
    PEEK_LEFT,
    PEEK_RIGHT,
    BLINK,
    SHY_CLOSED,
    HAPPY_MOON,
    CHILL_SMIRK,
    RAISED_BROW,
}

/**
 * 把现有页面事实映射成小脸表情的唯一入口。
 *
 * 全部从既有状态/枚举读取，不用中文标题反推，也不做任何新的网络或定时请求。
 */
object HeheMascotMapper {

    fun forLogin(
        accountFocused: Boolean,
        passwordFocused: Boolean,
        passwordVisible: Boolean,
    ): HeheExpression = when {
        passwordFocused && !passwordVisible -> HeheExpression.SHY_CLOSED
        passwordFocused && passwordVisible -> HeheExpression.PEEK_RIGHT
        accountFocused -> HeheExpression.PEEK_LEFT
        else -> HeheExpression.SMIRK
    }

    fun forHomeEmpty(phase: HomeTodayPhase): HeheExpression? = when (phase) {
        HomeTodayPhase.NO_CLASS_TODAY -> HeheExpression.CHILL_SMIRK
        HomeTodayPhase.SYNCING -> HeheExpression.PEEK_RIGHT
        HomeTodayPhase.SYNC_FAILED -> HeheExpression.RAISED_BROW
        HomeTodayPhase.NOT_SYNCED -> HeheExpression.SMIRK
        HomeTodayPhase.HAS_CLASS -> null
    }

    /**
     * 首页问候区可戳小脸的基础表情：没课先躺平，课都上完 / 已完成就月牙笑，
     * 晚打卡时段与其他时段保持安静偷笑。
     */
    fun forHomeGreeting(
        time: LocalTime,
        phase: HomeTodayPhase,
        allDone: Boolean,
    ): HeheExpression = when {
        phase == HomeTodayPhase.NO_CLASS_TODAY -> HeheExpression.CHILL_SMIRK
        allDone -> HeheExpression.HAPPY_MOON
        HeheFunCopy.slotFor(time) == HeheTimeSlot.LATE_CHECKIN -> HeheExpression.SMIRK
        else -> HeheExpression.SMIRK
    }

    fun forLateCheckIn(state: LateCheckInUiState): HeheExpression = when (state) {
        LateCheckInUiState.DONE -> HeheExpression.HAPPY_MOON
        LateCheckInUiState.NOT_YET -> HeheExpression.CHILL_SMIRK
        LateCheckInUiState.READY -> HeheExpression.SMIRK
        LateCheckInUiState.VERIFY_REQUIRED -> HeheExpression.RAISED_BROW
        LateCheckInUiState.CLOSED -> HeheExpression.BLINK
    }

    fun forEmptyRoomsEmpty(): HeheExpression = HeheExpression.RAISED_BROW
}

/**
 * 关于页图标连点彩蛋状态。
 *
 * [hapticNow] 表示本次点击是否应触发一次轻震（与 350ms 推进冷却独立，600ms 独立冷却）。
 */
data class HeheTapEasterEggState(
    val tapCount: Int = 0,
    val lastTapAtMs: Long = -1L,
    val lastHapticAtMs: Long = -1L,
    val expression: HeheExpression = HeheExpression.SMIRK,
    val message: String? = null,
    val hapticNow: Boolean = false,
)

/**
 * 连点彩蛋的纯状态机：350ms 防抖、3500ms 重置连击、600ms 触觉独立冷却。
 *
 * 五阶趣味节奏：第 1 次左瞄 → 第 2 次右瞄 → 第 3 次害羞闭眼 → 第 4 次挑眉 →
 * 第 5 次起月牙笑并循环三句隐藏彩蛋短句。
 */
object HeheTapEasterEggReducer {
    const val DEBOUNCE_MS: Long = 350L
    const val RESET_MS: Long = 3500L
    const val HAPTIC_COOLDOWN_MS: Long = 600L

    private val hiddenLines = listOf(
        "嘿嘿，抓到隐藏表情了",
        "民大,Hehe 祝你少早八",
        "晚打卡 21:30 见",
    )

    fun hiddenLine(index: Int): String = hiddenLines[Math.floorMod(index, hiddenLines.size)]

    fun onTap(state: HeheTapEasterEggState, nowMs: Long): HeheTapEasterEggState {
        if (state.lastTapAtMs >= 0L && nowMs - state.lastTapAtMs < DEBOUNCE_MS) {
            return state.copy(hapticNow = false)
        }
        val streak = if (state.lastTapAtMs < 0L || nowMs - state.lastTapAtMs > RESET_MS) {
            0
        } else {
            state.tapCount
        }
        val nextCount = streak + 1
        val (expression, message) = when (nextCount) {
            1 -> HeheExpression.PEEK_LEFT to "嗯？干嘛戳我"
            2 -> HeheExpression.PEEK_RIGHT to "再戳一下试试"
            3 -> HeheExpression.SHY_CLOSED to "别戳了，再戳要晕了"
            4 -> HeheExpression.RAISED_BROW to "课表看完了吗"
            else -> HeheExpression.HAPPY_MOON to hiddenLine(nextCount - 5)
        }
        val haptic = state.lastHapticAtMs < 0L ||
            nowMs - state.lastHapticAtMs >= HAPTIC_COOLDOWN_MS
        return HeheTapEasterEggState(
            tapCount = nextCount,
            lastTapAtMs = nowMs,
            lastHapticAtMs = if (haptic) nowMs else state.lastHapticAtMs,
            expression = expression,
            message = message,
            hapticNow = haptic,
        )
    }
}
