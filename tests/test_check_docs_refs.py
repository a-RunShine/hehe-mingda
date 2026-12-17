# -*- coding: utf-8 -*-
"""`scripts/check_docs_refs.py` 的红/绿自证单测。"""
from __future__ import annotations

import sys
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parent.parent / "scripts"
if str(SCRIPTS) not in sys.path:
    sys.path.insert(0, str(SCRIPTS))

from check_docs_refs import find_broken_refs  # noqa: E402


def test_real_repo_has_no_broken_doc_path_refs():
    assert find_broken_refs() == []


def test_missing_backticked_repo_path_is_detected(tmp_path: Path):
    (tmp_path / "docs").mkdir()
    (tmp_path / "tests").mkdir()
    (tmp_path / "tests" / "real.py").write_text("", encoding="utf-8")
    (tmp_path / "docs" / "sample.md").write_text(
        "valid `tests/real.py` and symbol `tests/real.py::foo`\n"
        "missing `tests/test_android_glossary.py`\n",
        encoding="utf-8",
    )
    broken = find_broken_refs(tmp_path)
    assert any("test_android_glossary.py" in item for item in broken), broken
    assert not any("real.py" in item for item in broken), broken


def test_ellipsis_abbreviation_is_glob_checked(tmp_path: Path):
    (tmp_path / "android" / "app" / "src" / "main" / "kotlin").mkdir(parents=True)
    (tmp_path / "android" / "app" / "src" / "main" / "kotlin" / "Real.kt").write_text(
        "", encoding="utf-8"
    )
    (tmp_path / "docs").mkdir()
    md = tmp_path / "docs" / "map.md"
    md.write_text("`android/app/.../kotlin/Real.kt`\n", encoding="utf-8")
    assert find_broken_refs(tmp_path) == []
    md.write_text("`android/app/.../kotlin/Ghost.kt`\n", encoding="utf-8")
    broken = find_broken_refs(tmp_path)
    assert any("Ghost.kt" in item for item in broken), broken
