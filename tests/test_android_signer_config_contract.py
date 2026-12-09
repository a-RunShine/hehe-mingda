# -*- coding: utf-8 -*-
"""课堂配置 schema 的回归守门（issue #350）。

本票只加会话地基与新模块，**不改课堂签到行为**。最容易被顺手改坏的两处：

    - `SignerConfig` 的字段或默认值（加晚打卡开关时最容易顺手加在这里）；
    - DataStore 配置信封的 `schemaVersion`（v8）。

所以把它们逐字钉住：字段名、类型、默认表达式三项任一变化都报红。红证明用
真实文件上的删除形态与改写形态各一条，按 `CODING_STANDARDS.md` 第 1 条自证会红。

跑法：python -m pytest tests/test_android_signer_config_contract.py -q
"""
from __future__ import annotations

import re
from pathlib import Path

from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
SIGNER_CONFIG = (
    REPO / "android/core-signer/src/main/kotlin/edu/swun/aci/signer/SignerConfig.kt"
)
DATA_STORE = (
    REPO / "android/app/src/main/kotlin/edu/swun/aci/app/data/DataStoreStateStore.kt"
)

# 独立于实现写下的期望值：字段名 → (类型, 默认表达式)。
# 改这里必须是一次有意识的 schema 变更，而不是顺手加字段。
EXPECTED_FIELDS: list[tuple[str, str, str]] = [
    ("rooms", "List<RoomRule>", "emptyList()"),
    ("fallback", "FallbackRule", "FallbackRule()"),
    ("acceptTypes", "Set<String>", 'setOf("GENERAL", "NUMBER", "SCAN")'),
    ("beforeMinutes", "Int", "CourseSchedulePlanner.DEFAULT_BEFORE_MINUTES"),
    ("afterMinutes", "Int", "CourseSchedulePlanner.DEFAULT_AFTER_MINUTES"),
    ("wakeLeadMinutes", "Int", "CourseSchedulePlanner.DEFAULT_WAKE_LEAD_MINUTES"),
    ("mergeGapMinutes", "Int", "CourseSchedulePlanner.DEFAULT_MERGE_GAP_MINUTES"),
    ("pollIntervalMillis", "Long", "8_000L"),
    ("pollJitterMillis", "Long", "3_000L"),
    ("morningSyncLocalTime", "String", '"07:30"'),
    ("silentWhenNoClass", "Boolean", "true"),
    ("onlyClass", "Boolean", "true"),
    ("notifyOnResult", "Boolean", "true"),
    ("autoReloginEnabled", "Boolean", "false"),
    ("maxSignRetries", "Int", "3"),
    ("allowFallback", "Boolean", "false"),
    ("dutyEnabled", "Boolean", "false"),
    ("confirmedRooms", "Set<String>", "emptySet()"),
    ("manualBindings", "List<LocationBinding>", "emptyList()"),
]

_FIELD_RE = re.compile(
    r"^\s*val\s+([A-Za-z_][A-Za-z0-9_]*)\s*:\s*(.+?)\s*=\s*(.+?)\s*,\s*$"
)


def constructor_fields(source: str) -> list[tuple[str, str, str]]:
    """从 `data class SignerConfig(` 的主构造器里取出 (名字, 类型, 默认表达式)。"""
    code = strip_comments(source)
    start = code.index("data class SignerConfig(")
    end = code.index("\n) {", start)
    block = code[start:end]
    fields: list[tuple[str, str, str]] = []
    for line in block.splitlines():
        match = _FIELD_RE.match(line)
        if match:
            fields.append((match.group(1), match.group(2).strip(), match.group(3).strip()))
    return fields


def config_drift(source: str) -> list[str]:
    """返回课堂配置与基线不一致的地方（空列表 = 逐字未变）。"""
    actual = constructor_fields(source)
    problems: list[str] = []
    if actual == EXPECTED_FIELDS:
        return problems
    actual_by_name = {name: (type_, default) for name, type_, default in actual}
    expected_names = [name for name, _, _ in EXPECTED_FIELDS]
    actual_names = [name for name, _, _ in actual]
    for missing in [name for name in expected_names if name not in actual_by_name]:
        problems.append("缺少课堂配置字段：%s" % missing)
    for extra in [name for name in actual_names if name not in expected_names]:
        problems.append("新增了课堂配置字段：%s（新功能请放自己的配置，不要动 v8）" % extra)
    for name, type_, default in EXPECTED_FIELDS:
        found = actual_by_name.get(name)
        if found is None:
            continue
        if found[0] != type_:
            problems.append("%s 的类型从 %r 变成 %r" % (name, type_, found[0]))
        if found[1] != default:
            problems.append("%s 的默认值从 %r 变成 %r" % (name, default, found[1]))
    if not problems:
        problems.append("字段顺序变了：%r" % (actual_names,))
    return problems


def schema_drift(source: str) -> list[str]:
    """DataStore 配置信封必须仍是 v8。"""
    code = strip_comments(source)
    problems: list[str] = []
    match = re.search(r"const val CURRENT_SCHEMA_VERSION: Int = (\d+)", code)
    if match is None:
        problems.append("找不到 CURRENT_SCHEMA_VERSION 声明")
    elif match.group(1) != "8":
        problems.append("CURRENT_SCHEMA_VERSION 从 8 变成了 %s" % match.group(1))
    return problems


def test_课堂配置字段与默认值逐字未变():
    problems = config_drift(SIGNER_CONFIG.read_text(encoding="utf-8"))
    assert problems == [], "\n".join(problems)


def test_配置信封仍是v8():
    problems = schema_drift(DATA_STORE.read_text(encoding="utf-8"))
    assert problems == [], "\n".join(problems)


def test_字段解析不是空列表():
    """防「解析器返回空列表 -> 逐字比对永远通过」。"""
    fields = constructor_fields(SIGNER_CONFIG.read_text(encoding="utf-8"))
    assert len(fields) == len(EXPECTED_FIELDS), fields
    assert fields[0][0] == "rooms", fields


# ---------------------------------------------------------------------------
# 红证明：真实文件上的删除形态与改写形态
# ---------------------------------------------------------------------------

def test_红证明_删掉dutyEnabled字段会报红():
    source = SIGNER_CONFIG.read_text(encoding="utf-8")
    broken = re.sub(r"^\s*val dutyEnabled: Boolean = false,\s*$\n", "", source, count=1, flags=re.M)
    assert broken != source, "坏样本没有删掉任何字符，红证明本身失效"
    problems = config_drift(broken)
    assert any("dutyEnabled" in problem for problem in problems), problems


def test_红证明_改写轮询间隔默认值会报红():
    source = SIGNER_CONFIG.read_text(encoding="utf-8")
    broken = source.replace("val pollIntervalMillis: Long = 8_000L", "val pollIntervalMillis: Long = 9_000L", 1)
    assert broken != source, "坏样本没有改到任何字符，红证明本身失效"
    problems = config_drift(broken)
    assert any("pollIntervalMillis" in problem for problem in problems), problems


def test_红证明_schema升到v9会报红():
    source = DATA_STORE.read_text(encoding="utf-8")
    broken = source.replace("const val CURRENT_SCHEMA_VERSION: Int = 8", "const val CURRENT_SCHEMA_VERSION: Int = 9", 1)
    assert broken != source, "坏样本没有改到任何字符，红证明本身失效"
    problems = schema_drift(broken)
    assert any("9" in problem for problem in problems), problems
