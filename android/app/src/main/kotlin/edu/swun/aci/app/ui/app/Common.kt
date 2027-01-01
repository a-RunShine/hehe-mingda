package edu.swun.aci.app.ui.app

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.PathParser
import edu.swun.aci.app.ui.app.hehe.pressScale

/** 悬浮胶囊底栏占用的统一高度：底栏自身 64dp + 上下外边距 14dp，再留 26dp 余量。 */
const val BottomBarSafeHeightDp: Int = 104

/**
 * 滚动页底部的统一安全内边距（Spec #41）：避让悬浮胶囊与系统导航条。
 *
 * 首页、课表、我的都调这一处，不再各页手写固定高度；换底栏高度只改这里。
 */
@Composable
fun BottomBarSafeSpacer() {
    Spacer(
        Modifier
            .navigationBarsPadding()
            .height(BottomBarSafeHeightDp.dp),
    )
}

/** 轻量文字按钮的点击修饰（默认涟漪，便于看出「可点」）。 */
fun Modifier.androidClickable(onClick: () -> Unit): Modifier = clickable(onClick = onClick)

/** 二级页统一顶栏：固定 54dp 等高、左侧线标返回、居中标题带 Crossfade、可选右侧槽位与底部分割线。 */
private val SecondaryTopBarNoPadTextStyle = TextStyle(
    platformStyle = PlatformTextStyle(includeFontPadding = false),
)

@Composable
fun SecondaryTopBar(
    title: String,
    backLabel: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    showDivider: Boolean = true,
    titleHorizontalPadding: Dp = 88.dp,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val backInteraction = remember { MutableInteractionSource() }
    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .padding(horizontal = 12.dp),
        ) {
            Row(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .clip(RoundedCornerShape(8.dp))
                    .pressScale(backInteraction, pressedScale = 0.94f)
                    .clickable(
                        interactionSource = backInteraction,
                        indication = null,
                        role = Role.Button,
                        onClick = onBack,
                    )
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LineSvgIcon(
                    pathData = LineIcons.CHEVRON_LEFT,
                    color = AppColors.PrimaryInk,
                    size = 20.dp,
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(2.dp))
                Text(
                    text = backLabel,
                    color = AppColors.PrimaryInk,
                    fontSize = 15.sp,
                    maxLines = 1,
                    style = SecondaryTopBarNoPadTextStyle,
                )
            }

            Crossfade(
                targetState = title,
                animationSpec = tween(durationMillis = 160),
                label = "secondaryTopBarTitle",
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = titleHorizontalPadding),
            ) { currentTitle ->
                Text(
                    text = currentTitle,
                    color = AppColors.Ink,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    style = SecondaryTopBarNoPadTextStyle,
                )
            }

            if (trailing != null) {
                Row(
                    modifier = Modifier.align(Alignment.CenterEnd),
                    verticalAlignment = Alignment.CenterVertically,
                    content = trailing,
                )
            }
        }
        if (showDivider) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(AppColors.Line),
            )
        }
    }
}

/** 引导 / 登录共用的页内顶栏：返回单独一行 54dp，标题区在其下（v3.34.1 的布局决定）。 */
@Composable
fun FlowTopBar(onBack: (() -> Unit)?) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .padding(start = 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (onBack != null) {
            Box(
                modifier = Modifier
                    // 40dp + 8dp 起点改为 48dp + 4dp，视觉折角中心仍在 x=28dp。
                    .size(48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button, onClick = onBack)
                    .semantics { contentDescription = "返回" },
                contentAlignment = Alignment.Center,
            ) { ChevronBack() }
        }
    }
}

/**
 * 原型 SVG 线标，24 单位画布。圆和圆角矩形都收成 path，登录、引导、档案和「我的」共用这一支。
 * 描边按画布缩放折算，屏幕上仍是 [strokeWidth]。
 */
object LineIcons {
    const val LOCK =
        "M8 10H16A3 3 0 0 1 19 13V17A3 3 0 0 1 16 20H8A3 3 0 0 1 5 17V13A3 3 0 0 1 8 10Z" +
            "M8.5 10V7.5a3.5 3.5 0 0 1 7 0V10M12 14v2.5"
    const val LOGIN_USER =
        "M8.5 8a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0-7 0M5 20c.6-4 3.2-6 7-6s6.4 2 7 6"
    const val EYE =
        "M2.5 12s3.4-6 9.5-6 9.5 6 9.5 6-3.4 6-9.5 6-9.5-6-9.5-6Z" +
            "M9.5 12a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0"
    const val EYE_OFF =
        "m4 4 16 16M10.6 6.1c.5-.1.9-.1 1.4-.1 6.1 0 9.5 6 9.5 6a17 17 0 0 1-2.2 2.9" +
            "M6.2 7.3A16.5 16.5 0 0 0 2.5 12s3.4 6 9.5 6c1.5 0 2.8-.4 4-1M9.9 9.9a3 3 0 0 0 4.2 4.2"
    const val CAL =
        "M6.8 5.2H17.2A3.2 3.2 0 0 1 20.4 8.4V17.2A3.2 3.2 0 0 1 17.2 20.4H6.8" +
            "A3.2 3.2 0 0 1 3.6 17.2V8.4A3.2 3.2 0 0 1 6.8 5.2Z" +
            "M3.6 10.2h16.8M8.4 3.2v4M15.6 3.2v4"
    const val CLOCK = "M3.6 12a8.4 8.4 0 1 0 16.8 0a8.4 8.4 0 1 0-16.8 0M12 7.4V12l3.2 2"
    const val PIN =
        "M12 21s7-6.1 7-11.2A7 7 0 0 0 5 9.8C5 14.9 12 21 12 21Z" +
            "M9.6 9.6a2.4 2.4 0 1 0 4.8 0a2.4 2.4 0 1 0-4.8 0"
    const val GI_USER =
        "M4.9 7.2a4.2 4.2 0 1 0 8.4 0a4.2 4.2 0 1 0-8.4 0M3.9 20.6v-4.4h6.6l6.4-7.4"
    const val BUS =
        "M7 4H17A3 3 0 0 1 20 7V14.4A3 3 0 0 1 17 17.4H7A3 3 0 0 1 4 14.4V7A3 3 0 0 1 7 4Z" +
            "M4 10.4h16M8 20.5v-3M16 20.5v-3" +
            "M7 14a1.2 1.2 0 1 0 2.4 0a1.2 1.2 0 1 0-2.4 0" +
            "M14.6 14a1.2 1.2 0 1 0 2.4 0a1.2 1.2 0 1 0-2.4 0"
    const val DOOR =
        "M6.4 4H17.6A2.4 2.4 0 0 1 20 6.4V17.6A2.4 2.4 0 0 1 17.6 20H6.4" +
            "A2.4 2.4 0 0 1 4 17.6V6.4A2.4 2.4 0 0 1 6.4 4Z" +
            "M9.4 4v16M12.9 12h0.2"
    const val CHART = "M4 20V4M4 20h16M8 16v-4M12.5 16V8M17 16v-6"
    const val CARD =
        "M6 5H18A3 3 0 0 1 21 8V16A3 3 0 0 1 18 19H6A3 3 0 0 1 3 16V8A3 3 0 0 1 6 5Z" +
            "M3 9.6h18M6.4 14.4h3.2"
    const val CHEVRON_DOWN = "M6 9l6 6 6-6"
    const val CHEVRON_LEFT = "M15 18l-6-6 6-6"
    const val CHEVRON_RIGHT = "M9 18l6-6-6-6"
    const val SEARCH = "M10.5 4a6.5 6.5 0 1 0 0 13a6.5 6.5 0 1 0 0-13M15.4 15.4L20 20"
    const val FILTER = "M4 6h16M7 12h10M10 18h4"
    const val CLOSE = "M6 6l12 12M18 6L6 18"
    const val STAR =
        "M12 2.8l2.86 5.8 6.4.93-4.63 4.51 1.09 6.38L12 17.41l-5.72 3.01 1.09-6.38L2.74 9.53l6.4-.93L12 2.8z"
    const val BUILDING =
        "M4 21V6.5L12 3l8 3.5V21M9 21v-4h6v4M8 9h.01M12 9h.01M16 9h.01M8 13h.01M12 13h.01M16 13h.01"
}

@Composable
fun LineSvgIcon(
    pathData: String,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    strokeWidth: Dp = 1.8.dp,
    viewport: Float = 24f,
    filled: Boolean = false,
) {
    val path = remember(pathData) {
        PathParser.createPathFromPathData(pathData)!!.asComposePath()
    }
    Canvas(modifier.size(size)) {
        val k = this.size.minDimension / viewport
        val sw = strokeWidth.toPx() / k
        withTransform({ scale(k, k, pivot = Offset.Zero) }) {
            if (filled) {
                drawPath(path, color)
            } else {
                drawPath(
                    path,
                    color,
                    style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
    }
}

/** 裸折角 ‹：不套圈、无底、无阴影、无横杆尾巴（用户最后指定的形态）。 */
@Composable
fun ChevronBack() {
    val color = SwunColors.BackInk
    Box(
        modifier = Modifier
            .size(22.dp)
            .drawBehind {
                val path = Path().apply {
                    moveTo(size.width * 0.625f, size.height * 0.208f)
                    lineTo(size.width * 0.333f, size.height * 0.5f)
                    lineTo(size.width * 0.625f, size.height * 0.792f)
                }
                drawPath(
                    path,
                    color,
                    style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            },
    )
}

/** 原型里的红色主按钮：渐变 + 圆角 16 + 50dp 高；禁用时灰。 */
@Composable
fun PrimaryButton(text: String, enabled: Boolean = true, loading: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Button(
        onClick = { if (enabled && !loading) onClick() },
        enabled = enabled && !loading,
        shape = shape,
        colors = ButtonDefaults.buttonColors(
            containerColor = SwunColors.Accent,
            contentColor = SwunColors.OnAccent,
            disabledContainerColor = SwunColors.DisabledBg,
            disabledContentColor = SwunColors.DisabledInk,
        ),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
            .background(
                if (enabled) Brush.linearGradient(listOf(SwunColors.PrimaryStart, SwunColors.PrimaryEnd))
                else Brush.linearGradient(listOf(SwunColors.DisabledBg, SwunColors.DisabledBg)),
                shape,
            ),
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                color = SwunColors.OnAccent,
                strokeWidth = 2.dp,
            )
            Text("  登录中", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        } else {
            Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)
        }
    }
}
