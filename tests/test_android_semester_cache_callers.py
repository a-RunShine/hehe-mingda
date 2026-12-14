# -*- coding: utf-8 -*-
"""整学期缓存：生产代码不得自己拼存储路径（#185 / #279）。

缓存模块自己决定文件位置之后，调用点只该交出 Context / 根目录。
这条守门扫 `app/src/main` 下**全部** Kotlin 文件里的 `SemesterCache(` 调用，
而不是维护一份手写清单 —— 新增第四个调用点也会被检查到。

规则登记成 `GuardRule`（`tests/guard_cases.py`）。坏样本一律在**真实源码**上
只注入一处漂移，并断言问题必须来自被注入的那份文件：空基线或别的文件顺手报红
都不能算红证明（`CODING_STANDARDS.md` 第 1 条）。

覆盖范围说明（不夸大）：能抓「路径拼在局部变量里再传进去」「导入常量」
「写死文件名」；抓不到刻意把文件名拆成两段字符串再拼的写法。
"""
from __future__ import annotations

import re
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules
from test_android_source_contract import iter_sources, strip_comments

ANDROID = Path(__file__).resolve().parents[1] / "android"
MAIN = ANDROID / "app" / "src" / "main"

MODULE_FILE = "app/src/main/kotlin/edu/swun/aci/app/data/SemesterCache.kt"

# 已知的三个生产调用点：只用于正向断言「它们仍然经过缓存入口」。
# ProbeForegroundService 曾在这里读学期课表做趣味播报，通知瘦身后不再读缓存，
# 调用点随之减为三个（#user-feedback）。
CALLER_FILES = (
    "app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt",
    "app/src/main/kotlin/edu/swun/aci/app/widget/WidgetFactsLoader.kt",
    "app/src/main/kotlin/edu/swun/aci/app/probe/SemesterFallbackSource.kt",
)

CACHE_FILE_NAME = "signer-semester.json"

# 参数里出现这些，说明调用点在自己拼路径，而不是交出根目录 / Context。
PATH_TOKENS = re.compile(
    r"File\s*\(|\.resolve\s*\(|DIR_NAME|FILE_NAME|" + re.escape(CACHE_FILE_NAME)
)

# 局部变量名像路径时，即使解析不到赋值也按违规处理（如 `SemesterCache(file)`）。
PATHISH_IDENTIFIER = re.compile(r"(?i)(file|path|dir)")


def main_sources() -> dict[str, str]:
    """`app/src/main` 下全部 Kotlin 源码，键是相对 android/ 的路径。"""
    return {
        str(path.relative_to(ANDROID)): path.read_text(encoding="utf-8")
        for path in iter_sources(MAIN)
    }


def cache_calls(source: str) -> list[tuple[str, int]]:
    """每一处 `SemesterCache(` 的实参文本与实参起点（跳过 `SemesterCacheAdapter(`）。"""
    calls: list[tuple[str, int]] = []
    for match in re.finditer(r"\bSemesterCache\s*\(", source):
        depth = 1
        index = match.end()
        while index < len(source) and depth:
            char = source[index]
            if char == "(":
                depth += 1
            elif char == ")":
                depth -= 1
            index += 1
        calls.append((source[match.end() : index - 1], match.end()))
    return calls


def assignment_expression(source: str, identifier: str, before: int) -> str | None:
    """取 `identifier` 在 before 之前最近一次 `val` 赋值表达式；找不到返回 None。"""
    pattern = re.compile(r"\bval\s+" + re.escape(identifier) + r"\s*=")
    last = None
    for match in pattern.finditer(source, 0, before):
        last = match
    if last is None:
        return None
    tail = source[last.end() :]
    stop = len(tail)
    for marker in ("\n\n", "\n    val ", "\n    fun ", "\n}", "\n    private "):
        position = tail.find(marker)
        if position != -1:
            stop = min(stop, position)
    return tail[:stop]


def resolved_argument(source: str, argument: str, start: int) -> str:
    """实参是简单标识符时，把它的局部赋值也拉进来一起检查。"""
    identifier = argument.strip()
    if not re.fullmatch(r"[A-Za-z_]\w*", identifier):
        return argument
    expression = assignment_expression(source, identifier, start)
    return identifier + "\n" + (expression or "")


def constant_violations(files: dict[str, str]) -> list[str]:
    problems = []
    for name, source in files.items():
        if name == MODULE_FILE:
            continue
        code = strip_comments(source)
        if re.search(r"SemesterCache\s*(?:\.\s*Companion)?\s*\.\s*FILE_NAME", code):
            problems.append(f"{name}: 调用点仍引用 SemesterCache.FILE_NAME")
    return problems


def literal_file_name_violations(files: dict[str, str]) -> list[str]:
    problems = []
    for name, source in files.items():
        if name == MODULE_FILE:
            continue
        if CACHE_FILE_NAME in strip_comments(source):
            problems.append(f"{name}: 调用点仍写死缓存文件名 {CACHE_FILE_NAME}")
    return problems


def path_argument_violations(files: dict[str, str]) -> list[str]:
    problems = []
    for name, source in files.items():
        code = strip_comments(source)
        for argument, start in cache_calls(code):
            inspected = resolved_argument(code, argument, start)
            if PATH_TOKENS.search(inspected):
                problems.append(
                    f"{name}: 用路径表达式构造 SemesterCache：{argument.strip() or '<空>'}"
                )
            elif not re.fullmatch(r"[A-Za-z_]\w*", argument.strip()):
                continue
            elif PATHISH_IDENTIFIER.search(argument.strip()):
                problems.append(f"{name}: 用疑似路径变量构造 SemesterCache：{argument.strip()}")
    return problems


def missing_entry_violations(files: dict[str, str]) -> list[str]:
    problems = []
    for name in CALLER_FILES:
        if not cache_calls(strip_comments(files.get(name, ""))):
            problems.append(f"{name}: 不再通过 SemesterCache 入口读写缓存")
    return problems


def cache_file_export_violations(files: dict[str, str]) -> list[str]:
    name = "app/src/main/kotlin/edu/swun/aci/app/probe/SemesterFallbackSource.kt"
    fallback = strip_comments(files.get(name, ""))
    if re.search(r"\bfun\s+cacheFile\s*\(", fallback):
        return [f"{name}: 又暴露了 cacheFile 路径入口"]
    return []


def with_injected(files: dict[str, str], name: str, snippet: str) -> dict[str, str]:
    return {**files, name: snippet + "\n" + files.get(name, "")}


RULES = [
    GuardRule(
        name="调用点引用缓存文件常量",
        check=constant_violations,
        bad_sample=lambda: with_injected(main_sources(), CALLER_FILES[1], "val n = SemesterCache.FILE_NAME"),
        expected="SemesterCache.FILE_NAME",
    ),
    GuardRule(
        name="调用点写死缓存文件名",
        check=literal_file_name_violations,
        bad_sample=lambda: with_injected(
            main_sources(), CALLER_FILES[1], 'val n = "signer-semester.json"'
        ),
        expected=CACHE_FILE_NAME,
    ),
    GuardRule(
        name="调用点用路径表达式构造缓存",
        check=path_argument_violations,
        bad_sample=lambda: with_injected(
            main_sources(),
            CALLER_FILES[1],
            'val f = File(app.filesDir, DataStoreStateStore.DIR_NAME).resolve(FILE_NAME)\n'
            "val c = SemesterCache(f)",
        ),
        expected="用路径表达式构造 SemesterCache",
    ),
    GuardRule(
        name="调用点不再经过缓存入口",
        check=missing_entry_violations,
        bad_sample=lambda: {**main_sources(), CALLER_FILES[2]: "val schedule = null"},
        expected="不再通过 SemesterCache 入口",
    ),
    GuardRule(
        name="兜底模块又暴露路径入口",
        check=cache_file_export_violations,
        bad_sample=lambda: with_injected(
            main_sources(),
            CALLER_FILES[2],
            "fun cacheFile(context: Context): File = File(context.filesDir, DIR_NAME)",
        ),
        expected="cacheFile",
    ),
]

# 每条规则的坏样本注入到哪个文件；红证明必须由这一份文件触发。
BAD_TARGETS = {
    "调用点引用缓存文件常量": CALLER_FILES[1],
    "调用点写死缓存文件名": CALLER_FILES[1],
    "调用点用路径表达式构造缓存": CALLER_FILES[1],
    "调用点不再经过缓存入口": CALLER_FILES[2],
    "兜底模块又暴露路径入口": CALLER_FILES[2],
}


def test_守门扫到全部生产调用点():
    sources = main_sources()
    assert len(sources) > 4, "没扫到生产源码，守门会让所有调用点永久通过"
    scanned = {
        name
        for name, source in sources.items()
        if cache_calls(strip_comments(source))
    }
    missing = sorted(set(CALLER_FILES) - scanned)
    assert not missing, f"这些已知调用点没有被扫到：{missing}"


def test_生产代码不再拼缓存路径():
    assert run_rules(RULES, main_sources()) == []


def test_每条规则都自证会红():
    assert_all_rules_red(RULES)

    base = main_sources()
    for rule in RULES:
        target = BAD_TARGETS[rule.name]
        baseline = rule.check(base)
        assert baseline == [], f"{rule.name}: 基线本身就是红的，坏样本证明不了规则有效：{baseline}"
        problems = rule.check(rule.bad_sample())
        assert any(
            rule.expected in problem and target in problem for problem in problems
        ), f"{rule.name}: 坏样本没有在被注入的 {target} 上触发 {rule.expected!r}：{problems}"
