package edu.swun.aci.app.ui.app

import android.graphics.BlurMaskFilter
import android.graphics.Paint
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 三页壳的语义色名门面（#312）。真正的颜色值与深浅两套实现都在 [AppPalette]。
 *
 * 页面调用点保留原来的语义名，不需要逐页改写法；改主色、接深色都只动 [Palettes]。
 * 这里刻意不写十六进制：颜色常量只允许出现在 [AppPalette] 一处。
 */
object AppColors {
    private val p: AppPalette get() = Palettes.current

    /** 页面底色。 */
    val Page: Color get() = p.page

    /** 卡片面（白卡 / 深色抬升面）。 */
    val Card: Color get() = p.card

    /** 抬升面（弹层、选中容器之上再抬一层）。 */
    val Raised: Color get() = p.raised

    // 五档墨色
    val Ink: Color get() = p.ink
    val Ink2: Color get() = p.ink2
    val Ink3: Color get() = p.ink3
    val Ink4: Color get() = p.ink4
    val Ink5: Color get() = p.ink5

    val Line: Color get() = p.line
    val Sel: Color get() = p.sel

    /** 列表行按压涟漪色（#41）。 */
    val PressRipple: Color get() = p.pressRipple

    /** 弹层外投影色。 */
    val Shadow: Color get() = p.shadow

    /** 卡片投影：环境光 / 主投影 / 三层基色。 */
    val CardShadowAmbient: Color get() = p.cardShadowAmbient
    val CardShadowSpot: Color get() = p.cardShadowSpot
    val CardShadowBase: Color get() = p.cardShadowBase

    /** 底部导航玻璃：底板 / 高光 / 描边 / 阴影。 */
    val Glass: GlassPalette get() = p.glass

    // 主色族：导航选中、主按钮、链接、进度、选中态
    val Primary: Color get() = p.primary
    val PrimaryPressed: Color get() = p.primaryPressed
    val PrimaryInk: Color get() = p.primaryInk
    val PrimaryDeep: Color get() = p.primaryDeep
    val PrimarySoft: Color get() = p.primarySoft
    val PrimarySoft30: Color get() = p.primarySoft30
    val PrimarySoft50: Color get() = p.primarySoft50

    // 状态四组：绿=已签/正常，蓝=可签窗口内，琥珀=要处理，沉红=失败
    val Ok: Color get() = p.ok
    val OkInk: Color get() = p.okInk
    val OkBg: Color get() = p.okBg
    val Live: Color get() = p.live
    val LiveInk: Color get() = p.liveInk
    val LiveBg: Color get() = p.liveBg
    val Warn: Color get() = p.warn
    val WarnInk: Color get() = p.warnInk
    val WarnBg: Color get() = p.warnBg
    val WarnDot: Color get() = p.warnDot
    val Bad: Color get() = p.bad
    val BadInk: Color get() = p.badInk
    val BadBg: Color get() = p.badBg

    // hero 三档底色：只有失败 / 要处理用状态底色，其余用中性 Hero
    val Hero: Color get() = p.hero
    val HeroWarn: Color get() = p.heroWarn
    val HeroBad: Color get() = p.heroBad

    val Today: Color get() = p.todayMark
    val Term: Color get() = p.term

    // 底栏
    val NavIdle: Color get() = p.navIdle
    val NavActive: Color get() = p.navActive

    // 当前时段：首页今日课表「进行中」一行（品牌红，与状态蓝 Live 分开）
    val Now: Color get() = p.now
    val NowInk: Color get() = p.nowInk

    /** 身份码条码区 / 全屏大码页的纯白底：扫描识别要求绝对白，不跟深浅。 */
    val BarcodeCanvas: Color get() = p.barcodeCanvas

    /** 纯白条码底上的固定深墨：正文 / 次级说明 / 失败提示，不跟深浅。 */
    val BarcodeInk: Color get() = p.barcodeInk
    val BarcodeInkMuted: Color get() = p.barcodeInkMuted
    val BarcodeBadInk: Color get() = p.barcodeBadInk

    // 其它
    val Cell: Color get() = p.cell

    /** 列表行尾的「›」：比 Ink5 更淡，只做方向提示。 */
    val Chevron: Color get() = p.chevron
    val CardLine: Color get() = p.cardLine
    /** 深色卡片轮廓；浅色为透明，给没有描边的卡在深色下补一圈。 */
    val CardBorder: Color get() = p.cardBorder
    val IconChip: Color get() = p.iconChip

    /** 深色块（引导气泡等），不是主按钮。 */
    val DarkButton: Color get() = p.darkSurface

    /** 深色块上的文字。 */
    val OnDarkSurface: Color get() = p.onDarkSurface

    /** 聚光灯洞口描边。 */
    val SpotlightRing: Color get() = p.spotlightRing

    /** 聚光灯整屏压暗。 */
    val SpotlightScrim: Color get() = p.spotlightScrim

    /** 轻提示底 / 正文 / 动作文字。 */
    val SnackbarSurface: Color get() = p.snackbarSurface
    val SnackbarInk: Color get() = p.snackbarInk
    val SnackbarAction: Color get() = p.snackbarAction

    // 主色 / 失败按钮底上的字
    val OnPrimary: Color get() = p.onPrimary
    val BadFill: Color get() = p.badFill
    val OnBadFill: Color get() = p.onBadFill

    // 首页控件与时间轴（#316）
    val PageDotIdle: Color get() = p.pageDotIdle
    val HeroTrack: Color get() = p.heroTrack
    val HeroDivider: Color get() = p.heroDivider
    val SwitchOn: Color get() = p.switchOn
    val SwitchTrackOff: Color get() = p.switchTrackOff
    val SwitchThumb: Color get() = p.switchThumb
    val TodayRail: Color get() = p.todayRail
    val TodayNodeRing: Color get() = p.todayNodeRing

    /** 洞察卡与图表的分类色（#316）：图表色不是交互色，不套品牌红。 */
    val Chart: ChartPalette get() = p.chart

    // 弹层
    /** 弹层遮罩（自带 alpha，不要再 `.copy(alpha = …)`）。 */
    val Scrim: Color get() = p.scrim

    // 桌面小组件设置弹层的全屏预览：模拟桌面，不跟主题；组件本体始终白卡。
    val PreviewBackdropTop: Color get() = p.previewBackdropTop
    val PreviewBackdropMid: Color get() = p.previewBackdropMid
    val PreviewBackdropBottom: Color get() = p.previewBackdropBottom
    val PreviewInk: Color get() = p.previewInk
    val PreviewInkMuted: Color get() = p.previewInkMuted
    val PreviewInkFaint: Color get() = p.previewInkFaint
    val PreviewChip: Color get() = p.previewChip
    val PreviewTile: Color get() = p.previewTile
    val PreviewCtaInk: Color get() = p.previewCtaInk
    val PreviewCtaAddedBg: Color get() = p.previewCtaAddedBg

    // 课表 / 进度 / 地图（#317）
    val Track: Color get() = p.track
    val TrackFill: Color get() = p.trackFill
    val BadgeIdle: Color get() = p.badgeIdle
    val TimelineRail: Color get() = p.timelineRail

    /** 课表协调暖色调色板：页面按 [toneFor] 取色槽，不再自己算色相。 */
    val CourseTones: CourseTonalPalette get() = p.courseTones

    val MapCanvas: Color get() = p.mapCanvas
    val MapChip: Color get() = p.mapChip
    val MapChipSelected: Color get() = p.mapChipSelected
    val MapMarkerRing: Color get() = p.mapMarkerRing
    val MapMarkerDot: Color get() = p.mapMarkerDot
    val MapMarkerSelected: Color get() = p.mapMarkerSelected
    val MapMarkerSelectedDot: Color get() = p.mapMarkerSelectedDot
    val MapConfirm: Color get() = p.mapConfirm
    val MapConfirmDisabled: Color get() = p.mapConfirmDisabled

    /** 民大,Hehe 趣味小脸底色 / 线条色（与共享图标母版一致）。 */
    val MascotBg: Color get() = p.mascotBg
    val MascotGlyph: Color get() = p.mascotGlyph
}

/** 等宽：只给倒计时、时间、节次这类数字用。 */
val MonoFont = FontFamily.Monospace

/**
 * 原型卡片的合并投影：`0 1px 2px .04` + `0 8px 18px -12px .22` + `0 20px 38px -28px .24`。
 * Compose 一次只能画一层，取中间那层做主投影，外圈用较轻的环境光补一点。
 */
fun Modifier.cardShadow(shape: RoundedCornerShape, elevation: Dp = 10.dp): Modifier = shadow(
    elevation = elevation,
    shape = shape,
    clip = false,
    ambientColor = AppColors.CardShadowAmbient,
    spotColor = AppColors.CardShadowSpot,
)

/** 原型三层外投影的一层：[offsetY] 垂直偏移、[blurSigma] 模糊 σ（CSS blur 的一半）、[inset] 负 spread 向内缩进、[alpha] 透明度。 */
private data class HeroShadowLayer(
    val offsetY: Dp,
    val blurSigma: Dp,
    val inset: Dp,
    val alpha: Float,
)

/**
 * 原型卡片的三层外投影（preview/prototype-v1/index.html `.hero` / `.tcard` 同一套）：
 * ```
 * 0 1px  2px  0     rgba(16,19,24,.04)
 * 0 8px  18px -12px rgba(16,19,24,.22)
 * 0 20px 38px -28px rgba(16,19,24,.24)
 * ```
 * Compose 单层 elevation 复刻不了负 spread，这里用 `drawBehind` + 原生 `BlurMaskFilter`
 * 三层叠画，负 spread 以向内 inset 的圆角矩形模拟。
 *
 * **顺序要求**：本修饰符必须接在 `clip`/`background` **之前**；放在后面阴影会被圆角裁进卡内。
 */
fun Modifier.cardShadowLayered(cornerRadius: Dp): Modifier = drawBehind {
    val radiusPx = cornerRadius.toPx()
    // 自下而上：最大最虚的一层先画，最实的近影压在最上面。
    // alpha / sigma 以原型实拍标定目标为准：下缘 min 215、侧带 min 242、回白 15.75dp；
    // 峰值不够黑则提 alpha，尾巴偏长则收 sigma。offset / inset / 层数保持原型 CSS 不动。
    val layers = listOf(
        HeroShadowLayer(offsetY = 20.dp, blurSigma = 14.dp, inset = 28.dp, alpha = 0.36f),
        HeroShadowLayer(offsetY = 8.dp, blurSigma = 7.5.dp, inset = 12.dp, alpha = 0.34f),
        HeroShadowLayer(offsetY = 1.dp, blurSigma = 2.dp, inset = 0.dp, alpha = 0.04f),
    )
    drawIntoCanvas { canvas ->
        val paint = Paint()
        layers.forEach { layer ->
            val insetPx = layer.inset.toPx()
            val top = insetPx + layer.offsetY.toPx()
            val bottom = size.height - insetPx + layer.offsetY.toPx()
            paint.color = AppColors.CardShadowBase.copy(alpha = layer.alpha).toArgb()
            paint.maskFilter = BlurMaskFilter(layer.blurSigma.toPx(), BlurMaskFilter.Blur.NORMAL)
            paint.isAntiAlias = true
            canvas.nativeCanvas.drawRoundRect(
                insetPx, top, size.width - insetPx, bottom,
                radiusPx, radiusPx, paint,
            )
        }
    }
}
