# -*- coding: utf-8 -*-
"""桌面组件不得把第三方课表打进安装包，也不得留着没用的旧布局。

判定放在纯函数里：给一个临时目录种上 timetable.json，守门必须报出来。
仓库自己的 android/ 目录则必须是干净的。
"""
from __future__ import annotations

from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
ANDROID = REPO / "android"


def packaged_timetable_files(root: Path) -> list[Path]:
    """root 下所有名为 timetable.json 的文件。"""
    if not root.is_dir():
        return []
    return sorted(path for path in root.rglob("timetable.json") if path.is_file())


def dead_widget_layouts(root: Path) -> list[Path]:
    """旧的整页 XML 布局。现在只保留一张画布。"""
    layout = root / "app" / "src" / "main" / "res" / "layout"
    names = ("widget_swun_small.xml", "widget_swun_medium.xml")
    return [layout / name for name in names if (layout / name).is_file()]


def canvas_hides_talkback(root: Path) -> bool:
    """画布把 contentDescription 写成 @null，读屏就什么也读不出来。"""
    canvas = root / "app" / "src" / "main" / "res" / "layout" / "widget_swun_canvas.xml"
    if not canvas.is_file():
        return True
    return 'contentDescription="@null"' in canvas.read_text(encoding="utf-8")


def test_安装包里没有第三方课表也没有废旧组件布局():
    assert packaged_timetable_files(ANDROID) == []
    assert dead_widget_layouts(ANDROID) == []
    assert canvas_hides_talkback(ANDROID) is False


def test_守门能抓到种进去的课表和废布局(tmp_path: Path):
    planted = tmp_path / "app" / "src" / "main"
    assets = planted / "assets"
    assets.mkdir(parents=True)
    (assets / "timetable.json").write_text("{}\n", encoding="utf-8")
    layout = planted / "res" / "layout"
    layout.mkdir(parents=True)
    (layout / "widget_swun_small.xml").write_text("<x/>\n", encoding="utf-8")
    (layout / "widget_swun_canvas.xml").write_text(
        '<ImageView android:contentDescription="@null" />\n',
        encoding="utf-8",
    )
    assert packaged_timetable_files(tmp_path)
    assert dead_widget_layouts(tmp_path)
    assert canvas_hides_talkback(tmp_path) is True
