#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""安装本地 git 钩子：提交前自动跑静态守门，推送前跑全量守门与 Android 单测。"""
from __future__ import annotations

import argparse
import stat
import subprocess
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
MARKER = "# >>> hehe-mingda guardrails >>>"

PRE_COMMIT = f'''#!/usr/bin/env python
# -*- coding: utf-8 -*-
{MARKER}
import subprocess
import sys
from pathlib import Path

top = subprocess.run(["git", "rev-parse", "--show-toplevel"],
                     capture_output=True, text=True).stdout.strip()
repo = Path(top) if top else Path(__file__).resolve().parents[2]
r = subprocess.run([sys.executable, str(repo / "scripts" / "check_all.py"), "--fast"], cwd=str(repo))
sys.exit(r.returncode)
'''

PRE_PUSH = f'''#!/usr/bin/env python
# -*- coding: utf-8 -*-
{MARKER}
import shutil
import subprocess
import sys
from pathlib import Path

top = subprocess.run(["git", "rev-parse", "--show-toplevel"],
                     capture_output=True, text=True).stdout.strip()
repo = Path(top) if top else Path(__file__).resolve().parents[2]

r = subprocess.run([sys.executable, str(repo / "scripts" / "check_all.py")], cwd=str(repo))
if r.returncode != 0:
    sys.exit(r.returncode)

if shutil.which("gradle"):
    g = subprocess.run(
        ["gradle", "-p", str(repo / "android"), ":core-signer:test", ":core-campus:test", ":core-clockin:test", ":app:testDebugUnitTest"],
        cwd=str(repo),
    )
    sys.exit(g.returncode)
sys.exit(0)
'''


def _hooks_dir(repo: Path) -> Path:
    proc = subprocess.run(["git", "rev-parse", "--git-common-dir"], cwd=str(repo), capture_output=True, text=True)
    common = proc.stdout.strip() or ".git"
    p = Path(common)
    if not p.is_absolute():
        p = repo / p
    return p / "hooks"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="安装或卸载 hehe-mingda 本地 git 钩子")
    parser.add_argument("--uninstall", action="store_true", help="卸载已安装的钩子")
    args = parser.parse_args(argv)

    hooks_dir = _hooks_dir(REPO)
    hooks_dir.mkdir(parents=True, exist_ok=True)
    targets = {"pre-commit": PRE_COMMIT, "pre-push": PRE_PUSH}

    for name, content in targets.items():
        path = hooks_dir / name
        if args.uninstall:
            if path.exists() and MARKER in path.read_text(encoding="utf-8", errors="replace"):
                path.unlink()
                print(f"已卸载 {path}")
            continue
        path.write_text(content, encoding="utf-8")
        path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)
        print(f"已安装 {path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
