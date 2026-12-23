# Home duty board and late check-in

After a verified login the `首页` tab shows a greeting, two independent duty half cards (`课堂签到` and `晚打卡`), a 2×3 six-icon quick dock (`校车`, `空教室`, `成绩`, `校历`, `一卡通`, `期末考试`), the `今日课表` list and bottom tabs `首页` / `课表` / `我的`. `晚打卡` has its own switch and detail sheet; `课堂签到` has its own switch and status; warnings live inside the half cards or the top-right warning slot with `去处理 ›` and the `待处理提醒` sheet. `课表` shows the term week grid and an `空教室` capsule.

## Sub-features

- `home-greeting` shows the time-of-day greeting and today's date line.
- `duty-classroom` shows the classroom duty half card with independent switch (`开` / `关`), status and action.
- `duty-late-checkin` shows the `晚打卡` half card with independent switch, five states, `去验证` and the detail sheet.
- `home-dock` shows the 2×3 six quick entries `校车` / `空教室` / `成绩` / `校历` / `一卡通` / `期末考试`; all six open through the shared secondary-page host with the right-to-left slide, mirrored back and predictive-back drag (see `navigation-motion.md` `home-campus-shared-axis`). `一卡通` opens the native read-only e-card page (balance/bills read-only, tap card face to 3D-flip payment code, and `选择卡面`). `期末考试` opens the native read-only exam schedule page (`ExamScheduleScreen`, supporting upcoming exams for the current term and switching to past terms).
- `home-today` lists `今日课表` rows; tapping a row opens `这一节的签到进度`.
- `home-warnings` shows the fixed `去处理 ›` warning slot and `待处理提醒 · 共 N 项` sheet.
- `schedule-week` shows `课表`, `第 N 周`, vector chevron week arrows（无障碍描述 `上一周` / `下一周`）, the `隐藏非本周课程` / `显示非本周课程` top-bar icon and the `空教室` capsule; swiping or tapping the arrows moves to the neighbouring week; tapping a course opens `课程档案`.
- `sign-failure-entry` shows `没签上` on course rows and the shared failure popup.

## How to get to it (user POV)

- Launch, pass onboarding, and sign in with a verified school account: lands on `首页`; choose bottom tab `课表` for the week grid.
- Tap the `晚打卡` half card or `去验证` for its detail sheet; tap the classroom half card for its details.
- Tap a `今日课表` row for `这一节的签到进度`; tap `去处理 ›` for `待处理提醒`; tap dock icons `校车` / `空教室` / `成绩` / `校历` / `一卡通` / `期末考试`.
- Notification deep links reopen the matching screen: late check-in opens the `晚打卡` sheet, `今日值守状态已刷新` opens `首页`, sign-failure notifications open the failure popup.

## Driving it with control-mingda

Preconditions:

- A launched run whose `doctor` prints only `[OK]` (see `SKILL.md`).
- The app is on the `首页` shell after a verified login, or the debug-only demo fixture is active for UI/layout checks only (never real login, network, sync or sign proof); otherwise skip the logged-in steps with the missing test account.
- `sign-failure-alerts.md` debug steps may create an injected failure but never replace real login.

- **Land on home.** Run `control-mingda wait --run-id "$RUN_ID" --text "今日课表"` and `control-mingda snapshot --run-id "$RUN_ID" --label "home"`. UI shows `首页` / `课表` / `我的`, the two half cards and the 2×3 dock labels `校车`, `空教室`, `成绩`, `校历`, `一卡通`, `期末考试`.
- **Dock transitions.** Tap `空教室` / `成绩` / `校历` / `校车` / `期末考试` from `首页`: each enters from the right, returns with the mirrored slide and `首页` back label, and its mid-gesture frame shows the parent shell on the left; follow `navigation-motion.md` for snapshots and the skipped-gesture note.
- **Open late check-in sheet.** Run `control-mingda tap --run-id "$RUN_ID" --text "晚打卡"` and `control-mingda wait --run-id "$RUN_ID" --text "只在晚打卡时段内、用你选定的校园围栏内坐标提交一次"`. The sheet shows the five-state status and `立即打卡` or the matching closed/verify copy.
- **Toggle late check-in.** Use the switch inside the sheet; the first enable shows `打开晚打卡自动值守？`. Confirm or cancel, snapshot `late-checkin-sheet`, and restore the switch afterwards.
- **Switch to schedule.** Run `control-mingda tap --run-id "$RUN_ID" --text "课表" --exact`, `control-mingda wait --run-id "$RUN_ID" --text "第 "`, and snapshot `schedule`; UI shows `课表`, `第 N 周`, the chevron week arrows and the `空教室` capsule.
- **Open a warning slot.** With warnings present, run `control-mingda tap --run-id "$RUN_ID" --text "去处理 ›" --exact` and wait for `待处理提醒`. Without pending warnings the slot is absent; report it skipped.
- **Open a today course row.** Tap the visible course row text and wait for `这一节的签到进度`; with no courses today report the empty `今日课表` state instead of faking one.
- **Check debug failure entry.** With a login shell and an injected failure, run `control-mingda debug-intent --run-id "$RUN_ID" --action open_popup`, wait for the failure popup, and snapshot `sign-failure-home`.

## Gotchas

- Everything here sits behind the verified login gate; a fresh cleared emulator without credentials or the demo fixture cannot reach the home shell.
- `晚打卡` appears on both the home half card and the sheet title; use the first visible match on home and confirm the sheet subtitle.
- `一卡通` (v0.2.0) opens the native read-only e-card secondary page (balance/bills read-only, tap card face to 3D-flip payment code, and `选择卡面`); `seed-demo` can verify layout, top bar, flip, and face picker offline, while live balance and payment code still require a real login.
- The warning slot only appears with real pending warnings; absence on a clean login is not a bug.
- Sign-failure popup proof for the debug command requires `popup_opened trigger=debug` in logcat; auto or notification openings use other trigger values.
- Real duty toggles start foreground services and schedule alarms; toggle and restore the switch, and leave automatic duty off after cleanup.
