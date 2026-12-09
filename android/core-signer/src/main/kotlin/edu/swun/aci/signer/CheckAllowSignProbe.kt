package edu.swun.aci.signer

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * `signin/checkAllowSign` 的只读结论（#221）。
 *
 * 探针仍然只读、不门禁、不改变提交顺序；这里只是把原先写进日事件的
 * `data.status` 变成调用点能拿到的返回值，供提交失败路径区分
 * [SignFailureReason.OUT_OF_SCOPE] 与 [SignFailureReason.UNKNOWN_SERVER_REASON]。
 *
 * [isOutOfScope] 要求两个信号同时成立：HTTP 200，且服务端明确给出 `NOT_IN_SCOPE`。
 * 其它已知状态（`SIGN_LIMIT_OVER` / `NOT_IN_TIME` 等）与未知状态都不算位置不在范围，
 * 由调用方落到「教务没说明原因」。
 */
data class CheckAllowSignProbe(
    val httpStatus: Int,
    /** 服务端 `data.status` 原文；拿不到时为 null。 */
    val serverStatus: String?,
) {
    val isOutOfScope: Boolean
        get() = httpStatus == 200 && serverStatus == SERVER_NOT_IN_SCOPE

    /**
     * 归一后的服务端可签状态（#296）；未知 / 缺失为 null，调用点回退本地推算。
     *
     * 与 [isOutOfScope] 同口径：**只有 HTTP 200 的响应体才算数**。非 200 也可能带
     * `data.status`（探针桥不区分状态码），把它当成事实会让首页显示一个由失败请求产出的
     * 假状态，违反「探测失败时回退本地推算」。
     */
    val signStatus: ServerSignStatus?
        get() = if (httpStatus == 200) ServerSignStatus.fromWire(serverStatus) else null

    companion object {
        const val SERVER_NOT_IN_SCOPE: String = "NOT_IN_SCOPE"

        /** 从原始响应解析；任何结构缺失都退化成「不知道」，不抛异常。 */
        fun from(response: RawProbeResponse): CheckAllowSignProbe = CheckAllowSignProbe(
            httpStatus = response.status,
            serverStatus = (response.body?.get("data") as? JsonObject)
                ?.get("status")
                ?.let { (it as? JsonPrimitive)?.content },
        )
    }
}
