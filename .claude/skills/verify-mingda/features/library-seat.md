# Library seat

The Home seat shortcut and `我的 → 图书馆座位` lead to the current five-area finder. `今天找座` and `明天手选` are manual paths; `自动预约` is separate. A preview, a cancellation and an attendance reminder are **not** a confirmed new booking. Use only the synthetic school fixtures for write-path tests.

## Sub-features

- `library-seat-session` distinguishes unavailable/expired Chaoxing sessions from known availability.
- `library-seat-readiness` waits for the current account/day reservation book to be authoritative before presenting or enabling new manual finder actions. Pending or failed reads are not empty books; a visible last-known row must not become a new confirmed fact, and a stale action must not query or write.
- `library-seat-settings` keeps manual tomorrow selection separate from changing the automatic reservation plan.
- `library-seat-preview` queries and locates a seat; moving around the map or opening review must not submit.
- `library-seat-today-result` displays current official reservations alongside local receipts without returning stale cancelled receipts as success.
- `library-seat-auto-booking` is the separate next-day scheduling flow. Verify its timing/hand-off via existing JVM fixtures, not by enabling a real booking job.
- `library-seat-attendance` displays each reservation group's status (未到窗口 / 窗口开放 / 待核验 / 已签到 / 失败 / 已错过 / 待按校方提示), its check-in window and the next automatic action. A reminder, eligible window or successful booking alone still does not imply attendance; only the official reservation list confirms 已签到.
- `library-seat-attendance-schedule` runs real automatic check-in (#116): at window open (group start −20 min) it confirms the official reservation is 待履约, calls the existing `GET /data/apps/seat/sign?id=<reserveId>` write port, verifies against the read-only reservation list, retries at 60 s within the window, and stops as 已错过 after the window. Sign-out, temp-leave and return remain read-only observation plus reminders; no automatic sign-back write.
- `library-seat-manual-checkin` shows a 「立即签到」 button in the reservation-result area only for groups whose core projection says `canCheckInNow` (inside the check-in window and still needing check-in). Tapping it disables repeat taps while submitting, shows the explicit result on the page (已签到 / 待核验 / 失败原因 / 窗口已过 / 需要重新登录), and shares one serial gate with automatic check-in so the two can never double-submit. The button is absent outside the window or after check-in; only the window text and status are shown.
- `library-seat-manual-segments` preserves disjoint periods and the identity of each reservation.
- `library-seat-map-back` dismisses the active sheet, then the enlarged map, before leaving seat selection.

## How to get to it (user POV)

Open 图书馆座位 from Home or Me, choose a day and study period, then 查询余座. Inspect a seat in 座位地图 or enter its number using the map search field. The initial three recommendation cards remain on return; the action label names the independently verified map choice. An unavailable or unknown focus cannot open review. 预约 <seat> 号座 opens review; only confirming it requests a booking. After a successful response the new seat and period should appear. If the official result is unknown or rejected, do not show a successful receipt. Closing the editor must discard unconfirmed changes.

## Driving it with control-mingda

Preconditions: fresh isolated debug emulator launched by `control-mingda`, passing `doctor`, and matching debug runner APK. No real credentials. `seed-demo` is a shell/timetable fixture, not a real logged-in school seat session. See [motion matrix](motion-evidence.md) for exact installation, run ownership and artifact commands.

- Open the demo shell with `control-mingda seed-demo --run-id "$RUN_ID"`; reach the seat screen via `我的` → `图书馆座位`. Save `snapshot --label library-seat-entry`. Stop at the session gate; do not log in.
- For success, failure and ambiguous confirmation, run the three `SeatMultiSegmentFlowTest#cancelledMorning…` methods against their fake school/clock/storage ports. Start with cancelled 080 (10:30–14:00); choose 077 (17:00–21:00). Confirm the resulting success, rejection or unknown state matches what the fake school returned; no reuse of the original 080 receipt. The successful route additionally checks the seat and actual number of writes to the fake port.
- For cold-entry readiness, use `motion-proof.py seat-readiness` and the [readiness matrix](motion-evidence.md). A controlled delayed read keeps the real seat screen pending across separately rendered frames: it must not briefly render a default recommendation before existing official rows. Then release the fake read and verify the existing agenda or the explicitly complete empty book. Failed refresh and date/session supersession use the same gate; old active controls are immediately gone or inert. History-only observation of a cancellation followed by return invokes one read-only reconciliation; closing identical history does not duplicate that request. The request counter is checked before an explicit user action, not after a real reservation.
- For read-only or navigation behavior, run `SeatFinderFlowTest#systemBackClosesSheetThenMapThenSeatRoute` and `#edgeSwipeReturnsFromMapWithoutLeavingSeatFinder` on the owned emulator. Each asserts the fake desk observed zero writes. Distinguish gesture-injection failures from top-bar/back-key results.
- For the manual 「立即签到」 path, run `SeatReceiptComposeTest#manualCheckInButtonOnlyInsideWindowAndSubmitsOnce`, `#manualCheckInButtonNotShownOutsideWindow` and `#manualCheckInFailureMessageIsShownOnPage` (Compose fixtures, fake desk, no school writes). Core automatic/manual behavior is covered by JVM `SeatAttendanceAutomationTest` with fake read/write ports, in-memory ledger, recording notifier and controlled clock; do not call the real school sign endpoint from tests.
- Verify a future period and external records with `SeatMultiSegmentFlowTest#confirmedMorningThenIndependentlyChooseEveningAndKeepBoth` and `#externalBookingsAppearWithoutLocalLedgerAndEditorDismissNeverBooks`. These are instrumented Compose/fixture tests, not observations of the user's school records.

## Gotchas

- Do not turn on the scheduled booking job, log into a school account, or call live booking/cancellation/attendance for motion QA. A seed-demo Home is sufficient for navigating to the entry but not for executing the booking fixture.
- Automatic check-in is always on (no switch, independent of the auto-booking switch). A real check-in needs a logged-in Chaoxing session and an official 待履约 reservation; the fixture tests use fake ports only. The 2027-01-01 real-device acceptance is done by the owner inside a real check-in window.
- “Unqueried” does not mean occupied or available. A pending, incomplete, wrong-date or wrong-account reservation read is never proof of an empty day; an animation must not keep old actionable content alive. Offline/unknown official state is not an empty reservation list. Today's manual, tomorrow's manual and the scheduled plan have different gates.
- An APK build, parser test, or screenshot of the final state is not evidence that the map returns correctly or a transition is smooth. Retain the instrumentation receipt, actual frame progression, and honest not-run/failed labels.

For date and account-read reflow, run SeatFinderReadinessTest#dateSwitchAndReadCompletionKeepMapMovingContinuously; compare actual intermediate map positions and final coordinates from files/date-motion-qa/motion.csv. The control test is not a physical-phone frame-rate benchmark.
