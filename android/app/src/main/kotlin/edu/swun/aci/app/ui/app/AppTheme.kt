package edu.swun.aci.app.ui.app

import android.graphics.BlurMaskFilter
import android.graphics.Paint
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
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
    val Page: Color get() = p.surface.page
    val SeatWorkspace: Color get() = p.surface.seatWorkspace
    val SeatTicketHead: Color get() = p.surface.seatTicketHead
    val SeatTicketSeparator: Color get() = p.surface.seatTicketSeparator

    /** 卡片面（白卡 / 深色抬升面）。 */
    val Card: Color get() = p.surface.card

    /** 抬升面（弹层、选中容器之上再抬一层）。 */
    val Raised: Color get() = p.surface.raised

    // 五档墨色
    val Ink: Color get() = p.surface.ink
    val Ink2: Color get() = p.surface.ink2
    val Ink3: Color get() = p.surface.ink3
    val Ink4: Color get() = p.surface.ink4
    val Ink5: Color get() = p.surface.ink5

    val Line: Color get() = p.surface.line
    val Sel: Color get() = p.surface.sel

    /** 列表行按压涟漪色（#41）。 */
    val PressRipple: Color get() = p.surface.pressRipple

    /** 弹层外投影色。 */
    val Shadow: Color get() = p.surface.shadow

    /** 卡片投影：环境光 / 主投影 / 三层基色。 */
    val CardShadowAmbient: Color get() = p.surface.cardShadowAmbient
    val CardShadowSpot: Color get() = p.surface.cardShadowSpot
    val CardShadowBase: Color get() = p.surface.cardShadowBase

    /** 底部导航玻璃：底板 / 高光 / 描边 / 阴影。 */
    val Glass: GlassPalette get() = p.surface.glass

    // 主色族：导航选中、主按钮、链接、进度、选中态
    val Primary: Color get() = p.surface.primary
    val PrimaryPressed: Color get() = p.surface.primaryPressed
    val PrimaryInk: Color get() = p.surface.primaryInk
    val PrimaryDeep: Color get() = p.surface.primaryDeep
    val PrimarySoft: Color get() = p.surface.primarySoft
    val PrimarySoft30: Color get() = p.surface.primarySoft30
    val PrimarySoft50: Color get() = p.surface.primarySoft50

    // 状态四组：绿=已签/正常，蓝=可签窗口内，琥珀=要处理，沉红=失败
    val Ok: Color get() = p.status.ok
    val OkInk: Color get() = p.status.okInk
    val OkBg: Color get() = p.status.okBg
    val Live: Color get() = p.status.live
    val LiveInk: Color get() = p.status.liveInk
    val LiveBg: Color get() = p.status.liveBg
    val Warn: Color get() = p.status.warn
    val WarnInk: Color get() = p.status.warnInk
    val WarnBg: Color get() = p.status.warnBg
    val WarnDot: Color get() = p.status.warnDot
    val Bad: Color get() = p.status.bad
    val BadInk: Color get() = p.status.badInk
    val BadBg: Color get() = p.status.badBg

    // hero 三档底色：只有失败 / 要处理用状态底色，其余用中性 Hero
    val Hero: Color get() = p.surface.hero
    val HeroWarn: Color get() = p.status.heroWarn
    val HeroBad: Color get() = p.status.heroBad

    val Today: Color get() = p.surface.todayMark
    val Term: Color get() = p.surface.term

    // 底栏
    val NavIdle: Color get() = p.surface.navIdle
    val NavActive: Color get() = p.surface.navActive

    // 当前时段：首页今日课表「进行中」一行（品牌红，与状态蓝 Live 分开）
    val Now: Color get() = p.now
    val NowInk: Color get() = p.nowInk

    /** 身份码条码区 / 全屏大码页的纯白底：扫描识别要求绝对白，不跟深浅。 */
    val BarcodeCanvas: Color get() = p.barcodeCanvas

    /** 一卡通预设卡面渐变色。 */
    val EcardAmberStart: Color get() = p.ecardAmberStart
    val EcardAmberEnd: Color get() = p.ecardAmberEnd
    val EcardCeladonStart: Color get() = p.ecardCeladonStart
    val EcardCeladonEnd: Color get() = p.ecardCeladonEnd
    val EcardDuskStart: Color get() = p.ecardDuskStart
    val EcardDuskEnd: Color get() = p.ecardDuskEnd
    val EcardInkStart: Color get() = p.ecardInkStart
    val EcardInkEnd: Color get() = p.ecardInkEnd

    /** 纯白条码底上的固定深墨：正文 / 次级说明 / 失败提示，不跟深浅。 */
    val BarcodeInk: Color get() = p.barcodeInk
    val BarcodeInkMuted: Color get() = p.barcodeInkMuted
    val BarcodeBadInk: Color get() = p.barcodeBadInk

    // 其它
    val Cell: Color get() = p.surface.cell

    /** 列表行尾的「›」：比 Ink5 更淡，只做方向提示。 */
    val Chevron: Color get() = p.surface.chevron
    val CardLine: Color get() = p.surface.cardLine
    /** 深色卡片轮廓；浅色为透明，给没有描边的卡在深色下补一圈。 */
    val CardBorder: Color get() = p.surface.cardBorder
    val IconChip: Color get() = p.surface.iconChip

    /** 深色块（引导气泡等），不是主按钮。 */
    val DarkButton: Color get() = p.surface.darkSurface

    /** 深色块上的文字。 */
    val OnDarkSurface: Color get() = p.surface.onDarkSurface

    /** 聚光灯洞口描边。 */
    val SpotlightRing: Color get() = p.surface.spotlightRing

    /** 聚光灯整屏压暗。 */
    val SpotlightScrim: Color get() = p.surface.spotlightScrim

    /** 轻提示底 / 正文 / 动作文字。 */
    val SnackbarSurface: Color get() = p.surface.snackbarSurface
    val SnackbarInk: Color get() = p.surface.snackbarInk
    val SnackbarAction: Color get() = p.surface.snackbarAction

    // 主色 / 失败按钮底上的字
    val OnPrimary: Color get() = p.status.onPrimary
    val BadFill: Color get() = p.status.badFill
    val OnBadFill: Color get() = p.status.onBadFill

    // 首页控件与时间轴（#316）
    val PageDotIdle: Color get() = p.schedule.pageDotIdle
    val HeroTrack: Color get() = p.schedule.heroTrack
    val HeroDivider: Color get() = p.schedule.heroDivider
    val SwitchOn: Color get() = p.schedule.switchOn
    val SwitchTrackOff: Color get() = p.surface.switchTrackOff
    val SwitchThumb: Color get() = p.schedule.switchThumb
    val TodayRail: Color get() = p.schedule.todayRail
    val TodayNodeRing: Color get() = p.schedule.todayNodeRing

    /** 洞察卡与图表的分类色（#316）：图表色不是交互色，不套品牌红。 */
    val Chart: ChartPalette get() = p.surface.chart

    // 弹层
    /** 弹层遮罩（自带 alpha，不要再 `.copy(alpha = …)`）。 */
    val Scrim: Color get() = p.surface.scrim

    // 桌面小组件设置弹层的全屏预览：模拟桌面，不跟主题；组件本体始终白卡。
    val PreviewBackdropTop: Color get() = p.preview.previewBackdropTop
    val PreviewBackdropMid: Color get() = p.preview.previewBackdropMid
    val PreviewBackdropBottom: Color get() = p.preview.previewBackdropBottom
    val PreviewInk: Color get() = p.preview.previewInk
    val PreviewInkMuted: Color get() = p.preview.previewInkMuted
    val PreviewInkFaint: Color get() = p.preview.previewInkFaint
    val PreviewChip: Color get() = p.preview.previewChip
    val PreviewTile: Color get() = p.preview.previewTile
    val PreviewCtaInk: Color get() = p.preview.previewCtaInk
    val PreviewCtaAddedBg: Color get() = p.preview.previewCtaAddedBg

    // 课表 / 进度 / 地图（#317）
    val Track: Color get() = p.schedule.track
    val TrackFill: Color get() = p.schedule.trackFill
    val BadgeIdle: Color get() = p.schedule.badgeIdle
    val TimelineRail: Color get() = p.schedule.timelineRail

    /** 课表协调暖色调色板：页面按 [toneFor] 取色槽，不再自己算色相。 */
    val CourseTones: CourseTonalPalette get() = p.schedule.courseTones

    val MapCanvas: Color get() = p.schedule.mapCanvas
    val MapChip: Color get() = p.schedule.mapChip
    val MapChipSelected: Color get() = p.schedule.mapChipSelected
    val MapMarkerRing: Color get() = p.schedule.mapMarkerRing
    val MapMarkerDot: Color get() = p.schedule.mapMarkerDot
    val MapMarkerSelected: Color get() = p.schedule.mapMarkerSelected
    val MapMarkerSelectedDot: Color get() = p.schedule.mapMarkerSelectedDot
    val MapConfirm: Color get() = p.schedule.mapConfirm
    val MapConfirmDisabled: Color get() = p.schedule.mapConfirmDisabled

    /** 民大,Hehe 趣味小脸底色 / 线条色（与共享图标母版一致）。 */
    val MascotBg: Color get() = p.brand.mascotBg
    val MascotGlyph: Color get() = p.brand.mascotGlyph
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

// alpha / sigma 的原型实拍标定：下缘 min 215、侧带 min 242、回白 15.75dp。
// 峰值不够黑则提 alpha，尾巴偏长则收 sigma；offset / inset / 层数保持原型 CSS 不动。
private val HeroShadowLayers = listOf(
    HeroShadowLayer(offsetY = 20.dp, blurSigma = 14.dp, inset = 28.dp, alpha = 0.36f),
    HeroShadowLayer(offsetY = 8.dp, blurSigma = 7.5.dp, inset = 12.dp, alpha = 0.34f),
    HeroShadowLayer(offsetY = 1.dp, blurSigma = 2.dp, inset = 0.dp, alpha = 0.04f),
)

private data class ResolvedHeroShadowLayer(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val color: Int,
    val blur: BlurMaskFilter,
)

/**
 * 三层外投影，以向内 inset 的圆角矩形模拟 CSS 负 spread。
 * 须在 clip/background 之前使用，否则外影会被圆角裁去。
 */
fun Modifier.cardShadowLayered(cornerRadius: Dp): Modifier = drawWithCache {
    val radiusPx = cornerRadius.toPx()
    val shadowBase = AppColors.CardShadowBase
    // 大虚影先画，近影最后叠加。重绘沿用本节点的原生画笔和模糊滤镜；尺寸、密度、色板变化才重建。
    val layers = HeroShadowLayers.map { layer ->
        val insetPx = layer.inset.toPx()
        ResolvedHeroShadowLayer(
            left = insetPx,
            top = insetPx + layer.offsetY.toPx(),
            right = size.width - insetPx,
            bottom = size.height - insetPx + layer.offsetY.toPx(),
            color = shadowBase.copy(alpha = layer.alpha).toArgb(),
            blur = BlurMaskFilter(layer.blurSigma.toPx(), BlurMaskFilter.Blur.NORMAL),
        )
    }
    val paint = Paint().apply { isAntiAlias = true }
    onDrawBehind {
        drawIntoCanvas { canvas ->
            layers.forEach { layer ->
                paint.color = layer.color
                paint.maskFilter = layer.blur
                canvas.nativeCanvas.drawRoundRect(
                    layer.left, layer.top, layer.right, layer.bottom,
                    radiusPx, radiusPx, paint,
                )
            }
        }
    }
}
