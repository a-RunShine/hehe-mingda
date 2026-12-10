#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""凭据类检测规则的**唯一**定义处（#359）。

为什么单独拆出来
    内部守门（``scripts/check_no_secrets.py``）与公开版守门
    （``scripts/check_public_secrets.py``）都要拦「看起来像凭据的串」。
    如果各写一套正则，两边必然漂移：一边修了 Bearer 的转义问号、另一边还是坏的，
    而「守门通过」这句话就会有两个含义。这里只放一份凭据规则，两边都 import 它。

    本公开树里只有公开版守门（``scripts/check_public_secrets.py``）；内部守门
    （``check_no_secrets.py``）与导出守门在私有仓库，规则同样从这里 import，
    所以它们不在本目录、也搜不到调用方是正常的。

为什么不放内部身份规则
    真实姓名、学号只适用于私有仓库。公开版只装载本模块的 ``CREDENTIAL_RULES``，
    内部版再额外拼上自己那份身份规则。本模块因此可以随公开导出树一起发布，
    它自身也必须能通过公开版扫描（不靠任何豁免名单）。
"""
from __future__ import annotations

import re
from typing import Iterable, Sequence

# --------------------------------------------------------------------------
# 令牌 / 会话 ID 的判据
#
# 「什么算一个看起来像令牌的东西」只有一份定义，两条规则都引用它：
#   - 只由 base64url / JWT 字符组成（字母、数字、. _ ~ + / = -）
#   - 至少 16 个字符长
#   - 至少含一个数字，或一段非字母的片段（满足"够长、含 . 或 base64url 字符集"）
# 这三条同时挡掉说明性写法：<localStorage.EM_TOKEN>、<REDACTED>、<TOKEN> 里有尖括号，
# 字符集就不符；Authorization / EM_TOKEN 单独出现时没有 Bearer 前缀，也不会被当成令牌。
# --------------------------------------------------------------------------
TOKEN_CHARS = r"[A-Za-z0-9._~+/=-]"
# 纯字母的长串（比如写在文档里的字段名）不算令牌：必须有数字或非字母片段。
TOKEN_BODY = (
    r"(?=[A-Za-z0-9._~+/=-]{16})"
    r"(?=[A-Za-z0-9._~+/=-]*(?:[0-9]|[._~+/=-]))"
    + TOKEN_CHARS + "{8,}"
)

# 这些字符串长得像密钥但不是。只放两类：
#   1) base32 字母表本身（顺序拼出来的，任何 TOTP 实现都会有）
#   2) 测试自造的假密钥（tools/test_sign_code.py / test_preflight_io.py 共用）
# 往这里加东西前先问：它是不是从真实抓包里抄的？是就不要加，去脱敏。
ALLOWED_STRINGS = frozenset({
    # base32 字母表本身（32 位，顺序拼出来的）
    "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567",
    # 测试自造的假密钥（tools/test_sign_code.py / test_preflight_io.py 共用）
    "ORJD22ZQOJUXIY3BNRXW4ZDFOJUXGZDF",
    # 注意：不要往这里加 tests/test_check_no_secrets.py 的样张值。
    # 那个文件的样张**本来就应该被抓到**——放行它等于让守门测试自己失效。
    # 它之所以能通过扫描，是因为那些样张写在临时 git 仓库里，不会被本仓库跟踪。
})

# 每条规则 = (名称, 正则, 命中后给的提示)
# 规则设计偏保守：宁可漏一点可疑值，也不要狂报误报把守门关掉。
CREDENTIAL_RULES = [
    (
        "totpSecret 原文",
        # 20 位以上、只含 base32 字母表的连续串，出现即报警——**不再要求 JSON 字段上下文**。
        #
        # 为什么放宽：旧版只匹配 `totpSecret": "..."` 的 JSON 字段形态，结果
        # tools/archive/node/totp_{check,var,verify}.js 里 6 个**真实种子**以裸字符串
        # 和数组字面量形式存活了整整一轮（2026-11-24 code-review 才发现）。
        # 判据不能依赖"它会以什么语法出现"，只能看"它长什么样"。
        #
        # 32 位 base32 是标准的 TOTP 密钥长度。这个长度在正常代码里几乎不会出现，
        # 误报风险极低——唯一要放行的是 base32 **字母表本身**（那串是顺序的，
        # 见上面的 ALLOWED_STRINGS）。
        re.compile(r"(?<![A-Z2-7])[A-Z2-7]{24,}(?![A-Z2-7])"),
        '疑似真实 TOTP 种子。请截成前 4 位 + "..."（例如 "27BF..."）；'
        "测试用的假密钥请自造，不要复制仓库里的真值",
    ),
    (
        "Authorization 真实令牌",
        # 命中：Authorization: Bearer <token> / Authorization:Bearer <token> /
        # 裸 Bearer <token>（头名大小写不敏感；curl -H 与 fetch 头对象同样是这个形态）。
        # 不命中说明性写法：Authorization: <localStorage.EM_TOKEN>、Authorization（JWT）、
        # 单独出现的 Authorization、表格里的 Authorization / EM_TOKEN / token ——
        # 它们都没有"Bearer + 令牌形态"这个组合。
        #
        # 旧版在这里多写了一个转义问号，把「可选的 Authorization: 前缀」变成了字面问号，
        # 结果真实 JWT 一个都抓不到、只有带问号的文本才命中。判据见上面的 TOKEN_BODY。
        re.compile(
            r"(?:authorization\s*[:=]\s*)?[\"'`]?"
            r"bearer\s+(" + TOKEN_BODY + r")",
            re.IGNORECASE,
        ),
        "令牌值请替换为 <TOKEN>，只保留头名",
    ),
    (
        "JSESSIONID 真实值",
        # 命中：JSESSIONID=<值>、Cookie: JSESSIONID=<值>; ...、JSON 字段形态
        # "JSESSIONID": "<值>"（抓包产物里的原始形态，旧规则整条漏网）。
        # 不命中 JSESSIONID=<REDACTED> 这类占位写法：值的字符集里没有尖括号。
        re.compile(
            r"JSESSIONID[\"']?\s*[:=]\s*[\"']?(" + TOKEN_BODY + r")",
            re.IGNORECASE,
        ),
        "会话 ID 请替换为 <JSESSIONID>，只保留字段名",
    ),
]

# 内联图片的 base64 载荷不是凭据。
#
# 为什么必须单独掩掉：JPEG 的量化表 / 霍夫曼表是固定字节序列（01 01 01 ...、
# FF C4 ...），编码成 base64 后必然出现 24 位以上的 base32 连续串
# （典型如量化表开头 ``AAAQUBA`` 的那一长串），一内联卡面图就会撞上 TOTP 规则。
# 误报的代价是把整份原型判成泄漏，逼人要么关守门、要么往图片里塞垃圾字节。
#
# 只掩 ``data:image/...;base64,<载荷>`` 这一段，同一行 URI 之外的文本照扫——
# 把种子写在图片标签旁边仍然会被抓。
#
# 载荷还要够长才掩：真图的内联载荷动辄几十 KB，而「data:image/...;base64,」
# 这个前缀谁都能手写。不设门槛的话，把种子接在一个假 data URI 后面就能整段跳过扫描
# （2026-12 实测旧版放行）。门槛取 512 字符：短于它的一律照扫，32 位 TOTP 种子
# 与 JWT 都远短于这个量。
_IMAGE_DATA_URI = re.compile(
    r"data:image/[a-z0-9.+-]+;base64,(?P<payload>[A-Za-z0-9+/=]+)", re.IGNORECASE
)
_IMAGE_PAYLOAD_MIN = 512


def _mask_data_uri(match: re.Match[str]) -> str:
    if len(match.group("payload")) < _IMAGE_PAYLOAD_MIN:
        return match.group(0)
    prefix_end = match.start("payload") - match.start()
    return match.group(0)[:prefix_end] + "<payload>"


def mask_image_payloads(line: str) -> str:
    """把内联图片的 base64 载荷换成占位符，供三条规则共用。"""
    return _IMAGE_DATA_URI.sub(_mask_data_uri, line)


def find_unsafe_matches(
    line: str,
    rules: Sequence[tuple[str, re.Pattern[str], str]] = CREDENTIAL_RULES,
    allowed: Iterable[str] = ALLOWED_STRINGS,
) -> list[tuple[str, str]]:
    """返回这一行里命中、且值不在 ``allowed`` 里的规则：``[(名称, 提示)]``。

    三个守门（内部、公开、导出）共用这一份「逐行匹配 + 放行」的语义，
    只有「枚举哪些文件」各自保留。本公开树里只有公开版调用它。
    以后若改放行口径（例如改成前缀匹配），只改这里，三处不会漂移。
    """
    line = mask_image_payloads(line)
    allowed_set = frozenset(allowed)
    hits: list[tuple[str, str]] = []
    for name, pattern, hint in rules:
        if not pattern.search(line):
            continue
        # 命中后还要看放行名单：base32 字母表本身就是 32 位，任何 TOTP
        # 实现都会写它，不能算泄露。
        if any(match.group(0) not in allowed_set for match in pattern.finditer(line)):
            hits.append((name, hint))
    return hits
