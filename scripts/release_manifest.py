#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把版本配置和发布公告收成更新清单与发布页标题、正文。

公告记录是手机说明和发布页正文的唯一来源。标签必须是 v 加 versionName。
公告缺失、正文为空、标签对不上时直接失败，不写出清单。
"""
from __future__ import annotations

import json
import os
import re
import shutil
import sys
from pathlib import Path

ANNOUNCEMENT_PATH = Path("release/announcement.json")
GRADLE_PATH = Path("android/app/build.gradle.kts")
OUT_DIR = Path("release-dist")
REPO_SLUG = "a-RunShine/hehe-mingda"

_BLOCK_COMMENT = re.compile(r"/\*.*?\*/", re.S)
_VERSION_CODE = re.compile(r"versionCode\s*=\s*(\d+)")
_VERSION_NAME = re.compile(r'versionName\s*=\s*"([^"]*)"')


def _without_comments(text: str) -> str:
    """去掉 // 与块注释，避免说明里的旧版本号被当成这次发布的口径。"""
    text = _BLOCK_COMMENT.sub("", text)
    return "\n".join(line.split("//", 1)[0] for line in text.splitlines())


def assemble_release(gradle_text: str, announcement_text: str, tag: str) -> dict:
    """从版本配置和公告原文得到清单字段。失败原因各不相同，用 SystemExit 带出来。"""
    code = _without_comments(gradle_text)
    codes = _VERSION_CODE.findall(code)
    names = _VERSION_NAME.findall(code)
    if len(codes) != 1:
        raise SystemExit("版本配置里 versionCode 不是恰好一次")
    if len(names) != 1:
        raise SystemExit("版本配置里 versionName 不是恰好一次")
    version_code = int(codes[0])
    version_name = names[0]
    try:
        record = json.loads(announcement_text)
    except json.JSONDecodeError as exc:
        raise SystemExit("发布公告不是合法 JSON") from exc
    if not isinstance(record, dict):
        raise SystemExit("发布公告必须是标题和正文")
    title = record.get("title")
    body = record.get("body")
    if not isinstance(title, str) or title.strip() == "":
        raise SystemExit("发布公告标题为空")
    if not isinstance(body, str) or body.strip() == "":
        raise SystemExit("发布公告正文为空")
    if tag != "v" + version_name:
        raise SystemExit("标签 %s 与 versionName %s 不一致" % (tag, version_name))
    return {
        "versionCode": version_code,
        "versionName": version_name,
        "notes": body,
        "pageUrl": "https://github.com/%s/releases/tag/%s" % (REPO_SLUG, tag),
        "title": title,
        "apkName": "hehe-mingda-v%s.apk" % version_name,
    }


def read_announcement(path: Path) -> str:
    if not path.is_file():
        raise SystemExit("缺少发布公告")
    return path.read_text(encoding="utf-8")


def main() -> None:
    gradle_text = GRADLE_PATH.read_text(encoding="utf-8")
    announcement_text = read_announcement(ANNOUNCEMENT_PATH)
    tag = os.environ.get("GITHUB_REF_NAME", "")
    prepared = assemble_release(gradle_text, announcement_text, tag)
    OUT_DIR.mkdir(exist_ok=True)
    manifest = {
        "versionCode": prepared["versionCode"],
        "versionName": prepared["versionName"],
        "notes": prepared["notes"],
        "pageUrl": prepared["pageUrl"],
    }
    (OUT_DIR / "latest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )
    (OUT_DIR / "release-body.txt").write_text(prepared["notes"], encoding="utf-8")
    apk_src = Path("android/app/build/outputs/apk/release/app-release.apk")
    if not apk_src.is_file():
        raise SystemExit("未找到正式签名 APK: %s" % (apk_src,))
    shutil.copy2(apk_src, OUT_DIR / prepared["apkName"])
    github_output = os.environ.get("GITHUB_OUTPUT")
    if github_output:
        with open(github_output, "a", encoding="utf-8") as handle:
            handle.write("title=%s\n" % prepared["title"])
    print("Prepared %s and latest.json" % prepared["apkName"])


if __name__ == "__main__":
    try:
        main()
    except BrokenPipeError:
        sys.exit(0)
