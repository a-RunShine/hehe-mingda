---
name: verify-mingda
description: "Drive the 民大,Hehe Android app (com.hehe.mingda.debug debug APK) on a dedicated Android emulator through adb, uiautomator and the debug acceptance intents. Use when verifying a change to this repo's real app behavior, onboarding/login, home duty, late check-in, campus read-only pages, settings, or the debug sign-failure acceptance chain."
disable-model-invocation: false
---

# Verify 民大,Hehe

This repo is an Android Jetpack Compose app (`android/app`, applicationId `com.hehe.mingda` (debug APK `com.hehe.mingda.debug`), Kotlin package `edu.swun.aci.*`). The primary verification surface is the **debug APK running on an Android emulator**, driven the way a user drives it: taps, typing, back, screenshots and UI hierarchy dumps. The repo also ships a zero-network prototype (`prototype/yikatong/index.html`), JVM tests and instrumentation parity tests; they are secondary and do not replace driving the app.

`control-mingda` is the helper that wraps all of this. Its invocation is:

```bash
./.claude/skills/verify-mingda/scripts/control-mingda --help
```

Pick a unique `RUN_ID` for each verification, for example `20261216-onboarding-1`. Every command below takes `--run-id "$RUN_ID"`.

## Launch

Prerequisites: JDK 17 or 21 (the helper auto-selects it when the shell default is newer), Android SDK with `platform-tools`, `emulator` and the `Pixel_8_API_35` AVD, Gradle 8.11.1 on `PATH`, Python 3. The helper finds the SDK from `ANDROID_HOME`, `ANDROID_SDK_ROOT`, or `~/Library/Android/sdk`.

```bash
export RUN_ID="$(date +%Y%m%d-%H%M%S)-verify"
./.claude/skills/verify-mingda/scripts/control-mingda launch --run-id "$RUN_ID"
```

`launch` runs `gradle -p android :app:assembleDebug`, starts the AVD `Pixel_8_API_35` on port `5580` (`emulator-5580`), installs `android/app/build/outputs/apk/debug/app-debug.apk`, runs `pm clear com.hehe.mingda.debug` so the app starts from an empty data directory, starts `com.hehe.mingda.debug/edu.swun.aci.app.MainActivity`, and waits until a real first screen appears (`欢迎使用`, `欢迎回来` or `首页`). It prints `READY com.hehe.mingda.debug on emulator-5580` and the evidence directory. The same run re-checks `pm clear` on every launch, so onboarding is shown again.

Isolation: the helper refuses to start if `emulator-5580` is already running (there is one AVD, so two runs cannot safely share it). Never attach to or mutate an emulator you did not launch through this helper. Use a different `--port` only when you accept that the AVD instance is separate; `cleanup` only kills the serial recorded in that run's instance file.

Teardown:

```bash
./.claude/skills/verify-mingda/scripts/control-mingda cleanup --run-id "$RUN_ID"
```

## Doctor

Run this first whenever anything looks off, and after `launch` when you need to prove the instance is worth driving:

```bash
./.claude/skills/verify-mingda/scripts/control-mingda doctor --run-id "$RUN_ID"
```

It is read-only and checks: `emulator-5580` is online, `ro.boot.qemu.avd_name` is `Pixel_8_API_35`, `sys.boot_completed` is `1`, `com.hehe.mingda.debug` is installed, the installed `versionName`/`versionCode` match `android/app/build.gradle.kts` (`0.1.5` / `6` at the time of writing), the current UI hierarchy contains app nodes, and the evidence directory exists. Proceed only when every line prints `[OK]` and the exit code is `0`. If it fails, run `cleanup` and `launch` a new run.

## Drive

All drive commands take `--run-id "$RUN_ID"`. Prefer stable visible text and widget class over raw coordinates.

- `wait --text "<substring>" [--timeout 20]` waits until visible text contains the string and exits `1` on timeout.
- `ui --out <file>` dumps the current uiautomator hierarchy; `find --text <s> [--exact]` or `find --class android.widget.CheckBox` prints a matching node's bounds.
- `tap --text "<s>" [--exact] [--index N]`, `tap --class android.widget.CheckBox`, or `tap --xy "X Y"` sends one tap at the node center or explicit coordinates.
- `type --label "账号" --value "20230001"` (or `--class android.widget.EditText --index N`) focuses a field and types ASCII text. Compose placeholders (`账号`, `密码`) are stable labels before typing.
- `back` presses the Android back key.
- `debug-intent --action inject --reason OUT_OF_SCOPE` (actions: `inject`, `resolve`, `expire`, `clear`, `open_popup`; reasons: `OUT_OF_SCOPE`, `UNKNOWN_SERVER_REASON`) sends the debug-only `am start` extra pair `edu.swun.aci.app.extra.DEBUG_ACTION` / `edu.swun.aci.app.extra.DEBUG_REASON` documented in `DebugIntentCommand.kt`.
- `logcat-clear` clears logcat; `logcat --out <file>` dumps `SWUN_ACCEPT` lines.

Real recipe for the onboarding/login entry (also the file `features/onboarding-login.md`):

```bash
C="./.claude/skills/verify-mingda/scripts/control-mingda"
$C wait --run-id "$RUN_ID" --text "欢迎使用"
$C tap --run-id "$RUN_ID" --class android.widget.CheckBox
$C tap --run-id "$RUN_ID" --text "登录账号" --exact
$C wait --run-id "$RUN_ID" --text "欢迎回来"
$C tap --run-id "$RUN_ID" --text "登录" --exact
$C wait --run-id "$RUN_ID" --text "请输入账号和密码"
$C type --run-id "$RUN_ID" --label "账号" --value "20230001"
$C back --run-id "$RUN_ID"
$C tap --run-id "$RUN_ID" --text "登录" --exact
$C wait --run-id "$RUN_ID" --text "请输入密码"
$C snapshot --run-id "$RUN_ID" --label "onboarding-login-ready"
```

Real recipe for the debug acceptance chain (also `features/sign-failure-alerts.md`):

```bash
$C logcat-clear --run-id "$RUN_ID"
$C debug-intent --run-id "$RUN_ID" --action inject --reason OUT_OF_SCOPE
$C logcat --run-id "$RUN_ID" --out "artifacts/verify-mingda/$RUN_ID/acceptance-inject.log"
$C debug-intent --run-id "$RUN_ID" --action clear
$C logcat --run-id "$RUN_ID" --out "artifacts/verify-mingda/$RUN_ID/acceptance-clear.log"
```

The acceptance log must show `injected activityId=debug-inject-out_of_scope reason=OUT_OF_SCOPE` and then `cleared count=1`. That debug intent is a documented debug-only boundary: it is refused in release builds by a source-guarded `BuildConfig.DEBUG` check.

## Evidence

Write every proof artifact under:

```text
artifacts/verify-mingda/<run-id>/
```

`artifacts/` is gitignored: these files are local proof, never committed. `launch` automatically writes `launch.log` and `launch-ui.xml`. `snapshot --label <name>` writes `<name>.xml` (uiautomator hierarchy) and `<name>.png` (screenshot with the app identity visible) into the run directory. Logcat dumps go to the `--out` path you name, normally inside the same run directory.

Proof standards:

- Exercise the real user path through taps, typing, back and the debug acceptance intents; do not call internal setters or add test-only code to the app.
- Capture the action and the resulting state, not only the final screen. Save a snapshot before and after a transition when the transition is the behavior under test, and keep the command plus its stdout/stderr in your report.
- Verify side effects as well as what is visible: acceptance-log lines, exit codes, persisted app state visible after reopening or navigating back.
- Mocks are only acceptable where a production boundary already isolates the external system. The debug sign-failure intent is the repo's built-in debug-only acceptance boundary; never replace the real school login flow with a fake network mock. To test onboarding/login validation without credentials, use empty or fake input and assert the validation copy.
- Record the feature ID and entry point used with every artifact; do not report one path as proof of a different entry point.
- A skipped path (for example a logged-in home feature when no test account is available) must be reported with the attempted command and the unmet precondition, never marked verified via another route.

## Cleanup

```bash
./.claude/skills/verify-mingda/scripts/control-mingda cleanup --run-id "$RUN_ID"
```

Cleanup sends `adb -s emulator-5580 emu kill` only for the emulator recorded as started by this run (never `pkill emulator` or process-name matching), waits for it to disappear, deletes the scratch directory `<tmp>/verify-mingda/<run-id>/` (instance record, `emulator.log`), and prints the remaining files in `artifacts/verify-mingda/<run-id>/`. It never deletes the evidence directory. After cleanup, confirm the proof files still exist:

```bash
ls -la "artifacts/verify-mingda/$RUN_ID"
```

Run cleanup after every failed attempt too, so broken runs do not strand an emulator or leave a half-installed session.

## Helpers

The only helper is the executable script:

```text
.claude/skills/verify-mingda/scripts/control-mingda
```

Invoke it from the repo root as `./.claude/skills/verify-mingda/scripts/control-mingda <command> ...`; run `--help` for the full command list. It uses the real repo constants (`com.hehe.mingda.debug`, `edu.swun.aci.app.MainActivity`, `android/app/build.gradle.kts`, `Pixel_8_API_35`, port `5580`, `SWUN_ACCEPT`) and writes proof only under `artifacts/verify-mingda/<run-id>/`.

Other repo checks for regressions outside the app UI (use after a UI proof, not instead of it):

```bash
python scripts/check_all.py --gradle
python -m pytest tests/test_prototype_offline.py -q
```

The repo's feature map lives in [features/README.md](features/README.md). Keep it honest with `/maintain-verification-skill` when routes, labels or debug intents change.
