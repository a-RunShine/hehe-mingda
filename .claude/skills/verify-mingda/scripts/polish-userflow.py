#!/usr/bin/env python3
"""Real tab input/visibility and screenshots at an exact display/font/theme profile."""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import runpy
import subprocess
import time
import xml.etree.ElementTree as ET

PKG = "com.hehe.mingda.debug"
SIZES = {"small": (640, 1136), "normal": (780, 1688)}
PAGES = (("课表", "schedule", ("下一周",)), ("我的", "me", ("常用", "教务账号")),
         ("首页", "return-home", ("课堂签到", "今日课表")))
HOME = ("课堂签到", "今日课表", "图书馆 · 五区选座")


def required(value, why):
    if not value:
        raise ValueError(why)


def checked_profile(size, density, font, night, expected_size, expected_font, expected_theme):
    def effective(value):
        return value.strip().splitlines()[-1].split(":")[-1].strip()
    required(effective(size) == "%sx%s" % SIZES[expected_size], "unexpected effective screen size")
    required(effective(density) == "320", "unexpected effective density")
    required(float(font.strip()) == expected_font, "unexpected system font scale")
    required(night.strip() == "Night mode: " + ("yes" if expected_theme == "dark" else "no"),
             "unexpected system night mode")
    return {"size": effective(size), "density": effective(density), "font_scale": float(font.strip()),
            "theme": expected_theme}


def visible(root, markers):
    return any(n.get("package") == PKG and any(
        marker in ((n.get("text") or "") + " " + (n.get("content-desc") or "")) for marker in markers
    ) for n in root.iter("node"))


def bottom_target(root, label, height):
    bounds = []
    for n in root.iter("node"):
        if n.get("package") != PKG or label not in (n.get("text"), n.get("content-desc")):
            continue
        raw = n.get("bounds") or ""
        fields = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", raw)
        if fields:
            b = tuple(map(int, fields.groups()))
            if b[0] < b[2] and b[1] < b[3] and b[1] > height * .7 and b[3] <= height:
                bounds.append(b)
    # A duplicate at the top must not steal a dock tap. Ambiguous bottom targets fail closed.
    unique = sorted(set(bounds))
    required(len(unique) == 1, f"no unique visible bottom target {label}; no input sent")
    return unique[0]


def sha(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def run(args):
    c = runpy.run_path(str(Path(__file__).with_name("control-mingda")))
    required(re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]*", args.run_id), "invalid owned run ID")
    inst = c["read_instance"](args.run_id)
    serial = c["serial_of"](inst)
    required(inst.get("run_id") == args.run_id and inst.get("started_emulator") is True
             and inst.get("serial") == serial and re.fullmatch(r"emulator-\d+", serial), "not an owned emulator")
    adb = [c["adb_bin"](), "-s", serial]

    def call(*cmd, binary=False):
        return subprocess.run(adb + list(cmd), capture_output=True, check=True,
                              text=not binary, timeout=100).stdout

    required(call("shell", "getprop", "ro.kernel.qemu").strip() == "1", "not an emulator")
    required(call("emu", "avd", "name").splitlines()[0].strip() == inst["avd"], "wrong AVD")
    art = c["artifact_dir"](args.run_id)
    seed = (art / "seed-demo.log").read_text()
    required("wait_shell: ok=True" in seed and re.search(r"^demo_seeded_lines: [1-9]\d*$", seed, re.M),
             "seed the synthetic debug fixture before using this proof")
    profile = checked_profile(call("shell", "wm", "size"), call("shell", "wm", "density"),
                              call("shell", "settings", "get", "system", "font_scale"),
                              call("shell", "cmd", "uimode", "night"),
                              args.size, args.font, args.theme)
    paths = call("shell", "pm", "path", PKG).splitlines()
    required(len(paths) == 1 and paths[0].startswith("package:/"), "missing synthetic debug APK")
    installed = call("shell", "sha256sum", paths[0].partition(":")[2]).split()[0]
    required(installed == sha(inst["apk"]), "installed APK differs from the candidate")
    out = art / f"font-{args.theme}-{args.size}-{args.font:.1f}"
    out.mkdir(exist_ok=False)
    result = dict(condition=profile, apk_sha256=installed, scope="owned emulator, synthetic demo; no school writes",
                  pages=[], passed=False)

    def snapshot(stage, markers):
        deadline = time.monotonic() + 12
        while True:
            xml = c["dump_ui"](inst)
            root = ET.fromstring(xml)
            if visible(root, markers) or time.monotonic() >= deadline:
                break
            time.sleep(.25)
        (out / f"{stage}.xml").write_text(xml)
        image = call("exec-out", "screencap", "-p", binary=True)
        required(image.startswith(b"\x89PNG\r\n\x1a\n"), "invalid screen capture")
        (out / f"{stage}.png").write_bytes(image)
        return root, visible(root, markers)

    try:
        root, ok = snapshot("home", HOME)
        result["pages"].append(dict(screen="home", content_visible=ok))
        required(ok, "Home content not visible before input")
        for label, stage, markers in PAGES:
            b = bottom_target(root, label, SIZES[args.size][1])
            call("shell", "input", "tap", str((b[0] + b[2]) // 2), str((b[1] + b[3]) // 2))
            root, ok = snapshot(stage, markers)
            result["pages"].append(dict(screen=stage, hitbox_px=b, content_visible=ok))
            required(ok, f"{stage} content not visible after real tap")
        result["passed"] = True
    except BaseException as exc:
        result["failure"] = str(exc)
        raise
    finally:
        (out / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n")
    print(out / "result.json")


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--run-id", required=True)
    p.add_argument("--size", choices=tuple(SIZES), required=True)
    p.add_argument("--theme", choices=("light", "dark"), required=True)
    p.add_argument("--font", type=float, choices=(1.0, 1.3, 1.5), required=True)
    run(p.parse_args())


if __name__ == "__main__":
    main()
