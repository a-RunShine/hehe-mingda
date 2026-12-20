package edu.swun.aci.app.ui.app.hehe

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.HomeTodayPhase
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion
import java.time.LocalTime
import kotlinx.coroutines.delay

/**
 * 首页问候区可戳小脸徽章：轻点回弹、换眨眼 / 偷瞄表情，并通过 [onQuoteChange]
 * 把当前时段的民大一句小语录临时交给日期行，2.6 秒后自动收回。
 *
 * 交互状态留在 hehe 模块，首页只负责把日期行切到 [onQuoteChange] 给出的文案。
 */
@Composable
fun HeheGreetingBadge(
    phase: HomeTodayPhase,
    allDone: Boolean,
    modifier: Modifier = Modifier,
    onQuoteChange: (String?) -> Unit = {},
) {
    val reducedMotion = rememberReducedMotion()
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val baseExpression = HeheMascotMapper.forHomeGreeting(LocalTime.now(), phase, allDone)
    var tapToken by remember { mutableIntStateOf(0) }
    var active by remember { mutableStateOf(false) }
    var quoteIndex by remember { mutableIntStateOf(-1) }

    LaunchedEffect(tapToken) {
        if (tapToken > 0) {
            active = true
            delay(QUOTE_DURATION_MS)
            active = false
            quoteIndex = -1
            onQuoteChange(null)
        }
    }

    val expression = if (!active) {
        baseExpression
    } else {
        when (tapToken % 3) {
            1 -> HeheExpression.BLINK
            2 -> HeheExpression.PEEK_LEFT
            else -> HeheExpression.PEEK_RIGHT
        }
    }

    Box(
        modifier = modifier
            .size(28.dp)
            .clip(RoundedCornerShape(9.dp))
            .pressScale(interaction, pressedScale = 0.88f)
            .semantics { contentDescription = "民大,Hehe 小脸，点一下看今日小语录" }
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = AppColors.PressRipple),
                role = Role.Button,
                onClick = {
                    val now = LocalTime.now()
                    val nextIndex = if (quoteIndex < 0) {
                        0
                    } else {
                        HeheFunCopy.nextGreetingIndex(now, quoteIndex)
                    }
                    quoteIndex = nextIndex
                    tapToken += 1
                    onQuoteChange(HeheFunCopy.greetingFor(now, nextIndex))
                    if (!reducedMotion) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        HeheMascot(
            expression = expression,
            modifier = Modifier.size(28.dp),
            reducedMotion = reducedMotion,
        )
    }
}

private const val QUOTE_DURATION_MS = 2600L
