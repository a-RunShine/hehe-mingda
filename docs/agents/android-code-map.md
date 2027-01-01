# Android 代码地图

只做**导航**：先看这里再决定读哪个文件。`MainActivity.kt` 很大，不要按行号硬读；先按入口定位，再用 `rg` 搜符号。

## 晚打卡、校园只读与首页双值守

四个子系统各自成模块；术语边界见 `GLOSSARY.md`。

| 关心什么 | 先看 |
|---|---|
| 校园会话：四站点认证、瑞数预热、业务 token、签名、Cookie 白名单 | `android/core-signer/.../signer/session/`（`DefaultCampusSession.kt`）；`android/core-signer/src/test/.../CampusSessionTest.kt` |
| 晚打卡：动态时段、围栏校验、账本、核验、异常处置 | `android/core-clockin/.../clockin/`（`DefaultLateCheckInDuty.kt`）；`android/core-clockin/src/test/.../LateCheckInDutyTest.kt`、`tests/test_clockin_coordinate_boundary.py` |
| 校园只读：空教室 / 校车 / 成绩 / 校历 / 期末考试四态与新鲜度 | `android/core-campus/.../campus/`（`CampusReadouts.kt`、`jwxt/JwxtClient.kt`、`exams/`）；`android/core-campus/src/test/.../CampusReadoutsTest.kt`、`jwxt/`、`exams/` |
| 校园只读门面：复用会话、数据源装配与换号清理 | `android/app/.../data/CampusReadoutFacade.kt` |
| 期末考试查询：正方解析、排序倒计时与二级页 | `android/core-campus/.../campus/exams/`、`android/app/.../data/JwxtExamSource.kt`、`android/app/.../ui/campus/exams/ExamScheduleScreen.kt` |
| 首页双值守：两半卡独立、异常只进半卡、无轮播 | `android/core-clockin/.../clockin/home/`（`HomeDutyBoard.kt`）；`android/core-clockin/src/test/.../HomeDutyBoardTest.kt`、`tests/test_android_honest_home.py` |

先按上表进子系统，再进 `:app` 找适配器；`MainActivity` 只做装配与动作分发。

## 位置判定与持久层

| 关心什么 | 先看 |
|---|---|
| 15 个内置楼栋/场馆、前缀与别名、原始 WGS-84 | `android/core-signer/.../signer/BuildingRegistry.kt` |
| 唯一判定值 `RoomVerdict`、手动绑定、未匹配扫描 | `android/core-signer/.../signer/RoomRegistry.kt` |
| `manualBindings` 与 `roomVersion` | `android/core-signer/.../signer/SignerConfig.kt` |
| 地图选点基准面、旧纠偏值还原（#188） | `android/core-signer/.../signer/CampusMap.kt` |
| schema v1–v8 迁移、严格解码、DataStore 落盘 | `android/app/.../data/SignerStateDtos.kt`、`DataStoreStateStore.kt` |
| 整学期课表缓存（#185 起只交 `Context`） | `android/app/.../data/SemesterCache.kt` |
| 地图选点保存、绑定粒度、只读地点清单（#207） | `android/app/.../ui/PioneerUiLogic.kt` |
| 语义色板、外观枚举与解析 | `android/app/.../ui/app/AppPalette.kt`、`Appearance.kt` |

## 首页、位置页、课程抽屉与二级导航

| 关心什么 | 先看 |
|---|---|
| 首页警告投影、警告槽、今日课表、诚实空态 | `android/app/.../ui/app/HomeWarningProjector.kt`、`HomeScreen.kt`、`HomeHonesty.kt` |
| 三页壳、底栏、清单层级（清单在 `BottomBar` 后） | `android/app/.../ui/app/AppRoot.kt` |
| 教学楼位置页投影与正文 | `android/app/.../ui/BuildingLocationPage.kt`、`android/app/.../ui/app/BuildingLocationSubContent.kt` |
| 二级页壳、「我的」入口与账号状态投影 | `android/app/.../ui/app/MeSubPage.kt`、`MeScreen.kt`、`AccountStatusProjector.kt` |
| 「我的」入口投影（8 常用 / 2 高级排障 / 2 调试） | `android/app/.../ui/app/MeRowProjector.kt` |
| 自动值守配置（4 开关即时生效、仅调试节奏参数） | `android/app/.../ui/app/AutoGuardConfig.kt` |
| 二级页导航、共享顶栏与预测性返回（Shared Axis / 弹簧） | `android/app/.../ui/app/SecondaryNavModel.kt`、`SecondaryNavHost.kt`、`SecondaryBack.kt`、`Common.kt`（`SecondaryTopBar`）、`tests/test_android_retro_guardrails.py` |
| 导航动效、转场与课表切周动效 | `android/app/.../ui/app/NavMotion.kt`、`NavTransitions.kt`、`ScheduleWeekMotion.kt` |
| 课程进度抽屉、选点/改绑、地图选点弹层 | `android/app/.../ui/app/CourseDrawers.kt`、`MapSheet.kt` |

对应 JVM 单测：`android/app/src/test/kotlin/edu/swun/aci/app/ui/app/MeRowProjectorTest.kt`、`AccountStatusProjectorTest.kt`、`AutoGuardConfigTest.kt`、`SecondaryNavigationTest.kt`、`SecondaryBackContractTest.kt`、`NavMotionPolicyTest.kt`、`ScheduleWeekMotionTest.kt`。

## 图书馆座位（Issue #107 阶段 1–3）

纯 JVM 核心在 `android/core-seat/.../seat/`（禁 Android 依赖、不依赖 `:core-signer`，见 ADR-0019 / ADR-0020）。

| 关心什么 | 先看 |
|---|---|
| 偏好、选座分段、规则常量与模型 | `SeatPreferencesStore.kt`、`SeatPlanner.kt`、`SeatRules.kt`、`SeatModels.kt` |
| 五区注册表（1206 实测点位）、`SeatKey(roomId,seatNum)`、分区按日可用性与未知状态 | `SeatAreas.kt`、`SeatModels.kt`（`AreaDayAvailability` / `RoomDayReadResult`） |
| 今天找座（指定起点连续 / 全程优先 / 稍后空闲另列 / 未知不计空位）与明天预约（跨区全局有序候选 / 单座） | `SeatFiveAreaPlanner.kt`、`SeatDesk.kt`（`queryToday` / `planReservation` / `submitConfirmedPlan`）、`SeatFiveAreasTest.kt` |
| 整房批量只读 `room/info`（`groupedReservesMap`）与提交前整房复查 | `ChaoxingSeatReadAdapter.kt`、`SeatJsonParser.kt`（`parseRoomInfo`）、`SeatRuntime.kt`（`AndroidSeatHttpPost`） |
| 原生五区选座地图与全局顺位抽屉 / 首页快捷入口与已确认摘要 | `ui/seat/SeatScreen.kt`、`ui/seat/SeatMapView.kt`、`ui/app/HomeScreen.kt`（`HomeSeatEntry`）、`ui/app/SeatHomeSummary.kt` |
| 页面唯一接口 `SeatDesk`（偏好 / 预览 / 今日结果 / 签到状态投影） | `SeatDesk.kt`、`SeatScreen.kt`、`SeatRuntime.kt` |
| 18:00 自动预约编排（幂等、核验、部分成功、换座、通知分类） | `DefaultSeatAutomation.kt`、`SeatNotifications.kt`、`android/core-seat/src/test/kotlin/edu/swun/aci/seat/SeatAutomationTest.kt` |
| 预约账本（`seat_ledger`、schemaVersion、缺失 vs 损坏） | `SeatLedger.kt`、`SharedPreferencesSeatLedgerPort.kt`、`SeatLedgerTest.kt` |
| 只读适配器与预约列表核验（`getusedtimes` / `reservelist`） | `ChaoxingSeatReadAdapter.kt`、`SeatJsonParser.kt`、`ChaoxingSeatReadAdapterTest.kt` |
| 预约提交与签到 / 签退写适配器（选座页 token / 新版签名 POST / 取消 / `sign?id=` / `signback?id=`） | `ChaoxingSeatWriteAdapter.kt`、`AndroidSeatHttpTransport.kt`、`ChaoxingSeatWriteAdapterTest.kt` |
| 签到 / 签退编排（外观、签到状态机、签退只读观察、只读快照、核验、RetryLater、MISSED、手动 `checkInNow`、通知） | `OfficialSeatAttendance.kt`、`SeatCheckInEngine.kt`、`SeatCheckOutObserver.kt`、`SeatOfficialSnapshot.kt`、`DefaultSeatAutomation.kt`（`advanceAttendance` / `checkInNow`）、`SeatNotifications.kt`、`SeatAttendanceAutomationTest.kt` |
| 校方只读快照持久化（`seat_official_snapshot`，与 `seat_ledger` 分离） | `SharedPreferencesSeatOfficialSnapshotPort.kt`、`SeatOfficialSnapshot.kt` |
| 到点任务（签到 / 签退）纯逻辑、账本状态与页面投影 | `SeatAttendanceScheduler.kt`、`SeatLedger.kt`、`SeatAttendancePlannerTest.kt` |
| 座位到点调度（2302/2303、WorkManager 兜底、座位签到模式、RetryLater 重排、前台检查点） | `SeatAlarmPlanner.kt`、`SeatAttendanceFallbackWorker.kt`、`SeatRuntime.kt`（`reconcileAttendanceOnForeground` / `needsAttention`）、`SeatSchedulePolicyTest.kt` |
| 调度：18:00 精确闹钟、开机补跑、WorkManager 兜底、座位模式接入 | `SeatAlarmPlanner.kt`、`SeatBookingFallbackWorker.kt`、`ProbeForegroundService.kt`（`runSeatBooking`）、`ServiceRuntimeLogic.kt`、`SeatSchedulePolicyTest.kt` |
| 通知映射（复用安静 / 高优渠道与既有深链，不新增渠道） | `AndroidSeatNotifier.kt`、`NotificationHelper.kt`、`SeatSchedulePolicyTest.kt` |
| 对应守门 | `tests/test_android_seat_core.py`、`android/core-seat/src/test/kotlin/edu/swun/aci/seat/`、`android/app/src/test/kotlin/edu/swun/aci/app/seat/` |

## 校园一卡通（只读、付款码与自定义卡面）

| 关心什么 | 先看 |
|---|---|
| 余额 / 流水 / 菜单 / 付款码解析与卡面模型 | `android/core-campus/.../campus/ecard/`（`EcardReader.kt`、`EcardModels.kt`、`EcardBalanceHtmlParser.kt`、`EcardBillParser.kt`、`EcardMenuParser.kt`、`EcardPaymentCodeParser.kt`、`EcardCardFace.kt`、`EcardSource.kt`） |
| 原生页面、付款码翻面、选卡面与本地存储 | `android/app/.../ui/campus/ecard/EcardScreen.kt`、`EcardFacePickerScreen.kt`、`EcardPaymentCodeScreen.kt`、`EcardCardFaceStore.kt` |
| 受控 WebView 桥与规格说明 | `android/app/.../web/EcardWebBridge.kt`、`docs/specs/ecard-readonly-v1.md` |
| 对应 JVM 单测 | `android/core-campus/src/test/.../ecard/EcardParsersTest.kt`、`EcardPaymentCodeTest.kt`、`EcardCardFaceTest.kt`、`EcardReaderTest.kt`、`android/app/src/test/.../ecard/EcardFormatTest.kt`、`android/app/src/test/.../web/EcardWebBridgeProfileTest.kt` |

## 弹窗系统

| 关心什么 | 先看 |
|---|---|
| 唯一控制器、排队、同对象更新 | `android/app/.../ui/app/popup/PopupController.kt` |
| 根部宿主、变体绘制、返回键、焦点 | `android/app/.../ui/app/popup/PopupHost.kt` |
| 请求模型（对话框 / 浮动卡片 / 底部弹层 / 全屏页 / 聚光灯引导） | `android/app/.../ui/app/popup/PopupModel.kt` |
| 聚光灯层：挖洞遮罩、气泡、洞外吞点击、锚点等待 | `android/app/.../ui/app/popup/PopupSpotlight.kt` |
| 动效策略、令牌、神奇动画、轻提示 | `android/app/.../ui/app/popup/PopupMotion.kt`、`PopupTokens.kt`、`PopupMorph.kt`、`Snackbar.kt` |
| 弹窗源码契约 | `tests/test_android_popup_host.py`、`tests/test_android_popup_migrations.py`、`tests/test_android_popup_contract.py` |

## 快递驿站取件码

纯 Kotlin 核心在 `pickup/` 根目录（禁 `android.*`，见 `tests/test_android_pickup_core.py`），适配在 `pickup/platform/`，调试页 `PickupCodeScreen.kt` 例外；架构见 `docs/adr/0017-pickup-code-identity-display.md`。

| 关心什么 | 先看 |
|---|---|
| 协调器、上游配置、文本规则、加密存储与模型 | `android/app/.../ui/app/pickup/PickupCoordinator.kt`、`PickupOfficialConfig.kt`、`ParcelTextRules.kt`、`ParcelFileStore.kt`、`ParcelRecord.kt` |
| 受控 WebView 桥、聚合页、大码页、平台小件 | `android/app/.../ui/app/pickup/platform/TaobaoIdentityWebBridge.kt`、`PickupHubScreen.kt`、`PickupBarcodeZoom.kt` |
| 分享入口富文本读取（`getCharSequenceExtra`） | `android/app/.../MainActivity.kt` 的 `applySharedText` |

## 图书馆座位（Issue #107 阶段 1–3）

纯 JVM 核心在 `android/core-seat/`（禁 `android.*`，不依赖 `:core-signer`，见 `tests/test_android_module_boundaries.py`），App 侧只做适配与页面；架构见 `docs/adr/0019-library-seat-core-module-and-chaoxing-session.md`。

| 关心什么 | 先看 |
|---|---|
| 深模块接口：偏好读写、会话检查、一次调用出预览、登录入口、开放提示 | `android/core-seat/.../seat/SeatDesk.kt`（`SeatDesk` / `DefaultSeatDesk`） |
| 规则常量、座位号、学习时段、预约段 / 未覆盖 / 签到状态与弹性窗口 | `android/core-seat/.../seat/SeatRules.kt`、`SeatModels.kt` |
| 选座分段纯函数（全天同座优先 / 最长连续 / 不换座 / ≤6 小时 / 最多 4 段） | `android/core-seat/.../seat/SeatPlanner.kt`、`SeatPlannerTest.kt` |
| 超星只读接口地址（只调 `getusedtimes`）、响应宽松解析（含毫秒时间戳对）、会话状态四态 | `android/core-seat/.../seat/ChaoxingSeatReadAdapter.kt`、`SeatJsonParser.kt`、`SeatApi.kt` |
| 超星独立 Cookie 白名单与清理（不改 6 个认证 Cookie 名单、不 `removeAllCookies`） | `android/core-seat/.../seat/ChaoxingCookies.kt`、`ChaoxingCookieCleaner.kt`、`ChaoxingSession.kt` |
| 偏好独立存储与缺失 / 损坏编解码 | `android/core-seat/.../seat/SeatPreferencesStore.kt` |
| App 侧真实适配器与唯一装配点（SharedPreferences / CookieManager / HttpURLConnection / 时钟） | `android/app/.../seat/SeatRuntime.kt`、`SharedPreferencesSeatPort.kt`、`AndroidChaoxingCookieJar.kt` |
| 「我的 → 图书馆座位」页面与全屏超星登录页 | `android/app/.../ui/seat/SeatScreen.kt`、`SeatLoginWebPage.kt` |
| 入口投影与退出 / 换号清理 | `MeRowProjector.kt`（`SEAT`）、`MeSubPage.kt`（`MeSub.SEAT`）、`MainActivity.kt` 的 `applySessionHygiene` / `clearScoreAndNativeSessionForAccountChange` |
| 写端口与编排接缝（预约 / 取消 / 签到 / 签退 / `advanceAttendance`） | `SeatApi.kt` 的 `SeatWritePort` / `SeatAutomation`、`DefaultSeatAutomation.kt`、`ChaoxingSeatWriteAdapter.kt` |
| 页面签到 / 签退状态行与下一次动作提示 | `SeatDesk.kt`（`loadAttendanceStatus`）、`SeatAttendanceScheduler.kt`（`project`）、`SeatScreen.kt` |
| 对应单测 | `android/core-seat/src/test/.../SeatPlannerTest.kt`、`SeatDeskTest.kt`、`SeatJsonParserTest.kt`、`ChaoxingCookieCleanerTest.kt`、`SeatPreferencesStoreTest.kt`、`ChaoxingSeatReadAdapterTest.kt`、`SeatAttendancePlannerTest.kt`、`SeatAttendanceAutomationTest.kt`、`ChaoxingSeatWriteAdapterTest.kt`；`android/app/src/test/.../MeRowProjectorTest.kt`、`SeatSchedulePolicyTest.kt` |

## 功能引导、主题与外观

| 关心什么 | 先看 |
|---|---|
| 引导触发、完成条件、残留小字、重播 | `android/app/.../ui/app/guide/`（`FunctionGuidePlanner.kt`、`FunctionGuideSession.kt`、`FunctionGuideStore.kt`） |
| 四步文案与可播放列表、锚点注册、收起事件 | `android/app/.../ui/app/guide/GuideCatalog.kt`、`GuideAnchorRegistry.kt`、`GuideEvents.kt` |
| 引导契约守门 | `tests/test_android_popup_contract.py` |
| 语义色板、深浅两套值、冷启动 `splash*` | `android/app/.../ui/app/AppPalette.kt` |
| 外观三档解析、系统深浅位、存储字符串 | `android/app/.../ui/app/Appearance.kt` |
| 根部切换色板 / 窗口底色 / 系统栏图标 | `android/app/.../ui/app/AppThemeHost.kt`、`MainActivity.onCreate` |
| 「我的 → 外观」入口与三选一 | `android/app/.../ui/app/MeScreen.kt`、`MeSubPage.kt` |
| 冷启动渐变与走条、深浅资源 | `android/app/.../ui/app/ColdStart.kt`、`res/values*/themes.xml` |
| 颜色与对比度守门（字面量、深色分支、参数槽上限） | `tests/test_android_color_module.py`、`android/app/src/test/.../AppPaletteContractTest.kt` |

## 签到失败提醒

| 关心什么 | 先看 |
|---|---|
| 六类失败事实、生命周期、幂等合并、统一记录接缝 | `android/core-signer/.../signer/SignFailure.kt`、`ActivitySignExecutor.kt` 的 `recordFailure` / `recordRoomFailure` |
| 首页红卡、浮窗、列表投影与动画 | `android/app/.../ui/app/SignFailureProjector.kt`、`SignFailureCard.kt`、`SignFailurePopup.kt`、`SignFailureListDiff.kt` |
| 一天合并通知、前后台、深链 | `android/app/.../notify/SignFailureNotification.kt` |
| 签到失败源码契约 | `tests/test_android_sign_failure_card.py`、`tests/test_android_sign_failure_notification.py`、`tests/test_android_sign_failure_contract.py` |

## 状态装配与窗口值守

- `MainActivity.kt`：`HomeState` 装配、`semesterUnmatchedLocations()`、深链/动作分发、配置保存；先搜 `dutyInput(`、`semesterUnmatchedLocations(`、`onHomeWarning(`、`onOpenRoomPicker(`。
- `android/core-signer/.../signer/LoginTransaction.kt`：登录落地事务顺序与回滚（#186）。
- `android/core-signer/.../signer/WindowSession.kt`：窗口值守会话（预热心跳 → 轮询 → 续锁 → 收口，`WindowSessionTest`）；`android/app/.../probe/ProbeForegroundService.kt` 的 `runWindow` 只做平台 adapter。

## 应用内更新

| 关心什么 | 先看 |
|---|---|
| 更新清单模型与解析、检查编排、下载与安装、APK 校验 | `android/app/.../update/UpdateManifest.kt`、`UpdateChecker.kt`、`InAppApkUpdater.kt`、`ApkUpdateVerifier.kt` |
| 发布清单生成脚本 | `scripts/release_manifest.py` |
| 对应单测 | `android/app/src/test/.../update/UpdateManifestParserTest.kt`、`ApkUpdateVerifierTest.kt`、`tests/test_android_version.py` |

## 守门与对拍

| 关心什么 | 先看 |
|---|---|
| 22 个地图点位 / buildings.js 与 `CampusMap.points`、`BuildingRegistry` 对拍 | `tests/test_shared_assets.py`、`android/core-signer/src/test/.../CampusMapTest.kt`、`BuildingDefaultSignContractTest.kt` |
| 首页警告槽、清单、15 + 7、未匹配扫描 | `tests/test_android_honest_home.py`、`tests/test_android_verdict_contract.py`、`android/core-signer/src/test/.../RoomScanContractTest.kt` |
| 位置判定、迁移、签到编排 | `android/core-signer/src/test/.../BuildingLocationEngineTest.kt`、`AttendanceOrchestrationTest.kt`、`android/app/src/test/.../DataStoreStateStoreTest.kt` |
| 截图夹具与真机/模拟器对拍 | `android/app/src/androidTest/.../parity/ParityScreens.kt`、`VisualParityTest.kt` |
