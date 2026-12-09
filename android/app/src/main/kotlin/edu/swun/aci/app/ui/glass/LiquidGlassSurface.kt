package edu.swun.aci.app.ui.glass

import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule

/**
 * 底栏用的液态玻璃层级。目前只有贴画布的 [Chrome]。
 * lens 直接写成底栏实际用的 26dp，不再另留一个会被调用点盖掉的默认值。
 */
internal enum class GlassElevation(
    val blurDp: Float,
    val lensDp: Float,
    val highlightAlpha: Float,
    val shadowAlpha: Float,
) {
    Chrome(blurDp = 8f, lensDp = 26f, highlightAlpha = 0.9f, shadowAlpha = 0.10f),
}

/**
 * 底栏液态玻璃：backdrop blur + vibrancy + SDF 折射 + 高光/阴影 + 细边。
 *
 * 底下的内容必须先登记成 backdrop 源（`Modifier.layerBackdrop(backdrop)`），
 * 否则这里只会画出一层没有折射的空白玻璃。只在 [GlassRenderMode.LIQUID] 上调用。
 */
@Composable
internal fun Modifier.liquidGlassSurface(
    backdrop: Backdrop,
    elevation: GlassElevation = GlassElevation.Chrome,
    chromatic: Boolean = false,
    edgeColor: Color,
    onSurface: (DrawScope.() -> Unit)? = null,
): Modifier {
    val blurPx = with(LocalDensity.current) { elevation.blurDp.dp.toPx() }
    val lensPx = with(LocalDensity.current) { elevation.lensDp.dp.toPx() }
    return this
        .drawBackdrop(
            backdrop = backdrop,
            shape = { Capsule() },
            effects = {
                vibrancy()
                blur(blurPx)
                lens(lensPx, lensPx, chromaticAberration = chromatic)
            },
            highlight = { Highlight.Default.copy(alpha = elevation.highlightAlpha) },
            shadow = { Shadow(alpha = elevation.shadowAlpha) },
            onDrawSurface = {
                onSurface?.invoke(this)
            },
        )
        .border(1.dp, edgeColor, RoundedCornerShape(50))
}
