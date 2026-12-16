# Campus read-only pages

The home quick dock opens four read-only campus tools that never submit anything on the user's behalf: `空教室` (empty classroom finder, also reachable from the `课表` header capsule), `校车` (campus bus timetable with day/night boards), `成绩` (score query) and `校历` (academic calendar month view). Each page renders honest empty / missing-data states when there is no cached or synced data, and shows cached data with staleness wording when available.

## Sub-features

- `rooms-entry` opens empty classrooms from the home dock `空教室` or the `课表` header `空教室` capsule.
- `rooms-empty` shows an honest no-data state instead of inventing classrooms when no readout exists.
- `bus-entry` opens the campus bus page from the home dock `校车`.
- `bus-board` shows the bus schedule board and its offline/stale state.
- `scores-entry` opens the score page from the home dock `成绩`.
- `scores-empty` shows the honest no-data state before scores are available.
- `calendar-entry` opens the calendar page from the home dock `校历`.
- `calendar-empty` shows the honest no-data state before a calendar readout exists.
- `return-home` returns to the home shell via the page's `首页` action or the Android back key.

## How to get to it (user POV)

- After login, on `首页` tap one of the dock icons `空教室`, `校车`, `成绩` or `校历`.
- Alternatively, on `课表` tap the top-right `空教室` capsule.
- On the full-screen pages choose `首页` or press system back to return.

## Driving it with control-mingda

Preconditions:

- `control-mingda doctor --run-id "$RUN_ID"` prints only `[OK]`.
- A verified login has completed and the app is on the `首页` shell; a fresh cleared install does not reach the dock, so the logged-in steps are skipped with the missing test account.

- **Open empty classrooms from home.** Tap `空教室` on the dock. Run `control-mingda tap --run-id "$RUN_ID" --text "空教室"` and `control-mingda snapshot --run-id "$RUN_ID" --label "rooms"`. The page opens full screen and shows either a classroom board or the honest `还没同步` / no-data copy; it never shows fabricated classrooms.
- **Open empty classrooms from schedule.** Switch to `课表`, tap the top-right `空教室` capsule, and snapshot `rooms-from-schedule`. The same page opens.
- **Open campus bus.** Return to `首页` (`control-mingda back --run-id "$RUN_ID"` or tap `首页`), then `control-mingda tap --run-id "$RUN_ID" --text "校车"` and `control-mingda snapshot --run-id "$RUN_ID" --label "bus"`. The bus page shows its board or honest empty/offline copy.
- **Open scores.** Return to `首页`, run `control-mingda tap --run-id "$RUN_ID" --text "成绩"` and `control-mingda snapshot --run-id "$RUN_ID" --label "scores"`. The score page shows its empty state or a cached/loaded score board.
- **Open calendar.** Return to `首页`, run `control-mingda tap --run-id "$RUN_ID" --text "校历"` and `control-mingda snapshot --run-id "$RUN_ID" --label "calendar"`. The calendar page shows its empty state or calendar board; `control-mingda tap --run-id "$RUN_ID" --text "首页" --exact` returns to the shell.
- **Check offline honesty.** With the emulator in airplane mode (`adb -s emulator-5580 shell cmd connectivity airplane-mode enable` through the running instance only), reopen one page and snapshot it. The page must show the cached/offline or missing-data copy, not a crash or made-up numbers; re-enable airplane mode off afterwards.

## Gotchas

- A fresh install without a verified login is trapped on `欢迎使用`/`欢迎回来`, so none of these pages are reachable; report the unmet login precondition.
- The dock labels are short (`校车`, `空教室`, `成绩`, `校历`); some page bodies repeat the label, so tap from the home shell and confirm the page changed via a snapshot.
- These pages intentionally render honest empty states when no data source is wired or no cache exists; an empty page on a fresh login is expected behavior, not a failure. Proof should assert the copy rather than a fabricated value.
- `一卡通` is not one of these read-only pages; it is only a `待接入` stub in the Android dock. Its design prototype is `prototype/yikatong/index.html` (offline HTML, covered by `tests/test_prototype_offline.py`).
- Airplane mode / network changes affect the whole emulator; restore connectivity before other verification steps and never run them on an emulator this run did not start.
- Score and calendar pages use the `首页` back label; make sure to use `--exact` on `首页` when both the label and other copy exist.
