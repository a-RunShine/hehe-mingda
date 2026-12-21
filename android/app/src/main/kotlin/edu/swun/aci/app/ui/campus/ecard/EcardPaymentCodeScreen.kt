package edu.swun.aci.app.ui.campus.ecard

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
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
import edu.swun.aci.app.ui.app.LineIcons
import edu.swun.aci.app.ui.app.LineSvgIcon
import edu.swun.aci.app.ui.app.Palettes
import edu.swun.aci.app.ui.app.cardShadowLayered
import edu.swun.aci.app.ui.app.hehe.HeheExpression
import edu.swun.aci.app.ui.app.hehe.HeheMascot
import edu.swun.aci.app.ui.app.hehe.pressScale
import edu.swun.aci.campus.ecard.EcardPaymentCode
import edu.swun.aci.campus.ecard.EcardPaymentCodeState
import edu.swun.aci.campus.ecard.EcardSummary
import kotlinx.coroutines.delay

private const val PAYCODE_REFRESH_ICON_PATH =
    "M20 12a8 8 0 1 1-2.34-5.66M20 4v4.5h-4.5"
private const val PAYCODE_QR_SIZE = 216
private const val PAYCODE_RING_SIZE = 276
private val PaycodeNoPadTextStyle = TextStyle(
    platformStyle = PlatformTextStyle(includeFontPadding = false),
)

@Composable
fun EcardPaymentCodeScreen(
    state: EcardPaymentCodeState,
    summary: EcardSummary?,
    onRefresh: () -> Unit,
    onTick: () -> Unit,
    onCheckResumeRefresh: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isForeground by remember { mutableStateOf(true) }

    // 防截屏/录屏 + 提亮屏幕，退出时恢复原窗口状态。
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

    // 生命周期监听：切后台暂停倒计时；回前台检查是否过期或 <= 5 秒。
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

    // 首次进入若尚未拉码则自动获取。
    LaunchedEffect(Unit) {
        if (state is EcardPaymentCodeState.Idle) {
            onRefresh()
        }
    }

    // 前台每秒驱动一次状态机滴答；倒计时归零自动触发刷新。
    val shouldTick = isForeground && state is EcardPaymentCodeState.Ready
    LaunchedEffect(shouldTick) {
        if (!shouldTick) return@LaunchedEffect
        while (true) {
            delay(1_000L)
            onTick()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(AppColors.Page)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        PaymentCodeTopBar(onBack = onBack)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(AppColors.Line),
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            val cardShape = RoundedCornerShape(24.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .cardShadowLayered(14.dp)
                    .clip(cardShape)
                    .background(AppColors.Card)
                    .border(1.dp, AppColors.CardLine, cardShape)
                    .padding(horizontal = 20.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "向商家展示扫码支付",
                    color = AppColors.Ink2,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    style = PaycodeNoPadTextStyle,
                )
                if (state is EcardPaymentCodeState.Ready && state.paymentCode.isDemo) {
                    Spacer(Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(AppColors.PrimarySoft)
                            .padding(horizontal = 10.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = "演示码 · 不可真实支付",
                            color = AppColors.PrimaryInk,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            style = PaycodeNoPadTextStyle,
                        )
                    }
                }

                Spacer(Modifier.height(20.dp))

                when (state) {
                    EcardPaymentCodeState.Idle,
                    EcardPaymentCodeState.Loading,
                    -> {
                        Box(
                            modifier = Modifier.size(PAYCODE_RING_SIZE.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(32.dp),
                                color = AppColors.Primary,
                                strokeWidth = 3.dp,
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = "正在获取付款码…",
                            color = AppColors.Ink3,
                            fontSize = 13.sp,
                            style = PaycodeNoPadTextStyle,
                        )
                    }

                    is EcardPaymentCodeState.Ready -> {
                        PaymentCodeRingSurface(
                            paymentCode = state.paymentCode,
                            remainingSeconds = state.remainingSeconds,
                            isRefreshing = state.isRefreshing,
                            onTapQr = onRefresh,
                        )
                        Spacer(Modifier.height(16.dp))
                        Text(
                            text = if (state.isRefreshing) {
                                "正在刷新付款码…"
                            } else {
                                "${state.remainingSeconds} 秒后自动刷新 · 点码立即刷新"
                            },
                            color = AppColors.Ink3,
                            fontSize = 12.5.sp,
                            style = PaycodeNoPadTextStyle,
                        )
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
            }

            if (summary != null) {
                Spacer(Modifier.height(16.dp))
                PaymentCodeBalanceSummary(summary = summary)
            }

            Spacer(Modifier.height(14.dp))
            Text(
                text = "本页已开启防截屏保护并自动调高亮度",
                color = AppColors.Ink4,
                fontSize = 11.5.sp,
                textAlign = TextAlign.Center,
                style = PaycodeNoPadTextStyle,
            )
        }
    }
}

@Composable
private fun PaymentCodeTopBar(onBack: () -> Unit) {
    val backInteraction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .clip(RoundedCornerShape(8.dp))
                .pressScale(backInteraction, pressedScale = 0.94f)
                .clickable(
                    interactionSource = backInteraction,
                    indication = null,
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
                text = "一卡通",
                color = AppColors.PrimaryInk,
                fontSize = 15.sp,
                style = PaycodeNoPadTextStyle,
            )
        }

        Text(
            text = "付款码",
            color = AppColors.Ink,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            style = PaycodeNoPadTextStyle,
            modifier = Modifier.align(Alignment.Center),
        )
    }
}

@Composable
private fun PaymentCodeRingSurface(
    paymentCode: EcardPaymentCode,
    remainingSeconds: Int,
    isRefreshing: Boolean,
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
            .size(PAYCODE_RING_SIZE.dp)
            .clip(CircleShape)
            .pressScale(qrInteraction, pressedScale = 0.97f)
            .clickable(
                enabled = !isRefreshing,
                interactionSource = qrInteraction,
                indication = ripple(color = AppColors.PressRipple),
                onClick = onTapQr,
            ),
        contentAlignment = Alignment.Center,
    ) {
        // 60 秒品牌红环形倒计时进度条
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = 6.dp.toPx()
            val inset = strokePx / 2f
            val arcSize = Size(size.width - strokePx, size.height - strokePx)
            drawArc(
                color = trackColor,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
            drawArc(
                color = progressColor,
                startAngle = -90f,
                sweepAngle = 360f * progress,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
        }

        // 扫码可读性优先：浅/深色模式下码区内部始终纯白静区 + 纯黑码点。
        val qrBg = Palettes.current.barcodeCanvas
        val qrInk = Palettes.current.barcodeInk
        Box(
            modifier = Modifier
                .size(PAYCODE_QR_SIZE.dp)
                .clip(RoundedCornerShape(16.dp))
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

@Composable
private fun PaymentCodeBalanceSummary(summary: EcardSummary) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column {
            Text(
                text = "当前余额",
                color = AppColors.Ink3,
                fontSize = 12.sp,
                style = PaycodeNoPadTextStyle,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "¥${formatEcardYuan(summary.balanceFen)}",
                color = AppColors.Ink,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                style = PaycodeNoPadTextStyle,
            )
        }
        if (!summary.statusText.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(99.dp))
                    .background(AppColors.PrimarySoft)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = summary.statusText.orEmpty(),
                    color = AppColors.PrimaryInk,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    style = PaycodeNoPadTextStyle,
                )
            }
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
