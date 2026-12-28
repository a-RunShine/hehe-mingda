package edu.swun.aci.app.probe

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.datastore.core.CorruptionException
import edu.swun.aci.app.data.AppStateStoreProvider
import edu.swun.aci.app.web.RecentRunLogStore
import edu.swun.aci.signer.ScheduleApply
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 开机 / 应用更新后的接收器：**只重注册闹钟，绝不拉起前台服务**。
 *
 * 两条理由，各说各的：
 *  1. **合规**：Android 15（API 35）明确禁止 BOOT_COMPLETED 接收器直接启动受限类型的
 *     前台服务。违规会被系统拒绝，而且用户会看到「应用在后台偷偷启动」的负面观感。
 *  2. **权限体检的副作用**：Slice 0 曾在这里排一次 2 分钟后的锁屏探活（`scheduleLockScreenTest`），
 *     那是测试脚手架泄漏成了运行行为 —— 每台手机每次重启都会在用户没要求的情况下拉起
 *     前台服务并弹通知。现在没有这条路径了。
 *
 * Slice 2 的职责：进程被杀 / 重启后，把「今日课表缓存」重新翻译成当天的精确闹钟。
 * 缓存不存在时（首次开机、跨天后尚未同步）**不猜**：只排下一次早间同步，并让
 * WorkManager 在网络恢复后补跑一次早间同步。
 *
 * ## 为什么用 `goAsync()` + `Dispatchers.IO` 协程（而不是 runBlocking）
 *
 * `onReceive` 返回后进程随时可能被回收，而这里要读 DataStore（真实磁盘 I/O），
 * 所以必须 `goAsync()` 把「广播还没处理完」告诉系统。
 *
 * 但**不能用 `runBlocking`**：它会把广播的 binder 线程按住不放到读完盘为止，
 * 而这段代码现在可能包含一次完整的排期落地（含 AlarmManager 调用与运行日志写入）。
 * 改成在 `Dispatchers.IO` 上 launch 之后，主线程立刻返回；`pendingResult.finish()`
 * 仍然无条件在 `finally` 里 —— 少了它系统会一直等这个广播并最终 ANR。
 *
 * `CoroutineExceptionHandler` 是必需的：协程已经脱离 onReceive 的栈，未捕获异常
 * 会直接变成进程崩溃（开机流程里一条崩溃会被系统记成一次 crash loop）。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        Log.i(TAG, "收到 " + action + "：只重注册课表闹钟，不拉起前台服务（Android 15 限制）")
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        // 独立的短命 scope：广播处理完就该结束，不该挂在任何长生命周期对象上。
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val handler = CoroutineExceptionHandler { _, error ->
            Log.w(TAG, "开机重注册闹钟失败：" + error.javaClass.simpleName)
            RecentRunLogStore.append(appContext, "开机重注册闹钟失败：" + error.javaClass.simpleName)
        }
        scope.launch(handler) {
            try {
                scheduleFromCachedTimetable(appContext)
                // 晚打卡只做本地重排：不拉 WebView、不查接口（Android 15 限制 + 开机不该跑页面会话）。
                edu.swun.aci.app.clockin.LateCheckInRuntime.rescheduleOnBoot(
                    context = appContext,
                    now = LocalDateTime.now(),
                    zoneId = ZoneId.systemDefault(),
                )
                edu.swun.aci.app.seat.SeatRuntime.rescheduleOnBoot(
                    context = appContext,
                    now = LocalDateTime.now(),
                    zoneId = ZoneId.systemDefault(),
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "开机重注册闹钟失败：" + e.javaClass.simpleName)
                RecentRunLogStore.append(appContext, "开机重注册闹钟失败：" + e.javaClass.simpleName)
            } finally {
                // 无条件 finish：少了它系统会一直等这个广播，最终 ANR。
                pendingResult.finish()
            }
        }
    }

    /**
     * Slice 2 的入口：从本地课表缓存重注册当日剩余可签时段与次日早间同步闹钟。
     *
     * 四个分支，处置各不相同（CODING_STANDARDS 第 2 条）：
     *  - 配置损坏 -> 高优告警 + **仍然**排 07:30 兜底早间同步 + 入队 WorkManager；
     *    明天还能自愈，今晚不会静默失联；
     *  - 缓存损坏 -> 高优告警 + 中止窗口排程（坏数据排出来的闹钟比没有更糟），
     *    同样排 07:30 兜底 + WorkManager；
     *  - 有快照 -> 按快照重排（这才是「重启后今天还能值守」的来源）；
     *  - 无快照 -> 只排下一次早间同步 + 入队 WorkManager 等网络补跑。
     *
     * 「损坏时绝不排窗口闹钟」是硬的：坏快照排出来的 sleepAt/stopAt 可能落在过去或未来
     * 几周，前台服务会被反复拉起或永远不醒，而两者都不报错。
     */
    suspend fun scheduleFromCachedTimetable(context: Context) {
        val appContext = context.applicationContext
        val store = AppStateStoreProvider.get(appContext)
        val now = LocalDateTime.now()
        val zoneId = ZoneId.systemDefault()

        val config = try {
            store.loadConfig()
        } catch (e: CorruptionException) {
            // 配置坏了：告警 + 07:30 兜底排程 + WorkManager。今天不重排窗口闹钟。
            recordCorrupt(store, "读取配置", e)
            return reportCorruptConfig(appContext, e, now, zoneId)
        }
        if (!config.dutyEnabled) {
            // 自动值守总开关关闭：开机也不排任何闹钟 / 兜底任务，不碰 WebView。
            RuntimeNotifications.disableAutoDutyScheduling(appContext)
            return
        }
        val todaySnapshot = try {
            store.loadDailySchedule(now.toLocalDate())
        } catch (e: CorruptionException) {
            recordCorrupt(store, "读取今日课表缓存", e)
            RuntimeNotifications.reportCorruption(
                context = appContext,
                where = "读取今日课表缓存",
                error = e,
                title = "本地状态损坏，今日闹钟未重注册",
            )
            // 快照坏了不能排窗口闹钟，但明天必须能自愈：07:30 + WorkManager 都要在。
            scheduleFallbackMorningSync(appContext, config, now, zoneId, "开机重注册（缓存损坏）")
            return
        }

        // 跨零点：23:50~次日 00:30 的课在 00:05 重启时「今天」已换日，今日快照为 null。
        // 昨日快照只有在它的某个时段仍未收口时才可用（纯函数判定，见 ServiceRuntimeLogic）。
        val yesterdaySnapshot = if (todaySnapshot != null) {
            null
        } else {
            try {
                store.loadDailySchedule(now.toLocalDate().minusDays(1))
            } catch (e: CorruptionException) {
                recordCorrupt(store, "读取昨日课表缓存", e)
                RuntimeNotifications.reportCorruption(
                    context = appContext,
                    where = "读取昨日课表缓存",
                    error = e,
                    title = "本地状态损坏，今日闹钟未重注册",
                )
                scheduleFallbackMorningSync(appContext, config, now, zoneId, "开机重注册（缓存损坏）")
                return
            }
        }
        // 整学期缓存兜底（#154）：今天的实时快照缺失时，按 14 天 / 周次双护栏派生。
        // 读取损坏**绝不静默**：走共享的 reportCorruption，并且不能拿坏数据排闹钟。
        val fallback = try {
            SemesterFallbackSource.derive(
                context = appContext,
                today = now.toLocalDate(),
                now = now,
                config = config,
                maxWeek = weekCeiling(appContext),
                zoneId = zoneId,
            )
        } catch (e: CorruptionException) {
            recordCorrupt(store, "读取整学期课表缓存", e)
            RuntimeNotifications.reportCorruption(
                context = appContext,
                where = "读取整学期课表缓存",
                error = e,
                title = "本地状态损坏，今日闹钟未重注册",
            )
            scheduleFallbackMorningSync(appContext, config, now, zoneId, "开机重注册（缓存损坏）")
            return
        }

        when (
            val source = ServiceRuntimeLogic.resolveSnapshotSource(
                todaySnapshot = todaySnapshot,
                yesterdaySnapshot = yesterdaySnapshot,
                fallback = fallback,
                now = now,
            )
        ) {
            is ServiceRuntimeLogic.SnapshotSource.Live -> {
                scheduleFromSource(appContext, config, source.snapshot, now, zoneId, "开机重注册")
            }
            is ServiceRuntimeLogic.SnapshotSource.Fallback -> {
                RecentRunLogStore.append(
                    appContext,
                    "开机恢复：今日无实时快照，改用整学期缓存兜底（同步于 " + source.ageDays +
                        " 天前，第 " + source.rawWeek + " 周）",
                )
                scheduleFromSource(
                    appContext, config, source.snapshot, now, zoneId,
                    where = "开机重注册（整学期缓存兜底）",
                    logLabel = "开机重注册兜底",
                )
            }
            is ServiceRuntimeLogic.SnapshotSource.Expired -> {
                // 缓存过期：**立刻**清掉窗口闹钟（过期数据排出来的闹钟会误响），
                // 只保留明天的早间同步让它自愈。
                ScheduleAlarmPlanner.cancelWindowAlarms(appContext)
                // 文案与字段只在一个地方组装（[SemesterFallbackSource.toExpiryNotice]）。
                val notice = SemesterFallbackSource.toExpiryNotice(fallback)
                val detail = notice?.message ?: ""
                RecentRunLogStore.append(appContext, "开机未重注册窗口闹钟：" + detail)
                RuntimeNotifications.reportScheduleFailed(
                    context = appContext,
                    title = "本地课表已过期，未恢复今日闹钟",
                    body = detail + "请打开应用联网同步一次本学期课表。",
                )
                scheduleFallbackMorningSync(appContext, config, now, zoneId, "开机（本地课表已过期）")
            }
            ServiceRuntimeLogic.SnapshotSource.Missing -> {
                // 连整学期缓存都没有：先保证「下一次早间同步」存在，否则今天一整天都不会自愈。
                scheduleFallbackMorningSync(appContext, config, now, zoneId, "开机无今日课表缓存")
            }
        }
    }

    /** 有可用的今日快照（实时或兜底派生）时统一的排程落地。 */
    private suspend fun scheduleFromSource(
        appContext: Context,
        config: edu.swun.aci.signer.SignerConfig,
        snapshot: edu.swun.aci.signer.DailyScheduleSnapshot,
        now: LocalDateTime,
        zoneId: ZoneId,
        where: String,
        logLabel: String = where,
    ) {
        // 落地序列只走 ScheduleApply：排闹钟 -> 报告 -> 刷桌面小组件 -> 写运行日志。
        // 开机重排原先自己拼这串动作，顺序与失败处置和前台服务 / Worker 分叉（#180）；
        // 排不上时的告警由 module 的报告端口发出，这里不再重复调用。
        val scheduleApply = ScheduleApply(
            alarms = AndroidScheduleAlarmAdapter(appContext, maxWeek = { weekCeiling(appContext) }),
            reports = AndroidScheduleReportAdapter(appContext),
            widgets = AndroidWidgetRefreshAdapter(appContext, nonBlocking = true),
        )
        val result = scheduleApply.apply(
            snapshot = snapshot,
            config = config,
            now = now,
            zoneId = zoneId,
            where = where,
            logLabel = logLabel,
        )
        // planWindowAlarms 会跳过已经开始的当前窗口：开机 / 升级重启后若正身处
        // 可签时段内，必须补排 1 分钟看门狗，避免当前这节课整段漏签。
        ScheduleAlarmPlanner.activeWindowSpans(snapshot.spans, now).firstOrNull()?.let { active ->
            ScheduleAlarmPlanner.scheduleWindowWatchdog(
                context = appContext,
                week = snapshot.week,
                stopAt = active.stopAt,
                now = now,
                zoneId = zoneId,
                intervalMinutes = 1L,
            )
        }
        // logcat 仍保留一行计数，方便真机排查；「最近运行日志」的完成记录由 module 写。
        Log.i(
            TAG,
            where + "：窗口 " + result.windowAlarmCount + " 条（被拒 " +
                result.failedAlarmCount + " 条）",
        )
    }

    /**
     * 账本上留一条 CORRUPT_STATE（界面据此显示「状态坏了」而不是「等待窗口」）。
     *
     * 写失败只记日志：这条路径的主职责是「别拿坏数据排闹钟」，账本只是展示。
     */
    private suspend fun recordCorrupt(
        store: edu.swun.aci.app.data.DataStoreStateStore,
        where: String,
        error: CorruptionException,
    ) {
        try {
            RuntimeLedgerRecorder.onCorruptState(
                store = store,
                where = where,
                detail = error.message ?: "读取失败",
                nowEpochMillis = System.currentTimeMillis(),
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.w(TAG, "记录状态损坏失败：" + e.javaClass.simpleName)
        }
    }

    /** 没有可用快照时的统一兜底：排下一次早间同步 + 入队 WorkManager 补跑。 */
    private fun scheduleFallbackMorningSync(
        context: Context,
        config: edu.swun.aci.signer.SignerConfig?,
        now: LocalDateTime,
        zoneId: ZoneId,
        where: String,
    ) {
        val ok = RuntimeNotifications.scheduleNextMorningSync(context, config, now, zoneId)
        // 网络恢复后补跑一次早间同步。**绝不在广播里 startForegroundService**：
        // WorkManager 才是 BOOT_COMPLETED 之后合规的后台执行载体。
        MorningSyncWorker.enqueue(context)
        Log.i(TAG, where + "：已排下一次早间同步（" + (if (ok) "成功" else "被系统拒绝") + "），并已入队补同步")
        RecentRunLogStore.append(
            context,
            where + "：已排下一次早间同步" + (if (ok) "，" else "（被拒绝，已告警），") +
                "等网络恢复后自动补同步",
        )
    }

    /**
     * 配置损坏：**告警 + 07:30 兜底排程 + WorkManager**。
     *
     * WorkManager 补跑，那一天之后就再也不会自愈 —— 同一种故障在 MorningSyncWorker 里
     * 有 07:30 兜底，在这里没有（CODING_STANDARDS 第 2 条）。
     */
    private fun reportCorruptConfig(
        context: Context,
        error: CorruptionException,
        now: LocalDateTime,
        zoneId: ZoneId,
    ) {
        RuntimeNotifications.reportCorruption(
            context = context,
            where = "读取配置",
            error = error,
            title = "本地配置损坏，今日闹钟未重注册",
        )
        // config = null -> 用公开缺省 07:30，而不是猜一个时刻。
        scheduleFallbackMorningSync(context, null, now, zoneId, "开机配置损坏")
    }

    private companion object {
        const val TAG = "BootReceiver"
    }
}

/**
 * 学期总周数（用户在「我的 · 课表配置」改的）：跨周重算周次时的夹上限（#126）。
 *
 * 读不到就退回默认 20 周 —— 排程不能因为一个界面偏好读不出来就整轮不排。
 */
internal fun weekCeiling(context: Context): Int = try {
    edu.swun.aci.app.ui.app.UiPreferences(context)
        .maxWeek.coerceIn(1, edu.swun.aci.signer.TeachingWeek.MAX_TEACHING_WEEK)
} catch (e: Exception) {
    ScheduleAlarmPlanner.DEFAULT_WEEK_CEILING
}
