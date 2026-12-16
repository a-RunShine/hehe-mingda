# Home duty board and late check-in

After a verified login the `首页` tab shows a greeting, two independent duty half cards (`课堂签到` and `晚打卡`), a five-icon quick dock (`校车`, `空教室`, `成绩`, `校历`, `一卡通`), the `今日课表` list and the bottom tabs `首页` / `课表` / `我的`. `晚打卡` has its own switch and opens a detail sheet; `课堂签到` has its own switch and status; warnings live inside the half cards or the top-right warning slot with a `去处理 ›` entry and `待处理提醒` sheet. The `课表` tab shows the term week grid and an `空教室` capsule.

## Sub-features

- `home-greeting` shows the time-of-day greeting and today's date line.
- `duty-classroom` shows the classroom duty half card with independent switch (`开` / `关`), status and action.
- `duty-late-checkin` shows the `晚打卡` half card with independent switch, five states, `去验证` and the detail sheet.
- `home-dock` shows the five quick entries `校车` / `空教室` / `成绩` / `校历` / `一卡通` (`待接入` stub shows a light toast only).
- `home-today` lists `今日课表` rows; tapping a row opens `这一节的签到进度`.
- `home-warnings` shows the fixed `去处理 ›` warning slot and `待处理提醒 · 共 N 项` sheet.
- `schedule-week` shows `课表`, `第 N 周`, week arrows `‹` / `›` and the `空教室` capsule; tapping a course opens `课程档案`.
- `sign-failure-entry` shows `没签上` on course rows and the shared failure popup.

## How to get to it (user POV)

- Launch the app, pass onboarding, and sign in with a verified school account: lands on the `首页` tab.
- Choose bottom tab `课表` for the week grid.
- Tap the `晚打卡` half card or its `去验证` to open the `晚打卡` detail sheet; tap the classroom half card for its details.
- Tap a `今日课表` row for `这一节的签到进度`; tap `去处理 ›` for `待处理提醒`.
- Tap the `校车` / `空教室` / `成绩` / `校历` / `一卡通` icons in the dock.
- Deep links from notifications reopen the matching screen: late check-in opens the `晚打卡` sheet, `今日值守状态已刷新` opens `首页`, sign-failure notifications open the failure popup.

## Driving it with control-mingda

Preconditions:

- `control-mingda doctor --run-id "$RUN_ID"` prints only `[OK]`.
- A verified school login has completed on this run; the app is on the `首页` shell. On a fresh cleared install this precondition is unmet and the logged-in steps must be reported as skipped with the missing test account.
- The debug acceptance steps from `features/sign-failure-alerts.md` may be used to create/inspect an injected failure but never replace the real login.

- **Land on home.** Wait for the shell. Run `control-mingda wait --run-id "$RUN_ID" --text "今日课表"` and `control-mingda snapshot --run-id "$RUN_ID" --label "home"`. The UI shows `首页` / `课表` / `我的` tabs, the two half cards and the dock labels `校车`, `空教室`, `成绩`, `校历`, `一卡通`.
- **Open late check-in sheet.** Tap the `晚打卡` half card. Run `control-mingda tap --run-id "$RUN_ID" --text "晚打卡"` and `control-mingda wait --run-id "$RUN_ID" --text "只在晚打卡时段内、用你选定的校园围栏内坐标提交一次"`. The sheet shows the current five-state status and either `立即打卡` or the matching closed/verify copy.
- **Toggle late check-in.** Use the switch inside the sheet. The first enable shows the dialog `打开晚打卡自动值守？`; confirm or cancel, then snapshot with `control-mingda snapshot --run-id "$RUN_ID" --label "late-checkin-sheet"`.
- **Switch to schedule.** Choose bottom tab `课表`. Run `control-mingda tap --run-id "$RUN_ID" --text "课表" --exact` and `control-mingda wait --run-id "$RUN_ID" --text "第 "`. The screen shows `课表`, the current week and the `空教室` capsule; `control-mingda snapshot --run-id "$RUN_ID" --label "schedule"`.
- **Open a warning slot.** On home with warnings present, tap `去处理 ›` (`control-mingda tap --run-id "$RUN_ID" --text "去处理 ›" --exact`) and wait for `待处理提醒`. Without pending warnings the slot is absent; report it skipped with the reason.
- **Open a today course row.** On home tap the visible course row text and wait for `这一节的签到进度` in the sheet. With no courses today, report the empty `今日课表` state instead of faking a course.
- **Check debug failure entry.** With a login shell and an injected failure, run `control-mingda debug-intent --run-id "$RUN_ID" --action open_popup`, wait for the failure popup, and snapshot `sign-failure-home`.

## Gotchas

- Everything on this feature sits behind the verified login gate; a fresh cleared emulator cannot reach the home shell without real school credentials. Do not report home verification as passed from the onboarding or login screen.
- The `晚打卡` text appears on both the home half card and the sheet title; use the first visible match on home, and check the sheet subtitle to confirm the sheet opened.
- `课表` appears on the bottom tab, the schedule header and nearby copy; use `--exact` when tapping the bottom tab, and scroll if needed.
- `一卡通` is a dark stub in the dock (`待接入`) and only shows a light toast; the full 一卡通 interaction lives in the browser prototype `prototype/yikatong/index.html`, not in the Android app.
- The warning slot is fixed 150×52 dp and only appears when there are real pending warnings; absence on a clean login is not a bug.
- Sign-failure popup source matters: proof for the debug command requires `popup_opened trigger=debug` in logcat; auto or notification openings use other trigger values.
- Real duty toggles start foreground services and schedule alarms. For UI verification toggle and restore the switch, and do not leave automatic duty running after cleanup.
