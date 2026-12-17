# -*- coding: utf-8 -*-
"""Android 对外身份守门（#358）。

为什么要有它
    开源发布把应用标识与显示名一起换了：`applicationId` 改成 `com.hehe.mingda`
    （系统会把新版当新 App，旧版不能覆盖安装），显示名统一成「民大,Hehe」，
    而内部 `namespace` / Kotlin 包名仍是 `edu.swun.aci.*`。这类改动最容易出现的
    不是编译错误，而是**漏一处**：桌面名字换了、通知栏还写着旧名；包名换了、
    关于页还写着旧品牌。任何一处漏掉，用户看到的就是两个应用身份。

守什么
    1. `applicationId` 恰好是 `com.hehe.mingda`，`namespace` 仍是 `edu.swun.aci.*`，
       且 `applicationIdSuffix = ".debug"` 只加在 `buildTypes.debug` 里（调试包与正式包同机共存），
       `defaultConfig` 与 release 不加后缀；
    2. 显示名「民大,Hehe」在四处一致：桌面图标名、通知（常驻标题 / 渠道显示名 /
       兜底标题）、桌面小组件、关于页；其中桌面图标名走 `@string/app_name`：
       debug 资源值是「民大,Hehe 调试」，release 是「民大,Hehe」；
    3. 用户可见文案里没有旧品牌名残留；
    4. release 签名四个入口都从环境变量读，且未配置时 debug 与测试不受影响；
    5. `.gitignore` 覆盖安装包 / 压缩包 / 数据库 / 证书私钥 / 抓包产物 / 历史原型目录。

判定都是纯函数（输入是源码文本），每条正向断言下面都配注入坏样本的红证明
（CODING_STANDARDS 第 1 条）。
"""
from __future__ import annotations

import re
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules
from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
ANDROID = REPO / "android"
APP_MAIN = ANDROID / "app" / "src" / "main"
GRADLE = ANDROID / "app" / "build.gradle.kts"
MANIFEST = APP_MAIN / "AndroidManifest.xml"
IDENTITY = APP_MAIN / "kotlin" / "edu" / "swun" / "aci" / "app" / "AppIdentity.kt"
NOTIFY_HELPER = APP_MAIN / "kotlin" / "edu" / "swun" / "aci" / "app" / "notify" / "NotificationHelper.kt"
NOTIFY_CATALOG = APP_MAIN / "kotlin" / "edu" / "swun" / "aci" / "app" / "notify" / "NotificationCatalog.kt"
NOTIFY_SERVICE = APP_MAIN / "kotlin" / "edu" / "swun" / "aci" / "app" / "probe" / "ProbeForegroundService.kt"
WIDGET_STRINGS = APP_MAIN / "res" / "values" / "strings_widget.xml"
WIDGET_SHEET = APP_MAIN / "kotlin" / "edu" / "swun" / "aci" / "app" / "ui" / "app" / "MeWidgetSheet.kt"
ME_SUB_PAGE = APP_MAIN / "kotlin" / "edu" / "swun" / "aci" / "app" / "ui" / "app" / "MeSubPage.kt"
GITIGNORE = REPO / ".gitignore"

EXPECTED_DISPLAY_NAME = "民大,Hehe"
EXPECTED_DEBUG_DISPLAY_NAME = "民大,Hehe 调试"
EXPECTED_APPLICATION_ID = "com.hehe.mingda"
EXPECTED_DEBUG_SUFFIX = ".debug"
NAMESPACE_PREFIX = "edu.swun.aci."

# O3 的公开 CI 工作流要用同一组名字注入 Secrets；改名等于让构建静默回退到未签名包。
RELEASE_ENV_VARS = (
    "HEHE_MINGDA_KEYSTORE_FILE",
    "HEHE_MINGDA_STORE_PASSWORD",
    "HEHE_MINGDA_KEY_ALIAS",
    "HEHE_MINGDA_KEY_PASSWORD",
)

# 用户可见的旧品牌名。技术标识（`Theme.SwunAci`、`swun_splash_*`、`swun-aci://` 深链）
# 不在此列，它们本来就不该跟着显示名改。
LEGACY_BRAND_NAMES = ("SWUN 签到验证", "SWUN-ACI", "SMU神秘课表", "SMU 神秘课表")


def strip_xml_comments(source: str) -> str:
    """XML 注释不是用户可见文案；剥掉它们，避免把「为什么改名」的说明判红。"""
    return re.sub(r"<!--.*?-->", "", source, flags=re.S)


def source_set() -> dict[str, str]:
    """用户可见文案的扫描集合：Kotlin（剥注释）+ 清单与资源（剥 XML 注释）。"""
    sources: dict[str, str] = {}
    for path in sorted(APP_MAIN.rglob("*.kt")):
        if "build" in path.relative_to(APP_MAIN).parts:
            continue
        sources[path.relative_to(REPO).as_posix()] = strip_comments(
            path.read_text(encoding="utf-8")
        )
    for path in sorted(APP_MAIN.rglob("*.xml")):
        sources[path.relative_to(REPO).as_posix()] = strip_xml_comments(
            path.read_text(encoding="utf-8")
        )
    return sources


# ---------------------------------------------------------------------------
# 1. 构建产物身份
# ---------------------------------------------------------------------------

def _application_id_problems(gradle_source: str) -> list[str]:
    code = strip_comments(gradle_source)
    apps = re.findall(r'applicationId\s*=\s*"([^"]*)"', code)
    if apps == [EXPECTED_APPLICATION_ID]:
        return []
    return ["applicationId 应当恰好是一次 %r，实际 %r" % (EXPECTED_APPLICATION_ID, apps)]


def _namespace_problems(gradle_source: str) -> list[str]:
    code = strip_comments(gradle_source)
    namespaces = re.findall(r'namespace\s*=\s*"([^"]*)"', code)
    if len(namespaces) == 1 and namespaces[0].startswith(NAMESPACE_PREFIX):
        return []
    return [
        "namespace 必须仍以 %r 开头（Kotlin 包名不跟着 applicationId 改），实际 %r"
        % (NAMESPACE_PREFIX, namespaces)
    ]


def _brace_block(code: str, header: str) -> str:
    """取 `header` 之后第一个配对花括号的内容（已剥注释）。找不到返回空串。"""
    idx = code.find(header)
    if idx < 0:
        return ""
    brace = code.find("{", idx + len(header) - 1 if header.endswith("{") else idx)
    if brace < 0:
        return ""
    depth = 0
    for i in range(brace, len(code)):
        if code[i] == "{":
            depth += 1
        elif code[i] == "}":
            depth -= 1
            if depth == 0:
                return code[brace + 1:i]
    return ""


def _application_id_suffix_problems(gradle_source: str) -> list[str]:
    """`.debug` 后缀只加在 buildTypes.debug，defaultConfig 与 release 不加。

    调试包与正式包同机共存靠的就是这个后缀：漏掉它，两个包是同一个
    applicationId，装第二个会把第一个顶掉；错加到 defaultConfig，正式包
    也会变成 `.debug`，用户升级直接变成另一个 App。
    """
    code = strip_comments(gradle_source)
    debug_suffix = _brace_block(code, "debug {")
    release_suffix = _brace_block(code, "release {")
    default_suffix = _brace_block(code, "defaultConfig {")
    suffix_token = 'applicationIdSuffix = "%s"' % EXPECTED_DEBUG_SUFFIX
    problems: list[str] = []
    suffixes = re.findall(r'applicationIdSuffix\s*=\s*"([^"]*)"', code)
    if suffixes != [EXPECTED_DEBUG_SUFFIX]:
        problems.append(
            "applicationIdSuffix 应当恰好是一次 %r，实际 %r"
            % (EXPECTED_DEBUG_SUFFIX, suffixes)
        )
    if suffix_token not in debug_suffix:
        problems.append("applicationIdSuffix 没有加在 buildTypes.debug 里：调试包与正式包无法同机共存")
    if "applicationIdSuffix" in release_suffix or "applicationIdSuffix" in default_suffix:
        problems.append("release / defaultConfig 不能带 applicationIdSuffix：正式包会被改包名")
    return problems


def _gradle_with(replacements: tuple[tuple[str, str], ...]) -> str:
    text = _read(GRADLE)
    for old, new in replacements:
        assert old in text, "坏样本锚点不存在：%r" % (old,)
        text = text.replace(old, new)
    return text


IDENTITY_RULES = [
    GuardRule(
        name="applicationId 恰好一次",
        check=_application_id_problems,
        bad_sample=lambda: _gradle_with((('applicationId = "com.hehe.mingda"',
                                          'applicationId = "edu.swun.aci.app"'),)),
        expected="applicationId",
    ),
    GuardRule(
        name="namespace 仍以 edu.swun.aci. 开头",
        check=_namespace_problems,
        bad_sample=lambda: _gradle_with((('namespace = "edu.swun.aci.app"',
                                          'namespace = "com.hehe.mingda"'),)),
        expected="namespace",
    ),
    GuardRule(
        name="applicationIdSuffix 只在 debug",
        check=_application_id_suffix_problems,
        bad_sample=lambda: _gradle_with((('            applicationIdSuffix = ".debug"\n', ''),)),
        expected="applicationIdSuffix",
    ),
    GuardRule(
        name="defaultConfig 不加 applicationIdSuffix",
        check=_application_id_suffix_problems,
        bad_sample=lambda: _gradle_with((("defaultConfig {",
                                          'defaultConfig {\n        applicationIdSuffix = ".debug"'),)),
        expected="defaultConfig",
    ),
]


def identity_problems(gradle_source: str) -> list[str]:
    """`applicationId` / `namespace` 的口径（纯函数，可喂坏样本自证会红）。"""
    return run_rules(IDENTITY_RULES, gradle_source)


# ---------------------------------------------------------------------------
# 2. 显示名四处一致
# ---------------------------------------------------------------------------

def _identity_display_name(files: dict) -> str:
    identity = strip_comments(files.get("AppIdentity.kt", ""))
    match = re.search(r'DISPLAY_NAME\s*=\s*"([^"]*)"', identity)
    return match.group(1) if match else ""


def _display_name_source_problem(files: dict) -> list[str]:
    name = _identity_display_name(files)
    if name == EXPECTED_DISPLAY_NAME:
        return []
    return ["AppIdentity.DISPLAY_NAME 应当是 %r，实际 %r" % (EXPECTED_DISPLAY_NAME, name)]


def _manifest_label_problem(files: dict) -> list[str]:
    """清单的桌面图标名必须走 `@string/app_name`，由构建类型注入资源值。

    直接把字面量写在清单里，debug 与 release 就只能是同一个名字；写死成
    `android:label="民大,Hehe"` 会让调试包在桌面和正式包撞名。
    """
    manifest = files.get("AndroidManifest.xml", "")
    label = re.search(
        r"<application\b[^>]*\bandroid:label\s*=\s*\"([^\"]*)\"", manifest, re.S
    )
    if label is None:
        return ["AndroidManifest.xml 的 <application> 没有 android:label"]
    if label.group(1) != "@string/app_name":
        return ["桌面图标名与 AppIdentity.DISPLAY_NAME 不一致：%r != %r"
                % (label.group(1), "@string/app_name")]
    return []


def _app_name_resources_problem(files: dict) -> list[str]:
    """`app_name` 资源值：release 是 `民大,Hehe`，debug 是 `民大,Hehe 调试`。"""
    gradle = strip_comments(files.get("build.gradle.kts", ""))
    name = _identity_display_name(files)
    problems: list[str] = []
    values = re.findall(
        r'resValue\(\s*"string"\s*,\s*"app_name"\s*,\s*"([^"]*)"\s*\)', gradle
    )
    if name and EXPECTED_DEBUG_DISPLAY_NAME != name + " 调试":
        problems.append("调试包桌面名口径与显示名不一致")
    if EXPECTED_DEBUG_DISPLAY_NAME not in values:
        problems.append("build.gradle.kts 缺少调试包桌面名 %r（resValue app_name）" % EXPECTED_DEBUG_DISPLAY_NAME)
    if name and name not in values:
        problems.append("build.gradle.kts 缺少正式包桌面名 %r（resValue app_name）" % name)
    debug_name = re.search(
        r'resValue\(\s*"string"\s*,\s*"app_name"\s*,\s*"([^"]*)"\s*\)', _brace_block(gradle, "debug {")
    )
    if debug_name is None or debug_name.group(1) != EXPECTED_DEBUG_DISPLAY_NAME:
        problems.append("debug 构建类型的 resValue app_name 必须是 %r" % EXPECTED_DEBUG_DISPLAY_NAME)
    release_name = re.search(
        r'resValue\(\s*"string"\s*,\s*"app_name"\s*,\s*"([^"]*)"\s*\)', _brace_block(gradle, "release {")
    )
    if release_name is None or release_name.group(1) != name:
        problems.append("release 构建类型的 resValue app_name 必须是 %r" % name)
    return problems


def _helper_foreground_title_problem(files: dict) -> list[str]:
    helper = strip_comments(files.get("NotificationHelper.kt", ""))
    # 锚点必须落在赋值表达式上：同文件里出现一次 AppIdentity.DISPLAY_NAME
    # 不算绑定（保留字面量、别处引用一次就能绕过）。
    if re.search(r"FOREGROUND_TITLE\s*=\s*AppIdentity\.DISPLAY_NAME\b", helper):
        return []
    return ["前台常驻标题没有绑定 AppIdentity.DISPLAY_NAME"]


def _helper_system_display_name_problem(files: dict) -> list[str]:
    helper = strip_comments(files.get("NotificationHelper.kt", ""))
    if re.search(r"NotificationChannel\(\s*spec\.channelId\s*,\s*spec\.systemDisplayName\b",
                 helper):
        return []
    return ["通知渠道没有用带应用名的 systemDisplayName 创建"]


def _catalog_system_display_name_problem(files: dict) -> list[str]:
    catalog = strip_comments(files.get("NotificationCatalog.kt", ""))
    if re.search(
            r"systemDisplayName\s*:\s*String\s+get\(\)\s*=\s*AppIdentity\.DISPLAY_NAME\b",
            catalog):
        return []
    return ["NotificationCatalog 的渠道显示名没有绑定 AppIdentity.DISPLAY_NAME"]


def _service_title_problem(files: dict) -> list[str]:
    service = strip_comments(files.get("ProbeForegroundService.kt", ""))
    if re.search(r"TITLE_FG\s*=\s*AppIdentity\.DISPLAY_NAME\b", service):
        return []
    return ["ProbeForegroundService 的 TITLE_FG 兜底标题没有绑定 AppIdentity.DISPLAY_NAME"]


def _widget_talkback_problem(files: dict) -> list[str]:
    widget_strings = files.get("strings_widget.xml", "")
    talkback = re.search(
        r'<string name="widget_talkback_fallback">([^<]*)</string>', widget_strings
    )
    if talkback is None:
        return ["strings_widget.xml 缺少 widget_talkback_fallback"]
    if EXPECTED_DISPLAY_NAME not in talkback.group(1):
        return ["桌面小组件读屏文案里没有应用名 %r" % (EXPECTED_DISPLAY_NAME,)]
    return []


def _widget_sheet_problem(files: dict) -> list[str]:
    sheet = strip_comments(files.get("MeWidgetSheet.kt", ""))
    if re.search(r"\$\{AppIdentity\.DISPLAY_NAME\}", sheet):
        return []
    return ["「我的 · 桌面小组件」的系统入口说明没有绑定应用名"]


def _about_row_problem(files: dict) -> list[str]:
    about = strip_comments(files.get("MeSubPage.kt", ""))
    header = re.search(r"private fun AboutHeader\((.*?)\)\s*\{(.*?)\n\}", about, re.S)
    if header and re.search(r"Text\(\s*AppIdentity\.DISPLAY_NAME\b", header.group(2)):
        return []
    return ["关于页顶部标识区没有用 AppIdentity.DISPLAY_NAME 展示应用名"]


def _display_bad(mutator) -> dict:
    files = _display_files()
    mutator(files)
    return files


def _append_reference(files: dict, name: str) -> None:
    """绕过形态：保留字面量，但在同一文件别处引用一次 AppIdentity.DISPLAY_NAME。"""
    files[name] = files[name] + "\n// 绕过尝试：别处引用一次\nval _identityRef = AppIdentity.DISPLAY_NAME\n"


DISPLAY_RULES = [
    GuardRule(
        name="AppIdentity.DISPLAY_NAME 的值",
        check=_display_name_source_problem,
        bad_sample=lambda: _display_bad(
            lambda f: f.__setitem__(
                "AppIdentity.kt",
                f["AppIdentity.kt"].replace(
                    'DISPLAY_NAME = "民大,Hehe"', 'DISPLAY_NAME = "民大"', 1))),
        expected="AppIdentity.DISPLAY_NAME",
    ),
    GuardRule(
        name="桌面图标名走 app_name 资源",
        check=_manifest_label_problem,
        bad_sample=lambda: _display_bad(
            lambda f: f.__setitem__(
                "AndroidManifest.xml",
                f["AndroidManifest.xml"].replace(
                    'android:label="@string/app_name"', 'android:label="SWUN 签到验证"', 1))),
        expected="桌面图标名",
    ),
    GuardRule(
        name="调试与正式桌面名分开注入",
        check=_app_name_resources_problem,
        bad_sample=lambda: _display_bad(
            lambda f: f.__setitem__(
                "build.gradle.kts",
                f["build.gradle.kts"].replace(
                    'resValue("string", "app_name", "民大,Hehe 调试")',
                    'resValue("string", "app_name", "民大,Hehe")', 1))),
        expected="app_name",
    ),
    GuardRule(
        name="常驻标题绑定显示名",
        check=_helper_foreground_title_problem,
        bad_sample=lambda: _display_bad(
            lambda f: (
                f.__setitem__(
                    "NotificationHelper.kt",
                    f["NotificationHelper.kt"].replace(
                        "FOREGROUND_TITLE = AppIdentity.DISPLAY_NAME",
                        'FOREGROUND_TITLE = "民大,Hehe"', 1)),
                _append_reference(f, "NotificationHelper.kt"),
            )),
        expected="常驻标题",
    ),
    GuardRule(
        name="通知渠道创建读 systemDisplayName",
        check=_helper_system_display_name_problem,
        bad_sample=lambda: _display_bad(
            lambda f: (
                f.__setitem__(
                    "NotificationHelper.kt",
                    f["NotificationHelper.kt"].replace(
                        "spec.systemDisplayName", "spec.displayName", 1)),
                _append_reference(f, "NotificationHelper.kt"),
            )),
        expected="systemDisplayName",
    ),
    GuardRule(
        name="渠道显示名绑定显示名",
        check=_catalog_system_display_name_problem,
        bad_sample=lambda: _display_bad(
            lambda f: (
                f.__setitem__(
                    "NotificationCatalog.kt",
                    f["NotificationCatalog.kt"].replace(
                        "get() = AppIdentity.DISPLAY_NAME", 'get() = "民大,Hehe"', 1)),
                _append_reference(f, "NotificationCatalog.kt"),
            )),
        expected="NotificationCatalog",
    ),
    GuardRule(
        name="前台服务兜底标题绑定显示名",
        check=_service_title_problem,
        bad_sample=lambda: _display_bad(
            lambda f: (
                f.__setitem__(
                    "ProbeForegroundService.kt",
                    f["ProbeForegroundService.kt"].replace(
                        "TITLE_FG = AppIdentity.DISPLAY_NAME",
                        'TITLE_FG = "民大,Hehe"', 1)),
                _append_reference(f, "ProbeForegroundService.kt"),
            )),
        expected="TITLE_FG",
    ),
    GuardRule(
        name="小组件读屏文案带显示名",
        check=_widget_talkback_problem,
        bad_sample=lambda: _display_bad(
            lambda f: f.__setitem__(
                "strings_widget.xml",
                f["strings_widget.xml"].replace(
                    "民大,Hehe 桌面组件。", "SWUN 签到验证 桌面组件。", 1))),
        expected="小组件",
    ),
    GuardRule(
        name="小组件说明绑定显示名",
        check=_widget_sheet_problem,
        bad_sample=lambda: _display_bad(
            lambda f: (
                f.__setitem__(
                    "MeWidgetSheet.kt",
                    f["MeWidgetSheet.kt"].replace(
                        "${AppIdentity.DISPLAY_NAME}", "民大,Hehe", 1)),
                _append_reference(f, "MeWidgetSheet.kt"),
            )),
        expected="桌面小组件",
    ),
    GuardRule(
        name="关于页应用名绑定显示名",
        check=_about_row_problem,
        bad_sample=lambda: _display_bad(
            lambda f: (
                f.__setitem__(
                    "MeSubPage.kt",
                    f["MeSubPage.kt"].replace(
                        "Text(\n                    AppIdentity.DISPLAY_NAME,",
                        "Text(\n                    \"民大,Hehe\",", 1)),
                _append_reference(f, "MeSubPage.kt"),
            )),
        expected="关于页",
    ),
]


def display_name_problems(files: dict) -> list[str]:
    """四个用户可见落点必须指向同一个显示名。纯函数，坏样本可自证会红。

    - 桌面图标名：`AndroidManifest.xml` 的 `android:label`
    - 通知：常驻标题、渠道显示名、前台服务兜底标题
    - 桌面小组件：组件读屏文案与「我的 · 桌面小组件」的系统入口说明
    - 关于页：`AboutSubContent` 的应用名一行
    """
    return run_rules(DISPLAY_RULES, files)


# ---------------------------------------------------------------------------
# 3. 旧名残留
# ---------------------------------------------------------------------------

def legacy_name_problems(sources: dict) -> list[str]:
    """用户可见文案里不得出现旧品牌名（纯函数，注入旧名必须报红）。"""
    problems: list[str] = []
    for path, text in sorted(sources.items()):
        for legacy in LEGACY_BRAND_NAMES:
            if legacy in text:
                problems.append("%s: 仍残留旧品牌名 %r" % (path, legacy))
    return problems


# ---------------------------------------------------------------------------
# 4. release 签名
# ---------------------------------------------------------------------------

def _missing_env_problem(env: str):
    def check(gradle_source: str) -> list[str]:
        if env in strip_comments(gradle_source):
            return []
        return ["缺少签名环境变量入口 %s" % env]
    return check


def _keystore_properties_problem(gradle_source: str) -> list[str]:
    if "keystore.properties" in strip_comments(gradle_source):
        return []
    return ["本地 keystore.properties 兼容入口被删了"]


def _has_release_signing_problem(gradle_source: str) -> list[str]:
    if "hasReleaseSigning" in strip_comments(gradle_source):
        return []
    return ["没有 hasReleaseSigning 守卫：未配置时 release 会失败"]


def _guarded_signing_config_problem(gradle_source: str) -> list[str]:
    code = strip_comments(gradle_source)
    guarded = re.search(
        r"if\s*\(\s*hasReleaseSigning\s*\)\s*\{[^}]*"
        r'signingConfig\s*=\s*signingConfigs\.getByName\("release"\)',
        code,
        re.S,
    )
    if guarded is not None:
        return []
    return ["signingConfig 没有放在 if (hasReleaseSigning) 里：缺密钥时 assembleRelease 会直接失败"]


SIGNING_RULES = [
    GuardRule(
        name="签名环境变量 %s" % env,
        check=_missing_env_problem(env),
        bad_sample=lambda env=env: _gradle_with((('"%s"' % env, '"OLD_KEY_ALIAS"'),)),
        expected=env,
    )
    for env in RELEASE_ENV_VARS
] + [
    GuardRule(
        name="本地 keystore.properties 兼容入口",
        check=_keystore_properties_problem,
        bad_sample=lambda: _gradle_with((("keystore.properties", "old.properties"),)),
        expected="keystore.properties",
    ),
    GuardRule(
        name="hasReleaseSigning 守卫",
        check=_has_release_signing_problem,
        bad_sample=lambda: _gradle_with((("hasReleaseSigning", "true"),)),
        expected="hasReleaseSigning",
    ),
    GuardRule(
        name="signingConfig 在守卫内",
        check=_guarded_signing_config_problem,
        bad_sample=lambda: _gradle_with(((
            """            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }""",
            '            signingConfig = signingConfigs.getByName("release")',
        ),)),
        expected="signingConfig",
    ),
]


def signing_env_problems(gradle_source: str) -> list[str]:
    """四个签名入口必须能从环境变量读，且缺配置时不把残缺配置送进 signingConfig。

    纯函数。判定三件事：
      1. 四个环境变量名都出现了（O3 的公开 CI 按这些名字注入）；
      2. 保留 `keystore.properties` 的本地兼容入口；
      3. `signingConfig = ...release` 在 `if (hasReleaseSigning)` 里，
         缺配置时 release 只出未签名包，不会让 `assembleDebug` / 测试失败。
    """
    return run_rules(SIGNING_RULES, gradle_source)


# ---------------------------------------------------------------------------
# 5. .gitignore
# ---------------------------------------------------------------------------

REQUIRED_IGNORES = {
    "安装包": ("*.apk", "*.aab"),
    "压缩包": ("*.zip", "*.tar.gz"),
    "数据库": ("*.db", "*.sqlite3"),
    "证书私钥": ("*.pem", "*.key"),
    "抓包产物": ("*.har", "*.pcap"),
    "历史原型目录": ("docs/prototype/", "prototype-[0-9]*/"),
}

# 这些宽通配会把仓库正常运行需要的文件一起藏起来。
FORBIDDEN_BROAD_IGNORES = ("*.json", "*.png", "*.jpg", "*.xml", "*.kt", "*.kts", "*.py", "*.md")


def _ignore_lines(text: str) -> set[str]:
    return {line.strip() for line in text.splitlines()
            if line.strip() and not line.strip().startswith("#")}


def _missing_ignore_problem(label: str, patterns: tuple[str, ...]):
    def check(text: str) -> list[str]:
        lines = _ignore_lines(text)
        missing = [pattern for pattern in patterns if pattern not in lines]
        if not missing:
            return []
        return ["%s 缺少忽略规则：%s" % (label, ", ".join(missing))]
    return check


def _broad_ignore_problem(text: str) -> list[str]:
    lines = _ignore_lines(text)
    return [
        "忽略规则 %s 太宽：会把仓库正常运行需要的文件一起藏起来" % broad
        for broad in FORBIDDEN_BROAD_IGNORES
        if broad in lines
    ]


def _gitignore_without(label: str) -> str:
    patterns = set(REQUIRED_IGNORES[label])
    kept = [line for line in _read(GITIGNORE).splitlines()
            if line.strip() not in patterns]
    return "\n".join(kept)


GITIGNORE_RULES = [
    GuardRule(
        name="忽略 %s" % label,
        check=_missing_ignore_problem(label, patterns),
        bad_sample=lambda label=label: _gitignore_without(label),
        expected=label,
    )
    for label, patterns in REQUIRED_IGNORES.items()
] + [
    GuardRule(
        name="禁止过宽的忽略规则",
        check=_broad_ignore_problem,
        bad_sample=lambda: _read(GITIGNORE) + "\n*.png\n",
        expected="太宽",
    ),
]


def gitignore_problems(text: str) -> list[str]:
    """发布前的忽略清单（纯函数，删一条必须报红）。"""
    return run_rules(GITIGNORE_RULES, text)


# ---------------------------------------------------------------------------
# 正向契约
# ---------------------------------------------------------------------------

def _read(path: Path) -> str:
    assert path.is_file(), "找不到 %s" % path
    return path.read_text(encoding="utf-8")


def _display_files() -> dict:
    return {
        "AppIdentity.kt": _read(IDENTITY),
        "AndroidManifest.xml": _read(MANIFEST),
        "NotificationHelper.kt": _read(NOTIFY_HELPER),
        "NotificationCatalog.kt": _read(NOTIFY_CATALOG),
        "ProbeForegroundService.kt": _read(NOTIFY_SERVICE),
        "strings_widget.xml": _read(WIDGET_STRINGS),
        "MeWidgetSheet.kt": _read(WIDGET_SHEET),
        "MeSubPage.kt": _read(ME_SUB_PAGE),
        "build.gradle.kts": _read(GRADLE),
    }


def test_构建产物的applicationId与namespace():
    problems = identity_problems(_read(GRADLE))
    assert problems == [], "\n".join(problems)


def test_显示名在四处一致():
    problems = display_name_problems(_display_files())
    assert problems == [], "\n".join(problems)


def test_用户可见文案没有旧品牌名():
    sources = source_set()
    # 不数全局文件数：逐条断言必须继续命中的文件，避免无关文件增删把红证明带偏。
    assert (
        "android/app/src/main/kotlin/edu/swun/aci/app/ui/app/MeSubPage.kt" in sources
    ), "旧名扫描集合没有覆盖「我的」页"
    problems = legacy_name_problems(sources)
    assert problems == [], "用户可见文案仍有旧品牌名：\n" + "\n".join(problems)


def test_release签名走环境变量且缺配置不阻断():
    problems = signing_env_problems(_read(GRADLE))
    assert problems == [], "\n".join(problems)


def test_gitignore覆盖发布前该忽略的产物():
    problems = gitignore_problems(_read(GITIGNORE))
    assert problems == [], "\n".join(problems)


def test_扫描集合确实覆盖四个落点():
    """防「读错文件 / 扫描集合为空」造成的假绿。"""
    files = _display_files()
    for name in files:
        assert files[name].strip(), "%s 是空的" % name
    sources = source_set()
    for required in (
        "android/app/src/main/AndroidManifest.xml",
        "android/app/src/main/res/values/strings_widget.xml",
    ):
        assert required in sources, "%s 不在旧名扫描集合里" % required


# ---------------------------------------------------------------------------
# 红证明：每条规则都必须有坏样本（CODING_STANDARDS 第 1 条）
# ---------------------------------------------------------------------------

def test_每条身份规则都有坏样本():
    assert_all_rules_red(IDENTITY_RULES)
    assert_all_rules_red(DISPLAY_RULES)
    assert_all_rules_red(SIGNING_RULES)
    assert_all_rules_red(GITIGNORE_RULES)


def test_保留字面量但在别处引用一次仍被抓到():
    """绕过形态：文件里仍有 AppIdentity.DISPLAY_NAME，但标题/渠道名用的是字面量。"""
    files = _display_files()
    files["NotificationHelper.kt"] = (
        files["NotificationHelper.kt"]
        .replace("FOREGROUND_TITLE = AppIdentity.DISPLAY_NAME",
                 'FOREGROUND_TITLE = "民大,Hehe"', 1)
        .replace("spec.systemDisplayName", "spec.displayName", 1)
        + "\nval _identityRef = AppIdentity.DISPLAY_NAME\n"
    )
    files["NotificationCatalog.kt"] = (
        files["NotificationCatalog.kt"]
        .replace("get() = AppIdentity.DISPLAY_NAME", 'get() = "民大,Hehe"', 1)
        + "\nval _identityRef = AppIdentity.DISPLAY_NAME\n"
    )
    problems = display_name_problems(files)
    messages = "\n".join(problems)
    assert "常驻标题" in messages, messages
    assert "systemDisplayName" in messages, messages
    assert "NotificationCatalog" in messages, messages


# ---------------------------------------------------------------------------
# 红证明：注入坏样本必须被抓到
# ---------------------------------------------------------------------------

def test_守门能抓到applicationId退回旧值():
    source = _read(GRADLE)
    drifted = source.replace('applicationId = "com.hehe.mingda"', 'applicationId = "edu.swun.aci.app"', 1)
    assert drifted != source, "坏样本没有改到任何字符，红证明本身失效"
    problems = identity_problems(drifted)
    assert any("applicationId" in p for p in problems), problems


def test_守门能抓到namespace跟着改成com_hehe():
    source = _read(GRADLE)
    drifted = source.replace('namespace = "edu.swun.aci.app"', 'namespace = "com.hehe.mingda"', 1)
    assert drifted != source
    problems = identity_problems(drifted)
    assert any("namespace" in p for p in problems), problems


def test_守门能抓到debug包漏加applicationIdSuffix():
    source = _read(GRADLE)
    drifted = source.replace('            applicationIdSuffix = ".debug"\n', '', 1)
    assert drifted != source, "坏样本没有改到任何字符，红证明本身失效"
    problems = identity_problems(drifted)
    assert any("applicationIdSuffix" in p for p in problems), problems


def test_守门能抓到defaultConfig也加了applicationIdSuffix():
    source = _read(GRADLE)
    drifted = source.replace(
        "defaultConfig {",
        'defaultConfig {\n        applicationIdSuffix = ".debug"',
        1,
    )
    assert drifted != source
    problems = identity_problems(drifted)
    assert any("defaultConfig" in p for p in problems), problems


def test_显示名守门能抓到清单退回旧名():
    files = _display_files()
    files["AndroidManifest.xml"] = files["AndroidManifest.xml"].replace(
        'android:label="@string/app_name"', 'android:label="SWUN 签到验证"', 1
    )
    problems = display_name_problems(files)
    assert any("桌面图标名" in p for p in problems), problems


def test_显示名守门能抓到调试包桌面名没加调试后缀():
    files = _display_files()
    files["build.gradle.kts"] = files["build.gradle.kts"].replace(
        'resValue("string", "app_name", "民大,Hehe 调试")',
        'resValue("string", "app_name", "民大,Hehe")',
        1,
    )
    problems = display_name_problems(files)
    assert any("app_name" in p for p in problems), problems


def test_显示名守门能抓到通知标题没带应用名():
    files = _display_files()
    files["NotificationHelper.kt"] = files["NotificationHelper.kt"].replace(
        "FOREGROUND_TITLE = AppIdentity.DISPLAY_NAME", 'FOREGROUND_TITLE = "签到"', 1
    )
    problems = display_name_problems(files)
    assert any("常驻标题" in p for p in problems), problems


def test_显示名守门能抓到渠道显示名没带应用名():
    files = _display_files()
    files["NotificationHelper.kt"] = files["NotificationHelper.kt"].replace(
        "spec.systemDisplayName", "spec.displayName", 1
    )
    problems = display_name_problems(files)
    assert any("渠道" in p for p in problems), problems


def test_显示名守门能抓到关于页删掉应用名一行():
    files = _display_files()
    files["MeSubPage.kt"] = files["MeSubPage.kt"].replace(
        "Text(\n                    AppIdentity.DISPLAY_NAME,",
        "Text(\n                    \"民大,Hehe\",", 1
    )
    problems = display_name_problems(files)
    assert any("关于页" in p for p in problems), problems


def test_显示名守门能抓到小组件读屏文案退回旧名():
    files = _display_files()
    files["strings_widget.xml"] = files["strings_widget.xml"].replace(
        "民大,Hehe 桌面组件。", "SWUN 签到验证 桌面组件。", 1
    )
    problems = display_name_problems(files)
    assert any("小组件" in p for p in problems), problems


def test_旧名守门能抓到真实源码里的旧品牌():
    sources = source_set()
    path = "android/app/src/main/kotlin/edu/swun/aci/app/notify/NotificationHelper.kt"
    assert path in sources, "坏样本锚点不存在"
    sources[path] = sources[path].replace(
        "FOREGROUND_TITLE = AppIdentity.DISPLAY_NAME", 'FOREGROUND_TITLE = "SWUN-ACI"', 1
    )
    problems = legacy_name_problems(sources)
    assert any("SWUN-ACI" in p for p in problems), problems


def test_签名守门能抓到漏掉环境变量():
    source = _read(GRADLE)
    # 改的是**真实调用**，不是 KDoc 里那张环境变量清单（注释会被剥掉）。
    drifted = source.replace(
        'signingValue("HEHE_MINGDA_KEY_ALIAS"', 'signingValue("OLD_KEY_ALIAS"', 1
    )
    assert drifted != source
    problems = signing_env_problems(drifted)
    assert any("HEHE_MINGDA_KEY_ALIAS" in p for p in problems), problems


def test_签名守门能抓到signingConfig变成无条件():
    source = _read(GRADLE)
    drifted = source.replace(
        """            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }""",
        '            signingConfig = signingConfigs.getByName("release")',
        1,
    )
    assert drifted != source, "坏样本没有改到任何字符，红证明本身失效"
    problems = signing_env_problems(drifted)
    assert any("hasReleaseSigning" in p for p in problems), problems


def test_gitignore守门能抓到删掉安装包规则():
    text = _read(GITIGNORE)
    drifted = "\n".join(
        line for line in text.splitlines() if line.strip() not in ("*.apk", "*.aab")
    )
    problems = gitignore_problems(drifted)
    assert any("安装包" in p for p in problems), problems


def test_gitignore守门能抓到过宽的规则():
    text = _read(GITIGNORE) + "\n*.png\n"
    problems = gitignore_problems(text)
    assert any("太宽" in p for p in problems), problems
