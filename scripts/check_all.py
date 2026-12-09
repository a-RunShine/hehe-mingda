#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""公开仓库统一检查入口：凭据守门 + 结尾换行 + 源码结构单测。

用法:
    python scripts/check_all.py            # 全部检查
    python scripts/check_all.py --fast     # 跳过 pytest，只跑静态守门（提交前用）
"""
from __future__ import annotations

import argparse
import subprocess
import sys
import time
from pathlib import Path

for _stream in (sys.stdout, sys.stderr):
    try:
        _stream.reconfigure(encoding="utf-8", errors="replace")
    except (AttributeError, ValueError):
        pass

REPO = Path(__file__).resolve().parent.parent
PY = sys.executable


class Step:
    def __init__(self, name: str, argv: list[str], fast_ok: bool = True):
        self.name = name
        self.argv = argv
        self.fast_ok = fast_ok


def build_steps() -> list[Step]:
    return [
        Step("源码守门", [PY, "-m", "pytest", "tests", "-q"], fast_ok=False),
        Step("公开凭据守门", [PY, str(REPO / "scripts" / "check_public_secrets.py"), str(REPO)]),
        Step("文档链接", [PY, str(REPO / "scripts" / "check_docs_links.py")]),
        Step("结尾换行", [PY, str(REPO / "scripts" / "check_eof_newlines.py")]),
    ]


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="运行公开仓库本地守门检查")
    parser.add_argument("--fast", action="store_true", help="跳过 pytest，只跑静态守门")
    args = parser.parse_args(argv)

    failed = False
    t0 = time.monotonic()
    for step in build_steps():
        if args.fast and not step.fast_ok:
            print(f"[SKIP] {step.name:<12} --fast 跳过")
            continue
        start = time.monotonic()
        proc = subprocess.run(step.argv, cwd=str(REPO))
        elapsed = time.monotonic() - start
        if proc.returncode == 0:
            print(f"[OK  ] {step.name:<12} {elapsed:5.1f}s")
        else:
            print(f"[FAIL] {step.name:<12} {elapsed:5.1f}s (exit {proc.returncode})")
            failed = True

    total = time.monotonic() - t0
    print(f"\n总耗时 {total:.1f}s")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
