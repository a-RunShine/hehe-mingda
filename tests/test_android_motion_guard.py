# -*- coding: utf-8 -*-
"""导航动效状态机的源码守门（复盘 2.1：非有限 / 超大帧间隔）。

为什么需要它
    PillSpring.step 直接调用方可能传入 NaN、Infinity 或异常大的帧间隔；没有上限的
    子步循环会在主线程卡死，NaN 会让胶囊位置发散。SecondaryNavModel.advance 用
    coerceAtLeast(0f) 挡不住 NaN，会把 elapsedMs 永久污染成 NaN。JVM 单测覆盖行为，
    这里再钉住源码结构，避免以后重构时悄悄删掉守卫或钳位。

每一条规则都用 `GuardRule` 登记，并在真实源码上注入单一坏样本自证会红。

跑法：python -m pytest tests/test_android_motion_guard.py -q
"""
from __future__ import annotations

import re
from functools import lru_cache
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules
from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
ANDROID = REPO / "android"

NAV_MOTION = "app/src/main/kotlin/edu/swun/aci/app/ui/app/NavMotion.kt"
MODEL = "app/src/main/kotlin/edu/swun/aci/app/ui/app/SecondaryNavModel.kt"
APP_ROOT = "app/src/main/kotlin/edu/swun/aci/app/ui/app/AppRoot.kt"
NAV_HOST = "app/src/main/kotlin/edu/swun/aci/app/ui/app/SecondaryNavHost.kt"

FILES = (NAV_MOTION, MODEL, APP_ROOT, NAV_HOST)


@lru_cache(maxsize=1)
def _source_map() -> dict[str, str]:
    return {rel: (ANDROID / rel).read_text(encoding="utf-8") for rel in FILES}


def _sources() -> dict[str, str]:
    return dict(_source_map())


def _with(sources: dict[str, str], rel: str, text: str) -> dict[str, str]:
    return {**sources, rel: text}


def read(rel: str) -> str:
    src = _source_map().get(rel)
    assert src is not None, "找不到 " + rel
    return src


def _fun_body(source: str, signature: str) -> str:
    idx = source.find(signature)
    if idx < 0:
        return ""
    brace = source.find("{", idx)
    if brace < 0:
        return ""
    depth = 0
    for i in range(brace, len(source)):
        if source[i] == "{":
            depth += 1
        elif source[i] == "}":
            depth -= 1
            if depth == 0:
                return source[brace : i + 1]
    return ""


def _first_if_return_conditions(text: str) -> str | None:
    """Return the condition of the first `if (...) return ...` guard (balanced parens)."""
    cursor = 0
    while True:
        match = re.search(r"if\s*\(", text[cursor:])
        if not match:
            return None
        open_idx = cursor + match.end() - 1
        depth = 0
        close_idx = -1
        for i in range(open_idx, len(text)):
            if text[i] == "(":
                depth += 1
            elif text[i] == ")":
                depth -= 1
                if depth == 0:
                    close_idx = i
                    break
        if close_idx < 0:
            return None
        if text[close_idx + 1 :].lstrip().startswith("return"):
            return text[open_idx + 1 : close_idx]
        cursor = close_idx + 1


def _step_body(source: str) -> str:
    nav = strip_comments(source.get(NAV_MOTION, ""))
    return _fun_body(nav, "fun step(dt: Float)")


def pill_step_finite_guard_problems(sources: dict[str, str]) -> list[str]:
    """PillSpring.step 在进入积分子步前拒绝 NaN / 非正帧间隔。"""
    body = _step_body(sources)
    if not body:
        return ["找不到 PillSpring.step：弹簧帧推进没有落点"]
    while_idx = body.find("while")
    prefix = body[:while_idx] if while_idx >= 0 else body
    conditions = _first_if_return_conditions(prefix)
    if conditions is None:
        return ["PillSpring.step 缺少 if (...) return 输入守卫（!dt.isFinite / dt <= 0f）：NaN / 非正 dt 会进入积分"]
    problems: list[str] = []
    if "!dt.isFinite()" not in conditions:
        problems.append("PillSpring.step 没有检查 !dt.isFinite()：NaN / Infinity 会污染状态")
    if not re.search(r"dt\s*<=\s*0f", conditions):
        problems.append("PillSpring.step 没有检查 dt <= 0f：非正帧间隔会进入积分子步")
    return problems


def pill_step_bounded_problems(sources: dict[str, str]) -> list[str]:
    """PillSpring.step 先钳位超大有限 dt，再用固定小步长循环积分。"""
    body = _step_body(sources)
    if not body:
        return ["找不到 PillSpring.step：弹簧帧推进没有落点"]
    nav = strip_comments(sources.get(NAV_MOTION, ""))
    problems: list[str] = []
    if not re.search(r"remaining\s*=\s*dt\.coerceAtMost\(\s*MAX_FRAME_DT\s*\)", body):
        problems.append("PillSpring.step 没有把 dt 钳到 MAX_FRAME_DT（coerceAtMost 缺失）：超大帧会拖成 ANR")
    if not re.search(r"const\s+val\s+MAX_FRAME_DT\s*:\s*Float\s*=\s*([0-9.]+)f", nav):
        problems.append("PillSpring 缺少 MAX_FRAME_DT 上限常量")
    else:
        cap = float(re.search(r"const\s+val\s+MAX_FRAME_DT\s*:\s*Float\s*=\s*([0-9.]+)f", nav).group(1))
        if not (0.0 < cap <= 0.5):
            problems.append("PillSpring MAX_FRAME_DT 必须落在 (0, 0.5] 秒内，实际 %s" % cap)
    if "while (remaining > 0f)" not in body:
        problems.append("PillSpring.step 缺少有界子步 while (remaining > 0f) 循环")
    if "val h = minOf(remaining, MAX_STEP)" not in body:
        problems.append("PillSpring.step 没有按 MAX_STEP 切分子步：大帧单步积分会发散")
    if "remaining -= h" not in body:
        problems.append("PillSpring.step 子步循环没有递减 remaining：while 可能永不结束")
    if not re.search(r"const\s+val\s+MAX_STEP\s*:\s*Float\s*=\s*1f\s*/\s*240f", nav):
        problems.append("PillSpring MAX_STEP 必须保持 1f / 240f 稳定子步")
    return problems


def secondary_advance_finite_guard_problems(sources: dict[str, str]) -> list[str]:
    """SecondaryNavModel.advance 拒绝非有限 / 非正 deltaMs，不能污染 elapsedMs。"""
    model = strip_comments(sources.get(MODEL, ""))
    body = _fun_body(model, "fun advance(deltaMs: Float)")
    if not body:
        return ["找不到 SecondaryNavModel.advance：二级页转场帧推进没有落点"]
    update_idx = body.find("active.elapsedMs +=")
    if update_idx < 0:
        return ["SecondaryNavModel.advance 没有推进 elapsedMs 的落点"]
    prefix = body[:update_idx]
    conditions = _first_if_return_conditions(prefix)
    if conditions is None:
        return ["SecondaryNavModel.advance 缺少 if (...) return 守卫（!deltaMs.isFinite / deltaMs <= 0f）：NaN 会永久污染 elapsedMs"]
    problems: list[str] = []
    if "!deltaMs.isFinite()" not in conditions:
        problems.append("SecondaryNavModel.advance 没有检查 !deltaMs.isFinite()：NaN / Infinity 会污染 elapsedMs")
    if not re.search(r"deltaMs\s*<=\s*0f", conditions):
        problems.append("SecondaryNavModel.advance 没有检查 deltaMs <= 0f：负增量不应推进转场")
    return problems


def pill_frame_clamp_problems(sources: dict[str, str]) -> list[str]:
    """顶栏胶囊帧循环继续把 dt 钳在 [1/240, 0.05] 秒。"""
    root = strip_comments(sources.get(APP_ROOT, ""))
    body = _fun_body(root, "private suspend fun runPillFrames(")
    if not body:
        return ["找不到 runPillFrames：顶栏胶囊帧循环没有落点"]
    if not re.search(r"\.coerceIn\(\s*1f\s*/\s*240f\s*,\s*0\.05f\s*\)", body):
        return ["runPillFrames 缺少 coerceIn(1f / 240f, 0.05f) 钳位：异常帧间隔会直达 PillSpring.step"]
    return []


def secondary_frame_clamp_problems(sources: dict[str, str]) -> list[str]:
    """二级页宿主帧循环继续把 dt 钳到 64ms 再交给状态机。"""
    host = strip_comments(sources.get(NAV_HOST, ""))
    if not re.search(r"val\s+dt\s*=\s*\(\(now\s*-\s*last\)\s*/\s*1_000_000f\)\.coerceAtMost\(\s*64f\s*\)", host):
        return ["SecondaryPageHost 帧循环缺少 coerceAtMost(64f) 钳位：长帧会直接推进 SecondaryNavModel.advance"]
    if "navigator.advance(dt)" not in host:
        return ["SecondaryPageHost 帧循环没有把钳位后的 dt 交给 navigator.advance(dt)"]
    return []


RULES = [
    GuardRule(
        name="PillSpring.step 拒绝非有限或非正帧间隔",
        check=pill_step_finite_guard_problems,
        bad_sample=lambda: _with(
            _sources(),
            NAV_MOTION,
            read(NAV_MOTION).replace(
                "if (dragging || !dt.isFinite() || dt <= 0f) return",
                "if (dragging) return",
                1,
            ),
        ),
        expected="isFinite",
    ),
    GuardRule(
        name="PillSpring.step 钳位超大有限帧间隔",
        check=pill_step_bounded_problems,
        bad_sample=lambda: _with(
            _sources(),
            NAV_MOTION,
            read(NAV_MOTION).replace(
                "var remaining = dt.coerceAtMost(MAX_FRAME_DT)",
                "var remaining = dt",
                1,
            ),
        ),
        expected="coerceAtMost",
    ),
    GuardRule(
        name="PillSpring.step 保持有界固定子步循环",
        check=pill_step_bounded_problems,
        bad_sample=lambda: _with(
            _sources(),
            NAV_MOTION,
            read(NAV_MOTION).replace(
                "        while (remaining > 0f) {\n"
                "            val h = minOf(remaining, MAX_STEP)\n"
                "            val accel = NavMotionTokens.PillStiffness * (target - position) -\n"
                "                NavMotionTokens.PillDamping * velocity\n"
                "            velocity += accel * h\n"
                "            position += velocity * h\n"
                "            remaining -= h\n"
                "        }",
                "        val accel = NavMotionTokens.PillStiffness * (target - position) -\n"
                "            NavMotionTokens.PillDamping * velocity\n"
                "        velocity += accel * remaining\n"
                "        position += velocity * remaining",
                1,
            ),
        ),
        expected="MAX_STEP",
    ),
    GuardRule(
        name="SecondaryNavModel.advance 拒绝非有限或非正帧增量",
        check=secondary_advance_finite_guard_problems,
        bad_sample=lambda: _with(
            _sources(),
            MODEL,
            read(MODEL).replace(
                "        // 非有限 / 非正帧增量不推进轨道：NaN / Infinity 会污染 elapsedMs，让转场永远收不了尾。\n"
                "        if (!deltaMs.isFinite() || deltaMs <= 0f) return true\n"
                "        active.elapsedMs += deltaMs\n",
                "        active.elapsedMs += deltaMs.coerceAtLeast(0f)\n",
                1,
            ),
        ),
        expected="isFinite",
    ),
    GuardRule(
        name="顶栏胶囊帧循环保持 dt 钳位",
        check=pill_frame_clamp_problems,
        bad_sample=lambda: _with(
            _sources(),
            APP_ROOT,
            read(APP_ROOT).replace(
                "((now - last) / 1_000_000_000f).coerceIn(1f / 240f, 0.05f)",
                "(now - last) / 1_000_000_000f",
                1,
            ),
        ),
        expected="coerceIn",
    ),
    GuardRule(
        name="二级页宿主帧循环保持 dt 钳位",
        check=secondary_frame_clamp_problems,
        bad_sample=lambda: _with(
            _sources(),
            NAV_HOST,
            read(NAV_HOST).replace(
                "val dt = ((now - last) / 1_000_000f).coerceAtMost(64f)",
                "val dt = (now - last) / 1_000_000f",
                1,
            ),
        ),
        expected="coerceAtMost",
    ),
]


def test_真实源码通过动效守卫():
    problems = run_rules(RULES, _sources())
    assert problems == [], "\n".join(problems)


def test_每条动效守卫都有会红的坏样本():
    assert_all_rules_red(RULES)


def test_扫描文件都存在():
    for rel in FILES:
        assert (ANDROID / rel).is_file(), rel + " 不在扫描集合里"


REFLOW_OWNER = "app/src/main/kotlin/edu/swun/aci/app/ui/app/motion/LayoutReflow.kt"
RAW_REFLOW_API = re.compile(
    r"(?m)^[ \t]*import[ \t]+androidx\.compose\.animation\.animateContentSize\b"
    r"|\banimateContentSize\s*\(|::\s*animateContentSize\b"
)


def shared_reflow_api_problems(sources: dict[str, str]) -> list[str]:
    problems: list[str] = []
    for rel, source in sorted(sources.items()):
        if rel == REFLOW_OWNER:
            continue
        code = strip_comments(source)
        for match in RAW_REFLOW_API.finditer(code):
            line = code[:match.start()].count("\n") + 1
            problems.append(f"{rel}:{line}: 使用 Modifier.reflowSize()/ReflowSlot，"
                            "不要绕过共享减弱动效和尺寸动画策略")
    return problems


def _all_production_kotlin() -> dict[str, str]:
    return {path.relative_to(ANDROID).as_posix(): path.read_text(encoding="utf-8")
            for path in (ANDROID / "app/src/main/kotlin").rglob("*.kt")}


RAW_REFLOW_RULES = [
    GuardRule(name="禁止直接导入原始布局动画", check=shared_reflow_api_problems,
              bad_sample=lambda: {APP_ROOT: read(APP_ROOT) + "\nimport androidx.compose.animation.animateContentSize\n"},
              expected="reflowSize"),
    GuardRule(name="禁止别名绕过共享布局动画", check=shared_reflow_api_problems,
              bad_sample=lambda: {APP_ROOT: read(APP_ROOT) + "\nimport androidx.compose.animation.animateContentSize as rawResize\n"},
              expected="reflowSize"),
    GuardRule(name="禁止限定名或星号导入后的原始尺寸动画", check=shared_reflow_api_problems,
              bad_sample=lambda: {APP_ROOT: read(APP_ROOT) + "\nfun bad() = Modifier.animateContentSize()\n"},
              expected="reflowSize"),
    GuardRule(name="禁止捕获原始布局动画引用", check=shared_reflow_api_problems,
              bad_sample=lambda: {APP_ROOT: read(APP_ROOT) + "\nval bad = Modifier::animateContentSize\n"},
              expected="reflowSize"),
]


def test_尺寸动画通过共享模块():
    sources = _all_production_kotlin()
    assert REFLOW_OWNER in sources
    problems = shared_reflow_api_problems(sources)
    assert problems == [], "\n".join(problems)


def test_共享尺寸动画守卫红证明():
    assert_all_rules_red(RAW_REFLOW_RULES)
    assert not shared_reflow_api_problems({
        REFLOW_OWNER: "import androidx.compose.animation.animateContentSize\n"
                      "fun modifier() = Modifier.animateContentSize()",
        APP_ROOT: "// Modifier.animateContentSize()\n"
                  "/* import androidx.compose.animation.animateContentSize */\n"
                  "fun modifier() = Modifier.reflowSize()",
    })
