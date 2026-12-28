# 图书馆座位：独立纯 JVM 模块、深模块接缝与超星独立会话

> Refs #107（阶段 1，2026-12-28）。本 ADR 记录图书馆座位第一阶段的新模块边界与超星会话决策。

## 背景

学校图书馆座位每天 18:00 开放次日预约，单次最多 6 小时、同一天最多同时 4 段，并要求在每段前后 20 分钟弹性窗口内签到 / 签退。Issue #107 把功能分三阶段交付：阶段 1 是 App 内超星登录会话、只读余座、偏好设置与选座分段预览；阶段 2 是 18:00 自动预约；阶段 3 是自动签到 / 签退。

既有校园会话只有 `CampusSite` 四站枚举（`KTKQ / GYGLXT / JWXT / NATIVE_GATEWAY`）与严格 6 个认证 Cookie 名单（ADR-0012）。超星（`office.chaoxing.com`）是另一套第三方站点，把它塞进四站枚举或现有 Cookie 名单会破坏「清哪个站点」的边界；页面若自己拼「查余座 → 选座 → 拆段 → 状态转换」，规则会散落成多个浅模块。

## 决定

### 1. 新增纯 JVM 模块 `:core-seat`

`:core-seat` 零 Android 依赖、不依赖 `:core-signer`，承接：规则常量、座位 / 偏好 / 预约段 / 签到状态模型、选座分段纯函数、超星只读响应解析、超星 Cookie 白名单与清理、偏好编解码与 `SeatDesk` 深模块。`settings.gradle.kts`、`scripts/check_all.py --gradle`、CI 与模块边界守门同步接入。

### 2. 对外只暴露少数深模块接口

- `SeatDesk`：页面唯一跨的接口。`loadPreferences / savePreferences / resetPreferences / checkSession / signOutChaoxing / previewPlan / loginEntryUrl / nextOpeningHint`。一次 `previewPlan()` 完成「读偏好 → 校验 → 确认会话 → 只读查余座 → 选座分段」，返回可渲染的 `SeatPreviewResult`；页面不再自己串步骤或重算规则。
- `SeatPlanner.plan`：纯函数选座分段的深接口（内部拆分 `splitIntoReservations` / `uncoveredWithin` 不对外）。
- `SeatAutomation`：阶段 2 / 3 的编排接缝（`runBooking` / `advanceAttendance`），阶段 1 只定义接口与结果形状，不实现写操作。
- 端口从构造参数注入：`SeatPreferencesPort`（独立存储）、`SeatReadPort`（只读座位接口）、`SeatWritePort`（阶段 2 写接口）、`ChaoxingSessionPort`（Cookie 容器）、`SeatHttpGet`（只读 HTTP 传输）与时钟。每个端口只有真实适配器（App 侧 `SharedPreferencesSeatPort` / `AndroidChaoxingCookieJar` / `AndroidSeatHttpGet`，核心 `ChaoxingSeatReadAdapter` / `ChaoxingSession`）与测试假实现。

### 3. 超星会话独立于 `CampusSite`

超星 Cookie 作用域、白名单与清理计划单独定义在 `ChaoxingCookies` / `ChaoxingSession`，不加入 `CampusSite`，不改动 `AuthSessionCookies` 的 6 个名字，不调用 `removeAllCookies()`。退出登录 / 换号时只按超星白名单在超星 host 上写过期头；登录成功以「实际能请求座位接口」为准，持久化靠 `CookieManager.flush()`，不把 Cookie 值写入日志或偏好文件。

### 4. 阶段 1 只读

只读适配器只发 GET（`/data/apps/seat/getusedtimes?roomId=...&seatNum=...&day=YYYY-MM-DD`），解析边界宽松容错；不提供提交预约、取消、签到、签退的 UI 或调用。写接口只在 `SeatWritePort` / `SeatAutomation` 留清晰边界。`getusedseatnums` 与 `room/info` 是 POST 且阶段 1 不用；`seatgrid` 返回座位布局（`data.seatDatas`）而不是某日占用状态，已移除该回退。

### 5. 偏好独立存储、严格区分缺失与损坏

偏好存于独立 `seat_preferences` 文件（`SharedPreferencesSeatPort`），schema 版本显式；缺失返回 `Missing` 用默认值，损坏返回 `Corrupt` 并由页面显式报错、提供用户确认后的重置，不静默回退。

## Considered Options

- **复用 `:core-clockin` 或把超星加入 `CampusSite`**：看似少一个模块，但两套规则与 Cookie 域会互相污染，且会改动现有 6 个 Cookie 名单；不采纳。
- **在 App 层串多个小对象（planner / parser / store / cleaner）**：实现直接，但调用方与测试都要知道每一步，规则容易散落到页面与适配器；不采纳，统一收进 `SeatDesk` 与注入端口。
- **阶段 1 一并实现自动预约与签到**：规格明确分三阶段，且写操作非幂等、接口契约需实测；阶段 1 只做只读与预览。

## 边界与后果

- 页面、闹钟与服务只调用 `SeatDesk` / `SeatAutomation` 接口；规则变更集中在 `:core-seat`。
- 纯 JVM 测试覆盖选座分段矩阵、偏好缺失 / 损坏、只读响应样本（脱敏）、会话状态判定与超星清理白名单；真实超星接口字段、真实登录与真机验收留给 Engineering Lead 按 `verify-mingda` 记录。
- 已知事实缺口：`office.chaoxing.com/data/apps/seat/...` 的具体路径与响应字段尚未在真机回填，解析器按多种常见形状宽松解析，验收时需以站点页面与真实响应校正。
