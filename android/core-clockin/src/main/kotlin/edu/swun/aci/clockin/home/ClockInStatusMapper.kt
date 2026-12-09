package edu.swun.aci.clockin.home

import edu.swun.aci.clockin.ClockInLedgerEntry
import edu.swun.aci.clockin.ClockInOutcome
import edu.swun.aci.clockin.ClockInPhase
import edu.swun.aci.clockin.ClockInPlan
import edu.swun.aci.clockin.ClockInUnavailable
import edu.swun.aci.clockin.LateCheckInUiState
import java.time.LocalDateTime

/**
 * 晚打卡事实 → 五态的**唯一**映射（#356）。
 *
 * 硬规则只有一条：**未核验不得写成 [ClockInStatus.DONE]**。回包成功但核验不到记录、
 * 提交中断、业务拒绝，全部是 [ClockInStatus.VERIFY_REQUIRED]；只有核验通过才算完成。
 */
object ClockInStatusMapper {

    /**
     * 五态的中文短标签：首页半卡、详情弹层与测试都从这里取，**不再各写一份**。
     * 这是一条「事实 → 用户看到的五个词」的唯一映射。
     */
    fun label(status: ClockInStatus): String = when (status) {
        ClockInStatus.NOT_YET -> "未到时段"
        ClockInStatus.READY -> "可以打卡"
        ClockInStatus.DONE -> "已打卡"
        ClockInStatus.CLOSED -> "已截止"
        ClockInStatus.VERIFY_REQUIRED -> "需验证"
    }

    /**
     * 五态 → 详情弹层的界面状态。两个枚举一一对应；抽出来是为了让
     * 「两处投影对同一输入结论一致」可以被测试直接断言。
     */
    fun uiState(status: ClockInStatus): LateCheckInUiState = when (status) {
        ClockInStatus.NOT_YET -> LateCheckInUiState.NOT_YET
        ClockInStatus.READY -> LateCheckInUiState.READY
        ClockInStatus.DONE -> LateCheckInUiState.DONE
        ClockInStatus.CLOSED -> LateCheckInUiState.CLOSED
        ClockInStatus.VERIFY_REQUIRED -> LateCheckInUiState.VERIFY_REQUIRED
    }

    fun of(
        lastOutcome: ClockInOutcome? = null,
        plan: ClockInPlan? = null,
        ledger: ClockInLedgerEntry? = null,
        now: LocalDateTime = LocalDateTime.MIN,
    ): ClockInStatus {
        // 账本是最硬的事实：进程重启后 outcome 已经丢了，账本还在。
        when (ledger?.phase) {
            ClockInPhase.VERIFIED -> return ClockInStatus.DONE
            ClockInPhase.SUBMITTED -> return ClockInStatus.VERIFY_REQUIRED
            ClockInPhase.ATTEMPTING -> return ClockInStatus.VERIFY_REQUIRED
            ClockInPhase.FAILED -> return ClockInStatus.VERIFY_REQUIRED
            null -> Unit
        }

        when (lastOutcome) {
            is ClockInOutcome.Submitted -> return ClockInStatus.DONE
            is ClockInOutcome.SubmittedUnverified -> return ClockInStatus.VERIFY_REQUIRED
            is ClockInOutcome.NeedsHuman -> return ClockInStatus.VERIFY_REQUIRED
            is ClockInOutcome.Failed -> return ClockInStatus.VERIFY_REQUIRED
            ClockInOutcome.OutsideFence -> return ClockInStatus.VERIFY_REQUIRED
            ClockInOutcome.AlreadyDone -> return ClockInStatus.DONE
            ClockInOutcome.NotNeeded -> return ClockInStatus.NOT_YET
            ClockInOutcome.OutsideWindow -> return ClockInStatus.CLOSED
            null -> Unit
        }

        return when (plan) {
            is ClockInPlan.Ready -> when {
                now.toLocalTime().isBefore(plan.window.start) -> ClockInStatus.NOT_YET
                plan.window.contains(now) -> ClockInStatus.READY
                else -> ClockInStatus.CLOSED
            }
            is ClockInPlan.Unavailable -> when (plan.reason) {
                ClockInUnavailable.NOT_NEEDED -> ClockInStatus.NOT_YET
                ClockInUnavailable.ALREADY_DONE -> ClockInStatus.DONE
                ClockInUnavailable.WINDOW_NOT_PUBLISHED -> ClockInStatus.NOT_YET
                ClockInUnavailable.WINDOW_ABSENT -> ClockInStatus.NOT_YET
                ClockInUnavailable.WINDOW_CLOSED -> ClockInStatus.CLOSED
                ClockInUnavailable.SESSION_UNAVAILABLE -> ClockInStatus.VERIFY_REQUIRED
                ClockInUnavailable.UNKNOWN -> ClockInStatus.NOT_YET
            }
            null -> ClockInStatus.NOT_YET
        }
    }
}
