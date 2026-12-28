#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""公开仓库统一检查入口：凭据守门 + 结尾换行 + 源码结构单测（可选 Gradle 单测）。

用法:
    python scripts/check_all.py            # 全部 Python 守门
    python scripts/check_all.py --fast     # 跳过 pytest，只跑静态守门（提交前用）
    python scripts/check_all.py --gradle   # 跑完守门后自动选 JDK 17/SDK 跑四模块 Gradle 单测
"""
from __future__ import annotations

import argparse
import os
import re
import shutil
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


def gradle_env(repo: Path) -> dict[str, str]:
    """为 Gradle 8.11.x 准备兼容环境：自动选 JDK 17/21 并在新 worktree 补全 ANDROID_HOME。"""
    env = dict(os.environ)
    java_home = env.get("JAVA_HOME", "")
    need_jdk = not java_home
    if not need_jdk:
        m = re.search(r"(?:jdk|temurin|zulu|openjdk)[@-]?(\d+)", java_home, re.IGNORECASE)
        if m and int(m.group(1)) >= 25:
            need_jdk = True
    if need_jdk and Path("/usr/libexec/java_home").exists():
        for ver in ("17", "21"):
            probe = subprocess.run(
                ["/usr/libexec/java_home", "-v", ver],
                capture_output=True,
                text=True,
            )
            if probe.returncode == 0 and probe.stdout.strip():
                env["JAVA_HOME"] = probe.stdout.strip()
                break
    local_props = repo / "android" / "local.properties"
    if not env.get("ANDROID_HOME") and not env.get("ANDROID_SDK_ROOT") and not local_props.exists():
        for candidate in (Path.home() / "Library" / "Android" / "sdk", Path.home() / "Android" / "Sdk"):
            if candidate.is_dir():
                env["ANDROID_HOME"] = str(candidate)
                break
    return env


def build_steps(with_gradle: bool = False) -> list[Step]:
    steps = [
        Step("源码守门", [PY, "-m", "pytest", "tests", "-q"], fast_ok=False),
        Step("公开凭据守门", [PY, str(REPO / "scripts" / "check_public_secrets.py"), str(REPO)]),
        Step("文档链接", [PY, str(REPO / "scripts" / "check_docs_links.py")]),
        Step("文档路径", [PY, str(REPO / "scripts" / "check_docs_refs.py")]),
        Step("结尾换行", [PY, str(REPO / "scripts" / "check_eof_newlines.py")]),
    ]
    if with_gradle and shutil.which("gradle"):
        steps.append(
            Step(
                "Android单测",
                [
                    "gradle",
                    "-p",
                    str(REPO / "android"),
                    ":core-signer:test",
                    ":core-campus:test",
                    ":core-clockin:test",
                    ":core-seat:test",
                    ":app:testDebugUnitTest",
                ],
                fast_ok=False,
            )
        )
    return steps


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="运行公开仓库本地守门检查")
    parser.add_argument("--fast", action="store_true", help="跳过 pytest，只跑静态守门")
    parser.add_argument("--gradle", action="store_true", help="追加运行四模块 Gradle 单测（自动探测 JDK 17 与 SDK）")
    args = parser.parse_args(argv)

    failed = False
    t0 = time.monotonic()
    for step in build_steps(with_gradle=args.gradle):
        if args.fast and not step.fast_ok:
            print(f"[SKIP] {step.name:<12} --fast 跳过")
            continue
        start = time.monotonic()
        env = gradle_env(REPO) if step.argv[0] == "gradle" else None
        proc = subprocess.run(step.argv, cwd=str(REPO), env=env)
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
