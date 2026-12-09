# -*- coding: utf-8 -*-
"""#233 的迁移守门：四处确认 / 选择框不再直接声明 Material3 `AlertDialog`。

为什么要守这两份文件
    这一批迁移的验收标准就是「4 处全部使用对话框变体，不再直接声明
    `AlertDialog`」。迁移本身不会让任何单测变红：删掉一个 `AlertDialog`、
    换成 `DialogRequest`，编译照样过、JVM 单测照样绿。只有源码守门能在
    有人顺手把某一处改回去时立刻报红。

    全局「弹窗模块之外不得出现 `AlertDialog` / `Dialog(`」的契约守门已由
    `tests/test_android_popup_contract.py`（#241 收口）接管；这里只钉住
    #233 改过的两个文件，作为「这两处迁移没被改回去」的局部回归。

设计（CODING_STANDARDS 第 1 条：守门必须自证会红）
    判定逻辑放在纯函数 [migration_violations] 里，输入是「文件名 -> 源码」。
    每条规则都配一个故意写坏的样本，断言它确实报红；如果哪天它退化成
    「永远返回空列表」，这些反例会立刻失败。

跑法：python -m pytest tests/test_android_popup_migrations.py -q
"""
from __future__ import annotations

from pathlib import Path

from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent

MAIN_ACTIVITY = "android/app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt"
ME_SUB_PAGE = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/MeSubPage.kt"

# 本票迁移的两个调用文件（MainActivity 里 3 处 + MeSubPage 里 1 处 + 原有退出登录）。
MIGRATED_FILES = (MAIN_ACTIVITY, ME_SUB_PAGE)

_ALERT_DIALOG = "AlertDialog"
_DIALOG_REQUEST = "DialogRequest("


def migration_violations(sources: dict[str, str]) -> list[str]:
    """返回违反本票迁移约定的地方（空列表 = 干净）。纯函数，可喂坏样本。

    只看 [MIGRATED_FILES]：其他文件里还允许有没迁完的 `AlertDialog`。
    """
    problems: list[str] = []
    for name in MIGRATED_FILES:
        source = sources.get(name)
        if source is None:
            problems.append("%s 不存在：无法确认对话框迁移" % name)
            continue
        code = strip_comments(source)
        if _ALERT_DIALOG in code:
            problems.append("%s 仍直接声明 %s：应改用对话框变体" % (name, _ALERT_DIALOG))
        if _DIALOG_REQUEST not in code:
            problems.append("%s 没有 DialogRequest：对话框变体没有接上" % name)
    return problems


def repo_sources() -> dict[str, str]:
    return {
        name: (REPO / name).read_text(encoding="utf-8", errors="replace")
        for name in MIGRATED_FILES
    }


# ---------------------------------------------------------------------------
# 正向契约
# ---------------------------------------------------------------------------

def test_四处确认选择框都走对话框变体():
    sources = repo_sources()
    problems = migration_violations(sources)
    assert problems == [], "对话框迁移被改回去了：\n" + "\n".join(problems)


# ---------------------------------------------------------------------------
# 红证明：故意写坏的源码必须被抓到
# ---------------------------------------------------------------------------

def _good_sources() -> dict[str, str]:
    return {
        MAIN_ACTIVITY: (
            "popups.show(\n"
            "    DialogRequest(objectId = \"a\", title = \"t\", confirmLabel = \"好\", onConfirm = {})\n"
            ")\n"
        ),
        ME_SUB_PAGE: (
            "popups.show(\n"
            "    DialogRequest(objectId = \"b\", title = \"t\", dismissLabel = \"取消\", onConfirm = {})\n"
            ")\n"
        ),
    }


def test_红证明_好样本不报红():
    assert migration_violations(_good_sources()) == []


def test_红证明_重新声明AlertDialog会红():
    sources = _good_sources()
    sources[MAIN_ACTIVITY] += "AlertDialog(onDismissRequest = {}, title = {}, text = {})\n"
    problems = migration_violations(sources)
    assert any(MAIN_ACTIVITY in p and "仍直接声明" in p for p in problems), problems


def test_红证明_只把导入写回来也算红():
    """绕过形态：不调用、只留 import，也会让下一个人顺手用回旧写法。"""
    sources = _good_sources()
    sources[ME_SUB_PAGE] += "import androidx.compose.material3.AlertDialog\n"
    assert any(ME_SUB_PAGE in p for p in migration_violations(sources))


def test_红证明_删掉DialogRequest会红():
    sources = _good_sources()
    sources[ME_SUB_PAGE] = "Text(\"没有弹窗\")\n"
    problems = migration_violations(sources)
    assert any(ME_SUB_PAGE in p and "没有 DialogRequest" in p for p in problems), problems


def test_红证明_注释里的AlertDialog不算数():
    """说明文字里提到 `AlertDialog` 不能把它当成真实声明。"""
    sources = _good_sources()
    sources[MAIN_ACTIVITY] += (
        "// 旧写法是 AlertDialog(onDismissRequest = ...)\n"
        "/* AlertDialog(title = ...) */\n"
    )
    assert migration_violations(sources) == []


def test_红证明_文件缺失会红():
    sources = _good_sources()
    del sources[ME_SUB_PAGE]
    problems = migration_violations(sources)
    assert any(ME_SUB_PAGE in p and "不存在" in p for p in problems), problems
