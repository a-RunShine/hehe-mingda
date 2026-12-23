# Campus read-only pages

The home quick dock opens read-only campus tools that never submit anything on the user's behalf: `空教室` (also reachable from the `课表` header capsule), `校车`, `成绩`, `校历` and `期末考试` (plus `一卡通` read-only e-card). Each page renders honest empty / missing-data states without cached or synced data, and shows cached data with staleness wording when available.

## Sub-features

- `rooms-entry` opens empty classrooms from the home dock `空教室` or the `课表` header `空教室` capsule.
- `rooms-search` (search-first home) shows a large search box, filter pills (`<campus>校区` / `今天` / slot / `筛选`), `收藏与最近` cards and the `按楼栋直达` tile grid; typing `BC 203`, `博才楼` or `2F` groups results into `教学楼` / `楼层区域` / `教室` (first exact hit tagged `最匹配`), and tapping a result opens the single-floor locate view with the target room highlighted, a back `返回` row and the floor tabs.
- `rooms-filter` opens the `筛选教室` bottom sheet (campus / day / slot / buildings / floors draft); only `应用` commits, changing campus / day / slot triggers one reload (skeleton ≥ 220 ms), while building / floor filtering is local to the loaded board. `筛选后 0 间` (`筛选后没有空教室`) is distinct from `当前节次暂无空闲教室`.
- `rooms-favorites` stars a room or a whole building from the tile grid, search rows or locate view; favorites and up to 5 recent rooms persist in `UiPreferences` (`empty_rooms_favorites`) across page restarts, logout and account switches; a favorited room that is not free in the current slot stays listed and shows a light `本时段不空` state instead of disappearing; favorited buildings sort first.
- `rooms-empty` shows an honest no-data state instead of inventing classrooms when no readout exists.
- `bus-entry` opens the campus bus page from the home dock `校车`.
- `bus-board` shows the bus schedule board and its offline/stale state.
- `scores-entry` opens the score page from the home dock `成绩`, supporting switching between `全部学期` credit summary and `单学期` view.
- `scores-empty` shows the honest no-data state before scores are available.
- `calendar-entry` opens the calendar page from the home dock `校历`.
- `calendar-empty` shows the honest no-data state before a calendar readout exists.
- `exams-entry` opens the native exam schedule page (`ExamScheduleScreen`) from the home dock `期末考试`, supporting upcoming exams for the current term and switching to past terms.
- `exams-empty` shows the honest no-data state before an exam schedule readout exists.
- `return-home` returns to the home shell via the page's `首页` action or the Android back key.

## How to get to it (user POV)

- After login on `首页`, tap dock icons `空教室`, `校车`, `成绩`, `校历` or `期末考试`; alternatively on `课表` tap the top-right `空教室` capsule.
- On the full-screen pages choose `首页` or press system back.

## Driving it with control-mingda

Preconditions:

- A launched run whose `doctor` prints only `[OK]` (see `SKILL.md`).
- The app is on the `首页` shell after a verified login, or the debug-only demo fixture is active for UI/layout checks only (never real login or network proof); otherwise skip the logged-in steps with the missing test account.

- **Empty classrooms from home.** Run `control-mingda tap --run-id "$RUN_ID" --text "空教室"` and `control-mingda snapshot --run-id "$RUN_ID" --label "rooms"`. The full-screen page shows the search-first home (`空闲教室`, search box, `收藏与最近`, `按楼栋直达`) or the honest `还没同步` / no-data copy; never fabricated classrooms.
- **Empty classrooms from schedule.** Tap the `课表` header capsule and snapshot `rooms-from-schedule`; the same page opens.
- **Search and locate.** With a loaded board (or cached demo board), type `2F`, `BC 203` or `博才楼` into the search box (`control-mingda type` needs ASCII; use `adb shell input text` for Chinese or pre-seed the query via the search box) and snapshot `rooms-search`. Tap a result to enter the locate view; snapshot `rooms-locate` shows the back row, building header, floor tabs and the highlighted target room.
- **Favorite and restart.** Tap a star on a tile / result / locate view, snapshot `rooms-fav`, then leave and reopen the page (or force-stop and relaunch with the demo fixture) and snapshot `rooms-fav-persist`; the favorite is still shown under `收藏与最近`. Toggle it again to cancel.
- **Filter sheet.** Tap a filter pill (`航空港校区` / `今天` / the slot pill / `筛选`), snapshot the `筛选教室` sheet, change a draft and tap `应用`; snapshot the dimmed skeleton and the resulting list. Building / floor chips filter locally; a combination with no rooms shows `筛选后没有空教室` with `清除筛选`.
- **Empty and loading.** A slot with no free rooms shows `当前节次暂无空闲教室` with `查看下一节`; while a filter change loads, the home shows `收藏与最近` / `按楼栋直达` tile skeletons (`正在读取…` in the count) for at least 220 ms.
- **Campus bus.** Return to `首页` (`control-mingda back --run-id "$RUN_ID"` or tap `首页`), then `control-mingda tap --run-id "$RUN_ID" --text "校车"` and `control-mingda snapshot --run-id "$RUN_ID" --label "bus"`; the page shows its board or honest empty/offline copy.
- **Scores.** Return to `首页`, run `control-mingda tap --run-id "$RUN_ID" --text "成绩"` and `control-mingda snapshot --run-id "$RUN_ID" --label "scores"`; the page shows its empty state or a cached/loaded board with `全部学期` credit summary and `单学期` switching.
- **Calendar.** Return to `首页`, run `control-mingda tap --run-id "$RUN_ID" --text "校历"` and `control-mingda snapshot --run-id "$RUN_ID" --label "calendar"`; the page shows its empty state or calendar board, and `control-mingda tap --run-id "$RUN_ID" --text "首页" --exact` returns to the shell.
- **Exams.** Return to `首页`, run `control-mingda tap --run-id "$RUN_ID" --text "期末考试"` and `control-mingda snapshot --run-id "$RUN_ID" --label "exams"`; the page (`ExamScheduleScreen`) shows its empty state or current-term upcoming / past-term exam list, and `control-mingda tap --run-id "$RUN_ID" --text "首页" --exact` returns to the shell.
- **Offline honesty.** In airplane mode (`adb -s emulator-5580 shell cmd connectivity airplane-mode enable` on the running instance only), reopen one page and snapshot it. It must show cached/offline or missing-data copy, not a crash or made-up numbers; turn airplane mode off afterwards.

## Gotchas

- Without a verified login or the debug demo fixture the dock is unreachable; report the unmet login precondition.
- Dock labels are short (`校车`, `空教室`, `成绩`, `校历`, `期末考试`) and page bodies repeat them; tap from the home shell and confirm the page changed via snapshot.
- Empty states are expected behavior on a fresh login; assert the copy rather than a fabricated value.
- The rooms page now opens on the search-first home rather than the old grouped list: to see real room grids on a fresh demo fixture a board must exist (the demo fixture does not seed the empty-room cache; a real login sync or a seeded cache file under `files/empty-rooms-cache` is needed). Report any skipped live-data path and the unmet precondition.
- `control-mingda type` types ASCII only; for Chinese queries (`博才楼`) use `adb shell input text` with escaped UTF-8 or tap a seeded query, and snapshot the result.
- `一卡通` in the dock opens the native read-only e-card secondary page (v0.2.0): read-only balance/bills, tap the card face to 3D-flip to the payment code, and `选择卡面`. `seed-demo` can verify layout, top bar, flip, and face picker offline; real balance and payment code still require a real login.
- Airplane mode affects the whole emulator; restore connectivity and never run it on an emulator this run did not start.
- Score and calendar pages use the `首页` back label; pass `--exact` when other copy contains `首页`.
