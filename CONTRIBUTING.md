# 参与贡献

欢迎提交 Issue 与 Pull Request 共同改进 **民大,Hehe**（`com.hehe.mingda`）。

## 可以做什么

- 提交 Issue：报告 Bug、附带复现步骤或脱敏后的日志、提出功能建议。
- 提交 Pull Request：修复 Bug、完善单元测试、优化界面或无障碍体验。
- Fork 后在 MIT 协议范围内自由修改与再分发。

## 安全底线

- **不要提交任何个人凭据或抓包原件**：包括真实学号、姓名、Cookie（`JSESSIONID` / `CASTGC`）、Token（`Bearer` / `appToken`）、TOTP 密钥、正式签名密钥（`.jks` / `.keystore`）或未脱敏的校园系统响应。
- 维护者对外部 PR 保留最终审阅与合入决定权。

## 本地构建与测试

需要 JDK 17、Android SDK、Gradle 8.11.1（工程不提交 wrapper jar）与 Python 3.12：

```bash
python -m pip install -r requirements.txt
python scripts/install_hooks.py
python scripts/check_all.py

gradle -p android :core-signer:test :core-campus:test :core-clockin:test :app:testDebugUnitTest
gradle -p android :app:assembleDebug
```

Debug APK 输出在 `android/app/build/outputs/apk/debug/app-debug.apk`。
