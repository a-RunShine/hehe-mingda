# -*- coding: utf-8 -*-
"""复盘沉淀的源码守门：死配置键、弹层被替换后的已取消协程作用域、UI 文案禁用「呵呵」。

每条规则都按 `tests/guard_cases.py` 登记 `GuardRule`，并在真实源码上注入单一违规
自证会红。
"""
from __future__ import annotations

import re
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules

REPO = Path(__file__).resolve().parent.parent
MAIN_KT = REPO / "android" / "app" / "src" / "main" / "kotlin"
UI_PREFS_REL = "edu/swun/aci/app/ui/app/UiPreferences.kt"
MAIN_ACTIVITY_REL = "edu/swun/aci/app/MainActivity.kt"
LATE_ENTRY_REL = "edu/swun/aci/app/ui/clockin/LateCheckInEntry.kt"

UI_DIR_PREFIX = "edu/swun/aci/app/ui/"
HEHE_WORDMARK_REL = "edu/swun/aci/app/ui/app/hehe/HeheWordmark.kt"
HEHE_ALLOWLIST_LITERALS = frozenset({"民大 呵呵", "民大，呵呵"})
_STRING_LITERAL_RE = re.compile(r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"')

_VAR_DECL_RE = re.compile(r"^\s*var\s+([A-Za-z_][A-Za-z0-9_]*)\s*:", re.MULTILINE)
_LOCAL_SCOPE_RE = re.compile(r"\bval\s+([A-Za-z_][A-Za-z0-9_]*)\s*=\s*rememberCoroutineScope\s*\(")
_TOPBAR_OR_HEADER_DECL_RE = re.compile(r"\bfun\s+([A-Za-z_][A-Za-z0-9_]*(?:TopBar|Header))\s*\(")
COMMON_KT_REL = "edu/swun/aci/app/ui/app/Common.kt"
# 仅允许确属卡片 / 浮层 / 列表段头 / 弹层的 *Header 函数，不允许页面级手写顶栏。
HEADER_ALLOWLIST = frozenset({
    "AboutHeader",
    "CourseArchiveHeader",
    "FloatingCardHeader",
    "FloatingCardSheetHeader",
    "RouteHeader",
    "SheetHeader",
})


def _strip_comments(text: str) -> str:
    text = re.sub(r"/\*[\s\S]*?\*/", "", text)
    return re.sub(r"//[^\n]*", "", text)


def _load_main_sources() -> dict[str, str]:
    return {
        path.relative_to(MAIN_KT).as_posix(): path.read_text(encoding="utf-8")
        for path in sorted(MAIN_KT.rglob("*.kt"))
    }


def _with_replacement(sources: dict[str, str], rel: str, old: str, new: str) -> dict[str, str]:
    assert old in sources[rel], f"坏样本注入锚点不存在：{rel} -> {old!r}"
    updated = dict(sources)
    updated[rel] = sources[rel].replace(old, new, 1)
    return updated


def ui_preferences_dead_key_violations(sources: dict[str, str]) -> list[str]:
    prefs_src = _strip_comments(sources[UI_PREFS_REL])
    other_body = "\n".join(
        _strip_comments(content)
        for rel, content in sources.items()
        if rel != UI_PREFS_REL
    )
    problems: list[str] = []
    for name in _VAR_DECL_RE.findall(prefs_src):
        read_re = re.compile(rf"\.{re.escape(name)}\b(?![ \t]*=(?!=))")
        if not read_re.search(other_body):
            problems.append(
                f"{UI_PREFS_REL}: 配置属性 {name} 在生产代码中没有任何读取点（死配置键）"
            )
    return problems


def _extract_balanced_call(text: str, start_idx: int) -> str:
    depth = 0
    started = False
    for idx in range(start_idx, len(text)):
        ch = text[idx]
        if ch in "({":
            depth += 1
            started = True
        elif ch in ")}":
            depth -= 1
            if started and depth == 0:
                return text[start_idx : idx + 1]
    return text[start_idx:]


def popup_replaced_sheet_scope_violations(sources: dict[str, str]) -> list[str]:
    problems: list[str] = []
    for rel, raw in sources.items():
        if "BottomSheetRequest" not in raw:
            continue
        code = _strip_comments(raw)
        local_scopes = _LOCAL_SCOPE_RE.findall(code)
        if not local_scopes:
            continue
        for match in re.finditer(r"popups\.show\s*\(", code):
            call_body = _extract_balanced_call(code, match.start())
            if "lateCheckInSheetRequest(" in call_body and "enableExplanation" not in call_body and "lateCheckInMapSheetRequest" not in call_body:
                continue
            for scope_name in local_scopes:
                if re.search(rf"\b{re.escape(scope_name)}\.launch\b", call_body):
                    problems.append(
                        f"{rel}: popups.show(...) 回调里使用了会随抽屉卸载而取消的局部 {scope_name}.launch，"
                        "应改用长存活作用域"
                    )
    return problems


def ui_hehe_copy_violations(sources: dict[str, str]) -> list[str]:
    problems: list[str] = []
    for rel, raw in sorted(sources.items()):
        if not rel.startswith(UI_DIR_PREFIX):
            continue
        code = _strip_comments(raw)
        for match in _STRING_LITERAL_RE.finditer(code):
            literal = match.group(0)
            inner = literal[3:-3] if literal.startswith('"""') else literal[1:-1]
            if "呵呵" not in inner:
                continue
            if rel == HEHE_WORDMARK_REL and inner.strip() in HEHE_ALLOWLIST_LITERALS:
                continue
            problems.append(
                f"{rel}: 用户可见 UI 字符串包含禁用词「呵呵」：{literal}"
            )
    return problems


def ui_private_topbar_violations(sources: dict[str, str]) -> list[str]:
    problems: list[str] = []
    for rel, raw in sorted(sources.items()):
        if not rel.startswith(UI_DIR_PREFIX) or rel == COMMON_KT_REL:
            continue
        code = _strip_comments(raw)
        for match in _TOPBAR_OR_HEADER_DECL_RE.finditer(code):
            name = match.group(1)
            if name in HEADER_ALLOWLIST:
                continue
            problems.append(
                f"{rel}: 禁止在 Common.kt 之外手写页面级顶栏/头部函数 {name}(...)，"
                "请复用 SecondaryTopBar"
            )
    return problems


def _bad_private_topbar_sample() -> dict[str, str]:
    sources = _load_main_sources()
    return _with_replacement(
        sources,
        LATE_ENTRY_REL,
        "package edu.swun.aci.app.ui.clockin",
        "package edu.swun.aci.app.ui.clockin\n\nprivate fun FooTopBar() {}",
    )


def _bad_hehe_copy_sample() -> dict[str, str]:
    sources = _load_main_sources()
    return _with_replacement(
        sources,
        LATE_ENTRY_REL,
        "package edu.swun.aci.app.ui.clockin",
        'package edu.swun.aci.app.ui.clockin\n\nprivate const val BAD_HINT = "别戳了，呵呵"',
    )


def _bad_dead_pref_sample() -> dict[str, str]:
    sources = _load_main_sources()
    sources = _with_replacement(
        sources,
        UI_PREFS_REL,
        "var annualFee: Int",
        "var ghostFlag: Boolean\n        get() = false\n        set(_) {}\n\n    var annualFee: Int",
    )
    return _with_replacement(
        sources,
        MAIN_ACTIVITY_REL,
        "uiPrefs.annualFee = annualFee",
        "uiPrefs.annualFee = annualFee\n            uiPrefs.ghostFlag = true",
    )


def _bad_cancelled_sheet_scope_sample() -> dict[str, str]:
    sources = _load_main_sources()
    return _with_replacement(
        sources,
        LATE_ENTRY_REL,
        "scope.launch {\n                            val result = actions.setAutoDuty(config, enabled = true)",
        "sheetScope.launch {\n                            val result = actions.setAutoDuty(config, enabled = true)",
    )


RULES = [
    GuardRule(
        name="UiPreferences 不允许存在无读取点的死配置键",
        check=ui_preferences_dead_key_violations,
        bad_sample=_bad_dead_pref_sample,
        expected="ghostFlag",
    ),
    GuardRule(
        name="抽屉内切换弹窗的回调不得捕获局部 rememberCoroutineScope",
        check=popup_replaced_sheet_scope_violations,
        bad_sample=_bad_cancelled_sheet_scope_sample,
        expected="sheetScope.launch",
    ),
    GuardRule(
        name="UI 字符串字面量不得包含禁用词「呵呵」",
        check=ui_hehe_copy_violations,
        bad_sample=_bad_hehe_copy_sample,
        expected="别戳了，呵呵",
    ),
    GuardRule(
        name="Common.kt 之外禁止新增页面级 *TopBar / *Header 函数",
        check=ui_private_topbar_violations,
        bad_sample=_bad_private_topbar_sample,
        expected="FooTopBar",
    ),
]


def test_real_sources_pass_retro_guardrails():
    problems = run_rules(RULES, _load_main_sources())
    assert not problems, "\n".join(problems)


def test_every_retro_guardrail_is_red():
    assert_all_rules_red(RULES)
