# -*- coding: utf-8 -*-
"""签到失败通知的源码契约（#224）。

为什么需要源码侧守门
    通知策略的单测能证明「给定事实输出什么命令」，但接线可以整体错位而单测全绿：
    执行器写完失败不刷新通知、窗口轮询不重读事实、深链没落到首页、界面层自己
    拼标题正文、或者「更新同一条」被写成按课堆叠。这些都不会让 Kotlin 单测变红。

守的几条
    1. 通知只数 `OPEN` 且未过期、非手动测试的失败，同一活动去重；
    2. 单条 / 多条标题与正文按规格，且只有一处文案来源；
    3. 前台静音、后台走高优渠道，更新同一条通知不再响；
    4. 全部解决 / 过期后取消，跨天重置计数；
    5. 一天一条固定 ID，不按课或按告警堆叠；
    6. 不新增通知渠道、不新增通知权限；
    7. 执行器 → 通知、前台重读 → 通知、窗口轮询 → 通知、通知深链 → 首页展开失败列表。

每条判据都登记成 `GuardRule` 并带一个注入坏样本；`assert_all_rules_red` 遍历规则表，
漏了坏样本会直接变红（CODING_STANDARDS.md 第 1 条）。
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
MANIFEST = REPO / "android" / "app" / "src" / "main" / "AndroidManifest.xml"

NOTIFY = "notify/SignFailureNotification.kt"
HELPER = "notify/NotificationHelper.kt"
CATALOG = "notify/NotificationCatalog.kt"
MAIN = "MainActivity.kt"
APPROOT = "ui/app/AppRoot.kt"
EXECUTOR = "core-signer/ActivitySignExecutor.kt"
WINDOW = "core-signer/WindowSession.kt"
SERVICE = "probe/ProbeForegroundService.kt"
PIONEER = "ui/PioneerUiLogic.kt"


def read(rel: str) -> str:
    if rel.startswith("core-signer/"):
        path = CORE / rel[len("core-signer/") :]
    else:
        path = UI / rel
    assert path.is_file(), "找不到 " + rel
    return path.read_text(encoding="utf-8")


def _sources() -> dict[str, str]:
    return {
        rel: read(rel)
        for rel in (NOTIFY, HELPER, CATALOG, MAIN, APPROOT, EXECUTOR, WINDOW, SERVICE, PIONEER)
    }


def _with(sources: dict[str, str], rel: str, text: str) -> dict[str, str]:
    return {**sources, rel: text}


# ---------------------------------------------------------------- 判据


def count_filter_problems(sources: dict[str, str]) -> list[str]:
    """只数 OPEN 且未过期、非手动测试的失败；同一活动一条。"""
    src = strip_comments(sources.get(NOTIFY, ""))
    problems: list[str] = []
    if "it.isOpenAt(facts.nowEpochMillis)" not in src:
        problems.append("通知没有过滤已过期的失败：跨天/过期计数会虚高")
    if "MANUAL_TEST" not in src:
        problems.append("手动测试没有排除：测试失败会进入真实通知")
    if "groupBy { it.activityId }" not in src:
        problems.append("同一签到活动没有去重：重复重试会算成多节课")
    return problems


def copy_problems(sources: dict[str, str]) -> list[str]:
    """单条 / 多条的标题与正文按 #220 第 9 节。"""
    src = strip_comments(sources.get(NOTIFY, ""))
    problems: list[str] = []
    if 'MULTI_BODY = "点开查看每节课的原因和补签入口"' not in src:
        problems.append("多条正文不是「点开查看每节课的原因和补签入口」")
    if '"今天 " + rows.size + " 节课没签上"' not in src:
        problems.append("多条标题不是「今天 N 节课没签上」")
    if 'parts.joinToString(" · ")' not in src:
        problems.append("单条正文没有按课程 · 时间 · 教室拼接")
    if "SignFailureNotificationCopy.titleFor" not in src:
        problems.append("单条标题没有走统一的原因文案")
    return problems


def foreground_alert_problems(sources: dict[str, str]) -> list[str]:
    """前台静音、后台高优渠道响；第一条响，更新不再响。"""
    src = strip_comments(sources.get(NOTIFY, ""))
    problems: list[str] = []
    if "val alert = !facts.isForeground && !alertedBefore" not in src:
        problems.append("前台静音/后台响的判定被改：前台会响或后台不响")
    if "NotificationHelper.CHANNEL_SIGN_RESULT_ALERT" not in src:
        problems.append("后台没有走高优告警渠道")
    if "NotificationHelper.CHANNEL_SIGN_RESULT" not in src:
        problems.append("前台/静音更新没有走只进通知栏的渠道")
    if "onlyAlertOnce = !command.alert" not in src:
        problems.append("更新同一条通知没有抑制重复响铃")
    return problems


def cancel_and_cross_day_problems(sources: dict[str, str]) -> list[str]:
    """全部解决取消；跨天重置计数，不带昨天的 N。"""
    src = strip_comments(sources.get(NOTIFY, ""))
    problems: list[str] = []
    if "SignFailureNotifyAction.CANCEL" not in src:
        problems.append("全部解决/过期后没有取消通知")
    if "val sameDay = state.posted && state.day == day" not in src:
        problems.append("没有按自然日判断同一天：跨天会沿用昨天的计数")
    if "next = SignFailureNotifyState(day = day)" not in src:
        problems.append("取消后没有清空计数与已响状态")
    return problems


def stable_id_problems(sources: dict[str, str]) -> list[str]:
    """一天一条固定 ID，不按课或按 AlertKind 堆叠。"""
    src = strip_comments(sources.get(NOTIFY, ""))
    helper = strip_comments(sources.get(HELPER, ""))
    problems: list[str] = []
    if "NOTIFICATION_ID_SIGN_FAILURE" not in helper:
        problems.append("没有登记签到失败通知的固定 ID")
    if src.count("notificationId = NotificationHelper.NOTIFICATION_ID_SIGN_FAILURE") < 1:
        problems.append("通知命令没有使用固定 ID")
    for stacked in ("alertNotificationId", "notificationId(spec)", ".hashCode()"):
        if stacked in src:
            problems.append("通知 ID 按课/按告警堆叠了：" + stacked)
    return problems


def no_new_channel_or_permission_problems(sources: dict[str, str]) -> list[str]:
    """不新增通知渠道、不新增通知权限。"""
    catalog = strip_comments(sources.get(CATALOG, ""))
    manifest = ""
    if MANIFEST.is_file():
        manifest = MANIFEST.read_text(encoding="utf-8")
    problems: list[str] = []
    body = catalog.split("enum class NotifyChannel", 1)[-1].split("}", 1)[0]
    channels = re.findall(r"^    ([A-Z][A-Z_]+)\(", body, re.M)
    if len(channels) != 5:
        problems.append("通知渠道数量不是 5：" + ",".join(channels))
    if manifest.count("android.permission.POST_NOTIFICATIONS") != 1:
        problems.append("通知权限声明不是恰好一条：新增了权限")
    return problems


SIX_REASON_ALERT_KINDS = ("DEDUP_UNKNOWN", "UNSUPPORTED_SIGN_TYPE", "UNCONFIGURED_ROOM")
OTHER_ALERT_KINDS = ("DATA_DEFECT", "DETAIL_UNAVAILABLE")


def _return_skip_calls(src: str) -> list[str]:
    """抽出 `return skip(...)` / `return skipPermanent(...)` 的参数块，按调用逐个判断。

    不能用「整个文件里出现过 suppressAlert」当证据：那样给一条非六类告警也加上参数，
    守门仍然是绿的。
    """
    calls: list[str] = []
    for match in re.finditer(r"return skipPermanent\(|return skip\(", src):
        start = src.find("(", match.start())
        if start < 0:
            continue
        depth = 0
        for i in range(start, len(src)):
            if src[i] == "(":
                depth += 1
            elif src[i] == ")":
                depth -= 1
                if depth == 0:
                    calls.append(src[start : i + 1])
                    break
    return calls


def six_reason_suppression_problems(sources: dict[str, str]) -> list[str]:
    """六类失败写成事实后，不应再单独发一条旧高优告警。"""
    src = strip_comments(sources.get(EXECUTOR, ""))
    problems: list[str] = []
    seen: set[str] = set()
    for call in _return_skip_calls(src):
        match = re.search(r"kind\s*=\s*AlertKind\.(\w+)", call)
        if not match:
            continue
        kind = match.group(1)
        if kind not in SIX_REASON_ALERT_KINDS:
            continue
        seen.add(kind)
        if "suppressAlert = recorded" not in call:
            problems.append("六类失败 " + kind + " 仍会单独发旧告警：同一次失败会收到两条通知")
    missing = set(SIX_REASON_ALERT_KINDS) - seen
    if missing:
        problems.append("找不到六类告警的跳过路径：" + ",".join(sorted(missing)))
    if "if (!suppressAlert && gate.shouldAlert(activityId, eventKind))" not in src:
        problems.append("recordSkip 没有按 suppressAlert 抑制旧告警")
    return problems


def other_alerts_kept_problems(sources: dict[str, str]) -> list[str]:
    """不属六类的告警保持原样：数据缺陷、签到详情拉取失败仍要各发一条。"""
    src = strip_comments(sources.get(EXECUTOR, ""))
    calls = _return_skip_calls(src)
    problems: list[str] = []
    for kind in OTHER_ALERT_KINDS:
        found = False
        for call in calls:
            if "AlertKind." + kind not in call:
                continue
            found = True
            if "suppressAlert" in call:
                problems.append("非六类告警 " + kind + " 被误抑制：该发的告警没了")
        if not found:
            problems.append("找不到非六类告警 " + kind + " 的跳过路径")
    return problems


def suppress_only_when_recorded_problems(sources: dict[str, str]) -> list[str]:
    """只有真的写成失败事实才抑制旧告警；没写成（没有效期 / 写失败）仍要发。"""
    src = strip_comments(sources.get(EXECUTOR, ""))
    problems: list[str] = []
    if "?: return false" not in src:
        problems.append("recordFailure 没有在取不到有效期时返回「未写入」")
    if "if (!recorded) return false" not in src:
        problems.append("recordFailure 写失败后仍会告诉调用方已写入：旧告警会被误抑制")
    return problems


def wiring_problems(sources: dict[str, str]) -> list[str]:
    """失败 → 通知、前台重读 → 通知、窗口轮询 → 通知、深链 → 首页展开。"""
    ex = strip_comments(sources.get(EXECUTOR, ""))
    main = strip_comments(sources.get(MAIN, ""))
    root = strip_comments(sources.get(APPROOT, ""))
    helper = strip_comments(sources.get(HELPER, ""))
    window = strip_comments(sources.get(WINDOW, ""))
    service = strip_comments(sources.get(SERVICE, ""))
    pioneer = strip_comments(sources.get(PIONEER, ""))
    problems: list[str] = []
    if "updateSignFailureNotification(" not in ex:
        problems.append("执行器记录失败后没有刷新合并通知")
    if "SignFailureNotificationCenter.reconcile(" not in main:
        problems.append("前台重读失败事实后没有收敛通知")
    if "refreshSignFailureNotification()" not in window:
        problems.append("窗口轮询没有刷新失败通知")
    if "override suspend fun refreshSignFailureNotification" not in service:
        problems.append("服务没有实现窗口通知刷新")
    if "KIND_SIGN_FAILURES" not in helper or "REQUEST_CODE_SIGN_FAILURES" not in helper:
        problems.append("签到失败通知没有登记深链")
    if "NotifyScreen.SIGN_FAILURES" not in main:
        problems.append("深链没有落到首页")
    if "pendingSignFailureOpen = target.openSignFailures" not in main:
        problems.append("深链到达后没有记下「展开失败列表」的待办")
    if "PopupEntry.NOTIFICATION" not in root:
        problems.append("通知入口没有用通知型淡入（没有可见触发点）")
    if "signFailure.list.resolvedMessage" not in root:
        problems.append("点已解决的旧通知没有显示「已补签成功」")
    if "KIND_SIGN_FAILURES -> NotifyScreen.SIGN_FAILURES" not in pioneer:
        problems.append("深链 kind 没有映射到失败列表屏")
    return problems


# ---------------------------------------------------------------- 规则登记

RULES = [
    GuardRule(
        name="通知只数未过期未解决失败",
        check=count_filter_problems,
        bad_sample=lambda: _with(
            _sources(),
            NOTIFY,
            read(NOTIFY).replace("it.isOpenAt(facts.nowEpochMillis)", "true"),
        ),
        expected="过期",
    ),
    GuardRule(
        name="通知排除手动测试",
        check=count_filter_problems,
        bad_sample=lambda: _with(
            _sources(),
            NOTIFY,
            read(NOTIFY).replace("it.source != SignFailureSource.MANUAL_TEST", "true"),
        ),
        expected="手动测试",
    ),
    GuardRule(
        name="单条多条通知文案",
        check=copy_problems,
        bad_sample=lambda: _with(
            _sources(),
            NOTIFY,
            read(NOTIFY).replace(
                '"今天 " + rows.size + " 节课没签上"', '"签到失败"',
            ),
        ),
        expected="多条标题",
    ),
    GuardRule(
        name="前台静音后台响且不重复响",
        check=foreground_alert_problems,
        bad_sample=lambda: _with(
            _sources(),
            NOTIFY,
            read(NOTIFY).replace(
                "val alert = !facts.isForeground && !alertedBefore", "val alert = true",
            ),
        ),
        expected="前台静音",
    ),
    GuardRule(
        name="解决后取消且跨天重置",
        check=cancel_and_cross_day_problems,
        bad_sample=lambda: _with(
            _sources(),
            NOTIFY,
            read(NOTIFY).replace(
                "val sameDay = state.posted && state.day == day", "val sameDay = state.posted",
            ),
        ),
        expected="自然日",
    ),
    GuardRule(
        name="一天一条固定通知 ID",
        check=stable_id_problems,
        bad_sample=lambda: _with(
            _sources(),
            NOTIFY,
            read(NOTIFY) + "\nprivate val stackedId = NotificationHelper.alertNotificationId\n",
        ),
        expected="堆叠",
    ),
    GuardRule(
        name="不新增渠道与权限",
        check=no_new_channel_or_permission_problems,
        bad_sample=lambda: _with(
            _sources(),
            CATALOG,
            read(CATALOG).replace(
                "    RESIDENT(",
                '    EXTRA("extra", "x", "x", 1, false, false),\n    RESIDENT(',
                1,
            ),
        ),
        expected="渠道数量",
    ),
    GuardRule(
        name="六类失败抑制旧告警",
        check=six_reason_suppression_problems,
        bad_sample=lambda: _with(
            _sources(),
            EXECUTOR,
            re.sub(r"\n\s*suppressAlert = recorded,", "", read(EXECUTOR)),
        ),
        expected="两条通知",
    ),
    GuardRule(
        name="非六类告警保持原样",
        check=other_alerts_kept_problems,
        bad_sample=lambda: _with(
            _sources(),
            EXECUTOR,
            read(EXECUTOR).replace(
                "kind = AlertKind.DATA_DEFECT,",
                "kind = AlertKind.DATA_DEFECT, suppressAlert = true,",
                1,
            ),
        ),
        expected="DATA_DEFECT",
    ),
    GuardRule(
        name="只有真正写入才抑制旧告警",
        check=suppress_only_when_recorded_problems,
        bad_sample=lambda: _with(
            _sources(),
            EXECUTOR,
            read(EXECUTOR).replace("if (!recorded) return false", "if (false) return false", 1),
        ),
        expected="写失败",
    ),
    GuardRule(
        name="失败通知与深链接线",
        check=wiring_problems,
        bad_sample=lambda: _with(
            _sources(),
            EXECUTOR,
            read(EXECUTOR).replace("notifier.updateSignFailureNotification(visible, notifyNow)", ""),
        ),
        expected="执行器",
    ),
    GuardRule(
        name="深链展开失败列表",
        check=wiring_problems,
        bad_sample=lambda: _with(
            _sources(),
            APPROOT,
            read(APPROOT).replace("PopupEntry.NOTIFICATION", "PopupEntry.VISIBLE_TRIGGER"),
        ),
        expected="通知入口",
    ),
]


def problems(sources: dict[str, str]) -> list[str]:
    return run_rules(RULES, sources)


def test_sign_failure_notification_contract() -> None:
    found = problems(_sources())
    assert not found, "\n".join(found)


def test_every_notification_rule_is_red() -> None:
    assert_all_rules_red(RULES)
