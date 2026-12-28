# Library seat

`我的 → 图书馆座位` is the stage-1 entry for Issue #107: App-internal Chaoxing login session, read-only seat availability, seat preferences and a read-only booking-plan preview. It never submits a reservation, cancels, checks in or checks out in stage 1; the automatic 18:00 booking switch only saves the preference.

## Sub-features

- `library-seat-session` shows the Chaoxing session state (`已登录超星` / `未登录超星` / `超星登录已过期` / `暂时无法确认超星登录状态`) with `登录超星`, `退出超星登录` and `重新检查`; login opens the full-screen WebView flow for school unified authentication, and success is confirmed by a real read-only seat request.
- `library-seat-settings` shows the `自动预约` switch (off by default), `开始时间` / `结束时间` steppers at 30-minute granularity, fixed room `南馆 2F-B`, and an ordered candidate-seat list with `上移`, `下移`, `删除` and `添加` (001–540, leading zeros kept, duplicates rejected).
- `library-seat-preview` is the `查看余座与预览方案` button: it queries live availability read-only, then shows the chosen seat, each segment's time range and duration, and any uncovered interval; without a login or on query failure it shows a clear state. There is no submit button.

## How to get to it (user POV)

- After a verified login, choose bottom tab `我的`.
- In the `常用` group tap the third primary row `图书馆座位`.
- Tap `登录超星` to open the full-screen Chaoxing login page; finish school unified authentication and return.
- Edit `自动预约`, the study period or candidate seats; changes save automatically.
- Tap `查看余座与预览方案` to see the read-only preview.

## Driving it with control-mingda

Preconditions:

- A launched run whose `doctor` prints only `[OK]` (see `SKILL.md`).
- The app is on the `我的` shell after a verified login, or the debug-only demo fixture is active for UI/layout checks only (never real login or network proof); otherwise skip the logged-in steps with the missing test account.
- Never attempt a real Chaoxing login or a real reservation in CI; the read-only preview without a Chaoxing cookie is the expected honest state.

- **Open library seat.** Run `control-mingda tap --run-id "$RUN_ID" --text "图书馆座位" --exact` and `control-mingda wait --run-id "$RUN_ID" --text "超星登录状态"`; snapshot `library-seat`. UI shows the session row, `登录超星`, the `自动预约` switch off, `南馆 2F-B`, study-period steppers, candidate seats and `查看余座与预览方案`.
- **Check read-only preview without login.** Tap `查看余座与预览方案`; wait for `还没有登录超星` (or the expired/check-failed state) and snapshot `library-seat-preview-not-logged-in`. No booking is submitted and no submit button exists.
- **Edit preferences.** Tap the study-period `+` / `−` buttons and snapshot `library-seat-period`; add `001` via `添加座位号` and snapshot `library-seat-seat-added`; try adding `001` again and confirm the duplicate error row; move it with `上移` / `下移` and remove it with `删除`. Restore the defaults afterwards.
- **Session login entry.** Tap `登录超星`; the full-screen page shows `超星登录`, `返回`, `重新检查登录状态` and the WebView. Snapshot `library-seat-login`; press `返回` without logging in.

## Gotchas

- Without a Chaoxing cookie the page stays `未登录超星`; this is the expected state on a clean emulator and is not a bug.
- The `自动预约` switch is off by default and only persists the preference in stage 1; it does not schedule or submit anything yet.
- Candidate seat numbers keep leading zeros (`001`, not `1`) everywhere on the page and in the preview.
- The preview is read-only; there is deliberately no submit, cancel, check-in or check-out control.
