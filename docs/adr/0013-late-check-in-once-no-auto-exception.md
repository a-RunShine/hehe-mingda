# 晚打卡：页面内真实定位触发、每天只提交一次、绝不自动补异常

> Refs #348 / #349（2026-12-08）。本 ADR 记录晚打卡值守的生命周期、提交点与失败处置边界。

## 背景

课堂签到已经能按**可签时段**自动值守，但公寓晚打卡仍靠人记。2026-12-06 观察到的时段是 `21:30–23:55`，2026-12-07 是 `21:30–23:25`：**晚打卡时段按日变化，不能写死**。学生常在洗漱、自习或熄灯前才想起来，错过只能去官方入口补录。

晚打卡与课堂签到不是同一条链路：

- 它没有 `activityId`，没有教师发起动作，也没有扫码 / 数字码这类签到方式；
- 它按自然日发生，一天最多一次；
- 它要求提交设备所在的 `gcj02` 坐标，并用页面同款 `AES-128-ECB/PKCS7` 载荷；
- 服务端是否校验校园围栏、是否要求匹配宿舍楼，目前仍未知。

已知的实测证据只有一条：2026-12-07 21:30 真机完成过一次正常提交，HTTP 200、`{"msg":"success","code":0}`，提交明文里 `imgUrl: null`，`location` 为「定位成功」。它证明提交格式被接受，不证明服务端一定接受围栏内的任意点。

## 决定

新增独立的 `LateCheckInDuty` 模块，与课堂的 `WindowSession` 并列，不复用课堂账本与闸门：

```kotlin
interface LateCheckInDuty {
    /** 查当天动态时段与状态；不提交。调度器用它决定何时唤醒。 */
    suspend fun plan(today: LocalDate, now: LocalDateTime): ClockInPlan

    /** 执行一次晚打卡；可重复调用，账本保证最多提交一次。 */
    suspend fun run(plan: ClockInPlan.Ready): ClockInOutcome
}
```

`plan` 返回 `Ready(date, window, targetAt, point)` 或 `Unavailable(reason)`；`reason` 覆盖不需要、已打过、时段未公布、时段已截止、会话不可用与未知。`run` 返回 `NotNeeded / AlreadyDone / OutsideWindow / OutsideFence / Submitted(record) / SubmittedUnverified / NeedsHuman / Failed`。

不变的边界：

1. **只在页面内用真实定位触发。** `run` 提交前重新查一次当天状态与时段；只有 `isNeedClock == true && isClock == false` 且当前时刻落在**晚打卡时段**内才允许提交。`plan` 只是提示，不是授权。
2. **默认点在校内，换点也在校内。** 提交点优先取用户保存的校园围栏内点；没有保存点时取围栏内的安全中心点。保存与运行前都做**校园围栏**校验；配置点落在围栏外返回 `OutsideFence`，不静默改点、不提交。模块没有「提交任意坐标」的入口。
3. **每天只提交一次。** 提交前写 `Attempting`，提交后写 `Submitted / Verified / Failed`。手动打卡与自动打卡共用同一本账本。进程在 `Attempting` 后被杀，下一次运行先核验，不得直接再提交。
4. **随机延迟有上限且留余量。** `targetAt` = 时段开始 + 有上限的随机延迟；默认上限 10 分钟、可配置，且必须至少早于时段结束 15 分钟。随机种子按日期持久化，同一天重排沿用同一结果。
5. **提交后必须核验。** 业务 `code == 0` 后查当天记录或月度日历；核验不到返回 `SubmittedUnverified`，不重提，也不伪装成「已完成」。
6. **业务失败只告警，不自动补异常。** `code != 0` 一律返回 `NeedsHuman`，**绝不**调用异常打卡接口。会话失效、瑞数拦截、页面契约破裂同样返回 `NeedsHuman`，不当成业务失败重试；传输失败不重试提交，下一轮先查状态。
7. **不承诺永远免拍照。** `imgUrl` 保持为空并留扩展位，不伪造图片；界面文案不写「永远不用拍照」。

提交沿用页面同款结构：请求体为 `userId`、`clockTime`、`data`、`t`；`data` 是 `AES-128-ECB/PKCS7` 密文，明文包含 `clockTime`、`lat`、`lng`、`personId`、`location`、`type: "gcj02"`、`imgUrl`。业务 `token` 由登录回调与页面 `localStorage` 提供，不硬编码；`saveClockRecordByMobileAction` 的 AES 密钥为公寓系统前端公开固定字符串（与 OAuth 回调 `sqcode` 使用的 `interfaceParam` 不同），实测需在客户端或页面上下文中按该密钥加密。`location` 只是描述字段，不作为坐标依据。

## Considered Options

- **复用课堂的 `WindowSession` 与账本**：看似省一层，但课堂窗口围绕课表与 `activityId`，晚打卡围绕自然日与围栏坐标，混在一起会让两套「只提交一次」互相污染；不采纳。
- **按宿舍楼匹配提交点**：更贴近「归寝」语义，但服务端是否按宿舍楼校验未知，且需要宿舍楼坐标数据；本 ADR 明确不做，只做校园级围栏。
- **`code != 0` 时自动补一条异常打卡**：能消掉「没打上」的表面问题，但这是替用户伪造考勤事实，明确禁止。

## 边界与后果

- 功能开关默认关闭，必须由用户亲手打开；关闭时取消晚打卡排程，不影响课堂值守。
- 每个自然日最多提交一次；手动与自动共用账本。
- 成功且核验通过默认静默，可在设置里打开通知；`SubmittedUnverified` 与 `Failed` 发一条告警；`NeedsHuman`、自动触发时的 `OutsideFence`、会话失效、瑞数拦截、凭据被拒走高优先级通知，动作是「去验证 / 去处理」。
- 纯 JVM 测试用脚本化网关、内存账本、假时钟与假围栏覆盖全部不变式；真实定位权限、围栏换点、AES 提交与页面上下文 token 属于真机 / 模拟器适配器测试。
- 最大的残余风险仍是服务端围栏校验规则未知：本模块只保证提交点落在校园围栏内，不保证服务端一定通过；失败一律告警人工处理，不自动补异常。
