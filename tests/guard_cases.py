# -*- coding: utf-8 -*-
"""源码守门的规则登记表与红证明遍历。

为什么需要它
    `CODING_STANDARDS.md` 第 1 条要求每条守门规则都自证会红。散落的 `if` 分支很容易
    漏掉某一条的坏样本，而且漏了也一直绿。把规则登记成 `(name, check, bad_sample)`
    三元组后，守门函数只负责遍历规则，红证明测试也遍历同一份规则表：新增规则不提供
    坏样本，测试会直接失败。

用法
    RULES = [
        GuardRule(
            name="…",
            check=lambda sample: [...],   # 返回问题列表
            bad_sample=lambda: ...,       # 必须触发这条规则
            expected="问题文案里的关键字",
        ),
    ]

    def problems(sample):
        return run_rules(RULES, sample)

    def test_every_rule_is_red():
        assert_all_rules_red(RULES)
"""
from __future__ import annotations

from dataclasses import dataclass
from typing import Callable, Generic, Sequence, TypeVar

Sample = TypeVar("Sample")


@dataclass(frozen=True)
class GuardRule(Generic[Sample]):
    """一条守门规则：检查函数 + 必须被它抓住的坏样本。"""

    name: str
    check: Callable[[Sample], list[str]]
    bad_sample: Callable[[], Sample]
    # 坏样本的问题文案里必须出现的片段。用来区分「这条规则红了」和
    # 「坏样本被同一守门里的另一条规则顺手抓到」。
    expected: str = ""


def run_rules(rules: Sequence[GuardRule[Sample]], sample: Sample) -> list[str]:
    """按顺序跑一组规则，返回全部问题文案。"""
    problems: list[str] = []
    for rule in rules:
        problems.extend(rule.check(sample))
    return problems


def assert_all_rules_red(rules: Sequence[GuardRule]) -> None:
    """每条规则的坏样本都必须触发这条规则自己的问题。"""
    names = [rule.name for rule in rules]
    assert names, "守门规则表为空：红证明遍历不到任何规则"
    assert len(names) == len(set(names)), "守门规则名重复：" + ", ".join(
        sorted({name for name in names if names.count(name) > 1})
    )

    failures: list[str] = []
    for rule in rules:
        try:
            problems = rule.check(rule.bad_sample())
        except Exception as exc:  # 坏样本自己崩了也算没有红证明
            failures.append(f"{rule.name}: 坏样本执行失败：{exc!r}")
            continue
        if not problems:
            failures.append(f"{rule.name}: 坏样本没有触发任何问题，规则可能永远绿")
            continue
        if rule.expected and not any(rule.expected in problem for problem in problems):
            failures.append(
                f"{rule.name}: 坏样本触发的是别的问题，缺少关键字 {rule.expected!r}：{problems}"
            )
    assert not failures, "\n".join(failures)
