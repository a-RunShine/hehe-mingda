# -*- coding: utf-8 -*-
"""demo 课表夹具与 seed_demo 调试指令的源码守门（复盘 2.2）。

为什么需要它
    `seed_demo` 能在 debug 包里写入“已登录 + 合成课表”的本地状态，让模拟器验证走通
    已登录课表 / 导航动效路径。它绝不能被编进 release 包，也不能被误当成真实登录；
    相关源码放错源码集、拆掉 debug 守卫、把校验放进异步协程或漏掉对拍夹具隔离，
    都不会让普通 Kotlin 单测变红。每条判据按 `tests/guard_cases.py` 登记 `GuardRule`，
    并注入单一坏样本自证会红。

跑法：python -m pytest tests/test_android_debug_demo_seed.py -q
"""
from __future__ import annotations

import re
from functools import lru_cache
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules
from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
APP_SRC = REPO / "android" / "app" / "src"
APP_ROOT = "android/app/src/"

DEBUG_SEED = APP_ROOT + "debug/kotlin/edu/swun/aci/app/data/DebugScheduleSeed.kt"
RELEASE_SEED = APP_ROOT + "release/kotlin/edu/swun/aci/app/data/DebugScheduleSeed.kt"
MAIN_SEED = APP_ROOT + "main/kotlin/edu/swun/aci/app/data/DebugScheduleSeed.kt"
COMMANDS = APP_ROOT + "main/kotlin/edu/swun/aci/app/data/DebugIntentCommand.kt"
MAIN = APP_ROOT + "main/kotlin/edu/swun/aci/app/MainActivity.kt"
SCRIPT = ".claude/skills/verify-mingda/scripts/control-mingda"
SCRIPT_ACTIVITY = "com.hehe.mingda.debug/edu.swun.aci.app.MainActivity"
PARITY_CLASSES = ("ParityFixture", "ParityScreens")


@lru_cache(maxsize=1)
def _source_map() -> dict[str, str]:
    contents: dict[str, str] = {}
    for base in (APP_SRC, REPO / ".claude" / "skills" / "verify-mingda" / "scripts"):
        if not base.is_dir():
            continue
        for path in sorted(base.rglob("*")):
            if not path.is_file():
                continue
            rel = path.relative_to(REPO).as_posix()
            if "/build/" in rel:
                continue
            contents[rel] = path.read_text(encoding="utf-8", errors="replace")
    return contents


def _sources() -> dict[str, str]:
    return dict(_source_map())


def _with(sources: dict[str, str], rel: str, text: str) -> dict[str, str]:
    return {**sources, rel: text}


def read(rel: str) -> str:
    src = _source_map().get(rel)
    assert src is not None, "找不到 " + rel
    return src


def _code(rel: str, text: str) -> str:
    if rel.endswith((".kt", ".java")):
        return strip_comments(text)
    if rel.endswith(".xml"):
        return re.sub(r"<!--.*?-->", "", text, flags=re.S)
    return text


def _fun_body(source: str, signature: str) -> str:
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


def _branch_body(body: str, marker: str) -> str:
    idx = body.find(marker)
    if idx < 0:
        return ""
    brace = body.find("{", idx)
    if brace < 0:
        return ""
    depth = 0
    for i in range(brace, len(body)):
        if body[i] == "{":
            depth += 1
        elif body[i] == "}":
            depth -= 1
            if depth == 0:
                return body[brace : i + 1]
    return ""


def _packaged_sources(sources: dict[str, str]) -> dict[str, str]:
    return {
        rel: text
        for rel, text in sources.items()
        if rel.startswith(APP_ROOT)
        and any(mark in rel for mark in ("/src/main/", "/src/debug/", "/src/release/"))
    }


# ---------------------------------------------------------------- 一、源码集拆分


def seed_split_problems(sources: dict[str, str]) -> list[str]:
    """DebugScheduleSeed.kt 必须恰好两份：debug 真实实现 + release 空实现，不能在 main。"""
    found = sorted(
        rel
        for rel in sources
        if rel.rsplit("/", 1)[-1] == "DebugScheduleSeed.kt"
    )
    problems: list[str] = []
    if DEBUG_SEED not in found:
        problems.append("缺少 debug 源码集的 DebugScheduleSeed.kt：" + DEBUG_SEED)
    if RELEASE_SEED not in found:
        problems.append("缺少 release 源码集的 DebugScheduleSeed.kt 空实现：" + RELEASE_SEED)
    for rel in found:
        if rel not in (DEBUG_SEED, RELEASE_SEED):
            problems.append("DebugScheduleSeed.kt 放到了 debug/release 之外（可能进入 main）：" + rel)
    if len(found) != 2:
        problems.append("DebugScheduleSeed.kt 应恰好两份（debug + release），实际 %d 份：%s" % (len(found), found))
    return problems


def debug_seed_guard_problems(sources: dict[str, str]) -> list[str]:
    """debug 实现自身第一行也要拒绝非 BuildConfig.DEBUG 构建。"""
    code = strip_comments(sources.get(DEBUG_SEED, ""))
    body = _fun_body(code, "fun seed(context: Context)")
    if not body:
        return ["找不到 DebugScheduleSeed.seed：debug 演示写入没有落点"]
    if not re.match(r"\{\s*if\s*\(\s*!\s*BuildConfig\.DEBUG\s*\)\s*return\s+false", body):
        return ["DebugScheduleSeed.seed 没有 BuildConfig.DEBUG 守卫：release 也能写入演示数据"]
    return []


def release_seed_noop_problems(sources: dict[str, str]) -> list[str]:
    """release 实现必须是返回 false 的空实现。"""
    code = strip_comments(sources.get(RELEASE_SEED, ""))
    if not re.search(
        r"fun\s+seed\s*\(\s*context\s*:\s*Context\s*\)\s*:\s*Boolean\s*=\s*false\b",
        code,
    ):
        return ["release 版 DebugScheduleSeed.seed 必须是无副作用的空实现并返回 false"]
    if ".edit(" in code or "SemesterCache" in code or "UiPreferences" in code:
        return ["release 版 DebugScheduleSeed.seed 不能写任何偏好或缓存"]
    return []


def release_seed_clean_problems(sources: dict[str, str]) -> list[str]:
    """release 空实现里不能残留任何演示课表常量或合成身份。"""
    code = strip_comments(sources.get(RELEASE_SEED, ""))
    forbidden = (
        "DEMO_",
        "演示",
        "BX-202",
        "M-305",
        "H-110",
        "SY-101",
        "SemesterCache",
        "UiPreferences",
        "FunctionGuideStore",
        "CredentialVault",
        "CourseMetaStore",
        "demo_seeded",
    )
    return [
        "release 版 DebugScheduleSeed 残留演示常量/依赖：" + token
        for token in forbidden
        if token in code
    ]


# ---------------------------------------------------------------- 二、演示数据边界


def debug_seed_prefs_problems(sources: dict[str, str]) -> list[str]:
    """debug 实现写入合成身份与已验证登录位，并清理功能引导 pending。"""
    code = strip_comments(sources.get(DEBUG_SEED, ""))
    problems: list[str] = []
    for literal in ("20230001", "演示同学", "演示班级", "2026-2027学年 第1学期（演示）"):
        if '"%s"' % literal not in code:
            problems.append("DebugScheduleSeed 缺少合成演示字面量：" + literal)
    required = (
        "prefs.onboarded = true",
        "prefs.loginVerified = true",
        "prefs.savedUsername = DEMO_USERNAME",
        "prefs.studentName = DEMO_STUDENT_NAME",
        "prefs.studentClass = DEMO_STUDENT_CLASS",
        "prefs.maxWeek = DEMO_MAX_WEEK",
        "SemesterCache(app).save(",
        "teacherEnrichmentAttempted = true",
    )
    for token in required:
        if token not in code:
            problems.append("DebugScheduleSeed 缺少演示状态写入：" + token)
    return problems


def debug_seed_weekdays_problems(sources: dict[str, str]) -> list[str]:
    """合成课表覆盖周一到周日，教室全部用内置楼栋名，整学期扫描 0 未匹配。"""
    code = strip_comments(sources.get(DEBUG_SEED, ""))
    problems: list[str] = []
    days = {int(value) for value in re.findall(r"\bskxq\s*=\s*(\d+)", code)}
    if days != set(range(1, 8)):
        problems.append("DebugScheduleSeed 的 skxq 应覆盖 1–7（每个星期都有课），实际：%s" % sorted(days))
    for room in ("BX-202", "M-305", "H-110", "SY-101"):
        if '"%s"' % room not in code:
            problems.append("DebugScheduleSeed 缺少内置楼栋教室：" + room)
    if "CourseMetaStore(" not in code or ".save(DEMO_TERM" not in code:
        problems.append("DebugScheduleSeed 没有写合成 CourseMetaStore 学分元数据")
    return problems


def debug_seed_boundary_problems(sources: dict[str, str]) -> list[str]:
    """演示夹具不得写真实凭据/联网/自动值守，也不得假装签到或真实登录。"""
    code = strip_comments(sources.get(DEBUG_SEED, ""))
    problems: list[str] = []
    for token in ("CredentialVault", "LoginTransaction", "CampusSession", "DebugSignFailureInjection"):
        if token in code:
            problems.append("DebugScheduleSeed 越过演示边界引用了真实登录/签到组件：" + token)
    if re.search(r"dutyEnabled\s*=\s*true", code):
        problems.append("DebugScheduleSeed 不能打开 dutyEnabled=true：演示夹具不得启动自动值守")
    if re.search(r"https?://", code):
        problems.append("DebugScheduleSeed 不能包含网络地址：演示夹具必须离线合成")
    return problems


def parity_isolation_problems(sources: dict[str, str]) -> list[str]:
    """打包源码集（main / debug / release）零引用对拍夹具类名。"""
    problems: list[str] = []
    for rel, raw in sorted(_packaged_sources(sources).items()):
        code = _code(rel, raw)
        for name in PARITY_CLASSES:
            if name in code:
                problems.append("%s 被 %s 引用：对拍夹具只能留在 androidTest" % (name, rel))
    return problems


# ---------------------------------------------------------------- 三、调试指令与入口


def command_wiring_problems(sources: dict[str, str]) -> list[str]:
    """DebugIntentCommands 新增 seed_demo，且解析仍先过 debugBuild 守卫。"""
    code = strip_comments(sources.get(COMMANDS, ""))
    problems: list[str] = []
    if 'const val ACTION_SEED_DEMO = "seed_demo"' not in code:
        problems.append('DebugIntentCommands 缺少 ACTION_SEED_DEMO = "seed_demo"')
    if "data object SeedDemo : DebugIntentCommand" not in code:
        problems.append("DebugIntentCommand 缺少 SeedDemo 动作")
    body = _fun_body(code, "fun parse(")
    if not body:
        problems.append("找不到 DebugIntentCommands.parse")
        return problems
    if not re.match(r"\{\s*if\s*\(\s*!\s*debugBuild\s*\)\s*return\s+null", body):
        problems.append("DebugIntentCommands.parse 没有把 debugBuild 守卫放在解析入口")
    branch = "ACTION_SEED_DEMO -> DebugIntentCommand.SeedDemo"
    if branch not in body:
        problems.append("DebugIntentCommands.parse 缺少 seed_demo 分支：SeedDemo 不可达")
    elif body.find("if (!debugBuild) return null") > body.find(branch):
        problems.append("seed_demo 解析分支跑到 debugBuild 守卫之前：release 也能解析")
    return problems


def main_activity_seed_problems(sources: dict[str, str]) -> list[str]:
    """MainActivity 在 handleDebugCommand 同步写演示数据；onNewIntent 时 recreate 重读状态。"""
    code = strip_comments(sources.get(MAIN, ""))
    problems: list[str] = []
    handler = _fun_body(code, "private fun handleDebugCommand(")
    if not handler:
        problems.append("找不到 handleDebugCommand：seed_demo 没有处理落点")
        return problems
    branch = _branch_body(handler, "DebugIntentCommand.SeedDemo ->")
    if not branch:
        problems.append("handleDebugCommand 缺少 DebugIntentCommand.SeedDemo 分支")
        return problems
    if "DebugScheduleSeed.seed(applicationContext)" not in branch:
        problems.append("SeedDemo 分支没有调用 DebugScheduleSeed.seed(applicationContext)")
    if "launchDebugCommand" in branch:
        problems.append("SeedDemo 分支用了异步 launchDebugCommand：onCreate 会先读到未写入的旧状态")
    if 'AcceptanceLog.event("demo_seeded")' not in branch:
        problems.append("SeedDemo 成功时没有写 demo_seeded 验收事件")
    if "functionGuideStore.clearPending()" not in branch:
        problems.append("SeedDemo 没有清理待播放功能引导：壳层会被引导层盖住")
    if "if (createCompleted) recreate()" not in branch:
        problems.append("SeedDemo 在已运行 Activity（onNewIntent）里没有 recreate() 重载演示状态")
    if "private var createCompleted = false" not in code or "createCompleted = true" not in code:
        problems.append("MainActivity 缺少 createCompleted 生命周期标记，无法区分 onCreate / onNewIntent")
    return problems


# ---------------------------------------------------------------- 四、control-mingda 同步


def control_seed_demo_problems(sources: dict[str, str]) -> list[str]:
    script = sources.get(SCRIPT, "")
    problems: list[str] = []
    if 'SEED_DEMO_ACTION = "seed_demo"' not in script:
        problems.append('control-mingda 缺少 SEED_DEMO_ACTION = "seed_demo"')
    if not re.search(r'sub\.add_parser\(\s*"seed-demo"', script):
        problems.append("control-mingda 没有注册 seed-demo 子命令")
    if 'ACTIVITY = "%s"' % SCRIPT_ACTIVITY not in script:
        problems.append("control-mingda 的 ACTIVITY 不是 " + SCRIPT_ACTIVITY)
    if "def cmd_seed_demo(" not in script:
        problems.append("control-mingda 缺少 cmd_seed_demo 实现")
    if '"今日课表", "首页"' not in script:
        problems.append("control-mingda seed-demo 没有等待壳层文案 今日课表 / 首页")
    if "EXTRA_ACTION, SEED_DEMO_ACTION" not in script:
        problems.append("control-mingda seed-demo 没有通过 EXTRA_ACTION 派发 seed_demo")
    return problems


def control_assert_no_crash_problems(sources: dict[str, str]) -> list[str]:
    script = sources.get(SCRIPT, "")
    problems: list[str] = []
    if not re.search(r'sub\.add_parser\(\s*"assert-no-crash"', script):
        problems.append("control-mingda 没有注册 assert-no-crash 子命令")
    if "def scan_crash_log(" not in script:
        problems.append("control-mingda 缺少 scan_crash_log 判定函数")
    if "def cmd_assert_no_crash(" not in script:
        problems.append("control-mingda 缺少 cmd_assert_no_crash 实现")
    if '"FATAL EXCEPTION"' not in script:
        problems.append("control-mingda assert-no-crash 没有检查 FATAL EXCEPTION")
    if '"AndroidRuntime"' not in script:
        problems.append("control-mingda assert-no-crash 没有检查 AndroidRuntime 致命错误")
    return problems


RULES = [
    GuardRule(
        name="DebugScheduleSeed 只能在 debug 与 release 源码集",
        check=seed_split_problems,
        bad_sample=lambda: _with(_sources(), MAIN_SEED, read(DEBUG_SEED)),
        expected="main",
    ),
    GuardRule(
        name="DebugScheduleSeed debug 实现自带 BuildConfig.DEBUG 守卫",
        check=debug_seed_guard_problems,
        bad_sample=lambda: _with(
            _sources(),
            DEBUG_SEED,
            read(DEBUG_SEED).replace("        if (!BuildConfig.DEBUG) return false\n", "", 1),
        ),
        expected="BuildConfig.DEBUG",
    ),
    GuardRule(
        name="DebugScheduleSeed release 实现是返回 false 的空实现",
        check=release_seed_noop_problems,
        bad_sample=lambda: _with(
            _sources(),
            RELEASE_SEED,
            read(RELEASE_SEED).replace("= false", "= true", 1),
        ),
        expected="false",
    ),
    GuardRule(
        name="DebugScheduleSeed release 实现不含演示常量",
        check=release_seed_clean_problems,
        bad_sample=lambda: _with(
            _sources(),
            RELEASE_SEED,
            read(RELEASE_SEED).replace(
                "object DebugScheduleSeed {",
                'object DebugScheduleSeed {\n    const val DEMO_TERM = "演示"\n',
                1,
            ),
        ),
        expected="DEMO_",
    ),
    GuardRule(
        name="DebugScheduleSeed 写入合成身份与已验证登录位",
        check=debug_seed_prefs_problems,
        bad_sample=lambda: _with(
            _sources(),
            DEBUG_SEED,
            read(DEBUG_SEED).replace("prefs.loginVerified = true", "prefs.loginVerified = false", 1),
        ),
        expected="loginVerified",
    ),
    GuardRule(
        name="DebugScheduleSeed 课表覆盖周一到周日且用内置教室",
        check=debug_seed_weekdays_problems,
        bad_sample=lambda: _with(
            _sources(),
            DEBUG_SEED,
            read(DEBUG_SEED).replace("skxq = 7", "skxq = 5", 1),
        ),
        expected="skxq",
    ),
    GuardRule(
        name="DebugScheduleSeed 守住离线合成与不写凭据边界",
        check=debug_seed_boundary_problems,
        bad_sample=lambda: _with(
            _sources(),
            DEBUG_SEED,
            read(DEBUG_SEED).replace(
                "        val prefs = UiPreferences(app)",
                "        val vault = CredentialVault(app)\n        val prefs = UiPreferences(app)",
                1,
            ),
        ),
        expected="CredentialVault",
    ),
    GuardRule(
        name="打包源码集零引用对拍夹具",
        check=parity_isolation_problems,
        bad_sample=lambda: _with(
            _sources(),
            DEBUG_SEED,
            read(DEBUG_SEED) + "\nval leak = ParityFixture\n",
        ),
        expected="ParityFixture",
    ),
    GuardRule(
        name="DebugIntentCommands 注册 seed_demo 且保留 debugBuild 入口守卫",
        check=command_wiring_problems,
        bad_sample=lambda: _with(
            _sources(),
            COMMANDS,
            read(COMMANDS).replace("            ACTION_SEED_DEMO -> DebugIntentCommand.SeedDemo\n", "", 1),
        ),
        expected="SeedDemo",
    ),
    GuardRule(
        name="seed_demo 解析不能绕过 debugBuild 守卫",
        check=command_wiring_problems,
        bad_sample=lambda: _with(
            _sources(),
            COMMANDS,
            read(COMMANDS).replace("        if (!debugBuild) return null\n", "", 1),
        ),
        expected="debugBuild",
    ),
    GuardRule(
        name="MainActivity 同步处理 SeedDemo 并在运行时重建",
        check=main_activity_seed_problems,
        bad_sample=lambda: _with(
            _sources(),
            MAIN,
            read(MAIN).replace("                    if (createCompleted) recreate()\n", "", 1),
        ),
        expected="recreate",
    ),
    GuardRule(
        name="SeedDemo 不能在 onCreate 前异步写入",
        check=main_activity_seed_problems,
        bad_sample=lambda: _with(
            _sources(),
            MAIN,
            read(MAIN).replace(
                "                if (DebugScheduleSeed.seed(applicationContext)) {",
                "                launchDebugCommand { }\n                if (DebugScheduleSeed.seed(applicationContext)) {",
                1,
            ),
        ),
        expected="launchDebugCommand",
    ),
    GuardRule(
        name="control-mingda 同步 seed-demo 子命令",
        check=control_seed_demo_problems,
        bad_sample=lambda: _with(
            _sources(),
            SCRIPT,
            read(SCRIPT).replace('"seed-demo"', '"demo-seed"'),
        ),
        expected="seed-demo",
    ),
    GuardRule(
        name="control-mingda 提供 assert-no-crash 致命日志判定",
        check=control_assert_no_crash_problems,
        bad_sample=lambda: _with(
            _sources(),
            SCRIPT,
            read(SCRIPT).replace('"FATAL EXCEPTION"', '"FATAL_ERROR"', 1),
        ),
        expected="FATAL EXCEPTION",
    ),
]


def test_演示夹具与seed_demo契约都成立():
    problems = run_rules(RULES, _sources())
    assert problems == [], "\n".join(problems)


def test_每条演示夹具契约都有会红的坏样本():
    assert_all_rules_red(RULES)


def test_扫描文件都存在():
    for rel in (DEBUG_SEED, RELEASE_SEED, COMMANDS, MAIN, SCRIPT):
        assert (REPO / rel).is_file(), rel + " 不在扫描集合里"
