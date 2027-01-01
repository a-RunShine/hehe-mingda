# -*- coding: utf-8 -*-
"""首页诚实空态与同步失败透出的**源码契约**（#126）。

为什么需要源码侧守门
    「首页把没查到说成没有」这件事，只有**接线**错了才会发生：判定函数
    （`HomeHonesty`）在纯单测里全绿，但首页仍然可以写死一句「今天没课」。
    反过来，源码里接上了判定，判定本身又可能退化成恒返回「无课」。两边都要钉。

守的四条
    1. `HomeScreen` 的今日空态必须来自 `honesty.todayEmpty`，不许再写死「今天没课」；
    2. 首页警告走右上角统一槽和「共 N 项」清单，不许再摆四张中部内联大卡或按教室写「待定位」；
    3. 登录页必须按 `failureKind` 决定是否把输入框标红（瑞数/接口异常不许标红）；
    4. 先锋面板必须有可见返回按钮 + 系统 `BackHandler`；地图选点弹层同样。

每条判据都配注入红证明（CODING_STANDARDS 第 1 条）。
"""
from __future__ import annotations

from pathlib import Path
import re

# 剥注释只有一份实现（按 Kotlin 词法，保行号）：判据不能把「注释掉的横幅」当成还在。
from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
UI = REPO / "android" / "app" / "src" / "main" / "kotlin" / "edu" / "swun" / "aci" / "app"
CORE = REPO / "android" / "core-signer" / "src" / "main" / "kotlin" / "edu" / "swun" / "aci" / "signer"


WINDOW_SESSION = (
    REPO / "android" / "core-signer" / "src" / "main" / "kotlin"
    / "edu" / "swun" / "aci" / "signer" / "WindowSession.kt"
)


def read(rel: str) -> str:
    path = UI / rel
    assert path.is_file(), "找不到 " + rel
    return path.read_text(encoding="utf-8")


def read_core(rel: str) -> str:
    path = CORE / rel
    assert path.is_file(), "找不到 " + rel
    return path.read_text(encoding="utf-8")


def read_window_session() -> str:
    assert WINDOW_SESSION.is_file(), "找不到 WindowSession.kt"
    return WINDOW_SESSION.read_text(encoding="utf-8")


def home_honesty_problems(home: str) -> list[str]:
    """首页今日区必须走 HomeHonesty，且双值守看板接的是自己的投影。"""
    problems: list[str] = []
    home = strip_comments(home)
    if "state.honesty.todayEmpty" not in home and "val emptyCopy = state.honesty.todayEmpty" not in home:
        problems.append("HomeScreen 的今日空态没有用 state.honesty.todayEmpty：空列表会被说成「今天没课」")
    # 写死的「今天没课」只允许出现在 HomeHonesty 的文案表里（那个文件单独守）。
    if 'Text("今天没课"' in home:
        problems.append("HomeScreen 里还写死了「今天没课」这句：它会把未同步/同步失败一起说成没课")
    if "HomeDutyFactsAdapter.of(" not in home:
        problems.append("首页没有经过 HomeDutyFactsAdapter：两半卡会各猜一套状态")
    if "HomeDutyBoard.project(" not in home:
        problems.append("首页没有消费 HomeDutyBoard.project：双值守的诚实规则又散回界面")
    if "HomeQuickDock.project(" not in home:
        problems.append("首页五图标坞没有走统一只读投影")
    if "数据正在同步" in home or "fun SyncingHero" in home:
        problems.append("首页仍有「数据正在同步」占位：未拉完的课表不该先进首页")
    for banned in ("CardCarousel(", "HorizontalPager(", "rememberPagerState", "CARD_TITLES", "locksCarousel"):
        if banned in home:
            problems.append("首页仍有九卡轮播残留：" + banned + "；这一版要求轮播整体退场")
    return problems


def login_screen_problems(login: str) -> list[str]:
    """独立登录页按失败种类决定标红和官方入口，平时不放常驻按钮。"""
    problems: list[str] = []
    login = strip_comments(login)
    if "fun LoginEntryScreen(" not in login:
        problems.append("缺少独立登录页 LoginEntryScreen")
    if "failureKind" not in login:
        problems.append("LoginEntryScreen 没有接收 failureKind：三种失败只能显示同一句红字")
    if "LoginEntryPresentation.marksCredentialFields" not in login:
        problems.append("LoginEntryScreen 没有把标红交给 LoginEntryPresentation：非密码失败会把输入框标红")
    if "failureHint" not in login:
        problems.append("LoginEntryScreen 没有显示下一步提示：用户只知道失败了，不知道该做什么")
    if "failureKind == null" in login:
        problems.append("failureKind == null 被当成密码错误：未分类的同步中断会把输入框标红")
    if "LoginEntryPresentation.showsOfficialVerification" not in login:
        problems.append("登录页没有按失败种类决定官方校验入口")
    if "LoginEntryPresentation.OFFICIAL_ACTION" not in login:
        problems.append("登录页缺少「前往官方页面完成验证」")
    if "打开教务官方登录页" in login:
        problems.append("登录页仍写着常驻的官方登录按钮")
    if "navigationBarsPadding()" not in login or "imePadding()" not in login:
        problems.append("登录页没有同时留出 navigationBarsPadding 与 imePadding")
    if "教务" in login or "学号" in login:
        problems.append("独立登录页文案出现了「教务」或「学号」")
    return problems


def back_path_problems(main: str, picker: str) -> list[str]:
    """二级页 / 先锋面板 / 地图选点都要有返回路径。"""
    problems: list[str] = []
    main = strip_comments(main)
    picker = strip_comments(picker)
    if "BackHandler { pioneerVisible = false }" not in main:
        problems.append("先锋面板没有系统返回处理：按返回会直接退出应用")
    if 'Text("‹ 返回")' not in main:
        problems.append("先锋面板没有可见的返回按钮")
    # #241 起返回键由弹窗宿主统一处理（BottomSheetRequest 的 dismissOnBackPress
    # → dispatchDismiss）；页面不再自己挂 BackHandler，但必须把 onDismiss 交给请求。
    if "BottomSheetRequest(" not in picker or "onDismiss = onDismiss" not in picker:
        problems.append("地图选点弹层没有把关闭交给弹窗宿主：返回键不会关闭弹层")
    if "MeSubPage(" not in main and "MeSubPage(" not in read("ui/app/AppRoot.kt"):
        problems.append("「我的」二级页没有 MeSubPage：没有统一返回按钮")
    return problems


def p3_single_subscription_problems(main: str) -> list[str]:
    """P3 契约（#125 的守门）在这里复述一遍：账本只能有一次 collectAsState。"""
    problems: list[str] = []
    count = strip_comments(main).count("stateStore.dutyRuntimeLive.collectAsState")
    if count != 1:
        problems.append("实时账本订阅了 %d 次：hero / 今日区块 / 先锋面板必须共用同一份快照" % (count,))
    return problems


# ---------------------------------------------------------------------------
# 正向契约
# ---------------------------------------------------------------------------

def test_首页今日区与失败横幅接的是判定层():
    problems = home_honesty_problems(read("ui/app/HomeScreen.kt"))
    assert problems == [], "\n".join(problems)


def test_登录页按失败种类分区显示():
    problems = login_screen_problems(read("ui/app/LoginEntryScreen.kt"))
    assert problems == [], "\n".join(problems)


def test_二级页与地图选点都有返回路径():
    problems = back_path_problems(
        read("../MainActivity.kt") if False else read("MainActivity.kt"),
        read("ui/app/MapSheet.kt"),
    )
    assert problems == [], "\n".join(problems)


def test_P3账本仍然只有一处订阅():
    problems = p3_single_subscription_problems(read("MainActivity.kt"))
    assert problems == [], "\n".join(problems)


# ---------------------------------------------------------------------------
# 反向契约：每条判据都必须自证会红
# ---------------------------------------------------------------------------

def test_守门能抓到首页写死今天没课():
    home = read("ui/app/HomeScreen.kt")
    drifted = home.replace("Text(emptyCopy.title", 'Text("今天没课"', 1)
    assert drifted != home, "坏样本没有改到任何字符"
    problems = home_honesty_problems(drifted)
    assert any("今天没课" in p for p in problems), problems


def test_守门能抓到首页不再走判定层():
    home = read("ui/app/HomeScreen.kt")
    drifted = home.replace("val emptyCopy = state.honesty.todayEmpty", "val emptyCopy = null", 1)
    assert drifted != home
    problems = home_honesty_problems(drifted)
    assert any("honesty" in p for p in problems), problems


def test_守门能抓到首页删掉统一警告槽():
    home = read("ui/app/HomeScreen.kt")
    drifted = home.replace("HomeWarningSlot(", "RemovedSlot(", 1)
    assert drifted != home, "坏样本没有改到任何字符"
    problems = unified_warning_problems(
        drifted,
        read("ui/app/HomeWarningProjector.kt"),
        read("MainActivity.kt"),
    )
    assert any("警告槽" in p for p in problems), problems


def week_anchor_problems(main: str) -> list[str]:
    """冷启动只能用原始同步周次再问一次今天第几周。"""
    problems: list[str] = []
    code = strip_comments(main)
    if "syncedWeekState" not in code:
        problems.append("没有 syncedWeekState：原始同步周次和已推进周次共用 cachedWeek")
    if "TeachingWeek.load" not in code:
        problems.append("读缓存没有走 TeachingWeek.load：展示周和原始周次会混成一个字段")
    if "TeachingWeek.current" not in code:
        problems.append("currentTeachingWeek 没有走 TeachingWeek.current：可能又把展示周推进了一次")
    if "syncedWeek = cachedWeek" in code:
        problems.append("已推进的 cachedWeek 又被当成同步周次")
    if "没有解析到课程" in code:
        problems.append("空课表周仍被记成学分拉取失败")
    if "LoginFailureMapper.unexpected" not in code:
        problems.append("同步中的未分类异常没有写进 syncFailureState：首页横幅接不到")
    return problems


def test_冷启动周次与空周和未分类异常接线还在():
    problems = week_anchor_problems(read("MainActivity.kt"))
    assert problems == [], "\n".join(problems)


def test_守门能抓到冷启动把展示周再推进一次():
    main = read("MainActivity.kt")
    drifted = main.replace("syncedWeek = rawWeek", "syncedWeek = cachedWeek", 1)
    assert drifted != main, "坏样本没有改到任何字符"
    problems = week_anchor_problems(drifted)
    assert any("cachedWeek" in p for p in problems), problems


def test_守门能抓到未分类失败把输入框标红():
    login = read("ui/app/LoginEntryScreen.kt")
    drifted = login.replace(
        "LoginEntryPresentation.marksCredentialFields(failureKind)",
        "LoginEntryPresentation.marksCredentialFields(failureKind) || failureKind == null",
        1,
    )
    assert drifted != login, "坏样本没有改到任何字符"
    problems = login_screen_problems(drifted)
    assert any("failureKind == null" in p for p in problems), problems


def test_守门能抓到登录页退回一律红字():
    login = read("ui/app/LoginEntryScreen.kt")
    # 把种类从登录页整个拿掉 = 退回「所有失败都是同一句红字」的旧形态。
    drifted = login.replace("failureKind", "ignoredKind")
    assert drifted != login, "坏样本没有改到任何字符"
    problems = login_screen_problems(drifted)
    assert any("failureKind" in p for p in problems), problems


def test_守门能抓到登录页拿掉动态官方入口():
    login = read("ui/app/LoginEntryScreen.kt")
    drifted = login.replace("LoginEntryPresentation.showsOfficialVerification", "ignoredOfficial")
    drifted = drifted.replace("LoginEntryPresentation.OFFICIAL_ACTION", "\"打开教务官方登录页\"")
    assert drifted != login, "坏样本没有改到任何字符"
    problems = login_screen_problems(drifted)
    assert any("官方" in p for p in problems), problems


def test_守门能抓到首页同步占位又回来了():
    home = read("ui/app/HomeScreen.kt")
    # 锚点只取承载契约的那一段调用前缀（CODING_STANDARDS 第 10 条）：新增一个可选参数
    # 不该让这条注入失效。调用点改成具名参数后仍只锚定 `DualDutyBoard(`。
    drifted = home.replace(
        "DualDutyBoard(",
        'SyncingHero()\nfun SyncingHero() { Text("数据正在同步") }\nDualDutyBoard(',
        1,
    )
    assert drifted != home, "坏样本没有改到任何字符"
    problems = home_honesty_problems(drifted)
    assert any("数据正在同步" in p for p in problems), problems


def test_守门能抓到先锋面板删掉返回():
    main = read("MainActivity.kt")
    drifted = main.replace("BackHandler { pioneerVisible = false }", "", 1)
    assert drifted != main
    problems = back_path_problems(drifted, read("ui/app/MapSheet.kt"))
    assert any("先锋面板" in p for p in problems), problems


def test_守门能抓到地图选点删掉返回():
    picker = read("ui/app/MapSheet.kt")
    drifted = picker.replace("onDismiss = onDismiss", "onDismiss = ignored", 1)
    assert drifted != picker
    problems = back_path_problems(read("MainActivity.kt"), drifted)
    assert any("地图选点" in p for p in problems), problems


def test_守门能抓到实时账本被拆成两处订阅():
    main = read("MainActivity.kt") + (
        "\n    @Composable\n"
        "    private fun Second() { val x by stateStore.dutyRuntimeLive.collectAsState() }\n"
    )
    problems = p3_single_subscription_problems(main)
    assert any("2 次" in p for p in problems), problems

# ---------------------------------------------------------------------------
# #126 / #112 对齐：首登引导 + 原生 CAS 登录（不默认暴露原生网页）
# ---------------------------------------------------------------------------

def _kotlin_call_expr(source: str, call_prefix: str) -> str:
    """提取一次函数调用的平衡圆括号片段（CODING_STANDARDS 第 10 条：不锁死整行多参数字面量）。"""
    idx = source.find(call_prefix)
    if idx < 0:
        return ""
    paren = source.find("(", idx)
    if paren < 0:
        return ""
    depth = 0
    for i in range(paren, len(source)):
        if source[i] == "(":
            depth += 1
        elif source[i] == ")":
            depth -= 1
            if depth == 0:
                return source[idx : i + 1]
    return ""


def onboarding_problems(onboard: str, app_root: str) -> list[str]:
    """首登引导必须：本地隐私说明 + 必须勾选才能点主按钮 + 已登录重读直接返回 + 未引导时不放行三页壳。"""
    problems: list[str] = []
    onboard_code = strip_comments(onboard)
    app_code = strip_comments(app_root)
    if "数据存储与隐私" not in onboard_code:
        problems.append("OnboardScreen 缺少「数据存储与隐私」说明：本地存储承诺没有落点")
    if "所有信息仅保存在你的设备本地" not in onboard_code:
        problems.append("OnboardScreen 缺少「仅保存在设备本地」这句承诺")
    primary_call = _kotlin_call_expr(onboard_code, "PrimaryButton(")
    if not primary_call or "enabled=agreed" not in "".join(primary_call.split()):
        problems.append("引导页的登录按钮没有绑定勾选状态：可以跳过条款直接登录")
    if "alreadyLoggedIn" not in onboard_code:
        problems.append("OnboardScreen 没有 alreadyLoggedIn：从关于重读须知后会再走一遍登录")
    if "已阅读，返回" not in onboard_code:
        problems.append("已登录重读须知没有「已阅读，返回」：勾选后仍会打开登录页")
    if "onBack" not in primary_call:
        problems.append("已登录确认后 PrimaryButton 没有走 onBack：会打开 LoginScreen")
    onboard_overlay = _kotlin_call_expr(app_code, "OnboardScreen(")
    if "alreadyLoggedIn=state.loggedIn" not in "".join(onboard_overlay.split()):
        problems.append("AppRoot 重开引导页没有把 loggedIn 传给 alreadyLoggedIn")
    if "FullScreenPlanner.plan(" not in app_code:
        problems.append("AppRoot 没有通过全屏页规划器决定登录 / 引导：首登会被登录拦截页顶掉")
    if "!onboarded && overlay == Overlay.NONE -> FullScreenSpec.Onboard(" not in app_code:
        problems.append("AppRoot 没有在未引导时强制展示引导页：首登会被登录拦截页顶掉")
    if "登录账号" not in onboard_code:
        problems.append("引导页主按钮不是「登录账号」")
    if "教务" in onboard_code or "学号" in onboard_code:
        problems.append("首登引导文案出现了「教务」或「学号」")
    if "fun LoginGate(" in app_code:
        problems.append("未登录门页 LoginGate 还在：勾选之后仍要再过一层")
    if "LoginEntryScreen(" not in app_code:
        problems.append("未验证时没有进入独立登录页 LoginEntryScreen")
    return problems


def native_login_problems(
    activity: str,
    login_screen: str,
    transaction: str | None = None,
) -> list[str]:
    """原生登录：提交后直接走编排（不在默认路径打开全屏教务网页）。"""
    problems: list[str] = []
    code = strip_comments(activity)
    login_code = strip_comments(login_screen)
    transaction_code = strip_comments(
        transaction if transaction is not None else read_core("LoginTransaction.kt")
    )
    if "autoReloginEnabled = true" not in transaction_code:
        problems.append("登录落地事务没有打开自动重登：首次原生登录拿不到业务会话后就无路可走")
    if "LoginTransaction(" not in code or ".run(" not in code:
        problems.append("登录提交没有走 LoginTransaction：原生 CAS 登录与课表同步没接上")
    if "WebView(" in login_code or "AndroidView" in login_code:
        problems.append("LoginEntryScreen 里出现了 WebView：原生登录不该默认暴露网页表单")
    if "LoginPolicy.admitsHome" not in code:
        problems.append("启动放行没有走 LoginPolicy.admitsHome（只看已验证登录）")
    if "clearAuthSessionPreservingRushi" not in code:
        problems.append("退出或登录前没有选择性清理业务会话 Cookie")
    return problems


def test_首登引导带本地隐私说明且必须勾选():
    problems = onboarding_problems(read("ui/app/OnboardScreen.kt"), read("ui/app/AppRoot.kt"))
    assert problems == [], "\n".join(problems)


def test_登录走原生表单与编排_不默认弹网页():
    problems = native_login_problems(read("MainActivity.kt"), read("ui/app/LoginEntryScreen.kt"))
    assert problems == [], "\n".join(problems)


def test_守门能抓到登录提交绕过事务():
    activity = read("MainActivity.kt")
    drifted = activity.replace("LoginTransaction(", "ignoredTransaction(", 1)
    assert drifted != activity, "坏样本没有改到任何字符"
    problems = native_login_problems(drifted, read("ui/app/LoginEntryScreen.kt"))
    assert any("LoginTransaction" in p for p in problems), problems


def test_守门能抓到启动放行绕过LoginPolicy():
    activity = read("MainActivity.kt")
    drifted = activity.replace("LoginPolicy.admitsHome", "ignoredGate")
    assert drifted != activity, "坏样本没有改到任何字符"
    problems = native_login_problems(drifted, read("ui/app/LoginEntryScreen.kt"))
    assert any("启动放行" in p for p in problems), problems

def test_守门能抓到引导页跳过勾选直接登录():
    onboard = read("ui/app/OnboardScreen.kt")
    drifted = onboard.replace("enabled = agreed", "enabled = true", 1)
    assert drifted != onboard, "坏样本没有改到任何字符"
    problems = onboarding_problems(drifted, read("ui/app/AppRoot.kt"))
    assert any("勾选" in p for p in problems), problems


def test_守门能抓到首登被登录拦截页顶掉():
    app_root = read("ui/app/AppRoot.kt")
    drifted = app_root.replace(
        "!onboarded && overlay == Overlay.NONE -> FullScreenSpec.Onboard(",
        "false -> FullScreenSpec.Onboard(",
        1,
    )
    assert drifted != app_root, "坏样本没有改到任何字符"
    problems = onboarding_problems(read("ui/app/OnboardScreen.kt"), drifted)
    assert any("引导" in p for p in problems), problems


def test_守门能抓到引导页又写回教务文案():
    onboard = read("ui/app/OnboardScreen.kt")
    drifted = onboard.replace("登录账号后，自动同步", "登录教务账号后，自动同步", 1)
    assert drifted != onboard, "坏样本没有改到任何字符"
    problems = onboarding_problems(drifted, read("ui/app/AppRoot.kt"))
    assert any("教务" in p for p in problems), problems


def test_守门能抓到原生登录里塞回网页():
    login = read("ui/app/LoginEntryScreen.kt")
    drifted = login.replace("fun LoginEntryScreen(", "fun LoginEntryScreen(", 1)
    # 真在代码里插一行 WebView（不是注释 —— 注释会被 strip_comments 剥掉）。
    drifted = drifted.replace(
        "    var username by remember { mutableStateOf(initialUsername) }",
        "    android.webkit.WebView(androidx.compose.ui.platform.LocalContext.current)\n"
        "    var username by remember { mutableStateOf(initialUsername) }",
        1,
    )
    assert drifted != login, "坏样本没有改到任何字符"
    problems = native_login_problems(read("MainActivity.kt"), drifted)
    assert any("WebView" in p for p in problems), problems


def _kotlin_fun_body(source: str, signature: str) -> str:
    idx = source.find(signature)
    if idx < 0:
        return ""
    brace = source.find("{", idx)
    if brace < 0:
        return ""
    depth = 0
    for i in range(brace, len(source)):
        if source[i] == "{":
            depth += 1
        elif source[i] == "}":
            depth -= 1
            if depth == 0:
                return source[brace : i + 1]
    return ""


def blocker_shell_problems(main: str) -> list[str]:
    """首页补救必须留在三页壳；Android 15 浅色底要用深色系统栏图标。"""
    problems: list[str] = []
    code = strip_comments(main)
    body = _kotlin_fun_body(code, "fun onFixBlocker()")
    if not body:
        problems.append("找不到 onFixBlocker：首页补救按钮没有落地")
    elif "pioneerVisible = true" in body or "pioneerVisible=true" in "".join(body.split()):
        problems.append("onFixBlocker 仍会打开先锋面板：首页补救动作会跳出三页壳")
    if "enableEdgeToEdge(" not in code:
        problems.append("MainActivity 没有 enableEdgeToEdge：Android 15 白底状态栏图标看不见")
    if "SystemBarStyle.light" not in code:
        problems.append("enableEdgeToEdge 没有用 SystemBarStyle.light：浅色底上仍是浅色图标")
    created_at = code.find("fun onCreate(savedInstanceState: Bundle?)")
    super_at = code.find("super.onCreate", created_at) if created_at >= 0 else -1
    head = code[created_at:super_at] if created_at >= 0 and super_at > created_at else ""
    if "enableEdgeToEdge(" not in head:
        problems.append("enableEdgeToEdge 必须在 super.onCreate 之前调用")
    return problems


def bottom_line_fixed_problems(home: str) -> list[str]:
    """双栏卡的底行必须固定高度：正常 / 异常 / 空态切换时卡片总高不跳。"""
    problems: list[str] = []
    code = strip_comments(home)
    body = _kotlin_fun_body(code, "private fun DutyHalf(")
    if not body:
        problems.append("找不到 DutyHalf：双栏卡底行固定高度无处可查")
        return problems
    if "bottomLineHeightDp" not in body:
        problems.append("DutyHalf 的底行没有用投影给出的 bottomLineHeightDp")
    if "Modifier.height(bottomLineHeightDp.dp)" not in body:
        problems.append("DutyHalf 的底行没有固定高度：异常文案变长会把卡片撑高")
    if "maxLines = 1" not in body:
        problems.append("DutyHalf 的底行没有限制一行：360dp 下会折行")
    if "maxLines = 2" in body:
        problems.append("DutyHalf 的底行允许两行：正常 / 异常切换高度会变")
    return problems


def test_首页补救留在三页壳且状态栏用深色图标():
    problems = blocker_shell_problems(read("MainActivity.kt"))
    assert problems == [], "\n".join(problems)


def test_守门能抓到onFixBlocker打开先锋面板():
    main = read("MainActivity.kt")
    drifted = main.replace(
        "override fun onFixBlocker() {",
        "override fun onFixBlocker() { pioneerVisible = true;",
        1,
    )
    assert drifted != main, "坏样本没有改到任何字符"
    problems = blocker_shell_problems(drifted)
    assert any("先锋" in p for p in problems), problems


def test_守门能抓到缺少enableEdgeToEdge():
    main = read("MainActivity.kt")
    drifted = main.replace("enableEdgeToEdge(", "disabledEdgeToEdge(", 1)
    assert drifted != main, "坏样本没有改到任何字符"
    problems = blocker_shell_problems(drifted)
    assert any("enableEdgeToEdge" in p for p in problems), problems


def test_守门能抓到引导页已登录仍去登录():
    onboard = read("ui/app/OnboardScreen.kt")
    drifted = onboard.replace("alreadyLoggedIn", "ignoredLoggedIn")
    assert drifted != onboard, "坏样本没有改到任何字符"
    problems = onboarding_problems(drifted, read("ui/app/AppRoot.kt"))
    assert any("alreadyLoggedIn" in p for p in problems), problems


def test_守门能抓到重读须知没把登录态传进去():
    app_root = read("ui/app/AppRoot.kt")
    drifted = app_root.replace("alreadyLoggedIn = state.loggedIn", "alreadyLoggedIn = false", 1)
    assert drifted != app_root, "坏样本没有改到任何字符"
    problems = onboarding_problems(read("ui/app/OnboardScreen.kt"), drifted)
    assert any("alreadyLoggedIn" in p for p in problems), problems


def dual_duty_source_problems(home: str, adapter: str) -> list[str]:
    """首页必须走双值守投影，九卡轮播（Pager / CARD_TITLES / locksCarousel）整体退场。"""
    problems: list[str] = []
    home = strip_comments(home)
    adapter = strip_comments(adapter)
    for needle in ("HomeDutyFactsAdapter.of(", "HomeDutyBoard.project(", "onToggleClassroom", "onToggleClockIn"):
        if needle not in home:
            problems.append("首页双值守缺少接线：" + needle)
    for banned in ("CardCarousel(", "HorizontalPager(", "rememberPagerState", "CARD_TITLES", "locksCarousel"):
        if banned in home:
            problems.append("首页仍有九卡轮播残留：" + banned)
    for needle in (
        "ClassroomStatus.BLOCKED",
        "ClassroomStatus.SYNC_UNKNOWN",
        "ClassroomStatus.NO_CLASS",
        "coursesKnown = coursesKnown",
        "state.clockIn",
    ):
        if needle not in adapter:
            problems.append("HomeDutyFactsAdapter 缺少诚实映射：" + needle)
    return problems


def window_warmup_problems(session: str) -> list[str]:
    """预热期必须保活心跳，否则判定层会把预热判成服务已死（#215）。"""
    problems: list[str] = []
    code = strip_comments(session)
    if "warmUpHeartbeatDelayMillis" not in code:
        problems.append("窗口值守会话的预热期没有周期保活心跳：会被误判成服务已死")
    return problems


def test_首页双值守接投影且没有轮播():
    problems = dual_duty_source_problems(
        read("ui/app/HomeScreen.kt"),
        read("ui/app/HomeDutyFactsAdapter.kt"),
    )
    assert problems == [], "\n".join(problems)


def test_守门能抓到九卡轮播回到首页():
    home = read("ui/app/HomeScreen.kt")
    drifted = home.replace(
        "DualDutyBoard(",
        "CardCarousel(\nDualDutyBoard(",
        1,
    )
    assert drifted != home, "坏样本没有改到任何字符"
    problems = dual_duty_source_problems(drifted, read("ui/app/HomeDutyFactsAdapter.kt"))
    assert any("CardCarousel" in p for p in problems), problems


def test_守门能抓到课表未知被写成已知():
    adapter = read("ui/app/HomeDutyFactsAdapter.kt")
    drifted = adapter.replace("coursesKnown = coursesKnown", "coursesKnown = true", 1)
    assert drifted != adapter, "坏样本没有改到任何字符"
    problems = dual_duty_source_problems(read("ui/app/HomeScreen.kt"), drifted)
    assert any("coursesKnown" in p for p in problems), problems


def test_窗口预热期仍刷保活心跳():
    problems = window_warmup_problems(read_window_session())
    assert problems == [], "\n".join(problems)


def test_守门能抓到窗口预热期不刷保活心跳():
    session = read_window_session()
    drifted = session.replace("warmUpHeartbeatDelayMillis", "delayFixed", 1)
    assert drifted != session, "坏样本没有改到任何字符"
    problems = window_warmup_problems(drifted)
    assert any("保活心跳" in p for p in problems), problems


def test_DutyHalf底行固定高度():
    problems = bottom_line_fixed_problems(read("ui/app/HomeScreen.kt"))
    assert problems == [], "\n".join(problems)


def test_守门能抓到DutyHalf底行高度可变():
    home = read("ui/app/HomeScreen.kt")
    drifted = home.replace("Modifier.height(bottomLineHeightDp.dp)", "Modifier", 1)
    assert drifted != home, "坏样本没有改到任何字符"
    problems = bottom_line_fixed_problems(drifted)
    assert any("固定高度" in p for p in problems), problems


# ---------------------------------------------------------------------------
# 2026-12-02 复盘补门：首帧时钟不写死 0、课表表头吃周次偏移、补救全链路留在三页壳
# ---------------------------------------------------------------------------

_PRODUCE_STATE_ZERO_RE = re.compile(r"produceState\s*\(\s*(?:initialValue\s*=\s*)?0\b")


def clock_and_schedule_problems(home: str, schedule: str) -> list[str]:
    """切回首页首帧不能从 0 秒闪；课表页翻周必须平移周一日期。"""
    problems: list[str] = []
    home_code = strip_comments(home)
    sched_code = strip_comments(schedule)
    if _PRODUCE_STATE_ZERO_RE.search(home_code):
        problems.append("HomeScreen 用 produceState(0) 当初值：切页签回首页首帧会闪凌晨零点")
    if "rememberSecondsOfDay() = produceState(" not in home_code or "secondsOfDay()" not in home_code:
        problems.append("rememberSecondsOfDay 必须用 secondsOfDay() 取真实当下秒数")
    week_grid = _kotlin_fun_body(sched_code, "private fun WeekGrid(")
    if not week_grid or "weekMonday(" not in week_grid:
        problems.append("WeekGrid 没有走 weekMonday(...)：翻到非本周时日期仍停在本周")
    if "LocalDate.now().minusDays(" in week_grid:
        problems.append("WeekGrid 仍在直接用 LocalDate.now().minusDays(...) 而忽略了周次差")
    return problems


def perform_duty_action_shell_problems(main: str) -> list[str]:
    """performDutyAction 在三页壳里也必须落进三页壳，ON_RESUME 不看开关也要刷新权限。"""
    problems: list[str] = []
    code = strip_comments(main)
    body = _kotlin_fun_body(code, "private fun performDutyAction(")
    if not body:
        problems.append("找不到 performDutyAction")
    else:
        if "Overlay.LOGIN" not in body:
            problems.append("performDutyAction 缺少 Overlay.LOGIN 分支：三页壳点凭据补救没反应")
        if "MeSub.ROOMS" not in body:
            problems.append("performDutyAction 缺少 MeSub.ROOMS 分支：三页壳点待配教室只会改隐藏的先锋 Tab")
    set_content = _kotlin_fun_body(code, "setContent {")
    # 允许带参数：迁移到弹窗系统后，对话框要把唯一的 PopupController 传进去。
    if re.search(r"CorruptDetailDialog\s*\(", set_content) is None:
        problems.append("CorruptDetailDialog(...) 必须挂在 setContent 共用根容器，不能只画在 PoCContent 里")
    on_resume_idx = code.find("Lifecycle.Event.ON_RESUME")
    resume_slice = code[on_resume_idx : on_resume_idx + 350] if on_resume_idx >= 0 else ""
    duty_guard_idx = resume_slice.find("if (configState.dutyEnabled)")
    refresh_idx = resume_slice.find("refreshPermissionFlags()")
    if refresh_idx < 0 or (duty_guard_idx >= 0 and refresh_idx > duty_guard_idx):
        problems.append("ON_RESUME 必须无条件调用 refreshPermissionFlags()：关值守去授权回来徽章也要刷新")
    return problems


def test_首帧时钟与翻周日期守门对真实源码通过():
    assert clock_and_schedule_problems(read("ui/app/HomeScreen.kt"), read("ui/app/ScheduleScreen.kt")) == []


def test_补救动作闭环守门对真实源码通过():
    assert perform_duty_action_shell_problems(read("MainActivity.kt")) == []


def test_守门能抓到produceState写死0():
    home = read("ui/app/HomeScreen.kt")
    drifted = home.replace("produceState(initialValue = secondsOfDay())", "produceState(0)", 1)
    assert drifted != home, "坏样本没有改到任何字符"
    problems = clock_and_schedule_problems(drifted, read("ui/app/ScheduleScreen.kt"))
    assert any("produceState(0)" in p for p in problems), problems


def test_守门能抓到WeekGrid丢掉周次偏移():
    sched = read("ui/app/ScheduleScreen.kt")
    # 锚点落在「按页周次算周一」的调用片段上：翻周日期仍必须走 weekMonday(...)。
    anchor = "val mondayEpochDay = weekMonday("
    assert anchor in sched, "坏样本没有找到 weekMonday 调用锚点"
    at = sched.index(anchor)
    end = sched.index(").toEpochDay()", at) + len(").toEpochDay()")
    drifted = sched[:at] + "val mondayEpochDay = LocalDate.now().minusDays(0).toEpochDay()" + sched[end:]
    assert drifted != sched, "坏样本没有改到任何字符"
    problems = clock_and_schedule_problems(read("ui/app/HomeScreen.kt"), drifted)
    assert any("weekMonday" in p for p in problems), problems


def test_守门能抓到performDutyAction只在先锋面板切页():
    # 只替换**这个函数体**里的绑定（CODING_STANDARDS 第 10 条：锚点落在承载契约的片段上）。
    # 旧写法要求生产代码把 MeSub 写成带包名的长名，等于让生产为守门迁就写法（Standards P2 #12），
    # 一旦有人 import 短名，坏样本就构造不出来，守门反而失效。
    main = read("MainActivity.kt")
    start = main.find("private fun performDutyAction(")
    assert start >= 0, "找不到 performDutyAction"
    # 只动这个函数范围内的第一处绑定，不依赖章节外的写法。
    at = main.find("MeSub.ROOMS", start)
    assert at >= 0, "坏样本没有改到任何字符"
    drifted = main[:at] + "null" + main[at + len("MeSub.ROOMS"):]
    assert drifted != main, "坏样本没有改到任何字符"
    problems = perform_duty_action_shell_problems(drifted)
    assert any("MeSub.ROOMS" in p for p in problems), problems


def test_守门能抓到ON_RESUME只在开值守时才刷权限():
    # 只删 ON_RESUME 分支里的那一处调用，不依赖它与 if 是否相邻：权限步接入后
    # 回前台还要刷新权限摘要，中间合法地多了一行（#304）。
    main = read("MainActivity.kt")
    start = main.find("Lifecycle.Event.ON_RESUME")
    assert start >= 0, "找不到 ON_RESUME"
    at = main.find("refreshPermissionFlags()", start)
    assert at >= 0, "坏样本没有改到任何字符"
    drifted = main[:at] + main[at + len("refreshPermissionFlags()"):]
    assert drifted != main, "坏样本没有改到任何字符"
    problems = perform_duty_action_shell_problems(drifted)
    assert any("refreshPermissionFlags" in p for p in problems), problems


# ---------------------------------------------------------------------------
# #163：右上角统一警告槽。四张中部内联大卡和按教室「待定位」清单必须消失。
# ---------------------------------------------------------------------------

_INLINE_WARNING_CARDS = (
    "SyncFailureCard",
    "CacheExpiryCard",
    "RoomAlertCard",
    "BlockerCard",
)


def _fun_body_span(source: str, signature: str) -> tuple:
    """函数体在原文里的区间（含花括号）。坏样本只改这一段，避免改到同名的别处。"""
    idx = source.find(signature)
    if idx < 0:
        return -1, -1
    brace = source.find("{", idx)
    if brace < 0:
        return -1, -1
    depth = 0
    for i in range(brace, len(source)):
        if source[i] == "{":
            depth += 1
        elif source[i] == "}":
            depth -= 1
            if depth == 0:
                return brace, i + 1
    return -1, -1


def warning_sheet_layering_problems(app_root: str, home: str) -> list[str]:
    """待处理清单必须画在底栏之后，且首页只保留定义、不自己调用。"""
    problems: list[str] = []
    root = strip_comments(app_root)
    home_code = strip_comments(home)
    bar = root.find("BottomBar(")
    sheet = root.find("HomeWarningSheet(")
    if bar < 0:
        problems.append("AppRoot.kt 找不到 BottomBar：无法确认清单与底栏的先后")
    if sheet < 0:
        problems.append("AppRoot.kt 没有渲染 HomeWarningSheet：清单不会盖住底栏")
    elif bar >= 0 and sheet < bar:
        problems.append("AppRoot.kt 把 HomeWarningSheet 画在 BottomBar 之前：玻璃底栏会压住清单")
    if home_code.count("HomeWarningSheet(") != 1:
        problems.append(
            "HomeScreen.kt 里 HomeWarningSheet( 出现了 %d 次：只留定义，调用点必须在 AppRoot"
            % home_code.count("HomeWarningSheet(")
        )
    return problems


def unified_warning_problems(home: str, projector: str, main: str, app_root: str = "") -> list[str]:
    """首页警告只从统一投影出口出去：固定槽、多条清单、整学期未匹配。"""
    problems: list[str] = []
    home_code = strip_comments(home)
    projector_code = strip_comments(projector)
    main_code = strip_comments(main)
    if app_root:
        problems.extend(warning_sheet_layering_problems(app_root, home))

    if "state.homeWarnings" not in home_code:
        problems.append("首页没有消费统一警告投影：槽位会和值守卡片各说各的")
    row = _kotlin_fun_body(home_code, "private fun HomeGreetingRow(")
    if not row:
        problems.append("找不到问候行：右上角警告槽没有落点")
    else:
        title = _kotlin_fun_body(home_code, "private fun HomeGreetingTitle(")
        if ("HomeGreetingTitle(state.greeting, displayName, greetingFocus, Modifier.weight(1f))" not in row
                or "measuredGreeting + 168.dp > maxWidth" not in row or "compactLargeText" not in row or "if (stackWarning)" not in row):
            problems.append("问候语没有给固定警告槽留位置：长名字会把右上角挤出屏幕")
        # 单行姓名/问候语与真实字号量测由 native geometry 测试验证；源码守门保留紧凑回退路径。
        if (not title or "measure(fullGreeting" not in title or "maxLines = 1" not in title
                or "softWrap = false" not in title or "if (!fits && displayName != null)" not in title
                or "TextOverflow.Ellipsis" not in title):
            problems.append("问候语缺少单行测量或完整姓名回退：姓名会被拆开")
        if "HomeWarningSlot(" not in row:
            problems.append("问候语右侧没有固定警告槽")
        if "HomeWarningSlotMode.SINGLE" not in row:
            problems.append("单条警告没有分流")
        # #235 起，单条警告不再是「点一下直接执行」，而是从提醒卡长出一张浮动卡片，
        # 卡片里的「去处理」仍落到 onHomeWarning。守门只要求这条路径上还有处理动作，
        # 不把交互固定成某一种写法。
        if "onHomeWarning" not in row and "onOpenWarningCard" not in row:
            problems.append("单条警告没有去处理")
        if "onOpenSheet" not in row:
            problems.append("多条警告没有打开待处理清单")
    slot = _kotlin_fun_body(home_code, "private fun HomeWarningSlot(")
    if not slot or ".width(150.dp)" not in slot or ".height(52.dp)" not in slot:
        problems.append("右上角警告槽不是固定 150×52")
    elif "actionLine" not in slot:
        problems.append("警告槽没有用投影给出的「去处理 › · 共 N 项」")
    # 清单定义在 HomeScreen.kt，调用点在底栏之后（AppRoot.kt）：必须是 internal，
    # 写成 private 的话 AppRoot 调不到，编译会先挂。
    sheet = _kotlin_fun_body(home_code, "fun HomeWarningSheet(")
    if not sheet:
        problems.append("首页没有「待处理提醒」底部清单")
    elif "sheetTitle" not in sheet or "projection.entries" not in sheet:
        problems.append("清单没有按投影顺序展示「共 N 项」")
    for name in _INLINE_WARNING_CARDS:
        if name in home_code:
            problems.append("首页又出现内联大卡 " + name)
    if "待定位" in home_code:
        problems.append("首页又出现按教室平铺的「待定位」清单")
    # #356：九卡轮播整体退场；值守类硬故障只进半卡，不再喂给右上角警告槽。
    for banned in ("CardCarousel(", "HorizontalPager(", "rememberPagerState", "CARD_TITLES", "locksCarousel"):
        if banned in home_code:
            problems.append("首页仍有九卡轮播残留：" + banned)
    if "blockers =" in home_code:
        problems.append("首页仍把值守阻塞项喂给右上角警告槽：异常必须只进对应半卡")

    if "待处理提醒 · 共 " not in projector_code or "去处理 › · 共 " not in projector_code:
        problems.append("投影器没有产出「待处理提醒 · 共 N 项」")
    if "HomeFailureBanner" not in projector_code:
        problems.append("统一警告投影没有接同步失败")
    if "UnmatchedLocation" not in projector_code:
        problems.append("统一警告投影没有接整学期未匹配地点")
    if "SEMESTER_CACHE_EXPIRED" not in projector_code:
        problems.append("统一警告投影没有把课表过期当成警告输入")
    if "locksCarousel" in projector_code:
        problems.append("投影仍保留 locksCarousel：轮播锁定这个概念应整体删除")

    scan = _kotlin_fun_body(main_code, "private fun semesterUnmatchedLocations(")
    if not scan:
        problems.append("MainActivity 没有 semesterUnmatchedLocations：整学期未匹配没有单独出口")
    else:
        if "scanSemesterLocations(" not in scan:
            problems.append("整学期未匹配没有调用 scanSemesterLocations")
        if "formDutyEnabled" in scan or "dutyEnabled" in scan:
            problems.append("整学期未匹配扫描被自动值守开关拦住了")
        if "todayIndex" in scan or "todayCourses" in scan or "currentTeachingWeek(" in scan:
            problems.append("整学期未匹配扫描被今天或当前周拦住了")
    if "unmatchedLocations = semesterUnmatchedLocations()" not in main_code:
        problems.append("整学期未匹配结果没有放进 HomeState")
    action = _kotlin_fun_body(main_code, "fun onHomeWarning(")
    if not action:
        problems.append("找不到 onHomeWarning：警告槽的动作没有落地")
    elif "OPEN_LOCATIONS" not in action or "onOpenRoomPicker" not in action:
        problems.append("未匹配地点没有打开位置页")
    elif "performDutyAction" not in action:
        problems.append("阻塞项警告没有走原来的补救动作")
    return problems


def test_首页右上角统一警告槽与整学期未匹配():
    problems = unified_warning_problems(
        read("ui/app/HomeScreen.kt"),
        read("ui/app/HomeWarningProjector.kt"),
        read("MainActivity.kt"),
        read("ui/app/AppRoot.kt"),
    )
    assert problems == [], "\n".join(problems)


def test_守门能抓到清单画在底栏之前():
    good = "Box { BottomBar(selected = HOME); HomeWarningSheet(projection = p) }"
    bad = "Box { HomeWarningSheet(projection = p); BottomBar(selected = HOME) }"
    assert warning_sheet_layering_problems(good, "fun HomeWarningSheet() {}") == []
    problems = warning_sheet_layering_problems(bad, "fun HomeWarningSheet() {}")
    assert any("之前" in item for item in problems), problems


def test_守门能抓到首页又自己画清单():
    good = "fun HomeWarningSheet() {}"
    drifted = good + "\nHomeWarningSheet(projection = p)"
    problems = warning_sheet_layering_problems(
        "Box { BottomBar(selected = HOME); HomeWarningSheet(projection = p) }",
        drifted,
    )
    assert any("调用点必须在 AppRoot" in item for item in problems), problems


def test_守门能抓到警告槽尺寸被改掉():
    home = read("ui/app/HomeScreen.kt")
    drifted = home.replace(".width(150.dp)", ".width(160.dp)", 1)
    assert drifted != home, "坏样本没有改到任何字符"
    problems = unified_warning_problems(drifted, read("ui/app/HomeWarningProjector.kt"), read("MainActivity.kt"))
    assert any("150×52" in p for p in problems), problems


def test_守门能抓到问候语不再给警告槽留位置():
    home = read("ui/app/HomeScreen.kt")
    start, end = _fun_body_span(home, "private fun HomeGreetingRow(")
    anchor = "HomeGreetingTitle(state.greeting, displayName, greetingFocus, Modifier.weight(1f))"
    assert start >= 0 and anchor in home[start:end], "坏样本没有改到任何字符"
    drifted = home[:start] + home[start:end].replace(anchor, anchor.replace("weight(1f)", "weight(0f)"), 1) + home[end:]
    problems = unified_warning_problems(drifted, read("ui/app/HomeWarningProjector.kt"), read("MainActivity.kt"))
    assert any("挤出屏幕" in p for p in problems), problems


def test_守门能抓到紧凑问候语不再换布局或者拆开姓名():
    home = read("ui/app/HomeScreen.kt")
    projector = read("ui/app/HomeWarningProjector.kt")
    main = read("MainActivity.kt")
    for original, changed, expected in (
        ("if (stackWarning)", "if (false)", "挤出屏幕"),
        ("if (!fits && displayName != null)", "if (false)", "姓名会被拆开"),
    ):
        drifted = home.replace(original, changed, 1)
        assert drifted != home, "坏样本没有改到任何字符"
        problems = unified_warning_problems(drifted, projector, main)
        assert any(expected in problem for problem in problems), problems


def test_守门能抓到单条警告丢掉处理路径():
    home = read("ui/app/HomeScreen.kt")
    start, end = _fun_body_span(home, "private fun HomeGreetingRow(")
    body = home[start:end]
    assert "onOpenWarningCard" in body or "onHomeWarning" in body, "坏样本没有改到任何字符"
    drifted_body = body.replace("onOpenWarningCard", "ignoredAction").replace("onHomeWarning", "ignoredAction")
    drifted = home[:start] + drifted_body + home[end:]
    problems = unified_warning_problems(drifted, read("ui/app/HomeWarningProjector.kt"), read("MainActivity.kt"))
    assert any("单条警告没有去处理" in p for p in problems), problems


def test_守门能抓到内联大卡回到首页():
    home = read("ui/app/HomeScreen.kt") + "\nfun SyncFailureCard() {}\n"
    problems = unified_warning_problems(home, read("ui/app/HomeWarningProjector.kt"), read("MainActivity.kt"))
    assert any("SyncFailureCard" in p for p in problems), problems


def test_守门能抓到首页又列出待定位():
    home = read("ui/app/HomeScreen.kt")
    drifted = home.replace(
        "private fun HomeWarningSlot(",
        "private fun HomeWarningPreview() { Text(\"待定位\") }\nprivate fun HomeWarningSlot(",
        1,
    )
    assert drifted != home, "坏样本没有改到任何字符"
    problems = unified_warning_problems(drifted, read("ui/app/HomeWarningProjector.kt"), read("MainActivity.kt"))
    assert any("待定位" in p for p in problems), problems


def test_守门能抓到轮播又单独看阻断():
    home = read("ui/app/HomeScreen.kt")
    drifted = home.replace("DualDutyBoard(", "CardCarousel(\nDualDutyBoard(", 1)
    assert drifted != home, "坏样本没有改到任何字符"
    problems = unified_warning_problems(drifted, read("ui/app/HomeWarningProjector.kt"), read("MainActivity.kt"))
    assert any("CardCarousel" in p for p in problems), problems


def test_守门能抓到值守故障又喂给警告槽():
    home = read("ui/app/HomeScreen.kt")
    drifted = home.replace(
        "HomeWarningFacts(\n                syncFailure",
        "HomeWarningFacts(\n                blockers = emptyList(),\n                syncFailure",
        1,
    )
    assert drifted != home, "坏样本没有改到任何字符"
    problems = unified_warning_problems(drifted, read("ui/app/HomeWarningProjector.kt"), read("MainActivity.kt"))
    assert any("只进对应半卡" in p for p in problems), problems


def test_守门能抓到投影又捡回locksCarousel():
    projector = read("ui/app/HomeWarningProjector.kt")
    drifted = projector.replace(
        "data class HomeWarningProjection(",
        "data class HomeWarningProjection(val locksCarousel: Boolean = false, ",
        1,
    )
    assert drifted != projector, "坏样本没有改到任何字符"
    problems = unified_warning_problems(read("ui/app/HomeScreen.kt"), drifted, read("MainActivity.kt"))
    assert any("locksCarousel" in p for p in problems), problems


def test_守门能抓到清单标题不再带总数():
    projector = read("ui/app/HomeWarningProjector.kt")
    drifted = projector.replace("待处理提醒 · 共 ", "待处理提醒 ", 1)
    assert drifted != projector, "坏样本没有改到任何字符"
    problems = unified_warning_problems(read("ui/app/HomeScreen.kt"), drifted, read("MainActivity.kt"))
    assert any("共 N 项" in p for p in problems), problems


def test_守门能抓到投影不再接同步失败():
    projector = read("ui/app/HomeWarningProjector.kt")
    drifted = projector.replace("HomeFailureBanner", "IgnoredBanner")
    assert drifted != projector, "坏样本没有改到任何字符"
    problems = unified_warning_problems(read("ui/app/HomeScreen.kt"), drifted, read("MainActivity.kt"))
    assert any("同步失败" in p for p in problems), problems


def test_守门能抓到整学期扫描被值守开关拦住():
    main = read("MainActivity.kt")
    start, end = _fun_body_span(main, "private fun semesterUnmatchedLocations(")
    assert start >= 0, "坏样本没有改到任何字符"
    drifted = main[: start + 1] + "\n        if (!formDutyEnabled) return emptyList()\n" + main[start + 1 :]
    assert drifted != main
    problems = unified_warning_problems(read("ui/app/HomeScreen.kt"), read("ui/app/HomeWarningProjector.kt"), drifted)
    assert any("自动值守" in p for p in problems), problems


def test_守门能抓到整学期扫描结果没放进首页():
    main = read("MainActivity.kt")
    drifted = main.replace(
        "unmatchedLocations = semesterUnmatchedLocations()",
        "unmatchedLocations = emptyList()",
        1,
    )
    assert drifted != main, "坏样本没有改到任何字符"
    problems = unified_warning_problems(read("ui/app/HomeScreen.kt"), read("ui/app/HomeWarningProjector.kt"), drifted)
    assert any("HomeState" in p for p in problems), problems


def test_守门能抓到未匹配地点不再打开位置页():
    main = read("MainActivity.kt")
    start, end = _fun_body_span(main, "fun onHomeWarning(")
    assert start >= 0 and "onOpenRoomPicker" in main[start:end], "坏样本没有改到任何字符"
    drifted = main[:start] + main[start:end].replace("onOpenRoomPicker", "ignoredPicker", 1) + main[end:]
    problems = unified_warning_problems(read("ui/app/HomeScreen.kt"), read("ui/app/HomeWarningProjector.kt"), drifted)
    assert any("位置页" in p for p in problems), problems


def test_守门能抓到四张内联大卡任一回潮():
    home = read("ui/app/HomeScreen.kt")
    projector = read("ui/app/HomeWarningProjector.kt")
    main = read("MainActivity.kt")
    for name in _INLINE_WARNING_CARDS:
        drifted = home + "\nfun %s() {}\n" % name
        problems = unified_warning_problems(drifted, projector, main)
        assert any(name in item for item in problems), (name, problems)


def test_守门能抓到警告槽不再显示共N项():
    home = read("ui/app/HomeScreen.kt")
    start, end = _fun_body_span(home, "private fun HomeWarningSlot(")
    assert start >= 0 and "actionLine" in home[start:end], "坏样本没有改到任何字符"
    drifted = home[:start] + home[start:end].replace("actionLine", "titleLine", 1) + home[end:]
    problems = unified_warning_problems(drifted, read("ui/app/HomeWarningProjector.kt"), read("MainActivity.kt"))
    assert any("共 N 项" in item for item in problems), problems


def test_守门能抓到待处理清单被删掉():
    home = read("ui/app/HomeScreen.kt")
    drifted = home.replace("fun HomeWarningSheet(", "fun RemovedSheet(", 1)
    assert drifted != home, "坏样本没有改到任何字符"
    problems = unified_warning_problems(drifted, read("ui/app/HomeWarningProjector.kt"), read("MainActivity.kt"))
    assert any("底部清单" in item for item in problems), problems
