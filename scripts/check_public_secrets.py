#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""公开导出树的凭据守门（#359）：发布前把「像凭据的串」挡在仓库外。

它和内部守门 ``check_no_secrets.py`` 的分工
    - 规则只有一份：凭据类规则来自 ``secret_rules.py``，两边共用，不复制正则。
    - **只装载凭据类规则**。真实姓名、学号这类内部身份规则只适用于私有仓库，
      公开树里出现它们不是违规，所以本脚本不 import 内部守门的 RULES。

为什么按目录扫而不是 ``git ls-files``
    导出树是 O3 从私有仓库裁出来的一个普通目录，发布前它可能还没 ``git init``。
    守门的目的是「导出的这份树里有没有凭据」，与 git 索引无关。

判据与内部版一致
    「脱敏后的产物能否安全地给协作者看」——能，就放行；不能，就见红。
    ``<REDACTED>`` / ``<TOKEN>`` / 截断成前 4 位的种子都属于能放行的写法。

不自我豁免
    本文件与 ``secret_rules.py`` 都会随导出树一起发布，所以它们自身也必须能被
    扫过。ALLOWLIST 为空：不要靠「跳过守门脚本自己」来让检查变绿。

退出码
    0 = 干净；1 = 命中；2 = 守门自身跑不起来（路径不可读等）。

用法
    python scripts/check_public_secrets.py <导出树根目录>
    python scripts/check_public_secrets.py <导出树根目录> --list
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path

_HERE = Path(__file__).resolve().parent
if str(_HERE) not in sys.path:
    sys.path.insert(0, str(_HERE))

import secret_rules  # noqa: E402

# 公开版没有豁免名单。加任何一条之前先问：加完之后，这条规则还能拦住下一个真人吗？
ALLOWLIST: frozenset[str] = frozenset()

# 遍历时跳过的目录：版本库内部与各语言的缓存/构建元数据。
# 它们不是「导出的源码」，扫它们只会产生噪音；真正的源码目录不在此列。
SKIP_DIR_NAMES = frozenset({
    ".git", "__pycache__", ".pytest_cache", ".gradle", ".kotlin", ".idea",
})


def iter_files(root: Path) -> list[str]:
    """返回 root 下所有普通文件的相对路径（posix 形式，已排序）。"""
    files: list[str] = []
    for path in root.rglob("*"):
        if not path.is_file():
            continue
        rel_parts = path.relative_to(root).parts
        if any(part in SKIP_DIR_NAMES for part in rel_parts):
            continue
        files.append(path.relative_to(root).as_posix())
    return sorted(files)


def read_text(path: Path) -> str | None:
    """读文本；二进制 / 非 UTF-8 / 不可读一律返回 None（跳过）。"""
    try:
        data = path.read_bytes()
    except OSError:
        return None
    if b"\x00" in data[:8192]:
        return None
    try:
        return data.decode("utf-8")
    except UnicodeDecodeError:
        return None


def scan(root: Path) -> list[tuple[str, int, str, str]]:
    """返回 [(相对路径, 行号, 规则名, 提示)]。只装载凭据类规则。"""
    findings: list[tuple[str, int, str, str]] = []
    for rel in iter_files(root):
        if rel in ALLOWLIST:
            continue
        text = read_text(root / rel)
        if text is None:
            continue
        for lineno, line in enumerate(text.splitlines(), start=1):
            for name, hint in secret_rules.find_unsafe_matches(line):
                findings.append((rel, lineno, name, hint))
    return findings


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="公开导出树守门：扫描整棵目录树，禁止未脱敏的凭据类内容。"
    )
    parser.add_argument("root", help="导出树根目录")
    parser.add_argument("--list", action="store_true", help="只列出扫描范围，不做检测")
    args = parser.parse_args(argv)

    root = Path(args.root).resolve()
    if not root.is_dir():
        print("路径不存在或不是目录：%s" % root, file=sys.stderr)
        return 2

    files = iter_files(root)
    if args.list:
        for rel in files:
            print(rel)
        return 0

    findings = scan(root)
    if not findings:
        print(
            "OK: 扫描 %d 个文件，未发现未脱敏凭据（公开版只装载凭据类规则，豁免 %d 个）"
            % (len(files), len(ALLOWLIST))
        )
        return 0

    print("发现 %d 处疑似未脱敏凭据（公开版守门失败）：" % len(findings))
    for rel, lineno, name, hint in findings:
        print("%s:%d: [%s] %s" % (rel, lineno, name, hint))
    print("")
    print("判据：脱敏后的产物能否安全地给协作者看。不能，就先打码再发布。")
    return 1


if __name__ == "__main__":
    sys.exit(main())
