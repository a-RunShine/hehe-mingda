# -*- coding: utf-8 -*-
"""首页与后台状态机实时同步源码守门。

为什么需要它
    晚打卡详情弹层、后台轮询服务与课堂签到写完本地账本 / 去重表后，如果首页只在
    `onResume` 刷新，关闭弹层回到首页或在前台停留时，状态机就会一直停在旧状态。
    这条守门把「写入必推通知、首页必订阅、详情不把轮询态冻在 remember 里」钉死。

跑法：python -m pytest tests/test_state_sync_contract.py -q
"""
from __future__ import annotations

from pathlib import Path

from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
APP_MAIN = REPO / "android" / "app" / "src" / "main" / "kotlin" / "edu" / "swun" / "aci" / "app"
CLOCKIN_STORE = APP_MAIN / "clockin" / "ClockInPreferencesStore.kt"
LATE_RUNTIME = APP_MAIN / "clockin" / "LateCheckInRuntime.kt"
LATE_ENTRY = APP_MAIN / "ui" / "clockin" / "LateCheckInEntry.kt"
MAIN_ACTIVITY = APP_MAIN / "MainActivity.kt"
PROBE_SERVICE = APP_MAIN / "probe" / "ProbeForegroundService.kt"
DATA_STORE = APP_MAIN / "data" / "DataStoreStateStore.kt"


def _read(path: Path) -> str:
    assert path.is_file(), "找不到文件：%s" % path
    return path.read_text(encoding="utf-8")


def clockin_store_notify_problems(source: str) -> list[str]:
    """晚打卡存储每次写盘都必须通知进程内订阅方。"""
    code = strip_comments(source)
    problems: list[str] = []
    if "class ClockInStateNotifier" not in code:
        problems.append("ClockInPreferencesStore 缺少 ClockInStateNotifier")
    if code.count("notifier.notifyChanged()") < 4:
        problems.append("saveConfig / savePoint / saveLedger / cacheWindow 必须全部调用 notifier.notifyChanged()")
    return problems


def main_activity_observe_problems(source: str) -> list[str]:
    """MainActivity 必须实时订阅晚打卡变更、前台服务模式和已签记录版本。"""
    code = strip_comments(source)
    problems: list[str] = []
    if "ClockInStateNotifier.shared.revision.collectAsState()" not in code:
        problems.append("MainActivity 未订阅 ClockInStateNotifier.shared.revision，弹层或后台打卡后首页不会刷新")
    if "ProbeForegroundService.activeServiceModeFlow.collectAsState()" not in code:
        problems.append("MainActivity 未订阅 ProbeForegroundService.activeServiceModeFlow，轮询启停后首页不会刷新")
    if "signedRevisionLive.collectAsState()" not in code:
        problems.append("MainActivity 未订阅 signedRevisionLive，后台签上课程后首页不会刷新")
    return problems


def late_entry_sync_problems(source: str) -> list[str]:
    """晚打卡详情弹层必须订阅轮询流，并通过 LateCheckInRuntime 统一规划与开关。"""
    code = strip_comments(source)
    problems: list[str] = []
    if "activeServiceModeFlow.collectAsState()" not in code:
        problems.append("LateCheckInEntry 未订阅 activeServiceModeFlow，轮询态会被冻结")
    if "LateCheckInRuntime.planAndCache(" not in code:
        problems.append("LateCheckInEntry.reload 未走 LateCheckInRuntime.planAndCache，容易漏缓存时段")
    if "LateCheckInRuntime.setAutoDutyEnabled(" not in code:
        problems.append("LateCheckInEntry 未走 LateCheckInRuntime.setAutoDutyEnabled，开关逻辑会与首页漂移")
    return problems


def late_runtime_consolidation_problems(source: str) -> list[str]:
    """LateCheckInRuntime 必须统一承接开关停服务、规划写缓存与首页事实读取。"""
    code = strip_comments(source)
    problems: list[str] = []
    if "stopLateClockIn(" not in code:
        problems.append("LateCheckInRuntime.setAutoDutyEnabled 关闭开关时未停止晚打卡前台服务")
    if "store.cacheWindow(" not in code:
        problems.append("LateCheckInRuntime.planAndCache 未写入当天时段缓存")
    if "suspend fun loadHomeFacts(" not in code:
        problems.append("LateCheckInRuntime 缺少 loadHomeFacts 统一入口")
    return problems


def test_晚打卡存储写盘必推通知():
    assert clockin_store_notify_problems(_read(CLOCKIN_STORE)) == []


def test_首页实时订阅晚打卡与课堂签到变更():
    assert main_activity_observe_problems(_read(MAIN_ACTIVITY)) == []


def test_晚打卡详情页实时同步与统一入口():
    assert late_entry_sync_problems(_read(LATE_ENTRY)) == []


def test_晚打卡运行时统一收口开关与缓存():
    assert late_runtime_consolidation_problems(_read(LATE_RUNTIME)) == []
    main_code = strip_comments(_read(MAIN_ACTIVITY))
    assert "LateCheckInRuntime.setAutoDutyEnabled(" in main_code
    assert "LateCheckInRuntime.loadHomeFacts(" in main_code


def test_前台服务暴露响应式模式流():
    code = strip_comments(_read(PROBE_SERVICE))
    assert "val activeServiceModeFlow: StateFlow<String?>" in code


def test_已签写入递增实时版本():
    code = strip_comments(_read(DATA_STORE))
    assert "runtimeNotifier.notifySigned()" in code


def test_守门能抓到删掉首页晚打卡订阅():
    src = _read(MAIN_ACTIVITY)
    drifted = src.replace("ClockInStateNotifier.shared.revision.collectAsState()", "remember { 0L }")
    assert drifted != src
    problems = main_activity_observe_problems(drifted)
    assert any("ClockInStateNotifier" in p for p in problems), problems
