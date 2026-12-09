package edu.swun.aci.signer

import kotlinx.coroutines.CancellationException
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 一次窗口闹钟排程的结果（纯数据）。
 *
 * 为什么不让 module 直接引用 `:app` 的 `ScheduleSyncResult`：那个类型带着
 * `PlannedWindowAlarm` / requestCode 等壳层落地细节；纯模块只需要「排上了几条 /
 * 被拒几条」以及重建账本所需的纯字段。
 *
 * [plannedWindows] 供 :app 的报告 adapter 还原账本里的窗口明细；module 本身
 * 只读计数，不解释它。
 */
data class ScheduleAlarmOutcome(
    /** 系统是否真的把全部闹钟都排上了（精确权限 + 早间同步 + 无窗口被拒）。 */
    val allScheduled: Boolean,
    val windowAlarmCount: Int,
    val skippedSpanCount: Int,
    val failedAlarmCount: Int,
    /** 下一次早间同步是否排上。报告正文要区分「窗口被拒」与「早间同步也没排上」。 */
    val morningSyncScheduled: Boolean = true,
    /**
     * 系统是否授予精确闹钟权限。账本据此清除 / 保留 EXACT_ALARM_DENIED。
     *
     * 默认 false 是 fail-closed：调用方没显式说明时按「没授权」处理（与
     * `ScheduleSyncResult` 一致），避免漏传时把被拒的排程当成已授权。
     */
    val exactAlarmGranted: Boolean = false,
    val morningSyncAtMillis: Long = 0L,
    val plannedWindows: List<PlannedWindowRecord> = emptyList(),
)

/** 账本需要的一条已排窗口（纯数据，不含 PendingIntent / requestCode）。 */
data class PlannedWindowRecord(
    val week: Int,
    val triggerAt: LocalDateTime,
    val triggerAtMillis: Long,
    val span: WindowSpan,
)

/**
 * 排期落地（ScheduleApply）的结果：只放入口做状态文案与日志需要的信息。
 *
 * 入口**不**应绑定 module 内部（例如计划窗口明细）；那些留在
 * [ScheduleAlarmOutcome] 与报告 adapter 之间。
 */
data class ScheduleApplyResult(
    /** 闹钟是否全部排上。false 时入口要让人看见（当前由报告 adapter 发高优告警）。 */
    val allScheduled: Boolean,
    val windowAlarmCount: Int,
    val skippedSpanCount: Int,
    val failedAlarmCount: Int,
    /** 宿主是否主动抑制了这次排程。预留给将来的手动同步路径，目前只透传。 */
    val suppressed: Boolean,
)

/** 外部接缝：窗口闹钟排程。`:app` 侧用现有 `ScheduleAlarmPlanner.syncScheduleAlarms` 实现。 */
interface ScheduleAlarmPort {
    suspend fun schedule(
        snapshot: DailyScheduleSnapshot,
        config: SignerConfig,
        now: LocalDateTime,
        zoneId: ZoneId,
    ): ScheduleAlarmOutcome
}

/**
 * 外部接缝：排程结果的报告（通知 + 运行时账本）与运行日志。
 *
 * 报告与日志拆成两个方法，是因为它们的顺序不同：报告紧跟在排钟之后，
 * 日志在刷完桌面小组件之后追加。失败都可以被 module 吞掉，绝不阻断后续步骤。
 */
interface ScheduleReportPort {
    suspend fun report(outcome: ScheduleAlarmOutcome, where: String)

    suspend fun appendRunLog(text: String)
}

/** 外部接缝：桌面小组件刷新。`:app` 侧用现有 `WidgetUpdater` 实现。 */
interface WidgetRefreshPort {
    suspend fun refresh()
}

/**
 * 排期落地：把「同步成功之后要做的一串固定动作」收进一个纯模块。
 *
 * 顺序是硬的：**排闹钟 -> 报告 -> 刷桌面小组件 -> 写运行日志**。
 * 第一步是主结果；后三步是 best-effort —— 报告 / 组件 / 日志任一失败都只吞掉
 * 自己，不阻断后续步骤，也不改写 [ScheduleApplyResult] 里已经拿到的排钟结果。
 *
 * 这个 module **不**决定用哪份快照、不处理自动值守关闭时的取消、也不发
 * `PERSIST_FAILED` 告警：那些取决于入口的触发方式，留在宿主。
 *
 * @param alarms 闹钟端口
 * @param reports 报告（通知 + 账本）与运行日志端口
 * @param widgets 桌面小组件端口
 */
class ScheduleApply(
    private val alarms: ScheduleAlarmPort,
    private val reports: ScheduleReportPort,
    private val widgets: WidgetRefreshPort,
) {

    /**
     * 执行一次排期落地。
     *
     * @param snapshot 宿主已经解析好的当日排期快照（不在这里选来源 / 兜底）
     * @param config 当前配置（闹钟端口从中读早间同步时刻与值守开关）
     * @param now 当前本地时刻（窗口判定与周次重算的唯一时间来源）
     * @param zoneId 排程时区
     * @param where 报告里的场景标签（例如「早间同步」「早间同步兜底」）
     * @param logLabel 完成日志的前缀，默认与 [where] 相同。兜底这类带「失败」的报告标签
     *   可以传一个中性词，避免拼出「早间同步失败（…）完成」这种自相矛盾的文案。
     * @param suppressed 宿主是否主动抑制本次排程；目前只透传到结果，留给将来的手动同步路径
     */
    suspend fun apply(
        snapshot: DailyScheduleSnapshot,
        config: SignerConfig,
        now: LocalDateTime,
        zoneId: ZoneId,
        where: String,
        logLabel: String = where,
        suppressed: Boolean = false,
    ): ScheduleApplyResult {
        // 第一步是主结果：它抛错就交给宿主处置（例如前台服务收口），不能伪造一份空结果。
        val outcome = alarms.schedule(snapshot, config, now, zoneId)

        // 后三步都是 best-effort：失败只影响自己，排钟结果不变。
        bestEffort { reports.report(outcome, where) }
        bestEffort { widgets.refresh() }
        bestEffort { reports.appendRunLog(runLogText(snapshot, outcome, logLabel)) }

        return ScheduleApplyResult(
            allScheduled = outcome.allScheduled,
            windowAlarmCount = outcome.windowAlarmCount,
            skippedSpanCount = outcome.skippedSpanCount,
            failedAlarmCount = outcome.failedAlarmCount,
            suppressed = suppressed,
        )
    }

    /**
     * 吞掉这一步的普通异常，但**不吞协程取消**：取消是调用方要求停机，
     * 把它当成「这一步失败」继续跑完后面的步骤，会让停机被拖住。
     */
    private suspend fun bestEffort(step: suspend () -> Unit) {
        try {
            step()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 报告 / 组件 / 日志都只服务展示；宿主的主结果已经拿到。
        }
    }

    /**
     * 运行日志的完成文案。**保留既有口径**（用户故事 20）：
     * 「今日 N 节课，M 个可签时段已排定（跳过 K 条过期时段）」。
     */
    internal fun runLogText(
        snapshot: DailyScheduleSnapshot,
        outcome: ScheduleAlarmOutcome,
        logLabel: String,
    ): String {
        val courseCount = snapshot.todayCourses.size
        val head = when {
            courseCount == 0 -> "今日无课，窗口闹钟已清空"
            outcome.allScheduled ->
                "今日 " + courseCount + " 节课，" + outcome.windowAlarmCount + " 个可签时段已排定"
            else ->
                "今日 " + courseCount + " 节课，但闹钟没能全部排上（被拒 " +
                    outcome.failedAlarmCount + " 条窗口闹钟）"
        }
        return logLabel + "完成：" + head + "（跳过 " + outcome.skippedSpanCount + " 条过期时段）"
    }
}
