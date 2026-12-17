# -*- coding: utf-8 -*-
"""「我的」页入口文档与源码同步守门。

真源
    - `MeRowProjector.kt`：`PRIMARY_ORDER` / `ADVANCED_ORDER` / `DEBUG_ORDER` 与 `MeRowId` 标题；
    - `MeScreen.kt`：分组标签 `常用` / `高级 / 排障` / `调试（仅调试包）`。

被守文档
    - `GLOSSARY.md`：`ReleaseVisibleEntry`、`AdvancedTroubleshootingEntry`、`FunctionGuide`；
    - `.claude/skills/verify-mingda/features/me-settings.md`。

每条规则都有注入旧文案（7 个一级入口、3 个高级项、旧分组名）的坏样本，由
`assert_all_rules_red` 遍历证明会红。
"""
from __future__ import annotations

import re
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules

REPO = Path(__file__).resolve().parent.parent
APP_UI = REPO / "android" / "app" / "src" / "main" / "kotlin" / "edu" / "swun" / "aci" / "app" / "ui" / "app"
PROJECTOR = APP_UI / "MeRowProjector.kt"
ME_SCREEN = APP_UI / "MeScreen.kt"
GLOSSARY = REPO / "GLOSSARY.md"
ME_SETTINGS = REPO / ".claude" / "skills" / "verify-mingda" / "features" / "me-settings.md"

GROUP_LABELS = ("常用", "高级 / 排障", "调试（仅调试包）")


def _read(path: Path) -> str:
    assert path.is_file(), "找不到 %s" % path
    return path.read_text(encoding="utf-8")


def _sample() -> dict:
    return {
        "projector": _read(PROJECTOR),
        "me_screen": _read(ME_SCREEN),
        "glossary": _read(GLOSSARY),
        "me_settings": _read(ME_SETTINGS),
    }


def _order(source: str, name: str) -> list[str]:
    match = re.search(
        r"val\s+" + re.escape(name) + r"\s*:\s*List<MeRowId>\s*=\s*listOf\((.*?)\)",
        source,
        re.S,
    )
    if match is None:
        return []
    return re.findall(r"MeRowId\.([A-Z_]+)", match.group(1))


def _titles(source: str) -> dict[str, str]:
    enum = re.search(r"enum class MeRowId\(val title: String\)\s*\{(.*?)\}", source, re.S)
    if enum is None:
        return {}
    return dict(re.findall(r'([A-Z_]+)\("([^"]+)"\)', enum.group(1)))


def _ordered_titles(source: str, name: str) -> list[str]:
    titles = _titles(source)
    return [titles[key] for key in _order(source, name) if key in titles]


def _glossary_block(glossary: str, term_marker: str) -> str:
    start = glossary.find(term_marker)
    if start < 0:
        return ""
    end = glossary.find("_Avoid_:", start)
    return glossary[start : end if end > 0 else len(glossary)]


def _primary_problems(sample: dict) -> list[str]:
    primary = _ordered_titles(sample["projector"], "PRIMARY_ORDER")
    problems: list[str] = []
    if not primary:
        return ["MeRowProjector.PRIMARY_ORDER 解析为空"]
    block = _glossary_block(sample["glossary"], "(ReleaseVisibleEntry)")
    if not block:
        problems.append("GLOSSARY.md 缺少 ReleaseVisibleEntry 条目")
    else:
        positions = []
        for title in primary:
            idx = block.find(title)
            if idx < 0:
                problems.append("GLOSSARY ReleaseVisibleEntry 漏掉一级入口：%s" % title)
            else:
                positions.append(idx)
        if len(positions) == len(primary) and positions != sorted(positions):
            problems.append("GLOSSARY ReleaseVisibleEntry 一级入口顺序与 PRIMARY_ORDER 不一致")
        for debug_title in _ordered_titles(sample["projector"], "DEBUG_ORDER"):
            if debug_title in block:
                problems.append("GLOSSARY ReleaseVisibleEntry 混入调试包入口：%s" % debug_title)
    doc = sample["me_settings"]
    positions = []
    for title in primary:
        idx = doc.find(title)
        if idx < 0:
            problems.append("me-settings.md 漏掉一级入口：%s" % title)
        else:
            positions.append(idx)
    if len(positions) == len(primary) and positions != sorted(positions):
        problems.append("me-settings.md 一级入口顺序与 PRIMARY_ORDER 不一致")
    return problems


def _advanced_problems(sample: dict) -> list[str]:
    advanced = _ordered_titles(sample["projector"], "ADVANCED_ORDER")
    problems: list[str] = []
    if not advanced:
        return ["MeRowProjector.ADVANCED_ORDER 解析为空"]
    block = _glossary_block(sample["glossary"], "(AdvancedTroubleshootingEntry)")
    if not block:
        problems.append("GLOSSARY.md 缺少 AdvancedTroubleshootingEntry 条目")
    else:
        positions = []
        for title in advanced:
            idx = block.find(title)
            if idx < 0:
                problems.append("GLOSSARY AdvancedTroubleshootingEntry 漏掉：%s" % title)
            else:
                positions.append(idx)
        if len(positions) == len(advanced) and positions != sorted(positions):
            problems.append("GLOSSARY AdvancedTroubleshootingEntry 顺序与 ADVANCED_ORDER 不一致")
        for primary_title in _ordered_titles(sample["projector"], "PRIMARY_ORDER"):
            if primary_title in block:
                problems.append(
                    "GLOSSARY AdvancedTroubleshootingEntry 混入一级入口：%s" % primary_title
                )
    doc = sample["me_settings"]
    if "高级 / 排障" not in doc:
        problems.append("me-settings.md 缺少折叠分组标签：高级 / 排障")
    for title in advanced:
        if title not in doc:
            problems.append("me-settings.md 缺少高级排障入口：%s" % title)
    if "展开" not in doc:
        problems.append("me-settings.md 缺少展开 `高级 / 排障` 的步骤")
    return problems


def _group_label_problems(sample: dict) -> list[str]:
    screen = sample["me_screen"]
    problems: list[str] = []
    for label in GROUP_LABELS:
        if label not in screen:
            problems.append("MeScreen.kt 缺少分组标签：%s" % label)
    doc = sample["me_settings"]
    for label in GROUP_LABELS:
        if label not in doc:
            problems.append("me-settings.md 缺少分组标签：%s" % label)
    for stale in ("`值守` / `数据` / `其他`", "`值守`", "`数据`", "`其他`"):
        if stale in doc:
            problems.append("me-settings.md 仍使用旧分组名下写法：%s" % stale)
    for debug_title in _ordered_titles(sample["projector"], "DEBUG_ORDER"):
        if debug_title not in doc:
            problems.append("me-settings.md 缺少调试包入口：%s" % debug_title)
    return problems


def _function_guide_problems(sample: dict) -> list[str]:
    block = _glossary_block(sample["glossary"], "(FunctionGuide)")
    problems: list[str] = []
    if not block:
        return ["GLOSSARY.md 缺少 FunctionGuide 条目"]
    expected = "我的 → 高级 / 排障 → 教学楼位置"
    if expected not in block:
        problems.append("GLOSSARY FunctionGuide 手动路径应为 %r" % expected)
    return problems


RULES = [
    GuardRule(
        name="ReleaseVisibleEntry 与 PRIMARY_ORDER 同步",
        check=_primary_problems,
        bad_sample=lambda: _primary_bad(),
        expected="桌面小组件",
    ),
    GuardRule(
        name="AdvancedTroubleshootingEntry 与 ADVANCED_ORDER 同步",
        check=_advanced_problems,
        bad_sample=lambda: _advanced_bad(),
        expected="AdvancedTroubleshootingEntry",
    ),
    GuardRule(
        name="MeScreen 分组标签与 me-settings.md 同步",
        check=_group_label_problems,
        bad_sample=lambda: _group_bad(),
        expected="分组标签",
    ),
    GuardRule(
        name="FunctionGuide 手动路径经过高级 / 排障",
        check=_function_guide_problems,
        bad_sample=lambda: _guide_bad(),
        expected="FunctionGuide",
    ),
]


def _primary_bad() -> dict:
    sample = _sample()
    stale = (
        "**正式包可见入口 (ReleaseVisibleEntry)**：\n"
        "**「我的」** 一级页在正式包中保留的七个入口：教务账号、自动值守、权限检查、"
        "课表配置、学期洞察、外观、关于。\n"
    )
    start = sample["glossary"].find("**正式包可见入口 (ReleaseVisibleEntry)**")
    end = sample["glossary"].find("_Avoid_:", start)
    assert start >= 0 and end > start, "GLOSSARY 缺少 ReleaseVisibleEntry 锚点"
    sample["glossary"] = sample["glossary"][:start] + stale + sample["glossary"][end:]
    return sample


def _advanced_bad() -> dict:
    sample = _sample()
    start = sample["glossary"].find("**高级排障入口 (AdvancedTroubleshootingEntry)**")
    end = sample["glossary"].find("_Avoid_:", start)
    assert start >= 0 and end > start, "GLOSSARY 缺少 AdvancedTroubleshootingEntry 锚点"
    stale = (
        "**高级排障入口 (AdvancedTroubleshootingEntry)**：\n"
        "收纳教学楼位置、记录日志、桌面小组件三项。\n"
    )
    sample["glossary"] = sample["glossary"][:start] + stale + sample["glossary"][end:]
    return sample


def _group_bad() -> dict:
    sample = _sample()
    sample["me_settings"] = sample["me_settings"].replace(
        "常用", "值守"
    ).replace("高级 / 排障", "数据").replace("调试（仅调试包）", "其他")
    return sample


def _guide_bad() -> dict:
    sample = _sample()
    sample["glossary"] = sample["glossary"].replace(
        "我的 → 高级 / 排障 → 教学楼位置", "我的 → 教学楼位置"
    )
    return sample


# ---------------------------------------------------------------------------
# 正向契约 + 红证明
# ---------------------------------------------------------------------------

def test_me_rows_and_labels_match_docs():
    problems = run_rules(RULES, _sample())
    assert problems == [], "\n".join(problems)


def test_every_rule_has_red_proof():
    assert_all_rules_red(RULES)
