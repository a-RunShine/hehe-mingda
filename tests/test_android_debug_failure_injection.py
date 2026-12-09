# -*- coding: utf-8 -*-
"""debug 签到失败注入的源码守门（#253）。

为什么需要它
    注入入口只在 debug 构建可用；release 一旦可达，普通用户就能凭空造出一条
    「没签上」并触发补签 / 过期收口。这类接线错误不会让任何 Kotlin 单测变红：
    单测只喂事实给投影，守卫被拿掉它们仍然全绿。

设计（CODING_STANDARDS 第 1 条：守门必须自证会红）
    判据登记成 `GuardRule`（`tests/guard_cases.py`），坏样本是「故意写坏的源码」；
    `assert_all_rules_red` 遍历规则表，漏坏样本 / 坏样本不触发 / 触发的是别的规则
    都会直接变红。

跑法：python -m pytest tests/test_android_debug_failure_injection.py -q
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

INJECT = "app/src/main/kotlin/edu/swun/aci/app/data/DebugSignFailureInjection.kt"
STORE = "app/src/main/kotlin/edu/swun/aci/app/data/DataStoreStateStore.kt"
MAIN = "app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt"

FILES = (INJECT, STORE, MAIN)

# 每个能写入 / 清除事实的入口都必须自己带 debug 守卫。
GUARDED_ENTRIES = (
    "suspend fun inject(",
    "suspend fun resolveInjected(",
    "suspend fun expireInjected(",
    "suspend fun clear(",
)

DEBUG_SECTION = "DebugSignFailureInjectionSection("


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


# ---------------------------------------------------------------- 一、debug 守卫


def debug_guard_problems(sources: dict[str, str]) -> list[str]:
    """写入 / 清除入口自带 debug 守卫；界面入口只在 `if (BuildConfig.DEBUG)` 里出现。"""
    src = strip_comments(sources.get(INJECT, ""))
    main = strip_comments(sources.get(MAIN, ""))
    problems: list[str] = []

    for signature in GUARDED_ENTRIES:
        body = _fun_body(src, signature)
        if not body:
            problems.append("找不到注入入口 " + signature)
            continue
        # 必须锚到函数体的第一个语句：守卫留在函数里、但挪到写盘之后，仍然算 release 可达。
        if not re.match(r"\{\s*if\s*\(\s*!\s*BuildConfig\.DEBUG\s*\)\s*return\s+(?:null|0)", body):
            problems.append(signature + " 没有 BuildConfig.DEBUG 守卫：release 也能写 / 清注入事实")

    spans = _debug_block_spans(main)
    calls = [
        match.start()
        for match in re.finditer(re.escape(DEBUG_SECTION), main)
        # 跳过函数声明本身，只检查调用点。
        if not main[: match.start()].rstrip().endswith("fun")
    ]
    if not calls:
        problems.append("测试模拟页没有渲染 debug 注入区块")
    for index in calls:
        if not any(start <= index <= end for start, end in spans):
            problems.append(
                DEBUG_SECTION + " 在 BuildConfig.DEBUG 之外被调用：release 也会渲染注入入口"
            )
    return problems


# ---------------------------------------------------------------- 二、注入事实的字段


def injection_field_problems(sources: dict[str, str]) -> list[str]:
    """来源 / 状态 / 已弹标记 / 有效期决定这条事实能不能出现在可见面。"""
    src = strip_comments(sources.get(INJECT, ""))
    problems: list[str] = []
    if "source = SignFailureSource.AUTO" not in src:
        problems.append("注入来源不是 AUTO：MANUAL_TEST 会被投影与通知过滤掉")
    if "status = SignFailureStatus.OPEN" not in src:
        problems.append("注入状态不是 OPEN：RESOLVED / EXPIRED 不会出现在可见面")
    if "prompted = false" not in src:
        problems.append("注入没有保持未弹过：自动弹窗会被 prompted 挡掉")
    if not re.search(r"expiresAtEpochMillis\s*=\s*nowEpochMillis\s*\+", src):
        problems.append("注入有效期不在未来：投影会把它当成已过期")
    return problems


# ---------------------------------------------------------------- 三、保留前缀与清除


def prefix_problems(sources: dict[str, str]) -> list[str]:
    """activityId 用保留前缀拼出；写入校验前缀，清除只删前缀。"""
    inject = strip_comments(sources.get(INJECT, ""))
    store = strip_comments(sources.get(STORE, ""))
    problems: list[str] = []

    if 'DEBUG_INJECT_ACTIVITY_PREFIX: String = "debug-inject-"' not in store:
        problems.append("保留前缀不是 debug-inject-")
    record_body = _fun_body(store, "suspend fun recordInjectedSignFailure(")
    if not record_body:
        problems.append("找不到 recordInjectedSignFailure：注入没有前缀校验落点")
    elif "startsWith(DEBUG_INJECT_ACTIVITY_PREFIX)" not in record_body:
        problems.append("注入写入没有校验保留前缀：可以覆盖同 ID 的真实失败")
    clear_body = _fun_body(store, "suspend fun clearInjectedSignFailures(")
    if not clear_body:
        problems.append("找不到 clearInjectedSignFailures：清除注入没有落点")
    elif "startsWith(DEBUG_INJECT_ACTIVITY_PREFIX)" not in clear_body:
        problems.append("清除注入没有按保留前缀过滤：会顺手删掉真实失败")
    id_body = _fun_body(inject, "fun activityIdFor(")
    if not id_body or "ACTIVITY_ID_PREFIX +" not in id_body:
        problems.append("注入 activityId 不是由保留前缀拼出")
    return problems


# ---------------------------------------------------------------- 四、原因覆盖


def reason_coverage_problems(sources: dict[str, str]) -> list[str]:
    """至少 OUT_OF_SCOPE 与 UNKNOWN_SERVER_REASON 两类，覆盖不同文案分支。"""
    src = strip_comments(sources.get(INJECT, ""))
    problems: list[str] = []
    for reason in ("OUT_OF_SCOPE", "UNKNOWN_SERVER_REASON"):
        if "SignFailureReason." + reason not in src:
            problems.append("注入原因缺少 " + reason)
    return problems


# ---------------------------------------------------------------- 五、复用合并与写入接缝


def merge_reuse_problems(sources: dict[str, str]) -> list[str]:
    """注入走 `recordInjectedSignFailure` → `writeSignFailure` → `SignFailures.merge`。"""
    inject = strip_comments(sources.get(INJECT, ""))
    store = strip_comments(sources.get(STORE, ""))
    problems: list[str] = []

    if "store.recordInjectedSignFailure(" not in inject:
        problems.append("注入没有走 recordInjectedSignFailure：前缀校验与合并都可能被绕开")
    injected_body = _fun_body(store, "suspend fun recordInjectedSignFailure(")
    if injected_body and "writeSignFailure(" not in injected_body:
        problems.append("recordInjectedSignFailure 没有走 writeSignFailure：合并规则出现第二份")
    record_body = _fun_body(store, "override suspend fun recordSignFailure(")
    if record_body and "writeSignFailure(" not in record_body:
        problems.append("recordSignFailure 没有走同一个写入接缝")
    writer_body = _fun_body(store, "private suspend fun writeSignFailure(")
    if not writer_body:
        problems.append("找不到 writeSignFailure：合并规则没有唯一落点")
    elif "SignFailures.merge(" not in writer_body:
        problems.append("writeSignFailure 没有复用 SignFailures.merge")
    return problems


def reinjection_problems(sources: dict[str, str]) -> list[str]:
    """注入可重复：写入前删掉同 ID 的旧注入记录，不让终态 / prompted 挡住第二次。"""
    store = strip_comments(sources.get(STORE, ""))
    problems: list[str] = []
    injected_body = _fun_body(store, "suspend fun recordInjectedSignFailure(")
    if not injected_body:
        problems.append("找不到 recordInjectedSignFailure")
    elif "resetExisting = true" not in injected_body:
        problems.append("注入没有重置同 ID 的旧记录：收口后再注入会被终态挡住")
    writer_body = _fun_body(store, "private suspend fun writeSignFailure(")
    if not writer_body:
        problems.append("找不到 writeSignFailure")
    elif "current.failures - failure.activityId" not in writer_body:
        problems.append("写入路径没有删除同 ID 旧记录：第二次注入不会恢复 OPEN")
    return problems


# ---------------------------------------------------------------- 六、界面不绕过守卫


def ui_bypass_problems(sources: dict[str, str]) -> list[str]:
    """debug 注入区块只调 DebugSignFailureInjection，不直接操作 stateStore。"""
    main = strip_comments(sources.get(MAIN, ""))
    body = _fun_body(main, "private fun DebugSignFailureInjectionSection(")
    problems: list[str] = []
    if not body:
        return ["找不到 DebugSignFailureInjectionSection：界面入口没有落点"]
    if "stateStore." in body:
        problems.append("debug 注入区块直接操作 stateStore：绕开了 DebugSignFailureInjection 的 debug 守卫")
    if "DebugSignFailureInjection." not in body:
        problems.append("debug 注入区块没有经过 DebugSignFailureInjection")
    return problems


# ---------------------------------------------------------------- 规则登记


RULES = [
    GuardRule(
        name="注入入口带 debug 守卫",
        check=debug_guard_problems,
        # 删除形态：把 inject 的第一行守卫拿掉。
        bad_sample=lambda: _with(
            _sources(),
            INJECT,
            read(INJECT).replace("        if (!BuildConfig.DEBUG) return null\n", "", 1),
        ),
        expected="没有 BuildConfig.DEBUG 守卫",
    ),
    GuardRule(
        name="界面入口在 debug 守卫内",
        check=debug_guard_problems,
        # 绕过形态：保留守卫与区块，只把调用挪到守卫外面。
        bad_sample=lambda: _with(
            _sources(),
            MAIN,
            read(MAIN).replace(
                "        if (BuildConfig.DEBUG) {\n            DebugSignFailureInjectionSection()\n        }",
                "        DebugSignFailureInjectionSection()",
                1,
            ),
        ),
        expected="之外被调用",
    ),
    GuardRule(
        name="守卫不能挪到写盘之后",
        check=debug_guard_problems,
        # 绕过形态：守卫文本原样保留，只把它从首行挪到写盘之后。
        bad_sample=lambda: _with(
            _sources(),
            INJECT,
            read(INJECT)
            .replace("        if (!BuildConfig.DEBUG) return null\n", "", 1)
            .replace(
                "        store.recordInjectedSignFailure(failure)\n",
                "        store.recordInjectedSignFailure(failure)\n"
                "        if (!BuildConfig.DEBUG) return null\n",
                1,
            ),
        ),
        expected="没有 BuildConfig.DEBUG 守卫",
    ),
    GuardRule(
        name="注入来源为 AUTO",
        check=injection_field_problems,
        bad_sample=lambda: _with(
            _sources(),
            INJECT,
            read(INJECT).replace("source = SignFailureSource.AUTO", "source = SignFailureSource.MANUAL_TEST", 1),
        ),
        expected="AUTO",
    ),
    GuardRule(
        name="注入状态为 OPEN",
        check=injection_field_problems,
        bad_sample=lambda: _with(
            _sources(),
            INJECT,
            read(INJECT).replace("status = SignFailureStatus.OPEN", "status = SignFailureStatus.RESOLVED", 1),
        ),
        expected="OPEN",
    ),
    GuardRule(
        name="注入不预先标记已弹",
        check=injection_field_problems,
        bad_sample=lambda: _with(
            _sources(),
            INJECT,
            read(INJECT).replace("prompted = false", "prompted = true", 1),
        ),
        expected="未弹过",
    ),
    GuardRule(
        name="注入有效期在未来",
        check=injection_field_problems,
        bad_sample=lambda: _with(
            _sources(),
            INJECT,
            read(INJECT).replace(
                "expiresAtEpochMillis = nowEpochMillis + EXPIRES_IN_MILLIS",
                "expiresAtEpochMillis = nowEpochMillis - EXPIRES_IN_MILLIS",
                1,
            ),
        ),
        expected="未来",
    ),
    GuardRule(
        name="保留前缀固定",
        check=prefix_problems,
        bad_sample=lambda: _with(
            _sources(),
            STORE,
            read(STORE).replace(
                'DEBUG_INJECT_ACTIVITY_PREFIX: String = "debug-inject-"',
                'DEBUG_INJECT_ACTIVITY_PREFIX: String = "debug-x-"',
                1,
            ),
        ),
        expected="debug-inject-",
    ),
    GuardRule(
        name="清除注入按前缀过滤",
        check=prefix_problems,
        # 绕过形态：保留方法，只把过滤条件删掉（等于删除全部失败）。
        bad_sample=lambda: _with(
            _sources(),
            STORE,
            read(STORE).replace(
                "            val injected = current.failures.keys\n"
                "                .filter { it.startsWith(DEBUG_INJECT_ACTIVITY_PREFIX) }",
                "            val injected = current.failures.keys.toList()",
                1,
            ),
        ),
        expected="清除注入",
    ),
    GuardRule(
        name="注入 ID 由保留前缀拼出",
        check=prefix_problems,
        bad_sample=lambda: _with(
            _sources(),
            INJECT,
            read(INJECT).replace(
                "return ACTIVITY_ID_PREFIX + reason.wire.lowercase()",
                "return reason.wire.lowercase()",
                1,
            ),
        ),
        expected="前缀拼出",
    ),
    GuardRule(
        name="两类原因覆盖文案分支",
        check=reason_coverage_problems,
        bad_sample=lambda: _with(
            _sources(),
            INJECT,
            read(INJECT).replace(
                "        SignFailureReason.UNKNOWN_SERVER_REASON,\n",
                "",
                1,
            ),
        ),
        expected="UNKNOWN_SERVER_REASON",
    ),
    GuardRule(
        name="注入走带前缀校验的写入接缝",
        check=merge_reuse_problems,
        bad_sample=lambda: _with(
            _sources(),
            INJECT,
            read(INJECT).replace(
                "store.recordInjectedSignFailure(failure)",
                "store.recordSignFailure(failure)",
                1,
            ),
        ),
        expected="recordInjectedSignFailure",
    ),
    GuardRule(
        name="写入接缝复用 SignFailures.merge",
        check=merge_reuse_problems,
        bad_sample=lambda: _with(
            _sources(),
            STORE,
            read(STORE).replace(
                "val merged = SignFailures.merge(retained[failure.activityId]?.toDomain(), failure)",
                "val merged = failure",
                1,
            ),
        ),
        expected="merge",
    ),
    GuardRule(
        name="注入重置同 ID 旧记录",
        check=reinjection_problems,
        bad_sample=lambda: _with(
            _sources(),
            STORE,
            read(STORE).replace(
                "writeSignFailure(failure, resetExisting = true)",
                "writeSignFailure(failure, resetExisting = false)",
                1,
            ),
        ),
        expected="重置",
    ),
    GuardRule(
        name="写入前删除同 ID 旧记录",
        check=reinjection_problems,
        # 绕过形态：保留 resetExisting 参数，只把删除动作改成不删。
        bad_sample=lambda: _with(
            _sources(),
            STORE,
            read(STORE).replace(
                "            val base = if (resetExisting && current.failures.containsKey(failure.activityId)) {\n"
                "                current.copy(failures = current.failures - failure.activityId)\n"
                "            } else {\n"
                "                current\n"
                "            }",
                "            val base = current",
                1,
            ),
        ),
        expected="删除同 ID",
    ),
    GuardRule(
        name="界面不直接操作 stateStore",
        check=ui_bypass_problems,
        bad_sample=lambda: _with(
            _sources(),
            MAIN,
            read(MAIN).replace(
                "    private fun DebugSignFailureInjectionSection() {\n",
                "    private fun DebugSignFailureInjectionSection() {\n        stateStore.clearInjectedSignFailures()\n",
                1,
            ),
        ),
        expected="stateStore",
    ),
]


def test_注入入口的debug契约都成立() -> None:
    problems = run_rules(RULES, _sources())
    assert problems == [], "\n".join(problems)


def test_每条注入契约都有会红的坏样本() -> None:
    assert_all_rules_red(RULES)


def test_扫描文件都存在() -> None:
    for rel in FILES:
        assert (ANDROID / rel).is_file(), rel + " 不在扫描集合里"
