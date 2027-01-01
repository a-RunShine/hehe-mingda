package edu.swun.aci.app.ui.app

import android.animation.ValueAnimator
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.R
import edu.swun.aci.app.ui.app.hehe.HeheWordmark
import edu.swun.aci.app.ui.app.hehe.HeheWordmarkSlot
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion
import androidx.compose.animation.core.CubicBezierEasing
import kotlin.math.roundToInt

/**
 * 冷启动页 —— 照原型 `index.html` v3.35.1（`.splash` / `SPLASH` IIFE）在真机上重画。
 *
 * 和原型的关系：
 *  · 版式逐项照 CSS：图标 106dp 圆角 27、圆心落在内容区 40.5%、进度组在圆心下 96dp、
 *    进度轨 88×2（#E6DFDC）走红条（#D84B47）、楼体线稿 540dp 垫底 92dp、页脚距底 30dp；
 *  · 时间轴照 `SPLASH.T`：100 图标、450 线稿、700 进度组、720 页脚、820 走条、
 *    1370「同步今日安排」、2210「准备完毕」、2560 收进度、2780 分流；
 *  · 分流两条：已登录 → 整层淡出（860ms 收干净）；未登录 → 图标原地起飞，
 *    缩小落到登录页 Logo 位上（920ms / cubic-bezier(.22,1,.36,1)）。
 *
 * 真机与原型的两处必要差异（以真机为准）：
 *  1. 落点不再用固定数字：登录页用 `onGloballyPositioned` 把自己的 84dp Logo 位报上来，
 *     起飞用**实测矩形**，换字体、换屏高、换状态栏高度都不会错位；没测到才按版式比例兜底。
 *  2. 系统 splash（API 31+）换成透明图标 + 同色底，避免「系统居中大图标」跳到 40.5% 那一帧。
 *
 * 逐帧量全部是 `mutableFloatStateOf`，只在 `graphicsLayer` / alpha 里读，
 * 所以整段动画只重绘不重组，60fps 下不抖。
 */
private enum class SplashCaption { Preparing, Syncing, Ready }

/** 起飞：从启动页图标矩形飞到登录页 Logo 矩形。 */
private data class SplashFlight(val from: Rect, val to: Rect)

/** 逐帧量的容器（读在 graphicsLayer 里，避免每帧重组）。 */
private class SplashAnim {
    var iconAlpha by mutableFloatStateOf(0f)
    var iconScale by mutableFloatStateOf(0.9f)
    var iconTy by mutableFloatStateOf(12f)
    var archAlpha by mutableFloatStateOf(0f)
    var archTy by mutableFloatStateOf(9f)
    var loadAlpha by mutableFloatStateOf(0f)
    var loadTy by mutableFloatStateOf(0f)
    var footAlpha by mutableFloatStateOf(0f)
    var footTy by mutableFloatStateOf(5f)
    var barScale by mutableFloatStateOf(0f)
    var bgAlpha by mutableFloatStateOf(1f)
    var flyP by mutableFloatStateOf(0f)
}

private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

// 冷启动层不再自带十六进制：深浅两套值都在 [AppPalette]（#314）。
// 冷启动只在冷启动那次组合里出现，读写当前色板即可，不需要单独判断系统深浅。
private val SplashTop: Color get() = Palettes.current.login.splashTop
private val SplashMid: Color get() = Palettes.current.login.splashMid
private val SplashBottom: Color get() = Palettes.current.login.splashBottom
private val TrackColor: Color get() = Palettes.current.login.splashTrack
private val BarColor: Color get() = Palettes.current.login.splashBar
private val CaptionColor: Color get() = Palettes.current.login.splashCaption
private val FootColor: Color get() = Palettes.current.login.splashFoot
private val IconRimColor: Color get() = Palettes.current.login.splashIconRim

/** 图标卡边长（原型 .sp-icon 106px）。 */
private const val ICON_DP = 106f

/** 落影要溢出卡外的余量：位图四周 -62/-76 起，留 80dp 保证不被 graphicsLayer 裁掉。 */
private const val ICON_PAD_DP = 80f

/**
 * 真机时间轴压缩比（原型时长 × 该系数 = 真机时长）。
 *
 * 原型那条 3.7s 的时间轴是给「看设计」用的；真机上每次冷启都要等，太长了。
 * 这里只压入场段（关键帧百分比不动，节奏与原型一致），飞行段保持真实毫秒：
 * 2780 × 0.6 ≈ 1.67s 入场 + 0.78s 飞行 ≈ 2.45s 到登录页。
 */
private const val SplashSpeed = 0.6f

/** 起飞段时长（真实毫秒）：原型 920，真机上 780 已经够看清落点。 */
private const val FLIGHT_MS = 780f

/** 已登录分支的退场合计（真实毫秒）：淡出 680 + 40 延迟。 */
private const val HOME_OUT_MS = 820f

@Composable
internal fun ColdStartLayer(
    targetAt: () -> ColdStartRoute,
    loginLogoAt: () -> Rect?,
    onLoginRevealed: () -> Unit,
    onFinished: () -> Unit,
    reducedMotion: Boolean = rememberReducedMotion() || !ValueAnimator.areAnimatorsEnabled(),
) {
    val density = LocalDensity.current
    val anim = remember { SplashAnim() }
    var caption by remember { mutableStateOf(SplashCaption.Preparing) }
    var flying by remember { mutableStateOf<SplashFlight?>(null) }
    var iconRect by remember { mutableStateOf(Rect.Zero) }
    var layerSize by remember { mutableStateOf(IntSize.Zero) }
    // 时间轴跑在一个 LaunchedEffect 里，闭包会一直活到 3.7s 之后：
    // 分流目标和落点必须每帧取最新值，否则拿到的是首帧那份 state。
    val targetNow = rememberUpdatedState(targetAt)
    val logoNow = rememberUpdatedState(loginLogoAt)
    val revealNow = rememberUpdatedState(onLoginRevealed)
    val finishNow = rememberUpdatedState(onFinished)
    val reducedNow = rememberUpdatedState(reducedMotion)

    LaunchedEffect(Unit) {
        val easeBrand = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
        val easeFlight = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
        val easeBar = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)
        val startNs = withFrameNanos { it }
        var branched = false
        var branchRaw = 0f
        var done = false
        while (!done) {
            withFrameNanos { now ->
                val raw = (now - startNs) / 1_000_000f
                // 原型是纯看效果的 3.7s；真机上每天要开好几次，入场段按 [SplashSpeed] 压缩时长：
                // 这里把真实毫秒换算成原型时间轴上的毫秒（除以压缩比），后面的关键帧一个字都不用改。
                val t = raw / SplashSpeed
                // The preference may change while the custom frame clock is already running.
                if (reducedNow.value) {
                    anim.bgAlpha = 0f
                    done = true
                    if (targetNow.value() == ColdStartRoute.LOGIN) revealNow.value()
                    return@withFrameNanos
                }
                if (!branched) {
                    // 入场
                    val pi = easeBrand.transform(((t - 100f) / 820f).coerceIn(0f, 1f))
                    anim.iconAlpha = (pi * 2.2f).coerceAtMost(1f)
                    anim.iconScale = if (pi < .65f) lerp(.9f, 1.012f, pi / .65f)
                    else lerp(1.012f, 1f, (pi - .65f) / .35f)
                    anim.iconTy = if (pi < .65f) lerp(12f, -1f, pi / .65f)
                    else lerp(-1f, 0f, (pi - .65f) / .35f)

                    val pa = easeBrand.transform(((t - 450f) / 1500f).coerceIn(0f, 1f))
                    val pf = easeBrand.transform(((t - 720f) / 800f).coerceIn(0f, 1f))
                    val loadIn = ((t - 700f) / 450f).coerceIn(0f, 1f)
                    val loadOut = ((t - 2560f) / 350f).coerceIn(0f, 1f)
                    anim.archAlpha = .14f * pa
                    anim.archTy = 9f * (1f - pa)
                    anim.footAlpha = pf
                    anim.footTy = 5f * (1f - pf)
                    anim.loadAlpha = loadIn * (1f - loadOut)
                    anim.loadTy = 3f * loadOut

                    val pb = easeBar.transform(((t - 820f) / 1550f).coerceIn(0f, 1f))
                    anim.barScale = when {
                        pb < .28f -> lerp(0f, .31f, pb / .28f)
                        pb < .65f -> lerp(.31f, .69f, (pb - .28f) / .37f)
                        else -> lerp(.69f, 1f, (pb - .65f) / .35f)
                    }

                    val want = when {
                        t >= 2210f -> SplashCaption.Ready
                        t >= 1370f -> SplashCaption.Syncing
                        else -> SplashCaption.Preparing
                    }
                    if (want != caption) caption = want

                    // 分流
                    if (t >= 2780f) {
                        branched = true
                        branchRaw = raw
                        when (targetNow.value()) {
                            ColdStartRoute.LOGIN -> {
                                val from = iconRect
                                val fallbackW = if (layerSize.width > 0) layerSize.width.toFloat() else 1080f
                                val fallbackH = if (layerSize.height > 0) layerSize.height.toFloat() else 2200f
                                val side = 84f * density.density
                                val to = logoNow.value() ?: Rect(
                                    (fallbackW - side) / 2f,
                                    fallbackH * 0.2692f,
                                    (fallbackW + side) / 2f,
                                    fallbackH * 0.2692f + side,
                                )
                                if (from.width > 1f) flying = SplashFlight(from, to)
                                anim.iconAlpha = 0f
                            }
                            else -> Unit
                        }
                    }
                }

                if (branched) {
                    val el = raw - branchRaw
                    val f = flying
                    if (f != null) {
                        // 起飞段用真实毫秒：920 → 780，落点仍然看得清
                        val p = easeFlight.transform((el / FLIGHT_MS).coerceIn(0f, 1f))
                        anim.flyP = p
                        anim.bgAlpha = 1f - ((el - 120f) / 620f).coerceIn(0f, 1f)
                        val away = (el / 340f).coerceIn(0f, 1f)
                        anim.archAlpha = .14f * (1f - away)
                        anim.footAlpha = 1f - away
                        anim.loadAlpha = 0f
                        if (el >= FLIGHT_MS) {
                            revealNow.value()
                            done = true
                        }
                    } else {
                        // 已登录 / 首登：整层淡出，图标缩一点再走（原型 sp-icon-out）
                        anim.bgAlpha = 1f - ((el - 40f) / 680f).coerceIn(0f, 1f)
                        val io = easeFlight.transform((el / 560f).coerceIn(0f, 1f))
                        anim.iconAlpha = 1f - io
                        anim.iconScale = 1f - .12f * io
                        val away = (el / 380f).coerceIn(0f, 1f)
                        anim.archAlpha = .14f * (1f - away)
                        anim.footAlpha = 1f - away
                        anim.loadAlpha = 0f
                        if (el >= HOME_OUT_MS) done = true
                    }
                }
            }
        }
        finishNow.value()
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { layerSize = it }
            // 冷启动期间手指点到哪儿都不该穿透到下面的登录页
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
            }
            .clearAndSetSemantics { }
            // 底色单独画：透明度只作用在渐变上，不能给整层加 graphicsLayer alpha ——
            // 那会把飞出去的图标一起淡掉（原型里飞行图标是独立层，不随底色消失）。
            .drawBehind {
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to SplashTop,
                        .62f to SplashMid,
                        1f to SplashBottom,
                    ),
                    alpha = anim.bgAlpha,
                )
            },
    ) {
        // 楼体线稿：540dp 宽（比屏宽，两侧自然裁掉），底距 92dp
        Image(
            painter = painterResource(R.drawable.campus_line),
            contentDescription = null,
            contentScale = ContentScale.FillWidth,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .offset(y = (-92).dp)
                .width(540.dp)
                .height(105.5.dp)
                .graphicsLayer {
                    alpha = anim.archAlpha
                    translationY = anim.archTy.dp.toPx()
                },
        )

        // 页脚：去掉中文校名，避免与「民大 呵呵」手写字标重叠，仅保留英文校名
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .offset(y = (-28).dp)
                .graphicsLayer {
                    alpha = anim.footAlpha
                    translationY = anim.footTy.dp.toPx()
                },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "SOUTHWEST MINZU UNIVERSITY",
                color = FootColor,
                fontSize = 7.5.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 1.65.sp,
            )
        }

        // 图标：圆心落在内容区 40.5%。
        // 外层多留 80dp：落影要溢出卡片，而 graphicsLayer 会按节点边界裁切
        // （登录页当初踩过同一个坑：影子被切成直角方框）。
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset(
                    x = maxWidth / 2 - (ICON_DP / 2 + ICON_PAD_DP).dp,
                    y = maxHeight * 0.405f - (ICON_DP / 2 + ICON_PAD_DP).dp,
                )
                .size((ICON_DP + ICON_PAD_DP * 2).dp)
                .graphicsLayer {
                    alpha = anim.iconAlpha
                    translationY = anim.iconTy.dp.toPx()
                    scaleX = anim.iconScale
                    scaleY = anim.iconScale
                },
        ) {
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(ICON_DP.dp)
                    .onGloballyPositioned { iconRect = it.boundsInRoot() },
            ) {
                SplashAppIcon()
            }
        }

        // 手写字标：落在英文校名上方，留出干净垂直间距，不与底部文字或建筑线稿重叠。
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .offset(y = (-54).dp)
                .graphicsLayer {
                    alpha = anim.footAlpha
                    translationY = anim.footTy.dp.toPx()
                },
        ) {
            HeheWordmark(slot = HeheWordmarkSlot.COLD_START)
        }

        // 进度组：图标圆心下 96dp
        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset(x = maxWidth / 2 - 56.dp, y = maxHeight * 0.405f + 96.dp)
                .width(112.dp)
                .graphicsLayer {
                    alpha = anim.loadAlpha
                    translationY = anim.loadTy.dp.toPx()
                },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier
                    .width(88.dp)
                    .height(2.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(TrackColor),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .fillMaxHeight()
                        .graphicsLayer {
                            scaleX = anim.barScale
                            transformOrigin = TransformOrigin(0f, .5f)
                        }
                        .background(BarColor),
                )
            }
            Spacer(Modifier.height(13.dp))
            Text(
                when (caption) {
                    SplashCaption.Preparing -> "正在准备课表"
                    SplashCaption.Syncing -> "同步今日安排"
                    SplashCaption.Ready -> "准备完毕"
                },
                color = CaptionColor,
                fontSize = 10.5.sp,
                lineHeight = 18.sp,
                letterSpacing = 1.2.sp,
            )
        }

        // 飞行中的图标：与两端同一张卡、同一道落影，落点来自登录页实测
        flying?.let { f ->
            val padPx = ICON_PAD_DP * density.density
            val iconPx = f.from.width
            val outerPx = iconPx + padPx * 2
            val scaleTo = if (iconPx > 1f) f.to.width / iconPx else 1f
            val origin = if (outerPx > 0f) padPx / outerPx else 0f
            Box(
                modifier = Modifier
                    // 外层左上是「卡片左上 - 80dp」，缩放原点对着卡片左上，等价 CSS transform-origin:left top
                    .offset {
                        IntOffset(
                            (f.from.left - padPx).roundToInt(),
                            (f.from.top - padPx).roundToInt(),
                        )
                    }
                    .size(with(density) { outerPx.toDp() })
                    .graphicsLayer {
                        translationX = (f.to.left - f.from.left) * anim.flyP
                        translationY = (f.to.top - f.from.top) * anim.flyP
                        val k = 1f + (scaleTo - 1f) * anim.flyP
                        scaleX = k
                        scaleY = k
                        transformOrigin = TransformOrigin(origin, origin)
                    },
            ) {
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(with(density) { iconPx.toDp() }),
                ) {
                    SplashAppIcon()
                }
            }
        }
    }
}

/**
 * 106dp 图标卡：白底 + r27 + 1dp 冷灰描边。
 *
 * 落影与登录页那颗**同一张位图**（`drawable-nodpi/swun_icon_shadow.png`，按 84dp 卡烘的
 * 高斯影、四边 alpha=0），这里按 106/84 等比放大画：两张卡本来就是同一设计的两档尺寸，
 * 放大后 σ 与外扩量同比变化，边缘依旧是软尾，不会出现直角硬边。
 *
 * 不直接用 `Modifier.shadow`：Compose 的 shadow 是九宫格近似，负 spread 表现不出来，
 * 而且会在卡外裁一圈硬边。
 */
@Composable
private fun SplashAppIcon() {
    val shadow = rememberShadowBitmap()
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            // 与登录页 AppMark 同一套换算（含已烘焙下偏），只是 k = 106/84。
            // 飞行层再按落点缩回 84dp 时，影的位置和登录页那张卡对齐。
            val k = ICON_DP / ShadowDesignDp
            val w = ShadowBitmapW / ShadowDesignScale * k * density
            val h = ShadowBitmapH / ShadowDesignScale * k * density
            val left = -ShadowMargin / ShadowDesignScale * k * density
            val top = -(ShadowMargin - ShadowOffsetY) / ShadowDesignScale * k * density
            drawImage(
                shadow,
                dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                dstSize = IntSize(w.roundToInt(), h.roundToInt()),
            )
        }
        Image(
            painter = painterResource(R.drawable.swun_app_icon),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(27.dp))
                .border(1.dp, IconRimColor, RoundedCornerShape(27.dp)),
        )
    }
}
