#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""正式（release）安装包演示数据扫描守门。

为什么需要它
    PR #55 把调试版演示课表（`DebugScheduleSeed`）拆成 debug 实现 + release 空实现，
    但当时只靠本地 `assembleRelease` 后手工扫描 APK 验证；CI 只编 debug 包，演示数据
    一旦被误放回 `src/main` 或 release 源码集，编译照样成功、测试照样绿，直到用户
    装上正式包才暴露。这里直接扫描 CI 编出来的 release APK，把这条静默泄露挡住。

判据
    只认**演示数据标记**（合成课程代码、合成身份、演示学期名、演示种子写入事件、
    演示函数名），不认 `DebugScheduleSeed` / `seed_demo` / `ACTION_SEED_DEMO` 这些
    符号：release 空实现与 debug 指令常量本来就会进正式包，它们本身不写任何数据。

用法
    python scripts/check_release_apk.py <release.apk> [<release.apk> ...]
    退出码 0 = 干净；1 = 命中标记或没有可扫描的 APK；2 = 读取/参数错误。
"""
from __future__ import annotations

import argparse
import io
import sys
import zipfile
from pathlib import Path

# `DebugScheduleSeed` 里的合成数据标记：正式包任何一个字节都不该出现。
DEMO_MARKERS = (
    "DEMO-MATH",
    "DEMO-LIN",
    "DEMO-ENG",
    "DEMO-CS",
    "DEMO-PHY",
    "DEMO-PE",
    "DEMO-POL",
    "DEMO-LAB",
    "DEMO-ART",
    "DEMO-WORK",
    "演示同学",
    "演示班级",
    "演示教师",
    "演示课",
    "2026-2027学年 第1学期（演示）",
    "20230001",
    "demo_seeded",
    "demoSchedule",
    "demoCourseMeta",
    "demoCourse",
)


def zip_entries(raw: bytes) -> dict[str, bytes]:
    """读出 zip（APK）里的全部文件条目；不是合法 zip 时抛 ValueError。"""
    try:
        archive = zipfile.ZipFile(io.BytesIO(raw))
    except zipfile.BadZipFile as exc:
        raise ValueError("不是合法的 APK/zip 文件：%s" % exc) from exc
    with archive:
        return {
            info.filename: archive.read(info)
            for info in archive.infolist()
            if not info.is_dir()
        }


def apk_marker_problems(entries: dict[str, bytes]) -> list[str]:
    """返回安装包条目里命中的演示数据标记；DEX 是 UTF-8，资源表常见 UTF-16LE。"""
    problems: list[str] = []
    for entry, data in entries.items():
        for marker in DEMO_MARKERS:
            if marker.encode("utf-8") in data or marker.encode("utf-16-le") in data:
                problems.append("%s 出现在 %s" % (marker, entry))
    return problems


def dex_entry_problems(entries: dict[str, bytes]) -> list[str]:
    """扫描保底：至少要有 classes*.dex，防止空包或扫错文件被当成「干净」。"""
    if not entries:
        return ["APK 是空的，没有可扫描条目"]
    if not any(name.endswith(".dex") for name in entries):
        return ["APK 里没有任何 classes*.dex，可能不是应用安装包"]
    return []


def check_apk_bytes(raw: bytes) -> list[str]:
    """扫描一个 APK 的完整判定：结构保底 + 演示标记。"""
    entries = zip_entries(raw)
    return dex_entry_problems(entries) + apk_marker_problems(entries)


def scan_apk(path: Path) -> list[str]:
    try:
        raw = path.read_bytes()
    except OSError as exc:
        return ["无法读取 %s：%s" % (path, exc)]
    try:
        problems = check_apk_bytes(raw)
    except ValueError as exc:
        return ["%s：%s" % (path, exc)]
    return ["%s: %s" % (path.name, problem) for problem in problems]


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="扫描正式 APK 是否泄露调试版演示数据")
    parser.add_argument("apk", nargs="*", type=Path, help="要扫描的 release APK 路径")
    args = parser.parse_args(argv)
    if not args.apk:
        print("[FAIL] 没有给出要扫描的 release APK 路径", file=sys.stderr)
        return 1
    missing = [str(path) for path in args.apk if not path.is_file()]
    if missing:
        print("[FAIL] 找不到 release APK：%s" % ", ".join(missing), file=sys.stderr)
        return 1
    problems: list[str] = []
    for path in args.apk:
        problems.extend(scan_apk(path))
    if problems:
        for item in problems:
            print("[FAIL] %s" % item, file=sys.stderr)
        return 1
    print("OK: 正式包不含调试版演示数据（%s）" % ", ".join(path.name for path in args.apk))
    return 0


if __name__ == "__main__":
    sys.exit(main())
