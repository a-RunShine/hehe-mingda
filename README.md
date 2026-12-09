# 民大,Hehe

面向西南民族大学学生的课表、课堂值守、晚打卡与校园只读查询工具（Android）。

> 本项目为个人学习与校园效率辅助工具，非学校官方应用。所有课表、成绩、校车、校历及空闲教室数据均来自用户本人登录后的官方页面/接口。

## 主要功能

- **今日课表与课堂值守**：自动同步当日课表与可签时段，支持按教学楼校准坐标、手动输入坐标覆盖与窗口内看门狗自愈。
- **晚打卡**：独立的晚打卡时段查询、校园围栏校验与二次核验。
- **校园只读查询**：空闲教室、校车时刻、成绩查询、校历月历，均带本地持久化缓存与离线过期提示。
- **隐私与本机存储**：账号凭据使用 Android Keystore + Tink 加密保存在本机，不上传第三方服务器；问题上报默认脱敏且不包含定位坐标，由用户确认后手动提交。
- **应用内检查更新**：通过公开 Release 的 `latest.json` 检查新版本，不静默下载安装。

## 本地构建与测试

需要 JDK 17、Android SDK 与 Gradle 8.11.1：

```bash
# 运行四模块 JVM 单测
gradle -p android :core-signer:test :core-campus:test :core-clockin:test :app:testDebugUnitTest

# 构建 Debug APK
gradle -p android :app:assembleDebug
```

## 开源协议

本项目基于 [MIT License](LICENSE) 开源。
