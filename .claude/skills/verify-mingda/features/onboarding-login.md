# Onboarding and login gate

First run shows the welcome and notice screen: the user must tick the agreement checkbox before the `登录账号` button becomes usable. Choosing it opens the login page (`欢迎回来`), where submitting with empty fields shows `请输入账号和密码`, and submitting a filled account with an empty password shows `请输入密码`. A verified login is the gate to the three-tab shell.

## Sub-features

- `onboard-notice` shows the 使用须知 / 免责声明 / 数据存储与隐私 copy and the agreement checkbox.
- `onboard-gate` keeps `登录账号` disabled until the agreement checkbox is ticked.
- `onboard-to-login` opens the login page with `欢迎回来`, `账号`, `密码` and `登录`.
- `login-empty-validation` rejects empty account and password with `请输入账号和密码` and an account with no password with `请输入密码`.
- `login-reopen` reopens the login page from `我的 → 教务账号` after a verified login.
- `onboard-reopen` reopens the notice from `我的 → 关于 → 重新阅读使用须知`.

## How to get to it (user POV)

- Launch the app on a cleared/fresh install: the first screen is `欢迎使用`.
- Tick the checkbox row `我已阅读并同意《使用须知》、《免责声明》与《数据存储与隐私》说明`, then choose `登录账号`.
- After login, go to bottom tab `我的` → `教务账号` to reopen the login page; or `我的` → `关于` → `重新阅读使用须知` to review the notice.

## Driving it with control-mingda

Preconditions:

- `control-mingda doctor --run-id "$RUN_ID"` prints only `[OK]`.
- The app is on the fresh-install onboarding screen (`欢迎使用`).

- **Observe first-run notice.** Dump the fresh screen. Run `control-mingda wait --run-id "$RUN_ID" --text "欢迎使用"` and `control-mingda snapshot --run-id "$RUN_ID" --label "onboarding-start"`. The UI XML shows `欢迎使用`, `使用须知`, `免责声明`, the agreement text and `登录账号`; the screenshot shows the welcome screen.
- **Tick agreement.** Tick the checkbox. Run `control-mingda tap --run-id "$RUN_ID" --class android.widget.CheckBox`. Run `control-mingda find --run-id "$RUN_ID" --class android.widget.CheckBox`. The checkbox node reports `checked="true"` and `登录账号` becomes tappable.
- **Open login page.** Choose `登录账号`. Run `control-mingda tap --run-id "$RUN_ID" --text "登录账号" --exact` and `control-mingda wait --run-id "$RUN_ID" --text "欢迎回来"`. The login screen shows `欢迎回来`, `登录后同步你的课表`, editable `账号` and `密码` fields, and `登录`.
- **Submit empty form.** Choose `登录`. Run `control-mingda tap --run-id "$RUN_ID" --text "登录" --exact` and `control-mingda wait --run-id "$RUN_ID" --text "请输入账号和密码"`. The validation copy appears under the fields.
- **Fill account only and submit.** Type a fake account, dismiss the keyboard, choose `登录`. Run `control-mingda type --run-id "$RUN_ID" --label "账号" --value "20230001"`, `control-mingda back --run-id "$RUN_ID"`, `control-mingda tap --run-id "$RUN_ID" --text "登录" --exact`, and `control-mingda wait --run-id "$RUN_ID" --text "请输入密码"`. The validation copy changes to `请输入密码`.
- **Capture proof.** Save the current screen. Run `control-mingda snapshot --run-id "$RUN_ID" --label "login-validation"`. `artifacts/verify-mingda/$RUN_ID/login-validation.xml` and `.png` show the login page with `欢迎回来`, the filled account and `请输入密码`.
- **Continue past login (requires credentials).** Enter a real test account and password, choose `登录`, and wait for the three-tab shell (`首页` / `课表` / `我的`). Without valid credentials this path is skipped, not passed; record the attempted command and the missing test account.

## Gotchas

- The agreement checkbox has no text or content-desc of its own; tap it by `--class android.widget.CheckBox`, not by the agreement sentence.
- The fresh-install gate means a new emulator install always shows `欢迎使用`, not the home screen. `launch` runs `pm clear com.hehe.mingda.debug` each time.
- Real login talks to the school's CAS/教务 systems. Never commit credentials or assert success against a real account in automated proof; use only validation copy or a locally provided test account.
- After typing, the software keyboard can cover `登录`; run `control-mingda back` first to dismiss it, then tap `登录`. Pressing back on the keyboard closes the keyboard rather than leaving the app.
- `登录` exists only once as an exact text on the idle login page; always pass `--exact` so other copy containing `登录` is not matched.
- The cold-start splash and login reveal can delay controls by about a second; always wait for the target text instead of tapping immediately.
- `launch` writes `launch.log` and `launch-ui.xml` into evidence; cleanup must keep `artifacts/verify-mingda/$RUN_ID/` intact.
