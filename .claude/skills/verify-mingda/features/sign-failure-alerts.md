# Sign-failure alerts and debug acceptance chain

When an automatic sign attempt fails, the app records an open failure fact, surfaces it on the home card / course rows / sign-failure popup and posts a merged notification, then resolves it when the retry succeeds or the activity expires. In the debug APK a user (or verification script) can inject a failure, simulate resolve/expire, clear injected facts and open the failure popup through `测试模拟` or documented adb debug intents, with structured `SWUN_ACCEPT` log events proving each step.

## Sub-features

- `debug-inject` writes a debug-prefixed open failure fact for `OUT_OF_SCOPE` or `UNKNOWN_SERVER_REASON` and logs `injected`.
- `debug-resolve` marks injected failures resolved and logs `resolved count=N`.
- `debug-expire` marks still-open injected failures expired and logs `expired count=N`.
- `debug-clear` removes only `debug-inject-` prefixed facts and logs `cleared count=N`.
- `debug-open-popup` opens the sign-failure popup with source `debug` and logs `popup_opened trigger=debug`.
- `ui-inject` exposes the same debug actions on `我的 → 测试模拟 → 签到失败注入（仅 debug）`.
- `visible-alert` shows the home red card / popup / merged notification for open failures after login.

## How to get to it (user POV)

- In the debug APK from adb: `adb shell am start -n com.hehe.mingda.debug/edu.swun.aci.app.MainActivity --es edu.swun.aci.app.extra.DEBUG_ACTION inject --es edu.swun.aci.app.extra.DEBUG_REASON OUT_OF_SCOPE` (wrapped by `control-mingda debug-intent`).
- In the app after login: bottom tab `我的` → `测试模拟` → section `签到失败注入（仅 debug）` with rows `注入失败 · 位置不在范围`, `注入失败 · 教务没说原因`, `模拟补签成功`, `模拟活动过期`, `清除注入的失败`.
- From a sign-failure system notification or the home `去处理 ›` entry after login: opens the same failure popup (source `notification` / `auto`).

## Driving it with control-mingda

Preconditions:

- `control-mingda doctor --run-id "$RUN_ID"` prints only `[OK]`.
- The installed build is the debug APK (version matches `android/app/build.gradle.kts`).
- The app is launched; the debug intent works even while the fresh-install onboarding screen is showing.

- **Clear the log buffer.** Run `control-mingda logcat-clear --run-id "$RUN_ID"`. The command prints `cleared logcat buffer`.
- **Inject an out-of-scope failure.** Run `control-mingda debug-intent --run-id "$RUN_ID" --action inject --reason OUT_OF_SCOPE`. Then run `control-mingda logcat --run-id "$RUN_ID" --out "artifacts/verify-mingda/$RUN_ID/acceptance-inject.log"`. Output contains `I SWUN_ACCEPT: injected activityId=debug-inject-out_of_scope reason=OUT_OF_SCOPE`.
- **Inject the other reason.** Run `control-mingda debug-intent --run-id "$RUN_ID" --action inject --reason UNKNOWN_SERVER_REASON` and read logcat again. Output contains `injected activityId=debug-inject-unknown_server_reason reason=UNKNOWN_SERVER_REASON`.
- **Clear injected facts.** Run `control-mingda debug-intent --run-id "$RUN_ID" --action clear` and `control-mingda logcat --run-id "$RUN_ID" --out "artifacts/verify-mingda/$RUN_ID/acceptance-clear.log"`. Output contains `cleared count=2` (or the number of injected facts still present). Real failures are not deleted.
- **Simulate resolve.** Inject once with `OUT_OF_SCOPE`, then run `control-mingda debug-intent --run-id "$RUN_ID" --action resolve` and read logcat. Output contains `resolved count=1`. Re-inject before the expire check.
- **Simulate expire.** Inject once with `OUT_OF_SCOPE`, then run `control-mingda debug-intent --run-id "$RUN_ID" --action expire` and read logcat. Output contains `expired count=1`. Clear injected facts afterwards.
- **Open the failure popup.** After a logged-in home session with an open injected failure, run `control-mingda debug-intent --run-id "$RUN_ID" --action open_popup`, then `control-mingda snapshot --run-id "$RUN_ID" --label "sign-failure-popup"`. Logcat contains `popup_opened trigger=debug`; the UI XML shows the failure card with `打开教务` / `去处理` actions and a screenshot with the app visible.
- **Reject an unknown action.** Run `control-mingda debug-intent --run-id "$RUN_ID" --action inject --reason bogus` (or raw am start with `DEBUG_ACTION bogus`). Logcat contains `command_rejected action=...`; the app must not claim `injected`.

## Gotchas

- On a fresh-install emulator the app stays on `欢迎使用`; only the acceptance log side effects (`injected`, `resolved`, `expired`, `cleared`) are provable there. The home red card, popup and notification require a logged-in shell, so report them skipped with the missing login precondition instead of claiming proof.
- `consumeDebugExtras` only removes extras from the in-memory Intent. After `am force-stop`, Android can re-deliver the original extras when restoring the task; relaunch cleanly or reinstall between independent commands.
- The injected facts live for 30 minutes and use the reserved prefix `debug-inject-`; `clear` only removes that prefix. Always clear at the end of a run and keep logcat proof files before cleanup.
- `debug-intent` action names are lowercase `inject`, `resolve`, `expire`, `clear`, `open_popup`; reasons are `OUT_OF_SCOPE` / `UNKNOWN_SERVER_REASON` (case-insensitive in app parsing, but use the canonical spelling in logs and proof).
- Logcat tag is exactly `SWUN_ACCEPT`, and only debug builds emit it. A release APK must stay silent and reject debug intents.
- The notification event `notification_posted` only appears when notification permission and the channel are deliverable; absence on a fresh emulator without notification permission is expected, not a failure.
