package edu.swun.aci.app.probe

import android.content.Context
import android.util.Log
import androidx.datastore.core.CorruptionException
import edu.swun.aci.app.data.AppStateStoreProvider
import edu.swun.aci.app.notify.AndroidNotifier
import edu.swun.aci.app.notify.NotificationHelper
import edu.swun.aci.app.web.RecentRunLogStore
import edu.swun.aci.signer.AlertKind
import edu.swun.aci.signer.DeepLinkTarget
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.SignerConfig
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 三个壳层（[ProbeForegroundService] / [BootReceiver] / [MorningSyncWorker]）共用的
 * **运行时告警出口**。
 *
 * 为什么必须收成一处：本地状态损坏在三个入口各有一份几乎相同的处置代码，而它们
 * 悄悄分叉过 —— BootReceiver 那份直接摸 `NotificationHelper.notify`，既没有先
 * [NotificationHelper.ensureChannels]（首装没开过 App 时渠道不存在，通知被系统丢弃，
 * 用户永远看不到「今天闹钟没排上」），又用共享的 [NotificationHelper.NOTIFICATION_ID_ALERT]，
 * 于是这条告警会被随后到达的「拉起失败」静默顶掉。
 *
 * 三个动作各自只写一次：
 *  1. [reportCorruption]：先建渠道 -> 写屏内日志 -> 走 [AndroidNotifier] 的
 *     `PERSIST_FAILED`（独立通知 ID + 点按回今日页）。顺序是硬的：渠道不在，
 *     后面那条通知等于没发。
 *  2. [scheduleNextMorningSync]：排下一次早间同步，**排不上时必须喊出来**。
 *     调用方传进来的 config 为 null（配置损坏）时显式回退 07:30 —— 那是
 *     `ScheduleAlarmPlanner.DEFAULT_MORNING_SYNC_TEXT` 这个**公开缺省**，不是猜。
 *  3. [disableAutoDutyScheduling]：关闭自动值守时取消两类后台排程。
 *     闹钟与 WorkManager 必须一起撤，否则「关掉后还会被 WorkManager 排回来」。
 */
object RuntimeNotifications {

    private const val TAG = "RuntimeNotifications"

    /** 账本写入的短命作用域：这些调用点都是非挂起（广播 / Compose 回调），不能阻塞它们。 */
    private val dutyScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 本地状态损坏的统一处置：**先建渠道**，再留痕，最后发高优告警。
     *
     * @param where 人话描述「在哪一步读坏的」，进屏内日志与通知正文
     * @param title 通知标题（各入口写明自己中止了什么：值守 / 早间同步 / 开机重注册）
     */
    fun reportCorruption(
        context: Context,
        where: String,
        error: CorruptionException,
        title: String = "本地状态损坏，值守中止",
    ) {
        val appContext = context.applicationContext
        // 顺序是硬的：渠道不存在时 notify() 会被系统丢弃，而这条通知是唯一的用户可见证据。
        NotificationHelper.ensureChannels(appContext)
        val detail = RedactedSummary.scrub(
            "本地状态文件损坏（" + where + "）：" + (error.message ?: error.javaClass.simpleName),
        )
        Log.e(TAG, detail)
        RecentRunLogStore.append(appContext, "本地状态损坏：" + detail)
        try {
            AndroidNotifier(appContext).postHighPriorityAlert(
                kind = AlertKind.PERSIST_FAILED,
                title = title,
                body = RedactedSummary.scrub(
                    detail + "。请打开应用查看；必要时清除应用数据后重新同步。",
                ),
                deepLink = DeepLinkTarget.Today,
            )
        } catch (e: Exception) {
            // 通知层自己就坏了不能再把调用方（广播 / Worker）一起带走：日志已经留痕。
            Log.w(TAG, "损坏告警发送失败：" + e.javaClass.simpleName)
        }
    }

    /**
     * 排下一次早间同步，并把「没排上」喊出来。
     *
     * @param config 当前配置；传入 null 表示配置文件本身损坏 -> 显式回退 07:30
     * @return 是否真的被系统受理（false 时已经写日志 + 发高优告警）
     */
    fun scheduleNextMorningSync(
        context: Context,
        config: SignerConfig?,
        now: LocalDateTime,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        val appContext = context.applicationContext
        val syncTimeText = config?.morningSyncLocalTime
            ?: ScheduleAlarmPlanner.DEFAULT_MORNING_SYNC_TEXT
        val triggerAt = ScheduleAlarmPlanner.nextMorningSyncTriggerMillis(syncTimeText, now, zoneId)
        val ok = ScheduleAlarmPlanner.scheduleExact(
            appContext,
            triggerAt,
            ScheduleAlarmPlanner.alarmIntent(
                appContext,
                ScheduleAlarmPlanner.MODE_MORNING_SYNC,
                ScheduleAlarmPlanner.REQUEST_CODE_MORNING_SYNC,
            ),
            ScheduleAlarmPlanner.REQUEST_CODE_MORNING_SYNC,
        )
        if (!ok) {
            // 排不上 = 明天不会有任何东西叫醒应用，用户只会在漏签之后才发现。
            reportScheduleFailed(
                appContext,
                title = "早间同步闹钟没排上",
                body = "系统拒绝了这一次精确闹钟（" + syncTimeText + "）。" +
                    "请在「权限体检」里允许「闹钟和提醒」，然后回到应用手动同步一次。",
            )
        }
        return ok
    }

    /**
     * 关闭自动值守的**唯一**落地：取消闹钟排程 + 撤销早间同步兜底任务。
     *
     * 为什么收在一处：这两个调用必须成对。只撤闹钟时，已经入队的 WorkManager
     * 补同步会在网络恢复后把窗口闹钟重新排回来 —— 用户关了总开关却还在后台值守。
     * 按键 / 开机 / Worker 三个入口共用这一份，分叉过一次就够了。
     */
    fun disableAutoDutyScheduling(context: Context) {
        val appContext = context.applicationContext
        ScheduleAlarmPlanner.cancelAllScheduleAlarms(appContext)
        MorningSyncWorker.cancel(appContext)
        // 只撤闹钟是不够的：正在值守的那一轮（协程还在 delay / step）必须**立刻**停下。
        // 用户刚刚把开关关掉，却还要等这一轮跑完 —— 那在用户看来等于「关了还在跑」。
        ProbeForegroundService.stopScheduledDuty(appContext)
        // 关掉总开关后，常驻状态条不应该还挂着上一轮的值守文案。
        NotificationHelper.cancelForeground(appContext)
        val store = AppStateStoreProvider.get(appContext)
        dutyScope.launch {
            try {
                RuntimeLedgerRecorder.onDutyDisabled(store, System.currentTimeMillis())
            } catch (e: Exception) {
                // 账本写不进去不能让「关闭值守」这件正事失败：闹钟已经撤了，日志也已经留痕。
                Log.w(TAG, "关闭值守时重置运行时账本失败：" + e.javaClass.simpleName)
            }
        }
        RecentRunLogStore.append(appContext, "自动值守总开关已关闭，取消全部后台闹钟与兜底任务")
    }

    /**
     * 退出 / 切换账号后清掉不属于当前账号的通知：常驻状态条与签到失败合并通知。
     */
    fun clearAccountNotifications(context: Context) {
        val appContext = context.applicationContext
        NotificationHelper.cancelForeground(appContext)
        NotificationHelper.cancelSignFailureNotification(appContext)
    }

    /** 排程被系统拒绝的统一告警：留痕 + `SYNC_FAILED`（点按回今日页）。 */
    fun reportScheduleFailed(context: Context, title: String, body: String) {
        val appContext = context.applicationContext
        NotificationHelper.ensureChannels(appContext)
        val safeTitle = RedactedSummary.scrub(title)
        val safeBody = RedactedSummary.scrub(body)
        Log.w(TAG, safeTitle + "：" + safeBody)
        RecentRunLogStore.append(appContext, safeTitle + " · " + safeBody)
        try {
            AndroidNotifier(appContext).postHighPriorityAlert(
                kind = AlertKind.SYNC_FAILED,
                title = safeTitle,
                body = safeBody,
                deepLink = DeepLinkTarget.Today,
            )
        } catch (e: Exception) {
            Log.w(TAG, "排程告警发送失败：" + e.javaClass.simpleName)
        }
    }

    /**
     * 一次 [ScheduleSyncResult] 的落地：全部排上就写一条成功日志，否则**大声告警**。
     *
     * 为什么不让调用方自己看 `allScheduled`：三个调用点（早间同步 / 开机重注册 /
     * Worker 兜底）都要做同一件事，谁漏了谁就退回「排程失败却宣布成功」。
     *
     * 调用方必须保证自动值守总开关关闭时**不调用**这里：那时的「一条没排」是
     * 主动抑制，不是 `SYNC_FAILED`。把这种结果送进来会让用户以为系统拒绝了闹钟。
     *
     * @return true = 全部排上；false = 有被拒的条目（已告警）
     */
    fun reportScheduleSync(
        context: Context,
        sync: ScheduleSyncResult,
        where: String,
    ): Boolean {
        recordScheduleSync(context.applicationContext, sync)
        if (sync.allScheduled) return true
        // 正文由纯函数拼（ServiceRuntimeLogic.formatScheduleFailureDetail）：
        // 这里若继续手写 `a + if (...) "x" else "y" + "尾句"`，`+ "尾句"` 会因为
        // `+` 优先级高于 if-else 而只挂到 **else** 分支上 —— 于是「早间同步已排定 +
        // 窗口被拒」这条最常见的失败路径反而丢掉了唯一可操作的那句指引。
        reportScheduleFailed(
            context,
            title = "课表闹钟没能全部排上",
            body = ServiceRuntimeLogic.formatScheduleFailureDetail(
                where = where,
                windowAlarmCount = sync.windowAlarms.size,
                failedWindowAlarms = sync.failedWindowAlarms,
                morningSyncScheduled = sync.morningSyncScheduled,
            ),
        )
        return false
    }

    /**
     * 把这次排程结果写进运行时账本（界面据此显示「排了几条 / 卡在哪」）。
     *
     * 为什么吞异常：这里的调用点包括广播接收器与 Compose 回调，账本坏掉只影响展示，
     * 而排程本身的结论已经通过 [reportScheduleSync] 的返回值与告警给到用户了。
     * 但也**绝不能**静默——写屏内日志留一条痕迹。
     */
    private fun recordScheduleSync(appContext: Context, sync: ScheduleSyncResult) {
        val store = AppStateStoreProvider.get(appContext)
        val nowEpochMillis = System.currentTimeMillis()
        dutyScope.launch {
            try {
                RuntimeLedgerRecorder.onScheduleSync(
                    store = store,
                    sync = sync,
                    nowEpochMillis = nowEpochMillis,
                    today = java.time.LocalDate.now(),
                )
            } catch (e: Exception) {
                Log.w(TAG, "排程结果写进运行时账本失败：" + e.javaClass.simpleName)
            }
        }
    }
}
