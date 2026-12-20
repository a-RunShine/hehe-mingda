package edu.swun.aci.app.ui.app.hehe

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import edu.swun.aci.app.ui.app.AppColors
import java.time.LocalTime

/**
 * 「我的」顶部时段小语录条：20dp 小脸 + 当前时段文案 + 轻点「换一句」。
 *
 * 纯本地时间与文案，不联网、不挂常驻 ticker；只在首次进入与 ON_RESUME 时重新对表。
 */
@Composable
fun HeheGreetingBanner(modifier: Modifier = Modifier) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val initialNow = remember { LocalTime.now() }
    var nowTime by remember { mutableStateOf(initialNow) }
    var greetingSlot by rememberSaveable { mutableStateOf(HeheFunCopy.slotFor(initialNow)) }
    var greetingIndex by rememberSaveable { mutableStateOf(0) }
    fun refreshClock() {
        val current = LocalTime.now()
        val cursor = HeheFunCopy.greetingCursorFor(greetingSlot, current, greetingIndex)
        greetingSlot = cursor.slot
        greetingIndex = cursor.index
        nowTime = current
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshClock()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) { refreshClock() }
    val greeting = HeheFunCopy.greetingFor(nowTime, greetingIndex)
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .padding(top = 2.dp, bottom = 10.dp)
            .pressScale(interaction, pressedScale = 0.98f)
            .clip(RoundedCornerShape(14.dp))
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = AppColors.PressRipple),
                role = Role.Button,
                onClickLabel = "换一句",
                onClick = {
                    greetingIndex = HeheFunCopy.nextGreetingIndex(nowTime, greetingIndex)
                },
            )
            .semantics {
                contentDescription = "民大时段语录：$greeting，轻点换一句"
            }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HeheMascot(
            expression = HeheExpression.SMIRK,
            modifier = Modifier.size(20.dp),
            reducedMotion = true,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            greeting,
            color = AppColors.Ink3,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            "换一句",
            color = AppColors.PrimaryInk,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
