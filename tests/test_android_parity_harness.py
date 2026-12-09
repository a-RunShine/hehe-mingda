# -*- coding: utf-8 -*-
"""对拍夹具只能留在 androidTest，不能进正式安装包。

ParityFixture / ParityScreens 是模拟器截图用的假课表。它们一旦被放进
`src/main`（或 debug / release 源码集），就会跟着 `assembleRelease` 进用户手机。
这条守门看文件放在哪、正式源码有没有引用它们、以及已经编出来的 apk 里
有没有这两个类名。

判定都是纯函数。每条正向断言旁边都有一条注入坏样本的红证明
（CODING_STANDARDS 第 1 条）。还没执行过打包时，apk 那一条不把「包不存在」
说成「包是干净的」；扫描器会不会红，由合成 zip 单独证明。
"""
from __future__ import annotations

import io
import re
import zipfile
from pathlib import Path

from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
ANDROID = REPO / "android"
APP_SRC = ANDROID / "app" / "src"
PARITY = APP_SRC / "androidTest" / "kotlin" / "edu" / "swun" / "aci" / "app" / "parity"

HARNESS_NAMES = ("ParityFixture.kt", "ParityScreens.kt")
CLASS_NAMES = ("ParityFixture", "ParityScreens")
PACKAGED_MARKS = ("/src/main/", "/src/debug/", "/src/release/")
SCENES = ("login-entry", "login-rushi", "login-wrong", "shell-home", "shell-schedule")
COPY = ("账号", "密码", "登录", "前往官方页面完成验证", "账号或密码错误")
SHELL_SNIPPETS = (
    "AppRoot(",
    "loggedIn = true",
    "onboarded = true",
    "coldStart = false",
    "showWeekend = false",
    "LoginReveal.Normal",
    "HealthState.RUSHI_BLOCKED",
)
SCROLL_SHOTS = ("shell-home-scrolled", "shell-schedule-scrolled")

GOOD_PATHS = [
    "android/app/src/androidTest/kotlin/edu/swun/aci/app/parity/ParityFixture.kt",
    "android/app/src/androidTest/kotlin/edu/swun/aci/app/parity/ParityScreens.kt",
]


def _posix(path: str) -> str:
    return path.replace("\\", "/")


def harness_location_problems(paths: list[str]) -> list[str]:
    """这两个文件必须恰好各一份，且只在 androidTest。"""
    problems: list[str] = []
    found: dict[str, list[str]] = {name: [] for name in HARNESS_NAMES}
    for raw in paths:
        path = _posix(raw)
        if "/build/" in path:
            continue
        base = path.rsplit("/", 1)[-1]
        if base not in found:
            continue
        found[base].append(path)
        if "/src/androidTest/" not in path:
            problems.append("%s 不在 androidTest：%s" % (base, path))
        for mark in PACKAGED_MARKS:
            if mark in path:
                problems.append("%s 位于会打进安装包的源码集：%s" % (base, path))
    for name, items in found.items():
        if len(items) != 1:
            problems.append("%s 应当恰好一份，实际 %d 份：%s" % (name, len(items), items))
    return problems


def _code(path: str, text: str) -> str:
    if path.endswith((".kt", ".java")):
        return strip_comments(text)
    if path.endswith(".xml"):
        return re.sub(r"<!--.*?-->", "", text, flags=re.S)
    return text


def reference_problems(sources: dict[str, str]) -> list[str]:
    """正式源码（main / debug / release）不能出现这两个类名。

    注释先剥掉：在说明里提到夹具，不算把它编进安装包。
    """
    problems: list[str] = []
    for path, text in sources.items():
        code = _code(_posix(path), text)
        for name in CLASS_NAMES:
            if name in code:
                problems.append("%s 被 %s 引用" % (name, _posix(path)))
    return problems


def scenario_problems(screens: str, test: str, fixture: str) -> list[str]:
    """对拍场景、壳层参数、登录文案核对、滚动截图和教师字段都还在。"""
    problems: list[str] = []
    screen_code = strip_comments(screens)
    test_code = strip_comments(test)
    fixture_code = strip_comments(fixture)
    for name in SCENES:
        token = '"%s"' % name
        if token not in screen_code:
            problems.append("ParityScreens 没有场景 %s" % name)
        if token not in test_code:
            problems.append("VisualParityTest 没有打开场景 %s" % name)
    for snippet in SHELL_SNIPPETS:
        if snippet not in screen_code:
            problems.append("ParityScreens 缺少 %s" % snippet)
    for text in COPY:
        # 带引号核对。否则「密码」会被「账号或密码错误」这种更长的句子顺带满足。
        token = '"%s"' % text
        if token not in test_code:
            problems.append("VisualParityTest 没有核对「%s」" % text)
    for shot in SCROLL_SHOTS:
        if shot not in test_code:
            problems.append("VisualParityTest 没有滚动截图 %s" % shot)
    if "jsxm" not in fixture_code:
        problems.append("ParityFixture 没有教师字段 jsxm")
    if "versionName = BuildConfig.VERSION_NAME" not in screen_code:
        problems.append("对拍我的页没有把 BuildConfig.VERSION_NAME 传给 versionName")
    if re.search(r'versionName\s*=\s*"0\.1\.0"', screen_code):
        problems.append("对拍我的页仍写死 0.1.0")
    for name in ("home", "schedule"):
        if '"%s"' % name not in screen_code:
            problems.append("原有场景 %s 不在了" % name)
    return problems


def apk_entry_problems(entries: dict[str, bytes]) -> list[str]:
    """安装包条目里不能出现夹具类名（DEX 用 UTF-8，二进制清单常见 UTF-16LE）。"""
    problems: list[str] = []
    for entry, data in entries.items():
        for name in CLASS_NAMES:
            if name.encode("utf-8") in data or name.encode("utf-16-le") in data:
                problems.append("%s 出现在 %s" % (name, entry))
    return problems


def zip_entries(raw: bytes) -> dict[str, bytes]:
    with zipfile.ZipFile(io.BytesIO(raw)) as archive:
        return {
            info.filename: archive.read(info)
            for info in archive.infolist()
            if not info.is_dir()
        }


def consider_apk(name: str) -> bool:
    """androidTest 包本来就要带夹具，不拿它当正式包扫描。"""
    return name.endswith(".apk") and "androidTest" not in name


def packaged_apks() -> list[Path]:
    root = ANDROID / "app" / "build" / "outputs" / "apk"
    found: list[Path] = []
    for kind in ("debug", "release"):
        folder = root / kind
        if not folder.is_dir():
            continue
        for apk in sorted(folder.glob("*.apk")):
            if consider_apk(apk.name):
                found.append(apk)
    return found


def _tree_paths() -> list[str]:
    return [
        path.relative_to(REPO).as_posix()
        for path in ANDROID.rglob("*")
        if path.is_file()
    ]


def _packaged_sources() -> dict[str, str]:
    found: dict[str, str] = {}
    for mark in ("main", "debug", "release"):
        base = APP_SRC / mark
        if not base.is_dir():
            continue
        for path in base.rglob("*"):
            if not path.is_file() or path.suffix.lower() not in {".kt", ".java", ".xml"}:
                continue
            found[path.relative_to(REPO).as_posix()] = path.read_text(encoding="utf-8")
    return found


def _sources() -> tuple[str, str, str]:
    screens = (PARITY / "ParityScreens.kt").read_text(encoding="utf-8")
    test = (PARITY / "VisualParityTest.kt").read_text(encoding="utf-8")
    fixture = (PARITY / "ParityFixture.kt").read_text(encoding="utf-8")
    return screens, test, fixture


def _zip_with(entries: dict[str, bytes]) -> bytes:
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as archive:
        for name, data in entries.items():
            archive.writestr(name, data)
    return buf.getvalue()


# ---------------------------------------------------------------------------
# 正向
# ---------------------------------------------------------------------------

def test_对拍夹具只存在于androidTest():
    problems = harness_location_problems(_tree_paths())
    assert problems == [], "\n".join(problems)


def test_位置守门对正确路径保持沉默():
    assert harness_location_problems(GOOD_PATHS) == []


def test_正式源码不引用对拍夹具():
    problems = reference_problems(_packaged_sources())
    assert problems == [], "\n".join(problems)


def test_对拍场景壳层文案和教师字段都在():
    screens, test, fixture = _sources()
    problems = scenario_problems(screens, test, fixture)
    assert problems == [], "\n".join(problems)


def test_测试包不拿来当正式安装包扫描():
    assert consider_apk("app-release.apk")
    assert consider_apk("app-release-unsigned.apk")
    assert consider_apk("app-debug.apk")
    assert not consider_apk("app-debug-androidTest.apk")
    assert not consider_apk("output-metadata.json")


def test_已编出的安装包不含对拍夹具():
    apks = packaged_apks()
    if not apks:
        return
    problems: list[str] = []
    for apk in apks:
        entries = zip_entries(apk.read_bytes())
        assert entries, "%s 是空包，扫描没有读到任何条目" % apk.name
        for item in apk_entry_problems(entries):
            problems.append("%s: %s" % (apk.name, item))
    assert problems == [], "\n".join(problems)


# ---------------------------------------------------------------------------
# 反向：注入坏样本必须红
# ---------------------------------------------------------------------------

def test_位置守门能抓到放进main的夹具():
    problems = harness_location_problems(GOOD_PATHS + [
        "android/app/src/main/kotlin/edu/swun/aci/app/parity/ParityFixture.kt",
    ])
    assert problems, "夹具放进 main 居然没被抓到"
    assert any("/src/main/" in item for item in problems), problems


def test_位置守门能抓到放进debug源码集的夹具():
    problems = harness_location_problems([
        GOOD_PATHS[0],
        "android/app/src/debug/kotlin/edu/swun/aci/app/parity/ParityScreens.kt",
    ])
    assert any("/src/debug/" in item for item in problems), problems


def test_位置守门能抓到androidTest里放了两份():
    problems = harness_location_problems(GOOD_PATHS + [
        "android/app/src/androidTest/kotlin/edu/swun/aci/app/other/ParityFixture.kt",
    ])
    assert any("2 份" in item and "ParityFixture.kt" in item for item in problems), problems


def test_位置守门能抓到夹具缺失():
    problems = harness_location_problems([])
    assert len(problems) >= len(HARNESS_NAMES), problems
    assert any("ParityFixture.kt" in item for item in problems)
    assert any("ParityScreens.kt" in item for item in problems)


def test_位置守门能抓到build目录里的副本不算正式源码():
    """编译产物里如果复制了一份同名文件，不能把「恰好一份」这条打红。"""
    paths = GOOD_PATHS + [
        "android/app/build/tmp/ParityFixture.kt",
        "android/app/build/tmp/ParityScreens.kt",
    ]
    assert harness_location_problems(paths) == []


def test_守门能抓到正式源码引用夹具():
    problems = reference_problems({
        "android/app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt":
            "val screen = ParityScreens\n",
    })
    assert any("ParityScreens" in item and "MainActivity.kt" in item for item in problems), problems


def test_注释里的夹具名不算引用():
    kotlin = reference_problems({
        "android/app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt":
            "// ParityScreens 只在 androidTest\nclass MainActivity\n",
    })
    xml = reference_problems({
        "android/app/src/main/AndroidManifest.xml":
            "<!-- ParityFixture stays out of this manifest -->\n<manifest/>\n",
    })
    assert kotlin == [], kotlin
    assert xml == [], xml


def test_守门能抓到清单里的夹具类名():
    problems = reference_problems({
        "android/app/src/main/AndroidManifest.xml":
            '<activity android:name=".parity.ParityScreens"/>\n',
    })
    assert problems, "清单里的 ParityScreens 没被抓到"


def test_守门能抓到登录入口场景被删掉():
    screens, test, fixture = _sources()
    broken = screens.replace('"login-entry"', '"login-idle"', 1)
    assert broken != screens, "坏样本没有改到任何字符"
    problems = scenario_problems(broken, test, fixture)
    assert any("login-entry" in item for item in problems), problems


def test_守门能抓到官方验证文案核对被删掉():
    screens, test, fixture = _sources()
    broken = test.replace("前往官方页面完成验证", "打开官网", 1)
    assert broken != test, "坏样本没有改到任何字符"
    problems = scenario_problems(screens, broken, fixture)
    assert any("前往官方页面完成验证" in item for item in problems), problems


def test_守门能抓到写死的旧版本号():
    screens, test, fixture = _sources()
    broken = screens.replace("BuildConfig.VERSION_NAME", '"0.1.0"')
    assert broken != screens, "坏样本没有改到任何字符"
    problems = scenario_problems(broken, test, fixture)
    assert any("0.1.0" in item or "BuildConfig.VERSION_NAME" in item for item in problems), problems


def test_守门能抓到壳层片段被删掉():
    screens, test, fixture = _sources()
    for snippet in SHELL_SNIPPETS:
        broken = screens.replace(snippet, "SNIPPET_REMOVED")
        assert snippet not in strip_comments(broken), snippet
        problems = scenario_problems(broken, test, fixture)
        assert any(snippet in item for item in problems), (snippet, problems)


def test_守门能抓到滚动截图名被删掉():
    screens, test, fixture = _sources()
    for shot in SCROLL_SHOTS:
        broken = test.replace(shot, "no-scroll-shot")
        assert shot not in broken, shot
        problems = scenario_problems(screens, broken, fixture)
        assert any(shot in item for item in problems), (shot, problems)


def test_守门能抓到密码框核对被删掉():
    screens, test, fixture = _sources()
    broken = test.replace('"密码"', '"口令"', 1)
    assert broken != test, "坏样本没有改到任何字符"
    assert "账号或密码错误" in broken, "更长的错误文案不该一起被改掉"
    problems = scenario_problems(screens, broken, fixture)
    assert any("密码" in item for item in problems), problems


def test_位置守门能抓到放进release源码集的夹具():
    problems = harness_location_problems([
        GOOD_PATHS[1],
        "android/app/src/release/kotlin/edu/swun/aci/app/parity/ParityFixture.kt",
    ])
    assert any(
        "/src/release/" in item and "ParityFixture.kt" in item for item in problems
    ), problems


def test_守门能抓到教师字段被改名():
    screens, test, fixture = _sources()
    broken = fixture.replace("jsxm", "teacherName")
    assert "jsxm" not in strip_comments(broken)
    problems = scenario_problems(screens, test, broken)
    assert any("jsxm" in item for item in problems), problems


def test_包扫描能抓到zip里的夹具类名():
    raw = _zip_with({"classes.dex": b"\x00ParityFixture\x00not-a-class"})
    problems = apk_entry_problems(zip_entries(raw))
    assert any("ParityFixture" in item and "classes.dex" in item for item in problems), problems


def test_包扫描能抓到清单里的UTF16夹具名():
    raw = _zip_with({
        "AndroidManifest.xml": "manifest".encode("utf-8") + "ParityScreens".encode("utf-16-le"),
    })
    problems = apk_entry_problems(zip_entries(raw))
    assert any("ParityScreens" in item and "AndroidManifest.xml" in item for item in problems), problems


def test_干净的zip不会被包扫描误伤():
    raw = _zip_with({
        "classes.dex": b"edu/swun/aci/app/MainActivity",
        "AndroidManifest.xml": "com.hehe.mingda".encode("utf-16-le"),
    })
    assert apk_entry_problems(zip_entries(raw)) == []


def test_空zip不能被包扫描当成已经看过():
    """读包函数如果永远返回空字典，上面的红样本也会一起变绿。这里钉住它真的读了条目。"""
    raw = _zip_with({"classes.dex": b"ParityScreens"})
    entries = zip_entries(raw)
    assert "classes.dex" in entries, entries
    assert entries["classes.dex"] == b"ParityScreens"
