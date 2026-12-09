# -*- coding: utf-8 -*-
"""安卓 ICU 不接受正则里没转义的 `}`，桌面 JDK 却接受。

同步时 NotificationCatalog 一编译这种正则就会抛 PatternSyntaxException，
界面只能看到「同步中断」。这里扫安装包源码，抓还没转义的右花括号。
"""
from __future__ import annotations

from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
ANDROID = REPO / "android"


def kotlin_pattern(literal: str, raw: bool) -> str:
    """把 Kotlin 字符串字面量还原成交给 Regex 的那串。"""
    if raw:
        return literal
    out: list[str] = []
    i = 0
    while i < len(literal):
        ch = literal[i]
        if ch != "\\":
            out.append(ch)
            i += 1
            continue
        if i + 1 >= len(literal):
            out.append("\\")
            break
        nxt = literal[i + 1]
        mapping = {"n": "\n", "r": "\r", "t": "\t", "\\": "\\", "'": "'", '"': '"'}
        out.append(mapping.get(nxt, "\\" + nxt))
        i += 2
    return "".join(out)


def bare_closing_brace(pattern: str) -> bool:
    """没转义、也不在字符类里、也不是 `{n}` / `{n,m}` 量词的 `}`。

    `{12,18}` 这种量词安卓能编译。单独的 `}`（前面的 `{` 被转义掉了）才会抛
    PatternSyntaxException。
    """
    i = 0
    in_class = False
    quantifiers = 0
    while i < len(pattern):
        ch = pattern[i]
        if ch == "\\":
            i += 2
            continue
        if ch == "[" and not in_class:
            in_class = True
        elif ch == "]" and in_class:
            in_class = False
        elif not in_class and ch == "{":
            quantifiers += 1
        elif not in_class and ch == "}":
            if quantifiers == 0:
                return True
            quantifiers -= 1
        i += 1
    return False


def regex_literals(source: str) -> list[str]:
    """取出 Regex( 后面的第一个字符串参数（普通或三引号）。"""
    found: list[str] = []
    start = 0
    needle = "Regex("
    while True:
        at = source.find(needle, start)
        if at < 0:
            return found
        i = at + len(needle)
        while i < len(source) and source[i] in " \t\r\n":
            i += 1
        if source.startswith('"""', i):
            end = source.find('"""', i + 3)
            if end < 0:
                return found
            found.append(kotlin_pattern(source[i + 3:end], raw=True))
            start = end + 3
            continue
        if i < len(source) and source[i] == '"':
            j = i + 1
            buf: list[str] = []
            while j < len(source):
                if source[j] == "\\" and j + 1 < len(source):
                    buf.append(source[j:j + 2])
                    j += 2
                    continue
                if source[j] == '"':
                    break
                buf.append(source[j])
                j += 1
            found.append(kotlin_pattern("".join(buf), raw=False))
            start = j + 1
            continue
        start = i + 1


def offending_patterns(root: Path) -> list[str]:
    hits: list[str] = []
    if not root.is_dir():
        return hits
    for path in sorted(root.rglob("*.kt")):
        parts = path.parts
        if "src" not in parts or "main" not in parts:
            continue
        if "build" in parts:
            continue
        for pattern in regex_literals(path.read_text(encoding="utf-8")):
            if bare_closing_brace(pattern):
                hits.append(str(path.relative_to(root)) + " :: " + pattern)
    return hits


def test_安装包源码里的正则没有未转义的右花括号():
    assert offending_patterns(ANDROID) == []


def test_守门能抓到没转义的右花括号(tmp_path: Path):
    src = tmp_path / "app" / "src" / "main" / "kotlin"
    src.mkdir(parents=True)
    (src / "Bad.kt").write_text(
        'val re = Regex("\\\\{([a-zA-Z]+)}")\n',
        encoding="utf-8",
    )
    (src / "Ok.kt").write_text(
        "val re = Regex(\"\\\\{([a-zA-Z]+)\\\\}\")\n"
        "val cls = Regex(\"\"\"[^\\\"',;}\\\\s&]+\"\"\")\n",
        encoding="utf-8",
    )
    hits = offending_patterns(tmp_path)
    assert len(hits) == 1
    assert "Bad.kt" in hits[0]
