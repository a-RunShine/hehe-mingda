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
CORE_CLOCKIN_KT = REPO / "android" / "core-clockin" / "src" / "main" / "kotlin"
CORE_SIGNER_KT = REPO / "android" / "core-signer" / "src" / "main" / "kotlin"
UI_PREFS_REL = "edu/swun/aci/app/ui/app/UiPreferences.kt"
MAIN_ACTIVITY_REL = "edu/swun/aci/app/MainActivity.kt"
# 只允许降、不允许涨，新增弹窗/面板请放独立文件。
MAIN_ACTIVITY_MAX_LINES = 5520
LATE_ENTRY_REL = "edu/swun/aci/app/ui/clockin/LateCheckInEntry.kt"
DUTY_CORE_REL = (
    "android/core-clockin/src/main/kotlin/edu/swun/aci/clockin/DefaultLateCheckInDuty.kt"
)

UI_DIR_PREFIX = "edu/swun/aci/app/ui/"
HEHE_WORDMARK_REL = "edu/swun/aci/app/ui/app/hehe/HeheWordmark.kt"
HEHE_ALLOWLIST_LITERALS = frozenset({"民大 呵呵", "民大，呵呵"})
_STRING_LITERAL_RE = re.compile(r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"')

_VAR_DECL_RE = re.compile(r"^\s*var\s+([A-Za-z_][A-Za-z0-9_]*)\s*:", re.MULTILINE)
_LOCAL_SCOPE_RE = re.compile(r"\bval\s+([A-Za-z_][A-Za-z0-9_]*)\s*=\s*rememberCoroutineScope\s*\(")
_TOPBAR_OR_HEADER_DECL_RE = re.compile(r"\bfun\s+([A-Za-z_][A-Za-z0-9_]*(?:TopBar|Header))\s*\(")
COMMON_KT_REL = "edu/swun/aci/app/ui/app/Common.kt"
# 核验 / 查询函数不得把异常吞成 null：必须用密封结果区分「无记录」与「查询出错」。
CORE_GUARD_PREFIXES = (
    "android/core-clockin/src/main/kotlin/",
    "android/core-signer/src/main/kotlin/",
)
VERIFY_QUERY_FN_RE = re.compile(r"(?i)(verify|lookup|status|window)")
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


def _load_all_guard_sources() -> dict[str, str]:
    """守门全量语料：app 相对路径 + 两个纯 JVM 核心模块的仓库相对路径。"""
    sources = _load_main_sources()
    for root in (CORE_CLOCKIN_KT, CORE_SIGNER_KT):
        for path in sorted(root.rglob("*.kt")):
            sources[path.relative_to(REPO).as_posix()] = path.read_text(encoding="utf-8")
    return sources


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


def ui_secondary_topbar_status_bar_violations(sources: dict[str, str]) -> list[str]:
    problems: list[str] = []
    for rel, raw in sorted(sources.items()):
        if not rel.startswith(UI_DIR_PREFIX) or rel == COMMON_KT_REL:
            continue
        code = _strip_comments(raw)
        if re.search(r"\bSecondaryTopBar\s*\(", code) and "statusBarsPadding()" not in code:
            problems.append(
                f"{rel}: 调用 SecondaryTopBar(...) 的页面必须包含 statusBarsPadding()，防止顶栏与系统状态栏重叠"
            )
    return problems


def _bad_secondary_topbar_status_bar_sample() -> dict[str, str]:
    exam_rel = "edu/swun/aci/app/ui/campus/exams/ExamScheduleScreen.kt"
    return _with_replacement(
        _load_main_sources(),
        exam_rel,
        "            .statusBarsPadding(),\n",
        "",
    )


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


def _close_paren(code: str, open_index: int) -> int:
    depth = 0
    for idx in range(open_index, len(code)):
        ch = code[idx]
        if ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0:
                return idx
    return len(code) - 1


def _extract_braced(code: str, open_index: int) -> str:
    depth = 0
    for idx in range(open_index, len(code)):
        ch = code[idx]
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return code[open_index : idx + 1]
    return code[open_index:]


def _kotlin_function_names_with_body(code: str) -> list[tuple[str, str]]:
    """粗粒度提取 Kotlin 函数名与函数体，足以定位函数内部的 catch 块。"""
    declarations = list(re.finditer(r"\bfun\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(", code))
    functions: list[tuple[str, str]] = []
    for index, match in enumerate(declarations):
        open_paren = code.find("(", match.start())
        close_paren = _close_paren(code, open_paren)
        cursor = close_paren + 1
        delimiter = None
        while cursor < len(code):
            ch = code[cursor]
            if ch in "{=":
                delimiter = ch
                break
            if ch == "\n":
                # 没有函数体（接口 / abstract）的声明：到行尾就停。
                break
            cursor += 1
        if delimiter is None:
            continue
        if delimiter == "{":
            body = _extract_braced(code, cursor)
        else:
            next_start = declarations[index + 1].start() if index + 1 < len(declarations) else len(code)
            body = code[cursor:next_start]
        functions.append((match.group(1), body))
    return functions


def core_verify_catch_null_violations(sources: dict[str, str]) -> list[str]:
    problems: list[str] = []
    for rel, raw in sorted(sources.items()):
        if not rel.startswith(CORE_GUARD_PREFIXES):
            continue
        code = _strip_comments(raw)
        for name, body in _kotlin_function_names_with_body(code):
            if not VERIFY_QUERY_FN_RE.search(name):
                continue
            for catch in re.finditer(r"\bcatch\s*\(([^)]*)\)\s*\{", body):
                if "Exception" not in catch.group(1):
                    continue
                brace = catch.end() - 1
                catch_body = _extract_braced(body, brace)
                content = catch_body[1:-1].strip()
                returns_null = bool(re.search(r"\breturn\s+null\b", content))
                bare_null = content == "null" or bool(
                    re.search(r"(?:^|[;{}\n])\s*null\s*;?$", content)
                )
                if returns_null or bare_null:
                    problems.append(
                        f"{rel}: 核验/查询函数 {name} 在 catch ({catch.group(1).strip()}) "
                        "中直接返回 null；请改用密封结果类区分「无记录」与「查询出错」"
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


def main_activity_line_ceiling_violations(sources: dict[str, str]) -> list[str]:
    line_count = len(sources[MAIN_ACTIVITY_REL].splitlines())
    if line_count > MAIN_ACTIVITY_MAX_LINES:
        return [
            f"{MAIN_ACTIVITY_REL}: 行数 {line_count} 超过天花板 {MAIN_ACTIVITY_MAX_LINES}；"
            "只允许降、不允许涨，新增弹窗/面板请放独立文件"
        ]
    return []


def _bad_main_activity_line_ceiling_sample() -> dict[str, str]:
    sources = _load_main_sources()
    extra_lines = (MAIN_ACTIVITY_MAX_LINES - len(sources[MAIN_ACTIVITY_REL].splitlines())) + 1
    updated = dict(sources)
    updated[MAIN_ACTIVITY_REL] = sources[MAIN_ACTIVITY_REL] + ("\n// over ceiling" * extra_lines)
    return updated


def _bad_verify_catch_null_sample() -> dict[str, str]:
    return _with_replacement(
        _load_all_guard_sources(),
        DUTY_CORE_REL,
        "    private suspend fun lookupWindow(today: LocalDate): WindowLookup = try {",
        "    private suspend fun safeVerifyStub(): ClockInRecord? = "
        "try { null } catch (e: Exception) { null }\n\n"
        "    private suspend fun lookupWindow(today: LocalDate): WindowLookup = try {",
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
    GuardRule(
        name="core-clockin/core-signer 核验与查询函数禁止 catch Exception 直接返回 null",
        check=core_verify_catch_null_violations,
        bad_sample=_bad_verify_catch_null_sample,
        expected="safeVerifyStub",
    ),
    GuardRule(
        name="调用 SecondaryTopBar 的 UI 文件必须包含 statusBarsPadding()",
        check=ui_secondary_topbar_status_bar_violations,
        bad_sample=_bad_secondary_topbar_status_bar_sample,
        expected="ExamScheduleScreen.kt",
    ),
    GuardRule(
        name="MainActivity.kt 行数不得超过天花板（只允许降、不允许涨）",
        check=main_activity_line_ceiling_violations,
        bad_sample=_bad_main_activity_line_ceiling_sample,
        expected=f"超过天花板 {MAIN_ACTIVITY_MAX_LINES}",
    ),
]


def test_real_sources_pass_retro_guardrails():
    problems = run_rules(RULES, _load_all_guard_sources())
    assert not problems, "\n".join(problems)


def test_every_retro_guardrail_is_red():
    assert_all_rules_red(RULES)
