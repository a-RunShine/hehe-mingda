package edu.swun.aci.app.probe

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import edu.swun.aci.app.data.AppStateStoreProvider
import edu.swun.aci.app.data.DataStoreStateStore
import edu.swun.aci.app.notify.AndroidNotifier
import edu.swun.aci.app.notify.NotificationHelper
import edu.swun.aci.app.web.AndroidPageTransport
import edu.swun.aci.app.web.OffscreenWebViewProbe
import edu.swun.aci.app.web.RecentRunLogStore
import edu.swun.aci.signer.AlertKind
import edu.swun.aci.signer.AttendanceOrchestrator
import edu.swun.aci.signer.Clock
import edu.swun.aci.signer.DailyEvent
import edu.swun.aci.signer.DeepLinkTarget
import edu.swun.aci.signer.MorningSyncOutcome
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.ScheduleApply
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 早间同步的**兜底执行者**：开机时没有本地课表缓存、但网络已恢复时补跑一次。
 *
 * 为什么要有它：`BOOT_COMPLETED` 不允许直接拉起前台服务（Android 15），而开机时
 * 「今天还没同步」又不能不管 —— 否则那一天一个窗口都排不上。WorkManager 的网络约束
 * 恰好是这个场景的合规载体：它等网络可用才跑，且不需要前台服务。
 *
 * 与前台服务的分工：这里**只做早间同步**（拉课表 + 落盘快照 + 排窗口闹钟），
 * 不做任何窗口值守。窗口值守必须由闹钟唤醒的前台服务承担（需要在窗口内持续探测）。
 *
 * 为什么不用 `ProbeForegroundService.start`：Worker 本来就是后台执行载体，
 * 再拉一个前台服务既多余、也会在部分 ROM 上被拒绝。
 */
class MorningSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    private val probe = OffscreenWebViewProbe(applicationContext)

    /**
     * 排期落地 module：把「排闹钟 -> 报告 -> 刷小组件 -> 写日志」收在一处。
     *
     * 闹钟 adapter 的 `maxWeek` 显式沿用本类的 [maxWeekCeiling] 口径，避免 adapter
     * 默认值与应用内偏好读取出现第二套周次上限。
     */
    private val scheduleApply: ScheduleApply by lazy {
        ScheduleApply(
            alarms = AndroidScheduleAlarmAdapter(
                applicationContext,
                maxWeek = { maxWeekCeiling },
                preserveActiveWatchdog = {
                    ProbeForegroundService.isRunningInProcess &&
                        ProbeForegroundService.activeServiceMode == ScheduleAlarmPlanner.MODE_COURSE_WINDOW
                },
            ),
            reports = AndroidScheduleReportAdapter(applicationContext),
            widgets = AndroidWidgetRefreshAdapter(applicationContext),
        )
    }

    /** 学期总周数：跨周重算的夹上限（#126）；偏好项读不到就按默认 20 周。 */
    private val maxWeekCeiling: Int
        get() = try {
            edu.swun.aci.app.ui.app.UiPreferences(applicationContext)
                .maxWeek.coerceIn(1, edu.swun.aci.signer.TeachingWeek.MAX_TEACHING_WEEK)
        } catch (e: Exception) {
            ScheduleAlarmPlanner.DEFAULT_WEEK_CEILING
        }

    override suspend fun doWork(): Result {
        NotificationHelper.ensureChannels(applicationContext)
        val store = AppStateStoreProvider.get(applicationContext)
        val notifier = AndroidNotifier(applicationContext)
        val clock = Clock.system()
        val now = clock.currentLocalDateTime()
        val zoneId = ZoneId.systemDefault()
        RecentRunLogStore.append(applicationContext, "早间同步兜底任务开始（WorkManager）")

        // 晚打卡独立于课堂总开关：早间同步 Worker 若恰好在 21:30–23:50 醒来
        // （真机 21:35:06 补跑），顺手复用晚打卡同一入口补拉轮询。
        try {
            if (edu.swun.aci.app.clockin.LateCheckInRuntime.reconcileMissedWindow(
                    applicationContext,
                    now,
                    zoneId,
                )
            ) {
                RecentRunLogStore.append(applicationContext, "早间同步兜底：顺手拉起晚打卡轮询")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            RecentRunLogStore.append(
                applicationContext,
                "早间同步兜底检查晚打卡失败：" + error.javaClass.simpleName,
            )
        }

        // 自动值守总开关关闭：不碰 WebView、不拉接口，只把可能残留的闹钟清干净。
        val dutyEnabled = try {
            store.loadConfig().dutyEnabled
        } catch (e: CorruptionException) {
            return corrupt(e, clock.currentLocalDateTime())
        }
        if (!dutyEnabled) {
            RuntimeNotifications.disableAutoDutyScheduling(applicationContext)
            return Result.success()
        }

        return try {
            // 已有今日快照就不再拉接口：闹钟已经按它排好了，重复同步只会白耗流量。
            val cached = try {
                store.loadDailySchedule(now.toLocalDate())
            } catch (e: CorruptionException) {
                return corrupt(e, clock.currentLocalDateTime())
            }
            var configError: CorruptionException? = null
            val cfgForSync = try {
                store.loadConfig()
            } catch (e: CorruptionException) {
                configError = e
                null
            }
            // 已有今日快照时不会走「补跑」分支：不必多读一次账本（与旧路径的读盘次数一致）。
            val ledgerForSync = if (cached == null && cfgForSync != null) {
                try {
                    store.loadDutyRuntime()
                } catch (_: CorruptionException) {
                    null
                }
            } else {
                null
            }
            val windowRunning = ServiceRuntimeLogic.isCourseWindowRunning(
                isRunningInProcess = ProbeForegroundService.isRunningInProcess,
                activeServiceMode = ProbeForegroundService.activeServiceMode,
            )
            // 分派顺序由纯函数固定（#342 H1/M3）：窗口运行中先于「错过计划时刻补跑」判定，
            // 跳过分支在结构上不可能再先落一条「正在补跑」。
            val routing = ServiceRuntimeLogic.routeMorningSyncFallback(
                hasCachedSnapshot = cached != null,
                isActiveCourseWindow = windowRunning,
                missedScheduledTime = cached == null && cfgForSync != null &&
                    ServiceRuntimeLogic.shouldTriggerMissedMorningSync(
                        dutyEnabled = cfgForSync.dutyEnabled,
                        syncTimeText = cfgForSync.morningSyncLocalTime,
                        todaySnapshotDate = null,
                        lastMorningSyncDate = ledgerForSync?.sync?.lastSyncDate,
                        now = now,
                    ),
            )
            when (routing) {
                ServiceRuntimeLogic.MorningSyncRouting.ReArmFromCache -> {
                    val config = cfgForSync
                    if (config == null) {
                        // 快照在、配置却读不出来：和旧路径一致显式损坏失败，不拿坏配置盲排。
                        return corrupt(
                            configError ?: CorruptionException("读取配置失败", IllegalStateException()),
                            clock.currentLocalDateTime(),
                        )
                    }
                    val snapshot = cached ?: return Result.success()
                    // 排钟 / 报告 / 刷组件 / 完成日志统一由 module 按固定顺序执行。
                    scheduleApply.apply(
                        snapshot, config, now, zoneId, where = "早间同步兜底重排",
                    )
                    scheduleActiveWindowWatchdog(snapshot, now, zoneId)
                    // 完成日志由 module 写；这里只补「为什么这次不拉接口」的触发上下文。
                    val detail = "早间同步兜底：已有今日课表，按缓存快照重排窗口闹钟"
                    RecentRunLogStore.append(applicationContext, detail)
                    appendDailyEventSafely(
                        store,
                        ServiceRuntimeLogic.MorningSyncEventKind.REARMED,
                        detail,
                    )
                    return Result.success()
                }
                ServiceRuntimeLogic.MorningSyncRouting.SkipActiveWindow -> {
                    // #342 H1：窗口在跑就整轮跳过，绝不在跳过之前先写「正在补跑」。
                    val detail = "早间同步兜底：当前正在课堂值守窗口内，跳过打断"
                    RecentRunLogStore.append(applicationContext, detail)
                    appendDailyEventSafely(
                        store,
                        ServiceRuntimeLogic.MorningSyncEventKind.SKIPPED_WINDOW,
                        detail,
                    )
                    return Result.success()
                }
                is ServiceRuntimeLogic.MorningSyncRouting.RunLiveSync -> {
                    if (routing.writeMissedEvent && cfgForSync != null) {
                        val detail = "早间同步兜底：检测到今日 ${now.toLocalDate()} 错过计划时刻（${cfgForSync.morningSyncLocalTime}），正在补跑"
                        RecentRunLogStore.append(applicationContext, detail)
                        appendDailyEventSafely(
                            store,
                            ServiceRuntimeLogic.MorningSyncEventKind.MISSED,
                            detail,
                        )
                    }
                }
            }
            val orchestrator = AttendanceOrchestrator(
                AndroidPageTransport(probe),
                clock,
                store,
                notifier,
            )
            RuntimeLedgerRecorder.onMorningSyncStarted(store, clock.nowEpochMillis())
            when (val outcome = orchestrator.morningSync()) {
                is MorningSyncOutcome.Success -> {
                    RuntimeLedgerRecorder.onMorningSyncSucceeded(
                        store, clock.nowEpochMillis(), outcome.date,
                    )
                    val config = store.loadConfig()
                    val snapshot = store.loadDailySchedule(outcome.date)
                    if (snapshot == null) {
                        // 同步刚说成功却读不到快照：这是持久化问题，不能当没发生。
                        notifier.postHighPriorityAlert(
                            kind = AlertKind.PERSIST_FAILED,
                            title = "同步完成但快照读不回来",
                            body = RedactedSummary.scrub(
                                "早间同步报告成功，但本地读不到当日的课表快照：今日值守可能排不上，请打开应用手动同步一次。",
                            ),
                            deepLink = DeepLinkTarget.Today,
                        )
                        RecentRunLogStore.append(
                            applicationContext,
                            "早间同步兜底：成功后读不到当日快照（持久化异常）",
                        )
                        return Result.failure()
                    }
                    // 排钟 / 报告 / 刷组件 / 完成日志统一由 module 按固定顺序执行。
                    // 同步都成功了却排不上闹钟，等于明天照样没人值守：报告 adapter 会告警。
                    scheduleApply.apply(
                        snapshot, config, clock.currentLocalDateTime(), zoneId, where = "早间同步兜底",
                    )
                    scheduleActiveWindowWatchdog(snapshot, clock.currentLocalDateTime(), zoneId)
                    // 完成日志由 module 写；周次是这次触发独有的上下文，补一条，不重复窗口计数。
                    RecentRunLogStore.append(
                        applicationContext,
                        "早间同步兜底：实时同步成功，周次 " + outcome.week,
                    )
                    Result.success()
                }
                is MorningSyncOutcome.Failed -> {
                    // 失败原因必须分类落账本：瑞数 / 会话 / 接口三种处置完全不同。
                    RuntimeLedgerRecorder.onMorningSyncFailed(
                        store, outcome, clock.nowEpochMillis(), clock.currentLocalDateTime().toLocalDate(),
                    )
                    RecentRunLogStore.append(
                        applicationContext,
                        "早间同步失败（" + outcome.state.wire + "）：" + outcome.detail,
                    )
                    // 联网同步**先跑，失败了才轮到整学期缓存兜底**（#150 A1）。
                    // 旧顺序把兜底放在同步之前：Valid 就直接成功返回，而「今天还没有实时
                    // 快照」正是每天 07:30 的正常起点 —— 于是联网同步在多数日子里根本不跑。
                    val retry = ServiceRuntimeLogic.shouldRetryMorningSyncWork(
                        outcome.state, runAttemptCount,
                    )
                    val config = store.loadConfig()
                    val fallback = try {
                        SemesterFallbackSource.derive(
                            context = applicationContext,
                            today = now.toLocalDate(),
                            now = now,
                            config = config,
                            maxWeek = maxWeekCeiling,
                            zoneId = zoneId,
                        )
                    } catch (e: CorruptionException) {
                        return corrupt(e, clock.currentLocalDateTime())
                    }
                    when (val decision = ServiceRuntimeLogic.decideMorningFallbackSync(fallback, retry)) {
                        is ServiceRuntimeLogic.MorningFallbackDecision.ArmFallbackAlarms -> {
                            // 排钟 / 报告 / 刷组件 / 完成日志统一由 module 按固定顺序执行。
                            // 排不上必须喊：今天有闹钟是这次兜底的唯一产出，报告 adapter 会告警。
                            scheduleApply.apply(
                                decision.snapshot,
                                config,
                                now,
                                zoneId,
                                where = "早间同步失败（整学期缓存兜底）",
                                logLabel = "早间同步兜底",
                            )
                            scheduleActiveWindowWatchdog(decision.snapshot, now, zoneId)
                            // 兜底来源的上下文（快照几天前、第几周）只有这里知道；
                            // 完成日志里的窗口计数由 module 给，不在宿主重复。
                            RecentRunLogStore.append(
                                applicationContext,
                                "早间同步失败，改用整学期缓存兜底排班（同步于 " +
                                    decision.ageDays + " 天前，第 " + decision.rawWeek + " 周）",
                            )
                            // 明天必须自愈：把下一次早间同步排上。
                            scheduleTomorrowMorningSync(now, store)
                            // 今天的闹钟已经排上：即便仍要重试，也不能把这次说成彻底失败。
                            if (decision.retry) Result.retry() else Result.success()
                        }
                        is ServiceRuntimeLogic.MorningFallbackDecision.CancelExpiredCache -> {
                            // 过期就**立刻停排**：留着旧窗口闹钟只会在过期课表上误响。
                            ScheduleAlarmPlanner.cancelWindowAlarms(applicationContext)
                            // 文案与字段只在 [SemesterFallbackSource.noticeFor] 组装一次。
                            val detail = SemesterFallbackSource.noticeFor(
                                decision.expiry, decision.ageDays, decision.rawWeek, decision.maxWeek,
                            ).message
                            RecentRunLogStore.append(applicationContext, "早间同步兜底未排班：" + detail)
                            RuntimeNotifications.reportScheduleFailed(
                                context = applicationContext,
                                title = "本地课表已过期，未排今日闹钟",
                                body = detail + "请打开应用联网同步一次本学期课表。",
                            )
                            // 明天必须自愈：把下一次早间同步排上（排不上会由共享出口告警）。
                            scheduleTomorrowMorningSync(now, store)
                            Result.failure()
                        }
                        is ServiceRuntimeLogic.MorningFallbackDecision.MissingFailure -> {
                            scheduleTomorrowMorningSync(now, store)
                            if (decision.retry) Result.retry() else Result.failure()
                        }
                    }
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: CorruptionException) {
            corrupt(e, clock.currentLocalDateTime())
        } finally {
            // WebView 是本进程最贵的一坨内存；Worker 退出前必须释放（顺序与规范一致）。
            withContext(Dispatchers.Main.immediate) { probe.destroy() }
        }
    }

    /**
     * 排完闹钟后若此刻已身处某个可签时段内，补排 1 分钟看门狗。
     *
     * planWindowAlarms 会跳过已经开始的当前窗口，断网恢复 / 重启 / 升级后若不补排，
     * 这节课整段失守；看门狗到点拉起窗口值守。
     */
    private fun scheduleActiveWindowWatchdog(
        snapshot: edu.swun.aci.signer.DailyScheduleSnapshot,
        now: LocalDateTime,
        zoneId: ZoneId,
    ) {
        val active = ScheduleAlarmPlanner.activeWindowSpans(snapshot.spans, now).firstOrNull() ?: return
        ScheduleAlarmPlanner.scheduleWindowWatchdog(
            context = applicationContext,
            week = snapshot.week,
            stopAt = active.stopAt,
            now = now,
            zoneId = zoneId,
            intervalMinutes = 1L,
        )
    }

    /**
     * 写一条 `signer-events` 诊断事件（#342）。
     *
     * 只服务「记录」页回看：写失败不改主流程结论，所以吞掉普通异常；
     * 但协程取消必须原样抛出 —— 被 `runCatching` 吞掉的取消会让 Worker 停不下来。
     */
    private suspend fun appendDailyEventSafely(
        store: DataStoreStateStore,
        kind: String,
        detail: String,
    ) {
        try {
            store.appendDailyEvent(DailyEvent(System.currentTimeMillis(), kind, detail))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 见上：日事件只服务展示。
        }
    }

    /**
     * 本地状态损坏：显式告警 + 留痕 + 失败。**绝不**拿着坏数据盲排闹钟。
     *
     * 处置收在 [RuntimeNotifications]（三个壳层共用一份）：它先 `ensureChannels` 再发
     * `PERSIST_FAILED`，所以首装 / 渠道被用户删掉之后这条告警仍然送得出去。
     * 另外仍然排一次 07:30 兜底早间同步，明天才能自愈。
     */
    private suspend fun corrupt(error: CorruptionException, now: LocalDateTime): Result {
        // 账本上留一条 CORRUPT_STATE：界面据此显示「状态坏了」，而不是一片「等待窗口」。
        // 写失败不改变返回值 —— 告警已经由 reportCorruption 发出。
        try {
            RuntimeLedgerRecorder.onCorruptState(
                AppStateStoreProvider.get(applicationContext),
                "早间同步兜底读取本地状态",
                error.message ?: "读取失败",
                System.currentTimeMillis(),
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 见上：账本只服务展示。
        }
        RuntimeNotifications.reportCorruption(
            context = applicationContext,
            where = "早间同步兜底读取本地状态",
            error = error,
            title = "本地状态损坏，早间同步中止",
        )
        RuntimeNotifications.scheduleNextMorningSync(
            applicationContext,
            null,
            now,
            ZoneId.systemDefault(),
        )
        return Result.failure()
    }

    /**
     * 明天必须自己恢复：把下一次早间同步闹钟排上，而不是等人来点。
     *
     * 读配置失败（损坏）时退回内置的 07:30：排一个「大概对」的早间同步，
     * 比今天之后再也不自愈要好；损坏本身已经在别处大声告警过了。
     * 排不上同样会由 [RuntimeNotifications] 发 `SYNC_FAILED` 高优告警。
     */
    private suspend fun scheduleTomorrowMorningSync(now: LocalDateTime, store: DataStoreStateStore) {
        val config = try {
            store.loadConfig()
        } catch (e: CorruptionException) {
            null
        }
        RuntimeNotifications.scheduleNextMorningSync(
            applicationContext,
            config,
            now,
            ZoneId.systemDefault(),
        )
    }

    companion object {
        /** 唯一任务名：`ExistingWorkPolicy.KEEP` 靠它去重，换名等于允许排队几十次。 */
        const val UNIQUE_WORK_NAME: String = "swun-aci-morning-sync"

        /** 周期性兜底任务名：防止 07:30 精确闹钟被系统回收后整天失联（#342）。 */
        const val UNIQUE_PERIODIC_WORK_NAME: String = "swun-aci-morning-sync-periodic"

        /** 自动值守关闭时撤销尚未执行的兜底任务，避免它下次又把闹钟排回来。 */
        fun cancel(context: Context) {
            val wm = WorkManager.getInstance(context.applicationContext)
            wm.cancelUniqueWork(UNIQUE_WORK_NAME)
            wm.cancelUniqueWork(UNIQUE_PERIODIC_WORK_NAME)
        }

        /** 周期性早间同步兜底：每 6 小时检查一次当日快照是否缺失并补跑（#342）。 */
        fun enqueuePeriodicDaily(context: Context) {
            val request = PeriodicWorkRequestBuilder<MorningSyncWorker>(6, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        /** 由开机接收器调用：只入队，绝不在这里拉起前台服务。 */
        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<MorningSyncWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request,
            )
        }
    }
}
