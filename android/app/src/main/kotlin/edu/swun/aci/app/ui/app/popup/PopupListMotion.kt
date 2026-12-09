package edu.swun.aci.app.ui.app.popup

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 列表插入动画的一组时长与位移（#240）。
 *
 * 数值全部来自 [PopupTokens]；这里只是把「减弱动态效果」折算成「不播动画」，
 * 让界面层不用自己 if/else 猜每段动画该不该跳过。
 */
data class PopupListMotion(
    /** false 表示减弱动态效果开着：新行直接出现，不展开、不滑动、不脉冲。 */
    val animate: Boolean,
    val insertDurationMs: Int,
    val crossfadeDurationMs: Int,
    val pulseDurationMs: Int,
    val scrollDurationMs: Int,
    val insertRise: Dp,
)

/**
 * 列表插入动画策略：纯函数，JVM 单测直接驱动。
 *
 * 父规格 #231 第 10 节锁定：插入 240ms、标题 / 角标交叉淡入 160ms、
 * 脉冲 600ms、窗内滚动 240ms；减弱动态效果时全部直接切换。
 */
object PopupListMotionPolicy {

    fun resolve(reducedMotion: Boolean): PopupListMotion = if (reducedMotion) {
        PopupListMotion(
            animate = false,
            insertDurationMs = 0,
            crossfadeDurationMs = 0,
            pulseDurationMs = 0,
            scrollDurationMs = 0,
            insertRise = 0.dp,
        )
    } else {
        PopupListMotion(
            animate = true,
            insertDurationMs = PopupTokens.ListInsertMs,
            crossfadeDurationMs = PopupTokens.ListHeaderCrossfadeMs,
            pulseDurationMs = PopupTokens.ListPulseMs,
            scrollDurationMs = PopupTokens.ListScrollMs,
            insertRise = PopupTokens.ListInsertRise,
        )
    }
}
