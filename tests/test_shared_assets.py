# -*- coding: utf-8 -*-
"""共享素材与 Android 资产 / 点位表的一致性守门。

守三件事
    1. `docs/shared-assets/campus-map.jpg` 与 `android/app/src/main/assets/campus-map.jpg`
       逐字节一致（sha256 相同）。
    2. `docs/shared-assets/buildings.js` 的 22 个点位与 `CampusMap.points` 逐字段一致。
    3. `BuildingRegistry.all` 的内置楼栋都能在 `buildings.js` 找到同名同坐标的原始点。

每条规则登记成 `GuardRule`，坏样本由一个字节 / 一个字段的漂移构造，由
`assert_all_rules_red` 证明会红。
"""
from __future__ import annotations

import hashlib
import json
import re
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules

REPO = Path(__file__).resolve().parent.parent
DOCS_IMAGE = REPO / "docs" / "shared-assets" / "campus-map.jpg"
ASSET_IMAGE = REPO / "android" / "app" / "src" / "main" / "assets" / "campus-map.jpg"
BUILDINGS_JS = REPO / "docs" / "shared-assets" / "buildings.js"
CAMPUS_MAP = (
    REPO
    / "android"
    / "core-signer"
    / "src"
    / "main"
    / "kotlin"
    / "edu"
    / "swun"
    / "aci"
    / "signer"
    / "CampusMap.kt"
)
BUILDING_REGISTRY = (
    REPO
    / "android"
    / "core-signer"
    / "src"
    / "main"
    / "kotlin"
    / "edu"
    / "swun"
    / "aci"
    / "signer"
    / "BuildingRegistry.kt"
)


def _read_text(path: Path) -> str:
    assert path.is_file(), "找不到 %s" % path
    return path.read_text(encoding="utf-8")


def _sample() -> dict:
    return {
        "docs_image": DOCS_IMAGE.read_bytes(),
        "asset_image": ASSET_IMAGE.read_bytes(),
        "buildings_js": _read_text(BUILDINGS_JS),
        "campus_map": _read_text(CAMPUS_MAP),
        "registry": _read_text(BUILDING_REGISTRY),
    }


def _image_problems(sample: dict) -> list[str]:
    docs = hashlib.sha256(sample["docs_image"]).hexdigest()
    asset = hashlib.sha256(sample["asset_image"]).hexdigest()
    if docs != asset:
        return [
            "campus-map.jpg 不一致：docs/shared-assets 与 android assets 应逐字节相同"
        ]
    return []


def _parse_buildings_js(text: str) -> list[dict]:
    entries: list[dict] = []
    for line in text.splitlines():
        line = line.strip().rstrip(",")
        if not line.startswith('{"name"'):
            continue
        item = json.loads(line)
        entries.append(item)
    return entries


def _parse_campus_points(text: str) -> list[dict]:
    entries: list[dict] = []
    for match in re.finditer(
        r'CampusMapPoint\(\s*"([^"]+)"\s*,\s*([0-9.]+)\s*,\s*([0-9.]+)\s*,\s*([0-9.]+)\s*,\s*([0-9.]+)\s*\)',
        text,
    ):
        name, x, y, lat, lon = match.groups()
        entries.append(
            {
                "name": name,
                "x": float(x),
                "y": float(y),
                "lat": float(lat),
                "lon": float(lon),
            }
        )
    return entries


def _same_point(left: dict, right: dict) -> bool:
    if left["name"] != right["name"]:
        return False
    for key in ("x", "y", "lat", "lon"):
        if abs(float(left[key]) - float(right[key])) > 1e-9:
            return False
    return True


def _points_problems(sample: dict) -> list[str]:
    js_entries = _parse_buildings_js(sample["buildings_js"])
    kotlin_entries = _parse_campus_points(sample["campus_map"])
    if not js_entries or not kotlin_entries:
        return ["buildings.js 或 CampusMap.points 解析为空，守门无法对拍"]
    problems: list[str] = []
    if len(js_entries) != len(kotlin_entries):
        problems.append(
            "buildings.js 与 CampusMap.points 数量不一致：%d != %d"
            % (len(js_entries), len(kotlin_entries))
        )
    for index, (left, right) in enumerate(zip(js_entries, kotlin_entries)):
        if not _same_point(left, right):
            problems.append(
                "buildings.js 与 CampusMap.points 第 %d 项不一致：%r != %r"
                % (index + 1, left, right)
            )
    return problems


def _balanced_calls(source: str, call: str) -> list[str]:
    calls: list[str] = []
    start = 0
    while True:
        idx = source.find(call, start)
        if idx < 0:
            break
        pos = idx + len(call)
        depth = 1
        while pos < len(source) and depth > 0:
            if source[pos] == "(":
                depth += 1
            elif source[pos] == ")":
                depth -= 1
            pos += 1
        if depth == 0:
            calls.append(source[idx + len(call) : pos - 1])
        start = pos
    return calls


def _parse_registry(text: str) -> list[dict]:
    entries: list[dict] = []
    for body in _balanced_calls(text, "Building("):
        name = re.search(r'name\s*=\s*"([^"]+)"', body)
        lat = re.search(r"latitude\s*=\s*([0-9.]+)", body)
        lon = re.search(r"longitude\s*=\s*([0-9.]+)", body)
        if not (name and lat and lon):
            continue
        entries.append(
            {
                "name": name.group(1),
                "latitude": float(lat.group(1)),
                "longitude": float(lon.group(1)),
            }
        )
    return entries


def _registry_problems(sample: dict) -> list[str]:
    js_entries = _parse_buildings_js(sample["buildings_js"])
    registry = _parse_registry(sample["registry"])
    if not js_entries or not registry:
        return ["buildings.js 或 BuildingRegistry.all 解析为空，守门无法对拍"]
    by_name = {entry["name"]: entry for entry in js_entries}
    problems: list[str] = []
    for building in registry:
        point = by_name.get(building["name"])
        if point is None:
            problems.append(
                "BuildingRegistry 的 %s 在 buildings.js 中找不到同名点位" % building["name"]
            )
            continue
        if (
            abs(building["latitude"] - float(point["lat"])) > 1e-9
            or abs(building["longitude"] - float(point["lon"])) > 1e-9
        ):
            problems.append(
                "BuildingRegistry 的 %s 地图原始坐标与 buildings.js 不一致" % building["name"]
            )
    return problems


RULES = [
    GuardRule(
        name="campus-map.jpg 两份资产逐字节一致",
        check=_image_problems,
        bad_sample=lambda: _image_bad(),
        expected="campus-map.jpg",
    ),
    GuardRule(
        name="buildings.js 与 CampusMap.points 逐字段一致",
        check=_points_problems,
        bad_sample=lambda: _points_bad(),
        expected="CampusMap.points",
    ),
    GuardRule(
        name="BuildingRegistry 内置楼栋坐标来自 buildings.js",
        check=_registry_problems,
        bad_sample=lambda: _registry_bad(),
        expected="BuildingRegistry",
    ),
]


def _image_bad() -> dict:
    sample = _sample()
    data = bytearray(sample["docs_image"])
    data[-1] ^= 0xFF
    sample["docs_image"] = bytes(data)
    return sample


def _points_bad() -> dict:
    sample = _sample()
    old = '"x":77.689'
    assert old in sample["buildings_js"], "buildings.js 缺少坏样本锚点"
    sample["buildings_js"] = sample["buildings_js"].replace(old, '"x":77.690', 1)
    return sample


def _registry_bad() -> dict:
    sample = _sample()
    old = "latitude = 30.5656219"
    assert old in sample["registry"], "BuildingRegistry 缺少坏样本锚点"
    sample["registry"] = sample["registry"].replace(old, "latitude = 30.5656200", 1)
    return sample


# ---------------------------------------------------------------------------
# 正向契约 + 红证明
# ---------------------------------------------------------------------------

def test_shared_assets_match_android_sources():
    problems = run_rules(RULES, _sample())
    assert problems == [], "\n".join(problems)


def test_every_rule_has_red_proof():
    assert_all_rules_red(RULES)


def test_mutated_temp_copy_breaks_byte_equality(tmp_path: Path):
    copy = tmp_path / "campus-map.jpg"
    data = bytearray(DOCS_IMAGE.read_bytes())
    data[0] ^= 0xFF
    copy.write_bytes(bytes(data))
    problems = _image_problems(
        {"docs_image": copy.read_bytes(), "asset_image": ASSET_IMAGE.read_bytes()}
    )
    assert any("campus-map.jpg" in item for item in problems), problems
