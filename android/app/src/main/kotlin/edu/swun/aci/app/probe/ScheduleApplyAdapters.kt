package edu.swun.aci.app.probe

import android.content.Context
import edu.swun.aci.app.web.RecentRunLogStore
import edu.swun.aci.app.widget.WidgetRefreshSignals
import edu.swun.aci.app.widget.WidgetUpdater
import edu.swun.aci.signer.DailyScheduleSnapshot
import edu.swun.aci.signer.PlannedWindowRecord
import edu.swun.aci.signer.ScheduleAlarmOutcome
import edu.swun.aci.signer.ScheduleAlarmPort
import edu.swun.aci.signer.ScheduleReportPort
import edu.swun.aci.signer.SignerConfig
import edu.swun.aci.signer.WidgetRefreshPort
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 排期落地的三个 Android adapter：把纯模块 [edu.swun.aci.signer.ScheduleApply] 的端口
 * 接到现有实现上。module 只认纯数据；Android 类型全部留在这一层。
 *
 * 为什么不直接在 module 里调现有类：`:core-signer` 零 Android 依赖是由编译期守门钉死的；
 * 而且只有 adapter 这一层能接触 `Context` / `AlarmManager` / `SharedPreferences`。
 */

/**
 * 闹钟端口：包住 [ScheduleAlarmPlanner.syncScheduleAlarms]。
 *
 * 选哪份快照、要不要兜底、值守关闭时怎么取消，全留给宿主 —— 这里只负责把 module
 * 已经决定好的快照排成闹钟，并把它回传的 `ScheduleSyncResult` 投影成纯数据。
 */
class AndroidScheduleAlarmAdapter(
    context: Context,
    private val maxWeek: () -> Int,
    private val preserveActiveWatchdog: () -> Boolean = { false },
) : ScheduleAlarmPort {

    private val appContext: Context = context.applicationContext

    override suspend fun schedule(
        snapshot: DailyScheduleSnapshot,
        config: SignerConfig,
        now: LocalDateTime,
        zoneId: ZoneId,
    ): ScheduleAlarmOutcome {
        val sync = ScheduleAlarmPlanner.syncScheduleAlarms(
            appContext,
            config,
            snapshot,
            now,
            zoneId,
            maxWeek = maxWeek(),
            preserveActiveWatchdog = preserveActiveWatchdog(),
        )
        if (config.dutyEnabled) {
            MorningSyncWorker.enqueuePeriodicDaily(appContext)
        }
        return ScheduleAlarmOutcome(
            allScheduled = sync.allScheduled,
            windowAlarmCount = sync.windowAlarms.size,
            skippedSpanCount = sync.skippedSpans,
            failedAlarmCount = sync.failedWindowAlarms,
            morningSyncScheduled = sync.morningSyncScheduled,
            exactAlarmGranted = sync.exactAlarmGranted,
            morningSyncAtMillis = sync.morningSyncAtMillis,
            plannedWindows = sync.windowAlarms.map { alarm ->
                PlannedWindowRecord(
                    week = alarm.week,
                    triggerAt = alarm.triggerAt,
                    triggerAtMillis = alarm.triggerAtMillis,
                    span = alarm.span,
                )
            },
        )
    }
}

/**
 * 报告端口：包住 [RuntimeNotifications.reportScheduleSync]（通知 + 运行时账本）
 * 与 `RecentRunLogStore`（最近运行日志）。
 *
 * 账本写入在 `reportScheduleSync` 内部完成；这里把 module 的纯结果还原成
 * `ScheduleSyncResult`，是为了不改变现有账本 / 告警的实现与文案。
 */
class AndroidScheduleReportAdapter(
    context: Context,
) : ScheduleReportPort {

    private val appContext: Context = context.applicationContext

    override suspend fun report(outcome: ScheduleAlarmOutcome, where: String) {
        RuntimeNotifications.reportScheduleSync(
            appContext,
            outcome.toScheduleSyncResult(),
            where,
        )
    }

    override suspend fun appendRunLog(text: String) {
        RecentRunLogStore.append(appContext, text)
    }
}

/**
 * 桌面小组件端口：把 module 的刷新请求接到 [WidgetUpdater]。
 *
 * @param nonBlocking 为 true 时只发起刷新就返回，DataStore 与天气 I/O 交给后台 scope。
 *   开机广播的 `goAsync()` 窗口经不起一次最长 10 秒的网络超时，必须用它；前台服务与
 *   Worker 保持默认的「等刷新完成」，避免调用方返回后进程被回收导致刷新丢失。
 */
class AndroidWidgetRefreshAdapter(
    context: Context,
    private val nonBlocking: Boolean = false,
) : WidgetRefreshPort {

    private val appContext: Context = context.applicationContext

    override suspend fun refresh() {
        if (nonBlocking) {
            WidgetUpdater.requestImmediateAsync(appContext, WidgetRefreshSignals.SCHEDULE_SYNCED)
        } else {
            WidgetUpdater.requestImmediate(appContext, WidgetRefreshSignals.SCHEDULE_SYNCED)
        }
    }
}

/**
 * 纯结果 -> 现有 `ScheduleSyncResult` 的还原。
 *
 * `reportScheduleSync` 的账本分支会读 `windowAlarms` 明细，所以 [ScheduleAlarmOutcome.plannedWindows]
 * 必须完整带回来；只传计数会让账本里的「已排窗口」变成空列表（界面上就是「排了几条」消失）。
 */
private fun ScheduleAlarmOutcome.toScheduleSyncResult(): ScheduleSyncResult = ScheduleSyncResult(
    windowAlarms = plannedWindows.mapIndexed { index, record ->
        PlannedWindowAlarm(
            index = index,
            requestCode = ScheduleAlarmPlanner.requestCodeForWindow(index),
            week = record.week,
            triggerAt = record.triggerAt,
            triggerAtMillis = record.triggerAtMillis,
            span = record.span,
        )
    },
    morningSyncAtMillis = morningSyncAtMillis,
    skippedSpans = skippedSpanCount,
    morningSyncScheduled = morningSyncScheduled,
    failedWindowAlarms = failedAlarmCount,
    exactAlarmGranted = exactAlarmGranted,
)
