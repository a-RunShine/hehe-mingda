#!/usr/bin/env python3
"""Real UI route/selected-week retention across owned-emulator configuration changes."""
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

U = runpy.run_path(str(Path(__file__).with_name("polish-userflow.py")))
PKG = U["PKG"]
require = U["required"]


def displayed_week(root):
    found = {int(match[1]) for n in root.iter("node") if n.get("package") == PKG
             and (match := re.fullmatch(r"第\s*(\d+)\s*周", n.get("text") or ""))}
    require(len(found) == 1 and U["visible"](root, ("下一周",)), "no unique visible schedule week")
    return found.pop()


def exact_action(root, description):
    found = {tuple(map(int, hit.groups())) for n in root.iter("node")
             if n.get("package") == PKG and n.get("content-desc") == description
             and n.get("clickable") == "true" and (hit := re.fullmatch(
                 r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds") or ""))}
    require(len(found) == 1, "ambiguous/missing action " + description)
    x1,y1,x2,y2 = found.pop()
    require(x1<x2 and y1<y2, "invisible action " + description)
    return x1,y1,x2,y2


def run(run_id):
    C = runpy.run_path(str(Path(__file__).with_name("control-mingda")))
    require(re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]*", run_id), "bad run id")
    inst = C["read_instance"](run_id)
    serial = C["serial_of"](inst)
    require(inst.get("run_id")==run_id and inst.get("started_emulator") is True
            and inst.get("serial")==serial and re.fullmatch(r"emulator-\d+",serial), "not an owned AVD")
    adb=[C["adb_bin"](),"-s",serial]
    def call(*args,binary=False):
        return subprocess.run(adb+list(args),check=True,capture_output=True,text=not binary,timeout=100).stdout
    require(call("shell","getprop","ro.kernel.qemu").strip()=="1", "not an emulator")
    require(call("emu","avd","name").splitlines()[0].strip()==inst["avd"],"wrong AVD")
    art=C["artifact_dir"](run_id)
    seed=(art/"seed-demo.log").read_text()
    require("wait_shell: ok=True" in seed and re.search(r"^demo_seeded_lines: [1-9]\d*$",seed,re.M),"seed synthetic demo first")
    paths=call("shell","pm","path",PKG).splitlines()
    require(len(paths)==1 and paths[0].startswith("package:/"),"missing debug APK")
    installed=call("shell","sha256sum",paths[0].partition(":")[2]).split()[0]
    require(installed==U["sha"](inst["apk"]),"wrong candidate APK")
    out=art/"configuration-proof"
    out.mkdir(exist_ok=False)
    result={"scope":"owned synthetic AVD only","apk_sha256":installed,"stages":[],"passed":False}
    def tap(bounds):
        x1,y1,x2,y2=bounds
        call("shell","input","tap",str((x1+x2)//2),str((y1+y2)//2))
    def snap(name, size, font, theme, expect_week=None):
        # Capture configurations after Android completes recreation; retry for transitions but never seed here.
        end=time.monotonic()+15
        while True:
            xml=C["dump_ui"](inst)
            root=ET.fromstring(xml)
            try:
                profile=U["checked_profile"](call("shell","wm","size"),call("shell","wm","density"),
                    call("shell","settings","get","system","font_scale"),call("shell","cmd","uimode","night"),size,font,theme)
                week=displayed_week(root)
                require(expect_week is None or week==expect_week,"selected week changed")
                ok=True
            except ValueError as e:
                ok=False
                reason=str(e)
            if ok or time.monotonic()>=end: break
            time.sleep(.3)
        (out/(name+".xml")).write_text(xml)
        png=call("exec-out","screencap","-p",binary=True)
        require(png.startswith(b"\x89PNG\r\n\x1a\n"),"invalid screenshot")
        (out/(name+".png")).write_bytes(png)
        result["stages"].append({"stage":name,"passed":ok,**({"profile":profile,"week":week} if ok else {"reason":reason})})
        require(ok,f"{name}: {reason if not ok else ''}")
        return root,week
    # Baseline normal/light/font1.0, only restore the same profile here; caller restores original AVD settings.
    try:
        U["checked_profile"](call("shell","wm","size"),call("shell","wm","density"),
            call("shell","settings","get","system","font_scale"),call("shell","cmd","uimode","night"),"normal",1.0,"light")
        home=ET.fromstring(C["dump_ui"](inst))
        require(U["visible"](home,U["HOME"]),"expected synthetic Home")
        tap(U["bottom_target"](home,"课表",1688))
        root,initial=snap("schedule-start","normal",1.0,"light")
        direction="上一周" if initial>1 else "下一周"
        chosen=initial-1 if initial>1 else initial+1
        tap(exact_action(root,direction))
        snap("non-default-week","normal",1.0,"light",chosen)
        call("shell","cmd","uimode","night","yes")
        snap("after-theme","normal",1.0,"dark",chosen)
        call("shell","wm","size","640x1136")
        snap("after-resize","small",1.0,"dark",chosen)
        call("shell","settings","put","system","font_scale","1.5")
        snap("after-font","small",1.5,"dark",chosen)
        call("shell","settings","put","system","font_scale","1.0")
        call("shell","wm","size","780x1688")
        call("shell","cmd","uimode","night","no")
        snap("after-restore","normal",1.0,"light",chosen)
        result["passed"]=True
    except BaseException as e:
        result["failure"]=str(e)
        raise
    finally:
        # Best-effort reset even after a red assertion. The outer owned-run trap restores device defaults.
        for args in (("shell","settings","put","system","font_scale","1.0"),
                     ("shell","wm","size","780x1688"),("shell","cmd","uimode","night","no")):
            try: call(*args)
            except subprocess.SubprocessError: pass
        (out/"result.json").write_text(json.dumps(result,ensure_ascii=False,indent=2)+"\n")
    print(out/"result.json")


if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--run-id",required=True)
    run(p.parse_args().run_id)
