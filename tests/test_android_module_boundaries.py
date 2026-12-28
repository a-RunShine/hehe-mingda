# -*- coding: utf-8 -*-
"""Android 新纯模块的跨模块 import 守门（issue #350 / 方案 B）。

为什么需要它
    Gradle 依赖只能保证「模块 A 能看见模块 B」，不能保证「只 import 了 B 的
    session 包」。`:core-campus` / `:core-clockin` 都依赖整个 `:core-signer`，
    一次顺手 `import edu.swun.aci.signer.SignerConfig` 就会把课堂配置拖进晚打卡，
    而编译不会报错。反方向（`:core-signer` import 新模块）还会直接制造环。

三条规则（每条都有删除形态 + 绕过形态的红证明）
    1. 新模块只允许 `edu.swun.aci.signer.session.*` 与一个显式白名单；
    2. `:core-signer` 不得反向 import `edu.swun.aci.campus.*` / `edu.swun.aci.clockin.*`；
    3. 三个纯模块不得 import `android.*` / `androidx.*`。

设计口径
    - 只看 `src/main`：测试源码里的坏样本字符串（例如 PurityGuardTest 的
      `"import android.webkit.WebView"`）不是生产依赖，扫进来只会制造假红。
    - import 行与完全限定引用都扫：绕过形态正是「不写 import，直接写全名」。
    - 剥注释复用 `test_android_source_contract.strip_comments`，行号语义一致。

跑法：python -m pytest tests/test_android_module_boundaries.py -q
"""
from __future__ import annotations

import re
from pathlib import Path

from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
ANDROID = REPO / "android"

CORE_SIGNER = ":core-signer"
CORE_CAMPUS = ":core-campus"
CORE_CLOCKIN = ":core-clockin"
CORE_SEAT = ":core-seat"

PURE_MODULES = (CORE_SIGNER, CORE_CAMPUS, CORE_CLOCKIN, CORE_SEAT)
NEW_MODULES = (CORE_CAMPUS, CORE_CLOCKIN, CORE_SEAT)

# 新模块允许直接 import 的 :core-signer 顶层类型（session 包整体放行）。
ALLOWED_SIGNER_TOP_LEVEL = frozenset({
    "Clock",
    "Sleeper",
    "RunLog",
    "RandomUnit",
    "TeachingWeek",
    "WeekResolver",
})

_SIGNER_REF = re.compile(r"\bedu\.swun\.aci\.signer\.([A-Za-z0-9_]+|\*)")
_REVERSE_REF = re.compile(r"\bedu\.swun\.aci\.(campus|clockin)\b")
_ANDROID_REF = re.compile(r"\b(android|androidx)\.[A-Za-z0-9_.]+")


def module_main_sources(module: str) -> list[Path]:
    root = ANDROID / module.lstrip(":") / "src/main"
    if not root.is_dir():
        return []
    return sorted(
        path
        for path in root.rglob("*.kt")
        if not (set(path.relative_to(root).parts) & {"build", ".gradle", ".kotlin"})
    )


def _repo_relative(path: Path) -> str:
    return path.relative_to(REPO).as_posix()


def signer_import_violations(source: str, filename: str = "<source>") -> list[str]:
    """规则一：新模块只允许 session 包与显式白名单。"""
    code = strip_comments(source)
    problems: list[str] = []
    for match in _SIGNER_REF.finditer(code):
        segment = match.group(1)
        if segment == "session" or segment in ALLOWED_SIGNER_TOP_LEVEL:
            continue
        line = code.count("\n", 0, match.start()) + 1
        problems.append(
            "%s:%d 新模块只能 import session 包或显式白名单，实际引用了 "
            "edu.swun.aci.signer.%s" % (filename, line, segment)
        )
    # `import edu.swun.aci.signer`（顶层包）本身也不允许：只能精确到 session 或白名单。
    for match in re.finditer(r"\bedu\.swun\.aci\.signer\b(?!\.)", code):
        line = code.count("\n", 0, match.start()) + 1
        problems.append(
            "%s:%d 不能 import 整个 edu.swun.aci.signer 包" % (filename, line)
        )
    return problems


def reverse_dependency_violations(source: str, filename: str = "<source>") -> list[str]:
    """规则二：:core-signer 不得反向依赖 :core-campus / :core-clockin。"""
    code = strip_comments(source)
    problems: list[str] = []
    for match in _REVERSE_REF.finditer(code):
        line = code.count("\n", 0, match.start()) + 1
        problems.append(
            "%s:%d :core-signer 不得反向引用 edu.swun.aci.%s"
            % (filename, line, match.group(1))
        )
    return problems


def android_dependency_violations(source: str, filename: str = "<source>") -> list[str]:
    """规则三：三个纯 Kotlin 模块不得 import android.* / androidx.*。"""
    code = strip_comments(source)
    problems: list[str] = []
    for match in _ANDROID_REF.finditer(code):
        line = code.count("\n", 0, match.start()) + 1
        problems.append(
            "%s:%d 纯 Kotlin 模块不得引用 %s"
            % (filename, line, match.group(0))
        )
    return problems


def scan(modules: tuple[str, ...], rule) -> list[str]:
    problems: list[str] = []
    for module in modules:
        for path in module_main_sources(module):
            problems.extend(
                rule(path.read_text(encoding="utf-8"), _repo_relative(path))
            )
    return problems


# ---------------------------------------------------------------------------
# 真实源码全绿
# ---------------------------------------------------------------------------

def test_新模块只依赖会话包与显式白名单():
    problems = scan(NEW_MODULES, signer_import_violations)
    assert problems == [], "新模块跨过了会话接缝：\n" + "\n".join(problems)


def test_core_signer不反向依赖新模块():
    problems = scan((CORE_SIGNER,), reverse_dependency_violations)
    assert problems == [], "core-signer 出现反向依赖：\n" + "\n".join(problems)


def test_三个纯模块都不引用android():
    problems = scan(PURE_MODULES, android_dependency_violations)
    assert problems == [], "纯模块出现 Android 依赖：\n" + "\n".join(problems)


def test_扫描集合不是空的():
    """防「rglob 返回空列表 -> 永远通过」。"""
    for module in PURE_MODULES:
        files = module_main_sources(module)
        assert files, "%s 一个 Kotlin 主源码都没扫到" % module
    campus_names = {path.name for path in module_main_sources(CORE_CAMPUS)}
    clockin_names = {path.name for path in module_main_sources(CORE_CLOCKIN)}
    seat_names = {path.name for path in module_main_sources(CORE_SEAT)}
    assert "CampusModule.kt" in campus_names, campus_names
    assert "ClockInModule.kt" in clockin_names, clockin_names
    assert "SeatModule.kt" in seat_names, seat_names


def test_两个新模块已接入settings():
    settings = (ANDROID / "settings.gradle.kts").read_text(encoding="utf-8")
    code = strip_comments(settings)
    assert 'include(":core-campus")' in code
    assert 'include(":core-clockin")' in code
    assert 'include(":core-seat")' in code


# ---------------------------------------------------------------------------
# 红证明：每条规则都必须能抓到真实文件上的坏样本
# ---------------------------------------------------------------------------

CAMPUS_FILE = ANDROID / "core-campus/src/main/kotlin/edu/swun/aci/campus/CampusModule.kt"
SIGNER_FILE = ANDROID / "core-signer/src/main/kotlin/edu/swun/aci/signer/SignerConfig.kt"


def _inject_import(source: str, line: str) -> str:
    marker = source.index("\n", source.index("package ")) + 1
    injected = source[:marker] + "\n" + line + "\n" + source[marker:]
    assert injected != source, "坏样本没有改到任何字符，红证明本身失效"
    return injected


def test_规则一删除形态_注入课堂配置import必须报红():
    source = CAMPUS_FILE.read_text(encoding="utf-8")
    injected = _inject_import(source, "import edu.swun.aci.signer.SignerConfig")
    problems = signer_import_violations(injected, CAMPUS_FILE.name)
    assert any("SignerConfig" in problem for problem in problems), problems


def test_规则一绕过形态_完全限定名与通配import都必须报红():
    source = CAMPUS_FILE.read_text(encoding="utf-8")

    qualified = source + (
        "\nprivate fun leakConfig(): Any = edu.swun.aci.signer.SignerConfig.builtIn()\n"
    )
    assert signer_import_violations(qualified, CAMPUS_FILE.name), "完全限定名绕过了规则一"

    wildcard = _inject_import(source, "import edu.swun.aci.signer.*")
    assert signer_import_violations(wildcard, CAMPUS_FILE.name), "通配 import 绕过了规则一"


def test_规则二删除形态_向core_signer注入新模块import必须报红():
    source = SIGNER_FILE.read_text(encoding="utf-8")
    injected = _inject_import(source, "import edu.swun.aci.campus.CampusModule")
    problems = reverse_dependency_violations(injected, SIGNER_FILE.name)
    assert any("campus" in problem for problem in problems), problems


def test_规则二绕过形态_完全限定名必须报红():
    source = SIGNER_FILE.read_text(encoding="utf-8")
    qualified = source + (
        "\nprivate fun leakClockIn(x: edu.swun.aci.clockin.ClockInModule) = x\n"
    )
    problems = reverse_dependency_violations(qualified, SIGNER_FILE.name)
    assert any("clockin" in problem for problem in problems), problems


def test_规则三删除形态_向纯模块注入android_import必须报红():
    source = CAMPUS_FILE.read_text(encoding="utf-8")
    injected = _inject_import(source, "import android.os.Build")
    problems = android_dependency_violations(injected, CAMPUS_FILE.name)
    assert any("android.os.Build" in problem for problem in problems), problems


def test_规则三绕过形态_完全限定名必须报红():
    source = CAMPUS_FILE.read_text(encoding="utf-8")
    qualified = source + '\nprivate fun leakLog() = android.util.Log.d("x", "y")\n'
    problems = android_dependency_violations(qualified, CAMPUS_FILE.name)
    assert any("android.util.Log" in problem for problem in problems), problems
