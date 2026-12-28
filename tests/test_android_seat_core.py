# -*- coding: utf-8 -*-
"""图书馆座位（Issue #107 阶段 1）的模块边界、只读边界与文档同步守门。

守什么
    1. `:core-seat` 独立于校园四站枚举与 6 个认证 Cookie 名单，不引用 `CampusSite` /
       `AuthSessionCookies` / `CampusSession`，也不出现 `removeAllCookies`。
    2. 阶段 1 只读：App 侧与只读适配器不出现 `SeatWritePort` / `SeatAutomation` 实现、
       POST、输出流或写接口路径；写操作只在 `SeatApi.kt` 留接口。
    3. 座位偏好独立存储：App 侧座位适配器不碰 `SignerConfig` / `DataStore` / `UiPreferences`，
       存储文件名是 `seat_preferences`。
    4. 新模块接入 `settings.gradle.kts`、`scripts/check_all.py` 与 CI。
    5. 文档同步：ADR-0019、GLOSSARY 术语、代码地图与 verify 技能 feature 文件。

每条规则都有坏样本红证明（CODING_STANDARDS 第 1 条）。
"""
from __future__ import annotations

import re
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules
from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
ANDROID = REPO / "android"
CORE_SEAT = ANDROID / "core-seat" / "src" / "main" / "kotlin"
APP_SEAT = ANDROID / "app" / "src" / "main" / "kotlin" / "edu" / "swun" / "aci" / "app" / "seat"
UI_SEAT = ANDROID / "app" / "src" / "main" / "kotlin" / "edu" / "swun" / "aci" / "app" / "ui" / "seat"
ADR = REPO / "docs" / "adr" / "0019-library-seat-core-module-and-chaoxing-session.md"
CODE_MAP = REPO / "docs" / "agents" / "android-code-map.md"
GLOSSARY = REPO / "GLOSSARY.md"
FEATURE = REPO / ".claude" / "skills" / "verify-mingda" / "features" / "library-seat.md"
FEATURES_README = REPO / ".claude" / "skills" / "verify-mingda" / "features" / "README.md"
CHECK_ALL = REPO / "scripts" / "check_all.py"
ANDROID_CI = REPO / ".github" / "workflows" / "android-ci.yml"
RELEASE_CI = REPO / ".github" / "workflows" / "release.yml"
SETTINGS = ANDROID / "settings.gradle.kts"


def _sources(root: Path) -> dict[str, str]:
    if not root.is_dir():
        return {}
    return {
        path.relative_to(REPO).as_posix(): path.read_text(encoding="utf-8")
        for path in sorted(root.rglob("*.kt"))
    }


def _sample() -> dict:
    return {
        "core": _sources(CORE_SEAT),
        "app_seat": _sources(APP_SEAT),
        "ui_seat": _sources(UI_SEAT),
        "adr": ADR.read_text(encoding="utf-8"),
        "code_map": CODE_MAP.read_text(encoding="utf-8"),
        "glossary": GLOSSARY.read_text(encoding="utf-8"),
        "feature": FEATURE.read_text(encoding="utf-8"),
        "features_readme": FEATURES_README.read_text(encoding="utf-8"),
        "check_all": CHECK_ALL.read_text(encoding="utf-8"),
        "android_ci": ANDROID_CI.read_text(encoding="utf-8"),
        "release_ci": RELEASE_CI.read_text(encoding="utf-8"),
        "settings": SETTINGS.read_text(encoding="utf-8"),
    }


def _nonempty(sample: dict, key: str) -> list[str]:
    if not sample.get(key):
        return [f"{key} 一个源码文件都没扫到"]
    return []


# ---------------------------------------------------------------------------
# 规则
# ---------------------------------------------------------------------------

_FORBIDDEN_IN_CORE = ("CampusSite", "AuthSessionCookies", "CampusSession", "removeAllCookies")


def _core_independence(sample: dict) -> list[str]:
    problems = _nonempty(sample, "core")
    for name, source in sample["core"].items():
        code = strip_comments(source)
        for needle in _FORBIDDEN_IN_CORE:
            if needle in code:
                problems.append(f"{name} 引用了校园会话概念 {needle}：超星会话必须独立")
    return problems


_WRITE_USE_RE = re.compile(
    r"\bSeatWritePort\b|\bSeatAutomation\b|requestMethod\s*=\s*\"POST\"|doOutput\s*=\s*true|\.outputStream\b"
)
_WRITE_PATH_RE = re.compile(r"/(?:reserve|submit|cancel|sign|checkin|checkout)\b", re.I)


def _stage1_readonly(sample: dict) -> list[str]:
    problems = _nonempty(sample, "app_seat") + _nonempty(sample, "ui_seat") + _nonempty(sample, "core")
    for group in ("app_seat", "ui_seat"):
        for name, source in sample[group].items():
            code = strip_comments(source)
            if _WRITE_USE_RE.search(code):
                problems.append(f"{name} 在阶段 1 使用了写接口 / 写 HTTP：只允许只读查询")
    for name, source in sample["core"].items():
        if not name.endswith("ChaoxingSeatReadAdapter.kt"):
            continue
        code = strip_comments(source)
        if _WRITE_USE_RE.search(code):
            problems.append(f"{name} 出现写 HTTP：只读适配器不得有 POST / 输出流")
        if _WRITE_PATH_RE.search(code):
            problems.append(f"{name} 出现写接口路径：阶段 1 只保留只读 GET")
    return problems


def _preferences_isolated(sample: dict) -> list[str]:
    problems = _nonempty(sample, "app_seat")
    for name, source in sample["app_seat"].items():
        code = strip_comments(source)
        for needle in ("SignerConfig", "DataStore", "UiPreferences"):
            if needle in code:
                problems.append(f"{name} 引用了 {needle}：座位偏好必须独立存储")
    port = sample["app_seat"].get(
        "android/app/src/main/kotlin/edu/swun/aci/app/seat/SharedPreferencesSeatPort.kt",
        "",
    )
    if '"seat_preferences"' not in port:
        problems.append("SharedPreferencesSeatPort 没有使用独立文件 seat_preferences")
    return problems


def _module_wired(sample: dict) -> list[str]:
    problems = []
    if 'include(":core-seat")' not in strip_comments(sample["settings"]):
        problems.append("settings.gradle.kts 没有 include(\":core-seat\")")
    if ":core-seat:test" not in sample["check_all"]:
        problems.append("scripts/check_all.py 没有运行 :core-seat:test")
    if ":core-seat:test" not in sample["android_ci"]:
        problems.append("android-ci.yml 没有运行 :core-seat:test")
    if ":core-seat:test" not in sample["release_ci"]:
        problems.append("release.yml 没有运行 :core-seat:test")
    return problems


def _docs_sync(sample: dict) -> list[str]:
    problems = []
    if "SeatDesk" not in sample["adr"] or "超星" not in sample["adr"]:
        problems.append("ADR-0019 缺少 SeatDesk / 超星独立会话决策")
    if "core-seat" not in sample["code_map"] or "SeatDesk" not in sample["code_map"]:
        problems.append("android-code-map 缺少图书馆座位 / core-seat 导航")
    for term in ("(LibrarySeat)", "(ChaoxingSession)", "(SeatPreferences)", "(SeatPlan)"):
        if term not in sample["glossary"]:
            problems.append(f"GLOSSARY 缺少术语 {term}")
    if "图书馆座位" not in sample["glossary"] or "九个入口" not in sample["glossary"]:
        problems.append("GLOSSARY ReleaseVisibleEntry 没有同步九个入口")
    if "library-seat.md" not in sample["features_readme"]:
        problems.append("verify 技能 README 没有索引 library-seat.md")
    if "## Sub-features" not in sample["feature"] or "library-seat-preview" not in sample["feature"]:
        problems.append("verify 技能 library-seat.md 缺少子功能结构")
    return problems


def _endpoint_contract(sample: dict) -> list[str]:
    problems = _nonempty(sample, "core")
    adapter = sample["core"].get(
        "android/core-seat/src/main/kotlin/edu/swun/aci/seat/ChaoxingSeatReadAdapter.kt",
        "",
    )
    code = strip_comments(adapter)
    if "/data/apps/seat/getusedtimes" not in code:
        problems.append("只读适配器没有使用真实路径 /data/apps/seat/getusedtimes")
    if "/data/apps/seat/seat/getusedtimes" in code:
        problems.append("只读适配器仍带多余的 /seat/ 路径层")
    if "seatgrid" in code.lower():
        problems.append("只读适配器仍把 seatgrid 当作占用状态来源")
    cookies = sample["core"].get(
        "android/core-seat/src/main/kotlin/edu/swun/aci/seat/ChaoxingCookies.kt",
        "",
    )
    cookies_code = strip_comments(cookies)
    if "/data/apps/seat/getusedtimes" not in cookies_code:
        problems.append("Cookie 枚举地址没有使用真实 getusedtimes 路径")
    if "/data/apps/seat/seat/" in cookies_code:
        problems.append("Cookie 枚举地址仍带多余的 /seat/ 路径层")
    return problems


RULES = [
    GuardRule(
        name="core-seat 独立于校园四站与六 Cookie 名单",
        check=_core_independence,
        bad_sample=lambda: _inject_core("import edu.swun.aci.signer.session.CampusSite"),
        expected="CampusSite",
    ),
    GuardRule(
        name="阶段 1 只读：不实现写接口或 POST",
        check=_stage1_readonly,
        bad_sample=lambda: _inject_app_seat("requestMethod = \"POST\""),
        expected="写 HTTP",
    ),
    GuardRule(
        name="座位偏好独立存储",
        check=_preferences_isolated,
        bad_sample=lambda: _inject_app_seat("import edu.swun.aci.signer.SignerConfig"),
        expected="SignerConfig",
    ),
    GuardRule(
        name="core-seat 接入 settings / check_all / CI",
        check=_module_wired,
        bad_sample=lambda: _drop_core_seat_wiring(),
        expected=":core-seat:test",
    ),
    GuardRule(
        name="ADR / 术语 / 代码地图 / verify feature 同步",
        check=_docs_sync,
        bad_sample=lambda: _drop_docs_sync(),
        expected="ADR-0019",
    ),
    GuardRule(
        name="getusedtimes 使用真实路径且不回退 seatgrid",
        check=_endpoint_contract,
        bad_sample=lambda: _wrong_usedtimes_path(),
        expected="多余的 /seat/",
    ),
]


def _inject_core(line: str) -> dict:
    sample = _sample()
    name = next(iter(sample["core"]))
    source = sample["core"][name]
    marker = source.index("\n", source.index("package ")) + 1
    sample["core"][name] = source[:marker] + "\n" + line + "\n" + source[marker:]
    return sample


def _inject_app_seat(line: str) -> dict:
    sample = _sample()
    name = "android/app/src/main/kotlin/edu/swun/aci/app/seat/SeatRuntime.kt"
    source = sample["app_seat"][name]
    marker = source.index("\n", source.index("package ")) + 1
    sample["app_seat"][name] = source[:marker] + "\n" + line + "\n" + source[marker:]
    return sample


def _drop_core_seat_wiring() -> dict:
    sample = _sample()
    sample["check_all"] = sample["check_all"].replace(":core-seat:test", ":app:test")
    assert ":core-seat:test" not in sample["check_all"]
    return sample


def _drop_docs_sync() -> dict:
    sample = _sample()
    sample["adr"] = sample["adr"].replace("SeatDesk", "SeatApi")
    assert "SeatDesk" not in sample["adr"]
    return sample


def _wrong_usedtimes_path() -> dict:
    sample = _sample()
    name = "android/core-seat/src/main/kotlin/edu/swun/aci/seat/ChaoxingSeatReadAdapter.kt"
    source = sample["core"][name]
    drifted = source.replace(
        'const val USED_TIMES: String = "$BASE/data/apps/seat/getusedtimes"',
        'const val USED_TIMES: String = "$BASE/data/apps/seat/seat/getusedtimes"',
        1,
    )
    assert drifted != source
    sample["core"][name] = drifted
    return sample


def test_seat_guards_pass_on_real_sources():
    problems = run_rules(RULES, _sample())
    assert problems == [], "\n".join(problems)


def test_every_seat_rule_has_red_proof():
    assert_all_rules_red(RULES)
