# -*- coding: utf-8 -*-
"""Android 源码纪律守门（issue #77 的硬约束）。

为什么需要它
    这一节列的东西**全是「照抄一行就废」的错误**，而且它们的失败形态都很安静：

    - 调一次 `WebView.pauseTimers()`：全局静态效果，冻死同进程所有 WebView 的 JS
      定时器。后台探针当场卡死，日志里一句都不提。
    - 调一次 `CookieManager.removeAllCookies()`：把瑞数通行证一起清掉，之后每次请求
      都是 400 空体。本来「重新登录一次就好」变成死局（ADR-0004）。
    - 引入 `androidx.security:security-crypto`：官方已废弃，部分机型 Keyset 损坏即崩。

    这三种都不在编译期报错、也不在单测里出现——所以只能写成源码守门。

设计（CODING_STANDARDS 第 1 条：守门必须自证会红）
    判定逻辑全部放在纯函数 [source_violations] 里，输入是「源码文本 + 文件名」。
    于是每条规则都能喂一段**故意写坏的源码**，断言它确实报红。
    如果哪天它退化成「永远返回空列表」，这些反例会立刻失败。

2026-11-27 修复（Standards H3 / H5）
    旧版的剥注释器只认 `//`、`/* */` 与**普通**字符串，于是三件事一起错：
      1. 块注释直接跳过 `end+2`，把注释里的换行也吃掉 —— 报出的行号系统性偏小
         （实测把 `pauseTimers()` 写在真实第 398 行，守门报 350）。报错指向一处
         空行，维护者第一反应是「守门坏了」，然后关掉它。
      2. Kotlin 原始字符串 `\"\"\"...\"\"\"` 不认识：写在原始字符串里的**说明文字**
         被判红（而它正该放行），多行 JS 模板会被误报一片。
      3. 字符字面量 `'"'` 不认识，引号奇偶性被打乱，紧随其后的注释不再被剥。
    现在按 Kotlin 词法做最小正确实现（四态），块注释用**等量换行**替换以保行号，
    并为这三处各补一条会红的反例。

跑法：python -m pytest tests/test_android_source_contract.py -q
"""
from __future__ import annotations

import re
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
ANDROID = REPO / "android"


def iter_sources(root: Path = ANDROID, suffix: str = ".kt") -> list[Path]:
    """Android 工程里的 Kotlin 源码（**不含** 构建产物）。"""
    if not root.is_dir():
        return []
    out = []
    for path in root.rglob("*" + suffix):
        parts = set(path.relative_to(root).parts)
        if parts & {"build", ".gradle", ".kotlin"}:
            continue
        out.append(path)
    return sorted(out)


def strip_comments(source: str) -> str:
    """去掉 Kotlin 的注释，**保留字符串与字符字面量**，**行号 100% 不变**。

    为什么要按词法走（而不是 `re.sub`）：Kotlin 有四种会影响「这个词是不是注释」
    的形态 —— 原始字符串 `\"\"\"...\"\"\"`、普通字符串 `"..."`、字符字面量 `'...'`、
    以及行注释 `//` 与块注释 `/* */`。只看前两种的实现会让 `val c = '"'`
    打乱引号奇偶性，于是后面的注释不再被剥、真实调用被藏起来。

    为什么要用**等量换行**替换块注释（而不是像旧版那样整段跳过）：行号是报错的
    全部价值。把一段 48 行的 KDoc 直接删掉，后面所有诊断就整体前移 48 行，
    报错指向一个空行 —— 那样的守门只会被关掉。
    """
    out: list[str] = []
    index = 0
    length = len(source)

    def drop_block_comment(start: int) -> int:
        """吞掉从 start 开始的块注释，只回吐其中的换行符（保行号）。"""
        end = source.find("*/", start + 2)
        end = length if end == -1 else end + 2
        out.append("\n" * source.count("\n", start, end))
        return end

    while index < length:
        ch = source[index]
        nxt = source[index + 1] if index + 1 < length else ""

        # 1) 行注释：整行内容丢掉，换行符保留（下一轮会原样 append）
        if ch == "/" and nxt == "/":
            newline = source.find("\n", index)
            index = length if newline == -1 else newline
            continue

        # 2) 块注释：等量换行替换
        if ch == "/" and nxt == "*":
            index = drop_block_comment(index)
            continue

        # 3) 原始字符串：`"""..."""`，内部没有转义，原样保留（它不是注释）
        if ch == '"' and nxt == '"' and source[index + 2:index + 3] == '"':
            end = source.find('"""', index + 3)
            end = length if end == -1 else end + 3
            out.append(source[index:end])
            index = end
            continue

        # 4) 普通字符串：内部有反斜杠转义，遇到未转义的结尾引号才结束
        if ch == '"':
            out.append(ch)
            index += 1
            while index < length:
                if source[index] == "\\" and index + 1 < length:
                    out.append(source[index:index + 2])
                    index += 2
                    continue
                out.append(source[index])
                if source[index] == '"':
                    index += 1
                    break
                index += 1
            continue

        # 5) 字符字面量：`'a'` / `'\\n'` / `'"'`，最多两三个字符，同样要跳过
        if ch == "'":
            out.append(ch)
            index += 1
            while index < length:
                if source[index] == "\\" and index + 1 < length:
                    out.append(source[index:index + 2])
                    index += 2
                    continue
                out.append(source[index])
                if source[index] == "'":
                    index += 1
                    break
                index += 1
            continue

        out.append(ch)
        index += 1
    return "".join(out)


# 每条规则 = (名字, 正则, 提示)。正则作用在**已剥注释**的源码上。
#
# 为什么前两条要求「有点号接收者」：`pauseTimers` / `removeAllCookies` 都是实例方法，
# 真实调用**必然**写成 `w.pauseTimers()` / `cookieManager.removeAllCookies(null)`。
# 而文档里说明「本工程绝不调用 pauseTimers()」是**不带接收者**的裸名字。
# 用这条判据可以把「说明文字」与「真实调用」分开，而不必把整个原始字符串放行 ——
# 放行的代价是：真有人把注入用的 JS 写在 `"""..."""` 里，整段就没人看了。
#
# 反例边界（写下来是为了不让下一个人误以为它可以随便放宽）：
#  - 裸写 `pauseTimers()`（无接收者）**抓不到**。这在 Kotlin 里不是合法调用形态，
#    属于可接受的漏检；换成「字符串一律扫」则会把文档判红，那个代价更高。
FORBIDDEN_CALLS = (
    (
        "WebView.pauseTimers",
        re.compile(r"\.\s*pauseTimers\s*\("),
        "全工程严禁调用 WebView.pauseTimers()：它是全局静态效果，会冻死同进程所有 "
        "WebView 的 JS 定时器，后台探针当场卡死且日志无痕迹。",
    ),
    (
        "CookieManager.removeAllCookies",
        re.compile(r"\.\s*removeAllCookies\s*\("),
        "全工程严禁调用 CookieManager.removeAllCookies()：它会把瑞数通行证一起清掉，"
        "之后每次请求都是 400 空体（ADR-0004）。只能按 AuthSessionCookies 白名单选择性清。",
    ),
    (
        "JS 定时器",
        re.compile(r"\bsetInterval\s*\("),
        "JS 里不许用 setInterval：锁屏时 Chromium 会把它压到分钟级。节拍必须由 "
        "Kotlin 协程 delay() 驱动。",
    ),
)


def source_violations(source: str, filename: str = "<source>") -> list[str]:
    """返回这份源码违反纪律的地方（空列表 = 干净）。纯函数，可喂坏样本自证会红。"""
    code = strip_comments(source)
    problems = []
    for name, pattern, hint in FORBIDDEN_CALLS:
        for match in pattern.finditer(code):
            line = code.count("\n", 0, match.start()) + 1
            problems.append("%s:%d: [%s] %s" % (filename, line, name, hint))
    return problems


def scan_repo(root: Path = ANDROID) -> list[str]:
    problems: list[str] = []
    for path in iter_sources(root):
        text = path.read_text(encoding="utf-8", errors="replace")
        problems.extend(
            source_violations(text, path.relative_to(REPO).as_posix()))
    return problems


# ---------------------------------------------------------------------------
# 正向契约
# ---------------------------------------------------------------------------

def test_源码里没有禁用调用():
    problems = scan_repo()
    assert problems == [], "Android 源码违反硬约束：\n" + "\n".join(problems)


def test_扫描到的源码不是零():
    """防「rglob 返回空列表 -> 永远通过」。"""
    files = iter_sources()
    assert len(files) >= 10, "只扫到 %d 个 Kotlin 文件：%r" % (
        len(files), [p.name for p in files])


def test_确实覆盖到离屏探针与凭据两个关键文件():
    scanned = {p.name for p in iter_sources()}
    for required in ("OffscreenWebViewProbe.kt", "CredentialVault.kt",
                     "ProbeForegroundService.kt", "NotificationHelper.kt",
                     "CasFormSubmitter.kt"):
        assert required in scanned, "%s 不在源码守门的扫描集合里" % required


def test_销毁顺序是停加载_清空_刷新_销毁():
    """顺序是硬的：stopLoading → about:blank → removeAllViews → flush → destroy。

    调换任何一步都会出现「偶发崩溃」或「下一个 WebView 拿不到焦点」，
    而这两个现象都不指向真正的原因。
    """
    probe = (ANDROID / "app/src/main/kotlin/edu/swun/aci/app/web/OffscreenWebViewProbe.kt")
    code = strip_comments(probe.read_text(encoding="utf-8"))
    # 从函数签名之后开始找：否则 destroy() 会先匹配到 "fun destroy()" 里的那一段
    destroy = code[code.index("fun destroy()") + len("fun destroy()"):]
    order = []
    for marker, label in (
        ("stopLoading()", "stopLoading"),
        ('loadUrl("about:blank")', "aboutBlank"),
        ("removeAllViews()", "removeAllViews"),
        ("flush()", "flush"),
        ("destroy()", "destroy"),
    ):
        position = destroy.find(marker)
        assert position != -1, "销毁流程里缺少 %s" % label
        order.append((position, label))
    assert [label for _, label in sorted(order)] == [
        "stopLoading", "aboutBlank", "removeAllViews", "flush", "destroy",
    ], "销毁顺序不对：%r" % (sorted(order),)


def _dependencies_block(build_text: str) -> str:
    """截出 `dependencies { ... }` 块（先剥注释，再按花括号配平）。"""
    code = strip_comments(build_text)
    start = code.find("dependencies {")
    assert start != -1, "build.gradle.kts 里没有 dependencies 块"
    depth = 0
    for index in range(start + len("dependencies "), len(code)):
        if code[index] == "{":
            depth += 1
        elif code[index] == "}":
            depth -= 1
            if depth == 0:
                return code[start:index + 1]
    raise AssertionError("dependencies 块没有闭合")


def test_凭据存储用Tink而不是已废弃的security_crypto():
    """H5：守门必须保护**依赖声明**，不是注释里出现的那个词。

    旧版断言 `"tink" in build.lower()`（整个文件），于是删掉真正的
    `implementation(libs.tink.android)` 之后，文件开头那句「Keystore + **Tink** AEAD」
    的注释依然让断言通过 —— 那条守门保护的是注释。
    """
    build = (ANDROID / "app/build.gradle.kts").read_text(encoding="utf-8")
    versions = (ANDROID / "gradle/libs.versions.toml").read_text(encoding="utf-8")

    deps = _dependencies_block(build)
    assert "implementation(libs.tink.android)" in deps, (
        "dependencies 块里没有 implementation(libs.tink.android) —— "
        "注释里提到 Tink 不算依赖")
    assert "tink-android" in versions, "版本目录里没有 tink-android"

    # 依赖声明里不许出现 security-crypto（注释里说「不用它」是合法说明）
    for line in deps.splitlines():
        stripped = line.strip()
        assert "security-crypto" not in stripped, (
            "依赖里出现了已废弃的 security-crypto：%r" % stripped)


def test_清单声明specialUse前台服务与所需权限():
    manifest = (ANDROID / "app/src/main/AndroidManifest.xml").read_text(encoding="utf-8")
    for needle in (
        'android:foregroundServiceType="specialUse"',
        "PROPERTY_SPECIAL_USE_FGS_SUBTYPE",
        "android.permission.POST_NOTIFICATIONS",
        "android.permission.SCHEDULE_EXACT_ALARM",
        "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
        "android.permission.RECEIVE_BOOT_COMPLETED",
        "android.permission.WAKE_LOCK",
        "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
    ):
        assert needle in manifest, "清单缺少 %r" % (needle,)
    # dataSync 有 6 小时硬上限，绝不能用它
    assert 'foregroundServiceType="dataSync"' not in manifest


def test_开机接收器不直接拉起前台服务且不再自动预约探活():
    """Android 15 禁止 BOOT_COMPLETED 直接 startForegroundService。

    并且（评审 J10）：Slice 0 没有课表缓存，开机时**不该**顺手排一次 2 分钟探活 ——
    旧实现那样做，等于每次重启都在用户没要求的情况下拉起前台服务 + 发通知。
    """
    boot = (ANDROID / "app/src/main/kotlin/edu/swun/aci/app/probe/BootReceiver.kt")
    code = strip_comments(boot.read_text(encoding="utf-8"))
    assert "startForegroundService" not in code, "BootReceiver 里直接拉起了前台服务"
    assert "ProbeForegroundService.start" not in code, "BootReceiver 里调了 ProbeForegroundService.start"
    assert "scheduleLockScreenTest" not in code, (
        "BootReceiver 又在开机时预约测试探活：那是测试脚手架泄漏成运行行为")
    assert "scheduleFromCachedTimetable" in code, "BootReceiver 应保留 Slice 2 的课表重注册入口"


_COMPILE_SDK = re.compile(r"compileSdk\s*=\s*(\d+)")
_ABORT_ON_ERROR_FALSE = re.compile(r"abortOnError\s*=\s*false\b")


def build_sdk_problems(build_source: str) -> list[str]:
    """编译基线与 release lint 口径。

    compileSdk 必须恰好是 36。`abortOnError = false` 会把 lint 错误整表放过，
    禁止出现在可执行代码里；注释里提到这句禁令不算违规。
    `checkReleaseBuilds = false` 只跳过 AGP 8.7 在 Kotlin 2.2 上会崩的
    release vital，不在这里判红。
    """
    problems: list[str] = []
    code = strip_comments(build_source)
    sdks = _COMPILE_SDK.findall(code)
    if sdks != ["36"]:
        problems.append("compileSdk 应当恰好是一次 36，实际 %r" % (sdks,))
    if _ABORT_ON_ERROR_FALSE.search(code):
        problems.append("禁止 abortOnError = false：那会全局放过 lint 错误")
    return problems


def test_构建配置的minSdk与targetSdk():
    build = (ANDROID / "app/build.gradle.kts").read_text(encoding="utf-8")
    assert "minSdk = 26" in build, "minSdk 必须是 26"
    assert "targetSdk = 35" in build, "targetSdk 必须是 35"
    problems = build_sdk_problems(build)
    assert problems == [], "\n".join(problems)
    assert "checkReleaseBuilds = false" in strip_comments(build), (
        "release vital 的工具链崩溃豁免没了：AGP 8.7 + Kotlin 2.2 的 lintVital 会崩")


def test_守门能抓到compileSdk退回35():
    build = (ANDROID / "app/build.gradle.kts").read_text(encoding="utf-8")
    drifted = build.replace("compileSdk = 36", "compileSdk = 35", 1)
    assert drifted != build, "坏样本没有改到任何字符，红证明本身失效"
    problems = build_sdk_problems(drifted)
    assert problems, "compileSdk 退回 35 居然没被抓到"
    assert any("35" in p for p in problems), problems


def test_守门能抓到abortOnError被关掉():
    build = (ANDROID / "app/build.gradle.kts").read_text(encoding="utf-8")
    drifted = build + "\n    lint {\n        abortOnError = false\n    }\n"
    problems = build_sdk_problems(drifted)
    assert any("abortOnError" in p for p in problems), problems


def test_注释里的abortOnError不算关掉():
    """注释里写明这条禁令，不能把一份正确的编译配置判红。"""
    sourced = "compileSdk = 36\n// 禁止写成 abortOnError = false\n"
    assert build_sdk_problems(sourced) == [], build_sdk_problems(sourced)


def test_业务Cookie名单严格六个且不含瑞数():
    """Kotlin 侧的名单必须与 cloud/login.py 逐字一致（跨端契约）。"""
    kotlin = (ANDROID / "core-signer/src/main/kotlin/edu/swun/aci/signer/"
              "AuthSessionCookies.kt").read_text(encoding="utf-8")
    expected = ("Authorization", "JSESSIONID", "route", "routes", "CASTGC", "happyVoyage")
    block = kotlin[kotlin.index("val NAMES"):]
    block = block[:block.index(")")]
    for name in expected:
        assert '"%s"' % name in block, "Kotlin 名单缺少 %r" % (name,)
    assert block.count('"') == len(expected) * 2, (
        "名单里多了或少了条目：%r" % block)

        # cloud/ 是私有仓库的 Python 侧，不在公开导出树里；
    # 跨端 Cookie 名单对齐只在私有仓库运行。

def test_验证码选择器不含dllt():
    kotlin = (ANDROID / "core-signer/src/main/kotlin/edu/swun/aci/signer/"
              "CasLoginContract.kt").read_text(encoding="utf-8")
    # 剥掉注释：文件里必须**用注释写明**「#dllt 不能进表」，那正是不许出现的理由。
    code = strip_comments(kotlin)
    assert "#dllt" not in code, (
        "#dllt 是正常登录表单的隐藏字段，绝不能当人机校验选择器")


# ---------------------------------------------------------------------------
# 离屏探针的回传通道（评审 P0-1）
# ---------------------------------------------------------------------------

PROBE_FILE = ANDROID / "app/src/main/kotlin/edu/swun/aci/app/web/OffscreenWebViewProbe.kt"
BRIDGE_FILE = ANDROID / "app/src/main/kotlin/edu/swun/aci/app/web/SwunProbeBridge.kt"
PROFILE_FILE = ANDROID / "app/src/main/kotlin/edu/swun/aci/app/web/WebViewProfile.kt"
MAIN_ACTIVITY = ANDROID / "app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt"
SERVICE_FILE = ANDROID / "app/src/main/kotlin/edu/swun/aci/app/probe/ProbeForegroundService.kt"
WINDOW_SESSION_FILE = (
    ANDROID / "core-signer/src/main/kotlin/edu/swun/aci/signer/WindowSession.kt"
)


def _code(path: Path) -> str:
    return strip_comments(path.read_text(encoding="utf-8"))


def bridge_violations(probe_code: str, bridge_code: str) -> list[str]:
    """回传通道的契约：桥接实现 + 「探针真的用上了它」。

    为什么判定要覆盖**两个**文件：2026-11-27 的真机反馈之后，桥接从离屏探针里抽到了
    共享的 `SwunProbeBridge`（前台全屏登录页与离屏探针必须用同一个，否则「前台看得见、
    后台探不通」永远归因不清）。如果守门还只读离屏探针那一个文件，它会在探针**没有**
    用上共享通道时依然通过 —— 那正是 CODING_STANDARDS 第 1 条说的坏守门。

    纯函数（输入是两份源码文本），下面每条反向用例都喂坏样本自证会红。
    """
    problems: list[str] = []
    # 1) 桥接实现本身
    if "addJavascriptInterface" not in bridge_code:
        problems.append("桥接没有 addJavascriptInterface：探针结果无法回传")
    if "PageProbeScript.BRIDGE_NAME" not in bridge_code:
        problems.append("桥接对象名必须引用 PageProbeScript.BRIDGE_NAME（两处手写名字必然分叉）")
    if "@JavascriptInterface" not in bridge_code:
        problems.append("桥接方法没有 @JavascriptInterface 注解")
    # 红证明的另一半：探针不得再依赖 evaluateJavascript 的返回值当结果
    if "deferred.await()" not in bridge_code:
        problems.append("探针没有等待桥接回调，仍可能读 evaluateJavascript 的返回值")
    for name in ("pendingProbes", "withTimeoutOrNull"):
        if name not in bridge_code:
            problems.append("探针缺少 %s（超时与映射表清理）" % name)
    # 2) 离屏探针真的复用它（否则「共享」只写在注释里）
    if "ProbeChannel" not in probe_code:
        problems.append("离屏探针没有用共享 ProbeChannel：桥接会出现两份实现")
    if "WebViewProfile.apply" not in probe_code:
        problems.append("离屏探针没有用共享 WebViewProfile.apply：WebSettings 与前台登录页会分叉")
    return problems


def test_离屏探针必须注册JavascriptInterface并复用共享通道():
    """结果只能经桥接回传。

    为什么钉源码而不是只钉脚本：脚本里 `window.SwunProbeBridge.onProbeResult(...)`
    调用得再对，只要 Kotlin 侧没有 `addJavascriptInterface`，那个 `window` 上根本
    没有这个方法 —— try/catch 会把异常吞掉，表现是**每一轮都超时**。
    """
    problems = bridge_violations(_code(PROBE_FILE), _code(BRIDGE_FILE))
    assert problems == [], "探针回传通道不合规：\n" + "\n".join(problems)


def test_桥接守门能抓到删掉addJavascriptInterface():
    """反向证明：把共享桥接里的注册删掉，守门必须红（否则它只是在保护注释）。"""
    bridge = _code(BRIDGE_FILE).replace("addJavascriptInterface", "/* gone */")
    problems = bridge_violations(_code(PROBE_FILE), bridge)
    assert any("addJavascriptInterface" in p for p in problems), problems


def test_桥接守门能抓到离屏探针自己另起一份实现():
    """另一半：桥接没问题、但探针没用共享通道 —— 两份实现的分叉正是要防的东西。"""
    probe = _code(PROBE_FILE)
    broken = probe.replace("ProbeChannel", "LocalBridge").replace("WebViewProfile.apply", "Unit")
    assert broken != probe
    problems = bridge_violations(broken, _code(BRIDGE_FILE))
    assert any("ProbeChannel" in p for p in problems), problems
    assert any("WebViewProfile" in p for p in problems), problems


def test_清理Cookie覆盖双host多Path并回读验证():
    """评审 P0-2 的三处缺陷必须留在源码里可见。"""
    plan = (ANDROID / "core-signer/src/main/kotlin/edu/swun/aci/signer/"
            "SessionCookiePlan.kt").read_text(encoding="utf-8")
    code = strip_comments(plan)
    for needle in ("authserver.swun.edu.cn", "ktkq.swun.edu.cn",
                   '"/jwmobile"', '"/authserver"', '".swun.edu.cn"'):
        assert needle in code, "清理计划缺少 %r" % (needle,)

    probe = (ANDROID / "app/src/main/kotlin/edu/swun/aci/app/web/OffscreenWebViewProbe.kt")
    probe_code = strip_comments(probe.read_text(encoding="utf-8"))
    assert "SessionCookiePlan.ENUMERATION_URLS" in probe_code, (
        "清理没有按计划的 4 个入口枚举（只问教务入口看不到 CAS 侧 cookie）")
    assert "SessionCookiePlan.residualNames" in probe_code, (
        "清理后没有回读验证：残留会静默当成功")
    assert "CookieClearOutcome.Residual" in probe_code, (
        "回读出残留后没有转成显式失败")


def test_自动重登有单次预算且熔断口径统一():
    service = (ANDROID / "app/src/main/kotlin/edu/swun/aci/app/probe/ProbeForegroundService.kt")
    code = strip_comments(service.read_text(encoding="utf-8"))
    assert "RecoveryBudget" in code, "没有单次恢复预算"
    # 遇 SESSION_EXPIRED 必须尝试恢复，而不是只 break 掉收口
    assert "recoverOnceIfPossible" in code, "探活遇到业务会话失效时没有尝试单次恢复"
    # 三态凭据：Absent / Corrupt / Present 必须分开处理
    for needle in ("CredentialLoad.Absent", "CredentialLoad.Corrupt", "CredentialLoad.Present"):
        assert needle in code, "凭据三态里的 %s 没有被调用方区分" % needle
    assert "vault.clear()" in code, "熔断/损坏时没有清掉凭据"
    # 进窗与收口的过程态统一刷新到同一条静默常驻状态条（Spec #41），不再单独发通知
    assert "updateForegroundProgress" in code, "没有把进窗/收口摘要刷新到常驻状态条"
    assert "CHANNEL_FG_SERVICE_STATUS" in strip_comments(
        (ANDROID / "app/src/main/kotlin/edu/swun/aci/app/notify/NotificationHelper.kt")
        .read_text(encoding="utf-8")
    ), "常驻状态条没有走静默渠道"


def test_通知渠道只有一份真源():
    """评审 H6：PlatformContracts 里的渠道副本必须删掉。"""
    platform = (ANDROID / "app/src/main/kotlin/edu/swun/aci/app/probe/PlatformContracts.kt")
    code = strip_comments(platform.read_text(encoding="utf-8"))
    for ghost in ("NOTIFICATION_CHANNEL_IDS", "NOTIFICATION_CHANNEL_IMPORTANCE",
                  "mayClearCookie", "COOKIE_CLEAR_SET"):
        assert ghost not in code, (
            "PlatformContracts 里还留着多渠道副本/纯转发：%s" % ghost)

    notify = strip_comments(
        (ANDROID / "app/src/main/kotlin/edu/swun/aci/app/notify/NotificationHelper.kt")
        .read_text(encoding="utf-8"))
    assert "CHANNEL_IMPORTANCE" in notify, "NotificationHelper 里没有渠道->重要性的唯一真源"
    assert "RedactedSummary.scrub" in notify, "通知入口没有接脱敏（H8）"


def test_表单提交前回读且派发三类事件():
    submitter = (ANDROID / "app/src/main/kotlin/edu/swun/aci/app/web/CasFormSubmitter.kt")
    code = strip_comments(submitter.read_text(encoding="utf-8"))
    for event in ("'input'", "'change'", "'blur'"):
        assert event in code, "表单填值后没有派发 %s 事件" % event
    assert "notsticky" in code, "提交前没有回读比对（值被框架回填清空就会空提交）"
    assert "CasLoginContract.MAX_FORM_SUBMITS" in code, "提交次数上限没有被真正读取"


# ---------------------------------------------------------------------------
# 真机反馈（2026-11-27，Android 15 实测截图）：安全区 / 全屏登录页 / 屏内诊断
# ---------------------------------------------------------------------------

# 这一节的判据全部来自**真机现场**，而它们的失败形态都很安静：
#   - 少一个 safeDrawingPadding()：只表现为「标题被状态栏盖住」，模拟器上看不出来；
#   - WebView 还是 360dp 的内嵌框：功能都在，只是手机上没法用；
#   - 缺 setAcceptThirdPartyCookies：登录「成功」但业务首页立刻退回登录；
#   - 缺 onReceivedHttpError：页面卡死，而屏幕上没有任何可读线索。
# 所以每一条都要在源码层面钉住，并且都配一条「喂坏样本必须红」的反证。

FULLSCREEN_FN = "private fun FullScreenWebPage("


def _find_matching_brace(code: str, open_index: int) -> int:
    """从 `open_index` 处的 `{` 出发，返回与之配对的 `}` 下标（找不到返回 -1）。

    为什么不能只数花括号：Kotlin 的字符串 / 字符字面量里可以出现 `{` `}`
    （`"收到 ${x}"`、`'}' `），只数括号会在那里提前收尾。这里按 Kotlin 词法
    跳过字符串与字符字面量，再做深度计数。
    """
    depth = 0
    index = open_index
    length = len(code)
    while index < length:
        ch = code[index]
        # 原始字符串：内部没有转义，整段跳过
        if ch == '"' and code.startswith('"""', index):
            end = code.find('"""', index + 3)
            index = length if end == -1 else end + 3
            continue
        if ch == '"':
            index += 1
            while index < length:
                if code[index] == "\\":
                    index += 2
                    continue
                if code[index] == '"':
                    index += 1
                    break
                index += 1
            continue
        if ch == "'":
            index += 1
            while index < length:
                if code[index] == "\\":
                    index += 2
                    continue
                if code[index] == "'":
                    index += 1
                    break
                index += 1
            continue
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return index
        index += 1
    return -1


def _braced_block_after(code: str, index: int) -> str:
    """取 `index` 之后第一对配对花括号的**内部**文本；不是花括号块就返回空串。"""
    open_index = code.find("{", index)
    if open_index == -1:
        return ""
    close_index = _find_matching_brace(code, open_index)
    if close_index == -1:
        return ""
    return code[open_index + 1:close_index]


def _outer_finally_at(compact_body: str, start: int = 0) -> int:
    """紧凑函数体里**最后一个** `finally{` 的下标（-1 = 没有）。

    函数体已经被括号配平截准了（见 [_function_body]），所以这里 rfind 找到的就是
    这个函数自己的外层 finally —— 旧实现之所以会锚错，是它的「体」横跨了相邻函数。
    """
    return compact_body.rfind("finally{", start)


def _function_body(code: str, signature: str) -> str:
    """截出**这一个函数**的体：从签名的第一个 `{` 到与之配对的 `}`。

    为什么不再用「到下一条 `private fun` 为止」：那是**贪心分段**，只要函数里有
    嵌套的 lambda / 协程 / 内联 Composable，它就会一直吃到下一个函数。评审实测
    `ensureCoordinator` 的「体」有 ~15KB，于是 `rfind("}finally{")` 落在了
    `runWindow` 的 finally 上 —— 那条「外层 finally」断言等于什么都没比。
    现在按括号配平截取（跳过字符串里的括号），每个断言都只看目标函数自己。
    """
    start = code.find(signature)
    if start == -1:
        return ""
    open_index = code.find("{", start + len(signature))
    if open_index == -1:
        return ""
    close_index = _find_matching_brace(code, open_index)
    if close_index == -1:
        return ""
    return code[open_index + 1:close_index]


def main_activity_violations(code: str) -> list[str]:
    """主界面与全屏登录页的布局/诊断契约（纯函数，坏样本可自证会红）。"""
    problems: list[str] = []
    # 1) Android 15 edge-to-edge 安全区：根容器必须把 system bars 让出来
    if "safeDrawingPadding" not in code:
        problems.append(
            "MainActivity 根容器没有 safeDrawingPadding()：targetSdk 35 下顶部内容会压在状态栏上")
    if "imePadding" not in code:
        problems.append("MainActivity 没有 imePadding()：键盘会盖住测试账密输入框")
    # 2) 旧的内嵌小框必须消失
    if re.search(r"\.\s*height\(\s*360\.dp\s*\)", code):
        problems.append("还留着 height(360.dp) 的内嵌登录框：手机上无法操作，必须改成独立全屏页")
    # 3) 全屏页：WebView 占满剩余屏幕，且**不在** verticalScroll 里
    body = _function_body(code, FULLSCREEN_FN)
    if not body:
        problems.append("找不到 FullScreenWebPage：全屏登录页没有独立的 Composable")
        return problems
    if not re.search(r"\.\s*weight\(\s*1f\s*\)", body):
        problems.append("全屏页的 WebView 没有 weight(1f)：它没有占满工具条以下的剩余屏幕")
    if "verticalScroll" in body:
        problems.append("全屏页里出现了 verticalScroll：WebView 被嵌套在滚动的 Column 里")
    # 4) 工具条六件事：返回 / 脱敏来源 / 刷新 / CAS / 探针 / UA 开关
    for needle, why in (
        ("JwcUrl.safeOriginLabel", "工具条没有展示脱敏后的当前来源"),
        ("CasLoginContract.CAS_LOGIN_URL", "工具条没有「去 CAS 登录」按钮"),
        ("用本页测探针", "工具条没有「用本页测探针」诊断按钮"),
        ("UaMarkerPreference.setRemoveMarkerEnabled", "UA 开关没有落盘（后台离屏探针读不到同一份偏好）"),
        ("WebViewProfile.apply", "全屏页没有复用共享 WebSettings 配置"),
        ("ProbeChannel", "全屏页没有复用共享 SwunProbeBridge 通道"),
    ):
        if needle not in body:
            problems.append(why + "（缺 %s）" % needle)
    # 5) 实时诊断：HTTP 错误 / 网络错误 / 探针结果三条都必须能上屏
    for needle, why in (
        ("onReceivedHttpError", "没有 onReceivedHttpError：HTTP 状态码无法显示，蓝点仍是黑盒"),
        ("WebDiagnostics.httpErrorLine", "HTTP 错误没有转成可读的诊断行"),
        ("onReceivedError", "没有 onReceivedError：网络层失败（ERR_EMPTY_RESPONSE）不可见"),
        ("WebDiagnostics.networkErrorLine", "网络错误没有转成可读的诊断行"),
        ("WebDiagnostics.probeLine", "探针结果没有转成可读的诊断行"),
    ):
        if needle not in code:
            problems.append(why)
    # 6) 退出必须释放（不 pauseTimers，走共享的释放顺序）
    if "WebViewLifecycle.release" not in body:
        problems.append("退出全屏页没有走 WebViewLifecycle.release：会话不会落盘、WebView 不释放")
    # 7) 主页面必须有「最近运行日志」区（解锁回来一眼看到每轮结果）
    for needle, why in (
        ("RecentRunLogStore.read", "主界面没有读最近运行日志"),
        ("RecentRunLogStore.clear", "主界面没有「清空」按钮的落地实现"),
        ("最近运行日志", "主界面没有「最近运行日志」这个区块"),
    ):
        if needle not in code:
            problems.append(why)
    return problems


def shared_webview_violations(profile: str, probe: str, activity: str) -> list[str]:
    """共享 WebSettings 契约：配置只在 [WebViewProfile] 里有一份，两处都用它。

    为什么判定「两处都不能自己写 settings」：这不是洁癖。真机反馈里「前台能看见数据、
    后台探不通」的根因之一就是两份配置漂移；把它们合成一份之后，再有人在前台页里
    写一句 `view.settings.xxx = ...`，漂移就重新开始了 —— 守门必须拦住这一句。
    """
    problems: list[str] = []
    required = {
        "javaScriptEnabled": "瑞数签名脚本要靠 JS",
        "domStorageEnabled": "localStorage.EM_TOKEN 在这里",
        "databaseEnabled": "登录中间态会写 WebSQL/IndexedDB",
        "useWideViewPort": "不开就按桌面宽度排版",
        "loadWithOverviewMode": "不开就显示成缩小的桌面版",
        "MIXED_CONTENT_COMPATIBILITY_MODE": "混合内容必须走兼容模式",
        "setAcceptCookie": "CookieManager.acceptCookie",
        "setAcceptThirdPartyCookies": "CAS 域发 cookie、业务域读，不开就永远回退登录",
        "UserAgentPolicy": "UA 必须按共享开关处理（去 ; wv) 的纯函数）",
    }
    for needle, why in required.items():
        if needle not in profile:
            problems.append("共享配置缺少 %s（%s）" % (needle, why))
    for name, code in (("离屏探针", probe), ("全屏登录页", activity)):
        if "WebViewProfile.apply" not in code:
            problems.append("%s 没有用 WebViewProfile.apply：配置会分叉" % name)
        # 自己写一份 settings 就等于分叉重新开始
        if re.search(r"\.settings\.apply\s*\{", code):
            problems.append("%s 里自己写了一份 settings.apply —— 配置必须只有 WebViewProfile 一处" % name)
    return problems


def service_log_violations(code: str) -> list[str]:
    """前台服务必须把「唤醒 / 每轮 / 自动重登 / 收口」写进屏内日志。"""
    problems: list[str] = []
    if "RecentRunLogStore.append" not in code:
        problems.append("ProbeForegroundService 没有写屏内运行日志")
    for needle, why in (
        ("收到唤醒", "每次唤醒没有留一条记录"),
        ("轮 ", "每轮探活没有留一条记录（含耗时）"),
        ("自动重登", "自动重登结果没有留一条记录"),
        ("收口", "收口摘要没有留一条记录"),
    ):
        if needle not in code:
            problems.append(why)
    return problems


def test_主界面有安全区_没有内嵌小框_全屏页占满并显示诊断():
    problems = main_activity_violations(_code(MAIN_ACTIVITY))
    assert problems == [], "MainActivity 不满足真机反馈的修复要求：\n" + "\n".join(problems)


def test_前台与离屏共用一份WebSettings且UA一致():
    problems = shared_webview_violations(
        _code(PROFILE_FILE), _code(PROBE_FILE), _code(MAIN_ACTIVITY))
    assert problems == [], "共享 WebView 配置不合规：\n" + "\n".join(problems)


def test_前台服务把每轮结果写进屏内日志():
    problems = service_log_violations(_code(SERVICE_FILE))
    assert problems == [], "屏内运行日志不完整：\n" + "\n".join(problems)


# ---------------------------------------------------------------------------
# 第二轮真机反馈（2026-11-27，ColorOS / Android 15 实测）
# ---------------------------------------------------------------------------
#
# 这一轮的五个问题有一个共同点：**界面上什么错都不报**。
#   - 点按钮改了 statusText，但它跟着列表滚到顶部 → 「点了没反馈」；
#   - 2 分钟闹钟没响，用户无法区分「没排上 / 没响 / 响了但起不来」；
#   - 切出应用后通知冻在第 1 轮（反复 startForeground 被 ROM 限制）；
#   - 离屏 WebView 没有可见窗口，渲染器被系统降优先级后冻结；
#   - 找不到「自启动 / 完全后台行为」的入口。
# 每一条都写成可判定的源码契约，并配「喂坏样本必须红」的反证。

SCHEDULER_FILE = ANDROID / "app/src/main/kotlin/edu/swun/aci/app/probe/ProbeScheduler.kt"
ALARM_RECEIVER = ANDROID / "app/src/main/kotlin/edu/swun/aci/app/probe/ProbeAlarmReceiver.kt"
NOTIFY_FILE = ANDROID / "app/src/main/kotlin/edu/swun/aci/app/notify/NotificationHelper.kt"


def feedback_violations(files: dict) -> list[str]:
    """第二轮真机反馈的源码契约。输入是「文件名 -> 剥注释后的源码」。

    为什么把五个文件一起判：这五项**互相兜底**才成立。例如「闹钟改用 setAlarmClock」
    单独看是好事，但如果接收器仍然静默吞异常，用户看到的还是「什么都没发生」；
    「通知不再重复 startForeground」单独看也对，但若进度文本没有时间戳，用户仍然
    看不出它到底有没有在刷新。把它们放在同一个纯函数里，才挡得住「只修一半」。
    """
    problems: list[str] = []

    activity = files.get("MainActivity.kt", "")
    # 1) 状态固定在顶部（显示调用必须出现在 verticalScroll 之前）
    #
    # 用正则而不是字面量 "Text(statusText"：这次改动就给 Text 加了 maxLines/overflow，
    # 于是参数被换行拆开。守门若钉死调用形态，下次改样式就会误报 —— 那会让人去关守门，
    # 而它本来要保护的是**位置关系**（在滚动区之前还是之后）。
    #
    # 只看 PoCContent 的函数体：三页壳 AppContent 里也有合法的可滚动内容（迁移后的
    # 对话框正文），全文件取「第一处 verticalScroll」会把它们的先后顺序误判成
    # 「状态文本被放进了滚动区」。
    poc_at = activity.find("fun PoCContent(")
    if poc_at < 0:
        problems.append("找不到 PoCContent：无法确认状态文本固定在顶部")
        poc = ""
    else:
        poc = _braced_block_after(activity, poc_at)
    status_match = re.search(r"Text\(\s*statusText", poc)
    scroll_at = poc.find("verticalScroll(rememberScrollState())")
    if status_match is None:
        problems.append("主界面没有显示 statusText")
    elif scroll_at == -1 or status_match.start() > scroll_at:
        problems.append("statusText 落在 verticalScroll 内：滑到底部点按钮看不到状态变化")
    # 2) 即时反馈：应用内轻提示（#239 起替换系统 Toast）
    #
    # 判据看两件事：系统 Toast 不能再回来（它样式不可控，且不在应用浮层体系里），
    # `showToast` 这个唯一出口必须真的把消息交给轻提示控制器。
    if "Toast.makeText" in activity:
        problems.append("仍在用系统 Toast：即时反馈必须走应用内轻提示")
    if "snackbarController.show(" not in activity:
        problems.append("showToast 没有接到轻提示控制器：按钮反馈会静默消失")
    if activity.count("showToast(") < 6:
        problems.append("轻提示覆盖不足（%d 处）：主要按钮都必须给即时反馈" % activity.count("showToast("))
    # 3) 预约成功要有确认通知（熄屏后唯一还能看见的证据）
    if "NotificationHelper.notify" not in activity:
        problems.append("预约锁屏探活没有发确认通知：熄屏后用户看不到任何证据")
    if "CHANNEL_SCHEDULE_SUMMARY" not in activity:
        problems.append("预约确认通知没有走 IMPORTANCE_DEFAULT 的摘要渠道")
    # 4) 应用详情入口（自启动 / 完全后台行为）
    if "ACTION_APPLICATION_DETAILS_SETTINGS" not in activity:
        problems.append("权限体检区没有「应用详情」入口：找不到自启动与完全后台行为")

    # 5) 闹钟：setAlarmClock + 保留可见的退化路径
    scheduler = files.get("ProbeScheduler.kt", "")
    if "setAlarmClock" not in scheduler:
        problems.append("探活闹钟没有升级为 setAlarmClock（Doze / 厂商省电下最稳的一条路径）")
    if "AlarmClockInfo" not in scheduler:
        problems.append("setAlarmClock 缺少 AlarmClockInfo（状态栏闹钟图标靠它）")
    if "setAndAllowWhileIdle" not in scheduler:
        problems.append("没有精确闹钟权限时的退化路径被删了：那会让失败变成静默")

    # 6) 接收器：绝不静默吞错
    receiver = files.get("ProbeAlarmReceiver.kt", "")
    if "RecentRunLogStore.append" not in receiver:
        problems.append("闹钟接收器进门没写屏内日志：时间线无法回溯")
    if "CHANNEL_SIGN_RESULT_ALERT" not in receiver:
        problems.append("拉起前台服务失败时没有发 IMPORTANCE_HIGH 告警：2 分钟黑盒依旧是黑盒")
    if "javaClass.simpleName" not in receiver:
        problems.append("告警正文没写具体异常类名：用户不知道该改哪一项权限")

    # 7) 离屏 WebView 渲染器优先级
    probe = files.get("OffscreenWebViewProbe.kt", "")
    if "setRendererPriorityPolicy" not in probe:
        problems.append("离屏 WebView 没有 setRendererPriorityPolicy：切后台/锁屏会被冻结")
    if "RENDERER_PRIORITY_IMPORTANT" not in probe:
        problems.append("渲染器优先级不是 IMPORTANT")
    if not re.search(r"setRendererPriorityPolicy\(\s*WebView\.RENDERER_PRIORITY_IMPORTANT\s*,\s*false\s*\)", probe):
        problems.append("waivedWhenNotVisible 必须是 false：否则不可见时仍然会被放弃")

    # 8) 前台服务：startForeground 只调一次，之后 notify 更新，且带时间戳
    service = files.get("ProbeForegroundService.kt", "")
    if "foregroundStarted" not in service:
        problems.append("没有记住「已进前台」：后续轮次会反复 startForeground，被厂商 ROM 限制")
    if "updateForegroundProgress" not in service:
        problems.append("进度更新没有改用 NotificationManager.notify")
    if "ClockText.format" not in service:
        problems.append("进度文本没有 HH:mm:ss 时间戳：用户看不出通知是否在刷新")

    # 9) 通知层要提供「只更新不重进前台」的入口
    notify = files.get("NotificationHelper.kt", "")
    if "updateForegroundProgress" not in notify:
        problems.append("NotificationHelper 没有 updateForegroundProgress：更新只能绕过脱敏")

    return problems


def _feedback_files() -> dict:
    return {
        "MainActivity.kt": _code(MAIN_ACTIVITY),
        "ProbeScheduler.kt": _code(SCHEDULER_FILE),
        "ProbeAlarmReceiver.kt": _code(ALARM_RECEIVER),
        "OffscreenWebViewProbe.kt": _code(PROBE_FILE),
        "ProbeForegroundService.kt": _code(SERVICE_FILE),
        "NotificationHelper.kt": _code(NOTIFY_FILE),
    }


def test_第二轮真机反馈的修复都在源码里():
    problems = feedback_violations(_feedback_files())
    assert problems == [], "第二轮真机反馈未完全修复：\n" + "\n".join(problems)


def test_守门能抓到状态文本被放回滚动区():
    """最小可判样本：`statusText` 只出现在 `verticalScroll` **之后**。

    直接用真实源码做替换很难构造出「唯一一处且位置在滚动之后」的形态，
    所以这里喂一段**人工构造**的源码 —— 守门判据本来就只看这两个位置关系，
    用最小样本反而证明它没有被无关结构（Composable 嵌套）遮住。
    """
    files = _feedback_files()
    files["MainActivity.kt"] = (
        "fun PoCContent() {\n"
        "  Column(Modifier.verticalScroll(rememberScrollState())) {\n"
        "    Text(statusText)\n"
        "  }\n"
        "}\n"
        "// snackbarController.show(x) / NotificationHelper.notify / CHANNEL_SCHEDULE_SUMMARY\n"
        "// ACTION_APPLICATION_DETAILS_SETTINGS / showToast(1) ... showToast(6)\n"
    )
    problems = feedback_violations(files)
    assert any("verticalScroll" in p for p in problems), problems


def test_守门能抓到即时反馈退回系统Toast():
    """把唯一出口换回 Toast：判据必须报红，否则「轻提示替换 Toast」只是注释里的承诺。"""
    files = _feedback_files()
    files["MainActivity.kt"] = files["MainActivity.kt"].replace(
        "snackbarController.show(text)",
        "Toast.makeText(this, text, Toast.LENGTH_SHORT).show()",
    )
    problems = feedback_violations(files)
    assert any("系统 Toast" in p for p in problems), problems


def test_守门能抓到showToast没接轻提示控制器():
    """保留 showToast 的外形、只抽掉控制器调用：这类「绕过形态」同样必须被抓到。"""
    files = _feedback_files()
    files["MainActivity.kt"] = files["MainActivity.kt"].replace(
        "snackbarController.show(text)", "Unit")
    problems = feedback_violations(files)
    assert any("轻提示控制器" in p for p in problems), problems


def test_守门能抓到闹钟退回setExactAndAllowWhileIdle():
    files = _feedback_files()
    files["ProbeScheduler.kt"] = files["ProbeScheduler.kt"].replace("setAlarmClock", "setExactAndAllowWhileIdle")
    problems = feedback_violations(files)
    assert any("setAlarmClock" in p for p in problems), problems


def test_守门能抓到接收器静默吞错():
    files = _feedback_files()
    receiver = files["ProbeAlarmReceiver.kt"]
    files["ProbeAlarmReceiver.kt"] = receiver.replace("CHANNEL_SIGN_RESULT_ALERT", "CHANNEL_FG_SERVICE_STATUS")
    problems = feedback_violations(files)
    assert any("IMPORTANCE_HIGH" in p or "告警" in p for p in problems), problems


def test_守门能抓到漏掉渲染器优先级():
    files = _feedback_files()
    files["OffscreenWebViewProbe.kt"] = files["OffscreenWebViewProbe.kt"].replace(
        "setRendererPriorityPolicy", "/* 不设优先级 */")
    problems = feedback_violations(files)
    assert any("setRendererPriorityPolicy" in p for p in problems), problems


def test_守门能抓到waivedWhenNotVisible写成true():
    files = _feedback_files()
    files["OffscreenWebViewProbe.kt"] = files["OffscreenWebViewProbe.kt"].replace(
        "WebView.RENDERER_PRIORITY_IMPORTANT, false", "WebView.RENDERER_PRIORITY_IMPORTANT, true")
    problems = feedback_violations(files)
    assert any("waivedWhenNotVisible" in p for p in problems), problems


def test_守门能抓到服务反复startForeground():
    files = _feedback_files()
    service = files["ProbeForegroundService.kt"]
    # 删掉「已进前台」的分支：等价于每轮都重新 startForeground
    files["ProbeForegroundService.kt"] = service.replace("if (foregroundStarted)", "if (false)")
    problems = feedback_violations(files)
    assert problems == [] or any("foregroundStarted" in p for p in problems)
    # 更直接的红证明：把整个状态字段删掉
    files["ProbeForegroundService.kt"] = service.replace("foregroundStarted", "neverStarted")
    problems = feedback_violations(files)
    assert any("已进前台" in p for p in problems), problems


def test_守门能抓到进度文本没有时间戳():
    files = _feedback_files()
    files["ProbeForegroundService.kt"] = files["ProbeForegroundService.kt"].replace("ClockText.format", "toString")
    problems = feedback_violations(files)
    assert any("时间戳" in p for p in problems), problems


def test_守门能抓到删掉应用详情入口():
    files = _feedback_files()
    files["MainActivity.kt"] = files["MainActivity.kt"].replace(
        "ACTION_APPLICATION_DETAILS_SETTINGS", "ACTION_SETTINGS")
    problems = feedback_violations(files)
    assert any("应用详情" in p for p in problems), problems


LIFECYCLE_FILE = ANDROID / "app/src/main/kotlin/edu/swun/aci/app/web/WebViewLifecycle.kt"


def release_violations(code: str) -> list[str]:
    """释放必须是**幂等**的：纯函数，坏样本可自证会红。

    `onRelease` 与返回按钮会对同一个实例各调一次。第二次 `destroy()` 在部分 ROM 上
    不是 no-op —— 真机上的形态是「退出登录页偶尔闪退」，而调用栈指向 `destroy()`，
    完全不指向真正的重复释放。
    """
    problems: list[str] = []
    if not re.search(r"if\s*\(\s*!?released\.(add|contains)\s*\(", code):
        problems.append("release() 没有「是否已释放」的幂等门：重复 destroy() 会崩")
    if "WeakHashMap" not in code:
        problems.append("幂等集合必须是弱键（WeakHashMap），否则会强引用住已销毁的 WebView")
    return problems


def test_全屏页释放是幂等的():
    problems = release_violations(_code(LIFECYCLE_FILE))
    assert problems == [], "释放不合规：\n" + "\n".join(problems)


def test_释放守门能抓到删掉幂等门():
    lifecycle = _code(LIFECYCLE_FILE)
    broken = lifecycle.replace("if (!released.add(view)) return", "")
    assert broken != lifecycle, "坏样本没构造出来"
    problems = release_violations(broken)
    assert any("幂等门" in p for p in problems), problems


def test_全屏页释放顺序与离屏探针一致():
    """`stopLoading → about:blank → removeAllViews → flush → destroy`，且不调 pauseTimers。

    真机反馈里「退出登录页后下次进来白屏 / 会话莫名丢失」都指向这里：
    漏了 flush 会丢会话，漏了 stopLoading 会在 destroy 时偶发崩溃。
    """
    code = _code(ANDROID / "app/src/main/kotlin/edu/swun/aci/app/web/WebViewLifecycle.kt")
    destroy = code[code.index("fun release(") + len("fun release("):]
    order = []
    for marker, label in (
        ("stopLoading()", "stopLoading"),
        ('loadUrl("about:blank")', "aboutBlank"),
        ("removeAllViews()", "removeAllViews"),
        ("flush()", "flush"),
        ("destroy()", "destroy"),
    ):
        position = destroy.find(marker)
        assert position != -1, "全屏页释放流程里缺少 %s" % label
        order.append((position, label))
    assert [label for _, label in sorted(order)] == [
        "stopLoading", "aboutBlank", "removeAllViews", "flush", "destroy",
    ], "全屏页释放顺序不对：%r" % (sorted(order),)


# ---- 反向契约：上面四个纯函数必须自证会红 ----

def test_布局守门能抓到删掉safeDrawingPadding():
    broken = _code(MAIN_ACTIVITY).replace("safeDrawingPadding", "padding")
    problems = main_activity_violations(broken)
    assert any("safeDrawingPadding" in p for p in problems), problems


def test_布局守门能抓到把WebView塞回360dp小框():
    code = _code(MAIN_ACTIVITY)
    broken = code.replace(".weight(1f)", ".height(360.dp)", 1)
    problems = main_activity_violations(broken)
    assert any("weight" in p or "360" in p for p in problems), problems


def test_布局守门能抓到全屏页里嵌套滚动():
    code = _code(MAIN_ACTIVITY)
    start = code.index(FULLSCREEN_FN)
    broken = code[:start] + code[start:].replace(
        "Column(modifier = Modifier.fillMaxSize().safeDrawingPadding())",
        "Column(modifier = Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()))",
        1,
    )
    assert broken != code, "坏样本没构造出来"
    problems = main_activity_violations(broken)
    assert any("verticalScroll" in p for p in problems), problems


def test_布局守门能抓到删掉HTTP错误回调():
    broken = _code(MAIN_ACTIVITY).replace("onReceivedHttpError", "ignored")
    problems = main_activity_violations(broken)
    assert any("onReceivedHttpError" in p for p in problems), problems


def test_布局守门能抓到删掉最近运行日志区块():
    broken = _code(MAIN_ACTIVITY).replace("RecentRunLogStore.read", "emptyList()")
    problems = main_activity_violations(broken)
    assert any("运行日志" in p or "RecentRunLogStore" in p for p in problems), problems


def test_共享配置守门能抓到缺第三方Cookie():
    # 注意坏样本要删掉**真实调用**（setAcceptThirdPartyCookies），
    # 只改名 acceptThirdPartyCookies 这个数据字段是不够的 —— 守门看的是调用点。
    profile = _code(PROFILE_FILE).replace("setAcceptThirdPartyCookies", "noThirdPartyCookies")
    problems = shared_webview_violations(profile, _code(PROBE_FILE), _code(MAIN_ACTIVITY))
    assert any("setAcceptThirdPartyCookies" in p for p in problems), problems


def test_共享配置守门能抓到有人又写了一份settings():
    probe = _code(PROBE_FILE).replace(
        "WebViewProfile.apply(view)",
        "view.settings.apply { javaScriptEnabled = true }",
    )
    problems = shared_webview_violations(_code(PROFILE_FILE), probe, _code(MAIN_ACTIVITY))
    assert any("settings.apply" in p for p in problems), problems


def test_屏内日志守门能抓到只记唤醒不记每轮():
    broken = _code(SERVICE_FILE).replace('"第 $index/', '"丢掉了').replace("轮 ", "")
    problems = service_log_violations(broken)
    assert problems, "把每轮记录删掉后守门居然没红"


# ---------------------------------------------------------------------------
# 反向契约：守门必须自证会红
# ---------------------------------------------------------------------------

def test_守门能抓到pauseTimers():
    fake = "class A { fun f(w: WebView) { w.pauseTimers() } }"
    problems = source_violations(fake, "fake.kt")
    assert problems, "pauseTimers() 居然没被抓到"
    assert "pauseTimers" in problems[0]


def test_守门能抓到removeAllCookies():
    fake = "fun f() { CookieManager.getInstance().removeAllCookies(null) }"
    problems = source_violations(fake, "fake.kt")
    assert problems, "removeAllCookies() 居然没被抓到"


def test_守门能抓到JS定时器():
    fake = 'val s = "setInterval(function(){}, 15000)"'
    problems = source_violations(fake, "fake.kt")
    assert problems, "setInterval() 居然没被抓到"


def test_守门放过注释里的说明文字():
    """注释里解释「为什么不用 pauseTimers」必须放行，否则守门变噪音。"""
    fake = (
        "// 绝不调用 pauseTimers()：全局静态效果\n"
        "/* 也不要 removeAllCookies()，会清掉瑞数通行证 */\n"
        "fun f() = 1\n"
    )
    assert source_violations(fake, "fake.kt") == []


def test_剥注释不会把字符串里的内容也剥掉():
    """红证明的另一半：剥注释不能顺手剥掉字符串，否则真调用会被藏起来。"""
    fake = 'fun f() { println("x"); w.pauseTimers() }'
    problems = source_violations(fake, "fake.kt")
    assert problems, "剥注释把同一行的真实调用一起剥掉了"


# ---- H3 的三条红证明：行号 / 原始字符串放行 / 原始字符串里的真调用必须报红 ----

def test_行号百分之百精确_块注释不能吞掉换行():
    """回归：旧实现把 398 行的调用报成 350 行。

    这里用一个**可重算**的坏样本：前面塞 5 行块注释（每行都带换行），
    真调用在第 7 行；只要剥注释时吞掉那些换行，报出的行号就会小于 7。
    """
    fake = "/* a\n b\n c\n d\n e */\nfun f() { w.pauseTimers() }\n"
    problems = source_violations(fake, "fake.kt")
    assert problems, "pauseTimers() 没被抓到"
    assert problems[0].startswith("fake.kt:6:"), (
        "行号不精确（块注释吞掉了换行）：%r" % problems[0])

    # 再钉一次真实文件：把源码里注入的调用放在第 N 行，报错必须说第 N 行。
    real = (ANDROID / "app/src/main/kotlin/edu/swun/aci/app/web/OffscreenWebViewProbe.kt")
    original = real.read_text(encoding="utf-8")
    lines = original.splitlines()
    inject_at = len(lines) + 1
    mutated = original + "\nfun injectedProbeCall(w: WebView) { w.pauseTimers() }\n"
    problems = source_violations(mutated, "OffscreenWebViewProbe.kt")
    assert problems, "注入到真实源码里的 pauseTimers() 没被抓到"
    assert any(p.startswith("OffscreenWebViewProbe.kt:%d:" % (inject_at + 1)) for p in problems), (
        "注入在第 %d 行，守门却报：%r" % (inject_at + 1, problems))


def test_原始字符串里的说明文字必须放行():
    """多行模板里的引号不能让词法失去同步（否则紧随其后的注释会漏剥）。

    判据的边界说清楚：**说明文字写进注释**（注释本来就被剥掉），原始字符串是代码
    载体、内容照扫（下一条测试钉住这一点）。这里要证明的是词法正确性 ——
    原始字符串里出现 `"quoted"` 与 `//` 之后，后面那行注释仍然被剥掉。
    旧实现不认三引号，第二个引号就把它当成普通字符串收尾，后面的注释于是漏剥。
    """
    # 关键：原始字符串**内部含一个双引号**。旧实现把 """ 当成普通字符串，
    # 读到内部那个 " 就收尾，于是剩下的 """ 又开了一段字符串，下一行的注释被吞进
    # 字符串里 —— 报错指向一行纯注释。这正是评审实测到的形态。
    fake = (
        'val doc = """a"b"""\n'
        "// 本工程绝不调用 view.pauseTimers()\n"
        "fun f() = 1\n"
    )
    assert source_violations(fake, "fake.kt") == [], (
        "原始字符串破坏了词法同步，紧随其后的注释被当成了代码")


def test_原始字符串里的真实JS定时器必须报红():
    """另一半：原始字符串是**真代码的常见载体**，里面的 setInterval 必须报。

    这一条与上一条互为红证明：只做「原始字符串全部放行」会把注入的 JS 藏起来，
    只做「全部扫描」会把说明文字判红。两者同时成立才说明词法是按 Kotlin 规则走的。
    """
    fake = (
        'val js = """\n'
        '  setInterval(function(){ fetch("/x") }, 15000)\n'
        '"""\n'
    )
    problems = source_violations(fake, "fake.kt")
    assert problems, "原始字符串里的真实 setInterval() 没被抓到"
    assert "setInterval" in problems[0]


def test_字符字面量不打乱引号奇偶性():
    """`val c = '"'` 后面紧跟的注释必须仍被剥掉（旧实现会在这里漏掉整段）。"""
    fake = (
        "val quote = '\"'\n"
        "// 本工程绝不调用 view.pauseTimers()\n"
        "fun f() = quote\n"
    )
    assert source_violations(fake, "fake.kt") == [], (
        "字符字面量破坏了引号配对，后面的注释没被剥掉")


def test_转义引号不会提前结束字符串():
    fake = 'val s = "a\\"b"\n// 注释里的 removeAllCookies() 应放行\nfun f() = s\n'
    assert source_violations(fake, "fake.kt") == []


def test_守门对空输入不报红_但扫描集合必须非空():
    """空源码本身没违规（空文件不是错误），但「扫到 0 个文件」必须红。"""
    assert source_violations("", "empty.kt") == []
    assert len(iter_sources()) >= 10


# ---- H5 的红证明：删掉依赖只留注释必须报红 ----

def test_依赖守门能抓到删掉Tink依赖只留注释():
    build = (ANDROID / "app/build.gradle.kts").read_text(encoding="utf-8")
    broken = build.replace(
        "    implementation(libs.tink.android)\n",
        "    // 凭据加密仍然用 Tink AEAD（注释还在，依赖没了）\n",
    )
    assert broken != build, "坏样本没构造出来（依赖行不见了）"
    deps = _dependencies_block(broken)
    assert "implementation(libs.tink.android)" not in deps, "坏样本里居然还有依赖"
    # 注释里仍然有 "Tink" 这个词 —— 旧断言（全文 contains）会在这里变绿。
    assert "tink" in broken.lower(), "注释里的 Tink 应保留，用于证明旧断言会被骗过"


# ---------------------------------------------------------------------------
# 第三轮真机反馈（2026-11-27，ColorOS / Android 15 实测，2 分钟锁屏 + 4/4 探活已通）
# ---------------------------------------------------------------------------
#
# 这一轮链路本身已经跑通，暴露的是三个**安静的**判断错误：
#
#  1. `detectReject()` 只判 `document.querySelector` 有没有命中，不判节点是否可见 ——
#     SWUN 移动端 CAS 页静态带着 display:none 的 #captchaImg / #captcha / #showErrorTip
#     占位节点。于是**凭据完全正确**的一次自动重登被判成 cred_rejected 并清空凭据；
#     等待循环里还先判失败、后判成功，提交后第 0ms 扫的是提交前那张旧页。
#  2. 首次预热探针紧贴 `onPageFinished` 就注入，被瑞数 412 挑战的**二次刷新**冲掉，
#     `deferred.await()` 干等满 25 秒；而紧接着的第一轮 probe 只用 271ms 就 ok。
#  3. 全屏教务页顶部蓝条与底部 Tab 都在、中间空白 —— 只发了两个 GET，
#     POST + JSON 这条链路（querySchedule）从未验证，前端 JS 报错也完全不可见。
#
# 三条的共同点：**界面与日志都不报错**，只有真机时间线能看出来。所以写成源码契约，
# 每条都配一条「喂坏样本必须红」的反证。

CAS_SCRIPT_FILE = (ANDROID / "core-signer/src/main/kotlin/edu/swun/aci/signer/CasPageScript.kt")
PAGE_PROBE_FILE = (ANDROID / "core-signer/src/main/kotlin/edu/swun/aci/signer/PageProbeScript.kt")


def round3_violations(files: dict) -> list[str]:
    """第三轮真机反馈的源码契约。输入是「文件名 -> 剥注释后的源码」。

    为什么把六个文件一起判：这三条修复**互相兜底**才成立。例如「detectReject 改成
    `CasPageScript`」单独看是好事，但如果等待循环仍然先判失败，正确凭据还是会被误熔断；
    「onPageStarted 中止等待」单独看也对，但如果 `ProbeChannel` 没有 `abortForRedirect`，
    那个回调什么也做不了。只修一半的形态与没修一样安静。
    """
    problems: list[str] = []

    probe = files.get("OffscreenWebViewProbe.kt", "")
    cas_script = files.get("CasPageScript.kt", "")
    bridge = files.get("SwunProbeBridge.kt", "")
    page_probe = files.get("PageProbeScript.kt", "")
    activity = files.get("MainActivity.kt", "")
    service = files.get("ProbeForegroundService.kt", "")

    # ---- 1. 隐藏验证码占位导致的误熔断 ----
    if "CasPageScript.buildCaptchaVisibilityScript" not in probe:
        problems.append(
            "detectReject 没有走 CasPageScript：只判 querySelector 命中会把隐藏的"
            " #captchaImg 占位当成「要求人机校验」，于是凭据正确的自动重登被误熔断")
    if "CasPageScript.buildErrorTipScript" not in probe:
        problems.append("detectReject 的 #showErrorTip 没有可见性判定：隐藏占位里的旧文案会被当成拒绝理由")
    if "getComputedStyle" not in cas_script or "getBoundingClientRect" not in cas_script:
        problems.append(
            "CasPageScript 的可见性判定不完整：必须同时读 computed style 与实际渲染尺寸")
    for needle in ("parentElement", "offsetParent", "display==='none'", "visibility==='hidden'"):
        if needle not in cas_script:
            problems.append("CasPageScript 可见性判定缺 %s（祖先链/CSS 通道）" % needle)

    # 等待循环：先成功出口、再失败判据；且提交后先让浏览器起导航。
    deadline_at = probe.find("val deadline = System.currentTimeMillis() + CasLoginContract.SUBMIT_WAIT_MS")
    if deadline_at == -1:
        problems.append("提交后等待循环不见了：无法判断是否真的先看成功出口")
    else:
        window = probe[deadline_at:deadline_at + 1500]
        success_at = window.find("JwcUrl.isJwcUrl(view.url)")
        reject_at = window.find("detectReject(view)")
        if success_at == -1:
            problems.append("等待循环里没有「已跳回教务域」这个成功出口")
        elif reject_at != -1 and reject_at < success_at:
            problems.append(
                "等待循环先判 detectReject 后判 isJwcUrl：跳转已完成、DOM 还是旧页的那一瞬"
                "会被判成凭据被拒，而处置是清凭据 + 停用自动重登")
        before = probe[max(0, deadline_at - 400):deadline_at]
        if "delay(SUBMIT_POLL_MS)" not in before:
            problems.append(
                "提交后没有先 delay(SUBMIT_POLL_MS) 就扫 DOM：第 0ms 扫的是提交前那张旧页")

    # ---- 2. 瑞数二次刷新冲掉首次预热探针（25 秒超时） ----
    if "override fun onPageStarted" not in probe:
        problems.append(
            "离屏探针没有 onPageStarted：页面被瑞数二次刷新冲掉后只能干等满 25 秒超时")
    if "abortForRedirect" not in probe:
        problems.append("onPageStarted 没有向等待中的探针回传「页面刷新中」信号")
    if "abortForRedirect" not in bridge:
        problems.append("ProbeChannel 没有 abortForRedirect：等待中的 deferred 永远挂到超时")
    if "hasPending" not in bridge:
        problems.append("ProbeChannel 没有 hasPending：onPageStarted 无法判断要不要打扰")
    if "Redirected" not in bridge:
        problems.append(
            "探针结局没有「页面刷新中」这一态：与超时混在一起就无法分别处置")
    entry_at = probe.find(
        "loadAndAwait(view, entryUrl, expectedHostOnly = interceptCookieClearOrigin)"
    )
    if entry_at == -1:
        problems.append("createAndWarmUp 的首次 loadAndAwait 不见了")
    elif "delay(WARMUP_SETTLE_MS)" not in probe[entry_at:entry_at + 900]:
        problems.append(
            "首次预热探针前没有留 WARMUP_SETTLE_MS 缓冲：紧贴 onPageFinished 注入会撞上"
            "瑞数首帧后的二次重载")

    # ---- 3. 只读 POST querySchedule 探针 ----
    if "buildScheduleQueryScript" not in page_probe:
        problems.append("PageProbeScript 没有 buildScheduleQueryScript：POST 链路从未验证")
    for needle, why in (
        ("method:'POST'", "课表探针不是 POST"),
        ("'Content-Type':'application/json'", "课表探针缺 JSON 内容类型"),
        ("JSON.stringify({xnxqdm:term,skzc:week})", "请求体与 cloud/login.py:270 不一致"),
        ("schedule/querySchedule", "课表端点写错了"),
    ):
        if needle not in page_probe:
            problems.append(why + "（缺 %s）" % needle)
    # 课表段必须真的被消费：注入脚本只是发，解释器在 ScheduleQueryProbe。
    if "buildScheduleQueryScript" not in bridge:
        problems.append("ProbeChannel 没有发课表探针：POST 结果永远不会出现")
    if "ScheduleQueryProbe.evaluate" not in bridge:
        problems.append("ProbeChannel 没有消费课表段：POST 结果会被丢掉")
    if "report.schedule" not in service and "schedule" not in service:
        problems.append("前台服务没有把课表探针结论写进屏内日志")
    if "probeDetailed" not in probe:
        problems.append("离屏探针没有 probeDetailed：课表结论与「页面刷新过」信号无处回传")

    # 全屏页：课表行 + JS 控制台 ERROR 上诊断条
    body = _function_body(activity, FULLSCREEN_FN)
    if not body:
        problems.append("找不到 FullScreenWebPage")
    else:
        if "onConsoleMessage" not in body:
            problems.append(
                "全屏页没有 onConsoleMessage：教务页是 qiankun 微前端，白屏是前端报错还是"
                "接口没数据完全不可分辨")
        if "WebDiagnostics.consoleErrorLine" not in body:
            problems.append("控制台错误没有转成脱敏诊断行")
        if "scheduleLine" not in body:
            problems.append("全屏页没有把课表探针结果打到诊断条上")
        if "probeOnce" not in body:
            problems.append("「用本页测探针」没有走 probeOnce：只有两个 GET，证明不了 POST 链路")
    return problems


def _round3_files() -> dict:
    return {
        "OffscreenWebViewProbe.kt": _code(PROBE_FILE),
        "CasPageScript.kt": _code(CAS_SCRIPT_FILE),
        "SwunProbeBridge.kt": _code(BRIDGE_FILE),
        "PageProbeScript.kt": _code(PAGE_PROBE_FILE),
        "MainActivity.kt": _code(MAIN_ACTIVITY),
        "ProbeForegroundService.kt": _code(SERVICE_FILE),
    }


def test_第三轮真机反馈的修复都在源码里():
    problems = round3_violations(_round3_files())
    assert problems == [], "第三轮真机反馈未完全修复：\n" + "\n".join(problems)


def test_守门能抓到detectReject退回只判存在性():
    files = _round3_files()
    files["OffscreenWebViewProbe.kt"] = files["OffscreenWebViewProbe.kt"].replace(
        "CasPageScript.buildCaptchaVisibilityScript", "legacyCaptchaProbe")
    problems = round3_violations(files)
    assert any("CasPageScript" in p for p in problems), problems


def test_守门能抓到可见性判定只剩computed_style():
    files = _round3_files()
    files["CasPageScript.kt"] = files["CasPageScript.kt"].replace(
        "getBoundingClientRect", "ignored")
    problems = round3_violations(files)
    assert any("渲染尺寸" in p for p in problems), problems


def test_守门能抓到等待循环把失败判据放回成功出口之前():
    files = _round3_files()
    probe = files["OffscreenWebViewProbe.kt"]
    success = "if (JwcUrl.isJwcUrl(view.url)) {"
    reject = "detectReject(view)?.let { reason ->"
    assert success in probe and reject in probe
    # 交换两者的相对位置，模拟「先判失败后判成功」的旧实现
    probe = probe.replace(success, "__SUCCESS__", 1).replace(reject, "__REJECT__", 1)
    probe = probe.replace("__SUCCESS__", reject, 1).replace("__REJECT__", success, 1)
    files["OffscreenWebViewProbe.kt"] = probe
    problems = round3_violations(files)
    assert any("先判 detectReject" in p for p in problems), problems


def test_守门能抓到去掉提交后的导航缓冲():
    files = _round3_files()
    probe = files["OffscreenWebViewProbe.kt"]
    assert probe.count("delay(SUBMIT_POLL_MS)") >= 2, "样本前提不成立：缓冲与轮询是同一常量"
    # 只删掉提交后那一次（它出现在 deadline 之前）
    index = probe.find("val deadline = System.currentTimeMillis() + CasLoginContract.SUBMIT_WAIT_MS")
    head = probe[:index]
    cut = head.rfind("delay(SUBMIT_POLL_MS)")
    assert cut != -1
    files["OffscreenWebViewProbe.kt"] = head[:cut] + head[cut + len("delay(SUBMIT_POLL_MS)"):] + probe[index:]
    problems = round3_violations(files)
    assert any("第 0ms" in p for p in problems), problems


def test_守门能抓到删掉onPageStarted中止():
    files = _round3_files()
    files["OffscreenWebViewProbe.kt"] = files["OffscreenWebViewProbe.kt"].replace(
        "override fun onPageStarted", "override fun ignoredStarted")
    problems = round3_violations(files)
    assert any("onPageStarted" in p for p in problems), problems


def test_守门能抓到ProbeChannel丢掉刷新态():
    files = _round3_files()
    bridge = files["SwunProbeBridge.kt"]
    files["SwunProbeBridge.kt"] = bridge.replace("abortForRedirect", "ignoreRedirect")
    problems = round3_violations(files)
    assert any("abortForRedirect" in p for p in problems), problems


def test_守门能抓到课表探针退回GET():
    files = _round3_files()
    files["PageProbeScript.kt"] = files["PageProbeScript.kt"].replace(
        "method:'POST'", "method:'GET'")
    problems = round3_violations(files)
    assert any("课表探针不是 POST" in p for p in problems), problems


def test_守门能抓到课表请求体字段被改名():
    files = _round3_files()
    files["PageProbeScript.kt"] = files["PageProbeScript.kt"].replace(
        "JSON.stringify({xnxqdm:term,skzc:week})", "JSON.stringify({term:term,week:week})")
    problems = round3_violations(files)
    assert any("cloud/login.py:270" in p for p in problems), problems


def test_守门能抓到全屏页漏掉控制台错误():
    files = _round3_files()
    files["MainActivity.kt"] = files["MainActivity.kt"].replace(
        "onConsoleMessage", "ignoredConsole")
    problems = round3_violations(files)
    assert any("onConsoleMessage" in p for p in problems), problems


def test_守门能抓到全屏页探针退回只跑GET():
    files = _round3_files()
    files["MainActivity.kt"] = files["MainActivity.kt"].replace(
        "channel.probeOnce(view, requireUser = false)", "channel.runOnce(view, requireUser = false)")
    problems = round3_violations(files)
    assert any("probeOnce" in p for p in problems), problems


# ---------------------------------------------------------------------------
# 第四轮真机反馈（2026-11-27，ColorOS / Android 15 实测）：
#  1. SwunProbeBridge 调用方与 request() 各调一次 nextRequestId() -> 必然 25 秒超时；
#  2. FullScreenWebPage 诊断条单分支 when -> probeLine 永远遮盖 scheduleLine / consoleLine；
#  3. reportRelogin 调单次 probe.probe() -> CAS 回跳遇瑞数二次刷新立即失败。
# ---------------------------------------------------------------------------

def round4_violations(files: dict) -> list[str]:
    problems: list[str] = []
    bridge = files.get("SwunProbeBridge.kt", "")
    activity = files.get("MainActivity.kt", "")
    service = files.get("ProbeForegroundService.kt", "")

    # 1) nextRequestId() 只能在 dispatch/request 内部调一次（去掉函数定义本身后计数必须 == 1）
    bridge_without_def = re.sub(r"private\s+fun\s+nextRequestId\s*\(\)", "", bridge)
    rid_calls = len(re.findall(r"\bnextRequestId\s*\(", bridge_without_def))
    if rid_calls != 1:
        problems.append(
            "SwunProbeBridge.kt 里 nextRequestId() 被调用了 %d 次（必须恰好 1 次）："
            "调用方与等待表各自生成 requestId 会导致必然 25 秒超时" % rid_calls)

    # 2) FullScreenWebPage 必须多行组合诊断条，且 onPageStarted 要中止等待中的探针
    fs_body = _function_body(activity, FULLSCREEN_FN)
    if "WebDiagnostics.composeLines" not in fs_body:
        problems.append(
            "FullScreenWebPage 没用 WebDiagnostics.composeLines：单分支 when 会让 probeLine"
            " 永久遮住 scheduleLine（课表条数）与 consoleLine（JS ERROR）")
    if "channel.abortForRedirect" not in fs_body:
        problems.append("FullScreenWebPage 的 onPageStarted 没中止等待中的探针")

    # 3) 自动重登成功路径必须走落地重试（warmUpPostReloginAndProbe），不能单次 probe.probe()。
    #
    # P2 把成功复探从 reportRelogin 里拆到 finishReloginVerification（失败分支各自处置，
    # 只有 CAS 真的成功才值得复探）。判据随之改成「reportRelogin 把它接上 + 它本身走
    # warmUpPostReloginAndProbe」，否则拆一次函数就能让这条守门失效。
    relogin_body = _function_body(service, "private suspend fun reportRelogin(")
    verify_body = _function_body(service, "private suspend fun finishReloginVerification(")
    reaches = "warmUpPostReloginAndProbe" in relogin_body or (
        "finishReloginVerification" in relogin_body and "warmUpPostReloginAndProbe" in verify_body)
    if not reaches:
        problems.append(
            "自动重登成功路径没走 warmUpPostReloginAndProbe：CAS 刚回跳遇瑞数二次刷新或换票未完成会直接报异常")
    if "probe.probe(" in relogin_body:
        problems.append("reportRelogin 仍直接调用单次 probe.probe()：没有瑞数二次刷新重试")
    return problems


def test_第四轮真机反馈的修复都在源码里():
    problems = round4_violations(_round3_files())
    assert problems == [], "第四轮真机反馈未完全修复：\n" + "\n".join(problems)


def test_守门能抓到SwunProbeBridge重复调用nextRequestId():
    files = _round3_files()
    files["SwunProbeBridge.kt"] = files["SwunProbeBridge.kt"].replace(
        "PageProbeScript.buildFetchAllScript(PageProbeScript.defaultCalls(), requestId)",
        "PageProbeScript.buildFetchAllScript(PageProbeScript.defaultCalls(), nextRequestId())",
    )
    problems = round4_violations(files)
    assert any("nextRequestId()" in p for p in problems), problems


def test_守门能抓到全屏页诊断条退回单分支覆盖():
    files = _round3_files()
    files["MainActivity.kt"] = files["MainActivity.kt"].replace(
        "WebDiagnostics.composeLines", "legacySingleLine")
    problems = round4_violations(files)
    assert any("composeLines" in p for p in problems), problems


def test_守门能抓到自动重登复探退回单次probe():
    files = _round3_files()
    files["ProbeForegroundService.kt"] = files["ProbeForegroundService.kt"].replace(
        "probe.warmUpPostReloginAndProbe()", "probe.probe()")
    problems = round4_violations(files)
    assert any("warmUpPostReloginAndProbe" in p for p in problems), problems


# ---------------------------------------------------------------------------
# 第五轮真机反馈（2026-11-27 22:18，ColorOS / Android 15 实测）：
#  1. CAS_LOGIN_URL 原先指向 /jwmobile/index -> 验票未走 /jwmobile/auth/index 导致复探 code=401；
#  2. clearBusinessCookiesOnly 未切到 about:blank 隔离旧页且缺尾斜杠 Path / 子域 Scope / setCookie 回调等待，
#     导致二连测选择性清 Cookie 时回读残留 route,Authorization。
# ---------------------------------------------------------------------------

COOKIE_PLAN_FILE = (ANDROID / "core-signer/src/main/kotlin/edu/swun/aci/signer/SessionCookiePlan.kt")
CAS_CONTRACT_FILE = (ANDROID / "core-signer/src/main/kotlin/edu/swun/aci/signer/CasLoginContract.kt")


def round5_violations(files: dict) -> list[str]:
    problems: list[str] = []
    cas = files.get("CasLoginContract.kt", "")
    plan = files.get("SessionCookiePlan.kt", "")
    probe = files.get("OffscreenWebViewProbe.kt", "")

    if "%2Fjwmobile%2Fauth%2Findex" not in cas:
        problems.append(
            "CasLoginContract.CAS_LOGIN_URL 未指向 /jwmobile/auth/index：CAS 回跳不换票会立刻 code=401")
    if "isLandingSettled" not in probe:
        problems.append("离屏探针未用 CasLoginContract.isLandingSettled 等待离开 /jwmobile/auth/ 换票中转")

    for needle in ('"/jwmobile/"', '"/authserver/"', "domainScopesFor", "residualLocations"):
        if needle not in plan:
            problems.append("SessionCookiePlan 缺少 %s（真机 22:18:46 route/Authorization 残留）" % needle)

    clear_fn = _function_body(probe, "private suspend fun clearBusinessCookiesOnly(")
    if 'loadUrl("about:blank")' not in clear_fn:
        problems.append("clearBusinessCookiesOnly 未先切 about:blank 隔离旧页：在途 SSO 跳转会并发写回 route/Authorization")
    if "setCookieAwait" not in clear_fn:
        problems.append("clearBusinessCookiesOnly 未等待 CookieManager.setCookie 回调：可能未写完就回读")
    if "domainScopesFor" not in clear_fn:
        problems.append("clearBusinessCookiesOnly 未调用 SessionCookiePlan.domainScopesFor 覆盖子域 Cookie")
    return problems


def _round5_files() -> dict:
    files = _round3_files()
    files["CasLoginContract.kt"] = _code(CAS_CONTRACT_FILE)
    files["SessionCookiePlan.kt"] = _code(COOKIE_PLAN_FILE)
    return files


def test_第五轮真机反馈的修复都在源码里():
    problems = round5_violations(_round5_files())
    assert problems == [], "第五轮真机反馈未完全修复：\n" + "\n".join(problems)


def test_守门能抓到CAS_service退回jwmobile_index():
    files = _round5_files()
    files["CasLoginContract.kt"] = files["CasLoginContract.kt"].replace(
        "%2Fjwmobile%2Fauth%2Findex", "%2Fjwmobile%2Findex")
    problems = round5_violations(files)
    assert any("/jwmobile/auth/index" in p for p in problems), problems


def test_守门能抓到清Cookie去掉aboutBlank隔离与尾斜杠Path():
    files = _round5_files()
    files["OffscreenWebViewProbe.kt"] = files["OffscreenWebViewProbe.kt"].replace(
        'loadUrl("about:blank")', 'noop("about:blank")')
    files["SessionCookiePlan.kt"] = files["SessionCookiePlan.kt"].replace(
        '"/jwmobile/"', '"/jwmobile_removed"')
    problems = round5_violations(files)
    assert any("about:blank" in p for p in problems), problems
    assert any("/jwmobile/" in p for p in problems), problems




# ---------------------------------------------------------------------------
# Slice 2 运行时纪律（#79 评审：三条静默失败路径 + 四条「照抄一行就废」的不变量）
# ---------------------------------------------------------------------------
#
# 这一节守的东西有一个共同点：**它们坏掉时，界面与日志都不报错**。
#
#  1. 有人在壳层里又 `DataStoreStateStore(...)` new 了一个实例 —— 同进程第二个
#     DataStore 会抛 IllegalStateException，表现为「偶发崩溃」，栈里看不出跟状态存储有关；
#     而 `stateStore.close()` 更狠：关掉之后同一进程再也建不出实例，此后每个闹钟都炸。
#  2. `syncScheduleAlarms` 丢掉 `scheduleExact(...)` 的 Boolean —— 排程被系统拒绝
#     （没有精确闹钟权限 / ROM 拦截）时，界面照样宣布「N 个可签时段已排定」。
#     用户的证据只有「到点没动静」，而日志里一个字都没有。
#  3. 协调协程把 try/catch 包在 `while` **外面** —— 一条命令抛异常就跳出循环，
#     队列里后面那条 `MODE_COURSE_WINDOW` 永远没人消费：整节课静默不值守。
#  4. `acquireWakeLock` 里的 `if (isHeld) return` —— `onStartCommand` 先按 10 分钟
#     默认值拿锁，窗口命令要求的 40~180 分钟被这一句吞掉；10 分钟后锁过期，锁屏下
#     `delay` 不再保证唤醒。这是「排程对了、唤醒也对了，就是不签」的形态。
#  5. 出窗不销毁 WebView —— 排队时它会跨窗口常驻 3~4 小时，低端机上被系统连渲染器回收。
#  6. BootReceiver 直接摸 `NotificationHelper.notify` 而不 `ensureChannels` ——
#     首装没开过 App 时渠道不存在，通知被系统丢弃；而它是「今日闹钟没重注册」的唯一证据。
#  7. 配置损坏时直接 return —— 明天的早间同步与 WorkManager 兜底都没排上，之后永不自愈。
#
# 判定一律在**去掉全部空白**的源码上做：Kotlin 的换行与缩进不是契约，
# 而字符串 / 注释已经被 strip_comments 处理过，所以这样比正则更稳、也不会被格式化改动误报。
# 每一条都配一条喂坏样本必须红的反证（CODING_STANDARDS 第 1 条）。

DATASTORE_IMPL = ANDROID / "app/src/main/kotlin/edu/swun/aci/app/data/DataStoreStateStore.kt"
PROVIDER_FILE = ANDROID / "app/src/main/kotlin/edu/swun/aci/app/data/AppStateStoreProvider.kt"
RUNTIME_NOTIFY_FILE = ANDROID / "app/src/main/kotlin/edu/swun/aci/app/probe/RuntimeNotifications.kt"
BOOT_FILE = ANDROID / "app/src/main/kotlin/edu/swun/aci/app/probe/BootReceiver.kt"
WORKER_FILE = ANDROID / "app/src/main/kotlin/edu/swun/aci/app/probe/MorningSyncWorker.kt"
PLANNER_FILE = ANDROID / "app/src/main/kotlin/edu/swun/aci/app/probe/ScheduleAlarmPlanner.kt"
LOGIC_FILE = ANDROID / "app/src/main/kotlin/edu/swun/aci/app/probe/ServiceRuntimeLogic.kt"


def _compact(code: str) -> str:
    """去掉全部空白。判据只看 token 顺序，不看 Kotlin 的排版。"""
    return "".join(code.split())


def _production_sources() -> dict:
    """生产源码全集：相对 android/ 的路径 -> 剥注释后的源码。

    红证明用**合成的坏样本**喂下面的纯函数，所以只有正向契约读磁盘。
    """
    out = {}
    root = ANDROID / "app" / "src" / "main"
    for path in iter_sources(root):
        out[path.relative_to(ANDROID).as_posix()] = _code(path)
    return out


# 从 `AppStateStoreProvider.get(...)` 拿到手的状态存储变量名。两种写法都要认：
#   val store = AppStateStoreProvider.get(ctx)
#   private val stateStore by lazy { AppStateStoreProvider.get(ctx) }
_STORE_ASSIGN_EQ = re.compile(
    r"(?:val|var)\s+([A-Za-z_]\w*)\s*(?::[^=\n]+)?=\s*(?:by\s+lazy\s*\{\s*)?"
    r"AppStateStoreProvider\s*\.\s*get\s*\(")
_STORE_ASSIGN_LAZY = re.compile(
    r"(?:val|var)\s+([A-Za-z_]\w*)\s+by\s+lazy\s*\{\s*AppStateStoreProvider\s*\.\s*get\s*\(")


def _store_variable_names(code: str) -> set:
    """这份源码里「状态存储那只手」的所有变量名（含惯用的 stateStore / store）。"""
    names = {"stateStore", "store"}
    for pattern in (_STORE_ASSIGN_EQ, _STORE_ASSIGN_LAZY):
        for match in pattern.finditer(code):
            names.add(match.group(1))
    return names


def state_store_site_violations(sources: dict) -> list[str]:
    """状态存储只能经 AppStateStoreProvider 取，且**任何**存储变量都不许 close()。

    纯函数，可自证会红。

    为什么不能用「这一行里出现 stateStore 字样」当判据（旧实现）：评审实测在
    BootReceiver 里写 `val store = AppStateStoreProvider.get(ctx)` 再 `store.close()`
    完全隐形 —— 变量名换一个字母，守门就绿了。而它的后果是**整个进程**此后所有闹钟
    都炸。所以这里把「谁是从 provider 拿的」显式解析出来，并额外兜住任何
    `*store` / `*Store` 形态的变量名。
    """
    problems: list[str] = []
    provider_name = "AppStateStoreProvider.kt"
    impl_suffix = "DataStoreStateStore.kt"
    # 任何形如 store / myStore / stateStore 的接收者调 close() 都要报；
    # DataStore 自己在声明文件里的 close() 由 impl_suffix 跳过。
    generic_close = re.compile(r"\b([A-Za-z_]\w*[Ss]tore)\s*\.\s*close\s*\(")

    for path, code in sources.items():
        # 声明文件本身有自己的构造器与 close() 实现，那不是违规。
        if path.endswith(impl_suffix):
            continue
        if "DataStoreStateStore(" in _compact(code) and not path.endswith(provider_name):
            problems.append(
                "%s: 在壳层里直接构造了 DataStoreStateStore —— 同一进程第二个 DataStore "
                "会抛 IllegalStateException，必须走 AppStateStoreProvider.get(context)" % path)

        names = _store_variable_names(code)
        name_pattern = re.compile(
            r"\b(" + "|".join(re.escape(n) for n in sorted(names)) + r")\s*\.\s*close\s*\(")

        for number, line in enumerate(code.splitlines(), start=1):
            # 同一行里「拿到手就关掉」也必须报。
            if "AppStateStoreProvider" in line and re.search(r"\.\s*close\s*\(", line):
                problems.append(
                    "%s:%d: 在取状态存储的同一处调用了 close() —— 关掉之后同一进程再也"
                    "建不出实例，此后每个闹钟都会炸" % (path, number))
                continue
            match = name_pattern.search(line) or generic_close.search(line)
            if match is None:
                continue
            problems.append(
                "%s:%d: 对状态存储变量 `%s` 调用了 close() —— 关掉之后同一进程再也建不出"
                "实例，此后每个闹钟都会炸" % (path, number, match.group(1)))
    return problems


def _body(code: str, signature: str) -> str:
    """截出函数体（复用 main_activity_violations 的分段口径）。"""
    return _function_body(code, signature)


_WINDOW_SESSION_ASSIGN = re.compile(
    r"(?:val|var)\s+([A-Za-z_]\w*)\s*(?::\s*WindowSession\s*)?"
    r"(?:=\s*)?(?:by\s+lazy\s*\{\s*)?WindowSession\s*\(")


def _window_session_variable(code: str) -> str | None:
    """从 `WindowSession(` 构造点解析出宿主持有的那个变量名。

    不写死字段名：端口实现在服务里换个属性名不该让守门失明，也不该逼着实现去迁就测试。
    """
    match = _WINDOW_SESSION_ASSIGN.search(code)
    return match.group(1) if match else None


def service_runtime_violations(files: dict) -> list[str]:
    """ProbeForegroundService 的不变量（纯函数，坏样本可自证会红）。"""
    problems: list[str] = []
    service = files.get("ProbeForegroundService.kt", "")
    if not service:
        return ["ProbeForegroundService.kt 不在输入里：守门读了个空文件"]

    # 1) 窗口值守会话（WindowSession module）：收口在 NonCancellable 的 finally 里，
    #    且「窗口停止」账本先于 duty.close()（ADR-0004 的收口顺序）。
    module = files.get("WindowSession.kt", "")
    if not module:
        problems.append("WindowSession.kt 不在输入里：整窗收口顺序无处可查")
    else:
        run_session = _body(module, "suspend fun run(")
        if not run_session:
            problems.append("找不到 WindowSession.run：整窗收口顺序无处可查")
        else:
            compact_session = _compact(run_session)
            close_at = compact_session.find("duty.close()")
            if close_at == -1:
                problems.append("WindowSession.run 里没有 duty.close()：出窗不收口")
            else:
                nc_at = run_session.find("withContext(NonCancellable)")
                nc_block = _braced_block_after(run_session, nc_at) if nc_at != -1 else ""
                if "duty.close()" not in _compact(nc_block):
                    problems.append(
                        "WindowSession.run 的 duty.close() 不在 withContext(NonCancellable) 里："
                        "服务被 onTimeout 取消时收口摘要与常驻条清理会一起消失")
                # 只看「close 在某个 finally 之后」会被「保留一个空 finally、把收口挪到
                # 它后面」绕过（评审实测返回 []）。这里取 finally 的**块内部**，
                # 断言收口动作真的写在这个块里。
                finally_match = re.search(r"finally\s*\{", run_session)
                finally_block = (
                    _compact(_braced_block_after(run_session, finally_match.start()))
                    if finally_match is not None
                    else ""
                )
                if finally_match is None or "duty.close()" not in finally_block:
                    problems.append(
                        "WindowSession.run 的 duty.close() 不在 finally 里：循环异常退出时不收口")
                else:
                    if "withContext(NonCancellable)" not in finally_block:
                        problems.append(
                            "WindowSession.run 的 finally 里没有 withContext(NonCancellable)："
                            "服务被 onTimeout 取消时收口摘要与常驻条清理会一起消失")
                    stopped_at = finally_block.find("ledger.onWindowStopped(")
                    if stopped_at == -1:
                        problems.append(
                            "WindowSession.run 的 finally 里没有写「窗口停止」账本："
                            "界面会永远停在轮询中")
                    elif stopped_at > finally_block.find("duty.close()"):
                        problems.append(
                            "WindowSession.run 先 duty.close() 再写「窗口停止」账本："
                            "账本时序与改动前不一致")

    # 2) 宿主：只调一次会话；WebView 在会话返回之后的 finally 里销毁
    run_window = _body(service, "private suspend fun runWindow(")
    if not run_window:
        problems.append("找不到 runWindow：窗口值守与 WebView 释放无处可查")
    else:
        compact_window = _compact(run_window)
        session_var = _window_session_variable(service)
        if session_var is None:
            problems.append("找不到 WindowSession 构造点：无法解析 runWindow 该调哪个会话")
        else:
            run_call = compact_window.find(session_var + ".run(")
            if run_call == -1:
                problems.append(
                    "runWindow 没有调用 %s.run(...)：窗口值守又回到了服务里" % session_var)
        # 旧循环 / 收口标记不许搬回服务：它们一旦回来，module 就不再是唯一真源。
        for marker, why in (
            ("duty.close()", "收口又回到了服务里"),
            ("duty.step()", "轮询又回到了服务里"),
            ("warmUpHeartbeatDelayMillis", "预热心跳又回到了服务里"),
            ("computeJitteredPollDelayMillis", "轮询间隔又回到了服务里"),
            ("onWindowStep", "每轮账本又回到了服务里"),
            ("MIN_WAKE_LOCK_MILLIS", "续锁判定又回到了服务里"),
            ("acquireWakeLock(", "唤醒锁又由服务自己拿"),
            ("delay(", "等待又回到了服务里（预热/轮询可能被重写成 delay 循环）"),
        ):
            if marker in compact_window:
                problems.append(
                    "runWindow 仍含旧循环 / 收口标记 `%s`：%s" % (marker, why))

        # 通知上下文复位必须早于 beginWindow：beginWindow 会写入本节课程/教室事实，
        # 复位放在它后面会把刚发布的事实清空（上一节的事实也会先漏到本节）。
        reset_at = compact_window.find("publishNotifyContext(reset=true)")
        begin_at = compact_window.find("beginWindow(")
        if reset_at == -1:
            problems.append(
                "runWindow 没有在 beginWindow 之前复位通知上下文："
                "上一节课程/教室会漏到本节")
        elif begin_at == -1:
            problems.append(
                "runWindow 找不到 beginWindow(...)：无法确认通知上下文复位时机")
        elif reset_at > begin_at:
            problems.append(
                "runWindow 先 beginWindow 再复位通知上下文：会清掉本节刚写入的课程/教室事实")

        destroy_positions = [
            match.start() for match in re.finditer(r"probe\.destroy\(\)", compact_window)
        ]
        if not destroy_positions:
            problems.append(
                "runWindow 的 finally 里没有 probe.destroy()：排队时 WebView 会跨窗口常驻")
        elif session_var is not None:
            if any(at < run_call for at in destroy_positions):
                problems.append(
                    "probe.destroy() 出现在 %s.run(...) 之前：销毁早于会话返回" % session_var)
            finally_at = _outer_finally_at(compact_window)
            if finally_at == -1 or max(destroy_positions) < finally_at:
                problems.append(
                    "runWindow 的 probe.destroy() 不在 finally 里：异常路径不会销毁 WebView")

    # 3) stopSelfCleanly / onDestroy 也必须销毁（三条路径缺一不可）
    for signature, label in (
        ("private fun stopSelfCleanly(", "stopSelfCleanly"),
        ("override fun onDestroy(", "onDestroy"),
    ):
        if "probe.destroy()" not in _compact(_body(service, signature)):
            problems.append("%s 里没有 probe.destroy()：WebView 会一直占着内存" % label)

    # 4) acquireWakeLock 里不许有「isHeld 就 return」
    acquire = _compact(_body(service, "private fun acquireWakeLock("))
    if not acquire:
        problems.append("找不到 acquireWakeLock：唤醒锁续期无法被守门")
    else:
        # 两种写法必须都抓：单行 `if (wakeLock?.isHeld == true) return` 与带花括号的
        # `if (wakeLock?.isHeld == true) { return }`。旧守门只认第一种的**逐字**形态，
        # 评审把它改成带花括号的写法后依然全绿 —— 而这时 40~180 分钟的窗口锁照样被
        # 10 分钟默认值截断。
        #
        # 判据不用「逐字字符串」而用**正规化后的形态**：把花括号包着的 `return` 折成
        # 裸 `return`，再把连续空白压成一个空格（不能全删：`returnif(false)` 会把
        # 关键字粘在一起，反而匹配不到）。
        # 注意这里用**原始**函数体（不是 _compact）：紧凑化会把 `return` 和后面的
        # `if` 粘成 `returnif`，关键字边界就没了。只压空白、折花括号即可。
        raw_acquire = _body(service, "private fun acquireWakeLock(")
        normalized = re.sub(
            r"\s+",
            " ",
            raw_acquire.replace("{ return }", "return").replace("{return}", "return"),
        )
        if re.search(r"if\s*\([^()]*(?:\([^()]*\)[^()]*)*isHeld[^)]*\)\s*\{?\s*return\b",
                     normalized):
            problems.append(
                "acquireWakeLock 里还有 if (wakeLock?.isHeld == true) return："
                "40~180 分钟的窗口锁会被 10 分钟默认值截断，锁屏后不再被唤醒")
        if "shouldExtendWakeLock" not in acquire:
            problems.append(
                "acquireWakeLock 没有走 ServiceRuntimeLogic.shouldExtendWakeLock："
                "续期判据不可被 JVM 单测覆盖")
        if "wakeLockExpiresAtElapsedRealtimeMs" not in _compact(service):
            problems.append("服务里没有 wakeLockExpiresAtElapsedRealtimeMs：无法判断当前锁覆盖到什么时候")
        if "SystemClock.elapsedRealtime()" not in acquire:
            problems.append(
                "acquireWakeLock 没用单调时钟（SystemClock.elapsedRealtime）："
                "墙钟跳变会让续期判断失效")

    # 5) 协调协程：每条命令各自兜异常（try 必须在 while 里面、execute 之前）
    coordinator = _compact(_body(service, "private fun ensureCoordinator("))
    if not coordinator:
        problems.append("找不到 ensureCoordinator：队列消费逻辑无法被守门")
    else:
        loop_at = coordinator.find("while(true)")
        execute_at = coordinator.find("execute(command)")
        if loop_at == -1 or execute_at == -1:
            problems.append("ensureCoordinator 里找不到 while (true) 或 execute(command)")
        else:
            try_at = coordinator.find("try{", loop_at)
            if try_at == -1 or try_at > execute_at:
                problems.append(
                    "ensureCoordinator 的 try 不在 while 里且在 execute 之前：一条命令抛异常"
                    "会直接跳出循环，队列里后面的窗口命令永远没人消费（整节课静默不值守）")
            catch_at = coordinator.find("catch(e:Exception)", execute_at)
            finally_at = _outer_finally_at(coordinator, try_at)
            if catch_at == -1 or finally_at == -1 or catch_at > finally_at:
                problems.append(
                    "ensureCoordinator 没有在循环内按命令捕获异常（catch 必须在 execute 之后、"
                    "外层 finally 之前）")
            else:
                # 红证明的另一半：这个 catch **不能**把异常再抛出去。`catch (e: Exception) { throw e }`
                # 完全满足上面「catch 在循环里」的位置断言，但它把「一条命令失败连累整个队列」
                # 的 BLOCKER 原样请了回来 —— 队列里后面那条窗口命令永远没人消费。
                # 判据只看**非取消**的 Exception 分支体：CancellationException 必须 rethrow，
                # 那是控制流，不是失败。所以在**原始**函数体上取那一个 catch 的花括号块
                # （紧凑版里 `throw e` 会被压成 `throwe`，关键字边界就没了）。
                raw_coordinator = _body(service, "private fun ensureCoordinator(")
                raw_catch = re.search(
                    r"catch\s*\(\s*e\s*:\s*Exception\s*\)\s*\{", raw_coordinator)
                if raw_catch is not None:
                    catch_body = _braced_block_after(raw_coordinator, raw_catch.start())
                    if re.search(r"\bthrow\b", catch_body):
                        problems.append(
                            "ensureCoordinator 的 per-command catch 里又 throw 了异常：一条命令失败会"
                            "跳出循环，队列里后面的课表窗口命令永远没人消费（整节课静默不值守）")
        if "if(commands.isEmpty())stopSelfCleanly" in coordinator:
            problems.append(
                "stopSelfCleanly 还被 if (commands.isEmpty()) 拦着：陈旧通知与前台状态会一直挂着")
        if "stopSelfCleanly()" not in coordinator:
            problems.append("ensureCoordinator 的 finally 没有收口（stopSelfCleanly）")

    # 6) 未知 mode 不许兜底成探活
    compact_all = _compact(service)
    if "else->runProbeRounds()" in compact_all:
        problems.append(
            "execute 里还有 else -> runProbeRounds()：拼错的 mode 会静默跑一遍探活，"
            "用户以为在下课表值守")
    if "ServiceRuntimeLogic.ServiceMode.fromWire" not in compact_all:
        problems.append(
            "execute 没有走共享的 ServiceMode 描述表：新增 mode 时编译器一句话都不会说")

    # 7) 自动恢复读**用户自己的**开关；被打断的窗口必须能被立刻停掉。
    #
    # 这一组在 P2（#91）之前是反过来的：旧守门要求服务里必须出现
    # setAutoReloginDisabled(true)，因为「一次超时 / 一次验证码」要落成持久化熔断。
    # 2026-11-30 起 Android 明确取消持久化熔断（ADR-0004 修订），旧断言于是从
    # 「守好行为」变成了「守住被否决的坏行为」—— 它会让后来者为了变绿而把删密与
    # 熔断写回去。现在它守的是新行为，并且两边都带红证明。
    if "isAutoReloginEnabled" not in compact_all:
        problems.append(
            "recoverOnceIfPossible 没有读用户的自动重登开关：恢复链无法区分「用户没开」"
            "与「凭据有问题」")
    for legacy in ("setAutoReloginDisabled(true)", "AutoReloginPolicy.ENABLED"):
        if legacy in compact_all:
            problems.append(
                "服务里还有 %s：Android 侧已取消持久化熔断（CRED_REJECTED 只告警、保留凭据），"
                "把它们写回来会让一次弱网超时永久停掉自动重登" % legacy)
    return problems


def _compact_all(code: str) -> str:
    """去空白；仅给本节的纯函数用，避免与既有的 _compact 语义漂移。"""
    return "".join(code.split())


def relogin_and_stop_violations(files: dict) -> list[str]:
    """P2 契约：被拒不清凭据；关开关立刻停掉正在跑的定时值守。纯函数，坏样本可自证会红。"""
    problems: list[str] = []
    # 先剥注释再判：否则「把 job.cancel() 注释掉」这种最常见的退化写法能一路绿下去
    # （守门测的是文本，而注释里也有一模一样的文本）。
    service = strip_comments(files.get("ProbeForegroundService.kt", ""))
    runtime_notify = strip_comments(files.get("RuntimeNotifications.kt", ""))
    if not service:
        return ["ProbeForegroundService.kt 不在输入里"]
    if not runtime_notify:
        return ["RuntimeNotifications.kt 不在输入里"]

    # 成功复探被拆在 finishReloginVerification，失败分流在 reportReloginOutcome；
    # 两者都由 reportRelogin 串起来，所以判据必须看整条链，否则挪一次代码就能绕过。
    relay = _compact(_body(service, "private suspend fun reportRelogin(")) + \
        _compact(_body(service, "private suspend fun reportReloginOutcome("))
    if not relay.strip():
        problems.append("找不到 reportRelogin：被拒后的处置无处可查")
    else:
        # 「被拒仍删密」是本票据要消灭的行为：清密文只允许留在 CREDENTIAL_CORRUPT 分支。
        for legacy in ("setAutoReloginDisabled", "AutoReloginPolicy.stoppedNotice"):
            if legacy in relay:
                problems.append(
                    "reportRelogin 仍在被拒路径上调用 %s：这是被 #91 否决的持久化熔断" % legacy)
        verify = _compact(_body(service, "private suspend fun finishReloginVerification("))
        reaches = "warmUpPostReloginAndProbe" in relay or (
            "finishReloginVerification" in relay and "warmUpPostReloginAndProbe" in verify)
        if not reaches:
            problems.append(
                "reportRelogin 没有走 warmUpPostReloginAndProbe：CAS 刚回跳时换票未完成，"
                "单次 probe 会把正常过渡报成异常")
        # 清密文只允许留在 CREDENTIAL_CORRUPT 分支：被拒 / 页契约破裂必须保留凭据。
        # 判据落在**该分支之前的前缀**上，而不是整条链 —— 直接搜整份函数会把
        # CREDENTIAL_CORRUPT 里那次合法的清理也算成违规（恒红的守门和恒绿一样没用）。
        outcome_body = _compact(_body(service, "private suspend fun reportReloginOutcome("))
        corrupt_at = outcome_body.find("ReloginOutcome.CREDENTIAL_CORRUPT")
        prefix = outcome_body if corrupt_at == -1 else outcome_body[:corrupt_at]
        if "vault.clear()" in prefix:
            problems.append(
                "reportRelogin 在 CREDENTIAL_CORRUPT 之前的出口清凭据：被拒 / 页契约破裂"
                "必须保留凭据（只有密文本身解不开才清）")

    corrupt = _function_body(service, "private suspend fun handleCredentialLoad(")
    if "vault.clear()" not in _compact(corrupt):
        problems.append(
            "handleCredentialLoad 的 Corrupt 分支没有清掉废密文：解不开的密文会一直弹告警")
    absent_at = corrupt.find("is CredentialLoad.Absent")
    if absent_at != -1:
        absent_block = _braced_block_after(corrupt, absent_at)
        if "vault.clear()" in absent_block:
            problems.append("handleCredentialLoad 的 Absent 分支清了凭据：没存过就没什么可清")

    # 关闭总开关 -> 必须**立刻**停掉正在跑的定时值守（不只是撤闹钟）。
    disable = _compact(_body(runtime_notify, "fun disableAutoDutyScheduling("))
    if not disable:
        problems.append("找不到 disableAutoDutyScheduling：关闭总开关的落地无处可查")
    else:
        for needle, why in (
            ("ProbeForegroundService.stopScheduledDuty", "关闭总开关时没有通知前台服务立刻停止值守"),
            ("cancelAllScheduleAlarms", "关闭总开关时没有取消全部排程闹钟"),
            ("MorningSyncWorker.cancel", "关闭总开关时没有撤销早间同步兜底任务"),
        ):
            if needle not in disable:
                problems.append("%s：缺少 %s" % (why, needle))

    stop_impl = _compact(_body(service, "private fun stopScheduledDutyNow("))
    if not stop_impl:
        problems.append("找不到 stopScheduledDutyNow：ACTION_STOP_SCHEDULED_DUTY 没有落地")
    else:
        if "runningJob" not in stop_impl or "job.cancel()" not in stop_impl:
            problems.append(
                "stopScheduledDutyNow 没有取消正在执行的定时命令：用户关掉开关后还会继续跑一轮")
        if "isScheduledMode" not in stop_impl:
            problems.append(
                "stopScheduledDutyNow 没有区分定时命令与手动测试：手动测试会被误杀")
    compact_service = _compact_all(service)
    if "ACTION_STOP_SCHEDULED_DUTY" not in compact_service:
        problems.append("服务里没有 ACTION_STOP_SCHEDULED_DUTY：外部无法要求立即停止定时值守")
    if "funstopScheduledDuty(" not in compact_service:
        problems.append("服务没有 static stopScheduledDuty 入口：其他壳层调用不到")
    if "isRunningInProcess" not in compact_service:
        problems.append(
            "服务没有 isRunningInProcess：DutyStatus 无法回答「服务还活着吗」，"
            "心跳兜底之外没有第二层判据")

    # 关闭晚打卡开关 -> 必须**立刻**停掉正在跑或排队的晚打卡轮询，且绝不动课堂值守。
    late_stop = _compact(_body(service, "private fun stopLateClockInNow("))
    if not late_stop:
        problems.append("找不到 stopLateClockInNow：关闭晚打卡开关后轮询不会立刻停")
    else:
        if "runningJob" not in late_stop or "job.cancel()" not in late_stop:
            problems.append(
                "stopLateClockInNow 没有取消正在执行的晚打卡轮询：用户关掉开关后还会继续跑")
        if "isLateClockInMode" not in late_stop or "isScheduledMode" in late_stop:
            problems.append(
                "stopLateClockInNow 没有限定晚打卡命令：会误停课堂值守")
        if "!command.manual" not in late_stop and "!it.manual" not in late_stop:
            problems.append(
                "stopLateClockInNow 没有保留手动命令：用户亲手点的测试会被误杀")
    if "ACTION_STOP_LATE_CLOCK_IN" not in compact_service:
        problems.append("服务里没有 ACTION_STOP_LATE_CLOCK_IN：外部无法要求立即停止晚打卡轮询")
    return problems


def schedule_sync_violations(files: dict) -> list[str]:
    """scheduleExact 的返回值必须一路带到调用点（纯函数，坏样本可自证会红）。"""
    problems: list[str] = []
    planner = files.get("ScheduleAlarmPlanner.kt", "")
    if not planner:
        return ["ScheduleAlarmPlanner.kt 不在输入里"]

    for needle, why in (
        ("morningSyncScheduled", "ScheduleSyncResult 没有 morningSyncScheduled 字段"),
        ("failedWindowAlarms", "ScheduleSyncResult 没有 failedWindowAlarms 字段"),
        ("allScheduled", "ScheduleSyncResult 没有 allScheduled 汇总判据"),
    ):
        if needle not in planner:
            problems.append(why)

    body = _compact(_body(planner, "fun syncScheduleAlarms("))
    if not body:
        problems.append("找不到 syncScheduleAlarms")
    else:
        # 「收下 Boolean」= 有 val xxx = scheduleExact( 这个形态
        captured = False
        index = body.find("scheduleExact(")
        while index != -1:
            head = body[max(0, index - 40):index]
            if head.rfind("val") != -1 and head.rfind("val") > head.rfind(";"):
                captured = True
                break
            index = body.find("scheduleExact(", index + 1)
        if not captured:
            problems.append(
                "syncScheduleAlarms 没有收下 scheduleExact(...) 的返回值：排程被拒会被当成成功")
        if "if(!scheduleExact(" not in body:
            problems.append(
                "syncScheduleAlarms 没有逐条检查窗口 scheduleExact(...) 的 Boolean："
                "被拒的窗口闹钟会被计成「已排定」")
        if "failedWindowAlarms" not in body:
            problems.append("syncScheduleAlarms 没有把失败条数写进 ScheduleSyncResult")

    # 调用点：谁都不能把返回值扔掉。
    #
    # #193 / #180：前台服务、Worker 与开机重排已迁移到 ScheduleApply，不再直接调
    # syncScheduleAlarms；它们由下面的 schedule_apply_violations 守（不得再出现
    # syncScheduleAlarms）。这条旧规则只继续保护还没迁的 Activity 前台校准。
    callers = {
        "MainActivity.kt": files.get("MainActivity.kt", ""),
    }
    for name, code in callers.items():
        if not code:
            problems.append("%s 不在输入里：无法判断它有没有忽略排程失败" % name)
            continue
        compact = _compact(code)
        # 判据必须是 **reportScheduleSync 本身**，不能接受 allScheduled /
        # scheduleNextMorningSync 当替代品（评审实测）：后两者在文件里到处都有
        # （早间同步兜底与 WorkManager 补跑都要它们），于是调用点即使把
        # syncScheduleAlarms 的返回值整个扔掉，守门照样全绿 —— 这就是
        # 「scheduleExact 被拒却宣布成功」的 BLOCKER 重新长回来的路径。
        if "syncScheduleAlarms(" in compact and "reportScheduleSync" not in compact:
            problems.append(
                "%s 调用了 syncScheduleAlarms 却没有 reportScheduleSync："
                "scheduleExact 的失败在这里被丢掉了" % name)
    return problems


def boot_fallback_violations(files: dict) -> list[str]:
    """BootReceiver 必须渠道安全地告警，且损坏之后仍能自愈（纯函数，可自证会红）。"""
    problems: list[str] = []
    boot = files.get("BootReceiver.kt", "")
    if not boot:
        return ["BootReceiver.kt 不在输入里"]
    compact = _compact(boot)

    if "NotificationHelper.notify(" in compact and "ensureChannels" not in compact:
        problems.append(
            "BootReceiver 直接调 NotificationHelper.notify 而没有 ensureChannels："
            "首装未开过 App 时渠道不存在，这条唯一的告警会被系统丢弃")
    if "reportCorruption" not in compact:
        problems.append(
            "BootReceiver 没有走共享的 RuntimeNotifications.reportCorruption："
            "损坏告警会与另外两个壳层各自分叉（共用 1003 通知 ID 互相顶掉）")

    # 损坏之后仍要排 07:30 兜底 + WorkManager，否则这一天之后永不自愈。
    corrupt_fn = _compact(_body(boot, "private fun reportCorruptConfig("))
    if not corrupt_fn:
        problems.append("BootReceiver 没有单独的「配置损坏」处理：损坏时不会排兜底早间同步")
    elif ("scheduleFallbackMorningSync" not in corrupt_fn
          and "scheduleNextMorningSync" not in corrupt_fn):
        problems.append(
            "BootReceiver 配置损坏时没有排兜底早间同步：明天不会有任何东西叫醒应用")
    if "DEFAULT_MORNING_SYNC_TEXT" not in _compact(files.get("RuntimeNotifications.kt", "")):
        problems.append(
            "RuntimeNotifications 没有用 ScheduleAlarmPlanner.DEFAULT_MORNING_SYNC_TEXT 兜底："
            "配置损坏时排程时刻是猜的")
    if "MorningSyncWorker.enqueue" not in compact:
        problems.append("BootReceiver 没有入队 MorningSyncWorker：网络恢复后不会补跑早间同步")

    # goAsync 的 finish 必须无条件在 finally 里
    if "pendingResult.finish()" not in compact:
        problems.append("BootReceiver 没有 pendingResult.finish()：系统会一直等这个广播，最终 ANR")
    else:
        finish_at = compact.find("pendingResult.finish()")
        finally_at = compact.rfind("}finally{")
        if finally_at == -1 or finish_at < finally_at:
            problems.append("pendingResult.finish() 不在 finally 里：异常路径下广播永不结束")
    if "runBlocking" in compact:
        problems.append(
            "BootReceiver 还在 runBlocking 里读盘：会把广播的 binder 线程按住到读完为止")
    return problems


# ---------------------------------------------------------------------------
# #154：早间同步瘦身 + 整学期缓存兜底排班（纯函数，坏样本可自证会红）
# ---------------------------------------------------------------------------

# 四个壳层都必须真的接上「兜底排班」，否则缓存读得再对也没人用。
FALLBACK_WIRED_FILES = (
    "BootReceiver.kt",
    "MorningSyncWorker.kt",
    "ProbeForegroundService.kt",
    "MainActivity.kt",
)


ORCHESTRATOR_FILE = ANDROID / "core-signer/src/main/kotlin/edu/swun/aci/signer/AttendanceOrchestrator.kt"
MORNING_WORKER_FILE = ANDROID / "app/src/main/kotlin/edu/swun/aci/app/probe/MorningSyncWorker.kt"


def morning_sync_slimming_violations(orchestrator_code: str) -> list[str]:
    """例行早间同步不许再串行补教师（`schedule/queryScheduleDetail`）。

    为什么守源码而不只守行为：行为测试只覆盖 `AttendanceOrchestrationTest` 里那一条
    路径，而「有人把 enrichTeachers 加回来」通常发生在别的重构里 —— 那时没人会去
    重读那 40 条请求的代价。判据只看**早间同步这个函数体**里有没有详情请求，
    保留在首登 / 全学期拉取里是允许的。
    """
    problems: list[str] = []
    if not orchestrator_code.strip():
        return ["AttendanceOrchestrator.kt 不在扫描集合里"]
    body = _compact(_body(orchestrator_code, "suspend fun morningSync("))
    if not body:
        return ["找不到 morningSync：早间同步的关键路径无处可查"]
    for needle, why in (
        ("enrichTeachers", "morningSync 又调了 enrichTeachers：每天最多 40 条串行详情请求回到了关键路径"),
        ("QUERY_SCHEDULE_DETAIL", "morningSync 又在发 queryScheduleDetail"),
    ):
        if needle in body:
            problems.append(why)
    # 关键路径一个都不能少（否则「瘦身」会顺手把业务会话保活或校历周次删掉）。
    for needle, why in (
        ("SignerEndpoints.USER_INFO", "早间同步必须保活业务会话（USER_INFO）"),
        ("SignerEndpoints.SCHOOL_TIME", "早间同步必须读校历真实周次（SCHOOL_TIME）"),
        ("SignerEndpoints.QUERY_SCHEDULE", "早间同步必须拉本周课表（QUERY_SCHEDULE）"),
        ("enrichWithCourseInfo", "早间同步必须合并 queryCourseInfo 的连堂下课时间"),
    ):
        if needle not in body:
            problems.append(why)
    return problems


def semester_fallback_violations(files: dict) -> list[str]:
    """整学期缓存兜底必须**四个壳层都接上**，且过期路径必须停排。"""
    problems: list[str] = []
    for name in FALLBACK_WIRED_FILES:
        code = files.get(name, "")
        if not code:
            problems.append("%s 不在输入里：无法判断它有没有接上兜底排班" % name)
            continue
        compact = _compact(code)
        if "SemesterFallbackSource.derive" not in compact:
            problems.append(
                "%s 没有接 SemesterFallbackSource.derive：整学期缓存兜底在这一层是死的" % name)
        # 「显式处理过期」允许两种写法（#150 A1）：直接对着 outcome / source 判 Expired，
        # 或者把过期分支收进纯判定返回的 CancelExpiredCache 值。两种都必须在这份源码里
        # 看得见 —— 只调 derive() 而不处置过期，仍然要红。
        if ("SnapshotSource.Expired" not in compact
                and "FallbackScheduleOutcome.Expired" not in compact
                and "MorningFallbackDecision.CancelExpiredCache" not in compact):
            problems.append(
                "%s 没有显式处理「缓存过期」：过期数据会继续被当成可用快照" % name)
    # 过期必须清窗口闹钟：留着旧闹钟只会在过期课表上误响。
    for name in ("BootReceiver.kt", "MorningSyncWorker.kt", "ProbeForegroundService.kt", "MainActivity.kt"):
        code = _compact(files.get(name, ""))
        if "cancelWindowAlarms" not in code:
            problems.append("%s 在缓存过期时没有取消窗口闹钟：过期时段仍会响" % name)
    return problems


def _fallback_wired_files() -> dict:
    app = ANDROID / "app/src/main/kotlin/edu/swun/aci/app"
    return {
        "BootReceiver.kt": _code(app / "probe/BootReceiver.kt"),
        "MorningSyncWorker.kt": _code(app / "probe/MorningSyncWorker.kt"),
        "ProbeForegroundService.kt": _code(app / "probe/ProbeForegroundService.kt"),
        "MainActivity.kt": _code(app / "MainActivity.kt"),
    }


def test_早间同步不再串行补教师():
    problems = morning_sync_slimming_violations(_code(ORCHESTRATOR_FILE))
    assert problems == [], "\n".join(problems)


def morning_sync_fallback_order_violations(worker: str) -> list[str]:
    """早间同步必须先联网、失败才用整学期缓存兜底（#150 A1）。"""
    problems: list[str] = []
    body = _compact(_body(worker, "override suspend fun doWork("))
    if not body:
        return ["找不到 MorningSyncWorker.doWork：早间同步的兜底顺序无处可查"]
    live = body.find("orchestrator.morningSync()")
    fallback = body.find("SemesterFallbackSource.derive")
    if live < 0:
        problems.append("doWork 里没有 orchestrator.morningSync()：联网同步被整段删掉了")
    elif fallback < 0:
        problems.append("doWork 里没有 SemesterFallbackSource.derive：整学期缓存兜底没接上")
    elif fallback < live:
        problems.append(
            "兜底 derive 排在 orchestrator.morningSync() 之前：Valid 会直接返回，联网同步永不执行")
    return problems


def test_守门能抓到早间同步兜底不再处置过期():
    # 红证明：把纯判定返回的过期分支删掉，守门必须报「没有显式处理过期」。
    files = _fallback_wired_files()
    drifted = files["MorningSyncWorker.kt"].replace(
        "MorningFallbackDecision.CancelExpiredCache", "UnusedExpiredBranch", 1)
    assert drifted != files["MorningSyncWorker.kt"], "坏样本没有改到任何字符"
    files["MorningSyncWorker.kt"] = drifted
    problems = semester_fallback_violations(files)
    assert any("MorningSyncWorker.kt" in p and "过期" in p for p in problems), problems


def test_早间同步先联网_失败才用整学期兜底():
    problems = morning_sync_fallback_order_violations(_code(MORNING_WORKER_FILE))
    assert problems == [], "\n".join(problems)


def test_守门能抓到兜底分支截断联网同步():
    code = _code(MORNING_WORKER_FILE)
    body = _body(code, "override suspend fun doWork(")
    needle = "SemesterFallbackSource.derive"
    at = body.find(needle)
    assert at >= 0, "找不到兜底调用"
    # 把兜底 derive 挪到 morningSync 之前：正是基线那版的顺序。
    moved = body[:at] + body[at + len(needle):]
    reordered = moved.replace(
        "orchestrator.morningSync()",
        needle + "\n            orchestrator.morningSync()",
        1,
    )
    drifted = code.replace(body, reordered, 1)
    problems = morning_sync_fallback_order_violations(drifted)
    assert any("兜底" in p and "之前" in p for p in problems), problems


def test_四个壳层都接上了整学期缓存兜底():
    problems = semester_fallback_violations(_fallback_wired_files())
    assert problems == [], "\n".join(problems)


def test_守门能抓到早间同步把教师详情加回来():
    code = _code(ORCHESTRATOR_FILE)
    broken = code.replace(
        "val enrichedSchedule = merged.schedule",
        "val enrichedSchedule = enrichTeachers(merged.schedule, recovery)",
        1,
    )
    assert broken != code, "坏样本没构造出来"
    problems = morning_sync_slimming_violations(broken)
    assert any("enrichTeachers" in p for p in problems), problems


def test_守门能抓到早间同步删掉业务会话保活():
    code = _code(ORCHESTRATOR_FILE)
    body = _body(code, "suspend fun morningSync(")
    broken = code.replace(body, body.replace("SignerEndpoints.USER_INFO", "SignerEndpoints.SCHOOL_TIME"), 1)
    assert broken != code, "坏样本没构造出来"
    problems = morning_sync_slimming_violations(broken)
    assert any("USER_INFO" in p for p in problems), problems


def test_守门能抓到某个壳层没接兜底():
    files = _fallback_wired_files()
    files["BootReceiver.kt"] = files["BootReceiver.kt"].replace("SemesterFallbackSource.derive", "ignored")
    problems = semester_fallback_violations(files)
    assert any("BootReceiver.kt" in p and "兜底" in p for p in problems), problems


def test_守门能抓到过期时忘了取消窗口闹钟():
    files = _fallback_wired_files()
    files["ProbeForegroundService.kt"] = files["ProbeForegroundService.kt"].replace(
        "ScheduleAlarmPlanner.cancelWindowAlarms(this)", "Unit", 1)
    problems = semester_fallback_violations(files)
    assert any("ProbeForegroundService.kt" in p and "取消窗口闹钟" in p for p in problems), problems


def slice2_runtime_violations(sources: dict, files: dict) -> list[str]:
    """Slice 2 的四组运行时契约。sources = 生产源码全集，files = 关键文件。"""
    problems: list[str] = []
    problems.extend(state_store_site_violations(sources))
    problems.extend(service_runtime_violations(files))
    problems.extend(schedule_sync_violations(files))
    problems.extend(boot_fallback_violations(files))
    problems.extend(relogin_and_stop_violations(files))
    return problems


def _slice2_files() -> dict:
    return {
        "ProbeForegroundService.kt": _code(SERVICE_FILE),
        "WindowSession.kt": _code(WINDOW_SESSION_FILE),
        "ScheduleAlarmPlanner.kt": _code(PLANNER_FILE),
        "BootReceiver.kt": _code(BOOT_FILE),
        "MorningSyncWorker.kt": _code(WORKER_FILE),
        "MainActivity.kt": _code(MAIN_ACTIVITY),
        "RuntimeNotifications.kt": _code(RUNTIME_NOTIFY_FILE),
    }


def test_Slice2运行时纪律的守门覆盖到关键文件():
    """防「扫到 0 个文件 -> 永远通过」。"""
    sources = _production_sources()
    assert len(sources) >= 15, "只扫到 %d 个生产源码：%r" % (len(sources), sorted(sources))
    for required in ("DataStoreStateStore.kt", "AppStateStoreProvider.kt",
                     "ProbeForegroundService.kt", "BootReceiver.kt",
                     "ScheduleAlarmPlanner.kt", "RuntimeNotifications.kt"):
        assert any(path.endswith(required) for path in sources), "%s 不在扫描集合里" % required
    # 整窗收口顺序的真源在 core-signer：读不到它时上面的 module 断言会静默通过。
    module = _code(WINDOW_SESSION_FILE)
    assert module.strip(), "WindowSession.kt 读不到内容：整窗收口守门会退化成空断言"
    assert "class WindowSession" in module, "WindowSession.kt 里没有 WindowSession 类"


def test_Slice2的运行时纪律全部成立():
    problems = slice2_runtime_violations(_production_sources(), _slice2_files())
    assert problems == [], "Slice 2 运行时纪律不成立：\n" + "\n".join(problems)


# ---- 逐条红证明：把被测实现改回旧的坏形态，守门必须报红 ----

def test_守门能抓到壳层自己new一个DataStoreStateStore():
    broken = dict(_production_sources())
    key = next(p for p in broken if p.endswith("probe/MorningSyncWorker.kt"))
    broken[key] = broken[key] + (
        "\nprivate val dup = DataStoreStateStore(appContext, CredentialVault(appContext))\n")
    problems = state_store_site_violations(broken)
    assert any("DataStoreStateStore" in p for p in problems), problems


def test_守门能抓到stateStore_close():
    broken = dict(_production_sources())
    key = next(p for p in broken if p.endswith("probe/BootReceiver.kt"))
    broken[key] = broken[key] + "\nfun boom() { stateStore.close() }\n"
    problems = state_store_site_violations(broken)
    assert any("close()" in p for p in problems), problems


def test_状态存储守门不误报声明文件自己的构造器与close():
    """红证明的另一半：DataStoreStateStore.kt 自己的构造器与 close() 必须放行。"""
    assert state_store_site_violations(_production_sources()) == []


def test_守门能抓到窗口会话删掉duty_close():
    """红证明：module 不 close，窗口就永远不收口。"""
    files = _slice2_files()
    module = files["WindowSession.kt"]
    broken = module.replace("val closeResult = duty.close()", "val closeResult = skippedClose()")
    assert broken != module, "坏样本没构造出来"
    files["WindowSession.kt"] = broken
    problems = service_runtime_violations(files)
    assert any("没有 duty.close()" in p for p in problems), problems


def test_守门能抓到duty_close移出NonCancellable():
    files = _slice2_files()
    module = files["WindowSession.kt"]
    old = (
        "            withContext(NonCancellable) {\n"
        "                ledger.onWindowStopped(clock.nowEpochMillis())\n"
        "                val closeResult = duty.close()"
    )
    new = (
        "            val closeResult = duty.close()\n"
        "            withContext(NonCancellable) {\n"
        "                ledger.onWindowStopped(clock.nowEpochMillis())"
    )
    broken = module.replace(old, new)
    assert broken != module, "坏样本没构造出来"
    files["WindowSession.kt"] = broken
    problems = service_runtime_violations(files)
    assert any("NonCancellable" in p for p in problems), problems


def test_守门能抓到duty_close移出finally():
    """红证明：把 `finally {` 换成普通块，close 就不再保证在取消路径上执行。"""
    files = _slice2_files()
    module = files["WindowSession.kt"]
    broken = module.replace("        } finally {", "        }\n        run {", 1)
    assert broken != module, "坏样本没构造出来"
    files["WindowSession.kt"] = broken
    problems = service_runtime_violations(files)
    assert any("不在 finally 里" in p for p in problems), problems


def test_守门能抓到保留空finally再把收口挪出去():
    """红证明：保留一个空 `finally { }`、把收口挪到它后面 —— 旧守门（只比下标）会放行。

    评审实测这种形态返回 []；收口实际已不在取消路径上，守门必须报「不在 finally 里」。
    """
    files = _slice2_files()
    module = files["WindowSession.kt"]
    broken = module.replace(
        "        } finally {", "        }\n        finally { }\n        run {", 1)
    assert broken != module, "坏样本没构造出来"
    files["WindowSession.kt"] = broken
    problems = service_runtime_violations(files)
    assert any("不在 finally 里" in p for p in problems), problems


def test_守门能抓到runWindow里自己delay():
    """红证明：用 delay 重写的预热/轮询循环不许溜回宿主。"""
    files = _slice2_files()
    service = files["ProbeForegroundService.kt"]
    broken = service.replace(
        "        notifier.publishNotifyContext(reset = true)\n        val duty = try {",
        "        delay(1_000)\n        notifier.publishNotifyContext(reset = true)\n        val duty = try {",
        1,
    )
    assert broken != service, "坏样本没构造出来"
    files["ProbeForegroundService.kt"] = broken
    problems = service_runtime_violations(files)
    assert any("delay(" in p for p in problems), problems


def test_守门能抓到runWindow漏掉通知上下文复位():
    """红证明：runWindow 不复位通知上下文，上一节的课程/教室会漏到本节。"""
    files = _slice2_files()
    service = files["ProbeForegroundService.kt"]
    broken = service.replace(
        "        notifier.publishNotifyContext(reset = true)\n        val duty = try {",
        "        val duty = try {",
        1,
    )
    assert broken != service, "坏样本没构造出来"
    files["ProbeForegroundService.kt"] = broken
    problems = service_runtime_violations(files)
    assert any("上一节课程/教室会漏到本节" in p for p in problems), problems


def test_守门能抓到runWindow先beginWindow再复位通知上下文():
    """红证明：复位放到 beginWindow 之后，会把 beginWindow 刚写入的课程/教室事实清空。"""
    files = _slice2_files()
    service = files["ProbeForegroundService.kt"]
    broken = service.replace(
        "        notifier.publishNotifyContext(reset = true)\n        val duty = try {",
        "        val duty = try {",
        1,
    ).replace(
        "            RecentRunLogStore.append(this, \"进入窗口失败：${e.message}\")\n"
        "            return\n        }",
        "            RecentRunLogStore.append(this, \"进入窗口失败：${e.message}\")\n"
        "            return\n        }\n"
        "        notifier.publishNotifyContext(reset = true)",
        1,
    )
    assert broken != service, "坏样本没构造出来"
    files["ProbeForegroundService.kt"] = broken
    problems = service_runtime_violations(files)
    assert any("先 beginWindow 再复位" in p for p in problems), problems


def test_守门能抓到出窗不销毁WebView():
    files = _slice2_files()
    service = files["ProbeForegroundService.kt"]
    broken = service.replace(
        "withContext(Dispatchers.Main) { probe.destroy() }",
        "/* 留到队列空了再说 */",
    )
    assert broken != service, "坏样本没构造出来"
    files["ProbeForegroundService.kt"] = broken
    problems = service_runtime_violations(files)
    assert any("runWindow" in p and "destroy" in p for p in problems), problems


def test_守门能抓到销毁早于会话返回():
    """红证明：WebView 在 windowSession.run(...) 之前销毁，收口还没写完内存就没了。"""
    files = _slice2_files()
    service = files["ProbeForegroundService.kt"]
    call = "windowSession.run(plan, duty, config, manual)"
    index = service.find(call)
    assert index != -1, "坏样本没构造出来：找不到 windowSession.run(...)"
    line_start = service.rfind("\n", 0, index) + 1
    broken = service[:line_start] + "        probe.destroy()\n" + service[line_start:]
    assert broken != service, "坏样本没构造出来"
    files["ProbeForegroundService.kt"] = broken
    problems = service_runtime_violations(files)
    assert any("销毁早于会话返回" in p for p in problems), problems


def test_守门能抓到runWindow又跑旧循环():
    """红证明：把单轮探测搬回服务，module 就不再是窗口流程的唯一真源。"""
    files = _slice2_files()
    service = files["ProbeForegroundService.kt"]
    call = "windowSession.run(plan, duty, config, manual)"
    assert call in service, "坏样本没构造出来：找不到 windowSession.run(...)"
    broken = service.replace(call, "duty.step()\n            " + call, 1)
    assert broken != service, "坏样本没构造出来"
    files["ProbeForegroundService.kt"] = broken
    problems = service_runtime_violations(files)
    assert any("仍含旧循环" in p for p in problems), problems


def test_守门能抓到唤醒锁isHeld早退():
    files = _slice2_files()
    service = files["ProbeForegroundService.kt"]
    broken = service.replace(
        "if (!ServiceRuntimeLogic.shouldExtendWakeLock(held, wakeLockExpiresAtElapsedRealtimeMs, candidateExpiresAt)) {",
        "if (wakeLock?.isHeld == true) return\n        if (false) {",
        1,
    )
    assert broken != service, "坏样本没构造出来"
    files["ProbeForegroundService.kt"] = broken
    problems = service_runtime_violations(files)
    assert any("isHeld" in p for p in problems), problems


def test_守门能抓到协调器把try包在循环外面():
    files = _slice2_files()
    service = files["ProbeForegroundService.kt"]
    old_shape = (
        "private fun ensureCoordinator() {\n"
        "    runningJob = scope.launch {\n"
        "        try {\n"
        "            while (true) {\n"
        "                val command = commands.removeFirstOrNull() ?: break\n"
        "                execute(command)\n"
        "            }\n"
        "        } catch (e: Exception) {\n"
        "            alert(\"值守异常结束\", \"x\")\n"
        "        } finally {\n"
        "            stopSelfCleanly()\n"
        "        }\n"
        "    }\n"
        "}\n"
    )
    start = service.find("private fun ensureCoordinator(")
    end = service.find("private suspend fun execute(", start)
    assert start != -1 and end != -1, "找不到 ensureCoordinator 的区间"
    files["ProbeForegroundService.kt"] = service[:start] + old_shape + service[end:]
    problems = service_runtime_violations(files)
    assert any("while" in p for p in problems), problems


def test_守门能抓到未知mode兜底成探活():
    files = _slice2_files()
    service = files["ProbeForegroundService.kt"]
    broken = service.replace(
        "ServiceRuntimeLogic.ServiceMode.PROBE -> runProbeRounds()",
        "ServiceRuntimeLogic.ServiceMode.PROBE -> runProbeRounds()\n"
        "            else -> runProbeRounds()",
        1,
    )
    assert broken != service, "坏样本没构造出来"
    files["ProbeForegroundService.kt"] = broken
    problems = service_runtime_violations(files)
    assert any("runProbeRounds" in p for p in problems), problems


def test_守门能抓到排程失败被丢掉():
    files = _slice2_files()
    planner = files["ScheduleAlarmPlanner.kt"]
    broken = planner.replace("val morningOk = scheduleExact(", "scheduleExact(", 1)
    assert broken != planner, "坏样本没构造出来"
    files["ScheduleAlarmPlanner.kt"] = broken
    problems = schedule_sync_violations(files)
    assert any("scheduleExact" in p for p in problems), problems


def test_守门能抓到调用点忽略排程失败():
    files = _slice2_files()
    for name in ("ProbeForegroundService.kt", "BootReceiver.kt",
                 "MorningSyncWorker.kt", "MainActivity.kt"):
        files[name] = (
            files[name]
            .replace("reportScheduleSync", "ignoreMe")
            .replace("allScheduled", "ignoreMeToo")
            .replace("scheduleNextMorningSync", "ignoreMeThree")
        )
    problems = schedule_sync_violations(files)
    assert any("scheduleExact 的失败" in p for p in problems), problems


def test_守门能抓到BootReceiver裸调notify不建渠道():
    files = _slice2_files()
    broken = files["BootReceiver.kt"]
    broken = broken.replace("ensureChannels", "noChannelsHere")
    broken = broken.replace("reportCorruption", "rawLegacyNotify")
    files["BootReceiver.kt"] = broken + (
        '\nfun legacy(c: Context) { NotificationHelper.notify(c, "x", 1, "t", "b") }\n')
    problems = boot_fallback_violations(files)
    assert any("ensureChannels" in p for p in problems), problems
    assert any("reportCorruption" in p for p in problems), problems


def test_守门能抓到配置损坏时不排兜底早间同步():
    files = _slice2_files()
    boot = files["BootReceiver.kt"]
    start = boot.find("private fun reportCorruptConfig(")
    end = boot.find("private companion object", start)
    assert start != -1 and end != -1, "找不到 reportCorruptConfig 的区间"
    # 还原旧形态：损坏直接 return，既不排 07:30 也不入队 WorkManager。
    files["BootReceiver.kt"] = boot[:start] + (
        "private fun reportCorruptConfig(\n"
        "    context: Context,\n"
        "    error: CorruptionException,\n"
        "    now: LocalDateTime,\n"
        "    zoneId: ZoneId,\n"
        ") {\n"
        "    return reportCorruption(context, error, \"x\")\n"
        "}\n\n"
    ) + boot[end:]
    problems = boot_fallback_violations(files)
    assert any("兜底早间同步" in p for p in problems), problems


# ---- 第四批红证明：Round 2 评审实测的四个「守门洞」----


def test_守门能抓到带花括号的isHeld早退():
    """花括号写法 `if (wakeLock?.isHeld == true) { return }` 必须同样被抓到。

    评审实测：旧守门只认逐字 `if(wakeLock?.isHeld==true)return`（`_compact` 之后），
    于是同一句加上花括号就整条隐形 —— 而那正是评审建议的「更规范写法」。
    """
    files = _slice2_files()
    service = files["ProbeForegroundService.kt"]
    broken = service.replace(
        "if (!ServiceRuntimeLogic.shouldExtendWakeLock(held, wakeLockExpiresAtElapsedRealtimeMs, candidateExpiresAt)) {",
        "if (wakeLock?.isHeld == true) { return }\n        if (false) {",
        1,
    )
    assert broken != service, "坏样本没构造出来"
    files["ProbeForegroundService.kt"] = broken
    problems = service_runtime_violations(files)
    assert any("isHeld" in p for p in problems), problems


def test_守门能抓到协调器catch里又throw出去():
    """`catch (e: Exception) { throw e }` 满足「catch 位置」断言，却把 BLOCKER 请回来。"""
    files = _slice2_files()
    service = files["ProbeForegroundService.kt"]
    # 在 per-command catch 的正文开头插入 rethrow（位置不变，只是多抛一次）。
    marker = "                        Log.e(TAG, \"命令执行异常"
    assert marker in service, "找不到 per-command catch 的正文起点"
    broken = service.replace(marker, "                        throw e\n" + marker, 1)
    assert broken != service
    files["ProbeForegroundService.kt"] = broken
    problems = service_runtime_violations(files)
    assert any("throw" in p and "catch" in p for p in problems), problems


def test_守门能抓到换个变量名再close状态存储():
    """`val store = AppStateStoreProvider.get(ctx); store.close()` 必须报红。

    旧判据只认这一行里出现 `stateStore` 字样，变量名换一个字母就全绿。
    """
    broken = dict(_production_sources())
    key = next(p for p in broken if p.endswith("probe/BootReceiver.kt"))
    broken[key] = broken[key] + (
        "\nfun boom2(ctx: Context) {\n"
        "    val store = AppStateStoreProvider.get(ctx)\n"
        "    store.close()\n"
        "}\n")
    problems = state_store_site_violations(broken)
    assert any("close()" in p for p in problems), problems


def test_守门能抓到任何store变量被close():
    """更宽的一层：即使变量不是从 provider 解析出来的，形如 `*Store` 的 close 也要报。"""
    broken = dict(_production_sources())
    key = next(p for p in broken if p.endswith("probe/MorningSyncWorker.kt"))
    broken[key] = broken[key] + "\nfun boom3(myStateStore: DataStoreStateStore) { myStateStore.close() }\n"
    problems = state_store_site_violations(broken)
    assert any("close()" in p for p in problems), problems


def test_守门能抓到调用点用scheduleNextMorningSync顶替reportScheduleSync():
    """`reportScheduleSync` 被换成同文件里本就存在的 `scheduleNextMorningSync` 必须报红。

    评审实测：旧判据接受 `allScheduled` / `scheduleNextMorningSync` 当替代品，
    于是调用点即使把 `syncScheduleAlarms` 的返回值整个扔掉，守门照样全绿。

    前台服务、Worker 与开机重排迁移到 `ScheduleApply` 后不再出现 `syncScheduleAlarms(`，
    旧规则只剩 Activity 前台校准一个调用点。红证明跟着缩小到这个文件 —— 否则它会
    因为「迁移本身」变红，而不是因为守门失效。#193 / #180 的验收标准要求这个未迁移
    入口继续受保护，所以这里逐文件断言，而不是只数条数。
    """
    files = _slice2_files()
    # #193 / #180：旧规则只剩 Activity 一个未迁移调用点；其余入口由
    # schedule_apply_violations 守。
    files["MainActivity.kt"] = files["MainActivity.kt"].replace(
        "reportScheduleSync", "scheduleNextMorningSync")
    problems = schedule_sync_violations(files)
    hits = [p for p in problems if "reportScheduleSync" in p]
    assert hits, problems
    assert any("MainActivity.kt" in p for p in hits), problems


def test_函数体截取不会跨越到相邻函数():
    """配平截取的红证明：`ensureCoordinator` 的体里不该出现 `runWindow` 的任何内容。

    旧实现按「下一条 private fun」分段 + `rfind("}finally{")`，实测 ensureCoordinator
    的「体」有 ~15KB，把 runWindow 的 finally 当成了自己的外层 finally —— 那条断言
    等于什么都没比。这里同时钉住体积与边界。
    """
    service = _code(SERVICE_FILE)
    coordinator = _function_body(service, "private fun ensureCoordinator(")
    assert coordinator, "找不到 ensureCoordinator"
    assert len(coordinator) < 4_000, "ensureCoordinator 的体异常之大（%d 字符）：截取又跨函数了" % len(coordinator)
    assert "runWindow" not in coordinator, "ensureCoordinator 的体里混进了 runWindow 的内容"
    assert "stopSelfCleanly" in coordinator, "ensureCoordinator 的体里没有收口调用"
    # 反证的另一半：runWindow 的体里必须有会话调用与自己的 finally，且不再自己收口。
    window = _function_body(service, "private suspend fun runWindow(")
    assert "windowSession.run(" in window
    assert "probe.destroy()" in window
    assert "finally" in window
    assert "duty.close()" not in window, "runWindow 的体里又出现了 module 的收口调用"


def test_函数体截取能处理字符串里的花括号():
    """字符串 / 字符字面量里的 `{` `}` 不能把配平带偏（否则边界仍然错）。"""
    fake = (
        "private fun a() {\n"
        "    val js = \"function(){ return {x:1} }\"\n"
        "    val c = '}'\n"
        "    inner()\n"
        "  }\n"
        "private fun b() { tail() }\n"
    )
    body = _function_body(fake, "private fun a()")
    assert "inner()" in body
    assert "tail()" not in body, "字符串里的花括号把函数体的边界带偏了"


def test_守门能抓到finish不在finally里():
    files = _slice2_files()
    boot = files["BootReceiver.kt"]
    marker = "} finally {"
    index = boot.find(marker)
    assert index != -1, "找不到 finally 块"
    # 把 finally 换成普通语句块：finish 就不再保证在任何路径上执行。
    files["BootReceiver.kt"] = boot[:index] + "}\n            {" + boot[index + len(marker):]
    problems = boot_fallback_violations(files)
    assert any("finish" in p for p in problems), problems

# ---------------------------------------------------------------------------
# P2（#91）：取消持久化熔断 + 关闭总开关立刻停掉定时值守
# ---------------------------------------------------------------------------


def test_P2的被拒不清凭据与立即停止值守契约成立():
    """P2 契约在真源码上必须全绿，同时拦住坏形态。

    这里原本还有一条 `test_P2守门对真实源码不误报`，断言与本条完全相同
    （`relogin_and_stop_violations(_slice2_files()) == []`）—— 同一件事写两遍不会
    多拦下任何东西，只会让「守门有几条」看起来比实际多（#91 / S8）。合并后省下的位置
    补了下面那条「精确闹钟证据」的红证明。
    """
    problems = relogin_and_stop_violations(_slice2_files())
    assert problems == [], "P2 契约不成立：\n" + "\n".join(problems)


def test_守门能抓到被拒时又把持久化熔断写回去():
    """红证明：把 setAutoReloginDisabled 塞回被拒路径，守门必须报红。"""
    files = _slice2_files()
    service = files["ProbeForegroundService.kt"]
    patched = service.replace(
        "            recordReloginBlocker(\n                detail = result.detail,",
        "            stateStore.setAutoReloginDisabled(true)\n            recordReloginBlocker(\n                detail = result.detail,",
        1,
    )
    assert patched != service, "坏样本没注入进去（说明替换锚点已失效）"
    files["ProbeForegroundService.kt"] = patched
    problems = relogin_and_stop_violations(files)
    assert any("setAutoReloginDisabled" in p for p in problems), problems


def test_守门能抓到被拒时清凭据():
    """红证明：把 vault.clear() 加进被拒分支，守门必须报红。"""
    files = _slice2_files()
    service = files["ProbeForegroundService.kt"]
    patched = service.replace(
        "            recordReloginBlocker(\n                detail = result.detail,",
        "            vault.clear()\n            recordReloginBlocker(\n                detail = result.detail,",
        1,
    )
    assert patched != service
    files["ProbeForegroundService.kt"] = patched
    problems = relogin_and_stop_violations(files)
    # 提示语里是「清凭据」而不是 `vault.clear()` 这个源码片段：判据要认人话。
    assert any("清凭据" in p for p in problems), problems


def test_守门能抓到关闭总开关却没通知前台服务停止():
    """红证明：删掉 stopScheduledDuty 那一行，守门必须报红。"""
    files = _slice2_files()
    runtime_notify = files["RuntimeNotifications.kt"]
    patched = runtime_notify.replace("ProbeForegroundService.stopScheduledDuty(appContext)", "")
    assert patched != runtime_notify
    files["RuntimeNotifications.kt"] = patched
    problems = relogin_and_stop_violations(files)
    assert any("stopScheduledDuty" in p for p in problems), problems


def _patch_function(
    source: str,
    signature: str,
    old: str,
    new: str,
    count: int = 1,
) -> str:
    """只在目标函数体内注入坏样本，避免全文件 replace 打偏到同名调用。"""
    body = _body(source, signature)
    assert body, f"找不到目标函数：{signature}"
    patched_body = body.replace(old, new, count)
    assert patched_body != body, f"坏样本没注入进 {signature}"
    patched = source.replace(body, patched_body, 1)
    assert patched != source, f"回填目标函数失败：{signature}"
    return patched


def test_守门能抓到立即停止不取消正在跑的定时命令():
    """红证明：把 stopScheduledDutyNow 里的 job.cancel() 删掉，守门必须报红。"""
    files = _slice2_files()
    # 注释掉（而不是删掉）是最常见的退化写法：守门必须先剥注释才抓得到它。
    files["ProbeForegroundService.kt"] = _patch_function(
        files["ProbeForegroundService.kt"],
        "private fun stopScheduledDutyNow(",
        "                job.cancel()\n",
        "                // job.cancel() removed\n",
    )
    problems = relogin_and_stop_violations(files)
    assert any("定时命令" in p for p in problems), problems


def test_守门能抓到stopScheduledDutyNow误杀手动测试():
    """红证明：去掉 isScheduledMode 判据（改为无条件取消），守门必须报红。"""
    files = _slice2_files()
    files["ProbeForegroundService.kt"] = _patch_function(
        files["ProbeForegroundService.kt"],
        "private fun stopScheduledDutyNow(",
        "if (command != null && !command.manual && ServiceRuntimeLogic.isScheduledMode(command.mode)) {",
        "if (command != null) {",
    )
    problems = relogin_and_stop_violations(files)
    assert any("手动测试" in p for p in problems), problems


def test_守门能抓到stopLateClockInNow不取消正在跑的晚打卡轮询():
    """红证明：把 stopLateClockInNow 里的 job.cancel() 删掉，守门必须报红。"""
    files = _slice2_files()
    files["ProbeForegroundService.kt"] = _patch_function(
        files["ProbeForegroundService.kt"],
        "private fun stopLateClockInNow(",
        "                job.cancel()\n",
        "                // job.cancel() removed\n",
    )
    problems = relogin_and_stop_violations(files)
    assert any("晚打卡" in p for p in problems), problems


def test_守门能抓到stopLateClockInNow误杀课堂值守():
    """红证明：把晚打卡限定换成课堂判据（复制粘贴式退化），守门必须报红。"""
    files = _slice2_files()
    files["ProbeForegroundService.kt"] = _patch_function(
        files["ProbeForegroundService.kt"],
        "private fun stopLateClockInNow(",
        "ServiceRuntimeLogic.isLateClockInMode",
        "ServiceRuntimeLogic.isScheduledMode",
        count=-1,
    )
    problems = relogin_and_stop_violations(files)
    assert any("晚打卡" in p for p in problems), problems


# 上面那条已经把「真源码全绿」与契约本身合成一条（#91 / S8）。省下来的位置补一条
# 真正缺失的守门：引导文案不许指向界面上不存在的按钮。

GUIDANCE_FILE = ANDROID / "app/src/main/kotlin/edu/swun/aci/app/probe/DutyGuidanceCatalog.kt"

# 界面上**确实存在**的按钮只有 `PioneerUiLogic.actionLabel` 里那 10 个；
# 「立即重排」「进入当前可签时段值守」「刷新状态」在本轮已被删除（#91 / D2）。
MISSING_BUTTON_PHRASES = (
    ("立即重排", "引导里让用户点「立即重排」，而这个按钮已从今日页删除"),
    ("立即重试。", "引导里让用户点「立即重试」，而没有哪张卡片带这个按钮"),
    ("进入当前可签时段值守", "引导里让用户手动进窗，而今日页已无此入口"),
)


def guidance_button_violations(files: dict) -> list[str]:
    """引导文案不许指向界面上不存在的按钮。纯函数，坏样本可自证会红。

    为什么需要它：文案说的是「点一次 X」，而 X 已经被删掉时，用户照做会找不到按钮，
    这正是 #91 要消灭的「看起来修好了、实际没修」。判据只能落在「是否存在这颗按钮」
    上，所以这里直接对着 `actionLabel` 的实际文案表比对。
    """
    problems: list[str] = []
    guidance = strip_comments(files.get("DutyGuidanceCatalog.kt", ""))
    if not guidance:
        return ["DutyGuidanceCatalog.kt 不在输入里：文案无处可查"]
    for needle, why in MISSING_BUTTON_PHRASES:
        if needle in guidance:
            problems.append(why + "（命中 %s）" % needle)
    # 「立即重试同步」是 SYNC_FAILED 卡上真实存在的按钮，且只允许出现在同步失败那一条。
    # 判据按**分支**切分而不是按位置：分支顺序会变，而「这句话属于哪个 kind」不会。
    for kind, body in _guidance_branches(guidance):
        if "立即重试同步" in body and kind != "SYNC_FAILED":
            problems.append(
                "「立即重试同步」出现在 %s 的引导里：那颗按钮只挂在同步失败的卡片上" % kind)
    return problems


def _guidance_branches(guidance: str) -> list:
    """把引导目录按 `DutyBlockerKind.X -> ...` / `SessionLossReason.X -> ...` 切成 (kind, 正文)。"""
    parts = []
    current = None
    buffer = []
    for line in guidance.splitlines():
        stripped = line.strip()
        marker = None
        for prefix in ("DutyBlockerKind.", "SessionLossReason."):
            if stripped.startswith(prefix) and "->" in stripped:
                marker = stripped[len(prefix):].split("->", 1)[0].strip()
                break
        if marker is not None:
            if current is not None:
                parts.append((current, "\n".join(buffer)))
            current = marker
            buffer = [stripped]
        elif current is not None:
            buffer.append(line)
    if current is not None:
        parts.append((current, "\n".join(buffer)))
    return parts


def _guidance_files() -> dict:
    return {"DutyGuidanceCatalog.kt": _code(GUIDANCE_FILE)}


def test_引导文案不指向已删除的按钮():
    assert guidance_button_violations(_guidance_files()) == []


def test_守门能抓到引导让用户点已删除的立即重排():
    """红证明：把「点一次「立即重排」」塞回去，守门必须报红。

    注入的是**用户可见的字符串**而不是注释：注释在真机上用户看不到，把它当坏样本
    会让守门看起来被注释绕过了（实际上剥注释后它确实看不到 —— 但那样红证明就没意义）。
    """
    files = _guidance_files()
    guidance = files["DutyGuidanceCatalog.kt"]
    anchor = "允许「闹钟和提醒」后回到本应用：重新打开这一页会自动校验并补排闹钟。"
    assert anchor in guidance, "锚点失效"
    files["DutyGuidanceCatalog.kt"] = guidance.replace(
        anchor,
        "允许「闹钟和提醒」后回到应用点一次「立即重排」。",
        1,
    )
    problems = guidance_button_violations(files)
    assert any("立即重排" in p for p in problems), problems


def test_守门能抓到把立即重试同步挪到别的阻塞项():
    """红证明：把「立即重试同步」写进精确闹钟那一条，守门必须报红。"""
    files = _guidance_files()
    guidance = files["DutyGuidanceCatalog.kt"]
    anchor = "DutyBlockerKind.EXACT_ALARM_DENIED -> DutyGuidance("
    assert anchor in guidance, "锚点失效"
    files["DutyGuidanceCatalog.kt"] = guidance.replace(
        anchor,
        anchor + '\n            cause = "点下面的「立即重试同步」再试一次。",',
        1,
    )
    problems = guidance_button_violations(files)
    assert problems, "把同步重试按钮挪到别的卡片上，守门必须报红"


def test_服务里仍有isRunningInProcess供值守状态判定():
    service = _code(SERVICE_FILE)
    assert "@Volatile" in service
    assert "isRunningInProcess" in service
    assert "activeServiceMode" in service

# ---------------------------------------------------------------------------
# P3（#91）：单一总开关 + 值守状态看板 + 死熔断清理
# ---------------------------------------------------------------------------
#
# 这一节守的两件事都有一个共同点：**错了不会编译失败，也不会在单测里报错**。
#
#  1. 主页又长回「立即早间同步 / 进入当前可签时段值守 / 刷新状态」三个按钮。
#     它们单看每一个都能用，合在一起就把「自动值守」重新变成了「用户替自动服务
#     打下手」，而用户依然不知道此刻到底在等在签还是卡住了。
#  2. 有人为了「稳一点」把 setAutoReloginDisabled / isAutoReloginDisabled 写回去。
#     那是被 #91 明确否决的持久化熔断：一次弱网超时就会让用户第二天整天没有值守。
#
# 因此这里把它们钉成源码契约，并且每条判据都配「喂坏样本必须红」的反证。

SEAMS_FILE = ANDROID / "core-signer/src/main/kotlin/edu/swun/aci/signer/Seams.kt"
COORDINATOR_FILE = ANDROID / "core-signer/src/main/kotlin/edu/swun/aci/signer/SessionRecoveryCoordinator.kt"


def p3_single_switch_ui_violations(files: dict) -> list[str]:
    """P3 的主页与熔断清理契约。输入是「文件名 -> 剥注释后的源码」。

    纯函数：下面每条红证明都靠往这份 dict 里换一份合成源码，所以判据本身不能读磁盘。
    """
    problems: list[str] = []
    activity = files.get("MainActivity.kt", "")
    if not activity:
        return ["MainActivity.kt 不在输入里：守门读了个空文件"]

    # 1) 今日控制页只留 1 个开关：三个手动触发器与熔断 UI 必须消失。
    for needle, why in (
        ("立即早间同步", "主页还留着「立即早间同步」：自动值守不该要求用户手动点同步"),
        ("进入当前可签时段值守", "主页还留着「进入当前可签时段值守」：值守由闹钟驱动，不该靠人手进窗"),
        ("刷新状态", "主页还留着「刷新状态」：值守状态必须自动刷新（前台 ticker + 账本流）"),
        ("clearCircuitBreaker", "还留着 clearCircuitBreaker：持久化熔断已被 #91 删除"),
        ("autoReloginDisabledState", "还留着 autoReloginDisabledState：熔断状态不再有界面含义"),
    ):
        if needle in activity:
            problems.append(why + "（命中 %s）" % needle)

    # 2) 实时状态接线：订阅账本 + 调两个纯判定 + 监听 ON_RESUME。
    #
    # 判据必须同时钉住**订阅形态**与**订阅次数**（#120 评审 B3 / M4）：
    #
    #  - 只查 `"stateStore.dutyRuntimeLive" in activity` 证明不了订阅还在：hero 那侧
    #    曾经留着一句 `stateStore.dutyRuntimeLive.value`（一次性快照），把界面里唯一的
    #    `collectAsState()` 删掉后，子串判断照样命中，红证明因此失效。
    #  - 反过来只查 `collectAsState` 又证明不了「单一来源」：hero 与今日区块各订阅一次、
    #    各自重组也满足「有 collectAsState」，但账本更新永远不会驱动 hero。
    #
    # 所以两条一起判：**必须有一次真正的 `collectAsState()` 订阅，而且只有一次**
    # （hero / 今日区块 / 先锋面板消费的是同一份快照，不是各自再取一遍）。
    ledger_subscriptions = activity.count("stateStore.dutyRuntimeLive.collectAsState")
    if ledger_subscriptions == 0:
        problems.append(
            "MainActivity 没有观察 stateStore.dutyRuntimeLive："
            "界面拿不到服务侧实时进展，只能靠人手动刷新")
    elif ledger_subscriptions > 1:
        problems.append(
            "MainActivity 把 stateStore.dutyRuntimeLive.collectAsState 订阅了 %d 次："
            "hero / 今日区块 / 先锋面板必须共用同一个账本快照，多次订阅会让"
            "实时进展在不同区块之间不同步" % (ledger_subscriptions,))
    if "DutyStatusEngine.evaluate" not in activity:
        problems.append("MainActivity 没有调用 DutyStatusEngine.evaluate：五态卡片没有判定来源")
    if "DutyStatusEngine.decideForegroundEntryAction" not in activity:
        problems.append(
            "MainActivity 没有调用 DutyStatusEngine.decideForegroundEntryAction："
            "回到前台的副作用没有走那一个可被单测钉死的决定")
    if "ON_RESUME" not in activity:
        problems.append("MainActivity 没有处理 ON_RESUME：回到前台不会自愈对账")

    # 3) 登录成功信号必须由「真的落地教务域」把关。
    if "onJwcLoginCompleted" not in activity:
        problems.append("MainActivity 没有调用 RuntimeLedgerRecorder.onJwcLoginCompleted：登录成功会话阻塞不会清")
    if "JwcUrl.isJwcUrl" not in activity or "loginLandedOnJwc" not in activity:
        problems.append(
            "登录成功的判据没有走 JwcUrl.isJwcUrl / loginLandedOnJwc："
            "只是打开过登录页也会被当成一次成功登录，卡片会先说已恢复再立刻失败")

    # 4) 四个文件里都不许再有死熔断方法。
    for name, code in files.items():
        if not code:
            continue
        for legacy in ("setAutoReloginDisabled", "isAutoReloginDisabled"):
            if legacy in code:
                problems.append(
                    "%s 里还有 %s：Android 侧已取消持久化熔断（#91），"
                    "把它写回来会让一次弱网超时永久停掉自动重登" % (name, legacy))
    return problems


def _p3_files() -> dict:
    return {
        "MainActivity.kt": _code(MAIN_ACTIVITY),
        "Seams.kt": _code(SEAMS_FILE),
        "DataStoreStateStore.kt": _code(DATASTORE_IMPL),
        "SessionRecoveryCoordinator.kt": _code(COORDINATOR_FILE),
    }


def test_P3单一总开关与熔断清理契约成立():
    problems = p3_single_switch_ui_violations(_p3_files())
    assert problems == [], "P3 主页 / 熔断清理契约不成立：\n" + "\n".join(problems)


def test_P3守门能抓到主页长回手动同步按钮():
    files = _p3_files()
    files["MainActivity.kt"] = files["MainActivity.kt"] + (
        '\n        Button(onClick = { showToast("x") }) { Text("立即早间同步") }\n')
    problems = p3_single_switch_ui_violations(files)
    assert any("立即早间同步" in p for p in problems), problems


def test_P3守门能抓到主页长回进窗与刷新按钮():
    files = _p3_files()
    files["MainActivity.kt"] = files["MainActivity.kt"] + (
        '\n        Button(onClick = {}) { Text("进入当前可签时段值守") }\n'
        '        Button(onClick = {}) { Text("刷新状态") }\n')
    problems = p3_single_switch_ui_violations(files)
    assert any("进入当前可签时段值守" in p for p in problems), problems
    assert any("刷新状态" in p for p in problems), problems


def test_P3守门能抓到熔断UI与状态字段长回来():
    files = _p3_files()
    files["MainActivity.kt"] = files["MainActivity.kt"] + (
        '\n    private var autoReloginDisabledState by mutableStateOf<Boolean?>(false)\n'
        '\n    private fun clearCircuitBreaker() = Unit\n')
    problems = p3_single_switch_ui_violations(files)
    assert any("clearCircuitBreaker" in p for p in problems), problems
    assert any("autoReloginDisabledState" in p for p in problems), problems


def test_P3守门能抓到界面不再订阅实时账本():
    """红证明（#91 / H3 + #120 评审 B3）：**只**删掉订阅那一行，不替换任何其它符号，必须红。

    旧版红证明顺手把 `DutyRuntimeNotifier` 也替换掉了，而 `DutyRuntimeNotifier` 是
    `syncDutyRuntimeNotifier` 的子串 —— 判据与红证明各测一半，合起来什么都证明不了。
    这里保留 `stateStore.syncDutyRuntimeNotifier()` 一行不动：只要判据退化成子串匹配，
    这条就会绿，红证明也就失效了。

    另外保留 `stateStore.dutyRuntimeLive.value`（非订阅形态）不动 —— 判据若只按
    `stateStore.dutyRuntimeLive` 子串匹配，删掉唯一的 collectAsState 之后仍会命中它，
    这条红证明同样会绿。
    """
    files = _p3_files()
    activity = files["MainActivity.kt"]
    line = "val dutyLedger by stateStore.dutyRuntimeLive.collectAsState()"
    assert line in activity, "锚点失效：找不到实时账本订阅那一行"
    patched = activity.replace(line, "", 1)
    assert patched != activity, "坏样本没注入进去"
    # 不替换任何其它符号：一次性对齐调用与非订阅形态的 .value 必须原样留着
    # （它们正是旧判据的逃生门）。
    assert "syncDutyRuntimeNotifier" in patched
    assert "stateStore.dutyRuntimeLive.value" in patched, "逃生门样本被一起删掉了，红证明失去意义"
    files["MainActivity.kt"] = patched
    problems = p3_single_switch_ui_violations(files)
    assert any("dutyRuntimeLive" in p for p in problems), problems


def test_P3守门能抓到实时账本被拆成两处订阅():
    """红证明的另一半（#120 评审 M4）：hero 与今日区块各订阅一次也必须红。

    只钉「有 collectAsState」的话，把单一来源拆回两处订阅仍然全绿 —— 而那样账本更新
    只会驱动其中一处重组，另一处永远慢一拍。这条把「只有一次订阅」也钉死。
    """
    files = _p3_files()
    activity = files["MainActivity.kt"]
    extra = (
        "\n    @Composable\n"
        "    private fun SecondLedgerReader() {\n"
        "        val again by stateStore.dutyRuntimeLive.collectAsState()\n"
        "        Text(again.toString())\n"
        "    }\n"
    )
    files["MainActivity.kt"] = activity + extra
    problems = p3_single_switch_ui_violations(files)
    assert any("订阅了 2 次" in p for p in problems), problems


def test_P3守门能抓到回到前台不处理ON_RESUME():
    files = _p3_files()
    files["MainActivity.kt"] = files["MainActivity.kt"].replace("ON_RESUME", "ON_PAUSE")
    problems = p3_single_switch_ui_violations(files)
    assert any("ON_RESUME" in p for p in problems), problems


def test_P3守门能抓到登录成功判据退化成打开过登录页():
    files = _p3_files()
    files["MainActivity.kt"] = files["MainActivity.kt"].replace(
        "loginLandedOnJwc", "openedLoginPage").replace("JwcUrl.isJwcUrl", "UrlWasOpened")
    problems = p3_single_switch_ui_violations(files)
    assert any("loginLandedOnJwc" in p or "isJwcUrl" in p for p in problems), problems


def test_P3守门能抓到死熔断方法被写回():
    for name in ("Seams.kt", "DataStoreStateStore.kt", "SessionRecoveryCoordinator.kt"):
        files = _p3_files()
        files[name] = files[name] + (
            "\n    suspend fun setAutoReloginDisabled(disabled: Boolean) {}\n"
            "\n    suspend fun isAutoReloginDisabled(): Boolean = false\n")
        problems = p3_single_switch_ui_violations(files)
        assert any("setAutoReloginDisabled" in p for p in problems), (name, problems)


def test_P3守门对真实源码不误报():
    """反证的另一半：拦在真源码上必须全绿，否则上面那些红证明只是「恒红」。"""
    assert p3_single_switch_ui_violations(_p3_files()) == []


# ---------------------------------------------------------------------------
# 2026-12-02 复盘补门：禁止对带透明度的颜色再调用 .copy(alpha = ...)
# ---------------------------------------------------------------------------

# 两种声明形态都要认：
#   1. 旧式常量 `val AccentSoft = Color(0x17D84B47)`；
#   2. #312 起语义色板里的构造参数 `val accentSoft: Color = Color(0x33D84B47)`。
# 漏了第二种，色板搬进 data class 之后这条守门会静默退化成「没有半透明 token」。
_TRANSLUCENT_VAL_RE = re.compile(
    r"\bval\s+([A-Za-z_][A-Za-z0-9_]*)\s*(?::\s*Color\s*)?=\s*"
    r"Color\(\s*0x([0-9A-Fa-f]{2})[0-9A-Fa-f]{6}\s*\)"
)
# 语义色板的两套值是 `AppPalette(...)` 的具名实参（`cardLine = Color(0x..)`），
# 不是 `val` 声明。只在含 `data class AppPalette` 的文件里按具名实参提取，
# 避免把任意页面里同名的局部变量也算成色板 token。
_TRANSLUCENT_ARG_RE = re.compile(
    r"\b([A-Za-z_][A-Za-z0-9_]*)\s*=\s*"
    r"Color\(\s*0x([0-9A-Fa-f]{2})[0-9A-Fa-f]{6}\s*\)"
)
_TRANSLUCENT_LITERAL_COPY_RE = re.compile(
    r"Color\(\s*0x(?!(?:FF|ff))[0-9A-Fa-f]{8}\s*\)\s*\.\s*copy\s*\("
)


def translucent_color_tokens(files: dict[str, str]) -> set[str]:
    """从源码里提取所有自带非 FF 透明度的 Color 常量名（如 AccentSoft、CardLine）。"""
    tokens: set[str] = set()

    def collect(name: str, alpha_hex: str) -> None:
        if alpha_hex.upper() == "FF":
            return
        tokens.add(name)
        # 色板字段是小写 camelCase，门面属性是 PascalCase：
        # 两边都收进集合，`SwunColors.AccentSoft.copy` 才不会漏。
        tokens.add(name[:1].upper() + name[1:])

    for text in files.values():
        code = strip_comments(text)
        for name, alpha_hex in _TRANSLUCENT_VAL_RE.findall(code):
            collect(name, alpha_hex)
        if "data class AppPalette" in code:
            for name, alpha_hex in _TRANSLUCENT_ARG_RE.findall(code):
                collect(name, alpha_hex)
    return tokens


def translucent_color_copy_violations(files: dict[str, str]) -> list[str]:
    """Compose Color.copy(alpha = ...) 会替换而非乘算原 alpha，容易把淡色变成浓条。"""
    tokens = translucent_color_tokens(files)
    token_re = (
        re.compile(
            r"(?:\b[A-Z][A-Za-z0-9_]*\.)?\b(" + "|".join(sorted(map(re.escape, tokens))) + r")\b\s*\.\s*copy\s*\("
        )
        if tokens
        else None
    )
    problems: list[str] = []
    for rel, text in sorted(files.items()):
        code = strip_comments(text)
        if token_re is not None:
            for m in token_re.finditer(code):
                line = code.count("\n", 0, m.start()) + 1
                problems.append(
                    "%s:%d: 对半透明颜色 %s 调用 .copy(...) 会覆盖原透明度；请从纯色派生（如 Accent.copy(alpha = ...)）"
                    % (rel, line, m.group(1))
                )
        for m in _TRANSLUCENT_LITERAL_COPY_RE.finditer(code):
            line = code.count("\n", 0, m.start()) + 1
            problems.append(
                "%s:%d: 对非纯色 Color 字面量调用 .copy(...) 会覆盖原透明度" % (rel, line)
            )
    return problems


def _app_main_kt_files() -> dict[str, str]:
    app_main = ANDROID / "app" / "src" / "main" / "kotlin"
    return {
        p.relative_to(REPO).as_posix(): p.read_text(encoding="utf-8", errors="replace")
        for p in iter_sources(app_main)
    }


def test_源码没有对半透明颜色调用copy_alpha():
    files = _app_main_kt_files()
    tokens = translucent_color_tokens(files)
    assert {"AccentSoft", "CardLine"} <= tokens, "没扫到已知半透明颜色常量：%r" % (tokens,)
    # 色板搬进 data class 之后，名字来自构造参数；两种大小写形态都要在集合里，
    # 否则门面调用 `SwunColors.AccentSoft.copy(...)` 会漏判。
    assert {"accentSoft", "cardLine"} <= tokens, "没扫到色板里的半透明字段：%r" % (tokens,)
    assert translucent_color_copy_violations(files) == []


def test_守门能抓到对AccentSoft调用copy_alpha():
    files = _app_main_kt_files()
    key = next(k for k in files if k.endswith("/OnboardScreen.kt"))
    onboard = files[key]
    drifted = onboard.replace("SwunColors.Accent.copy(alpha = 0.04f)", "SwunColors.AccentSoft.copy(alpha = 0.45f)", 1)
    assert drifted != onboard, "坏样本没有改到任何字符"
    files[key] = drifted
    problems = translucent_color_copy_violations(files)
    assert any("AccentSoft" in p for p in problems), problems


def test_守门能抓到直接对半透明Color字面量调用copy_alpha():
    files = _app_main_kt_files()
    key = next(k for k in files if k.endswith("/OnboardScreen.kt"))
    files[key] = files[key].replace(
        "SwunColors.Accent.copy(alpha = 0.04f)",
        "androidx.compose.ui.graphics.Color(0x17D84B47).copy(alpha = 0.45f)",
        1,
    )
    problems = translucent_color_copy_violations(files)
    assert any("Color 字面量" in p for p in problems), problems


def test_守门放过纯色调用copy_alpha():
    files = {
        "SwunColors.kt": "object SwunColors {\n    val Accent = Color(0xFFD84B47)\n    val AccentSoft = Color(0x17D84B47)\n}\n",
        "Demo.kt": "val c = SwunColors.Accent.copy(alpha = 0.04f)\n",
    }
    assert translucent_color_copy_violations(files) == []


# ---------------------------------------------------------------------------
# #144 / #214：VerifiedLogin 准入、选择性清 Cookie、登录落地事务
# ---------------------------------------------------------------------------
#
# #214 把前台登录提交收进 LoginTransaction 之后，守门不再钉 Activity 里那 7 个
# 可变标记，而是钉两层边界：
#   1. Activity 只建一次事务、调用一次，再把结果映射成登录页 / 首页状态；
#      凭据、暂存与课表缓存的写序全部归事务；
#   2. 事务保持固定顺序（早间同步 → 首登准入 → 存凭据 → 提交暂存 → 存缓存）
#      与唯一回滚出口（回滚凭据 + 清业务会话，NonCancellable）。
#
# 每条断言都配一条注入坏样本的红证明；只改断言让它变绿不算迁移。

def _read_android(rel: str) -> str:
    path = ANDROID / rel
    assert path.is_file(), "找不到 " + rel
    return path.read_text(encoding="utf-8")


def _read_core(rel: str) -> str:
    path = ANDROID / rel
    assert path.is_file(), "找不到 " + rel
    return path.read_text(encoding="utf-8")


def _verified_login_args(
    activity: str | None = None,
    vault: str | None = None,
    prefs: str | None = None,
    presentation: str | None = None,
    probe: str | None = None,
    transaction: str | None = None,
    adapters: str | None = None,
    screen: str | None = None,
) -> tuple[str, str, str, str, str, str, str, str]:
    return (
        activity if activity is not None else _read_android("app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt"),
        vault if vault is not None else _read_android("app/src/main/kotlin/edu/swun/aci/app/cred/CredentialVault.kt"),
        prefs if prefs is not None else _read_android("app/src/main/kotlin/edu/swun/aci/app/ui/app/UiPreferences.kt"),
        presentation if presentation is not None else _read_android(
            "app/src/main/kotlin/edu/swun/aci/app/ui/app/LoginEntryPresentation.kt"
        ),
        probe if probe is not None else _read_android("app/src/main/kotlin/edu/swun/aci/app/web/OffscreenWebViewProbe.kt"),
        transaction if transaction is not None else _read_core(
            "core-signer/src/main/kotlin/edu/swun/aci/signer/LoginTransaction.kt"
        ),
        adapters if adapters is not None else _read_android(
            "app/src/main/kotlin/edu/swun/aci/app/data/LoginTransactionAdapters.kt"
        ),
        screen if screen is not None else _read_android(
            "app/src/main/kotlin/edu/swun/aci/app/ui/app/LoginEntryScreen.kt"
        ),
    )


# #214 删掉的事务标记。`fetchInterrupted` 只允许以结果字段（`result.fetchInterrupted`）
# 出现，不允许再变回 Activity 自己的可变状态。
LEGACY_LOGIN_FLAGS = (
    "sessionCommitted",
    "credentialReplaced",
    "restoreFailed",
    "priorCredential",
    "scrubOutcome",
    "finalizeFailure",
    "fetchInterrupted",
)


def verified_login_problems(
    activity: str,
    vault: str,
    prefs: str,
    presentation: str,
    probe: str,
    transaction: str,
    adapters: str,
    screen: str,
) -> list[str]:
    """首登放行、失败分流、Cookie 清理与登录落地事务必须接在源码上。"""
    problems: list[str] = []
    activity_code = strip_comments(activity)
    vault_code = strip_comments(vault)
    prefs_code = strip_comments(prefs)
    presentation_code = strip_comments(presentation)
    probe_code = strip_comments(probe)
    transaction_code = strip_comments(transaction)
    adapters_code = strip_comments(adapters)
    screen_code = strip_comments(screen)

    # ------------------------------------------------------------ 仍然适用的 App 契约
    if "var loginVerified" not in prefs_code:
        problems.append("UiPreferences 没有 loginVerified：只看凭据文件会把空首页放出来")
    if "LoginPolicy.admitsHome" not in activity_code:
        problems.append("启动没有走 LoginPolicy.admitsHome")
    if "VerifiedLoginGate.ledgerHomeFailure" not in activity_code or "ledger.sync.lastSyncFailure" not in activity_code:
        problems.append("已验证用户的后台同步失败没有进首页失败卡片")
    if "SyncFailureRoute.STAY_ON_HOME_WITH_CARD" not in activity_code:
        problems.append("已验证用户的非密码失败没有留在首页卡片")
    if "LoginPolicy.routeAfterFailure" not in activity_code:
        problems.append("同步失败没有走 LoginPolicy.routeAfterFailure")
    if "clearAuthSessionPreservingRushi" not in activity_code:
        problems.append("宿主没有保留选择性清理业务会话 Cookie 的能力")
    if "SessionHygiene.plan" not in activity_code:
        problems.append("退出登录清理没有走 SessionHygiene")
    if "SessionHygiene.Reason.LOGOUT" not in activity_code:
        problems.append("退出登录没有走 LOGOUT 清理计划")
    if ".removeAllCookies(" in activity_code:
        problems.append("出现了 removeAllCookies：瑞数通行证会被一起清掉")
    if "KeysetRecovery().run" not in vault_code:
        problems.append("CredentialVault 没有在主密钥损坏时重建并重试")

    # ------------------------------------------------------------ Activity：只调用事务
    for flag in LEGACY_LOGIN_FLAGS:
        declared = re.search(r"\bvar\s+" + flag + r"\b", activity_code)
        assigned = re.search(r"\b" + flag + r"\s*=(?!=)", activity_code)
        if declared or assigned:
            problems.append("MainActivity 仍持有事务标记 " + flag + "：登录顺序应归 LoginTransaction")
    if "LoginTransaction(" not in activity_code or ".run(" not in activity_code:
        problems.append("Activity 没有构建并调用一次 LoginTransaction")
    # 只守登录提交这条链。手工「保存凭据」是另一条独立入口（它不跑登录同步），
    # 把整份 Activity 的 vault.save 都判红会把那个入口一起误伤。
    login_scope = "".join(
        _function_body(activity_code, signature)
        for signature in (
            "private fun submitLogin(",
            "private suspend fun applyLoginCommitted(",
            "private fun applyLoginFailed(",
            "private fun applyLoginRolledBack(",
            "private fun applyLoginUnexpected(",
        )
    )
    for direct_write in ("vault.save(", "staging.commitTo(", "semesterCache.save("):
        if direct_write in login_scope:
            problems.append(
                "登录提交链仍然直接调用 " + direct_write + "：凭据、暂存与课表缓存的写序应归事务")
    # 只锚「把清会话回调交给事务」这件事，不锁 lambda 花括号两侧的空格（标准 #10）。
    if "SessionScrubber{clearAuthCookiesPreservingRushi()}" not in _compact(activity_code):
        problems.append("Activity 没有把 clearAuthCookiesPreservingRushi 作为 SessionScrubber 交给事务")
    for branch in (
        "LoginTransactionResult.Committed",
        "LoginTransactionResult.Failed",
        "LoginTransactionResult.RolledBack",
        "LoginTransactionResult.Unexpected",
    ):
        if branch not in activity_code:
            problems.append("Activity 缺少登录结果分支 " + branch.rsplit(".", 1)[-1])
    if "LoginFailureMapper.unexpected" not in activity_code:
        problems.append("非预期异常没有走 LoginFailureMapper.unexpected")
    if "abortBeforeSync(" not in activity_code:
        problems.append("Cookie 残留与回滚失败没有走 abortBeforeSync")
    if "前台登录同步中断（" not in activity_code:
        problems.append("未预期失败没有补记「前台登录同步中断」日志")
    if "前台登录同步成功：第 " not in activity_code:
        problems.append("成功路径没有写「前台登录同步成功：第 N 周」")
    if "课表同步完成" not in activity_code:
        problems.append("成功路径没有提示「课表同步完成」")
    if "身份信息没取到（" not in activity_code:
        problems.append("身份补拉失败没有保留旧日志")
    if "课程学分补拉失败（" not in activity_code:
        problems.append("学分补拉失败没有保留旧日志")
    if "本地状态损坏" not in activity_code:
        problems.append("本地状态损坏没有走专用失败文案")
    if "RuntimeLedgerRecorder.onMorningSyncSucceeded" not in activity_code:
        problems.append("提交成功后没有清账本失败记录")
    if "LoginProgressAdapter" not in activity_code:
        problems.append("登录阶段没有接到 LoginProgressAdapter")
    if "result.messageOnly" not in activity_code:
        problems.append("Failed 的 messageOnly 没有被宿主消费：凭据保存失败会多出一行空标题")

    submit = _function_body(activity_code, "private fun submitLogin(")
    if not submit:
        problems.append("找不到 submitLogin")
    else:
        compact_submit = _compact(submit)
        finally_at = _outer_finally_at(compact_submit)
        destroy_at = compact_submit.find("probe.destroy()")
        if finally_at < 0 or destroy_at < 0 or destroy_at < finally_at:
            problems.append("submitLogin 没有在 finally 里销毁 probe")
        if "foregroundProbe=null" not in compact_submit:
            problems.append("submitLogin 没有在收尾释放 foregroundProbe")
        if "LoginTransaction(" not in submit:
            problems.append("submitLogin 没有构建 LoginTransaction")
        # 换号清理已从 Committed 收尾移进提交序列（LoginCommitHook）；它必须仍由宿主提供，
        # 且真的清了课程元数据，否则换号会把旧账号学分带进新账号。
        if "LoginCommitHook" not in submit:
            problems.append("Activity 没有把换号清理交给 LoginCommitHook")
        elif "courseMetaStore.clear()" not in submit:
            problems.append("换号清理没有随 LoginCommitHook 执行")

    committed = _function_body(activity_code, "private suspend fun applyLoginCommitted(")
    if not committed:
        problems.append("找不到 applyLoginCommitted：Committed 结果的宿主动作没有独立出口")
    else:
        meta_at = committed.find("refreshCourseMeta(")
        verified_at = committed.find("uiPrefs.loginVerified = true")
        if verified_at < 0 or meta_at < 0 or verified_at > meta_at:
            problems.append("uiPrefs.loginVerified = true 写在 refreshCourseMeta 之后，学分拉取失败会留下未验证")
        # 提交后损坏仍归宿主：补学分 / 清失败记录的 CorruptionException 必须记下来。
        if 'recordCorruption("同步成功后补学分"' not in committed:
            problems.append("提交后补学分损坏没有调用 recordCorruption")
        if 'recordCorruption("同步成功后清失败记录"' not in committed:
            problems.append("提交后清失败记录损坏没有调用 recordCorruption")
        if committed.count("catch (e: CorruptionException)") < 2:
            problems.append("applyLoginCommitted 的 CorruptionException 分支少于两处")

    # ------------------------------------------------------------ 事务：固定顺序与唯一回滚
    morning_at = transaction_code.find("morningSync()")
    ready_at = transaction_code.find("firstLoginReady(")
    save_at = transaction_code.find("vault.save(username, password)")
    commit_at = transaction_code.find("commitTo(")
    cache_at = transaction_code.find("semesterCache.save(")
    if (
        morning_at < 0 or ready_at < 0 or save_at < 0 or commit_at < 0 or cache_at < 0
        or not (morning_at < ready_at < save_at < commit_at < cache_at)
    ):
        problems.append(
            "LoginTransaction 顺序不是 早间同步 → 首登准入 → 存凭据 → 提交暂存 → 保存整学期缓存")
    if "LoginPolicy.baselineSnapshotForSync" not in transaction_code:
        problems.append("事务没有先按提交模式隔离旧缓存基线")
    if "cached = baseline" not in transaction_code:
        problems.append("整学期 plan 没有用 baseline，换号仍会并入旧课表")
    if "LoginPolicy.unreadySemesterKind" not in transaction_code:
        problems.append("整学期失败周没有保留瑞数拦截")
    if "LoginPolicy.routeAfterFailure" not in transaction_code:
        problems.append("事务失败没有走 routeAfterFailure")
    if "return LoginTransactionResult.Committed(" not in transaction_code:
        problems.append("事务没有在提交后直接返回 Committed")
    hook_at = transaction_code.find("commitHook.beforeCommit()")
    committed_return_at = transaction_code.find("return LoginTransactionResult.Committed(")
    if (
        hook_at < 0 or cache_at < 0 or committed_return_at < 0
        or not (cache_at < hook_at < committed_return_at)
    ):
        problems.append("事务没有在保存整学期缓存之后、返回 Committed 之前执行 commitHook")
    residual_at = transaction_code.find("is CookieClearOutcome.Residual ->")
    if residual_at < 0 or morning_at < 0 or residual_at > morning_at:
        problems.append("同步前 Cookie 残留没有在早间同步之前中止")
    if "登录前业务会话没有清干净：" not in transaction_code:
        problems.append("同步前 Cookie 残留没有保留旧日志")
    if "未提交退出时业务会话 Cookie 仍有残留：" not in transaction_code:
        problems.append("未提交退出 Cookie 残留没有保留旧日志")

    # 只要求「每条断言都在某个 check(...) 里」，不锁布尔条件的排列顺序（标准 #10）。
    hygiene_checks = "".join(re.findall(r"check\([^()]*hygiene[^()]*\)", transaction_code))
    if any(
        token not in hygiene_checks
        for token in (
            "hygiene.preserveRushiGate",
            "!hygiene.removeAllCookies",
            "hygiene.clearAuthSessionCookies",
        )
    ):
        problems.append("事务没有断言只清业务会话、保留瑞数通行证")
    if any(
        token not in hygiene_checks
        for token in ("!hygiene.clearDerivedCaches", "!hygiene.clearStoredCredential")
    ):
        problems.append("事务没有断言登录提交不清派生缓存与已存凭据")

    rollback_fn = _function_body(transaction_code, "private suspend fun finishUncommitted(")
    if not rollback_fn:
        problems.append("找不到 finishUncommitted：未提交退出没有统一回滚出口")
    else:
        compact_rollback = _compact(rollback_fn)
        if "if(credentialReplaced)" not in compact_rollback:
            problems.append("未提交退出没有在替换过凭据时回滚")
        if "vault.save(prior.username,prior.password)" not in compact_rollback:
            problems.append("未提交退出没有把旧凭据写回")
        # 接受两种等价写法：直接把返回值放进 if，或先 val 存下来再判。
        checked_rollback = (
            "if(!vault.save(prior.username,prior.password))" in compact_rollback
            or re.search(
                r"val[a-zA-Z_]\w*=vault\.save\(prior\.username,prior\.password\);?if\(![a-zA-Z_]\w*\)",
                compact_rollback,
            )
            is not None
        )
        if not checked_rollback:
            problems.append("回滚旧凭据没有检查 vault.save 的返回值")
        if "vault.clear()" not in compact_rollback:
            problems.append("回滚写回失败没有清掉本机密码")
        # 只认回滚分支自己的上下文。清会话那段也必须保留一个 NonCancellable，
        # 所以不能对整个函数做子串判断，否则「回滚被挪出 NonCancellable」抓不到。
        creds_at = compact_rollback.find("if(credentialReplaced)")
        rollback_context = compact_rollback[:creds_at] if creds_at >= 0 else ""
        if "withContext(NonCancellable+Dispatchers.IO)" not in rollback_context:
            problems.append("回滚没有在 NonCancellable + Dispatchers.IO 下完成，取消路径会漏清")
        if "scrubber.clearAuthSessionPreservingRushi()" not in compact_rollback:
            problems.append("未提交退出没有清业务会话并接住结果")

    # ------------------------------------------------------------ 平台 adapter 与登录页
    if "PHASE_AUTHENTICATING" not in adapters_code or "PHASE_SEMESTER" not in adapters_code:
        problems.append("登录阶段 adapter 没有接上「登录中 / 正在拉取本学期课表」")
    if "RecentRunLogStore.append(" not in adapters_code:
        problems.append("运行日志 adapter 没有接到 RecentRunLogStore")
    if "SemesterCacheLoad.Corrupt" not in adapters_code:
        problems.append("整学期缓存 adapter 没有把 CorruptionException 转成 Corrupt")
    if "正在拉取本学期课表" not in presentation_code or "登录中" not in presentation_code:
        problems.append("登录阶段文案不在 LoginEntryPresentation")
    if "前往官方页面完成验证" not in presentation_code:
        problems.append("官方校验入口文案丢了")
    if "!shownTitle.isNullOrBlank()" not in screen_code:
        problems.append("登录页仍把空标题当有标题渲染：凭据保存失败会多出一行空白")
    if "!shownHint.isNullOrBlank()" not in screen_code:
        problems.append("登录页仍把空提示当有提示渲染：凭据保存失败会多出一行空白")

    # ------------------------------------------------------------ 离屏探针的离线清理契约
    cookie_fn = _function_body(probe_code, "suspend fun ensureCreatedForCookieClear(")
    if "JwcUrl.JWC_MOBILE_ENTRY" not in cookie_fn or "about:blank" in cookie_fn:
        problems.append("清 Cookie 前没有先打开教务域，localStorage 里的 EM_TOKEN 清不到")
    if "interceptCookieClearOrigin = true" not in cookie_fn:
        problems.append(
            "ensureCreatedForCookieClear 没有打开 interceptCookieClearOrigin，清票据前会打到真网络")
    warm_fn = _function_body(probe_code, "suspend fun ensureCreatedAndWarmed(")
    if (
        "shouldInterceptRequest" not in warm_fn
        or "JwcUrl.JWC_MOBILE_ENTRY" not in warm_fn
        or "JwcUrl.JWC_HOST" not in warm_fn
    ):
        problems.append("离线清票据没有用 shouldInterceptRequest 把教务入口挡在本地")
    if "if (SessionCookiePlan.shouldClearLocalStorage(currentUrl))" not in probe_code:
        problems.append("localStorage 清理被跳过")
    clear_fn = _function_body(probe_code, "private suspend fun clearBusinessCookiesOnly(")
    recover_at = [
        clear_fn.find("!SessionCookiePlan.shouldClearLocalStorage(view.url)"),
        clear_fn.find("interceptCookieClearOrigin = true"),
        clear_fn.find(
            "loadAndAwait(view, JwcUrl.JWC_MOBILE_ENTRY, expectedHostOnly = true)"
        ),
        clear_fn.find("localStorage.removeItem"),
    ]
    if any(item < 0 for item in recover_at) or recover_at != sorted(recover_at):
        problems.append(
            "clearBusinessCookiesOnly 没有在删除 EM_TOKEN 之前把教务域外页面拉回离线教务入口")
    finished_fn = _function_body(probe_code, "override fun onPageFinished(")
    if "pageDoneExpectedHost" not in finished_fn:
        problems.append("onPageFinished 没有按 pageDoneExpectedHost 丢掉教务域外的过期回调")
    if "loadAndAwait(view, JwcUrl.JWC_MOBILE_ENTRY, expectedHostOnly = true)" not in clear_fn:
        problems.append("clearBusinessCookiesOnly 拉回教务入口时没有要求 expectedHostOnly = true")
    if "SessionCookiePlan.finishClearOutcome(" not in clear_fn:
        problems.append("EM_TOKEN 未确认清掉时仍可能报 CookieClearOutcome.Clean")
    if 'unquoteJsString(removed) == "ok"' not in clear_fn:
        problems.append("removeItem 的回传没有核对成 ok，未验证的清理会被当成成功")
    return problems


def test_首登准入与登录落地接在源码上():
    problems = verified_login_problems(*_verified_login_args())
    assert problems == [], "\n".join(problems)


def test_守门能抓到启动只看凭据文件():
    activity = _read_android("app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt")
    drifted = activity.replace("LoginPolicy.admitsHome", "ignoredGate")
    assert drifted != activity, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("admitsHome" in p for p in problems), problems


def test_守门能抓到凭据库不再重建坏Keyset():
    vault = _read_android("app/src/main/kotlin/edu/swun/aci/app/cred/CredentialVault.kt")
    drifted = vault.replace("KeysetRecovery().run", "brokenRecovery")
    assert drifted != vault, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(vault=drifted))
    assert any("Keyset" in p or "主密钥" in p for p in problems), problems


def test_守门能抓到登录流程调用removeAllCookies():
    activity = _read_android("app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt")
    drifted = activity.replace(
        "probe.clearAuthSessionPreservingRushi()",
        "probe.clearAuthSessionPreservingRushi(); cookieManager.removeAllCookies(null)",
        1,
    )
    assert drifted != activity, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("removeAllCookies" in p for p in problems), problems


def test_守门能抓到Activity重新持有每一个事务标记():
    activity = _read_android("app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt")
    anchor = "private fun submitLogin(username: String, password: String) {\n        if (syncing) return"
    assert anchor in activity
    for flag in LEGACY_LOGIN_FLAGS:
        drifted = activity.replace(anchor, anchor + "\n        var " + flag + " = false", 1)
        assert drifted != activity, "坏样本没有改到任何字符：" + flag
        problems = verified_login_problems(*_verified_login_args(activity=drifted))
        assert any(flag in p for p in problems), (flag, problems)


def test_守门能抓到Activity直接写凭据():
    activity = _read_android("app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt")
    drifted = activity.replace(
        "private fun submitLogin(username: String, password: String) {\n        if (syncing) return",
        "private fun submitLogin(username: String, password: String) {\n        if (syncing) return\n        vault.save(username, password)",
        1,
    )
    assert drifted != activity, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("vault.save" in p for p in problems), problems


def test_守门能抓到Activity直接提交暂存():
    activity = _read_android("app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt")
    drifted = activity.replace(
        "private fun submitLogin(username: String, password: String) {\n        if (syncing) return",
        "private fun submitLogin(username: String, password: String) {\n        if (syncing) return\n        staging.commitTo(stateStore)",
        1,
    )
    assert drifted != activity, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("staging.commitTo" in p for p in problems), problems


def test_守门能抓到Activity直接保存课表缓存():
    activity = _read_android("app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt")
    drifted = activity.replace(
        "private fun submitLogin(username: String, password: String) {\n        if (syncing) return",
        "private fun submitLogin(username: String, password: String) {\n        if (syncing) return\n        semesterCache.save(null, \"\", 1, 0L, false)",
        1,
    )
    assert drifted != activity, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("semesterCache.save" in p for p in problems), problems


def test_守门能抓到Transaction把凭据保存提前到放行判断之前():
    transaction = _read_core("core-signer/src/main/kotlin/edu/swun/aci/signer/LoginTransaction.kt")
    needle = "LoginPolicy.firstLoginReady("
    assert transaction.count(needle) == 1, "坏样本锚点不唯一"
    drifted = transaction.replace(
        needle,
        "vault.save(username, password)\n                " + needle,
        1,
    )
    assert drifted != transaction
    problems = verified_login_problems(*_verified_login_args(transaction=drifted))
    assert any("顺序" in p for p in problems), problems


def test_守门能抓到Transaction提前提交暂存():
    transaction = _read_core("core-signer/src/main/kotlin/edu/swun/aci/signer/LoginTransaction.kt")
    needle = "val saved = withContext(Dispatchers.IO) { vault.save(username, password) }"
    assert transaction.count(needle) == 1, "坏样本锚点不唯一"
    drifted = transaction.replace(needle, "staging.commitTo(stateStore)\n            " + needle, 1)
    assert drifted != transaction
    problems = verified_login_problems(*_verified_login_args(transaction=drifted))
    assert any("顺序" in p for p in problems), problems


def test_守门能抓到Transaction删掉旧凭据回滚():
    transaction = _read_core("core-signer/src/main/kotlin/edu/swun/aci/signer/LoginTransaction.kt")
    needle = "} else if (!vault.save(prior.username, prior.password)) {"
    assert needle in transaction, "坏样本没有改到任何字符"
    drifted = transaction.replace(needle, "} else if (false) {", 1)
    assert drifted != transaction
    problems = verified_login_problems(*_verified_login_args(transaction=drifted))
    assert any("旧凭据写回" in p or "返回值" in p for p in problems), problems


def test_守门能抓到Transaction未提交退出不回滚凭据():
    transaction = _read_core("core-signer/src/main/kotlin/edu/swun/aci/signer/LoginTransaction.kt")
    needle = """            if (credentialReplaced) {
                val prior = priorCredential
                if (prior == null) {
                    vault.clear()
                } else if (!vault.save(prior.username, prior.password)) {
                    vault.clear()
                    restoreFailed = true
                }
            }"""
    assert needle in transaction, "坏样本没有改到任何字符"
    drifted = transaction.replace(needle, "            Unit", 1)
    assert drifted != transaction
    problems = verified_login_problems(*_verified_login_args(transaction=drifted))
    assert any("旧凭据写回" in p or "回滚" in p or "本机密码" in p for p in problems), problems


def test_守门能抓到Transaction回滚没在NonCancellable下():
    transaction = _read_core("core-signer/src/main/kotlin/edu/swun/aci/signer/LoginTransaction.kt")
    needle = "withContext(NonCancellable + Dispatchers.IO) {"
    assert needle in transaction, "坏样本没有改到任何字符"
    drifted = transaction.replace(needle, "withContext(kotlinx.coroutines.Dispatchers.IO) {", 1)
    assert drifted != transaction
    problems = verified_login_problems(*_verified_login_args(transaction=drifted))
    assert any("NonCancellable" in p for p in problems), problems


def test_守门能抓到Transaction未提交退出不清业务会话():
    transaction = _read_core("core-signer/src/main/kotlin/edu/swun/aci/signer/LoginTransaction.kt")
    rollback_at = transaction.find("private suspend fun finishUncommitted(")
    assert rollback_at >= 0
    needle = "scrubber.clearAuthSessionPreservingRushi()"
    assert needle in transaction[rollback_at:], "回滚出口里找不到清会话调用"
    before = transaction[:rollback_at]
    after = transaction[rollback_at:].replace(needle, "scrubber.noop()", 1)
    drifted = before + after
    assert drifted != transaction
    problems = verified_login_problems(*_verified_login_args(transaction=drifted))
    assert any("清业务会话" in p for p in problems), problems


def test_守门能抓到Transaction同步前残留没中止():
    transaction = _read_core("core-signer/src/main/kotlin/edu/swun/aci/signer/LoginTransaction.kt")
    needle = "is CookieClearOutcome.Residual ->"
    assert transaction.count(needle) == 1, "坏样本锚点不唯一"
    drifted = transaction.replace(needle, "else ->", 1)
    assert drifted != transaction
    problems = verified_login_problems(*_verified_login_args(transaction=drifted))
    assert any("Cookie 残留" in p for p in problems), problems


def test_守门能抓到Transaction未隔离旧学期基线():
    transaction = _read_core("core-signer/src/main/kotlin/edu/swun/aci/signer/LoginTransaction.kt")
    needle = "LoginPolicy.baselineSnapshotForSync"
    assert needle in transaction, "坏样本没有改到任何字符"
    drifted = transaction.replace(needle, "identityBaseline", 1)
    assert drifted != transaction
    problems = verified_login_problems(*_verified_login_args(transaction=drifted))
    assert any("baseline" in p or "旧缓存" in p for p in problems), problems


def test_守门能抓到登录阶段adapter没接课表阶段():
    adapters = _read_android("app/src/main/kotlin/edu/swun/aci/app/data/LoginTransactionAdapters.kt")
    drifted = adapters.replace("PHASE_SEMESTER", "PHASE_IGNORED", 1)
    assert drifted != adapters, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(adapters=drifted))
    assert any("登录阶段 adapter" in p for p in problems), problems


def test_守门能抓到整学期缓存损坏没转Corrupt():
    adapters = _read_android("app/src/main/kotlin/edu/swun/aci/app/data/LoginTransactionAdapters.kt")
    drifted = adapters.replace("SemesterCacheLoad.Corrupt", "SemesterCacheLoad.Absent", 1)
    assert drifted != adapters, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(adapters=drifted))
    assert any("Corrupt" in p for p in problems), problems


def test_守门能抓到登录标记写在学分拉取之后():
    activity = _read_android("app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt")
    line = "uiPrefs.loginVerified = true"
    assert activity.count(line) == 1, "坏样本锚点不唯一"
    removed = activity.replace(line, "pendingVerification = pendingVerification", 1)
    call = "refreshCourseMeta(transport,"
    assert call in removed
    drifted = removed.replace(
        call,
        call + "\n            " + line,
        1,
    )
    assert drifted != activity
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("loginVerified" in p for p in problems), problems


def test_守门能抓到换号清理没有交给提交钩子():
    activity = _read_android("app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt")
    drifted = activity.replace("LoginCommitHook", "LegacyCommitHook", 1)
    assert drifted != activity, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("LoginCommitHook" in p for p in problems), problems


def test_守门能抓到换号清理没有清课程元数据():
    activity = _read_android("app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt")
    needle = "withContext(Dispatchers.IO) { courseMetaStore.clear() }"
    assert activity.count(needle) == 1, "坏样本锚点不唯一"
    drifted = activity.replace(needle, "Unit", 1)
    assert drifted != activity, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("courseMetaStore" in p or "换号清理" in p for p in problems), problems


def test_守门能抓到成功没写同步成功日志():
    activity = _read_android("app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt")
    drifted = activity.replace("前台登录同步成功：第 ", "同步好了：第 ", 1)
    assert drifted != activity, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("前台登录同步成功" in p for p in problems), problems


def test_守门能抓到登录页把空标题当有标题():
    screen = _read_android("app/src/main/kotlin/edu/swun/aci/app/ui/app/LoginEntryScreen.kt")
    drifted = screen.replace("!shownTitle.isNullOrBlank()", "shownTitle != null", 1)
    assert drifted != screen, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(screen=drifted))
    assert any("空标题" in p or "shownTitle" in p for p in problems), problems


def test_守门能抓到清Cookie前不拦截真网络():
    probe = _read_android("app/src/main/kotlin/edu/swun/aci/app/web/OffscreenWebViewProbe.kt")
    needle = "suspend fun ensureCreatedForCookieClear() {\n        interceptCookieClearOrigin = true\n"
    assert needle in probe, "坏样本没有改到任何字符"
    drifted = probe.replace(
        needle,
        "suspend fun ensureCreatedForCookieClear() {\n        val skipOfflineIntercept = false\n",
        1,
    )
    problems = verified_login_problems(*_verified_login_args(probe=drifted))
    assert any("interceptCookieClearOrigin" in p for p in problems), problems


def test_守门能抓到离线拦截没有挡住教务入口():
    probe = _read_android("app/src/main/kotlin/edu/swun/aci/app/web/OffscreenWebViewProbe.kt")
    needle = "shouldInterceptRequest"
    assert needle in probe, "坏样本没有改到任何字符"
    drifted = probe.replace(needle, "shouldIgnoreRequest", 1)
    problems = verified_login_problems(*_verified_login_args(probe=drifted))
    assert any("shouldInterceptRequest" in p for p in problems), problems


def test_守门能抓到教务域外清票据不拉回离线入口():
    probe = _read_android("app/src/main/kotlin/edu/swun/aci/app/web/OffscreenWebViewProbe.kt")
    needle = (
        "interceptCookieClearOrigin = true\n"
        "                loadAndAwait(view, JwcUrl.JWC_MOBILE_ENTRY, expectedHostOnly = true)"
    )
    assert needle in probe, "坏样本没有改到任何字符"
    drifted = probe.replace(needle, "interceptCookieClearOrigin = true\n                Unit", 1)
    problems = verified_login_problems(*_verified_login_args(probe=drifted))
    assert any("离线教务入口" in p or "EM_TOKEN" in p for p in problems), problems


def test_守门能抓到过期页面回调提前结束等待():
    probe = _read_android("app/src/main/kotlin/edu/swun/aci/app/web/OffscreenWebViewProbe.kt")
    needle = "val requiredHost = pageDoneExpectedHost"
    assert needle in probe, "坏样本没有改到任何字符"
    drifted = probe.replace(needle, "val requiredHost = null as String?", 1)
    problems = verified_login_problems(*_verified_login_args(probe=drifted))
    assert any("pageDoneExpectedHost" in p for p in problems), problems


def test_守门能抓到拉回教务入口不核对主机():
    probe = _read_android("app/src/main/kotlin/edu/swun/aci/app/web/OffscreenWebViewProbe.kt")
    needle = "loadAndAwait(view, JwcUrl.JWC_MOBILE_ENTRY, expectedHostOnly = true)"
    assert needle in probe, "坏样本没有改到任何字符"
    drifted = probe.replace(needle, "loadAndAwait(view, JwcUrl.JWC_MOBILE_ENTRY, expectedHostOnly = false)", 1)
    problems = verified_login_problems(*_verified_login_args(probe=drifted))
    assert any("expectedHostOnly" in p for p in problems), problems


def test_守门能抓到清Cookie停在空白页():
    probe = _read_android("app/src/main/kotlin/edu/swun/aci/app/web/OffscreenWebViewProbe.kt")
    drifted = probe.replace(
        "ensureCreatedAndWarmed(JwcUrl.JWC_MOBILE_ENTRY)",
        'ensureCreatedAndWarmed("about:blank")',
        1,
    )
    assert drifted != probe, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(probe=drifted))
    assert any("localStorage" in p or "教务域" in p for p in problems), problems


def test_守门能抓到跳过localStorage清理():
    probe = _read_android("app/src/main/kotlin/edu/swun/aci/app/web/OffscreenWebViewProbe.kt")
    drifted = probe.replace(
        "if (SessionCookiePlan.shouldClearLocalStorage(currentUrl))",
        "if (false)",
        1,
    )
    assert drifted != probe, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(probe=drifted))
    assert any("localStorage" in p for p in problems), problems


def test_守门能抓到EM_TOKEN删除结果不核对ok():
    probe = _read_android("app/src/main/kotlin/edu/swun/aci/app/web/OffscreenWebViewProbe.kt")
    drifted = probe.replace('unquoteJsString(removed) == "ok"', "true", 1)
    assert drifted != probe, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(probe=drifted))
    assert any("ok" in p for p in problems), problems


def test_守门能抓到EM_TOKEN失败仍报Clean():
    probe = _read_android("app/src/main/kotlin/edu/swun/aci/app/web/OffscreenWebViewProbe.kt")
    drifted = probe.replace("SessionCookiePlan.finishClearOutcome(", "ignoredFinish(", 1)
    assert drifted != probe, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(probe=drifted))
    assert any("Clean" in p or "EM_TOKEN" in p for p in problems), problems


# ---------------------------------------------------------------------------
# #210 / #214 登录落地：每个新增守门独立自证会红
# ---------------------------------------------------------------------------

def _drift(source: str, needle: str, replacement: str, count: int = 1) -> str:
    drifted = source.replace(needle, replacement, count)
    assert drifted != source, "坏样本没有改到任何字符：" + needle
    return drifted


def _activity_source() -> str:
    return _read_android("app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt")


def _transaction_source() -> str:
    return _read_core("core-signer/src/main/kotlin/edu/swun/aci/signer/LoginTransaction.kt")


def test_守门能抓到Activity缺少任一登录结果分支():
    activity = _activity_source()
    for branch in (
        "LoginTransactionResult.Committed",
        "LoginTransactionResult.Failed",
        "LoginTransactionResult.RolledBack",
        "LoginTransactionResult.Unexpected",
    ):
        drifted = activity.replace(branch, "__missing__")
        assert drifted != activity, "坏样本没有改到任何字符：" + branch
        problems = verified_login_problems(*_verified_login_args(activity=drifted))
        assert any("登录结果分支" in p for p in problems), (branch, problems)


def test_守门能抓到Activity没有构建事务():
    drifted = _drift(_activity_source(), "LoginTransaction(", "LegacyLogin(")
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("构建并调用" in p for p in problems), problems


def test_守门能抓到SessionScrubber没有接清会话回调():
    drifted = _drift(
        _activity_source(),
        "SessionScrubber { clearAuthCookiesPreservingRushi() }",
        "SessionScrubber { noop() }",
    )
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("SessionScrubber" in p for p in problems), problems


def test_守门接受SessionScrubber空格变化():
    """只锚回调名，不再锁 lambda 花括号两侧的空格（标准 #10）。"""
    activity = _activity_source()
    drifted = activity.replace(
        "SessionScrubber { clearAuthCookiesPreservingRushi() }",
        "SessionScrubber{clearAuthCookiesPreservingRushi()}",
        1,
    )
    assert drifted != activity, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert not any("SessionScrubber" in p for p in problems), problems


def test_守门能抓到登录阶段没有接LoginProgressAdapter():
    drifted = _drift(_activity_source(), "LoginProgressAdapter", "ProgressAdapter")
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("LoginProgressAdapter" in p for p in problems), problems


def test_守门能抓到messageOnly没有被宿主消费():
    drifted = _drift(_activity_source(), "result.messageOnly", "false")
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("messageOnly" in p for p in problems), problems


def test_守门能抓到提交后补学分损坏没有记录():
    drifted = _drift(
        _activity_source(),
        'recordCorruption("同步成功后补学分"',
        'logCorruption("同步成功后补学分"',
    )
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("recordCorruption" in p for p in problems), problems


def test_守门能抓到提交后清失败记录损坏没有记录():
    drifted = _drift(
        _activity_source(),
        'recordCorruption("同步成功后清失败记录"',
        'logCorruption("同步成功后清失败记录"',
    )
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("recordCorruption" in p for p in problems), problems


def test_守门能抓到非预期异常没有走映射():
    drifted = _drift(_activity_source(), "LoginFailureMapper.unexpected", "LoginFailureMapper.fallback")
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("LoginFailureMapper.unexpected" in p for p in problems), problems


def test_守门能抓到Cookie残留没有走中止():
    activity = _activity_source()
    drifted = activity.replace("abortBeforeSync(", "abortLogin(")
    assert drifted != activity, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("abortBeforeSync" in p for p in problems), problems


def test_守门能抓到未预期失败没有补记中断日志():
    activity = _activity_source()
    drifted = activity.replace("前台登录同步中断（", "前台登录同步中断:")
    assert drifted != activity, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("前台登录同步中断" in p for p in problems), problems


def test_守门能抓到身份补拉失败没有保留日志():
    drifted = _drift(_activity_source(), "身份信息没取到（", "身份信息没取到:")
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("身份补拉" in p for p in problems), problems


def test_守门能抓到学分补拉失败没有保留日志():
    drifted = _drift(_activity_source(), "课程学分补拉失败（", "课程学分补拉失败:")
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("学分补拉" in p for p in problems), problems


def test_守门能抓到成功没有提示课表同步完成():
    drifted = _drift(_activity_source(), "课表同步完成", "同步好了")
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("课表同步完成" in p for p in problems), problems


def test_守门能抓到本地状态损坏没有专用文案():
    activity = _activity_source()
    drifted = activity.replace("本地状态损坏", "本地故障")
    assert drifted != activity, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("本地状态损坏" in p for p in problems), problems


def test_守门能抓到提交成功没有清账本失败记录():
    drifted = _drift(
        _activity_source(),
        "RuntimeLedgerRecorder.onMorningSyncSucceeded",
        "LedgerRecorder.onMorningSyncSucceeded",
    )
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("账本失败记录" in p for p in problems), problems


def test_守门能抓到后台同步失败没有进首页卡片():
    activity = _activity_source()
    drifted = activity.replace("VerifiedLoginGate.ledgerHomeFailure", "legacyLedgerHome")
    drifted = drifted.replace("ledger.sync.lastSyncFailure", "ledger.sync.none")
    assert drifted != activity, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("首页失败卡片" in p for p in problems), problems


def test_守门能抓到已验证用户非密码失败没有留在首页():
    drifted = _drift(_activity_source(), "STAY_ON_HOME_WITH_CARD", "STAY_ON_HOME")
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("非密码失败" in p for p in problems), problems


def test_守门能抓到失败没有走LoginPolicy路由():
    activity = _activity_source()
    drifted = activity.replace("LoginPolicy.routeAfterFailure", "LoginPolicy.route")
    assert drifted != activity, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("routeAfterFailure" in p for p in problems), problems


def test_守门能抓到退出登录没有走SessionHygiene():
    drifted = _drift(_activity_source(), "SessionHygiene.plan", "SessionHygiene.build")
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("SessionHygiene" in p for p in problems), problems


def test_守门能抓到退出登录没有走LOGOUT计划():
    drifted = _drift(_activity_source(), "SessionHygiene.Reason.LOGOUT", "SessionHygiene.Reason.LOGIN")
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("LOGOUT" in p for p in problems), problems


def test_守门能抓到submitLogin没有销毁probe():
    drifted = _drift(_activity_source(), "probe.destroy()", "probe.keep()")
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("销毁 probe" in p for p in problems), problems


def test_守门能抓到submitLogin没有释放foregroundProbe():
    drifted = _drift(_activity_source(), "foregroundProbe = null", "foregroundProbe = probe")
    problems = verified_login_problems(*_verified_login_args(activity=drifted))
    assert any("foregroundProbe" in p for p in problems), problems


def test_守门能抓到事务没有返回Committed():
    drifted = _drift(
        _transaction_source(),
        "return LoginTransactionResult.Committed(",
        "return Committed(",
    )
    problems = verified_login_problems(*_verified_login_args(transaction=drifted))
    assert any("返回 Committed" in p for p in problems), problems


def test_守门能抓到事务没有用baseline():
    drifted = _drift(_transaction_source(), "cached = baseline", "cached = snapshot")
    problems = verified_login_problems(*_verified_login_args(transaction=drifted))
    assert any("baseline" in p for p in problems), problems


def test_守门能抓到事务没有保留瑞数拦截():
    drifted = _drift(_transaction_source(), "LoginPolicy.unreadySemesterKind", "semesterKind")
    problems = verified_login_problems(*_verified_login_args(transaction=drifted))
    assert any("瑞数拦截" in p for p in problems), problems


def test_守门能抓到事务失败没有走路由():
    transaction = _transaction_source()
    drifted = transaction.replace("LoginPolicy.routeAfterFailure", "routeForFailure")
    assert drifted != transaction, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(transaction=drifted))
    assert any("routeAfterFailure" in p for p in problems), problems


def test_守门能抓到事务未提交残留没有日志():
    transaction = _transaction_source()
    drifted = transaction.replace(
        "未提交退出时业务会话 Cookie 仍有残留：",
        "未提交退出时仍有残留：",
    )
    assert drifted != transaction, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(transaction=drifted))
    assert any("未提交退出" in p for p in problems), problems


def test_守门能抓到事务没有执行提交钩子():
    drifted = _drift(_transaction_source(), "commitHook.beforeCommit()", "Unit")
    problems = verified_login_problems(*_verified_login_args(transaction=drifted))
    assert any("commitHook" in p for p in problems), problems


def test_守门能抓到事务在保存缓存前执行提交钩子():
    transaction = _transaction_source()
    hook_line = "            // 换号清理属于提交序列：写在这里，抛异常时 committed 仍为 false，走统一回滚。\n            commitHook.beforeCommit()\n"
    assert hook_line in transaction, "坏样本锚点变了"
    drifted = transaction.replace(hook_line, "", 1)
    anchor = "            val config = withContext(Dispatchers.IO) {"
    assert anchor in drifted
    drifted = drifted.replace(anchor, "            commitHook.beforeCommit()\n\n" + anchor, 1)
    assert drifted != transaction
    problems = verified_login_problems(*_verified_login_args(transaction=drifted))
    assert any("commitHook" in p for p in problems), problems


def test_守门能抓到事务hygiene断言缺任一条件():
    transaction = _transaction_source()
    for token in (
        "hygiene.preserveRushiGate",
        "!hygiene.removeAllCookies",
        "hygiene.clearAuthSessionCookies",
        "!hygiene.clearDerivedCaches",
        "!hygiene.clearStoredCredential",
    ):
        drifted = transaction.replace(token, "true", 1)
        assert drifted != transaction, "坏样本没有改到任何字符：" + token
        problems = verified_login_problems(*_verified_login_args(transaction=drifted))
        assert any("断言" in p for p in problems), (token, problems)


def test_守门接受hygiene条件重排():
    """顺手调换布尔顺序不该让守门失效（标准 #10：钉行为不钉实现）。"""
    transaction = _transaction_source()
    original = "check(hygiene.preserveRushiGate && !hygiene.removeAllCookies && hygiene.clearAuthSessionCookies)"
    reordered = "check(hygiene.clearAuthSessionCookies && hygiene.preserveRushiGate && !hygiene.removeAllCookies)"
    assert original in transaction
    drifted = transaction.replace(original, reordered, 1)
    problems = verified_login_problems(*_verified_login_args(transaction=drifted))
    assert not any("断言" in p for p in problems), problems


def test_守门接受回滚返回值先存后判():
    """`val restored = vault.save(...); if (!restored)` 与直接 if 等价，不该判红。"""
    transaction = _transaction_source()
    original = """                } else if (!vault.save(prior.username, prior.password)) {
                    vault.clear()
                    restoreFailed = true
                }"""
    alternate = """                } else {
                    val restored = vault.save(prior.username, prior.password)
                    if (!restored) {
                        vault.clear()
                        restoreFailed = true
                    }
                }"""
    assert original in transaction, "坏样本锚点变了"
    drifted = transaction.replace(original, alternate, 1)
    problems = verified_login_problems(*_verified_login_args(transaction=drifted))
    assert not any("返回值" in p for p in problems), problems


def test_守门能抓到回滚没有检查返回值():
    transaction = _transaction_source()
    original = "} else if (!vault.save(prior.username, prior.password)) {"
    bad = "} else if (run { vault.save(prior.username, prior.password); false }) {"
    drifted = transaction.replace(original, bad, 1)
    assert drifted != transaction, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(transaction=drifted))
    assert any("返回值" in p for p in problems), problems


def test_守门能抓到运行日志adapter没接RecentRunLogStore():
    adapters = _read_android("app/src/main/kotlin/edu/swun/aci/app/data/LoginTransactionAdapters.kt")
    drifted = adapters.replace("RecentRunLogStore.append(", "RecentRunLogStore.write(", 1)
    assert drifted != adapters, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(adapters=drifted))
    assert any("RecentRunLogStore" in p for p in problems), problems


def test_守门能抓到登录页把空提示当有提示():
    screen = _read_android("app/src/main/kotlin/edu/swun/aci/app/ui/app/LoginEntryScreen.kt")
    drifted = screen.replace("!shownHint.isNullOrBlank()", "shownHint != null", 1)
    assert drifted != screen, "坏样本没有改到任何字符"
    problems = verified_login_problems(*_verified_login_args(screen=drifted))
    assert any("空提示" in p for p in problems), problems


# ---------------------------------------------------------------------------
# #155：「记录日志」页双账合一（后台唤醒轨迹 + 当日记录/事件）
# ---------------------------------------------------------------------------
#
# 判据来自 Spec #150 第 6 条与 #155 的三条验收标准。这一屏的失败形态同样很安静：
#   - 只读每日事件 -> 用户问「闹钟到底响没响、服务到底有没有查过教务」时无话可答；
#   - 轨迹与当日记录各读各的 -> 翻页瞬间出现「轨迹是新日期、记录是旧日期」的中间态；
#   - 只在 Composable 里拼字符串、不做统一脱敏 -> 学号/姓名/口令种子/会话值直接上屏；
#   - 刷新按钮叫回旧文案 -> 与 P3 单一开关契约冲突（值守状态不该手刷）。
#
# 所以判据钉四件事：**双源都读**、**一次读完整屏**、**出口统一脱敏**、**自动读 + 手动刷新**。

LOG_TIMELINE_FILE = (ANDROID / "app/src/main/kotlin/edu/swun/aci/app/ui/app/"
                     "LogTimelineProjection.kt")
LOG_MAIN_ACTIVITY = "app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt"


def log_timeline_violations(activity: str, projection: str) -> list[str]:
    """「记录日志」页的双源投影契约。纯函数：坏样本可自证会红。"""
    problems: list[str] = []
    if not activity:
        return ["MainActivity.kt 不在输入里：守门读了个空文件"]
    if not projection:
        return ["LogTimelineProjection.kt 不在输入里：投影模块不见了"]

    # 1) 投影模块本身：三个来源、排序、出口脱敏。
    for needle, why in (
        ("fun buildLogTimeline(", "没有合并投影函数：两本账无处汇合"),
        ("RunLogEntry", "投影没有接收后台轨迹"),
        ("SignRecord", "投影没有接收已签记录"),
        ("DailyEvent", "投影没有接收每日诊断事件"),
        ("RedactedSummary.scrub", "投影出口没有统一脱敏"),
        ("asReversed()", "轨迹没有按「最新的在最上面」排"),
    ):
        if needle not in projection:
            problems.append(why + "（缺 %s）" % needle)
    # 脱敏不能只擦一路：三条来源每一路都要有 scrub 调用点。
    if projection.count("RedactedSummary.scrub") < 3:
        problems.append(
            "投影出口的 scrub 调用点少于 3 处：轨迹 / 已签记录 / 日事件必须**各自**过一遍，"
            "只擦其中一路等于没擦")
    if "LogPageState" not in activity:
        problems.append("记录日志页没有 (日期 + 版本) 的刷新状态：翻页与刷新无法区分")

    # 2) 界面：双源一次读完，再整体替换状态。
    if "RecentRunLogStore.read" not in activity:
        problems.append("记录日志页没有读后台轨迹（RecentRunLogStore.read）")
    if "loadDailySignRecords" not in activity:
        problems.append("记录日志页没有读当日已签记录（loadDailySignRecords）")
    if "loadDailySummary" not in activity:
        problems.append("记录日志页没有读当日事件（loadDailySummary）")
    if "buildLogTimeline(" not in activity:
        problems.append("界面没有调用合并投影：排序与脱敏又散回 Composable 里")
    if "loadRequest" not in activity:
        problems.append(
            "界面没有用 loadRequest 守卫晚到的旧结果：翻页时会用旧日期的记录覆盖新页面")

    # 3) 自动读 + 手动刷新（刷新必须重读两个来源，且只有「刷新日志」这一种按钮文案）。
    if "LaunchedEffect(request" not in activity:
        problems.append("打开页面没有自动读一次：用户得先点一下才看得见刚跑完的那几轮")
    if "logPageState.refresh()" not in activity:
        problems.append("没有手动刷新入口：刚写入的记录不重启应用就看不到")
    if "刷新日志" not in activity:
        problems.append("刷新按钮文案不是「刷新日志」")
    for legacy in ("刷新状态", "立即早间同步", "进入当前可签时段值守"):
        if legacy in activity:
            problems.append(
                "记录日志页引入了 P3 禁用文案 %s：值守状态由账本流自动推进，不该给手动刷新入口"
                % legacy)

    # 4) 分区标题要能在界面上读出来（双区聚合是这一票的可见承诺）。
    for title in ("后台唤醒与探测轨迹", "已签记录", "事件"):
        if title not in activity:
            problems.append("记录日志页缺少分区「%s」" % title)
    return problems


def _log_timeline_args(activity: str | None = None, projection: str | None = None):
    """真实源码两份（已剥注释）。传参时按调用方给的样本走。"""
    return (
        strip_comments(_read_android(LOG_MAIN_ACTIVITY)) if activity is None else activity,
        strip_comments(LOG_TIMELINE_FILE.read_text(encoding="utf-8")) if projection is None else projection,
    )


def test_记录日志页双账合一契约成立():
    problems = log_timeline_violations(*_log_timeline_args())
    assert problems == [], "记录日志页双账合一契约不成立：\n" + "\n".join(problems)


def test_守门能抓到记录日志页退回只读每日事件():
    activity, projection = _log_timeline_args()
    # 全部替换：MainActivity 里还有旧的调试面板在读同一份轨迹，只删一处证明不了这一条。
    drifted = activity.replace("RecentRunLogStore.read", "__no_run_log__")
    assert drifted != activity
    problems = log_timeline_violations(drifted, projection)
    assert any("后台轨迹" in p for p in problems), problems


def test_守门能抓到投影出口漏掉某一路脱敏():
    # 只保留一处 scrub（轨迹那一路），另外两路裸拼 —— 正是「只擦一半」的形态。
    activity, projection = _log_timeline_args()
    broken = projection.replace("RedactedSummary.scrub", "__scrub__")
    broken = broken.replace("__scrub__", "RedactedSummary.scrub", 1)
    assert broken != projection
    problems = log_timeline_violations(activity, broken)
    assert any("各自" in p or "3 处" in p for p in problems), problems


def test_守门能抓到轨迹不再最新在上():
    activity, projection = _log_timeline_args()
    broken = projection.replace("asReversed()", "toList()")
    assert broken != projection
    problems = log_timeline_violations(activity, broken)
    assert any("最新的在最上面" in p for p in problems), problems


def test_守门能抓到翻页不再守卫旧结果():
    activity, projection = _log_timeline_args()
    broken = activity.replace("loadRequest", "__request__")
    problems = log_timeline_violations(broken, projection)
    assert any("loadRequest" in p for p in problems), problems


def test_守门能抓到刷新按钮长回P3禁用文案():
    activity, projection = _log_timeline_args()
    broken = activity.replace('"刷新日志"', '"刷新状态"', 1)
    assert broken != activity, "坏样本没有改到任何字符"
    problems = log_timeline_violations(broken, projection)
    assert any("刷新状态" in p for p in problems), problems


# ---------------------------------------------------------------------------
# #193：ScheduleApply（排期落地）的源码守门
# ---------------------------------------------------------------------------
#
# 为什么守门要从「每个入口都含序列」改成「module 含序列 + 入口调 module」：
# 旧规则下，谁把 ScheduleApply 的调用改回一份直连 syncScheduleAlarms 的实现，
# 只要顺手带上 reportScheduleSync，守门仍然全绿 —— 它保护的是重复实现本身。
# 现在序列的唯一真源是 module，判据拆成三件事：
#   1. module 按「排闹钟 -> 报告 -> 刷桌面小组件 -> 写运行日志」的固定顺序执行；
#   2. 已迁移入口（前台服务 / Worker / 开机重排）调用 module，且不再出现 syncScheduleAlarms(；
#   3. 未迁移入口（Activity 前台校准）仍受 schedule_sync_violations 的旧规则保护。
#
# 每一条都配「喂坏样本必须红」的反证（CODING_STANDARDS 第 1 条）。

SCHEDULE_APPLY_FILE = (
    ANDROID / "core-signer/src/main/kotlin/edu/swun/aci/signer/ScheduleApply.kt"
)
MIGRATED_SCHEDULE_APPLY_HOSTS = (
    "ProbeForegroundService.kt",
    "MorningSyncWorker.kt",
    "BootReceiver.kt",
)
# 锚点只取承载顺序契约的**方法名**，不锁端口字段名（`alarms.` / `reports.` /
# `widgets.`）：换一个构造参数名不该让守门失效（CODING_STANDARDS 第 10 条）。
SCHEDULE_APPLY_SEQUENCE = (
    (".schedule(", "排闹钟"),
    (".report(", "报告"),
    (".refresh(", "刷桌面小组件"),
    (".appendRunLog(", "写运行日志"),
)

# 入口里的实例变量名从构造点解析，不写死 `scheduleApply`：
# 守的是「调了 module」，换一个变量名不该让守门失效。
_SCHEDULE_APPLY_ASSIGN = re.compile(
    r"(?:val|var)\s+([A-Za-z_]\w*)\s*(?::[^=\n]+)?=\s*ScheduleApply\s*\("
)
_SCHEDULE_APPLY_LAZY = re.compile(
    r"(?:val|var)\s+([A-Za-z_]\w*)\s*(?::[^=\n]+)?by\s+lazy\s*\{\s*ScheduleApply\s*\("
)


def _schedule_apply_variable_names(code: str) -> set:
    """入口里「排期落地那只手」的所有变量名（从构造点解析）。"""
    names: set = set()
    for pattern in (_SCHEDULE_APPLY_ASSIGN, _SCHEDULE_APPLY_LAZY):
        names.update(match.group(1) for match in pattern.finditer(code))
    return names


def schedule_apply_violations(module: str, files: dict) -> list[str]:
    """排期落地的源码契约。纯函数，坏样本可自证会红。

    [module] 是 ScheduleApply.kt 剥注释后的源码；[files] 是各入口的源码。
    """
    problems: list[str] = []

    # 1) module 必须包含完整顺序，且顺序不能漂移。
    body = _compact(_function_body(module, "suspend fun apply("))
    if not body:
        problems.append("ScheduleApply.kt 找不到 apply(...)：排期落地的顺序无处可查")
    else:
        positions = []
        for needle, label in SCHEDULE_APPLY_SEQUENCE:
            position = body.find(needle)
            if position == -1:
                problems.append("ScheduleApply.apply 里缺少「%s」这一步（%s）" % (label, needle))
            else:
                positions.append((position, label))
        if len(positions) == len(SCHEDULE_APPLY_SEQUENCE):
            actual = [label for _, label in sorted(positions)]
            expected = [label for _, label in SCHEDULE_APPLY_SEQUENCE]
            if actual != expected:
                problems.append(
                    "ScheduleApply.apply 的顺序漂移了：应为 %s，实际 %s" % (expected, actual))

    # 2) 已迁移入口必须调用 module，且不再出现直连的 syncScheduleAlarms(。
    for name in MIGRATED_SCHEDULE_APPLY_HOSTS:
        code = files.get(name, "")
        if not code.strip():
            problems.append("%s 不在输入里：无法判断它有没有迁移到 ScheduleApply" % name)
            continue
        compact = _compact(code)
        variables = _schedule_apply_variable_names(code)
        if "ScheduleApply(" not in compact:
            problems.append(
                "%s 没有构造 ScheduleApply：成功同步后的固定序列又回到了入口里" % name)
        elif not variables or not any((var + ".apply(") in compact for var in variables):
            problems.append(
                "%s 构造了 ScheduleApply 却没有调用它的 apply(...)：入口没有真的走排期落地" % name)
        if "syncScheduleAlarms(" in compact:
            problems.append(
                "%s 仍包含 syncScheduleAlarms(：已迁移入口又自己复制了一份排钟调用，"
                "顺序与失败处置会与 module 分叉" % name)
        if "reportScheduleSync(" in compact:
            problems.append(
                "%s 仍直接调用 reportScheduleSync(：报告必须走 ScheduleApply 的报告端口，"
                "否则通知 / 账本的顺序会与 module 分叉" % name)
        # 桌面小组件同理必须走 module；但前台服务「值守关闭的手动同步」分支里
        # 合法地直接刷一次组件（那条路径不排闹钟、不进 module），所以这里只对
        # Worker 与开机重排全禁 WidgetUpdater，前台服务不整片禁。
        if name in ("MorningSyncWorker.kt", "BootReceiver.kt") and "WidgetUpdater." in compact:
            problems.append(
                "%s 仍直接调用 WidgetUpdater：刷组件必须走 ScheduleApply，"
                "否则顺序会与 module 分叉" % name)
        # 完成日志只由 module 写。宿主再写一条「早间同步兜底完成：…」就是同一次落地
        # 两条完成记录（#195）；宿主只保留触发上下文，不重复窗口 / 跳过条数。
        if name == "MorningSyncWorker.kt" and '"早间同步兜底完成："' in compact:
            problems.append(
                "MorningSyncWorker.kt 又写了一条「早间同步兜底完成」日志："
                "完成记录只由 ScheduleApply 写，宿主只保留触发上下文")

    return problems


def _schedule_apply_args():
    return _code(SCHEDULE_APPLY_FILE), _slice2_files()


def test_排期落地的源码契约成立():
    problems = schedule_apply_violations(*_schedule_apply_args())
    assert problems == [], "排期落地源码契约不成立：\n" + "\n".join(problems)


def test_守门能抓到ScheduleApply调换步骤顺序():
    module, files = _schedule_apply_args()
    # 只锚两个步骤的方法名，不锁 runLogText 的参数列表：新增一个可选参数不该让
    # 红证明失效（CODING_STANDARDS 第 10 条：钉行为不钉实现）。
    lines = module.splitlines(keepends=True)
    refresh = next(i for i, line in enumerate(lines) if "bestEffort { widgets.refresh() }" in line)
    log = next(i for i, line in enumerate(lines) if "bestEffort { reports.appendRunLog(" in line)
    lines[refresh], lines[log] = lines[log], lines[refresh]
    broken = "".join(lines)
    assert broken != module, "坏样本没构造出来（步骤顺序没被调换）"
    problems = schedule_apply_violations(broken, files)
    assert any("顺序" in p for p in problems), problems


def test_守门能抓到ScheduleApply删掉刷组件():
    module, files = _schedule_apply_args()
    broken = module.replace("bestEffort { widgets.refresh() }", "bestEffort { }", 1)
    assert broken != module, "坏样本没构造出来"
    problems = schedule_apply_violations(broken, files)
    assert any("刷桌面小组件" in p for p in problems), problems


def test_守门能抓到迁移后的入口仍复制排程调用():
    """入口既调 module、又保留直连 syncScheduleAlarms( —— 必须报红。

    这正是 #193 要防的形态：迁移只做了一半，module 成了一个壳，真正的排钟仍走旧路。
    """
    module, files = _schedule_apply_args()
    host = files["MorningSyncWorker.kt"]
    files["MorningSyncWorker.kt"] = host + (
        "\nprivate fun legacySync(ctx: Context) {\n"
        "    ScheduleAlarmPlanner.syncScheduleAlarms(ctx, null, null, null, null)\n"
        "}\n")
    problems = schedule_apply_violations(module, files)
    assert any("MorningSyncWorker.kt" in p and "syncScheduleAlarms" in p for p in problems), problems


def test_守门能抓到迁移后的入口仍直接报告排程():
    """入口绕开 module 的报告端口直接调 reportScheduleSync( —— 必须报红。

    这种「迁移一半」的形态下，排钟走了 module，报告却另起一条路，
    通知 / 账本的顺序与 module 的固定顺序分叉。
    """
    module, files = _schedule_apply_args()
    host = files["ProbeForegroundService.kt"]
    files["ProbeForegroundService.kt"] = host + (
        "\nprivate fun legacyReport(service: android.content.Context) {\n"
        "    RuntimeNotifications.reportScheduleSync(service, null, \"legacy\")\n"
        "}\n")
    problems = schedule_apply_violations(module, files)
    assert any(
        "ProbeForegroundService.kt" in p and "reportScheduleSync" in p for p in problems
    ), problems


def test_守门能抓到Worker仍直接刷桌面小组件():
    """Worker 绕开 module 的组件端口直接调 WidgetUpdater —— 必须报红。

    前台服务在值守关闭分支里合法地直接刷组件，所以这条只钉 Worker。
    """
    module, files = _schedule_apply_args()
    host = files["MorningSyncWorker.kt"]
    files["MorningSyncWorker.kt"] = host + (
        "\nprivate fun legacyWidget(ctx: android.content.Context) {\n"
        "    WidgetUpdater.requestImmediate(ctx, WidgetRefreshSignals.SCHEDULE_SYNCED)\n"
        "}\n")
    problems = schedule_apply_violations(module, files)
    assert any(
        "MorningSyncWorker.kt" in p and "WidgetUpdater" in p for p in problems
    ), problems


def test_守门能抓到Worker又写一条完成日志():
    """Worker 在 module 之外再写「早间同步兜底完成：…」—— 必须报红。

    这是 #195 的形态：完成日志已经由 module 写，Worker 的旧完成行没删，
    同一次落地在「最近运行日志」里出现两条完成记录。
    """
    module, files = _schedule_apply_args()
    host = files["MorningSyncWorker.kt"]
    files["MorningSyncWorker.kt"] = host + (
        "\nprivate fun legacyDone() {\n"
        "    RecentRunLogStore.append(null, \"早间同步兜底完成：\" + \"重复\")\n"
        "}\n")
    problems = schedule_apply_violations(module, files)
    assert any(
        "MorningSyncWorker.kt" in p and "完成" in p for p in problems
    ), problems


def test_守门能抓到迁移后的入口不再调用ScheduleApply():
    module, files = _schedule_apply_args()
    host = files["ProbeForegroundService.kt"]
    broken = host.replace("scheduleApply.apply(", "legacyApply(", 1)
    assert broken != host, "坏样本没构造出来"
    files["ProbeForegroundService.kt"] = broken
    problems = schedule_apply_violations(module, files)
    assert any("ProbeForegroundService.kt" in p and "ScheduleApply" in p for p in problems), problems


def test_守门能抓到BootReceiver仍复制排程调用():
    """开机重排迁到 ScheduleApply 后再直连 syncScheduleAlarms( —— 必须报红。"""
    module, files = _schedule_apply_args()
    host = files["BootReceiver.kt"]
    files["BootReceiver.kt"] = host + (
        "\nprivate fun legacySync(ctx: Context) {\n"
        "    ScheduleAlarmPlanner.syncScheduleAlarms(ctx, null, null, null, null)\n"
        "}\n")
    problems = schedule_apply_violations(module, files)
    assert any("BootReceiver.kt" in p and "syncScheduleAlarms" in p for p in problems), problems


def test_守门能抓到BootReceiver没接ScheduleApply():
    """开机重排又自己拼落地序列、不构造 module —— 必须报红。"""
    module, files = _schedule_apply_args()
    host = files["BootReceiver.kt"]
    broken = host.replace("ScheduleApply(", "legacyApply(")
    assert broken != host, "坏样本没构造出来"
    files["BootReceiver.kt"] = broken
    problems = schedule_apply_violations(module, files)
    assert any("BootReceiver.kt" in p and "ScheduleApply" in p for p in problems), problems


def test_守门能抓到BootReceiver仍直接刷桌面小组件():
    """开机重排绕开 module 的组件端口直接调 WidgetUpdater —— 必须报红。"""
    module, files = _schedule_apply_args()
    host = files["BootReceiver.kt"]
    files["BootReceiver.kt"] = host + (
        "\nprivate fun legacyWidget(ctx: Context) {\n"
        "    WidgetUpdater.requestImmediate(ctx, WidgetRefreshSignals.SCHEDULE_SYNCED)\n"
        "}\n")
    problems = schedule_apply_violations(module, files)
    assert any("BootReceiver.kt" in p and "WidgetUpdater" in p for p in problems), problems
