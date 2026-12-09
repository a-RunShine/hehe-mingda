# -*- coding: utf-8 -*-
"""弹窗宿主只挂在 App 根部的源码守门（#232，父规格 #231 的 Testing Decisions）。

为什么要守
    「App 根部只有一个宿主」是这套弹窗系统的核心承诺：遮罩、动效、返回键、
    焦点与读屏全部由那一个宿主负责。如果某个页面为了省事再挂一个 `PopupHost`，
    或者忘了在根部提供 `LocalPopupController`，界面看起来仍然能用，但「一次只开一张」
    和「关闭后焦点回到触发控件」会按页面分叉 —— 这种失败没有编译错误，也不会有测试红。

    唯一例外是截图夹具 `ParityScreens.kt`：它必须复刻真实根部，否则迁移后的底部
    弹层截不到。夹具仍然只允许一处，且不能扩散到其它 androidTest 文件。

设计（CODING_STANDARDS 第 1 条：守门必须自证会红）
    判定逻辑放在纯函数 [host_violations] 里，输入是「文件名 -> 源码」的字典，
    于是每条规则都能喂一段故意写坏的源码，断言它确实报红。
    如果哪天它退化成「永远返回空列表」，这些反例会立刻失败。

跑法：python -m pytest tests/test_android_popup_host.py -q
"""
from __future__ import annotations

import re
from pathlib import Path

from test_android_source_contract import iter_sources, strip_comments

REPO = Path(__file__).resolve().parent.parent
ANDROID = REPO / "android"

APP_ROOT = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/AppRoot.kt"
PARITY_SCREENS = (
    "android/app/src/androidTest/kotlin/edu/swun/aci/app/parity/ParityScreens.kt"
)

# 真实调用形态：行首（允许缩进）直接写 `PopupHost(`。
# 定义处写作 `fun PopupHost(`，因此不会被当成调用点。
_HOST_CALL = re.compile(r"^[ \t]*PopupHost\s*\(", re.M)
_PROVIDER = re.compile(r"LocalPopupController\s+provides")


def host_violations(sources: dict[str, str]) -> list[str]:
    """返回违反「根部单宿主」约定的地方（空列表 = 干净）。纯函数，可喂坏样本。

    两条边界：

    - **App 源码（`src/main`）里只允许 AppRoot 一处**。这是「一次只开一张」与
      焦点 / 读屏规则的唯一实现点。
    - **截图夹具 `ParityScreens.kt` 允许挂同一份宿主**：它复刻的是真实根部，
      不是 App 里多出来的一扇门；但它也只能有一处，且必须仍是那个文件。
      夹具之外（其它 androidTest 文件）再挂宿主仍然报红。
    """
    problems: list[str] = []

    call_sites: list[str] = []
    for name, source in sorted(sources.items()):
        code = strip_comments(source)
        count = len(_HOST_CALL.findall(code))
        call_sites.extend([name] * count)

    main_sites = [name for name in call_sites if "/src/main/" in name]
    harness_sites = [name for name in call_sites if "/src/androidTest/" in name]
    other_sites = [name for name in call_sites if name not in main_sites + harness_sites]

    if not call_sites:
        problems.append("没有任何文件挂载 PopupHost：弹窗请求会永远停在队列里")
    else:
        if len(main_sites) > 1:
            problems.append(
                "PopupHost 挂了 %d 处（%s）：只允许在 App 根部挂一次"
                % (len(main_sites), ", ".join(main_sites))
            )
        elif not main_sites:
            problems.append("App 源码里没有挂载 PopupHost：弹窗请求会永远停在队列里")
        elif main_sites[0] != APP_ROOT:
            problems.append(
                "PopupHost 挂在 %s：必须挂在 AppRoot 根部" % main_sites[0]
            )
        if len(harness_sites) > 1 or any(name != PARITY_SCREENS for name in harness_sites):
            problems.append(
                "PopupHost 在截图夹具里挂了 %s：只允许 ParityScreens.kt 一处"
                % (", ".join(harness_sites) or "0 处")
            )
        if other_sites:
            problems.append(
                "PopupHost 挂在非 App / 非夹具路径：%s" % ", ".join(other_sites)
            )

    app_root = sources.get(APP_ROOT)
    if app_root is None:
        problems.append("找不到 AppRoot.kt：无法确认弹窗宿主挂在根部")
    elif not _PROVIDER.search(strip_comments(app_root)):
        problems.append(
            "AppRoot.kt 没有提供 LocalPopupController：页面拿不到唯一控制器"
        )

    return problems


def repo_sources() -> dict[str, str]:
    return {
        path.relative_to(REPO).as_posix(): path.read_text(encoding="utf-8", errors="replace")
        for path in iter_sources(ANDROID)
    }


# ---------------------------------------------------------------------------
# 正向契约
# ---------------------------------------------------------------------------

def test_宿主只在AppRoot挂一次且根部提供控制器():
    sources = repo_sources()
    assert len(sources) >= 10, "只扫到 %d 个 Kotlin 文件" % len(sources)
    assert APP_ROOT in sources, "扫描集合里没有 AppRoot.kt"
    problems = host_violations(sources)
    assert problems == [], "弹窗宿主纪律被破坏：\n" + "\n".join(problems)


# ---------------------------------------------------------------------------
# 红证明：故意写坏的源码必须被抓到
# ---------------------------------------------------------------------------

def _good_sources() -> dict[str, str]:
    return {
        APP_ROOT: (
            "fun AppRoot() {\n"
            "    val popups = remember { PopupController() }\n"
            "    CompositionLocalProvider(LocalPopupController provides popups) {\n"
            "        Box { }\n"
            "        PopupHost(popups)\n"
            "    }\n"
            "}\n"
        ),
        "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/popup/PopupHost.kt": (
            "fun PopupHost(controller: PopupController) {\n"
            "    // 定义处不是调用点\n"
            "}\n"
        ),
    }


def test_红证明_好样本不报红():
    assert host_violations(_good_sources()) == []


def test_红证明_完全没挂宿主会红():
    sources = _good_sources()
    sources[APP_ROOT] = sources[APP_ROOT].replace("        PopupHost(popups)\n", "")
    assert any("没有任何文件挂载" in p for p in host_violations(sources))


def test_红证明_挂两处会红():
    sources = _good_sources()
    sources[APP_ROOT] += "\nfun AnotherRoot() {\n    PopupHost(popups)\n}\n"
    problems = host_violations(sources)
    assert any("挂了 2 处" in p for p in problems), problems


def test_红证明_挂在别的页面会红():
    sources = _good_sources()
    sources[APP_ROOT] = sources[APP_ROOT].replace("        PopupHost(popups)\n", "")
    sources["android/app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeScreen.kt"] = (
        "fun HomeScreen() {\n    PopupHost(controller)\n}\n"
    )
    problems = host_violations(sources)
    assert any("必须挂在 AppRoot 根部" in p for p in problems), problems


def test_红证明_根部没有提供控制器会红():
    sources = _good_sources()
    sources[APP_ROOT] = sources[APP_ROOT].replace(
        "CompositionLocalProvider(LocalPopupController provides popups) {\n",
        "CompositionLocalProvider {\n",
    )
    problems = host_violations(sources)
    assert any("没有提供 LocalPopupController" in p for p in problems), problems


def test_红证明_注释里的调用不算数():
    """说明文字里提到 `PopupHost(` 不能把它当成真实挂载。"""
    sources = _good_sources()
    sources["android/app/src/main/kotlin/edu/swun/aci/app/ui/app/Notes.kt"] = (
        "// 不要在页面里写 PopupHost(controller)\n"
        "/* PopupHost(popups) */\n"
        "val note = \"PopupHost(popups)\"\n"
    )
    assert host_violations(sources) == []


def test_红证明_截图夹具可以挂同一份宿主():
    """ParityScreens 复刻真实根部：允许挂一处，否则底部弹层截不到。"""
    sources = _good_sources()
    sources[PARITY_SCREENS] = (
        "fun ParityScreens() {\n"
        "    CompositionLocalProvider(LocalPopupController provides popups) {\n"
        "        PopupHost(popups)\n"
        "    }\n"
        "}\n"
    )
    assert host_violations(sources) == []


def test_红证明_截图夹具挂两处会红():
    sources = _good_sources()
    sources[PARITY_SCREENS] = (
        "fun ParityScreens() {\n"
        "    PopupHost(popups)\n"
        "    PopupHost(popups)\n"
        "}\n"
    )
    problems = host_violations(sources)
    assert any("截图夹具里挂了" in p for p in problems), problems


def test_红证明_夹具之外再挂宿主会红():
    sources = _good_sources()
    sources[PARITY_SCREENS] = "fun ParityScreens() {\n    PopupHost(popups)\n}\n"
    sources["android/app/src/androidTest/kotlin/edu/swun/aci/app/parity/Other.kt"] = (
        "fun Other() {\n    PopupHost(popups)\n}\n"
    )
    problems = host_violations(sources)
    assert any("截图夹具里挂了" in p for p in problems), problems
