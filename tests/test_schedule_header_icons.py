# -*- coding: utf-8 -*-
"""全界面 Unicode 字符箭头守门（#51 打磨，PR #60 扩展）。

为什么需要它
    顶栏的周次下拉、学期下拉与前后翻周箭头曾用 Unicode 字形（`⌄` / `▾` / `‹` / `›`），
    字号稍变就歪斜发虚；换成矢量折角后，若以后有人图省事写回字形，眼睛不会报错、
    单测也照样绿。PR #60 只守了 ScheduleScreen，本文件把范围扩到
    `ui/app/` 下所有界面文件（含子目录），只钉住四件事：矢量路径常量在、
    任何界面文件不再把 `⌄` / `▾` / `‹` / `›` / `▼` / `▲` 当按钮图标、
    少数纯文案里的 `›` 白名单极窄且必须真实存在、顶栏箭头语义描述完整。

白名单（只放纯文案里的符号，不是独立图标控件）
    - `HomeScreen.kt` / `HomeWarningProjector.kt`：「去处理 ›」「去处理 › · 共 N 项」
      是警告槽/待处理清单的行动文案，与 `HomeWarningProjectorTest` 的断言绑定。
    - `guide/GuideCatalog.kt`：引导残留小字「… ›」是整句文案的一部分，与
      `GuideCatalogTest` 的断言绑定。

跑法：python -m pytest tests/test_schedule_header_icons.py -q
"""
from __future__ import annotations

from functools import lru_cache
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules
from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
ANDROID = REPO / "android"

UI_APP_REL = "app/src/main/kotlin/edu/swun/aci/app/ui/app"
COMMON = UI_APP_REL + "/Common.kt"
SCHEDULE = UI_APP_REL + "/ScheduleScreen.kt"
ME_SCREEN = UI_APP_REL + "/MeScreen.kt"
ME_SUB_PAGE = UI_APP_REL + "/MeSubPage.kt"
ME_WIDGET_SHEET = UI_APP_REL + "/MeWidgetSheet.kt"
PICKUP_HUB = UI_APP_REL + "/pickup/platform/PickupHubScreen.kt"
PICKUP_CODE = UI_APP_REL + "/pickup/PickupCodeScreen.kt"
HOME_SCREEN = UI_APP_REL + "/HomeScreen.kt"
HOME_WARNING_PROJECTOR = UI_APP_REL + "/HomeWarningProjector.kt"
GUIDE_CATALOG = UI_APP_REL + "/guide/GuideCatalog.kt"

BANNED_GLYPHS = ("⌄", "▾", "‹", "›", "▼", "▲")
EXPECTED_PATHS = {
    "CHEVRON_DOWN": "M6 9l6 6 6-6",
    "CHEVRON_LEFT": "M15 18l-6-6 6-6",
    "CHEVRON_RIGHT": "M9 18l6-6-6-6",
}

# (相对 ui/app 的文件, 纯文案片段, 期望出现次数, 原因)
WHITELIST = (
    (
        HOME_SCREEN,
        'Text("去处理 ›"',
        1,
        "待处理清单行的行动文案后缀，是整句文案的一部分，不是独立图标控件",
    ),
    (
        HOME_WARNING_PROJECTOR,
        '"去处理 ›"',
        1,
        "警告槽行动文案，与 HomeWarningProjectorTest 断言绑定",
    ),
    (
        HOME_WARNING_PROJECTOR,
        '"去处理 › · 共 ${entries.size} 项"',
        1,
        "警告槽多条行动文案，与 HomeWarningProjectorTest 断言绑定",
    ),
    (
        GUIDE_CATALOG,
        '"功能引导未完成 · 还差「" + copyOf(residual.step).shortLabel + "」›"',
        1,
        "引导残留小字的整句文案，与 GuideCatalogTest 断言绑定",
    ),
    (
        GUIDE_CATALOG,
        '"功能引导未完成 · 还差 " + residual.count + " 步 ›"',
        1,
        "引导残留小字的整句文案，与 GuideCatalogTest 断言绑定",
    ),
)

# 原本用字符箭头、PR #60 后改用矢量折角的界面必须真的用上对应常量，
# 防止有人把图标直接删掉来绕过字形守门。
VECTOR_EXPECTATIONS = (
    (ME_SCREEN, ("LineIcons.CHEVRON_DOWN", "LineIcons.CHEVRON_RIGHT")),
    (ME_SUB_PAGE, ("LineIcons.CHEVRON_RIGHT",)),
    (ME_WIDGET_SHEET, ("LineIcons.CHEVRON_LEFT",)),
    (PICKUP_HUB, ("LineIcons.CHEVRON_LEFT", "LineIcons.CHEVRON_RIGHT")),
    (PICKUP_CODE, ("LineIcons.CHEVRON_LEFT",)),
)


@lru_cache(maxsize=1)
def _source_map() -> dict[str, str]:
    root = ANDROID / UI_APP_REL
    return {
        path.relative_to(ANDROID).as_posix(): path.read_text(encoding="utf-8")
        for path in sorted(root.rglob("*.kt"))
    }


def _sources() -> dict[str, str]:
    return dict(_source_map())


def _with(sources: dict[str, str], rel: str, text: str) -> dict[str, str]:
    return {**sources, rel: text}


def _ui_app_files(sources: dict[str, str]):
    prefix = UI_APP_REL + "/"
    return {
        rel: text
        for rel, text in sources.items()
        if rel.startswith(prefix) and rel.endswith(".kt")
    }


def _whitelist_for(rel: str) -> list[tuple[str, int, str]]:
    return [(snippet, count, reason) for f, snippet, count, reason in WHITELIST if f == rel]


def chevron_constants_problems(sources: dict[str, str]) -> list[str]:
    code = strip_comments(sources.get(COMMON, ""))
    problems: list[str] = []
    for name, path in EXPECTED_PATHS.items():
        if f'const val {name} = "{path}"' not in code:
            problems.append(f"LineIcons 缺少 {name} = {path!r}: 顶栏矢量折角路径被改动或删除")
    return problems


def ui_app_glyph_problems(sources: dict[str, str]) -> list[str]:
    """ui/app 下所有界面文件：剥注释、扣掉白名单纯文案后不得再有字符箭头。"""
    problems: list[str] = []
    for rel, text in sorted(_ui_app_files(sources).items()):
        code = strip_comments(text)
        for snippet, _count, _reason in _whitelist_for(rel):
            code = code.replace(snippet, "")
        for glyph in BANNED_GLYPHS:
            if glyph in code:
                problems.append(
                    f"{rel} 仍含 Unicode 字形 {glyph!r}：按钮/箭头图标请用 LineSvgIcon(LineIcons.CHEVRON_*)"
                )
    return problems


def whitelist_narrow_problems(sources: dict[str, str]) -> list[str]:
    """白名单只允许少量已知纯文案，且每条都必须原样存在，防止悄悄放宽或留死条目。"""
    problems: list[str] = []
    for rel, snippet, count, _reason in WHITELIST:
        code = strip_comments(sources.get(rel, ""))
        actual = code.count(snippet)
        if actual != count:
            problems.append(
                f"{rel} 白名单文案 {snippet!r} 期望出现 {count} 次，实际 {actual} 次："
                "文案已改动请同步收窄白名单，或有人把字形又写回了界面"
            )
    return problems


def vector_icon_problems(sources: dict[str, str]) -> list[str]:
    problems: list[str] = []
    common_code = strip_comments(sources.get(COMMON, ""))
    secondary_has_chevron = "fun SecondaryTopBar(" in common_code and "LineIcons.CHEVRON_LEFT" in common_code
    for rel, icons in VECTOR_EXPECTATIONS:
        code = strip_comments(sources.get(rel, ""))
        for icon in icons:
            if icon in code:
                continue
            if icon == "LineIcons.CHEVRON_LEFT" and secondary_has_chevron and "SecondaryTopBar(" in code:
                continue
            problems.append(f"{rel} 没有用上 {icon}：字符箭头应替换为矢量折角而不是直接删掉")
    return problems


def header_semantics_problems(sources: dict[str, str]) -> list[str]:
    code = strip_comments(sources.get(SCHEDULE, ""))
    problems: list[str] = []
    if 'semantics { contentDescription = "切换学期：$label" }' not in code:
        problems.append("TermPill 丢了学期切换的语义描述")
    if "contentDescription = label" not in code:
        problems.append("WeekArrow 丢了箭头语义描述：读屏与 UI 测试找不到上一周/下一周")
    if '"上一周"' not in code or '"下一周"' not in code:
        problems.append("WeekArrow 调用点缺少「上一周」/「下一周」文案")
    for icon in ("LineIcons.CHEVRON_DOWN", "LineIcons.CHEVRON_LEFT", "LineIcons.CHEVRON_RIGHT"):
        if icon not in code:
            problems.append(f"ScheduleScreen 没有用上 {icon}")
    return problems


RULES = [
    GuardRule(
        name="矢量折角常量与路径一致",
        check=chevron_constants_problems,
        bad_sample=lambda: _with(_sources(), COMMON, _source_map()[COMMON].replace('"M6 9l6 6 6-6"', '"M6 9l6 6 6-5"', 1)),
        expected="CHEVRON_DOWN",
    ),
    GuardRule(
        name="ui/app 所有界面不再把字符箭头当图标",
        check=ui_app_glyph_problems,
        # 假样本：向一个原本干净的界面注入 Text("▾")，守门必须变红。
        bad_sample=lambda: _with(
            _sources(),
            HOME_SCREEN,
            _source_map()[HOME_SCREEN] + '\n@Composable\nprivate fun FakeArrow() { Text("▾") }\n',
        ),
        expected="▾",
    ),
    GuardRule(
        name="字符箭头白名单极窄且条目真实存在",
        check=whitelist_narrow_problems,
        bad_sample=lambda: _with(
            _sources(),
            GUIDE_CATALOG,
            _source_map()[GUIDE_CATALOG].replace('" 步 ›"', '" 步"', 1),
        ),
        expected="GuideCatalog",
    ),
    GuardRule(
        name="替换后的界面仍保留矢量折角",
        check=vector_icon_problems,
        bad_sample=lambda: _with(
            _sources(),
            ME_SUB_PAGE,
            _source_map()[ME_SUB_PAGE].replace("LineIcons.CHEVRON_RIGHT", "LineIcons.CHEVRON_DOWN"),
        ),
        expected="MeSubPage",
    ),
    GuardRule(
        name="顶栏箭头语义描述完整",
        check=header_semantics_problems,
        bad_sample=lambda: _with(
            _sources(),
            SCHEDULE,
            _source_map()[SCHEDULE].replace("contentDescription = label", ""),
        ),
        expected="WeekArrow",
    ),
]


def test_schedule_header_icons_contract():
    problems = run_rules(RULES, _sources())
    assert problems == [], "\n".join(problems)


def test_every_rule_has_red_proof():
    assert_all_rules_red(RULES)
