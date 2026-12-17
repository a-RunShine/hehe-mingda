# -*- coding: utf-8 -*-
"""课表顶栏箭头图标守门（#51 打磨）。

为什么需要它
    顶栏的周次下拉、学期下拉与前后翻周箭头曾用 Unicode 字形（`⌄` / `▾` / `‹` / `›`），
    字号稍变就歪斜发虚；换成矢量折角后，若以后有人图省事写回字形，眼睛不会报错、
    单测也照样绿。这里只钉住三件事：矢量路径常量在、ScheduleScreen 不再渲染这些字形、
    四个箭头控件都还保留语义描述。

跑法：python -m pytest tests/test_schedule_header_icons.py -q
"""
from __future__ import annotations

from functools import lru_cache
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules
from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
ANDROID = REPO / "android"

COMMON = "app/src/main/kotlin/edu/swun/aci/app/ui/app/Common.kt"
SCHEDULE = "app/src/main/kotlin/edu/swun/aci/app/ui/app/ScheduleScreen.kt"

FILES = (COMMON, SCHEDULE)
BANNED_GLYPHS = ("⌄", "▾", "‹", "›")
EXPECTED_PATHS = {
    "CHEVRON_DOWN": "M6 9l6 6 6-6",
    "CHEVRON_LEFT": "M15 18l-6-6 6-6",
    "CHEVRON_RIGHT": "M9 18l6-6-6-6",
}


@lru_cache(maxsize=1)
def _source_map() -> dict[str, str]:
    return {rel: (ANDROID / rel).read_text(encoding="utf-8") for rel in FILES}


def _sources() -> dict[str, str]:
    return dict(_source_map())


def _with(sources: dict[str, str], rel: str, text: str) -> dict[str, str]:
    return {**sources, rel: text}


def chevron_constants_problems(sources: dict[str, str]) -> list[str]:
    code = strip_comments(sources.get(COMMON, ""))
    problems: list[str] = []
    for name, path in EXPECTED_PATHS.items():
        if f'const val {name} = "{path}"' not in code:
            problems.append(f"LineIcons 缺少 {name} = {path!r}: 顶栏矢量折角路径被改动或删除")
    return problems


def header_glyph_problems(sources: dict[str, str]) -> list[str]:
    code = strip_comments(sources.get(SCHEDULE, ""))
    problems: list[str] = []
    for glyph in BANNED_GLYPHS:
        if glyph in code:
            problems.append(f"ScheduleScreen 仍含 Unicode 字形 {glyph!r}：顶栏箭头请用 LineSvgIcon 矢量折角")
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
        name="ScheduleScreen 不再渲染 Unicode 箭头字形",
        check=header_glyph_problems,
        bad_sample=lambda: _with(_sources(), SCHEDULE, _source_map()[SCHEDULE].replace('LineIcons.CHEVRON_DOWN', '"⌄"', 1)),
        expected="⌄",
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
