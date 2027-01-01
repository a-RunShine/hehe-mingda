package edu.swun.aci.app.ui.campus.ecard

import edu.swun.aci.app.ui.app.motion.reflowPlacementSpec
import edu.swun.aci.app.ui.app.motion.ReflowSlot
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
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
import edu.swun.aci.app.ui.app.SecondaryTopBar
import edu.swun.aci.app.ui.app.cardShadowLayered
import edu.swun.aci.app.ui.app.hehe.HeheExpression
import edu.swun.aci.app.ui.app.hehe.HeheMascot
import edu.swun.aci.app.ui.app.hehe.HehePullToRefreshBox
import edu.swun.aci.app.ui.app.hehe.pressScale
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion
import edu.swun.aci.campus.ecard.EcardBillReadout
import edu.swun.aci.campus.ecard.EcardCardFaceSelection
import edu.swun.aci.campus.ecard.EcardFacePreset
import edu.swun.aci.campus.ecard.EcardPaymentCodeState
import edu.swun.aci.campus.ecard.EcardSummary
import edu.swun.aci.campus.ecard.EcardTransaction
import edu.swun.aci.campus.ecard.EcardUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private const val ECARD_CARD_ASPECT = 1536f / 969f
private const val ECARD_PREFS_NAME = "ecard_prefs"
private const val ECARD_FLIP_HINT_SEEN_KEY = "ecard_flip_hint_seen"
private const val REFRESH_ICON_PATH =
    "M20 12a8 8 0 1 1-2.34-5.66M20 4v4.5h-4.5"
private const val CARD_FACE_ICON_PATH =
    "M4 7a2 2 0 0 1 2-2h12a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V7zM4 11h16M8 15h3"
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
    selectedFace: EcardCardFaceSelection = EcardCardFaceSelection.DEFAULT,
    customFaceBitmap: Bitmap? = null,
    onOpenFacePicker: () -> Unit = {},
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

    val context = LocalContext.current
    val prefs = remember(context) {
        context.getSharedPreferences(ECARD_PREFS_NAME, Context.MODE_PRIVATE)
    }
    var flipHintSeen by remember(prefs) {
        mutableStateOf(prefs.getBoolean(ECARD_FLIP_HINT_SEEN_KEY, false))
    }

    val flipToBack: () -> Unit = {
        if (!flipHintSeen) {
            flipHintSeen = true
            prefs.edit().putBoolean(ECARD_FLIP_HINT_SEEN_KEY, true).apply()
        }
        onPaymentCodeFlippedChange(true)
    }
    val flipToFront: () -> Unit = {
        onPaymentCodeFlippedChange(false)
    }

    val isLoading = state is EcardUiState.Loading
    val reducedMotion = rememberReducedMotion()
    val logicalBack = rememberUpdatedState(paymentCodeFlipped)
    val angleTarget = if (paymentCodeFlipped) 180f else 0f
    val rotation = if (reducedMotion) rememberUpdatedState(angleTarget) else animateFloatAsState(
        targetValue = angleTarget,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 300f),
        label = "ecardScreenFlipRotation",
    )
    val showingBack by remember(rotation) { derivedStateOf { rotation.value > 90f } }
    val balanceFen = (state as? EcardUiState.Ready)?.summary?.balanceFen

    // Never let a frame carrying a payment code outlive protection. Logical closing
    // immediately retires the sensitive content and session; the retiring surface is
    // only a decorative silhouette. Hold protection until a clean frame has followed.
    val needsProtection = paymentCodeFlipped || showingBack
    var protectionHeld by remember { mutableStateOf(needsProtection) }
    SideEffect { if (needsProtection) protectionHeld = true }
    LaunchedEffect(needsProtection) {
        if (!needsProtection && protectionHeld) {
            withFrameNanos { }
            protectionHeld = false
        }
    }
    if (needsProtection || protectionHeld) EcardPaymentCodeWindowProtection()
    if (paymentCodeFlipped) {
        EcardPaymentCodeSessionEffect(
            state = paymentCodeState,
            onRefresh = { if (logicalBack.value) onRefreshPaymentCode() },
            onTick = { if (logicalBack.value) onTickPaymentCode() },
            onCheckResumeRefresh = { if (logicalBack.value) onCheckPaymentCodeResume() },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(AppColors.Page)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        val faceInteraction = remember { MutableInteractionSource() }
        val refreshInteraction = remember { MutableInteractionSource() }
        SecondaryTopBar(
            title = if (paymentCodeFlipped) "付款码" else "一卡通",
            backLabel = if (paymentCodeFlipped) "一卡通" else "首页",
            onBack = {
                if (paymentCodeFlipped) {
                    flipToFront()
                } else {
                    onBack()
                }
            },
            titleHorizontalPadding = 100.dp,
            trailing = if (!paymentCodeFlipped) {
                {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .pressScale(faceInteraction, pressedScale = 0.92f)
                                .clickable(
                                    interactionSource = faceInteraction,
                                    indication = ripple(color = AppColors.PressRipple),
                                    role = Role.Button,
                                    onClick = onOpenFacePicker,
                                )
                                .semantics { contentDescription = "更换一卡通卡面" },
                            contentAlignment = Alignment.Center,
                        ) {
                            LineSvgIcon(
                                pathData = CARD_FACE_ICON_PATH,
                                color = AppColors.Ink2,
                                size = 18.dp,
                                strokeWidth = 1.7.dp,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .pressScale(refreshInteraction, pressedScale = 0.92f)
                                .clickable(
                                    enabled = !isLoading,
                                    interactionSource = refreshInteraction,
                                    indication = ripple(color = AppColors.PressRipple),
                                    role = Role.Button,
                                    onClick = onRefresh,
                                )
                                .semantics { contentDescription = "刷新一卡通" },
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
            } else {
                null
            },
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .graphicsLayer {
                    rotationY = if (reducedMotion) 0f else rotation.value
                    cameraDistance = 12f * density
                },
        ) {
            if (!showingBack) {
                // Keep the opening front face visible until edge-on, but retire its
                // targets as soon as the logical payment route owns the interaction.
                Box(
                    Modifier
                        .fillMaxSize()
                        .then(if (paymentCodeFlipped) Modifier.clearAndSetSemantics {} else Modifier),
                ) {
                    EcardFrontBody(
                        state = state,
                        isLoading = isLoading,
                        showFlipHint = !flipHintSeen,
                        selectedFace = selectedFace,
                        customFaceBitmap = customFaceBitmap,
                        onRefresh = { if (!logicalBack.value) onRefresh() },
                        onFlipToBack = { if (!logicalBack.value) flipToBack() },
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (paymentCodeFlipped) {
                        Box(Modifier.fillMaxSize().pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) awaitPointerEvent().changes.forEach { it.consume() }
                            }
                        })
                    }
                }
            } else {
                // Keep both faces legible: the inner 180° cancels the back-face mirror.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { rotationY = if (reducedMotion) 0f else 180f },
                ) {
                    if (paymentCodeFlipped) {
                        EcardPaymentCodeBackFace(
                            state = paymentCodeState,
                            balanceFen = balanceFen,
                            onRefresh = { if (logicalBack.value) onRefreshPaymentCode() },
                            onFlipBack = { if (logicalBack.value) flipToFront() },
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        EcardRetiringBackFace()
                    }
                }
            }
        }
    }
}

/** A visual-only back face: no code, balance, screen-reader nodes, or controls survive closing. */
@Composable
private fun EcardRetiringBackFace() {
    val shape = RoundedCornerShape(22.dp)
    Box(
        Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .cardShadowLayered(14.dp)
                .clip(shape)
                .background(AppColors.Card)
                .border(1.dp, AppColors.CardLine, shape)
                .padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(37.dp))
            Box(
                Modifier
                    .size(244.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(AppColors.Page),
            )
            Spacer(Modifier.height(64.dp))
        }
    }
}

@Composable
private fun EcardFrontBody(
    state: EcardUiState,
    isLoading: Boolean,
    showFlipHint: Boolean,
    selectedFace: EcardCardFaceSelection,
    customFaceBitmap: Bitmap?,
    onRefresh: () -> Unit,
    onFlipToBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    HehePullToRefreshBox(
        isRefreshing = isLoading,
        onRefresh = onRefresh,
        modifier = modifier,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("ecard-facts-list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "card-face") {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    EcardFaceCard(
                        selectedFace = selectedFace,
                        customFaceBitmap = customFaceBitmap,
                        onOpenPaymentCode = onFlipToBack,
                    )
                    ReflowSlot(visible = showFlipHint) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(Modifier.height(10.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(99.dp))
                                .background(AppColors.PrimarySoft)
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "点击卡面以翻转",
                                color = AppColors.PrimaryInk,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                style = EcardNoPadTextStyle,
                            )
                        }
                        }
                    }
                }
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
                    val bill = state.bill
                    item(key = "summary") {
                        EcardBalanceCard(summary = state.summary)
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
                                text = EcardBillPresentation.countLabel(bill),
                                color = AppColors.Ink3,
                                fontSize = 12.sp,
                                style = EcardNoPadTextStyle,
                            )
                        }
                    }
                    when (bill) {
                        is EcardBillReadout.Unavailable -> {
                            item(key = "tx-unavailable") {
                                EcardErrorCard(
                                    message = EcardBillPresentation.errorMessage(bill.reason),
                                    onRetry = onRefresh,
                                )
                            }
                        }
                        is EcardBillReadout.Loaded -> {
                            if (bill.transactions.isEmpty()) {
                                item(key = "tx-empty") { EcardEmptyTransactionsCard() }
                            } else {
                                val rowKeys = EcardBillPresentation.rowKeys(bill.transactions)
                                itemsIndexed(
                                    items = bill.transactions,
                                    key = { index, _ -> rowKeys[index] },
                                ) { _, tx ->
                                    EcardTransactionRow(transaction = tx, modifier = Modifier.animateItem(
                                        fadeInSpec = null, placementSpec = reflowPlacementSpec(), fadeOutSpec = null,
                                    ))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 纯画面卡面（1536 × 969 比例）：不展示芯片、卡号、姓名或角标。
 */
@Composable
private fun EcardFaceCard(
    selectedFace: EcardCardFaceSelection,
    customFaceBitmap: Bitmap?,
    onOpenPaymentCode: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val cardInteraction = remember { MutableInteractionSource() }
    EcardFaceArtwork(
        selection = selectedFace,
        customBitmap = customFaceBitmap,
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(ECARD_CARD_ASPECT)
            .cardShadowLayered(14.dp)
            .clip(shape)
            .pressScale(cardInteraction, pressedScale = 0.98f)
            .clickable(
                interactionSource = cardInteraction,
                indication = ripple(color = AppColors.Card.copy(alpha = 0.2f)),
                role = Role.Button,
                onClick = onOpenPaymentCode,
            )
            .semantics { contentDescription = "打开付款码" },
    )
}

/**
 * 复用的一卡通卡面渲染组件：支持 5 款精选预设与本机自定义图片。
 */
@Composable
internal fun EcardFaceArtwork(
    selection: EcardCardFaceSelection,
    customBitmap: Bitmap?,
    modifier: Modifier = Modifier,
) {
    if (selection is EcardCardFaceSelection.Custom && customBitmap != null) {
        Image(
            bitmap = customBitmap.asImageBitmap(),
            contentDescription = "一卡通卡面",
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
        return
    }

    val preset = (selection as? EcardCardFaceSelection.Preset)?.preset ?: EcardFacePreset.CLASSIC_RED
    val (startColor, endColor) = when (preset) {
        EcardFacePreset.CLASSIC_RED -> AppColors.Primary to AppColors.PrimaryDeep
        EcardFacePreset.AMBER_GOLD -> AppColors.EcardAmberStart to AppColors.EcardAmberEnd
        EcardFacePreset.CELADON_GREEN -> AppColors.EcardCeladonStart to AppColors.EcardCeladonEnd
        EcardFacePreset.DUSK_BLUE -> AppColors.EcardDuskStart to AppColors.EcardDuskEnd
        EcardFacePreset.INK_MINIMAL -> AppColors.EcardInkStart to AppColors.EcardInkEnd
    }
    val accent = AppColors.BarcodeCanvas

    Box(
        modifier = modifier.background(
            Brush.linearGradient(colors = listOf(startColor, endColor)),
        ),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            when (preset) {
                EcardFacePreset.CLASSIC_RED -> {
                    val ringColor = accent.copy(alpha = 0.22f)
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
                EcardFacePreset.AMBER_GOLD -> {
                    drawCircle(
                        color = accent.copy(alpha = 0.18f),
                        radius = h * 0.62f,
                        center = Offset(w * 0.86f, h * 0.22f),
                    )
                    drawRoundRect(
                        color = accent.copy(alpha = 0.12f),
                        topLeft = Offset(w * 0.08f, h * 0.68f),
                        size = Size(w * 0.56f, h * 0.08f),
                        cornerRadius = CornerRadius(h * 0.04f, h * 0.04f),
                    )
                    drawRoundRect(
                        color = accent.copy(alpha = 0.09f),
                        topLeft = Offset(w * 0.08f, h * 0.82f),
                        size = Size(w * 0.34f, h * 0.06f),
                        cornerRadius = CornerRadius(h * 0.03f, h * 0.03f),
                    )
                }
                EcardFacePreset.CELADON_GREEN -> {
                    drawCircle(
                        color = accent.copy(alpha = 0.16f),
                        radius = h * 0.95f,
                        center = Offset(w * 0.18f, h * 1.25f),
                        style = Stroke(width = h * 0.12f),
                    )
                    drawCircle(
                        color = accent.copy(alpha = 0.12f),
                        radius = h * 0.58f,
                        center = Offset(w * 0.92f, h * 0.88f),
                        style = Stroke(width = h * 0.08f),
                    )
                    drawCircle(
                        color = accent.copy(alpha = 0.16f),
                        radius = h * 0.09f,
                        center = Offset(w * 0.78f, h * 0.26f),
                    )
                }
                EcardFacePreset.DUSK_BLUE -> {
                    drawCircle(
                        color = accent.copy(alpha = 0.12f),
                        radius = h * 0.82f,
                        center = Offset(w * 0.88f, h * 0.1f),
                        style = Stroke(width = h * 0.025f),
                    )
                    drawCircle(
                        color = accent.copy(alpha = 0.16f),
                        radius = h * 0.56f,
                        center = Offset(w * 0.88f, h * 0.1f),
                        style = Stroke(width = h * 0.02f),
                    )
                    drawCircle(
                        color = accent.copy(alpha = 0.18f),
                        radius = h * 0.04f,
                        center = Offset(w * 0.22f, h * 0.28f),
                    )
                    drawCircle(
                        color = accent.copy(alpha = 0.12f),
                        radius = h * 0.025f,
                        center = Offset(w * 0.34f, h * 0.72f),
                    )
                }
                EcardFacePreset.INK_MINIMAL -> {
                    drawRoundRect(
                        color = accent.copy(alpha = 0.1f),
                        topLeft = Offset(w * 0.1f, h * 0.16f),
                        size = Size(w * 0.8f, h * 0.68f),
                        cornerRadius = CornerRadius(h * 0.08f, h * 0.08f),
                        style = Stroke(width = h * 0.015f),
                    )
                    drawLine(
                        color = accent.copy(alpha = 0.08f),
                        start = Offset(w * 0.1f, h * 0.62f),
                        end = Offset(w * 0.9f, h * 0.62f),
                        strokeWidth = h * 0.012f,
                    )
                    drawCircle(
                        color = accent.copy(alpha = 0.16f),
                        radius = h * 0.07f,
                        center = Offset(w * 0.8f, h * 0.34f),
                    )
                }
            }
        }
    }
}

@Composable
private fun EcardBalanceCard(summary: EcardSummary) {
    val shape = RoundedCornerShape(18.dp)
    val updatedAt = formatEcardUpdatedAt(summary.fetchedAtMillis)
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
private fun EcardTransactionRow(transaction: EcardTransaction, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(16.dp)
    val title = transaction.tradeBranchName.ifBlank {
        transaction.area.ifBlank { "校园消费" }
    }
    val typeLabel = transaction.operateTypeName.ifBlank { "消费" }
    val amountText = formatEcardYuan(transaction.consumeAmountFen)
    Row(
        modifier = modifier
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
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(AppColors.PrimarySoft)
                .pressScale(retryInteraction, pressedScale = 0.96f)
                .clickable(
                    interactionSource = retryInteraction,
                    indication = ripple(color = AppColors.PressRipple),
                    role = Role.Button,
                    onClick = onRetry,
                )
                .padding(horizontal = 20.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center,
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
