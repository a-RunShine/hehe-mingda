# 参与方式

这个仓库只用来发布 Android App 的公开源码，**只接受 issue，不承诺合并 PR**。

## 可以做什么

- 提交 issue：报告 bug、描述复现步骤、提出使用中的问题。
- Fork 之后自行修改：MIT 许可证允许你复制、修改与再分发。

## 不做什么

- 不承诺审阅或合并外部 Pull Request。维护者可能直接关闭未经邀请的 PR。
- 不提供账号、Cookie、抓包样本或任何校园系统的登录凭据。

## 本地构建与测试

需要 JDK 17 与 Gradle 8.11.1（工程不提交 wrapper jar）。Python 3.12 用来跑源码结构守门。

```sh
python -m pip install -r requirements.txt
python -m pytest tests -q

gradle -p android :core-signer:test
gradle -p android :core-campus:test
gradle -p android :core-clockin:test
gradle -p android :app:testDebugUnitTest
gradle -p android :app:assembleDebug
```

debug APK 输出在 `android/app/build/outputs/apk/debug/app-debug.apk`。
