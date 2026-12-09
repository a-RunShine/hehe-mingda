# -*- coding: utf-8 -*-
"""位置判定单一入口的源码契约（#208）。

为什么需要源码侧守门
    #203 把位置事实收成一个值 `RoomVerdict`。前几刀（#204–#207）已经把调用点改成读
    `verdict()`，但旧类型与旧入口一度作为适配层保留：`RoomDecision` 六种子类型、
    `RoomConfirmation`、`RoomLocationSource`、`decide()` / `allows()` /
    `confirmationsOf()` / `scanRoomConfirmations()` / `derivePendingRoom()` 以及公开的
    `resolveLocation()`。只要它们还在，后来者就能再写一条六分支，把「同一份判定怎么被
    消费」重新拆开。删掉之后必须有东西守着，否则下一次重构会悄悄长回来。

守的四条
    1. 旧公开符号在 `android/app` 与 `android/core-signer` 的**非测试主源码**里不再出现；
    2. `RoomVerdict` 是 `data class`（值语义，字段一次给全）；
    3. `LocationResolution` 只能是 `RoomRegistry` 内部的私有实现细节，别的文件不得引用；
    4. `RoomRegistry` 仍然暴露唯一的公开判定入口 `verdict(...)`。

注释与字符串的处理
    判据针对**代码**，不针对历史注释：`strip_comments` 按 Kotlin 词法剥掉 `//`、`/* */`
    与 KDoc，保留字符串与行号。否则「把旧入口注释掉」会被误判成还在。

红证明（CODING_STANDARDS 第 1 条）
    每条判据都登记成 `GuardRule`（`tests/guard_cases.py`）并带一个注入坏样本；
    `assert_all_rules_red` 遍历规则表，新增规则漏了坏样本会直接变红。
"""
from __future__ import annotations

import re
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules

# 剥注释只有一份实现（按 Kotlin 词法，保行号）：判据不能把「注释掉的旧入口」当成还在。
from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
APP_MAIN = REPO / "android" / "app" / "src" / "main" / "kotlin"
CORE_MAIN = REPO / "android" / "core-signer" / "src" / "main" / "kotlin"
MAIN_ROOTS = (APP_MAIN, CORE_MAIN)

ROOM_REGISTRY_REL = "android/core-signer/src/main/kotlin/edu/swun/aci/signer/RoomRegistry.kt"
BAD_SAMPLE_REL = "android/core-signer/src/main/kotlin/edu/swun/aci/signer/Consumer.kt"

# 旧公开符号：出现即说明还有第二条路能问同一个问题。
# `\b` 前后锚定，避免把 `RoomDecisionX` 之类误判；这些名字都以类型/函数边界收尾。
OLD_SYMBOL_PATTERNS = {
    "RoomDecision": re.compile(r"\bRoomDecision\b"),
    "RoomConfirmation": re.compile(r"\bRoomConfirmation\b"),
    "RoomLocationSource": re.compile(r"\bRoomLocationSource\b"),
    "resolveLocation": re.compile(r"\bresolveLocation\b"),
    "confirmationsOf": re.compile(r"\bconfirmationsOf\b"),
    "scanRoomConfirmations": re.compile(r"\bscanRoomConfirmations\b"),
    "derivePendingRoom": re.compile(r"\bderivePendingRoom\b"),
    "toConfiguredRoom": re.compile(r"\btoConfiguredRoom\b"),
    "allows(": re.compile(r"\ballows\s*\("),
    # 旧入口 `decide(...)`。`ColdStartPolicy.decide(` 是同名的另一个函数，
    # 不是位置判定，用定宽负向后行把它放行。
    "RoomRegistry.decide(": re.compile(r"(?<!ColdStartPolicy)\.decide\s*\("),
}

# 每个旧符号的最小坏样本：必须触发对应规则，而不是被同一守门里的别的规则顺手抓到。
OLD_SYMBOL_SAMPLES = {
    "RoomDecision": "val decision: RoomDecision = TODO()\n",
    "RoomConfirmation": "val row: RoomConfirmation = TODO()\n",
    "RoomLocationSource": "val source: RoomLocationSource = TODO()\n",
    "resolveLocation": "fun resolveLocation(location: String?) = TODO()\n",
    "confirmationsOf": 'fun x() = confirmationsOf("BX-202")\n',
    "scanRoomConfirmations": "fun x() = scanRoomConfirmations(schedule)\n",
    "derivePendingRoom": 'fun x() = derivePendingRoom("BX-202")\n',
    "toConfiguredRoom": "fun x() = toConfiguredRoom()\n",
    "allows(": "fun x() = registry.allows(decision)\n",
    "RoomRegistry.decide(": 'fun x() = registry.decide("BX-202", false)\n',
}

OLD_SYMBOL_RULES = [
    GuardRule(
        name="旧符号 " + label,
        check=lambda sources, label=label, pattern=pattern: [
            rel + " 仍出现旧位置判定符号：" + label
            for rel, raw in sources.items()
            if pattern.search(strip_comments(raw))
        ],
        bad_sample=lambda label=label: {BAD_SAMPLE_REL: OLD_SYMBOL_SAMPLES[label]},
        expected=label,
    )
    for label, pattern in OLD_SYMBOL_PATTERNS.items()
]

# LocationResolution 允许且只允许作为 RoomRegistry 内部的私有实现细节存在。
LOCATION_RESOLUTION_DECL = re.compile(r"\bprivate\s+sealed\s+class\s+LocationResolution\b")
LOCATION_RESOLUTION_ANY = re.compile(r"\bLocationResolution\b")

LOCATION_RESOLUTION_RULES = [
    GuardRule(
        name="LocationResolution 被别的文件引用",
        check=lambda sources: [
            rel + " 引用了 RoomRegistry 私有的 LocationResolution：它不该被导出"
            for rel, raw in sources.items()
            if rel != ROOM_REGISTRY_REL
            and LOCATION_RESOLUTION_ANY.search(strip_comments(raw))
        ],
        bad_sample=lambda: {BAD_SAMPLE_REL: "val x: LocationResolution? = null\n"},
        expected="LocationResolution",
    ),
    GuardRule(
        name="LocationResolution 不是 private sealed class",
        check=lambda sources: [
            rel + " 的 LocationResolution 不是 private sealed class：私有实现细节被导出了"
            for rel, raw in sources.items()
            if rel == ROOM_REGISTRY_REL
            and LOCATION_RESOLUTION_ANY.search(strip_comments(raw))
            and not LOCATION_RESOLUTION_DECL.search(strip_comments(raw))
        ],
        bad_sample=lambda: {
            ROOM_REGISTRY_REL: "class RoomRegistry { val x: LocationResolution? = null }\n"
        },
        expected="不是 private sealed class",
    ),
]

VERDICT_VALUE_RULES = [
    GuardRule(
        name="RoomVerdict 不是 data class",
        check=lambda code: []
        if re.search(r"\bdata\s+class\s+RoomVerdict\b", code)
        else ["RoomVerdict 不是 data class：位置判定退化成可变/无值语义的容器"],
        bad_sample=lambda: "class RoomVerdict(val canSign: Boolean)\n",
        expected="data class",
    ),
    GuardRule(
        name="RoomRegistry 缺少 verdict 入口",
        check=lambda code: []
        if re.search(r"\bfun\s+verdict\s*\(", code)
        else ["RoomRegistry 缺少公开的 verdict(...) 入口：唯一判定入口不见了"],
        # 这条分支过去永远绿：其它坏样本都顺手带了 verdict(...)。
        bad_sample=lambda: (
            "data class RoomVerdict(val canSign: Boolean)\n"
            "class RoomRegistry { fun match(l: String?) = TODO() }\n"
        ),
        expected="verdict",
    ),
    GuardRule(
        name="RoomRegistry 仍有 decide 入口",
        check=lambda code: [
            "RoomRegistry 仍有 decide(...)：旧入口没有删干净"
        ]
        if re.search(r"\bfun\s+decide\s*\(", code)
        else [],
        bad_sample=lambda: (
            "data class RoomVerdict(val canSign: Boolean)\n"
            "class RoomRegistry { fun verdict(l: String?, a: Boolean) = TODO(); "
            "fun decide(l: String?, a: Boolean) = TODO() }\n"
        ),
        expected="decide(",
    ),
]


def iter_main_sources(roots=MAIN_ROOTS) -> dict[str, str]:
    """收集非测试主源码：相对仓库根的 posix 路径 -> 原始文本。"""
    sources: dict[str, str] = {}
    for root in roots:
        if not root.is_dir():
            continue
        for path in sorted(root.rglob("*.kt")):
            sources[path.relative_to(REPO).as_posix()] = path.read_text(encoding="utf-8")
    return sources


def old_symbol_problems(sources: dict[str, str]) -> list[str]:
    """旧公开类型 / 旧入口不得出现在任何主源码文件里（注释已剥）。"""
    return run_rules(OLD_SYMBOL_RULES, sources)


def location_resolution_problems(sources: dict[str, str]) -> list[str]:
    """`LocationResolution` 只能是 RoomRegistry 内部的私有实现细节。"""
    return run_rules(LOCATION_RESOLUTION_RULES, sources)


def verdict_value_problems(registry_source: str) -> list[str]:
    """`RoomVerdict` 必须是 data class，且 `RoomRegistry` 仍公开唯一的 `verdict(...)` 入口。"""
    return run_rules(VERDICT_VALUE_RULES, strip_comments(registry_source))


def load_room_registry(sources: dict[str, str]) -> str:
    assert ROOM_REGISTRY_REL in sources, "找不到 " + ROOM_REGISTRY_REL
    return sources[ROOM_REGISTRY_REL]


# ---------------------------------------------------------------------------
# 正向契约：对真实仓库断言
# ---------------------------------------------------------------------------

def test_旧位置判定符号已从主源码消失():
    problems = old_symbol_problems(iter_main_sources())
    assert problems == [], "\n".join(problems)


def test_LocationResolution只作为RoomRegistry私有实现():
    problems = location_resolution_problems(iter_main_sources())
    assert problems == [], "\n".join(problems)


def test_RoomVerdict是data_class且是唯一公开判定入口():
    sources = iter_main_sources()
    problems = verdict_value_problems(load_room_registry(sources))
    assert problems == [], "\n".join(problems)


# ---------------------------------------------------------------------------
# 反向契约：每条规则都必须自证会红
# ---------------------------------------------------------------------------

def test_每条旧符号规则都会红():
    assert_all_rules_red(OLD_SYMBOL_RULES)


def test_每条LocationResolution规则都会红():
    assert_all_rules_red(LOCATION_RESOLUTION_RULES)


def test_每条RoomVerdict规则都会红():
    assert_all_rules_red(VERDICT_VALUE_RULES)
