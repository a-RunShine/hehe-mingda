# Motion evidence matrix

A copy of an endpoint or a video that happens to run at 60 fps is not evidence of fluid motion.
Compare the same user actions on baseline and candidate. Preserve raw evidence even on failure.

## Sub-features

- `motion-live-clip`: real-time tab retarget, secondary enter and in-app back, with observable final Home.
- `motion-frame-evidence`: pre/mid/end rendered frames plus measured sibling positions; rapid reversal, still-clickable current action and immediate retirement of old actions.
- `motion-accessibility-scale`: set actual Android animation scales to zero; a measured layout snaps on the first layout frame. Confirm the production navigation path also does not animate by watching its separate clip.
- `motion-baseline-comparison`: identical warmed three-tab path, repeated frame-duration p50/p95 and Android-reported jank on two viewport sizes. Performance numbers apply only to this sequence, not maps or the entire app.
- `motion-booking-isolation`: on synthetic school/storage/clock ports, move from cancelled 080 to map → review 077 → confirm → new receipt; preserve the rejection/unknown-fixture distinctions. Never use real booking or attendance to demonstrate an animation.

## How to get to it (user POV)

Start on the demo Home. Tap Schedule, retarget to Me, enter 教务账号 and use the **page's own back** to reach Me, then Home. For map and booking continuity, use the actual seat UI *inside* the existing `LibraryReflowBehaviorTest` and `SeatMultiSegmentFlowTest` harnesses. Real-school writes are not exercised. An Android edge-back gesture and a top-bar tap are different paths; record them separately if claiming both.

## Driving it with control-mingda

Preconditions: dedicated disposable AVD, JDK/Android SDK, Gradle and Python 3; clean checkout of each ref, matching **debug APK and androidTest APK**, no credentials. Never select a physical phone for these commands. Use the same checkout-local script on both sides (copy this skill into the comparison worktree when the baseline predates it); build that checkout's code, not a mixed source tree. Run the emulator matrix serially on the same host/AVD. Do not run a parallel build/recorder during performance sampling.

From each checkout root, **once per ref**, substitute a unique run label and run the following with Bash, stopping on the first failure. For a true device check use a separate explicitly authorized synthetic-fixture procedure; never relabel these artifacts.

```bash
set -euo pipefail
RUN_ID="baseline-$(date +%Y%m%d-%H%M%S)"  # use candidate-... for candidate
C=.claude/skills/verify-mingda/scripts/control-mingda
M=.claude/skills/verify-mingda/scripts/motion-proof.py
gradle -p android :app:assembleDebug :app:assembleDebugAndroidTest --console=plain
"$C" launch --run-id "$RUN_ID" --port 5580 --skip-build
# The commands below apply ONLY to emulator-5580 just launched by this run and removed on exit.
A=(adb -s emulator-5580)
art="artifacts/verify-mingda/$RUN_ID"
keys=(window_animation_scale transition_animation_scale animator_duration_scale)
orig_size=$("${A[@]}" shell wm size | tr -d '\r' | sed -n 's/^Override size: //p')
orig_density=$("${A[@]}" shell wm density | tr -d '\r' | sed -n 's/^Override density: //p')
old=()
for key in "${keys[@]}"; do old+=("$("${A[@]}" shell settings get global "$key" | tr -d '\r')"); done
restore() {
  set +e
  for i in 0 1 2; do
    if [[ "${old[$i]}" == null ]]; then "${A[@]}" shell settings delete global "${keys[$i]}"
    else "${A[@]}" shell settings put global "${keys[$i]}" "${old[$i]}"; fi
  done
  "${A[@]}" shell wm size "${orig_size:-reset}"
  "${A[@]}" shell wm density "${orig_density:-reset}"
  "$C" cleanup --run-id "$RUN_ID"
}
trap restore EXIT
"$C" doctor --run-id "$RUN_ID"
"${A[@]}" install -r -t android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
"$C" logcat-clear --run-id "$RUN_ID"
for size in small normal; do
  # Full display, not usable content area; exclude Android status/navigation insets when reviewing.
  px=640x1136; [[ "$size" == small ]] || px=780x1688
  "${A[@]}" shell wm size "$px"; "${A[@]}" shell wm density 320
  for scale in 1 0; do
    for key in "${keys[@]}"; do "${A[@]}" shell settings put global "$key" "$scale"; done
    "${A[@]}" shell am force-stop com.hehe.mingda.debug
    "$C" seed-demo --run-id "$RUN_ID"
    "$C" doctor --run-id "$RUN_ID"
    params=(--run-id "$RUN_ID" --size "$size" --scale "$scale")
    if [[ "$scale" == 1 ]]; then python3 "$M" capture "${params[@]}" --repetitions 5; fi
    python3 "$M" clip "${params[@]}"
    python3 "$M" fixtures "${params[@]}"
    if [[ "$scale" == 1 ]]; then
      # Distinguish a known edge-gesture failure from success through an in-app back button.
      python3 "$M" map-back "${params[@]}" || echo "NOT PASSED: $RUN_ID $size map-back; inspect method logs" >&2
      if [[ "$RUN_ID" == candidate-* ]]; then python3 "$M" candidate-cases "${params[@]}"; fi
    fi
  done
done
"$C" assert-no-crash --run-id "$RUN_ID"
```

Use exactly the same commands in the candidate worktree. The default launch leaves the AVD's configured GPU mode unchanged. If the default is unsuitable for timing (e.g. software rendering saturates jank), run **both** builds again as new owned runs on the same host and AVD with `--gpu host` appended to the existing `control-mingda launch … --skip-build` command. This uses the [Android emulator graphics command-line option](https://developer.android.com/studio/run/emulator-acceleration), does not edit persistent emulator settings, and can fail on unsupported configurations. Check visual integrity and the recorded actual GLES renderer; a host request is not proof of hardware rendering. Do not compare unlike renderers or requested modes.

Compare the two resulting archives, once per size:

```bash
for size in small normal; do
  python3 "$M" compare "$BASE_ART/motion-capture-$size-s1/metrics.json" \
                       "$CAND_ART/motion-capture-$size-s1/metrics.json"
done
```

For a confirmation-to-receipt transition, use the current candidate `SeatMultiSegmentFlowTest` captures. Two direct touches on the real confirmation button with the test animation clock paused exercise repeat protection; the fake school counts every attempted reserve call before rejecting overlaps. The first observed business receipt is saved as `multi-*-first-observed.png` plus a text record indicating whether review semantics were still composed. Do not treat it as a settled screen. For the endpoint the test waits (bounded) for the review title, confirm action and sheet grip to leave the semantics tree, then waits for actual display frame opportunities and two identical full-display samples with the receipt still present. Only then does it write the original `multi-*.png` and `multi-*-stable.txt`; review or submit controls left behind, duplicate writes or a non-settling display fail the test. The `fixtures` collector reads the exact booking-fixture source to select its evidence schema, writes `receipt-evidence-plan.json`, removes only the named generated receipts from the owned demo test sandbox before running, and then requires the new first-observed PNG/text and stable text under the current run alongside the existing review/endpoint PNGs. It validates the stable text says review absent and confirmation count zero. An absent new file fails the C6 collection; older source explicitly remains legacy-business-state-only, not inferred from missing device files. Previous C5 receipt screenshots may show the legitimately exiting sheet; they establish business state, **not** a settled visual endpoint.

### Phone regression: authoritative seat-entry readiness

The user reported dark-mode entry from Home showing a default recommendation briefly before existing reservations appeared. Exercise the actual `SeatFinderContent` through `SeatFinderReadinessTest` with controlled, synthetic reservation reads, a real AppThemeHost, and input through public UI; no real account or network. The cold read begins unresolved and stays unresolved across deterministic test frames; neither a default finder nor an active old query/confirm target may appear. Release the official-book barrier only after recording pending observations; an existing agenda must then appear without an empty-finder detour. A known empty complete read, an unavailable/incomplete read, and a superseded date are different outcomes. A previously visible agenda can remain explicitly last-known while refreshing, but it cannot authorize new work; stale callbacks must not publish obsolete results. Opening read-only history can reveal an official cancellation while the workspace still has an active cached row. On closing changed history, there must be one reconciliatory read with old controls retired; closing identical history must not issue another request.

Reuse the same owned debug test installation and the `wm size`/density and OS-scale setup from the above matrix. For each viewport and both animation scales, execute dark and light through the actual fixture's theme host (do **not** change a real account's system theme):

```bash
# Inside the existing owned-emulator size/scale loop, after seed-demo and doctor:
for theme in dark light; do
  python3 "$M" seat-readiness --run-id "$RUN_ID" --size "$size" --scale "$scale" --theme "$theme"
done
```

The dark/scale-1 cells exercise all six readiness scenarios on both 320dp and 390dp. The other six cells exercise the cold entry and date-switch regression. The latter freezes the Compose clock and checks visible current-date anchors at each of the first ten frames of six successive switches, plus zero reservation writes. The plan pins exact app/test APK hashes, observed font scale, theme and viewport; compare variant coverage at the same source/build and font conditions. It enumerates the other methods as not scheduled in these cells, not passed, so the coverage is 24 method-condition trials rather than six methods multiplied by every display combination. Use the first/pending and final render plus the fixture's measured state and action/query/write counts as evidence. During deliberate pending holds two frames can be visually identical; these are not proof of continuous animation geometry. Correctness requires the screen never exposes a false-ready/retry success even at intermediate test frames. If the visible state anchor changes, identical full PNG bytes are a stale-capture failure; different bytes alone do not prove smoothness, so inspect the images. Candidate-only tests complement the matched tab performance comparison; do not claim phone timing from emulator or controlled-clock evidence.

### Supplemental product-polish regressions

Use `motion-proof.py polish-cases --run-id "$RUN_ID" --size "$size" --scale "$scale"` inside the same owned size/scale setup. This and seat-readiness require the exact new fixture sources and matching installed candidate test APK; baseline red reproductions are separate test-only patches, not counted as a completed candidate matrix. At scale 1 the 48 native methods cover restored route ownership, calendar term/week navigation and fresh exam term results, physical rapid dock and horizontal drag, truthful campus-card facts and duplicate bill identity, map readiness and target replacement, onboarding and secondary-back access semantics, shadow pixel equivalence across resize/theme, bus and empty-room retry truth, and academic page readout/loading/geometry regressions (including a negative control that deliberately clips/ellipsizes a clock). Each test is a real production composable or UI hosted inside its synthetic fixture. Architecture regressions reject wrong-day/window seat results, unresolved new booking actions, wrong-date room results and wrong-direction bus results; preview re-entry retires its old callback, partial receipts remain scoped and optionally disclosed, narrow tabs and long popup bodies retain physical targets, and the open empty-room page rolls over at midnight without adopting late obsolete replies. No real payment, attendance, or external school action occurs. At scale 0 only the physical horizontal dock drag is scheduled; its gesture must still resolve exactly one tab. In-flight retarget is explicitly not applicable when the pill snaps and other methods are not scheduled there (they are required at scale 1 on both sizes). This is 98 method-condition trials: 48 at scale 1 for each viewport and one at scale 0 for each viewport. The original `candidate-cases` motion matrix and `map-back` remain separate. Report these as fixture evidence, not proof of the real account or the separate userflow below.

### Real input and accessibility layout

Use the separate owned-emulator script `.claude/skills/verify-mingda/scripts/polish-userflow.py` for the actual Home → Schedule → Me → Home touch journey across small/normal viewports, light/dark appearance and font scales 1.0/1.3. It resolves each tap from measured visible bounds and preserves actual screenshots and route assertions; inspect time-label wrapping, dock contrast and return behavior. This is distinct from the deterministic fake-port native cases and from the matched frame-metric loop: count each as its own evidence type, never multiply their counts or call the screenshots a frame-rate benchmark. Restore any temporary emulator settings at exit. For configuration persistence run `python3 .claude/skills/verify-mingda/scripts/polish-config-proof.py --run-id "$RUN_ID"` on the owned, already seeded demo Home using normal 780×1688px/320dpi, system light mode and font scale 1.0. The actual touch journey selects a nondefault Schedule week, changes dark/viewport/font (1.5), verifies that week survives, and restores normal/light/font1. Keep the outer owned-emulator settings-restoration trap; neither script opens a real account.

The capture pass resolves measured tab hitboxes, checks each target once, warms the route, resets Android gfxinfo before each three-tab pass, then retains raw `gfx-*.txt`, counts and per-pass stats. View the real-speed clip separately; its clock is not used for frame metrics. With a clip open, scrub to the first change, an **actual** midpoint and the stable endpoint; note clip timestamps and what changes. Use the real rendered map pre/mid/end PNGs and CSV bounds for deterministic intermediate geometry. For the live clip, also check the page actually enters and returns, not just the final Home. Confirm no previous content briefly reappears. For system motion off, inspect for a single stable change, not merely a shorter animation.

## Gotchas

- Decision rule (local regression margin, not an Apple or Android standard): compare medians of five repetitions; flag p95 worsening by >2 ms **or** jank increasing by >2 percentage points. Report both absolute before/after, counts and individual runs. If either median jank is 100%, the timing comparison is inconclusive (not a pass); if results are noisy or near threshold repeat both builds; a pass is “no regression detected on this path,” not “universally smoother.” Missing counters/GPU provenance, unmatched conditions (including actual GLES renderer), same APK or a skipped instrumentation case cannot pass. No emulator/device available → **not run**.
- Time-controlled Compose frames prove positions and current hit targets, not real speed. Encoded frames can drop/repeat. Screenshots from UIAutomator after wait-for-idle cannot prove an intermediate animation state. The measured tap loop is not instrumented with video recording.
- The seat fixture is **not** provided by `seed-demo`: that command seeds the signed-in shell and timetable only. Booking uses the test APK's isolated in-memory read/write ports. The exact executed method and ADB instrumentation stdout are retained. No live login, availability scan, booking, cancel, sign-in or real-account mutation.
- The screen recording covers top-bar back, not OS predictive gestures. The separate `map-back` command runs distinct back-key and physical edge-swipe fixture tests. Its failure is reported rather than aborting the rest of the comparison; it **blocks claiming complete navigation verification**. Candidate-only cases exercise the new navigation, cold-start handoff, feedback-card, bottom-sheet interruption/reopen, morph, campus-bus, stale empty-room request, schedule, chart and map interactions (including viewport resize during flight), week-host callbacks, widget preview replacement and stale pin callbacks, campus map latest-camera/real pointer ownership, campus-card front/back hit-target retirement and secure-window checks, and interruption of the mascot completion blink. Campus map uses synthetic proportions; widget fixtures do not pin a real widget; campus card fixtures do not query or capture a real payment code. The 320dp matrix has 29 applicable candidate cases; floating-card morph is explicitly not applicable below 360dp because the production FloatingCardLayoutPolicy uses a bottom sheet. The 390dp matrix requires all 30, including that morph. Both plan.json and results.json distinguish not-applicable cases from passed tests; unexpected assumption skips still fail. The suite resolves exact @Test source names and checks all three Android animation scales before and after each case, restoring any leak while marking that case failed. Run on a candidate checkout only, at scale 1, not against the baseline (where the new methods do not exist). These are additional checks, not fabricated baseline measurements. If testing system/edge back, record that path separately and check that a map returns to its originating page, not just Home. Keep untested, blocked and failed cases distinct in the report; emulator results do not establish smoothness on the user's actual phone.
