package edu.swun.aci.clockin

import edu.swun.aci.campus.fence.CampusFence
import edu.swun.aci.campus.fence.FenceVerdict
import edu.swun.aci.signer.Clock
import edu.swun.aci.signer.RunLog
import edu.swun.aci.signer.session.HumanReason
import edu.swun.aci.signer.session.SiteReadiness
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * `LateCheckInDuty` 的生产实现。
 *
 * 五条铁律（ADR-0013 未改 + ADR-0018 新增调度与重试边界）在这里落地：
 *  1. 每天动态查时段，不缓存跨天；
 *  2. 提交前写持久化 `Attempting`，提交回包前不标完成；
 *  3. `code == 0` 后必须二次核验，核验不到返回 `SubmittedUnverified`（后续轮只核验不重提）；
 *  4. `code != 0` 一律 `NeedsHuman`，**绝不调用异常打卡接口**；
 *  5. 提交遇传输失败或进程中断时，下一轮先查服务端状态并核验（确认未打卡）后允许再次提交，
 *     不设次数上限；是否已打上以服务端 `isClock` 与记录核验为准。
 *
 * 不读墙钟：`plan` 的 `now` 由调用方传入，`run` 用注入的 [Clock]。不自己等待：
 * 轮询节拍由 [LateCheckInPollingSession] 的 [edu.swun.aci.signer.Sleeper] 驱动。
 */
class DefaultLateCheckInDuty(
    private val gateway: ClockInGateway,
    private val store: ClockInStore,
    private val clock: Clock,
    private val runLog: RunLog,
) : LateCheckInDuty {

    override suspend fun plan(today: LocalDate, now: LocalDateTime): ClockInPlan {
        when (gateway.readiness()) {
            is SiteReadiness.NeedsHuman -> return ClockInPlan.Unavailable(
                ClockInUnavailable.SESSION_UNAVAILABLE,
            )
            is SiteReadiness.Ready -> Unit
        }
        val window = when (val lookup = lookupWindow(today)) {
            is WindowLookup.Published -> lookup.window
            WindowLookup.Absent -> return ClockInPlan.Unavailable(ClockInUnavailable.WINDOW_ABSENT)
            WindowLookup.SessionExpired -> return ClockInPlan.Unavailable(
                ClockInUnavailable.SESSION_UNAVAILABLE,
            )
            WindowLookup.Failed -> return ClockInPlan.Unavailable(
                ClockInUnavailable.WINDOW_NOT_PUBLISHED,
            )
        }
        val status = when (val lookup = lookupStatus()) {
            is StatusLookup.Ready -> lookup.facts
            StatusLookup.SessionExpired -> return ClockInPlan.Unavailable(
                ClockInUnavailable.SESSION_UNAVAILABLE,
            )
            StatusLookup.Failed -> return ClockInPlan.Unavailable(ClockInUnavailable.UNKNOWN)
        }
        if (!status.isNeedClock) return ClockInPlan.Unavailable(ClockInUnavailable.NOT_NEEDED)
        if (status.isClock) {
            // 界面刷新或后续规划查到服务端已打卡时，顺手收口待核对账本。
            closeLedgerByStatus(today, now)
            return ClockInPlan.Unavailable(ClockInUnavailable.ALREADY_DONE)
        }
        if (now.isAfter(endOfDay(window, today))) {
            return ClockInPlan.Unavailable(ClockInUnavailable.WINDOW_CLOSED)
        }
        // ADR-0018：取消随机延迟，目标时刻恒等于时段开始；旧配置的延迟字段只兼容读取，不再参与调度。
        val point = resolvePoint()
        return ClockInPlan.Ready(
            date = today,
            window = window,
            targetAt = LocalDateTime.of(today, window.start),
            point = point,
        )
    }

    override suspend fun run(plan: ClockInPlan.Ready): ClockInOutcome {
        val today = plan.date
        val now = clock.currentLocalDateTime()
        runLog.append("晚打卡：开始执行 ${today}（时段 ${plan.window.start}–${plan.window.end}）")

        // 1) plan 不是授权：会话、时段、状态都必须重新查。
        when (val readiness = gateway.readiness()) {
            is SiteReadiness.NeedsHuman -> {
                return ClockInOutcome.NeedsHuman(
                    reason = readiness.reason.toClockInReason(),
                    detail = ClockInRedaction.scrub(readiness.detail),
                )
            }
            is SiteReadiness.Ready -> Unit
        }

        val window = when (val lookup = lookupWindow(today)) {
            is WindowLookup.Published -> lookup.window
            WindowLookup.Absent -> {
                runLog.append("晚打卡：今天没有晚打卡时段，不提交")
                return ClockInOutcome.OutsideWindow
            }
            WindowLookup.SessionExpired -> return ClockInOutcome.NeedsHuman(
                ClockInHumanReason.SESSION_EXPIRED,
                "公寓系统登录态已失效，需要重新登录",
            )
            WindowLookup.Failed -> return ClockInOutcome.Failed("晚打卡时段查询失败，本次不提交")
        }
        val status = when (val lookup = lookupStatus()) {
            is StatusLookup.Ready -> lookup.facts
            StatusLookup.SessionExpired -> return ClockInOutcome.NeedsHuman(
                ClockInHumanReason.SESSION_EXPIRED,
                "公寓系统登录态已失效，需要重新登录",
            )
            StatusLookup.Failed -> return ClockInOutcome.Failed("晚打卡状态查询失败，本次不提交")
        }
        if (!status.isNeedClock) return ClockInOutcome.NotNeeded
        if (status.isClock) {
            // 状态查询本身也是一次核验：把昨天/刚才留下的 Attempting / Submitted 收口，
            // 否则界面会一直停在「待核对」，尽管服务端已经说打过卡了。
            closeLedgerByStatus(today, now)
            return ClockInOutcome.AlreadyDone
        }
        if (!window.contains(now)) {
            runLog.append("晚打卡：当前不在时段内（${window.start}–${window.end}），不提交")
            return ClockInOutcome.OutsideWindow
        }

        // 2) 提交点只来自默认点或用户保存点，并在运行前做围栏校验。
        val point = resolvePoint()
        if (CampusFence.validate(point.toGcj()) is FenceVerdict.Outside) {
            runLog.append("晚打卡：提交点不在校园围栏内，不提交")
            return ClockInOutcome.OutsideFence
        }

        // 3) 账本：先看今天已经发生过什么。
        //    账本键存在但解析失败时**不能当成「没写过」**：先核验记录，核验不到就转人工，
        //    绝不再提交第二次（CODING_STANDARDS 第 3 条）。
        val existing = try {
            store.loadLedger(today)
        } catch (corrupt: ClockInLedgerCorrupt) {
            return handleCorruptLedger(today, now, point, corrupt)
        }
        if (existing != null) return resumeFromLedger(existing, today, now, point)

        return submitNow(today, now, point)
    }

    /**
     * 写持久化 `Attempting`（**在发出任何提交请求之前**），然后触发一次提交。
     *
     * 调用方必须已经确认：服务端状态 `isClock == false`、仍在时段内、提交点在围栏内。
     * 传输失败时本轮只落 `TRANSPORT_FAILED` 并返回 [ClockInOutcome.Failed]：
     * 下一轮入口会重新查状态，确认未打卡后由 [resumeFromLedger] 再次进入这里，不设次数上限。
     */
    private suspend fun submitNow(
        today: LocalDate,
        now: LocalDateTime,
        point: ClockInPoint,
    ): ClockInOutcome {
        // 4) 写持久化 Attempting，**在发出任何提交请求之前**。
        val attempting = ClockInLedgerEntry(
            date = today,
            attemptAt = now,
            point = point,
            phase = ClockInPhase.ATTEMPTING,
            result = ClockInResult.PENDING,
        )
        store.saveLedger(attempting)
        runLog.append("晚打卡：已写入 Attempting 账本")

        // 5) 触发页面同款提交。
        val triggered = try {
            gateway.triggerCheckIn(point)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ClockInTriggerResult.TransportFailed(error.javaClass.simpleName)
        }

        return when (triggered) {
            ClockInTriggerResult.Accepted -> finishAccepted(attempting, today)
            is ClockInTriggerResult.BusinessRejected -> {
                val detail = ClockInRedaction.scrub(
                    "业务返回 code=${triggered.code}：" + triggered.message,
                )
                store.saveLedger(
                    attempting.copy(
                        phase = ClockInPhase.FAILED,
                        result = ClockInResult.BUSINESS_REJECTED,
                        detail = detail,
                    ),
                )
                runLog.append("晚打卡：业务拒绝，转人工（code=${triggered.code}）")
                ClockInOutcome.NeedsHuman(ClockInHumanReason.BUSINESS_REJECTED, detail)
            }
            is ClockInTriggerResult.Rejected -> {
                val detail = ClockInRedaction.scrub(triggered.detail)
                store.saveLedger(
                    attempting.copy(
                        phase = ClockInPhase.FAILED,
                        result = ClockInResult.NEEDS_HUMAN,
                        detail = detail,
                    ),
                )
                ClockInOutcome.NeedsHuman(triggered.reason, detail)
            }
            is ClockInTriggerResult.TransportFailed -> {
                val detail = ClockInRedaction.scrub(triggered.detail)
                store.saveLedger(
                    attempting.copy(
                        phase = ClockInPhase.FAILED,
                        result = ClockInResult.TRANSPORT_FAILED,
                        detail = detail,
                    ),
                )
                // 本轮止步：下一轮入口重新查服务端状态，确认未打卡后再次进入提交，不设次数上限。
                runLog.append("晚打卡：提交传输失败，本轮收口，下一轮确认未打卡后补提")
                ClockInOutcome.Failed(detail)
            }
        }
    }

    /**
     * 账本损坏：先核验今天到底有没有记录，核验不到就转人工，**绝不重新提交**。
     *
     * 损坏时「上次到底提没提」已不可考；再写一条 Attempting 等于冒第二次提交的风险。
     */
    private suspend fun handleCorruptLedger(
        today: LocalDate,
        now: LocalDateTime,
        point: ClockInPoint,
        error: ClockInLedgerCorrupt,
    ): ClockInOutcome {
        runLog.append("晚打卡：本地账本损坏（" + error.javaClass.simpleName + "），先核验，不重提")
        when (val lookup = lookupVerify(today)) {
            is VerifyLookup.Found -> {
                store.saveLedger(
                    ClockInLedgerEntry(
                        date = today,
                        attemptAt = now,
                        point = point,
                        phase = ClockInPhase.VERIFIED,
                        result = ClockInResult.SUCCESS,
                        verifiedAt = now,
                        detail = "账本损坏后核验到记录，已重新收口",
                    ),
                )
                return ClockInOutcome.Submitted(lookup.record)
            }
            VerifyLookup.NotFound,
            is VerifyLookup.Failed,
            -> return ClockInOutcome.NeedsHuman(
                ClockInHumanReason.LEDGER_CORRUPT,
                "本地账本损坏，本次没有提交；请先到官方入口核对今天是否已经打过卡",
            )
        }
    }

    /**
     * 服务端 `isClock = true` 时收口本地账本，确保首页只读本地也能立刻反映「已打卡」。
     *
     * 覆盖三种场景：本地无账本（校方官方入口/其他设备已打卡）、待核对（Attempting / Submitted）、
     * 或此前失败（Failed）。已经 VERIFIED 时幂等跳过。
     */
    private suspend fun closeLedgerByStatus(today: LocalDate, now: LocalDateTime) {
        // 状态查询已经确认打过卡：账本损坏也不影响这个结论，忽略即可。
        val existing = try {
            store.loadLedger(today)
        } catch (corrupt: ClockInLedgerCorrupt) {
            runLog.append("晚打卡：账本损坏（" + corrupt.javaClass.simpleName + "），但服务端已确认打卡")
            return
        }
        if (existing?.phase == ClockInPhase.VERIFIED) return
        val entry = if (existing != null) {
            existing.copy(
                phase = ClockInPhase.VERIFIED,
                result = ClockInResult.SUCCESS,
                verifiedAt = now,
                detail = "状态查询确认今天已打卡",
            )
        } else {
            ClockInLedgerEntry(
                date = today,
                attemptAt = now,
                point = resolvePoint(),
                phase = ClockInPhase.VERIFIED,
                result = ClockInResult.SUCCESS,
                verifiedAt = now,
                detail = "状态查询确认今天已打卡",
            )
        }
        store.saveLedger(entry)
    }

    /**
     * 按账本恢复本轮动作（ADR-0018）。
     *
     * 到这里时，本轮入口已经重新查过服务端状态（`isClock == false`）与时段：
     *  - `ATTEMPTING`（上次提交中断）与 `FAILED/TRANSPORT_FAILED`（上次传输失败）：
     *    先核验记录；核验到则直接收口成功，核验不到则确认服务端未打卡，允许再次提交，不设次数上限；
     *  - `SUBMITTED`（已回包成功待核对）：后续轮只核验，**绝不重复提交**；
     *  - `BUSINESS_REJECTED / NEEDS_HUMAN`：立刻停止，绝不补异常。
     */
    private suspend fun resumeFromLedger(
        entry: ClockInLedgerEntry,
        today: LocalDate,
        now: LocalDateTime,
        point: ClockInPoint,
    ): ClockInOutcome = when (entry.phase) {
        ClockInPhase.ATTEMPTING -> {
            runLog.append("晚打卡：发现未完成的 Attempting，先核验记录")
            retryAfterVerify(entry, today, now, point, "进程中断后核验到记录")
        }
        ClockInPhase.VERIFIED -> ClockInOutcome.AlreadyDone
        ClockInPhase.SUBMITTED -> {
            // 已回包成功待核对：本轮只核验，绝不重复提交；核验到即收口成功。
            runLog.append("晚打卡：今天已提交待核对，只核验不重提")
            when (val lookup = lookupVerify(today)) {
                is VerifyLookup.Found -> {
                    store.saveLedger(
                        entry.copy(
                            phase = ClockInPhase.VERIFIED,
                            result = ClockInResult.SUCCESS,
                            verifiedAt = now,
                            detail = "待核对后核验到记录，已收口",
                        ),
                    )
                    ClockInOutcome.Submitted(lookup.record)
                }
                VerifyLookup.NotFound -> ClockInOutcome.SubmittedUnverified("今天已提交，记录待核对")
                is VerifyLookup.Failed -> ClockInOutcome.SubmittedUnverified(
                    "今天已提交，核验查询失败（${lookup.detail}），稍后再核对",
                )
            }
        }
        ClockInPhase.FAILED -> when (entry.result) {
            ClockInResult.TRANSPORT_FAILED -> {
                runLog.append("晚打卡：上轮传输失败，先核验再决定是否补提")
                retryAfterVerify(entry, today, now, point, "传输失败后核验到记录，已落上")
            }
            ClockInResult.BUSINESS_REJECTED -> ClockInOutcome.NeedsHuman(
                ClockInHumanReason.BUSINESS_REJECTED,
                entry.detail.ifBlank { "今天的提交被业务拒绝" },
            )
            ClockInResult.NEEDS_HUMAN -> ClockInOutcome.NeedsHuman(
                ClockInHumanReason.UNKNOWN,
                entry.detail.ifBlank { "今天的提交需要人工处理" },
            )
            else -> ClockInOutcome.Failed(entry.detail.ifBlank { "今天的提交失败" })
        }
    }

    /**
     * 中断 / 传输失败后的恢复：先核验，确认未打卡才补提。
     *
     * 核验到记录 → 直接收口成功（上次其实已落上，不再提交第二次）；
     * 核验不到 → 本轮入口已确认服务端 `isClock == false`，视为「服务端明确未打卡」，
     * 覆盖旧账本写一条新的 `Attempting` 后再次提交。
     */
    private suspend fun retryAfterVerify(
        entry: ClockInLedgerEntry,
        today: LocalDate,
        now: LocalDateTime,
        point: ClockInPoint,
        verifiedDetail: String,
    ): ClockInOutcome {
        return when (val lookup = lookupVerify(today)) {
            is VerifyLookup.Found -> {
                store.saveLedger(
                    entry.copy(
                        phase = ClockInPhase.VERIFIED,
                        result = ClockInResult.SUCCESS,
                        verifiedAt = now,
                        detail = verifiedDetail,
                    ),
                )
                ClockInOutcome.Submitted(lookup.record)
            }
            VerifyLookup.NotFound -> {
                runLog.append("晚打卡：核验无记录且服务端未打卡，允许再次提交")
                // 补提使用本轮最新校验通过的点位（用户可能已经换点），不能沿用旧账本里的点位。
                return submitNow(today, now, point)
            }
            is VerifyLookup.Failed -> {
                // 核验接口本身出错时「上次到底落上没有」未知，绝不重提，留给下一轮再核验。
                runLog.append("晚打卡：核验查询失败（${lookup.detail}），本次不重提，下一轮再核验")
                ClockInOutcome.Failed("核验记录查询失败（${lookup.detail}），本次不重提")
            }
        }
    }

    /** `code == 0` 之后必须核验；核验不到不显示成功。 */
    private suspend fun finishAccepted(
        attempting: ClockInLedgerEntry,
        today: LocalDate,
    ): ClockInOutcome {
        val submittedAt = clock.currentLocalDateTime()
        store.saveLedger(
            attempting.copy(
                phase = ClockInPhase.SUBMITTED,
                result = ClockInResult.SUBMITTED_UNVERIFIED,
                detail = "回包成功，等待核验",
            ),
        )
        return when (val lookup = lookupVerify(today)) {
            is VerifyLookup.Found -> {
                val verifiedAt = clock.currentLocalDateTime()
                store.saveLedger(
                    attempting.copy(
                        phase = ClockInPhase.VERIFIED,
                        result = ClockInResult.SUCCESS,
                        verifiedAt = verifiedAt,
                        detail = "已核验到当天记录",
                    ),
                )
                runLog.append("晚打卡：提交成功且已核验（提交于 ${submittedAt.toLocalTime()}）")
                ClockInOutcome.Submitted(lookup.record)
            }
            VerifyLookup.NotFound -> {
                runLog.append("晚打卡：提交回包成功，但核验不到记录")
                ClockInOutcome.SubmittedUnverified("提交回包成功，但核验不到当天记录")
            }
            is VerifyLookup.Failed -> {
                runLog.append("晚打卡：提交回包成功，但核验查询失败（${lookup.detail}）")
                ClockInOutcome.SubmittedUnverified("提交回包成功，但核验查询失败（${lookup.detail}）")
            }
        }
    }

    private suspend fun resolvePoint(): ClockInPoint =
        store.loadPoint() ?: ClockInPoint.DEFAULT

    private sealed class WindowLookup {
        data class Published(val window: ClockInWindow) : WindowLookup()
        data object Absent : WindowLookup()
        data object SessionExpired : WindowLookup()
        data object Failed : WindowLookup()
    }

    private sealed class StatusLookup {
        data class Ready(val facts: ClockInStatusFacts) : StatusLookup()
        data object SessionExpired : StatusLookup()
        data object Failed : StatusLookup()
    }

    /**
     * 区分「今天没有时段」与「时段查询失败」。
     *
     * 这两件事在界面上是两句不同的话（「今日无晚打卡时段」 vs 「时段未取到，可重试」），
     * 压成一个 `null` 就只能猜。适配器用 [ClockInWindowUnavailable] 表示失败，
     * 用 [ClockInSessionExpired] 表示登录态失效，返回 `null` 表示服务端明确没有时段。
     */
    private suspend fun lookupWindow(today: LocalDate): WindowLookup = try {
        gateway.window(today)?.let { WindowLookup.Published(it) } ?: WindowLookup.Absent
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (expired: ClockInSessionExpired) {
        runLog.append("晚打卡：时段查询会话失效（" + expired.message.orEmpty() + "）")
        WindowLookup.SessionExpired
    } catch (error: ClockInWindowUnavailable) {
        runLog.append("晚打卡：时段查询失败（" + error.message.orEmpty() + "）")
        WindowLookup.Failed
    } catch (error: Exception) {
        runLog.append("晚打卡：时段查询异常（" + error.javaClass.simpleName + "）")
        WindowLookup.Failed
    }

    private suspend fun lookupStatus(): StatusLookup = try {
        StatusLookup.Ready(gateway.status())
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (expired: ClockInSessionExpired) {
        runLog.append("晚打卡：状态查询会话失效（" + expired.message.orEmpty() + "）")
        StatusLookup.SessionExpired
    } catch (error: Exception) {
        runLog.append("晚打卡：状态查询异常（" + error.javaClass.simpleName + "）")
        StatusLookup.Failed
    }

    private sealed class VerifyLookup {
        data class Found(val record: ClockInRecord) : VerifyLookup()
        data object NotFound : VerifyLookup()
        data class Failed(val detail: String) : VerifyLookup()
    }

    /**
     * 区分「核验到记录」「服务端确认无记录」与「核验接口出错」。
     *
     * 把异常吞成 `null` 会把断网误判成未打卡，进而在上一轮提交其实已落上时发出第二次提交。
     */
    private suspend fun lookupVerify(today: LocalDate): VerifyLookup = try {
        gateway.verifyRecord(today)?.let { VerifyLookup.Found(it) } ?: VerifyLookup.NotFound
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        val detail = ClockInRedaction.scrub(error.javaClass.simpleName)
        runLog.append("晚打卡：核验异常（$detail）")
        VerifyLookup.Failed(detail)
    }

    private fun endOfDay(window: ClockInWindow, date: LocalDate): LocalDateTime =
        LocalDateTime.of(date, window.end)

    private fun HumanReason.toClockInReason(): ClockInHumanReason = when (this) {
        HumanReason.NO_CREDENTIAL -> ClockInHumanReason.NO_CREDENTIAL
        HumanReason.CREDENTIAL_CORRUPT -> ClockInHumanReason.CREDENTIAL_CORRUPT
        HumanReason.CREDENTIAL_REJECTED -> ClockInHumanReason.CREDENTIAL_REJECTED
        HumanReason.SHIELD_BLOCKED -> ClockInHumanReason.SHIELD_BLOCKED
        HumanReason.SESSION_EXPIRED -> ClockInHumanReason.SESSION_EXPIRED
        HumanReason.PAGE_CONTRACT_BROKEN -> ClockInHumanReason.PAGE_CONTRACT_BROKEN
    }
}
