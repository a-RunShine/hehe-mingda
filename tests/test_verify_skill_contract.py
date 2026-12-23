# -*- coding: utf-8 -*-
"""verify-mingda 技能契约守门。

守什么
    1. `features/*.md` 的固定结构：H1 标题 + 引导段 + 顺序固定的四个 H2，
       且 `Driving it with control-mingda` 以 `Preconditions:` 开头。
    2. 每个 feature 的 Sub-features 至少有一个短 ID，所有 ID 全局唯一；
       每个 feature 文件都出现在 `features/README.md` 的索引里。
    3. `control-mingda` 的包名、组件名、intent extras 与仓库真源同步：
       `android/app/build.gradle.kts`（applicationId / debug 后缀 / namespace）、
       `MainActivity.kt`、`DebugIntentCommand.kt`、`AppIdentity.kt`。
       （不锁死 subcommand 或 debug action 的闭集：并行新增动作不触发假红。）

每条规则登记成 `GuardRule`，坏样本由 `assert_all_rules_red` 逐一证明会红。
"""
from __future__ import annotations

import re
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules

REPO = Path(__file__).resolve().parent.parent
SKILL_DIR = REPO / ".claude" / "skills" / "verify-mingda"
SKILL_MD = SKILL_DIR / "SKILL.md"
FEATURES_DIR = SKILL_DIR / "features"
FEATURES_README = FEATURES_DIR / "README.md"
CONTROL = SKILL_DIR / "scripts" / "control-mingda"
GRADLE = REPO / "android" / "app" / "build.gradle.kts"
MAIN_ACTIVITY = (
    REPO
    / "android"
    / "app"
    / "src"
    / "main"
    / "kotlin"
    / "edu"
    / "swun"
    / "aci"
    / "app"
    / "MainActivity.kt"
)
DEBUG_INTENT = (
    REPO
    / "android"
    / "app"
    / "src"
    / "main"
    / "kotlin"
    / "edu"
    / "swun"
    / "aci"
    / "app"
    / "data"
    / "DebugIntentCommand.kt"
)
APP_IDENTITY = (
    REPO
    / "android"
    / "app"
    / "src"
    / "main"
    / "kotlin"
    / "edu"
    / "swun"
    / "aci"
    / "app"
    / "AppIdentity.kt"
)
HOME_QUICK_DOCK = (
    REPO
    / "android"
    / "core-clockin"
    / "src"
    / "main"
    / "kotlin"
    / "edu"
    / "swun"
    / "aci"
    / "clockin"
    / "home"
    / "HomeQuickDock.kt"
)
HOME_FEATURE_FILE = "home-duty-late-checkin.md"

EXPECTED_H2 = [
    "Sub-features",
    "How to get to it (user POV)",
    "Driving it with control-mingda",
    "Gotchas",
]
FEATURE_ID_RE = re.compile(r"^[a-z0-9][a-z0-9-]*$")


def _read(path: Path) -> str:
    assert path.is_file(), "找不到 %s" % path
    return path.read_text(encoding="utf-8")


def _sample() -> dict:
    return {
        "gradle": _read(GRADLE),
        "main_activity": _read(MAIN_ACTIVITY),
        "debug_intent": _read(DEBUG_INTENT),
        "app_identity": _read(APP_IDENTITY),
        "home_quick_dock": _read(HOME_QUICK_DOCK),
        "skill": _read(SKILL_MD),
        "control": _read(CONTROL),
        "features_readme": _read(FEATURES_README),
        "features": {
            path.name: path.read_text(encoding="utf-8")
            for path in sorted(FEATURES_DIR.glob("*.md"))
            if path.name != "README.md"
        },
    }


def _replace_once(text: str, old: str, new: str) -> str:
    assert old in text, "坏样本锚点不存在：%r" % (old,)
    return text.replace(old, new, 1)


def _constant(source: str, name: str) -> str:
    match = re.search(
        r"^\s*(?:(?:const\s+)?val\s+|var\s+)?"
        + re.escape(name)
        + r'\s*(?::\s*String\s*)?=\s*"([^"]*)"',
        source,
        re.M,
    )
    return match.group(1) if match else ""


def _gradle_identity(gradle: str) -> tuple[str, str, str]:
    code = re.sub(r"//[^\n]*", "", gradle)
    app_id = re.search(r'applicationId\s*=\s*"([^"]*)"', code)
    suffix = re.search(r'applicationIdSuffix\s*=\s*"([^"]*)"', code)
    namespace = re.search(r'namespace\s*=\s*"([^"]*)"', code)
    return (
        app_id.group(1) if app_id else "",
        suffix.group(1) if suffix else "",
        namespace.group(1) if namespace else "",
    )


# ---------------------------------------------------------------------------
# Feature file contract
# ---------------------------------------------------------------------------

def _structure_problems(sample: dict) -> list[str]:
    problems: list[str] = []
    features = sample.get("features", {})
    if not features:
        return ["features/ 下没有任何 feature 文件"]
    for name, text in sorted(features.items()):
        lines = text.splitlines()
        if not lines or not lines[0].startswith("# "):
            problems.append("%s: 缺少 H1 标题" % name)
        h2 = re.findall(r"^## (.+?)\s*$", text, re.M)
        if h2 != EXPECTED_H2:
            problems.append("%s: H2 章节应为 %s，实际 %s" % (name, EXPECTED_H2, h2))
        first_h2 = text.find("\n## ")
        intro = text.splitlines()[1:first_h2] if first_h2 > 0 else []
        if not "".join(intro).strip():
            problems.append("%s: H1 与第一个 H2 之间缺少引导段" % name)
        driving = re.search(
            r"^## Driving it with control-mingda\s*$(.*?)^## ", text, re.M | re.S
        )
        if driving is None or "Preconditions:" not in driving.group(1):
            problems.append("%s: Driving 章节缺少 Preconditions:" % name)
    return problems


def _feature_ids(text: str) -> list[str]:
    section = re.search(r"^## Sub-features\s*$(.*?)^## ", text, re.M | re.S)
    if section is None:
        return []
    ids: list[str] = []
    for line in section.group(1).splitlines():
        match = re.match(r"^- `([^`]+)`", line)
        if match:
            ids.append(match.group(1))
    return ids


def _id_problems(sample: dict) -> list[str]:
    problems: list[str] = []
    seen: dict[str, str] = {}
    for name, text in sorted(sample.get("features", {}).items()):
        ids = _feature_ids(text)
        if not ids:
            problems.append("%s: Sub-features 没有任何短 ID" % name)
        for feature_id in ids:
            if not FEATURE_ID_RE.match(feature_id):
                problems.append("%s: feature ID %r 不是 kebab-case" % (name, feature_id))
            if feature_id in seen and seen[feature_id] != name:
                problems.append(
                    "feature ID %r 重复：%s 与 %s 都使用了它"
                    % (feature_id, seen[feature_id], name)
                )
            else:
                seen[feature_id] = name
    return problems


def _readme_problems(sample: dict) -> list[str]:
    problems: list[str] = []
    readme = sample.get("features_readme", "")
    links = re.findall(r"\]\(\./([^)\s]+\.md)\)", readme)
    features = sample.get("features", {})
    for name in sorted(features):
        if name not in links:
            problems.append("features/README.md 缺少 feature 索引链接：%s" % name)
    for link in links:
        if link not in features:
            problems.append("features/README.md 指向不存在的 feature 文件：%s" % link)
    return problems


# ---------------------------------------------------------------------------
# control-mingda constants sync
# ---------------------------------------------------------------------------

def _package_problems(sample: dict) -> list[str]:
    app_id, suffix, _ = _gradle_identity(sample.get("gradle", ""))
    expected_package = app_id + suffix
    got = _constant(sample.get("control", ""), "PACKAGE")
    if not app_id or not suffix:
        return ["build.gradle.kts 缺少 applicationId 或 applicationIdSuffix"]
    if got != expected_package:
        return [
            "control-mingda PACKAGE 应为 %r（applicationId + debug 后缀），实际 %r"
            % (expected_package, got)
        ]
    return []


def _component_problems(sample: dict) -> list[str]:
    app_id, suffix, namespace = _gradle_identity(sample.get("gradle", ""))
    expected_package = app_id + suffix
    expected_activity = "%s/%s.MainActivity" % (expected_package, namespace)
    control = sample.get("control", "")
    got_activity = _constant(control, "ACTIVITY")
    problems: list[str] = []
    if got_activity != expected_activity:
        problems.append(
            "control-mingda ACTIVITY 应为 %r，实际 %r" % (expected_activity, got_activity)
        )
    package_line = re.search(r"^package\s+([\w.]+)", sample.get("main_activity", ""), re.M)
    got_namespace = package_line.group(1) if package_line else ""
    if got_namespace != namespace:
        problems.append(
            "MainActivity.kt 的 package %r 与 build.gradle.kts namespace %r 不一致"
            % (got_namespace, namespace)
        )
    return problems


def _extra_problems(sample: dict) -> list[str]:
    problems: list[str] = []
    debug_intent = sample.get("debug_intent", "")
    control = sample.get("control", "")
    for name in ("EXTRA_ACTION", "EXTRA_REASON"):
        expected = _constant(debug_intent, name)
        got = _constant(control, name)
        if not expected:
            problems.append("DebugIntentCommand.kt 缺少 %s" % name)
        elif got != expected:
            problems.append(
                "control-mingda %s 应为 %r（DebugIntentCommand.kt），实际 %r"
                % (name, expected, got)
            )
    return problems


def _display_name_problems(sample: dict) -> list[str]:
    problems: list[str] = []
    display_name = _constant(sample.get("app_identity", ""), "DISPLAY_NAME")
    if not display_name:
        return ["AppIdentity.kt 缺少 DISPLAY_NAME"]
    app_id, suffix, _ = _gradle_identity(sample.get("gradle", ""))
    debug_package = app_id + suffix
    if display_name not in sample.get("skill", ""):
        problems.append("SKILL.md 没有写 AppIdentity 显示名 %r" % display_name)
    if debug_package not in sample.get("skill", ""):
        problems.append("SKILL.md 没有写调试包名 %r" % debug_package)
    if display_name not in sample.get("control", ""):
        problems.append("control-mingda 没有写 AppIdentity 显示名 %r" % display_name)
    return problems


def _dock_labels(source: str) -> list[str]:
    return re.findall(r'\blabel\s*=\s*"([^"]+)"', source)


def _dock_sync_problems(sample: dict) -> list[str]:
    labels = _dock_labels(sample.get("home_quick_dock", ""))
    if not labels:
        return ["HomeQuickDock.kt 未解析到任何首页快捷入口 label"]
    home_doc = sample.get("features", {}).get(HOME_FEATURE_FILE, "")
    if not home_doc:
        return ["缺少 feature 文件：%s" % HOME_FEATURE_FILE]
    return [
        "%s 缺少 HomeQuickDock.kt 快捷入口标签：%s" % (HOME_FEATURE_FILE, label)
        for label in labels
        if label not in home_doc
    ]


RULES = [
    GuardRule(
        name="feature 四段结构与 Preconditions",
        check=_structure_problems,
        bad_sample=lambda: _structure_bad(),
        expected="Gotchas",
    ),
    GuardRule(
        name="feature ID 全局唯一",
        check=_id_problems,
        bad_sample=lambda: _id_bad(),
        expected="重复",
    ),
    GuardRule(
        name="README 索引覆盖全部 feature 文件",
        check=_readme_problems,
        bad_sample=lambda: _readme_bad(),
        expected="README",
    ),
    GuardRule(
        name="control-mingda PACKAGE 同步 build.gradle.kts",
        check=_package_problems,
        bad_sample=lambda: _control_bad(
            "PACKAGE", _constant(_sample()["control"], "PACKAGE"), "com.hehe.mingda"
        ),
        expected="PACKAGE",
    ),
    GuardRule(
        name="control-mingda ACTIVITY 同步 namespace",
        check=_component_problems,
        bad_sample=lambda: _control_bad(
            "ACTIVITY",
            _constant(_sample()["control"], "ACTIVITY"),
            "com.hehe.mingda.debug/edu.swun.aci.old.MainActivity",
        ),
        expected="ACTIVITY",
    ),
    GuardRule(
        name="control-mingda intent extras 同步 DebugIntentCommand.kt",
        check=_extra_problems,
        bad_sample=lambda: _control_bad(
            "EXTRA_ACTION", _constant(_sample()["control"], "EXTRA_ACTION"), "old.EXTRA"
        ),
        expected="EXTRA_ACTION",
    ),
    GuardRule(
        name="显示名与包名同步 AppIdentity.kt / SKILL.md",
        check=_display_name_problems,
        bad_sample=lambda: _display_bad(),
        expected="显示名",
    ),
    GuardRule(
        name="首页快捷入口标签同步 HomeQuickDock.kt",
        check=_dock_sync_problems,
        bad_sample=lambda: _dock_bad(),
        expected="期末考试",
    ),
]


def _structure_bad() -> dict:
    sample = _sample()
    first = sorted(sample["features"])[0]
    sample["features"][first] = _replace_once(
        sample["features"][first], "## Gotchas", "## Gotcha"
    )
    return sample


def _id_bad() -> dict:
    sample = _sample()
    names = sorted(sample["features"])
    assert len(names) >= 2, "需要至少两个 feature 文件才能构造 ID 重复样本"
    first_id = _feature_ids(sample["features"][names[0]])[0]
    other = names[1]
    text = sample["features"][other]
    replaced, count = re.subn(
        r"^- `[^`]+`", "- `%s`" % first_id, text, count=1, flags=re.M
    )
    assert count == 1, "第二个 feature 文件缺少 Sub-features 列表项"
    sample["features"][other] = replaced
    return sample


def _readme_bad() -> dict:
    sample = _sample()
    first = sorted(sample["features"])[0]
    lines = [
        line
        for line in sample["features_readme"].splitlines()
        if "./%s" % first not in line
    ]
    sample["features_readme"] = "\n".join(lines) + "\n"
    return sample


def _control_bad(name: str, old: str, new: str) -> dict:
    sample = _sample()
    sample["control"] = _replace_once(
        sample["control"], '%s = "%s"' % (name, old), '%s = "%s"' % (name, new)
    )
    return sample


def _display_bad() -> dict:
    sample = _sample()
    old = _constant(sample["app_identity"], "DISPLAY_NAME")
    assert old, "AppIdentity 缺少 DISPLAY_NAME 锚点"
    sample["app_identity"] = _replace_once(
        sample["app_identity"], 'DISPLAY_NAME = "%s"' % old, 'DISPLAY_NAME = "旧名"'
    )
    return sample


def _dock_bad() -> dict:
    sample = _sample()
    doc = sample["features"][HOME_FEATURE_FILE]
    assert "期末考试" in doc, "%s 缺少锚点「期末考试」" % HOME_FEATURE_FILE
    sample["features"][HOME_FEATURE_FILE] = doc.replace("期末考试", "")
    return sample


# ---------------------------------------------------------------------------
# 正向契约 + 红证明
# ---------------------------------------------------------------------------

def test_features_follow_contract():
    problems = run_rules(RULES[:3], _sample())
    assert problems == [], "\n".join(problems)


def test_control_mingda_constants_match_repo_sources():
    problems = run_rules(RULES[3:7], _sample())
    assert problems == [], "\n".join(problems)


def test_home_quick_dock_labels_documented():
    problems = run_rules(RULES[7:], _sample())
    assert problems == [], "\n".join(problems)


def test_every_rule_has_red_proof():
    assert_all_rules_red(RULES)
