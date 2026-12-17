# -*- coding: utf-8 -*-
"""PR 正文模板校验脚本的红/绿自证单测。"""
from __future__ import annotations

import sys
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parent.parent / "scripts"
if str(SCRIPTS) not in sys.path:
    sys.path.insert(0, str(SCRIPTS))

from check_pr_body import check_pr_body  # noqa: E402

VALID_BODY = """## Summary

```diff
- old
+ new
```

## Evidence

**Before:** failed
**After:** passed

## Merge Danger

**Door:** two-way

**Blast Radius:** single-file
"""


def test_valid_pr_body_passes():
    assert check_pr_body(VALID_BODY) == []


def test_missing_sections_or_door_fails():
    ad_hoc = "## Why\nfix\n\n## What changed\n- x\n"
    problems = check_pr_body(ad_hoc)
    assert any("## Summary" in p for p in problems)
    assert any("## Evidence" in p for p in problems)
    assert any("## Merge Danger" in p for p in problems)
    assert any("Door" in p for p in problems)
    assert any("Blast Radius" in p for p in problems)


def test_out_of_order_headings_fails():
    reordered = (
        "## Evidence\nok\n\n## Summary\nx\n\n## Merge Danger\n"
        "**Door:** one-way\n**Blast Radius:** mobile\n"
    )
    problems = check_pr_body(reordered)
    assert any("顺序" in p for p in problems)


def test_first_line_closes_or_refs_passes():
    for declaration in ("Closes #12", "Closes #12, #13", "Refs #42"):
        problems = check_pr_body(declaration + "\n\n" + VALID_BODY)
        assert problems == [], (declaration, problems)


def test_closes_not_on_first_line_fails():
    body = VALID_BODY + "\n\nCloses #12\n"
    problems = check_pr_body(body)
    assert any("第一行" in p for p in problems), problems


def test_refs_after_summary_fails():
    body = VALID_BODY.replace(
        "## Summary", "Some prose first.\n\nRefs #42\n\n## Summary", 1
    )
    problems = check_pr_body(body)
    assert any("第一行" in p for p in problems), problems


def test_closes_in_first_line_without_hash_is_not_a_declaration():
    # 非声明写法不会触发第一行规则，但仍要满足必填章节与 Merge Danger。
    body = "Closes issue twelve\n\n" + VALID_BODY
    assert check_pr_body(body) == []
