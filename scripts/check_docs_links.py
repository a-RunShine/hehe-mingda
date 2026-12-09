#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""文档相对链接检查：确保 docs/、GLOSSARY.md 与 AGENTS.md 里的相对链接不出现死链。"""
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
LINK_RE = re.compile(r"\[[^\]]+\]\(([^)#\s]+)(?:#[^)]*)?\)")
FENCE_RE = re.compile(r"```.*?```", re.DOTALL)


def find_broken_links(root: Path = REPO) -> list[str]:
    targets = [p for p in [root / "AGENTS.md", root / "GLOSSARY.md", root / "README.md", root / "CONTRIBUTING.md"] if p.is_file()]
    docs_dir = root / "docs"
    if docs_dir.is_dir():
        targets.extend(sorted(docs_dir.rglob("*.md")))

    broken: list[str] = []
    for md in targets:
        text = FENCE_RE.sub("", md.read_text(encoding="utf-8", errors="replace"))
        for match in LINK_RE.finditer(text):
            href = match.group(1)
            if href.startswith(("http://", "https://", "mailto:", "file://")):
                continue
            resolved = (md.parent / href).resolve()
            if not resolved.exists():
                rel_md = md.relative_to(root).as_posix()
                broken.append(f"{rel_md} -> {href}")
    return broken


def run_self_test() -> int:
    with tempfile.TemporaryDirectory() as tmp:
        tmp_root = Path(tmp)
        (tmp_root / "docs").mkdir()
        (tmp_root / "docs" / "sample.md").write_text("see [broken](../missing.md)\n", encoding="utf-8")
        hits = find_broken_links(tmp_root)
        if not hits:
            print("SELF-TEST FAIL: 注入死链未被检出", file=sys.stderr)
            return 1
    print("SELF-TEST OK: 死链注入已被检出")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="检查文档相对链接有效性")
    parser.add_argument("--self-test", action="store_true", help="运行红证明自检")
    args = parser.parse_args(argv)

    if args.self_test:
        return run_self_test()

    broken = find_broken_links(REPO)
    if broken:
        print("发现失效文档链接：", file=sys.stderr)
        for item in broken:
            print(f"  - {item}", file=sys.stderr)
        return 1
    print("OK: 文档相对链接全部有效")
    return 0


if __name__ == "__main__":
    sys.exit(main())
