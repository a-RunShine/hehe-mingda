package edu.swun.aci.app.ui.app.hehe

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import edu.swun.aci.app.AppIdentity
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion
import kotlinx.coroutines.delay

/**
 * 「关于」页的小脸图标：连点触发隐藏表情与轻震，2.6s 后自动收起彩蛋短句。
 *
 * 状态机、触觉冷却与减弱动效判断都留在 hehe 模块；页面只负责把 [onMessageChange]
 * 给出的短句摆进自己的布局。
 */
@Composable
fun HeheAboutMascot(
    modifier: Modifier = Modifier,
    onMessageChange: (String?) -> Unit = {},
) {
    val reducedMotion = rememberReducedMotion()
    val haptics = LocalHapticFeedback.current
    var eggState by remember { mutableStateOf(HeheTapEasterEggState()) }
    LaunchedEffect(eggState.tapCount) {
        if (eggState.message != null) {
            delay(2600L)
            eggState = eggState.copy(message = null)
            onMessageChange(null)
        }
    }
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .size(56.dp)
            .pressScale(interaction, pressedScale = 0.9f)
            .clip(RoundedCornerShape(16.dp))
            .border(1.dp, AppColors.CardLine, RoundedCornerShape(16.dp))
            .semantics { contentDescription = "民大,Hehe 图标，轻点有隐藏表情" }
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = AppColors.PressRipple),
                role = Role.Button,
                onClick = {
                    val next = HeheTapEasterEggReducer.onTap(eggState, System.currentTimeMillis())
                    eggState = next
                    onMessageChange(next.message)
                    if (next.hapticNow && !reducedMotion) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                },
            ),
    ) {
        HeheMascot(
            expression = eggState.expression,
            modifier = Modifier.fillMaxSize(),
            reducedMotion = reducedMotion,
            bgColor = AppColors.MascotBg,
            glyphColor = AppColors.MascotGlyph,
            contentDescription = AppIdentity.DISPLAY_NAME,
        )
    }
}
