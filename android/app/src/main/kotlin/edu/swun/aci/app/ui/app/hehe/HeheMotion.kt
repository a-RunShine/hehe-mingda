package edu.swun.aci.app.ui.app.hehe

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion

/**
 * 民大,Hehe 共享动效弹簧：按下回弹与轻点小脸只用这两个参数组，不在页面里散落曲线。
 *
 * [snap] 干净利落，松手首帧不发闷；[playful] 只给小脸彩蛋轻弹用。
 */
object HeheSprings {
    fun <T> snap(): SpringSpec<T> = spring(dampingRatio = 0.82f, stiffness = 520f)
    fun <T> playful(): SpringSpec<T> = spring(dampingRatio = 0.68f, stiffness = 460f)
}

/**
 * 可点卡片 / 按钮的统一按压回弹：按下 85ms 缩到 [pressedScale]，松手用 [HeheSprings.snap] 弹回。
 *
 * 只走 `graphicsLayer` 等比缩放，不改布局尺寸，不会引起重排或拉伸；
 * 减弱动效时直接返回原 Modifier，不缩放、不位移。
 */
@Composable
fun Modifier.pressScale(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.96f,
    enabled: Boolean = true,
): Modifier {
    val reducedMotion = rememberReducedMotion()
    val pressed by interactionSource.collectIsPressedAsState()
    if (reducedMotion || !enabled) return this
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = if (pressed) tween(durationMillis = 85) else HeheSprings.snap(),
        label = "hehePressScale",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}
