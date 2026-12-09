package edu.swun.aci.clockin

import edu.swun.aci.signer.session.SiteReadiness
import java.time.LocalDate

/**
 * 晚打卡的内部 seam（只对 `:core-clockin` 的测试与 `:app` 适配器可见）。
 *
 * 远程接缝仍然是 `CampusSession`；这里只描述「拿时段 / 拿状态 / 触发 / 核验」四件事，
 * 具体走哪个页面、哪个接口、怎么过盾，全部留在适配器里。
 */
interface ClockInGateway {

    /** 站点是否可用。会话失效 / 瑞数 / 凭据被拒都从这里出来。 */
    suspend fun readiness(): SiteReadiness

    /** 查当天时段；查不到返回 null，不猜一个默认时段。 */
    suspend fun window(today: LocalDate): ClockInWindow?

    /** 查 `isNeedClock` / `isClock`。 */
    suspend fun status(): ClockInStatusFacts

    /**
     * 触发页面同款提交。**只有 `code == 0` 才返回 [ClockInTriggerResult.Accepted]**。
     *
     * 实现绝不在这里调用异常打卡接口；业务非 0 一律回
     * [ClockInTriggerResult.BusinessRejected]。
     */
    suspend fun triggerCheckIn(point: ClockInPoint): ClockInTriggerResult

    /** 提交后核验当天记录；核验不到返回 null。 */
    suspend fun verifyRecord(today: LocalDate): ClockInRecord?
}

/**
 * 晚打卡的独立存储：配置、提交点、按日随机种子、按日账本、通知去重。
 *
 * 与课堂的 `StateStore` 完全分开：不往 `SignerConfig` 加字段，也不复用课堂账本。
 */
interface ClockInStore {

    suspend fun loadConfig(): ClockInConfig

    suspend fun saveConfig(config: ClockInConfig)

    /** 用户在地图上选的点；null = 还没选过，用 [ClockInPoint.DEFAULT]。 */
    suspend fun loadPoint(): ClockInPoint?

    suspend fun savePoint(point: ClockInPoint)

    /** 按日期持久化的随机种子；同一天重排必须沿用同一个结果。 */
    suspend fun loadRandomSeed(date: LocalDate): Long?

    suspend fun saveRandomSeed(date: LocalDate, seed: Long)

    suspend fun loadLedger(date: LocalDate): ClockInLedgerEntry?

    suspend fun saveLedger(entry: ClockInLedgerEntry)

    /** 当天已经发过的通知原因键（同一天同一原因只出现一次）。 */
    suspend fun loadNotified(date: LocalDate): Set<String>

    suspend fun markNotified(date: LocalDate, reason: String)
}

/**
 * 通知端口。模块只搬事实，渠道、声音与点按跳转由 `:app` 决定。
 *
 * [reason] 是去重键（例如 `verified` / `unverified` / `needs_human` / `failed`）。
 */
interface ClockInNotifier {
    suspend fun notifyOutcome(date: LocalDate, outcome: ClockInOutcome, pointName: String)
}

/**
 * 晚打卡值守：与课堂的 `WindowSession` 并列，不是父子关系。
 *
 * `plan` 只查状态与时段，不提交；`run` 可重复调用，账本保证同一自然日最多提交一次。
 */
interface LateCheckInDuty {

    /** 查当天动态时段与状态；不提交。 */
    suspend fun plan(today: LocalDate, now: java.time.LocalDateTime): ClockInPlan

    /** 执行一次晚打卡。`plan` 只是提示，`run` 会重新查状态与时段。 */
    suspend fun run(plan: ClockInPlan.Ready): ClockInOutcome
}
