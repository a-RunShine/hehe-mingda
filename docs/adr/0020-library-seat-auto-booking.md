# 图书馆座位：18:00 自动预约与自动签到 / 签退的编排、账本、写适配器与通知

> Refs #107（阶段 2–3，2026-12-28）。本 ADR 记录阶段 2 的自动预约与阶段 3 的自动签到 / 签退边界与关键决策；阶段 1 模块与超星会话见 [ADR-0019](0019-library-seat-core-module-and-chaoxing-session.md)。

## 2026-12-29 修订：预约不是到场凭证（以下旧版到点写流程已被替代）

预约成功后回执立即可见。每笔已确认预约独立按日期、区域、座号、时段关联；同座相邻时段的不同官方预约号不能共用“已签到”，仅同一个非空预约号能合并；学校签到状态只从官方“我的预约”只读核验。没有在场或官方现场授权证据，不在前台、闹钟或 Worker 中自动提交签到/签退、不代扫。读者到馆按学习通提示办理，再刷新校方记录。设备上的 ±20 分钟是提醒估计，不是校方实时规则，不据此标记读者违约。预约/处理结果未知时不得据此重提或推断成功。不能唯一匹配、记录不完整、会话过期或出现验证时给出待核实/官方办理提示。18:00 开关只控制预约。

到馆助手由读者主动在对应馆区校准一次本机定位，另行授予后台精确定位权限。仅对有明确预约号且在本机预计提醒窗口内的有效预约注册短时系统围栏，按馆区隔离；离开窗口自动失效。围栏事件仅触发校方只读状态核验和一次提示，不提交签到/签退、位置不上传，不把 GPS 当作学校签到凭证。

此修订取代下文旧阶段 3 的自动签到/签退写入、过期即判错过、写回包即视为已签到等决策。旧文保留作历史背景，不能作为恢复自动写入的验收标准。

## 2026-12-31 修订：手动预约按时段追加

手动选择今天或明天的座位不再以“已有当日回执”为退出条件。页面先呈现当日预约的时间轴、校方状态与剩余可选时段，读者可以保留已有预约，独立选择另一个不重叠时段；首尾相接不算重叠。时间轴显示的是个人预约空档，不代表馆内一定有余座。每次必须重新查询余座并由读者确认，不自动填补间隔、不取消旧预约。

- 当日多笔保存于同一目标日账本；各段保留独立区域、座号、实际起止、官方预约号及履约记录。一次提交的回执只描述本次确认的段，不用当天的历史成功冒充新单。
- 查询与每次预约提交共用校方有效预约额度及时间重叠核对；本机成功或未核实记录保守占用额度，学校记录未知时停在只读查询，不把未知当作空档或可提交。规则仍受学校实际限制，不能承诺无限预约。
- 18:00 自动预约仍是独立偏好与运行入口；手动添加时段不触发自动提交或代签到，既有 12 月 29 日现场履约边界保持不变。

## 2027-01-01 修订：#116 自动签到与页面「立即签到」

图书馆座位的签到改回真实自动写入（取代 2026-12-29 修订中「不自动提交签到」的部分，仅限签到；签退、暂离、暂离回座仍保持只读观察与提醒，不代签）：

- 签到窗口 = 连续组组首开始前 20 分钟到开始后 20 分钟；窗口一开就尝试。先以校方只读预约列表确认「待履约」（0）才调用 `GET /data/apps/seat/sign?id=<reserveId>`，写后仍以校方列表核验，只有校方记录确认（学习中 / 暂离 / 被监督）才记「已签到」。不校验定位、不扫码。
- 服务端「还没到时间」或可重试的传输失败在窗口内按 60 秒间隔重试；窗口结束立即停止并记「已错过」，每个连续组每种终态只提醒一次。校内取消 / 记录不存在 / 已过期或已结束不再提交；会话过期、验证码风控与无法唯一核实记「待按校方提示」并高优提醒，保留窗口内恢复（重新登录后继续）与手动入口。
- 写成功但校方列表暂未更新记「签到结果待核验」，窗口内只继续核验、不重复提交。传输失败先核验列表：已签到记成功，确认未签到且在窗口内安排重试，无法确认记待核验。
- 候选连续组来自本机预约账本已预约段与本次读取到的校方待履约列表的并集；校方列表只作为只读输入，不写进预约账本段，只为需要跟踪的连续组记录签到状态。
- 自动入口 `advanceAttendance(now)` 与页面手动入口 `SeatDesk.checkInNow(now, target)` 共用同一套执行、结果分类、核验、账本记录、通知与串行门 `seatCheckInGate`；自动正在提交时手动返回「正在签到中」，绝不双发。
- 「图书馆座位」页预约结果区只在「可签到窗口内且仍需签到」的连续组旁显示「立即签到」；投影字段 `SeatAttendanceGroupView.canCheckInNow` 由核心计算，页面不重算窗口或合并。点击后同一步不可重复点，结果直接显示在页面。
- 自动签到始终开启，不读任何开关，也不依赖自动预约开关；复用 2302/2303 精确闹钟、前台服务、兜底 Worker、现有安静 / 高优通知渠道与深链，不新增接收器 / 服务 / 渠道。

## 背景

阶段 1 只做到 App 内超星登录、只读余座、偏好设置与选座分段预览。阶段 2 要落地每天 18:00 的自动预约：查询实时余座、按规则选座拆段、逐段提交、提交结果核验、按日账本、幂等重入、部分成功保留、通知与今日结果展示。写操作（提交预约）非幂等，传输失败或超时必须先核验服务端状态，绝不能直接重提。

## 决定

### 1. 编排收进核心深模块 `DefaultSeatAutomation`

`SeatAutomation.runBooking(now)` 的唯一真实实现在 `:core-seat`：读最新偏好 → 校验 → 读目标日账本 → 18:00–18:03 限定窗口内秒级重试查余座（截止时刻由注入时钟控制）→ `SeatPlanner.plan` → 逐段提交 → 按结果更新账本并通知。

- 目标日 = 运行日次日；非 18:00 附近误触发也按传入的 `now` 正常处理，由账本幂等兜底。
- 开关关闭只返回 `Disabled`，不查询、不提交、不通知；偏好或账本损坏停止自动写操作并作为 `NeedsHuman` + 高优通知。
- 写结果显式分类：`Ok`（写 `reserveId` 与已预约，并用预约列表核验补 `reserveId`）、`TransportFailed`（先查列表核验：已存在→已预约；确认不存在且提交次数 < 2 → 本轮补提一次；否则标记失败；无法确认→ `RESERVED_UNVERIFIED` 待核验并高优通知）、`BusinessError`（座位被占仅在尚未有任何成功段时按候选顺序换座重算；已有成功段不换座、保持部分成功并记录失败原因；规则/上限拒绝停止继续提交）、`SessionExpired`（高优提示重新登录，保留已成功段，本轮剩余段留待重入）、`NeedsHuman`（验证码/风控/异常页立即停止本轮，保留已成功段并高优告警）。
- 幂等：已成功段不再提交；待核验段先核验；所有段终态后账本 `completed=true`，同一目标日再调用直接返回账本结果，不重复查询/提交/通知。
- `advanceAttendance(now)` 的阶段 3 行为见第 3.6 节；阶段 2 先以 `Idle` 占位留给阶段 3，现已接通真实编排。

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
- 预约额度：自动规划和用户确认实际提交使用同一个只读预约列表，按目标日有效状态（0/1/3/5）及本地已订/待核验/提交中的账本去重；明确结束或取消且 ID 相同的已预约段不再占额度。只在缺失 ID 时以精确区域、座号、首尾时间匹配，不能只按时间重叠匹配额度。自动规划按剩余额度截断，手动确认超额则先请用户调整，逐段写之前再次核对。列表失败、非对象条目、满 100 项可能分页、日期或状态不明等停在提交前并提示；不会把未知算作零。地图预览的本地额度仅作估计。当前列表路径及字段来自既有契约和脱敏测试；真实会话中的字段完整性、分页及状态码仍需只读验收，不能把离线测试当学校服务保证。
- 取消先实现（GET `/data/apps/seat/cancel?id=<reserveId>`，不在 UI 暴露）。
- 签到 / 签退（阶段 3）：签到（含暂离后回座）走 `GET https://office.chaoxing.com/data/apps/seat/sign?id=<reserveId>`；签退走 `GET https://office.chaoxing.com/data/apps/seat/signback?id=<reserveId>`。两者只带当前超星 Cookie 与座位操作页 Referer `https://office.chaoxing.com/front/apps/seat/code?id=<roomId>&seatNum=<seatNum>`，不发任何页面 token / 签名；缺少 Cookie 返回 `SessionExpired`，缺少预约编号返回 `BusinessError` 且不发请求；响应分类复用 `classifyWriteResponse`（不回填预约编号），业务拒绝保留原始 msg 供「未到时间 / 已签到 / 已签退 / 预约不存在」判断，解析失败不编造成功。

### 3.5 到点任务调度（阶段 2 骨架，阶段 3 接通执行）

阶段 2 先把「到点任务」的调度骨架接上，阶段 3 在其上接入真实编排、写接口、账本状态、通知与页面投影：

- 核心纯逻辑 `SeatAttendancePlanner`（`:core-seat`）：由已预约段（`status == RESERVED`）推导连续组——同日期、同阅览室、同座位且首尾相接的段合并为一个签到组，只在组首排一次签到、组尾排一次签退；签到窗口为组首开始前后 20 分钟，签退窗口为组尾结束前后 20 分钟（支持跨日 0 点 / 24 点）；已签到 / 已签退 / 失败 / 错过等终态不重复排；所有时间由传入的 `now` 计算。
- 账本 `SeatLedgerRecord.attendance`（可选列表，旧账本缺省为空）持久化每个连续组的签到 / 签退状态；调度只读账本，不写账本、不提交预约。
- App 调度复用现有精确闹钟与 `ProbeAlarmReceiver` → `ProbeForegroundService` 串行壳层：新增座位到点模式 `seat_attendance` 与 requestCode 2302（下一次到点动作）/ 2303（开机补跑），避开 2300/2301 及既有段；不新增接收器 / 服务 / 权限。无精确闹钟权限沿用现有降级与页面提示。
- `SeatRuntime.syncAttendanceSchedule` 读取今天 ±1 天账本，调用核心 `SeatAttendancePlanner.nextAction` 排下一次精确闹钟与 WorkManager 兜底（`SeatAttendanceFallbackWorker`），没有待执行动作或账本损坏时取消 2302/2303 与到点兜底（不碰 18:00 预约闹钟）；预约成功（含部分成功）、App 回前台 / 页面进出、开机后都会对齐；开机窗口已开放时只排 2303 补跑闹钟，不直接拉起服务。
- 到点闹钟拉起前台服务的新座位签到模式，服务只调用 `SeatAutomation.advanceAttendance(now)`；阶段 3 该入口执行真实签到 / 签退编排并把下一次闹钟/兜底按账本里的下一次动作（含 `RetryLater` 写入的 `retryAt`）重排。

### 3.6 签到 / 签退编排 `advanceAttendance(now, resumeBlocked)`（2027-01-01 #116 修订与评审修复）

- 职责拆分在 `:core-seat`：外观协调 `OfficialSeatAttendance`、签到状态机 `SeatCheckInEngine`、签退观察与只读刷新 `SeatCheckOutObserver`、校方只读预约快照 `SeatOfficialSnapshotStore`；读取昨天 / 今天 / 明天账本（经 `SeatLedgerStore.loadAround` 统一加载）与只读快照，用 `SeatAttendancePlanner` 的统一时间窗（`SeatTimeWindow`）、统一身份（`SeatGroupIdentity`）与状态谓词（`isCheckInFinal` / `canManualCheckIn`）推导连续组与到点状态；账本损坏时停止并走高优 `ledgerCorrupt` 通知，不发起任何写请求。
- 校方独有待履约候选：`SeatOfficialSnapshot` 独立保存在 `seat_official_snapshot`（绝不写进预约账本 `seat_ledger`）；前台或页面刷新到 `completePage = true` 的校方预约列表后，列表独有待履约记录进入闹钟调度、页面投影、手动「立即签到」与跨轮重试（不因 `roomId` 缺失或时间未按 30 分钟格对齐而静默丢弃）。
- 每个到期的连续组独立处理（同一轮内串行写）：签到只对组首锚点调用 `SeatWritePort.checkIn`，提交前用校方只读预约列表确认「待履约」，写后用同一列表核验；连续同座相邻段合并为一组只签一次；不同座位、不连续段各按自己的窗口处理。
- 窗口与重试：弹性窗口为组首前后各 20 分钟（跨日安全）；服务端明确「还没到时间」、校方列表传输失败或窗口内无法识别的业务拒绝（如系统繁忙、请求过频繁）保持窗口开放，按 `SeatRules.ATTENDANCE_RETRY_INTERVAL_SECONDS`（60 秒）写入 `checkInRetryAt` 并返回 `AttendanceRunOutcome.RetryLater(retryAt, reason)`，调度把下一次 2302 闹钟与兜底排到 `retryAt`；窗口结束仍失败转 `MISSED` 并高优提醒一次。
- 结果处理显式分类：写成功（或业务拒绝提示「已签到」）后以 `myReservations` 核验（0 待履约、1 学习中、2 已履约/已结束、3 暂离、5 被监督、7 已取消）——核验通过记 `CHECKED_IN`（安静通知）；暂核验不到记 `CHECKED_IN_UNVERIFIED`，窗口内只继续核验并高优提醒一次，不重复提交；传输失败先核验列表：已签到记成功，确认未签到且窗口内安排重试，无法确认记待核验；业务拒绝「已取消 / 记录不存在 / 已过期 / 已结束 / 已违约」停止该动作并记 `CHECK_IN_FAILED`（已取消同时把预约段标为已取消）；会话过期 / 验证码风控 / 无法唯一核实记 `OFFICIAL_ACTION_REQUIRED`（待按校方提示）并高优提醒，不置后台重试时间（`checkInRetryAt = null`），由回前台（`resumeBlocked = true`）、重新登录或手动入口恢复。
- 窗口过期检查点：`advanceAttendance` 把已过期未终态（含待按校方提示）的签到补记 `MISSED`（高优通知，每种终态只提醒一次，终态不重复通知 / 不重复排程）；签退保持基线 `d5dbb89` 的「提醒 + 观察校方状态」规则、窗口保护与通知类型/文案，不自动提交签退，且 `checkOutRetryAt` 封顶至签退窗口结束。
- 页面手动入口：`SeatDesk.checkInNow(now, target)`（`target: SeatCheckInTarget` 必填）与自动共用同一执行器、结果分类、核验、账本/快照、通知与串行门 `seatCheckInGate`；返回 `CheckedIn / Unverified / SessionExpired / RiskBlocked / RetryableFailed / Failed / OutOfWindow / NotNeeded / Busy` 等按类型区分的显式结果，页面不靠中文串判断原因。
- 账本每条 `SeatAttendanceRecord` 持久化签到 / 签退状态、失败或核验说明、`retryAt` 与提醒标记（`checkInMissedAlerted` 单独记录错过提醒）；状态变化更新账本 `updatedAt` 并落盘，与调度一致。
- 通知继续走核心 `SeatNotifier` 端口与既有渠道：签到成功安静（`QUIET_RESULT` → 现有 `SIGN_RESULT`），待核验 / 失败 / 错过 / 会话过期 / 风控高优（`HIGH_ALERT` → 现有 `GUARD_ACTION`）；文案含日期、保留前导零的座位号、时间段、状态与下一步，不含 Cookie 或学号。通知栏不提供直接提交按钮，手动按钮只在页面。
- 页面只读投影：`SeatDesk.loadAttendanceStatus()` 返回 `SeatAttendancePlanner.project` 算好的每个连续组状态与下一次自动动作提示，并给出 `canCheckInNow` 供页面决定是否显示「立即签到」；`SeatAttendanceStatus.Present.findGroupFor(segment)` 提供统一查找，`SeatScreen` 与 `SeatBookingReceipt` 只渲染，不写规则、不重算窗口。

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

- 自动签到 / 签退继续走 `SeatAutomation.advanceAttendance` 与 `SeatWritePort.checkIn/checkOut`，不新增接收器 / 服务 / 渠道；签到/签退接口与 20 分钟窗口方向仍待真机实测回填，回填点集中在 `SeatRules.FLEX_WINDOW_MINUTES` 与 `ChaoxingSeatWriteAdapter`。
- 真实超星提交页字段（旧/新版本差异、`seatId`/`pageToken`、签名参与字段）以脱敏样本锁住当前契约，真机提交由 Engineering Lead / 主人验收时校正。
- 取消接口契约先按公开路径实现且不在 UI 暴露，真机再复核。
