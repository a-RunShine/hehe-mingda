# -*- coding: utf-8 -*-
"""公开凭据守门：内联图片的 base64 载荷不是凭据，但载荷之外的种子仍必须抓到。

三个测试合起来守住掩码的边界：
    - 只掩 `data:image/...;base64,` 载荷，原型里的卡面 JPEG 不再被 TOTP 规则误判；
    - 同一行 URI 之外的种子照抓，防止掩码写宽成「整行放行」；
    - 载荷不够长（< 512 字符）时不掩，防止手写一个假 data URI 前缀就整段跳过扫描。
"""
from __future__ import annotations

import subprocess
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
SCRIPT = REPO / "scripts" / "check_public_secrets.py"

# 一张 JPEG 头部的 base64。DQT 段是固定字节序列，编码后必然出现 24 位以上的
# base32 连续串；这里分三段拼，避免本文件自己先撞上 TOTP 规则。
# 载荷必须够长（≥ 512 字符）才按图片掩掉，所以这里按真实量化表长度重复拼出来。
IMAGE_B64 = (
    "/9j/4AAQ"
    + "AAAQUBAQEBAQE" * 40
    + "AAAAAAAAAAAECA"
)

# 测试自造的假 TOTP 种子；拆开写，避免本文件被自己的守门扫红。
SECRET = "AAAA" + "BBBB" + "CCCC" + "DDDD" + "EEEE" + "FFFF"


def image_line(rest: str = "") -> str:
    """造一行内联卡面图；rest 用来把可疑串放到 data URI 之外。"""
    return (
        '<style>.card{background-image:url("data:image/jpeg;base64,'
        + IMAGE_B64
        + '")}'
        + rest
        + "</style>"
    )


def write_card(root: Path, text: str) -> Path:
    card = root / "prototype" / "card.html"
    card.parent.mkdir(parents=True)
    card.write_text(text, encoding="utf-8")
    return card


def run_guard(root: Path) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        [sys.executable, str(SCRIPT), str(root)],
        cwd=str(root),
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )


def test_inline_image_payload_is_not_a_secret(tmp_path: Path):
    """真实案例：prototype/yikatong/index.html 内联的卡面 JPEG 曾把整份原型判成
    TOTP 泄漏——命中的是量化表被 base64 之后的长串 base32 字符，不是种子。"""
    write_card(tmp_path, image_line() + "\n")

    result = run_guard(tmp_path)

    assert result.returncode == 0, "图片载荷不该被当成凭据；stdout=\n" + result.stdout


def test_secret_outside_image_payload_still_fails(tmp_path: Path):
    """掩码只盖 data URI 载荷：同一行 URI 之外的真实种子仍必须抓到。"""
    write_card(tmp_path, image_line(SECRET) + "\n")

    result = run_guard(tmp_path)

    assert result.returncode != 0, "载荷之外的种子必须仍然被抓；stdout=\n" + result.stdout
    assert "totpSecret" in result.stdout


def test_short_data_uri_payload_is_still_scanned(tmp_path: Path):
    """「data:image/...;base64,」这个前缀谁都能手写，所以只掩够长的载荷。
    旧版不设门槛时，把种子接在假 data URI 后面就能整段跳过扫描（实测放行）。"""
    write_card(
        tmp_path,
        '<style>.c{background:url("data:image/png;base64,' + SECRET + '")}</style>\n',
    )

    result = run_guard(tmp_path)

    assert result.returncode != 0, "短载荷不该被当成图片掩掉；stdout=\n" + result.stdout
    assert "totpSecret" in result.stdout
