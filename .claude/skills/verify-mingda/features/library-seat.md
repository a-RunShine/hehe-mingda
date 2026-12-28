# Library seat

`我的 → 图书馆座位` is the Issue #107 entry: App-internal Chaoxing login session, read-only seat availability, seat preferences, read-only plan preview, the 18:00 auto-booking switch with schedule status, the recent booking result card, and the automatic check-in / check-out status rows. Booking, check-in and check-out run only through the scheduled background flows; the page itself has no manual submit, cancel, check-in or check-out control.

## Sub-features

- `library-seat-session` shows the Chaoxing session state (`已登录超星` / `未登录超星` / `超星登录已过期` / `暂时无法确认超星登录状态`) with `登录超星`, `退出超星登录` and `重新检查`; login opens the full-screen WebView flow for school unified authentication, and success is confirmed by a real read-only seat request.
- `library-seat-settings` shows the `自动预约` switch (off by default; enabled means daily 18:00 auto-booking of the next day), `开始时间` / `结束时间` steppers at 30-minute granularity, fixed room `南馆 2F-B`, and an ordered candidate-seat list with `上移`, `下移`, `删除` and `添加` (001–540, leading zeros kept, duplicates rejected). Toggling the switch saves and reschedules the 18:00 alarm plus fallback; without exact-alarm permission an explicit warning row appears.
- `library-seat-preview` is the `查看余座与预览方案` button: it queries live availability read-only, then shows the chosen seat, each segment's time range and duration, and any uncovered interval; without a login or on query failure it shows a clear state. There is no submit button.
- `library-seat-today-result` is the `最近一次预约结果` card: it reads the local ledger (no network) and shows the plan date, room, selected seat (leading zeros kept), study period, run status, each segment's status/failure reason/reserve id, uncovered intervals, a pending-verification note when a segment is `已预约待核验`, and per-group check-in / check-out status rows; a corrupted ledger shows an explicit error row instead of guessing.
- `library-seat-auto-booking` is the scheduled 18:00 flow reached from the switch, AlarmManager and the WorkManager fallback; it is verified on JVM tests (`SeatAutomationTest`, `ChaoxingSeatWriteAdapterTest`, `SeatLedgerTest`, `SeatSchedulePolicyTest`) rather than by real reservation in CI.
- `library-seat-attendance` is the automatic check-in / check-out flow: `DefaultSeatAutomation.advanceAttendance` reads yesterday / today / tomorrow ledgers, merges adjacent same-seat reserved segments into one group, checks in only at the group head and out only at the group tail, verifies the server reservation status through `myReservations`, keeps `CHECKED_IN_UNVERIFIED` / `CHECKED_OUT_UNVERIFIED` without resubmitting, retries a server “not yet time” rejection every 60 seconds within the window (`RetryLater`), marks `MISSED` once at the window-end checkpoint, stops on session expiry / risk pages with a high-priority alert, and writes the results to the ledger. Notifications are quiet on success and high-priority on unverified / failed / missed / needs-human. Verified on JVM tests (`SeatAttendanceAutomationTest`, `ChaoxingSeatWriteAdapterTest`, `SeatAttendancePlannerTest`) rather than by a real check-in in CI.
- `library-seat-attendance-schedule` covers the attendance dispatch: `SeatAttendancePlanner` derives the next check-in/check-out action from reserved ledger segments (20-minute flexible windows, adjacent same-seat merging, cross-day windows, terminal states skipped), schedules 2302/2303 exact alarms plus WorkManager fallback, and runs the `seat_attendance` foreground mode which calls `advanceAttendance`; the runtime schedules the next alarm / fallback at the `RetryLater` retry time and pulls the existing attendance service at foreground checkpoints when an action is due or a window has expired.

## How to get to it (user POV)

- After a verified login, choose bottom tab `我的`.
- In the `常用` group tap the third primary row `图书馆座位`.
- Tap `登录超星` to open the full-screen Chaoxing login page; finish school unified authentication and return.
- Edit `自动预约`, the study period or candidate seats; changes save automatically and the switch reschedules or cancels the 18:00 alarm.
- Tap `查看余座与预览方案` to see the read-only preview.
- Scroll to `最近一次预约结果` to see the plan date, chosen seat, segment statuses, uncovered intervals, the pending-verification note and the `签到 / 签退` rows with current statuses and the next automatic action time.

## Driving it with control-mingda

Preconditions:

- A launched run whose `doctor` prints only `[OK]` (see `SKILL.md`).
- The app is on the `我的` shell after a verified login, or the debug-only demo fixture is active for UI/layout checks only (never real login or network proof); otherwise skip the logged-in steps with the missing test account.
- Never attempt a real Chaoxing login or a real reservation in CI; the read-only preview without a Chaoxing cookie is the expected honest state. The recent-result card without any local ledger shows `还没有执行记录`.

- **Open library seat.** Run `control-mingda tap --run-id "$RUN_ID" --text "图书馆座位" --exact` and `control-mingda wait --run-id "$RUN_ID" --text "超星登录状态"`; snapshot `library-seat`. UI shows the session row, `登录超星`, the `自动预约` switch off, `南馆 2F-B`, study-period steppers, candidate seats, `查看余座与预览方案`, and the `最近一次预约结果` card with `还没有执行记录`.
- **Check read-only preview without login.** Tap `查看余座与预览方案`; wait for `还没有登录超星` (or the expired/check-failed state) and snapshot `library-seat-preview-not-logged-in`. No booking is submitted and no submit button exists.
- **Edit preferences.** Tap the study-period `+` / `−` buttons and snapshot `library-seat-period`; add `001` via `添加座位号` and snapshot `library-seat-seat-added`; try adding `001` again and confirm the duplicate error row; move it with `上移` / `下移` and remove it with `删除`. Restore the defaults afterwards.
- **Toggle auto-booking.** Turn `自动预约` on and snapshot `library-seat-auto-booking-on`: the switch stays on after reopening the page, the note mentions the next opening, and without exact-alarm permission the `精确闹钟权限未开启` warning row is shown. Turn it off again and confirm it stays off after leaving and reopening.
- **Recent result card.** With no ledger, the card shows `还没有执行记录`; the UI-only layout check must not be claimed as proof of a real booking execution.
- **Attendance status rows.** With reserved segments in the local ledger, the result card shows `签到 / 签退 · HH:mm–HH:mm · seat 号` rows with `签到：…` / `签退：…` labels and a `下次自动签到` / `下次自动签退` hint when a window is still upcoming; terminal check-in / check-out statuses update after `advanceAttendance`. No manual check-in or check-out button exists.
- **Session login entry.** Tap `登录超星`; the full-screen page shows `超星登录`, `返回`, `重新检查登录状态` and the WebView. Snapshot `library-seat-login`; press `返回` without logging in.

## Gotchas

- Without a Chaoxing cookie the page stays `未登录超星`; this is the expected state on a clean emulator and is not a bug.
- The `自动预约` switch is off by default and now schedules or cancels the daily 18:00 alarm plus WorkManager fallback; it never submits from the page.
- Candidate seat numbers keep leading zeros (`001`, not `1`) everywhere on the page, in the preview and in the result card/notifications.
- The preview is read-only; there is deliberately no submit, cancel, check-in or check-out control on the page.
- The recent-result card reads only the local `seat_ledger` file; a corrupted ledger shows an explicit error row and auto-booking stops instead of overwriting it.
- Real Chaoxing reservation submission, server-side verification and notification delivery need real-device acceptance with credentials; CI covers parser/write/automation contracts with sanitized fixtures only.
- Attendance uses the real `GET /data/apps/seat/sign?id=<reserveId>` and `GET /data/apps/seat/signback?id=<reserveId>` paths with the current Chaoxing cookie and seat-operation-page referer; real check-in / check-out still depend on the device's actual window direction and server acceptance, so process-log evidence is limited to JVM tests with sanitized fixtures.
- `RetryLater` writes `retryAt` into the ledger and the scheduler picks up the same retry time from `SeatAttendancePlanner`; the attendance service is the existing `ProbeForegroundService` `seat_attendance` mode (no new receiver, service or notification channel).
