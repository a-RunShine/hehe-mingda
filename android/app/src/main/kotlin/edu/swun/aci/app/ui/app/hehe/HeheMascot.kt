package edu.swun.aci.app.ui.app.hehe

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion
import kotlin.math.max

/**
 * 民大,Hehe 红底白线小脸。
 *
 * 几何按共享图标母版实测比例（0..1 画布）复刻：双拱顶、立柱 + 顶部红点镂空、
 * 半眯斜眼与瞳孔缺口、右上扬偷笑嘴角。8 种表情只改既有姿态，不引入新颜色。
 */
@Composable
fun HeheMascot(
    expression: HeheExpression,
    modifier: Modifier = Modifier,
    reducedMotion: Boolean = rememberReducedMotion(),
    bgColor: Color = AppColors.MascotBg,
    glyphColor: Color = AppColors.MascotGlyph,
    contentDescription: String? = null,
) {
    val pupilTarget = when (expression) {
        HeheExpression.PEEK_LEFT -> -0.048f
        HeheExpression.PEEK_RIGHT -> 0.048f
        HeheExpression.RAISED_BROW -> 0.038f
        HeheExpression.SMIRK -> 0.014f
        else -> 0f
    }
    val duration = if (reducedMotion) 0 else 170
    val pupilShift by animateFloatAsState(
        targetValue = pupilTarget,
        animationSpec = tween(durationMillis = duration),
        label = "hehePupilShift",
    )
    val browTarget = if (expression == HeheExpression.RAISED_BROW) 0.030f else 0f
    val browLift by animateFloatAsState(
        targetValue = browTarget,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 180),
        label = "heheBrowLift",
    )
    val openTarget = when (expression) {
        HeheExpression.BLINK, HeheExpression.SHY_CLOSED -> 0f
        else -> 1f
    }
    val eyeOpen by animateFloatAsState(
        targetValue = openTarget,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 150),
        label = "heheEyeOpen",
    )
    val moonTarget = if (expression == HeheExpression.HAPPY_MOON) 1f else 0f
    val moonAlpha by animateFloatAsState(
        targetValue = moonTarget,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 160),
        label = "heheMoonEyes",
    )
    val semanticsModifier = if (contentDescription != null) {
        Modifier.semantics { this.contentDescription = contentDescription }
    } else {
        Modifier
    }
    Canvas(modifier = modifier.then(semanticsModifier)) {
        val s = minOf(size.width, size.height)
        val ox = (size.width - s) / 2f
        val oy = (size.height - s) / 2f
        fun hx(v: Float): Float = ox + v * s
        fun hy(v: Float): Float = oy + v * s

        // 图标红底：圆角略小于外层裁切，由调用方 clip 决定最终圆角。
        drawRoundRect(
            color = bgColor,
            topLeft = Offset(ox, oy),
            size = Size(s, s),
            cornerRadius = CornerRadius(s * 0.22f, s * 0.22f),
        )

        val archStroke = Stroke(
            width = s * 0.022f,
            cap = StrokeCap.Butt,
            join = StrokeJoin.Round,
        )
        // 左拱顶双线。
        drawPath(
            Path().apply {
                moveTo(hx(0.460f), hy(0.340f))
                cubicTo(hx(0.300f), hy(0.345f), hx(0.130f), hy(0.440f), hx(0.078f), hy(0.595f))
            },
            glyphColor,
            style = archStroke,
        )
        drawPath(
            Path().apply {
                moveTo(hx(0.460f), hy(0.398f))
                cubicTo(hx(0.300f), hy(0.402f), hx(0.130f), hy(0.500f), hx(0.095f), hy(0.640f))
            },
            glyphColor,
            style = archStroke,
        )
        // 右拱顶双线：RAISED_BROW 时整体微抬。
        drawPath(
            Path().apply {
                moveTo(hx(0.540f), hy(0.340f - browLift))
                cubicTo(
                    hx(0.700f),
                    hy(0.345f - browLift),
                    hx(0.870f),
                    hy(0.440f - browLift),
                    hx(0.922f),
                    hy(0.595f - browLift),
                )
            },
            glyphColor,
            style = archStroke,
        )
        drawPath(
            Path().apply {
                moveTo(hx(0.540f), hy(0.398f - browLift))
                cubicTo(
                    hx(0.700f),
                    hy(0.402f - browLift),
                    hx(0.870f),
                    hy(0.500f - browLift),
                    hx(0.905f),
                    hy(0.640f - browLift),
                )
            },
            glyphColor,
            style = archStroke,
        )

        // 中央立柱与顶部红点镂空。
        drawRoundRect(
            color = glyphColor,
            topLeft = Offset(hx(0.454f), hy(0.164f)),
            size = Size(s * 0.092f, s * 0.510f),
            cornerRadius = CornerRadius.Zero,
        )
        drawCircle(
            color = bgColor,
            radius = s * 0.0288f,
            center = Offset(hx(0.4995f), hy(0.2192f)),
        )

        // 半眯斜眼：白色半圆碗 + 顶部红色瞳孔缺口。
        val eyeTop = 0.500f
        val eyeRx = 0.107f
        val eyeRy = if (expression == HeheExpression.CHILL_SMIRK) 0.084f else 0.110f
        val bowlAlpha = eyeOpen * (1f - moonAlpha)
        val pupilRadius = 0.036f
        val leftCx = 0.306f
        val rightCx = 0.694f

        fun drawBowl(cx: Float) {
            val bowl = Path().apply {
                moveTo(hx(cx - eyeRx), hy(eyeTop))
                lineTo(hx(cx + eyeRx), hy(eyeTop))
                arcTo(
                    rect = Rect(
                        left = hx(cx - eyeRx),
                        top = hy(eyeTop - eyeRy),
                        right = hx(cx + eyeRx),
                        bottom = hy(eyeTop + eyeRy),
                    ),
                    startAngleDegrees = 0f,
                    sweepAngleDegrees = 180f,
                    forceMoveTo = false,
                )
                close()
            }
            drawPath(bowl, glyphColor, alpha = bowlAlpha)
            drawCircle(
                color = bgColor,
                radius = s * pupilRadius,
                center = Offset(hx(cx + pupilShift), hy(eyeTop)),
            )
        }
        if (bowlAlpha > 0.001f) {
            drawBowl(leftCx)
            drawBowl(rightCx)
        }

        // BLINK / SHY_CLOSED：收拢成柔和闭眼弧。
        val closedAlpha = (1f - eyeOpen) * (1f - moonAlpha)
        if (closedAlpha > 0.001f) {
            val shy = expression == HeheExpression.SHY_CLOSED
            val sag = if (shy) 0.042f else 0.028f
            val closedStroke = Stroke(
                width = s * 0.022f,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            )
            val leftClosed = Path().apply {
                moveTo(hx(0.205f), hy(0.550f))
                quadraticTo(hx(0.306f), hy(0.550f + sag), hx(0.407f), hy(0.550f))
            }
            val rightClosed = Path().apply {
                moveTo(hx(0.593f), hy(0.550f))
                quadraticTo(hx(0.694f), hy(0.550f + sag), hx(0.795f), hy(0.550f))
            }
            drawPath(leftClosed, glyphColor, alpha = closedAlpha, style = closedStroke)
            drawPath(rightClosed, glyphColor, alpha = closedAlpha, style = closedStroke)
        }

        // HAPPY_MOON：双眼弯成月牙笑。
        if (moonAlpha > 0.001f) {
            val moonStroke = Stroke(
                width = s * 0.026f,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            )
            val leftMoon = Path().apply {
                moveTo(hx(0.212f), hy(0.565f))
                quadraticTo(hx(0.306f), hy(0.512f), hx(0.400f), hy(0.565f))
            }
            val rightMoon = Path().apply {
                moveTo(hx(0.592f), hy(0.565f))
                quadraticTo(hx(0.694f), hy(0.512f), hx(0.796f), hy(0.565f))
            }
            drawPath(leftMoon, glyphColor, alpha = moonAlpha, style = moonStroke)
            drawPath(rightMoon, glyphColor, alpha = moonAlpha, style = moonStroke)
        }

        // 右上扬偷笑嘴角：HAPPY_MOON 更舒展，SHY_CLOSED 稍收。
        val smile = Path().apply {
            when (expression) {
                HeheExpression.HAPPY_MOON -> {
                    moveTo(hx(0.384f), hy(0.774f))
                    cubicTo(hx(0.440f), hy(0.788f), hx(0.555f), hy(0.772f), hx(0.625f), hy(0.722f))
                    quadraticTo(hx(0.646f), hy(0.711f), hx(0.660f), hy(0.710f))
                }
                HeheExpression.SHY_CLOSED -> {
                    moveTo(hx(0.405f), hy(0.769f))
                    cubicTo(hx(0.445f), hy(0.779f), hx(0.538f), hy(0.764f), hx(0.604f), hy(0.726f))
                    quadraticTo(hx(0.626f), hy(0.714f), hx(0.640f), hy(0.712f))
                }
                HeheExpression.CHILL_SMIRK -> {
                    moveTo(hx(0.402f), hy(0.769f))
                    cubicTo(hx(0.445f), hy(0.780f), hx(0.545f), hy(0.766f), hx(0.614f), hy(0.724f))
                    quadraticTo(hx(0.636f), hy(0.712f), hx(0.650f), hy(0.710f))
                }
                else -> {
                    moveTo(hx(0.397f), hy(0.770f))
                    cubicTo(hx(0.445f), hy(0.782f), hx(0.545f), hy(0.768f), hx(0.612f), hy(0.724f))
                    quadraticTo(hx(0.634f), hy(0.713f), hx(0.648f), hy(0.711f))
                }
            }
        }
        drawPath(
            path = smile,
            color = glyphColor,
            style = Stroke(
                width = s * if (expression == HeheExpression.HAPPY_MOON) 0.026f else 0.024f,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
    }
}

/**
 * 下拉刷新用的「拱顶探头」：红白小脸随 [pullFraction]（0..1）从顶部探出半个身位。
 *
 * 刷新中缓慢左右偷瞄；完成时轻眨眼收起。`reducedMotion == true` 时关闭连续偷瞄与过渡动画，
 * 只按当前进度静态展示对应表情。
 */
@Composable
fun HeheArchPeek(
    pullFraction: Float,
    refreshing: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val retract = remember { androidx.compose.animation.core.Animatable(0f) }
    val blink = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(refreshing, reducedMotion) {
        if (reducedMotion) {
            // A cancelled completion blink must not leak into the next manual pull.
            blink.snapTo(0f)
            retract.snapTo(if (refreshing) 1f else 0f)
        } else if (refreshing) {
            retract.snapTo(1f)
            blink.snapTo(0f)
        } else if (retract.value > 0f) {
            blink.animateTo(1f, tween(durationMillis = 90))
            blink.animateTo(0f, tween(durationMillis = 130))
            retract.animateTo(0f, tween(durationMillis = 180))
        }
    }
    val heldPeek = if (reducedMotion) {
        if (refreshing) 1f else 0f
    } else retract.value
    val peek = max(pullFraction.coerceIn(0f, 1f), heldPeek)
    if (peek <= 0.01f) return
    val shift = if (refreshing && !reducedMotion) {
        val transition = rememberInfiniteTransition(label = "heheArchPeek")
        val value by transition.animateFloat(
            initialValue = -1f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "heheArchPeekShift",
        )
        value
    } else {
        0f
    }
    val expression = when {
        !reducedMotion && blink.value > 0.05f -> HeheExpression.BLINK
        shift < -0.15f -> HeheExpression.PEEK_LEFT
        shift > 0.15f -> HeheExpression.PEEK_RIGHT
        else -> HeheExpression.SMIRK
    }
    val badgeShape = RoundedCornerShape(13.dp)
    Box(
        modifier = modifier
            .padding(top = 8.dp)
            .size(42.dp)
            .graphicsLayer {
                translationY = -(1f - peek) * 48.dp.toPx()
                val scale = 0.78f + 0.22f * peek
                scaleX = scale
                scaleY = scale
                alpha = (peek / 0.25f).coerceIn(0f, 1f)
            }
            .shadow(6.dp, badgeShape)
            .clip(badgeShape)
            .border(1.dp, AppColors.CardLine, badgeShape),
        contentAlignment = Alignment.Center,
    ) {
        HeheMascot(
            expression = expression,
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer { translationX = shift * 4.dp.toPx() },
            reducedMotion = true,
            contentDescription = contentDescription,
        )
    }
}
