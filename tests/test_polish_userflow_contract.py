"""No-prose guards for the owned-emulator userflow evidence runner."""
import runpy
from pathlib import Path
from xml.etree.ElementTree import fromstring

import pytest

M = runpy.run_path(str(Path(__file__).resolve().parents[1] /
                       ".claude/skills/verify-mingda/scripts/polish-userflow.py"))
PKG = M["PKG"]


def test_actual_profile_is_not_inferred_from_requested_configuration():
    actual = ("Physical size: 1080x2400\nOverride size: 640x1136", "Override density: 320",
              "1.3", "Night mode: yes")
    assert M["checked_profile"](*actual, "small", 1.3, "dark")["font_scale"] == 1.3
    for i, bad in enumerate(("Override size: 780x1688", "Override density: 440", "1.0", "Night mode: no")):
        mutated = list(actual)
        mutated[i] = bad
        with pytest.raises(ValueError):
            M["checked_profile"](*mutated, "small", 1.3, "dark")


def test_actual_bottom_target_requires_unique_visible_bounds():
    def node(label, bounds, pkg=PKG):
        return f'<node package="{pkg}" text="{label}" bounds="{bounds}"/>'
    def root(*nodes):
        return fromstring("<hierarchy>" + "".join(nodes) + "</hierarchy>")
    bottom = node("课表", "[300,980][360,1030]")
    top = node("课表", "[10,20][80,70]")
    assert M["bottom_target"](root(top, bottom), "课表", 1136) == (300, 980, 360, 1030)
    for invalid in (root(top), root(bottom, node("课表", "[100,980][150,1030]")),
                    root(node("课表", "[300,980][360,1300]")),
                    root(node("课表", "[300,980][360,1030]", "com.other"))):
        with pytest.raises(ValueError):
            M["bottom_target"](invalid, "课表", 1136)


def test_home_dock_label_not_proof_of_home_content():
    assert not M["visible"](fromstring(f'<node package="{PKG}" text="首页"/>'), M["HOME"])
    assert M["visible"](fromstring(f'<node package="{PKG}" text="课堂签到"/>'), M["HOME"])
    assert not M["visible"](fromstring('<node package="other.app" text="课堂签到"/>'), M["HOME"])


def test_configuration_uses_real_schedule_week_not_dock_or_hidden_old_week():
    config = runpy.run_path(str(Path(__file__).resolve().parents[1] /
                                ".claude/skills/verify-mingda/scripts/polish-config-proof.py"))
    def root(*nodes):
        return fromstring("<hierarchy>" + "".join(nodes) + "</hierarchy>")
    nxt=f'<node package="{PKG}" content-desc="下一周" clickable="true" bounds="[316,78][412,171]"/>'
    week=f'<node package="{PKG}" text="第 12 周"/>'
    assert config["displayed_week"](root(nxt,week))==12
    assert config["exact_action"](root(nxt,week),"下一周")== (316,78,412,171)
    for invalid in (root(week),root(nxt),root(nxt,week,f'<node package="{PKG}" text="第 13 周"/>')):
        with pytest.raises(ValueError):
            config["displayed_week"](invalid)
    with pytest.raises(ValueError):
        config["exact_action"](root(nxt,nxt.replace("[316,78][412,171]","[0,0][100,100]")),"下一周")
