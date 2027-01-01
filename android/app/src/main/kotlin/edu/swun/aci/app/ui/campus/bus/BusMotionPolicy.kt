package edu.swun.aci.app.ui.campus.bus

import edu.swun.aci.campus.bus.BusServiceState

/**
 * 校车动效的无障碍边界：只做判断，不碰 Compose。
 *
 * 系统动画时长缩放为 0 等价于「减弱动态效果」：关闭位移、旋转、呼吸与循环，
 * 不等待动画；文案与数字照常显示。
 */
object BusMotionPolicy {

    fun reducedMotion(animatorDurationScale: Float): Boolean = animatorDurationScale <= 0f

    /** Symmetric and continuous on reversal, at rest at both route endpoints. */
    fun turnAccent(progress: Float): Float {
        val t = progress.coerceIn(0f, 1f)
        return 4f * t * (1f - t)
    }

    /** 待命呼吸、车灯呼吸、轨道流动只在「允许动效 + 今天还没收班」时循环。 */
    fun loopsEnabled(reducedMotion: Boolean, state: BusServiceState): Boolean =
        !reducedMotion && state != BusServiceState.ENDED

    fun translationAllowed(reducedMotion: Boolean): Boolean = !reducedMotion

    /** 减弱动态效果时数字滚轮直接出结果，不做纵向位移。 */
    fun digitRollAllowed(reducedMotion: Boolean): Boolean = !reducedMotion
}
