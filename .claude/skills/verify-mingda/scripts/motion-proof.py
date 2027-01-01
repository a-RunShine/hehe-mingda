#!/usr/bin/env python3
"""Motion measurements and fixture-only receipts; see features/motion-evidence.md."""
import argparse
import hashlib
import json
import re
import runpy
import statistics
import subprocess
import time
import xml.etree.ElementTree as ET
import zlib
from pathlib import Path

C = runpy.run_path(str(Path(__file__).with_name("control-mingda")))
PKG = C["PACKAGE"]
SUITE = "hehe-motion-v1/three-tabs"
REFLOW = "edu.swun.aci.app.ui.app.ReflowMotionBehaviorTest"
LIBRARY = "edu.swun.aci.app.ui.app.LibraryReflowBehaviorTest"
BOOKING = "edu.swun.aci.app.ui.seat.SeatMultiSegmentFlowTest"
RUNNER = PKG + ".test/androidx.test.runner.AndroidJUnitRunner"
SIZES = {"small": (640, 1136), "normal": (780, 1688)}  # at 320dpi
# This is comparison tolerance for this microbenchmark, NOT a platform frame budget.
P95_TOLERANCE_MS = 2
JANK_TOLERANCE_PP = 2


def required(ok, why):
    if not ok:
        raise ValueError(why)


def metric(raw):
    """Use per-reset Android histogram and OS-counted jank, not video fps or 16ms guesses."""
    # Android 15 dumpsys repeats the process aggregate inside individual ViewRootImpl
    # windows. Match the exact app process, never silently choose one of several pids.
    headers = list(re.finditer(r"^\*\* Graphics info for pid (\d+) \[([^\]]+)\] \*\*[ \t]*$", raw, re.M))
    exact = [i for i, h in enumerate(headers) if h.group(2) == PKG]
    required(len(exact) == 1, "missing or ambiguous gfxinfo app process: " + PKG)
    i = exact[0]
    section = raw[headers[i].end():headers[i+1].start() if i+1 < len(headers) else len(raw)]
    # Only the aggregate can supply the measurement. If these values are absent
    # there, values in a per-window profile are not a substitute.
    window = re.search(r"^.*(?:ViewRootImpl@|---PROFILEDATA---).*$", section, re.M)
    aggregate = section[:window.start()] if window else section
    def one(pattern):
        matches = re.findall(pattern, aggregate, re.M)
        required(len(matches) == 1, "missing or ambiguous gfxinfo metric: " + pattern)
        return matches[0]
    frames = int(one(r"^\s*Total frames rendered:\s*(\d+)\s*$"))
    bad = int(one(r"^\s*Janky frames:\s*(\d+)\s*\("))
    p50 = float(one(r"^\s*50th percentile:\s*([\d.]+)ms\s*$"))
    p95 = float(one(r"^\s*95th percentile:\s*([\d.]+)ms\s*$"))
    required(frames >= 10 and 0 <= bad <= frames and 0 < p50 <= p95,
             "too few/invalid gfxinfo samples; rerun, never substitute zeros")
    return dict(frames=frames, janky_frames=bad, jank_pct=100*bad/frames, p50_ms=p50, p95_ms=p95)


def summary(runs):
    required(len(runs) >= 3, "at least 3 measured repetitions")
    return {k: statistics.median(r[k] for r in runs) for k in ("p50_ms", "p95_ms", "jank_pct")}


def renderer_identity(surface_flinger):
    # SurfaceFlinger exposes the running GLES vendor/renderer/version. The requested
    # emulator switch is not proof that hardware acceleration actually succeeded.
    lines = [line.strip() for line in re.findall(r"^[ \t]*GLES:[ \t]*(\S.*)$", surface_flinger, re.M)]
    required(len(lines) == 1 and lines[0].strip().lower() not in ("unknown", "null", "none"),
             "missing or ambiguous SurfaceFlinger GLES renderer")
    return lines[0]


def compare(before, after):
    for side in (before, after):
        cond = side["condition"]
        required(cond.get("gpu_mode") in ("avd-default", "host") and cond.get("gles_renderer"),
                 "missing GPU provenance; rerun both captures with renderer evidence")
    required(before["condition"] == after["condition"], "unmatched device/size/scale/recipe; do not compare")
    required(len(before["runs"]) == len(after["runs"]), "run counts differ")
    required(before["apk_sha256"] != after["apk_sha256"], "same APK; not a baseline/candidate comparison")
    b, a = summary(before["runs"]), summary(after["runs"])
    delta = {k: round(a[k] - b[k], 3) for k in b}
    passed = a["p95_ms"] - b["p95_ms"] <= P95_TOLERANCE_MS and a["jank_pct"]-b["jank_pct"] <= JANK_TOLERANCE_PP
    saturated = max(b["jank_pct"], a["jank_pct"]) >= 100.0
    return dict(before=b, after=a, delta=delta,
                within_tolerance=None if saturated else passed,
                verdict=("inconclusive: 100% median jank (measurement saturation)" if saturated
                         else "within tolerance" if passed else "regression"),
                interpretation="same-emulator tab microbenchmark; not a phone or whole-app performance claim")


def instrument_ok(raw):
    # ADB often exits zero even for failed/ignored instrumentation. Run a single named method.
    return bool(re.search(r"^OK \(1 test\)\s*$", raw, re.M)
                and re.search(r"^INSTRUMENTATION_CODE: -1\s*$", raw, re.M)
                and not re.search(r"INSTRUMENTATION_(?:FAILED|STATUS_CODE: -(?:1|2|3|4))|FAILURES!!!", raw))


def sha(path):
    with open(path, "rb") as stream:
        dig = hashlib.sha256()
        for chunk in iter(lambda: stream.read(1024*1024), b""):
            dig.update(chunk)
        return dig.hexdigest()


def save(path, obj):
    path.write_text(json.dumps(obj, ensure_ascii=False, indent=2) + "\n")


def active(args):
    # Only the isolated run previously launched by control-mingda (no physical serial or default adb).
    required(re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]*", args.run_id), "invalid run id")
    inst = C["read_instance"](args.run_id)
    serial = C["serial_of"](inst)
    required(inst.get("run_id") == args.run_id and inst.get("started_emulator") is True
             and inst.get("serial") == serial and re.fullmatch(r"emulator-\d+", serial), "not an owned emulator")
    adb = [C["adb_bin"](), "-s", serial]
    def call(*cmd, binary=False):
        return subprocess.run(adb + list(cmd), capture_output=True, check=True, text=not binary,
                              timeout=240).stdout
    avd = call("emu", "avd", "name").splitlines()
    required(avd and avd[0].strip() == inst["avd"] and call("shell","getprop","ro.kernel.qemu").strip() == "1",
             "wrong AVD or non-emulator")
    # boot-written run-data + app fixture prove this is the scope selected by the caller.
    art = C["artifact_dir"](args.run_id)
    required("wait_shell: ok=True" in (art/"seed-demo.log").read_text()
             and re.search(r"^demo_seeded_lines: [1-9]\d*$", (art/"seed-demo.log").read_text(), re.M), "use seed-demo on fresh isolated run first")
    coords = SIZES[args.size]
    verified = {}
    for name, expected in [("size", f"{coords[0]}x{coords[1]}"), ("density", "320")]:
        value = call("shell","wm",name).strip().splitlines()[-1].split(":")[-1].strip()
        required(value == expected, f"set AVD {name} to {expected}, got {value}")
        verified[name] = value
    for name in ("animator_duration_scale", "transition_animation_scale", "window_animation_scale"):
        scale = call("shell","settings","get","global", name).strip()
        required(scale != "null" and float(scale) == args.scale, f"set {name} to {args.scale}")
    # Pin the exact installed debug APK rather than assuming the worktree output is installed.
    apkpaths = call("shell","pm","path",PKG).splitlines()
    required(len(apkpaths)==1 and apkpaths[0].startswith("package:/"), "expected one debug APK")
    installed = call("shell","sha256sum",apkpaths[0].partition(":")[2]).split()[0]
    required(installed == sha(inst["apk"]), "installed APK differs from verification build")
    condition = dict(recipe=SUITE, avd=inst["avd"], serial=serial,
                     sdk=call("shell","getprop","ro.build.fingerprint").strip(), scale=args.scale, **verified)
    name = f"motion-{args.command}-{args.size}-s{args.scale}"
    if args.command == "seat-readiness":
        name += f"-{args.theme}"
        condition["theme"] = args.theme
    out = art/name
    out.mkdir(exist_ok=False)  # keep failed/mismatched evidence; use a fresh run-id to retry
    return call, condition, out, inst, art


def home_visible(root):
    # 今日课表 can be below the fold at 320dp; both are specific content anchors, not dock labels.
    return any(n.get("package") == PKG and any(marker in ((n.get("text") or "") + (n.get("content-desc") or ""))
               for marker in ("课堂签到", "今日课表")) for n in root.iter("node"))


def capture(args):
    call, condition, out, inst, _ = active(args)
    required(args.scale == 1, "do not compare reduced motion as motion performance")
    # Reject captures without an observed renderer rather than silently comparing
    # a software-only baseline with a hardware-accelerated candidate.
    condition["gpu_mode"] = inst.get("gpu_mode")
    required(condition["gpu_mode"] in ("avd-default", "host"), "relaunch with updated control-mingda")
    condition["gles_renderer"] = renderer_identity(call("shell", "dumpsys", "SurfaceFlinger"))

    def screen():
        xml = C["dump_ui"](inst)
        (out/"last-observed.xml").write_text(xml)
        return ET.fromstring(xml)
    def bottom(label):
        matches = [C["bounds_of"](n) for n in screen().iter("node")
                   if n.get("package")==PKG and label in (n.get("text"),n.get("content-desc"))]
        b = max(filter(None, matches), key=lambda item:item[1], default=None)
        required(b and b[1] > SIZES[args.size][1] * .7, f"no visible dock tab {label}; no input sent")
        return (b[0]+b[2])//2, (b[1]+b[3])//2
    labels = ("课表","我的","首页")
    points = [bottom(label) for label in labels]
    def has(label):
        tree = screen()
        if label == "home-content":
            return home_visible(tree)
        return any(n.get("package")==PKG and label in ((n.get("text") or "") + (n.get("content-desc") or ""))
                   for n in tree.iter("node"))
    required(has("home-content"), "begin on demo Home")
    # Validate all targets without relying on tapping a potentially duplicated header.
    for label, (x,y), target in zip(labels, points, ("下一周", "常用", "home-content")):
        call("shell","input","tap",str(x),str(y))
        required(has(target), f"tab {label} did not reach {target}")
    required(args.repetitions >= 3, "need >=3 repetitions")
    route = "; ".join(f"input tap {x} {y}; sleep .45" for x,y in points)
    call("shell",route)  # unmeasured warm-up; no captures/idle polls in the timed section
    runs=[]
    for i in range(args.repetitions):
        call("shell","dumpsys","gfxinfo",PKG,"reset")
        call("shell",route)
        raw = call("shell","dumpsys","gfxinfo",PKG,"framestats")
        (out/f"gfx-{i+1}.txt").write_text(raw)
        runs.append(metric(raw))
        required(has("home-content"), "wrong final tab")
    refresh = call("shell","dumpsys","SurfaceFlinger","--latency").splitlines()
    required(refresh and refresh[0].strip().isdigit() and int(refresh[0]) > 0,
             "unknown display period; cannot compare perf runs")
    condition["refresh_period_ns"] = int(refresh[0])
    condition["points_px"] = points
    result = dict(condition=condition, apk_sha256=sha(inst["apk"]), runs=runs, medians=summary(runs))
    save(out/"metrics.json", result)
    print(out/"metrics.json")


def clip(args):
    """Capture real-speed tabs -> Me -> read-only Account -> in-app Back in a separate pass."""
    call, _, out, inst, _ = active(args)
    adb = [C["adb_bin"](), "-s", C["serial_of"](inst)]
    def bounds(label, bottom=False):
        xml = C["dump_ui"](inst)
        (out/"last-observed.xml").write_text(xml)
        tree = ET.fromstring(xml)
        if label == "home-content":
            required(home_visible(tree), "not on Home; inspect last-observed.xml")
            return None
        rects = [C["bounds_of"](n) for n in tree.iter("node") if n.get("package") == PKG
                 and label in (n.get("text"), n.get("content-desc"))]
        rects = sorted(filter(None, rects), key=lambda r:r[1])
        required(rects, "missing action/anchor: "+label)
        x1,y1,x2,y2 = rects[-1 if bottom else 0]
        return ((x1+x2)//2,(y1+y2)//2)
    def tap(point):
        call("shell","input","tap",*(str(i) for i in point))
    # Resolve public controls outside the captured gesture; uiautomator waits for idle.
    bounds("home-content")
    me = bounds("我的",True)
    schedule = bounds("课表",True)
    home = bounds("首页",True)
    tap(me)
    account = bounds("教务账号")
    tap(account)
    bounds("学号")
    back = bounds("我的")
    tap(back)
    bounds("常用")
    tap(home)
    bounds("home-content")
    remote = "/sdcard/"+args.run_id+"-"+args.size+"-s"+str(args.scale)+".mp4"
    proc = subprocess.Popen(adb+["shell","screenrecord","--time-limit","8",remote],
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    try:
        time.sleep(1.4)
        required(proc.poll() is None, "screenrecord did not start")
        points = [(schedule,.06),(me,.70),(account,.65),(back,.70),(home,.65)]
        shell_doc = "; ".join(f"input tap {x} {y}; sleep {delay}" for (x,y),delay in points)
        call("shell",shell_doc)
        bounds("home-content")
        _, err = proc.communicate(timeout=20)
        required(proc.returncode==0, "screenrecord failed: "+err.decode(errors="replace"))
    finally:
        if proc.poll() is None:
            proc.terminate()
            proc.wait(timeout=5)
    video = call("exec-out","cat",remote,binary=True)
    required(len(video)>32 and video[4:8]==b"ftyp", "missing video")
    (out/"tab-page-back.mp4").write_bytes(video)
    save(out/"clip.json",dict(actions=shell_doc, scope="demo APK; inspect transitions before marking pass"))
    print(out)


# Candidate-specific tests: keep out of the common before/after microbenchmark.
NEW_CASES = {
    "ui.app.ScheduleWeekFeedbackTest": ["swipingBackToInitialWeekUpdatesCurrentHostAndLatestCallback"],
    "ui.app.WidgetSheetMotionInteractionTest": [
        "externalSelectionAndRapidReplacementAlwaysShowTheCurrentForm",
        "oldPinFeedbackCannotCloseAReopenedPreviewOfTheSameForm",
        "liveReducedMotionSnapsTheWidgetSheetAndDoesNotReplayPreviewOnRestore"],
    "ui.app.MapSheetCameraMotionTest": [
        "latestTargetAndFingerOwnTheSameAtomicCameraPose",
        "actualPointerDownCancelsBeforeSlopAndDragRemainsResponsive"],
    "ui.campus.ecard.EcardFlipSecurityMotionTest": [
        "closingImmediatelyRetiresRealBackFaceAndOldPaymentActions",
        "openingRetiresOldFrontTargetsEvenBeforeTheSpringReachesMidpoint"],
    "ui.app.hehe.HeheArchPeekMotionTest": [
        "interruptingTheCompletionBlinkDoesNotLeaveTheNextPullClosedEyed"],
    "ui.app.ColdStartMotionBehaviorTest": [
        "turningMotionOffDuringFlightFinishesLoginHandoffOnceAndDoesNotRestart",
        "removingCoverageCancelsPendingCallbacksAndNextMountUsesCurrentRoute"],
    "ui.app.ReflowMotionBehaviorTest": ["firstMovingFrameIsGentleAndLiveDisableSettlesImmediately"],
    "ui.app.NavigationMotionBehaviorTest": ["firstUnvisitedTabHasAnActualIntermediateFrameAndImmediateInput",
        "reversingTheTransitionDoesNotFlashAnEndpoint", "turningMotionOffAndBackOnDuringAChangeDoesNotReplayOldFrames"],
    "ui.app.PageMotionJourneyTest": ["previewBannerMovesItsRealNeighborAndDepartedActionIsImmediatelyGone",
        "changingFeesDoesNotEraseAlreadyReadChartLabels", "reducedMotionSettlesBeforeDelayedIntroAndDoesNotReplayOnRestore"],
    "ui.app.popup.BottomSheetMotionInteractionTest": [
        "shortDragReturnsThroughIntermediateGeometryInsteadOfJumpingOnRelease",
        "sameSheetReopenedBeforeDismissalSettlesAtItsOriginalPosition",
        "dismissalCallbackCanReopenExactSameRequestBeforeAnyHostRecomposition",
        "systemMotionToggleReachesAnAlreadyOpenSheetAndInterruptsItsReturn",
        "reducedMotionStillTracksTouchButSnapsAtRelease"],
    "ui.app.popup.PopupMorphMotionInteractionTest": ["reEnablingMotionDoesNotReplayMorphOfAnAlreadyOpenCard"],
    "ui.app.popup.SnackbarMotionInteractionTest": ["replacedActionIsGoneAndNewActionWorksWhileCardResizes"],
    "ui.campus.bus.CampusBusMotionInteractionTest": ["reverseAgainWhileLoadingAndDropLateResponseFromOldDirection"],
    "ui.campus.rooms.EmptyRoomsMotionInteractionTest": ["lateOldQueryCannotOverwriteAChangedDate"],
    "ui.seat.SeatAtlasInteractionTest": ["growingTheActionDockDoesNotLoseAnUnfocusedMapZoom"],
    "ui.seat.SeatMotionInterruptionTest": ["pointerTakesTheDisplayedFrameAndNoLaterFrameOverwritesIt",
        "resizingAnInFlightLocateCompletesAndAnOverviewStillFitsTheNewViewport"],
}
MAP_CASES = {"ui.seat.SeatFinderFlowTest": ["systemBackClosesSheetThenMapThenSeatRoute",
                                            "edgeSwipeReturnsFromMapWithoutLeavingSeatFinder"]}


# Follow-up product polish tests run separately from the frozen 30 navigation/
# motion cases, so the baseline certificate and new coverage counts stay distinct.
POLISH_CASES = {
    "ui.app.CommonControlsAccessibilityTest": [
        "onboardingBackIsNamedReachableAndAbsentAtRoot",
        "secondaryBackAnnouncesButtonRoleAndInvokesOnce"],
    "ui.app.AppThemeShadowMotionTest": ["layeredShadowMatchesLegacyAcrossResizeAndTheme"],
    "ui.campus.bus.CampusBusFactsInteractionTest": [
        "retryRetiresFailedNoticeWhilePendingAndOnlyPublishesLatestReadout",
        "wrongDirectionReadoutNeverBecomesConfirmedEmptyForSelectedRoute"],
    "ui.campus.rooms.EmptyRoomsFactsInteractionTest": [
        "missingOrCorruptDataDoesNotBecomeConfirmedEmptyBeforeSuccessfulRetry",
        "wrongCampusOrDateCanNeverBePublishedAsConfirmedEmpty"],
    "ui.campus.rooms.EmptyRoomsMidnightInteractionTest": ["todayRollsOverWithoutShowingYesterdayAsEmptyOrChangingMySlot",
        "tomorrowRollsOverWithMyChosenSlot", "lateOldDayReplyCannotOverwriteTheNewDayBoard"],
    "ui.seat.SeatFinderFlowTest": ["resultForAnotherDateCannotOfferCurrentDateBooking",
        "selfConsistentWrongWindowCannotOfferBooking", "leavingAndReturningToReadOnlyPreviewRetiresOldSessionResult"],
    "ui.seat.SeatPlanPreviewOwnershipNativeTest": ["aPreviewStartedBeforeSuccessfulRecheckCannotExpireTheNewSession"],
    "ui.seat.SeatMultiSegmentFlowTest": ["existingBookingAndUncertainSecondAttemptKeepOldRowButDisableNewActions",
        "partialReceiptBesideOfficialAgendaHasOneActionSetAndDisclosesLocalOnlySlot",
        "verifiedSchoolRowButUnfinishedLocalWriteKeepsOneBlockedAgenda"],
    "ui.app.HomeSeatEntryUiTest": ["localOnlyHomeReceiptIsLabelledWithoutClaimingLiveSchoolStatus"],
    "ui.seat.SeatReservationVisualContractTest": ["attemptSummaryKeepsWarningVisibleAndDetailsAreOptIn",
        "narrowLargeTypeAgendaUsesRealRowsAndReadableActions"],
    "ui.seat.SeatModeTabsLayoutTest": ["normalFontKeepsSingleRowAt320dp","largerFontUsesTwoRowsWithoutClippingAnyLabelAt320dp"],
    "ui.app.popup.FloatingCardGrowthInteractionTest": ["sameCardGrowingFromOneRowToAScrollableListKeepsTheFooterTouchable"],
    "ui.app.popup.DialogBodyScrollInteractionTest": ["longCustomBodyScrollsToItsLastRowWhileConfirmRemainsTouchable"],
    "ui.app.AcademicHomeSchedulePolishTest": [
        "singleLineProbeRejectsNarrowClippedAndEllipsizedClock",
        "compactGreetingAndDisabledStatusRemainReadableWithWarning",
        "todaysKnownCoursesRemainWhenSyncStartsAndWhenItFails",
        "compactTimetableClockDoesNotWrapAndPrimaryActionsStillWork",
        "incompletePreviewKeepsKnownCourseAndOffersRetryWithoutPretendingEmpty",
        "missingInsightIsOneHonestStateAndThenPopulationRendersCharts",
        "homeTodayTimelineShowsCompleteClockAndDoubleDigitPeriodsAtLargeFont",
        "emptySavedScheduleDoesNotInventPercentagesAndChangeOnlyRowsRestoreCharts"],
    "ui.campus.AcademicReadoutPolishTest": [
        "scoresPendingThenFailureIsNotNoDataAndGradeOnlyIsNotZero",
        "calendarDayRetiresOldDataAndOldScheduleTargetBeforeNewReply",
        "examProtocolMissingIsRetryableAndOnlyValidEmptyConfirmsNoExams"],
    "ui.app.SecondaryRouteOwnershipUiTest": [
        "externalSwitchToMeClearsSecondaryAndNotificationKeepsNewDestination",
        "retiredBackCallbackCannotPopReplacementRoute",
        "bottomTabsHaveOneSelectedSemanticTarget"],
    "ui.app.ExamRouteFreshnessUiTest": ["changedTermImmediatelyHidesOldResultAndIgnoresLateCompletion"],
    "ui.app.CalendarRouteTargetUiTest": ["futureTermWeekTargetSurvivesActualCalendarToScheduleNavigation"],
    "ui.app.RootRouteRestorationUiTest": [
        "secondaryRouteAndScheduleRootSurviveSavedStateRestoration",
        "sameRootExplicitReplacementRetiresItsOldSecondary"],
    "ui.app.BottomDockHitTest": ["rapidMidFlightTabTouchesReachTheNewTab",
        "horizontalDockDragCommitsExactlyOneTabAndNoTap"],
    "ui.campus.ecard.EcardFactsInteractionTest": [
        "verifiedBalanceAndUnknownBillNeverRenderZeroThenRetryToKnownEmpty",
        "twoIdenticalValidBillRowsKeepTheirCountAndBothCanBeLaidOut"],
    "ui.app.CampusMapLoadingInteractionTest": [
        "loadingImageIsNotFailureAndCannotConfirmUntilReady",
        "changingRoomWhileMountedDoesNotReuseOldSelection"],
}


def polish_cases_for_scale(rows, scale):
    rapid = ("edu.swun.aci.app.ui.app.BottomDockHitTest","rapidMidFlightTabTouchesReachTheNewTab")
    drag = ("edu.swun.aci.app.ui.app.BottomDockHitTest","horizontalDockDragCommitsExactlyOneTabAndNoTap")
    required(scale in (0,1) and rapid in rows and drag in rows, "physical dock regressions missing")
    if scale == 1:
        return rows, [], []
    # Reduced motion cannot have an in-flight pill, but its actual drag/tap
    # ownership remains a useful condition. Other independent cases run at 1x.
    na = [{"method":"#".join(rapid), "status":"not_applicable",
           "reason":"no midflight with OS animation scale 0"}]
    deferred = [{"method":"#".join(row), "status":"not_scheduled",
                 "reason":"required in scale-1 at both viewports"}
                for row in rows if row not in (rapid, drag)]
    return [drag], na, deferred


READINESS_CLASS = "ui.seat.SeatFinderReadinessTest"
READINESS_CASES = {READINESS_CLASS: [
    "initialDelayedReadGoesStraightToExistingAgenda",
    "completeEmptyIsTheOnlyPathToFinder",
    "failedRefreshKeepsPriorRowsWithoutEnablingNewActions",
    "switchingDatesCannotPublishThePreviousDelayedRead",
    "historyCancellationRefreshesWorkspaceWhenClosed",
    "repeatedTodayTomorrowSwitchNeverClipsTheCurrentPrimaryCard",
]}


def readiness_cases_for_theme(rows, theme, scale):
    required(theme in ("dark", "light") and scale in (0, 1), "invalid readiness variant")
    cold = ("edu.swun.aci.app." + READINESS_CLASS, READINESS_CASES[READINESS_CLASS][0])
    switching = ("edu.swun.aci.app." + READINESS_CLASS, "repeatedTodayTomorrowSwitchNeverClipsTheCurrentPrimaryCard")
    required(cold in rows, "cold-entry regression missing")
    required(switching in rows, "date-switch frame regression missing")
    if theme == "dark" and scale == 1:
        return rows, []
    # Every viewport/theme/scale checks the phone video regression; the other
    # semantic transitions run on dark/1x at both viewports without repetition.
    selected = [cold, switching]
    deferred = [{"method": "#".join(row), "status": "not_scheduled",
                 "reason": "required in dark/scale-1 at both viewports"} for row in rows if row not in selected]
    return selected, deferred


def case_rows(source_root, cases):
    """Resolve exact annotated test methods; renamed/missing tests must never pass."""
    rows = []
    used_methods = set()
    for short, methods in cases.items():
        qualified = "edu.swun.aci.app." + short
        path = source_root.joinpath(*qualified.split(".")).with_suffix(".kt")
        required(path.is_file(), "missing case source " + qualified)
        source = path.read_text()
        package, _, name = qualified.rpartition(".")
        required(re.search(r"^package[ \t]+" + re.escape(package) + r"\s*$", source, re.M)
                 and re.search(r"^class[ \t]+" + re.escape(name) + r"\b", source, re.M),
                 "unexpected registered test class " + qualified)
        for method in methods:
            required(method not in used_methods, "duplicate evidence label " + method)
            declared = re.findall(r"^[ \t]*@Test\s+fun\s+" + re.escape(method) + r"\s*\(", source, re.M)
            required(len(declared) == 1, "missing or ambiguous @Test " + qualified + "#" + method)
            used_methods.add(method)
            rows.append((qualified, method))
    return rows


MORPH_CASE = (
    "edu.swun.aci.app.ui.app.popup.PopupMorphMotionInteractionTest",
    "reEnablingMotionDoesNotReplayMorphOfAnAlreadyOpenCard",
)


def candidate_rows_for_viewport(rows, size):
    # active() has already proved wm size and density=320. At <360dp via
    # FloatingCardLayoutPolicy the production card path is a bottom sheet;
    # the floating-card morph is not instantiated. Do not call its assumed skip a pass.
    if SIZES[size][0] // 2 < 360:
        required(MORPH_CASE in rows, "registered floating-card regression missing")
        selected = [row for row in rows if row != MORPH_CASE]
        excluded = [{"method": "#".join(MORPH_CASE), "status": "not_applicable",
                     "reason": "viewport<360dp; FloatingCardLayoutPolicy uses bottom sheet"}]
        return selected, excluded
    required(MORPH_CASE in rows, "floating-card regression is mandatory on normal viewport")
    return rows, []


SCALE_KEYS = ("animator_duration_scale", "transition_animation_scale", "window_animation_scale")


def run_cases(call, rows, out, guard_scale=False, expected_scale=1, instrument_args=()):
    failed = []
    for cls, method in rows:
        if guard_scale:
            prior = {k: call("shell","settings","get","global",k).strip() for k in SCALE_KEYS}
            required(all(float(v) == expected_scale for v in prior.values()), "unexpected animation scale before " + method)
        try:
            raw = call("shell","am","instrument","-w","-r",*instrument_args,"-e","class",cls+"#"+method,RUNNER)
            (out/f"{method}.txt").write_text(raw)
        finally:
            if guard_scale:
                # Candidate cases that alter Android settings must restore them.
                # Detect leaks even if instrumentation crashes; repair on the owned
                # emulator before running the next test, but mark this test failed.
                for k, v in prior.items():
                    actual = call("shell","settings","get","global",k).strip()
                    try:
                        unchanged = float(actual) == expected_scale
                    except ValueError:
                        unchanged = False
                    if not unchanged:
                        call("shell","settings","put","global",k,v)
                        required(float(call("shell","settings","get","global",k).strip()) == expected_scale,
                                 "could not restore "+k)
                        failed.append(method + " leaked " + k)
        if not instrument_ok(raw):
            failed.append(method)
    required(not failed, "failed/not-run instrumentation: "+", ".join(failed)+f"; see {out}")


RECEIPT_FOLDER = "seat-ux-qa"
RECEIPT_ENDPOINT = "multi-cancelled-new-success.png"
RECEIPT_EXTRA = (
    "multi-cancelled-new-success-first-observed.png",
    "multi-cancelled-new-success-first-observed.txt",
    "multi-cancelled-new-success-stable.txt",
)


def receipt_evidence_files(source):
    # Baseline/C5 used capture("cancelled-new-success") without a stable-frame
    # contract. Require the C6 artifacts iff the exact fixture implements the
    # new endpoint path; never decide by attempting a pull and finding files.
    markers = (
        'private fun captureFirstReceipt(',
        'private fun captureSettledReceipt(',
        'captureFirstReceipt("cancelled-new-success")',
        'captureSettledReceipt("cancelled-new-success", "17:00–21:00")',
    )
    found = [marker in source for marker in markers]
    if not any(found):
        required('capture("cancelled-new-success")' in source, "unknown receipt fixture schema")
        return ()
    required(all(found), "receipt fixture has incomplete stable-endpoint contract")
    return RECEIPT_EXTRA


def receipt_evidence_schema(source):
    extra = receipt_evidence_files(source)
    # R2 adds two assertions to the initial retiring-review observation.
    # The version is selected by the fixture's actual source, not by trusting
    # whichever metadata file appears on disk.
    markers = ("false_invalid_warning_count=0", "retiring_review_action_count=0")
    found = [marker in source for marker in markers]
    if any(found):
        required(extra and all(found), "receipt fixture has incomplete retiring-review proof")
        return "settled-endpoint-v2"
    return "settled-endpoint-v1" if extra else "legacy-business-state-only"


def clear_new_receipt_evidence(call, extra):
    if extra:
        # Scope is the disposable run's debug fixture files, never user records.
        # Remove only the four named generated files so a previous viewport
        # cannot satisfy a missing-artifact test in the current viewport.
        required(tuple(extra) == RECEIPT_EXTRA, "unexpected receipt artifact paths")
        call("shell","run-as",PKG,"rm","-f",
             *[f"files/{RECEIPT_FOLDER}/{name}" for name in (RECEIPT_ENDPOINT, *extra)])


def evidence_data_ok(name, data, schema="settled-endpoint-v1"):
    if name.endswith(".png"):
        return data.startswith(b"\x89PNG\r\n\x1a\n")
    if name == RECEIPT_EXTRA[1]:
        if schema == "settled-endpoint-v2":
            retirement = "false_invalid_warning_count=0\nretiring_review_action_count=0\n"
        elif schema == "settled-endpoint-v1":
            retirement = ""
        else:
            return False
        return data in tuple(
            (f"review_semantics_present={value}\n" + retirement +
             "First business-state observation; not a stable visual endpoint.\n").encode()
            for value in ("true", "false")
        )
    if name == RECEIPT_EXTRA[2]:
        return data == (b"review_semantics_present=false\n"
                        b"confirm_action_count=0\n"
                        b"two identical full-display samples separated by display frame opportunities\n")
    return len(data.splitlines()) >= 3


def parse_readiness_metadata(data):
    # Accept literal key/value lines, never evaluate fixture text as code.
    # Duplicated fields must not hide an earlier nonzero action or query count.
    values = {}
    for line in data.decode("utf-8").splitlines():
        key, sep, value = line.partition("=")
        required(sep and re.fullmatch(r"[a-z][a-z0-9_]*", key) and key not in values and value.strip(),
                 "invalid or duplicate readiness evidence field")
        values[key] = value
    return values


def validate_readiness_metadata(data, expected):
    values = parse_readiness_metadata(data)
    required(set(values) == set(expected), "readiness metadata fields differ from fixture contract")
    for key, wanted in expected.items():
        if isinstance(wanted, dict) and set(wanted) == {"min_int"}:
            value = values[key]
            required(re.fullmatch(r"0|[1-9][0-9]*", value) and int(value) >= wanted["min_int"],
                     f"readiness proof {key}={value!r}; expected integer >= {wanted['min_int']}")
        else:
            allowed = wanted if isinstance(wanted, tuple) else (wanted,)
            required(values[key] in allowed, f"readiness proof {key}={values[key]!r}; expected {allowed}")
    return values


def validate_full_display_png(data, size):
    # Owned UiAutomation screenshots are expected to contain full display pixels,
    # not a cropped region or a forged signature/header without render data.
    required(len(data) > 33 and data.startswith(b"\x89PNG\r\n\x1a\n") and data[12:16] == b"IHDR",
             "missing full-display PNG")
    actual = (int.from_bytes(data[16:20],"big"), int.from_bytes(data[20:24],"big"))
    required(actual == SIZES[size], f"wrong rendered viewport {actual}, expected {SIZES[size]}")
    depth, color, compression, filter_method, interlace = data[24:29]
    channels = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}
    required(color in channels and depth in (1,2,4,8,16) and (compression,filter_method,interlace) == (0,0,0),
             "unexpected screenshot PNG format")
    stride = (actual[0]*channels[color]*depth + 7)//8 + 1
    expected = stride*actual[1]
    # Validate chunk framing/CRC and the complete deflate stream before counting a
    # screenshot. Cap decompression to the expected pixel length.
    pos, idat, ended = 8, [], False
    while pos + 12 <= len(data):
        count = int.from_bytes(data[pos:pos+4],"big")
        end = pos+8+count
        required(end+4 <= len(data), "truncated PNG chunk")
        name, payload = data[pos+4:pos+8], data[pos+8:end]
        required(zlib.crc32(name+payload) == int.from_bytes(data[end:end+4],"big"), "corrupt PNG chunk")
        if name == b"IDAT":
            idat.append(payload)
        pos = end+4
        if name == b"IEND":
            required(count == 0 and pos == len(data), "invalid PNG ending")
            ended = True
            break
    required(ended and idat, "missing complete screenshot pixel data")
    decoder = zlib.decompressobj()
    try:
        pixels = decoder.decompress(b"".join(idat), expected+1)
    except zlib.error as error:
        raise ValueError("invalid screenshot pixel stream") from error
    required(decoder.eof and not decoder.unused_data and len(pixels) == expected and
             all(pixels[i] <= 4 for i in range(0,expected,stride)), "incomplete screenshot pixel stream")


READINESS_FOLDER = "seat-entry-qa"
# Stage/read minima mirror the exact controlled fake-port journey. Pending
# snapshots deliberately do not claim animation movement; they prove state.
READINESS_STAGES = {
    "initialDelayedReadGoesStraightToExistingAgenda": [
        ("cold-first","loading",1), ("cold-mid","loading",1), ("cold-existing","existing",1)],
    "completeEmptyIsTheOnlyPathToFinder": [
        ("empty-incomplete","error",1), ("empty-ready","empty",2)],
    "failedRefreshKeepsPriorRowsWithoutEnablingNewActions": [
        ("refresh-pending","loading",2), ("refresh-failed","error",2),
        ("session-pending","loading",4), ("session-expired","error",4)],
    "switchingDatesCannotPublishThePreviousDelayedRead": [
        ("date-tomorrow-pending","loading",2), ("date-tomorrow-ready","empty",2),
        ("midnight-pending","loading",4), ("midnight-existing","existing",4)],
    "historyCancellationRefreshesWorkspaceWhenClosed": [
        ("history-exit-pending","loading",2), ("history-exit-ready","empty",3)],
    # The frame-by-frame clipped bounds and current-date assertions are checked
    # inside the instrumented test, not inferred from a settled screenshot.
    "repeatedTodayTomorrowSwitchNeverClipsTheCurrentPrimaryCard": [],
}


READINESS_ANCHORS = {
    "cold-existing":"今天的安排", "midnight-existing":"今天的安排",
    "empty-incomplete":"预约记录尚未核实", "empty-ready":"优先推荐能连续学习的座位",
    "refresh-pending":"上次记录 · 待核对", "refresh-failed":"预约状态待核实，请核对后再添加。",
    "session-expired":"先连接学校图书馆", "date-tomorrow-ready":"优先推荐能连续学习的座位",
    "history-exit-pending":"上次记录 · 待核对",
    "history-exit-ready":"优先推荐能连续学习的座位",
}


def readiness_specs_for_rows(source, rows, theme):
    required(theme in ("light", "dark"), "invalid fixture theme")
    for stage_list in READINESS_STAGES.values():
        for stem, state, _ in stage_list:
            pattern = r'capture\("' + re.escape(stem) + r'",\s*"' + state + r'",'
            required(re.search(pattern, source), "readiness stage missing from exact fixture: " + stem)
    fields = ("state","theme","state_anchor","state_anchor_count",
              "default_recommendation_count","active_wrong_action_count","query_calls","reserve_calls","book_reads")
    required(all(f"{field}=" in source for field in fields), "readiness fixture metadata contract differs")
    required('File(i.targetContext.filesDir, "seat-entry-qa")' in source and
             '"entry-$stem.png"' in source and '"entry-$stem.txt"' in source,
             "readiness fixture artifact paths differ")
    specs = []
    for cls, method in rows:
        required(cls == "edu.swun.aci.app."+READINESS_CLASS and method in READINESS_STAGES,
                 "unregistered readiness evidence method")
        for stem, state, minimum in READINESS_STAGES[method]:
            anchor = READINESS_ANCHORS.get(stem, "正在核对预约")
            required(f'"{anchor}"' in source, "readiness visible anchor missing from exact fixture: "+stem)
            specs.append({"method":method,"stem":"entry-"+stem,"fields":{
                "state":state,"theme":theme,"state_anchor":anchor,"state_anchor_count":"1",
                "default_recommendation_count":"1" if state == "empty" else "0",
                "active_wrong_action_count":"0","query_calls":"0","reserve_calls":"0",
                "book_reads":{"min_int":minimum},
            }})
    return specs


def readiness_file_names(specs):
    stems = [spec["stem"] for spec in specs]
    required(len(stems) == len(set(stems)) and all(re.fullmatch(r"[a-z0-9][a-z0-9_-]*", stem) for stem in stems),
             "invalid or duplicate readiness evidence stem")
    return [stem+suffix for stem in stems for suffix in (".png",".txt")]


def clear_readiness_evidence(call, specs):
    names = readiness_file_names(specs)
    if names:
        # Only exact synthetic test-created files on the emulator already
        # authenticated by active(). Never touch records or account state.
        call("shell","run-as",PKG,"rm","-f",
             *[f"files/{READINESS_FOLDER}/{name}" for name in names])


def readiness_transition_checks(specs, records):
    # Holding one pending state may legitimately yield byte-identical PNGs. If
    # the asserted visible state anchor changed, identical full PNG bytes are
    # evidence of a stale capture, not a visual endpoint. Different bytes alone
    # are NOT proof of smoothness or correctness; review the actual images too.
    by_name = {record["name"]:record for record in records if record["valid"]}
    previous = {}
    checks, errors = [], []
    for spec in specs:
        method = spec.get("method")
        anchor = spec["fields"].get("state_anchor")
        name = spec["stem"]+".png"
        record = by_name.get(name)
        if method is None or anchor is None or record is None:
            continue
        prior = previous.get(method)
        if prior and prior[0] != anchor:
            distinct = prior[2] != record["sha256"]
            checks.append({"before":prior[1], "after":name, "distinct_png_bytes":distinct})
            if not distinct:
                errors.append(f"{prior[1]} and {name} are identical despite changed visible anchor")
        previous[method] = (anchor, name, record["sha256"])
    return checks, errors


def collect_readiness_evidence(call, out, specs, size):
    # Preserve evidence and individual errors even on red instrumentation.
    # Existence of a partial artifact never upgrades a failed or missing case.
    readiness_file_names(specs)
    records, errors = [], []
    prior_reads = {}
    for spec in specs:
        for suffix in (".png",".txt"):
            name = spec["stem"] + suffix
            record = {"name":name, "valid":False}
            try:
                data = call("exec-out","run-as",PKG,"cat",f"files/{READINESS_FOLDER}/{name}",binary=True)
                path = out/name
                path.write_bytes(data)
                record["sha256"] = sha(path)
                if suffix == ".png":
                    validate_full_display_png(data, size)
                else:
                    record["fields"] = validate_readiness_metadata(data, spec["fields"])
                    if "method" in spec and "book_reads" in record["fields"]:
                        reads = int(record["fields"]["book_reads"])
                        previous = prior_reads.get(spec["method"],0)
                        required(reads >= previous, "reservation read count moved backward within one fixture")
                        prior_reads[spec["method"]] = reads
                record["valid"] = True
            except (ValueError, OSError, subprocess.SubprocessError) as error:
                record["error"] = str(error)
                errors.append(f"{name}: {error}")
            records.append(record)
    comparisons, stale_errors = readiness_transition_checks(specs, records)
    errors.extend(stale_errors)
    save(out/"readiness-artifact-check.json", {"files":records, "transition_checks":comparisons, "errors":errors})
    return errors


def polish_fixture_condition(call, condition, inst, test_apk, recipe):
    raw_font = call("shell","settings","get","system","font_scale").strip()
    font = 1.0 if raw_font in ("null","") else float(raw_font)
    required(0 < font <= 10, "invalid emulator font scale")
    return dict(condition, recipe=recipe, apk_sha256=sha(inst["apk"]),
                test_apk_sha256=sha(test_apk), font_scale=font, font_scale_setting=raw_font)


def fixtures(args):
    call, condition, out, inst, _ = active(args)
    test_apk = Path(inst["apk"]).parents[1] / "androidTest/debug/app-debug-androidTest.apk"
    path = call("shell","pm","path",PKG+".test").strip()
    required(path.startswith("package:/") and "\n" not in path, "matching runner APK not installed")
    required(sha(test_apk) == call("shell","sha256sum",path.partition(":")[2]).split()[0],
             "test APK differs from this checkout's build")
    rows = [
        (REFLOW, "siblingActuallyMovesAtChangingSpeedAndCurrentContentRemainsInteractive"),
        (REFLOW, "interruptedMotionReversesWithoutJumpingAndFollowingButtonIsStillLive"),
        (LIBRARY, "actualLibraryMapFollowsRecommendationReflowInsteadOfTeleporting"),
        (BOOKING, "cancelledMorningThenMapSeat077ShowsOnlyTheActualNewBooking"),
    ] if args.scale == 1 else [(REFLOW, "operatingSystemReducedMotionSnapsWhenAnimatorScaleIsZero")]
    required(RUNNER in call("shell","pm","list","instrumentation"), "install matching debug androidTest APK")
    if args.command == "seat-readiness":
        condition = polish_fixture_condition(call, condition, inst, test_apk, "hehe-seat-readiness-v1")
        source_root = C["REPO"] / "android/app/src/androidTest/kotlin"
        rows = case_rows(source_root, READINESS_CASES)
        rows, deferred = readiness_cases_for_theme(rows, args.theme, args.scale)
        source_file = source_root.joinpath(*("edu.swun.aci.app."+READINESS_CLASS).split(".")).with_suffix(".kt")
        specs = readiness_specs_for_rows(source_file.read_text(), rows, args.theme)
        planned = ["#".join(row) for row in rows]
        save(out/"plan.json",dict(condition=condition, planned_methods=planned, not_scheduled=deferred,
                                  fixture_source_sha256=sha(source_file), expected_evidence=specs))
        clear_readiness_evidence(call, specs)
        failure = None
        try:
            run_cases(call, rows, out, guard_scale=True, expected_scale=args.scale,
                      instrument_args=("-e", "motion_theme", args.theme))
        except (ValueError, OSError, subprocess.SubprocessError) as error:
            failure = error
        # Reject missing/incorrect evidence, but preserve partial artifacts on a
        # red test run rather than cleaning up the only reproduction.
        errors = collect_readiness_evidence(call, out, specs, args.size)
        if failure is not None:
            raise failure
        required(not errors, "invalid readiness artifacts: "+"; ".join(errors))
        save(out/"results.json",dict(condition=condition, scope="isolated emulator; delayed synthetic school records",
                                     passed_methods=planned, not_scheduled=deferred,
                                     evidence_files=readiness_file_names(specs)))
        print(out)
        return
    if args.command == "polish-cases":
        condition = polish_fixture_condition(call, condition, inst, test_apk, "hehe-product-polish-v1")
        source_root = C["REPO"] / "android/app/src/androidTest/kotlin"
        rows = case_rows(source_root, POLISH_CASES)
        rows, excluded, deferred = polish_cases_for_scale(rows, args.scale)
        planned = ["#".join(row) for row in rows]
        sources = {cls:sha(source_root.joinpath(*cls.split(".")).with_suffix(".kt")) for cls,_ in rows}
        save(out/"plan.json",dict(condition=condition, planned_methods=planned,
                                  not_applicable=excluded, not_scheduled=deferred,
                                  fixture_source_sha256=sources))
        run_cases(call, rows, out, guard_scale=True, expected_scale=args.scale)
        save(out/"results.json",dict(condition=condition, scope="isolated emulator; polish fixtures",
                                     passed_methods=planned, not_applicable=excluded, not_scheduled=deferred))
        print(out)
        return
    if args.command in ("map-back", "candidate-cases"):
        required(args.scale == 1, "run extra cases at normal OS scale; they control their own test clock")
        cases = NEW_CASES if args.command == "candidate-cases" else MAP_CASES
        rows = case_rows(C["REPO"] / "android/app/src/androidTest/kotlin", cases)
        excluded = []
        if args.command == "candidate-cases":
            rows, excluded = candidate_rows_for_viewport(rows, args.size)
        planned = [f"{c}#{m}" for c,m in rows]
        # Preserve the full applicable/not-applicable matrix even if instrumentation fails.
        save(out/"plan.json",dict(condition=condition, planned_methods=planned, not_applicable=excluded))
        run_cases(call, rows, out, guard_scale=args.command == "candidate-cases")
        save(out/"results.json",dict(condition=condition, scope="isolated emulator; fixture UI only",
                                     passed_methods=planned, not_applicable=excluded))
        print(out)
        return
    extra = ()
    schema = "not-exercised-at-scale-zero"
    if args.scale == 1:
        source = C["REPO"].joinpath("android/app/src/androidTest/kotlin",
                                    *BOOKING.split(".")).with_suffix(".kt").read_text()
        extra = receipt_evidence_files(source)
        schema = receipt_evidence_schema(source)
        save(out/"receipt-evidence-plan.json",dict(schema=schema, required_files=[RECEIPT_ENDPOINT,*extra]))
        clear_new_receipt_evidence(call, extra)
    run_cases(call, rows, out)
    dirs = ({"motion-qa":["reflow-start.png","reflow-mid.png","reflow-end.png","reflow-reset.png","reflow-samples.csv",
                           "library-reflow-before.png","library-reflow-during.png","library-reflow-after.png","library-reflow.csv"],
             RECEIPT_FOLDER:["multi-cancelled-new-review.png",RECEIPT_ENDPOINT,*extra]}
            if args.scale == 1 else {"motion-qa":["reflow-reduced.png"]})
    for folder, names in dirs.items():
        for name in names:
            data = call("exec-out","run-as",PKG,"cat",f"files/{folder}/{name}",binary=True)
            required(evidence_data_ok(name, data, schema), "invalid captured file "+name)
            (out/name).write_bytes(data)
    if args.scale == 1:
        for pre,mid,end in [("reflow-start","reflow-mid","reflow-end"),
                            ("library-reflow-before","library-reflow-during","library-reflow-after")]:
            required(len({sha(out/(n+".png")) for n in (pre,mid,end)})==3,"identical captured phases")
    save(out/"fixture.json",dict(condition=condition, scope="emulator; synthetic school fixture, not a real booking",
                                 receipt_evidence_schema=schema,
                                 passed_methods=[f"{c}#{m}" for c,m in rows]))
    print(out)


def main():
    p=argparse.ArgumentParser(description=__doc__)
    sub=p.add_subparsers(dest="command",required=True)
    for name in ("capture","fixtures","clip","map-back","candidate-cases","polish-cases","seat-readiness"):
        q=sub.add_parser(name)
        q.add_argument("--run-id",required=True)
        q.add_argument("--size",choices=SIZES,required=True)
        q.add_argument("--scale",type=int,choices=[0,1],required=True)
        if name=="capture":
            q.add_argument("--repetitions",type=int,default=5)
        if name=="seat-readiness":
            q.add_argument("--theme",choices=("dark","light"),required=True)
    cmp=sub.add_parser("compare")
    cmp.add_argument("baseline",type=Path)
    cmp.add_argument("candidate",type=Path)
    args=p.parse_args()
    if args.command=="compare":
        result=compare(json.loads(args.baseline.read_text()), json.loads(args.candidate.read_text()))
        print(json.dumps(result,indent=2))
        return 0 if result["within_tolerance"] else 1
    {"capture":capture, "clip":clip, "fixtures":fixtures, "map-back":fixtures, "candidate-cases":fixtures, "polish-cases":fixtures, "seat-readiness":fixtures}[args.command](args)
    return 0


if __name__=="__main__":
    try:
        raise SystemExit(main())
    except (ValueError,OSError,subprocess.SubprocessError,KeyError) as error:
        raise SystemExit(f"motion-proof: {error}")
