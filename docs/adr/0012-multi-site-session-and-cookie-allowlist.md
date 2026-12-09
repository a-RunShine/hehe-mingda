# 多站点会话收口到 CampusSession，Cookie 清理按站点白名单

> Refs #348 / #349（2026-12-08）。本 ADR 记录晚打卡与校园只读工具共用的多站点会话层，以及分域 Cookie 白名单的边界。

## 背景

客户端现在只认识课堂签到这一套教务系统。晚打卡、空教室、校车、成绩、校历分散在另外三类入口：

- 公寓晚打卡（`GYGLXT`）页面自己走 `sqcode` + `listAll` + AES 解密 + `localStorage` + axios 拦截器；
- 正方教务只读接口（`JWXT`）没有瑞数盾牌，但有自己的登录与学期口径；
- 原生网关（`NATIVE_GATEWAY`）用无盐 MD5 签名；
- 课堂签到（`KTKQ`）继续用现有的 `PageTransport` 与同源探针。

四套系统的登录、瑞数预热、业务 token、签名与 Cookie 各不相同。如果每个页面各写一份，会出现三种已知风险：同一轮同步重复提交登录表单触发风控；一个站点失效时误清其他站点的 Cookie；日志或错误文案里漏出令牌值。更危险的是「清空全部 Cookie」这种粗暴做法——它会把**瑞数通行证**一起清掉，导致本来正常的站点也要重新过盾。

## 决定

在现有纯 Kotlin 签到模块里新增 `session` 包，由 `CampusSession` 作为多系统认证的唯一入口。外部只暴露两个方法：

```kotlin
interface CampusSession {
    /** 预热 / 确认该站点可用；幂等，重复调用不重载页面、不重复登录。 */
    suspend fun ensure(site: CampusSite): SiteReadiness

    /** 认证、过盾、token、签名、Cookie 域全部由实现处理；预期失败返回值，不抛异常。 */
    suspend fun call(site: CampusSite, request: SiteRequest): SiteResponse
}
```

`CampusSite` 取 `KTKQ / GYGLXT / JWXT / NATIVE_GATEWAY`。`SiteReadiness` 只有 `Ready` 与 `NeedsHuman(reason, detail)`；`HumanReason` 覆盖无凭据、密文损坏、凭据被拒、瑞数拦截、会话失效与页面契约破裂。`SiteResponse` 区分 `Ok / BusinessError / ShieldBlocked / SessionExpired / TransportFailed / SignedRejected`，让调用方按原因决定「重试、验证还是放弃」。

具体边界：

1. **`PageTransport` 保持为 `KTKQ` 的内部适配器**，不再往它上面加站点参数。新站点通过各自的驱动接入 `CampusSession` 背后，不修改课堂链路。
2. **Cookie 清理按站点白名单执行**。每个站点只清自己的认证 Cookie 名；全工程继续禁止 `removeAllCookies()`。清站点 A 不碰站点 B，也永远不碰**瑞数通行证**。
3. **同一进程共享一把 CAS 表单提交互斥锁**。每轮早间同步、每个课堂窗口、每次晚打卡运行里，每个站点最多提交 1 次登录表单；被拒后保留本地加密凭据，不清密文，也不做持久化熔断。
4. **`ensure` 幂等**：成功后再次调用不重载页面、不消耗登录预算；`ShieldBlocked` 时最多在同一页面上下文预热 2 次，之后原样返回，不进入登录。
5. **写操作不重试**。`SiteRequest.idempotent = false` 的请求在传输失败后绝不重试，返回 `TransportFailed`，由调用方先核验状态。
6. **值不入日志**。日志、通知、账本与异常文案只保留脱敏后的位置与原因，不出现 `CASTGC`、`JSESSIONID`、`Authorization`、业务 token 或签名值。

## Considered Options

- **继续扩展 `PageTransport`**：改动小，但会把四个站点的差异堆进课堂适配器，课堂链路的测试面跟着变大；不采纳。
- **每个页面各建一个会话对象**：实现快，但登录预算、Cookie 白名单与日志脱敏会各写一份，正是本 ADR 要消除的分叉；不采纳。
- **统一清空全部 Cookie 再重新登录**：能掩盖站点间的 Cookie 问题，但会清掉瑞数通行证并放大登录频率；明确禁止。

## 边界与后果

- 本 ADR 只定义会话接缝，不含任何 UI；四个只读工具在 `CampusReadouts` 之上，晚打卡在 `LateCheckInDuty` 之上。
- 纯 JVM 测试覆盖 `ensure` / `call` 的语义：瑞数最多 2 次预热、会话失效最多 1 次表单提交、被拒保留密文、跨站点 Cookie 清理互不影响、写请求传输失败不重试、六类返回值。
- WebView 里的 token 注入、盾牌动态参数与真实 Cookie 域属于真机 / 模拟器适配器测试，不在 JVM 里假造。
- 代价是新增一层接口与四套驱动；换来的是一个站点失效不再牵连其他站点，且「清哪个站点的 Cookie」有唯一可审计的名单。
