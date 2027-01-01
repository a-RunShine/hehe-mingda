package edu.swun.aci.app.ui.app

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color

/**
 * 语义色板：全 App **唯一**的颜色来源（#311 / #312）。
 *
 * 页面只引用语义名（页面底 / 卡片面 / 主色 / 已签 …），不写十六进制，也不判断
 * 「现在是不是深色」。深浅两套值都放在这里；#314 起由 [AppThemeHost] 按
 * 「外观设置 × 系统深浅」切 [Palettes.current]，页面读取点会自动重组。
 *
 * 登录页 / 首登引导的暖红是**独立语义**（`login*` 一族），不与主界面主色共用值：
 * 登录页保留 `#D84B47` 系，主界面用 `#CD4843`。
 *
 * 颜色常量只允许出现在本文件；页面出现品牌红外露由
 * `tests/test_android_color_module.py` 守门。
 */
data class AppPalette(
    // 基础表面、文字、主色、导航、中性控件、图表与玻璃底：页面最常用的骨架色。
    val surface: SurfacePalette,
    // 语义状态四组（已签 / 可签 / 要处理 / 失败）、hero 异常底与主按钮前景字。
    val status: StatusPalette,
    // 首页时间轴、开关、进度轨、课表色槽与地图选点。
    val schedule: SchedulePalette,
    // 登录页暖红族、登录表单与冷启动层：与主界面品牌红分开。
    val login: LoginPalette,
    // 桌面小组件设置弹层的全屏预览：模拟手机桌面，不跟 App 主题。
    val preview: PreviewPalette,
    // 民大,Hehe 趣味小脸的红底与白线。
    val brand: BrandPalette,
) {
    // 当前时段强调（#311 颜色修订二）
    // 这两个是派生别名，不是新的构造参数：`Color` 在 JVM 上占 2 个参数槽，
    // 构造参数已按业务区域收进子色板，这两个语义名仍只做转发，不再新增字段。
    // 值仍只有一处定义：品牌红仍由 surface.navActive / surface.primaryInk 承载。

    /** 今日课表「进行中」的描边 / 圆点 / 时间轴节点：与导航选中同一档品牌红（浅 #CD4843 / 深 #E47974）。 */
    val now: Color get() = surface.navActive

    /** 同一行的 12sp 状态文字：浅色比描边深一档（#B33C38），深色 #E47974。 */
    val nowInk: Color get() = surface.primaryInk

    /**
     * 身份码条码区的纯白底：驿站出库设备识别屏幕条码需要绝对白，**不跟深浅主题走**。
     *
     * 做成派生属性而不是构造参数：色板按业务区域收进子色板后仍受 JVM 参数槽上限
     * 约束（见 `tests/test_android_color_module.py`），静态白没有必须新增字段的理由。
     */
    val barcodeCanvas: Color get() = Color.White

    /**
     * 纯白条码底上的固定深墨三档：正文 / 次级说明 / 失败提示。
     *
     * 纯白底不跟主题，压在上面的字也不能跟主题——深色那套浅墨字
     * （`ink` / `ink3` / `badInk`）在纯白上对比度不够。取值与浅色三档一致，
     * 同样做成派生属性，不占构造参数槽。
     */
    val barcodeInk: Color get() = Color(0xFF101318)
    val barcodeInkMuted: Color get() = Color(0xFF626C7C)
    val barcodeBadInk: Color get() = Color(0xFF7D2018)

    /**
     * 一卡通预设卡面渐变色（派生属性，不占构造参数槽）。
     * 经典民大红直接复用 `surface.primary` / `surface.primaryDeep`，其余四款在浅深模式下
     * 都保持稳定的实体卡质感，不随文字墨色反转。
     */
    val ecardAmberStart: Color get() = Color(0xFFD99A4E)
    val ecardAmberEnd: Color get() = Color(0xFF9C5D24)
    val ecardCeladonStart: Color get() = Color(0xFF5FA59A)
    val ecardCeladonEnd: Color get() = Color(0xFF2D6A68)
    val ecardDuskStart: Color get() = Color(0xFF4A6FA5)
    val ecardDuskEnd: Color get() = Color(0xFF1F3354)
    val ecardInkStart: Color get() = Color(0xFF3E424A)
    val ecardInkEnd: Color get() = Color(0xFF1E2026)
}

/** 基础表面、文字、主色、导航、中性控件、图表与玻璃底：页面最常用的骨架色。 */
data class SurfacePalette(
    // 面与线
    /** 页面底色。 */
    val page: Color,
    val seatWorkspace: Color,
    val seatTicketHead: Color,
    val seatTicketSeparator: Color,
    /** 卡片面。 */
    val card: Color,
    /** 抬升面（弹层、选中容器之上再抬一层）。 */
    val raised: Color,
    /** 分割线。 */
    val line: Color,
    /** 弹层外投影色；深色下用更深的黑，避免影子糊在暖灰底上。 */
    val shadow: Color,
    /** 卡片投影的环境光（`Modifier.shadow` 的 ambient）。 */
    val cardShadowAmbient: Color,
    /** 卡片投影的主投影（`Modifier.shadow` 的 spot）。 */
    val cardShadowSpot: Color,
    /** 三层投影的基色：每层只改 alpha，RGB 不随层变。 */
    val cardShadowBase: Color,
    /** 中性选中底（头像底、分组底）。 */
    val sel: Color,
    /** 列表行按压涟漪色（#41）：贴合圆角边界的浅墨 / 深色下的浅白。 */
    val pressRipple: Color,
    // 五档墨色
    val ink: Color,
    val ink2: Color,
    val ink3: Color,
    /** 可读的辅助文字 / 日期 / 计数，在中性表面仍须达到 4.5:1。 */
    val ink4: Color,
    /** 最弱装饰或不可用提示档，不用于解释当前业务状态的正文。 */
    val ink5: Color,
    // 主色族：交互、选中、链接、进度
    /** 主色填充：按钮底 / 大色块 / 选中态。 */
    val primary: Color,
    /** 主色按下态。 */
    val primaryPressed: Color,
    /** 主色小字 / 链接（浅色下比填充更深，深色下是提亮档）。 */
    val primaryInk: Color,
    /** 更深一档主色，用于小字与图表深端。 */
    val primaryDeep: Color,
    /** 主色浅底（大色块 / 选中容器），不做小字背景。 */
    val primarySoft: Color,
    /** 主色 30% 浅档：图表。 */
    val primarySoft30: Color,
    /** 主色 50% 浅档：图表。 */
    val primarySoft50: Color,
    /** 「今天」标记点，只做标记，不承载小字。 */
    val todayMark: Color,
    /** 首页大卡日常态。 */
    val hero: Color,
    // 导航
    val navIdle: Color,
    val navActive: Color,
    // 其它中性
    val cell: Color,
    /** 可进入 / 可展开的非文字交互指示；在中性表面上至少 3:1。 */
    val chevron: Color,
    val iconChip: Color,
    /** 深色块（引导气泡等），不是主按钮。 */
    val darkSurface: Color,
    /** 深色块上的文字（引导气泡标题 / 正文 / 按钮）。两套都是浅色。 */
    val onDarkSurface: Color,
    /** 聚光灯洞口描边，画在遮罩上。 */
    val spotlightRing: Color,
    /** 聚光灯整屏压暗：比普通弹层更重，浓度由引导层自己的动画决定。 */
    val spotlightScrim: Color,
    /** 轻提示底。浅色是深墨块，深色是抬升面。 */
    val snackbarSurface: Color,
    /** 轻提示正文。 */
    val snackbarInk: Color,
    /** 轻提示动作文字。 */
    val snackbarAction: Color,
    val term: Color,
    /** 卡片描边：自带 alpha，禁止再 `.copy(alpha = …)`。 */
    val cardLine: Color,
    /** 深色下给没有描边的卡片补一圈轮廓；浅色为透明，不改变原观感。 */
    val cardBorder: Color,
    // 控件与弹层
    /** 开关未选中轨道。 */
    val switchTrackOff: Color,
    /** 弹层遮罩：自带 alpha，禁止再 `.copy(alpha = …)`。 */
    val scrim: Color,
    // 洞察卡与图表分类色
    val chart: ChartPalette,
    /**
     * 底部导航玻璃（#311 H1）：底板、高光、描边、阴影。
     *
     * API 33+ 走液态玻璃（采样背板后叠加），API 26–32 走静态玻璃（本组值直接上色）。
     * 两套都要给值；静态玻璃在深色下必须是深玻璃，否则 42% 白会在暖深底上合成一条
     * 浅灰条，导航文字读不出来。
     */
    val glass: GlassPalette,
)

/** 语义状态四组（已签 / 可签 / 要处理 / 失败）、hero 异常底与主按钮前景字。 */
data class StatusPalette(
    // 状态四组：语义固定，不随品牌色变
    /** 已签 / 正常。 */
    val ok: Color,
    val okInk: Color,
    val okBg: Color,
    /** 可签时段内。 */
    val live: Color,
    val liveInk: Color,
    val liveBg: Color,
    /** 要处理。 */
    val warn: Color,
    val warnInk: Color,
    val warnBg: Color,
    val warnDot: Color,
    /** 失败。 */
    val bad: Color,
    val badInk: Color,
    val badBg: Color,
    // hero 三档底色：只有失败 / 要处理用状态底色，其余用中性 [hero]
    val heroWarn: Color,
    val heroBad: Color,
    // 主色底上的字
    /** 主色填充上的文字（主按钮、hero 补救按钮）。两套都是白字。 */
    val onPrimary: Color,
    /** 失败按钮的填充色与它上面的文字：深色下换成提亮红 + 深字，白字在浅红上读不清。 */
    val badFill: Color,
    val onBadFill: Color,
)

/** 首页时间轴、开关、进度轨、课表色槽与地图选点。 */
data class SchedulePalette(
    // 首页控件与时间轴（#316）
    /** 轮播页码点：未选中。 */
    val pageDotIdle: Color,
    /** hero 今日进度条的未开始段。 */
    val heroTrack: Color,
    /** hero 底部证据行的分隔线。 */
    val heroDivider: Color,
    /** 值守开关：开 / 关轨道与旋钮；关态复用 [switchTrackOff]。 */
    val switchOn: Color,
    val switchThumb: Color,
    /** 今日课表的竖线与未开始节点描边。 */
    val todayRail: Color,
    val todayNodeRing: Color,
    // 课表 / 进度 / 地图（#317）
    /** 进度轨底（时间轴底这类中性轨道）。 */
    val track: Color,
    /** 进度轨未填充段。 */
    val trackFill: Color,
    /** 未定状态的中性徽标底。 */
    val badgeIdle: Color,
    /** 时间轴导轨。 */
    val timelineRail: Color,
    /** 课表课块的协调暖色调色板（浅色 / 深色各一套）。 */
    val courseTones: CourseTonalPalette,
    /** 地图视图框底（底图未铺满或缺失时可见）。 */
    val mapCanvas: Color,
    /** 地图楼栋 chip（未选中）底。 */
    val mapChip: Color,
    /** 地图楼栋 chip（选中）底。 */
    val mapChipSelected: Color,
    /**
     * 地图选点：未选中标记外圈。
     *
     * 底图本身不跟主题换（始终是同一张校园图），所以标记与气泡的深浅两套值相同；
     * 这里仍给两套显式值，避免「深色回退成浅色」的隐式兜底。
     */
    val mapMarkerRing: Color,
    /** 地图选点：未选中标记圆心。 */
    val mapMarkerDot: Color,
    /** 地图选点：选中标记外圈、选中气泡与气泡尖。 */
    val mapMarkerSelected: Color,
    /** 地图选点：选中标记圆心。 */
    val mapMarkerSelectedDot: Color,
    /** 地图确认按钮可用底。 */
    val mapConfirm: Color,
    /** 地图确认按钮不可用底。 */
    val mapConfirmDisabled: Color,
)

/** 登录页暖红族、登录表单与冷启动层：与主界面品牌红分开。 */
data class LoginPalette(
    // 登录页自己的暖红族（与主界面主色分开）
    val loginBg: Color,
    val loginSurface: Color,
    val loginInk: Color,
    val loginSub: Color,
    val loginPlaceholder: Color,
    val loginLine: Color,
    val loginAccent: Color,
    val loginAccentDeep: Color,
    /** 登录页主色 9% 底：自带 alpha，禁止再 `.copy(alpha = …)`。 */
    val accentSoft: Color,
    val loginPrimaryStart: Color,
    val loginPrimaryEnd: Color,
    val loginBackInk: Color,
    val loginDisabledBg: Color,
    val loginDisabledInk: Color,
    val loginCardMuted: Color,
    val loginNoticeBg: Color,
    // 登录页表单自己的语义（#315）
    /** 登录页整页底（独立登录页，不含首登引导）。 */
    val loginPage: Color,
    /** 登录按钮 / 选中控件上的前景：登录暖红底上只有白字。 */
    val loginOnAccent: Color,
    /** 输入框常态底。 */
    val loginFieldBg: Color,
    /** 输入框聚焦底。 */
    val loginFieldFocusBg: Color,
    /** 输入框图标（账号 / 锁 / 眼睛）常态色。 */
    val loginFieldGlyph: Color,
    /** 登录页错误字与错误描边（登录暖红族的失败色，不是主界面失败红）。 */
    val loginError: Color,
    /** 输入框校验失败时的底色。 */
    val loginErrorBg: Color,
    /** 密码可见性按钮按下时的底色。 */
    val loginEyePressedBg: Color,
    // 冷启动层自己的语义（登录暖红族，不是主界面主色）
    /** 冷启动渐变三档：系统窗口底色取 [page]，这里只画渐变。 */
    val splashTop: Color,
    val splashMid: Color,
    val splashBottom: Color,
    /** 进度轨。 */
    val splashTrack: Color,
    /** 走条：登录页的暖红，不是主界面主色。 */
    val splashBar: Color,
    val splashCaption: Color,
    val splashFoot: Color,
    /** 图标卡描边：自带 alpha，禁止再 `.copy(alpha = …)`。 */
    val splashIconRim: Color,
)

/** 桌面小组件设置弹层的全屏预览：模拟手机桌面，不跟 App 主题。 */
data class PreviewPalette(
    // 桌面小组件设置弹层：全屏预览是「模拟手机桌面」
    // 预览层画的是用户桌面，不是 App 自己的页面，所以深浅两套取同一组值：
    // 深色模式下组件预览也仍是一张白卡，与 spec「桌面小组件保持白卡」一致。
    val previewBackdropTop: Color,
    val previewBackdropMid: Color,
    val previewBackdropBottom: Color,
    /** 预览层主文字 / 图标（白，自带 alpha 的见下面三档）。 */
    val previewInk: Color,
    /** 预览层次级文字（说明、已添加态），自带 alpha。 */
    val previewInkMuted: Color,
    /** 预览层说明小字，自带 alpha。 */
    val previewInkFaint: Color,
    /** 预览层顶栏返回胶囊底，自带 alpha。 */
    val previewChip: Color,
    /** 预览层桌面网格空格，自带 alpha。 */
    val previewTile: Color,
    /** 预览层「添加到桌面」按钮上的字。 */
    val previewCtaInk: Color,
    /** 预览层「已添加」按钮底，自带 alpha。 */
    val previewCtaAddedBg: Color,
)

/** 民大,Hehe 趣味小脸的红底与白线。 */
data class BrandPalette(
    // 民大,Hehe 趣味小脸（红底白线半眯斜眼偷笑图标）
    /** 小脸底色：与 ic_launcher_background / 共享母版一致。 */
    val mascotBg: Color,
    /** 小脸线条：与母版白线一致，对 [mascotBg] 对比度 > 5.0:1。 */
    val mascotGlyph: Color,
)
/**
 * 一组课表色槽（浅色 / 深色各自一套，见 [CourseTonalPalette]）。
 *
 * 全部以民大暖红 / 陶土色为锚点做低饱和协调，页面只拿现成语义色，不再自己算色相或
 * 判断深浅（见 DESIGN_STANDARDS「深色模式规则」）。
 */
data class CourseTone(
    /** 课块底色。 */
    val background: Color,
    /** 课程名 / 教师 / 教室文字。 */
    val ink: Color,
    /** 课块底部教师 / 教室条的底色（不透明，避免再叠透明度造成文字对比漂移）。 */
    val footer: Color,
    /** 非本周淡化课块的描边。 */
    val border: Color,
    /** 课程档案头部色条 / 校历有课圆点。 */
    val swatch: Color,
)

/**
 * 课表协调暖色调色板：6–8 组低饱和暖色槽，深浅两套各自给全色值。
 *
 * 课名到色槽的映射由 [CourseTones.kt] 的纯函数决定，同一门课跨周颜色稳定。
 */
data class CourseTonalPalette(
    val tones: List<CourseTone>,
)

/**
 * 洞察卡与图表的分类色（#316）。
 *
 * 这些是**图表分类色**，不是交互色：五种分类各自有成套的填充 / 浅底 / 文字档，
 * 浅色下与旧视觉逐值一致，深色下换成提亮版，保证在暖调深灰卡片上仍能区分、
 * 不刺眼。名称按色相保留（图表里分类没有业务名），单卡内部的业务映射
 * （专业课→靛蓝、上午→靛蓝 …）仍写在 `InsightCards.kt`。
 */
data class ChartPalette(
    val indigo: Color,
    val indigoSoft: Color,
    val indigoDeep: Color,
    val green: Color,
    val greenSoft: Color,
    val greenDeep: Color,
    val amber: Color,
    val amberSoft: Color,
    val amberDeep: Color,
    val purple: Color,
    val purpleSoft: Color,
    val purpleDeep: Color,
    val red: Color,
    val redSoft: Color,
    val redDeep: Color,

    // 图表内的中性档（与页面五档墨色分开，保持图表的旧观感）
    val ink: Color,
    val sub: Color,
    val weak: Color,
    /** 进度条 / 环 / 密度柱的轨道。 */
    val track: Color,
    /** 零值柱的底座。 */
    val zero: Color,
    /** 建议框底色。 */
    val alt: Color,
    /** 图例关闭态。 */
    val legendOff: Color,
    /** 坐牢卡「有课但不多」的格子。 */
    val busy: Color,
    /** 空闲块：大段 / 短空闲 / 碎片。 */
    val freeBig: Color,
    val freeShort: Color,
    val freeFrag: Color,
    /** 周度密度柱的低密度两端。 */
    val indigoRamp0: Color,
    val indigoRamp1: Color,
    /** 学费卡的「燃烧」渐变：亮端 / 深端。 */
    val heatStart: Color,
    val heatEnd: Color,
    /** 进度条上的旋钮。 */
    val knob: Color,
    /** 压在分类大色块上的文字。 */
    val onBlock: Color,
    /** 坐牢卡的空格子。 */
    val cellEmpty: Color,
    /** 空闲卡每天的时间轴底。 */
    val timelineBg: Color,
    /** 图表卡内的分隔描边。 */
    val border: Color,
)

/**
 * 底部导航玻璃的语义色（#311 H1）。
 *
 * 分两组：
 *  - 静态玻璃（API 26–32）：[barFill] 直接叠在页面底上，其余是叠加的高光 / 描边 / 阴影；
 *  - 液态玻璃（API 33+）：采样背板后只做轻微提亮，深浅两套同值，保持原有观感。
 *
 * 所有字段都自带 alpha，调用点**不要**再 `.copy(alpha = …)`（会覆盖而不是乘算自带
 * 透明度）；需要按比例降低透明时用绘制参数，例如 `drawCircle(alpha = …)`。
 */
data class GlassPalette(
    /** 玻璃底板：自带 alpha，直接叠在页面底上。 */
    val barFill: Color,
    /** 底栏文字和图标的局部衬底：中心使用完整 alpha，边缘才渐隐。 */
    val dockTextScrim: Color,
    /** 玻璃描边。 */
    val barEdge: Color,
    /** 玻璃外投影（spot）；环境光用 Transparent。 */
    val barShadow: Color,
    /** 左右方向的纱：0 → 本值 → 本值 → 0。 */
    val barVeil: Color,
    /** 顶部 2dp 高光。 */
    val barGlint: Color,
    /** 顶缘 / 底缘内高光。 */
    val barInsetTop: Color,
    val barInsetBottom: Color,
    /** 跟随药丸的按压高光；使用时按按压度缩放 alpha。 */
    val pressHighlight: Color,

    /** 静态药丸：上下填充、描边、外投影、内高光。 */
    val pillFillTop: Color,
    val pillFillBottom: Color,
    val pillEdge: Color,
    val pillShadow: Color,
    val pillInsetTop: Color,
    val pillInsetBottom: Color,

    /** 液态玻璃（API 33+）：边缘、纱、顶光、药丸填充与描边。 */
    val liquidEdge: Color,
    val liquidVeil: Color,
    val liquidGlint: Color,
    val liquidPillFill: Color,
    val liquidPillEdge: Color,
)

/**
 * 两套色板与当前生效的那一套。
 *
 * [current] 是 #314 的唯一接缝：外观解析（[resolveAppearance]）得到深浅之后，
 * 在组合之前把它切到 [of] 的返回值即可。本票只让浅色生效，所以默认停在 [Light]。
 */
object Palettes {

    val Light = AppPalette(
        surface = SurfacePalette(
            page = Color(0xFFFFFFFF),
            seatWorkspace = Color(0xFFF5F6F8),
            seatTicketHead = Color(0xFFFBFAF9),
            seatTicketSeparator = Color(0xFFE0D9D6),
            card = Color(0xFFFFFFFF),
            raised = Color(0xFFFFFFFF),
            line = Color(0xFFE8EBF0),
            shadow = Color(0x33101318),
            cardShadowAmbient = Color(0x140F1218),
            cardShadowSpot = Color(0x260F1218),
            cardShadowBase = Color(0xFF101318),
            sel = Color(0xFFEEF1F6),
            pressRipple = Color(0x1F101318),
            ink = Color(0xFF101318),
            ink2 = Color(0xFF49515F),
            ink3 = Color(0xFF626C7C),
            ink4 = Color(0xFF646D7D),
            ink5 = Color(0xFFA3ABBA),
            primary = Color(0xFFCD4843),
            primaryPressed = Color(0xFFC63E3B),
            primaryInk = Color(0xFFB33C38),
            primaryDeep = Color(0xFFA83532),
            primarySoft = Color(0xFFFAEDEC),
            primarySoft30 = Color(0xFFDC7F7B),
            primarySoft50 = Color(0xFFE6A4A1),
            todayMark = Color(0xFFD95852),
            hero = Color(0xFFF7F5F3),
            navIdle = Color(0xFF596372),
            navActive = Color(0xFFCD4843),
            cell = Color(0xFFF7F8FA),
            chevron = Color(0xFF7D8798),
            iconChip = Color(0xFFF2F4F7),
            darkSurface = Color(0xFF12161C),
            onDarkSurface = Color(0xFFFFFFFF),
            spotlightRing = Color(0xFFFFFFFF),
            spotlightScrim = Color(0xFF000000),
            snackbarSurface = Color(0xFF101318),
            snackbarInk = Color(0xFFFFFFFF),
            snackbarAction = Color(0xFFFFFFFF),
            term = Color(0xFF1A56C4),
            cardLine = Color(0x0D101318),
            cardBorder = Color.Transparent,
            switchTrackOff = Color(0xFFD6DBE3),
            scrim = Color(0x57101318),
            chart = ChartPalette(
                indigo = Color(0xFF4A5FC1),
                indigoSoft = Color(0xFFECEEFB),
                indigoDeep = Color(0xFF35479C),
                green = Color(0xFF2EBE86),
                greenSoft = Color(0xFFE4F7EF),
                greenDeep = Color(0xFF179669),
                amber = Color(0xFFF5A623),
                amberSoft = Color(0xFFFEF3E0),
                amberDeep = Color(0xFFB7791F),
                purple = Color(0xFF8B6CF0),
                purpleSoft = Color(0xFFF0ECFD),
                purpleDeep = Color(0xFF6B4BD4),
                red = Color(0xFFF25757),
                redSoft = Color(0xFFFDECEC),
                redDeep = Color(0xFFD43C3C),
                ink = Color(0xFF1F2430),
                sub = Color(0xFF5B6472),
                weak = Color(0xFF9AA3B2),
                track = Color(0xFFEDF0F5),
                zero = Color(0xFFD7DCE5),
                alt = Color(0xFFF6F7F9),
                legendOff = Color(0xFFC2C9D6),
                busy = Color(0xFFE3E7EF),
                freeBig = Color(0xFF2EBE86),
                freeShort = Color(0xFF8FDCC0),
                freeFrag = Color(0xFFF5C451),
                indigoRamp0 = Color(0xFFC9D4FB),
                indigoRamp1 = Color(0xFF93A8F6),
                heatStart = Color(0xFFFFD666),
                heatEnd = Color(0xFFE8890C),
                knob = Color.White,
                onBlock = Color.White,
                cellEmpty = Color(0xFFF2F4F8),
                timelineBg = Color(0xFFEFF2F7),
                border = Color(0xFFEEF0F5),
            ),
            glass = GlassPalette(
                // 浅色保持 PR 前那套白玻璃：42% 底板 + 55% 描边 + 白高光。
                barFill = Color(0x6BFFFFFF),
                dockTextScrim = Color(0xEBFDFCFB),
                barEdge = Color(0x8CFFFFFF),
                barShadow = Color(0x1A0F1218),
                barVeil = Color(0x24FFFFFF),
                barGlint = Color(0x26FFFFFF),
                barInsetTop = Color(0xF2FFFFFF),
                barInsetBottom = Color(0x8CFFFFFF),
                pressHighlight = Color(0x38FFFFFF),
                pillFillTop = Color(0x29FFFFFF),
                pillFillBottom = Color(0x0FFFFFFF),
                pillEdge = Color(0xBFFFFFFF),
                pillShadow = Color(0x2E0F1218),
                pillInsetTop = Color(0xE6FFFFFF),
                pillInsetBottom = Color(0x80FFFFFF),
                liquidEdge = Color(0x14141418),
                liquidVeil = Color(0x24FFFFFF),
                liquidGlint = Color(0x26FFFFFF),
                liquidPillFill = Color(0x0DFFFFFF),
                liquidPillEdge = Color(0x1A141418),
            ),
        ),
        status = StatusPalette(
            ok = Color(0xFF0D6A4D),
            okInk = Color(0xFF0A5540),
            okBg = Color(0xFFE6F2EC),
            live = Color(0xFF1A56C4),
            liveInk = Color(0xFF14428F),
            liveBg = Color(0xFFE9F0FD),
            warn = Color(0xFF8A5A00),
            warnInk = Color(0xFF593900),
            warnBg = Color(0xFFFDF3E3),
            warnDot = Color(0xFFD99B1F),
            bad = Color(0xFF9E2B20),
            badInk = Color(0xFF7D2018),
            badBg = Color(0xFFFBEEED),
            heroWarn = Color(0xFFFDF3E3),
            heroBad = Color(0xFFFBEEED),
            onPrimary = Color.White,
            badFill = Color(0xFF7D2018),
            onBadFill = Color.White,
        ),
        schedule = SchedulePalette(
            pageDotIdle = Color(0xFFD4DAE4),
            heroTrack = Color(0x1A101318),
            heroDivider = Color(0x14101318),
            switchOn = Color(0xFF0D6A4D),
            switchThumb = Color.White,
            todayRail = Color(0xFFD7DFEA),
            todayNodeRing = Color(0xFFC3CCD9),
            track = Color(0xFFEEF1F6),
            trackFill = Color(0xFFD8DDE4),
            badgeIdle = Color(0xFFF1F3F7),
            timelineRail = Color(0xFFDDE2EA),
            courseTones = CourseTonalPalette(
                tones = listOf(
                    CourseTone(
                        background = Color(0xFFF2E6E3),
                        ink = Color(0xFF54291C),
                        footer = Color(0xFFE7D1CA),
                        border = Color(0xFFA47465),
                        swatch = Color(0xFF895443),
                    ),
                    CourseTone(
                        background = Color(0xFFF2EAE3),
                        ink = Color(0xFF54361C),
                        footer = Color(0xFFE7D8CA),
                        border = Color(0xFF997550),
                        swatch = Color(0xFF896443),
                    ),
                    CourseTone(
                        background = Color(0xFFF2EEE3),
                        ink = Color(0xFF54431C),
                        footer = Color(0xFFE7DFCA),
                        border = Color(0xFF88784C),
                        swatch = Color(0xFF897443),
                    ),
                    CourseTone(
                        background = Color(0xFFEBF2E3),
                        ink = Color(0xFF3A541C),
                        footer = Color(0xFFDAE7CA),
                        border = Color(0xFF6F8548),
                        swatch = Color(0xFF688943),
                    ),
                    CourseTone(
                        background = Color(0xFFE3F2EF),
                        ink = Color(0xFF1C5449),
                        footer = Color(0xFFCAE7E1),
                        border = Color(0xFF4D897D),
                        swatch = Color(0xFF43897B),
                    ),
                    CourseTone(
                        background = Color(0xFFE3EAF2),
                        ink = Color(0xFF1C3654),
                        footer = Color(0xFFCAD8E7),
                        border = Color(0xFF587392),
                        swatch = Color(0xFF436489),
                    ),
                    CourseTone(
                        background = Color(0xFFF2E3ED),
                        ink = Color(0xFF541C41),
                        footer = Color(0xFFE7CADE),
                        border = Color(0xFF94547F),
                        swatch = Color(0xFF894372),
                    ),
                ),
            ),
            mapCanvas = Color(0xFFEEF1F6),
            mapChip = Color(0xFFF7F8FA),
            mapChipSelected = Color(0xFF20242B),
            mapMarkerRing = Color(0xCCFFFFFF),
            mapMarkerDot = Color(0xFF2F6FED),
            mapMarkerSelected = Color(0xFF20242B),
            mapMarkerSelectedDot = Color(0xFFFFFFFF),
            mapConfirm = Color(0xFF0F1622),
            mapConfirmDisabled = Color(0xFFE8EBF0),
        ),
        login = LoginPalette(
            loginBg = Color(0xFFF7F6F4),
            loginSurface = Color(0xFFFFFFFF),
            loginInk = Color(0xFF242224),
            loginSub = Color(0xFF777276),
            loginPlaceholder = Color(0xFFAAA4A7),
            loginLine = Color(0xFFE9E5E3),
            loginAccent = Color(0xFFD84B47),
            loginAccentDeep = Color(0xFFC63E3B),
            accentSoft = Color(0x17D84B47),
            loginPrimaryStart = Color(0xFFDF5852),
            loginPrimaryEnd = Color(0xFFC63E3B),
            loginBackInk = Color(0xFF3F444B),
            loginDisabledBg = Color(0xFFE7E1DE),
            loginDisabledInk = Color(0xFFB6AFAC),
            loginCardMuted = Color(0xFFFAF9F8),
            loginNoticeBg = Color(0xFFFBFAF9),
            loginPage = Color(0xFFFFFFFF),
            loginOnAccent = Color(0xFFFFFFFF),
            loginFieldBg = Color(0xFFF8F7F6),
            loginFieldFocusBg = Color(0xFFFFFFFF),
            loginFieldGlyph = Color(0xFF918B8E),
            loginError = Color(0xFFC93E3A),
            loginErrorBg = Color(0xFFFFFAFA),
            loginEyePressedBg = Color(0xFFF1EEEC),
            splashTop = Color(0xFFFBFAF8),
            splashMid = Color(0xFFF8F7F5),
            splashBottom = Color(0xFFF6F4F1),
            splashTrack = Color(0xFFE6DFDC),
            splashBar = Color(0xFFD84B47),
            splashCaption = Color(0xFFA09898),
            splashFoot = Color(0xFFB7B0B1),
            splashIconRim = Color(0xB8DAD3CF),
        ),
        preview = PreviewPalette(
            previewBackdropTop = Color(0xFF2A3448),
            previewBackdropMid = Color(0xFF161C28),
            previewBackdropBottom = Color(0xFF0C1018),
            previewInk = Color(0xFFFFFFFF),
            previewInkMuted = Color(0x8CFFFFFF),
            previewInkFaint = Color(0x7AFFFFFF),
            previewChip = Color(0x1FFFFFFF),
            previewTile = Color(0x0EFFFFFF),
            previewCtaInk = Color(0xFF101318),
            previewCtaAddedBg = Color(0x24FFFFFF),
        ),
        brand = BrandPalette(
            mascotBg = Color(0xFFC2433C),
            mascotGlyph = Color(0xFFFFFFFF),
        ),
    )

    /**
     * 深色：暖调深灰底，主色填充仍是 `#CD4843` 配白字；文字 / 链接 / 小图标用
     * 提亮档 `#E47974`。本票不生效，只由对比度契约与 #314 使用。
     *
     * spec 只给了页面 / 卡片 / 抬升 / 分割线 / 主次文字与状态提亮色；其余中性档
     * （ink3–ink5、sel、cell、chevron、iconChip、hero 状态底、登录页深色族）按
     * 同一明度阶梯推导，已列在 PR Summary 供评审。
     */
    val Dark = AppPalette(
        surface = SurfacePalette(
            page = Color(0xFF171314),
            seatWorkspace = Color(0xFF171314),
            seatTicketHead = Color(0xFF2A2323),
            seatTicketSeparator = Color(0xFF493A38),
            card = Color(0xFF221D1D),
            raised = Color(0xFF2A2323),
            line = Color(0xFF332B2B),
            shadow = Color(0x66101010),
            // 卡片投影跟 shadow 的深色口径：同一档黑，浅色下是冷墨色，深色下是中性黑。
            cardShadowAmbient = Color(0x1A101010),
            cardShadowSpot = Color(0x33101010),
            cardShadowBase = Color(0xFF101010),
            sel = Color(0xFF2A2323),
            pressRipple = Color(0x2EFFFFFF),
            ink = Color(0xFFEFE7E6),
            ink2 = Color(0xFFB3A6A4),
            ink3 = Color(0xFF9A8D8B),
            ink4 = Color(0xFF968A88),
            ink5 = Color(0xFF8F8280),
            primary = Color(0xFFCD4843),
            primaryPressed = Color(0xFFB33C38),
            primaryInk = Color(0xFFE47974),
            primaryDeep = Color(0xFFEF9C97),
            primarySoft = Color(0x33CD4843),
            primarySoft30 = Color(0x66D95852),
            primarySoft50 = Color(0x99E47974),
            todayMark = Color(0xFFD95852),
            hero = Color(0xFF221D1D),
            navIdle = Color(0xFFA79A98),
            navActive = Color(0xFFE47974),
            cell = Color(0xFF2A2323),
            chevron = Color(0xFF7C706E),
            iconChip = Color(0xFF2A2323),
            darkSurface = Color(0xFF2A2323),
            onDarkSurface = Color(0xFFFFFFFF),
            spotlightRing = Color(0xFFFFFFFF),
            spotlightScrim = Color(0xFF000000),
            snackbarSurface = Color(0xFF2A2323),
            snackbarInk = Color(0xFFEFE7E6),
            snackbarAction = Color(0xFFE47974),
            term = Color(0xFF8AB4F8),
            cardLine = Color(0x1AEFE7E6),
            cardBorder = Color(0x1AEFE7E6),
            switchTrackOff = Color(0xFF7A6C6A),
            scrim = Color(0x8C0B0909),

            // 预览层与浅色取同一组值：它画的是用户桌面，不跟 App 主题。
            chart = ChartPalette(
                indigo = Color(0xFF8E9FEF),
                indigoSoft = Color(0xFF262A44),
                indigoDeep = Color(0xFFA9B6F8),
                green = Color(0xFF4FD49A),
                greenSoft = Color(0xFF1E322B),
                greenDeep = Color(0xFF7EE0B0),
                amber = Color(0xFFF5A623),
                amberSoft = Color(0xFF382C1B),
                amberDeep = Color(0xFFF7C87F),
                purple = Color(0xFFA48CF5),
                purpleSoft = Color(0xFF2B2542),
                purpleDeep = Color(0xFFBCA9FA),
                red = Color(0xFFF06A6A),
                redSoft = Color(0xFF3A2424),
                redDeep = Color(0xFFF58F8F),
                ink = Color(0xFFEFE7E6),
                sub = Color(0xFFB3A6A4),
                weak = Color(0xFF9C8F8D),
                track = Color(0xFF4A4141),
                zero = Color(0xFF4A4141),
                alt = Color(0xFF2A2323),
                legendOff = Color(0xFF6B605E),
                busy = Color(0xFF3A3232),
                freeBig = Color(0xFF6FCB9F),
                freeShort = Color(0xFF4FAF8A),
                freeFrag = Color(0xFFF2B45C),
                indigoRamp0 = Color(0xFF5B6699),
                indigoRamp1 = Color(0xFF6A79C7),
                heatStart = Color(0xFFFFD666),
                heatEnd = Color(0xFFE8890C),
                knob = Color(0xFFEFE7E6),
                onBlock = Color(0xFF1B1516),
                cellEmpty = Color(0xFF2A2323),
                timelineBg = Color(0xFF2A2323),
                border = Color(0xFF332B2B),
            ),
            glass = GlassPalette(
                // 深玻璃：底板贴近页面底（90% 的 #100E0F），叠在 #171314 上约 (17,14,15)，
                // NavIdle / NavActive 合成后分别约 5.18 / 6.65:1；再叠 5% 白纱仍有
                // 4.64 / 5.96:1，过正文 4.5:1。
                // 两处更坏的叠层也已进契约：选中项文字压在药丸顶部高光（12%→8% 白）上
                // 约 4.77:1；亮色内容（品牌红按钮 #CD4843）从底栏下经过时，NavIdle 按
                // 底板叠层约 4.82:1。若再叠那层 5% 纱（只在中段出现）约 4.24:1；契约按
                // 底板建模，这一档作为已知边界记录在 #311 二轮评审。描边与高光只做一圈很淡的玻璃感。
                barFill = Color(0xE6100E0F),
                dockTextScrim = Color(0xE8100E0F),
                barEdge = Color(0x3DFFFFFF),
                barShadow = Color(0x4D000000),
                barVeil = Color(0x0DFFFFFF),
                barGlint = Color(0x1FFFFFFF),
                barInsetTop = Color(0x80FFFFFF),
                barInsetBottom = Color(0x33FFFFFF),
                pressHighlight = Color(0x1FFFFFFF),
                pillFillTop = Color(0x14FFFFFF),
                pillFillBottom = Color(0x0AFFFFFF),
                pillEdge = Color(0x66FFFFFF),
                pillShadow = Color(0x66000000),
                pillInsetTop = Color(0xB3FFFFFF),
                pillInsetBottom = Color(0x4DFFFFFF),
                // 液态玻璃采样背板后只做轻微提亮：深浅同值，API 33+ 的观感不变。
                liquidEdge = Color(0x14141418),
                liquidVeil = Color(0x24FFFFFF),
                liquidGlint = Color(0x26FFFFFF),
                liquidPillFill = Color(0x0DFFFFFF),
                liquidPillEdge = Color(0x1A141418),
            ),
        ),
        status = StatusPalette(
            ok = Color(0xFF6FCB9F),
            okInk = Color(0xFF8ADBB4),
            okBg = Color(0x1F6FCB9F),
            live = Color(0xFF8AB4F8),
            liveInk = Color(0xFFA9C7FB),
            liveBg = Color(0x1F8AB4F8),
            warn = Color(0xFFF2B45C),
            warnInk = Color(0xFFF7C87F),
            warnBg = Color(0x1FF2B45C),
            warnDot = Color(0xFFF2B45C),
            bad = Color(0xFFF08A80),
            badInk = Color(0xFFF5A8A0),
            badBg = Color(0x1FF08A80),
            heroWarn = Color(0x1FF2B45C),
            heroBad = Color(0x1FF08A80),
            onPrimary = Color.White,
            // 失败按钮：深色下用提亮红底 + 深字；白字在 #F08A80 上只有 2.4:1。
            badFill = Color(0xFFF08A80),
            onBadFill = Color(0xFF1B1516),
        ),
        schedule = SchedulePalette(
            pageDotIdle = Color(0xFF4A4141),
            heroTrack = Color(0x33EFE7E6),
            heroDivider = Color(0x1FEFE7E6),
            switchOn = Color(0xFF6FCB9F),
            // 深色下旋钮反过来用深色：亮绿轨道上白点只有 2:1，深点在两种轨道上都读得出。
            switchThumb = Color(0xFF171314),
            todayRail = Color(0xFF4A4141),
            todayNodeRing = Color(0xFF6B605E),
            track = Color(0xFF332B2B),
            trackFill = Color(0xFF4A4141),
            badgeIdle = Color(0xFF2A2323),
            timelineRail = Color(0xFF3A3232),

            // 深色课块：深底浅字，低饱和暖调；与浅色各自给全色值。
            courseTones = CourseTonalPalette(
                tones = listOf(
                    CourseTone(
                        background = Color(0xFF4B322A),
                        ink = Color(0xFFF0E0DB),
                        footer = Color(0xFF362621),
                        border = Color(0xFFB48374),
                        swatch = Color(0xFFC58977),
                    ),
                    CourseTone(
                        background = Color(0xFF4B3A2A),
                        ink = Color(0xFFF0E5DB),
                        footer = Color(0xFF362B21),
                        border = Color(0xFFB49274),
                        swatch = Color(0xFFC59C77),
                    ),
                    CourseTone(
                        background = Color(0xFF4B412A),
                        ink = Color(0xFFF0EADB),
                        footer = Color(0xFF363021),
                        border = Color(0xFFB4A174),
                        swatch = Color(0xFFC5AE77),
                    ),
                    CourseTone(
                        background = Color(0xFF3C4B2A),
                        ink = Color(0xFFE6F0DB),
                        footer = Color(0xFF2C3621),
                        border = Color(0xFF96B474),
                        swatch = Color(0xFFA1C577),
                    ),
                    CourseTone(
                        background = Color(0xFF2A4B45),
                        ink = Color(0xFFDBF0EC),
                        footer = Color(0xFF213632),
                        border = Color(0xFF74B4A7),
                        swatch = Color(0xFF77C5B5),
                    ),
                    CourseTone(
                        background = Color(0xFF2A3A4B),
                        ink = Color(0xFFDBE5F0),
                        footer = Color(0xFF212B36),
                        border = Color(0xFF7492B4),
                        swatch = Color(0xFF779CC5),
                    ),
                    CourseTone(
                        background = Color(0xFF4B2A40),
                        ink = Color(0xFFF0DBE9),
                        footer = Color(0xFF36212F),
                        border = Color(0xFFB4749F),
                        swatch = Color(0xFFC577AB),
                    ),
                ),
            ),
            mapCanvas = Color(0xFF2A2323),
            mapChip = Color(0xFF2A2323),
            // 选中态用品牌红；浅色下保持原来的近黑 chip，不改浅色观感。
            mapChipSelected = Color(0xFFCD4843),
            // 底图不跟主题换：标记颜色两套显式同值。
            mapMarkerRing = Color(0xCCFFFFFF),
            mapMarkerDot = Color(0xFF2F6FED),
            mapMarkerSelected = Color(0xFF20242B),
            mapMarkerSelectedDot = Color(0xFFFFFFFF),
            // 主按钮在深色下回到品牌红配白字。
            mapConfirm = Color(0xFFCD4843),
            mapConfirmDisabled = Color(0xFF2A2323),
        ),
        login = LoginPalette(
            loginBg = Color(0xFF1A1313),
            loginSurface = Color(0xFF241B1B),
            loginInk = Color(0xFFEFE7E6),
            loginSub = Color(0xFFB3A6A4),
            loginPlaceholder = Color(0xFF8F8280),
            loginLine = Color(0xFF3A2E2E),
            loginAccent = Color(0xFFD84B47),
            loginAccentDeep = Color(0xFFE47974),
            accentSoft = Color(0x33D84B47),
            loginPrimaryStart = Color(0xFFDF5852),
            loginPrimaryEnd = Color(0xFFC63E3B),
            loginBackInk = Color(0xFFD8CDCB),
            loginDisabledBg = Color(0xFF3A2E2E),
            loginDisabledInk = Color(0xFF8F8280),
            loginCardMuted = Color(0xFF1F1818),
            loginNoticeBg = Color(0xFF1F1818),

            // 登录页表单在深色下沿用登录页自己的暖调深灰；按钮填充不随文字提亮，
            // 仍是暖红配白字（文字提亮只给 `loginAccentDeep` 这一档）。
            loginPage = Color(0xFF171314),
            loginOnAccent = Color(0xFFFFFFFF),
            loginFieldBg = Color(0xFF241B1B),
            loginFieldFocusBg = Color(0xFF2A2323),
            loginFieldGlyph = Color(0xFFB3A6A4),
            loginError = Color(0xFFF08A80),
            loginErrorBg = Color(0xFF2B1B1A),
            loginEyePressedBg = Color(0xFF2A2323),

            // 深色冷启动沿用登录页深色族的暖调深灰，走条仍是登录暖红。
            splashTop = Color(0xFF171314),
            splashMid = Color(0xFF1A1515),
            splashBottom = Color(0xFF1E1818),
            splashTrack = Color(0xFF3A2E2E),
            splashBar = Color(0xFFD84B47),
            splashCaption = Color(0xFFB3A6A4),
            splashFoot = Color(0xFF8F8280),
            splashIconRim = Color(0x66DAD3CF),
        ),
        preview = PreviewPalette(
            previewBackdropTop = Color(0xFF2A3448),
            previewBackdropMid = Color(0xFF161C28),
            previewBackdropBottom = Color(0xFF0C1018),
            previewInk = Color(0xFFFFFFFF),
            previewInkMuted = Color(0x8CFFFFFF),
            previewInkFaint = Color(0x7AFFFFFF),
            previewChip = Color(0x1FFFFFFF),
            previewTile = Color(0x0EFFFFFF),
            previewCtaInk = Color(0xFF101318),
            previewCtaAddedBg = Color(0x24FFFFFF),
        ),
        brand = BrandPalette(
            mascotBg = Color(0xFFC2433C),
            mascotGlyph = Color(0xFFFFFFFF),
        ),
    )

    /**
     * 当前生效的色板。
     *
     * 用 Compose 快照状态而不是普通 `@Volatile var`：页面里的 `AppColors.X` 在组合期间
     * 读它，外观切换时这些读取点会被自动标脏并重组。App 启动时在 `setContent` 之前
     * 先写好，所以首帧就是当前外观；之后切外观由 [AppThemeHost] 的副作用写入。
     */
    private val currentState = mutableStateOf(Light)

    var current: AppPalette
        get() = currentState.value
        set(value) {
            currentState.value = value
        }

    fun of(appearance: ResolvedAppearance): AppPalette = when (appearance) {
        ResolvedAppearance.LIGHT -> Light
        ResolvedAppearance.DARK -> Dark
    }
}
