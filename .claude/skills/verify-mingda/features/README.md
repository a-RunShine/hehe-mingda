# 民大,Hehe verification map

Maintained source for verifying the user-facing behavior of 民大,Hehe (debug APK, Android Compose app). Launch, doctor, login/demo boundaries, driving conventions, and proof/skip reporting rules live in `../SKILL.md`.

## Features

- [Onboarding and login gate](./onboarding-login.md) covers the notice checkbox gate, login entry and empty-field validation.
- [Sign-failure alerts and debug acceptance chain](./sign-failure-alerts.md) covers debug injection intents, acceptance log events and the visible failure path.
- [Home duty board and late check-in](./home-duty-late-checkin.md) covers the home hero, duty cards, late check-in sheet, dock, warning slot and timetable.
- [Campus read-only pages](./campus-readonly.md) covers empty classrooms, campus bus, scores, calendar and their offline/empty states.
- [Me and settings](./me-settings.md) covers the Me tab, account status, automatic duty, primary rows, folded advanced entries, test simulation, locations, timetable config, insight, logs, widgets, pickup, appearance and about.
- [Library seat](./library-seat.md) covers the Home/Me finder, manual day selection, fixture-only map → review → reservation receipt, records and the separate scheduled plan.
- [Navigation and motion](./navigation-motion.md) covers tab fade-through and pill spring, secondary page shared-axis enter/back, schedule week depth motion and crash-free rapid navigation stress.
- [Logged-in schedule (demo fixture)](./logged-in-schedule.md) covers the debug-only `seed-demo` synthetic timetable, logged-in Home `今日课表`, Schedule week grid/navigation, course archive drawer and the demo-verifies-UI-only boundary.

Feature files are checked by `tests/test_verify_skill_contract.py` (H1 + intro + four H2 in order, unique kebab-case IDs, index link here).

- [Motion evidence matrix](./motion-evidence.md) fixes viewport, inputs and repetitions; separates functional, recorded and measured evidence, including reduced motion and fixture-only bookings.
