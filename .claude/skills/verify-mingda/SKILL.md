---
name: verify-mingda
description: "Drive the 民大,Hehe Android app (com.hehe.mingda.debug debug APK) on a dedicated Android emulator through adb, uiautomator and the debug acceptance intents. Use when verifying a change to this repo's real app behavior, onboarding/login, home duty, late check-in, campus read-only pages, settings, or the debug sign-failure acceptance chain."
disable-model-invocation: false
---

# Verify 民大,Hehe

`control-mingda` wraps the debug APK workflow (adb, uiautomator, debug acceptance intents). The primary verification surface is the **debug APK running on an Android emulator**, driven the way a user drives it: taps, typing, back, screenshots and UI hierarchy dumps. The repo also ships a zero-network prototype (`prototype/yikatong/index.html`), JVM tests and instrumentation parity tests; they are secondary and do not replace driving the app.

Completion criteria:
- Boot the emulator directly by running `control-mingda launch` (even when `adb devices` is initially empty).
- When modifying logged-in screens, run `seed-demo` to enter the logged-in Home before taking screenshots or testing interactions.

Run `./.claude/skills/verify-mingda/scripts/control-mingda --help` for the full command list. Pick a unique `RUN_ID` per verification, for example `20261216-onboarding-1`; every command takes `--run-id "$RUN_ID"`.

## Launch and doctor

```bash
export RUN_ID="$(date +%Y%m%d-%H%M%S)-verify"
C="./.claude/skills/verify-mingda/scripts/control-mingda"
$C launch --run-id "$RUN_ID"
$C doctor --run-id "$RUN_ID"
```

`doctor` is read-only and checks the emulator, installed debug package, version match with `android/app/build.gradle.kts`, app UI and evidence directory. Proceed only when every line prints `[OK]` and the exit code is `0`; otherwise run `cleanup` and launch a new run. `launch` builds and installs the debug APK, clears app data (`pm clear`) and waits for a first screen, so onboarding shows again. The helper refuses to double-drive `emulator-5580`; never attach to or mutate an emulator you did not launch through it. `cleanup` stops only the emulator recorded as started by this run, preserves `artifacts/verify-mingda/<run-id>/` and deletes only scratch state; run it after failed attempts too.

## Recipes

The feature map lives in [features/README.md](features/README.md): each feature file carries the user path, the `control-mingda` commands and its gotchas. Follow the matching feature file instead of copying commands from here.

## Evidence

Write every proof artifact under `artifacts/verify-mingda/<run-id>/` (gitignored; never commit). `snapshot --label <name>` writes `<name>.xml` (uiautomator hierarchy) and `<name>.png` (screenshot with the app identity visible); logcat dumps go to the named `--out` path inside the run directory.

Proof standards:

- Exercise the real user path through taps, typing, back and the debug acceptance intents; do not call internal setters or add test-only code to the app.
- Capture the action and the resulting state, not only the final screen. Save a snapshot before and after a transition when the transition is the behavior under test, and keep the command plus its stdout/stderr in your report.
- Verify side effects as well as what is visible: acceptance-log lines, exit codes, persisted app state visible after reopening or navigating back.
- Mocks are only acceptable where a production boundary already isolates the external system. The debug sign-failure intent is the repo's built-in debug-only acceptance boundary; never replace the real school login flow with a fake network mock. To test onboarding/login validation without credentials, use empty or fake input and assert the validation copy.
- A debug-only demo fixture may unlock logged-in UI/layout/motion paths for deterministic visual verification and must be labeled as a demo fixture in the artifact and report. It is never evidence for real school login, CAS/session, network sync, signing or late check-in; those still need real credentials/real-device proof, and a skipped path must be reported with the attempted command and unmet precondition, never marked verified via another route.
- Record the feature ID and entry point used with every artifact; do not report one path as proof of a different entry point.

## Other checks

Use after a UI proof, not instead of it: `python scripts/check_all.py --gradle` and `python -m pytest tests/test_prototype_offline.py -q`. Route, label or debug-intent changes must update the matching feature file and pass `tests/test_verify_skill_contract.py`.

## Motion changes

For visual motion, use [the reproducible motion evidence recipe](features/motion-evidence.md).
A successful APK build, passing source checks, or two still screenshots are not evidence of
a continuous transition. Record before/middle/end on the rendered app, test a reversal and
system-disabled motion, and compare baseline and candidate Android frame data under identical
conditions. Report emulator results as emulator results; do not infer real-device verification.

For library-seat readiness and short-lived wrong-state flashes, run the dedicated
[authoritative seat-entry matrix](features/motion-evidence.md#phone-regression-authoritative-seat-entry-readiness). Use the
[supplemental product-polish fixture matrix](features/motion-evidence.md#supplemental-product-polish-regressions)
for changed navigation and data-readiness paths, and keep the
[actual touch/layout journeys](features/motion-evidence.md#real-input-and-accessibility-layout) distinct from timing.
Prove the state **while the official read is unresolved**, not just after it finishes;
keep the delayed data and all school calls within the verified test fixture.
