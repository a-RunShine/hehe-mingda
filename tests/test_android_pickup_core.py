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
