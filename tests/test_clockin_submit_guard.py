# -*- coding: utf-8 -*-
"""晚打卡提交纪律守门（#355 / ADR-0013）。

为什么需要它
    两件事都不会编译报错，却都会造成真实后果：
    1. 业务返回非 0 时自动补一条「异常打卡」—— 这是替用户伪造考勤事实，明确禁止；
    2. 把明文里的 AES 密钥写死（例如 `appcoChangeLocat`）—— 换账号 / 重新登录后失效，
       而且把密钥留在了仓库里。

第三条是「把异常接口调用藏进 catch」：它看起来像兜底，实际是在失败路径上绕过人工处理。
三条都写成源码守门，并各带一个删除形态 / 绕过形态的坏样本。

跑法：python -m pytest tests/test_clockin_submit_guard.py -q
"""
from __future__ import annotations

import re
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red
from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
SCAN_ROOTS = (
    REPO / "android/core-clockin/src/main/kotlin",
    REPO / "android/app/src/main/kotlin/edu/swun/aci/app/clockin",
    REPO / "android/app/src/main/kotlin/edu/swun/aci/app/ui/clockin",
)

ABNORMAL_CALL = re.compile(
    r"\b(abnormalClockIn|triggerAbnormal\w*|saveAbnormal\w*|exceptionClockIn"
    r"|abnormalClock\w*|saveClockRecordAbnormal\w*)\b",
    re.IGNORECASE,
)

HARDCODED_KEY = re.compile(r"appcoChangeLocat")

CATCH_BLOCK = re.compile(r"catch\s*\([^)]*\)\s*\{")
GATEWAY_CALL = re.compile(r"\bgateway\s*\.\s*[A-Za-z_]\w*\s*\(")


def _files() -> list[Path]:
    out: list[Path] = []
    for root in SCAN_ROOTS:
        if root.is_dir():
            out.extend(
                path for path in root.rglob("*.kt")
                if "build" not in path.relative_to(root).parts
            )
    return sorted(out)


def _relative(path: Path) -> str:
    return path.relative_to(REPO).as_posix()


def _line(code: str, index: int) -> int:
    return code.count("\n", 0, index) + 1


def abnormal_call_violations(source: str, filename: str = "<source>") -> list[str]:
    code = strip_comments(source)
    problems: list[str] = []
    for match in ABNORMAL_CALL.finditer(code):
        problems.append(
            "%s:%d 晚打卡不得调用异常打卡接口：%s"
            % (filename, _line(code, match.start()), match.group(0))
        )
    return problems


def hardcoded_key_violations(source: str, filename: str = "<source>") -> list[str]:
    code = strip_comments(source)
    problems: list[str] = []
    for match in HARDCODED_KEY.finditer(code):
        problems.append(
            "%s:%d 不得把 AES 密钥写死：%s"
            % (filename, _line(code, match.start()), match.group(0))
        )
    return problems


def catch_gateway_violations(source: str, filename: str = "<source>") -> list[str]:
    """catch 块里出现 gateway 调用 = 在失败路径上偷偷发请求。"""
    code = strip_comments(source)
    problems: list[str] = []
    for match in CATCH_BLOCK.finditer(code):
        body_start = match.end()
        depth = 1
        index = body_start
        while index < len(code) and depth > 0:
            if code[index] == "{":
                depth += 1
            elif code[index] == "}":
                depth -= 1
            index += 1
        body = code[body_start:index]
        call = GATEWAY_CALL.search(body)
        if call is not None:
            problems.append(
                "%s:%d catch 块里出现了 gateway 调用：%s"
                % (filename, _line(code, body_start + call.start()), call.group(0).strip())
            )
    return problems


RULES = [
    GuardRule(
        name="不得调用异常打卡接口",
        check=lambda sample: abnormal_call_violations(sample[0], sample[1]),
        bad_sample=lambda: (
            "suspend fun leak(gateway: G) {\n"
            "    try { gateway.triggerCheckIn(point) } catch (e: Exception) {\n"
            "        gateway.triggerAbnormalClockIn(point)\n"
            "    }\n"
            "}\n",
            "Leak.kt",
        ),
        expected="异常打卡接口",
    ),
    GuardRule(
        name="不得硬编码 AES 密钥",
        check=lambda sample: hardcoded_key_violations(sample[0], sample[1]),
        bad_sample=lambda: (
            'private const val KEY = "appcoChangeLocat"\n',
            "Leak.kt",
        ),
        expected="AES 密钥",
    ),
    GuardRule(
        name="catch 块不得偷偷发请求",
        check=lambda sample: catch_gateway_violations(sample[0], sample[1]),
        bad_sample=lambda: (
            "suspend fun leak(gateway: G) {\n"
            "    try { gateway.triggerCheckIn(point) } catch (e: Exception) {\n"
            "        gateway.triggerCheckIn(point)\n"
            "    }\n"
            "}\n",
            "Leak.kt",
        ),
        expected="gateway 调用",
    ),
]


def test_晚打卡提交纪律():
    problems: list[str] = []
    for path in _files():
        source = path.read_text(encoding="utf-8")
        name = _relative(path)
        problems.extend(abnormal_call_violations(source, name))
        problems.extend(hardcoded_key_violations(source, name))
        problems.extend(catch_gateway_violations(source, name))
    assert problems == [], "晚打卡提交纪律被破坏：\n" + "\n".join(problems)


def test_扫描集合不是空的():
    names = {path.name for path in _files()}
    assert "DefaultLateCheckInDuty.kt" in names, names
    assert "AndroidClockInGateway.kt" in names, names


def test_提交脚本使用gcj02且imgUrl留空():
    """页面脚本是真正的提交载荷；只测 Kotlin 数据类不够。"""
    script = REPO / "android/app/src/main/kotlin/edu/swun/aci/app/clockin/GyglxtScripts.kt"
    source = script.read_text(encoding="utf-8")
    assert "type: 'gcj02'" in source, "提交明文的 type 必须是 gcj02"
    assert "imgUrl: null" in source, "imgUrl 当前必须留空（保留扩展位）"
    assert "appcoChangeLocat" not in source


def test_每条规则都能变红():
    assert_all_rules_red(RULES)
