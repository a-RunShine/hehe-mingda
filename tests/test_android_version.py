# -*- coding: utf-8 -*-
"""安卓版本口径守门：`0.2.2` / `versionCode = 10`，界面只从 BuildConfig 读。

为什么要有它
    #125 把开发期一路涨到 3.10.2 / versionCode 20 的包收敛成首个正式版
    `0.1.0`（内部构建号重置为 1）。这条口径很容易在后续切片里被顺手改回去 ——
    改的人多半只是想「把版本号加一」，不会意识到当前号是发布基线；
    而 `versionCode` 只要不单调递增，真机安装会直接失败（INSTALL_FAILED_VERSION_DOWNGRADE），
    这在本地编译阶段完全看不见。

守三件事
    1. `android/app/build.gradle.kts` 的 `versionName` / `versionCode` 精确等于 0.2.2 / 10；
    2. 「我的」页与「关于」弹窗只消费 `BuildConfig.VERSION_NAME`，不许再出现写死的版本字面量
       （否则改 gradle 却不改界面，两处显示会分叉）；
    3. 发布公告是 0.2.2 定稿，发布流程用这份公告发正式版，而不是手动说明或自动提交清单。

判定都是纯函数（输入是源码文本），因此每条正向断言下面都配有注入坏样本的红证明
（CODING_STANDARDS 第 1 条）。
"""
from __future__ import annotations

import json
import re
from pathlib import Path

import pytest

# 剥注释只有一份实现（`test_android_source_contract.strip_comments`，按 Kotlin 词法走）。
# 这里不自己写 `re.sub(r"//.*$")`：那会把字符串里的 `//` 也当注释，于是
# `versionName = BuildConfig.VERSION_NAME` 这种真调用可能被误伤。
from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
APP_GRADLE = REPO / "android" / "app" / "build.gradle.kts"
ANNOUNCEMENT = REPO / "release" / "announcement.json"
RELEASE_WORKFLOW = REPO / ".github" / "workflows" / "release.yml"
RELEASE_SCRIPT = REPO / "scripts" / "release_manifest.py"
MAIN_ACTIVITY = REPO / "android" / "app" / "src" / "main" / "kotlin" / "edu" / "swun" / "aci" / "app" / "MainActivity.kt"
ME_SCREEN = REPO / "android" / "app" / "src" / "main" / "kotlin" / "edu" / "swun" / "aci" / "app" / "ui" / "app" / "MeScreen.kt"

EXPECTED_VERSION_NAME = "0.2.2"
EXPECTED_VERSION_CODE = "10"
EXPECTED_RELEASE_TITLE = "v0.2.2 — 期末考试查询、全学期学分汇总与应用内更新"
# 正文定稿。文件末尾那一个换行不属于正文。
EXPECTED_RELEASE_BODY = (
    "1. 期末考试查询：接通正方考试信息查询，支持当前学期待考倒计时（时间、考场、座位号清晰标注「XX 号座」、已考完自动沉底）及过往学期切换，首页升级对称 2×3 快捷入口与轻弹按压手感。\n"
    "2. 全学期学分汇总与毕业对比：成绩页新增「全部学期 / 单学期」切换，接通正方完整成绩与最低毕业学分，按必修/选修/实践分组可展开课程明细，支持本机自定义分类目标学分；按入学年份自动过滤入学前历史学期。\n"
    "3. 应用内自动下载更新：发现新版本支持应用内带进度下载、SHA-256 强制校验与拉起系统安装（保留浏览器下载兜底，并预留国内镜像源扩展）。\n"
    "4. 晚打卡 21:30 可靠性增强：新增 WorkManager 21:30 兜底与前台对账，修复核验异常时的重复提交隐患与 21:35 文案提示。\n"
    "5. 界面与结构打磨：统一全站 8 个二级页 54dp 共享顶栏、消除一卡通选卡面抖动并收口正方请求客户端。\n"
    "\n"
    "之前装的 v0.2.0 正式包可以直接覆盖升级；调试包与正式包签名不同，需先卸载调试包再安装（卸载会清掉调试包里的登录和课表）。"
)

# 开发期的版本号：出现在正式版里就是没收敛干净。
STALE_VERSION_NAMES = ("3.10.2", "3.11.4", "3.17.1", "3.1.0", "3.0.1")

_VERSION_NAME = re.compile(r'versionName\s*=\s*"([^"]*)"')
_VERSION_CODE = re.compile(r"versionCode\s*=\s*([0-9]+)")


def version_problems(gradle_source: str) -> list[str]:
    """build.gradle.kts 里的版本口径必须精确是 0.2.2 / 10。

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


def announcement_problems(source: str) -> list[str]:
    """发布公告记录必须是 0.2.2 的标题和正文，不多一个换行。

    手机对话框不渲染标记，所以正文就是定稿原文。标题用全角破折号，
    两侧各一个空格。
    """
    try:
        record = json.loads(source)
    except json.JSONDecodeError:
        return ["发布公告不是合法 JSON"]
    if not isinstance(record, dict):
        return ["发布公告必须是标题和正文"]
    problems: list[str] = []
    title = record.get("title")
    body = record.get("body")
    if title != EXPECTED_RELEASE_TITLE:
        problems.append(
            "发布公告标题应当是 %r，实际 %r" % (EXPECTED_RELEASE_TITLE, title))
    if body != EXPECTED_RELEASE_BODY:
        problems.append("发布公告正文与 0.2.2 定稿不一致")
    return problems


def publication_problems(workflow: str) -> list[str]:
    """发布流程必须用仓库里的公告，并且发成普通正式版。

    不检查步骤名字和无关步骤的先后。只看学生能碰见的结果：
    手动输入不能盖过公告，发布页不自动列提交，不标成预发布或草稿，
    附件只有正式安装包和更新清单，公告缺失时这一步失败而不是继续发布。
    """
    problems: list[str] = []
    if "inputs.notes" in workflow or "INPUT_NOTES" in workflow:
        problems.append("发布流程仍从手动输入读取更新说明")
    if re.search(r"generate_release_notes:\s*true", workflow):
        problems.append("发布页仍会自动生成提交清单")
    if re.search(r"(?m)^[ \t]*prerelease:\s*false\s*$", workflow) is None:
        problems.append("发布流程没有明确标成正式版")
    if re.search(r"prerelease:\s*true", workflow):
        problems.append("发布被标成预发布，检查更新找不到最新正式版")
    if re.search(r"(?m)^[ \t]*draft:\s*false\s*$", workflow) is None:
        problems.append("发布流程没有明确拒绝草稿")
    if "scripts/release_manifest.py" not in workflow:
        problems.append("发布流程没有使用公告记录")
    if "body_path: release-dist/release-body.txt" not in workflow:
        problems.append("发布页正文没有指向公告正文")
    if "steps.meta.outputs.title" not in workflow:
        problems.append("发布页标题没有使用公告标题")
    if "release-dist/latest.json" not in workflow:
        problems.append("发布附件缺少更新清单")
    if "release-dist/hehe-mingda-v" not in workflow:
        problems.append("发布附件缺少正式安装包")
    for banned in (".zip", "SHA256", "debug.apk"):
        if banned in workflow:
            problems.append("发布附件不该包含 %s" % (banned,))
    if re.search(r"continue-on-error:\s*true", workflow):
        problems.append("公告缺失时发布仍会继续")
    return problems


def manifest_script_problems(script: str) -> list[str]:
    """发布脚本必须读公告记录，并把正文原样写进更新清单。"""
    problems: list[str] = []
    if "release/announcement.json" not in script:
        problems.append("发布脚本没有读取公告记录")
    if "INPUT_NOTES" in script or "inputs.notes" in script:
        problems.append("发布脚本仍从手动输入读取更新说明")
    if 'prepared["notes"]' not in script:
        problems.append("更新清单的说明不是公告正文")
    if "缺少发布公告" not in script:
        problems.append("公告缺失时发布仍会继续")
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

def test_版本号是0_2_2且构建号为10():
    problems = version_problems(_read(APP_GRADLE, "app/build.gradle.kts"))
    assert problems == [], "\n".join(problems)


def _release_manifest():
    import sys
    scripts = str(REPO / "scripts")
    if scripts not in sys.path:
        sys.path.insert(0, scripts)
    import release_manifest
    return release_manifest


def test_发布公告是0_2_2定稿():
    problems = announcement_problems(_read(ANNOUNCEMENT, "release/announcement.json"))
    assert problems == [], "\n".join(problems)


def test_更新清单的说明就是公告正文():
    mod = _release_manifest()
    prepared = mod.assemble_release(
        _read(APP_GRADLE, "app/build.gradle.kts"),
        _read(ANNOUNCEMENT, "release/announcement.json"),
        "v0.2.2",
    )
    assert prepared["versionCode"] == 10
    assert prepared["versionName"] == "0.2.2"
    assert prepared["notes"] == EXPECTED_RELEASE_BODY
    assert prepared["title"] == EXPECTED_RELEASE_TITLE
    assert prepared["pageUrl"] == (
        "https://github.com/a-RunShine/hehe-mingda/releases/tag/v0.2.2"
    )
    assert prepared["apkName"] == "hehe-mingda-v0.2.2.apk"
    assert prepared["apkUrl"] == (
        "https://github.com/a-RunShine/hehe-mingda/releases/download/v0.2.2/hehe-mingda-v0.2.2.apk"
    )
    assert prepared["mirrorApkUrls"] == []
    assert "v0.2.0 正式包可以直接覆盖升级" in prepared["notes"]


def test_写入清单时包含APK地址哈希大小和镜像列表(tmp_path: Path):
    import hashlib

    mod = _release_manifest()
    fake_apk = tmp_path / "hehe-mingda-v0.2.2.apk"
    payload = b"fake-apk-bytes-for-manifest-test"
    fake_apk.write_bytes(payload)
    expected_sha = hashlib.sha256(payload).hexdigest()

    mod.write_release_outputs(
        tmp_path,
        _read(APP_GRADLE, "app/build.gradle.kts"),
        _read(ANNOUNCEMENT, "release/announcement.json"),
        "v0.2.2",
        apk_path=fake_apk,
    )
    manifest = json.loads((tmp_path / "latest.json").read_text(encoding="utf-8"))
    assert manifest["apkUrl"] == (
        "https://github.com/a-RunShine/hehe-mingda/releases/download/v0.2.2/hehe-mingda-v0.2.2.apk"
    )
    assert manifest["sha256"] == expected_sha
    assert manifest["apkSize"] == len(payload)
    assert manifest["mirrorApkUrls"] == []


def test_发布流程用公告并且是正式版():
    problems = publication_problems(_read(RELEASE_WORKFLOW, "release.yml"))
    assert problems == [], "\n".join(problems)
    script_problems = manifest_script_problems(
        _read(RELEASE_SCRIPT, "scripts/release_manifest.py"))
    assert script_problems == [], "\n".join(script_problems)


def test_标签与版本不一致时不发布():
    mod = _release_manifest()
    with pytest.raises(SystemExit, match="不一致"):
        mod.assemble_release(
            _read(APP_GRADLE, "app/build.gradle.kts"),
            _read(ANNOUNCEMENT, "release/announcement.json"),
            "v0.2.0",
        )


def test_公告正文为空白时不发布():
    mod = _release_manifest()
    record = json.loads(_read(ANNOUNCEMENT, "release/announcement.json"))
    record["body"] = "   "
    with pytest.raises(SystemExit, match="正文为空"):
        mod.assemble_release(
            _read(APP_GRADLE, "app/build.gradle.kts"),
            json.dumps(record, ensure_ascii=False),
            "v0.2.2",
        )


def test_换一份公告时清单和发布正文一起换(tmp_path: Path):
    """说明只能来自这份公告。换正文后，清单和发布页必须一起变，不能各写各的。"""
    mod = _release_manifest()
    record = json.loads(_read(ANNOUNCEMENT, "release/announcement.json"))
    record["body"] = EXPECTED_RELEASE_BODY + "\n补了一句。"
    injected = json.dumps(record, ensure_ascii=False)
    title = mod.write_release_outputs(
        tmp_path,
        _read(APP_GRADLE, "app/build.gradle.kts"),
        injected,
        "v0.2.2",
    )
    manifest = json.loads((tmp_path / "latest.json").read_text(encoding="utf-8"))
    body = (tmp_path / "release-body.txt").read_text(encoding="utf-8")
    assert title == EXPECTED_RELEASE_TITLE
    assert manifest["notes"] == record["body"]
    assert body == record["body"]
    assert manifest["notes"] != EXPECTED_RELEASE_BODY
    assert manifest["versionCode"] == 10
    assert manifest["pageUrl"] == (
        "https://github.com/a-RunShine/hehe-mingda/releases/tag/v0.2.2"
    )


def test_公告文件缺失时不发布(tmp_path: Path):
    mod = _release_manifest()
    with pytest.raises(SystemExit, match="缺少发布公告"):
        mod.read_announcement(tmp_path / "announcement.json")


def test_版本注释不会变成发布口径():
    mod = _release_manifest()
    announcement = _read(ANNOUNCEMENT, "release/announcement.json")
    real = _read(APP_GRADLE, "app/build.gradle.kts")
    samples = (
        '// versionName = "0.2.0"\n// versionCode = 9\n' + real,
        '/* versionName = "0.2.0"\nversionCode = 9 */\n' + real,
        real.replace(
            'versionName = "0.2.2"',
            'versionName = "0.2.2 // 说明"',
            1,
        ),
    )
    for gradle in samples:
        if 'versionName = "0.2.2 // 说明"' in gradle:
            prepared = mod.assemble_release(gradle, announcement, "v0.2.2 // 说明")
            assert prepared["versionName"] == "0.2.2 // 说明"
            continue
        prepared = mod.assemble_release(gradle, announcement, "v0.2.2")
        assert prepared["versionName"] == "0.2.2", gradle[:80]
        assert prepared["versionCode"] == 10


def test_公告不是对象或不是JSON时拒绝():
    assert any("JSON" in p for p in announcement_problems("{"))
    assert any("标题和正文" in p for p in announcement_problems("[1, 2]"))


def test_版本或公告坏掉时发布失败且原因不同():
    mod = _release_manifest()
    gradle = _read(APP_GRADLE, "app/build.gradle.kts")
    announcement = _read(ANNOUNCEMENT, "release/announcement.json")
    two_codes = gradle.replace("versionCode = 10", "versionCode = 10\n        versionCode = 11", 1)
    no_name = gradle.replace('versionName = "0.2.2"', "versionLabel = \"0.2.2\"", 1)
    blank_title = json.dumps({"title": "  ", "body": EXPECTED_RELEASE_BODY}, ensure_ascii=False)
    cases = (
        (two_codes, announcement, "v0.2.2", "versionCode"),
        (no_name, announcement, "v0.2.2", "versionName"),
        (gradle, "{", "v0.2.2", "JSON"),
        (gradle, "[1]", "v0.2.2", "标题和正文"),
        (gradle, blank_title, "v0.2.2", "标题为空"),
    )
    for gradle_text, announcement_text, tag, expected in cases:
        with pytest.raises(SystemExit, match=expected):
            mod.assemble_release(gradle_text, announcement_text, tag)


def test_守门能抓到发布页改回自动提交清单():
    source = _read(RELEASE_WORKFLOW, "release.yml")
    drifted = source.replace(
        "draft: false",
        "draft: false\n          generate_release_notes: true",
        1,
    )
    assert drifted != source
    problems = publication_problems(drifted)
    assert any("提交清单" in p for p in problems), problems


def test_守门能抓到发布被标成预发布():
    source = _read(RELEASE_WORKFLOW, "release.yml")
    drifted = source.replace("prerelease: false", "prerelease: true", 1)
    assert drifted != source
    problems = publication_problems(drifted)
    assert any("预发布" in p for p in problems), problems


def test_守门能抓到去掉正式版标记():
    source = _read(RELEASE_WORKFLOW, "release.yml")
    drifted = "\n".join(
        line for line in source.splitlines() if "prerelease:" not in line
    ) + "\n"
    assert drifted != source
    problems = publication_problems(drifted)
    assert any("正式版" in p for p in problems), problems


def test_发布流程少掉一条契约就会红():
    """每条发布契约单独拿掉都必须红，不能靠旁边那条的报错蒙混过关。"""
    source = _read(RELEASE_WORKFLOW, "release.yml")
    cases = (
        ("draft: false", "草稿"),
        ("scripts/release_manifest.py", "公告记录"),
        ("body_path: release-dist/release-body.txt", "正文"),
        ("steps.meta.outputs.title", "标题"),
        ("release-dist/latest.json", "更新清单"),
        ("release-dist/hehe-mingda-v", "正式安装包"),
    )
    for needle, expected in cases:
        drifted = source.replace(needle, "", 1)
        assert drifted != source, needle
        problems = publication_problems(drifted)
        assert any(expected in p for p in problems), (needle, problems)
    zipped = source.replace(
        "release-dist/latest.json",
        "release-dist/latest.json\n            release-dist/extra.zip",
        1,
    )
    assert any(".zip" in p for p in publication_problems(zipped)), publication_problems(zipped)


def test_守门能抓到更新说明改回手动输入():
    source = _read(RELEASE_WORKFLOW, "release.yml")
    drifted = source.replace(
        "GITHUB_REF_NAME: ${{ github.ref_name }}",
        "GITHUB_REF_NAME: ${{ github.ref_name }}\n          INPUT_NOTES: ${{ inputs.notes }}",
        1,
    )
    assert drifted != source
    problems = publication_problems(drifted)
    assert any("手动输入" in p for p in problems), problems


def test_守门能抓到发布脚本丢掉公告来源():
    source = _read(RELEASE_SCRIPT, "scripts/release_manifest.py")
    cases = (
        ("release/announcement.json", "INPUT_NOTES", "公告记录"),
        ("缺少发布公告", "文件不见了", "继续"),
    )
    for needle, replacement, expected in cases:
        drifted = source.replace(needle, replacement, 1)
        assert drifted != source, needle
        problems = manifest_script_problems(drifted)
        assert any(expected in p for p in problems), (needle, problems)
    noted = source.replace(
        "def main() -> None:",
        "def main() -> None:\n    INPUT_NOTES = ''",
        1,
    )
    assert any("手动输入" in p for p in manifest_script_problems(noted)), noted


def test_安装包缺失时不发布(tmp_path: Path):
    mod = _release_manifest()
    with pytest.raises(SystemExit, match="未找到正式签名 APK"):
        mod.copy_release_apk(tmp_path / "missing.apk", tmp_path / "out.apk")


def test_守门能抓到清单说明被换成空串():
    source = _read(RELEASE_SCRIPT, "scripts/release_manifest.py")
    drifted = source.replace('prepared["notes"]', '""')
    assert drifted != source
    problems = manifest_script_problems(drifted)
    assert any("公告正文" in p for p in problems), problems


def test_守门能抓到公告缺失仍继续发布():
    source = _read(RELEASE_WORKFLOW, "release.yml")
    drifted = source.replace(
        "run: python3 scripts/release_manifest.py",
        "run: python3 scripts/release_manifest.py\n        continue-on-error: true",
        1,
    )
    assert drifted != source
    problems = publication_problems(drifted)
    assert any("继续" in p for p in problems), problems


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


def test_守门能抓到公告正文被改一字():
    source = _read(ANNOUNCEMENT, "release/announcement.json")
    drifted = source.replace("期末考试查询", "期末考查询", 1)
    assert drifted != source, "坏样本没有改到任何字符，红证明本身失效"
    problems = announcement_problems(drifted)
    assert problems, "公告正文改一字居然没被抓到"


def test_守门能抓到公告正文为空():
    record = json.loads(_read(ANNOUNCEMENT, "release/announcement.json"))
    record["body"] = ""
    problems = announcement_problems(json.dumps(record, ensure_ascii=False))
    assert any("正文" in p for p in problems), problems


def test_守门能抓到公告标题被换掉():
    source = _read(ANNOUNCEMENT, "release/announcement.json")
    drifted = source.replace(EXPECTED_RELEASE_TITLE, "v0.2.2", 1)
    assert drifted != source
    problems = announcement_problems(drifted)
    assert any("标题" in p for p in problems), problems


def test_守门能抓到版本号被改回开发期():
    source = _read(APP_GRADLE, "app/build.gradle.kts")
    drifted = source.replace('versionName = "0.2.2"', 'versionName = "3.10.2"', 1)
    assert drifted != source, "坏样本没有改到任何字符，红证明本身失效"
    problems = version_problems(drifted)
    assert problems, "版本号改回 3.10.2 居然没被抓到"
    assert any("3.10.2" in p for p in problems), problems


def test_守门能抓到构建号被加一():
    source = _read(APP_GRADLE, "app/build.gradle.kts")
    drifted = source.replace("versionCode = 10", "versionCode = 11", 1)
    assert drifted != source
    problems = version_problems(drifted)
    assert problems, "构建号被改居然没抓到"


def test_守门能抓到版本号停在上一版():
    """0.2.0 / versionCode 9 是上一发布口径，留在 0.2.2 包里必须红。"""
    source = _read(APP_GRADLE, "app/build.gradle.kts")
    drifted = source.replace('versionName = "0.2.2"', 'versionName = "0.2.0"', 1)
    drifted = drifted.replace("versionCode = 10", "versionCode = 9", 1)
    assert drifted != source
    problems = version_problems(drifted)
    assert problems, "退回 0.2.0 / 9 居然没被抓到"
    assert any("0.2.2" in p or "versionName" in p for p in problems), problems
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
        "// 上一版这里是 3.10.2，已收敛为 0.1.5\n"
        "/* 3.11.4 是开发期末尾的版本 */\n"
        "versionName = BuildConfig.VERSION_NAME,\n"
    )
    assert display_problems(clean) == [], display_problems(clean)


def test_build_gradle注释里的版本号不算口径():
    """`version_problems` 同样剥注释：注释里的旧版本号不是口径。

    上一发布口径 0.1.7 / 8 写在注释里只是说明，不能把 0.2.0 判红，
    也不能被当成第二次真赋值而放行。
    """
    source = _read(APP_GRADLE, "app/build.gradle.kts")
    sourced = source + (
        '\n// versionName = "3.10.2"\n'
        '// versionName = "0.2.0"\n'
        '// versionCode = 9\n'
    )
    assert version_problems(sourced) == [], version_problems(sourced)


def test_守门能抓到gradle真版本号变成两次():
    """剥注释没把真口径一起剥掉：真写两次仍然必须红。"""
    source = _read(APP_GRADLE, "app/build.gradle.kts")
    drifted = source.replace(
        'versionName = "0.2.2"',
        'versionName = "0.2.2"\n        versionName = "0.2.2"',
        1,
    )
    assert drifted != source
    problems = version_problems(drifted)
    assert problems, "versionName 出现两次居然全绿"
