# Campus read-only pages

The home quick dock opens four read-only campus tools that never submit anything on the user's behalf: `空教室` (also reachable from the `课表` header capsule), `校车`, `成绩` and `校历`. Each page renders honest empty / missing-data states without cached or synced data, and shows cached data with staleness wording when available.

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

- After login on `首页`, tap dock icons `空教室`, `校车`, `成绩` or `校历`; alternatively on `课表` tap the top-right `空教室` capsule.
- On the full-screen pages choose `首页` or press system back.

## Driving it with control-mingda

Preconditions:

- A launched run whose `doctor` prints only `[OK]` (see `SKILL.md`).
- The app is on the `首页` shell after a verified login, or the debug-only demo fixture is active for UI/layout checks only (never real login or network proof); otherwise skip the logged-in steps with the missing test account.

- **Empty classrooms from home.** Run `control-mingda tap --run-id "$RUN_ID" --text "空教室"` and `control-mingda snapshot --run-id "$RUN_ID" --label "rooms"`. The full-screen page shows a classroom board or the honest `还没同步` / no-data copy; never fabricated classrooms.
- **Empty classrooms from schedule.** Tap the `课表` header capsule and snapshot `rooms-from-schedule`; the same page opens.
- **Campus bus.** Return to `首页` (`control-mingda back --run-id "$RUN_ID"` or tap `首页`), then `control-mingda tap --run-id "$RUN_ID" --text "校车"` and `control-mingda snapshot --run-id "$RUN_ID" --label "bus"`; the page shows its board or honest empty/offline copy.
- **Scores.** Return to `首页`, run `control-mingda tap --run-id "$RUN_ID" --text "成绩"` and `control-mingda snapshot --run-id "$RUN_ID" --label "scores"`; the page shows its empty state or a cached/loaded board.
- **Calendar.** Return to `首页`, run `control-mingda tap --run-id "$RUN_ID" --text "校历"` and `control-mingda snapshot --run-id "$RUN_ID" --label "calendar"`; the page shows its empty state or calendar board, and `control-mingda tap --run-id "$RUN_ID" --text "首页" --exact` returns to the shell.
- **Offline honesty.** In airplane mode (`adb -s emulator-5580 shell cmd connectivity airplane-mode enable` on the running instance only), reopen one page and snapshot it. It must show cached/offline or missing-data copy, not a crash or made-up numbers; turn airplane mode off afterwards.

## Gotchas

- Without a verified login or the debug demo fixture the dock is unreachable; report the unmet login precondition.
- Dock labels are short (`校车`, `空教室`, `成绩`, `校历`) and page bodies repeat them; tap from the home shell and confirm the page changed via snapshot.
- Empty states are expected behavior on a fresh login; assert the copy rather than a fabricated value.
- `一卡通` is only a `待接入` stub in the dock; its design prototype is `prototype/yikatong/index.html` (`tests/test_prototype_offline.py`).
- Airplane mode affects the whole emulator; restore connectivity and never run it on an emulator this run did not start.
- Score and calendar pages use the `首页` back label; pass `--exact` when other copy contains `首页`.
