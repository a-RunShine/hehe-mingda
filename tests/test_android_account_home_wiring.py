# -*- coding: utf-8 -*-
"""账号隔离清理、首页与 AppRoot 接线、闹钟对账保活的源码契约。

这些修复都发生在「接线」上：纯逻辑单测全绿，宿主仍可能漏掉一行调用。
每条判据都在真实源码上注入单一违规自证会红。
"""
from __future__ import annotations

import re
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules
from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
APP = REPO / "android" / "app" / "src" / "main" / "kotlin" / "edu" / "swun" / "aci" / "app"
MAIN_REL = "edu/swun/aci/app/MainActivity.kt"
APPROOT_REL = "edu/swun/aci/app/ui/app/AppRoot.kt"
HOME_REL = "edu/swun/aci/app/ui/app/HomeScreen.kt"
CACHE_REL = "edu/swun/aci/app/data/FileScoreCache.kt"


def _load() -> dict[str, str]:
    return {
        path.relative_to(APP.parents[3]).as_posix(): path.read_text(encoding="utf-8")
        for path in sorted(APP.rglob("*.kt"))
    }


def _with(sources: dict[str, str], rel: str, old: str, new: str) -> dict[str, str]:
    assert old in sources[rel], f"坏样本锚点不存在：{rel} -> {old!r}"
    out = dict(sources)
    out[rel] = sources[rel].replace(old, new, 1)
    return out


def _function_body(code: str, signature: str) -> str:
    start = code.find(signature)
    if start < 0:
        return ""
    brace = code.find("{", start)
    if brace < 0:
        return ""
    depth = 0
    for index in range(brace, len(code)):
        if code[index] == "{":
            depth += 1
        elif code[index] == "}":
            depth -= 1
            if depth == 0:
                return code[brace : index + 1]
    return ""


def file_score_cache_clear_problems(sources: dict[str, str]) -> list[str]:
    code = strip_comments(sources.get(CACHE_REL, ""))
    if not re.search(r"fun\s+clearAll\s*\(", code):
        return [f"{CACHE_REL}: 缺少 clearAll()：退出登录 / 换号无法清掉个人成绩缓存"]
    return []


def switch_account_cleanup_problems(sources: dict[str, str]) -> list[str]:
    code = strip_comments(sources.get(MAIN_REL, ""))
    submit = _function_body(code, "private fun submitLogin(")
    problems: list[str] = []
    if not submit:
        return [f"{MAIN_REL}: 找不到 submitLogin"]
    hook_at = submit.find("LoginCommitHook")
    if hook_at < 0:
        problems.append(f"{MAIN_REL}: 换号清理没有交给 LoginCommitHook")
    else:
        hook_body = _function_body(submit[hook_at:], "LoginCommitHook")
        if "SWITCH_ACCOUNT" not in hook_body:
            problems.append(f"{MAIN_REL}: 提交钩子没有区分 SWITCH_ACCOUNT")
        if (
            "clearScoreAndNativeSessionForAccountChange" not in hook_body
            and ("FileScoreCache" not in hook_body or "clearAll()" not in hook_body)
        ):
            problems.append(f"{MAIN_REL}: 换号清理没有清成绩缓存 FileScoreCache.clearAll()")
        if "PREFS_NAME" not in hook_body and "clearScoreAndNativeSessionForAccountChange" not in hook_body:
            problems.append(f"{MAIN_REL}: 换号清理没有清原生网关会话")
    helper = _function_body(code, "private suspend fun clearScoreAndNativeSessionForAccountChange(")
    if "PREFS_NAME" not in helper or "clearAll()" not in helper:
        problems.append(f"{MAIN_REL}: 换号清理助手没有同时清成绩缓存与原生网关会话")
    logout = _function_body(code, "override fun onLogout()")
    if "FileScoreCache" not in logout or "clearAll()" not in logout:
        problems.append(f"{MAIN_REL}: onLogout 没有清成绩缓存")
    hygiene = _function_body(code, "private suspend fun applySessionHygiene(")
    if "FileScoreCache" not in hygiene or "clearAll()" not in hygiene:
        problems.append(f"{MAIN_REL}: applySessionHygiene 没有清成绩缓存")
    return problems


def watchdog_preserve_problems(sources: dict[str, str]) -> list[str]:
    code = strip_comments(sources.get(MAIN_REL, ""))
    body = _function_body(code, "private suspend fun syncLocalAlarms(")
    if "preserveActiveWatchdog" not in body:
        return [f"{MAIN_REL}: syncLocalAlarms 漏传 preserveActiveWatchdog，会误取消运行中的课堂窗口看门狗"]
    if "ProbeForegroundService.isRunningInProcess" not in body or "activeServiceMode" not in body:
        return [f"{MAIN_REL}: preserveActiveWatchdog 没有按当前运行态判定"]
    return []


def stable_loader_problems(sources: dict[str, str]) -> list[str]:
    code = strip_comments(sources.get(MAIN_REL, ""))
    problems: list[str] = []
    for name in ("scoreTermsLoader", "scoresLoaderAsync", "calendarBuildAsync"):
        if not re.search(rf"val\s+{name}\b[^\n]*=\s*remember\s*\(", code, re.S):
            problems.append(f"{MAIN_REL}: {name} 没有用 remember 稳定引用，宿主重组会闪回空态并重发请求")
    return problems


def late_checkin_dismiss_problems(sources: dict[str, str]) -> list[str]:
    problems: list[str] = []
    home = strip_comments(sources.get(HOME_REL, ""))
    root = strip_comments(sources.get(APPROOT_REL, ""))
    for name, code in ((HOME_REL, home), (APPROOT_REL, root)):
        if "lateCheckInSheetRequest(" not in code:
            problems.append(f"{name}: 找不到 lateCheckInSheetRequest")
            continue
        for match in re.finditer(r"lateCheckInSheetRequest\s*\(", code):
            depth = 0
            index = match.end() - 1
            for index in range(match.end() - 1, len(code)):
                if code[index] == "(":
                    depth += 1
                elif code[index] == ")":
                    depth -= 1
                    if depth == 0:
                        break
            call = code[match.start() : index + 1]
            if "onDismiss" not in call:
                problems.append(f"{name}: lateCheckInSheetRequest 没有传 onDismiss 刷新首页半卡")
    if "onRefreshClockInHome" not in home:
        problems.append(f"{HOME_REL}: HomeScreen 没有透传 onRefreshClockInHome")
    if "onRefreshClockInHome" not in root:
        problems.append(f"{APPROOT_REL}: AppRoot 没有把 onRefreshClockInHome 接到弹层关闭")
    return problems


def app_root_scores_problems(sources: dict[str, str]) -> list[str]:
    root = strip_comments(sources.get(APPROOT_REL, ""))
    problems: list[str] = []
    loader_effect = root.find("LaunchedEffect(scoresOpen, scoresReloadSignal, scoreTermsLoader)")
    if loader_effect < 0:
        problems.append(f"{APPROOT_REL}: 找不到成绩学期加载 LaunchedEffect")
    else:
        tail = root[loader_effect : loader_effect + 900]
        if "try {" not in tail or "catch" not in tail:
            problems.append(f"{APPROOT_REL}: scoreTermsLoader 的 LaunchedEffect 缺少 try/catch")
        if "CancellationException" not in tail:
            problems.append(f"{APPROOT_REL}: scoreTermsLoader 的 catch 没有重抛 CancellationException")
    if "onVerify = {" not in root or "snapshotFlow" not in root:
        problems.append(f"{APPROOT_REL}: 空教室一键验证没有等待登录结果，会立刻误弹「验证还没完成」")
    remind_at = root.find("ScoresActionKind.REMIND")
    if remind_at < 0 or "onSetScoreReminder" not in root[remind_at : remind_at + 300]:
        problems.append(f"{APPROOT_REL}: 「出分后提醒我」没有持久化关注学期")
    if "已记录出分提醒，后续更新后会提示查看" in root:
        problems.append(f"{APPROOT_REL}: 「出分后提醒我」仍是空壳 toast")
    return problems


def settings_input_problems(sources: dict[str, str]) -> list[str]:
    code = strip_comments(sources.get(MAIN_REL, ""))
    insight = _function_body(code, "private fun InsightSubContent(")
    tconfig = _function_body(code, "private fun TConfigSubContent(")
    problems: list[str] = []
    fee_at = insight.find('title = "年学费"')
    fee_window = insight[fee_at : fee_at + 700] if fee_at >= 0 else ""
    if "feeDraft" not in fee_window or "AnnualFeeInput" not in fee_window:
        problems.append(f"{MAIN_REL}: 年学费没有本地文本缓冲，最后一位删不掉")
    term_at = tconfig.find('SubSection("学期名称")')
    term_window = tconfig[term_at : term_at + 1400] if term_at >= 0 else ""
    if "termDraft" not in term_window or "TermAliasInput" not in term_window:
        problems.append(f"{MAIN_REL}: 学期名称没有编辑态草稿，无法输空格或清空")
    return problems


RULES = [
    GuardRule(
        name="FileScoreCache 提供 clearAll",
        check=file_score_cache_clear_problems,
        bad_sample=lambda: _with(_load(), CACHE_REL, "fun clearAll()", "fun wipe()"),
        expected="clearAll",
    ),
    GuardRule(
        name="换号与退出登录清理成绩缓存和原生网关会话",
        check=switch_account_cleanup_problems,
        bad_sample=lambda: _with(
            _load(), MAIN_REL,
            "clearScoreAndNativeSessionForAccountChange()",
            "Unit",
        ),
        expected="换号清理",
    ),
    GuardRule(
        name="syncLocalAlarms 保留运行中的课堂窗口看门狗",
        check=watchdog_preserve_problems,
        bad_sample=lambda: _with(
            _load(), MAIN_REL,
            "            preserveActiveWatchdog = ScheduleAlarmPlanner.preserveActiveWatchdog(\n"
            "                isRunningInProcess = ProbeForegroundService.isRunningInProcess,\n"
            "                activeServiceMode = ProbeForegroundService.activeServiceMode,\n"
            "            ),\n",
            "",
        ),
        expected="preserveActiveWatchdog",
    ),
    GuardRule(
        name="成绩与校历加载器用 remember 稳定引用",
        check=stable_loader_problems,
        bad_sample=lambda: _with(
            _load(), MAIN_REL,
            "val scoreTermsLoader: suspend () -> List<edu.swun.aci.campus.scores.ScoreTerm> =\n            remember(applicationContext) {",
            "val scoreTermsLoader: suspend () -> List<edu.swun.aci.campus.scores.ScoreTerm> =\n            run {",
        ),
        expected="scoreTermsLoader",
    ),
    GuardRule(
        name="晚打卡弹层关闭后刷新首页半卡",
        check=late_checkin_dismiss_problems,
        bad_sample=lambda: _with(
            _load(), HOME_REL,
            "                        lateCheckInSheetRequest(\n"
            "                            onVerify = onOpenClockInVerify,\n"
            "                            onDismiss = onRefreshClockInHome,\n"
            "                        ),",
            "                        lateCheckInSheetRequest(onVerify = onOpenClockInVerify),",
        ),
        expected="onDismiss",
    ),
    GuardRule(
        name="AppRoot 成绩学期兜底、一键验证与出分提醒收口",
        check=app_root_scores_problems,
        bad_sample=lambda: _with(
            _load(), APPROOT_REL,
            "                                    actions.onSetScoreReminder(selectedTermId)\n"
            "                                    snackbars.show(\n"
            "                                        edu.swun.aci.app.ui.campus.scores.ScoreReminderPolicy.SUBSCRIBED_MESSAGE,\n"
            "                                    )",
            '                                    snackbars.show("已记录出分提醒，后续更新后会提示查看")',
        ),
        expected="出分后提醒我",
    ),
    GuardRule(
        name="设置页年学费与学期名称编辑态缓冲",
        check=settings_input_problems,
        bad_sample=lambda: _with(
            _load(), MAIN_REL,
            "            // 编辑态文本缓冲：允许删空最后一位，只有合法非负整数才写回偏好。\n"
            "            var feeDraft by remember(annualFeeState) { mutableStateOf(annualFeeState.toString()) }\n"
            "            SubInputRow(\n"
            "                title = \"年学费\",\n"
            "                subtitle = \"学费换算卡按它折算每节价值（0–100000）\",\n"
            "                value = feeDraft,\n"
            "                numeric = true,\n"
            "            ) { text ->\n"
            "                if (!edu.swun.aci.app.ui.app.AnnualFeeInput.accepts(text)) return@SubInputRow\n"
            "                feeDraft = text\n"
            "                edu.swun.aci.app.ui.app.AnnualFeeInput.parsed(text)?.let { v ->\n"
            "                    annualFeeState = v\n"
            "                    uiPrefs.annualFee = v\n"
            "                }\n"
            "            }",
            "            SubInputRow(\n"
            "                title = \"年学费\",\n"
            "                subtitle = \"学费换算卡按它折算每节价值（0–100000）\",\n"
            "                value = annualFeeState.toString(),\n"
            "                numeric = true,\n"
            "            ) { text -> text.toIntOrNull()?.takeIf { it in 0..100000 }?.let { v ->\n"
            "                annualFeeState = v\n"
            "                uiPrefs.annualFee = v\n"
            "            } }",
        ),
        expected="年学费",
    ),
]


def test_账号隔离与首页接线守门通过():
    problems = run_rules(RULES, _load())
    assert not problems, "\n".join(problems)


def test_每条守门规则都自证会红():
    assert_all_rules_red(RULES)
