#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""PR 正文模板校验脚本自身的自测守卫（只跑 `tests/test_check_pr_body.py`）。

为什么需要它
    检查脚本被改坏、被改成导入期 `sys.exit(0)` 或恒返回通过时，CI 的 PR 正文检查
    可能静默变绿。改动 `scripts/check_pr_body.py`、它的单测或 PR 正文工作流时，跑这份
    单测；要求输出里出现 `N passed` 且没有 `no tests ran`，否则导入期直接退出也会被
    当成通过。

用法
    python scripts/run_pr_body_selftest.py
"""
from __future__ import annotations

import re
import subprocess
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
PASSED_RE = re.compile(r"(\d+) passed")


def check_output(output: str, returncode: int) -> list[str]:
    """除退出码外还核对 pytest 真跑了测试：导入期 sys.exit(0) 只会产出空输出。"""
    problems: list[str] = []
    if returncode != 0:
        problems.append("自测退出码非 0：%s" % returncode)
    if "no tests ran" in output:
        problems.append("自测没有收集到任何测试")
    match = PASSED_RE.search(output)
    if not match or int(match.group(1)) < 1:
        problems.append("自测输出缺少 `N passed`：可能一条测试都没跑")
    return problems


def main() -> int:
    proc = subprocess.run(
        [sys.executable, "-m", "pytest", "tests/test_check_pr_body.py", "-v"],
        cwd=str(REPO),
        capture_output=True,
        text=True,
    )
    output = (proc.stdout or "") + (proc.stderr or "")
    print(output)
    problems = check_output(output, proc.returncode)
    for item in problems:
        print("[FAIL] " + item, file=sys.stderr)
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
