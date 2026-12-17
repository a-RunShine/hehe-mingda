# -*- coding: utf-8 -*-
"""正式包演示数据扫描守门与 CI 工作流契约的红/绿自证单测。

守三件事：
  1. `scripts/check_release_apk.py` 能拦住带 `DebugScheduleSeed` 演示数据的包，
     干净包不误伤，空包/非 APK 不会被当成「已经扫过」；
  2. `android-ci.yml` 真的会在 CI 编译 release 包并运行这条扫描，且不再在
     PR 分支的代码上跑 `check_pr_body.py`；
  3. `pr-body.yml` 只检出 base 提交、从只读事件载荷读正文且不做 shell 插值、
     不用 `pull_request_target`；自测包装脚本在导入期假通过时会红。

每条正向断言旁边都有注入坏样本的红证明（CODING_STANDARDS 第 1 条）。
跑法：python -m pytest tests/test_ci_guardrails.py -q
"""
from __future__ import annotations

import io
import re
import sys
import zipfile
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules

REPO = Path(__file__).resolve().parent.parent
SCRIPTS = REPO / "scripts"
if str(SCRIPTS) not in sys.path:
    sys.path.insert(0, str(SCRIPTS))

from check_release_apk import (  # noqa: E402
    DEMO_MARKERS,
    apk_marker_problems,
    check_apk_bytes,
    dex_entry_problems,
    scan_apk,
)
from run_pr_body_selftest import check_output  # noqa: E402

ANDROID_CI = REPO / ".github" / "workflows" / "android-ci.yml"
PR_BODY = REPO / ".github" / "workflows" / "pr-body.yml"
PR_BODY_SELFTEST = REPO / ".github" / "workflows" / "pr-body-selftest.yml"
RELEASE_APK = REPO / "android" / "app" / "build" / "outputs" / "apk" / "release" / "app-release-unsigned.apk"
DEBUG_APK = REPO / "android" / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"


def _zip(entries: dict[str, bytes]) -> bytes:
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as archive:
        for name, data in entries.items():
            archive.writestr(name, data)
    return buf.getvalue()


# ---------------------------------------------------------------------------
# 一、release APK 演示数据扫描
# ---------------------------------------------------------------------------

def test_合成脏包能扫出演示标记():
    raw = _zip({"classes.dex": b"\x00DEMO-MATH\x00"})
    problems = check_apk_bytes(raw)
    assert any("DEMO-MATH" in item and "classes.dex" in item for item in problems), problems


def test_UTF16资源表里的中文演示标记也能扫出():
    raw = _zip({"resources.arsc": b"res" + "演示同学".encode("utf-16-le")})
    problems = check_apk_bytes(raw)
    assert any("演示同学" in item and "resources.arsc" in item for item in problems), problems


def test_全部演示标记都能被扫出():
    entries = {"classes.dex": "\n".join(DEMO_MARKERS).encode("utf-8")}
    found = apk_marker_problems(entries)
    assert len(found) == len(DEMO_MARKERS), found


def test_干净包通过():
    raw = _zip({"classes.dex": b"edu/swun/aci/app/MainActivity"})
    assert check_apk_bytes(raw) == []


def test_空包不能被当成已扫描():
    problems = dex_entry_problems({})
    assert any("空的" in item for item in problems), problems


def test_没有dex的zip不能被当成安装包():
    problems = dex_entry_problems({"AndroidManifest.xml": b"manifest"})
    assert any(".dex" in item for item in problems), problems


def test_非zip文件会报错而不是静默通过(tmp_path):
    bad = tmp_path / "not-an-apk.apk"
    bad.write_bytes(b"not a zip")
    problems = scan_apk(bad)
    assert any("合法" in item for item in problems), problems
    assert scan_apk(tmp_path / "missing.apk"), "不存在的 APK 不能算通过"


def test_release_apk干净且debug_apk能扫出演示数据():
    """本地已有编译产物时的真实红灯证明；CI 在 release 构建后直接执行扫描脚本。"""
    if not RELEASE_APK.is_file():
        return
    assert scan_apk(RELEASE_APK) == [], scan_apk(RELEASE_APK)
    if DEBUG_APK.is_file():
        problems = scan_apk(DEBUG_APK)
        assert any("DEMO-" in item or "演示" in item for item in problems), (
            "调试包本该带演示数据，扫描器却没扫出任何演示标记：%s" % problems
        )


# ---------------------------------------------------------------------------
# 二、CI 工作流契约
# ---------------------------------------------------------------------------

def _yaml_code(workflow: str) -> str:
    """去掉 YAML 注释行：说明里提到被禁用的写法不算真的用了它。"""
    return "\n".join(
        line for line in workflow.splitlines() if not line.lstrip().startswith("#")
    )


def android_ci_problems(workflow: str) -> list[str]:
    workflow = _yaml_code(workflow)
    problems: list[str] = []
    if "gradle :app:assembleRelease" not in workflow:
        problems.append("android-ci 没有编译 release APK，无法在 CI 扫描正式包")
    if "scripts/check_release_apk.py" not in workflow:
        problems.append("android-ci 没有运行 release APK 演示数据扫描")
    if workflow.find("check_release_apk.py") < workflow.find("assembleRelease"):
        problems.append("演示数据扫描跑在 assembleRelease 之前：它扫不到新编出的包")
    if "check_pr_body.py" in workflow:
        problems.append("android-ci 仍在 PR 代码上运行 check_pr_body.py：应改用独立 pr-body 工作流")
    return problems


def pr_body_workflow_problems(workflow: str) -> list[str]:
    workflow = _yaml_code(workflow)
    problems: list[str] = []
    if "pull_request_target" in workflow:
        problems.append("PR 正文工作流不能使用 pull_request_target")
    if "ref: ${{ github.event.pull_request.base.sha }}" not in workflow:
        problems.append("PR 正文工作流没有检出 base 提交（github.event.pull_request.base.sha）")
    if "persist-credentials: false" not in workflow:
        problems.append("PR 正文工作流没有关闭 persist-credentials")
    for event in ("opened", "edited", "synchronize", "reopened"):
        if event not in workflow:
            problems.append("PR 正文工作流缺少触发事件 " + event)
    if re.search(r"PR_BODY:\s*\$\{\{\s*github\.event\.pull_request\.body", workflow):
        problems.append("PR 正文通过 env 插值传入，应落到临时文件交给脚本")
    if "$GITHUB_EVENT_PATH" not in workflow or "jq -r '.pull_request.body" not in workflow:
        problems.append("PR 正文没有从只读事件载荷落到临时文件")
    if "scripts/check_pr_body.py" not in workflow:
        problems.append("PR 正文工作流没有调用 check_pr_body.py")
    return problems


def selftest_workflow_problems(workflow: str) -> list[str]:
    workflow = _yaml_code(workflow)
    problems: list[str] = []
    for path in ("scripts/check_pr_body.py", "tests/test_check_pr_body.py"):
        if path not in workflow:
            problems.append("自测工作流 paths 没覆盖 " + path)
    if "python scripts/run_pr_body_selftest.py" not in workflow:
        problems.append("自测工作流没有运行包装脚本（无测试也会假通过的漏洞）")
    return problems


def _workflow_sample() -> dict[str, str]:
    return {
        "android-ci": ANDROID_CI.read_text(encoding="utf-8"),
        "pr-body": PR_BODY.read_text(encoding="utf-8"),
        "pr-body-selftest": PR_BODY_SELFTEST.read_text(encoding="utf-8"),
    }


def _with(sample: dict[str, str], key: str, text: str) -> dict[str, str]:
    return {**sample, key: text}


def _android_ci_without_assemble_release() -> str:
    workflow = _workflow_sample()["android-ci"]
    stripped = workflow.replace("gradle :app:assembleRelease --stacktrace", "")
    assert stripped != workflow
    return stripped


CI_RULES = [
    GuardRule(
        name="android-ci 编译 release 并扫描正式包演示数据",
        check=lambda s: android_ci_problems(s["android-ci"]),
        bad_sample=lambda: _with(_workflow_sample(), "android-ci", _android_ci_without_assemble_release()),
        expected="没有编译 release",
    ),
    GuardRule(
        name="android-ci 扫描步骤在 release 编译之后",
        check=lambda s: android_ci_problems(s["android-ci"]),
        bad_sample=lambda: _with(
            _workflow_sample(),
            "android-ci",
            # 保留 assembleRelease 字样但挪到扫描之后：只有顺序判据能抓到。
            _workflow_sample()["android-ci"].replace(
                "gradle :app:assembleRelease --stacktrace", "echo placeholder"
            )
            + "\n      - name: 太晚的 release 构建\n        run: gradle :app:assembleRelease --stacktrace\n",
        ),
        expected="之前",
    ),
    GuardRule(
        name="android-ci 不再执行 PR 正文检查（防止在 PR 代码上跑）",
        check=lambda s: android_ci_problems(s["android-ci"]),
        bad_sample=lambda: _with(
            _workflow_sample(),
            "android-ci",
            _workflow_sample()["android-ci"] + "\n      - run: python scripts/check_pr_body.py\n",
        ),
        expected="check_pr_body.py",
    ),
    GuardRule(
        name="PR 正文工作流检出 base 提交",
        check=lambda s: pr_body_workflow_problems(s["pr-body"]),
        bad_sample=lambda: _with(
            _workflow_sample(),
            "pr-body",
            _workflow_sample()["pr-body"].replace(
                "ref: ${{ github.event.pull_request.base.sha }}", "ref: ${{ github.sha }}"
            ),
        ),
        expected="base.sha",
    ),
    GuardRule(
        name="PR 正文工作流禁用 pull_request_target",
        check=lambda s: pr_body_workflow_problems(s["pr-body"]),
        bad_sample=lambda: _with(
            _workflow_sample(),
            "pr-body",
            _workflow_sample()["pr-body"].replace("on:\n  pull_request:", "on:\n  pull_request_target:"),
        ),
        expected="pull_request_target",
    ),
    GuardRule(
        name="PR 正文工作流覆盖 edited 事件",
        check=lambda s: pr_body_workflow_problems(s["pr-body"]),
        bad_sample=lambda: _with(
            _workflow_sample(),
            "pr-body",
            _workflow_sample()["pr-body"].replace("types: [opened, edited, synchronize, reopened]", "types: [opened]"),
        ),
        expected="edited",
    ),
    GuardRule(
        name="PR 正文工作流不走 env 插值",
        check=lambda s: pr_body_workflow_problems(s["pr-body"]),
        bad_sample=lambda: _with(
            _workflow_sample(),
            "pr-body",
            _workflow_sample()["pr-body"].replace(
                "          jq -r '.pull_request.body // \"\"' \"$GITHUB_EVENT_PATH\" > \"$body\"\n",
                "",
            )
            + "        env:\n          PR_BODY: ${{ github.event.pull_request.body }}\n",
        ),
        expected="事件载荷",
    ),
    GuardRule(
        name="PR 正文自测工作流运行包装脚本",
        check=lambda s: selftest_workflow_problems(s["pr-body-selftest"]),
        bad_sample=lambda: _with(
            _workflow_sample(),
            "pr-body-selftest",
            _workflow_sample()["pr-body-selftest"].replace(
                "python scripts/run_pr_body_selftest.py", "pytest tests/test_check_pr_body.py"
            ),
        ),
        expected="包装脚本",
    ),
]


def test_CI工作流契约全部成立():
    assert run_rules(CI_RULES, _workflow_sample()) == []


def test_CI工作流契约的坏样本全红():
    assert_all_rules_red(CI_RULES)


def test_自测包装脚本会判红导入期假通过():
    assert check_output("", 0), "导入期 sys.exit(0) 的空输出不能算通过"
    assert check_output("no tests ran in 0.01s", 0), "没有收集到测试不能算通过"
    assert check_output("2 passed in 0.05s", 0) == []
    assert check_output("2 passed in 0.05s", 1), "退出码非 0 不能算通过"
