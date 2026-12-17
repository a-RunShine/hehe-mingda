#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""文档仓库路径引用检查：扫描全部 Markdown（含 `.claude/` 与 `prototype/`），
校验反引号里的仓库文件路径在磁盘上真实存在。

支持的写法
    - 普通仓库相对路径：`tests/test_shared_assets.py`
    - 带符号后缀：`tests/test_android_source_contract.py::strip_comments`
    - 带行号后缀：`scripts/check_all.py:12`
    - 省略号/通配缩写：`android/app/.../ui/app/HomeScreen.kt`（按 glob 展开）
"""
from __future__ import annotations

import argparse
import re
import sys
import tempfile
from pathlib import Path

for _stream in (sys.stdout, sys.stderr):
    try:
        _stream.reconfigure(encoding="utf-8", errors="replace")
    except (AttributeError, ValueError):
        pass

REPO = Path(__file__).resolve().parent.parent
FENCE_RE = re.compile(r"```.*?```", re.DOTALL)
CODE_SPAN_RE = re.compile(r"`([^`\n]+)`")
REPO_PATH_RE = re.compile(
    r"^(?:tests|scripts|docs|android|prototype|\.claude)/[^\s`]+\.(?:py|kt|kts|md|json|html|js|yml)$"
)
SKIP_PARTS = {".git", "build", "artifacts", ".gradle", "node_modules"}


def _candidate_paths(text: str) -> list[str]:
    cleaned = FENCE_RE.sub("", text)
    paths: list[str] = []
    for match in CODE_SPAN_RE.finditer(cleaned):
        token = match.group(1).strip()
        base = token.split("::")[0].strip()
        base = re.sub(r":\d+$", "", base)
        if REPO_PATH_RE.match(base):
            paths.append(base)
    return paths


def _exists(root: Path, ref: str) -> bool:
    if "..." in ref or "*" in ref or "?" in ref:
        pattern = ref.replace("...", "**")
        return any(True for _ in root.glob(pattern))
    return (root / ref).exists()


def find_broken_refs(root: Path = REPO) -> list[str]:
    broken: list[str] = []
    for md in sorted(root.rglob("*.md")):
        rel_parts = md.relative_to(root).parts
        if any(part in SKIP_PARTS for part in rel_parts):
            continue
        text = md.read_text(encoding="utf-8", errors="replace")
        rel_md = md.relative_to(root).as_posix()
        for ref in _candidate_paths(text):
            if not _exists(root, ref):
                broken.append(f"{rel_md} -> {ref}")
    return broken


def run_self_test() -> int:
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        (root / "docs").mkdir()
        (root / "tests").mkdir()
        (root / "tests" / "real.py").write_text("", encoding="utf-8")
        (root / "docs" / "sample.md").write_text(
            "valid `tests/real.py`\nmissing `tests/test_android_glossary.py`\n",
            encoding="utf-8",
        )
        hits = find_broken_refs(root)
        if not hits or "test_android_glossary.py" not in hits[0]:
            print("SELF-TEST FAIL: 反引号里的失效仓库路径未被检出", file=sys.stderr)
            return 1
        if any("real.py" in hit for hit in hits):
            print("SELF-TEST FAIL: 有效路径被误判为死链", file=sys.stderr)
            return 1
    print("SELF-TEST OK: 反引号失效仓库路径注入已被检出")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="检查 Markdown 反引号里的仓库路径是否存在")
    parser.add_argument("--self-test", action="store_true", help="运行红证明自检")
    args = parser.parse_args(argv)

    if args.self_test:
        return run_self_test()

    broken = find_broken_refs(REPO)
    if broken:
        print("发现失效的文档仓库路径引用：", file=sys.stderr)
        for item in broken:
            print(f"  - {item}", file=sys.stderr)
        return 1
    print("OK: 文档反引号仓库路径全部存在")
    return 0


if __name__ == "__main__":
    sys.exit(main())
