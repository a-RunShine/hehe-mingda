# Me and settings

The `我的` tab holds the identity header, the `常用` primary group, the collapsed `高级 / 排障` group, the debug-only `调试（仅调试包）` group and the bottom version line `民大,Hehe v<versionName> · <buildDate>`. Sub-pages open full screen and cover the bottom bar; Android back or the page's back control returns.

## Sub-features

- `me-identity` shows the account identity, connection pill (`已连接` / `已关闭` / `同步中`) and the version line (`<versionName>` comes from `android/app/build.gradle.kts`).
- `me-account` opens `教务账号` → `账号状态` page with fields `当前绑定姓名`, `学号`, `连接状态`, `上次同步课表时间` and actions `立即同步课表`, `重新验证密码（去登录）`, `退出登录 / 切换账号`.
- `me-duty` opens `自动值守` with four auto-save switches (`自动值守`, `签上后通知我`, `四位数字签到`, `扫码签到`); debug builds also show `节奏（仅调试包）`.
- `me-seat` opens `图书馆座位`: Chaoxing login status (`已登录超星` / `未登录超星` / `超星登录已过期` / `暂时无法确认超星登录状态`) with `登录超星` or `退出超星登录` and `重新检查`, `自动预约` switch (off by default), study period start/end steppers at 30-minute granularity, fixed room `南馆 2F-B`, ordered candidate seats (`上移` / `下移` / `删除`, add 001–540 with leading zeros and duplicate check), and `查看余座与预览方案` (read-only; shows the chosen seat, per-segment times/durations and uncovered intervals; there is no submit button).
- `me-perms` opens `权限检查` with the three system permissions and their status.
- `me-timetable` opens `课表配置` with `显示周末` and `隐藏非本周课程` switches (both save immediately); `me-insight` opens `学期洞察`.
- `me-widgets` opens the `桌面小组件` sheet with four widget forms (`签到 · 小`, `签到 · 大`, `普通 · 小`, `普通 · 大`) and add actions.
- `me-appearance` opens `外观` with `浅色`, `深色`, `跟随系统`; selection marks `✓` and applies immediately.
- `me-about` opens `关于`: header card (app icon, app name `民大,Hehe`, `v<versionName>`, one-line positioning and current term), `链接与更新` card (`GitHub 仓库` → `https://github.com/a-RunShine/hehe-mingda`, `作者主页` → `https://github.com/a-RunShine`, `检查更新`), collapsed `隐私与免责` card (`展开` / `收起`), and `支持与重置` card (`重新阅读使用须知`, `重新看功能引导`, `上报问题`, logout confirmation `退出登录？`). The `检查更新` row shows a small spinner while checking, a neutral result line (`点此检查最新版本` / `已是最新 · N 分钟前检查` / `连接超时，点此重试` / `当前无网络，点此重试` / `检查失败，点此重试` / `发现新版本 X`), and when a new version is known a second text action `重新检查最新版本` under it. Cold-start update checks and automatic update dialogs run in release builds only; debug builds can still tap `检查更新` manually and the update dialog carries the `正式版包名与调试包不同，签名不一致无法直接覆盖安装。` note and `复制下载链接`.
- `me-rooms` expands `高级 / 排障` then opens `教学楼位置` with unexpected/matched sections and map picking.
- `me-log` expands `高级 / 排障` then opens `记录日志`.
- `me-sim` opens debug-only `测试模拟` with probe actions and `签到失败注入（仅 debug）`.
- `me-pickup` opens debug-only `快递驿站（仅调试包）` full-screen page with its debug badge.

## How to get to it (user POV)

- After login, choose bottom tab `我的`.
- `常用` lists nine primary rows in order: `教务账号`, `自动值守`, `图书馆座位`, `权限检查`, `课表配置`, `学期洞察`, `桌面小组件`, `外观`, `关于`.
- Tap `高级 / 排障` (`展开`) to reveal `教学楼位置` and `记录日志`; tap again (`收起`) to hide them.
- Debug builds show `调试（仅调试包）` with `测试模拟` and `快递驿站（仅调试包）` (row value `仅调试包`).
- In `教务账号` → `账号状态`, tap `重新验证密码（去登录）` to open the login form; in `关于`, tap `重新阅读使用须知`, `重新看功能引导`, `上报问题`, or `清除本机凭据并退出登录`.
- Press system back or the page's back control to leave a sub-page.

## Driving it with control-mingda

Preconditions:

- A launched run whose `doctor` prints only `[OK]` (see `SKILL.md`).
- The app is on the `我的` shell after a verified login, or the debug-only demo fixture is active for UI/layout checks only (never real login or network proof); otherwise skip this feature with the missing test account.

- **Open Me.** Run `control-mingda tap --run-id "$RUN_ID" --text "我的" --exact` and `control-mingda snapshot --run-id "$RUN_ID" --label "me"`. UI shows group labels `常用`, `高级 / 排障` (collapsed, `展开`), and in debug `调试（仅调试包）`, plus the eight primary rows in order and the version line `民大,Hehe v<versionName> · ...`.
- **Open account status.** Tap `教务账号` and wait for `立即同步课表`; snapshot `me-account`. UI shows the four fields and three actions; `重新验证密码（去登录）` opens the login page (`欢迎回来`), not the other way around.
- **Open auto duty.** Back to `我的`, tap `自动值守`, wait for `签上后通知我`, snapshot `me-duty`. The four switches save immediately on toggle (no save button); debug builds also show `节奏（仅调试包）` with `轮询间隔`, `轮询抖动`, `每天开始值守`, `提前打开窗口`. Restore toggles afterwards.
- **Open library seat.** Back to `我的`, tap `图书馆座位`, wait for `超星登录状态`, snapshot `me-seat`. Without a real Chaoxing login the page shows `未登录超星`; do not attempt a real login or booking in CI. The preview button is read-only and reports `还没有登录超星` when not logged in; verify the preference editing controls (`自动预约`, `开始时间` / `结束时间`, `添加座位号`, `上移` / `下移` / `删除`) and the `南馆 2F-B` room row, then restore any changed preferences.
- **Expand advanced group.** Back to `我的`, tap `高级 / 排障`, wait for `教学楼位置`, snapshot `me-advanced`. UI reveals `教学楼位置` and `记录日志`; tapping `记录日志` opens the log page, `教学楼位置` opens the location page.
- **Open appearance.** Back to `我的`, tap `外观`, wait for `跟随系统`, choose `深色`, snapshot `me-appearance-dark`; the chosen row shows `✓` and the screen turns dark. Restore `跟随系统`.
- **Open widgets sheet.** Tap `桌面小组件`, wait for the four forms and `×` close, snapshot `me-widgets`.
- **Open test simulation.** In debug builds tap `测试模拟`, wait for `签到失败注入（仅 debug）`, snapshot `me-sim`, then tap `注入失败 · 位置不在范围`; a toast reports the result and logcat `SWUN_ACCEPT` records `injected`.
- **Open pickup page.** In debug builds tap `快递驿站（仅调试包）` and wait for its full-screen page; snapshot `me-pickup`.
- **Open about.** Back to `我的`, tap `关于`, wait for `检查更新` and `重新阅读使用须知`, snapshot `me-about`. The header shows `民大,Hehe` and `v<versionName>` matching `android/app/build.gradle.kts`, plus `当前课表 · <term>` (or `未登录`). `GitHub 仓库` opens the project repo and `作者主页` opens the author profile in the system browser; tap `展开` on `隐私与免责` to read the notice and snapshot `me-about-privacy`. Tap `检查更新` and snapshot `me-about-update-checking` / `me-about-update-result`; the row stays interactive, shows the spinner while checking and a result line afterwards.
- **Logout confirmation.** In `关于`, tap `清除本机凭据并退出登录`, wait for `退出登录？`, snapshot `me-logout-dialog`; dismiss with `再想想` unless testing logout.

## Gotchas

- The `我的` tab only exists after verified login or the debug demo fixture; on a fresh emulator without either report the whole feature skipped.
- `图书馆座位` is visible in the `常用` group as the third primary row; its login state is checked by a real read-only request only when a Chaoxing cookie exists, so without one it stays `未登录超星` and the preview never sends a booking.
- Tapping a primary row pushes a full-screen sub-page and covers the bottom bar; use `control-mingda back` before tapping another row. `高级 / 排障` is collapsed by default, so expand it before tapping `教学楼位置` or `记录日志`.
- `我的` appears as both bottom tab and page copy; use `--exact` and snapshot before tapping deep rows.
- `测试模拟`, `签到失败注入（仅 debug）`, `节奏（仅调试包）` and `快递驿站（仅调试包）` render only in debug builds; the release APK must not show them.
- `退出登录 / 切换账号` clears credentials, timetable cache and scheduled duty alarms; always dismiss `退出登录？` with `再想想` unless testing logout.
- `上报问题` opens a redacted preview dialog; never paste real credentials or location into a report artifact.
- The version line contains the build date; assert the `v<versionName>` prefix, not a fixed date.
