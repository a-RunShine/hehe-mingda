# -*- coding: utf-8 -*-
"""图书馆座位（Issue #107 阶段 1–3）的模块边界、写契约、签到签退编排、账本、调度与文档同步守门。

守什么
    1. `:core-seat` 独立于校园四站枚举与 6 个认证 Cookie 名单，不引用 `CampusSite` /
       `AuthSessionCookies` / `CampusSession`，也不出现 `removeAllCookies`。
    2. 写接口路径只在核心写适配器；App 侧不出现 `/data/apps/seat/submit` 等写路径。
    3. 写适配器覆盖选座页识别（token / submit_enc）、真实 submit 路径、取消与真实签到 / 签退路径
       （`sign?id=` / `signback?id=`，不发页面 token / 签名），不再返回 NOT_IMPLEMENTED。
    4. 预约账本独立文件 `seat_ledger`、显式 schemaVersion、不写 Cookie / 口令 / 学号。
    5. 调度接入：requestCode 2300+ 避开既有段，服务/开机/Worker 接上座位模式与运行时；
       到点任务按 RetryLater 的 retryAt 重排，前台检查点会拉起既有到点服务。
    6. 通知复用既有安静 / 高优渠道，不新增渠道或目录条目；今日结果由 SeatDesk 提供。
    7. 新模块接入 `settings.gradle.kts`、`scripts/check_all.py` 与 CI。
    8. 核心 `advanceAttendance` 真实编排签到 / 签退（组首 / 组尾、核对状态、待核验、RetryLater、
       MISSED、会话过期 / 风控停止），页面展示签到 / 签退状态与下一次动作。
    9. 文档同步：ADR-0019 / ADR-0020、GLOSSARY 术语、代码地图与 verify 技能 feature 文件。

每条规则都有坏样本红证明（CODING_STANDARDS 第 1 条）。
"""
from __future__ import annotations

import re
from pathlib import Path

from guard_cases import GuardRule, assert_all_rules_red, run_rules
from test_android_source_contract import strip_comments

REPO = Path(__file__).resolve().parent.parent
ANDROID = REPO / "android"
CORE_SEAT = ANDROID / "core-seat" / "src" / "main" / "kotlin"
APP_SEAT = ANDROID / "app" / "src" / "main" / "kotlin" / "edu" / "swun" / "aci" / "app" / "seat"
UI_SEAT = ANDROID / "app" / "src" / "main" / "kotlin" / "edu" / "swun" / "aci" / "app" / "ui" / "seat"
PROBE = ANDROID / "app" / "src" / "main" / "kotlin" / "edu" / "swun" / "aci" / "app" / "probe"
NOTIFY = ANDROID / "app" / "src" / "main" / "kotlin" / "edu" / "swun" / "aci" / "app" / "notify"
ADR = REPO / "docs" / "adr" / "0019-library-seat-core-module-and-chaoxing-session.md"
ADR2 = REPO / "docs" / "adr" / "0020-library-seat-auto-booking.md"
CODE_MAP = REPO / "docs" / "agents" / "android-code-map.md"
GLOSSARY = REPO / "GLOSSARY.md"
FEATURE = REPO / ".claude" / "skills" / "verify-mingda" / "features" / "library-seat.md"
FEATURES_README = REPO / ".claude" / "skills" / "verify-mingda" / "features" / "README.md"
CHECK_ALL = REPO / "scripts" / "check_all.py"
ANDROID_CI = REPO / ".github" / "workflows" / "android-ci.yml"
RELEASE_CI = REPO / ".github" / "workflows" / "release.yml"
SETTINGS = ANDROID / "settings.gradle.kts"
MANIFEST = ANDROID / "app" / "src" / "main" / "AndroidManifest.xml"

WRITE_ADAPTER_REL = (
    "android/core-seat/src/main/kotlin/edu/swun/aci/seat/ChaoxingSeatWriteAdapter.kt"
)
LEDGER_REL = "android/core-seat/src/main/kotlin/edu/swun/aci/seat/SeatLedger.kt"
LEDGER_PORT_REL = (
    "android/app/src/main/kotlin/edu/swun/aci/app/seat/SharedPreferencesSeatLedgerPort.kt"
)
SEAT_RUNTIME_REL = (
    "android/app/src/main/kotlin/edu/swun/aci/app/seat/SeatRuntime.kt"
)
ALARM_REL = "android/app/src/main/kotlin/edu/swun/aci/app/seat/SeatAlarmPlanner.kt"
NOTIFIER_REL = "android/app/src/main/kotlin/edu/swun/aci/app/seat/AndroidSeatNotifier.kt"
WORKER_REL = "android/app/src/main/kotlin/edu/swun/aci/app/seat/SeatBookingFallbackWorker.kt"
ATTENDANCE_WORKER_REL = "android/app/src/main/kotlin/edu/swun/aci/app/seat/SeatAttendanceFallbackWorker.kt"
BOOT_REL = "android/app/src/main/kotlin/edu/swun/aci/app/probe/BootReceiver.kt"
SERVICE_REL = "android/app/src/main/kotlin/edu/swun/aci/app/probe/ProbeForegroundService.kt"
LOGIC_REL = "android/app/src/main/kotlin/edu/swun/aci/app/probe/ServiceRuntimeLogic.kt"
SCREEN_REL = "android/app/src/main/kotlin/edu/swun/aci/app/ui/seat/SeatScreen.kt"
RECEIPT_REL = "android/app/src/main/kotlin/edu/swun/aci/app/ui/seat/SeatBookingReceipt.kt"
RECORDS_REL = "android/app/src/main/kotlin/edu/swun/aci/app/ui/seat/SeatOfficialRecords.kt"
DESK_REL = "android/core-seat/src/main/kotlin/edu/swun/aci/seat/SeatDesk.kt"


def _sources(root: Path) -> dict[str, str]:
    if not root.is_dir():
        return {}
    return {
        path.relative_to(REPO).as_posix(): path.read_text(encoding="utf-8")
        for path in sorted(root.rglob("*.kt"))
    }


def _read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def _sample() -> dict:
    return {
        "core": _sources(CORE_SEAT),
        "core_tests": _sources(ANDROID / "core-seat" / "src" / "test" / "kotlin"),
        "app_seat": _sources(APP_SEAT),
        "ui_seat": _sources(UI_SEAT),
        "probe": _sources(PROBE),
        "notify": _sources(NOTIFY),
        "adr": _read(ADR),
        "adr2": _read(ADR2),
        "code_map": _read(CODE_MAP),
        "glossary": _read(GLOSSARY),
        "feature": _read(FEATURE),
        "features_readme": _read(FEATURES_README),
        "check_all": _read(CHECK_ALL),
        "android_ci": _read(ANDROID_CI),
        "release_ci": _read(RELEASE_CI),
        "settings": _read(SETTINGS),
        "manifest": _read(MANIFEST),
        "ledger_port": _read(REPO / LEDGER_PORT_REL),
    }


def _nonempty(sample: dict, key: str) -> list[str]:
    if not sample.get(key):
        return [f"{key} 一个源码文件都没扫到"]
    return []


def _with_replacement(sample: dict, key: str, old: str, new: str) -> dict:
    source = sample[key]
    assert old in source, f"坏样本锚点不存在：{key} {old!r}"
    sample[key] = source.replace(old, new, 1)
    return sample


def _with_group_file_replacement(sample: dict, group: str, rel: str, old: str, new: str) -> dict:
    source = sample[group][rel]
    assert old in source, f"坏样本锚点不存在：{rel} {old!r}"
    sample[group][rel] = source.replace(old, new, 1)
    return sample


# ---------------------------------------------------------------------------
# 规则
# ---------------------------------------------------------------------------

_FORBIDDEN_IN_CORE = ("CampusSite", "AuthSessionCookies", "CampusSession", "removeAllCookies")


def _core_independence(sample: dict) -> list[str]:
    problems = _nonempty(sample, "core")
    for name, source in sample["core"].items():
        code = strip_comments(source)
        for needle in _FORBIDDEN_IN_CORE:
            if needle in code:
                problems.append(f"{name} 引用了校园会话概念 {needle}：超星会话必须独立")
    return problems


_WRITE_PATH_RE = re.compile(r"/data/apps/seat/(?:submit|reservelist)\b|/front/apps/seat/select\b")


def _write_path_only_in_core(sample: dict) -> list[str]:
    problems = _nonempty(sample, "app_seat") + _nonempty(sample, "core")
    for group in ("app_seat", "ui_seat"):
        for name, source in sample.get(group, {}).items():
            code = strip_comments(source)
            if _WRITE_PATH_RE.search(code):
                problems.append(f"{name} 出现写接口路径：预约提交 / 选座页请求只能在核心适配器")
    return problems


def _write_adapter_contract(sample: dict) -> list[str]:
    problems = _nonempty(sample, "core")
    adapter = sample["core"].get(WRITE_ADAPTER_REL, "")
    code = strip_comments(adapter)
    required = (
        "/front/apps/seat/select",
        "/data/apps/seat/submit",
        "submit_enc",
        "wyToken",
        "deptIdEnc",
        "md5Hex",
        "/data/apps/seat/cancel?id=",
        "seatReserve",
        "/data/apps/seat/sign?id=",
        "/data/apps/seat/signback?id=",
        "operationPageUrl",
        "classifyWriteResponse",
    )
    for needle in required:
        if needle not in code:
            problems.append(f"写适配器缺少真实契约要素 {needle}")
    if "NOT_IMPLEMENTED" in code:
        problems.append("写适配器仍保留阶段 2 的 NOT_IMPLEMENTED 占位")
    for forbidden in ("/data/apps/seat/checkin", "/data/apps/seat/checkout"):
        if forbidden in code:
            problems.append(f"写适配器出现错误签到/签退路径 {forbidden}：真实路径是 sign / signback")
    return problems


def _ledger_file_isolated(sample: dict) -> list[str]:
    problems = []
    port = sample.get("ledger_port", "")
    code = strip_comments(port)
    if '"seat_ledger"' not in code:
        problems.append("SharedPreferencesSeatLedgerPort 没有使用独立文件 seat_ledger")
    if '"seat_preferences"' in code:
        problems.append("账本不得混入 seat_preferences 偏好文件")
    for needle in ("SignerConfig", "DataStore", "UiPreferences"):
        if needle in code:
            problems.append(f"账本存储引用了 {needle}：必须独立存储")
    return problems


def _ledger_no_sensitive(sample: dict) -> list[str]:
    problems = []
    ledger = sample["core"].get(LEDGER_REL, "")
    code = strip_comments(ledger)
    lower = code.lower()
    if "SCHEMA_VERSION" not in code:
        problems.append("预约账本缺少显式 schemaVersion")
    for word in ("cookie", "password", "passwd", "studentid", "学号", "口令", "jsessionid"):
        if word in lower:
            problems.append(f"预约账本出现敏感字段 {word}：只允许结构化座位与状态")
    return problems


def _schedule_wiring(sample: dict) -> list[str]:
    problems = []
    alarm = strip_comments(sample["app_seat"].get(ALARM_REL, ""))
    if "REQUEST_CODE_OPEN: Int = 2300" not in alarm:
        problems.append("座位闹钟缺少 requestCode 2300 段")
    if "REQUEST_CODE_BOOT_RETRY: Int = 2301" not in alarm:
        problems.append("座位闹钟缺少 requestCode 2301 段")
    for legacy in ("2001", "2002", "2100", "2200"):
        if legacy in alarm:
            problems.append(f"座位闹钟复用了既有 requestCode 段 {legacy}")
    boot = strip_comments(sample["probe"].get(BOOT_REL, ""))
    if "SeatRuntime.rescheduleOnBoot" not in boot:
        problems.append("BootReceiver 没有重排座位预约闹钟")
    service = strip_comments(sample["probe"].get(SERVICE_REL, ""))
    if "SEAT_BOOKING -> runSeatBooking" not in service or "runSeatBooking" not in service:
        problems.append("ProbeForegroundService 没有接入座位预约模式")
    logic = strip_comments(sample["probe"].get(LOGIC_REL, ""))
    if "SEAT_BOOKING" not in logic:
        problems.append("ServiceRuntimeLogic 缺少座位预约模式")
    worker = strip_comments(sample["app_seat"].get(WORKER_REL, ""))
    if "WorkManager" not in worker:
        problems.append("座位预约缺少 WorkManager 兜底")
    runtime = strip_comments(sample["app_seat"].get(SEAT_RUNTIME_REL, ""))
    if "rescheduleOnBoot" not in runtime or "syncSchedule" not in runtime:
        problems.append("SeatRuntime 缺少开机/设置变更重排入口")
    return problems


def _attendance_schedule_wiring(sample: dict) -> list[str]:
    problems = []
    alarm = strip_comments(sample["app_seat"].get(ALARM_REL, ""))
    if "REQUEST_CODE_ATTENDANCE: Int = 2302" not in alarm:
        problems.append("座位到点任务闹钟缺少 requestCode 2302 段")
    if "REQUEST_CODE_ATTENDANCE_BOOT_RETRY: Int = 2303" not in alarm:
        problems.append("座位到点任务闹钟缺少 requestCode 2303 段")
    if "MODE_SEAT_ATTENDANCE" not in alarm:
        problems.append("座位到点任务缺少独立模式 seat_attendance")
    worker = strip_comments(sample["app_seat"].get(ATTENDANCE_WORKER_REL, ""))
    if "WorkManager" not in worker:
        problems.append("座位到点任务缺少 WorkManager 兜底")
    boot = strip_comments(sample["probe"].get(BOOT_REL, ""))
    if "SeatRuntime.rescheduleOnBoot" not in boot:
        problems.append("BootReceiver 没有重排座位到点任务")
    service = strip_comments(sample["probe"].get(SERVICE_REL, ""))
    if "SEAT_ATTENDANCE -> runSeatAttendance" not in service or "runSeatAttendance" not in service:
        problems.append("ProbeForegroundService 没有接入座位到点模式")
    if "SeatRuntime.runScheduledAttendance" not in service:
        problems.append("座位到点服务没有只调用深模块入口 runScheduledAttendance")
    logic = strip_comments(sample["probe"].get(LOGIC_REL, ""))
    if "SEAT_ATTENDANCE" not in logic:
        problems.append("ServiceRuntimeLogic 缺少座位到点模式")
    runtime = strip_comments(sample["app_seat"].get(SEAT_RUNTIME_REL, ""))
    if "syncAttendanceSchedule" not in runtime or "advanceAttendance" not in runtime:
        problems.append("SeatRuntime 缺少到点任务调度或 advanceAttendance 调用")
    if "SeatAttendancePlanner.nextAction" not in runtime:
        problems.append("SeatRuntime 没有调用核心纯规则 SeatAttendancePlanner.nextAction")
    core_planner = sample["core"].get(
        "android/core-seat/src/main/kotlin/edu/swun/aci/seat/SeatAttendanceScheduler.kt", ""
    )
    for needle in ("nextAction", "isAttendanceTerminal", "SeatAttendanceAction"):
        if needle not in strip_comments(core_planner):
            problems.append(f"核心缺少到点任务纯逻辑 {needle}")
    return problems


def _attendance_dispatch_thin(sample: dict) -> list[str]:
    problems = []
    app_files = dict(sample.get("app_seat", {}))
    app_files.update(sample.get("ui_seat", {}))
    forbidden = ("FLEX_WINDOW_MINUTES", "AttendanceWindows", "MinuteWindow", "checkInWindow", "checkOutWindow")
    for name, source in app_files.items():
        code = strip_comments(source)
        for word in forbidden:
            if word in code:
                problems.append(f"{name} 出现窗口/合并规则 {word}：到点时间规则必须留在 :core-seat")
    automation = sample["core"].get(
        "android/core-seat/src/main/kotlin/edu/swun/aci/seat/DefaultSeatAutomation.kt", ""
    )
    code = strip_comments(automation)
    if "override suspend fun advanceAttendance" not in code:
        problems.append("核心缺少 advanceAttendance 真实实现")
    observer_rel = "android/core-seat/src/main/kotlin/edu/swun/aci/seat/OfficialSeatAttendance.kt"
    checkin_engine_rel = "android/core-seat/src/main/kotlin/edu/swun/aci/seat/SeatCheckInEngine.kt"
    checkout_observer_rel = "android/core-seat/src/main/kotlin/edu/swun/aci/seat/SeatCheckOutObserver.kt"
    observer = strip_comments(sample["core"].get(observer_rel, ""))
    engine_code = strip_comments(sample["core"].get(checkin_engine_rel, ""))
    checkout_code = strip_comments(sample["core"].get(checkout_observer_rel, ""))
    combined_executor = observer + "\n" + engine_code + "\n" + checkout_code
    if "OfficialSeatAttendance(" not in code or "read.myReservations(" not in combined_executor:
        problems.append("签到投影必须核对官方只读记录")
    if any(needle in combined_executor for needle in ("SeatHttp", "ChaoxingSeatWriteAdapter")):
        problems.append("履约执行器不得持有底层网络传输：写操作只能走 SeatWritePort")
    for name, source in sample["core"].items():
        core_code = strip_comments(source)
        if name not in (WRITE_ADAPTER_REL, checkin_engine_rel) and re.search(r"\.checkIn\s*\(", core_code):
            problems.append(f"{name} 不得绕过核心签到执行器直接提交签到")
        if name != WRITE_ADAPTER_REL and re.search(r"\.checkOut\s*\(", core_code):
            problems.append(f"{name} 不得自动提交签退：签退保持只读观察与提醒")
    for needle in ("seatCheckInGate", "checkInNow"):
        if needle not in observer:
            problems.append(f"核心签到执行器缺少自动/手动共用要素 {needle}")
    if "checkIn(" not in engine_code:
        problems.append("核心签到引擎缺少 checkIn( 写端口调用")
    service = strip_comments(sample["probe"].get(SERVICE_REL, ""))
    if "SeatRuntime.runScheduledAttendance" not in service:
        problems.append("前台服务必须只调 SeatRuntime.runScheduledAttendance")
    runtime = strip_comments(sample["app_seat"].get(SEAT_RUNTIME_REL, ""))
    if ".save(" in runtime or "writeRaw(" in runtime:
        problems.append("SeatRuntime 调度层不得写账本：调度只能读账本排/取消闹钟")
    for name in list(sample.get("app_seat", {}).keys()) + [SERVICE_REL]:
        source = sample["probe"].get(name, "") if name in sample["probe"] else sample["app_seat"].get(name, "")
        if ".checkIn(" in strip_comments(source) or ".checkOut(" in strip_comments(source):
            problems.append(f"{name} 直接调用了 checkIn/checkOut：必须走 advanceAttendance 深模块")
    return problems


def _attendance_stage3_dispatch(sample: dict) -> list[str]:
    problems = []
    runtime = strip_comments(sample["app_seat"].get(SEAT_RUNTIME_REL, ""))
    for needle in (
        "reconcileAttendanceOnForeground",
        "SeatAttendancePlanner.needsAttention",
        "AttendanceRunOutcome.RetryLater",
        "describeAttendanceOutcome",
    ):
        if needle not in runtime:
            problems.append(f"SeatRuntime 缺少阶段 3 签到签退调度要素 {needle}")
    if "syncAttendanceSchedule" not in runtime:
        problems.append("SeatRuntime 缺少到点任务同步入口")
    if "SeatAttendanceFallbackWorker.enqueue" not in runtime:
        problems.append("SeatRuntime 缺少到点任务 WorkManager 兜底入队")
    planner = strip_comments(sample["core"].get(
        "android/core-seat/src/main/kotlin/edu/swun/aci/seat/SeatAttendanceScheduler.kt", ""
    ))
    for needle in ("needsAttention", "project", "checkInRetryAt", "checkOutRetryAt"):
        if needle not in planner:
            problems.append(f"核心到点任务缺少重试 / 投影要素 {needle}")
    return problems


def _attendance_page_status(sample: dict) -> list[str]:
    problems = []
    desk = strip_comments(sample["core"].get(DESK_REL, ""))
    if "loadAttendanceStatus" not in desk or "SeatAttendancePlanner.project" not in desk:
        problems.append("SeatDesk 缺少 loadAttendanceStatus 只读状态投影")
    screen = strip_comments(sample["ui_seat"].get(SCREEN_REL, ""))
    # The production view reads evidence and passes it to a distinct attendance section on the receipt.
    receipt = strip_comments(sample["ui_seat"].get(RECEIPT_REL, ""))
    for needle in ("loadAttendanceStatus", "attendance = attendanceStatus", "desk.refreshOfficialAttendance(date)"):
        if needle not in screen:
            problems.append(f"SeatScreen 缺少履约状态读取或刷新 {needle}")
    for needle in ("receipt.attendanceRows", "核对学校签到状态"):
        if needle not in receipt:
            problems.append(f"预约回执缺少独立的履约状态或核对入口 {needle}")
    planner = strip_comments(sample["core"].get(
        "android/core-seat/src/main/kotlin/edu/swun/aci/seat/SeatAttendanceScheduler.kt", ""
    ))
    for needle in ("自动签到", "本机签退提醒"):
        if needle not in planner:
            problems.append(f"核心状态投影缺少下一次动作提示 {needle}")
    for stale in ("签到与签退会在后续阶段接入", "签到与签退将在阶段 3 自动执行", "本阶段只预览不提交"):
        if stale in screen:
            problems.append(f"SeatScreen 仍保留旧阶段说明 {stale}")
    return problems


def _attendance_core_tests(sample: dict) -> list[str]:
    problems = []
    rel = "android/core-seat/src/test/kotlin/edu/swun/aci/seat/SeatAttendanceAutomationTest.kt"
    source = sample.get("core_tests", {}).get(rel, "")
    if not source:
        problems.append("缺少核心签到签退编排单测 SeatAttendanceAutomationTest")
        return problems
    for needle in (
        "CHECKED_IN_UNVERIFIED",
        "CHECKED_OUT_UNVERIFIED",
        "RetryLater",
        "OFFICIAL_ACTION_REQUIRED",
        "noRemoteWrite",
        "跨日签退",
        "SessionExpired",
        "LEDGER_CORRUPT",
    ):
        if needle not in source:
            problems.append(f"签到签退编排单测缺少覆盖 {needle}")
    write_test = sample.get("core_tests", {}).get(
        "android/core-seat/src/test/kotlin/edu/swun/aci/seat/ChaoxingSeatWriteAdapterTest.kt", ""
    )
    for needle in ("sign?id=", "signback?id=", "operationPageUrl", "NOT_IMPLEMENTED" ):
        if needle not in write_test:
            problems.append(f"写适配器单测缺少签到签退契约覆盖 {needle}")
    return problems


def _no_new_receiver_or_service(sample: dict) -> list[str]:
    problems = []
    manifest = strip_comments(sample.get("manifest", ""))
    forbidden_names = (
        "SeatAlarmReceiver",
        "SeatAttendanceReceiver",
        "SeatBookingReceiver",
        "SeatDispatchReceiver",
        "SeatAttendanceService",
        "SeatBookingService",
        "SeatForegroundService",
    )
    for name in forbidden_names:
        if name in manifest:
            problems.append(f"AndroidManifest 不得新增接收器/服务 {name}：复用 ProbeAlarmReceiver / ProbeForegroundService")
    alarm = strip_comments(sample["app_seat"].get(ALARM_REL, ""))
    if "ProbeAlarmReceiver" not in alarm or "ProbeForegroundService" not in alarm:
        problems.append("座位闹钟必须复用 ProbeAlarmReceiver / ProbeForegroundService")
    return problems


def _notifications_reuse_channels(sample: dict) -> list[str]:
    problems = []
    notifier = strip_comments(sample["app_seat"].get(NOTIFIER_REL, ""))
    if "CHANNEL_SIGN_RESULT" not in notifier or "CHANNEL_SIGN_RESULT_ALERT" not in notifier:
        problems.append("座位通知没有复用既有安静 / 高优渠道")
    if "CHANNEL_SEAT" in notifier or "CHANNEL_LIBRARY" in notifier:
        problems.append("座位通知不得新建渠道")
    catalog = strip_comments(sample["notify"].get(
        "android/app/src/main/kotlin/edu/swun/aci/app/notify/NotificationCatalog.kt", ""
    ))
    if "图书馆座位" in catalog or "seat_" in catalog:
        problems.append("座位通知不得新增通知目录条目")
    return problems


def _today_result_projection(sample: dict) -> list[str]:
    problems = []
    desk = strip_comments(sample["core"].get(DESK_REL, ""))
    if "loadResultFor(" not in desk:
        problems.append("SeatDesk 没有提供 loadResultFor 按日期读取预约的接口")
    screen = strip_comments(sample["ui_seat"].get(SCREEN_REL, ""))
    for needle in ("desk.loadResultFor(date)", "ledger = todayResult",
                   "SeatBookingReceipt(receipt = homeReceipt", "FinderPanel.RECEIPT"):
        if needle not in screen:
            problems.append(f"找座首页缺少当日回执链路 {needle}")
    if "本阶段只预览不提交" in screen:
        problems.append("SeatScreen 仍保留阶段 1 的「本阶段只预览不提交」旧说明")
    return problems


def _official_records_projection(sample: dict) -> list[str]:
    problems = []
    screen = strip_comments(sample["ui_seat"].get(SCREEN_REL, ""))
    records = strip_comments(sample["ui_seat"].get(RECORDS_REL, ""))
    desk = strip_comments(sample["core"].get(DESK_REL, ""))
    receipt_page = re.search(
        r"if \(!mapExpanded && recordsVisible\)\s*\{(?P<body>.*?)(?=\n\s*\} else if \(!mapExpanded && mode\.isManual\))",
        screen, re.S,
    )
    if ("val recordsVisible = panel == FinderPanel.RECEIPT" not in screen or
            not receipt_page or not re.search(r"\bSeatOfficialRecords\(", receipt_page.group("body"))):
        problems.append("我的预约未接入 SeatOfficialRecords")
    for needle in ("desk.loadReservationBook(today)", "index.officialOn(date)", "index.localOn(selected)"):
        if needle not in records:
            problems.append(f"预约记录缺少校方与本机分开投影链路 {needle}")
    implementation = re.search(
        r"override suspend fun loadReservationBook\(.*?(?=\n    override suspend fun)",
        desk, re.S,
    )
    for needle in ("readPort.myReservations(today)", "ledgerPort.savedDates()", "loadResultFor(it)"):
        if not implementation or needle not in implementation.group(0):
            problems.append(f"SeatDesk 的 loadReservationBook 缺少只读历史来源 {needle}")
    return problems



def _preferences_isolated(sample: dict) -> list[str]:
    problems = _nonempty(sample, "app_seat")
    for name, source in sample["app_seat"].items():
        code = strip_comments(source)
        for needle in ("SignerConfig", "DataStore", "UiPreferences"):
            if needle in code:
                problems.append(f"{name} 引用了 {needle}：座位偏好必须独立存储")
    port = sample["app_seat"].get(
        "android/app/src/main/kotlin/edu/swun/aci/app/seat/SharedPreferencesSeatPort.kt",
        "",
    )
    if '"seat_preferences"' not in port:
        problems.append("SharedPreferencesSeatPort 没有使用独立文件 seat_preferences")
    return problems


def _module_wired(sample: dict) -> list[str]:
    problems = []
    if 'include(":core-seat")' not in strip_comments(sample["settings"]):
        problems.append("settings.gradle.kts 没有 include(\":core-seat\")")
    if ":core-seat:test" not in sample["check_all"]:
        problems.append("scripts/check_all.py 没有运行 :core-seat:test")
    if ":core-seat:test" not in sample["android_ci"]:
        problems.append("android-ci.yml 没有运行 :core-seat:test")
    if ":core-seat:test" not in sample["release_ci"]:
        problems.append("release.yml 没有运行 :core-seat:test")
    return problems


def _docs_sync(sample: dict) -> list[str]:
    problems = []
    if "SeatDesk" not in sample["adr"] or "超星" not in sample["adr"]:
        problems.append("ADR-0019 缺少 SeatDesk / 超星独立会话决策")
    if "core-seat" not in sample["code_map"] or "SeatDesk" not in sample["code_map"]:
        problems.append("android-code-map 缺少图书馆座位 / core-seat 导航")
    for term in ("(LibrarySeat)", "(ChaoxingSession)", "(SeatPreferences)", "(SeatPlan)"):
        if term not in sample["glossary"]:
            problems.append(f"GLOSSARY 缺少术语 {term}")
    if "图书馆座位" not in sample["glossary"] or "九个入口" not in sample["glossary"]:
        problems.append("GLOSSARY ReleaseVisibleEntry 没有同步九个入口")
    if "library-seat.md" not in sample["features_readme"]:
        problems.append("verify 技能 README 没有索引 library-seat.md")
    if "## Sub-features" not in sample["feature"] or "library-seat-preview" not in sample["feature"]:
        problems.append("verify 技能 library-seat.md 缺少子功能结构")
    return problems


def _stage2_docs(sample: dict) -> list[str]:
    problems = []
    if "DefaultSeatAutomation" not in sample["adr2"] or "预约账本" not in sample["adr2"]:
        problems.append("ADR-0020 缺少自动预约编排 / 预约账本决策")
    for term in ("(SeatLedger)", "(SeatBookingAutomation)", "(SeatBookingNotification)"):
        if term not in sample["glossary"]:
            problems.append(f"GLOSSARY 缺少阶段 2 术语 {term}")
    if "library-seat-today-result" not in sample["feature"] or "library-seat-auto-booking" not in sample["feature"]:
        problems.append("verify 技能 library-seat.md 缺少阶段 2 子功能 ID")
    for needle in ("DefaultSeatAutomation", "ChaoxingSeatWriteAdapter", "seat_ledger"):
        if needle not in sample["code_map"]:
            problems.append(f"android-code-map 缺少阶段 2 导航 {needle}")
    for needle in ("SeatAttendancePlanner", "SeatAttendanceFallbackWorker"):
        if needle not in sample["code_map"]:
            problems.append(f"android-code-map 缺少到点任务导航 {needle}")
    if "2302" not in sample["adr2"] or "到点任务" not in sample["adr2"]:
        problems.append("ADR-0020 缺少到点任务 2302 调度决策")
    if "(SeatAttendanceAction)" not in sample["glossary"]:
        problems.append("GLOSSARY 缺少到点任务术语 SeatAttendanceAction")
    if "library-seat-attendance-schedule" not in sample["feature"]:
        problems.append("verify 技能 library-seat.md 缺少到点任务子功能 ID")
    return problems


def _stage3_docs(sample: dict) -> list[str]:
    problems = []
    for needle in ("/data/apps/seat/signback?id=", "RetryLater", "CHECKED_IN_UNVERIFIED", "advanceAttendance"):
        if needle not in sample["adr2"]:
            problems.append(f"ADR-0020 缺少阶段 3 文档决策 {needle}")
    if "(SeatAttendanceAutomation)" not in sample["glossary"]:
        problems.append("GLOSSARY 缺少阶段 3 术语 SeatAttendanceAutomation")
    if "library-seat-attendance" not in sample["feature"] or "立即签到" not in sample["feature"]:
        problems.append("verify 技能 library-seat.md 缺少阶段 3 签到签退子功能")
    for needle in ("SeatAttendanceAutomationTest", "loadAttendanceStatus", "needsAttention"):
        if needle not in sample["code_map"]:
            problems.append(f"android-code-map 缺少阶段 3 导航 {needle}")
    return problems


def _endpoint_contract(sample: dict) -> list[str]:
    problems = _nonempty(sample, "core")
    adapter = sample["core"].get(
        "android/core-seat/src/main/kotlin/edu/swun/aci/seat/ChaoxingSeatReadAdapter.kt",
        "",
    )
    code = strip_comments(adapter)
    if "/data/apps/seat/getusedtimes" not in code:
        problems.append("只读适配器没有使用真实路径 /data/apps/seat/getusedtimes")
    if "/data/apps/seat/seat/getusedtimes" in code:
        problems.append("只读适配器仍带多余的 /seat/ 路径层")
    if "seatgrid" in code.lower():
        problems.append("只读适配器仍把 seatgrid 当作占用状态来源")
    cookies = sample["core"].get(
        "android/core-seat/src/main/kotlin/edu/swun/aci/seat/ChaoxingCookies.kt",
        "",
    )
    cookies_code = strip_comments(cookies)
    if "/data/apps/seat/getusedtimes" not in cookies_code:
        problems.append("Cookie 枚举地址没有使用真实 getusedtimes 路径")
    if "/data/apps/seat/seat/" in cookies_code:
        problems.append("Cookie 枚举地址仍带多余的 /seat/ 路径层")
    return problems


def _reserve_list_contract(sample: dict) -> list[str]:
    problems = []
    adapter = sample["core"].get(
        "android/core-seat/src/main/kotlin/edu/swun/aci/seat/ChaoxingSeatReadAdapter.kt",
        "",
    )
    code = strip_comments(adapter)
    if "/data/apps/seat/reservelist" not in code:
        problems.append("只读适配器缺少预约列表真实路径 /data/apps/seat/reservelist")
    if "reserveListUrl" not in code:
        problems.append("只读适配器缺少预约列表地址方法 reserveListUrl")
    parser = sample["core"].get(
        "android/core-seat/src/main/kotlin/edu/swun/aci/seat/SeatJsonParser.kt",
        "",
    )
    if "parseReservations" not in strip_comments(parser):
        problems.append("SeatJsonParser 缺少预约列表解析 parseReservations")
    return problems


RULES = [
    GuardRule(
        name="core-seat 独立于校园四站与六 Cookie 名单",
        check=_core_independence,
        bad_sample=lambda: _inject_core("import edu.swun.aci.signer.session.CampusSite"),
        expected="CampusSite",
    ),
    GuardRule(
        name="写接口路径只在核心写适配器",
        check=_write_path_only_in_core,
        bad_sample=lambda: _with_group_file_replacement(
            _sample(), "app_seat", SEAT_RUNTIME_REL,
            "object SeatRuntime {", 'object SeatRuntime {\n    private const val LEAK = "/data/apps/seat/submit"',
        ),
        expected="写接口路径",
    ),
    GuardRule(
        name="写适配器覆盖真实提交与签到签退契约且不再未实现",
        check=_write_adapter_contract,
        bad_sample=lambda: _with_group_file_replacement(
            _sample(), "core", WRITE_ADAPTER_REL,
            "internal object ChaoxingSeatSignature {",
            'internal object ChaoxingSeatSignature {\n    private const val LEAK = "/data/apps/seat/checkin"',
        ),
        expected="签到/签退路径",
    ),
    GuardRule(
        name="账本独立存储文件 seat_ledger",
        check=_ledger_file_isolated,
        bad_sample=lambda: _with_replacement(_sample(), "ledger_port", '"seat_ledger"', '"seat_preferences"'),
        expected="seat_ledger",
    ),
    GuardRule(
        name="账本不写敏感字段且显式 schemaVersion",
        check=_ledger_no_sensitive,
        bad_sample=lambda: _with_group_file_replacement(
            _sample(), "core", LEDGER_REL,
            "class SeatLedgerStore(private val port: SeatLedgerPort) {",
            'class SeatLedgerStore(private val port: SeatLedgerPort) {\n    private val cookie = "cookie"',
        ),
        expected="敏感字段",
    ),
    GuardRule(
        name="座位调度接入 2300+ requestCode 与服务/开机/Worker",
        check=_schedule_wiring,
        bad_sample=lambda: _schedule_bad_sample(),
        expected="2300",
    ),
    GuardRule(
        name="座位到点任务接入 2302/2303 与座位到点模式",
        check=_attendance_schedule_wiring,
        bad_sample=lambda: _attendance_schedule_bad_sample(),
        expected="2302",
    ),
    GuardRule(
        name="到点任务规则只在核心_advanceAttendance 真实编排签到签退",
        check=_attendance_dispatch_thin,
        bad_sample=lambda: _attendance_dispatch_bad_sample(),
        expected="窗口/合并规则",
    ),
    GuardRule(
        name="阶段 3 到点调度支持 RetryLater 重排与前台检查点",
        check=_attendance_stage3_dispatch,
        bad_sample=lambda: _attendance_stage3_dispatch_bad_sample(),
        expected="needsAttention",
    ),
    GuardRule(
        name="页面展示签到签退状态与下一次自动动作",
        check=_attendance_page_status,
        bad_sample=lambda: _attendance_page_bad_sample(),
        expected="loadAttendanceStatus",
    ),
    GuardRule(
        name="核心单测覆盖签到签退编排与真实写路径",
        check=_attendance_core_tests,
        bad_sample=lambda: _attendance_core_tests_bad_sample(),
        expected="RetryLater",
    ),
    GuardRule(
        name="座位调度不新增接收器或前台服务",
        check=_no_new_receiver_or_service,
        bad_sample=lambda: _new_receiver_bad_sample(),
        expected="不得新增接收器/服务",
    ),
    GuardRule(
        name="座位通知复用既有渠道不新建渠道或目录",
        check=_notifications_reuse_channels,
        bad_sample=lambda: _with_group_file_replacement(
            _sample(), "app_seat", NOTIFIER_REL,
            "object SeatNotificationMapping {",
            'object SeatNotificationMapping {\n    const val CHANNEL_SEAT = "seat"',
        ),
        expected="座位通知不得新建渠道",
    ),
    GuardRule(
        name="找座首页展示当日真实回执",
        check=_today_result_projection,
        bad_sample=lambda: _wrong_today_result_sample(),
        expected="loadResultFor",
    ),
    GuardRule(
        name="我的预约通过只读接口分别展示学习通记录与本机回执",
        check=_official_records_projection,
        bad_sample=lambda: _with_group_file_replacement(
            _sample(), "ui_seat", RECORDS_REL,
            "desk.loadReservationBook(today)", "desk.loadResultFor(today)",
        ),
        expected="loadReservationBook",
    ),
    GuardRule(
        name="座位偏好独立存储",
        check=_preferences_isolated,
        bad_sample=lambda: _inject_app_seat("import edu.swun.aci.signer.SignerConfig"),
        expected="SignerConfig",
    ),
    GuardRule(
        name="core-seat 接入 settings / check_all / CI",
        check=_module_wired,
        bad_sample=lambda: _drop_core_seat_wiring(),
        expected=":core-seat:test",
    ),
    GuardRule(
        name="ADR / 术语 / 代码地图 / verify feature 同步",
        check=_docs_sync,
        bad_sample=lambda: _drop_docs_sync(),
        expected="ADR-0019",
    ),
    GuardRule(
        name="阶段 2 文档与术语同步",
        check=_stage2_docs,
        bad_sample=lambda: _stage2_docs_bad_sample(),
        expected="ADR-0020",
    ),
    GuardRule(
        name="阶段 3 文档与术语同步",
        check=_stage3_docs,
        bad_sample=lambda: _with_replacement(
            _sample(), "glossary", "(SeatAttendanceAutomation)", "(SeatAttendanceWhatever)",
        ),
        expected="SeatAttendanceAutomation",
    ),
    GuardRule(
        name="getusedtimes 使用真实路径且不回退 seatgrid",
        check=_endpoint_contract,
        bad_sample=lambda: _wrong_usedtimes_path(),
        expected="多余的 /seat/",
    ),
    GuardRule(
        name="预约列表查询使用真实 reservelist 契约",
        check=_reserve_list_contract,
        bad_sample=lambda: _wrong_reserve_list_path(),
        expected="reservelist",
    ),
]


def _inject_core(line: str) -> dict:
    sample = _sample()
    name = next(iter(sample["core"]))
    source = sample["core"][name]
    marker = source.index("\n", source.index("package ")) + 1
    sample["core"][name] = source[:marker] + "\n" + line + "\n" + source[marker:]
    return sample


def _inject_app_seat(line: str) -> dict:
    sample = _sample()
    name = SEAT_RUNTIME_REL
    source = sample["app_seat"][name]
    marker = source.index("\n", source.index("package ")) + 1
    sample["app_seat"][name] = source[:marker] + "\n" + line + "\n" + source[marker:]
    return sample


def _schedule_bad_sample() -> dict:
    sample = _sample()
    source = sample["app_seat"][ALARM_REL]
    drifted = source.replace("REQUEST_CODE_OPEN: Int = 2300", "REQUEST_CODE_OPEN: Int = 2001", 1)
    assert drifted != source
    sample["app_seat"][ALARM_REL] = drifted
    return sample


def _attendance_schedule_bad_sample() -> dict:
    sample = _sample()
    source = sample["app_seat"][ALARM_REL]
    drifted = source.replace(
        "REQUEST_CODE_ATTENDANCE: Int = 2302",
        "REQUEST_CODE_ATTENDANCE: Int = 2300",
        1,
    )
    assert drifted != source
    sample["app_seat"][ALARM_REL] = drifted
    return sample


def _attendance_dispatch_bad_sample() -> dict:
    sample = _sample()
    source = sample["app_seat"][SEAT_RUNTIME_REL]
    marker = "object SeatRuntime {"
    assert marker in source
    sample["app_seat"][SEAT_RUNTIME_REL] = source.replace(
        marker,
        marker + "\n    private val leakedWindow = SeatRules.FLEX_WINDOW_MINUTES",
        1,
    )
    return sample


def _attendance_stage3_dispatch_bad_sample() -> dict:
    return _with_group_file_replacement(
        _sample(), "app_seat", SEAT_RUNTIME_REL,
        "SeatAttendancePlanner.needsAttention",
        "SeatAttendancePlanner.otherCheck",
    )


def _attendance_page_bad_sample() -> dict:
    sample = _sample()
    source = sample["ui_seat"][SCREEN_REL]
    drifted = source.replace("loadAttendanceStatus", "loadOldStatus")
    assert drifted != source
    sample["ui_seat"][SCREEN_REL] = drifted
    return sample


def _attendance_core_tests_bad_sample() -> dict:
    sample = _sample()
    rel = "android/core-seat/src/test/kotlin/edu/swun/aci/seat/SeatAttendanceAutomationTest.kt"
    source = sample["core_tests"][rel]
    drifted = source.replace("RetryLater", "RetryAfter")
    assert drifted != source
    sample["core_tests"][rel] = drifted
    return sample


def _new_receiver_bad_sample() -> dict:
    sample = _sample()
    source = sample["manifest"]
    marker = "<application"
    assert marker in source
    sample["manifest"] = source.replace(
        marker,
        marker + '\n        <receiver android:name=".seat.SeatAlarmReceiver" android:exported="false" />',
        1,
    )
    return sample


def _drop_core_seat_wiring() -> dict:
    sample = _sample()
    sample["check_all"] = sample["check_all"].replace(":core-seat:test", ":app:test")
    assert ":core-seat:test" not in sample["check_all"]
    return sample


def _drop_docs_sync() -> dict:
    sample = _sample()
    sample["adr"] = sample["adr"].replace("SeatDesk", "SeatApi")
    assert "SeatDesk" not in sample["adr"]
    return sample


def _stage2_docs_bad_sample() -> dict:
    sample = _sample()
    sample["adr2"] = sample["adr2"].replace("DefaultSeatAutomation", "SeatBookingOrchestrator")
    assert "DefaultSeatAutomation" not in sample["adr2"]
    return sample


def _wrong_usedtimes_path() -> dict:
    sample = _sample()
    name = "android/core-seat/src/main/kotlin/edu/swun/aci/seat/ChaoxingSeatReadAdapter.kt"
    source = sample["core"][name]
    drifted = source.replace(
        'const val USED_TIMES: String = "$BASE/data/apps/seat/getusedtimes"',
        'const val USED_TIMES: String = "$BASE/data/apps/seat/seat/getusedtimes"',
        1,
    )
    assert drifted != source
    sample["core"][name] = drifted
    return sample


def _wrong_reserve_list_path() -> dict:
    sample = _sample()
    name = "android/core-seat/src/main/kotlin/edu/swun/aci/seat/ChaoxingSeatReadAdapter.kt"
    source = sample["core"][name]
    drifted = source.replace(
        'const val RESERVE_LIST: String = "$BASE/data/apps/seat/reservelist"',
        'const val RESERVE_LIST: String = "$BASE/data/apps/seat/reserveList"',
        1,
    )
    assert drifted != source
    sample["core"][name] = drifted
    return sample


def _wrong_today_result_sample() -> dict:
    sample = _sample()
    source = sample["ui_seat"][SCREEN_REL]
    drifted = source.replace("desk.loadResultFor(date)", "desk.loadResultFor(date.plusDays(1))")
    assert drifted != source
    sample["ui_seat"][SCREEN_REL] = drifted
    return sample


def test_seat_guards_pass_on_real_sources():
    problems = run_rules(RULES, _sample())
    assert problems == [], "\n".join(problems)


def test_every_seat_rule_has_red_proof():
    assert_all_rules_red(RULES)


def test_my_reservations_panel_must_render_official_records():
    # The local receipt may appear first; a call in a different panel is not sufficient.
    sample = _with_group_file_replacement(
        _sample(), "ui_seat", SCREEN_REL,
        "SeatOfficialRecords(desk = desk", "BrokenRecords(desk = desk",
    )
    assert "我的预约未接入 SeatOfficialRecords" in _official_records_projection(sample)


def test_check_in_guard_red_proofs_for_bypass_and_relaxed_predicates():
    # 1. Bypassing SeatCheckInEngine by calling .checkIn( in DefaultSeatAutomation.kt must turn red.
    bypass_in = _with_group_file_replacement(
        _sample(), "core",
        "android/core-seat/src/main/kotlin/edu/swun/aci/seat/DefaultSeatAutomation.kt",
        "attendanceRunner.advance(now, resumeBlocked)",
        "run { writePort.checkIn(error(\"x\")); attendanceRunner.advance(now, resumeBlocked) }",
    )
    assert any("不得绕过核心签到执行器" in p for p in _attendance_dispatch_thin(bypass_in))

    # 2. Automatic check-out inside SeatCheckOutObserver.kt must turn red.
    bypass_out = _with_group_file_replacement(
        _sample(), "core",
        "android/core-seat/src/main/kotlin/edu/swun/aci/seat/SeatCheckOutObserver.kt",
        "return EntryUpdate(",
        "run { val w: SeatWritePort? = null; w?.checkOut(anchor) }; return EntryUpdate(",
    )
    assert any("不得自动提交签退" in p for p in _attendance_dispatch_thin(bypass_out))

    # 3. Direct HTTP transport inside SeatCheckInEngine.kt must turn red.
    http_leak = _with_group_file_replacement(
        _sample(), "core",
        "android/core-seat/src/main/kotlin/edu/swun/aci/seat/SeatCheckInEngine.kt",
        "internal class SeatCheckInEngine(",
        "internal class SeatCheckInEngine(private val leaked: SeatHttpGet? = null, ",
    )
    assert any("不得持有底层网络传输" in p for p in _attendance_dispatch_thin(http_leak))

    # 4. Dropping seatCheckInGate in OfficialSeatAttendance.kt must turn red.
    no_gate = _sample()
    obs_rel = "android/core-seat/src/main/kotlin/edu/swun/aci/seat/OfficialSeatAttendance.kt"
    no_gate["core"][obs_rel] = no_gate["core"][obs_rel].replace("seatCheckInGate", "otherGate")
    assert any("seatCheckInGate" in p for p in _attendance_dispatch_thin(no_gate))

    # 5. Dropping new check-in / baseline check-out hint copy must turn red.
    no_hint = _sample()
    sched_rel = "android/core-seat/src/main/kotlin/edu/swun/aci/seat/SeatAttendanceScheduler.kt"
    no_hint["core"][sched_rel] = no_hint["core"][sched_rel].replace("自动签到", "提醒签到")
    assert any("自动签到" in p for p in _attendance_page_status(no_hint))

    # 6. Dropping manual check-in sub-feature keyword in library-seat.md must turn red.
    no_doc_manual = _sample()
    no_doc_manual["feature"] = no_doc_manual["feature"].replace("立即签到", "手动点")
    assert any("library-seat.md 缺少阶段 3 签到签退子功能" in p for p in _stage3_docs(no_doc_manual))
