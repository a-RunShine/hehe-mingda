#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""校验 PR 正文是否符合 `docs/agents/pr-template.md` 固定结构。

用法:
    python scripts/check_pr_body.py --file <path>
    PR_BODY="..." python scripts/check_pr_body.py
"""
from __future__ import annotations

import argparse
import os
import re
import sys
from pathlib import Path

REQUIRED_HEADINGS = ("## Summary", "## Evidence", "## Merge Danger")
DOOR_RE = re.compile(r"\*\*Door:\*\*\s*(one-way|two-way)\b")
BLAST_RE = re.compile(r"\*\*Blast Radius:\*\*\s*\S+")
DECLARATION_TOKEN_RE = re.compile(r"\b(?:Closes|Refs)\s+#\d+")
DECLARATION_LINE_RE = re.compile(
    r"^(?:Closes|Refs)\s+#\d+(?:\s*,\s*#\d+)*\s*$"
)


def check_pr_body(body: str) -> list[str]:
    text = (body or "").strip()
    if not text:
        return ["PR 正文为空：须按 docs/agents/pr-template.md 填写 Summary / Evidence / Merge Danger"]

    problems: list[str] = []
    positions: list[tuple[str, int]] = []
    for heading in REQUIRED_HEADINGS:
        m = re.search(rf"^{re.escape(heading)}\s*$", text, re.MULTILINE)
        if not m:
            problems.append(f"缺少必填章节 `{heading}`（见 docs/agents/pr-template.md）")
        else:
            positions.append((heading, m.start()))

    if len(positions) == len(REQUIRED_HEADINGS):
        if not (positions[0][1] < positions[1][1] < positions[2][1]):
            problems.append("章节顺序必须固定为 `## Summary` -> `## Evidence` -> `## Merge Danger`")

    if not DOOR_RE.search(text):
        problems.append("Merge Danger 缺少 `**Door:** one-way` 或 `**Door:** two-way`")
    if not BLAST_RE.search(text):
        problems.append("Merge Danger 缺少 `**Blast Radius:** <范围>`")

    if DECLARATION_TOKEN_RE.search(text):
        first_line = next(
            (line.strip() for line in text.splitlines() if line.strip()), ""
        )
        if not DECLARATION_LINE_RE.match(first_line):
            problems.append(
                "`Closes`/`Refs` 声明必须单独写在 PR 正文第一行（GitHub 只认第一行的关闭声明）"
            )
    return problems


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="校验 PR 正文是否符合仓库模板")
    parser.add_argument("--file", type=Path, help="从文件读取 PR 正文（默认读 PR_BODY 环境变量）")
    args = parser.parse_args(argv)

    body = args.file.read_text(encoding="utf-8") if args.file else os.environ.get("PR_BODY", "")
    problems = check_pr_body(body)
    if problems:
        for item in problems:
            print(f"[FAIL] {item}", file=sys.stderr)
        return 1
    print("OK: PR 正文符合 docs/agents/pr-template.md")
    return 0


if __name__ == "__main__":
    sys.exit(main())
