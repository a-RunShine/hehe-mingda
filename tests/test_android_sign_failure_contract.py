# -*- coding: utf-8 -*-
"""签到失败提醒的六条源码契约（#226）。

为什么需要它
    #222 / #223 / #224 已经各自守住了「记录接缝」「首页卡片」「通知」的局部接线；
    但把它们放在一起时，仍有几类跨文件的错位不会被任何一份局部守门抓到：

    - 首页大卡的红态可能绕开投影，直接看原始失败列表；
    - 右上角警告槽可能再长出一条「这节课没签上」，与失败卡互相覆盖；
    - 六类原因里只要有一类绕过 `recordFailure` 直接落盘，「同一条接缝」就名存实亡；
    - 界面层（或某个新页面）可能自己发一次 `signin/sign`，绕开 `ActivitySignExecutor`；
    - 同一个原因文案可能在卡片、通知、页面里各存一份，改一处忘一处；
    - 失败卡与列表可能自己按 `status` 过滤，而不是只渲染投影结果。

    这些都不会让 Kotlin 单测变红：单测喂的是投影/策略的输入，接线错了它仍然全绿。
    所以这里做一份**跨文件**的源码契约，并给每条规则配一个注入坏样本（红证明）。

和既有守门的分工
    - `test_android_sign_failure_card.py`：首页卡片 / 课表入口 / 浮窗入口的局部接线；
    - `test_android_sign_failure_notification.py`：通知路由、文案、深链；
    - 本文件：把六条契约合成一套**全量扫描**，并覆盖上述局部守门没扫到的文件
      （例如新增页面、`SignFailureCard.kt` 自己做状态过滤、全工程另起签到提交路径）。

设计（CODING_STANDARDS 第 1 条：守门必须自证会红）
    每条判据登记成 `GuardRule`（`tests/guard_cases.py`），坏样本是一份「故意写坏的
    源码文本」。`assert_all_rules_red` 遍历规则表；漏了坏样本、坏样本没触发、或触发
    的是别的规则，都会直接变红。

跑法：python -m pytest tests/test_android_sign_failure_contract.py -q
"""
from __future__ import annotations

import re
from functools import lru_cache
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules

# 剥注释只有一份实现（按 Kotlin 词法，保行号）。
from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
ANDROID = REPO / "android"
APP_MAIN = ANDROID / "app" / "src" / "main"
CORE_MAIN = ANDROID / "core-signer" / "src" / "main"
APP_PREFIX = "app/src/main/"

EXECUTOR = "core-signer/src/main/kotlin/edu/swun/aci/signer/ActivitySignExecutor.kt"
ENDPOINTS = "core-signer/src/main/kotlin/edu/swun/aci/signer/SignerEndpoints.kt"
PROJECTOR = "app/src/main/kotlin/edu/swun/aci/app/ui/app/SignFailureProjector.kt"
HOME = "app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeScreen.kt"
ADAPTER = "app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeDutyFactsAdapter.kt"
CARD = "app/src/main/kotlin/edu/swun/aci/app/ui/app/SignFailureCard.kt"
POPUP = "app/src/main/kotlin/edu/swun/aci/app/ui/app/SignFailurePopup.kt"
APPROOT = "app/src/main/kotlin/edu/swun/aci/app/ui/app/AppRoot.kt"
SCHEDULE = "app/src/main/kotlin/edu/swun/aci/app/ui/app/ScheduleScreen.kt"
WARNING = "app/src/main/kotlin/edu/swun/aci/app/ui/app/HomeWarningProjector.kt"
MAIN = "app/src/main/kotlin/edu/swun/aci/app/MainActivity.kt"
# 一个不在 #222/#223 局部守门文件清单里的界面文件：用来证明本契约是全量扫描，
# 而不是只认那几张熟面孔。
ME = "app/src/main/kotlin/edu/swun/aci/app/ui/app/MeScreen.kt"
NOTIFY = "app/src/main/kotlin/edu/swun/aci/app/notify/SignFailureNotification.kt"
CATALOG = "app/src/main/kotlin/edu/swun/aci/app/notify/NotificationCatalog.kt"

SIX_REASONS = (
    "ACTIVITY_EXPIRED",
    "OUT_OF_SCOPE",
    "UNCONFIGURED_ROOM",
    "UNKNOWN_SERVER_REASON",
    "UNKNOWN_STATUS",
    "UNSUPPORTED_SIGN_TYPE",
)


def _iter_sources() -> list[Path]:
    """`app` 与 `core-signer` 的生产源码（不含 build 产物与测试源码）。"""
    out: list[Path] = []
    for root in (APP_MAIN, CORE_MAIN):
        if not root.is_dir():
            continue
        out.extend(
            path
            for path in root.rglob("*.kt")
            if not (set(path.relative_to(root).parts) & {"build", ".gradle", ".kotlin"})
        )
    return sorted(out)


@lru_cache(maxsize=1)
def _source_map() -> dict[str, str]:
    """全量源码文本，键是相对 `android/` 的 posix 路径。

    读一次就缓存：坏样本只覆盖其中一份文本，`_with` 复制字典，不重新读盘。
    """
    return {
        path.relative_to(ANDROID).as_posix(): path.read_text(encoding="utf-8")
        for path in _iter_sources()
    }


def _sources() -> dict[str, str]:
    return dict(_source_map())


def _with(sources: dict[str, str], rel: str, text: str) -> dict[str, str]:
    return {**sources, rel: text}


def read(rel: str) -> str:
    src = _source_map().get(rel)
    assert src is not None, "找不到 " + rel
    return src


def _fun_body(source: str, signature: str) -> str:
    """花括号配对的函数体；坏样本只改这一段，避免改到同名别处。"""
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


def _paren_body(source: str, signature: str) -> str:
    """括号配对的调用参数；用于检查 `HomeWarningFacts(...)` 里有没有混入失败。"""
    idx = source.find(signature)
    if idx < 0:
        return ""
    start = source.find("(", idx)
    if start < 0:
        return ""
    depth = 0
    for i in range(start, len(source)):
        if source[i] == "(":
            depth += 1
        elif source[i] == ")":
            depth -= 1
            if depth == 0:
                return source[start : i + 1]
    return ""


def _call_spans(source: str, signatures: tuple[str, ...]) -> list[tuple[int, int]]:
    """每个调用的参数块位置区间（含函数声明；声明体就是接缝本身）。"""
    spans: list[tuple[int, int]] = []
    for signature in signatures:
        for match in re.finditer(re.escape(signature), source):
            start = source.find("(", match.start())
            if start < 0:
                continue
            depth = 0
            for i in range(start, len(source)):
                if source[i] == "(":
                    depth += 1
                elif source[i] == ")":
                    depth -= 1
                    if depth == 0:
                        spans.append((start, i + 1))
                        break
    return spans


# ---------------------------------------------------------------- 一、首页大卡红态


def hero_gate_problems(sources: dict[str, str]) -> list[str]:
    """大卡只在「有未解决失败且未阻塞」时变红；判断只在投影里做一次。"""
    src = strip_comments(sources.get(PROJECTOR, ""))
    home = strip_comments(sources.get(HOME, ""))
    problems: list[str] = []

    if not re.search(r"shown\s*=\s*rows\.isNotEmpty\(\)\s*&&\s*!\s*facts\.dutyBlocked", src):
        problems.append("投影的可见结论没有排除值守阻塞：阻塞时大卡仍会因失败变红")
    if not re.search(r"highlighted\s*=\s*shown", src):
        problems.append("大卡红态不是由同一份「未解决且未阻塞」结论决定")
    if "it.isOpenAt(facts.nowEpochMillis)" not in src:
        problems.append("投影没有按 OPEN 且未过期过滤：已解决/已过期仍会算进红卡")
    if "it.source != SignFailureSource.MANUAL_TEST" not in src:
        problems.append("投影没有排除手动测试：测试失败会点亮真红卡")
    if "groupBy { it.activityId }" not in src:
        problems.append("投影没有按 activityId 去重：同一活动重试会虚增「N 节课」")

    adapter = strip_comments(sources.get(ADAPTER, ""))
    if "HomeDutyFactsAdapter.of(state, signFailure.home)" not in home:
        problems.append("首页没有把投影结果传给双值守适配器：半卡拿到了原始事实")
    if "signFailure.visible" not in adapter:
        problems.append("课堂半卡没有用投影的 visible 决定是否变红")
    if "AppColors.BadBg" not in home:
        problems.append("课堂半卡没有浅沉红底色")
    if "signFailure.mostUrgent" not in adapter:
        problems.append("课堂半卡的底行没有用最急一条的课程名")
    if re.search(r"state\.signFailures\b", adapter):
        problems.append("课堂半卡直接读原始失败列表：绕过了投影的过期与阻塞过滤")
    return problems


# ---------------------------------------------------------------- 二、右上角警告槽隔离


def warning_slot_problems(sources: dict[str, str]) -> list[str]:
    """右上角警告槽不新增签到失败条目，两处提醒互不覆盖。"""
    projector = strip_comments(sources.get(WARNING, ""))
    facts = _paren_body(strip_comments(sources.get(HOME, "")), "HomeWarningFacts(")
    problems: list[str] = []
    if "SignFailure" in projector or "signFailures" in projector:
        problems.append("右上角警告槽接入了签到失败：两套提醒会互相覆盖")
    if "SignFailure" in facts or "signFailures" in facts:
        problems.append("HomeWarningFacts 混入了签到失败：失败卡与警告槽没有分开")
    return problems


# ---------------------------------------------------------------- 三、六类失败同一接缝


def single_seam_problems(sources: dict[str, str]) -> list[str]:
    """六类原因都走 `recordFailure` 这一个记录接缝，不另开落盘点。"""
    src = strip_comments(sources.get(EXECUTOR, ""))
    problems: list[str] = []

    reasons = sorted(set(re.findall(r"SignFailureReason\.(\w+)", src)))
    if reasons != sorted(SIX_REASONS):
        problems.append(
            "执行器记录的原因不是完整的六类：" + (",".join(reasons) or "（没有）")
        )

    direct = src.count("stateStore.recordSignFailure(")
    if direct != 1:
        problems.append(
            "记录签到失败有 %d 个落盘点：六类原因没有走同一个记录接缝" % direct
        )
    if "recordFailure(" not in src:
        problems.append("找不到 recordFailure：六类原因没有共用记录接缝")
    if "recordRoomFailure(" not in src:
        problems.append("地点失败没有走 recordRoomFailure 收口")

    # 每个原因常量都必须出现在一次 recordFailure / recordRoomFailure 的参数里。
    # 只数「文件里出现过六类」不够：另起一条 `val reason = ...` 再手工落盘同样会漏。
    spans = _call_spans(src, ("recordFailure(", "recordRoomFailure("))
    for match in re.finditer(r"SignFailureReason\.\w+", src):
        if not any(start <= match.start() < end for start, end in spans):
            problems.append(
                "有失败原因绕开记录接缝：" + match.group(0)
                + "（不在 recordFailure / recordRoomFailure 的参数里）"
            )

    if "allowSignProbe.isOutOfScope" not in src:
        problems.append("提交被拒没有按 checkAllowSign 的 isOutOfScope 分类：位置失败与未知原因被混为一谈")
    if "Result.Skipped" not in src:
        problems.append("记录失败后没有保持原来的 Skipped 返回：记录动作改变了控制流")
    return problems


# ---------------------------------------------------------------- 四、唯一的签到提交路径


def _is_sign_submission(code: str) -> bool:
    """`SignerEndpoints.SIGN`（不是 `SIGNIN_DETAIL`）或 `signin/sign` 字面量。"""
    return bool(re.search(r"SignerEndpoints\.SIGN\b", code)) or '"signin/sign"' in code


def sign_path_problems(sources: dict[str, str]) -> list[str]:
    """签到提交只允许从 `ActivitySignExecutor` 发出，界面层不得另起一条。"""
    problems: list[str] = []
    seen_in_executor = False
    for rel, text in sorted(sources.items()):
        code = strip_comments(text)
        if _is_sign_submission(code):
            # 端点定义文件只声明路径，不发请求；其余任何文件都算新提交路径。
            if rel not in (EXECUTOR, ENDPOINTS):
                problems.append(rel + " 绕开 ActivitySignExecutor 发起了签到提交")
            elif rel == EXECUTOR:
                seen_in_executor = True
        if "SignRequestBuilder.build(" in code and rel != EXECUTOR:
            problems.append(rel + " 绕开 ActivitySignExecutor 构造签到提交体")
    if not seen_in_executor:
        problems.append("ActivitySignExecutor 里找不到签到提交：提交路径被搬到别处或删掉了")
    return problems


# ---------------------------------------------------------------- 五、文案统一来源


# 原因 / 按钮 / 列表文案的唯一来源是投影；单条通知标题的唯一来源是通知文案对象。
PROJECTOR_COPY = (
    "位置不在范围",
    "地点没绑定",
    "签到方式不支持",
    "无法确认状态",
    "活动已过期",
    "教务没说原因",
    "教务认为提交的位置不在签到范围内",
    "这间教室还没绑定位置",
    "老师发起的签到方式你还没允许",
    "没法确认这次签上没",
    "这次签到已经结束了",
    "教务没说明原因",
    "赶紧去教室签到吧！",
    "去选点",
    "去签到",
    "立即重试值守",
    "都知道了",
    "已补签成功",
    "节课没签上",
)
NOTIFY_COPY = (
    "点开查看每节课的原因和补签入口",
)
COPY_SOURCE_FILES = {PROJECTOR, NOTIFY, CATALOG}


def copy_source_problems(sources: dict[str, str]) -> list[str]:
    """文案只存在于统一投影 / 通知目录，界面层不写死。"""
    projector = strip_comments(sources.get(PROJECTOR, ""))
    notify = strip_comments(sources.get(NOTIFY, ""))
    problems: list[str] = []

    for text in PROJECTOR_COPY:
        if text not in projector:
            problems.append("统一投影里缺少文案「" + text + "」")
    for text in NOTIFY_COPY:
        if text not in notify:
            problems.append("通知文案里缺少「" + text + "」")

    # 全量扫描界面层 / 通知壳：文案只准出现在来源文件。
    # `core-signer` 的日志文本不算界面文案（例如活动过期的日事件），不在这里扫。
    for rel, text in sorted(sources.items()):
        if not rel.startswith(APP_PREFIX) or rel in COPY_SOURCE_FILES:
            continue
        code = strip_comments(text)
        for literal in PROJECTOR_COPY + NOTIFY_COPY:
            if literal in code:
                problems.append(rel + " 写死了统一文案「" + literal + "」")
    return problems


def notification_catalog_problems(sources: dict[str, str]) -> list[str]:
    """单条通知标题必须覆盖六类原因，且目录里已有的文案从目录取，不再抄一份。"""
    src = strip_comments(sources.get(NOTIFY, ""))
    problems: list[str] = []
    body = _fun_body(src, "fun titleFor(")
    if not body:
        problems.append("找不到 SignFailureNotificationCopy.titleFor：通知标题没有统一入口")
    else:
        for reason in SIX_REASONS:
            if "SignFailureReason." + reason not in body:
                problems.append("通知标题没有覆盖原因 " + reason)
    if "NotificationCatalog.byId" not in src:
        problems.append("通知标题没有从统一通知目录取文案：目录里的条目被抄成了第二份")
    return problems


# ---------------------------------------------------------------- 六、卡片与列表只消费投影


def projection_only_problems(sources: dict[str, str]) -> list[str]:
    """失败卡与列表只渲染投影结果，不自己按状态过滤或拼原因。"""
    card = strip_comments(sources.get(CARD, ""))
    popup = strip_comments(sources.get(POPUP, ""))
    schedule = strip_comments(sources.get(SCHEDULE, ""))
    problems: list[str] = []

    if "fun SignFailureCardBody(state: SignFailureDialogState)" not in card:
        problems.append("单条卡片没有只接收投影结果 SignFailureDialogState")
    if not re.search(r"fun SignFailureListBody\(\s*state: SignFailureListState", card):
        problems.append("列表没有只接收投影结果 SignFailureListState")
    for bad in ("SignFailureStatus", "isOpenAt", "MANUAL_TEST", "SignFailureReason"):
        if bad in card:
            problems.append("卡片层自己过滤或判断失败事实：" + bad)

    if "projection: SignFailureProjection" not in popup:
        problems.append("浮窗组装没有消费 SignFailureProjection")
    if "failureRows: List<SignFailureRow>" not in schedule:
        problems.append("课表页没有消费投影后的 SignFailureRow：拿到的是原始事实")
    if re.search(r"failureRows:\s*List<SignFailure>", schedule):
        problems.append("课表页直接拿原始失败列表：绕过了投影")
    if "projection = signFailure" not in strip_comments(sources.get(APPROOT, "")):
        problems.append("AppRoot 没有把投影交给浮窗组装")

    # 其余界面文件不得自己按生命周期过滤（过滤只有投影一处）。
    for rel in (HOME, APPROOT, SCHEDULE, MAIN):
        code = strip_comments(sources.get(rel, ""))
        for bad in ("isOpenAt", "MANUAL_TEST", "SignFailureStatus"):
            if bad in code:
                problems.append(rel + " 自己过滤失败事实：" + bad)
    return problems


# ---------------------------------------------------------------- 规则登记


RULES = [
    GuardRule(
        name="大卡红态排除阻塞",
        check=hero_gate_problems,
        # 删除形态：把「未阻塞」条件拿掉。
        bad_sample=lambda: _with(
            _sources(),
            PROJECTOR,
            read(PROJECTOR).replace(
                "val shown = rows.isNotEmpty() && !facts.dutyBlocked",
                "val shown = rows.isNotEmpty()",
            ),
        ),
        expected="阻塞",
    ),
    GuardRule(
        name="大卡红态不绕过投影",
        check=hero_gate_problems,
        # 绕过形态：表面结构都在，只把红态改成由另一个字段决定。
        bad_sample=lambda: _with(
            _sources(),
            ADAPTER,
            read(ADAPTER).replace("signFailure.visible", "true", 1),
        ),
        expected="visible",
    ),
    GuardRule(
        name="大卡不直接读原始事实",
        check=hero_gate_problems,
        bad_sample=lambda: _with(
            _sources(),
            HOME,
            read(HOME).replace(
                "HomeDutyFactsAdapter.of(state, signFailure.home)",
                "HomeDutyFactsAdapter.of(state, HomeSignFailureState())",
                1,
            ),
        ),
        expected="投影结果",
    ),
    GuardRule(
        name="警告槽不接签到失败",
        check=warning_slot_problems,
        bad_sample=lambda: _with(
            _sources(),
            WARNING,
            read(WARNING) + "\nprivate val leaked: SignFailure? = null\n",
        ),
        expected="警告槽",
    ),
    GuardRule(
        name="六类失败走同一记录接缝",
        check=single_seam_problems,
        # 绕过形态：保留唯一接缝，另加一个直接落盘点。
        bad_sample=lambda: _with(
            _sources(),
            EXECUTOR,
            read(EXECUTOR)
            + "\nprivate suspend fun leaked(f: SignFailure) { stateStore.recordSignFailure(f) }\n",
        ),
        expected="同一个记录接缝",
    ),
    GuardRule(
        name="失败原因不得绕开接缝",
        check=single_seam_problems,
        # 保留六类常量与 recordFailure，只把其中一个原因先存到局部变量再手工处理。
        bad_sample=lambda: _with(
            _sources(),
            EXECUTOR,
            read(EXECUTOR).replace(
                "        val submission = submitWithRetry(body, recovery)",
                "        val leakedReason = SignFailureReason.OUT_OF_SCOPE\n"
                "        val submission = submitWithRetry(body, recovery)",
                1,
            ),
        ),
        expected="绕开记录接缝",
    ),
    GuardRule(
        name="位置失败按 isOutOfScope 分类",
        check=single_seam_problems,
        bad_sample=lambda: _with(
            _sources(),
            EXECUTOR,
            re.sub(r"allowSignProbe\.isOutOfScope", "true", read(EXECUTOR)),
        ),
        expected="isOutOfScope",
    ),
    GuardRule(
        name="界面层不得另起签到提交",
        check=sign_path_problems,
        bad_sample=lambda: _with(
            _sources(),
            ME,
            read(ME)
            + '\nprivate fun leaked(t: PageTransport) { t.fetch(SignerEndpoints.SIGN, "POST", "{}") }\n',
        ),
        expected="ActivitySignExecutor",
    ),
    GuardRule(
        name="签到提交仍在执行器",
        check=sign_path_problems,
        # 删除形态：执行器不再发签到提交，提交路径整体消失。
        bad_sample=lambda: _with(
            _sources(),
            EXECUTOR,
            read(EXECUTOR).replace(
                'transport.fetch(SignerEndpoints.SIGN, "POST", bodyJson)',
                'transport.fetch(SignerEndpoints.SIGNIN_DETAIL, "POST", bodyJson)',
            ),
        ),
        expected="提交路径",
    ),
    GuardRule(
        name="界面层不写死失败文案",
        check=copy_source_problems,
        bad_sample=lambda: _with(
            _sources(),
            ME,
            read(ME) + '\nprivate fun leaked() { Text("赶紧去教室签到吧！") }\n',
        ),
        expected="写死",
    ),
    GuardRule(
        name="统一投影保留全部文案",
        check=copy_source_problems,
        bad_sample=lambda: _with(
            _sources(),
            PROJECTOR,
            read(PROJECTOR).replace('"位置不在范围"', '""', 1),
        ),
        expected="统一投影里缺少",
    ),
    GuardRule(
        name="通知标题从统一目录取文案",
        check=notification_catalog_problems,
        bad_sample=lambda: _with(
            _sources(),
            NOTIFY,
            read(NOTIFY).replace("NotificationCatalog.byId", "null"),
        ),
        expected="通知目录",
    ),
    GuardRule(
        name="卡片不自己过滤失败事实",
        check=projection_only_problems,
        bad_sample=lambda: _with(
            _sources(),
            CARD,
            read(CARD) + "\nprivate val leaked = SignFailureStatus.OPEN\n",
        ),
        expected="卡片层",
    ),
    GuardRule(
        name="课表页消费投影行",
        check=projection_only_problems,
        bad_sample=lambda: _with(
            _sources(),
            SCHEDULE,
            read(SCHEDULE).replace(
                "failureRows: List<SignFailureRow>",
                "failureRows: List<SignFailure>",
                1,
            ),
        ),
        expected="原始",
    ),
]


def test_签到失败六条源码契约都成立() -> None:
    problems = run_rules(RULES, _sources())
    assert problems == [], "\n".join(problems)


def test_每条签到失败契约都有会红的坏样本() -> None:
    assert_all_rules_red(RULES)


def test_扫描集合覆盖到契约文件() -> None:
    """防「rglob 返回空 / 路径改名 -> 所有规则永远绿」。"""
    names = set(_source_map())
    assert len(names) >= 100, "只扫到 %d 个 Kotlin 源文件" % len(names)
    for required in (
        EXECUTOR,
        PROJECTOR,
        HOME,
        CARD,
        POPUP,
        APPROOT,
        SCHEDULE,
        WARNING,
        NOTIFY,
        CATALOG,
        ENDPOINTS,
    ):
        assert required in names, required + " 不在源码契约的扫描集合里"
