#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""静态结尾换行守门：新建或受控工程配置 / Android 源码必须以 `\\n` 结尾。

为什么要有它
    Slice 1 首轮评审同时抓到 Gradle（`build.gradle.kts` / `libs.versions.toml`）和多个
    Kotlin 文件缺结尾换行（`\\ No newline at end of file`）。没有自动化守门，这类细节只能靠
    reviewer 肉眼逐文件挑出来。

范围设计（只守「原本已经全绿」的受控面）
    历史遗留 Python / 抓包样本（`tools/signer.py`、`samples/jw/*`）存在部分未补换行的旧文件，
    因此只守护目前 100% 干净且持续新增的工程面：
    - `android/` 下的 `.kt` / `.kts` / `.toml`
    - `.github/workflows/` 下的 `.yml` / `.yaml`
    - `tests/fixtures/contract/` 下的 `.json`

    只查 `git ls-files` 已跟踪文件（与 `check_no_secrets.py` 同口径）。
    必须自证会红：`--self-test` 与单测向临时文件注入缺尾换行的文本，断言确实报出。
"""
from __future__ import annotations

import argparse
import subprocess
import sys
import tempfile
from pathlib import Path

for _stream in (sys.stdout, sys.stderr):
    try:
        _stream.reconfigure(encoding="utf-8", errors="replace")
    except (AttributeError, ValueError):
        pass

REPO = Path(__file__).resolve().parent.parent

TARGET_RULES: tuple[tuple[str, tuple[str, ...]], ...] = (
    ("android/", (".kt", ".kts", ".toml")),
    (".github/workflows/", (".yml", ".yaml")),
    ("tests/fixtures/contract/", (".json",)),
)


def is_guarded_path(rel_posix: str) -> bool:
    """该仓库相对路径是否在尾换行守护范围内。"""
    norm = rel_posix.replace("\\", "/")
    return any(norm.startswith(prefix) and norm.endswith(exts) for prefix, exts in TARGET_RULES)


def tracked_guarded_files(root: Path = REPO) -> list[Path]:
    """返回 git ls-files 中落入守护范围且磁盘存在的文件。"""
    proc = subprocess.run(
        ["git", "ls-files", "-z"],
        cwd=str(root),
        capture_output=True,
    )
    if proc.returncode != 0:
        raise RuntimeError("git ls-files 失败：%s" % (proc.stderr.decode("utf-8", "replace"),))
    out: list[Path] = []
    for raw in proc.stdout.split(b"\x00"):
        if not raw:
            continue
        rel = raw.decode("utf-8", "surrogateescape")
        if not is_guarded_path(rel):
            continue
        candidate = root / rel
        if candidate.is_file():
            out.append(candidate)
    return sorted(out)


def find_missing_eof_newlines(paths: list[Path], root: Path = REPO) -> list[str]:
    """检查给定文件中非空但末尾缺少 `\\n` 的路径（返回相对路径列表）。"""
    missing: list[str] = []
    for path in paths:
        data = path.read_bytes()
        if data and not data.endswith(b"\n"):
            try:
                rel = path.resolve().relative_to(root.resolve()).as_posix()
            except ValueError:
                rel = str(path)
            missing.append(rel)
    return missing


def self_test() -> int:
    """用真实临时文件自证守门会红（CODING_STANDARDS.md #1）。"""
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        bad = root / "android" / "Bad.kt"
        good = root / "android" / "Good.kt"
        bad.parent.mkdir(parents=True, exist_ok=True)
        bad.write_bytes(b"package test\nclass Bad")
        good.write_bytes(b"package test\nclass Good\n")
        problems = find_missing_eof_newlines([bad, good], root=root)
        if problems != ["android/Bad.kt"]:
            print("SELF-TEST FAIL: 期望仅报 android/Bad.kt，实际=%r" % (problems,))
            return 1
    print("SELF-TEST OK: 缺尾换行样本被正确捕获")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="检查 Android/CI/契约文件结尾换行")
    parser.add_argument("--self-test", action="store_true", help="运行内置红证明")
    args = parser.parse_args(argv)

    if args.self_test:
        return self_test()

    files = tracked_guarded_files(REPO)
    if not files:
        print("FAIL: 受控集合为空（git ls-files 未命中任何受守文件）")
        return 1
    problems = find_missing_eof_newlines(files, REPO)
    if problems:
        print("以下 %d 个文件缺少结尾换行（\\n）：" % len(problems))
        for item in problems:
            print("  " + item)
        return 1
    print("OK: 已检查 %d 个文件，结尾换行完整" % len(files))
    return 0


if __name__ == "__main__":
    sys.exit(main())
