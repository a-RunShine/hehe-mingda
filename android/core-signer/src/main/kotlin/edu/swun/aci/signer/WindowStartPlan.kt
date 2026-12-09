package edu.swun.aci.signer

import java.time.LocalDateTime

/**
 * 一次窗口值守能够怎么开始 —— **只有两种**：要么拿到合法的周次与收口时刻，
 * 要么带着一句可读的原因跳过。
 *
 * 为什么不用「周次 0 + 空课程」表示失败：`beginWindow(0, ...)` 会直接 `require` 抛异常，
 * 而异常在 Service 里只会变成一条 logcat。失败必须是**值**，才能被写进屏内日志。
 *
 * 从 `:app` 的 `ServiceRuntimeLogic` 搬到 `:core-signer`（#213）：它是窗口值守会话的
 * 输入类型，跟着会话走，宿主只负责解析。
 */
sealed class WindowStartPlan {

    /**
     * 可以开始：有效周次、值守课程、收口时刻，以及这一段自己的**计划起点与标识**。
     *
     * [wakeAt] / [spanKey] 允许为 null（闹钟没带收口时刻、快照里也对不上任何一段）：
     * 那时按 [stopAt] 反推一个键，保证账本至少能自洽地记住「这是哪一段」。
     */
    data class Ready(
        val week: Int,
        val courses: List<CourseScheduleItem>,
        val stopAt: LocalDateTime,
        val wakeAt: LocalDateTime? = null,
        val spanKey: String? = null,
    ) : WindowStartPlan()

    /** 不能开始：[reason] 直接进「最近运行日志」，用户不用接电脑就能看到为什么没值守。 */
    data class Unavailable(val reason: String) : WindowStartPlan()
}
