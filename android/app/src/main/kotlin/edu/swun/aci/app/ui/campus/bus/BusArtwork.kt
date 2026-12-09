package edu.swun.aci.app.ui.campus.bus

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.campus.bus.BusServiceState
import kotlin.math.PI
import kotlin.math.sin

/**
 * 校车发车台的轨道与车身。
 *
 * 只画，不算：位置 `progress`、三态、换向位移都由页面传入。所有动效只作用于
 * 位移 / 缩放 / 旋转 / 透明度 / 虚线偏移；没有宽高或边距过渡。
 */
@Composable
fun BusTrack(
    progress: Float,
    serviceState: BusServiceState,
    reducedMotion: Boolean,
    swapping: Boolean,
    charge: Float,
    busShift: Float,
    busAlpha: Float,
    busScale: Float,
    busNod: Float,
    speedAlpha: Float,
    modifier: Modifier = Modifier,
) {
    val live = serviceState == BusServiceState.LIVE
    val ended = serviceState == BusServiceState.ENDED
    val loops = BusMotionPolicy.loopsEnabled(reducedMotion, serviceState) && !swapping

    val flowPhase = if (loops) {
        val transition = rememberInfiniteTransition(label = "bus-rail-flow")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = if (live) 1600 else 2800, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "flow",
        ).value
    } else {
        0f
    }

    val breathePhase = if (loops) {
        val transition = rememberInfiniteTransition(label = "bus-breathe")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = if (live) 2000 else 3000, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "breathe",
        ).value
    } else {
        0f
    }

    val twinklePhase = if (loops && ended) {
        val transition = rememberInfiniteTransition(label = "bus-stars")
        transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 3600, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "twinkle",
        ).value
    } else {
        0.65f
    }

    val lampPhase = if (loops) {
        val transition = rememberInfiniteTransition(label = "bus-lamp")
        transition.animateFloat(
            initialValue = if (live) 0.75f else 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = if (live) 2100 else 3600, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "lamp",
        ).value
    } else {
        if (ended) 0f else 0.8f
    }

    val nightAlpha by animateFloatAsState(
        targetValue = if (ended) 1f else 0f,
        animationSpec = tween(durationMillis = if (reducedMotion) 160 else 500),
        label = "bus-night",
    )

    BoxWithConstraints(modifier = modifier) {
        val density = LocalDensity.current
        val widthPx = constraints.maxWidth.toFloat()
        val padPx = with(density) { 16.dp.toPx() }
        val railYPx = with(density) { 47.dp.toPx() }
        val busW = with(density) { 72.dp.toPx() }
        val busH = with(density) { 34.dp.toPx() }
        val span = (widthPx - padPx * 2f).coerceAtLeast(1f)
        val restedCenter = (padPx + progress.coerceIn(0f, 1f) * span)
            .coerceIn(padPx + busW / 2f, (widthPx - padPx - busW / 2f).coerceAtLeast(padPx + busW / 2f))
        val busX = restedCenter - busW / 2f + busShift * widthPx
        val busY = railYPx - busH + with(density) { 2.dp.toPx() }
        val breatheY = with(density) { (-1.3f * sin(PI.toFloat() * breathePhase)).dp.toPx() }

        Canvas(Modifier.fillMaxSize()) {
            val start = Offset(padPx, railYPx)
            val end = Offset(widthPx - padPx, railYPx)

            // 第二条车道：始终在轨道上方，换向时看起来是「换道掉头」。
            drawLine(
                color = AppColors.Line,
                start = Offset(start.x, railYPx - 8.dp.toPx()),
                end = Offset(end.x, railYPx - 8.dp.toPx()),
                strokeWidth = 1.dp.toPx(),
            )
            drawLine(
                color = AppColors.Ink5.copy(alpha = 0.5f),
                start = start,
                end = end,
                strokeWidth = 1.dp.toPx(),
            )
            drawLine(
                color = AppColors.Ink5,
                start = Offset(start.x + 3.dp.toPx(), start.y),
                end = Offset(end.x - 3.dp.toPx(), end.y),
                strokeWidth = 1.4.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(
                    floatArrayOf(5.dp.toPx(), 8.dp.toPx()),
                ),
            )

            // 品牌红进度线：车已经走过的一段。
            drawLine(
                color = AppColors.Primary,
                start = start,
                end = Offset(start.x + progress.coerceIn(0f, 1f) * span, railYPx),
                strokeWidth = 2.2.dp.toPx(),
                cap = StrokeCap.Round,
            )

            // 换向充能：一段短暂的高亮光带。
            if (charge > 0.01f) {
                drawLine(
                    color = AppColors.Primary.copy(alpha = 0.55f * charge),
                    start = start,
                    end = Offset(start.x + charge * span, railYPx),
                    strokeWidth = 4.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            // 车头前方的流动虚线；用 stroke-dashoffset 等价物推进相位。
            if (!ended) {
                val flowStart = (busX + busW * 0.75f).coerceIn(start.x, end.x)
                if (flowStart < end.x - 2.dp.toPx()) {
                    drawLine(
                        color = AppColors.Primary.copy(alpha = if (loops) 0.5f else 0.28f),
                        start = Offset(flowStart, railYPx),
                        end = end,
                        strokeWidth = 1.6.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(
                            intervals = floatArrayOf(6.dp.toPx(), 9.dp.toPx()),
                            phase = -22.dp.toPx() * flowPhase,
                        ),
                    )
                }
            }

            // 起点实心锚点 + 光晕；终点空心锚点。
            drawCircle(
                color = AppColors.Primary.copy(alpha = 0.12f),
                radius = 9.dp.toPx(),
                center = start,
            )
            drawCircle(color = AppColors.Primary, radius = 4.2.dp.toPx(), center = start)
            drawCircle(
                color = AppColors.Ink5,
                radius = 4.2.dp.toPx(),
                center = end,
                style = Stroke(width = 1.5.dp.toPx()),
            )

            // 深夜：弯月与星点。位置固定在左上，不随轨道伸缩。
            if (nightAlpha > 0.01f) {
                val moonCenter = Offset(34.dp.toPx(), 13.dp.toPx())
                val moonRadius = 4.2.dp.toPx()
                drawCircle(
                    color = AppColors.Ink4.copy(alpha = nightAlpha),
                    radius = moonRadius,
                    center = moonCenter,
                )
                drawCircle(
                    color = AppColors.Card.copy(alpha = nightAlpha),
                    radius = moonRadius * 0.82f,
                    center = moonCenter + Offset(moonRadius * 0.55f, -moonRadius * 0.35f),
                )
                drawCircle(
                    color = AppColors.Ink3.copy(alpha = nightAlpha * twinklePhase),
                    radius = 1.1.dp.toPx(),
                    center = Offset(19.dp.toPx(), 20.dp.toPx()),
                )
                drawCircle(
                    color = AppColors.Ink3.copy(alpha = nightAlpha * (1.1f - twinklePhase)),
                    radius = 0.9.dp.toPx(),
                    center = Offset(27.dp.toPx(), 8.dp.toPx()),
                )
            }

            // 车下阴影：跟随车的位置，不参与布局。
            drawOval(
                color = AppColors.Ink5.copy(alpha = 0.18f * busAlpha),
                topLeft = Offset(busX, railYPx + 16.dp.toPx()),
                size = Size(busW * 0.62f, 4.5.dp.toPx()),
            )
        }

        // 速度线：驶出时车尾的三条短线，先透明后出现。
        Canvas(
            Modifier
                .align(Alignment.TopStart)
                .size(20.dp, 20.dp)
                .graphicsLayer {
                    translationX = busX - 18.dp.toPx()
                    translationY = busY + 6.dp.toPx()
                    alpha = speedAlpha
                },
        ) {
            val color = AppColors.Ink4
            drawLine(color, Offset(4.dp.toPx(), 2.dp.toPx()), Offset(13.dp.toPx(), 2.dp.toPx()), 1.6.dp.toPx(), StrokeCap.Round)
            drawLine(color, Offset(0f, 9.dp.toPx()), Offset(19.dp.toPx(), 9.dp.toPx()), 1.6.dp.toPx(), StrokeCap.Round)
            drawLine(color, Offset(7.dp.toPx(), 16.dp.toPx()), Offset(14.dp.toPx(), 16.dp.toPx()), 1.6.dp.toPx(), StrokeCap.Round)
        }

        BusVehicle(
            lampAlpha = lampPhase,
            modifier = Modifier
                .align(Alignment.TopStart)
                .graphicsLayer {
                    translationX = busX
                    translationY = busY + breatheY
                    alpha = busAlpha
                    scaleX = busScale
                    scaleY = busScale
                    rotationZ = busNod
                },
        )
    }
}

@Composable
private fun BusVehicle(lampAlpha: Float, modifier: Modifier = Modifier) {
    Canvas(modifier.size(72.dp, 34.dp)) {
        val bodyTop = 6.dp.toPx()
        val bodyHeight = 20.5.dp.toPx()

        // 车灯暖光：只在通电时可见。
        if (lampAlpha > 0.02f) {
            val beam = Path().apply {
                moveTo(57.dp.toPx(), 15.2.dp.toPx())
                lineTo(114.dp.toPx(), 2.6.dp.toPx())
                lineTo(114.dp.toPx(), 29.4.dp.toPx())
                lineTo(57.dp.toPx(), 19.6.dp.toPx())
                close()
            }
            drawPath(
                path = beam,
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        AppColors.Warn.copy(alpha = 0.28f * lampAlpha),
                        Color.Transparent,
                    ),
                    startX = 57.dp.toPx(),
                    endX = 114.dp.toPx(),
                ),
            )
        }

        // 车身：品牌红；白色车窗；深色车轮。
        drawRoundRect(
            color = AppColors.Primary,
            topLeft = Offset(4.dp.toPx(), bodyTop),
            size = Size(53.dp.toPx(), bodyHeight),
            cornerRadius = CornerRadius(6.5.dp.toPx(), 6.5.dp.toPx()),
        )
        drawRoundRect(
            color = AppColors.OnPrimary.copy(alpha = 0.16f),
            topLeft = Offset(9.dp.toPx(), 7.4.dp.toPx()),
            size = Size(43.dp.toPx(), 1.8.dp.toPx()),
            cornerRadius = CornerRadius(0.9.dp.toPx(), 0.9.dp.toPx()),
        )
        val windowTop = 10.6.dp.toPx()
        val windowHeight = 7.6.dp.toPx()
        listOf(
            9.5.dp to 10.5.dp,
            23.dp to 10.5.dp,
            36.5.dp to 9.dp,
            48.5.dp to 5.5.dp,
        ).forEachIndexed { index, (left, width) ->
            drawRoundRect(
                color = AppColors.OnPrimary.copy(alpha = if (index == 3) 0.82f else 1f),
                topLeft = Offset(left.toPx(), windowTop),
                size = Size(width.toPx(), windowHeight),
                cornerRadius = CornerRadius(2.2.dp.toPx(), 2.2.dp.toPx()),
            )
        }

        drawCircle(AppColors.Ink, 4.4.dp.toPx(), Offset(17.5.dp.toPx(), 27.4.dp.toPx()))
        drawCircle(AppColors.Ink5, 1.55.dp.toPx(), Offset(17.5.dp.toPx(), 27.4.dp.toPx()))
        drawCircle(AppColors.Ink, 4.4.dp.toPx(), Offset(43.5.dp.toPx(), 27.4.dp.toPx()))
        drawCircle(AppColors.Ink5, 1.55.dp.toPx(), Offset(43.5.dp.toPx(), 27.4.dp.toPx()))

        drawCircle(
            color = AppColors.Warn.copy(alpha = lampAlpha.coerceIn(0f, 1f)),
            radius = 1.9.dp.toPx(),
            center = Offset(54.2.dp.toPx(), 19.4.dp.toPx()),
        )
        drawRoundRect(
            color = AppColors.PrimaryDeep.copy(alpha = 0.45f),
            topLeft = Offset(6.dp.toPx(), 23.2.dp.toPx()),
            size = Size(48.dp.toPx(), 1.6.dp.toPx()),
            cornerRadius = CornerRadius(0.8.dp.toPx(), 0.8.dp.toPx()),
        )
    }
}

/** 轨道区的高度固定 74dp，换向与深夜都不改变它，避免页面上下跳。 */
val BusTrackHeight = 74.dp
