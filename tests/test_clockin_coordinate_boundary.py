# -*- coding: utf-8 -*-
"""晚打卡坐标边界守门（#355）。

为什么需要它
    晚打卡提交的是 `gcj02` 坐标，课堂提交的是原始 WGS-84；两套基准混用不会编译报错，
    只会在真机上以「签到不在范围」的形式失败。另有一条更隐蔽的错法：为了省事把课堂的
    `BuildingRegistry` / `CampusMap` 教学楼坐标直接拿来当晚打卡提交点 —— 那些点是
    教室坐标，不是校园围栏点。

三条规则
    1. `:core-clockin` 与 `:core-campus` 的 `fence` 包不得引用课堂楼栋坐标源
       （`BuildingRegistry` / `CampusMap` / `RoomRegistry`）。
    2. 这两个包不得出现已知教学楼的 WGS-84 坐标字面量。
    3. `CampusFence.DATUM` 必须是 `gcj02`。

红证明（CODING_STANDARDS 第 1 条）
    每条规则都喂一段真实源码改动后的坏样本；`assert_all_rules_red` 遍历同一张规则表。
"""
from __future__ import annotations

import re
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules
from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
CLOCKIN_MAIN = REPO / "android/core-clockin/src/main/kotlin"
FENCE_MAIN = REPO / "android/core-campus/src/main/kotlin/edu/swun/aci/campus/fence"
FENCE_FILE = FENCE_MAIN / "CampusFence.kt"

# 课堂链路的坐标源：出现即说明晚打卡在复用教室坐标。
TEACHING_COORD_SOURCE = re.compile(
    r"\bedu\.swun\.aci\.signer\.(BuildingRegistry|CampusMap|RoomRegistry)\b"
    r"|\b(BuildingRegistry|CampusMap|RoomRegistry)\s*\."
)

# 已知教学楼 WGS-84 坐标（`CampusMap.points` 的原始值）。晚打卡只用 gcj02 围栏点。
TEACHING_COORD_LITERALS = (
    "30.5656219",  # 明德楼
    "103.9691558",
    "30.565329",   # 慧智楼
    "103.968814",
    "30.5660859",  # 博学楼
    "103.9718406",
)


def _main_files() -> list[Path]:
    files: list[Path] = []
    for root in (CLOCKIN_MAIN, FENCE_MAIN):
        if root.is_dir():
            files.extend(
                path
                for path in root.rglob("*.kt")
                if "build" not in path.relative_to(root).parts
            )
    return sorted(files)


def _relative(path: Path) -> str:
    return path.relative_to(REPO).as_posix()


def teaching_source_violations(source: str, filename: str = "<source>") -> list[str]:
    code = strip_comments(source)
    problems: list[str] = []
    for match in TEACHING_COORD_SOURCE.finditer(code):
        line = code.count("\n", 0, match.start()) + 1
        problems.append(
            "%s:%d 晚打卡不得引用课堂楼栋坐标源 %s"
            % (filename, line, match.group(0))
        )
    return problems


def teaching_literal_violations(source: str, filename: str = "<source>") -> list[str]:
    code = strip_comments(source)
    problems: list[str] = []
    for literal in TEACHING_COORD_LITERALS:
        if literal in code:
            line = code.count("\n", 0, code.index(literal)) + 1
            problems.append(
                "%s:%d 晚打卡不得复用课堂教学楼坐标字面量 %s"
                % (filename, line, literal)
            )
    return problems


DATUM = re.compile(r"const\s+val\s+DATUM\s*:\s*String\s*=\s*\"([^\"]*)\"")


def datum_violations(source: str, filename: str = "<source>") -> list[str]:
    code = strip_comments(source)
    match = DATUM.search(code)
    if match is None:
        return ["%s 缺少 CampusFence.DATUM 声明" % filename]
    if match.group(1) != "gcj02":
        line = code.count("\n", 0, match.start()) + 1
        return [
            "%s:%d 晚打卡提交基准必须是 gcj02，实际为 %s"
            % (filename, line, match.group(1))
        ]
    return []


RULES = [
    GuardRule(
        name="不得引用课堂楼栋坐标源",
        check=lambda sample: teaching_source_violations(
            sample[0], sample[1]
        ),
        bad_sample=lambda: (
            _fence_source()
            + '\nprivate fun leak() = edu.swun.aci.signer.BuildingRegistry.match("BX-101")\n',
            "CampusFence.kt",
        ),
        expected="课堂楼栋坐标源",
    ),
    GuardRule(
        name="不得复用教学楼坐标字面量",
        check=lambda sample: teaching_literal_violations(sample[0], sample[1]),
        bad_sample=lambda: (
            _fence_source() + "\nprivate val leak = 30.5656219\n",
            "CampusFence.kt",
        ),
        expected="课堂教学楼坐标字面量",
    ),
    GuardRule(
        name="提交基准必须是 gcj02",
        check=lambda sample: datum_violations(sample[0], sample[1]),
        bad_sample=lambda: (
            DATUM.sub('const val DATUM: String = "wgs84"', _fence_source()),
            "CampusFence.kt",
        ),
        expected="必须是 gcj02",
    ),
]


def _fence_source() -> str:
    return FENCE_FILE.read_text(encoding="utf-8")


def test_晚打卡源码不复用课堂楼栋坐标():
    problems: list[str] = []
    for path in _main_files():
        source = path.read_text(encoding="utf-8")
        name = _relative(path)
        problems.extend(teaching_source_violations(source, name))
        problems.extend(teaching_literal_violations(source, name))
    problems.extend(datum_violations(_fence_source(), _relative(FENCE_FILE)))
    assert problems == [], "晚打卡坐标边界被破坏：\n" + "\n".join(problems)


def test_扫描集合不是空的():
    files = _main_files()
    names = {path.name for path in files}
    assert "LateCheckInModels.kt" in names, names
    assert "CampusFence.kt" in names, names


def test_每条规则都能变红():
    assert_all_rules_red(RULES)
