# 民大,Hehe verification map

This directory is the maintained source for verifying the user-facing behavior of 民大,Hehe (debug APK, Android Compose app). Read the index before driving the app, then use the matching feature file as the recipe.

## Baseline preconditions

- Use the helper at `.claude/skills/verify-mingda/scripts/control-mingda` from the repo root.
- Launch with a fresh run id: `control-mingda launch --run-id "$RUN_ID"`; it builds the debug APK, boots `Pixel_8_API_35` on `emulator-5580`, installs `com.hehe.mingda.debug`, runs `pm clear`, starts `com.hehe.mingda.debug/edu.swun.aci.app.MainActivity`, and waits for `欢迎使用` / `欢迎回来` / `首页`.
- Require `control-mingda doctor --run-id "$RUN_ID"` to print only `[OK]` before driving.
- A cleared install starts on the onboarding notice page (`欢迎使用`). Features behind a verified school login need real test credentials or an already authenticated instance; do not fabricate a logged-in state with mocks.
- Never drive or kill an emulator that this verification run did not launch; the helper refuses to double-drive `emulator-5580`.
- Proof artifacts live in `artifacts/verify-mingda/<run-id>/` (gitignored) and survive cleanup.

## Driving conventions

- Start each recipe from the baseline fresh-install state unless its preconditions say otherwise.
- Prefer visible text (`--text`), exact labels (`--exact`) and widget classes (`--class`) over coordinates.
- Treat every command as literal. Keep Chinese labels and flags unchanged.
- After each action, wait for the resulting copy with `wait --text`; do not sleep blindly.
- Capture a snapshot (`snapshot --label <name>`) for the action and resulting screen; capture logcat with `logcat --out <file>` when the proof is a side effect.
- Debug-only commands (`debug-intent`) only work on the debug APK; they are refused in release builds.

## Proof and skip reporting

- Capture the user action and the resulting state, not only the final screen.
- UI proof includes a UI hierarchy XML and a PNG screenshot with the app identity visible.
- Side-effect proof includes the command, exit code and stdout/stderr (for example `SWUN_ACCEPT` log lines).
- Record the feature ID and entry point with every artifact.
- Report an unreachable path with the attempted command and unmet precondition; never report a skipped entry point as verified through another path.

## Feature entry contract

Each feature file starts with an H1 title and one paragraph describing the user-visible behavior. It then uses exactly four H2 sections in this order:

1. `Sub-features` lists short IDs with one line for each behavior.
2. `How to get to it (user POV)` lists every user entry point.
3. `Driving it with control-mingda` starts with `Preconditions:` and uses labeled bullets that pair each user action with an exact command and observable result.
4. `Gotchas` lists traps that can waste or invalidate a verification run.

Keep implementation details out of the map. Name only user paths, stable handles, required state, commands, and observable proof.

## Features

- [Onboarding and login gate](./onboarding-login.md) covers the first-run notice checkbox gate, entry to the login page, and empty-field validation.
- [Sign-failure alerts and debug acceptance chain](./sign-failure-alerts.md) covers the debug injection intents, acceptance log events and the visible failure reminder path.
- [Home duty board and late check-in](./home-duty-late-checkin.md) covers the home hero, classroom duty, late check-in half card and sheet, dock, warning slot and today's timetable.
- [Campus read-only pages](./campus-readonly.md) covers empty classrooms, campus bus, scores and calendar entries and their offline/empty states.
- [Me and settings](./me-settings.md) covers the Me tab, test simulation, building locations, timetable config, semester insight, logs, widgets, pickup debug page, appearance and about.
