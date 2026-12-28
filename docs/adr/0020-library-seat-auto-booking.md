# 图书馆座位：18:00 自动预约的编排、账本、写适配器与通知

> Refs #107（阶段 2，2026-12-28）。本 ADR 记录阶段 2 的自动预约边界与关键决策；阶段 1 模块与超星会话见 [ADR-0019](0019-library-seat-core-module-and-chaoxing-session.md)。

## 背景

阶段 1 只做到 App 内超星登录、只读余座、偏好设置与选座分段预览。阶段 2 要落地每天 18:00 的自动预约：查询实时余座、按规则选座拆段、逐段提交、提交结果核验、按日账本、幂等重入、部分成功保留、通知与今日结果展示。写操作（提交预约）非幂等，传输失败或超时必须先核验服务端状态，绝不能直接重提。

## 决定

### 1. 编排收进核心深模块 `DefaultSeatAutomation`

`SeatAutomation.runBooking(now)` 的唯一真实实现在 `:core-seat`：读最新偏好 → 校验 → 读目标日账本 → 18:00–18:03 限定窗口内秒级重试查余座（截止时刻由注入时钟控制）→ `SeatPlanner.plan` → 逐段提交 → 按结果更新账本并通知。

- 目标日 = 运行日次日；非 18:00 附近误触发也按传入的 `now` 正常处理，由账本幂等兜底。
- 开关关闭只返回 `Disabled`，不查询、不提交、不通知；偏好或账本损坏停止自动写操作并作为 `NeedsHuman` + 高优通知。
- 写结果显式分类：`Ok`（写 `reserveId` 与已预约，并用预约列表核验补 `reserveId`）、`TransportFailed`（先查列表核验：已存在→已预约；确认不存在且提交次数 < 2 → 本轮补提一次；否则标记失败；无法确认→ `RESERVED_UNVERIFIED` 待核验并高优通知）、`BusinessError`（座位被占仅在尚未有任何成功段时按候选顺序换座重算；已有成功段不换座、保持部分成功并记录失败原因；规则/上限拒绝停止继续提交）、`SessionExpired`（高优提示重新登录，保留已成功段，本轮剩余段留待重入）、`NeedsHuman`（验证码/风控/异常页立即停止本轮，保留已成功段并高优告警）。
- 幂等：已成功段不再提交；待核验段先核验；所有段终态后账本 `completed=true`，同一目标日再调用直接返回账本结果，不重复查询/提交/通知。
- `advanceAttendance(now)` 阶段 2 只返回 `Idle`，不发签到/签退请求，给阶段 3 留接缝。

### 2. 独立预约账本

- 存储端口 `SeatLedgerPort`，App 侧独立 `seat_ledger` SharedPreferences 文件（按目标日一个键），不挤进 `SignerConfig` / DataStore / `seat_preferences`。
- 账本保存目标日 `DayPlan`、每段状态与 `reserveId`、提交/核验尝试、未覆盖时段/原因与执行结果；显式 `schemaVersion=1`。
- 严格区分缺失（`Missing`）与损坏（`Corrupt`）：空内容、坏 JSON、未知版本、越界/未知枚举都算损坏；损坏时停止自动写操作、不覆盖原文件，并作为 `NeedsHuman` 通知。
- 只写结构化字段，不写 Cookie、口令、学号或完整响应。

### 3. 真实写适配器与契约

`:core-seat` 的 `ChaoxingSeatWriteAdapter` 实现 `SeatWritePort`：

- 提交前 GET 选座页 `https://office.chaoxing.com/front/apps/seat/select?id=<roomId>&day=<YYYY-MM-DD>&backLevel=2`，按页面内容判定提交格式；无法识别直接返回 `BusinessError`，不乱发请求，不盲试两种流程。
- 旧版（页面含 `token`）：GET `/data/apps/seat/submit?roomId=...&startTime=HH%3Amm&endTime=HH%3Amm&day=...&seatNum=...&token=...`，如有 `seatId`/`pageToken` 一并带上。
- 新版（页面含 `submit_enc` / `wyToken` / `deptIdEnc`）：POST `/data/apps/seat/submit` 表单；字段按键名字母序，每个写成 `[key=value]` 直接拼接，最后拼 `[salt]`（盐取页面隐藏域 `submit_enc`），整体取 MD5 小写 hex；例如 `enc = md5("[captcha=][day=2026-12-29]...[wyToken=…][<salt>]")`，参与字段 `captcha,day,deptIdEnc,endTime,roomId,seatNum,startTime,wyToken`。Referer 为对应选座页。
- 成功响应真实形状为 `{"success":true,"data":{"seatReserve":{"id":...}}}`，`reserveId` 优先取 `data.seatReserve.id`（保留旧兼容路径）；`success:true` 但没有 id 时仍返回 `Ok(null)`，交给预约列表核验补全，不误判失败。
- 响应按传输失败 / 会话过期 / 验证码风控 / 业务拒绝显式分类；样本单测使用脱敏 fixture。
- 预约列表查询在只读适配器：GET `/data/apps/seat/reservelist?indexId=0&pageSize=100&type=-1`，解析 `data.reserveList`（宽松解析，缺字段条目归为无法确认）。
- 取消先实现（GET `/data/apps/seat/cancel?id=<reserveId>`，不在 UI 暴露）；`checkIn` / `checkOut` 阶段 2 显式返回 `NOT_IMPLEMENTED`，绝不发错请求。

### 3.5 到点任务（签到 / 签退）提前接通调度

阶段 2 先把「到点任务」的调度骨架接上，阶段 3 只补签到 / 签退业务接口与页面状态：

- 核心纯逻辑 `SeatAttendancePlanner`（`:core-seat`）：由已预约段（`status == RESERVED`）推导连续组——同日期、同阅览室、同座位且首尾相接的段合并为一个签到组，只在组首排一次签到、组尾排一次签退；签到窗口为组首开始前后 20 分钟，签退窗口为组尾结束前后 20 分钟（支持跨日 0 点 / 24 点）；已签到 / 已签退 / 失败 / 错过等终态不重复排；所有时间由传入的 `now` 计算。
- 账本 `SeatLedgerRecord.attendance`（可选列表，旧账本缺省为空）持久化每个连续组的签到 / 签退状态；调度只读账本，不写账本、不提交预约。
- App 调度复用现有精确闹钟与 `ProbeAlarmReceiver` → `ProbeForegroundService` 串行壳层：新增座位到点模式 `seat_attendance` 与 requestCode 2302（下一次到点动作）/ 2303（开机补跑），避开 2300/2301 及既有段；不新增接收器 / 服务 / 权限。无精确闹钟权限沿用现有降级与页面提示。
- `SeatRuntime.syncAttendanceSchedule` 读取今天 ±1 天账本，调用核心 `SeatAttendancePlanner.nextAction` 排下一次精确闹钟与 WorkManager 兜底（`SeatAttendanceFallbackWorker`），没有待执行动作或账本损坏时取消 2302/2303 与到点兜底（不碰 18:00 预约闹钟）；预约成功（含部分成功）、App 回前台 / 页面进出、开机后都会对齐；开机窗口已开放时只排 2303 补跑闹钟，不直接拉起服务。
- 到点闹钟拉起前台服务的新座位签到模式，服务只调用 `SeatAutomation.advanceAttendance(now)`；阶段 2 该入口返回 `Idle` 且 `SeatWritePort.checkIn/checkOut` 仍为 `NOT_IMPLEMENTED`，不发签到 / 签退请求，阶段 3 接通后自动生效。

### 4. 通知与今日结果

- 核心定义小端口 `SeatNotifier.notify(SeatNotification)`，编排决定文案与分类：全部成功走 `QUIET_RESULT`（映射现有 `SIGN_RESULT` 安静渠道）；部分成功 / 未覆盖 / 没抢到 / 待核验 / 登录过期 / 风控 / 查询失败 / 账本或偏好损坏走 `HIGH_ALERT`（映射现有 `GUARD_ACTION` 高优渠道）。
- 通知文案由核心拼好：日期、座位号（保留前导零）、成功段、未覆盖段与下一步动作；不新增通知渠道与目录条目，Android 适配层只做渠道 / ID / 深链映射。
- `SeatDesk.loadTodayResult()` 读取今天或明天目标日里最近更新的账本记录，返回 `Missing / Present / Corrupt`；`SeatScreen` 展示计划日期、选座、每段状态与原因、未覆盖时段和待核验提示。

### 5. 调度与 Android 接入

- 新增座位模式 `seat_booking` 复用 `ProbeAlarmReceiver` → `ProbeForegroundService` 串行队列、唤醒锁与前台通知；服务内只调用 `SeatRuntime.runScheduledBooking`（深模块），不写业务规则。
- 精确闹钟 requestCode 从 2300 起（2300 每日 18:00，2301 窗口内开机补跑），避开探活 2001/2002、课表 2100+、晚打卡 2200+；无精确闹钟权限时降级并留痕，页面显式提示，WorkManager 18:01 兜底 + 开机重排。
- 座位调度独立于课堂自动值守总开关与晚打卡开关；App 回前台与设置变更时重排 / 取消闹钟与兜底任务。
- App 侧装配集中在 `SeatRuntime`：页面、服务、开机、Worker 都从同一处取 `SeatDesk` / `SeatAutomation`。

## Considered Options

- **把编排放进前台服务或页面**：会复制规则、难以用假端口测幂等与超时核验；不采纳。
- **把账本塞进 DataStore / SignerConfig**：会与校园主配置耦合、损坏时波及主配置；不采纳。
- **传输失败后直接重提**：写操作非幂等会制造重复预约；不采纳，必须先核验预约列表。
- **新建座位通知渠道 / 目录条目**：规格要求首期复用现有安静 / 高优渠道；不采纳。

## 边界与后果

- 阶段 3 的自动签到 / 签退继续走 `SeatAutomation.advanceAttendance` 与 `SeatWritePort.checkIn/checkOut`，不需要改调度壳层；签到/签退接口路径与窗口方向仍待真机实测回填。
- 真实超星提交页字段（旧/新版本差异、`seatId`/`pageToken`、签名参与字段）以脱敏样本锁住当前契约，真机提交由 Engineering Lead / 主人验收时校正。
- 取消接口契约先按公开路径实现且不在 UI 暴露，真机再复核。
