# -*- coding: utf-8 -*-
"""Keystore keyset 的存储位置与恢复清理目标的源码守门。

为什么需要它
    Tink 的 `withSharedPref(context, keysetName, prefFileName)` 第一个字符串是
    SharedPreferences 里的键名，第二个才是文件名。`CredentialVault` 曾把两者传反：
    实际写入 `master_key.xml` 的 `swun_aci_cred_keyset` 键，而 `resetKeyset()` 清理的是
    `swun_aci_cred_keyset.xml`。主密钥失效后，恢复流程清掉一个 Tink 根本不读的文件，
    旧 keyset 原样保留，重试必然再次失败 —— 用户从此无法保存凭据，也就无法登录。

    这个错误编译不报、普通单测也碰不到（Android Keystore 依赖真机），只能写源码守门。

设计（CODING_STANDARDS 第 1 条）
    判定逻辑在纯函数 [keyset_storage_problems] 里，输入源码文本。
    三个坏样本（参数传反 / 清理目标换了 / 常量值对调）各断言一次，保证规则会红；
    如果守门退化成「永远返回空列表」，这些用例会立刻失败。

跑法：python -m pytest tests/test_android_credential_vault.py -q
"""
from __future__ import annotations

import re
from pathlib import Path

from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
VAULT = (
    REPO
    / "android"
    / "app"
    / "src"
    / "main"
    / "kotlin"
    / "edu"
    / "swun"
    / "aci"
    / "app"
    / "cred"
    / "CredentialVault.kt"
)

_CONST = re.compile(r'const val (\w+)\s*=\s*"([^"]*)"')
_WITH_SHARED = re.compile(
    r"\.withSharedPref\(\s*context\s*,\s*(\w+)\s*,\s*(\w+)\s*\)"
)
_GET_PREFS = re.compile(r"\.getSharedPreferences\(\s*(\w+)\s*,")

# 盘上布局是既有用户的凭据能用与否的分界：这两个值不是随手可改的命名。
_EXPECTED_KEYSET_NAME = "swun_aci_cred_keyset"
_EXPECTED_PREF_FILE = "master_key"


def keyset_storage_problems(source: str) -> list[str]:
    """检查 Tink 读取的 keyset 位置与恢复时清理的位置是否一致。"""
    code = strip_comments(source)
    consts = dict(_CONST.findall(code))
    with_args = _WITH_SHARED.findall(code)
    cleared_files = _GET_PREFS.findall(code)

    problems: list[str] = []
    if len(with_args) != 1:
        problems.append(
            "CredentialVault 里应恰好有一处 withSharedPref(context, …)，实际 %d 处"
            % len(with_args)
        )
    if len(cleared_files) != 1:
        problems.append(
            "CredentialVault 里应恰好有一处 getSharedPreferences(…)，实际 %d 处"
            % len(cleared_files)
        )
    if problems:
        return problems

    keyset_name, pref_file = with_args[0]
    cleared_file = cleared_files[0]

    if pref_file != cleared_file:
        problems.append(
            "resetKeyset 清理的是 %s，但 Tink 读取的配置文件是 %s —— "
            "主密钥失效后恢复流程永远清不到坏 keyset" % (cleared_file, pref_file)
        )

    if consts.get(keyset_name) != _EXPECTED_KEYSET_NAME:
        problems.append(
            "keyset 键名应为 %r，实际常量 %s=%r；改它会孤立既有用户的 keyset"
            % (_EXPECTED_KEYSET_NAME, keyset_name, consts.get(keyset_name))
        )
    if consts.get(pref_file) != _EXPECTED_PREF_FILE:
        problems.append(
            "配置文件应为 %r，实际常量 %s=%r；改它会孤立既有用户的 keyset"
            % (_EXPECTED_PREF_FILE, pref_file, consts.get(pref_file))
        )
    return problems


def _swap_with_shared_args(source: str) -> str:
    match = _WITH_SHARED.search(source)
    assert match, "源码里没有 withSharedPref(context, …)，坏样本没法构造"
    first, second = match.group(1), match.group(2)
    return (
        source[: match.start()]
        + ".withSharedPref(context, %s, %s)" % (second, first)
        + source[match.end() :]
    )


def _retarget_reset_to_keyset_name(source: str) -> str:
    match = _WITH_SHARED.search(source)
    clearing = _GET_PREFS.search(source)
    assert match and clearing, "源码里缺少 withSharedPref / getSharedPreferences"
    keyset_name = match.group(1)
    return (
        source[: clearing.start()]
        + ".getSharedPreferences(%s," % keyset_name
        + source[clearing.end() :]
    )


def _swap_constant_values(source: str) -> str:
    match = _WITH_SHARED.search(source)
    assert match, "源码里没有 withSharedPref(context, …)"
    keyset_name, pref_file = match.group(1), match.group(2)
    name_value = re.search(
        r'(const val %s\s*=\s*)"([^"]*)"' % re.escape(keyset_name), source
    )
    file_value = re.search(
        r'(const val %s\s*=\s*)"([^"]*)"' % re.escape(pref_file), source
    )
    assert name_value and file_value, "两个常量没有字面量值，坏样本没法构造"
    swapped = source.replace(
        name_value.group(0), name_value.group(1) + '"__TMP__"', 1
    )
    swapped = swapped.replace(
        file_value.group(0), file_value.group(1) + '"%s"' % name_value.group(2), 1
    )
    return swapped.replace('"__TMP__"', '"%s"' % file_value.group(2), 1)


def test_凭据存储位置与恢复清理目标一致():
    source = VAULT.read_text(encoding="utf-8")
    problems = keyset_storage_problems(source)
    assert problems == [], "\n".join(problems)


def test_守门能抓到withSharedPref参数传反():
    source = VAULT.read_text(encoding="utf-8")
    broken = _swap_with_shared_args(source)
    assert broken != source, "坏样本没有改到源码，红证明本身失效"
    problems = keyset_storage_problems(broken)
    assert problems, "参数传反居然没被抓到"
    assert any("Tink 读取的配置文件" in p for p in problems), problems


def test_守门能抓到恢复清理换成了keyset键名():
    source = VAULT.read_text(encoding="utf-8")
    broken = _retarget_reset_to_keyset_name(source)
    assert broken != source, "坏样本没有改到源码，红证明本身失效"
    problems = keyset_storage_problems(broken)
    assert problems, "清理目标换成 keyset 键名居然没被抓到"
    assert any("Tink 读取的配置文件" in p for p in problems), problems


def test_守门能抓到两个常量值对调():
    source = VAULT.read_text(encoding="utf-8")
    broken = _swap_constant_values(source)
    assert broken != source, "坏样本没有改到源码，红证明本身失效"
    problems = keyset_storage_problems(broken)
    assert problems, "盘上布局被对调居然没被抓到"
    assert any("孤立既有用户" in p for p in problems), problems
