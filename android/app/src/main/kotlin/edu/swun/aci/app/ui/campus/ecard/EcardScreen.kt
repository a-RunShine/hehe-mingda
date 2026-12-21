package edu.swun.aci.app.ui.campus.ecard

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.LineIcons
import edu.swun.aci.app.ui.app.LineSvgIcon
import edu.swun.aci.app.ui.app.Palettes
import edu.swun.aci.app.ui.app.cardShadowLayered
import edu.swun.aci.app.ui.app.hehe.HeheExpression
import edu.swun.aci.app.ui.app.hehe.HeheMascot
import edu.swun.aci.app.ui.app.hehe.HehePullToRefreshBox
import edu.swun.aci.app.ui.app.hehe.pressScale
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion
import edu.swun.aci.campus.ecard.EcardPaymentCodeState
import edu.swun.aci.campus.ecard.EcardSummary
import edu.swun.aci.campus.ecard.EcardTransaction
import edu.swun.aci.campus.ecard.EcardUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private const val ECARD_CARD_ASPECT = 1536f / 969f
private const val REFRESH_ICON_PATH =
    "M20 12a8 8 0 1 1-2.34-5.66M20 4v4.5h-4.5"
private val EcardNoPadTextStyle = TextStyle(
    platformStyle = PlatformTextStyle(includeFontPadding = false),
)

/** 将整型分金额格式化为保留两位小数的元字符串（例如 `1234` → `"12.34"`）。 */
fun formatEcardYuan(fen: Long): String {
    val sign = if (fen < 0L) "-" else ""
    val absolute = abs(fen)
    val yuan = absolute / 100L
    val cents = absolute % 100L
    return "$sign$yuan.${cents.toString().padStart(2, '0')}"
}

/** 格式化最近更新时间（仅 `HH:mm`）。 */
fun formatEcardUpdatedAt(epochMillis: Long): String {
    if (epochMillis <= 0L) return ""
    val formatter = SimpleDateFormat("HH:mm", Locale.CHINA)
    return formatter.format(Date(epochMillis))
}

@Composable
fun EcardScreen(
    state: EcardUiState,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
    paymentCodeState: EcardPaymentCodeState = EcardPaymentCodeState.Idle,
    paymentCodeFlipped: Boolean = false,
    onPaymentCodeFlippedChange: (Boolean) -> Unit = {},
    onRefreshPaymentCode: () -> Unit = {},
    onTickPaymentCode: () -> Unit = {},
    onCheckPaymentCodeResume: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(Unit) {
        if (state is EcardUiState.Idle) {
            onRefresh()
        }
    }

    if (paymentCodeFlipped) {
        EcardPaymentCodeSecurityEffect(
            state = paymentCodeState,
            onRefresh = onRefreshPaymentCode,
            onTick = onTickPaymentCode,
            onCheckResumeRefresh = onCheckPaymentCodeResume,
        )
    }

    val isLoading = state is EcardUiState.Loading

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(AppColors.Page)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        EcardTopBar(
            isLoading = isLoading,
            onBack = onBack,
            onRefresh = onRefresh,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(AppColors.Line),
        )

        HehePullToRefreshBox(
            isRefreshing = isLoading,
            onRefresh = onRefresh,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item(key = "card-face") {
                    EcardFlippableCard(
                        flipped = paymentCodeFlipped,
                        paymentCodeState = paymentCodeState,
                        onFlipToBack = { onPaymentCodeFlippedChange(true) },
                        onFlipToFront = { onPaymentCodeFlippedChange(false) },
                        onRefreshPaymentCode = onRefreshPaymentCode,
                    )
                }

                when (state) {
                    EcardUiState.Idle,
                    EcardUiState.Loading,
                    -> {
                        item(key = "loading") {
                            EcardLoadingCard()
                        }
                    }

                    is EcardUiState.Error -> {
                        item(key = "error") {
                            EcardErrorCard(
                                message = state.message,
                                onRetry = onRefresh,
                            )
                        }
                    }

                    is EcardUiState.Ready -> {
                        item(key = "summary") {
                            EcardBalanceCard(
                                summary = state.summary,
                                flipped = paymentCodeFlipped,
                                onTogglePaymentCode = {
                                    onPaymentCodeFlippedChange(!paymentCodeFlipped)
                                },
                            )
                        }
                        item(key = "tx-header") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp, start = 2.dp, end = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "今日账单",
                                    color = AppColors.Ink,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    style = EcardNoPadTextStyle,
                                )
                                Text(
                                    text = "${state.transactions.size} 笔",
                                    color = AppColors.Ink3,
                                    fontSize = 12.sp,
                                    style = EcardNoPadTextStyle,
                                )
                            }
                        }
                        if (state.transactions.isEmpty()) {
                            item(key = "tx-empty") {
                                EcardEmptyTransactionsCard()
                            }
                        } else {
                            items(
                                items = state.transactions,
                                key = { tx ->
                                    "${tx.consumeTime}|${tx.clientNo}|${tx.consumeAmountFen}|${tx.tradeBranchName}"
                                },
                            ) { tx ->
                                EcardTransactionRow(transaction = tx)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EcardTopBar(
    isLoading: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
) {
    val backInteraction = remember { MutableInteractionSource() }
    val refreshInteraction = remember { MutableInteractionSource() }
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
                text = "首页",
                color = AppColors.PrimaryInk,
                fontSize = 15.sp,
                style = EcardNoPadTextStyle,
            )
        }

        Text(
            text = "一卡通",
            color = AppColors.Ink,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            style = EcardNoPadTextStyle,
            modifier = Modifier.align(Alignment.Center),
        )

        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .pressScale(refreshInteraction, pressedScale = 0.92f)
                .clickable(
                    enabled = !isLoading,
                    interactionSource = refreshInteraction,
                    indication = ripple(color = AppColors.PressRipple),
                    onClick = onRefresh,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = AppColors.PrimaryInk,
                    strokeWidth = 2.dp,
                )
            } else {
                LineSvgIcon(
                    pathData = REFRESH_ICON_PATH,
                    color = AppColors.Ink2,
                    size = 18.dp,
                    strokeWidth = 1.8.dp,
                )
            }
        }
    }
}

/**
 * 原地 3D 翻面 + 平滑拉高展开容器：
 * - 正常动态下使用阻尼弹簧 3D Y 轴旋转（`cameraDistance = 12f * density`），
 *   过 90° 后对背面内容施加 `rotationY = 180f` 补偿，严禁二维码左右镜像。
 * - 系统开启减弱动态时退化为简洁交叉淡入淡出 + 高度展开，不做 3D 旋转。
 */
@Composable
private fun EcardFlippableCard(
    flipped: Boolean,
    paymentCodeState: EcardPaymentCodeState,
    onFlipToBack: () -> Unit,
    onFlipToFront: () -> Unit,
    onRefreshPaymentCode: () -> Unit,
) {
    val reducedMotion = rememberReducedMotion()
    val sizeSpec = if (reducedMotion) {
        snap<androidx.compose.ui.unit.IntSize>()
    } else {
        spring(dampingRatio = 0.85f, stiffness = 320f)
    }

    if (reducedMotion) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(animationSpec = sizeSpec),
        ) {
            Crossfade(
                targetState = flipped,
                animationSpec = tween(durationMillis = 180),
                label = "ecardReducedFlip",
            ) { showBack ->
                if (showBack) {
                    EcardPaymentCodeBackFace(
                        state = paymentCodeState,
                        onRefresh = onRefreshPaymentCode,
                        onFlipBack = onFlipToFront,
                    )
                } else {
                    EcardFaceCard(onOpenPaymentCode = onFlipToBack)
                }
            }
        }
    } else {
        val rotation by animateFloatAsState(
            targetValue = if (flipped) 180f else 0f,
            animationSpec = spring(dampingRatio = 0.78f, stiffness = 300f),
            label = "ecardFlipRotation",
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(animationSpec = sizeSpec)
                .graphicsLayer {
                    rotationY = rotation
                    cameraDistance = 12f * density
                },
        ) {
            if (rotation <= 90f) {
                EcardFaceCard(onOpenPaymentCode = onFlipToBack)
            } else {
                // 关键：翻转过 90° 后补偿 180°，确保二维码与文字完全正向、绝不镜像。
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer { rotationY = 180f },
                ) {
                    EcardPaymentCodeBackFace(
                        state = paymentCodeState,
                        onRefresh = onRefreshPaymentCode,
                        onFlipBack = onFlipToFront,
                    )
                }
            }
        }
    }
}

/**
 * 纯画面卡面（1536 × 969 比例）：不展示芯片、卡号、姓名或角标。
 */
@Composable
private fun EcardFaceCard(onOpenPaymentCode: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    val cardInteraction = remember { MutableInteractionSource() }
    val startColor = AppColors.Primary
    val endColor = AppColors.PrimaryDeep
    val ringColor = AppColors.Card.copy(alpha = 0.22f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(ECARD_CARD_ASPECT)
            .cardShadowLayered(14.dp)
            .clip(shape)
            .pressScale(cardInteraction, pressedScale = 0.98f)
            .clickable(
                interactionSource = cardInteraction,
                indication = ripple(color = AppColors.Card.copy(alpha = 0.2f)),
                onClick = onOpenPaymentCode,
            )
            .background(
                Brush.linearGradient(
                    colors = listOf(startColor, endColor),
                ),
            ),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawCircle(
                color = ringColor,
                radius = h * 0.72f,
                center = Offset(w * 0.9f, h * 0.14f),
                style = Stroke(width = h * 0.16f),
            )
            drawCircle(
                color = ringColor.copy(alpha = 0.14f),
                radius = h * 0.48f,
                center = Offset(w * 0.12f, h * 1.02f),
            )
            drawCircle(
                color = ringColor.copy(alpha = 0.1f),
                radius = h * 0.24f,
                center = Offset(w * 0.62f, h * 0.78f),
                style = Stroke(width = h * 0.04f),
            )
        }
        Text(
            text = "轻点卡面展示付款码",
            color = Palettes.current.status.onPrimary.copy(alpha = 0.84f),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            style = EcardNoPadTextStyle,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        )
    }
}

@Composable
private fun EcardBalanceCard(
    summary: EcardSummary,
    flipped: Boolean,
    onTogglePaymentCode: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    val updatedAt = formatEcardUpdatedAt(summary.fetchedAtMillis)
    val paycodeInteraction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .cardShadowLayered(10.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "账户余额",
                    color = AppColors.Ink3,
                    fontSize = 13.sp,
                    style = EcardNoPadTextStyle,
                )
                if (!summary.statusText.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(AppColors.PrimarySoft)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = summary.statusText.orEmpty(),
                            color = AppColors.PrimaryInk,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            style = EcardNoPadTextStyle,
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(99.dp))
                    .background(if (flipped) AppColors.PrimarySoft else AppColors.Primary)
                    .pressScale(paycodeInteraction, pressedScale = 0.95f)
                    .clickable(
                        interactionSource = paycodeInteraction,
                        indication = ripple(
                            color = if (flipped) {
                                AppColors.PressRipple
                            } else {
                                Palettes.current.status.onPrimary.copy(alpha = 0.25f)
                            },
                        ),
                        onClick = onTogglePaymentCode,
                    )
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Text(
                    text = if (flipped) "翻回卡面" else "付款码",
                    color = if (flipped) AppColors.PrimaryInk else Palettes.current.status.onPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = EcardNoPadTextStyle,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = "¥",
                color = AppColors.Ink,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                style = EcardNoPadTextStyle,
                modifier = Modifier.padding(bottom = 3.dp, end = 4.dp),
            )
            Text(
                text = formatEcardYuan(summary.balanceFen),
                color = AppColors.Ink,
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                style = EcardNoPadTextStyle,
            )
        }
        if (updatedAt.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "更新于 $updatedAt",
                color = AppColors.Ink4,
                fontSize = 11.5.sp,
                style = EcardNoPadTextStyle,
            )
        }
    }
}

@Composable
private fun EcardTransactionRow(transaction: EcardTransaction) {
    val shape = RoundedCornerShape(16.dp)
    val title = transaction.tradeBranchName.ifBlank {
        transaction.area.ifBlank { "校园消费" }
    }
    val typeLabel = transaction.operateTypeName.ifBlank { "消费" }
    val amountText = formatEcardYuan(transaction.consumeAmountFen)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
        ) {
            Text(
                text = title,
                color = AppColors.Ink,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = EcardNoPadTextStyle,
            )
            Spacer(Modifier.height(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = typeLabel,
                    color = AppColors.Ink3,
                    fontSize = 12.sp,
                    style = EcardNoPadTextStyle,
                )
                if (transaction.consumeTime.isNotBlank()) {
                    Text(
                        text = transaction.consumeTime,
                        color = AppColors.Ink4,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = EcardNoPadTextStyle,
                    )
                }
            }
        }
        Text(
            text = "¥$amountText",
            color = AppColors.Ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            style = EcardNoPadTextStyle,
        )
    }
}

@Composable
private fun EcardLoadingCard() {
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(horizontal = 18.dp, vertical = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(18.dp),
            color = AppColors.PrimaryInk,
            strokeWidth = 2.dp,
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = "正在查询一卡通余额与今日账单…",
            color = AppColors.Ink3,
            fontSize = 13.5.sp,
            style = EcardNoPadTextStyle,
        )
    }
}

@Composable
private fun EcardErrorCard(
    message: String,
    onRetry: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    val retryInteraction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(horizontal = 18.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        HeheMascot(
            expression = HeheExpression.RAISED_BROW,
            modifier = Modifier.size(48.dp),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = message.ifBlank { "暂未获取到一卡通数据" },
            color = AppColors.Ink2,
            fontSize = 13.5.sp,
            style = EcardNoPadTextStyle,
        )
        Spacer(Modifier.height(14.dp))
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
                .padding(horizontal = 20.dp, vertical = 9.dp),
        ) {
            Text(
                text = "重试",
                color = AppColors.PrimaryInk,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                style = EcardNoPadTextStyle,
            )
        }
    }
}

@Composable
private fun EcardEmptyTransactionsCard() {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(horizontal = 16.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        HeheMascot(
            expression = HeheExpression.SHY_CLOSED,
            modifier = Modifier.size(44.dp),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "今日暂无消费记录",
            color = AppColors.Ink3,
            fontSize = 13.sp,
            style = EcardNoPadTextStyle,
        )
    }
}
