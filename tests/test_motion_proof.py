"""Offline contract for the emulator motion measurement tools, including invalid samples."""
import copy
import runpy
from pathlib import Path

import unittest

M = runpy.run_path(str(Path(__file__).resolve().parents[1] / ".claude/skills/verify-mingda/scripts/motion-proof.py"))
RAW = """** Graphics info for pid 3330 [com.hehe.mingda.debug] **

Stats since: 123456000ns
Total frames rendered: 100
Janky frames: 4 (4.00%)
Janky frames (legacy): 2 (2.00%)
50th percentile: 8ms
90th percentile: 16ms
95th percentile: 18ms
"""
OK = """INSTRUMENTATION_STATUS_CODE: 1
INSTRUMENTATION_STATUS_CODE: 0
INSTRUMENTATION_RESULT: stream=
Time: 1.234

OK (1 test)
INSTRUMENTATION_CODE: -1
"""


class MotionProofContract(unittest.TestCase):
    def test_measurement_and_repetitions(self):
        sample = M["metric"](RAW)
        self.assertEqual(sample, dict(frames=100, janky_frames=4, jank_pct=4., p50_ms=8., p95_ms=18.))
        with self.assertRaises(ValueError):
            M["summary"]([sample,sample])
        self.assertEqual(M["summary"]([sample, dict(sample, p95_ms=50),sample])["p95_ms"], 18.)

    def test_unusable_evidence_never_reports_zero_jank(self):
        for bad in (RAW.replace("100","2"), RAW.replace("Janky frames:",""),
                    RAW.replace("18ms","3ms"), RAW.replace("4 (4","104 (4"), RAW+RAW,""):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                M["metric"](bad)

    def test_ignored_tests_or_absent_completion_are_not_passes(self):
        self.assertTrue(M["instrument_ok"](OK))
        for bad in (OK.replace("OK (1 test)","OK (0 tests)"), *[
            OK.replace("STATUS_CODE: 0",f"STATUS_CODE: {code}") for code in (-4,-3,-2)],
            OK.replace("INSTRUMENTATION_CODE: -1",""), "FAILURES!!!"):
            with self.subTest(bad=bad):
                self.assertFalse(M["instrument_ok"](bad))

    def test_comparison_rejects_missing_identity_or_regression(self):
        b=dict(condition={"recipe":"tabs", "size":"640x1136", "gpu_mode":"avd-default", "gles_renderer":"Mesa, llvmpipe, OpenGL ES 3.2"},apk_sha256="baseline",
               runs=[M["metric"](RAW) for _ in range(3)])
        a=copy.deepcopy(b)
        with self.assertRaisesRegex(ValueError, "same APK"):
            M["compare"](b,a)
        a["apk_sha256"]="candidate"
        self.assertTrue(M["compare"](b,a)["within_tolerance"])
        a["condition"]["size"]="780x1688"
        with self.assertRaisesRegex(ValueError, "unmatched"):
            M["compare"](b,a)
        a["condition"]["size"]=b["condition"]["size"]
        a["runs"].pop()
        with self.assertRaisesRegex(ValueError, "counts"):
            M["compare"](b,a)
        a["runs"]=[M["metric"](RAW.replace("18ms","25ms")) for _ in range(3)]
        self.assertFalse(M["compare"](b,a)["within_tolerance"])
        a["runs"]=[M["metric"](RAW.replace("4 (4","8 (8")) for _ in range(3)]
        self.assertFalse(M["compare"](b,a)["within_tolerance"])

    def test_home_visibility_requires_app_content_not_a_persistent_tab_label(self):
        from xml.etree.ElementTree import fromstring
        def tree(pkg, label):
            return fromstring(f'<hierarchy><node package="{pkg}" text="{label}"/></hierarchy>')
        for label in ("课堂签到", "今日课表"):
            self.assertTrue(M["home_visible"](tree(M["PKG"], label)))
        self.assertFalse(M["home_visible"](tree(M["PKG"], "首页")))
        self.assertFalse(M["home_visible"](tree("other.app", "课堂签到")))


    def test_api35_process_and_viewroot_counters_are_not_double_counted(self):
        # API35 observed process envelope + subsequent per-window histogram.
        profile = RAW.replace("100", "30").replace("4 (4.00%)", "30 (100.00%)")
        profile = profile.replace("18ms", "200ms").replace("8ms", "150ms")
        window = "\ncom.hehe.mingda.debug/edu.swun.aci.app.MainActivity/android.view.ViewRootImpl@fd25\n"
        window += profile.split("Total frames rendered:")[1]
        window = window.replace("@fd25\n", "@fd25\nTotal frames rendered:")
        self.assertEqual(M["metric"](profile + window),
                         dict(frames=30, janky_frames=30, jank_pct=100., p50_ms=150., p95_ms=200.))
        # Window numbers may be different; they do not override the aggregate.
        self.assertEqual(M["metric"](RAW + window)["frames"], 100)
        # Some dump commands report several processes. Match exact name, not prefix.
        other = RAW.replace("[com.hehe.mingda.debug]", "[com.hehe.mingda.debug:remote]").replace("3330", "2220")
        self.assertEqual(M["metric"](other + RAW + other)["frames"], 100)
        for malformed in (RAW + RAW.replace("3330", "4444"), other,
                          RAW.split("Total frames rendered:")[0] + window):
            with self.assertRaises(ValueError):
                M["metric"](malformed)

    def test_renderer_provenance_and_saturated_measurement(self):
        renderer = "Google (Apple), Android Emulator OpenGL ES Translator (Apple M1), OpenGL ES 3.2"
        self.assertEqual(M["renderer_identity"]("Other section\n  GLES: "+renderer+"\n"), renderer)
        for invalid in ("no GLES line", "GLES: unknown", "GLES: unknown\nGLES: other"):
            with self.assertRaises(ValueError):
                M["renderer_identity"](invalid)
        saturated = M["metric"](RAW.replace("4 (4.00%)", "100 (100.00%)"))
        b=dict(condition=dict(gpu_mode="host", gles_renderer=renderer), apk_sha256="baseline",
               runs=[saturated]*5)
        a=copy.deepcopy(b)
        a["apk_sha256"]="candidate"
        result=M["compare"](b,a)
        self.assertIsNone(result["within_tolerance"])
        self.assertIn("inconclusive", result["verdict"])
        a["condition"]["gles_renderer"]="SwiftShader"
        with self.assertRaisesRegex(ValueError,"unmatched"):
            M["compare"](b,a)
        del a["condition"]["gles_renderer"]
        with self.assertRaisesRegex(ValueError,"GPU provenance"):
            M["compare"](b,a)

    def test_gpu_option_only_builds_launch_command_and_keeps_default(self):
        from unittest.mock import patch
        c = M["C"]
        parser = c["build_parser"]()
        args = parser.parse_args(["launch", "--run-id", "dummy", "--gpu", "host"])
        self.assertEqual(args.gpu, "host")
        self.assertIsNone(parser.parse_args(["launch", "--run-id", "dummy"]).gpu)
        with self.assertRaises(SystemExit):
            parser.parse_args(["launch", "--run-id", "dummy", "--gpu", "nonsense"])
        with patch.dict(c["emulator_args"].__globals__, {"emulator_bin": lambda: "emulator"}):
            normal = c["emulator_args"]("QA", 5580)
            self.assertNotIn("-gpu", normal)
            self.assertEqual(c["emulator_args"]("QA", 5580, "host"), normal+["-gpu","host"])

    def test_candidate_case_registry_matches_all_source_annotations(self):
        base = Path(__file__).resolve().parents[1] / "android/app/src/androidTest/kotlin"
        rows = M["case_rows"](base, M["NEW_CASES"])
        self.assertEqual(len(rows), 30)
        self.assertEqual(len(M["case_rows"](base, M["MAP_CASES"])), 2)
        with self.assertRaisesRegex(ValueError, "missing or ambiguous @Test"):
            M["case_rows"](base, {"ui.app.ColdStartMotionBehaviorTest": ["inventedMethod"]})
        with self.assertRaisesRegex(ValueError, "duplicate evidence label"):
            method = "removingCoverageCancelsPendingCallbacksAndNextMountUsesCurrentRoute"
            M["case_rows"](base, {"ui.app.ColdStartMotionBehaviorTest": [method, method]})

    def test_scale_leak_fails_case_and_is_repaired_before_next_case(self):
        import tempfile
        state = dict.fromkeys(M["SCALE_KEYS"], "1")
        executed = []
        def call(*args):
            if args[:4] == ("shell", "settings", "get", "global"):
                return state[args[4]]
            if args[:4] == ("shell", "settings", "put", "global"):
                state[args[4]] = args[5]
                return ""
            self.assertEqual(args[:3], ("shell", "am", "instrument"))
            self.assertTrue(all(v == "1" for v in state.values()))
            executed.append(args[-2])
            if len(executed) == 1:
                state["animator_duration_scale"] = "0"
            return OK
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaisesRegex(ValueError, "leaked animator_duration_scale"):
                M["run_cases"](call, [("Example", "leaker"), ("Example", "next")], Path(tmp), guard_scale=True)
        self.assertEqual(len(executed), 2)
        self.assertTrue(all(v == "1" for v in state.values()))

    def test_floating_card_morph_is_not_applicable_only_below_360dp(self):
        base = Path(__file__).resolve().parents[1] / "android/app/src/androidTest/kotlin"
        rows = M["case_rows"](base, M["NEW_CASES"])
        small, excluded = M["candidate_rows_for_viewport"](rows, "small")
        self.assertEqual(len(small), 29)
        self.assertNotIn(M["MORPH_CASE"], small)
        self.assertIn("viewport<360dp", excluded[0]["reason"])
        self.assertEqual(excluded[0]["status"], "not_applicable")
        normal, excluded = M["candidate_rows_for_viewport"](rows, "normal")
        self.assertEqual(len(normal), 30)
        self.assertIn(M["MORPH_CASE"], normal)
        self.assertEqual(excluded, [])
        # Missing the candidate's declared normal test cannot become a pass.
        with self.assertRaisesRegex(ValueError, "mandatory"):
            M["candidate_rows_for_viewport"](small, "normal")

    def test_receipt_evidence_requires_source_capability_not_missing_device_files(self):
        source = Path(__file__).resolve().parents[1].joinpath(
            "android/app/src/androidTest/kotlin", *M["BOOKING"].split(".")).with_suffix(".kt").read_text()
        self.assertEqual(M["receipt_evidence_files"](source), M["RECEIPT_EXTRA"])
        self.assertEqual(M["receipt_evidence_files"]('capture("cancelled-new-success")'), ())
        with self.assertRaisesRegex(ValueError, "incomplete stable-endpoint"):
            M["receipt_evidence_files"](source.replace('captureFirstReceipt("cancelled-new-success")',
                                                        'capture("cancelled-new-success")'))
        with self.assertRaisesRegex(ValueError, "unknown receipt"):
            M["receipt_evidence_files"]("no known capture")
        calls = []
        M["clear_new_receipt_evidence"](lambda *args: calls.append(args), ())
        self.assertEqual(calls, [])
        M["clear_new_receipt_evidence"](lambda *args: calls.append(args), M["RECEIPT_EXTRA"])
        self.assertEqual(calls[0][:5], ("shell", "run-as", M["PKG"], "rm", "-f"))
        self.assertEqual(calls[0][5:], tuple("files/seat-ux-qa/"+n for n in
                                            (M["RECEIPT_ENDPOINT"], *M["RECEIPT_EXTRA"])))
        with self.assertRaisesRegex(ValueError, "unexpected receipt artifact"):
            M["clear_new_receipt_evidence"](lambda *args: calls.append(args), ("unknown",))

    def test_receipt_metadata_requires_exact_stability_and_marks_initial_frame(self):
        first, stable = M["RECEIPT_EXTRA"][1:]
        before = b"review_semantics_present=true\nFirst business-state observation; not a stable visual endpoint.\n"
        end = b"review_semantics_present=false\nconfirm_action_count=0\ntwo identical full-display samples separated by display frame opportunities\n"
        self.assertTrue(M["evidence_data_ok"](first, before))
        self.assertTrue(M["evidence_data_ok"](first, before.replace(b"true", b"false")))
        self.assertTrue(M["evidence_data_ok"](stable, end))
        for bad in (before, end.replace(b"false", b"true"), end.replace(b"count=0", b"count=1"), b""):
            self.assertFalse(M["evidence_data_ok"](stable, bad))

    def test_receipt_schema_v2_enforces_both_zero_retirement_counts_without_relaxing_v1(self):
        source = Path(__file__).resolve().parents[1].joinpath(
            "android/app/src/androidTest/kotlin", *M["BOOKING"].split(".")).with_suffix(".kt").read_text()
        self.assertEqual(M["receipt_evidence_schema"](source), "settled-endpoint-v2")
        self.assertEqual(M["receipt_evidence_schema"](source.replace("false_invalid_warning_count=0", "")
                                                              .replace("retiring_review_action_count=0", "")),
                         "settled-endpoint-v1")
        self.assertEqual(M["receipt_evidence_schema"]('capture("cancelled-new-success")'),
                         "legacy-business-state-only")
        with self.assertRaisesRegex(ValueError, "incomplete retiring-review"):
            M["receipt_evidence_schema"](source.replace("false_invalid_warning_count=0", ""))
        first = M["RECEIPT_EXTRA"][1]
        v1 = b"review_semantics_present=true\nFirst business-state observation; not a stable visual endpoint.\n"
        v2 = v1.replace(b"First business", b"false_invalid_warning_count=0\nretiring_review_action_count=0\nFirst business")
        self.assertTrue(M["evidence_data_ok"](first, v2, "settled-endpoint-v2"))
        self.assertTrue(M["evidence_data_ok"](first, v1, "settled-endpoint-v1"))
        self.assertFalse(M["evidence_data_ok"](first, v2, "settled-endpoint-v1"))
        for bad in (v1, v2.replace(b"warning_count=0", b"warning_count=1"),
                    v2.replace(b"action_count=0", b"action_count=1"),
                    v2.replace(b"retiring_review_action_count=0\n", b"")):
            self.assertFalse(M["evidence_data_ok"](first, bad, "settled-endpoint-v2"))

    def test_readiness_plan_covers_cold_across8_conditions_without_invented_passes(self):
        cls = "edu.swun.aci.app." + M["READINESS_CLASS"]
        rows = [(cls, name) for name in M["READINESS_CASES"][M["READINESS_CLASS"]]]
        total = 0
        for size in ("small", "normal"):
            for theme in ("dark", "light"):
                for scale in (0, 1):
                    selected, deferred = M["readiness_cases_for_theme"](rows, theme, scale)
                    total += len(selected)
                    self.assertIn(rows[0], selected)
                    self.assertEqual(len(selected) + len(deferred), len(rows))
                    self.assertTrue(all(x["status"] == "not_scheduled" for x in deferred))
                    self.assertIn(rows[-1], selected)
                    self.assertEqual(len(selected), 6 if (theme, scale) == ("dark", 1) else 2)
        self.assertEqual(total, 24)
        with self.assertRaisesRegex(ValueError, "cold-entry regression missing"):
            M["readiness_cases_for_theme"](rows[1:], "dark", 0)

    def test_readiness_mode_checks_zero_scale_and_passes_theme_without_mutating_it(self):
        import tempfile
        state = dict.fromkeys(M["SCALE_KEYS"], "0")
        calls = []
        def call(*args):
            if args[:4] == ("shell", "settings", "get", "global"):
                return state[args[4]]
            if args[:4] == ("shell", "settings", "put", "global"):
                state[args[4]] = args[5]
                return ""
            self.assertEqual(args[:3], ("shell", "am", "instrument"))
            self.assertIn("motion_theme", args)
            self.assertIn("dark", args)
            calls.append(args)
            state["animator_duration_scale"] = "1"
            return OK
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaisesRegex(ValueError,"leaked animator_duration_scale"):
                M["run_cases"](call, [("Example", "leaker")], Path(tmp), guard_scale=True,
                               expected_scale=0, instrument_args=("-e", "motion_theme", "dark"))
        self.assertEqual(len(calls), 1)
        self.assertTrue(all(v == "0" for v in state.values()))

    def test_readiness_metadata_rejects_duplicate_or_unsafe_values(self):
        expected = {"state":"pending", "theme":"dark", "query_count":"0", "write_count":"0"}
        good = b"state=pending\ntheme=dark\nquery_count=0\nwrite_count=0\n"
        self.assertEqual(M["validate_readiness_metadata"](good, expected), expected)
        for bad in (good.replace(b"state=pending", b"state=ready"),
                    good.replace(b"theme=dark", b"theme=light"),
                    good.replace(b"query_count=0", b"query_count=1"),
                    good.replace(b"write_count=0", b"write_count=1"),
                    good.replace(b"state=pending\n", b""),
                    good + b"query_count=0\n",
                    good + b"unsupported=true\n"):
            with self.assertRaises(ValueError):
                M["validate_readiness_metadata"](bad, expected)

    def test_readiness_frame_is_full_actual_viewport_not_cropped(self):
        # Structurally valid synthetic PNGs exercise this parser only; they are
        # not emitted or counted as emulator screenshots.
        import struct
        import zlib
        sig = b"\x89PNG\r\n\x1a\n"
        def chunk(name, payload):
            return struct.pack(">I",len(payload))+name+payload+struct.pack(">I",zlib.crc32(name+payload))
        def fake(width,height):
            header = chunk(b"IHDR",struct.pack(">IIBBBBB",width,height,8,2,0,0,0))
            return sig+header+chunk(b"IDAT",zlib.compress(bytes((width*3+1)*height)))+chunk(b"IEND",b"")
        good = fake(640,1136)
        M["validate_full_display_png"](good,"small")
        with self.assertRaisesRegex(ValueError, "wrong rendered viewport"):
            M["validate_full_display_png"](fake(780,1688),"small")
        with self.assertRaisesRegex(ValueError, "missing full-display PNG"):
            M["validate_full_display_png"](b"not a PNG","small")
        with self.assertRaisesRegex(ValueError, "missing complete screenshot"):
            M["validate_full_display_png"](good[:33]+chunk(b"IEND",b""),"small")
        with self.assertRaisesRegex(ValueError, "truncated|missing"):
            M["validate_full_display_png"](good[:-5],"small")
        with self.assertRaisesRegex(ValueError, "corrupt PNG"):
            M["validate_full_display_png"](good[:-1]+b"\xff","small")

    def test_readiness_artifact_collection_preserves_bad_bytes_and_rejects_missing_proof(self):
        import subprocess
        import tempfile
        specs = [{"stem":"cold-first", "fields":{"state":"pending", "write_count":"0"}},
                 {"stem":"cold-mid", "fields":{"state":"pending", "write_count":"0"}}]
        calls = []
        def call(*args, binary=False):
            if args[:5] == ("shell","run-as",M["PKG"],"rm","-f"):
                calls.append(args)
                return ""
            name = args[-1]
            self.assertTrue(binary)
            if name.endswith("cold-mid.txt"):
                raise subprocess.CalledProcessError(1, args)
            if name.endswith(".txt"):
                return b"state=pending\nwrite_count=1\n"
            return b"bad PNG"
        M["clear_readiness_evidence"](call,specs)
        self.assertEqual(calls[0][5:], tuple("files/seat-entry-qa/"+n for n in M["readiness_file_names"](specs)))
        with tempfile.TemporaryDirectory() as tmp:
            directory=Path(tmp)
            errors=M["collect_readiness_evidence"](call,directory,specs,"small")
            self.assertEqual(len(errors), 4)
            self.assertTrue((directory/"cold-first.png").is_file())
            self.assertTrue((directory/"cold-first.txt").is_file())
            self.assertTrue((directory/"readiness-artifact-check.json").is_file())
        with self.assertRaisesRegex(ValueError, "invalid or duplicate"):
            M["readiness_file_names"]([{"stem":"../foreign"}])

    def test_readiness_expected_files_come_from_exact_declared_source(self):
        base=Path(__file__).resolve().parents[1] / "android/app/src/androidTest/kotlin"
        rows=M["case_rows"](base, M["READINESS_CASES"])
        source=base.joinpath(*("edu.swun.aci.app."+M["READINESS_CLASS"]).split(".")).with_suffix(".kt").read_text()
        self.assertEqual(len(rows), 6)
        self.assertEqual(len(M["readiness_specs_for_rows"](source,rows,"dark")), 15)
        hist=[row for row in rows if row[1]=="historyCancellationRefreshesWorkspaceWhenClosed"]
        history=M["readiness_specs_for_rows"](source,hist,"dark")
        self.assertEqual([item["stem"] for item in history],["entry-history-exit-pending","entry-history-exit-ready"])
        self.assertEqual(history[0]["fields"]["default_recommendation_count"],"0")
        self.assertEqual(history[1]["fields"]["state_anchor"],"优先推荐能连续学习的座位")
        selected, _=M["readiness_cases_for_theme"](rows,"light",0)
        specs=M["readiness_specs_for_rows"](source,selected,"light")
        self.assertEqual([x["stem"] for x in specs],
                         ["entry-cold-first","entry-cold-mid","entry-cold-existing"])
        self.assertTrue(all(x["fields"]["theme"] == "light" for x in specs))
        self.assertEqual([x["fields"]["state_anchor"] for x in specs],
                         ["正在核对预约","正在核对预约","今天的安排"])
        with self.assertRaisesRegex(ValueError,"metadata contract"):
            M["readiness_specs_for_rows"](source.replace("state_anchor_count=", "missing="),rows,"dark")
        measured = specs[0]["fields"]
        values = {k:(v if isinstance(v,str) else str(v["min_int"])) for k,v in measured.items()}
        def encode(fields):
            return "".join(f"{k}={v}\n" for k,v in fields.items()).encode()
        self.assertEqual(M["validate_readiness_metadata"](encode(values), measured),values)
        for bad in (dict(values,state_anchor="预约记录尚未核实"),dict(values,state_anchor_count="0"),
                    dict(values,state_anchor_count="2")):
            with self.assertRaises(ValueError):
                M["validate_readiness_metadata"](encode(bad), measured)
        with self.assertRaisesRegex(ValueError,"stage missing"):
            M["readiness_specs_for_rows"](source.replace('capture("cold-mid"', 'capture("other"'),rows,"dark")
        with self.assertRaisesRegex(ValueError,"metadata contract"):
            M["readiness_specs_for_rows"](source.replace("active_wrong_action_count=", "renamed="),rows,"dark")
        with self.assertRaisesRegex(ValueError,"artifact paths"):
            M["readiness_specs_for_rows"](source.replace('"seat-entry-qa"', '"unrelated"'),rows,"dark")

    def test_readiness_read_counter_minimum_rejects_invalid_or_earlier_values(self):
        for value in ("0","2","-1","04","junk"):
            with self.assertRaisesRegex(ValueError,"expected integer"):
                M["validate_readiness_metadata"](f"book_reads={value}\n".encode(), {"book_reads":{"min_int":4}})
        self.assertEqual(M["validate_readiness_metadata"](b"book_reads=4\n", {"book_reads":{"min_int":4}}),
                         {"book_reads":"4"})

    def test_polish_case_registry_matches_all_new_source_annotations(self):
        base = Path(__file__).resolve().parents[1] / "android/app/src/androidTest/kotlin"
        rows = M["case_rows"](base, M["POLISH_CASES"])
        self.assertEqual(len(rows), 48)
        self.assertTrue({"wrongDirectionReadoutNeverBecomesConfirmedEmptyForSelectedRoute",
                         "wrongCampusOrDateCanNeverBePublishedAsConfirmedEmpty",
                         "resultForAnotherDateCannotOfferCurrentDateBooking",
                         "existingBookingAndUncertainSecondAttemptKeepOldRowButDisableNewActions"}.issubset({name for _,name in rows}))
        for name in ("partialReceiptBesideOfficialAgendaHasOneActionSetAndDisclosesLocalOnlySlot",
                     "selfConsistentWrongWindowCannotOfferBooking", "leavingAndReturningToReadOnlyPreviewRetiresOldSessionResult",
                     "sameCardGrowingFromOneRowToAScrollableListKeepsTheFooterTouchable",
                     "longCustomBodyScrollsToItsLastRowWhileConfirmRemainsTouchable",
                     "largerFontUsesTwoRowsWithoutClippingAnyLabelAt320dp",
                     "lateOldDayReplyCannotOverwriteTheNewDayBoard"):
            self.assertIn(name, {method for _,method in rows})
        prior = set(M["case_rows"](base, M["NEW_CASES"])).union(
            M["case_rows"](base, M["MAP_CASES"]), M["case_rows"](base, M["READINESS_CASES"]))
        self.assertTrue(set(rows).isdisjoint(prior))
        with self.assertRaisesRegex(ValueError, "missing or ambiguous @Test"):
            M["case_rows"](base, {"ui.app.BottomDockHitTest":["inventedPolishCase"]})

    def test_polish_scale_zero_keeps_physical_drag_and_reports_midflight_na(self):
        rows=[("edu.swun.aci.app."+cls,name) for cls,names in M["POLISH_CASES"].items() for name in names]
        chosen, na, deferred=M["polish_cases_for_scale"](rows,0)
        self.assertEqual([m for _,m in chosen], ["horizontalDockDragCommitsExactlyOneTabAndNoTap"])
        self.assertEqual(len(na),1)
        self.assertIn("rapidMidFlightTabTouchesReachTheNewTab",na[0]["method"])
        self.assertEqual(na[0]["status"],"not_applicable")
        self.assertTrue(all(x["status"]=="not_scheduled" for x in deferred))
        self.assertEqual(len(rows),len(chosen)+len(na)+len(deferred))
        self.assertEqual(M["polish_cases_for_scale"](rows,1),(rows,[],[]))
        with self.assertRaisesRegex(ValueError,"physical dock regressions missing"):
            M["polish_cases_for_scale"](chosen,1)

    def test_readiness_changed_visible_anchor_cannot_reuse_identical_full_frame(self):
        specs=[{"method":"cold","stem":"first","fields":{"state_anchor":"loading"}},
               {"method":"cold","stem":"mid","fields":{"state_anchor":"loading"}},
               {"method":"cold","stem":"end","fields":{"state_anchor":"agenda"}}]
        records=[{"name":s["stem"]+".png","valid":True,"sha256":"same"} for s in specs]
        checks, errors=M["readiness_transition_checks"](specs,records)
        self.assertEqual(len(checks),1)  # first/mid intentionally same hold
        self.assertFalse(checks[0]["distinct_png_bytes"])
        self.assertEqual(len(errors),1)
        records[-1]["sha256"]="different"
        checks, errors=M["readiness_transition_checks"](specs,records)
        self.assertTrue(checks[0]["distinct_png_bytes"])
        self.assertEqual(errors,[])

    def test_polish_conditions_pin_apk_pair_and_observe_font_without_setting_it(self):
        import tempfile
        with tempfile.TemporaryDirectory() as tmp:
            app=Path(tmp)/"app.apk"; app.write_bytes(b"app-fixture")
            test=Path(tmp)/"test.apk"; test.write_bytes(b"test-fixture")
            reads=[]
            def call(*args):
                reads.append(args)
                return "1.3"
            initial={"recipe":"three-tabs","scale":1}
            condition=M["polish_fixture_condition"](call,initial,{"apk":app},test,"readiness")
            self.assertEqual(reads,[("shell","settings","get","system","font_scale")])
            self.assertEqual(condition["recipe"],"readiness")
            self.assertEqual(condition["apk_sha256"],M["sha"](app))
            self.assertEqual(condition["test_apk_sha256"],M["sha"](test))
            self.assertEqual(condition["font_scale"],1.3)
            self.assertEqual(initial,{"recipe":"three-tabs","scale":1})
            with self.assertRaisesRegex(ValueError,"invalid emulator font"):
                M["polish_fixture_condition"](lambda *a:"nan",initial,{"apk":app},test,"readiness")
