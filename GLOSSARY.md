# 教务签到自动化（SWUN 移动教务）

一个学生侧的自动化工具上下文：以学生身份订阅教务系统上由教师发起的限时签到，并在窗口内代为完成签到。

## Language

### 教务结构

**课程 (Course)**：
教务系统中一门有课程代码的科目，如「线性代数Ⅰ」。
_Avoid_: 课、科目

**教学班 (TeachClass)**：
一门课程与一群学生的绑定关系，用 `jxbid` 标识。同一门课程可有多个教学班。
_Avoid_: 班级、课、教学组

**课表项 (ScheduleItem)**：
某教学班在特定「周次 × 星期 × 节次」上的一次排课，用 `kbid` 标识。
_Avoid_: 课程、排课、格子

**节次 (Section)**：
一天内的课时编号，如第 1 节、第 9-11 节。

### 签到

**签到活动 (Activity)**：
教师为某教学班、某节课发起的一次限时签到，用 `activityId` 标识，是所有签到行为的核心实体。
_Avoid_: 签到、任务、考勤

**签到方式 (SignType)**：
普通 / 数字 / 扫码；只决定提交体里 `code` 字段怎么填（普通 = 空串、数字 = 数字码、扫码 = 下发 code），不决定位置校验——三种都验坐标。
_Avoid_: 签到类型、模式

**扫码签到 (SCAN)**：
一种签到方式；名称有误导性，但它确实要携带 `code`：`signin/detail` 已下发 `detail.code`（与 `activityId` 同值，缺省回退 `activityId`），学生端在 view 模式写入并原样提交；与普通签到的区别只在 `code` 是否非空。见 `SignCode.kt`。
_Avoid_: 扫一扫签到、坐标校验型签到

**数字码 (NumberCode)**：
数字签到需提交的 4 位数字；活动带 `totpSecret` 且 `refreshInterval > 0` 时本地按 TOTP 推导，否则使用服务端下发的静态 `detail.numcode`。
_Avoid_: 验证码、口令、动态码

**活动有效期 (SignWindow)**：
一次签到活动自身有效的时间区间，由教师发起时指定（默认 15 分钟）；从学生角度是「可以签到」的时间。
_Avoid_: 签到窗口、有效期

**可签时段 (CourseWindow)**：
围绕一节课的允许发起签到的区间，为「课前若干分钟」至「课后若干分钟」；它管「什么时候能发起或参与」，活动有效期管「这次签到持续多久」。
_Avoid_: 考勤课窗、课窗、时间范围

**服务端可签状态 (ServerSignStatus)**：
某一时刻 `signin/checkAllowSign` 对某教学班的瞬时结论（可签 / 不在时间 / 不在范围 / 超限），不是时间区间；只影响展示与「现在能不能签」，不改变轮询节奏，见 [ADR-0010](docs/adr/0010-server-sign-status-does-not-gate-polling.md)。
_Avoid_: 签到窗口状态、可签窗口、服务端窗口

**考勤状态 (AttendanceStatus)**：
一次签到活动对某个学生的最终判定：正常 / 迟到 / 请假 / 旷课。前端枚举另有 `LEAVEEARLY=21`，但接口实测未返回该值，不作为可依赖取值。
_Avoid_: 签到结果、出勤

**签到失败 (SignFailure)**：
一次签到尝试没产生已签记录、且需要用户处理的事实，按 `activityId` 去重；只含六类原因（位置不在范围、地点没绑定、签到方式不支持、无法确认状态、活动已过期、教务没说明原因）。断网、会话失效、瑞数拦截、凭据被拒、落盘失败与课表缺陷不属于签到失败；它不等于旷课，也不等于课表统计的「漏签」。见 `SignFailure.kt`。
_Avoid_: 签到错误、失败签到

### 晚打卡

**晚打卡（公寓定位打卡）**：
学校公寓归寝定位打卡，按自然日发生，用日期与**晚打卡记录**标识；没有教师发起动作也不需要扫码。它与课堂**签到活动**并列，但两套账本、开关、通知互不共用。
_Avoid_: 晚签到、晚打卡活动、公寓签到活动

**晚打卡时段 (ClockInWindow)**：
当天服务端公布的晚打卡可提交区间（如 `21:30–23:25`），按日可能变化，必须当天动态查询，不能写死或跨天缓存。它既不是活动有效期也不是可签时段；未公布、已截止、今天不需要或已打过各有独立结果。
_Avoid_: 晚打卡窗口、晚打卡有效期、晚打卡可签时段

**晚打卡记录 (ClockInRecord)**：
某一天晚打卡的最终记录与核验结果，用日期标识，记录提交时刻、提交点、阶段与核验时间；`SubmittedUnverified` 只表示已提交但还没核验到记录，不能当成已完成。见 `LateCheckInModels.kt`、[ADR-0013](docs/adr/0013-late-check-in-once-no-auto-exception.md)、[ADR-0018](docs/adr/0018-late-check-in-2130-polling.md)。
_Avoid_: 晚打卡考勤、晚打卡签到活动、签到结果

### 图书馆座位

**图书馆座位 (LibrarySeat)**：
App 内面向学校图书馆选座的功能：App 内登录超星、只读余座、设置座位偏好，并在每天 18:00 自动查询次日余座、按规则选座拆段、逐段提交与核验，把结果写进按日账本并通知；预约成功后按连续组自动签到与签退。首期只支持南馆 2F-B（区域编号 12611，座位 001–540）；阶段 1 做登录会话、只读余座、偏好与预览，阶段 2 做 18:00 自动预约、账本、通知与今日结果，阶段 3 接通真实自动签到 / 签退、页面状态与提醒。核心规则在纯 JVM 模块 `:core-seat`，页面只调 `SeatDesk`，调度只调 `SeatAutomation`。见 [ADR-0019](docs/adr/0019-library-seat-core-module-and-chaoxing-session.md)、[ADR-0020](docs/adr/0020-library-seat-auto-booking.md)。
_Avoid_: 学习通自动抢座、图书馆脚本

**座位偏好 (SeatPreferences)**：
用户为图书馆座位保存的本机偏好：自动预约总开关（默认关闭）、阅览室、有序候选座位列表与 30 分钟对齐的学习时段。它与 `SignerConfig` / DataStore 主配置分开存于独立文件；缺失用默认值，损坏显式报错。见 `SeatPreferencesStore.kt`。
_Avoid_: 座位配置、抢座设置

**选座分段 (SeatPlan)**：
给定座位偏好与候选座位在 30 分钟格上的可用性，选出一个座位的纯规则结果：优先能覆盖整个学习时段且候选顺序靠前的座位，否则取连续可用最长者（并列按候选顺序）；只订该座位最长连续段，不换座、不拼接断层；切成首尾相接、每段 ≤ 6 小时、30 分钟对齐的预约段，超过 4 段的部分记入未覆盖。见 `SeatPlanner.kt`。
_Avoid_: 排座算法、抢座策略

**当日计划 (DayPlan)**：
某一天的选座分段结果：日期、阅览室、选中的座位、按时间顺序的预约段列表与学习时段内的未覆盖区间。见 `SeatModels.kt`。
_Avoid_: 预约结果、选座结果

**预约段 (ReservationSegment)**：
当日计划里的一个时间段：日期、阅览室、座位号、起止分钟、服务端预约编号（可为空）、状态（计划中 / 提交中 / 已预约待核验 / 已预约 / 失败 / 未覆盖）与失败原因。
_Avoid_: 预约记录、抢座条目

**手动查座归属 (SeatQueryScope)**：日期/模式、账号世代、预约账单版本、时段及区域共同确定一次查座的归属。成功返回、候选及选中项仅在归属一致时成立，旧请求票据不因切回相同选项而复活。见 `SeatManualQuery.kt`。

**预约凭据 (ReservationReceiptEvidence)**：校方同日完整账单中唯一、身份与时段一致的记录，与本机历史回执不同；本机未收尾的写入守门也不因展示校方确认而解除。见 `SeatRecordBook.verifiedReceiptRow`、`SeatLedgerAdmission`。

**超星会话 (ChaoxingSession)**：
图书馆座位在 `office.chaoxing.com` / `passport2.chaoxing.com` 上的独立登录会话与 Cookie 白名单。它不属于 `CampusSite` 四站枚举，也不改动现有 6 个认证 Cookie 名单；退出登录或换号只按超星白名单清超星 Cookie，不碰 CASTGC、瑞数通行证与教务会话，严禁 `removeAllCookies()`。见 [ADR-0019](docs/adr/0019-library-seat-core-module-and-chaoxing-session.md)。
_Avoid_: 超星账号、学习通登录

**座位签到状态 (SeatAttendanceStatus)**：
签到 / 签退状态：未到窗口、窗口开放、签到结果待核验、已签到、签到失败、未到时间、已签退待核验、已签退、签退失败、错过、待按校方提示；围绕预约段起止各 20 分钟弹性窗口计算，由 `advanceAttendance` / 页面「立即签到」真实写入账本并投影到页面。见 `SeatModels.kt`、`SeatAttendanceScheduler.kt`。
_Avoid_: 座位考勤、图书馆签到

**预约账本 (SeatLedger)**：
按预约目标日保存的本地结构化记录：选座计划、每段状态与服务端预约编号、提交 / 核验尝试、未覆盖时段和执行结果；带显式 `schemaVersion`，严格区分缺失与损坏，损坏时停止自动写操作并作为需要人工处理。独立 `seat_ledger` 存储文件，不保存 Cookie、口令或学号。见 `SeatLedger.kt`、[ADR-0020](docs/adr/0020-library-seat-auto-booking.md)。
_Avoid_: 预约缓存、抢座记录

**自动预约编排 (SeatBookingAutomation)**：
`SeatAutomation.runBooking` 的唯一真实实现：读取最新偏好 → 恢复账本（已成功段不重提、待核验段先核验）→ 18:00–18:03 窗口内重试查余座 → 选座分段 → 逐段提交 → 传输失败先查预约列表再决定是否补提一次 → 座位被占仅在该轮尚无成功段时换候选 → 收口账本并按结果发安静或高优通知。见 `DefaultSeatAutomation.kt`。
_Avoid_: 抢座机器人、自动预约脚本

**座位到点任务 (SeatAttendanceAction)**：
由已预约段推导的下一次签到 / 签退动作：连续相邻同座段合并成一个签到组，只在组首排一次签到、组尾排一次签退，弹性窗口为前后 20 分钟（支持跨日），已签到 / 已签退 / 失败 / 错过终态不重复排；纯逻辑在 `SeatAttendancePlanner`，调度只排 2302/2303 闹钟并拉起前台服务到点模式，由 `advanceAttendance` 真实执行。见 `SeatAttendanceScheduler.kt`、[ADR-0020](docs/adr/0020-library-seat-auto-booking.md)。
_Avoid_: 签到定时器、自动打卡任务

**座位预约通知 (SeatBookingNotification)**：
核心编排输出的通知分类与文案：全部成功与签到 / 签退成功走安静结果（`QUIET_RESULT`），部分成功 / 未覆盖 / 没抢到 / 待核验 / 登录过期 / 风控 / 查询失败 / 账本或偏好损坏 / 签到签退失败或错过走高优告警（`HIGH_ALERT`）；文案包含日期、保留前导零的座位号、时间段、状态与下一步动作。Android 适配层只映射到既有渠道，不新建渠道。见 `SeatNotifications.kt`、[ADR-0020](docs/adr/0020-library-seat-auto-booking.md)。
_Avoid_: 抢座提醒、座位推送

**签到与签退编排 (SeatAttendanceAutomation)**：
`SeatAutomation.advanceAttendance(now, resumeBlocked)` 与 `SeatDesk.checkInNow(now, target)` 的唯一真实实现（`OfficialSeatAttendance`、`SeatCheckInEngine`、`SeatCheckOutObserver`）：读取昨天 / 今天 / 明天账本与只读校方预约快照 `SeatOfficialSnapshot`，按 `SeatAttendancePlanner` 推导连续组与到点状态；签到先以校方只读预约列表确认待履约，再调用 `GET /data/apps/seat/sign?id=<reserveId>`，写后按服务端预约状态（0 / 1 / 2 / 3 / 5 / 7）核验，核验不到记 `CHECKED_IN_UNVERIFIED` 且不重复提交；服务端「还没到时间」、传输失败或窗口内无法识别的业务拒绝按 60 秒间隔返回 `RetryLater` 并在窗口结束转 `MISSED`；会话过期 / 风控 / 无法唯一核实记 `OFFICIAL_ACTION_REQUIRED` 并高优通知，不设后台重试时间，由回前台（`resumeBlocked = true`）、重新登录或页面手动入口恢复；窗口过期检查点补记 `MISSED` 且每种终态只提醒一次；签退保持只读观察与提醒、不自动签退；手动入口要求显式传递 `SeatCheckInTarget` 并返回按类型区分的 `SeatManualCheckInOutcome`；自动与手动共用串行门 `seatCheckInGate`。见 `OfficialSeatAttendance.kt`、`SeatCheckInEngine.kt`、`SeatCheckOutObserver.kt`、`SeatOfficialSnapshot.kt`、`SeatAttendanceScheduler.kt`、[ADR-0020](docs/adr/0020-library-seat-auto-booking.md)。
_Avoid_: 座位考勤机器人、自动打卡

**校方只读预约快照 (SeatOfficialSnapshot)**：
与预约账本 `seat_ledger` 分离的只读缓存（`seat_official_snapshot`），保存前台或页面刷新到的校方 `reservelist` 记录及仅存在于校方列表的连续组签到状态；让列表独有的待履约预约能进入闹钟调度、页面投影、手动「立即签到」与跨轮重试，而不把校方记录写进本机预约账本。见 `SeatOfficialSnapshot.kt`、`SharedPreferencesSeatOfficialSnapshotPort.kt`。
_Avoid_: 外部账本、同步预约表

**手动签到目标 (SeatCheckInTarget)**：
页面「立即签到」必须显式传入的连续组定位值（日期、可空阅览室编号、座位号、组首尾分钟），由核心投影 `SeatAttendanceGroupView.checkInTarget()` 产出；页面不自行计算窗口或合并规则。见 `SeatAttendanceScheduler.kt`。
_Avoid_: 签到参数、按钮目标

### 位置

**教室名 (RoomName)**：
课表项里记录课程地点的字段（`jasmc`），形如 `BS-241`、`群言堂`；是 Android 侧**教学楼位置**判定与手动绑定的唯一输入。
_Avoid_: 地点、教室编号、room

**教室代码 (RoomCode)**：
教务为每间教室分配的机器标识（`jasdm`），形如 `ASLX1109`；不参与位置匹配，仅呈现无分隔符教室代码形态且尚未绑定时归入**未匹配地点**，可经**仅原名规则**手动绑定。
_Avoid_: 教室编号、教室ID、房间号

**教学楼位置 (BuildingLocation)**：
Android 客户端的位置管理与签到坐标粒度：以整栋教学楼/场馆为单位解析与展示，不再按单间教室维护坐标；见 [ADR-0007](docs/adr/0007-building-location-granularity-and-manual-binding.md)。来源分两类：内置 15 处（`BuildingRegistry.all`：12 栋带前缀楼栋 + 3 处中文场馆/看台，按全名、登记别名或全等前缀匹配，按实签证据提交地图原始 WGS-84、不再做 GCJ-02 → WGS-84 纠偏，可被**坐标覆盖**替换，见 [ADR-0015](docs/adr/0015-user-coordinate-override.md)）与用户手动绑定（其余 7 处故意不自动猜的点位及未登记写法，经地图选点或手输坐标保存，按**整栋前缀规则**或**仅原名规则**命中，可改选覆盖）。入口与二级页均命名「教学楼位置」，只汇总已同步整学期课表实际用到的地点；`CampusMap` 手动选点也直接提交地图原始点，旧版本可识别的标注点纠偏值按 1 米容差还原。
_Avoid_: 教室位置、教室点位、单间坐标、楼栋估算、待定位

**坐标覆盖 (CoordinateOverride)**：
用户手动输入的 WGS-84 坐标，按整栋楼/场馆替换已有**教学楼位置**的提交点，只从「教学楼位置」页手动输入进入（地图选点不参与）。它改已有坐标的地点，**手动绑定**给还没有坐标的地点建规则。内置 15 栋写成 `BUILDING` 覆盖条目（key = 楼栋规范名），优先于内置默认点，删条目即恢复默认。见 `CoordinateOverrideLogic.kt` 与 [ADR-0015](docs/adr/0015-user-coordinate-override.md)。
_Avoid_: 手填坐标、改坐标、覆盖点、手动坐标

**内置默认点 (BuiltInDefaultPoint)**：
`BuildingRegistry` 为 15 处内置教学楼位置提供的提交坐标；可被坐标覆盖替换，不会被自动匹配或旧记录改写。
_Avoid_: 原始点、地图点、预设坐标

**未匹配地点 (UnmatchedLocation)**：
已同步整学期课表中既未命中内置 15 处、又未命中手动绑定规则的课程地点（`jasmc`），包括 7 处不自动猜的点位、未登记前缀写法与未绑定的无分隔符教室代码。命中即拒签该门课；整学期含任一未匹配地点时，不论当天是否有课、也不论自动值守是否开启，都持续进入首页提醒与「教学楼位置」置顶栏。见 `RoomRegistry.scanSemesterLocations`。
_Avoid_: 待配未知教室、待定位、待配片区、未配置区域、待定教室

**位置判定 (RoomVerdict)**：
`RoomRegistry.verdict()` 返回的单一值，是唯一位置判定入口：一次给出坐标、能否签（`canSign`）、拒签原因、展示名、命中的绑定规则（`binding`）与建议绑定粒度（`suggestion`）；签到链、告警、探针、位置页与账本只读这一份。`binding` 必须原样展示，`suggestion` 只在未匹配/待配时给出。见 `tests/test_android_verdict_contract.py`。
_Avoid_: 判定结果、决策类型、RoomDecision、RoomConfirmation、位置解析

**整栋前缀规则 (BuildingPrefixRule)**：
手动绑定粒度之一：未匹配地点的教室名呈「连续 ASCII 字母 + `-` 或空白 + 非空后续字符」形态（如 `TY-101`）时，保存选点或手输坐标同时记住大写完整前缀（如 `TY`）与 WGS-84 坐标；同前缀教室自动跟随，支持改选覆盖。纯中文地点、无分隔符教室代码与内置 15 处不适用。见 `RoomRegistry.kt`。
_Avoid_: 前缀猜测、模糊前缀、首字母匹配

**仅原名规则 (ExactNameRule)**：
手动绑定粒度之二：教室名为纯中文地点或无分隔符教室代码等不符合前缀形态时，只记住规范化后的完整原名（去空白、全角括号转半角、ASCII 字母转大写）与 WGS-84 坐标，只精确匹配同一原名，不外推相似写法。内置 15 处不适用。见 `RoomRegistry.kt`。
_Avoid_: 前缀猜测、相似匹配

**兜底坐标 (Fallback)**：
课表项地点既匹配不到**教学楼位置**（含内置 15 处与手动绑定规则）时使用的坐标；默认关闭，宁可签不上，不可签错。
_Avoid_: 默认坐标、兜底点

**教室点位 (Room)** `[历史术语 · 自 #158 / ADR-0007 起不再适用]`：
原单间粒度概念，已收口为**教学楼位置**；现行术语请使用**教学楼位置**。见 [ADR-0007](docs/adr/0007-building-location-granularity-and-manual-binding.md)。

**楼栋估算 (BuildingEstimate)** `[历史术语 · 自 #158 / ADR-0007 起不再适用]`：
原区分「楼体坐标」与「单间实测坐标」的过渡概念，已并入**教学楼位置**（见 [ADR-0015](docs/adr/0015-user-coordinate-override.md)）。

**待配未知教室 (PendingRoom)** `[历史术语 · 自 #158 / ADR-0007 起不再适用]`：
原对未匹配且未确认地点的旧称，已收口为**未匹配地点**；现行术语请使用**未匹配地点**。

**校园围栏 (CampusFence)**：
校园电子围栏多边形，回答「这个坐标是不是还在校园里」。晚打卡提交点只能落在围栏内：默认取围栏内安全中心点，用户可在地图上换点，但保存与提交前都重新校验，围栏外直接拒绝，不静默改点。围栏是校园级单层，不等于教学楼位置，也不按宿舍楼匹配。见 `CampusFence.kt`。
_Avoid_: 宿舍围栏、楼栋围栏、宿舍楼围栏

### 运行

**发现 (Discovery)**：
从轮询结果中识别出「存在一个尚未处理的新签到活动」的过程；发现是概率性的、有延迟的，不等同于「活动存在」。
_Avoid_: 检测、监控、抓取

**已签 (Signed)**：
一个签到活动已被本工具成功提交过；已签的活动不再重复提交。

**兜底排班 (FallbackSchedule)**：
当日实时同步快照缺失时，用整学期课表缓存结合日历教学周推算今天该守的课程并排出可签时段与窗口闹钟；受双护栏约束（距最近成功联网同步不超过 14 天、教学周不超过学期总周数默认 20 周），任一越界即停止兜底、清空窗口闹钟并诚实提示。见 `FallbackSchedulePlanner.kt`。
_Avoid_: 离线排班、缓存排班、幽灵排班

**排期落地 (ScheduleApply)**：
早间同步成功、改用兜底排班或开机/更新后重注册闹钟时，按固定顺序完成的四项动作：排窗口闹钟 → 报告排程结果 → 刷新桌面小组件 → 追加运行日志。第一步是主结果，后三步 best-effort；它不负责选快照、关闭取消或是否回落兜底排班。见 `ScheduleApplyTest`。
_Avoid_: 同步后处理、排程收尾、落地流程

**自动值守 (AutoDuty)**：
允许按每日早间同步与可签时段精确闹钟自动唤醒并轮询实签的总开关；关闭时取消全部后续定时排程并拒绝定时唤醒，只保留界面主动发起的手动测试。冷启动默认关闭，见 [ADR-0016](docs/adr/0016-android-duty-default-off-and-credential-retention.md)。
_Avoid_: 自动运行、后台挂机

**预热窗口 (WarmUpWindow)**：
可签时段里唤醒之后、正式轮询之前的一段（默认 `wakeLeadMinutes` = 5 分钟），用于提前过瑞数通行证、确认业务会话可用并周期刷新心跳。
_Avoid_: 提前窗口、准备期

**轮询窗口 (PollingWindow)**：
可签时段里真正按间隔调用探测接口的一段，起点是开课时刻减 `beforeMinutes`（默认提前 10 分钟），终点是收口时刻；首页倒计时与进度条对齐这个起点。
_Avoid_: 探测窗口、签到区间

**时段标识 (spanKey)**：
一段可签时段的确定性标识，由计划唤醒与收口时刻（含日期）拼成；回答「账本里正在跑的这一段，是不是当前这一段」，与实际进窗墙钟时刻无关。
_Avoid_: 窗口 ID、会话标识

**窗口值守会话 (WindowSession)**：
一段可签时段从进窗到收口的完整值守过程：预热、心跳、循环探测、续锁、写账本、退出与漏签判定、收口；由 `core-signer` 的 `WindowSession` 统一执行，平台副作用经端口交给宿主前台服务。它不等于可签时段或签到活动，也不是排程层的窗口调度。见 `WindowSessionTest`。
_Avoid_: 窗口调度、值守循环、会话进程

**值守状态 (DutyStatus)**：
自动值守生命周期内向外呈现的六种互斥状态：已关闭、同步中、等待窗口中、窗口预热就绪、轮询中、异常受阻，按可签时段四段式演进映射。已进窗但服务未运行或心跳中断必须报异常受阻并给出处理动作，**绝不**跳过当前时段展示下一节的等待文案。见 `DutyStatusEngine.kt`。
_Avoid_: 监控状态

### 会话与凭据

**瑞数通行证 (RushiGate)**：
教务站前置瑞数动态防护在浏览器内完成握手后种下的会话 cookie，是后续 API 请求被受理的前提；不能离线合成，握手失败归入健康态 `rushi_blocked`。
_Avoid_: 瑞数 cookie、漫游通行证、风控令牌

**业务会话 (AuthSession)**：
CAS 登录成功后教务域认可的学生身份态；与瑞数通行证是两层独立门禁，失效归入健康态 `session_expired`。
_Avoid_: 登录态、token、session

**校园会话 (CampusSession)**：
统一处理多站点登录、瑞数预热、业务 token、无盐签名与分域 Cookie 白名单的会话层，把课堂签到、公寓晚打卡、正方教务只读、原生网关的差异收在它后面。各站点登录态互相独立，清一个站点不碰另一个，也永远不清瑞数通行证；同一轮同步或每次晚打卡每个站点最多提交一次 CAS 表单。见 `DefaultCampusSession.kt` 与 `CampusSessionTest`。
_Avoid_: 校园登录态、校园业务会话

**自动重登 (AutoRelogin)**：
业务会话失效后用本机加密保存的受控 CAS 凭据自动补做一次登录；表单只提交一次，被验证码/滑块/二次验证拒绝即放弃并交人工，每次早间同步或每个可签时段最多 1 次提交。不做持久化熔断、不删已存密码，只有密文本身解不开时才清废密文。
_Avoid_: 自动登录、重登、续期

**本机凭据 (StoredCredential)**：
加密保存在当前设备上的教务账号与密码，用于业务会话失效后的自动重登；存有本机凭据不代表已通过身份校验或业务会话有效，已验证登录也不要求密文保存成功（[ADR-0011](docs/adr/0011-home-admission-without-stored-credential.md)）。
_Avoid_: 登录态、凭据缓存

**已验证登录 (VerifiedLogin)**：
当前账号至少完整通过过一次身份校验与首轮课表落盘的准入状态；独立于业务会话，也不以本机凭据保存成功为前提，仅在主动退出、换号或首轮校验被拒时撤销。
_Avoid_: 登录态、已登录态

**登录落地 (LoginTransaction)**：
一次登录提交的固定顺序与回滚边界：清业务会话 → 早间同步 → 整学期拉取 → 首登准入 → 存本机凭据 → 提交暂存 → 保存整学期课表缓存。分界是课表缓存落盘成功，之前任何退出都回滚旧凭据与业务会话并保留瑞数通行证；只产出 `Committed` / `Failed` / `RolledBack` / `Unexpected` 事实结果，已验证登录只在 `Committed` 后置真。见 [ADR-0012](docs/adr/0012-multi-site-session-and-cookie-allowlist.md) 与 `LoginTransactionTest`。
_Avoid_: 登录流程、登录步骤、登录状态机

### 引导

**使用须知 (OnboardingNotice)**：
首次打开应用、尚未登录时展示的一页说明，勾选同意《使用须知》《免责声明》与《数据存储与隐私》后才进入登录入口；`onboarded` 只表示这一页已经同意过，不等于功能引导已经看过。
_Avoid_: 首登引导（指功能引导时）

**功能引导 (FunctionGuide)**：
首次成功登录后依次用聚光灯引导指向首页值守卡、「我的 → 高级 / 排障 → 教学楼位置」（引导直接打开该页面）、「我的 → 权限检查」「我的 → 自动值守」四步；跳过、退出或进程中断后由首页残留小字领回未完成步骤。它与使用须知是两件事：`onboarded` 为真不代表功能引导已播放过，反之亦然。见 `GuideCatalog.kt`。
_Avoid_: 新手教程、设置向导

### 界面

**弹窗 (Popup)**：
盖在当前页面之上、要求用户注意或处理的一层界面，有对话框、浮动卡片、底部弹层、全屏页、聚光灯引导五种形态，不包含轻提示与系统通知。
_Avoid_: 浮层、浮窗（作总称时）

**对话框 (Dialog)**：
只问一个简短问题、收集明确回答的弹窗，最多两个动作按钮。
_Avoid_: 提示框、确认框

**浮动卡片 (FloatingCard)**：
从触发它的按钮或列表行附近出现、内容与页面上某个对象绑定的弹窗。
_Avoid_: 浮窗、气泡

**神奇动画 (MagicAnimation)**：
浮动卡片从触发控件的位置与尺寸连续变形成卡片、关闭时反向缩回的过渡效果（morph），只用于触发控件与弹窗一一对应的场景。
_Avoid_: 魔法动画、变形特效

**底部弹层 (BottomSheet)**：
从屏幕底部升起、承载需要滚动或选择的大块内容的弹窗。
_Avoid_: 抽屉、sheet

**全屏页 (FullScreenPage)**：
独占整个屏幕、用于必须完成才能继续的流程的弹窗。
_Avoid_: 全屏弹窗、覆盖页

**聚光灯引导 (SpotlightGuide)**：
压暗整页、在目标控件位置留圆角洞并在洞旁显示说明气泡的弹窗；洞内点击落到页面控件，洞外点击被吞掉但不关闭。它与前四种形态画在宿主同一窗口里，因此目标控件仍可点且锚点不错位。
_Avoid_: 高亮蒙层、挖孔弹窗

**轻提示 (Snackbar)**：
短暂出现、不阻挡操作、自动消失的页面内提示，不属于弹窗。
_Avoid_: Toast、吐司

**遮罩 (Scrim)**：
弹窗打开时盖住页面内容、压暗背景的层；对话框、浮动卡片与底部弹层用它承接关闭手势，聚光灯引导的遮罩只画洞与压暗。
_Avoid_: 蒙层、背景层

### 快递取件

**身份码 (IdentityCode)**：
快递驿站出库设备扫描的短时效动态凭证（一维条形码及对应数字码），绑定收件手机号与官方账号；仅用于当次出示核验，不落盘、不截图、不进日志。
_Avoid_: 取件码、静态条码

**取件码 (PickupCode)**：
单个包裹入库后分配的取件编号（如货架号或数字串），用于货架找件；与身份码不同，它指向具体包裹记录并可长期留存。
_Avoid_: 身份码、运单号

**包裹记录 (ParcelRecord)**：
本机围绕单个待取或已取包裹保存的本地条目，携带平台标识、取件码、驿站信息与包裹状态；默认遮罩敏感编号并支持一键清空。见 [ADR-0017](docs/adr/0017-pickup-code-identity-display.md)。
_Avoid_: 订单、物流轨迹、运单

**包裹状态 (ParcelStatus)**：
包裹记录的当前状态，仅取「待取」与「已取」两态，不含「在途」；待取条目只能由用户显式标记后转为已取，不因同步列表消失自动变更。
_Avoid_: 物流状态、在途状态

### 正式版界面与通知

**正式包可见入口 (ReleaseVisibleEntry)**：
**「我的」** 一级页「常用」分组的九个入口（顺序以 `MeRowProjector.kt` 的 `PRIMARY_ORDER` 为准）：教务账号、自动值守、图书馆座位、权限检查、课表配置、学期洞察、桌面小组件、外观、关于。
_Avoid_: 正式设置项、常用入口

**高级排障入口 (AdvancedTroubleshootingEntry)**：
**「我的」** 一级页里默认收起的「高级 / 排障」折叠分组，收纳教学楼位置、记录日志两项低频入口；收起时不占一级版面，展开后可进入各自页面。
_Avoid_: 更多设置、开发选项

**账号状态页 (AccountStatusPage)**：
已登录用户在「我的」点击**教务账号**后进入的二级页面，展示当前绑定姓名、学号、连接状态与上次同步课表时间，并提供立即同步课表、重新验证密码（去登录）、退出登录 / 切换账号三个动作。它不是登录页：只有「重新验证密码」才进登录表单。见 `AccountStatusProjector.kt`。
_Avoid_: 账号页、个人资料页

**后台运行状态条 (DutyStatusBar)**：
反映自动值守与课表同步过程态的唯一一条系统常驻状态条；静默、不响不震，过程态变化原地刷新同一条，不另发新通知。它不是结果通知，也不是异常提醒。
_Avoid_: 常驻通知、运行提示条

**结果与异常通知 (OutcomeAndAlertNotification)**：
在后台运行状态条之外单独发出的系统通知，只覆盖结果与异常：签到成功受「签上后通知我」开关控制，异常、漏签与需人工介入始终提醒并写明原因与下一步动作。
_Avoid_: 签到通知、告警
