package edu.swun.aci.signer

/**
 * 漏签只在四件事同时成立时发：自动值守开着、课表已同步、老师确实发过活动、
 * 可签时段已经结束（或该活动自己已经结束）且没有成功记录。
 *
 * 从 `:app` 的 `notify/NotifyProducers.kt` 搬到 `:core-signer`（#213）：它是纯判定，
 * 窗口值守会话收口时要调它，且必须能在 JVM 单测里覆盖。
 */
data class MissedSignQuery(
    val autoDutyOn: Boolean,
    val scheduleSynced: Boolean,
    val activityDiscovered: Boolean,
    val windowClosed: Boolean,
    val signedSuccess: Boolean,
    val activityClosed: Boolean = false,
)

object MissedSignPolicy {
    fun shouldAlert(query: MissedSignQuery): Boolean {
        if (!query.autoDutyOn) return false
        if (!query.scheduleSynced) return false
        if (query.signedSuccess) return false
        if (!query.activityDiscovered) return false
        return query.windowClosed || query.activityClosed
    }
}
