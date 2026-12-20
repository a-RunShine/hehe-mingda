package edu.swun.aci.app.ui.app.hehe

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import edu.swun.aci.app.R

/**
 * 「民大 呵呵」透明纯白手写字标，按浅/深色通过 [tint] 自动染色，
 * 透明度统一走 `graphicsLayer { alpha }`，不对颜色调用 `.copy(alpha = ...)`。
 */
@Composable
fun HeheWordmark(
    tint: Color,
    modifier: Modifier = Modifier,
    width: Dp = 72.dp,
    opacity: Float = 1f,
    contentDescription: String? = null,
) {
    Image(
        painter = painterResource(R.drawable.hehe_wordmark_mask),
        contentDescription = contentDescription,
        contentScale = ContentScale.Fit,
        colorFilter = ColorFilter.tint(tint),
        modifier = modifier
            .width(width)
            .graphicsLayer { alpha = opacity },
    )
}
