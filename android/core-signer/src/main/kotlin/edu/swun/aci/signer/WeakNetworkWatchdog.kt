package edu.swun.aci.signer

/** 弱网状态机：单窗口内连续传输失败满阈值告警一次，健康一轮即清零（随 [WindowDuty] 新建）。 */
internal class WeakNetworkWatchdog(
    private val thresholdMillis: Long = WEAK_NETWORK_THRESHOLD_MILLIS,
) {

    private var failingSinceMillis: Long? = null
    private var alerted: Boolean = false

    /** 记录一次失败；返回 true 表示**本轮刚越过阈值**，调用点应当告警一次。 */
    fun recordFailure(nowEpochMillis: Long): Boolean {
        val since = failingSinceMillis ?: nowEpochMillis.also { failingSinceMillis = it }
        if (alerted) return false
        if (nowEpochMillis - since >= thresholdMillis) {
            alerted = true
            return true
        }
        return false
    }

    /** 记录一次健康轮：计时与告警标记一起清零（下一次独立故障要能再告警）。 */
    fun recordSuccess() {
        failingSinceMillis = null
        alerted = false
    }

    val alarming: Boolean get() = alerted

    /** 本次故障已持续多久（毫秒）；没有故障时为 0。 */
    fun failingFor(nowEpochMillis: Long): Long {
        val since = failingSinceMillis ?: return 0L
        return (nowEpochMillis - since).coerceAtLeast(0L)
    }

    companion object {
        /** 连续失败满 3 分钟触发弱网告警。 */
        const val WEAK_NETWORK_THRESHOLD_MILLIS: Long = 180_000L
    }
}
