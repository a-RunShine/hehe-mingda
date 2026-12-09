# -*- coding: utf-8 -*-
"""「标记已核对」第二绑定入口的源码契约（#207）。

为什么需要源码侧守门
    ADR-0007 早已删掉逐间确认，但先锋面板仍有一个写 `confirmedRooms` 的按钮。
    这条路径在纯逻辑单测里删干净了，界面仍可能把按钮接回来——或者在别处再长出一个
    写 `confirmedRooms` 的入口。两边都要钉：写入入口必须消失，「教室配置」清单必须还在。

守的四条
    1. `PioneerUiLogic` 不再提供 `confirmRoomPositions`，任何主源码都不再引用它；
    2. 先锋面板不再出现「标记已核对」「一次标记这 N 间」「还有 N 间在调试清单里未标记」；
    3. 「地点清单（调试）」仍由 `roomConfirmRows` 驱动、仍显示来源与坐标、仍显示能否签，
       并保留唯一的绑定入口「地图选点」；旧文案「已标记 / 未标记」不得回来；
    4. 写入守门覆盖**全部 UI 主源码**（`app/ui/**` 与 `MainActivity.kt`），不只两个文件。
       `app/data/` 的编解码/迁移是合法的读写，明确排除——否则 `SignerStateDtos.kt` 里
       迁移旧 `confirmedRooms` 的代码会被误判成界面写入入口。

每条判据都登记成 `GuardRule`（`tests/guard_cases.py`）并带一个注入坏样本；
`assert_all_rules_red` 遍历规则表，漏了坏样本会直接变红。
"""
from __future__ import annotations

from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules

# 剥注释只有一份实现（按 Kotlin 词法，保行号）：判据不能把「注释掉的按钮」当成还在。
from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
APP_MAIN = REPO / "android" / "app" / "src" / "main" / "kotlin"
CORE_MAIN = REPO / "android" / "core-signer" / "src" / "main" / "kotlin"
UI = APP_MAIN / "edu" / "swun" / "aci" / "app"
REL_PREFIX = "android/app/src/main/kotlin/edu/swun/aci/app/"

WRITE_MARKERS = (
    "标记已核对",
    "一次标记这",
    "间在调试清单里未标记",
)

BAD_UI_REL = REL_PREFIX + "ui/app/HomeScreen.kt"

WRITE_RULES = [
    *[
        GuardRule(
            name="写入入口文案 " + marker,
            check=lambda sources, marker=marker: [
                rel + " 仍出现「" + marker + "」：这是 ADR-0007 已废除的确认入口"
                for rel, raw in sources.items()
                if marker in strip_comments(raw)
            ],
            bad_sample=lambda marker=marker: {
                BAD_UI_REL: 'Text("' + marker + '")\n',
            },
            expected=marker,
        )
        for marker in WRITE_MARKERS
    ],
    GuardRule(
        name="confirmRooms 写入包装",
        check=lambda sources: [
            rel + " 仍有 confirmRooms 写入包装"
            for rel, raw in sources.items()
            if "confirmRooms(" in strip_comments(raw)
        ],
        bad_sample=lambda: {
            REL_PREFIX + "MainActivity.kt": 'fun x() = confirmRooms(listOf("a"))\n',
        },
        expected="confirmRooms",
    ),
    GuardRule(
        name="confirmRoomPositions 引用",
        check=lambda sources: [
            rel + " 仍引用 confirmRoomPositions：会写 confirmedRooms"
            for rel, raw in sources.items()
            if "confirmRoomPositions" in strip_comments(raw)
        ],
        bad_sample=lambda: {
            REL_PREFIX + "ui/PioneerUiLogic.kt": "fun confirmRoomPositions() {}\n",
        },
        expected="confirmRoomPositions",
    ),
    GuardRule(
        name="confirmedRooms 赋值",
        check=lambda sources: [
            rel + " 仍在构造 confirmedRooms：写入路径没删干净"
            for rel, raw in sources.items()
            if "confirmedRooms =" in strip_comments(raw)
        ],
        bad_sample=lambda: {
            BAD_UI_REL: "private val confirmedRooms = emptySet<String>()\n",
        },
        expected="confirmedRooms",
    ),
]

READONLY_RULES = [
    GuardRule(
        name="只读清单不再由 roomConfirmRows 驱动",
        check=lambda main: []
        if "roomConfirmRows(configState, null)" in main
        else ["「地点清单（调试）」不再由 roomConfirmRows 驱动：只读清单被删了"],
        bad_sample=lambda: "",
        expected="roomConfirmRows",
    ),
    GuardRule(
        name="只读清单标题",
        check=lambda main: []
        if 'SectionTitle("地点清单（调试）")' in main
        else ["缺少「地点清单（调试）」标题：调试清单不在了"],
        bad_sample=lambda: "",
        expected="地点清单（调试）",
    ),
    GuardRule(
        name="来源列",
        check=lambda main: []
        if "row.sourceLabel" in main
        else ["清单行不再显示来源：诊断信息丢了"],
        bad_sample=lambda: "",
        expected="来源",
    ),
    GuardRule(
        name="坐标列",
        check=lambda main: []
        if "row.coordText" in main
        else ["清单行不再显示坐标：诊断信息丢了"],
        bad_sample=lambda: "",
        expected="坐标",
    ),
    GuardRule(
        name="能否签文案",
        check=lambda main: []
        if "roomConfirmStatusLabel(row)" in main
        else ["清单行不再显示能否签：README 承诺的「可签 / 拒签」没渲染"],
        bad_sample=lambda: "",
        expected="能否签",
    ),
    GuardRule(
        name="旧已标记/未标记文案",
        check=lambda main: [
            "清单仍出现「已标记 / 未标记」：去掉确认动作后这是过期文案"
        ]
        if ("已标记" in main or "未标记" in main)
        else [],
        bad_sample=lambda: 'Text("已标记")\n',
        expected="已标记",
    ),
    GuardRule(
        name="地图选点入口",
        check=lambda main: []
        if ('Text("地图选点")' in main and "openBuildingMap(row.roomName" in main)
        else ["清单行缺少「地图选点」：唯一的绑定入口没了"],
        bad_sample=lambda: "",
        expected="地图选点",
    ),
]


def read(rel: str) -> str:
    path = UI / rel
    assert path.is_file(), "找不到 " + rel
    return path.read_text(encoding="utf-8")


def iter_ui_sources() -> dict[str, str]:
    """收集写入守门该覆盖的 UI 主源码：`MainActivity.kt` + `ui/**`。

    `data/` 不在其中：`SignerStateDtos.kt` 对 `confirmedRooms` 的赋值是编解码与
    迁移（合法读写），把它算进来只会逼守门写豁免。
    """
    sources: dict[str, str] = {}
    for path in sorted(UI.rglob("*.kt")):
        rel = path.relative_to(UI).as_posix()
        if rel != "MainActivity.kt" and not rel.startswith("ui/"):
            continue
        sources[REL_PREFIX + rel] = path.read_text(encoding="utf-8")
    return sources


def write_path_problems(sources: dict[str, str]) -> list[str]:
    """写 `confirmedRooms` 的第二入口必须从全部 UI 主源码里彻底消失。"""
    return run_rules(WRITE_RULES, sources)


def readonly_list_problems(main: str) -> list[str]:
    """「教室配置」保留为只读诊断清单，绑定入口只剩地图选点。"""
    return run_rules(READONLY_RULES, strip_comments(main))


def main_source_hits(needle: str) -> list[str]:
    """在主源码里数某个符号出现在哪些文件（不含测试）。"""
    hits: list[str] = []
    for root in (APP_MAIN, CORE_MAIN):
        for path in root.rglob("*.kt"):
            if needle in path.read_text(encoding="utf-8"):
                hits.append(str(path.relative_to(REPO)))
    return hits


# ---------------------------------------------------------------------------
# 正向契约
# ---------------------------------------------------------------------------

def test_确认写入入口已从全部UI主源码消失():
    problems = write_path_problems(iter_ui_sources())
    assert problems == [], "\n".join(problems)


def test_主源码不再引用confirmRoomPositions():
    hits = main_source_hits("confirmRoomPositions")
    assert hits == [], "确认写入函数仍被主源码引用：" + ", ".join(hits)


def test_教室配置仍是只读诊断清单():
    problems = readonly_list_problems(read("MainActivity.kt"))
    assert problems == [], "\n".join(problems)


def test_写入守门排除data目录的合法读写():
    rels = iter_ui_sources().keys()
    assert not any("/data/" in rel for rel in rels), "写入守门不应扫描 data/ 的编解码"
    # 排除是必要的：迁移/编解码确实在 data/ 里给 confirmedRooms 赋值。
    dto = (UI / "data" / "SignerStateDtos.kt").read_text(encoding="utf-8")
    assert "confirmedRooms =" in dto, "data 目录已不再读写 confirmedRooms，排除理由过期了"


# ---------------------------------------------------------------------------
# 反向契约：每条规则都必须自证会红
# ---------------------------------------------------------------------------

def test_每条写入守门规则都会红():
    assert_all_rules_red(WRITE_RULES)


def test_每条只读清单规则都会红():
    assert_all_rules_red(READONLY_RULES)
