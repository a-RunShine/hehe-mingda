package edu.swun.aci.clockin

import edu.swun.aci.signer.Clock
import edu.swun.aci.signer.RunLog
import edu.swun.aci.signer.Sleeper
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * 晚打卡的前台轮询会话（ADR-0018）。
 *
 * 与课堂的窗口值守会话并列：每 [pollIntervalMillis] 一轮（默认 1 分钟），直到触发
 * 任一停止条件。顺利时第一轮几秒内提交并核验成功、当轮退出。
 *
 * 停止条件严格分三类：
 *  1. **正常收工**：提交并核验通过、服务端确认已打卡、服务端明确今日无需打卡或无时段；
 *  2. **继续轮询**：断网/查询时段或状态临时失败、当前早于当天开窗时刻、已回包成功待核对
 *     （仅继续核验，绝不再次提交）、提交传输失败或进程中断（下轮先查状态确认未打卡再补提）；
 *  3. **立刻停止并告警**：登录失效、风控/验证码、提交点在围栏外、
 *     服务端业务明确拒绝（`code != 0`，绝不自动补异常）、本地账本损坏且核验不到记录、
 *     到达当天时段截止时刻（查不到截止时刻时由 [LateCheckInSchedule] 按 23:50 兜底）。
 *
 * 本类不决定 [deadline]：时段截止来自服务端当天时段，查不到时调用方按 23:50 兜底
 * （见 [resolveDeadline]）。本类只保证：`now >= deadline` 时绝不再提交，直接收口。
 */
class LateCheckInPollingSession(
    private val duty: LateCheckInDuty,
    private val clock: Clock,
    private val sleeper: Sleeper,
    private val runLog: RunLog,
) {

    /** 一次轮询的收口：最终结局、在里面跑了几轮、停在哪个时刻。 */
    data class PollResult(
        val outcome: ClockInOutcome,
        val rounds: Int,
        val stoppedAt: LocalDateTime,
    )

    suspend fun runPolling(
        date: LocalDate,
        deadline: LocalDateTime,
        pollIntervalMillis: Long = POLL_INTERVAL_MILLIS,
        /**
         * 调用方在拉起轮询前已经查到的本轮计划（例如 [LateCheckInRuntime.runPolling] 为算
         * 截止时刻刚查过）。首轮直接消费它，避免 21:30 准点醒来后连续查两遍时段 / 状态
         * 白白拉长首次提交的时间；之后每轮仍由本轮查询决定，不信任过期计划。
         */
        initialPlan: ClockInPlan? = null,
    ): PollResult {
        var rounds = 0
        var last: ClockInOutcome? = null
        var pendingPlan: ClockInPlan? = initialPlan
        while (true) {
            val now = clock.currentLocalDateTime()
            if (!now.isBefore(deadline)) {
                runLog.append("晚打卡轮询：到达截止时刻（$deadline），停止")
                return PollResult(
                    outcome = last ?: ClockInOutcome.Failed("到达晚打卡截止时刻，仍未打上"),
                    rounds = rounds,
                    stoppedAt = now,
                )
            }
            rounds += 1
            val planForRound = pendingPlan
            pendingPlan = null
            when (val step = round(date, now, planForRound)) {
                is PollStep.Stop -> {
                    return PollResult(outcome = step.outcome, rounds = rounds, stoppedAt = now)
                }
                is PollStep.Continue -> {
                    if (step.outcome != null) last = step.outcome
                    val wait = waitMillis(now, deadline, pollIntervalMillis)
                    if (wait <= 0L) {
                        val at = clock.currentLocalDateTime()
                        runLog.append("晚打卡轮询：到达截止时刻（$deadline），停止")
                        return PollResult(
                            outcome = last ?: ClockInOutcome.Failed("到达晚打卡截止时刻，仍未打上"),
                            rounds = rounds,
                            stoppedAt = at,
                        )
                    }
                    runLog.append("晚打卡轮询：第 $rounds 轮未收工，${wait / 1000} 秒后下一轮")
                    sleeper.sleep(wait)
                }
            }
        }
    }

    private suspend fun round(
        date: LocalDate,
        now: LocalDateTime,
        precomputedPlan: ClockInPlan? = null,
    ): PollStep {
        val plan = precomputedPlan ?: try {
            duty.plan(date, now)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            runLog.append("晚打卡轮询：规划异常（" + error.javaClass.simpleName + "），下一轮重试")
            return PollStep.Continue(null)
        }
        return when (plan) {
            is ClockInPlan.Unavailable -> when (plan.reason) {
                ClockInUnavailable.NOT_NEEDED ->
                    PollStep.Stop(ClockInOutcome.NotNeeded)
                ClockInUnavailable.ALREADY_DONE ->
                    PollStep.Stop(ClockInOutcome.AlreadyDone)
                ClockInUnavailable.WINDOW_ABSENT ->
                    PollStep.Stop(ClockInOutcome.NotNeeded)
                ClockInUnavailable.SESSION_UNAVAILABLE ->
                    PollStep.Stop(
                        ClockInOutcome.NeedsHuman(
                            ClockInHumanReason.SESSION_EXPIRED,
                            "公寓系统登录态已失效，需要重新登录",
                        ),
                    )
                ClockInUnavailable.WINDOW_CLOSED ->
                    PollStep.Stop(ClockInOutcome.OutsideWindow)
                ClockInUnavailable.WINDOW_NOT_PUBLISHED,
                ClockInUnavailable.UNKNOWN,
                -> {
                    runLog.append("晚打卡轮询：时段暂不可用（${plan.reason}），下一轮重试")
                    PollStep.Continue(null)
                }
            }
            is ClockInPlan.Ready -> runReady(plan, now)
        }
    }

    private suspend fun runReady(plan: ClockInPlan.Ready, now: LocalDateTime): PollStep {
        if (now.isBefore(LocalDateTime.of(plan.date, plan.window.start))) {
            runLog.append("晚打卡轮询：尚未开窗（${plan.window.start}），等待")
            return PollStep.Continue(null)
        }
        if (!now.isBefore(LocalDateTime.of(plan.date, plan.window.end))) {
            runLog.append("晚打卡轮询：已过当天时段截止，停止")
            return PollStep.Stop(ClockInOutcome.OutsideWindow)
        }
        val outcome = try {
            duty.run(plan)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            runLog.append("晚打卡轮询：执行异常（" + error.javaClass.simpleName + "），下一轮重试")
            return PollStep.Continue(null)
        }
        return when (outcome) {
            // 正常收工：本轮即停。
            is ClockInOutcome.Submitted,
            ClockInOutcome.AlreadyDone,
            ClockInOutcome.NotNeeded,
            -> PollStep.Stop(outcome)
            // 临时态：下一轮继续（SubmittedUnverified 只核验不重提，由账本保证）。
            is ClockInOutcome.SubmittedUnverified,
            is ClockInOutcome.Failed,
            ClockInOutcome.OutsideWindow,
            -> {
                runLog.append("晚打卡轮询：本轮未收工（${outcome.javaClass.simpleName}），下一轮重试")
                PollStep.Continue(outcome)
            }
            // 硬错误：立刻停止并告警，绝不反复撞风控。
            is ClockInOutcome.NeedsHuman,
            ClockInOutcome.OutsideFence,
            -> PollStep.Stop(outcome)
        }
    }

    private fun waitMillis(
        now: LocalDateTime,
        deadline: LocalDateTime,
        pollIntervalMillis: Long,
    ): Long {
        val untilDeadline = java.time.Duration.between(now, deadline).toMillis()
        return minOf(pollIntervalMillis.coerceAtLeast(0L), untilDeadline.coerceAtLeast(0L))
    }

    private sealed class PollStep {
        data class Continue(val outcome: ClockInOutcome?) : PollStep()
        data class Stop(val outcome: ClockInOutcome) : PollStep()
    }

    companion object {
        /** 轮询节拍：每 1 分钟一轮（唯一来源见 [LateCheckInSchedule]）。 */
        const val POLL_INTERVAL_MILLIS: Long = LateCheckInSchedule.POLL_INTERVAL_MILLIS

        /** 查不到当天时段截止时刻时的兜底收工时刻（唯一来源见 [LateCheckInSchedule]）。 */
        val FALLBACK_END_TIME: LocalTime = LateCheckInSchedule.FALLBACK_END_TIME

        /**
         * 按当天时段（或 23:50 兜底）算出本轮轮询的截止时刻。
         *
         * 时段有明确结束就用它；时段未知（查询失败 / 无缓存）时按当天 23:50 兜底，
         * 避免半夜无休止轮询。
         */
        fun resolveDeadline(window: ClockInWindow?, date: LocalDate): LocalDateTime =
            LateCheckInSchedule.resolveDeadline(window, date)
    }
}
