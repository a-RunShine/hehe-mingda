# Onboarding and login gate

First run shows the welcome and notice screen: the user must tick the agreement checkbox before `登录账号` becomes usable. Choosing it opens the login page (`欢迎回来`), where submitting with empty fields shows `请输入账号和密码`, and submitting a filled account with an empty password shows `请输入密码`. A verified login is the gate to the three-tab shell.

## Sub-features

- `onboard-notice` shows the 使用须知 / 免责声明 / 数据存储与隐私 copy and the agreement checkbox.
- `onboard-gate` keeps `登录账号` disabled until the agreement checkbox is ticked.
- `onboard-to-login` opens the login page with `欢迎回来`, `账号`, `密码` and `登录`.
- `login-empty-validation` rejects empty account and password with `请输入账号和密码`, and an account with no password with `请输入密码`.
- `login-reopen` reopens the login page from `我的 → 教务账号 → 重新验证密码（去登录）`; `教务账号` itself opens the `账号状态` page.
- `onboard-reopen` reopens the notice from `我的 → 关于 → 重新阅读使用须知`.

## How to get to it (user POV)

- Launch on a cleared install: the first screen is `欢迎使用`.
- Tick the checkbox row `我已阅读并同意《使用须知》、《免责声明》与《数据存储与隐私》说明`, then choose `登录账号`.
- After login, reopen the login page via `我的 → 教务账号 → 重新验证密码（去登录）`; reopen the notice via `我的 → 关于 → 重新阅读使用须知`.

## Driving it with control-mingda

Preconditions:

- A launched run whose `doctor` prints only `[OK]` (see `SKILL.md`); the app is on the fresh-install onboarding screen (`欢迎使用`).

- **Observe first-run notice.** Run `control-mingda wait --run-id "$RUN_ID" --text "欢迎使用"` and `control-mingda snapshot --run-id "$RUN_ID" --label "onboarding-start"`. UI XML shows `欢迎使用`, `使用须知`, `免责声明`, the agreement text and `登录账号`.
- **Tick agreement.** Run `control-mingda tap --run-id "$RUN_ID" --class android.widget.CheckBox`, then `control-mingda find --run-id "$RUN_ID" --class android.widget.CheckBox`. The checkbox reports `checked="true"` and `登录账号` becomes tappable.
- **Open login page.** Run `control-mingda tap --run-id "$RUN_ID" --text "登录账号" --exact` and `control-mingda wait --run-id "$RUN_ID" --text "欢迎回来"`. Login shows `欢迎回来`, `登录后同步你的课表`, fields `账号` and `密码`, and `登录`.
- **Submit empty form.** Run `control-mingda tap --run-id "$RUN_ID" --text "登录" --exact` and `control-mingda wait --run-id "$RUN_ID" --text "请输入账号和密码"`; the validation copy appears under the fields.
- **Fill account only and submit.** Run `control-mingda type --run-id "$RUN_ID" --label "账号" --value "20230001"`, `control-mingda back --run-id "$RUN_ID"`, `control-mingda tap --run-id "$RUN_ID" --text "登录" --exact`, and `control-mingda wait --run-id "$RUN_ID" --text "请输入密码"`; the validation copy changes to `请输入密码`.
- **Capture proof.** Run `control-mingda snapshot --run-id "$RUN_ID" --label "login-validation"`. The `.xml` and `.png` show `欢迎回来`, the filled account and `请输入密码`.
- **Continue past login (requires credentials).** Enter a real test account and password, choose `登录`, and wait for the three-tab shell (`首页` / `课表` / `我的`). Without credentials this path is skipped, not passed; record the attempted command and missing account. The debug demo fixture never proves real login.

## Gotchas

- The checkbox has no text or content-desc; tap by `--class android.widget.CheckBox`, not by the agreement sentence.
- `launch` runs `pm clear com.hehe.mingda.debug`, so every fresh run shows `欢迎使用`.
- Real login talks to the school CAS/教务 systems; never commit credentials or assert real-account success in automated proof.
- Dismiss the software keyboard with `control-mingda back --run-id "$RUN_ID"` before tapping `登录`, and always pass `--exact` so other copy containing `登录` is not matched.
- Cold-start splash and login reveal can delay controls by about a second; wait for target text instead of tapping immediately.
