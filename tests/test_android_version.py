# -*- coding: utf-8 -*-
"""安卓版本口径守门：`0.1.4` / `versionCode = 5`，界面只从 BuildConfig 读。

为什么要有它
    #125 把开发期一路涨到 3.10.2 / versionCode 20 的包收敛成首个正式版
    `0.1.0`（内部构建号重置为 1）。这条口径很容易在后续切片里被顺手改回去 ——
    改的人多半只是想「把版本号加一」，不会意识到当前号是发布基线；
    而 `versionCode` 只要不单调递增，真机安装会直接失败（INSTALL_FAILED_VERSION_DOWNGRADE），
    这在本地编译阶段完全看不见。

守两件事
    1. `android/app/build.gradle.kts` 的 `versionName` / `versionCode` 精确等于 0.1.4 / 5；
    2. 「我的」页与「关于」弹窗只消费 `BuildConfig.VERSION_NAME`，不许再出现写死的版本字面量
       （否则改 gradle 却不改界面，两处显示会分叉）。

判定都是纯函数（输入是源码文本），因此每条正向断言下面都配有注入坏样本的红证明
（CODING_STANDARDS 第 1 条）。
"""
from __future__ import annotations

import re
from pathlib import Path

# 剥注释只有一份实现（`test_android_source_contract.strip_comments`，按 Kotlin 词法走）。
# 这里不自己写 `re.sub(r"//.*$")`：那会把字符串里的 `//` 也当注释，于是
# `versionName = BuildConfig.VERSION_NAME` 这种真调用可能被误伤。
from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
APP_GRADLE = REPO / "android" / "app" / "build.gradle.kts"
MAIN_ACTIVITY = REPO / "android" / "app" / "src" / "main" / "kotlin" / "edu" / "swun" / "aci" / "app" / "MainActivity.kt"
ME_SCREEN = REPO / "android" / "app" / "src" / "main" / "kotlin" / "edu" / "swun" / "aci" / "app" / "ui" / "app" / "MeScreen.kt"

EXPECTED_VERSION_NAME = "0.1.4"
EXPECTED_VERSION_CODE = "5"

# 开发期的版本号：出现在正式版里就是没收敛干净。
STALE_VERSION_NAMES = ("3.10.2", "3.11.4", "3.17.1", "3.1.0", "3.0.1")

_VERSION_NAME = re.compile(r'versionName\s*=\s*"([^"]*)"')
_VERSION_CODE = re.compile(r"versionCode\s*=\s*([0-9]+)")


def version_problems(gradle_source: str) -> list[str]:
    """build.gradle.kts 里的版本口径必须精确是 0.1.4 / 5。

    先剥注释（`//` 与 `/* */`）：把 `versionName = "0.1.3"` 写进注释里只是说明，
    不是口径；反过来，注释里留一句旧版本号也不该把守门判红（那会让维护者去删注释，
    而不是去查真正写错的那一行）。
    """
    problems: list[str] = []
    code = strip_comments(gradle_source)
    names = _VERSION_NAME.findall(code)
    codes = _VERSION_CODE.findall(code)
    if names != [EXPECTED_VERSION_NAME]:
        problems.append(
            'versionName 应当恰好是一次 "%s"，实际 %r' % (EXPECTED_VERSION_NAME, names))
    if codes != [EXPECTED_VERSION_CODE]:
        problems.append(
            "versionCode 应当恰好是一次 %s，实际 %r" % (EXPECTED_VERSION_CODE, codes))
    for stale in STALE_VERSION_NAMES:
        if stale in code:
            problems.append("build.gradle.kts 里还留着开发期版本号 %s" % (stale,))
    return problems


def display_problems(ui_source: str) -> list[str]:
    """界面必须从 BuildConfig.VERSION_NAME 取版本，不许写死字面量。

    判定前先剥注释。旧实现是对整份源码做子串检查，于是「真实取数换成字面量、
    在注释里留一句 BuildConfig.VERSION_NAME」能让它返回 []（#125 评审 §3.4(b)）。
    剥注释之后，注释既不能提供「我在读 BuildConfig」的证据，也不会被当成写死版本。
    """
    problems: list[str] = []
    code = strip_comments(ui_source)
    if "BuildConfig.VERSION_NAME" not in code:
        problems.append(
            "界面没有消费 BuildConfig.VERSION_NAME：版本行会与 build.gradle.kts 分叉")
    for stale in STALE_VERSION_NAMES:
        if stale in code:
            problems.append("界面里写死了开发期版本号 %s" % (stale,))
    return problems


def me_footer_problems(ui_source: str) -> list[str]:
    """「我的」页页脚必须用应用名拼版本行，不许退回旧品牌名。

    纯函数（先剥注释）：`AppIdentity.DISPLAY_NAME` 是显示名的唯一 Kotlin 真源，
    页脚再写一遍 `SWUN-ACI` 会让桌面图标名与设置页页脚分叉。
    """
    problems: list[str] = []
    code = strip_comments(ui_source)
    if not re.search(r"AppIdentity\.DISPLAY_NAME[^\n]*v\$versionName", code):
        problems.append(
            "MeScreen 的页脚不再用 AppIdentity.DISPLAY_NAME 拼 v$versionName")
    for legacy in ("SWUN-ACI v$versionName", "SWUN 签到验证"):
        if legacy in code:
            problems.append("MeScreen 页脚仍写死旧品牌名 %r" % (legacy,))
    return problems


def _read(path: Path, hint: str) -> str:
    assert path.is_file(), "找不到 %s：%s" % (hint, path)
    return path.read_text(encoding="utf-8")


# ---------------------------------------------------------------------------
# 正向契约
# ---------------------------------------------------------------------------

def test_版本号是0_1_4且构建号为5():
    problems = version_problems(_read(APP_GRADLE, "app/build.gradle.kts"))
    assert problems == [], "\n".join(problems)


def test_我的页与关于弹窗从BuildConfig读版本():
    problems = display_problems(_read(MAIN_ACTIVITY, "MainActivity.kt"))
    assert problems == [], "\n".join(problems)
    # 「我的」页只接版本参数，不再自己拼版本号；品牌名走 AppIdentity。
    footer = me_footer_problems(_read(ME_SCREEN, "MeScreen.kt"))
    assert footer == [], "\n".join(footer)


# ---------------------------------------------------------------------------
# 反向契约：注入坏样本必须红
# ---------------------------------------------------------------------------

def test_守门能抓到页脚退回旧品牌名():
    """#358：页脚改成 `民大,Hehe v$versionName` 之后，退回旧名必须红。"""
    source = _read(ME_SCREEN, "MeScreen.kt")
    drifted = source.replace(
        '"${AppIdentity.DISPLAY_NAME} v$versionName · $buildDate"',
        '"SWUN-ACI v$versionName · $buildDate"',
        1,
    )
    assert drifted != source, "坏样本没有改到任何字符，红证明本身失效"
    problems = me_footer_problems(drifted)
    assert problems, "页脚退回 SWUN-ACI 居然没被抓到"


def test_守门能抓到页脚写死应用名不再引用真源():
    source = _read(ME_SCREEN, "MeScreen.kt")
    drifted = source.replace(
        "${AppIdentity.DISPLAY_NAME} v$versionName", "民大,Hehe v$versionName", 1
    )
    assert drifted != source
    problems = me_footer_problems(drifted)
    assert any("AppIdentity.DISPLAY_NAME" in p for p in problems), problems


def test_守门能抓到版本号被改回开发期():
    source = _read(APP_GRADLE, "app/build.gradle.kts")
    drifted = source.replace('versionName = "0.1.4"', 'versionName = "3.10.2"', 1)
    assert drifted != source, "坏样本没有改到任何字符，红证明本身失效"
    problems = version_problems(drifted)
    assert problems, "版本号改回 3.10.2 居然没被抓到"
    assert any("3.10.2" in p for p in problems), problems


def test_守门能抓到构建号被加一():
    source = _read(APP_GRADLE, "app/build.gradle.kts")
    drifted = source.replace("versionCode = 5", "versionCode = 6", 1)
    assert drifted != source
    problems = version_problems(drifted)
    assert problems, "构建号被改居然没抓到"


def test_守门能抓到版本号停在上一版():
    """0.1.3 / versionCode 4 是上一发布口径，留在 0.1.4 包里必须红。"""
    source = _read(APP_GRADLE, "app/build.gradle.kts")
    drifted = source.replace('versionName = "0.1.4"', 'versionName = "0.1.3"', 1)
    drifted = drifted.replace("versionCode = 5", "versionCode = 4", 1)
    assert drifted != source
    problems = version_problems(drifted)
    assert problems, "退回 0.1.3 / 4 居然没被抓到"
    assert any("0.1.4" in p or "versionName" in p for p in problems), problems
    assert any("versionCode" in p for p in problems), problems


def test_守门能抓到界面写死版本号():
    source = _read(MAIN_ACTIVITY, "MainActivity.kt")
    drifted = source.replace("versionName = BuildConfig.VERSION_NAME",
                             'versionName = "3.10.2"', 1)
    assert drifted != source, "坏样本没有改到任何字符，红证明本身失效"
    problems = display_problems(drifted)
    assert problems, "界面写死版本号居然没抓到"


def test_守门能抓到界面丢掉BuildConfig():
    assert display_problems("versionName = \"0.1.2\""), "完全不读 BuildConfig 居然全绿"
    assert display_problems(""), "空源码居然全绿"


def test_守门能抓到真取数换成字面量且注释留旧名():
    """[P1 红证明] #125 评审 §3.4(b) 的实测逃逸样本：判定函数**自己**必须红。

    旧实现只做整份源码的子串检查：把真实取数换成字面量、再在注释里留一句
    `BuildConfig.VERSION_NAME`，`display_problems()` 返回 []（只有红证明的锚点断言
    先红，判定函数本身没红）。剥注释之后，注释不能再提供「我在读 BuildConfig」的证据。
    """
    source = _read(MAIN_ACTIVITY, "MainActivity.kt")
    drifted = source.replace(
        "versionName = BuildConfig.VERSION_NAME",
        'versionName = "0.1.1",',
        1,
    )
    assert drifted != source, "锚点失效：MainActivity 里没有 versionName = BuildConfig.VERSION_NAME"
    # 注释里留着旧写法 —— 正是评审用的那个逃逸样本。
    drifted += "\n// 以前这里是 versionName = BuildConfig.VERSION_NAME\n"
    problems = display_problems(drifted)
    assert problems, (
        "真实取数已被换成字面量，但注释里的 BuildConfig.VERSION_NAME 让判定函数放行了"
        "（#125 评审 §3.4(b) 的假绿）")
    assert any("BuildConfig" in p for p in problems), problems


def test_注释里的开发期版本号不算写死():
    """剥注释的另一半：注释**不该**把正确的实现判红。

    旧实现 `stale in ui_source` 会让一句「上一版是 3.10.2」的说明文字把守门打红，
    维护者只能去删注释 —— 那不是守门该做的事。
    """
    clean = (
        "// 上一版这里是 3.10.2，已收敛为 0.1.4\n"
        "/* 3.11.4 是开发期末尾的版本 */\n"
        "versionName = BuildConfig.VERSION_NAME,\n"
    )
    assert display_problems(clean) == [], display_problems(clean)


def test_build_gradle注释里的版本号不算口径():
    """`version_problems` 同样剥注释：注释里的 `versionName = "0.1.4"` 不是口径。"""
    source = _read(APP_GRADLE, "app/build.gradle.kts")
    sourced = source + '\n// versionName = "3.10.2"\n'
    assert version_problems(sourced) == [], version_problems(sourced)


def test_守门能抓到gradle真版本号变成两次():
    """剥注释没把真口径一起剥掉：真写两次仍然必须红。"""
    source = _read(APP_GRADLE, "app/build.gradle.kts")
    drifted = source.replace(
        'versionName = "0.1.4"',
        'versionName = "0.1.4"\n        versionName = "0.1.4"',
        1,
    )
    assert drifted != source
    problems = version_problems(drifted)
    assert problems, "versionName 出现两次居然全绿"
