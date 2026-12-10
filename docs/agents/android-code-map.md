# Android 代码地图

这份文件只做**导航**：先看这里，再决定读哪个文件。`MainActivity.kt` 很大（约 4000 行），
不要一上来按行号硬读；先按下面的入口定位，再用 `rg` 搜符号。

## 晚打卡、校园只读与首页双值守（#348）

新功能**不再都从 `MainActivity` 找**。下面四个入口由 #348 的 S1–S4 按序落地；路径是事先
约定的位置，落地后以实际文件为准。术语边界以 `GLOSSARY.md` 为准（**晚打卡 / 晚打卡时段 /
晚打卡记录 / 校园会话 / 校园围栏**），守门见 `tests/test_android_glossary.py` 的
`late_term_problems`。

| 关心什么 | 先看 |
|---|---|
| 校园会话：四站点认证、瑞数预热、业务 token、签名、分域 Cookie 白名单 | `android/core-signer/.../signer/session/`（`DefaultCampusSession.kt`，S1）；守门：术语守门 + S1 新增的会话 JVM 契约测试 |
| 晚打卡：动态时段、提交点与**校园围栏**校验、账本、核验、异常处置 | `android/core-clockin/.../clockin/`（`DefaultLateCheckInDuty.kt`，S3）；守门：术语守门 + S3 新增的 `plan` / `run` 不变式测试 |
| 校园只读：空闲教室 / 校车 / 成绩 / 校历四态与新鲜度 | `android/core-campus/.../campus/`（`CampusReadouts.kt`，S2）；守门：术语守门 + S2 新增的四态 JVM 测试 |
| 首页双值守：两半卡独立、异常只进半卡、无轮播 | `android/core-clockin/.../clockin/home/`（`HomeDutyBoard.kt`，S4）；守门：术语守门 + S4 替换后的首页源码守门与对拍夹具 |

定位规则：先按上表进子系统，再进 `:app` 找适配器（WebView / 通知 / 定位 / 页面驱动）。
`MainActivity` 只负责装配与动作分发，新功能不应再在它里面新增业务分支。

## 位置判定与持久层

| 关心什么 | 先看 |
|---|---|
| 15 个内置楼栋/场馆、前缀与别名、内置楼栋原样提交原始 WGS-84 | `android/core-signer/.../signer/BuildingRegistry.kt` |
| 地点判定（唯一判定值 `RoomVerdict`）、手动绑定规则、整学期未匹配扫描 | `android/core-signer/.../signer/RoomRegistry.kt` |
| 配置里的 `manualBindings` 与 `roomVersion` | `android/core-signer/.../signer/SignerConfig.kt` |
| 地图选点基准面、旧纠偏值还原（#188） | `android/core-signer/.../signer/CampusMap.kt` |
| schema v1–v8 迁移、严格解码 | `android/app/.../data/SignerStateDtos.kt` |
| DataStore 落盘、损坏语义 | `android/app/.../data/DataStoreStateStore.kt` |
| 整学期课表缓存的路径、原子写与损坏语义（#185 起调用方只交 `Context`） | `android/app/.../data/SemesterCache.kt` |
| 地图选点保存、绑定粒度、只读地点清单（#207 起无确认写入） | `android/app/.../ui/PioneerUiLogic.kt` |
| 语义色板（唯一颜色来源、深浅两套值）与外观枚举 / 解析 | `android/app/.../ui/app/AppPalette.kt`、`Appearance.kt` |

## 首页、位置页与课程抽屉

| 关心什么 | 先看 |
|---|---|
| 首页统一警告投影（红/琥珀排序、0/1/≥2 槽） | `android/app/.../ui/app/HomeWarningProjector.kt` |
| 首页警告槽、清单、今日课表 | `android/app/.../ui/app/HomeScreen.kt` |
| 三页壳、底栏、清单层级（清单必须在 `BottomBar` 之后） | `android/app/.../ui/app/AppRoot.kt` |
| 诚实空态与失败文案 | `android/app/.../ui/app/HomeHonesty.kt` |
| 「教学楼位置」两段式投影 | `android/app/.../ui/BuildingLocationPage.kt` |
| 位置页正文（主界面与截图夹具共用） | `android/app/.../ui/app/BuildingLocationSubContent.kt` |
| 二级页壳与「我的」入口 | `android/app/.../ui/app/MeSubPage.kt`、`MeScreen.kt` |
| 课程进度抽屉与选点/改绑按钮 | `android/app/.../ui/app/CourseDrawers.kt` |
| 地图选点弹层与绑定粒度提示 | `android/app/.../ui/app/MapSheet.kt` |

## 弹窗系统

| 关心什么 | 先看 |
|---|---|
| 唯一控制器、排队、同对象更新 | `android/app/.../ui/app/popup/PopupController.kt` |
| 根部宿主、四变体绘制、返回键、焦点 | `android/app/.../ui/app/popup/PopupHost.kt` |
| 请求模型（对话框 / 浮动卡片 / 底部弹层 / 全屏页 / 聚光灯引导） | `android/app/.../ui/app/popup/PopupModel.kt` |
| 聚光灯层：挖洞遮罩、气泡、洞外吞点击、锚点等待 | `android/app/.../ui/app/popup/PopupSpotlight.kt` |
| 动效策略、令牌、神奇动画 | `android/app/.../ui/app/popup/PopupMotion.kt`、`PopupTokens.kt`、`PopupMorph.kt` |
| 轻提示 | `android/app/.../ui/app/popup/Snackbar.kt` |
| 弹窗源码契约 | `tests/test_android_popup_host.py`、`test_android_popup_migrations.py`、`test_android_popup_contract.py` |

## 快递驿站取件码（#11 / #12 / #13 / #14）

纯 Kotlin 核心在 `pickup/` 根目录（禁 `android.*`，见 `tests/test_android_pickup_core.py`），
Android 适配在 `pickup/platform/`，调试页 `PickupCodeScreen.kt` 例外。术语以 `GLOSSARY.md`
「快递取件」为准，架构见 `docs/adr/0017-pickup-code-identity-display.md`。

| 关心什么 | 先看 |
|---|---|
| 协调器（两态统计、合并只新增、清空复位投影） | `android/app/.../ui/app/pickup/PickupCoordinator.kt` |
| 上游唯一来源（地址/白名单/探测脚本/快照解析/稳定性） | `android/app/.../ui/app/pickup/PickupOfficialConfig.kt` |
| 共用文本规则（取件码/驿站/快递公司） | `android/app/.../ui/app/pickup/ParcelTextRules.kt` |
| 加密存储（`Dispatchers.IO`）、记录模型、端口 | `android/app/.../ui/app/pickup/ParcelFileStore.kt`、`ParcelRecord.kt`、`PickupPorts.kt` |
| 受控 WebView 桥（投影/同步/跨域裁剪/渲染进程退出） | `android/app/.../ui/app/pickup/platform/TaobaoIdentityWebBridge.kt` |
| 聚合页、大码页、平台小件 | `android/app/.../ui/app/pickup/platform/PickupHubScreen.kt`、`PickupBarcodeZoom.kt`、`PickupPlatformUi.kt` |
| 分享入口富文本读取（`getCharSequenceExtra`） | `android/app/.../MainActivity.kt` 的 `applySharedText` |
| JVM 单测 | `android/app/src/test/.../ui/app/pickup/` |

## 功能引导

| 关心什么 | 先看 |
|---|---|
| 触发、完成条件、残留小字、重播（纯逻辑 + 会话 + 存储） | `android/app/.../ui/app/guide/`（`FunctionGuidePlanner.kt`、`FunctionGuideSession.kt`、`FunctionGuideStore.kt`） |
| 四步文案与可播放列表 | `android/app/.../ui/app/guide/GuideCatalog.kt` |
| 页面侧锚点注册（唯一修饰符） | `android/app/.../ui/app/guide/GuideAnchorRegistry.kt`、`Modifier.guideAnchor` |
| 收起事件语义（`guide_done` / `guide_closed`） | `android/app/.../ui/app/guide/GuideEvents.kt` |
| 引导契约守门 | `tests/test_android_popup_contract.py` |

## 主题与外观

| 关心什么 | 先看 |
|---|---|
| 语义色板、深浅两套值、冷启动 `splash*` | `android/app/.../ui/app/AppPalette.kt` |
| 外观三档解析、系统深浅位、存储字符串 | `android/app/.../ui/app/Appearance.kt` |
| 根部切换色板 / 窗口底色 / 系统栏图标 | `android/app/.../ui/app/AppThemeHost.kt`、`MainActivity.onCreate` |
| 「我的 → 外观」入口与三选一 | `android/app/.../ui/app/MeScreen.kt`、`MeSubPage.kt` |
| 冷启动渐变与走条 | `android/app/.../ui/app/ColdStart.kt` |
| 深浅资源（系统 splash / 窗口底色） | `res/values*/themes.xml`、`res/values*/colors.xml` |
| 颜色源码守门（字面量 / 品牌色 / 外观接线 / 参数槽） | `tests/test_android_color_module.py` |
| 对比度契约（正文 4.5、大色块 3，注入坏值会红） | `android/app/src/test/.../AppPaletteContractTest.kt` |

`isSystemInDarkTheme` 只允许出现在 `AppThemeHost.kt`；页面一律读 `AppColors` 语义名。

**新增颜色语义前先看参数槽余量**：`Color` 在 JVM 上每个占 2 槽，`AppPalette` 的构造器已经接近
255 槽上限（顶到后编译通过、类加载才炸 `ClassFormatError`）。余量不够时写成派生属性
（参考 `AppPalette.now`）或把一族字段收成子色板，不要继续加构造参数。

## 签到失败提醒

| 关心什么 | 先看 |
|---|---|
| 六类失败事实、生命周期、幂等合并 | `android/core-signer/.../signer/SignFailure.kt` |
| 六类失败统一记录接缝 | `android/core-signer/.../signer/ActivitySignExecutor.kt` 的 `recordFailure` / `recordRoomFailure` |
| 首页红卡、单条 / 列表投影 | `android/app/.../ui/app/SignFailureProjector.kt` |
| 红卡、浮窗、列表插入动画 | `android/app/.../ui/app/SignFailureCard.kt`、`SignFailurePopup.kt`、`SignFailureListDiff.kt` |
| 一天合并通知、前后台、深链 | `android/app/.../notify/SignFailureNotification.kt` |
| 签到失败源码契约 | `tests/test_android_sign_failure_card.py`、`test_android_sign_failure_notification.py`、`test_android_sign_failure_contract.py` |

## 状态装配与动作

- `MainActivity.kt` 负责：`HomeState` 装配、`semesterUnmatchedLocations()`、深链/动作分发、配置保存。
- `android/core-signer/.../signer/LoginTransaction.kt` 负责登录落地事务的顺序与回滚（#186）；`MainActivity` 只消费 Committed / Failed / RolledBack / Unexpected。
- #348 起新增的三条线各有入口：会话在 `:core-signer` 的 `session` 包，只读工具在 `:core-campus`，
  晚打卡与首页投影在 `:core-clockin`；`MainActivity` 不再承接它们的状态与推算（见上一节）。
- 先搜 `dutyInput(`、`semesterUnmatchedLocations(`、`onHomeWarning(`、`onOpenRoomPicker(`，不要从头读。

## 窗口值守

| 关心什么 | 先看 |
|---|---|
| 窗口值守会话：预热心跳 → 轮询 → 续锁 → 收口（#211） | `android/core-signer/.../signer/WindowSession.kt` |
| 前台服务只做平台 adapter、会话返回后销毁 WebView | `android/app/.../probe/ProbeForegroundService.kt` 的 `runWindow` |

## 守门与对拍

| 关心什么 | 先看 |
|---|---|
| 22 个地图点位 / 15 预设 / 7 处不猜 | `tests/test_android_campus_map.py` |
| 首页警告槽、清单、15 + 7、术语 | `tests/test_android_honest_home.py`、`tests/test_android_glossary.py` |
| 位置判定、迁移、签到编排 | `android/core-signer/src/test/.../BuildingLocationEngineTest.kt`、`AttendanceOrchestrationTest.kt`、`android/app/src/test/.../DataStoreStateStoreTest.kt` |
| 截图夹具与真机/模拟器对拍 | `android/app/src/androidTest/.../parity/ParityScreens.kt`、`VisualParityTest.kt` |
