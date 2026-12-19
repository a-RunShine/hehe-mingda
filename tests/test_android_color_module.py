# -*- coding: utf-8 -*-
"""颜色模块的源码守门（#311 / #312）。

为什么需要它
    换主色最容易坏在**安静的残留**上：导航蓝留了一处，用户看到的仍是两套品牌；
    状态蓝被顺手删掉，可签窗口就失去了颜色语义；页面又写死一个品牌红，下次改主色
    时它不会跟着动。这三种情况编译期都不报错，所以写成源码守门。

守的九条
    1. 旧导航蓝 `#4E6EF2` 在 Android 源码里不再出现（#312 清零）；
    2. 状态蓝 `#1A56C4` 仍然在语义色板里，证明没有把状态色当品牌色一起删掉；
    3. 页面不写品牌色族十六进制：主色阶梯只允许出现在 `AppPalette.kt`；
    4. `isSystemInDarkTheme` 只允许出现在主题模块，页面不做深浅分支；
    5. 外观必须真的接到根部：`MainActivity` 在组合前解析并写色板，`AppThemeHost` 负责切换；
    6. 冷启动层不写死颜色，三档渐变与走条都从色板取（#314）；
    7. 「我的」、二级页与小组件设置弹层不写任何颜色字面量（#318），
       `Color.Transparent` 除外——它不是颜色决策；
    8. 登录 / 首登引导流程不写死颜色，输入框、按钮与错误提示都从登录语义取（#315）；
    9. 全 `app/src/main` 默认不写颜色字面量（#311 M3）：除 `AppPalette.kt` 与显式
       白名单（静态白卡）外，点名色、十六进制与 Int ARGB（`0xFF......`）都算违规。

红证明（CODING_STANDARDS 第 1 条）
    每条判据登记成 `GuardRule`，坏样本在**真实源码味道**的最小片段上注入；
    `assert_all_rules_red` 遍历同一份规则表，新增规则漏了坏样本会直接失败。
"""
from __future__ import annotations

import re
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules

# 剥注释只有一份实现（按 Kotlin 词法，保行号）：注释里写历史色值不算残留。
from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
APP_MAIN = REPO / "android" / "app" / "src" / "main" / "kotlin"
CORE_MAIN = REPO / "android" / "core-signer" / "src" / "main" / "kotlin"

PALETTE_REL = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/AppPalette.kt"
APPEARANCE_REL = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/Appearance.kt"
FACADE_REL = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/AppTheme.kt"
LOGIN_FACADE_REL = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/SwunColors.kt"
THEME_HOST_REL = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/AppThemeHost.kt"
COLD_START_REL = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/ColdStart.kt"
MAIN_ACTIVITY_REL = "android/app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt"
BAD_SAMPLE_REL = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeScreen.kt"
POPUP_DIR_REL = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/popup/"
POPUP_HOST_REL = POPUP_DIR_REL + "PopupHost.kt"

# 登录 / 首登引导这一片（#315）：页面直用的通用按钮与引导页也在内。
LOGIN_FLOW_RELS = {
    "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/LoginEntryScreen.kt",
    "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/OnboardScreen.kt",
    "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/Common.kt",
}
LOGIN_SCREEN_REL = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/LoginEntryScreen.kt"

# 主题模块：唯一允许读系统深浅、写色板的地方。
THEME_FILES = {
    PALETTE_REL,
    APPEARANCE_REL,
    FACADE_REL,
    LOGIN_FACADE_REL,
    THEME_HOST_REL,
}

# 旧导航蓝：允许出现在 README 的历史说明里，但不允许出现在可执行源码里。
OLD_NAV_BLUE = re.compile(r"0x[fF]{2}4[eE]6[eE][fF]2")

# 状态蓝必须留在浅色色板的 live 字段上；只认「live = Color(0xFF1A56C4)」这个承载
# 语义的片段，不认注释或别的巧合。
STATUS_BLUE_LIVE = re.compile(r"\blive\s*=\s*Color\(\s*0xFF1A56C4\s*\)")

# 品牌色族：主色 / 按下 / 小字 / 更深 / 浅档 / 今天 / 首页大卡 / 深色提亮档。
# 这些值只允许出现在 AppPalette.kt。
BRAND_HEXES = (
    "CD4843",  # 主色
    "C63E3B",  # 按下（也是登录页 AccentDeep，两者都只该在色板里）
    "B33C38",  # 小字 / 链接
    "A83532",  # 更深一档
    "DC7F7B",  # 主色 30%
    "E6A4A1",  # 主色 50%
    "FAEDEC",  # 主色浅底
    "D95852",  # 「今天」
    "F7F5F3",  # 首页大卡日常态
    "E47974",  # 深色提亮档
    "EF9C97",  # 深色更深档
)
BRAND_HEX_RE = re.compile(
    r"0x[fF]{2}(?:" + "|".join(BRAND_HEXES) + r")", re.IGNORECASE
)

IS_SYSTEM_IN_DARK = re.compile(r"\bisSystemInDarkTheme\s*\(")

# 冷启动层的颜色只能来自色板；出现任何 `Color(0x…)` 都说明又写死了一份。
COLD_START_HARDCODED_COLOR = re.compile(r"\bColor\(\s*0x")

# 弹窗模块（#319）：颜色字面量一律清零。`Color(0x…)` 与 `Color.White` /
# `Color.Black` 这类命名常量都算写死；`Color.Transparent` 是结构写法，放行。
# 语义色应从 AppColors 取。
POPUP_LITERAL_COLOR = re.compile(r"\bColor\(\s*0x|\bColor\.(?!Transparent\b)[A-Z][A-Za-z]*")

# 首页与洞察图表（#316）：本票要求这两片的硬编码颜色清零。命中任何颜色字面量都算
# 回归，包括 `Color.White` 这类具名字面量——它们同样不会跟着深浅切换。
HOME_CHART_FILES = {
    "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeScreen.kt",
    "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/InsightCards.kt",
    "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/SignFailureCard.kt",
    "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/HeroCourseDisplay.kt",
    "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeHonesty.kt",
    "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/TodayRows.kt",
}
# #318 的界面切片：「我的」、二级页容器/正文、小组件设置弹层。
ME_SLICE_FILES = (
    "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/MeScreen.kt",
    "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/MeSubPage.kt",
    "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/MeWidgetSheet.kt",
    "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/BuildingLocationSubContent.kt",
)

# 颜色字面量：`Color(0x…)`、`Color.White` 一类命名色，以及直接写出的 Int ARGB。
# `Color.Transparent`（Compose）与 `android.graphics.Color.TRANSPARENT`（框架常量）
# 放行——它们是「无背景 / 无描边」的结构写法，不是配色。
# `SolidColor(` 不会被 `\bColor\.` 命中：`d` 与 `C` 之间没有词边界。
# Int 分支只认 `0xFF` 开头的 8 位 ARGB（`drawColor(0x…)`、`0xFF….toInt()` 都算）；
# `0x0D` 这类 alpha 常量、`0x40000000` 这类标志位与 `0x7FFFFFFF` 这类数字不报。
PAGE_HARDCODED_COLOR = re.compile(
    r"\bColor\(\s*0x"
    r"|\bColor\.(?!Transparent\b)(?!TRANSPARENT\b)[A-Z][A-Za-z]*"
    r"|\b0x[fF]{2}[0-9A-Fa-f]{6}\b"
)

# 登录 / 引导流程同理：白的输入框、黑字这类字面量在深色下不会跟着变。
# 只拦 `Color(0x…)` 与白 / 黑两种命名色；其余命名色交给页面切片自己的规则。
LOGIN_FLOW_HARDCODED_COLOR = re.compile(
    r"\bColor\(\s*0x[0-9A-Fa-f]{0,8}|\bColor\.(?:White|Black)\b"
)

# 全 app 主源码的默认规则（#311 M3）：除语义色板外，任何文件写颜色字面量都算违规。
# 白名单只放**确实不能跟主题走**的静态白卡绘制，每条都要写为什么。
LITERAL_COLOR_WHITELIST = {
    "android/app/src/main/kotlin/edu/swun/aci/app/widget/Kit.kt":
        "桌面小组件是静态白卡（spec #311：小组件保持白卡、不跟主题），"
        "它的色板刻意独立于 App 主题色板。",
    "android/app/src/main/kotlin/edu/swun/aci/app/widget/PlainPainter.kt":
        "桌面小组件纯课表版的画布底固定白卡（drawColor 写的是 Int，不是 Compose Color），"
        "与上一个文件同属静态白卡绘制。",
    "android/app/src/main/kotlin/edu/swun/aci/app/widget/SignPainter.kt":
        "桌面小组件静态白卡的待办文字色是 Int ARGB（drawText 直接写 0xFF…），"
        "与 Kit / PlainPainter 同属小组件白卡绘制，不跟 App 主题。",
}


def _read(root: Path) -> dict[str, str]:
    return {
        path.relative_to(REPO).as_posix(): path.read_text(encoding="utf-8")
        for path in sorted(root.rglob("*.kt"))
        if "build" not in path.relative_to(root).parts
    }


def repo_sources() -> dict[str, str]:
    """颜色守门的扫描面：app 主源码 + core-signer 主源码（旧蓝可能在任何一处）。"""
    sources = _read(APP_MAIN)
    sources.update(_read(CORE_MAIN))
    return sources


def old_nav_blue_violations(sources: dict[str, str]) -> list[str]:
    problems: list[str] = []
    for rel, raw in sorted(sources.items()):
        code = strip_comments(raw)
        if OLD_NAV_BLUE.search(code):
            problems.append("%s 仍出现旧导航蓝 #4E6EF2：品牌/交互蓝必须在本票清零" % rel)
    return problems


def status_blue_missing_violations(sources: dict[str, str]) -> list[str]:
    palette = sources.get(PALETTE_REL, "")
    if not palette:
        return ["AppPalette.kt 不在扫描面里：状态蓝是否保留无从可查"]
    if not STATUS_BLUE_LIVE.search(strip_comments(palette)):
        return [
            "AppPalette.kt 的浅色 live 不是 #1A56C4：状态蓝被当成品牌蓝一起删掉了"
        ]
    return []


def brand_hex_in_page_violations(sources: dict[str, str]) -> list[str]:
    problems: list[str] = []
    for rel, raw in sorted(sources.items()):
        if rel == PALETTE_REL:
            continue
        if not rel.startswith("android/app/src/main/"):
            continue
        code = strip_comments(raw)
        for match in BRAND_HEX_RE.finditer(code):
            line = code.count("\n", 0, match.start()) + 1
            problems.append(
                "%s:%d: 页面写死了品牌色 %s；颜色常量只能放在 AppPalette.kt"
                % (rel, line, match.group(0))
            )
    return problems


def appearance_branch_violations(sources: dict[str, str]) -> list[str]:
    problems: list[str] = []
    for rel, raw in sorted(sources.items()):
        if rel in THEME_FILES:
            continue
        if not rel.startswith("android/app/src/main/"):
            continue
        code = strip_comments(raw)
        if IS_SYSTEM_IN_DARK.search(code):
            problems.append(
                "%s 直接读了 isSystemInDarkTheme：深浅判断只能发生在主题模块" % rel
            )
    return problems


def appearance_wiring_violations(sources: dict[str, str]) -> list[str]:
    """外观设置必须真的接到组合根：只写枚举与单测不算功能存在（Standards 第 12 条）。"""
    main = strip_comments(sources.get(MAIN_ACTIVITY_REL, ""))
    theme = strip_comments(sources.get(THEME_HOST_REL, ""))
    problems: list[str] = []
    if not main:
        return ["MainActivity.kt 不在扫描面里：外观接线无从可查"]
    if not theme:
        return ["AppThemeHost.kt 不在扫描面里：切换外观的接缝不见了"]
    if "resolveAppearance(" not in main:
        problems.append("MainActivity 没有在 setContent 之前解析外观：首帧不会跟随设置")
    if "Palettes.current =" not in main:
        problems.append("MainActivity 没有在组合前写 Palettes.current：首帧仍是默认色板")
    if "AppThemeHost(" not in main:
        problems.append("MainActivity 没有使用 AppThemeHost：切换外观不会重组")
    if "Palettes.current =" not in theme:
        problems.append("AppThemeHost 没有在重组时切 Palettes.current：切换不会生效")
    return problems


def cold_start_hardcoded_colors(sources: dict[str, str]) -> list[str]:
    """冷启动层必须从色板取色：深浅两套渐变只允许定义在 AppPalette.kt。"""
    cold = sources.get(COLD_START_REL, "")
    if not cold:
        return ["ColdStart.kt 不在扫描面里：冷启动色值是否接色板无从可查"]
    problems: list[str] = []
    code = strip_comments(cold)
    for match in COLD_START_HARDCODED_COLOR.finditer(code):
        line = code.count("\n", 0, match.start()) + 1
        problems.append(
            "%s:%d: 冷启动层写死了颜色；深浅两套值只能放在 AppPalette.kt"
            % (COLD_START_REL, line)
        )
    return problems


def popup_literal_color_violations(sources: dict[str, str]) -> list[str]:
    """弹窗模块的颜色必须全部来自语义色板，不能写死深浅任一档。"""
    problems: list[str] = []
    for rel, raw in sorted(sources.items()):
        if not rel.startswith(POPUP_DIR_REL):
            continue
        code = strip_comments(raw)
        for match in POPUP_LITERAL_COLOR.finditer(code):
            line = code.count("\n", 0, match.start()) + 1
            problems.append(
                "%s:%d: 弹窗模块写死了颜色 %s；语义色应从 AppColors 取"
                % (rel, line, match.group(0))
            )
    return problems


# #317 这一片（课表 / 课程进度抽屉 / 地图选点弹层）要求硬编码颜色清零。
# 只盯这一片的四个文件：其他页面由各自的票据收口，不在这里一刀切。
SLICE_FILES = (
    "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/ScheduleScreen.kt",
    "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/CourseDrawers.kt",
    "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/MapSheet.kt",
    "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/MapSheetGeometry.kt",
)


def slice_hardcoded_colors(sources: dict[str, str]) -> list[str]:
    problems: list[str] = []
    for rel in SLICE_FILES:
        if rel not in sources:
            problems.append("%s 不在扫描面里：这一片的硬编码颜色是否清零无从可查" % rel)
            continue
        code = strip_comments(sources[rel])
        for match in PAGE_HARDCODED_COLOR.finditer(code):
            line = code.count("\n", 0, match.start()) + 1
            problems.append(
                "%s:%d: 本片仍写死颜色 %s；请改成 AppColors 的语义名"
                % (rel, line, match.group(0))
            )
    return problems


def home_chart_hardcoded_colors(sources: dict[str, str]) -> list[str]:
    """首页与洞察图表必须只剩语义色（#316）。"""
    problems: list[str] = []
    for rel in sorted(HOME_CHART_FILES):
        raw = sources.get(rel)
        if raw is None:
            problems.append("%s 不在扫描面里：首页/图表的硬编码颜色是否清零无从可查" % rel)
            continue
        code = strip_comments(raw)
        for match in PAGE_HARDCODED_COLOR.finditer(code):
            line = code.count("\n", 0, match.start()) + 1
            problems.append(
                "%s:%d: 首页/图表仍写死颜色 %s；请改用 AppColors / AppColors.Chart 的语义名"
                % (rel, line, match.group(0))
            )
    return problems


def login_flow_hardcoded_colors(sources: dict[str, str]) -> list[str]:
    """登录 / 首登引导的输入框、按钮、错误提示必须从登录语义色取（#315）。"""
    problems: list[str] = []
    missing = sorted(rel for rel in LOGIN_FLOW_RELS if rel not in sources)
    if missing:
        return ["登录 / 引导流程文件不在扫描面里：%s" % ", ".join(missing)]
    for rel in sorted(LOGIN_FLOW_RELS):
        code = strip_comments(sources[rel])
        for match in LOGIN_FLOW_HARDCODED_COLOR.finditer(code):
            line = code.count("\n", 0, match.start()) + 1
            problems.append(
                "%s:%d: 登录 / 引导流程写死了颜色 %s；请改用登录语义色（SwunColors）"
                % (rel, line, match.group(0))
            )
    return problems


def me_slice_hardcoded_color_violations(sources: dict[str, str]) -> list[str]:
    """#318：这一片的颜色必须全部来自语义色板。"""
    problems: list[str] = []
    for rel in ME_SLICE_FILES:
        if rel not in sources:
            problems.append("%s 不在扫描面里：硬编码颜色是否清零无从可查" % rel)
            continue
        code = strip_comments(sources[rel])
        for match in PAGE_HARDCODED_COLOR.finditer(code):
            line = code.count("\n", 0, match.start()) + 1
            problems.append(
                "%s:%d: 写了颜色字面量 %s；这一片只能引用 AppColors 语义名"
                % (rel, line, match.group(0))
            )
    return problems


# ---- 首页双值守半卡底色（#356 取代 #311 的 hero 三档） ----

# 擦掉的语义：浅蓝大卡 `heroLive`。全 app 主源码都不应再出现。
# 大小写不敏感：`val HeroLive: Color get() = p.heroLive` 这类一行两命中的写法只报一次。
HERO_LIVE = re.compile(r"(?i)\bheroLive\b")

# hero 底色允许引用的语义名；其余（含已删除的 HeroLive）都算违规。
HERO_BG_ALLOWED = frozenset({"BadBg", "WarnBg"})
HERO_BG_MARKER = "val background by animateColorAsState"
HERO_BG_LITERAL = re.compile(r"\bColor\s*\(|0x[0-9A-Fa-f]{6,8}")

# ---- 今日课表「进行中」用当前时段品牌红（#311 颜色修订二） ----

TODAY_ROW_MARKER = "private fun TodayRow"
TODAY_ROW_REQUIRED = "todayRowTone("
# 状态蓝仍是「可签窗口内」的状态色，不用于「正在上课」。
TODAY_ROW_FORBIDDEN = re.compile(r"\bAppColors\.(Live|LiveInk|LiveBg)\b")
NOW_TONE_REL = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/TodayRowTone.kt"
NOW_TONE_FN = "internal fun todayRowTone"
NOW_LIVE_BRANCH = "TodayCourseState.LIVE"
NOW_REQUIRED = ("p.now", "p.nowInk")
NOW_FORBIDDEN = re.compile(r"\bp\.(?:status\.)?(live|liveInk|liveBg)\b")


def _balanced_block(code: str, open_index: int) -> tuple[str, int]:
    """从 `{` 开始截到配对结束，返回（块内文本, 块起点偏移）。

    不能用「扫到下一个已知标识符」这类单边界锚点：中间一旦新增语句，锚点会漂移，
    豁免区间就一路扩到文件尾（CODING_STANDARDS 第 1 条）。
    """
    depth = 0
    for i in range(open_index, len(code)):
        char = code[i]
        if char == "{":
            depth += 1
        elif char == "}":
            depth -= 1
            if depth == 0:
                return code[open_index + 1:i], open_index + 1
    return code[open_index + 1:], open_index + 1


def hero_live_removed_violations(sources: dict[str, str]) -> list[str]:
    """`heroLive` 语义已由三档底色替代，不能再被任何页面捡起来用。"""
    problems: list[str] = []
    for rel, raw in sorted(sources.items()):
        if not rel.startswith("android/app/src/main/"):
            continue
        code = strip_comments(raw)
        seen_lines: set[int] = set()
        for match in HERO_LIVE.finditer(code):
            line = code.count("\n", 0, match.start()) + 1
            if line in seen_lines:
                continue
            seen_lines.add(line)
            problems.append(
                "%s:%d: 仍引用 heroLive；首页大卡已改成三档语义（Hero / HeroWarn / HeroBad）"
                % (rel, line)
            )
    return problems


def hero_background_semantic_violations(sources: dict[str, str]) -> list[str]:
    """首页半卡底色只能引用 BadBg / WarnBg（异常）或透明（正常），且不写死颜色。"""
    raw = sources.get(BAD_SAMPLE_REL)
    if raw is None:
        return ["%s 不在扫描面里：hero 底色写法无从可查" % BAD_SAMPLE_REL]
    code = strip_comments(raw)
    marker = code.find(HERO_BG_MARKER)
    if marker < 0:
        return ["HomeScreen.kt 找不到 `%s`：首页半卡异常底色映射不见了" % HERO_BG_MARKER]
    brace = code.find("{", marker)
    if brace < 0:
        return ["HomeScreen.kt 的 `%s` 后面没有参数块" % HERO_BG_MARKER]
    block, offset = _balanced_block(code, brace)

    problems: list[str] = []
    for match in re.finditer(r"AppColors\.([A-Za-z0-9_]+)", block):
        name = match.group(1)
        if name in HERO_BG_ALLOWED:
            continue
        line = code.count("\n", 0, offset + match.start()) + 1
        problems.append(
            "%s:%d: 半卡底色引用了 %s；只允许 BadBg / WarnBg"
            % (BAD_SAMPLE_REL, line, name)
        )
    for match in HERO_BG_LITERAL.finditer(block):
        line = code.count("\n", 0, offset + match.start()) + 1
        problems.append(
            "%s:%d: 半卡底色写死了颜色 %s；底色只能从 AppColors 取语义名"
            % (BAD_SAMPLE_REL, line, match.group(0))
        )
    return problems


def _balanced_paren(code: str, open_index: int) -> tuple[str, int]:
    """从 `(` 开始截到配对结束，返回（括号内文本, 起点偏移）。"""
    depth = 0
    for i in range(open_index, len(code)):
        char = code[i]
        if char == "(":
            depth += 1
        elif char == ")":
            depth -= 1
            if depth == 0:
                return code[open_index + 1:i], open_index + 1
    return code[open_index + 1:], open_index + 1


# ---- 色板构造参数槽上限 ----

PALETTE_CLASS_MARKER = "data class AppPalette("
PALETTE_DATA_CLASS = re.compile(r"data class (\w+)\((.*?)\n\)", re.S)
PALETTE_PARAM = re.compile(r"^\s+val (\w+): ([\w<>?]+),\s*$", re.M)
# JVM 方法描述符最多 255 个参数槽。data class 生成的 `copy$default` 还要再加
# ceil(参数个数 / 32) 个 mask；实例方法另有 this。留一槽余量，按 254 判。
PALETTE_SLOT_LIMIT = 254


def palette_constructor_slot_violations(sources: dict[str, str]) -> list[str]:
    """`AppPalette` 及其子色板的构造参数不能撞上 JVM 的 255 槽上限。

    `Color` 在 JVM 上是 value class，每个参数占 2 槽。顶到上限时编译仍通过，
    类加载才炸 `ClassFormatError: Too many arguments in method signature`，
    报错看不出是「颜色字段加多了」。色板按业务区域收成子 data class 后，每个子色板
    各自受同一上限约束；新增语义仍应改成派生属性（参考 `AppPalette.now`）或并入
    已有子色板，不能把单个 data class 堆过上限。
    """
    raw = sources.get(PALETTE_REL)
    if raw is None:
        return ["%s 不在扫描面里：色板参数槽无从可查" % PALETTE_REL]
    code = strip_comments(raw)
    if PALETTE_CLASS_MARKER not in code:
        return ["AppPalette.kt 找不到 `%s`：色板结构变了" % PALETTE_CLASS_MARKER]
    classes = {
        match.group(1): PALETTE_PARAM.findall(match.group(2))
        for match in PALETTE_DATA_CLASS.finditer(code)
    }
    if "AppPalette" not in classes:
        return ["AppPalette.kt 找不到 `%s`：色板结构变了" % PALETTE_CLASS_MARKER]
    declared = sum(len(found) for found in classes.values())
    if declared < 50:
        return ["AppPalette.kt 只解析到 %d 个构造参数：解析规则可能失效" % declared]
    problems: list[str] = []
    for name, found in sorted(classes.items()):
        if not found:
            continue
        colors = sum(1 for _, typ in found if typ == "Color")
        masks = (len(found) + 31) // 32
        total = colors * 2 + (len(found) - colors) + masks
        if total <= PALETTE_SLOT_LIMIT:
            continue
        problems.append(
            "%s 构造参数占 %d 个 JVM 槽（%d 个参数，其中 %d 个 Color×2，+%d 个 mask），"
            "上限 %d：再加颜色字段会在类加载时炸 ClassFormatError。"
            "请改成派生属性（参考 AppPalette.now）或把一族字段收成子色板。"
            % (name, total, len(found), colors, masks, PALETTE_SLOT_LIMIT)
        )
    return problems


def today_row_uses_now_tone_violations(sources: dict[str, str]) -> list[str]:
    """今日课表一行必须走 `todayRowTone` 投影，且不再引用状态蓝。

    颜色表抽到 `TodayRowTone.kt` 后，这一行里不应再出现任何 `AppColors.Live*`：
    蓝仍是「可签窗口内」的状态色，「正在上课」改用当前时段的品牌红。
    """
    raw = sources.get(BAD_SAMPLE_REL)
    if raw is None:
        return ["%s 不在扫描面里：今日课表配色无从可查" % BAD_SAMPLE_REL]
    code = strip_comments(raw)
    marker = code.find(TODAY_ROW_MARKER)
    if marker < 0:
        return ["HomeScreen.kt 找不到 `%s`：今日课表配色无从可查" % TODAY_ROW_MARKER]
    brace = code.find("{", marker)
    if brace < 0:
        return ["HomeScreen.kt 的 `%s` 没有函数体" % TODAY_ROW_MARKER]
    body, body_offset = _balanced_block(code, brace)

    problems: list[str] = []
    if TODAY_ROW_REQUIRED not in body:
        problems.append(
            "%s 的 TodayRow 没有调用 %s：五个颜色槽位又散回组件里了"
            % (BAD_SAMPLE_REL, TODAY_ROW_REQUIRED)
        )
    for match in TODAY_ROW_FORBIDDEN.finditer(body):
        line = code.count("\n", 0, body_offset + match.start()) + 1
        problems.append(
            "%s:%d: 今日课表仍引用 %s；这一行应走 todayRowTone，"
            "「进行中」用当前时段品牌红 Now / NowInk"
            % (BAD_SAMPLE_REL, line, match.group(0))
        )
    return problems


def today_live_tone_uses_now_violations(sources: dict[str, str]) -> list[str]:
    """`TodayRowTone` 的「进行中」分支只能用 Now / NowInk，不能退回状态蓝。"""
    raw = sources.get(NOW_TONE_REL)
    if raw is None:
        return ["%s 不在扫描面里：今日课表「进行中」配色无从可查" % NOW_TONE_REL]
    code = strip_comments(raw)
    func = code.find(NOW_TONE_FN)
    if func < 0:
        return ["TodayRowTone.kt 找不到 `%s`：配色表结构变了" % NOW_TONE_FN]
    brace = code.find("{", func)
    if brace < 0:
        return ["TodayRowTone.kt 的 `%s` 没有函数体" % NOW_TONE_FN]
    fn_body, fn_offset = _balanced_block(code, brace)

    marker = fn_body.find(NOW_LIVE_BRANCH)
    if marker < 0:
        return ["TodayRowTone.kt 找不到 `%s` 分支：配色表结构变了" % NOW_LIVE_BRANCH]
    paren = fn_body.find("(", marker)
    if paren < 0:
        return ["TodayRowTone.kt 的 `%s` 分支没有构造调用" % NOW_LIVE_BRANCH]
    body, offset = _balanced_paren(fn_body, paren)

    problems: list[str] = []
    for required in NOW_REQUIRED:
        if not re.search(r"\b" + re.escape(required) + r"\b", body):
            problems.append(
                "TodayRowTone.kt 的「进行中」分支缺少 %s；这一行必须用当前时段品牌红" % required
            )
    for match in NOW_FORBIDDEN.finditer(body):
        line = code.count("\n", 0, fn_offset + offset + match.start()) + 1
        problems.append(
            "TodayRowTone.kt:%d: 「进行中」仍引用 %s；蓝是「可签窗口内」的状态色，"
            "「正在上课」改用 Now / NowInk" % (line, match.group(0))
        )
    return problems


def global_literal_color_violations(sources: dict[str, str]) -> list[str]:
    """默认规则：`app/src/main` 里除语义色板与白名单外，不写任何颜色字面量（#311 M3）。

    存量切片规则（弹窗、首页/图表、我的、课表）保留不动；这一条只补上它们没覆盖到的
    文件（`AppRoot.kt`、`AppTheme.kt`、以后新增的页面），避免「守门绿」只代表抽样绿。
    """
    problems: list[str] = []
    for rel, raw in sorted(sources.items()):
        if not rel.startswith("android/app/src/main/"):
            continue
        if rel == PALETTE_REL or rel in LITERAL_COLOR_WHITELIST:
            continue
        code = strip_comments(raw)
        for match in PAGE_HARDCODED_COLOR.finditer(code):
            line = code.count("\n", 0, match.start()) + 1
            problems.append(
                "%s:%d: 写了颜色字面量 %s；颜色常量只能放在 AppPalette.kt（需要豁免请加白名单并写理由）"
                % (rel, line, match.group(0))
            )
    return problems


RULES = [
    GuardRule(
        name="旧导航蓝清零",
        check=old_nav_blue_violations,
        bad_sample=lambda: {
            BAD_SAMPLE_REL: "val c = androidx.compose.ui.graphics.Color(0xFF4E6EF2)\n",
        },
        expected="4E6EF2",
    ),
    GuardRule(
        name="状态蓝保留",
        check=status_blue_missing_violations,
        bad_sample=lambda: {
            PALETTE_REL: "val live = Color(0xFFCD4843)\n",
        },
        expected="1A56C4",
    ),
    GuardRule(
        name="色板构造参数不超过 JVM 槽上限",
        check=palette_constructor_slot_violations,
        # 直接堆 128 个 Color 字段：128×2 + 4 个 mask = 260 槽。
        bad_sample=lambda: {
            PALETTE_REL: "data class AppPalette(\n"
            + "".join("    val c%d: Color,\n" % i for i in range(128))
            + ")\n",
        },
        expected="ClassFormatError",
    ),
    GuardRule(
        name="页面不写品牌色十六进制",
        check=brand_hex_in_page_violations,
        bad_sample=lambda: {
            BAD_SAMPLE_REL: "Box(Modifier.background(Color(0xFFCD4843)))\n",
        },
        expected="CD4843",
    ),
    GuardRule(
        name="深浅分支只在主题模块",
        check=appearance_branch_violations,
        bad_sample=lambda: {
            BAD_SAMPLE_REL: "val dark = isSystemInDarkTheme()\n",
        },
        expected="isSystemInDarkTheme",
    ),
    GuardRule(
        name="外观必须接在组合根",
        check=appearance_wiring_violations,
        bad_sample=lambda: {
            MAIN_ACTIVITY_REL: "fun onCreate(savedInstanceState: Bundle?) {\n}\n",
            THEME_HOST_REL: "fun AppThemeHost() {\n    Palettes.current = Palettes.Light\n}\n",
        },
        expected="首帧不会跟随设置",
    ),
    GuardRule(
        name="冷启动色值只来自色板",
        check=cold_start_hardcoded_colors,
        bad_sample=lambda: {
            COLD_START_REL: "private val SplashTop = Color(0xFFFBFAF8)\n",
        },
        expected="冷启动层写死了颜色",
    ),
    GuardRule(
        name="弹窗不写颜色字面量",
        check=popup_literal_color_violations,
        bad_sample=lambda: {
            POPUP_HOST_REL: "Box(Modifier.background(Color.White))\n",
        },
        expected="写死了颜色",
    ),
    GuardRule(
        name="课表 / 抽屉 / 地图硬编码颜色清零",
        check=slice_hardcoded_colors,
        bad_sample=lambda: {
            SLICE_FILES[0]: "Box(Modifier.background(Color(0xFFEEF1F6)))\n",
        },
        expected="本片仍写死颜色",
    ),
    GuardRule(
        name="首页与洞察图表不留硬编码颜色",
        check=home_chart_hardcoded_colors,
        bad_sample=lambda: {
            BAD_SAMPLE_REL: "val c = androidx.compose.ui.graphics.Color(0xFF123456)\n"
            "val d = androidx.compose.ui.graphics.Color.White\n",
        },
        expected="首页/图表仍写死颜色",
    ),
    GuardRule(
        name="heroLive 语义已删除",
        check=hero_live_removed_violations,
        bad_sample=lambda: {
            BAD_SAMPLE_REL: "val c = AppColors.HeroLive\n",
        },
        expected="heroLive",
    ),
    GuardRule(
        name="首页半卡底色只用异常两档语义",
        check=hero_background_semantic_violations,
        # 绕过形态：把已删除的 HeroLive 捡回来，表面结构不变。
        bad_sample=lambda: {
            BAD_SAMPLE_REL: (
                "val background by animateColorAsState(\n"
                "    targetValue = when {\n"
                "        true -> AppColors.HeroLive\n"
                "    },\n"
                ")\n"
            ),
        },
        expected="HeroLive",
    ),
    GuardRule(
        name="今日课表走当前时段配色投影",
        check=today_row_uses_now_tone_violations,
        # 删除形态：颜色判断散回 TodayRow，并退回状态蓝。
        bad_sample=lambda: {
            BAD_SAMPLE_REL: (
                "private fun TodayRow(course: TodayCourse, nowSec: Int) {\n"
                "    val border = if (state == 1) AppColors.Live else AppColors.CardLine\n"
                "}\n"
            ),
        },
        expected="todayRowTone",
    ),
    GuardRule(
        name="今日课表进行中用品牌红",
        check=today_live_tone_uses_now_violations,
        # 退回形态：把当前时段的红改回状态蓝。
        bad_sample=lambda: {
            NOW_TONE_REL: (
                "internal fun todayRowTone(state: TodayCourseState, p: AppPalette) = when (state) {\n"
                "    TodayCourseState.LIVE -> TodayRowTone(\n"
                "        node = p.live,\n"
                "        dot = p.live,\n"
                "        text = p.liveInk,\n"
                "        border = p.live,\n"
                "        title = p.ink,\n"
                "    )\n"
                "}\n"
            ),
        },
        expected="p.live",
    ),
    GuardRule(
        name="我的与二级页不写颜色字面量",
        check=me_slice_hardcoded_color_violations,
        bad_sample=lambda: {
            ME_SLICE_FILES[0]: "val c = Color.White\n",
        },
        expected="Color.White",
    ),
    GuardRule(
        name="页面默认不写颜色字面量",
        check=global_literal_color_violations,
        bad_sample=lambda: {
            "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/AppRoot.kt":
                "val c = Color(0xFF123456)\n",
        },
        expected="颜色字面量",
    ),
    GuardRule(
        name="登录流程色值只来自登录语义",
        check=login_flow_hardcoded_colors,
        # 两种残留形态：输入框写死浅灰底、按钮写死白字。Transparent 不在坏样本里。
        bad_sample=lambda: {
            rel: (
                "val field = Color(0xFFF8F7F6)\nval label = Color.White\n"
                if rel == LOGIN_SCREEN_REL
                else ""
            )
            for rel in LOGIN_FLOW_RELS
        },
        expected="登录 / 引导流程写死了颜色",
    ),
]


def test_颜色守门对真实源码全绿():
    problems = run_rules(RULES, repo_sources())
    assert problems == [], "颜色源码契约不合规：\n" + "\n".join(problems)


def test_颜色守门每条规则都会红():
    assert_all_rules_red(RULES)


def test_hero底色区写死字面量也会红():
    """红证明的第二形态：语义名换了，但直接把颜色字面量塞进半卡底色。"""
    sample = {
        BAD_SAMPLE_REL: (
            "val background by animateColorAsState(\n"
            "    targetValue = when {\n"
            "        true -> Color(0xFFE9F0FD)\n"
            "    },\n"
            ")\n"
        ),
    }
    problems = hero_background_semantic_violations(sample)
    assert any("写死" in problem for problem in problems), problems


def test_今日课表把当前时段红换回状态蓝也会红():
    """绕过形态：TodayRow 仍调用投影，但又在组件里捡回状态蓝。"""
    sample = {
        BAD_SAMPLE_REL: (
            "private fun TodayRow(course: TodayCourse, nowSec: Int) {\n"
            "    val tone = todayRowTone(state, Palettes.current)\n"
            "    val text = if (tone.text == AppColors.Now) AppColors.LiveInk else tone.text\n"
            "}\n"
        ),
    }
    problems = today_row_uses_now_tone_violations(sample)
    assert any("AppColors.LiveInk" in problem for problem in problems), problems


def test_今日课表投影退回状态蓝也会红():
    """绕过形态：只在配色表里把「进行中」改回蓝，TodayRow 结构不变。"""
    sample = {
        NOW_TONE_REL: (
            "internal fun todayRowTone(state: TodayCourseState, p: AppPalette) = when (state) {\n"
            "    TodayCourseState.LIVE -> TodayRowTone(\n"
            "        node = p.now,\n"
            "        dot = p.now,\n"
            "        text = p.liveInk,\n"
            "        border = p.now,\n"
            "        title = p.ink,\n"
            "    )\n"
            "}\n"
        ),
    }
    problems = today_live_tone_uses_now_violations(sample)
    assert any("p.liveInk" in problem for problem in problems), problems


def test_Int颜色字面量也会红():
    """绕过形态：不写 Compose Color，直接把 Int ARGB 交给画布。"""
    sample = {BAD_SAMPLE_REL: "canvas.drawColor(0xFF5A6472.toInt())\n"}
    problems = global_literal_color_violations(sample)
    assert any("0xFF5A6472" in problem for problem in problems), problems


def test_alpha常量与标志位不算颜色():
    """新规则只认 `0xFF......` 的 Int ARGB，别把普通数字也报成颜色。"""
    sample = {
        BAD_SAMPLE_REL: (
            "val alpha = 0x0D\n"
            "val flag = 0x40000000\n"
            "val max = 0x7FFFFFFF\n"
        ),
    }
    assert global_literal_color_violations(sample) == []


def test_heroLive同一行只报一次():
    """大小写两种写法出现在同一行时，按行去重只报一条。"""
    sample = {BAD_SAMPLE_REL: "val c = AppColors.heroLive + AppColors.HeroLive\n"}
    problems = hero_live_removed_violations(sample)
    assert len(problems) == 1, problems


def test_扫描面不是空的():
    """防「rglob 返回空列表 -> 永远通过」。"""
    sources = repo_sources()
    assert PALETTE_REL in sources, "扫描面里没有色板模块"
    assert len(sources) >= 100, "只扫到 %d 个 Kotlin 文件：%r" % (len(sources), list(sources)[:5])


def test_颜色字面量白名单都真实存在且写了理由():
    """白名单不能变成「随手加一行就放行」：路径必须存在，理由不能空。"""
    sources = repo_sources()
    problems = []
    for rel, reason in LITERAL_COLOR_WHITELIST.items():
        if rel not in sources:
            problems.append("%s 不在扫描面里：白名单指向了不存在的文件" % rel)
        if len(reason.strip()) < 10:
            problems.append("%s 的白名单理由太短：%r" % (rel, reason))
    assert problems == [], "\n".join(problems)


def test_品牌色族清单与色板一致():
    """守门自己也要被守：清单里的每个值都必须在色板里出现，避免清单和实现漂移。"""
    palette = strip_comments((APP_MAIN / "edu/swun/aci/app/ui/app/AppPalette.kt").read_text(encoding="utf-8"))
    missing = [hex_value for hex_value in BRAND_HEXES if hex_value not in palette.upper()]
    assert missing == [], "品牌色清单里的值在 AppPalette.kt 里找不到：%r" % (missing,)
