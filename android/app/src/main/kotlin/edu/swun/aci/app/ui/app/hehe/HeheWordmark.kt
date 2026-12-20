package edu.swun.aci.app.ui.app.hehe

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import edu.swun.aci.app.R
import edu.swun.aci.app.ui.app.AppColors

/** 「民大 呵呵」手写字标的语义档位，把尺寸、透明度、旋转与默认配色收在模块内。 */
enum class HeheWordmarkSlot(
    val width: Dp,
    val opacity: Float,
    val rotationZ: Float = 0f,
) {
    COLD_START(width = 58.dp, opacity = 0.85f),
    ME_FOOTER(width = 58.dp, opacity = 0.32f),
    ABOUT_WATERMARK(width = 88.dp, opacity = 0.08f, rotationZ = -6f),
    HOME_STAMP(width = 68.dp, opacity = 0.16f),
}

/**
 * 「民大 呵呵」透明纯白手写字标。
 *
 * 旋转、透明度、配色映射与装饰性无障碍语义均收在本模块内；
 * 透明度统一走 `graphicsLayer { alpha }`，不对颜色调用 `.copy(alpha = ...)`。
 */
@Composable
fun HeheWordmark(
    slot: HeheWordmarkSlot,
    modifier: Modifier = Modifier,
    tint: Color = when (slot) {
        HeheWordmarkSlot.COLD_START,
        HeheWordmarkSlot.ABOUT_WATERMARK,
        -> AppColors.PrimaryInk
        else -> AppColors.Ink4
    },
    contentDescription: String? = null,
) {
    val image = @Composable {
        Image(
            painter = painterResource(R.drawable.hehe_wordmark_mask),
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            colorFilter = ColorFilter.tint(tint),
            modifier = modifier
                .width(slot.width)
                .graphicsLayer {
                    alpha = slot.opacity
                    rotationZ = slot.rotationZ
                },
        )
    }
    when (slot) {
        HeheWordmarkSlot.ME_FOOTER -> Box(
            modifier = Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 6.dp),
            contentAlignment = Alignment.Center,
        ) { image() }

        HeheWordmarkSlot.HOME_STAMP -> Box(
            modifier = Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 4.dp),
            contentAlignment = Alignment.Center,
        ) { image() }

        HeheWordmarkSlot.COLD_START,
        HeheWordmarkSlot.ABOUT_WATERMARK,
        -> image()
    }
}
