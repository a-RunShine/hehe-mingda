package edu.swun.aci.app.ui.app

import androidx.compose.ui.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 语义色板的对比度契约（#312）。
 *
 * 只验「界面拿到的语义色是否达标」这一外部行为，不验 Compose 写法。阈值：
 * 正文 / 次文字 / 链接 / 按钮白字 / 状态字 ≥ 4.5:1；大色块与图表（主色、导航选中）
 * ≥ 3:1；深色状态色在深色卡片面上按 spec 不低于 6.8:1。
 *
 * 红证明（CODING_STANDARDS 第 1 条）：[contrastViolations] 是纯函数，
 * 「注入不达标颜色时契约会红」用一份故意写坏的色板断言它确实报错。
 */
class AppPaletteContractTest {

    private data class Pair(
        val label: String,
        val foreground: Color,
        val background: Color,
        val minimum: Double,
    )

    /** WCAG 相对亮度：sRGB 分量先做 gamma 展开。 */
    private fun luminance(color: Color): Double {
        fun channel(value: Float): Double {
            val v = value.toDouble()
            return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(color.red) +
            0.7152 * channel(color.green) +
            0.0722 * channel(color.blue)
    }

    /**
     * 把可能带透明度的状态底叠加到卡片面上，再量对比度。
     *
     * 深色状态底是「各自颜色的低透明度叠加」；直接把半透明色当实色量，会得到
     * 前景与背景同为原色的 1.00:1 假结果。
     */
    private fun over(foreground: Color, background: Color): Color {
        val a = foreground.alpha
        return Color(
            red = foreground.red * a + background.red * (1f - a),
            green = foreground.green * a + background.green * (1f - a),
            blue = foreground.blue * a + background.blue * (1f - a),
            alpha = 1f,
        )
    }

    private fun contrast(foreground: Color, background: Color): Double {
        val a = luminance(foreground)
        val b = luminance(background)
        return (max(a, b) + 0.05) / (min(a, b) + 0.05)
    }

    /**
     * 必须达标的对比度对。深浅两套都跑同一份清单：深浅值各自独立满足，
     * 而不是靠某一套兜底。
     */
    private fun contractPairs(p: AppPalette): List<Pair> = listOf(
        // 正文与次文字
        Pair("正文 / 页面底", p.surface.ink, p.surface.page, 4.5),
        Pair("正文 / 卡片面", p.surface.ink, p.surface.card, 4.5),
        Pair("次文字 / 卡片面", p.surface.ink2, p.surface.card, 4.5),
        // 主按钮白字（以及开关滑块）
        Pair("白字 / 主色", p.status.onPrimary, p.surface.primary, 4.5),
        Pair("白字 / 主色按下态", p.status.onPrimary, p.surface.primaryPressed, 4.5),
        // 失败按钮：深色下换成提亮红底 + 深字
        Pair("失败按钮字 / 失败按钮底", p.status.onBadFill, p.status.badFill, 4.5),
        // 链接与小字
        Pair("主色小字 / 页面底", p.surface.primaryInk, p.surface.page, 4.5),
        Pair("主色小字 / 卡片面", p.surface.primaryInk, p.surface.card, 4.5),
        Pair("主色小字 / 首页大卡", p.surface.primaryInk, p.surface.hero, 4.5),
        Pair("主色小字 / 抬升面", p.surface.primaryInk, p.surface.raised, 4.5),
        // 当前时段强调（#311 颜色修订二）：今日课表「进行中」的 12sp 文字与 1dp 描边。
        // 文字按正文 4.5:1；描边不承载文字，按非文字 UI 元素 3:1。
        Pair("进行中文字 / 卡片面", p.nowInk, p.surface.card, 4.5),
        Pair("进行中描边 / 卡片面", p.now, p.surface.card, 3.0),
        // 弹层正文 / 次文字：弹层底色用抬升面
        Pair("正文 / 抬升面", p.surface.ink, p.surface.raised, 4.5),
        Pair("次文字 / 抬升面", p.surface.ink3, p.surface.raised, 4.5),
        Pair("失败文字 / 抬升面", p.status.bad, p.surface.raised, 4.5),
        // 轻提示与引导气泡：深色下换面、换字，不靠浅色值硬撑
        Pair("轻提示正文 / 轻提示底", p.surface.snackbarInk, p.surface.snackbarSurface, 4.5),
        Pair("轻提示动作 / 轻提示底", p.surface.snackbarAction, p.surface.snackbarSurface, 4.5),
        Pair("引导气泡字 / 深色块", p.surface.onDarkSurface, p.surface.darkSurface, 4.5),
        // 状态字对状态底
        Pair("已签 / 已签底", p.status.ok, over(p.status.okBg, p.surface.card), 4.5),
        Pair("可签 / 可签底", p.status.live, over(p.status.liveBg, p.surface.card), 4.5),
        Pair("要处理 / 要处理底", p.status.warn, over(p.status.warnBg, p.surface.card), 4.5),
        Pair("失败 / 失败底", p.status.bad, over(p.status.badBg, p.surface.card), 4.5),
        // 状态字也能直接落在卡片面上（深色状态底是低透明度叠加）
        Pair("已签 / 卡片面", p.status.ok, p.surface.card, 4.5),
        Pair("可签 / 卡片面", p.status.live, p.surface.card, 4.5),
        Pair("要处理 / 卡片面", p.status.warn, p.surface.card, 4.5),
        Pair("失败 / 卡片面", p.status.bad, p.surface.card, 4.5),
        // 真正当小字用的 `*Ink` 对状态底（MeScreen / HomeScreen 等处直接上屏）
        Pair("已签字 / 已签底", p.status.okInk, over(p.status.okBg, p.surface.card), 4.5),
        Pair("可签字 / 可签底", p.status.liveInk, over(p.status.liveBg, p.surface.card), 4.5),
        Pair("要处理字 / 要处理底", p.status.warnInk, over(p.status.warnBg, p.surface.card), 4.5),
        Pair("失败字 / 失败底", p.status.badInk, over(p.status.badBg, p.surface.card), 4.5),
        Pair("失败字 / 卡片面", p.status.badInk, p.surface.card, 4.5),
        // 导航选中落在卡片面上；正文落在首页大卡上
        Pair("导航选中 / 卡片面", p.surface.navActive, p.surface.card, 4.5),
        Pair("正文 / 首页大卡", p.surface.ink, p.surface.hero, 4.5),
        // hero 三档语义（#311 颜色修订）：正文压在「要处理 / 失败」状态底上。
        // 深色这两档是半透明状态底，实际铺在 page 上；这里故意用更浅的 card 做合成底，
        // 是比 page 更严的建模（浅色字在更浅的底上对比更低），只会更早报红。
        Pair("正文 / hero 要处理底", p.surface.ink, over(p.status.heroWarn, p.surface.card), 4.5),
        Pair("正文 / hero 失败底", p.surface.ink, over(p.status.heroBad, p.surface.card), 4.5),
        // 开关旋钮压在开态轨道上（关态轨道见 L5 已知浅色欠账，只测深色）
        Pair("开关旋钮 / 开态轨道", p.schedule.switchThumb, p.schedule.switchOn, 3.0),
        // 大色块 / 图表：不做小字，但必须能从页面底上分辨出来
        Pair("主色块 / 页面底", p.surface.primary, p.surface.page, 3.0),
        Pair("导航选中 / 页面底", p.surface.navActive, p.surface.page, 3.0),
        Pair("「今天」标记 / 页面底", p.surface.todayMark, p.surface.page, 3.0),
        // 洞察卡正文与表格：卡片面上的文字必须按正文门槛
        Pair("图表正文 / 卡片面", p.surface.chart.ink, p.surface.card, 4.5),
        Pair("图本次文字 / 卡片面", p.surface.chart.sub, p.surface.card, 4.5),
        // 分类色上的文字对浅底：图表标签按 3:1（DESIGN_STANDARDS 第 6 条）
        Pair("靛蓝分类字 / 分类浅底", p.surface.chart.indigoDeep, p.surface.chart.indigoSoft, 3.0),
        Pair("绿色分类字 / 分类浅底", p.surface.chart.greenDeep, p.surface.chart.greenSoft, 3.0),
        Pair("琥珀分类字 / 分类浅底", p.surface.chart.amberDeep, p.surface.chart.amberSoft, 3.0),
        Pair("紫色分类字 / 分类浅底", p.surface.chart.purpleDeep, p.surface.chart.purpleSoft, 3.0),
        Pair("红色分类字 / 分类浅底", p.surface.chart.redDeep, p.surface.chart.redSoft, 3.0),
        // 小组件设置弹层的全屏预览：模拟桌面不跟主题，但上面的字要能读。
        Pair("预览标题 / 预览底(顶)", p.preview.previewInk, p.preview.previewBackdropTop, 4.5),
        Pair("预览标题 / 预览底(底)", p.preview.previewInk, p.preview.previewBackdropBottom, 4.5),
        Pair("预览次级字 / 预览底(顶)", p.preview.previewInkMuted, p.preview.previewBackdropTop, 4.5),
        Pair("预览说明字 / 预览底(底)", p.preview.previewInkFaint, p.preview.previewBackdropBottom, 4.5),
        Pair("预览按钮字 / 预览白按钮", p.preview.previewCtaInk, p.preview.previewInk, 4.5),
        Pair(
            "预览已添加字 / 已添加按钮底",
            p.preview.previewInkMuted,
            over(p.preview.previewCtaAddedBg, p.preview.previewBackdropBottom),
            4.5,
        ),
        // 登录页 / 首登引导自己的暖红族（#315）：表单、错误与按钮白字
        Pair("登录正文 / 登录页底", p.login.loginInk, p.login.loginPage, 4.5),
        Pair("登录次文字 / 登录页底", p.login.loginSub, p.login.loginPage, 4.5),
        Pair("登录正文 / 输入框底", p.login.loginInk, p.login.loginFieldBg, 4.5),
        Pair("登录错误字 / 登录页底", p.login.loginError, p.login.loginPage, 4.5),
        Pair("登录错误字 / 错误输入框底", p.login.loginError, p.login.loginErrorBg, 4.5),
        Pair("登录输入图标 / 输入框底", p.login.loginFieldGlyph, p.login.loginFieldBg, 3.0),
        Pair("登录按钮白字 / 登录主色深端", p.login.loginOnAccent, p.login.loginPrimaryEnd, 4.5),
        Pair("引导说明文字 / 须知底", p.login.loginSub, p.login.loginNoticeBg, 4.5),
        // 民大,Hehe 趣味小脸：白线在图标红底上必须过正文 4.5:1
        Pair("小脸白线 / 小脸红底", p.brand.mascotGlyph, p.brand.mascotBg, 4.5),
        // 小脸底色只做非文字图形块，必须能从页面底 / 卡片面上分辨
        Pair("小脸红底 / 页面底", p.brand.mascotBg, p.surface.page, 3.0),
        Pair("小脸红底 / 卡片面", p.brand.mascotBg, p.surface.card, 3.0),
    ) + courseTonePairs(p) + courseSurfacePairs(p) + supportingInkPairs(p) + dockReadingPairs(p) + disclosurePairs(p)

    /** 小字号的日期、时段、结果数量等不是装饰；在已使用的中性表面都可读。 */
    private fun supportingInkPairs(p: AppPalette): List<Pair> = listOf(
        Pair("辅助文字 / 页面底", p.surface.ink4, p.surface.page, 4.5),
        Pair("辅助文字 / 卡片面", p.surface.ink4, p.surface.card, 4.5),
        Pair("辅助文字 / 抬升面", p.surface.ink4, p.surface.raised, 4.5),
        Pair("辅助文字 / 日常大卡", p.surface.ink4, p.surface.hero, 4.5),
        Pair("辅助文字 / 中性选中底", p.surface.ink4, p.surface.sel, 4.5),
        Pair("辅助文字 / 格子底", p.surface.ink4, p.surface.cell, 4.5),
    )

    /**
     * 底栏衬底只保证文字区域，不假定折射取样一定来自白底或页面底。
     * 按完整 alpha 在最暗、最亮及品牌按钮底上合成；真实渲染仍须验证渐隐边缘
     * 不穿过文字，药丸的高光亦不会把文字区域变亮。
     */
    private fun dockReadingPairs(p: AppPalette): List<Pair> = listOf(
        "黑色内容" to Color.Black,
        "白色内容" to Color.White,
        "主色内容" to p.surface.primary,
        "页面内容" to p.surface.page,
    ).flatMap { (name, backdrop) ->
        val readingSurface = over(p.surface.glass.dockTextScrim, backdrop)
        listOf(
            Pair("底栏闲置文字 / 衬底（$name）", p.surface.navIdle, readingSurface, 4.5),
            Pair("底栏选中文字 / 衬底（$name）", p.surface.primaryInk, readingSurface, 4.5),
        )
    }

    /** 折角表达可进入或展开，不是装饰；非文字控件按 3:1 验中性面。 */
    private fun disclosurePairs(p: AppPalette): List<Pair> = listOf(
        Pair("折角 / 页面底", p.surface.chevron, p.surface.page, 3.0),
        Pair("折角 / 卡片面", p.surface.chevron, p.surface.card, 3.0),
        Pair("折角 / 抬升面", p.surface.chevron, p.surface.raised, 3.0),
        Pair("折角 / 日常大卡", p.surface.chevron, p.surface.hero, 3.0),
        Pair("折角 / 中性选中底", p.surface.chevron, p.surface.sel, 3.0),
        Pair("折角 / 格子底", p.surface.chevron, p.surface.cell, 3.0),
    )

    @Test
    fun `浅深两套旧折角都不可作为可见的交互指示`() {
        val light = Palettes.Light
        val dark = Palettes.Dark
        val oldLight = light.copy(surface = light.surface.copy(chevron = Color(0xFFC4CAD5)))
        val oldDark = dark.copy(surface = dark.surface.copy(chevron = Color(0xFF6B605E)))
        assertTrue(contrastViolations(disclosurePairs(oldLight)).any { "折角 / 卡片面" in it })
        assertTrue(contrastViolations(disclosurePairs(oldDark)).any { "折角 / 抬升面" in it })
    }

    @Test
    fun `旧辅助文字和缺失底栏衬底会触发新契约`() {
        val light = Palettes.Light
        val oldInk = light.copy(surface = light.surface.copy(ink4 = Color(0xFF7D8798)))
        assertTrue(contrastViolations(supportingInkPairs(oldInk)).any { "辅助文字 / 卡片面" in it })
        val dark = Palettes.Dark
        val oldDarkInk = dark.copy(surface = dark.surface.copy(ink4 = Color(0xFF948785)))
        assertTrue(contrastViolations(supportingInkPairs(oldDarkInk)).any { "辅助文字 / 抬升面" in it })
        val oldNav = light.copy(surface = light.surface.copy(navIdle = Color(0xFF9AA3B2)))
        assertTrue(contrastViolations(dockReadingPairs(oldNav)).any { "底栏闲置文字" in it })
        for (palette in listOf(light, dark)) {
            val noScrim = palette.copy(surface = palette.surface.copy(
                glass = palette.surface.glass.copy(dockTextScrim = Color.Transparent),
            ))
            assertTrue(contrastViolations(dockReadingPairs(noScrim)).any { "底栏选中文字" in it })
        }
    }

    /**
     * 课表协调暖色调色板（Spec #53）：每个色槽逐个验证，不是抽样。
     *
     * - 课程名 / 教师 / 教室文字压在课块底、底部落款条上都要过正文 4.5:1；
     * - 非本周淡化课块的描边不承载文字，按非文字 UI 元素 3:1，对格子底与课块底都验；
     * - 课程档案色条 / 校历圆点对页面底 3:1；
     * - 课块底色必须能从页面底上分辨出来（3:1 会过严，按相邻面 1.08:1 的最小区分度）。
     */
    private fun courseTonePairs(p: AppPalette): List<Pair> = p.schedule.courseTones.tones.flatMapIndexed { index, tone ->
        listOf(
            Pair("课块文字 / 课块底（色槽 $index）", tone.ink, tone.background, 4.5),
            Pair("课块文字 / 落款条底（色槽 $index）", tone.ink, tone.footer, 4.5),
            Pair("课块描边 / 格子底（色槽 $index）", tone.border, p.surface.cell, 3.0),
            Pair("课块描边 / 课块底（色槽 $index）", tone.border, tone.background, 3.0),
            Pair("课程色条 / 页面底（色槽 $index）", tone.swatch, p.surface.page, 3.0),
        )
    }

    /**
     * 进度抽屉与地图弹层里承载文字的语义色（#317）。
     */
    private fun courseSurfacePairs(p: AppPalette): List<Pair> = listOf(
        Pair("地图 chip 字 / chip 底", p.surface.ink2, p.schedule.mapChip, 4.5),
        Pair("地图 chip 选中字 / 选中底", p.status.onPrimary, p.schedule.mapChipSelected, 4.5),
        Pair("地图确认字 / 可用底", p.status.onPrimary, p.schedule.mapConfirm, 4.5),
        Pair("地图气泡字 / 气泡底", p.status.onPrimary, p.schedule.mapMarkerSelected, 4.5),
        Pair("未定徽标字 / 徽标底", p.surface.ink3, p.schedule.badgeIdle, 4.5),
    )

    /**
     * 只有深色才成立的对比度对（浅色是既有观感，spec 不改）。
     *
     * - 底部导航静态玻璃（H1）：API 26–32 没有液态玻璃，导航文字直接压在玻璃底板上。
     *   合成公式：`玻璃面 = over(barFill, page)`，前景（NavIdle / NavActive）再叠在
     *   玻璃面上；再叠一层 5% 白纱（`barVeil`）也一并验，避免契约只测了没上屏的底色。
     * - 图表分类填充上的 `onBlock`：浅色是旧观感（L5 已知欠账），深色是新值，必须达标。
     * - 开关关闭态轨道：浅色白滑块对 `#D6DBE3` 只有 1.39:1（L5 已记录），深色必须过。
     */
    private fun darkOnlyPairs(p: AppPalette): List<Pair> {
        val glassSurface = over(p.surface.glass.barFill, p.surface.page)
        val glassWithVeil = over(p.surface.glass.barVeil, glassSurface)
        // 真实叠层不止「页面底 + 纱」：选中项文字还压在药丸的白色渐变顶部；
        // 底栏是浮层，滚动内容（含品牌红主按钮）会从玻璃下面经过。两者都按
        // 最坏合成值进契约，避免 4.5 只在理想背景下成立。
        val pillTopSurface = over(p.surface.glass.pillFillTop, glassWithVeil)
        val glassOverPrimary = over(p.surface.glass.barFill, p.surface.primary)
        return listOf(
            Pair("导航闲置 / 静态玻璃", p.surface.navIdle, glassSurface, 4.5),
            Pair("导航选中 / 静态玻璃", p.surface.navActive, glassSurface, 4.5),
            Pair("导航闲置 / 静态玻璃(叠纱)", p.surface.navIdle, glassWithVeil, 4.5),
            Pair("导航选中 / 静态玻璃(叠纱)", p.surface.navActive, glassWithVeil, 4.5),
            Pair("导航选中 / 静态玻璃药丸顶部", p.surface.navActive, pillTopSurface, 4.5),
            Pair("导航闲置 / 静态玻璃压亮色内容", p.surface.navIdle, glassOverPrimary, 4.5),
            Pair("靛蓝块文字 / 靛蓝填充", p.surface.chart.onBlock, p.surface.chart.indigo, 4.5),
            Pair("绿色块文字 / 绿色填充", p.surface.chart.onBlock, p.surface.chart.green, 4.5),
            Pair("琥珀块文字 / 琥珀填充", p.surface.chart.onBlock, p.surface.chart.amber, 4.5),
            Pair("紫色块文字 / 紫色填充", p.surface.chart.onBlock, p.surface.chart.purple, 4.5),
            Pair("红色块文字 / 红色填充", p.surface.chart.onBlock, p.surface.chart.red, 4.5),
            Pair("开关旋钮 / 关态轨道", p.schedule.switchThumb, p.surface.switchTrackOff, 3.0),
        )
    }

    private fun contrastViolations(pairs: List<Pair>): List<String> = pairs.mapNotNull { pair ->
        val ratio = contrast(pair.foreground, pair.background)
        if (ratio + 1e-9 >= pair.minimum) {
            null
        } else {
            "%.2f:1 < %.1f:1  %s".format(ratio, pair.minimum, pair.label)
        }
    }

    @Test
    fun `浅色色板满足对比度契约`() {
        assertEquals(emptyList<String>(), contrastViolations(contractPairs(Palettes.Light)))
    }

    @Test
    fun `深色色板满足对比度契约`() {
        assertEquals(
            emptyList<String>(),
            contrastViolations(contractPairs(Palettes.Dark) + darkOnlyPairs(Palettes.Dark)),
        )
    }

    @Test
    fun `深色状态色在深色卡片面上不低于6_8比1`() {
        val dark = Palettes.Dark
        val statuses = listOf(
            "已签" to dark.status.ok,
            "可签" to dark.status.live,
            "要处理" to dark.status.warn,
            "失败" to dark.status.bad,
        )
        statuses.forEach { (label, color) ->
            val ratio = contrast(color, dark.surface.card)
            assertTrue("$label 在深色卡片面上只有 %.2f:1".format(ratio), ratio >= 6.8)
        }
    }

    @Test
    fun `深色图表分类色在卡片面上不低于3比1`() {
        // 浅色图表色是旧观感（例如浅绿 #2EBE86 对白卡只有 2.4:1），本票不改浅色；
        // 深色是新的一套值，必须自证「可区分、不刺眼」（#316 验收标准）。
        val dark = Palettes.Dark
        val series = listOf(
            "靛蓝" to dark.surface.chart.indigo,
            "绿" to dark.surface.chart.green,
            "琥珀" to dark.surface.chart.amber,
            "紫" to dark.surface.chart.purple,
            "红" to dark.surface.chart.red,
            "空闲大段" to dark.surface.chart.freeBig,
            "空闲短段" to dark.surface.chart.freeShort,
            "空闲碎片" to dark.surface.chart.freeFrag,
            "密度柱低档" to dark.surface.chart.indigoRamp0,
            "密度柱中档" to dark.surface.chart.indigoRamp1,
        )
        series.forEach { (label, color) ->
            val ratio = contrast(color, dark.surface.card)
            assertTrue("$label 在深色卡片面上只有 %.2f:1".format(ratio), ratio >= 3.0)
        }
        val weak = contrast(dark.surface.chart.weak, dark.surface.card)
        assertTrue("深色图表弱文字只有 %.2f:1".format(weak), weak >= 4.5)
    }

    @Test
    fun `深浅两套图表分类色是分开的值`() {
        // 防止深色图表偷懒复用浅色值：浅底 pill 压在深色卡片上会变成一块亮色。
        val light = Palettes.Light.surface.chart
        val dark = Palettes.Dark.surface.chart
        assertNotEquals(light.indigo, dark.indigo)
        assertNotEquals(light.greenSoft, dark.greenSoft)
        assertNotEquals(light.amberDeep, dark.amberDeep)
        assertNotEquals(light.track, dark.track)
        assertNotEquals(light.timelineBg, dark.timelineBg)
        assertNotEquals(light.onBlock, dark.onBlock)
    }

    @Test
    fun `注入不达标颜色时契约会红`() {
        // 把主色换成浅红：白字对比度掉到 3:1 以下，契约必须报出来。
        val broken = Palettes.Light.copy(
            surface = Palettes.Light.surface.copy(primary = Palettes.Light.surface.primarySoft30),
        )
        val violations = contrastViolations(contractPairs(broken))
        assertTrue("注入不达标主色后契约居然全绿：$violations", violations.isNotEmpty())
        assertTrue(
            "报错里没有指出主按钮白字：$violations",
            violations.any { "白字 / 主色" in it },
        )
    }

    @Test
    fun `注入不可读的失败按钮字色时契约会红`() {
        // 深色失败红是提亮档：把字色也设成提亮红本身，等于红字压红底。
        val broken = Palettes.Dark.copy(
            status = Palettes.Dark.status.copy(onBadFill = Palettes.Dark.status.badFill),
        )
        val violations = contrastViolations(contractPairs(broken))
        assertTrue("失败按钮字色不可读时契约居然全绿：$violations", violations.isNotEmpty())
        assertTrue(
            "报错里没有指出失败按钮字色：$violations",
            violations.any { "失败按钮字 / 失败按钮底" in it },
        )
    }

    @Test
    fun `注入不可读的轻提示字色时契约会红`() {
        // 深色轻提示若沿用浅色白字，或者字色退回主色填充，都必须被抓到。
        val broken = Palettes.Dark.copy(
            surface = Palettes.Dark.surface.copy(snackbarInk = Palettes.Dark.surface.snackbarSurface),
        )
        val violations = contrastViolations(contractPairs(broken))
        assertTrue("轻提示字色不可读时契约居然全绿：$violations", violations.isNotEmpty())
        assertTrue(
            "报错里没有指出轻提示正文：$violations",
            violations.any { "轻提示正文 / 轻提示底" in it },
        )
    }

    @Test
    fun `注入不达标的登录页颜色时契约会红`() {
        // #315 新增的登录页语义也要自证会红：正文色与页底同色时，契约必须报出来。
        val broken = Palettes.Light.copy(
            login = Palettes.Light.login.copy(loginInk = Palettes.Light.login.loginPage),
        )
        val violations = contrastViolations(contractPairs(broken))
        assertTrue("登录正文与页底同色后契约居然全绿：$violations", violations.isNotEmpty())
        assertTrue(
            "报错里没有指出登录正文：$violations",
            violations.any { "登录正文 / 登录页底" in it },
        )
    }

    @Test
    fun `注入不达标的深色静态玻璃时契约会红`() {
        // 深色若退回 42% 白玻璃，导航文字会掉到 2:1 以下——H1 的原始缺陷必须被这条拦住。
        val broken = Palettes.Dark.copy(
            surface = Palettes.Dark.surface.copy(
                glass = Palettes.Dark.surface.glass.copy(barFill = Palettes.Light.surface.glass.barFill),
            ),
        )
        val violations = contrastViolations(darkOnlyPairs(broken))
        assertTrue("深色静态玻璃退回白玻璃后契约居然全绿：$violations", violations.isNotEmpty())
        assertTrue(
            "报错里没有指出静态玻璃上的导航文字：$violations",
            violations.any { "静态玻璃" in it },
        )
    }

    @Test
    fun `注入过白的深色药丸高光时契约会红`() {
        // 选中项文字压在药丸渐变顶部：高光一旦回到接近纯白，选中字会掉到 4.5 以下。
        // 这条与下一条分别证明 R2-1 新增的两个真实叠层都真的在被守。
        val broken = Palettes.Dark.copy(
            surface = Palettes.Dark.surface.copy(
                glass = Palettes.Dark.surface.glass.copy(pillFillTop = Color(0xFFFFFFFF)),
            ),
        )
        val violations = contrastViolations(darkOnlyPairs(broken))
        assertTrue("药丸顶部高光过白后契约居然全绿：$violations", violations.isNotEmpty())
        assertTrue(
            "报错里没有指出药丸顶部的选中字：$violations",
            violations.any { "药丸顶部" in it },
        )
    }

    @Test
    fun `注入过透的深色玻璃时契约会红`() {
        // 底栏是浮层：玻璃太透时，品牌红主按钮从下面经过会把 NavIdle 的对比度拉低。
        val broken = Palettes.Dark.copy(
            surface = Palettes.Dark.surface.copy(
                glass = Palettes.Dark.surface.glass.copy(barFill = Color(0x26100E0F)),
            ),
        )
        val violations = contrastViolations(darkOnlyPairs(broken))
        assertTrue("玻璃透到压不住亮色内容后契约居然全绿：$violations", violations.isNotEmpty())
        assertTrue(
            "报错里没有指出玻璃压亮色内容时的闲置导航字：$violations",
            violations.any { "亮色内容" in it },
        )
    }

    @Test
    fun `深浅两套液态玻璃值完全相等`() {
        // 注释说「深浅同值，API 33+ 观感不变」：液态分支只在 API 33+ 生效，
        // 截图容易漏，值一旦只改了一套必须在这里红。
        val light = Palettes.Light.surface.glass
        val dark = Palettes.Dark.surface.glass
        assertEquals("liquidEdge 深浅漂移", light.liquidEdge, dark.liquidEdge)
        assertEquals("liquidVeil 深浅漂移", light.liquidVeil, dark.liquidVeil)
        assertEquals("liquidGlint 深浅漂移", light.liquidGlint, dark.liquidGlint)
        assertEquals("liquidPillFill 深浅漂移", light.liquidPillFill, dark.liquidPillFill)
        assertEquals("liquidPillEdge 深浅漂移", light.liquidPillEdge, dark.liquidPillEdge)
    }

    /**
     * 登录页的低对比是**已知且已写进 PR 的例外**（#315 记录、#320 验收定案）。
     *
     * spec #311 明确要求登录页保留 `#D84B47` / `#C63E3B` / `#DF5852` 这套暖红，
     * 所以 #320 不改值，只把实测比值钉在这里：
     *  - 按钮渐变亮端 `loginPrimaryStart` 配白字 ≈ 3.71:1；
     *  - 按钮实底 `loginAccent` 配白字 ≈ 4.19:1（现有契约只测了深端 `loginPrimaryEnd`）；
     *  - 浅色占位符 `loginPlaceholder` 对输入框底 `loginFieldBg` ≈ 2.29:1；
     *  - 深色占位符对**聚焦**输入框底 ≈ 4.16:1（#320 验收时补记，spec 未涉及）。
     *
     * 这些值一旦被改动（修好或改坏），这条测试都会红：修好要先改 spec #311 的色值，
     * 改坏要先解释为什么；例外不允许悄悄漂移。
     */
    @Test
    fun `登录页低对比是已记录的例外`() {
        data class KnownException(
            val label: String,
            val foreground: Color,
            val background: Color,
            val ratio: Double,
        )

        val exceptions = listOf(
            KnownException(
                "按钮渐变亮端 / 白字",
                Palettes.Light.login.loginPrimaryStart,
                Palettes.Light.login.loginOnAccent,
                3.71,
            ),
            KnownException(
                "按钮实底 / 白字",
                Palettes.Light.login.loginAccent,
                Palettes.Light.login.loginOnAccent,
                4.19,
            ),
            KnownException(
                "浅色占位符 / 输入框底",
                Palettes.Light.login.loginPlaceholder,
                Palettes.Light.login.loginFieldBg,
                2.29,
            ),
            KnownException(
                "深色占位符 / 聚焦输入框底",
                Palettes.Dark.login.loginPlaceholder,
                Palettes.Dark.login.loginFieldFocusBg,
                4.16,
            ),
        )
        exceptions.forEach { item ->
            val ratio = contrast(item.foreground, item.background)
            assertEquals(
                "${item.label} 的实测比值变了；要改请先同步 spec #311 与 PR 里的例外记录",
                item.ratio,
                ratio,
                0.01,
            )
            assertTrue(
                "${item.label} 意外达标了（%.2f:1）：如果这是修好的结果，请同步 spec #311 并删掉这条例外".format(ratio),
                ratio < 4.5,
            )
        }
    }

    @Test
    fun `首页大卡底色钉在三档语义值`() {
        // #311 颜色修订：日常/等待/轮询一律暖中性灰，只有「要处理」用琥珀、
        // 「失败」用浅红。`heroLive`（浅蓝大卡）已从色板删除——这条测试引用不到它，
        // 编译期即可确认语义不存在。
        assertEquals("浅色日常大卡", Color(0xFFF7F5F3), Palettes.Light.surface.hero)
        assertEquals("深色日常大卡", Color(0xFF221D1D), Palettes.Dark.surface.hero)
        assertEquals("浅色要处理底", Color(0xFFFDF3E3), Palettes.Light.status.heroWarn)
        assertEquals("深色要处理底", Color(0x1FF2B45C), Palettes.Dark.status.heroWarn)
        assertEquals("浅色失败底", Color(0xFFFBEEED), Palettes.Light.status.heroBad)
        assertEquals("深色失败底", Color(0x1FF08A80), Palettes.Dark.status.heroBad)
        // 日常大卡不能退回旧蓝色体系的浅蓝（#E9F0FD 就是被删掉的 heroLive）。
        assertNotEquals(Color(0xFFE9F0FD), Palettes.Light.surface.hero)
        assertNotEquals(Color(0x1F8AB4F8), Palettes.Dark.surface.hero)
    }

    @Test
    fun `课表协调暖色调色板每套有六到八组且深浅值不同`() {
        val light = Palettes.Light.schedule.courseTones.tones
        val dark = Palettes.Dark.schedule.courseTones.tones
        assertTrue("浅色色槽应在 6–8 组：${light.size}", light.size in 6..8)
        assertEquals("深浅两套色槽数量一致，保证同一门课换主题仍落在同一槽", light.size, dark.size)
        light.indices.forEach { index ->
            assertNotEquals("色槽 $index 深浅底色不能相同", light[index].background, dark[index].background)
            assertNotEquals("色槽 $index 深色不能用浅色字色", light[index].ink, dark[index].ink)
        }
        // 相邻色槽底色必须能区分，避免「看着像同一块颜色」。
        light.indices.forEach { index ->
            val next = (index + 1) % light.size
            assertNotEquals("相邻色槽 $index / $next 底色重复", light[index].background, light[next].background)
        }
    }

    @Test
    fun `同一门课跨周与别名变体落在同一色槽`() {
        val palette = Palettes.Light.schedule.courseTones
        val slot = courseToneSlot("高等数学（上）", palette.tones.size)
        assertEquals(slot, courseToneSlot("高等数学（上）(13)", palette.tones.size))
        assertEquals(slot, courseToneSlot("高等数学（上）Ⅰ", palette.tones.size))
        assertEquals("同名列并不漂移", slot, courseToneSlot("高等数学（上）", palette.tones.size))
        assertEquals("非法色槽数回退 0", 0, courseToneSlot("高等数学（上）", 0))
        assertEquals(palette.tones[slot], palette.toneFor("高等数学（上）(13)"))
    }

    @Test
    fun `注入不可读的课表色槽时契约会红`() {
        val brokenTone = Palettes.Light.schedule.courseTones.tones.first().copy(
            ink = Palettes.Light.schedule.courseTones.tones.first().background,
        )
        val broken = Palettes.Light.copy(
            schedule = Palettes.Light.schedule.copy(
                courseTones = Palettes.Light.schedule.courseTones.copy(
                    tones = listOf(brokenTone) + Palettes.Light.schedule.courseTones.tones.drop(1),
                ),
            ),
        )
        val violations = contrastViolations(contractPairs(broken))
        assertTrue("注入同色字/底后契约居然全绿：$violations", violations.isNotEmpty())
        assertTrue(
            "报错里没有指出课块文字：$violations",
            violations.any { "课块文字 / 课块底" in it },
        )
    }

    @Test
    fun `深浅两套是分开保存的值`() {
        // 防止有人把 Dark 写成 Light 的别名，让「深色值先由测试使用」变成一句空话。
        assertNotEquals(Palettes.Light.surface.page, Palettes.Dark.surface.page)
        assertNotEquals(Palettes.Light.surface.card, Palettes.Dark.surface.card)
        assertNotEquals(Palettes.Light.surface.ink, Palettes.Dark.surface.ink)
        assertNotEquals(Palettes.Light.surface.navActive, Palettes.Dark.surface.navActive)
        // #315 新增的登录页语义同样必须两套都有值，不能只加浅色。
        assertNotEquals(Palettes.Light.login.loginPage, Palettes.Dark.login.loginPage)
        assertNotEquals(Palettes.Light.login.loginFieldBg, Palettes.Dark.login.loginFieldBg)
        assertNotEquals(Palettes.Light.login.loginError, Palettes.Dark.login.loginError)
        assertEquals(
            "主色填充在两套里都保持品牌红",
            Palettes.Light.surface.primary,
            Palettes.Dark.surface.primary,
        )
    }

    /**
     * 通过 [AppColors] / [SwunColors] 门面暴露的全部颜色快照（Characterization Pin）。
     *
     * 深浅两套逐个颜色取 ARGB，按固定顺序拼成确定性字符串再取 SHA-256：色板内部
     * 如何分组都可以改，但门面名与每个颜色值必须逐位不变。任何一格漂移都会让哈希改变。
     * 本轮可读性调整只改 Ink4 / NavIdle / Chevron 并新增 Glass.dockTextScrim，已逐项核对旧/新快照，
     * 其余 209 个原有语义色值不变；下列哈希钉住经明确调整后的基线。
     */
    private fun facadeSnapshot(palette: AppPalette): String {
        val previous = Palettes.current
        Palettes.current = palette
        try {
            val entries = buildList {
                add("AppColors.Page" to AppColors.Page)
                add("AppColors.Card" to AppColors.Card)
                add("AppColors.Raised" to AppColors.Raised)
                add("AppColors.Ink" to AppColors.Ink)
                add("AppColors.Ink2" to AppColors.Ink2)
                add("AppColors.Ink3" to AppColors.Ink3)
                add("AppColors.Ink4" to AppColors.Ink4)
                add("AppColors.Ink5" to AppColors.Ink5)
                add("AppColors.Line" to AppColors.Line)
                add("AppColors.Sel" to AppColors.Sel)
                add("AppColors.PressRipple" to AppColors.PressRipple)
                add("AppColors.Shadow" to AppColors.Shadow)
                add("AppColors.CardShadowAmbient" to AppColors.CardShadowAmbient)
                add("AppColors.CardShadowSpot" to AppColors.CardShadowSpot)
                add("AppColors.CardShadowBase" to AppColors.CardShadowBase)
                add("AppColors.Primary" to AppColors.Primary)
                add("AppColors.PrimaryPressed" to AppColors.PrimaryPressed)
                add("AppColors.PrimaryInk" to AppColors.PrimaryInk)
                add("AppColors.PrimaryDeep" to AppColors.PrimaryDeep)
                add("AppColors.PrimarySoft" to AppColors.PrimarySoft)
                add("AppColors.PrimarySoft30" to AppColors.PrimarySoft30)
                add("AppColors.PrimarySoft50" to AppColors.PrimarySoft50)
                add("AppColors.Ok" to AppColors.Ok)
                add("AppColors.OkInk" to AppColors.OkInk)
                add("AppColors.OkBg" to AppColors.OkBg)
                add("AppColors.Live" to AppColors.Live)
                add("AppColors.LiveInk" to AppColors.LiveInk)
                add("AppColors.LiveBg" to AppColors.LiveBg)
                add("AppColors.Warn" to AppColors.Warn)
                add("AppColors.WarnInk" to AppColors.WarnInk)
                add("AppColors.WarnBg" to AppColors.WarnBg)
                add("AppColors.WarnDot" to AppColors.WarnDot)
                add("AppColors.Bad" to AppColors.Bad)
                add("AppColors.BadInk" to AppColors.BadInk)
                add("AppColors.BadBg" to AppColors.BadBg)
                add("AppColors.Hero" to AppColors.Hero)
                add("AppColors.HeroWarn" to AppColors.HeroWarn)
                add("AppColors.HeroBad" to AppColors.HeroBad)
                add("AppColors.Today" to AppColors.Today)
                add("AppColors.Term" to AppColors.Term)
                add("AppColors.NavIdle" to AppColors.NavIdle)
                add("AppColors.NavActive" to AppColors.NavActive)
                add("AppColors.Now" to AppColors.Now)
                add("AppColors.NowInk" to AppColors.NowInk)
                add("AppColors.BarcodeCanvas" to AppColors.BarcodeCanvas)
                add("AppColors.BarcodeInk" to AppColors.BarcodeInk)
                add("AppColors.BarcodeInkMuted" to AppColors.BarcodeInkMuted)
                add("AppColors.BarcodeBadInk" to AppColors.BarcodeBadInk)
                add("AppColors.Cell" to AppColors.Cell)
                add("AppColors.Chevron" to AppColors.Chevron)
                add("AppColors.CardLine" to AppColors.CardLine)
                add("AppColors.CardBorder" to AppColors.CardBorder)
                add("AppColors.IconChip" to AppColors.IconChip)
                add("AppColors.DarkButton" to AppColors.DarkButton)
                add("AppColors.OnDarkSurface" to AppColors.OnDarkSurface)
                add("AppColors.SpotlightRing" to AppColors.SpotlightRing)
                add("AppColors.SpotlightScrim" to AppColors.SpotlightScrim)
                add("AppColors.SnackbarSurface" to AppColors.SnackbarSurface)
                add("AppColors.SnackbarInk" to AppColors.SnackbarInk)
                add("AppColors.SnackbarAction" to AppColors.SnackbarAction)
                add("AppColors.OnPrimary" to AppColors.OnPrimary)
                add("AppColors.BadFill" to AppColors.BadFill)
                add("AppColors.OnBadFill" to AppColors.OnBadFill)
                add("AppColors.PageDotIdle" to AppColors.PageDotIdle)
                add("AppColors.HeroTrack" to AppColors.HeroTrack)
                add("AppColors.HeroDivider" to AppColors.HeroDivider)
                add("AppColors.SwitchOn" to AppColors.SwitchOn)
                add("AppColors.SwitchTrackOff" to AppColors.SwitchTrackOff)
                add("AppColors.SwitchThumb" to AppColors.SwitchThumb)
                add("AppColors.TodayRail" to AppColors.TodayRail)
                add("AppColors.TodayNodeRing" to AppColors.TodayNodeRing)
                add("AppColors.Scrim" to AppColors.Scrim)
                add("AppColors.PreviewBackdropTop" to AppColors.PreviewBackdropTop)
                add("AppColors.PreviewBackdropMid" to AppColors.PreviewBackdropMid)
                add("AppColors.PreviewBackdropBottom" to AppColors.PreviewBackdropBottom)
                add("AppColors.PreviewInk" to AppColors.PreviewInk)
                add("AppColors.PreviewInkMuted" to AppColors.PreviewInkMuted)
                add("AppColors.PreviewInkFaint" to AppColors.PreviewInkFaint)
                add("AppColors.PreviewChip" to AppColors.PreviewChip)
                add("AppColors.PreviewTile" to AppColors.PreviewTile)
                add("AppColors.PreviewCtaInk" to AppColors.PreviewCtaInk)
                add("AppColors.PreviewCtaAddedBg" to AppColors.PreviewCtaAddedBg)
                add("AppColors.Track" to AppColors.Track)
                add("AppColors.TrackFill" to AppColors.TrackFill)
                add("AppColors.BadgeIdle" to AppColors.BadgeIdle)
                add("AppColors.TimelineRail" to AppColors.TimelineRail)
                add("AppColors.MapCanvas" to AppColors.MapCanvas)
                add("AppColors.MapChip" to AppColors.MapChip)
                add("AppColors.MapChipSelected" to AppColors.MapChipSelected)
                add("AppColors.MapMarkerRing" to AppColors.MapMarkerRing)
                add("AppColors.MapMarkerDot" to AppColors.MapMarkerDot)
                add("AppColors.MapMarkerSelected" to AppColors.MapMarkerSelected)
                add("AppColors.MapMarkerSelectedDot" to AppColors.MapMarkerSelectedDot)
                add("AppColors.MapConfirm" to AppColors.MapConfirm)
                add("AppColors.MapConfirmDisabled" to AppColors.MapConfirmDisabled)
                add("AppColors.MascotBg" to AppColors.MascotBg)
                add("AppColors.MascotGlyph" to AppColors.MascotGlyph)
                add("AppColors.Chart.indigo" to AppColors.Chart.indigo)
                add("AppColors.Chart.indigoSoft" to AppColors.Chart.indigoSoft)
                add("AppColors.Chart.indigoDeep" to AppColors.Chart.indigoDeep)
                add("AppColors.Chart.green" to AppColors.Chart.green)
                add("AppColors.Chart.greenSoft" to AppColors.Chart.greenSoft)
                add("AppColors.Chart.greenDeep" to AppColors.Chart.greenDeep)
                add("AppColors.Chart.amber" to AppColors.Chart.amber)
                add("AppColors.Chart.amberSoft" to AppColors.Chart.amberSoft)
                add("AppColors.Chart.amberDeep" to AppColors.Chart.amberDeep)
                add("AppColors.Chart.purple" to AppColors.Chart.purple)
                add("AppColors.Chart.purpleSoft" to AppColors.Chart.purpleSoft)
                add("AppColors.Chart.purpleDeep" to AppColors.Chart.purpleDeep)
                add("AppColors.Chart.red" to AppColors.Chart.red)
                add("AppColors.Chart.redSoft" to AppColors.Chart.redSoft)
                add("AppColors.Chart.redDeep" to AppColors.Chart.redDeep)
                add("AppColors.Chart.ink" to AppColors.Chart.ink)
                add("AppColors.Chart.sub" to AppColors.Chart.sub)
                add("AppColors.Chart.weak" to AppColors.Chart.weak)
                add("AppColors.Chart.track" to AppColors.Chart.track)
                add("AppColors.Chart.zero" to AppColors.Chart.zero)
                add("AppColors.Chart.alt" to AppColors.Chart.alt)
                add("AppColors.Chart.legendOff" to AppColors.Chart.legendOff)
                add("AppColors.Chart.busy" to AppColors.Chart.busy)
                add("AppColors.Chart.freeBig" to AppColors.Chart.freeBig)
                add("AppColors.Chart.freeShort" to AppColors.Chart.freeShort)
                add("AppColors.Chart.freeFrag" to AppColors.Chart.freeFrag)
                add("AppColors.Chart.indigoRamp0" to AppColors.Chart.indigoRamp0)
                add("AppColors.Chart.indigoRamp1" to AppColors.Chart.indigoRamp1)
                add("AppColors.Chart.heatStart" to AppColors.Chart.heatStart)
                add("AppColors.Chart.heatEnd" to AppColors.Chart.heatEnd)
                add("AppColors.Chart.knob" to AppColors.Chart.knob)
                add("AppColors.Chart.onBlock" to AppColors.Chart.onBlock)
                add("AppColors.Chart.cellEmpty" to AppColors.Chart.cellEmpty)
                add("AppColors.Chart.timelineBg" to AppColors.Chart.timelineBg)
                add("AppColors.Chart.border" to AppColors.Chart.border)
                add("AppColors.Glass.barFill" to AppColors.Glass.barFill)
                add("AppColors.Glass.dockTextScrim" to AppColors.Glass.dockTextScrim)
                add("AppColors.Glass.barEdge" to AppColors.Glass.barEdge)
                add("AppColors.Glass.barShadow" to AppColors.Glass.barShadow)
                add("AppColors.Glass.barVeil" to AppColors.Glass.barVeil)
                add("AppColors.Glass.barGlint" to AppColors.Glass.barGlint)
                add("AppColors.Glass.barInsetTop" to AppColors.Glass.barInsetTop)
                add("AppColors.Glass.barInsetBottom" to AppColors.Glass.barInsetBottom)
                add("AppColors.Glass.pressHighlight" to AppColors.Glass.pressHighlight)
                add("AppColors.Glass.pillFillTop" to AppColors.Glass.pillFillTop)
                add("AppColors.Glass.pillFillBottom" to AppColors.Glass.pillFillBottom)
                add("AppColors.Glass.pillEdge" to AppColors.Glass.pillEdge)
                add("AppColors.Glass.pillShadow" to AppColors.Glass.pillShadow)
                add("AppColors.Glass.pillInsetTop" to AppColors.Glass.pillInsetTop)
                add("AppColors.Glass.pillInsetBottom" to AppColors.Glass.pillInsetBottom)
                add("AppColors.Glass.liquidEdge" to AppColors.Glass.liquidEdge)
                add("AppColors.Glass.liquidVeil" to AppColors.Glass.liquidVeil)
                add("AppColors.Glass.liquidGlint" to AppColors.Glass.liquidGlint)
                add("AppColors.Glass.liquidPillFill" to AppColors.Glass.liquidPillFill)
                add("AppColors.Glass.liquidPillEdge" to AppColors.Glass.liquidPillEdge)
                AppColors.CourseTones.tones.forEachIndexed { index, tone ->
                    add("AppColors.CourseTones[$index].background" to tone.background)
                    add("AppColors.CourseTones[$index].ink" to tone.ink)
                    add("AppColors.CourseTones[$index].footer" to tone.footer)
                    add("AppColors.CourseTones[$index].border" to tone.border)
                    add("AppColors.CourseTones[$index].swatch" to tone.swatch)
                }
                add("SwunColors.Bg" to SwunColors.Bg)
                add("SwunColors.Surface" to SwunColors.Surface)
                add("SwunColors.Ink" to SwunColors.Ink)
                add("SwunColors.Sub" to SwunColors.Sub)
                add("SwunColors.Placeholder" to SwunColors.Placeholder)
                add("SwunColors.Line" to SwunColors.Line)
                add("SwunColors.Accent" to SwunColors.Accent)
                add("SwunColors.AccentDeep" to SwunColors.AccentDeep)
                add("SwunColors.AccentSoft" to SwunColors.AccentSoft)
                add("SwunColors.PrimaryStart" to SwunColors.PrimaryStart)
                add("SwunColors.PrimaryEnd" to SwunColors.PrimaryEnd)
                add("SwunColors.Page" to SwunColors.Page)
                add("SwunColors.OnAccent" to SwunColors.OnAccent)
                add("SwunColors.FieldBg" to SwunColors.FieldBg)
                add("SwunColors.FieldFocusBg" to SwunColors.FieldFocusBg)
                add("SwunColors.FieldGlyph" to SwunColors.FieldGlyph)
                add("SwunColors.Error" to SwunColors.Error)
                add("SwunColors.ErrorBg" to SwunColors.ErrorBg)
                add("SwunColors.EyePressedBg" to SwunColors.EyePressedBg)
                add("SwunColors.BackInk" to SwunColors.BackInk)
                add("SwunColors.DisabledBg" to SwunColors.DisabledBg)
                add("SwunColors.DisabledInk" to SwunColors.DisabledInk)
                add("SwunColors.CardMuted" to SwunColors.CardMuted)
                add("SwunColors.NoticeBg" to SwunColors.NoticeBg)
                add("SwunColors.MascotBg" to SwunColors.MascotBg)
                add("SwunColors.MascotGlyph" to SwunColors.MascotGlyph)
            }
            return entries.joinToString("\n") { (name, color) -> "$name=${color.value.toString(16)}" }
        } finally {
            Palettes.current = previous
        }
    }

    private fun sha256(text: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    @Test
    fun `浅色与深色门面颜色值快照逐位不变`() {
        val light = facadeSnapshot(Palettes.Light)
        val dark = facadeSnapshot(Palettes.Dark)
        assertEquals(213, light.lines().size)
        assertEquals(213, dark.lines().size)
        assertEquals("浅色门面色板快照漂移：AppColors / SwunColors 的颜色值必须与基线逐位一致", "8ffdff64c827f733d72bbf96d038966bdbdaf9a03331aa7d8a2f8102f745440a", sha256(light))
        assertEquals("深色门面色板快照漂移：AppColors / SwunColors 的颜色值必须与基线逐位一致", "a3ac2f91bcf2c2c990523aa892ccc3dcf9c972c21b9771b530df0112da815c97", sha256(dark))
    }
}
