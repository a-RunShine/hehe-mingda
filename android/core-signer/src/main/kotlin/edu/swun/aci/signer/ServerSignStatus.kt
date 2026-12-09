package edu.swun.aci.signer

/**
 * 服务端可签状态（#296）：某一时刻 `signin/checkAllowSign` 对某教学班的结论。
 *
 * 它是一次判定的瞬时结果，不是时间区间：不等于**可签时段**，也不等于**活动有效期**。
 * 只用来展示与「现在能不能签」的判断，**不门禁轮询**——服务端说「不在时间」时，
 * 本地照常按可签时段轮询，因为活动可能稍后才开始（见 ADR-0010）。
 *
 * 归一规则只认已知取值；未知 / 缺失一律返回 null，让调用点回退本地推算，
 * 不猜一个看起来正常的状态。
 */
enum class ServerSignStatus(val wire: String) {

    /** `IS_ALLOW` / `IS_SIGNING`：服务端当前允许签到。 */
    ALLOW("IS_ALLOW"),

    /** 活动存在，但服务端认为还没到签到时间。 */
    NOT_IN_TIME("NOT_IN_TIME"),

    /** 活动存在，但当前坐标不在允许范围。 */
    NOT_IN_SCOPE("NOT_IN_SCOPE"),

    /** 该活动的签到次数已用完。 */
    LIMIT_OVER("SIGN_LIMIT_OVER"),
    ;

    companion object {

        /**
         * 服务端 `data.status` 原文 -> 归一状态。
         *
         * `IS_SIGNING` 与 `IS_ALLOW` 都是「可签」，两者对用户是同一件事；
         * `SIGN_LIMIT_OVER` 归一成 [LIMIT_OVER]，wire 原文仍留在探针里。
         */
        fun fromWire(wire: String?): ServerSignStatus? = when (wire?.trim()) {
            "IS_ALLOW", "IS_SIGNING" -> ALLOW
            "NOT_IN_TIME" -> NOT_IN_TIME
            "NOT_IN_SCOPE" -> NOT_IN_SCOPE
            "SIGN_LIMIT_OVER" -> LIMIT_OVER
            else -> null
        }
    }
}

/**
 * 一轮探测里由 `checkAllowSign` 探针与 `signin/detail` 产出的展示事实（#296）。
 *
 * 事实按**活动**归属：只要还选中同一个活动，跨轮次保留；换成另一个活动或整轮没有
 * 选中任何活动时才清空——这样签到成功后活动仍在进行时，首页还能继续倒数活动剩余时间。
 *
 * [activityId] 只用于判断「是不是同一个活动」，不落盘：账本只存状态与绝对到期时刻，
 * 首页不按活动 id 区分文案。
 */
internal class ServerSignFacts {
    var activityId: String? = null
    var serverSignStatus: ServerSignStatus? = null

    /**
     * 活动绝对到期时刻（epoch 毫秒）。存绝对时刻而不是「剩余秒」，跨轮次保留时才不会
     * 冻结在第一次读到的值；展示层用 `end - now` 算剩余并 clamp 到 0。
     */
    var activityEndsAtEpochMillis: Long? = null

    fun clear() {
        activityId = null
        serverSignStatus = null
        activityEndsAtEpochMillis = null
    }
}
