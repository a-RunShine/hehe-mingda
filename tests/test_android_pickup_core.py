# -*- coding: utf-8 -*-
"""取件码纯核心的 Android 依赖守门（#11 / ADR 0017）。

为什么需要它
    `:app` 是一个 Android 模块，Gradle 不会阻止你在任意文件里 ``import android.*``。
    取件码的领域模型、通知解析、去重/打码规则与协调器一旦混进平台类，
    它们就再也不能在纯 JVM 单测里毫秒级跑完，「纯 Kotlin 深模块」也就名存实亡。

边界
    只扫 ``pickup/`` 根目录下的纯 Kotlin 文件；``PickupCodeScreen.kt`` 是
    Compose + WebView 平台页，``platform/`` 子目录专门放 Keystore / CookieManager
    适配器，两者都不在扫描集合里。新加文件默认按「纯核心」扫描——忘记放去
    ``platform/`` 会直接见红，方向是安全的。

红证明（CODING_STANDARDS 第 1 条）
    守门函数是纯函数，额外用例分别注入 ``import android.*``、``import androidx.*``
    与完全限定引用（不写 import 的绕过形态），断言三种都会红；注释里的说明文字
    与 ``java.io`` 不算违规。
"""
from __future__ import annotations

import re
from pathlib import Path

from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
ANDROID = REPO / "android"
PICKUP_ROOT = (
    ANDROID
    / "app/src/main/kotlin/edu/swun/aci/app/ui/app/pickup"
)

# 根目录里唯一的平台页面；其余根目录 .kt 都必须是纯 Kotlin。
PLATFORM_ROOT_FILES = frozenset({"PickupCodeScreen.kt"})

EXPECTED_PURE_FILES = frozenset({
    "PickupCodePolicy.kt",
    "PickupOfficialConfig.kt",
    "ParcelRecord.kt",
    "ParcelNotificationParser.kt",
    "PickupPorts.kt",
    "ParcelFileStore.kt",
    "PickupCoordinator.kt",
})

_ANDROID_REF = re.compile(r"\b(?:android|androidx)\.[A-Za-z0-9_.]+")


def pure_sources() -> list[Path]:
    """pickup 根目录下的纯 Kotlin 文件（不含平台页面与 platform/ 子目录）。"""
    if not PICKUP_ROOT.is_dir():
        return []
    return sorted(
        path
        for path in PICKUP_ROOT.glob("*.kt")
        if path.name not in PLATFORM_ROOT_FILES
    )


def android_ref_violations(source: str, filename: str = "<source>") -> list[str]:
    """返回源码里所有 android.* / androidx.* 引用（空列表 = 纯 Kotlin）。"""
    code = strip_comments(source)
    problems: list[str] = []
    for match in _ANDROID_REF.finditer(code):
        line = code.count("\n", 0, match.start()) + 1
        problems.append(
            "%s:%d 纯取件核心不得引用 %s" % (filename, line, match.group(0))
        )
    return problems


# ---------------------------------------------------------------------------
# 真实源码全绿
# ---------------------------------------------------------------------------

def test_纯取件核心不引用android():
    problems: list[str] = []
    for path in pure_sources():
        problems.extend(
            android_ref_violations(
                path.read_text(encoding="utf-8"),
                path.relative_to(REPO).as_posix(),
            )
        )
    assert problems == [], "取件纯核心混入 Android 依赖：\n" + "\n".join(problems)


def test_扫描集合不是空的且包含关键文件():
    names = {path.name for path in pure_sources()}
    missing = EXPECTED_PURE_FILES - names
    assert not missing, "取件纯核心缺少文件：%r" % (sorted(missing),)
    # 平台页面必须真实存在，否则「排除」会变成静默扫空。
    assert (PICKUP_ROOT / "PickupCodeScreen.kt").is_file()
    assert "PickupCodeScreen.kt" not in names
    # 适配器目录必须存在；不存在说明文件被挪走而守门没跟上。
    assert (PICKUP_ROOT / "platform").is_dir()


# ---------------------------------------------------------------------------
# 红证明：注入坏样本必须被抓到
# ---------------------------------------------------------------------------

def test_守门能抓到import与完全限定引用():
    bad_samples = (
        "import android.webkit.WebView\n",
        "import androidx.compose.runtime.Composable\n",
        # 绕过形态：不写 import，直接写全名。
        'val uri = android.net.Uri.parse("https://example.com")\n',
        "val state = androidx.compose.runtime.mutableStateOf(0)\n",
    )
    for sample in bad_samples:
        assert android_ref_violations(sample), "坏样本没有被抓到：%r" % (sample,)


def test_说明文字与纯JVM依赖不会误报():
    clean_samples = (
        "// 这里不 import android.webkit.WebView\n",
        "/* android.net.Uri 只是说明文字 */\n",
        "import java.io.File\nimport kotlinx.coroutines.flow.StateFlow\n",
        'val label = "android 平台"\n',
    )
    for sample in clean_samples:
        assert android_ref_violations(sample) == [], "误报：%r" % (sample,)


# ---------------------------------------------------------------------------
# 系统分享入口的 release 闸门（#13）
# ---------------------------------------------------------------------------
#
# 为什么单独守
#     取件驿站还没过完真机验证门，release 正式包不能因为多了一个 activity-alias
#     就把未完成页面露在系统分享面板里。这个泄露不会在编译、单测或运行时崩溃，
#     只会在正式用户的分享列表里安静出现——因此把「release 关闭、debug 打开」
#     写成源码守门，并给出会红的坏样本。

MANIFEST = ANDROID / "app/src/main/AndroidManifest.xml"
MAIN_BOOLS = ANDROID / "app/src/main/res/values/bools.xml"
DEBUG_BOOLS = ANDROID / "app/src/debug/res/values/bools.xml"
FLAG_NAME = "pickup_share_enabled"
FORBIDDEN_PERMISSIONS = (
    "android.permission.READ_SMS",
    "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
)

_BOOL_VALUE = re.compile(
    r'<bool\s+name="%s"\s*>\s*(true|false)\s*</bool>' % FLAG_NAME,
)
_ALIAS_BLOCK = re.compile(r"<activity-alias\b.*?</activity-alias>", re.S | re.I)


def parse_bool(text: str) -> bool | None:
    """从 `<bool name="pickup_share_enabled">` 里读 true/false；缺失或不合法返回 None。"""
    match = _BOOL_VALUE.search(text)
    if match is None:
        return None
    return match.group(1) == "true"


def share_alias_problems(manifest: str, main_bools: str, debug_bools: str) -> list[str]:
    """分享入口必须存在、只收 SEND/text/plain，且 release false / debug true。"""
    problems: list[str] = []
    alias = next(
        (block for block in _ALIAS_BLOCK.findall(manifest) if "PickupShareAlias" in block),
        None,
    )
    if alias is None:
        return ["清单缺少 .PickupShareAlias 系统分享入口"]
    if 'android:targetActivity=".MainActivity"' not in alias:
        problems.append("分享入口没有指向 .MainActivity")
    if 'android:enabled="@bool/%s"' % FLAG_NAME not in alias:
        problems.append("分享入口没有用 @bool/%s 控制启用" % FLAG_NAME)
    if 'android:exported="true"' not in alias:
        problems.append("分享入口必须 exported，否则其他应用无法分享进来")
    if "android.intent.action.SEND" not in alias:
        problems.append("分享入口缺少 ACTION_SEND")
    if 'android:mimeType="text/plain"' not in alias:
        problems.append("分享入口只应接受 text/plain")

    if parse_bool(main_bools) is not False:
        problems.append("release（src/main）的 %s 必须显式为 false" % FLAG_NAME)
    if parse_bool(debug_bools) is not True:
        problems.append("debug（src/debug）的 %s 必须为 true" % FLAG_NAME)
    return problems


def forbidden_permission_problems(manifest: str) -> list[str]:
    """取件兜底只靠分享 / 剪贴板，不得出现短信或通知监听权限。"""
    return [
        "清单不应申请 %s" % permission
        for permission in FORBIDDEN_PERMISSIONS
        if permission in manifest
    ]


def test_系统分享入口只在debug启用且不申请危险权限():
    problems = share_alias_problems(
        MANIFEST.read_text(encoding="utf-8"),
        MAIN_BOOLS.read_text(encoding="utf-8"),
        DEBUG_BOOLS.read_text(encoding="utf-8"),
    )
    problems += forbidden_permission_problems(MANIFEST.read_text(encoding="utf-8"))
    assert problems == [], "系统分享入口的 release 闸门失效：\n" + "\n".join(problems)


def test_分享闸门守门能抓到坏样本():
    """坏样本覆盖三种真实泄露形态：release 打开、debug 关闭、入口条件被放宽。"""
    manifest = MANIFEST.read_text(encoding="utf-8")
    main_bools = MAIN_BOOLS.read_text(encoding="utf-8")
    debug_bools = DEBUG_BOOLS.read_text(encoding="utf-8")

    # release 打开；debug 关闭。
    assert share_alias_problems(
        manifest,
        main_bools.replace("<bool name=\"%s\">false" % FLAG_NAME, "<bool name=\"%s\">true" % FLAG_NAME),
        debug_bools,
    )
    assert share_alias_problems(
        manifest,
        main_bools,
        debug_bools.replace("<bool name=\"%s\">true" % FLAG_NAME, "<bool name=\"%s\">false" % FLAG_NAME),
    )
    # 入口缺失、动作或类型被放宽。
    assert share_alias_problems(manifest.replace("PickupShareAlias", "OtherAlias"), main_bools, debug_bools)
    assert share_alias_problems(
        manifest.replace('android:mimeType="text/plain"', 'android:mimeType="*/*"'),
        main_bools,
        debug_bools,
    )
    # 危险权限必须被抓到。
    assert forbidden_permission_problems(
        manifest.replace(
            '<uses-permission android:name="android.permission.INTERNET" />',
            '<uses-permission android:name="android.permission.READ_SMS" />',
        )
    )
    assert forbidden_permission_problems(manifest) == []
