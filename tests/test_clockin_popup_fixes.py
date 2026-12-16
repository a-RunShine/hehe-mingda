# -*- coding: utf-8 -*-
"""晚打卡调度 / 补提与弹窗交互 6 项修复的源码守门。

为什么需要它
    这几处缺陷都发生在 Compose 组合 / 生效时机 / 调度时序里，JVM 单测碰不到：
    - 减弱动态下同变体换窗，`LaunchedEffect` 只盯 `visible`，新弹窗的过渡态永远停在 false；
    - 底部弹层连续切换时 `pullPx` / `scroll` 残留，上一张的下拉位移把下一张整体压沉；
    - 轮询只在自己正常收口后才排明天 21:30，中途被杀会永久失约；
    - 关闭开关只撤闹钟没停前台服务，或详情弹层被替换后丢失外层 `onDismiss`。

    每一条都写成了带坏样本的规则，断言它确实会红（CODING_STANDARDS 第 1 条）。

跑法：python -m pytest tests/test_clockin_popup_fixes.py -q
"""
from __future__ import annotations

import re
from pathlib import Path

from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
POPUP_DIR = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/popup"
CLOCKIN_DIR = "android/app/src/main/kotlin/edu/swun/aci/app/clockin"
UI_CLOCKIN_DIR = "android/app/src/main/kotlin/edu/swun/aci/app/ui/clockin"

HOST = POPUP_DIR + "/PopupHost.kt"
SHEET = POPUP_DIR + "/PopupBottomSheet.kt"
RUNTIME = CLOCKIN_DIR + "/LateCheckInRuntime.kt"
ENTRY = UI_CLOCKIN_DIR + "/LateCheckInEntry.kt"
ACTIONS = UI_CLOCKIN_DIR + "/LateCheckInSheetActions.kt"
DUTY = "android/core-clockin/src/main/kotlin/edu/swun/aci/clockin/DefaultLateCheckInDuty.kt"


def _read(rel: str) -> str:
    path = REPO / rel
    assert path.is_file(), "找不到文件：%s" % rel
    return path.read_text(encoding="utf-8")


# ---------------------------------------------------------------------------
# 规则 1：同变体换窗时 LaunchedEffect 必须按 objectId 重新触发
# ---------------------------------------------------------------------------

def popup_effect_key_problems(sources: dict[str, str]) -> list[str]:
    code = strip_comments(sources.get(HOST, ""))
    problems: list[str] = []
    # 三个独立的弹窗壳各有一句 `LaunchedEffect(visible) { transition.targetState = visible }`。
    bare = re.findall(r"LaunchedEffect\s*\(\s*visible\s*\)\s*\{\s*transition\.targetState", code)
    if len(bare) < 3:
        # 少于 3 句也不报红（正常源码恰好 3 句）：只有还能看到裸 visible 才报。
        pass
    if bare:
        problems.append(
            "PopupHost 仍有 LaunchedEffect(visible) 只盯 visible：减弱动态下同变体换窗会卡死"
        )
    keyed = re.findall(
        r"LaunchedEffect\s*\(\s*visible\s*,\s*request\.objectId\s*\)\s*\{\s*transition\.targetState",
        code,
    )
    if len(keyed) < 3:
        problems.append(
            "PopupHost 三个弹窗壳的 LaunchedEffect 必须同时以 visible 与 request.objectId 为 key（现只见到 %d 处）"
            % len(keyed)
        )
    if not re.search(r"is\s+BottomSheetRequest\s*->\s*key\s*\(\s*request\.objectId\s*\)\s*\{", code):
        problems.append("PopupHost 渲染 BottomSheetRequest 时没有包一层 key(request.objectId)")
    return problems


# ---------------------------------------------------------------------------
# 规则 2：底部弹层的 pullPx / scroll 按 objectId 隔离，下滑关闭分支清零 pullPx
# ---------------------------------------------------------------------------

def bottom_sheet_state_problems(sources: dict[str, str]) -> list[str]:
    code = strip_comments(sources.get(SHEET, ""))
    problems: list[str] = []
    if not re.search(r"remember\s*\(\s*request\.objectId\s*\)\s*\{\s*ScrollState\s*\(", code):
        problems.append("PopupBottomSheet 的 scroll 未按 request.objectId 复位")
    if not re.search(r"remember\s*\(\s*request\.objectId\s*\)\s*\{\s*mutableFloatStateOf\s*\(\s*0f\s*\)\s*\}", code):
        problems.append("PopupBottomSheet 的 pullPx 未按 request.objectId 复位")
    # 两条下滑结束分支（拖拽松手 settle 与嵌套滚动 onPreFling）在 latestDismiss() 前后都要清零。
    settle_at = code.find("val settle")
    if settle_at < 0:
        problems.append("PopupBottomSheet 缺少拖拽松手 settle")
    else:
        settle_body = _extract_block(code[settle_at:], "val settle")
        if "pullPx = 0f" not in settle_body:
            problems.append("PopupBottomSheet 拖拽松手分支没有清零 pullPx")
    prefling_at = code.find("override suspend fun onPreFling")
    if prefling_at < 0:
        problems.append("PopupBottomSheet 缺少 onPreFling 分支")
    else:
        window = code[prefling_at : code.find("return if (shouldClose)", prefling_at)]
        if "pullPx = 0f" not in window:
            problems.append("PopupBottomSheet 嵌套滚动 onPreFling 分支没有清零 pullPx")
    return problems


# ---------------------------------------------------------------------------
# 规则 3：轮询开始前与 finally 预排次日 21:30；BootRetry 一并排；syncSchedule 透传精确权限
# ---------------------------------------------------------------------------

def runtime_alarm_problems(sources: dict[str, str]) -> list[str]:
    code = strip_comments(sources.get(RUNTIME, ""))
    problems: list[str] = []

    polling = _extract_block(code, "suspend fun runPolling(")
    if not polling:
        problems.append("找不到 LateCheckInRuntime.runPolling")
    else:
        session_at = polling.find("session.runPolling(")
        schedule_calls = [m.start() for m in re.finditer(r"scheduleNextFixedStartIfEnabled\(", polling)]
        finally_at = polling.rfind("finally")
        before_calls = [pos for pos in schedule_calls if finally_at < 0 or pos < finally_at]
        if session_at < 0:
            problems.append("runPolling 没有调用 session.runPolling")
        elif not any(pos < session_at for pos in before_calls):
            problems.append("runPolling 开始轮询前没有预排下一次 21:30 闹钟")
        if finally_at < 0 or not any(pos > finally_at for pos in schedule_calls):
            problems.append("runPolling 的 finally 中没有重排下一次 21:30 闹钟")

    boot = _extract_block(code, "suspend fun rescheduleOnBoot(")
    if not boot:
        problems.append("找不到 LateCheckInRuntime.rescheduleOnBoot")
    else:
        retry_at = boot.find("LateClockInBootAction.BootRetry")
        branch = boot[retry_at:] if retry_at >= 0 else ""
        branch = branch.split("ServiceRuntimeLogic.LateClockInBootAction.ScheduleNext")[0]
        if "scheduleBootRetry(" not in branch:
            problems.append("BootRetry 分支没有排开机补打")
        if "scheduleFixedStart(" not in branch:
            problems.append("BootRetry 分支没有同时预排次日 21:30")

    sync = _extract_block(code, "suspend fun syncSchedule(")
    if not sync:
        problems.append("找不到 LateCheckInRuntime.syncSchedule")
    else:
        if not re.search(r"val\s+\w+\s*=\s*LateCheckInAlarmPlanner\.scheduleFixedStart\(", sync):
            problems.append("syncSchedule 丢弃了 scheduleFixedStart 返回的 Boolean")
        if "exactAlarmGranted" not in sync:
            problems.append("syncSchedule 没有把精确闹钟降级信息写进 SyncReport")

    if "exactAlarmGranted" not in strip_comments(sources.get(ACTIONS, "")):
        problems.append("LateCheckInSheetActions.messageFor 没有透传未授精确闹钟权限的提示")
    if "未授精确闹钟权限" not in strip_comments(sources.get(ACTIONS, "")):
        problems.append("LateCheckInSheetActions 没有给出精确闹钟权限缺失的诚实提示")
    if "ProbeScheduler.canScheduleExactAlarms(" not in strip_comments(sources.get(ENTRY, "")):
        problems.append("LateCheckInEntry 没有在详情弹层给出精确闹钟权限缺失提示")
    return problems


# ---------------------------------------------------------------------------
# 规则 4：关闭开关同时撤闹钟 + 停服务；onDismiss 透传到重开的详情弹层
# ---------------------------------------------------------------------------

def entry_problems(sources: dict[str, str]) -> list[str]:
    code = strip_comments(sources.get(ENTRY, ""))
    problems: list[str] = []
    cancel = re.search(r"cancelAlarm\s*=\s*\{[\s\S]*?\n\s*\},", code)
    if not cancel:
        problems.append("找不到 LateCheckInEntry 的 cancelAlarm 回调")
    else:
        block = cancel.group(0)
        if "LateCheckInAlarmPlanner.cancel(" not in block:
            problems.append("cancelAlarm 没有撤销晚打卡闹钟")
        if "stopLateClockIn(" not in block:
            problems.append("cancelAlarm 没有停止晚打卡前台轮询服务")

    if not re.search(r"fun\s+lateCheckInSheetRequest\([\s\S]*?onDismiss\s*:\s*\(\)\s*->\s*Unit\s*=\s*\{\s*\}", code):
        problems.append("lateCheckInSheetRequest 缺少带默认值的 onDismiss 参数")
    body = _extract_block(code, "fun lateCheckInSheetRequest(")
    if body and not re.search(r"LateCheckInSheetBody\([\s\S]*?onDismiss\s*=\s*onDismiss", body):
        problems.append("lateCheckInSheetRequest 没有把 onDismiss 透传给 LateCheckInSheetBody")
    # 重开的详情弹层（地图换点关闭、取消/确认开启后的两处）都要保留 onDismiss。
    for match in re.finditer(r"lateCheckInSheetRequest\(", code):
        call = _extract_balanced(code, match.start())
        if "onVerify = onVerify" in call and "onDismiss = onDismiss" not in call:
            problems.append("重开的详情弹层调用点丢失了 onDismiss 透传")
            break
    return problems


# ---------------------------------------------------------------------------
# 规则 5：补提使用本轮最新校验通过的点位
# ---------------------------------------------------------------------------

def duty_point_problems(sources: dict[str, str]) -> list[str]:
    code = strip_comments(sources.get(DUTY, ""))
    problems: list[str] = []
    if not re.search(r"resumeFromLedger\(existing,\s*today,\s*now,\s*point\)", code):
        problems.append("run 没有把最新校验通过的 point 传给 resumeFromLedger")
    retry = _extract_block(code, "private suspend fun retryAfterVerify(")
    if not retry:
        problems.append("找不到 retryAfterVerify")
    else:
        if "submitNow(today, now, entry.point)" in retry:
            problems.append("retryAfterVerify 仍在提交旧账本里的 entry.point")
        if not re.search(r"submitNow\(today,\s*now,\s*point\)", retry):
            problems.append("retryAfterVerify 补提没有使用传入的最新 point")
    return problems


# ---------------------------------------------------------------------------
# 小工具
# ---------------------------------------------------------------------------

def _extract_block(code: str, marker: str) -> str:
    start = code.find(marker)
    if start < 0:
        return ""
    # 跳过参数列表里的默认值 / 函数类型（例如 `onProgress: (String) -> Unit = {}`）：
    # 先找到与 marker 中首个 `(` 配对的 `)`，再从它之后找函数体的 `{`。
    open_paren = code.find("(", start)
    index = open_paren
    depth = 0
    while index < len(code):
        ch = code[index]
        if ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0:
                break
        index += 1
    brace = code.find("{", index)
    if brace < 0:
        return ""
    return _extract_balanced(code, brace)


def _extract_balanced(text: str, open_index: int) -> str:
    depth = 0
    for idx in range(open_index, len(text)):
        ch = text[idx]
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return text[open_index : idx + 1]
    return text[open_index:]


def _real_sources() -> dict[str, str]:
    return {
        HOST: _read(HOST),
        SHEET: _read(SHEET),
        RUNTIME: _read(RUNTIME),
        ENTRY: _read(ENTRY),
        ACTIONS: _read(ACTIONS),
        DUTY: _read(DUTY),
    }


def test_真实源码通过六项修复守门():
    sources = _real_sources()
    assert popup_effect_key_problems(sources) == []
    assert bottom_sheet_state_problems(sources) == []
    assert runtime_alarm_problems(sources) == []
    assert entry_problems(sources) == []
    assert duty_point_problems(sources) == []


# 每条规则都配一个故意写坏的样本，证明守门会红。

def test_红证明_裸visible的LaunchedEffect会红():
    sources = _real_sources()
    sources[HOST] = sources[HOST].replace(
        "LaunchedEffect(visible, request.objectId) { transition.targetState = visible }",
        "LaunchedEffect(visible) { transition.targetState = visible }",
        1,
    )
    assert any("LaunchedEffect(visible)" in p for p in popup_effect_key_problems(sources))


def test_红证明_底部弹层未包key会红():
    sources = _real_sources()
    sources[HOST] = sources[HOST].replace("is BottomSheetRequest -> key(request.objectId) {", "is BottomSheetRequest -> run {")
    assert any("key(request.objectId)" in p for p in popup_effect_key_problems(sources))


def test_红证明_pullPx未按objectId复位会红():
    sources = _real_sources()
    sources[SHEET] = sources[SHEET].replace(
        "var pullPx by remember(request.objectId) { mutableFloatStateOf(0f) }",
        "var pullPx by remember { mutableFloatStateOf(0f) }",
    )
    assert any("pullPx" in p for p in bottom_sheet_state_problems(sources))


def test_红证明_下滑关闭不清零pullPx会红():
    sources = _real_sources()
    sources[SHEET] = sources[SHEET].replace("                        pullPx = 0f\n                        if (shouldClose) latestDismiss()", "                        if (shouldClose) latestDismiss()")
    assert any("onPreFling" in p for p in bottom_sheet_state_problems(sources))


def test_红证明_轮询前不预排会红():
    sources = _real_sources()
    sources[RUNTIME] = sources[RUNTIME].replace(
        "            scheduleNextFixedStartIfEnabled(\n                context = appContext,\n                enabled = config.enabled,\n                now = now,\n                zoneId = ZoneId.systemDefault(),\n            )",
        "",
        1,
    )
    assert any("开始轮询前" in p for p in runtime_alarm_problems(sources))


def test_红证明_BootRetry不预排次日会红():
    sources = _real_sources()
    sources[RUNTIME] = sources[RUNTIME].replace(
        "                LateCheckInAlarmPlanner.scheduleFixedStart(\n                    appContext,\n                    LateCheckInAlarmPlanner.nextFixedStartAt(now),\n                    zoneId,\n                )\n                Log.i(TAG, \"开机重排晚打卡：窗内未收工，1 分钟后补打\")",
        "                Log.i(TAG, \"开机重排晚打卡：窗内未收工，1 分钟后补打\")",
    )
    assert any("BootRetry" in p for p in runtime_alarm_problems(sources))


def test_红证明_丢弃精确闹钟返回值会红():
    sources = _real_sources()
    sources[RUNTIME] = sources[RUNTIME].replace(
        "val exactAlarmGranted = LateCheckInAlarmPlanner.scheduleFixedStart(appContext, next, zoneId)",
        "LateCheckInAlarmPlanner.scheduleFixedStart(appContext, next, zoneId)",
    )
    assert any("Boolean" in p or "精确闹钟" in p for p in runtime_alarm_problems(sources))


def test_红证明_关闭开关不停服务会红():
    sources = _real_sources()
    sources[ENTRY] = sources[ENTRY].replace(
        "runCatching { edu.swun.aci.app.probe.ProbeForegroundService.stopLateClockIn(context) }",
        "runCatching { }",
    )
    assert any("stop" in p.lower() or "前台" in p for p in entry_problems(sources))


def test_红证明_重开弹层丢onDismiss会红():
    sources = _real_sources()
    sources[ENTRY] = sources[ENTRY].replace(
        "                                        onDismiss = onDismiss,\n                                        onVerify = onVerify,",
        "                                        onVerify = onVerify,",
        1,
    )
    assert any("onDismiss" in p for p in entry_problems(sources))


def test_红证明_补提继续用旧账本点位会红():
    sources = _real_sources()
    sources[DUTY] = sources[DUTY].replace("return submitNow(today, now, point)", "return submitNow(today, now, entry.point)")
    assert any("entry.point" in p for p in duty_point_problems(sources))
