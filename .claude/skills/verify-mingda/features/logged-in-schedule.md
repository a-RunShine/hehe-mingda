# Logged-in schedule (demo fixture)

The debug APK can load a synthetic logged-in Schedule fixture through `seed-demo`: the `首页` tab shows `今日课表` rows, the `课表` tab shows a full week grid with `第 N 周`, week arrows, `空教室` capsule and a course archive drawer, and the `我的` tab shows the demo identity. The fixture is deterministic and offline so UI, layout and motion paths can be verified without real school credentials. It verifies UI, layout and motion only; it is never proof of real login, CAS/session, network sync, sign-in or late check-in.

## Sub-features

- `demo-seed` writes synthetic preferences and a semester timetable in the debug build only; release builds contain a no-op stub with no demo constants.
- `schedule-demo-home` lands on `首页` with `今日课表` rows from the synthetic timetable for every weekday.
- `schedule-week-grid` shows `课表`, `第 N 周`, the `空教室` capsule and course blocks across the week.
- `schedule-week-navigation` changes weeks with the vector chevron arrows（无障碍描述 `上一周` / `下一周`）, a horizontal swipe or tapping the week title.
- `schedule-return-current-week` shows a「回到本周」pill whenever the viewed week is not the current week (hidden on the current week or while previewing another term) and returns to the current week on tap.
- `schedule-week-jump` opens the week picker sheet from the「第 N 周」title（带矢量下拉折角）; it lists weeks `1..maxWeek` with「本周」and「当前查看」badges and tapping a week jumps straight to it.
- `schedule-course-drawer` opens `课程档案` from a course block with week, time, room and teacher fields.
- `demo-boundary` keeps the fixture explicitly labeled as synthetic UI data, not a real account or network session.

## How to get to it (user POV)

- On a fresh debug install after `control-mingda launch`, run `control-mingda seed-demo --run-id "$RUN_ID"`; the app reloads into the logged-in shell with demo student `演示同学` and demo term `2026-2027学年 第1学期（演示）`.
- Bottom tab `首页` shows `今日课表`; bottom tab `课表` shows the week grid; bottom tab `我的` shows the demo identity and settings rows.
- Tap the left / right chevron buttons around `第 N 周`, swipe the grid horizontally, or tap a course block to open `课程档案`.

## Driving it with control-mingda

Preconditions:

- `control-mingda doctor --run-id "$RUN_ID"` prints only `[OK]`.
- The run was started with `control-mingda launch --run-id "$RUN_ID"` and the app is on the fresh `欢迎使用` screen (or already on the demo shell).
- Run `control-mingda seed-demo --run-id "$RUN_ID"`: it dispatches the debug-only `seed_demo` intent on `com.hehe.mingda.debug/edu.swun.aci.app.MainActivity`, waits for shell text `今日课表` or `首页`, and writes `seed-demo.log` plus `seed-demo-ui.xml`. `logcat -s SWUN_ACCEPT` also records `demo_seeded`.

- **Seed and land on home.** Run `control-mingda seed-demo --run-id "$RUN_ID"`, `control-mingda wait --run-id "$RUN_ID" --text "今日课表"`, and `control-mingda snapshot --run-id "$RUN_ID" --label "demo-home"`. The shell shows `首页` / `课表` / `我的`, the duty half cards, the dock and at least one `今日课表` row with a built-in classroom (for example `BX-202` or `H-110`).
- **Open the schedule week grid.** Run `control-mingda tap --run-id "$RUN_ID" --text "课表" --exact`, `control-mingda wait --run-id "$RUN_ID" --text "第 "`, and `control-mingda snapshot --run-id "$RUN_ID" --label "demo-schedule"`. The screen shows `课表`, `第 N 周`, the `空教室` capsule, the week arrows and course blocks such as `演示课 · 高等数学`.
- **Change weeks with arrows.** The arrows are vector icons with content descriptions `上一周` / `下一周` (no text glyph); tap their centers by `adb shell input tap` coordinates from the snapshot bounds, then snapshot `demo-schedule-next-week`. The week number moves and the grid re-renders; tapping the week title opens the week picker instead of jumping directly.
- **Return to the current week.** After leaving the current week, tap「回到本周」and snapshot `demo-schedule-return-current-week`. The week label snaps back to the current week and the pill disappears.
- **Jump by week index.** Tap「第 N 周」to open the「跳转到周次」sheet, snapshot `demo-schedule-week-picker`, then tap「第 5 周」or「第 18 周」and snapshot `demo-schedule-week-jump-5`. The sheet closes and the week label shows the picked week immediately.
- **Swipe weeks.** Swipe the grid left then right through the run's emulator and snapshot `demo-schedule-swiped`. The next/previous week appears with the depth motion and no crash.
- **Short swipe threshold.** A short swipe of about 25% screen width (e.g. 250px on a 1080px wide screen) flips exactly one week; it no longer snaps back.
- **Open a course block.** Tap a visible block text such as `演示课 · 高等数学` and wait for `学分` or `出勤率`. The `课程档案` drawer shows the course name, `1-20 周`, `周一 第 1-2 节 08:30-10:05`, classroom `BX-202`, teacher `演示教师`, credits `4.0` and attendance text; close it with back.
- **Assert no crash.** Run `control-mingda assert-no-crash --run-id "$RUN_ID"` after the schedule pass; it exits `0` with `NO CRASH` and saves the logcat dump under the run's evidence directory.

## Gotchas

- **Fixture boundary:** `seed-demo` is a debug-only synthetic timetable and preference fixture. It verifies UI, layout and motion only; it is never evidence for real school login, CAS/session, network sync, classroom sign-in or late check-in. Those paths still require real credentials and must be reported skipped with the attempted command when unavailable.
- Record the feature ID `logged-in-schedule` and the fixture label (`seed-demo`) in the report and artifact notes; never describe demo rows as real coursework.
- The week picker is the unified bottom-sheet via `PopupController`; it has no raw `Dialog` or page-level `BackHandler`. Closing it with back or tapping a week both work. While previewing another term the「回到本周」pill stays hidden and the picker shows no「本周」badge.
- Swipe gestures must start inside the grid (below the week header row), otherwise they land on the「回到本周」pill or arrows instead of the pager.
- Do not run `seed-demo` on a release build; the release stub returns `false` and writes nothing. `control-mingda` talks only to the debug package `com.hehe.mingda.debug`.
- The demo fixture leaves `dutyEnabled=false` and writes no credential vault, so no real foreground duty service or sign-in network call starts; if a switch was toggled manually during a run, restore it before cleanup.
- `课表` appears on the bottom tab and the schedule header; use `--exact` when tapping the tab. The course archive drawer has no literal `课程档案` text; assert its visible fields (`学分`, `出勤率`, week/time/room/teacher) instead.
- The fresh-install launch always shows `欢迎使用`; `launch` runs `pm clear` every time, so rerun `seed-demo` after every fresh launch.
- `assert-no-crash` reads the current logcat buffer; clear it with `logcat-clear` before the demo pass if earlier debug commands produced noise.
