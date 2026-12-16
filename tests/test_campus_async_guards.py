# -*- coding: utf-8 -*-
"""校历 / 空闲教室 / 成绩页异步加载兜底与问题上报弹窗覆盖策略的源码契约。

这几处缺陷都藏在 Compose 副作用里，JVM 单测跑不到 Composable，
因此用源码守门钉住关键调用形态（每条都附反例会红）。
"""
from __future__ import annotations

import re
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
APP = REPO / "android" / "app" / "src" / "main" / "kotlin" / "edu" / "swun" / "aci" / "app"


def _read(rel: str) -> str:
    return (APP / rel).read_text(encoding="utf-8")


def _compact(text: str) -> str:
    return re.sub(r"\s+", "", text)


def calendar_screen_problems(text: str) -> list[str]:
    compact = _compact(text)
    problems: list[str] = []
    if "LaunchedEffect(state.month,state.selected,state.termId" not in compact:
        problems.append("CalendarScreen 的 LaunchedEffect key 必须包含 state.selected")
    if "catch(c:kotlinx.coroutines.CancellationException){throwc}" not in compact:
        problems.append("CalendarScreen 异步加载未重抛 CancellationException")
    return problems


def rooms_page_problems(text: str) -> list[str]:
    compact = _compact(text)
    problems: list[str] = []
    if "catch(c:kotlinx.coroutines.CancellationException){throwc}" not in compact:
        problems.append("EmptyRoomsPage 加载未重抛 CancellationException")
    if "}finally{verifying=false}" not in compact:
        problems.append("EmptyRoomsPage VERIFY 未在 finally 里重置 verifying")
    return problems


def scores_screen_problems(text: str) -> list[str]:
    compact = _compact(text)
    problems: list[str] = []
    if "remember(selectedTermId,loadAsync,reloadSignal)" not in compact:
        problems.append("ScoresScreen 的 asyncReadout remember key 缺少 selectedTermId")
    if "catch(c:kotlinx.coroutines.CancellationException){throwc}" not in compact:
        problems.append("ScoresScreen 异步加载未重抛 CancellationException")
    return problems


def issue_dialog_problems(text: str) -> list[str]:
    compact = _compact(text)
    problems: list[str] = []
    if "IssueReportEditPolicy.shouldRebuildPreview(userEdited,loadedFromPending)" not in compact:
        problems.append("IssueReportDialog 切换复选框未检查是否已编辑/载入")
    if "userEdited=true" not in compact:
        problems.append("IssueReportDialog 未跟踪用户手动编辑")
    if "loadedFromPending=true" not in compact:
        problems.append("IssueReportDialog 未跟踪离线报告载入")
    return problems


def test_calendar_screen_async_guards():
    assert calendar_screen_problems(_read("ui/campus/calendar/CalendarScreen.kt")) == []


def test_rooms_page_async_guards():
    assert rooms_page_problems(_read("ui/campus/rooms/EmptyRoomsPage.kt")) == []


def test_scores_screen_async_guards():
    assert scores_screen_problems(_read("ui/campus/scores/ScoresScreen.kt")) == []


def test_issue_report_dialog_preserves_edited_text():
    assert issue_dialog_problems(_read("ui/app/IssueReportDialog.kt")) == []


def test_guards_are_red_on_broken_samples():
    assert calendar_screen_problems("LaunchedEffect(state.month, state.termId) {}")
    assert rooms_page_problems("verifying = false")
    assert scores_screen_problems("remember(loadAsync, reloadSignal) {}")
    assert issue_dialog_problems("previewText = buildPreviewText(baseInput)")
