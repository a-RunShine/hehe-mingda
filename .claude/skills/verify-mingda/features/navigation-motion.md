# Navigation and motion

The three-tab shell (`首页` / `课表` / `我的`) switches with a Fade Through transition and a low-overshoot pill spring under the selected tab. Opening a secondary page from `我的` slides it in with a horizontal Shared Axis and back mirrors the motion; the home dock entries `空教室` / `成绩` / `校历` and the `校车` entry use the same shared-axis enter, back and predictive-back gesture path (`SecondaryPageHost` / `SecondaryNavigator`), and the `课表` tab flips weeks with a depth motion and left/right drag. Rapid switching, week jumps and dropped frames must stay finite, smooth and crash-free.

## Sub-features

- `tab-fade-through` selects `首页` / `课表` / `我的` with the top-tab Fade Through transition and updates the bottom selected pill.
- `tab-pill-spring` moves the pill toward the selected tab with a low-overshoot spring that converges without NaN or runaway offsets.
- `secondary-shared-axis` opens a `我的` secondary page from the right and returns with the mirrored horizontal motion and parent title.
- `home-campus-shared-axis` opens the home dock entries `空教室` / `成绩` / `校历` (and `校车`) with the same right-to-left enter, mirrored back, opaque horizontal offset and predictive-back drag as `我的` secondary pages; the back label is `首页` and reduced motion switches instantly.
- `secondary-rapid-retarget` keeps the position continuous when a second secondary page is opened while the first is still animating or exiting.
- `schedule-week-motion` changes `第 N 周` with vector chevron arrows（无障碍描述 `上一周` / `下一周`） or a horizontal swipe using the depth flip and card reveal motion.
- `navigation-stress` survives rapid tab taps, repeated secondary open/back and repeated week changes without a fatal logcat entry.

## How to get to it (user POV)

- After a verified login (or the `seed-demo` fixture), tap the bottom tabs `首页` / `课表` / `我的` repeatedly.
- On `我的`, tap a primary row such as `教务账号`, `课表配置` or `外观` to open a secondary page, then use its back arrow or system back.
- On `首页`, tap dock entries `空教室`, `成绩`, `校历` and `校车`; each slides in from the right, returns with the mirrored motion via its `首页` back label or system back, and mid-gesture frames show the parent shell sliding out on the left.
- On `课表`, tap the left / right chevron buttons around `第 N 周`, swipe the week grid left or right, or tap the week title to jump to today's week.

## Driving it with control-mingda

Preconditions:

- `control-mingda doctor --run-id "$RUN_ID"` prints only `[OK]`.
- The app is launched on the debug APK; run `control-mingda seed-demo --run-id "$RUN_ID"` first when a fresh install is stuck on `欢迎使用`, and wait for the shell (`今日课表` or `首页`).
- Clear logcat with `control-mingda logcat-clear --run-id "$RUN_ID"` before the stress pass so `assert-no-crash` scans only this run.

- **Open the logged-in shell.** Run `control-mingda seed-demo --run-id "$RUN_ID"` and `control-mingda snapshot --run-id "$RUN_ID" --label "motion-shell-start"`. The UI shows `首页` / `课表` / `我的`, and `seed-demo.log` records the shell text matched.
- **Check tab destinations.** Run `control-mingda tap --run-id "$RUN_ID" --text "课表" --exact`, then `control-mingda tap --run-id "$RUN_ID" --text "我的" --exact`, then `control-mingda tap --run-id "$RUN_ID" --text "首页" --exact` at least 10 times, alternating the order. After the loop wait for the last target tab's copy (`control-mingda wait --run-id "$RUN_ID" --text "今日课表"` when ending on `首页`) and snapshot `motion-rapid-tabs`. The shell does not crash and the selected tab matches the last tap. These text lookups wait for idle, so they do **not** prove a mid-animation interruption. Use the raw timed tap sequence and controlled-clock interruption case in [the motion evidence matrix](motion-evidence.md).
- **Open and return from secondary pages repeatedly.** Switch to `我的`, run `control-mingda tap --run-id "$RUN_ID" --text "外观"` then return with the page's top-left back label `control-mingda tap --run-id "$RUN_ID" --text "我的" --exact`, and also open `课表配置` and return the same way. Repeat several times, wait for `常用` / `演示同学` on the list, and snapshot `motion-secondary-back`. The page enters from the right, back mirrors it and no ghost page or blank shell remains.
- **Open and return from the home dock entries.** On `首页`, for each of `空教室` / `成绩` / `校历` / `校车`, run `control-mingda tap --run-id "$RUN_ID" --text "<label>"` and snapshot `motion-dock-<label>` right after the tap and again after settling (`wait` for the page title); the page enters from the right rather than hard-cutting, and tapping its `首页` back label (or `校车` back label) returns with the mirrored slide and no ghost page. For the slow-swipe recording, start screenrecord first and use the run's own emulator `adb -s emulator-5580 shell input swipe 5 1200 900 1200 900` on one entry and inspect an actual intermediate video frame (`motion-dock-slow-swipe`); the page follows the finger and the parent shell slides in from the left without a tear or jump. Report predictive-back proof as skipped if the `Pixel_8_API_35` emulator cannot drive the system back gesture, and keep that distinct from the back-label proof.
- **Exercise schedule week motion.** Switch to `课表`, run `control-mingda snapshot --run-id "$RUN_ID" --label "motion-week-before"`, tap the left / right chevron buttons around `第 N 周` several times by their bounds (`上一周` / `下一周` content descriptions in the snapshot XML), then swipe the grid left and right (`adb -s emulator-5580 shell input swipe 900 1300 150 1300 200` and the reverse through the run's own emulator), and tap the `第 N 周` title. Run `control-mingda snapshot --run-id "$RUN_ID" --label "motion-week-after"`. The week label and grid update without blank frames or a crash.
- **Assert no crash.** Run `control-mingda assert-no-crash --run-id "$RUN_ID"`. It prints `NO CRASH` and exits `0`; `assert-no-crash.log` is saved in the run's evidence directory. A non-zero exit or `CRASH DETECTED` means the motion pass failed.

## Gotchas

- The bottom tab labels `课表` / `首页` / `我的` also appear in headers or page copy; always pass `--exact` when tapping tabs or the secondary page back label.
- On the `Pixel_8_API_35` emulator run, `control-mingda back` (adb keyevent back) did not pop a `我的` secondary page; the page's top-left back label `我的` and its in-app button path do. Report predictive-back gesture proof as skipped if it cannot be driven, and keep the back-label proof distinct.
- `seed-demo` is a debug-only synthetic fixture: it proves motion and layout, not real login, network sync, sign-in or late check-in. Record the feature ID `navigation-motion` and fixture label with every artifact.
- On a fresh cleared install the shell is behind onboarding; `seed-demo` is the deterministic way to reach the tabs for motion checks without real school credentials.
- Rapid taps are intentionally fast; wait for the final target text before taking the proof snapshot rather than assuming the animation has settled.
- `assert-no-crash` scans the whole current logcat buffer; clear it before the pass and inspect the saved logcat file if it fails so unrelated system warnings are not mistaken for an app crash.
- Swipe coordinates are emulator pixels; confirm the run owns `emulator-5580` before sending raw `input swipe` commands and never attach to another run's emulator.
