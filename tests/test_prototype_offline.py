# -*- coding: utf-8 -*-
"""原型守门：`prototype/` 下的页面必须离线自足。

两份原型 README 都承诺「零外链、零网络请求」。这个承诺靠人读容易漂，
这里做成结构守门：页面里一旦出现会发请求的写法（外链 src/href、
url(https://…)、fetch / XHR / WebSocket 等），测试就红。

判据是源码里「会不会发请求」，不执行页面：不验证运行时行为，
只挡住在页面里写下远程依赖这件事。
"""
from __future__ import annotations

import re
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
PROTOTYPE = REPO / "prototype"

_URL = r"(?:https?:)?//"

NETWORK_PATTERNS = [
    # 外链资源：<script src="https://…"> / <img src="//cdn…"> / <link href="https://…">
    re.compile(
        r"<(?:script|img|link|iframe|source|video|audio|embed|form)\b[^>]*"
        r"\b(?:src|href|poster|action)\s*=\s*[\"']?" + _URL,
        re.IGNORECASE,
    ),
    # CSS 远程引用：background:url(https://…) / url(//…)
    re.compile(r"url\(\s*[\"']?" + _URL, re.IGNORECASE),
    # 脚本发请求
    re.compile(r"\bfetch\s*\("),
    re.compile(r"\bXMLHttpRequest\b"),
    re.compile(r"\bsendBeacon\s*\("),
    re.compile(r"\bWebSocket\b"),
    re.compile(r"\bEventSource\b"),
    re.compile(r"\bimportScripts\s*\("),
]

_SHARED_ASSET = re.compile(r"docs/shared-assets/[A-Za-z0-9._/-]+")


def network_refs(text: str) -> list[str]:
    """返回文本里命中的远程请求写法（每条规则最多命一次，够用来报告）。"""
    return [pattern.pattern for pattern in NETWORK_PATTERNS if pattern.search(text)]


def prototype_pages() -> list[Path]:
    pages = sorted(PROTOTYPE.rglob("*.html"))
    assert pages, "prototype/ 下没有页面，守门没有扫描对象"
    return pages


def test_network_scanner_catches_external_script():
    """守门自证会红：扫不出外链的扫描器不是有效测试。"""
    assert network_refs('<script src="https://cdn.example.com/app.js"></script>')
    assert network_refs('body{background:url(//cdn.example.com/bg.png)}')
    assert network_refs("fetch('/api/x')")


def test_prototypes_make_no_network_requests():
    problems: list[str] = []
    for page in prototype_pages():
        for lineno, line in enumerate(page.read_text(encoding="utf-8").splitlines(), 1):
            hits = network_refs(line)
            if hits:
                problems.append(
                    "%s:%d: %s" % (page.relative_to(REPO), lineno, line.strip()[:80])
                )
    assert not problems, "原型必须离线可用，以下位置会发请求：\n" + "\n".join(problems)


def test_referenced_shared_assets_exist():
    """原型文档与页面里引用的 `docs/shared-assets/…` 必须真实存在。"""
    refs: set[str] = set()
    for path in sorted(PROTOTYPE.rglob("*.html")) + sorted(PROTOTYPE.rglob("*.md")):
        refs.update(_SHARED_ASSET.findall(path.read_text(encoding="utf-8")))
    assert refs, "原型里没有引用 docs/shared-assets/，守门没有扫描对象"
    missing = [ref for ref in sorted(refs) if not (REPO / ref).exists()]
    assert not missing, "原型引用了不存在的资产：" + ", ".join(missing)
