# -*- coding: utf-8 -*-
"""#241 的弹窗契约守门：全仓只有一个弹窗实现，页面不再各写各的。

为什么要守
    父规格 #231 的第 12 节把最后一步定为 contract：迁移完成后，`AlertDialog` 与
    `Dialog(` 只允许出现在弹窗模块内；宿主只在根部挂载；页面不再自己处理遮罩、
    返回键与焦点。这些约束都不会让编译或 JVM 单测变红 —— 有人顺手写回一个
    `AlertDialog`，或者为了省事在某个页面再挂一次宿主，界面看起来照常能用，
    但「一次只开一张」「关闭后焦点回归」「减弱动态」会按页面分叉。

    本文件是 #232 的宿主守门与 #233 的迁移守门的**全仓版本**：前两者只钉住当时
    改过的文件，本票把它们收成一条全局契约。

设计（CODING_STANDARDS 第 1 条：守门必须自证会红）
    判定逻辑全部放在纯函数里，输入是「文件名 -> 源码」的字典，于是每条规则都能
    喂一段故意写坏的源码，断言它确实报红。如果哪天它退化成「永远返回空列表」，
    这些反例会立刻失败。

    每条规则同时覆盖删除形态与绕过形态：
    - 对话框：直接调用、只留 import、注释里提到（后者必须放行）；
    - 宿主：页面自己挂、同一份源码挂两次、根部没挂；
    - 返回键：页面自己挂。

跑法：python -m pytest tests/test_android_popup_contract.py -q
"""
from __future__ import annotations

import re
from pathlib import Path

from test_android_source_contract import iter_sources, strip_comments

REPO = Path(__file__).resolve().parent.parent
ANDROID = REPO / "android"

POPUP_DIR = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/popup/"
POPUP_HOST = POPUP_DIR + "PopupHost.kt"
POPUP_MODEL = POPUP_DIR + "PopupModel.kt"
POPUP_SPOTLIGHT = POPUP_DIR + "PopupSpotlight.kt"
GUIDE_DIR = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/guide/"
APP_ROOT = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/AppRoot.kt"
MAIN_ACTIVITY = "android/app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt"
PARITY_SCREENS = "android/app/src/androidTest/kotlin/edu/swun/aci/app/parity/ParityScreens.kt"

# 直接调用 `Dialog(`，不匹配 `PopupDialog(` / `CorruptDetailDialog(` 这类函数名。
_DIALOG_CALL = re.compile(r"(?<![A-Za-z0-9_])Dialog\s*\(")
_ALERT_DIALOG = re.compile(r"(?<![A-Za-z0-9_])AlertDialog(?![A-Za-z0-9_])")
_DIALOG_IMPORT = "androidx.compose.ui.window.Dialog"
_ALERT_DIALOG_IMPORT = "androidx.compose.material3.AlertDialog"
_SET_DIM_AMOUNT = "setDimAmount("
# 旧抽屉 / 旧清单自画的遮罩色（#241 前散在 CourseDrawers 与 HomeScreen 里）。
_LEGACY_SCRIM = "0x57101418"

# 行首（允许缩进）的调用；定义处 `fun PopupHost(` 前面还有修饰词，不会被当成调用点。
# 允许全限定名（`edu.swun.aci.app.ui.app.AppPopupHost(`），但不匹配 `fun PopupHost(` 定义处。
_HOST_DIRECT = re.compile(r"^[ \t]*(?:[A-Za-z0-9_]+\.)*PopupHost\s*\(", re.M)
_HOST_WRAPPER = re.compile(r"^[ \t]*(?:[A-Za-z0-9_]+\.)*AppPopupHost\s*\(", re.M)

# 返回键只允许出现在弹窗宿主与两个互斥的根里；页面自己挂就是在分叉关闭行为。
_BACK_HANDLER = re.compile(r"(?<![A-Za-z0-9_])BackHandler\s*(?:\(|\{)")
_BACK_HANDLER_IMPORT = "androidx.activity.compose.BackHandler"
SECONDARY_NAV_HOST = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/SecondaryNavHost.kt"
_BACK_HANDLER_ALLOWED = {APP_ROOT, MAIN_ACTIVITY}

_HOST_DIRECT_ALLOWED = {APP_ROOT, PARITY_SCREENS}
_HOST_WRAPPER_ALLOWED = {APP_ROOT, MAIN_ACTIVITY}


def _in_popup_module(name: str) -> bool:
    return name.startswith(POPUP_DIR)


def dialog_violations(sources: dict[str, str]) -> list[str]:
    """返回弹窗模块之外仍然直接使用 `AlertDialog` / `Dialog(` 的地方。"""
    problems: list[str] = []
    for name, source in sorted(sources.items()):
        if _in_popup_module(name):
            continue
        code = strip_comments(source)
        if _ALERT_DIALOG.search(code):
            problems.append("%s 仍直接使用 AlertDialog：应改用弹窗系统的请求" % name)
        if _DIALOG_CALL.search(code):
            problems.append("%s 仍直接调用 Dialog(：应改用弹窗系统的请求" % name)
        if _DIALOG_IMPORT in code:
            problems.append("%s 仍 import %s" % (name, _DIALOG_IMPORT))
        if _ALERT_DIALOG_IMPORT in code:
            problems.append("%s 仍 import %s" % (name, _ALERT_DIALOG_IMPORT))
        if _SET_DIM_AMOUNT in code:
            problems.append("%s 仍自己调 setDimAmount(：遮罩浓度应由宿主令牌决定" % name)
        if _LEGACY_SCRIM in code:
            problems.append("%s 仍自画旧遮罩色 %s：应交给宿主" % (name, _LEGACY_SCRIM))
    return problems


def back_handler_violations(sources: dict[str, str]) -> list[str]:
    """返回页面自己处理返回键的地方（弹窗模块与两个根除外）。"""
    problems: list[str] = []
    for name, source in sorted(sources.items()):
        if _in_popup_module(name) or name in _BACK_HANDLER_ALLOWED:
            continue
        code = strip_comments(source)
        if _BACK_HANDLER.search(code) or _BACK_HANDLER_IMPORT in code:
            problems.append(
                "%s 自己挂了 BackHandler：弹窗的返回键必须由宿主统一处理" % name
            )
    return problems


def host_violations(sources: dict[str, str]) -> list[str]:
    """返回违反「宿主只在根部挂一次」的地方。

    两个互斥的根：
    - [APP_ROOT] 的三页壳是唯一的正式挂载，经由 `AppPopupHost` 包装；
    - [MAIN_ACTIVITY] 的先锋验收面板是另一套壳，与三页壳同一时刻只会有一个在树上，
      所以也必须有宿主（否则那一侧打开的弹窗只会停在队列里）。

    截图夹具 [PARITY_SCREENS] 允许直接挂同一份 `PopupHost`：它复刻的是真实根部。
    除此之外的任何文件（也就是任何页面）再挂宿主都报红。
    """
    problems: list[str] = []

    direct_sites: dict[str, int] = {}
    wrapper_sites: dict[str, int] = {}
    for name, source in sorted(sources.items()):
        code = strip_comments(source)
        direct = len(_HOST_DIRECT.findall(code))
        wrapper = len(_HOST_WRAPPER.findall(code))
        if direct:
            direct_sites[name] = direct
        if wrapper:
            wrapper_sites[name] = wrapper

    for name in direct_sites:
        if name not in _HOST_DIRECT_ALLOWED:
            problems.append("%s 直接挂了 PopupHost：页面不允许自己挂宿主" % name)
    for name in wrapper_sites:
        if name not in _HOST_WRAPPER_ALLOWED:
            problems.append("%s 挂了 AppPopupHost：弹窗宿主只允许挂在根部" % name)

    # 宿主实现也只能有一份：定义必须留在弹窗模块内。
    for name, source in sorted(sources.items()):
        if _in_popup_module(name):
            continue
        if re.search(r"fun\s+PopupHost\s*\(", strip_comments(source)):
            problems.append("%s 自己定义了 PopupHost：宿主实现只允许在弹窗模块内" % name)

    if direct_sites.get(APP_ROOT, 0) != 1:
        problems.append("AppRoot.kt 的宿主包装必须恰好调用一次 PopupHost")
    if wrapper_sites.get(APP_ROOT, 0) != 1:
        problems.append("AppRoot.kt 必须在根部挂一次 AppPopupHost")
    if wrapper_sites.get(MAIN_ACTIVITY, 0) != 1:
        problems.append("MainActivity.kt 的先锋验收面板必须挂一次 AppPopupHost")
    if direct_sites.get(PARITY_SCREENS, 0) != 1:
        problems.append("ParityScreens.kt 必须挂一次 PopupHost 以复刻真实根部")

    if any(count > 1 for count in direct_sites.values()):
        problems.append("同一文件里挂了多次 PopupHost：只允许一处")
    if any(count > 1 for count in wrapper_sites.values()):
        problems.append("同一文件里挂了多次 AppPopupHost：只允许一处")

    return problems


_FLOATING_RESOLVE = re.compile(r"when\s*\(\s*FloatingCardLayoutPolicy\.resolve\(", re.S)
_FLOATING_SHEET_BRANCH = re.compile(
    r"FloatingCardLayout\.BOTTOM_SHEET\s*->\s*FloatingCardBottomSheet\s*\(", re.S
)
_FLOATING_SHEET_BODY = re.compile(
    r"fun\s+FloatingCardBottomSheet\s*\(.*?\)\s*\{(.*?)\n\}", re.S
)


def floating_card_layout_wiring_problems(sources: dict[str, str]) -> list[str]:
    """浮动卡片分支必须消费 `FloatingCardLayoutPolicy`，且降级结果真的走弹层壳。"""
    src = strip_comments(sources.get(POPUP_HOST, ""))
    problems: list[str] = []
    if not _FLOATING_RESOLVE.search(src):
        problems.append(
            "PopupHost 没有用可用宽高调用 FloatingCardLayoutPolicy.resolve："
            "小屏 / 横屏降级策略没有消费者"
        )
    if not _FLOATING_SHEET_BRANCH.search(src):
        problems.append(
            "PopupHost 的 BOTTOM_SHEET 分支没有转去 FloatingCardBottomSheet："
            "策略结果不影响渲染"
        )
    sheet = _FLOATING_SHEET_BODY.search(src)
    if sheet is None:
        problems.append("找不到 FloatingCardBottomSheet：降级后没有底部弹层壳")
    else:
        body = sheet.group(1)
        if "PopupBottomSheet(" not in body:
            problems.append("FloatingCardBottomSheet 没有复用 PopupBottomSheet 的壳")
        for slot in ("content =", "actions ="):
            if slot not in body:
                problems.append(
                    "FloatingCardBottomSheet 没有把同一份%s交给弹层壳" % slot.strip(" =")
                )
    return problems


_SPOTLIGHT_DISPATCH = re.compile(
    r"is\s+SpotlightGuideRequest\s*->\s*PopupSpotlightGuide\s*\(", re.S
)
# 构造请求的调用点。`data class SpotlightGuideRequest(` 定义处也长这样，
# 所以「页面」判定直接排除整个弹窗模块。
_SPOTLIGHT_REQUEST_CALL = re.compile(r"(?<![A-Za-z0-9_])SpotlightGuideRequest\s*\(")
# 宿主之外直接画聚光灯层，等于页面自己接管遮罩、返回键与焦点。
_SPOTLIGHT_OVERLAY_CALL = re.compile(r"(?<![A-Za-z0-9_])PopupSpotlightGuide\s*\(")
# 三条「调用形态」检查：只 import 类名不算落地，必须真的调用。
# 否则把行为删掉、只留 import，检查仍然全绿（CODING_STANDARDS 第 1 条）。
_SPOTLIGHT_BACK_HANDLER = re.compile(r"BackHandler\s*\{\s*requestExit\s*\(")
_SPOTLIGHT_FOCUS_REQUEST = re.compile(r"requestFocus\s*\(\s*\)")
_SPOTLIGHT_GEOMETRY_CALL = re.compile(
    r"SpotlightGuideGeometry\s*\.\s*(?:hole|bubble|scrimBands)\s*\("
)


def spotlight_variant_problems(sources: dict[str, str]) -> list[str]:
    """第五种变体必须真的接进宿主，且聚光灯层留在弹窗模块、不能用独立 Dialog。

    第 0 票最容易回退的两处：
    - 请求模型加了枚举，但宿主没有分发分支 —— 引导只会停在队列里；
    - 聚光灯为了省事改用 `Dialog` 窗口 —— 目标控件在页面窗口里，洞内点击
      与锚点坐标会同时失效，而界面看起来仍然「能弹出来」。
    """
    problems: list[str] = []
    model = strip_comments(sources.get(POPUP_MODEL, ""))
    host = strip_comments(sources.get(POPUP_HOST, ""))
    spotlight = strip_comments(sources.get(POPUP_SPOTLIGHT, ""))

    if "SPOTLIGHT_GUIDE" not in model:
        problems.append("PopupVariant 没有 SPOTLIGHT_GUIDE：第五种变体没有落地")
    if not _SPOTLIGHT_DISPATCH.search(host):
        problems.append(
            "PopupHost 没有分发 SpotlightGuideRequest：新变体没有消费者"
        )
    if not spotlight:
        problems.append("弹窗模块里找不到 PopupSpotlight.kt：聚光灯层没有实现")
        return problems

    if _DIALOG_CALL.search(spotlight) or _ALERT_DIALOG.search(spotlight):
        problems.append(
            "聚光灯层用了独立 Dialog 窗口：洞内点击与窗口坐标都会失效"
        )
    if not _SPOTLIGHT_BACK_HANDLER.search(spotlight):
        problems.append("聚光灯层的 BackHandler 没有调用 requestExit：返回键不等于退出")
    if not _SPOTLIGHT_FOCUS_REQUEST.search(spotlight):
        problems.append("聚光灯层没有请求焦点：焦点没有落到气泡按钮")
    for requester in ("continueFocus", "skipFocus"):
        if not re.search(r"focusRequester\s*\(\s*%s\s*\)" % requester, spotlight):
            problems.append(
                "聚光灯层没有把 %s 挂到气泡按钮上：焦点入口缺失" % requester
            )
    if not _SPOTLIGHT_GEOMETRY_CALL.search(spotlight):
        problems.append(
            "聚光灯层没有调用 SpotlightGuideGeometry 的 hole / bubble / scrimBands："
            "几何算在绘制分支里，JVM 单测覆盖不到"
        )
    return problems


def page_spotlight_violations(sources: dict[str, str]) -> list[str]:
    """页面不能自己构造聚光灯请求：页面侧只允许挂锚点修饰符。

    请求里带着锚点提供者、三条动作与主按钮可用性，谁构造它，谁就接管了引导的
    遮罩、返回键与焦点。构造点只允许留在弹窗模块、引导模块与截图夹具。
    """
    problems: list[str] = []
    for name, source in sorted(sources.items()):
        # 测试源码可以构造请求（单测与截图夹具），页面与页面级壳不行。
        if _in_popup_module(name) or name.startswith(GUIDE_DIR):
            continue
        if "/src/test/" in name or "/src/androidTest/" in name:
            continue
        code = strip_comments(source)
        if _SPOTLIGHT_REQUEST_CALL.search(code):
            problems.append(
                "%s 自己构造 SpotlightGuideRequest：页面只挂锚点，引导请求交给引导模块" % name
            )
        if _SPOTLIGHT_OVERLAY_CALL.search(code):
            problems.append(
                "%s 直接调用聚光灯层：遮罩、返回键与焦点只允许宿主分发" % name
            )
    return problems


# 引导的状态判断只允许留在引导模块（弹窗模块也不碰）：页面若直接 import
# planner / session 自己算「该不该弹、这一步完成没有」，状态机就散回 UI，
# 会话的存储与动作边界同时失效。存储只由启动壳与引导模块持有。
_GUIDE_STATE_TOKENS = ("FunctionGuidePlanner", "FunctionGuideSession")
_GUIDE_STORE_TOKEN = "FunctionGuideStore"
_GUIDE_STORE_ALLOWED = {MAIN_ACTIVITY, APP_ROOT}


def guide_state_bypass_violations(sources: dict[str, str]) -> list[str]:
    """返回页面 / 页面壳绕过引导状态机的地方。

    - `FunctionGuidePlanner` / `FunctionGuideSession`：只允许出现在引导模块、
      弹窗模块与测试源码里。
    - `FunctionGuideStore`：只允许出现在引导模块、`MainActivity.kt`、`AppRoot.kt`
      与测试源码里。
    """
    problems: list[str] = []
    for name, source in sorted(sources.items()):
        if "/src/test/" in name or "/src/androidTest/" in name:
            continue
        in_guide = name.startswith(GUIDE_DIR)
        in_popup = name.startswith(POPUP_DIR)
        code = strip_comments(source)
        if not (in_guide or in_popup):
            for token in _GUIDE_STATE_TOKENS:
                if token in code:
                    problems.append(
                        "%s 引用了 %s：页面不自己做引导状态判断，交给 FunctionGuideSession"
                        % (name, token)
                    )
        if not in_guide and name not in _GUIDE_STORE_ALLOWED:
            if _GUIDE_STORE_TOKEN in code:
                problems.append(
                    "%s 引用了 FunctionGuideStore：存储只由启动壳与引导模块持有" % name
                )
    return problems


# 引导模块只观察状态，不写值守配置。写进来的调用会绕过「用户亲手打开开关」这一
# 前提：引导自己在用户没点的时候把 dutyEnabled 改成 true，首页会显示一个假的开启态。
_GUIDE_FORBIDDEN_WRITES = (
    ("saveDutyEnabled", "引导不能替用户打开值守开关，只能观察落盘后的状态"),
    ("sign_config", "引导不碰值守配置的文件"),
    ("SignerConfig", "引导不碰值守配置的类型"),
    ("saveConfig(", "引导不直接写配置"),
)


def guide_write_violations(sources: dict[str, str]) -> list[str]:
    """返回功能引导模块里出现的值守配置写入。"""
    problems: list[str] = []
    for name, source in sorted(sources.items()):
        if not name.startswith(GUIDE_DIR):
            continue
        code = strip_comments(source)
        for token, why in _GUIDE_FORBIDDEN_WRITES:
            if token in code:
                problems.append("%s 出现 %s：%s" % (name, token, why))
    return problems


def repo_sources() -> dict[str, str]:
    return {
        path.relative_to(REPO).as_posix(): path.read_text(encoding="utf-8", errors="replace")
        for path in iter_sources(ANDROID)
    }


# ---------------------------------------------------------------------------
# 正向契约
# ---------------------------------------------------------------------------

def test_弹窗模块之外没有直接使用AlertDialog或Dialog():
    sources = repo_sources()
    assert len(sources) >= 20, "只扫到 %d 个 Kotlin 文件" % len(sources)
    problems = dialog_violations(sources)
    assert problems == [], "弹窗契约被破坏：\n" + "\n".join(problems)


def test_页面不自己处理弹窗的返回键():
    problems = back_handler_violations(repo_sources())
    assert problems == [], "返回键纪律被破坏：\n" + "\n".join(problems)


def _nested_navigation_problems(source: str) -> list[str]:
    code = strip_comments(source)
    return [] if ("PredictiveBackHandler(enabled = scene.target != null && popups.current == null)" in code
                  and "seatNavigation?.takeIf { it.handlesNestedBack }" in code and "nested.backFromNested()" in code
                  and "currentNested?.nestedBackTarget == session.nestedTarget" in code) else [
        "二级导航的嵌套返回必须让位于当前弹窗"
    ]


def test_二级导航返回让位于弹窗():
    source = repo_sources()[SECONDARY_NAV_HOST]
    assert not _nested_navigation_problems(source)
    broken = source.replace("scene.target != null && popups.current == null", "scene.target != null", 1)
    assert broken != source
    assert _nested_navigation_problems(broken)
    wrong_leaf = source.replace("currentNested?.nestedBackTarget == session.nestedTarget", "true", 1)
    assert wrong_leaf != source
    assert _nested_navigation_problems(wrong_leaf)



def test_宿主只在两个互斥的根部各挂一次():
    problems = host_violations(repo_sources())
    assert problems == [], "宿主纪律被破坏：\n" + "\n".join(problems)


def test_小屏横屏降级接到真实渲染分支():
    problems = floating_card_layout_wiring_problems(repo_sources())
    assert problems == [], "浮动卡片降级没有落地：\n" + "\n".join(problems)


def test_聚光灯变体在宿主分发里且不用独立Dialog():
    problems = spotlight_variant_problems(repo_sources())
    assert problems == [], "聚光灯变体没有落地：\n" + "\n".join(problems)


def test_页面不自己构造聚光灯请求():
    problems = page_spotlight_violations(repo_sources())
    assert problems == [], "页面绕过了锚点注册：\n" + "\n".join(problems)


def test_页面不绕过引导状态判断():
    problems = guide_state_bypass_violations(repo_sources())
    assert problems == [], "引导状态判断散回了页面：\n" + "\n".join(problems)


def test_引导模块不写值守配置():
    problems = guide_write_violations(repo_sources())
    assert problems == [], "引导绕过了「用户亲手打开开关」：\n" + "\n".join(problems)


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
            "        AppPopupHost(popups)\n"
            "        BackHandler { }\n"
            "    }\n"
            "}\n"
            "@Composable\n"
            "internal fun AppPopupHost(controller: PopupController) {\n"
            "    PopupHost(controller)\n"
            "}\n"
        ),
        MAIN_ACTIVITY: (
            "fun Content() {\n"
            "    if (pioneer) {\n"
            "        PoC()\n"
            "        AppPopupHost(popups)\n"
            "    } else {\n"
            "        AppContent()\n"
            "    }\n"
            "    BackHandler { }\n"
            "}\n"
        ),
        PARITY_SCREENS: (
            "fun ParityScreens() {\n"
            "    PopupHost(popups)\n"
            "}\n"
        ),
        POPUP_HOST: (
            "fun PopupHost(controller: PopupController) {\n"
            "    Dialog(onDismissRequest = {}, properties = DialogProperties()) { }\n"
            "    BackHandler { }\n"
            "    AlertDialog(onDismissRequest = {})\n"
            "    when (request) {\n"
            "        is SpotlightGuideRequest -> PopupSpotlightGuide(request)\n"
            "    }\n"
            "}\n"
            "@Composable\n"
            "fun Layout() {\n"
            "    when (FloatingCardLayoutPolicy.resolve(w, h)) {\n"
            "        FloatingCardLayout.FLOATING_CARD -> FloatingCard()\n"
            "        FloatingCardLayout.BOTTOM_SHEET -> FloatingCardBottomSheet()\n"
            "    }\n"
            "}\n"
            "@Composable\n"
            "fun FloatingCardBottomSheet() {\n"
            "    PopupBottomSheet(\n"
            "        content = { body() },\n"
            "        actions = { footer() },\n"
            "    )\n"
            "}\n"
        ),
        POPUP_MODEL: (
            "enum class PopupVariant {\n"
            "    DIALOG, FLOATING_CARD, BOTTOM_SHEET, FULL_SCREEN, SPOTLIGHT_GUIDE\n"
            "}\n"
        ),
        POPUP_SPOTLIGHT: (
            "fun PopupSpotlightGuide(request: SpotlightGuideRequest) {\n"
            "    val continueFocus = FocusRequester()\n"
            "    val skipFocus = FocusRequester()\n"
            "    BackHandler { requestExit() }\n"
            "    Button(Modifier.focusRequester(continueFocus)) { }\n"
            "    TextButton(Modifier.focusRequester(skipFocus)) { }\n"
            "    LaunchedEffect(Unit) { runCatching { continueFocus.requestFocus() } }\n"
            "    SpotlightGuideGeometry.hole(null, window, 0f)\n"
            "}\n"
        ),
        "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeScreen.kt": (
            "fun HomeScreen() {\n"
            "    // 旧写法是 BackHandler { onDismiss() }\n"
            "    // 旧写法是 AlertDialog(onDismissRequest = {})\n"
            "    Box { }\n"
            "}\n"
        ),
        GUIDE_DIR + "FunctionGuideSession.kt": (
            "class FunctionGuideSession(private val store: FunctionGuideStore) {\n"
            "    fun onFacts(facts: GuideFacts) = FunctionGuidePlanner.plan(facts, null, emptySet())\n"
            "}\n"
        ),
    }


def test_红证明_好样本不报红():
    good = _good_sources()
    assert dialog_violations(good) == []
    assert back_handler_violations(good) == []
    assert host_violations(good) == []
    assert spotlight_variant_problems(good) == []
    assert page_spotlight_violations(good) == []
    assert guide_state_bypass_violations(good) == []
    assert guide_write_violations(good) == []


def test_红证明_重新声明AlertDialog会红():
    sources = _good_sources()
    name = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeScreen.kt"
    sources[name] += "AlertDialog(onDismissRequest = {}, title = {}, text = {})\n"
    assert any("AlertDialog" in p for p in dialog_violations(sources))


def test_红证明_直接调用Dialog会红():
    sources = _good_sources()
    name = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeScreen.kt"
    sources[name] += "Dialog(onDismissRequest = {}) { }\n"
    assert any("Dialog(" in p for p in dialog_violations(sources))


def test_红证明_只把Dialog的import写回来也算红():
    sources = _good_sources()
    name = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeScreen.kt"
    sources[name] += "import androidx.compose.ui.window.Dialog\n"
    assert any("import" in p for p in dialog_violations(sources))


def test_红证明_自己调setDimAmount会红():
    sources = _good_sources()
    name = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeScreen.kt"
    sources[name] += "window.setDimAmount(0.34f)\n"
    assert any("setDimAmount" in p for p in dialog_violations(sources))


def test_红证明_自画旧遮罩色会红():
    sources = _good_sources()
    name = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeScreen.kt"
    sources[name] += "val mask = Color(0x57101418)\n"
    assert any("旧遮罩" in p for p in dialog_violations(sources))


def test_红证明_注释里的弹窗写法不算数():
    sources = _good_sources()
    name = "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/Notes.kt"
    sources[name] = (
        "// 不要在页面里写 AlertDialog(onDismissRequest = {})\n"
        "/* Dialog(onDismissRequest = {}) { } */\n"
        "val note = \"PopupHost(popups)\"\n"
    )
    assert dialog_violations(sources) == []
    assert host_violations(sources) == []


def test_红证明_页面自己挂宿主会红():
    sources = _good_sources()
    sources["android/app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeScreen.kt"] += (
        "fun Sneaky() {\n"
        "    AppPopupHost(popups)\n"
        "}\n"
    )
    assert any("页面不允许自己挂宿主" in p or "只允许挂在根部" in p
               for p in host_violations(sources))


def test_红证明_同一文件挂两次宿主会红():
    sources = _good_sources()
    sources[APP_ROOT] += "\nfun AnotherRoot() {\n    AppPopupHost(popups)\n}\n"
    assert any("多次" in p for p in host_violations(sources))


def test_红证明_根部没挂宿主会红():
    sources = _good_sources()
    sources[APP_ROOT] = sources[APP_ROOT].replace("        AppPopupHost(popups)\n", "")
    assert any("AppRoot.kt 必须在根部挂一次" in p for p in host_violations(sources))


def test_红证明_页面自己定义宿主会红():
    sources = _good_sources()
    sources["android/app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeScreen.kt"] += (
        "fun PopupHost(controller: PopupController) { }\n"
    )
    assert any("自己定义了 PopupHost" in p for p in host_violations(sources))


def test_红证明_页面自己挂返回键会红():
    sources = _good_sources()
    sources["android/app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeScreen.kt"] += (
        "fun Sheet() {\n    BackHandler { onDismiss() }\n}\n"
    )
    assert any("BackHandler" in p for p in back_handler_violations(sources))


def test_红证明_只留BackHandler的import也算红():
    sources = _good_sources()
    sources["android/app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeScreen.kt"] += (
        "import androidx.activity.compose.BackHandler\n"
    )
    assert any("BackHandler" in p for p in back_handler_violations(sources))


def test_红证明_降级策略没有消费者会红():
    sources = _good_sources()
    sources[POPUP_HOST] = sources[POPUP_HOST].replace(
        "when (FloatingCardLayoutPolicy.resolve(w, h))", "when (FloatingCardLayout.FLOATING_CARD)"
    )
    assert any(
        "FloatingCardLayoutPolicy.resolve" in p
        for p in floating_card_layout_wiring_problems(sources)
    )


def test_红证明_降级结果没换渲染分支会红():
    sources = _good_sources()
    sources[POPUP_HOST] = sources[POPUP_HOST].replace(
        "FloatingCardLayout.BOTTOM_SHEET -> FloatingCardBottomSheet()",
        "FloatingCardLayout.BOTTOM_SHEET -> FloatingCard()",
    )
    assert any(
        "BOTTOM_SHEET 分支" in p
        for p in floating_card_layout_wiring_problems(sources)
    )


def test_红证明_降级后没有弹层壳会红():
    sources = _good_sources()
    sources[POPUP_HOST] = sources[POPUP_HOST].replace("PopupBottomSheet(", "Box(")
    assert any(
        "PopupBottomSheet" in p
        for p in floating_card_layout_wiring_problems(sources)
    )


def test_红证明_聚光灯没有接进宿主会红():
    sources = _good_sources()
    sources[POPUP_HOST] = sources[POPUP_HOST].replace(
        "is SpotlightGuideRequest -> PopupSpotlightGuide(request)", "is SpotlightGuideRequest -> {}"
    )
    assert any(
        "SpotlightGuideRequest" in p
        for p in spotlight_variant_problems(sources)
    )


def test_红证明_聚光灯改用独立Dialog会红():
    sources = _good_sources()
    sources[POPUP_SPOTLIGHT] += "Dialog(onDismissRequest = {}) { }\n"
    assert any(
        "独立 Dialog" in p
        for p in spotlight_variant_problems(sources)
    )


def test_红证明_聚光灯没有返回键会红():
    sources = _good_sources()
    sources[POPUP_SPOTLIGHT] = sources[POPUP_SPOTLIGHT].replace(
        "BackHandler { requestExit() }\n", "")
    assert any(
        "BackHandler" in p
        for p in spotlight_variant_problems(sources)
    )


def test_红证明_聚光灯没有请求焦点会红():
    sources = _good_sources()
    sources[POPUP_SPOTLIGHT] = sources[POPUP_SPOTLIGHT].replace(".requestFocus()", "")
    assert any(
        "焦点" in p
        for p in spotlight_variant_problems(sources)
    )


def test_红证明_聚光灯没有消费几何会红():
    sources = _good_sources()
    sources[POPUP_SPOTLIGHT] = sources[POPUP_SPOTLIGHT].replace(
        "SpotlightGuideGeometry.hole(", "hole(")
    assert any(
        "SpotlightGuideGeometry" in p
        for p in spotlight_variant_problems(sources)
    )


def _real_spotlight_sources() -> dict[str, str]:
    """读真实的三份源码，用于「删掉调用、保留 import」的红证明。"""
    return {
        name: (REPO / name).read_text(encoding="utf-8")
        for name in (POPUP_MODEL, POPUP_HOST, POPUP_SPOTLIGHT)
    }


def test_真源码删掉BackHandler调用但保留import会红():
    """真实 PopupSpotlight.kt 的副本：删调用、留 import，必须报红。"""
    sources = _real_spotlight_sources()
    sources[POPUP_SPOTLIGHT] = sources[POPUP_SPOTLIGHT].replace(
        "BackHandler { requestExit() }", "")
    # 前提：让人误以为落地的那条 import 还在。
    assert _BACK_HANDLER_IMPORT in sources[POPUP_SPOTLIGHT]
    assert any(
        "BackHandler" in p for p in spotlight_variant_problems(sources)
    )


def test_真源码删掉焦点请求但保留import会红():
    sources = _real_spotlight_sources()
    sources[POPUP_SPOTLIGHT] = sources[POPUP_SPOTLIGHT].replace("requestFocus()", "")
    assert "FocusRequester" in sources[POPUP_SPOTLIGHT]
    assert any(
        "焦点" in p for p in spotlight_variant_problems(sources)
    )


def test_真源码删掉几何调用但保留import会红():
    sources = _real_spotlight_sources()
    sources[POPUP_SPOTLIGHT] = sources[POPUP_SPOTLIGHT].replace(
        "SpotlightGuideGeometry.", "")
    assert "import edu.swun.aci.app.ui.app.guide.SpotlightGuideGeometry" in (
        sources[POPUP_SPOTLIGHT])
    assert any(
        "SpotlightGuideGeometry" in p for p in spotlight_variant_problems(sources)
    )


def test_红证明_页面自己构造聚光灯请求会红():
    sources = _good_sources()
    sources["android/app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeScreen.kt"] += (
        "fun SneakyGuide() {\n"
        "    SpotlightGuideRequest(objectId = \"function-guide\", stepLabel = \"第 1 步\")\n"
        "}\n"
    )
    assert any(
        "自己构造 SpotlightGuideRequest" in p
        for p in page_spotlight_violations(sources)
    )


def test_红证明_页面自己画聚光灯层会红():
    sources = _good_sources()
    sources["android/app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeScreen.kt"] += (
        "fun SneakyOverlay() {\n"
        "    PopupSpotlightGuide()\n"
        "}\n"
    )
    assert any(
        "直接调用聚光灯层" in p
        for p in page_spotlight_violations(sources)
    )


def test_红证明_引导自己写值守开关会红():
    sources = _good_sources()
    sources[GUIDE_DIR + "FunctionGuideSession.kt"] += (
        "fun SneakyDuty() {\n"
        "    saveDutyEnabled(true)\n"
        "}\n"
    )
    assert any(
        "saveDutyEnabled" in p
        for p in guide_write_violations(sources)
    )


def test_红证明_页面引用引导状态机会红():
    sources = _good_sources()
    sources["android/app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeScreen.kt"] += (
        "import edu.swun.aci.app.ui.app.guide.FunctionGuidePlanner\n"
        "fun SneakyGuideState() {\n"
        "    val satisfied = FunctionGuidePlanner.isSatisfied(GuideStep.DUTY, facts)\n"
        "}\n"
    )
    assert any(
        "FunctionGuidePlanner" in p
        for p in guide_state_bypass_violations(sources)
    )


def test_红证明_页面持有引导存储会红():
    sources = _good_sources()
    sources["android/app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeScreen.kt"] += (
        "fun SneakyGuideStore() {\n"
        "    val store = FunctionGuideStore(InMemoryGuideKeyValue())\n"
        "}\n"
    )
    assert any(
        "FunctionGuideStore" in p
        for p in guide_state_bypass_violations(sources)
    )
