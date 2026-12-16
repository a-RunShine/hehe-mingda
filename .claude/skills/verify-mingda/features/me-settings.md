# Me and settings

The `我的` tab holds the identity header, three groups (`值守`, `数据`, `其他`) of settings rows and the bottom version line `民大,Hehe v<versionName> · <buildDate>`. Rows cover automatic duty, permission checks, test simulation with the debug failure injection section, building locations, account, timetable config, semester insight, logs, desktop widgets, appearance, about, and a debug-only pickup-code entry. Sub-pages open full screen and cover the bottom bar; the Android back key or the page's back control returns.

## Sub-features

- `me-identity` shows the account identity, connection pill (`已连接` / `已关闭` / `同步中`) and version line `民大,Hehe v0.1.5 · <buildDate>`.
- `me-duty` opens `自动值守` to control the master switch and allowed sign methods.
- `me-perms` opens `权限检查` with the three system permissions and their status.
- `me-sim` opens `测试模拟` with probe actions and the `签到失败注入（仅 debug）` section.
- `me-rooms` opens `教学楼位置` with unexpected and matched location sections and map picking.
- `me-account` opens `教务账号`; `me-timetable` opens `课表配置`; `me-insight` opens `学期洞察`; `me-log` opens `记录日志`.
- `me-widgets` opens the `桌面小组件` sheet with the four widget forms and add actions.
- `me-pickup` opens the debug-only `快递驿站` full-screen page with its debug badge.
- `me-appearance` opens `外观` with `浅色`, `深色`, `跟随系统`; selection marks `✓` and applies immediately.
- `me-about` opens `关于` with version, `检查更新`, `重新阅读使用须知`, `重新看功能引导`, `上报问题` and logout confirmation (`退出登录？`).

## How to get to it (user POV)

- After login, choose bottom tab `我的`.
- Tap any row: `自动值守`, `权限检查`, `测试模拟`, `教学楼位置`, `教务账号`, `课表配置`, `学期洞察`, `记录日志`, `桌面小组件`, `外观`, `关于`; debug builds also show `快递驿站` with value `仅调试包`.
- Inside `关于`, tap `重新阅读使用须知` to reopen the notice, `重新看功能引导` to replay the guide, `上报问题` to preview the redacted report, and `清除本机凭据并退出登录` to open the logout dialog.
- Press system back or the page's back control to leave a sub-page.

## Driving it with control-mingda

Preconditions:

- `control-mingda doctor --run-id "$RUN_ID"` prints only `[OK]`.
- A verified login has completed and the app is on the `我的` shell; a fresh cleared install cannot reach this tab, so those steps are skipped with the missing test account.

- **Open Me.** Tap bottom tab `我的`. Run `control-mingda tap --run-id "$RUN_ID" --text "我的" --exact` and `control-mingda snapshot --run-id "$RUN_ID" --label "me"`. UI shows group labels `值守` / `数据` / `其他`, rows `自动值守`, `权限检查`, `测试模拟`, `教学楼位置`, `教务账号`, `课表配置`, `学期洞察`, `记录日志`, `桌面小组件`, `快递驿站`, `外观`, `关于`, and the version line `民大,Hehe v0.1.5 · ...`.
- **Open appearance.** Tap `外观`, wait for `浅色` / `深色` / `跟随系统`, then choose one option. Run `control-mingda tap --run-id "$RUN_ID" --text "外观" --exact`, `control-mingda wait --run-id "$RUN_ID" --text "跟随系统"`, `control-mingda tap --run-id "$RUN_ID" --text "深色" --exact`, and `control-mingda snapshot --run-id "$RUN_ID" --label "me-appearance-dark"`. The chosen row shows `✓` and the screenshot turns dark; selecting `跟随系统` restores system-driven appearance.
- **Open test simulation and debug injection.** Tap `测试模拟`, wait for `签到失败注入（仅 debug）`, snapshot `me-sim`, then scroll or tap `注入失败 · 位置不在范围` (`control-mingda tap --run-id "$RUN_ID" --text "注入失败 · 位置不在范围"`). A toast reports the injection result and logcat `SWUN_ACCEPT` records `injected`.
- **Open about and check version.** Back to `我的`, tap `关于`, wait for `检查更新` and `重新阅读使用须知`, snapshot `me-about`. The `版本` row shows `v0.1.5`; the `课表` row shows the synced term or `未登录`.
- **Open pickup debug page.** Tap `快递驿站` and wait for its full-screen page; snapshot `me-pickup`. Its presence is debug-only.
- **Open widgets sheet.** Tap `桌面小组件` and wait for the four forms (`签到 · 小`, `签到 · 大`, `普通 · 小`, `普通 · 大`) plus `×` close; snapshot `me-widgets`. Close with `×` or back.
- **Logout confirmation.** In `关于`, tap `清除本机凭据并退出登录` and wait for `退出登录？` with `退出登录` / `再想想`. Choose `再想想` during verification unless testing logout; snapshot `me-logout-dialog`.

## Gotchas

- The `我的` tab only exists after verified login; on a fresh emulator this entire feature is skipped with the login precondition.
- `我的` can appear as both the bottom tab and page copy; use `--exact` and snapshot before tapping deep rows.
- `测试模拟`'s debug injection section only renders in debug builds; the release APK must not show `签到失败注入（仅 debug）`, `快递驿站`, or the injection actions.
- Tapping a row immediately pushes a full-screen sub-page and covers the bottom bar; use `control-mingda back` to return before tapping another `我的` row.
- `外观` selection writes persistent preferences; restore `跟随系统` after testing `深色`/`浅色`. Widget add actions request system pin dialogs and change home-screen state; use the preview and add path only when needed and restore.
- The `退出登录` action clears credentials and timetable cache and is destructive; always dismiss with `再想想` unless the feature under test is logout.
- `上报问题` opens a redacted preview dialog; never paste real credentials or location into a report artifact.
- The version line contains the build date from the day the APK was built; assert the `v0.1.5` part, not a fixed date.
