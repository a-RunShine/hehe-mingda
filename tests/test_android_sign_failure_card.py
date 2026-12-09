# -*- coding: utf-8 -*-
"""签到失败卡与列表的源码契约（#222 / #223）。

为什么需要源码侧守门
    记录、投影、首页红卡与浮动卡片各自都能在单测里全绿，但接线可以整体错位：
    大卡看原始失败列表而不看阻塞结论、界面自己写死原因文案、卡片主按钮另开一条
    签到提交路径、失败事实被塞进右上角警告槽、课表行没有入口、列表没有按上课
    时间排序。这些都不会让编译或投影单测变红。

守的几条
    1. `ActivitySignExecutor` 六类原因都走同一个记录接缝，位置失败仍要求 `isOutOfScope`；
    2. 投影的 `highlighted` 必须是「有未解决失败且未阻塞」，并过滤 `OPEN` 与过期；
    3. 投影的列表按上课时间排序（`courseStartMinutes`），不是按到期时间；
    4. 首页大卡只消费投影结论（`signFailure.highlighted` / `headline` / `showHandle`），
       不直接看原始失败列表；
    5. 原因文案与主按钮只存在于投影里，界面层不写死；
    6. 首页与课表行都接同一个失败浮窗入口，课表行有「没签上」；
    7. 卡片主按钮复用现有教务首页入口，不新增签到提交路径；失败不进入右上角警告槽。

每条判据都登记成 `GuardRule`（`tests/guard_cases.py`）并带一个注入坏样本；
`assert_all_rules_red` 遍历规则表，漏了坏样本会直接变红。
"""
from __future__ import annotations

import re
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules

# 剥注释只有一份实现（按 Kotlin 词法，保行号）。
from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
UI = REPO / "android" / "app" / "src" / "main" / "kotlin" / "edu" / "swun" / "aci" / "app"
CORE = REPO / "android" / "core-signer" / "src" / "main" / "kotlin" / "edu" / "swun" / "aci" / "signer"

EXECUTOR = "core-signer/ActivitySignExecutor.kt"
PROJECTOR = "ui/app/SignFailureProjector.kt"
HOME = "ui/app/HomeScreen.kt"
ADAPTER = "ui/app/HomeDutyFactsAdapter.kt"
CARD = "ui/app/SignFailureCard.kt"
APPROOT = "ui/app/AppRoot.kt"
MAIN = "MainActivity.kt"
SCHEDULE = "ui/app/ScheduleScreen.kt"
POPUP = "ui/app/SignFailurePopup.kt"
WARNING = "ui/app/HomeWarningProjector.kt"


def _path(rel: str) -> Path:
    return (UI / rel) if not rel.startswith("core-signer/") else (CORE / rel[len("core-signer/") :])


def read(rel: str) -> str:
    path = _path(rel)
    assert path.is_file(), "找不到 " + rel
    return path.read_text(encoding="utf-8")


def _sources() -> dict[str, str]:
    return {
        rel: read(rel)
        for rel in (EXECUTOR, PROJECTOR, HOME, ADAPTER, CARD, APPROOT, MAIN, SCHEDULE, POPUP, WARNING)
    }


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


def _paren_body(source: str, signature: str) -> str:
    """括号配对的调用参数；用于检查 `HomeWarningFacts(...)` 里有没有混入失败。"""
    idx = source.find(signature)
    if idx < 0:
        return ""
    start = source.find("(", idx)
    if start < 0:
        return ""
    depth = 0
    for i in range(start, len(source)):
        if source[i] == "(":
            depth += 1
        elif source[i] == ")":
            depth -= 1
            if depth == 0:
                return source[start : i + 1]
    return ""


# ---------------------------------------------------------------- 判据


SIX_REASONS = (
    "ACTIVITY_EXPIRED",
    "OUT_OF_SCOPE",
    "UNCONFIGURED_ROOM",
    "UNKNOWN_SERVER_REASON",
    "UNKNOWN_STATUS",
    "UNSUPPORTED_SIGN_TYPE",
)


def executor_record_problems(sources: dict[str, str]) -> list[str]:
    """六类原因都走同一个记录接缝；位置失败仍只在 `isOutOfScope` 时成立。"""
    src = strip_comments(sources.get(EXECUTOR, ""))
    problems: list[str] = []
    if "allowSignProbe.isOutOfScope" not in src:
        problems.append("ActivitySignExecutor 没有用 isOutOfScope 分类提交失败：其它拒绝原因也会写成位置失败")
    reasons = sorted(set(re.findall(r"SignFailureReason\.(\w+)", src)))
    if reasons != sorted(SIX_REASONS):
        problems.append(
            "ActivitySignExecutor 没有记录完整的六类原因：" + (",".join(reasons) or "（没有）")
        )
    if "recordSignFailure(" not in src:
        problems.append("ActivitySignExecutor 没有写失败事实")
    if "recordFailure(" not in src:
        problems.append("六类原因没有走同一个记录接缝")
    if "Result.Skipped" not in src:
        problems.append("记录失败后没有保持原来的 Skipped 返回：记录动作改变了控制流")
    return problems


def projector_gate_problems(sources: dict[str, str]) -> list[str]:
    """投影只在「OPEN 且未过期且未阻塞」时给失败层，列表按上课时间排序。"""
    src = strip_comments(sources.get(PROJECTOR, ""))
    problems: list[str] = []
    if "dutyBlocked" not in src:
        problems.append("投影没有接收值守阻塞标志")
    if not re.search(r"shown\s*=\s*rows\.isNotEmpty\(\)\s*&&\s*!\s*facts\.dutyBlocked", src):
        problems.append("投影的可见结论没有排除阻塞：阻塞时大卡仍会因失败变红")
    if not re.search(r"highlighted\s*=\s*shown", src):
        problems.append("大卡的 highlighted 不是由同一份可见结论决定")
    if "isOpenAt" not in src:
        problems.append("投影没有按 OPEN 且未过期过滤")
    if "MANUAL_TEST" not in src:
        problems.append("投影没有排除手动测试")
    if "courseStartMinutes" not in src:
        problems.append("列表没有按上课时间起始时刻排序：与「最急一条」混成了一个排序")
    return problems


def hero_card_problems(sources: dict[str, str]) -> list[str]:
    """首页课堂半卡只消费投影，不直接看原始失败列表。"""
    home = strip_comments(sources.get(HOME, ""))
    adapter = strip_comments(sources.get(ADAPTER, ""))
    problems: list[str] = []
    if "HomeDutyFactsAdapter.of(state, signFailure.home)" not in home:
        problems.append("首页没有把签到失败投影结果传进双值守适配器")
    if "AppColors.BadBg" not in home:
        problems.append("课堂半卡没有用浅沉红底色")
    if "signFailure.visible" not in adapter:
        problems.append("课堂半卡没有消费投影的 visible：红态可能与阻塞结论脱钩")
    if "signFailure.mostUrgent" not in adapter:
        problems.append("课堂半卡没有用投影给出的最急一条")
    if re.search(r"state\.signFailures\b", adapter):
        problems.append("课堂半卡直接读原始失败列表：绕过投影的过期与阻塞过滤")
    return problems


FORBIDDEN_UI_COPY = (
    "位置不在范围",
    "地点没绑定",
    "签到方式不支持",
    "无法确认状态",
    "活动已过期",
    "教务没说原因",
    "教务认为提交的位置不在签到范围内",
    "这间教室还没绑定位置",
    "老师发起的签到方式你还没允许",
    "没法确认这次签上没",
    "这次签到已经结束了",
    "教务没说明原因",
    "赶紧去教室签到吧！",
    "节课没签上",
)


def ui_copy_problems(sources: dict[str, str]) -> list[str]:
    """原因文案与主按钮文案只能来自投影，界面层不写死。"""
    problems: list[str] = []
    for rel in (HOME, CARD, APPROOT, MAIN, SCHEDULE, POPUP):
        src = strip_comments(sources.get(rel, ""))
        for text in FORBIDDEN_UI_COPY:
            if text in src:
                problems.append(rel + " 写死了投影文案「" + text + "」")
    return problems


def wiring_problems(sources: dict[str, str]) -> list[str]:
    """事实读取、展示标记、失败浮窗入口与动作分发都要接上。"""
    main = strip_comments(sources.get(MAIN, ""))
    root = strip_comments(sources.get(APPROOT, ""))
    home = strip_comments(sources.get(HOME, ""))
    home_call = _paren_body(root, "HomeScreen(")
    schedule_call = _paren_body(root, "ScheduleScreen(")
    problems: list[str] = []
    # #225 起前台读取走 `loadSignFailuresExpiringOverdue`（读取 + 到期收口），
    # 但两种入口都算「真的读了失败事实」。
    if "loadSignFailures(" not in main and "loadSignFailuresExpiringOverdue(" not in main:
        problems.append("MainActivity 没有读取签到失败事实")
    if "markSignFailurePrompted(" not in main:
        problems.append("MainActivity 没有在卡片展示后标记 prompted")
    if "signFailures = signFailuresState" not in main:
        problems.append("失败事实没有放进 HomeState")
    if "onOpenSignFailures = showSignFailures" not in home_call:
        problems.append("AppRoot 首页调用没有接失败浮窗入口")
    if "failureRows = signFailure.list.rows" not in schedule_call:
        problems.append("课表页没有拿到失败行：课表行不会出现「没签上」")
    if "onOpenSignFailures = showSignFailures" not in schedule_call:
        problems.append("课表页没有接同一个失败浮窗入口")
    if "onSignFailurePrompted(" not in root:
        problems.append("AppRoot 没有在卡片实际展示时上报 prompted")
    if "actions.onOpenJwc()" not in root:
        problems.append("AppRoot 主按钮没有打开现有教务首页")
    if "signFailureRequest(" not in root:
        problems.append("AppRoot 没有用投影组装失败浮窗")
    if "SignFailureListPolicy.transition(" not in root:
        problems.append("列表没有按事实变化收口：全部解决时不会关窗")
    if "signFailure.list.resolvedMessage" not in root:
        problems.append("列表收口后没有显示「已补签成功」")
    if "updateSameObject(" not in root:
        problems.append("列表打开期间没有就地更新内容")
    if "onOpenSignFailures(PopupTrigger())" not in home:
        problems.append("首页没有把可见触发点交给失败浮窗")
    return problems


def schedule_entry_problems(sources: dict[str, str]) -> list[str]:
    """课表失败行必须有「没签上」入口，且从该行位置长出同一个浮窗。"""
    src = strip_comments(sources.get(SCHEDULE, ""))
    problems: list[str] = []
    if "没签上" not in src:
        problems.append("课表行没有「没签上」入口")
    if "onOpenSignFailures" not in src:
        problems.append("课表行没有接失败浮窗入口")
    if "PopupTrigger(" not in src or "boundsInWindow" not in src:
        problems.append("课表入口没有可见触发点，神奇动画会退化成淡入")
    if "failureRows" not in src:
        problems.append("课表没有按失败事实决定哪一行挂入口")
    return problems


def no_new_sign_path_problems(sources: dict[str, str]) -> list[str]:
    """界面层不得新增签到提交路径。"""
    problems: list[str] = []
    for rel in (HOME, CARD, APPROOT, SCHEDULE, POPUP):
        src = strip_comments(sources.get(rel, ""))
        for marker in ("SignRequestBuilder", "SignerEndpoints.SIGN", "signin/sign"):
            if marker in src:
                problems.append(rel + " 新增了签到提交路径：" + marker)
    return problems


def home_warning_close_first_problems(sources: dict[str, str]) -> list[str]:
    """待处理清单里点「去处理」必须先关清单再分发，否则新弹窗会被队列挡住。"""
    src = strip_comments(sources.get(HOME, ""))
    body = _fun_body(src, "internal fun HomeWarningSheet(")
    if not body:
        return ["找不到 HomeWarningSheet：待处理清单没有落点"]
    problems: list[str] = []
    if not re.search(r"onDismiss\(\)\s*\n\s*onEntry\(entry\)", body):
        problems.append(
            "HomeWarningRow 的点击没有先 onDismiss() 再 onEntry(entry)："
            "登录页这类新弹窗会排在清单后面，界面看起来没反应"
        )
    return problems


def warning_slot_problems(sources: dict[str, str]) -> list[str]:
    """签到失败不进入右上角警告槽（两处互不覆盖）。"""
    projector = strip_comments(sources.get(WARNING, ""))
    facts = _paren_body(strip_comments(sources.get(HOME, "")), "HomeWarningFacts(")
    problems: list[str] = []
    if "SignFailure" in projector:
        problems.append("右上角警告槽接入了签到失败：两套提醒会互相覆盖")
    if "signFailures" in facts:
        problems.append("HomeWarningFacts 混入了签到失败：失败卡与警告槽没有分开")
    return problems


# ---------------------------------------------------------------- 规则登记


def _with(sources: dict[str, str], rel: str, text: str) -> dict[str, str]:
    return {**sources, rel: text}


RULES = [
    GuardRule(
        name="执行器记录六类原因",
        check=executor_record_problems,
        bad_sample=lambda: _with(
            _sources(),
            EXECUTOR,
            "val probe = allowSignProbe.isOutOfScope\n",
        ),
        expected="六类",
    ),
    GuardRule(
        name="执行器按 isOutOfScope 分类位置失败",
        check=executor_record_problems,
        # 绕过形态：保留六类原因与记录调用，只把位置失败的分类条件删掉。
        bad_sample=lambda: _with(
            _sources(),
            EXECUTOR,
            re.sub(
                r"allowSignProbe\.isOutOfScope",
                "true",
                read(EXECUTOR),
            ),
        ),
        expected="isOutOfScope",
    ),
    GuardRule(
        name="投影排除阻塞与过期",
        check=projector_gate_problems,
        bad_sample=lambda: {
            PROJECTOR: "val shown = hasUnresolved\nval highlighted = shown\n",
        },
        expected="阻塞",
    ),
    GuardRule(
        name="投影列表按上课时间排序",
        check=projector_gate_problems,
        bad_sample=lambda: _with(
            _sources(),
            PROJECTOR,
            read(PROJECTOR).replace("courseStartMinutes", "expiresAtEpochMillis"),
        ),
        expected="上课时间",
    ),
    GuardRule(
        name="首页大卡消费投影",
        check=hero_card_problems,
        bad_sample=lambda: _with(
            _sources(),
            ADAPTER,
            read(ADAPTER).replace("signFailure.visible", "true", 1),
        ),
        expected="visible",
    ),
    GuardRule(
        name="界面不写死原因文案",
        check=ui_copy_problems,
        bad_sample=lambda: _with(_sources(), CARD, 'Text("位置不在范围")\n'),
        expected="位置不在范围",
    ),
    GuardRule(
        name="失败事实与提示标记接线",
        check=wiring_problems,
        bad_sample=lambda: _with(
            _sources(),
            APPROOT,
            read(APPROOT).replace("actions.onOpenJwc()", "", 1),
        ),
        expected="教务首页",
    ),
    GuardRule(
        name="课表失败行有没签上入口",
        check=schedule_entry_problems,
        bad_sample=lambda: _with(
            _sources(),
            SCHEDULE,
            read(SCHEDULE).replace("没签上", "已处理"),
        ),
        expected="没签上",
    ),
    GuardRule(
        name="界面不新增签到提交路径",
        check=no_new_sign_path_problems,
        bad_sample=lambda: _with(
            _sources(),
            HOME,
            read(HOME) + '\nprivate val leaked = SignRequestBuilder\n',
        ),
        expected="签到提交路径",
    ),
    GuardRule(
        name="失败事实不进入右上角警告槽",
        check=warning_slot_problems,
        bad_sample=lambda: _with(
            _sources(),
            WARNING,
            read(WARNING) + "\nprivate val leaked: SignFailure? = null\n",
        ),
        expected="警告槽",
    ),
    GuardRule(
        name="待处理清单先关后开",
        check=home_warning_close_first_problems,
        bad_sample=lambda: _with(
            _sources(),
            HOME,
            read(HOME).replace(
                "                        onDismiss()\n                        onEntry(entry)",
                "                        onEntry(entry)",
                1,
            ),
        ),
        expected="先 onDismiss",
    ),
]


def test_签到失败卡片接线与投影守门都成立():
    problems = run_rules(RULES, _sources())
    assert problems == [], "\n".join(problems)


def test_每条签到失败守门都有会红的坏样本():
    assert_all_rules_red(RULES)
