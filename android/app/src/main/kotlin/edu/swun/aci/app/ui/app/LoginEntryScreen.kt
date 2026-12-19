package edu.swun.aci.app.ui.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.AppIdentity
import edu.swun.aci.app.R
import edu.swun.aci.app.ui.app.hehe.HeheExpression
import edu.swun.aci.app.ui.app.hehe.HeheMascot
import edu.swun.aci.app.ui.app.hehe.HeheMascotMapper
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion
import edu.swun.aci.signer.LoginFailureKind
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * 冷启动把图标交到登录页时的相位：
 *  · [Hidden]   盖层还在、图标正在飞来：标题、表单、图标都不画出来，Logo 的位置照常上报；
 *  · [Revealed] 图标刚落到实测矩形上：图标立刻是实的，标题和表单再淡入，避免闪两次；
 *  · [Normal]   平常进入（退出登录、跳过冷启动）：整页按原样入场。
 */
enum class LoginReveal { Hidden, Revealed, Normal }

/**
 * 独立登录页：图标、标题、账号密码、一枚登录键。
 *
 * 平时不放官方页面入口。只有人机校验拦住时，报错下面才出现那一颗按钮。
 * 底边距用 navigationBarsPadding，键盘用 imePadding，避免被系统条或输入法盖住。
 */
@Composable
fun LoginEntryScreen(
    initialUsername: String,
    errorMessage: String?,
    submitting: Boolean,
    onSubmit: (username: String, password: String) -> Unit,
    onOpenJwc: () -> Unit = {},
    failureKind: LoginFailureKind? = null,
    failureTitle: String? = null,
    failureHint: String? = null,
    busyLabel: String? = null,
    onBack: (() -> Unit)? = null,
    reveal: LoginReveal = LoginReveal.Normal,
    onLogoBounds: (Rect) -> Unit = {},
) {
    var username by remember { mutableStateOf(initialUsername) }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    var accountInvalidState by remember { mutableStateOf(false) }
    var passwordInvalidState by remember { mutableStateOf(false) }
    var accountFocused by remember { mutableStateOf(false) }
    var passwordFocused by remember { mutableStateOf(false) }
    val reducedMotion = rememberReducedMotion()
    val mascotExpression = HeheMascotMapper.forLogin(
        accountFocused = accountFocused,
        passwordFocused = passwordFocused,
        passwordVisible = showPassword,
    )

    val accountFocus = remember { FocusRequester() }
    val passwordFocus = remember { FocusRequester() }

    val credentialMismatch = LoginEntryPresentation.marksCredentialFields(failureKind)
    val accountInvalid = accountInvalidState || (localError == null && credentialMismatch)
    val passwordInvalid = passwordInvalidState || (localError == null && credentialMismatch)
    val shownError = (localError ?: errorMessage)?.let(LoginEntryPresentation::scrub)
    val shownTitle = if (localError == null) failureTitle?.let(LoginEntryPresentation::scrub) else null
    val shownHint = if (localError == null) failureHint?.let(LoginEntryPresentation::scrub) else null
    val showOfficial = localError == null && LoginEntryPresentation.showsOfficialVerification(failureKind)
    val chromeOn = reveal != LoginReveal.Hidden

    LaunchedEffect(initialUsername) {
        if (initialUsername.isNotBlank() && username.isBlank()) username = initialUsername
    }

    fun clearErrors() {
        localError = null
        accountInvalidState = false
        passwordInvalidState = false
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SwunColors.Page)
            .drawBehind {
                val w = size.width
                val h = size.height
                fun paintGlow(cx: Float, cy: Float, peak: Float, reach: Float) {
                    val r = reach * maxOf(
                        hypot(cx, cy),
                        hypot(w - cx, cy),
                        hypot(cx, h - cy),
                        hypot(w - cx, h - cy),
                    )
                    drawRect(
                        Brush.radialGradient(
                            colors = listOf(
                                SwunColors.Accent.copy(alpha = peak),
                                SwunColors.Accent.copy(alpha = 0f),
                            ),
                            center = Offset(cx, cy),
                            radius = r,
                        ),
                    )
                }
                paintGlow(w * 0.22f, h * 0.04f, peak = 0.07f, reach = 0.34f)
                paintGlow(w * 0.92f, h * 0.96f, peak = 0.04f, reach = 0.30f)
            },
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(start = 26.dp, end = 26.dp, top = 12.dp, bottom = 16.dp),
        ) {
            val topOffset = loginEntryTopOffset(maxHeight)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
            Spacer(Modifier.height(topOffset))
            AppMark(
                reveal = reveal,
                expression = mascotExpression,
                reducedMotion = reducedMotion,
                onBounds = onLogoBounds,
            )
            Spacer(Modifier.height(22.dp))
            Text(
                "欢迎回来",
                color = SwunColors.Ink,
                fontSize = 32.sp,
                lineHeight = 38.4.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.8).sp,
                modifier = rise(50, chromeOn),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "登录后同步你的课表",
                color = SwunColors.Sub,
                fontSize = 15.sp,
                lineHeight = 24.sp,
                modifier = rise(90, chromeOn),
            )
            Spacer(Modifier.height(38.dp))

            Column(Modifier.fillMaxWidth().then(rise(130, chromeOn))) {
                LoginField(
                    value = username,
                    onValueChange = { username = it; clearErrors() },
                    placeholder = "账号",
                    icon = FieldIcon.Account,
                    invalid = accountInvalid,
                    enabled = !submitting,
                    keyboardType = KeyboardType.Text,
                    modifier = Modifier.focusRequester(accountFocus),
                    onFocusChanged = { accountFocused = it },
                )
                Spacer(Modifier.height(12.dp))
                LoginField(
                    value = password,
                    onValueChange = { password = it; clearErrors() },
                    placeholder = "密码",
                    icon = FieldIcon.Password,
                    invalid = passwordInvalid,
                    enabled = !submitting,
                    keyboardType = KeyboardType.Password,
                    isPassword = true,
                    passwordVisible = showPassword,
                    onTogglePassword = { showPassword = !showPassword },
                    modifier = Modifier.focusRequester(passwordFocus),
                    onFocusChanged = { passwordFocused = it },
                )

                Spacer(Modifier.height(24.dp))
                LoginButton(
                    label = if (submitting) {
                        busyLabel ?: LoginEntryPresentation.PHASE_AUTHENTICATING
                    } else {
                        "登录"
                    },
                    loading = submitting,
                    onClick = {
                        val noAccount = username.trim().isEmpty()
                        val noPassword = password.isEmpty()
                        if (noAccount || noPassword) {
                            accountInvalidState = noAccount
                            passwordInvalidState = noPassword
                            localError = when {
                                noAccount && noPassword -> "请输入账号和密码"
                                noAccount -> "请输入账号"
                                else -> "请输入密码"
                            }
                            if (noAccount) runCatching { accountFocus.requestFocus() }
                            else runCatching { passwordFocus.requestFocus() }
                            return@LoginButton
                        }
                        clearErrors()
                        onSubmit(username.trim(), password)
                    },
                )
                if (shownError != null) {
                    val tone = if (localError != null || credentialMismatch) SwunColors.Error else SwunColors.BackInk
                    if (!shownTitle.isNullOrBlank() && !credentialMismatch && localError == null) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            shownTitle,
                            color = tone,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        )
                    }
                    Text(
                        shownError,
                        color = tone,
                        fontSize = 13.sp,
                        lineHeight = 19.5.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp, end = 4.dp, top = 8.dp),
                    )
                    if (!shownHint.isNullOrBlank()) {
                        Text(
                            shownHint,
                            color = SwunColors.Sub,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 4.dp, end = 4.dp, top = 4.dp),
                        )
                    }
                }
                if (showOfficial) {
                    Spacer(Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .border(1.dp, SwunColors.Line, RoundedCornerShape(12.dp))
                            .clickable(enabled = !submitting, onClick = onOpenJwc),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            LoginEntryPresentation.OFFICIAL_ACTION,
                            color = SwunColors.Ink,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
            Spacer(Modifier.height(32.dp))
            }
        }

        if (onBack != null) {
            Text(
                "返回",
                color = SwunColors.BackInk,
                fontSize = 15.sp,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(start = 16.dp, top = 12.dp)
                    .clickable(enabled = !submitting, onClick = onBack),
            )
        }
    }
}

internal const val ShadowBitmapW = 664f
internal const val ShadowBitmapH = 712f
internal const val ShadowMargin = 164f
internal const val ShadowOffsetY = 48f
internal const val ShadowDesignScale = 4f

/**
 * 空表单在可用高度里居中的上边距。
 *
 * 只看 [maxHeight]。报错和官方验证按钮长在登录按钮下面，不进入这次计算，
 * 空闲、密码错误、人机校验和接口异常四页的图标、标题和输入框因此停在同一高度。
 * 高度按空表单的固定件算：图标 84、两行标题、两个输入框和登录按钮，以及它们之间的间距。
 */
internal fun loginEntryTopOffset(maxHeight: Dp): Dp {
    val idleForm = 84.dp + 22.dp + 38.4.dp + 10.dp + 24.dp + 38.dp +
        58.dp + 12.dp + 58.dp + 24.dp + 54.dp
    val spare = maxHeight - idleForm
    return if (spare > 0.dp) spare / 2 else 0.dp
}

/** 登录页图标卡边长。冷启动那张是 106dp，落影按这个比例放大。 */
internal const val ShadowDesignDp = 84f

@Composable
private fun AppMark(
    reveal: LoginReveal,
    expression: HeheExpression,
    reducedMotion: Boolean,
    onBounds: (Rect) -> Unit,
) {
    val progress = rememberRiseProgress(0, enabled = reveal == LoginReveal.Normal)
    val shown = when (reveal) {
        LoginReveal.Hidden -> 0f
        LoginReveal.Revealed -> 1f
        LoginReveal.Normal -> progress.value
    }
    val shadow = rememberShadowBitmap()
    Box(
        Modifier
            .size(84.dp)
            .onGloballyPositioned { onBounds(it.boundsInRoot()) }
            .graphicsLayer { translationY = (1f - shown) * 12.dp.toPx() },
    ) {
        Canvas(Modifier.matchParentSize()) {
            val w = ShadowBitmapW / ShadowDesignScale * density
            val h = ShadowBitmapH / ShadowDesignScale * density
            val left = -ShadowMargin / ShadowDesignScale * density
            val top = -(ShadowMargin - ShadowOffsetY) / ShadowDesignScale * density
            drawImage(
                shadow,
                dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                dstSize = IntSize(w.roundToInt(), h.roundToInt()),
                alpha = shown,
            )
        }
        HeheMascot(
            expression = expression,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = shown }
                .clip(RoundedCornerShape(22.dp)),
            reducedMotion = reducedMotion,
            bgColor = SwunColors.MascotBg,
            glyphColor = SwunColors.MascotGlyph,
            contentDescription = AppIdentity.DISPLAY_NAME,
        )
    }
}

@Composable
internal fun rememberShadowBitmap(): ImageBitmap = ImageBitmap.imageResource(id = R.drawable.swun_icon_shadow)

@Composable
private fun rise(delayMs: Long, enabled: Boolean = true): Modifier {
    val progress = rememberRiseProgress(delayMs, enabled)
    return Modifier.graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * 12.dp.toPx()
    }
}

@Composable
private fun rememberRiseProgress(
    delayMs: Long,
    enabled: Boolean = true,
): Animatable<Float, AnimationVector1D> {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(enabled) {
        if (!enabled) return@LaunchedEffect
        delay(delayMs)
        progress.animateTo(
            1f,
            animationSpec = tween(
                durationMillis = 600,
                easing = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f),
            ),
        )
    }
    return progress
}

private enum class FieldIcon { Account, Password }

@Composable
private fun LoginField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    icon: FieldIcon,
    invalid: Boolean,
    enabled: Boolean,
    keyboardType: KeyboardType,
    modifier: Modifier = Modifier,
    isPassword: Boolean = false,
    passwordVisible: Boolean = false,
    onTogglePassword: () -> Unit = {},
    onFocusChanged: (Boolean) -> Unit = {},
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    LaunchedEffect(focused) { onFocusChanged(focused) }
    val shape = RoundedCornerShape(16.dp)
    val borderColor = when {
        invalid -> SwunColors.Error
        focused -> SwunColors.Accent
        else -> SwunColors.Line
    }
    val background = when {
        invalid -> SwunColors.ErrorBg
        focused -> SwunColors.FieldFocusBg
        else -> SwunColors.FieldBg
    }
    val glyphColor = when {
        invalid -> SwunColors.Error
        focused -> SwunColors.Accent
        else -> SwunColors.FieldGlyph
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(58.dp)
            .drawBehind {
                if (focused && !invalid) {
                    val ring = 4.dp.toPx()
                    drawRoundRect(
                        color = SwunColors.Accent.copy(alpha = 0.09f),
                        topLeft = Offset(-ring, -ring),
                        size = Size(size.width + ring * 2, size.height + ring * 2),
                        cornerRadius = CornerRadius(16.dp.toPx() + ring),
                    )
                }
            }
            .clip(shape)
            .background(background)
            .border(1.dp, borderColor, shape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 18.dp, end = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FieldGlyph(icon = icon, color = glyphColor)
            Spacer(Modifier.size(13.dp))
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                singleLine = true,
                textStyle = TextStyle(color = SwunColors.Ink, fontSize = 16.sp, lineHeight = 22.sp),
                cursorBrush = SolidColor(SwunColors.Accent),
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                visualTransformation = if (isPassword && !passwordVisible) {
                    PasswordVisualTransformation()
                } else {
                    VisualTransformation.None
                },
                interactionSource = interaction,
                decorationBox = { inner ->
                    Box {
                        if (value.isEmpty()) {
                            Text(
                                placeholder,
                                color = SwunColors.Placeholder,
                                fontSize = 16.sp,
                                lineHeight = 22.sp,
                            )
                        }
                        inner()
                    }
                },
                modifier = modifier.weight(1f),
            )
            if (isPassword) {
                val eyeInteraction = remember { MutableInteractionSource() }
                val eyePressed by eyeInteraction.collectIsPressedAsState()
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (eyePressed) SwunColors.EyePressedBg else Color.Transparent)
                        .clickable(
                            interactionSource = eyeInteraction,
                            indication = null,
                            onClick = onTogglePassword,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    EyeGlyph(
                        visible = passwordVisible,
                        color = if (eyePressed) SwunColors.Ink else SwunColors.FieldGlyph,
                    )
                }
            }
        }
    }
}

@Composable
private fun FieldGlyph(icon: FieldIcon, color: Color) {
    Canvas(Modifier.size(21.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (icon) {
            FieldIcon.Account -> {
                drawCircle(color, radius = w * 0.148f, center = Offset(w * 0.5f, h * 0.333f), style = stroke)
                val p = Path().apply {
                    moveTo(w * 0.208f, h * 0.833f)
                    cubicTo(w * 0.233f, h * 0.667f, w * 0.341f, h * 0.583f, w * 0.5f, h * 0.583f)
                    cubicTo(w * 0.659f, h * 0.583f, w * 0.767f, h * 0.667f, w * 0.792f, h * 0.833f)
                }
                drawPath(p, color, style = stroke)
            }
            FieldIcon.Password -> {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.208f, h * 0.417f),
                    size = Size(w * 0.583f, h * 0.417f),
                    cornerRadius = CornerRadius(w * 0.125f),
                    style = stroke,
                )
                val p = Path().apply {
                    moveTo(w * 0.354f, h * 0.417f)
                    lineTo(w * 0.354f, h * 0.3125f)
                    cubicTo(w * 0.354f, h * 0.146f, w * 0.646f, h * 0.146f, w * 0.646f, h * 0.3125f)
                    lineTo(w * 0.646f, h * 0.417f)
                }
                drawPath(p, color, style = stroke)
            }
        }
    }
}

@Composable
private fun EyeGlyph(visible: Boolean, color: Color) {
    Canvas(Modifier.size(20.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        if (visible) {
            val p = Path().apply {
                moveTo(w * 0.104f, h * 0.5f)
                cubicTo(w * 0.246f, h * 0.25f, w * 0.754f, h * 0.25f, w * 0.896f, h * 0.5f)
                cubicTo(w * 0.754f, h * 0.75f, w * 0.246f, h * 0.75f, w * 0.104f, h * 0.5f)
            }
            drawPath(p, color, style = stroke)
            drawCircle(color, radius = w * 0.104f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
        } else {
            drawLine(
                color,
                Offset(w * 0.167f, h * 0.167f),
                Offset(w * 0.833f, h * 0.833f),
                1.8.dp.toPx(),
                StrokeCap.Round,
            )
            val p = Path().apply {
                moveTo(w * 0.442f, h * 0.254f)
                cubicTo(w * 0.46f, h * 0.25f, w * 0.477f, h * 0.25f, w * 0.5f, h * 0.25f)
                cubicTo(w * 0.754f, h * 0.25f, w * 0.896f, h * 0.5f, w * 0.896f, h * 0.5f)
                cubicTo(w * 0.86f, h * 0.567f, w * 0.8f, h * 0.633f, w * 0.734f, h * 0.683f)
            }
            drawPath(p, color, style = stroke)
            val q = Path().apply {
                moveTo(w * 0.258f, h * 0.308f)
                cubicTo(w * 0.163f, h * 0.383f, w * 0.104f, h * 0.5f, w * 0.104f, h * 0.5f)
                cubicTo(w * 0.246f, h * 0.75f, w * 0.754f, h * 0.75f, w * 0.834f, h * 0.633f)
            }
            drawPath(q, color, style = stroke)
        }
    }
}

@Composable
private fun LoginButton(label: String, loading: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .graphicsLayer {
                val s = if (pressed && !loading) 0.98f else 1f
                scaleX = s
                scaleY = s
            }
            .shadow(
                elevation = if (pressed && !loading) 6.dp else 10.dp,
                shape = shape,
                ambientColor = SwunColors.PrimaryEnd.copy(alpha = 0.45f),
                spotColor = SwunColors.PrimaryEnd.copy(alpha = 0.55f),
            )
            .clip(shape)
            .drawBehind {
                drawRect(
                    Brush.linearGradient(
                        colors = listOf(SwunColors.PrimaryStart, SwunColors.PrimaryEnd),
                        start = Offset(0f, 0f),
                        end = Offset(size.width, size.height),
                    ),
                )
            }
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = !loading,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = SwunColors.OnAccent,
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.size(9.dp))
            }
            Text(
                label,
                color = SwunColors.OnAccent,
                fontSize = if (label.length > 4) 15.sp else 16.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = if (label.length > 4) 0.sp else 2.sp,
            )
        }
    }
}
