package edu.swun.aci.app.ui.campus.ecard

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Path as AndroidPath
import android.graphics.PathMeasure as AndroidPathMeasure
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.LineSvgIcon
import edu.swun.aci.app.ui.app.Palettes
import edu.swun.aci.app.ui.app.cardShadowLayered
import edu.swun.aci.app.ui.app.hehe.HeheExpression
import edu.swun.aci.app.ui.app.hehe.HeheMascot
import edu.swun.aci.app.ui.app.hehe.pressScale
import edu.swun.aci.campus.ecard.EcardPaymentCode
import edu.swun.aci.campus.ecard.EcardPaymentCodeState
import kotlinx.coroutines.delay

private const val PAYCODE_REFRESH_ICON_PATH =
    "M20 12a8 8 0 1 1-2.34-5.66M20 4v4.5h-4.5"
private const val PAYCODE_QR_SIZE = 224
private const val PAYCODE_FRAME_SIZE = 244
private const val PAYCODE_CORNER_RADIUS_DP = 20
private const val PAYCODE_STROKE_DP = 4
private val PaycodeNoPadTextStyle = TextStyle(
    platformStyle = PlatformTextStyle(includeFontPadding = false),
)

/** Keep the window protected until the last frame of the retiring payment surface has left. */
@Composable
internal fun EcardPaymentCodeWindowProtection() {
    val context = LocalContext.current
    DisposableEffect(context) {
        val window = context.findActivity()?.window
        val hadSecureFlag = window != null &&
            (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        val originalBrightness = window?.attributes?.screenBrightness
            ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE

        if (window != null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            window.attributes = window.attributes.apply {
                screenBrightness = 1.0f
            }
        }

        onDispose {
            if (window != null) {
                if (!hadSecureFlag) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
                window.attributes = window.attributes.apply {
                    screenBrightness = originalBrightness
                }
            }
        }
    }
}

/** Only the logically open payment session refreshes, ticks, and checks resume. */
@Composable
internal fun EcardPaymentCodeSessionEffect(
    state: EcardPaymentCodeState,
    onRefresh: () -> Unit,
    onTick: () -> Unit,
    onCheckResumeRefresh: () -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var isForeground by remember { mutableStateOf(true) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    isForeground = true
                    onCheckResumeRefresh()
                }
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP,
                -> {
                    isForeground = false
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(Unit) {
        if (state is EcardPaymentCodeState.Idle || state is EcardPaymentCodeState.Expired) {
            onRefresh()
        }
    }

    val shouldTick = isForeground && state is EcardPaymentCodeState.Ready
    LaunchedEffect(shouldTick) {
        if (!shouldTick) return@LaunchedEffect
        while (true) {
            delay(1_000L)
            onTick()
        }
    }
}

/**
 * 整屏 3D 翻面后的专注付款码背面页。
 * 调用方在 3D 翻转角度 > 90° 时必须对本容器施加 `rotationY = 180f` 补偿，确保二维码正向无镜像。
 */
@Composable
internal fun EcardPaymentCodeBackFace(
    state: EcardPaymentCodeState,
    balanceFen: Long?,
    onRefresh: () -> Unit,
    onFlipBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardShape = RoundedCornerShape(22.dp)
    val bgInteraction = remember { MutableInteractionSource() }
    val cardInteraction = remember { MutableInteractionSource() }
    val refreshBtnInteraction = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clickable(
                interactionSource = bgInteraction,
                indication = null,
                onClick = onFlipBack,
            )
            .padding(horizontal = 20.dp, vertical = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .cardShadowLayered(14.dp)
                    .clip(cardShape)
                    .background(AppColors.Card)
                    .border(1.dp, AppColors.CardLine, cardShape)
                    .clickable(
                        interactionSource = cardInteraction,
                        indication = null,
                        onClick = {
                            if (state is EcardPaymentCodeState.Ready) {
                                onFlipBack()
                            }
                        },
                    )
                    .padding(horizontal = 20.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "向商家展示扫码支付",
                        color = AppColors.Ink2,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        style = PaycodeNoPadTextStyle,
                    )
                    if (state is EcardPaymentCodeState.Ready && state.paymentCode.isDemo) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(99.dp))
                                .background(AppColors.PrimarySoft)
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "演示码",
                                color = AppColors.PrimaryInk,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                style = PaycodeNoPadTextStyle,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(20.dp))

                when (state) {
                    EcardPaymentCodeState.Idle,
                    EcardPaymentCodeState.Loading,
                    -> {
                        Box(
                            modifier = Modifier.size(PAYCODE_FRAME_SIZE.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(32.dp),
                                color = AppColors.Primary,
                                strokeWidth = 3.dp,
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                        Text(
                            text = "正在获取付款码…",
                            color = AppColors.Ink3,
                            fontSize = 13.sp,
                            style = PaycodeNoPadTextStyle,
                        )
                    }

                    is EcardPaymentCodeState.Ready -> {
                        PaymentCodeSquareProgressSurface(
                            paymentCode = state.paymentCode,
                            remainingSeconds = state.remainingSeconds,
                            onTapQr = onFlipBack,
                        )
                        Spacer(Modifier.height(16.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = if (state.isRefreshing) {
                                    "正在刷新付款码…"
                                } else {
                                    "${state.remainingSeconds} 秒后自动刷新"
                                },
                                color = AppColors.Ink3,
                                fontSize = 12.5.sp,
                                style = PaycodeNoPadTextStyle,
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(99.dp))
                                    .background(AppColors.PrimarySoft)
                                    .pressScale(refreshBtnInteraction, pressedScale = 0.94f)
                                    .clickable(
                                        enabled = !state.isRefreshing,
                                        interactionSource = refreshBtnInteraction,
                                        indication = ripple(color = AppColors.PressRipple),
                                        onClick = onRefresh,
                                    )
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = "刷新",
                                    color = AppColors.PrimaryInk,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    style = PaycodeNoPadTextStyle,
                                )
                            }
                        }
                        if (!state.refreshError.isNullOrBlank()) {
                            Spacer(Modifier.height(10.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(99.dp))
                                    .background(AppColors.PrimarySoft)
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = state.refreshError.orEmpty(),
                                    color = AppColors.PrimaryInk,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    style = PaycodeNoPadTextStyle,
                                )
                            }
                        }
                    }

                    is EcardPaymentCodeState.Expired -> {
                        ExpiredQrCard(
                            message = state.message,
                            onRefresh = onRefresh,
                        )
                    }

                    is EcardPaymentCodeState.Error -> {
                        ErrorQrCard(
                            message = state.message,
                            onRetry = onRefresh,
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
                Text(
                    text = if (state is EcardPaymentCodeState.Ready) {
                        "点击二维码或空白处翻回 · 已开启防截屏保护"
                    } else {
                        "已开启防截屏保护并自动调高亮度"
                    },
                    color = AppColors.Ink4,
                    fontSize = 11.5.sp,
                    textAlign = TextAlign.Center,
                    style = PaycodeNoPadTextStyle,
                )
            }

            if (balanceFen != null) {
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(99.dp))
                        .background(AppColors.Card)
                        .border(1.dp, AppColors.CardLine, RoundedCornerShape(99.dp))
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "当前余额",
                        color = AppColors.Ink3,
                        fontSize = 12.sp,
                        style = PaycodeNoPadTextStyle,
                    )
                    Text(
                        text = "¥${formatEcardYuan(balanceFen)}",
                        color = AppColors.Ink,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = PaycodeNoPadTextStyle,
                    )
                }
            }
        }
    }
}

/**
 * 紧贴二维码纯白卡片外缘的同心圆角正方形 60 秒倒计时进度框。
 * 从顶部正中起笔，顺时针沿四条边与四个圆角精确走完一圈。
 */
@Composable
private fun PaymentCodeSquareProgressSurface(
    paymentCode: EcardPaymentCode,
    remainingSeconds: Int,
    onTapQr: () -> Unit,
) {
    val qrInteraction = remember { MutableInteractionSource() }
    val trackColor = AppColors.Line
    val progressColor = AppColors.Primary
    val progress = (remainingSeconds.toFloat() / EcardPaymentCode.TTL_SECONDS.toFloat())
        .coerceIn(0f, 1f)

    val qrMatrix = remember(paymentCode.code) {
        encodeQrMatrix(paymentCode.code)
    }

    Box(
        modifier = Modifier
            .size(PAYCODE_FRAME_SIZE.dp)
            .clip(RoundedCornerShape(PAYCODE_CORNER_RADIUS_DP.dp))
            .pressScale(qrInteraction, pressedScale = 0.98f)
            .clickable(
                interactionSource = qrInteraction,
                indication = null,
                onClick = onTapQr,
            ),
        contentAlignment = Alignment.Center,
    ) {
        // 圆角正方形贴码 60 秒品牌红进度框（从顶部正中起笔，顺时针）
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = PAYCODE_STROKE_DP.dp.toPx()
            val inset = strokePx / 2f
            val left = inset
            val top = inset
            val right = size.width - inset
            val bottom = size.height - inset
            val maxRadius = minOf(right - left, bottom - top) / 2f
            val r = PAYCODE_CORNER_RADIUS_DP.dp.toPx().coerceAtMost(maxRadius)
            val midX = (left + right) / 2f

            val fullPath = AndroidPath().apply {
                moveTo(midX, top)
                lineTo(right - r, top)
                arcTo(right - 2 * r, top, right, top + 2 * r, -90f, 90f, false)
                lineTo(right, bottom - r)
                arcTo(right - 2 * r, bottom - 2 * r, right, bottom, 0f, 90f, false)
                lineTo(left + r, bottom)
                arcTo(left, bottom - 2 * r, left + 2 * r, bottom, 90f, 90f, false)
                lineTo(left, top + r)
                arcTo(left, top, left + 2 * r, top + 2 * r, 180f, 90f, false)
                lineTo(midX, top)
                close()
            }

            drawPath(
                path = fullPath.asComposePath(),
                color = trackColor,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )

            if (progress > 0f) {
                val measure = AndroidPathMeasure(fullPath, false)
                val totalLength = measure.length
                val segmentPath = AndroidPath()
                measure.getSegment(0f, totalLength * progress, segmentPath, true)
                drawPath(
                    path = segmentPath.asComposePath(),
                    color = progressColor,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round),
                )
            }
        }

        // 扫码可读性优先：浅/深色模式下码区内部始终纯白静区 + 纯黑码点，严丝合缝位于进度框内部。
        val qrBg = Palettes.current.barcodeCanvas
        val qrInk = Palettes.current.barcodeInk
        Box(
            modifier = Modifier
                .size(PAYCODE_QR_SIZE.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(qrBg)
                .padding(14.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (qrMatrix != null) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val matrixWidth = qrMatrix.width
                    val matrixHeight = qrMatrix.height
                    val cellW = size.width / matrixWidth
                    val cellH = size.height / matrixHeight
                    for (y in 0 until matrixHeight) {
                        for (x in 0 until matrixWidth) {
                            if (qrMatrix.get(x, y)) {
                                drawRect(
                                    color = qrInk,
                                    topLeft = Offset(x * cellW, y * cellH),
                                    size = Size(cellW + 0.5f, cellH + 0.5f),
                                )
                            }
                        }
                    }
                }
            } else {
                Text(
                    text = "二维码生成失败",
                    color = qrInk,
                    fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable
private fun ExpiredQrCard(
    message: String,
    onRefresh: () -> Unit,
) {
    val retryInteraction = remember { MutableInteractionSource() }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(PAYCODE_QR_SIZE.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(AppColors.Line.copy(alpha = 0.55f))
                .pressScale(retryInteraction, pressedScale = 0.96f)
                .clickable(
                    interactionSource = retryInteraction,
                    indication = ripple(color = AppColors.PressRipple),
                    onClick = onRefresh,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                LineSvgIcon(
                    pathData = PAYCODE_REFRESH_ICON_PATH,
                    color = AppColors.Ink2,
                    size = 34.dp,
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = message.ifBlank { EcardPaymentCodeState.DEFAULT_EXPIRED_MESSAGE },
                    color = AppColors.Ink2,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 16.dp),
                    style = PaycodeNoPadTextStyle,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = "已隐藏旧码，避免误刷失效码",
            color = AppColors.Ink4,
            fontSize = 12.sp,
            style = PaycodeNoPadTextStyle,
        )
    }
}

@Composable
private fun ErrorQrCard(
    message: String,
    onRetry: () -> Unit,
) {
    val retryInteraction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        HeheMascot(
            expression = HeheExpression.RAISED_BROW,
            modifier = Modifier.size(52.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = message.ifBlank { "暂未获取到付款码" },
            color = AppColors.Ink2,
            fontSize = 13.5.sp,
            textAlign = TextAlign.Center,
            style = PaycodeNoPadTextStyle,
        )
        Spacer(Modifier.height(16.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(AppColors.PrimarySoft)
                .pressScale(retryInteraction, pressedScale = 0.96f)
                .clickable(
                    interactionSource = retryInteraction,
                    indication = ripple(color = AppColors.PressRipple),
                    onClick = onRetry,
                )
                .padding(horizontal = 22.dp, vertical = 10.dp),
        ) {
            Text(
                text = "重新获取",
                color = AppColors.PrimaryInk,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                style = PaycodeNoPadTextStyle,
            )
        }
    }
}

private fun encodeQrMatrix(content: String): BitMatrix? =
    runCatching {
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 0,
        )
        QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
    }.getOrNull()

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
