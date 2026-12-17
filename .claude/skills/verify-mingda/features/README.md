# 民大,Hehe verification map

Maintained source for verifying the user-facing behavior of 民大,Hehe (debug APK, Android Compose app). Read this index, then use the matching feature file as the recipe.

## Baseline preconditions

- Launch and doctor follow `SKILL.md`: fresh run id, `control-mingda launch --run-id "$RUN_ID"`, then `doctor --run-id "$RUN_ID"` must print only `[OK]`.
- A cleared install starts on `欢迎使用`. Features behind a verified school login need real test credentials, an authenticated instance, or the debug-only demo fixture for UI/layout/motion checks only (never real login, network, sync or sign proof; see `SKILL.md`).
- Never drive or kill an emulator this run did not launch. Proof artifacts live in `artifacts/verify-mingda/<run-id>/` and survive cleanup.

## Driving conventions

- Start from the baseline fresh-install state unless the recipe preconditions say otherwise.
- Treat commands literally, keep Chinese labels and flags unchanged, and wait for resulting copy with `wait --text` instead of sleeping.
- Capture snapshots (`snapshot --label <name>`) for the action and resulting screen; use `logcat --out <file>` for side-effect proof.

## Proof and skip reporting

Follow the proof standards in `SKILL.md`: capture action plus resulting state, record feature ID and entry point, and report unreachable paths with the attempted command and unmet precondition.

## Features

- [Onboarding and login gate](./onboarding-login.md) covers the notice checkbox gate, login entry and empty-field validation.
- [Sign-failure alerts and debug acceptance chain](./sign-failure-alerts.md) covers debug injection intents, acceptance log events and the visible failure path.
- [Home duty board and late check-in](./home-duty-late-checkin.md) covers the home hero, duty cards, late check-in sheet, dock, warning slot and timetable.
- [Campus read-only pages](./campus-readonly.md) covers empty classrooms, campus bus, scores, calendar and their offline/empty states.
- [Me and settings](./me-settings.md) covers the Me tab, account status, automatic duty, primary rows, folded advanced entries, test simulation, locations, timetable config, insight, logs, widgets, pickup, appearance and about.
- [Navigation and motion](./navigation-motion.md) covers tab fade-through and pill spring, secondary page shared-axis enter/back, schedule week depth motion and crash-free rapid navigation stress.
- [Logged-in schedule (demo fixture)](./logged-in-schedule.md) covers the debug-only `seed-demo` synthetic timetable, logged-in Home `今日课表`, Schedule week grid/navigation, course archive drawer and the demo-verifies-UI-only boundary.

Feature files are checked by `tests/test_verify_skill_contract.py` (H1 + intro + four H2 in order, unique kebab-case IDs, index link here).
