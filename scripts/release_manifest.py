#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把版本配置和发布公告收成更新清单与发布页标题、正文。

公告记录是手机说明和发布页正文的唯一来源。标签必须是 v 加 versionName。
公告缺失、正文为空、标签对不上时直接失败，不写出清单。
"""
from __future__ import annotations

import hashlib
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

_VERSION_CODE = re.compile(r"versionCode\s*=\s*(\d+)")
_VERSION_NAME = re.compile(r'versionName\s*=\s*"([^"]*)"')


def _without_comments(text: str) -> str:
    """去掉 // 与块注释，保留字符串里的 //，避免说明里的旧版本号被当成口径。"""
    out: list[str] = []
    index = 0
    length = len(text)
    while index < length:
        if text.startswith("/*", index):
            end = text.find("*/", index + 2)
            end = length if end == -1 else end + 2
            out.append("\n" * text.count("\n", index, end))
            index = end
            continue
        if text.startswith("//", index):
            newline = text.find("\n", index)
            index = length if newline == -1 else newline
            continue
        if text[index] == '"':
            end = index + 1
            while end < length and text[end] != '"':
                end += 2 if text[end] == "\\" else 1
            end = min(end + 1, length)
            out.append(text[index:end])
            index = end
            continue
        out.append(text[index])
        index += 1
    return "".join(out)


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
    apk_name = "hehe-mingda-v%s.apk" % version_name
    return {
        "versionCode": version_code,
        "versionName": version_name,
        "notes": body,
        "pageUrl": "https://github.com/%s/releases/tag/%s" % (REPO_SLUG, tag),
        "title": title,
        "apkName": apk_name,
        "apkUrl": "https://github.com/%s/releases/download/%s/%s"
        % (REPO_SLUG, tag, apk_name),
        "mirrorApkUrls": [],
    }


def compute_file_sha256_and_size(path: Path) -> tuple[str, int]:
    """流式计算文件 SHA-256（64 位小写十六进制）和字节数。"""
    digest = hashlib.sha256()
    total = 0
    with path.open("rb") as handle:
        while True:
            chunk = handle.read(65536)
            if not chunk:
                break
            digest.update(chunk)
            total += len(chunk)
    return digest.hexdigest().lower(), total


def write_release_outputs(
    out_dir: Path,
    gradle_text: str,
    announcement_text: str,
    tag: str,
    apk_path: Path | None = None,
) -> str:
    """写出更新清单和发布页正文。两者的说明都是公告正文，返回发布页标题。"""
    prepared = assemble_release(gradle_text, announcement_text, tag)
    out_dir.mkdir(parents=True, exist_ok=True)
    manifest: dict = {
        "versionCode": prepared["versionCode"],
        "versionName": prepared["versionName"],
        "notes": prepared["notes"],
        "pageUrl": prepared["pageUrl"],
        "apkUrl": prepared["apkUrl"],
        "mirrorApkUrls": prepared["mirrorApkUrls"],
    }
    if apk_path is not None and apk_path.is_file():
        sha256_hex, apk_size = compute_file_sha256_and_size(apk_path)
        manifest["sha256"] = sha256_hex
        manifest["apkSize"] = apk_size
    (out_dir / "latest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )
    (out_dir / "release-body.txt").write_text(prepared["notes"], encoding="utf-8")
    return prepared["title"]


def copy_release_apk(src: Path, dst: Path) -> None:
    if not src.is_file():
        raise SystemExit("未找到正式签名 APK: %s" % (src,))
    dst.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(src, dst)


def read_announcement(path: Path) -> str:
    if not path.is_file():
        raise SystemExit("缺少发布公告")
    return path.read_text(encoding="utf-8")


def main() -> None:
    gradle_text = GRADLE_PATH.read_text(encoding="utf-8")
    announcement_text = read_announcement(ANNOUNCEMENT_PATH)
    tag = os.environ.get("GITHUB_REF_NAME", "")
    prepared_name = "hehe-mingda-v%s.apk" % tag[1:]
    apk_dst = OUT_DIR / prepared_name
    copy_release_apk(
        Path("android/app/build/outputs/apk/release/app-release.apk"),
        apk_dst,
    )
    title = write_release_outputs(OUT_DIR, gradle_text, announcement_text, tag, apk_path=apk_dst)
    prepared = {"title": title, "apkName": prepared_name}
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
