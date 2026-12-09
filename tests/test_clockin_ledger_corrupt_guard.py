# -*- coding: utf-8 -*-
"""晚打卡账本损坏守门（#355 / CODING_STANDARDS 第 3 条）。

为什么需要它
    账本键存在但 JSON 损坏时把它当成「今天还没写过账本」，会让同一天重新走一遍
    `Attempting -> trigger`，直接违反「同一自然日最多提交一次」。这条只能靠源码守门：
    `ClockInPreferencesStore` 是 Android 实现，纯 JVM 单测碰不到 SharedPreferences。

    行为侧另有 `LateCheckInDutyTest.账本损坏不重提`：往 store 注入
    `ClockInLedgerCorrupt`，断言 `run` 先核验、不提交、返回人工处理。删掉
    `DefaultLateCheckInDuty` 里那段 catch，那条 Kotlin 测试会直接抛异常变红。

跑法：python -m pytest tests/test_clockin_ledger_corrupt_guard.py -q
"""
from __future__ import annotations

import re
from pathlib import Path

from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
STORE = (
    REPO / "android" / "app" / "src" / "main" / "kotlin" / "edu" / "swun" / "aci"
    / "app" / "clockin" / "ClockInPreferencesStore.kt"
)
DUTY = (
    REPO / "android" / "core-clockin" / "src" / "main" / "kotlin" / "edu" / "swun"
    / "aci" / "clockin" / "DefaultLateCheckInDuty.kt"
)


def _read(path: Path) -> str:
    assert path.is_file(), "找不到文件：%s" % path
    return path.read_text(encoding="utf-8")


def store_corrupt_problems(source: str) -> list[str]:
    """读账本必须区分「键不存在」与「存在但解析失败」。"""
    code = strip_comments(source)
    problems: list[str] = []
    if "ledgerPrefs.contains(key)" not in code:
        problems.append("loadLedger 没有用 contains 区分「键不存在」与「字段损坏」")
    if not re.search(r"throw\s+ClockInLedgerCorrupt\s*\(", code):
        problems.append("loadLedger 解析失败时没有抛 ClockInLedgerCorrupt，会被当成没有账本")
    if "runCatching { decodeEntry" in code:
        problems.append("loadLedger 仍在用 runCatching 吞掉解析失败")
    return problems


def duty_corrupt_problems(source: str) -> list[str]:
    """run 遇到损坏账本必须先核验、转人工，绝不继续提交。"""
    code = strip_comments(source)
    problems: list[str] = []
    if "catch (corrupt: ClockInLedgerCorrupt)" not in code:
        problems.append("run 没有捕获 ClockInLedgerCorrupt")
    if "handleCorruptLedger" not in code:
        problems.append("run 没有走「损坏后先核验」的专用分支")
    if "ClockInHumanReason.LEDGER_CORRUPT" not in code:
        problems.append("损坏账本没有映射成 LEDGER_CORRUPT（人工处理）")
    return problems


def test_账本损坏与没有账本必须分开():
    assert store_corrupt_problems(_read(STORE)) == []


def test_run遇到损坏账本先核验再转人工():
    assert duty_corrupt_problems(_read(DUTY)) == []


def test_守门能抓到账本损坏被当成没有账本():
    store = _read(STORE)
    drifted = store.replace("if (!ledgerPrefs.contains(key)) return null", "")
    assert drifted != store, "坏样本没有改到任何字符"
    problems = store_corrupt_problems(drifted)
    assert any("contains" in p or "损坏" in p for p in problems), problems


def test_守门能抓到解析失败被吞成null():
    store = _read(STORE)
    drifted = store.replace("throw ClockInLedgerCorrupt(", "return null // ")
    assert drifted != store, "坏样本没有改到任何字符"
    problems = store_corrupt_problems(drifted)
    assert any("ClockInLedgerCorrupt" in p for p in problems), problems


def test_守门能抓到删掉损坏分支后继续提交():
    duty = _read(DUTY)
    drifted = duty.replace("catch (corrupt: ClockInLedgerCorrupt)", "// 损坏分支被删掉")
    assert drifted != duty, "坏样本没有改到任何字符"
    problems = duty_corrupt_problems(drifted)
    assert any("ClockInLedgerCorrupt" in p for p in problems), problems
