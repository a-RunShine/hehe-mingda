# -*- coding: utf-8 -*-
"""debug adb 指令入口与验收日志的源码守门（#264 / 评审修订）。

为什么需要它
    指令入口只在 debug 构建生效；release 一旦可达，普通用户用一条 `am start`
    就能凭空造出「没签上」、打开失败浮窗或清掉失败记录。这类接线错误不会让
    任何 Kotlin 单测变红：单测只喂 action/reason 给解析函数，守卫被拿掉它们
    仍然全绿。

设计（CODING_STANDARDS 第 1 条：守门必须自证会红）
    判据登记成 `GuardRule`（`tests/guard_cases.py`），坏样本是「故意写坏的源码」。
    红证明同时覆盖删除形态与绕过形态：
      - 删掉 debug 守卫 / 把处理挪到守卫外 / 把解析守卫挪到处理之后；
      - 把 `injected` 事件挪出 `if (visible)` 块、把浮窗来源删掉、把拒绝事件删掉。

跑法：python -m pytest tests/test_android_debug_intent.py -q
"""
from __future__ import annotations

import re
from functools import lru_cache
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules

# 剥注释只有一份实现（按 Kotlin 词法，保行号）。
from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
ANDROID = REPO / "android"
APP_MAIN = ANDROID / "app/src/main/kotlin"

MAIN = "app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt"
COMMANDS = "app/src/main/kotlin/edu/swun/aci/app/data/DebugIntentCommand.kt"
LOG = "app/src/main/kotlin/edu/swun/aci/app/data/AcceptanceLog.kt"
INJECT = "app/src/main/kotlin/edu/swun/aci/app/data/DebugSignFailureInjection.kt"
APP_ROOT = "app/src/main/kotlin/edu/swun/aci/app/ui/app/AppRoot.kt"
HOME = "app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeScreen.kt"
NOTIFY = "app/src/main/kotlin/edu/swun/aci/app/notify/SignFailureNotification.kt"

FILES = (MAIN, COMMANDS, LOG, INJECT, APP_ROOT, HOME, NOTIFY)

EVENTS = (
    "injected",
    "card_visible",
    "popup_opened",
    "notification_posted",
    "resolved",
    "expired",
    "cleared",
    "demo_seeded",
)

# 每类事件必须由哪个接缝发出：只有写在对的文件里，日志才对应真实行为。
EVENT_SITES = {
    INJECT: ("injected", "resolved", "expired", "cleared"),
    HOME: ("card_visible",),
    APP_ROOT: ("popup_opened",),
    NOTIFY: ("notification_posted",),
    MAIN: ("demo_seeded",),
}

OPEN_POPUP_BRANCH = (
    "            DebugIntentCommand.OpenPopup -> {\n"
    "                pendingSignFailureOpenSource = edu.swun.aci.app.ui.app.SignFailurePopupSource.DEBUG\n"
    "                pendingSignFailureOpen = true\n"
    "            }"
)


@lru_cache(maxsize=1)
def _source_map() -> dict[str, str]:
    return {rel: (ANDROID / rel).read_text(encoding="utf-8") for rel in FILES}


def _sources() -> dict[str, str]:
    return dict(_source_map())


def _with(sources: dict[str, str], rel: str, text: str) -> dict[str, str]:
    return {**sources, rel: text}


def read(rel: str) -> str:
    src = _source_map().get(rel)
    assert src is not None, "找不到 " + rel
    return src


def _fun_body(source: str, signature: str) -> str:
    """花括号配对的函数体；坏样本只改这一段，避免改到同名别处。"""
    idx = source.find(signature)
    if idx < 0:
        return ""
    brace = source.find("{", idx)
    if brace < 0:
        return ""
    depth = 0
    for i in range(brace, len(source)):
        if source[i] == "{":
            depth += 1
        elif source[i] == "}":
            depth -= 1
            if depth == 0:
                return source[brace : i + 1]
    return ""


def _if_block_body(source: str, signature: str) -> str:
    """从 `signature` 起第一个 `{ ... }` 的配对区间（用于钉住事件所在分支）。"""
    idx = source.find(signature)
    if idx < 0:
        return ""
    brace = source.find("{", idx)
    if brace < 0:
        return ""
    depth = 0
    for i in range(brace, len(source)):
        if source[i] == "{":
            depth += 1
        elif source[i] == "}":
            depth -= 1
            if depth == 0:
                return source[brace : i + 1]
    return ""


def _debug_block_spans(source: str) -> list[tuple[int, int]]:
    """所有 `if (BuildConfig.DEBUG) { ... }` 的花括号区间（配对边界，不豁免到文件尾）。"""
    spans: list[tuple[int, int]] = []
    for match in re.finditer(r"if\s*\(\s*BuildConfig\.DEBUG\s*\)\s*\{", source):
        start = source.find("{", match.start())
        depth = 0
        for i in range(start, len(source)):
            if source[i] == "{":
                depth += 1
            elif source[i] == "}":
                depth -= 1
                if depth == 0:
                    spans.append((start, i))
                    break
    return spans


def _all_kotlin_sources(sources: dict[str, str]) -> dict[str, str]:
    """磁盘上的全部 main 源码，样本里改过的文件优先（坏样本要能造出第二个入口）。"""
    contents: dict[str, str] = {}
    for path in sorted(APP_MAIN.rglob("*.kt")):
        rel = str(path.relative_to(ANDROID))
        contents[rel] = path.read_text(encoding="utf-8")
    contents.update(sources)
    return contents


# ---------------------------------------------------------------- 一、指令入口的 debug 守卫


def command_entry_guard_problems(sources: dict[str, str]) -> list[str]:
    """`handleDebugCommand(` 的调用点只在 `if (BuildConfig.DEBUG)` 里出现。"""
    main = strip_comments(sources.get(MAIN, ""))
    problems: list[str] = []
    spans = _debug_block_spans(main)
    calls = [
        match.start()
        for match in re.finditer(r"handleDebugCommand\(", main)
        # 跳过函数声明本身，只检查调用点。
        if not main[: match.start()].rstrip().endswith("fun")
    ]
    if not calls:
        problems.append("applyDeepLink 没有调用 handleDebugCommand：debug 指令入口没有落点")
    for index in calls:
        if not any(start <= index <= end for start, end in spans):
            problems.append("handleDebugCommand 在 BuildConfig.DEBUG 之外被调用：release 也能执行 debug 指令")
    return problems


def command_handler_guard_problems(sources: dict[str, str]) -> list[str]:
    """处理函数自己再守一次：release 连解析都不该发生。"""
    main = strip_comments(sources.get(MAIN, ""))
    body = _fun_body(main, "private fun handleDebugCommand(")
    if not body:
        return ["找不到 handleDebugCommand：debug 指令没有处理落点"]
    if not re.match(r"\{\s*if\s*\(\s*!\s*BuildConfig\.DEBUG\s*\)\s*return\s+false", body):
        return ["handleDebugCommand 没有 BuildConfig.DEBUG 守卫：release 也会解析并执行指令"]
    return []


def parse_guard_problems(sources: dict[str, str]) -> list[str]:
    """解析函数把 debugBuild 当第一个判断，且生产调用点传的是 BuildConfig.DEBUG。"""
    commands = strip_comments(sources.get(COMMANDS, ""))
    main = strip_comments(sources.get(MAIN, ""))
    problems: list[str] = []

    body = _fun_body(commands, "fun parse(")
    if not body:
        problems.append("找不到 DebugIntentCommands.parse：指令解析没有落点")
    elif not re.match(r"\{\s*if\s*\(\s*!\s*debugBuild\s*\)\s*return\s+null", body):
        problems.append("parse 没有把 debugBuild 判断放在第一个语句：release 也能解析指令")

    if "debugBuild = BuildConfig.DEBUG" not in main:
        problems.append("handleDebugCommand 没有把 BuildConfig.DEBUG 传给 parse")
    return problems


# ---------------------------------------------------------------- 二、动作语义


def rejection_event_problems(sources: dict[str, str]) -> list[str]:
    """解析失败 / 注入写不进去时必须报一条拒绝事件，脚本才能区分「没执行」和「执行失败」。"""
    main = strip_comments(sources.get(MAIN, ""))
    problems: list[str] = []
    for event in ("command_rejected", "inject_rejected"):
        if 'AcceptanceLog.event("' + event + '"' not in main:
            problems.append("缺少拒绝事件 " + event + "：命令被拒时脚本只能靠超时")
    return problems


def open_popup_path_problems(sources: dict[str, str]) -> list[str]:
    """`open_popup` 必须复用 `pendingSignFailureOpen`，不另写一套打开逻辑。"""
    main = strip_comments(sources.get(MAIN, ""))
    body = _fun_body(main, "private fun handleDebugCommand(")
    if not body:
        return ["找不到 handleDebugCommand：开源浮窗动作没有落点"]
    if not re.search(
        r"DebugIntentCommand\.OpenPopup\s*->\s*\{[^}]*pendingSignFailureOpen\s*=\s*true",
        body,
        re.S,
    ):
        return ["OpenPopup 没有走 pendingSignFailureOpen：打开了另一条失败浮窗路径"]
    return []


def consume_extras_problems(sources: dict[str, str]) -> list[str]:
    """两个 debug extra 都要被消费，配置变更重建 Activity 时不能重复执行。"""
    main = strip_comments(sources.get(MAIN, ""))
    handler = _fun_body(main, "private fun handleDebugCommand(")
    helper = _fun_body(main, "private fun consumeDebugExtras(")
    problems: list[str] = []
    if not handler:
        problems.append("找不到 handleDebugCommand：extras 消费没有调用点")
    elif "consumeDebugExtras(intent)" not in handler:
        problems.append("handleDebugCommand 没有调用 consumeDebugExtras")
    if not helper:
        problems.append("找不到 consumeDebugExtras：extras 消费没有落点")
    else:
        for key in ("EXTRA_ACTION", "EXTRA_REASON"):
            if "intent.removeExtra(DebugIntentCommands." + key + ")" not in helper:
                problems.append("consumeDebugExtras 没有消费 " + key)
    return problems


# ---------------------------------------------------------------- 三、验收日志


def injected_event_node_problems(sources: dict[str, str]) -> list[str]:
    """`injected` 必须在 `if (visible)` 块内：写盘被终态挡住时不能报成功。"""
    inject = strip_comments(sources.get(INJECT, ""))
    body = _fun_body(inject, "suspend fun inject(")
    if not body:
        return ["找不到 DebugSignFailureInjection.inject：injected 事件没有落点"]
    visible = _if_block_body(body, "if (visible)")
    if not visible:
        return ["找不到 if (visible) 块：injected 事件没有可锚定的成功分支"]
    if 'AcceptanceLog.event("injected"' not in visible:
        return ["injected 事件不在 if (visible) 块内：写盘被拒时也会报成功"]
    return []


def popup_source_problems(sources: dict[str, str]) -> list[str]:
    """`popup_opened` 必须带来源，且 debug 指令打开的来源是 DEBUG。"""
    app_root = strip_comments(sources.get(APP_ROOT, ""))
    main = strip_comments(sources.get(MAIN, ""))
    problems: list[str] = []
    if 'AcceptanceLog.event("popup_opened", "trigger=" + source.wire)' not in app_root:
        problems.append("popup_opened 没有带 trigger 来源：自动弹窗会伪装成指令打开")
    if "SignFailurePopupSource.DEBUG" not in main:
        problems.append("open_popup 没有把来源标成 DEBUG：脚本无法只认指令打开")
    return problems


def acceptance_event_problems(sources: dict[str, str]) -> list[str]:
    """八类事件都要通过 AcceptanceLog 发出。"""
    problems: list[str] = []
    combined = "\n".join(strip_comments(sources.get(rel, "")) for rel in EVENT_SITES)
    for event in EVENTS:
        if 'AcceptanceLog.event("' + event + '"' not in combined:
            problems.append("缺少验收事件 " + event)
    return problems


def acceptance_site_problems(sources: dict[str, str]) -> list[str]:
    """每类事件写在真正承载该行为的接缝文件里。"""
    problems: list[str] = []
    for rel, events in EVENT_SITES.items():
        source = strip_comments(sources.get(rel, ""))
        for event in events:
            if 'AcceptanceLog.event("' + event + '"' not in source:
                problems.append(rel + " 缺少 AcceptanceLog.event(\"" + event + "\")")
    return problems


def acceptance_tag_problems(sources: dict[str, str]) -> list[str]:
    """tag 的两种写法都只能在 AcceptanceLog：字面量与 `AcceptanceLog.TAG`。"""
    contents = _all_kotlin_sources(sources)
    problems: list[str] = []
    owners = [rel for rel, text in sorted(contents.items()) if '"SWUN_ACCEPT"' in text]
    if owners != [LOG]:
        problems.append("SWUN_ACCEPT 标签只应出现在 " + LOG + "，实际：" + str(owners))
    tag_users = [
        rel
        for rel, text in sorted(contents.items())
        if "AcceptanceLog.TAG" in text and rel != LOG
    ]
    if tag_users:
        problems.append("AcceptanceLog.TAG 只能出现在 " + LOG + "，实际：" + str(tag_users))
    return problems


def acceptance_debug_only_problems(sources: dict[str, str]) -> list[str]:
    """日志函数的第一行是 debug 守卫，消息以事件名开头。"""
    log = strip_comments(sources.get(LOG, ""))
    problems: list[str] = []
    for signature in ("fun event(", "fun warning("):
        body = _fun_body(log, signature)
        if not body:
            problems.append("找不到 AcceptanceLog." + signature)
        elif not re.match(r"\{\s*if\s*\(\s*!\s*BuildConfig\.DEBUG\s*\)\s*return", body):
            problems.append(
                "AcceptanceLog." + signature + " 没有 BuildConfig.DEBUG 守卫：release 也会输出验收日志"
            )
    if 'if (detail.isEmpty()) event else event + " " + detail' not in log:
        problems.append("验收日志的消息不是以事件名开头：脚本无法按前缀 grep")
    if "Log.i(TAG, messageOf(event, detail))" not in log:
        problems.append("验收日志没有统一走 Log.i(TAG, messageOf(...))")
    return problems


def notification_event_problems(sources: dict[str, str]) -> list[str]:
    """`notification_posted` 只在 debug 下、权限与渠道都可用时发（评审 P2-1 / P2-7）。"""
    notify = strip_comments(sources.get(NOTIFY, ""))
    block = _if_block_body(
        notify,
        "if (BuildConfig.DEBUG && NotificationHelper.isChannelDeliverable(",
    )
    problems: list[str] = []
    if "if (BuildConfig.DEBUG &&" not in notify:
        problems.append("notification_posted 没有在 BuildConfig.DEBUG 下短路：release 多付一次权限检查")
    if "NotificationHelper.isChannelDeliverable(" not in notify:
        problems.append("notification_posted 没有确认渠道可用（importance 可能为 NONE）")
    if not block:
        problems.append("找不到通知投递条件块：notification_posted 没有可锚定的节点")
    elif 'AcceptanceLog.event("notification_posted"' not in block:
        problems.append("notification_posted 不在权限与渠道检查内：会声称一条没出现的通知")
    return problems


# 调试包 applicationId 是 com.hehe.mingda.debug（正式包 com.hehe.mingda），
# 但 Activity 类名仍属于 Kotlin 包 edu.swun.aci.app。
# 组件名必须写成「applicationId + 完整类名」；`<包名>/.MainActivity` 会解析到不存在的类。
USAGE_COMPONENT = "com.hehe.mingda.debug/edu.swun.aci.app.MainActivity"
USAGE_WRONG_COMPONENTS = (
    "edu.swun.aci.app/.MainActivity",
    "com.hehe.mingda/edu.swun.aci.app.MainActivity",
    "com.hehe.mingda/.MainActivity",
)


def usage_component_problems(sources: dict[str, str]) -> list[str]:
    """用法注释里的组件名必须是真实组件 `com.hehe.mingda.debug/edu.swun.aci.app.MainActivity`。"""
    contents = _all_kotlin_sources(sources)
    problems: list[str] = []
    if USAGE_COMPONENT not in contents.get(COMMANDS, ""):
        problems.append("用法注释里的组件名必须是 " + USAGE_COMPONENT)
    wrong = [
        rel
        for rel, text in sorted(contents.items())
        if any(component in text for component in USAGE_WRONG_COMPONENTS)
    ]
    if wrong:
        problems.append(
            "仍有错误的组件名（Activity 类名不属于 applicationId）：" + str(wrong))
    return problems


# ---------------------------------------------------------------- 规则登记


RULES = [
    GuardRule(
        name="debug 指令入口在 BuildConfig.DEBUG 守卫内",
        check=command_entry_guard_problems,
        # 删除形态：把 applyDeepLink 里的 debug 守卫整段拿掉。
        bad_sample=lambda: _with(
            _sources(),
            MAIN,
            read(MAIN).replace(
                "        if (BuildConfig.DEBUG) {\n            if (handleDebugCommand(intent)) return\n        }",
                "        if (handleDebugCommand(intent)) return",
                1,
            ),
        ),
        expected="之外被调用",
    ),
    GuardRule(
        name="debug 指令处理函数自带守卫",
        check=command_handler_guard_problems,
        # 绕过形态：调用点的守卫文本保留，只删掉函数内部的那一道。
        bad_sample=lambda: _with(
            _sources(),
            MAIN,
            read(MAIN).replace("        if (!BuildConfig.DEBUG) return false\n", "", 1),
        ),
        expected="没有 BuildConfig.DEBUG 守卫",
    ),
    GuardRule(
        name="指令解析按 debugBuild 判定",
        check=parse_guard_problems,
        # 删除形态：解析函数不再看 debugBuild。
        bad_sample=lambda: _with(
            _sources(),
            COMMANDS,
            read(COMMANDS).replace("        if (!debugBuild) return null\n", "", 1),
        ),
        expected="debugBuild",
    ),
    GuardRule(
        name="解析守卫不能挪到处理之后",
        check=parse_guard_problems,
        # 绕过形态：守卫文本原样保留，只把它从首行挪到归一化之后。
        bad_sample=lambda: _with(
            _sources(),
            COMMANDS,
            read(COMMANDS)
            .replace("        if (!debugBuild) return null\n", "", 1)
            .replace(
                "        return when (action?.trim()?.lowercase()) {",
                "        val normalized = action?.trim()?.lowercase()\n"
                "        if (!debugBuild) return null\n"
                "        return when (normalized) {",
                1,
            ),
        ),
        expected="第一个语句",
    ),
    GuardRule(
        name="命令被拒时有拒绝事件",
        check=rejection_event_problems,
        # 绕过形态：解析仍然失败，但不再告诉脚本「被拒了」。
        bad_sample=lambda: _with(
            _sources(),
            MAIN,
            read(MAIN).replace(
                '            AcceptanceLog.event("command_rejected", "action=" + action + " reason=" + (reason ?: "none"))\n',
                "",
                1,
            ),
        ),
        expected="command_rejected",
    ),
    GuardRule(
        name="open_popup 复用既有打开路径",
        check=open_popup_path_problems,
        # 绕过形态：动作还在，只把分支改成空实现（`popup_opened` 可能由自动弹窗补上）。
        bad_sample=lambda: _with(
            _sources(),
            MAIN,
            read(MAIN).replace(OPEN_POPUP_BRANCH, "            DebugIntentCommand.OpenPopup -> Unit", 1),
        ),
        expected="pendingSignFailureOpen",
    ),
    GuardRule(
        name="debug extras 会被消费",
        check=consume_extras_problems,
        # 删除形态：只消费一个 extra，另一个会在重建时重放。
        bad_sample=lambda: _with(
            _sources(),
            MAIN,
            read(MAIN).replace(
                "        intent.removeExtra(DebugIntentCommands.EXTRA_ACTION)\n",
                "",
                1,
            ),
        ),
        expected="EXTRA_ACTION",
    ),
    GuardRule(
        name="injected 事件在成功分支内",
        check=injected_event_node_problems,
        # 绕过形态：事件文本保留，只把它从 if (visible) 块内挪到写盘之前。
        bad_sample=lambda: _with(
            _sources(),
            INJECT,
            read(INJECT).replace(
                "        return if (visible) {\n"
                '            AcceptanceLog.event("injected", "activityId=" + failure.activityId + " reason=" + reason.wire)\n',
                '        AcceptanceLog.event("injected", "activityId=" + failure.activityId + " reason=" + reason.wire)\n'
                "        return if (visible) {\n",
                1,
            ),
        ),
        expected="if (visible)",
    ),
    GuardRule(
        name="popup_opened 带可断言的来源",
        check=popup_source_problems,
        # 绕过形态：事件还在，只删掉 trigger 字段，回到「谁打开的都一样」。
        bad_sample=lambda: _with(
            _sources(),
            APP_ROOT,
            read(APP_ROOT).replace(', "trigger=" + source.wire', "", 1),
        ),
        expected="trigger",
    ),
    GuardRule(
        name="open_popup 的来源标成 DEBUG",
        check=popup_source_problems,
        # 绕过形态：来源字段还在，值换成了 AUTO，脚本会把指令当自动弹窗。
        bad_sample=lambda: _with(
            _sources(),
            MAIN,
            read(MAIN).replace("SignFailurePopupSource.DEBUG", "SignFailurePopupSource.AUTO", 1),
        ),
        expected="DEBUG",
    ),
    GuardRule(
        name="八类验收事件都有日志",
        check=acceptance_event_problems,
        bad_sample=lambda: _with(
            _sources(),
            INJECT,
            read(INJECT).replace('AcceptanceLog.event("cleared"', 'Log.i("x", "cleared"', 1),
        ),
        expected="cleared",
    ),
    GuardRule(
        name="验收事件写在对应接缝",
        check=acceptance_site_problems,
        # 绕过形态：事件名还在，但不再由首页红卡发出。
        bad_sample=lambda: _with(
            _sources(),
            HOME,
            read(HOME).replace('AcceptanceLog.event("card_visible"', 'Log.i("x", "card_visible"', 1),
        ),
        expected="card_visible",
    ),
    GuardRule(
        name="SWUN_ACCEPT 只有一处入口",
        check=acceptance_tag_problems,
        # 绕过形态：在别处再写一个同名字面量，绕开统一 debug 开关。
        bad_sample=lambda: _with(
            _sources(),
            MAIN,
            read(MAIN).replace(
                "    private fun launchDebugCommand(block: suspend () -> Unit) {",
                '    private fun sneakyLog() = android.util.Log.i("SWUN_ACCEPT", "x")\n'
                "    private fun launchDebugCommand(block: suspend () -> Unit) {",
                1,
            ),
        ),
        expected="SWUN_ACCEPT",
    ),
    GuardRule(
        name="AcceptanceLog.TAG 引用只在统一入口",
        check=acceptance_tag_problems,
        # 绕过形态：字面量守住了，但调用方直接引用 TAG 再写一条。
        bad_sample=lambda: _with(
            _sources(),
            MAIN,
            read(MAIN).replace(
                "    private fun launchDebugCommand(block: suspend () -> Unit) {",
                '    private fun sneakyTag() = android.util.Log.i(AcceptanceLog.TAG, "x")\n'
                "    private fun launchDebugCommand(block: suspend () -> Unit) {",
                1,
            ),
        ),
        expected="AcceptanceLog.TAG",
    ),
    GuardRule(
        name="验收日志只在 debug 输出",
        check=acceptance_debug_only_problems,
        bad_sample=lambda: _with(
            _sources(),
            LOG,
            read(LOG).replace("        if (!BuildConfig.DEBUG) return\n", "", 1),
        ),
        expected="BuildConfig.DEBUG",
    ),
    GuardRule(
        name="验收日志以事件名开头",
        check=acceptance_debug_only_problems,
        bad_sample=lambda: _with(
            _sources(),
            LOG,
            read(LOG).replace('event + " " + detail', 'detail + " " + event', 1),
        ),
        expected="事件名",
    ),
    GuardRule(
        name="通知事件在 debug 下短路",
        check=notification_event_problems,
        # 绕过形态：条件还在，但去掉了 BuildConfig.DEBUG，release 又付一次权限检查。
        bad_sample=lambda: _with(
            _sources(),
            NOTIFY,
            read(NOTIFY).replace(
                "if (BuildConfig.DEBUG && NotificationHelper.isChannelDeliverable(context, command.channelId))",
                "if (NotificationHelper.hasPostNotificationPermission(context))",
                1,
            ),
        ),
        expected="BuildConfig.DEBUG",
    ),
    GuardRule(
        name="通知事件确认渠道可用",
        check=notification_event_problems,
        # 绕过形态：debug 短路还在，但只看应用总开关，渠道被关掉仍报「已投递」。
        bad_sample=lambda: _with(
            _sources(),
            NOTIFY,
            read(NOTIFY).replace(
                "NotificationHelper.isChannelDeliverable(context, command.channelId)",
                "NotificationHelper.hasPostNotificationPermission(context)",
                1,
            ),
        ),
        expected="渠道",
    ),
    GuardRule(
        name="用法注释的组件名正确",
        check=usage_component_problems,
        # 绕过形态：注释写回错误组件名，照抄 adb 命令会失败。
        bad_sample=lambda: _with(
            _sources(),
            COMMANDS,
            read(COMMANDS).replace(USAGE_COMPONENT, "com.hehe.mingda.debug/.MainActivity", 1),
        ),
        expected=USAGE_COMPONENT,
    ),
]


def test_debug指令与验收日志契约都成立() -> None:
    problems = run_rules(RULES, _sources())
    assert problems == [], "\n".join(problems)


def test_每条debug指令契约都有会红的坏样本() -> None:
    assert_all_rules_red(RULES)


def test_扫描文件都存在() -> None:
    for rel in FILES:
        assert (ANDROID / rel).is_file(), rel + " 不在扫描集合里"
