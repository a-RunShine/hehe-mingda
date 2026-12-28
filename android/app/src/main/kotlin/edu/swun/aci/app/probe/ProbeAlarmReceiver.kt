package edu.swun.aci.app.probe

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import edu.swun.aci.app.data.AppStateStoreProvider
import edu.swun.aci.app.notify.NotificationHelper
import edu.swun.aci.app.web.RecentRunLogStore
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 精确闹钟到点 -> 拉起前台服务。
 *
 * 为什么这里可以 startForegroundService 而 BootReceiver 不行：从 Android 14 起，
 * 由**用户可见的精确闹钟**触发的广播属于「允许后台启动前台服务」的豁免路径
 * （闹钟是用户自己预约的，不是应用偷偷自启）。BOOT_COMPLETED 没有这个豁免。
 *
 * ## 为什么这里一行都不能静默
 *
 * 真机反馈「2 分钟后没动静」的时候，用户**完全无法判断**是三件事里的哪一件：
 *  1. 闹钟没排上（权限/ROM 拦截）；
 *  2. 闹钟响了但广播没到；
 *  3. 广播到了但 `startForegroundService` 被系统拒绝。
 *
 * 所以本类进门第一件事就是写屏内日志（那三条形成时间线），失败时**立刻发一条
 * IMPORTANCE_HIGH 通知并把具体异常类名写进去**。发通知不受前台服务启动限制，
 * 所以即使拉起失败，用户仍然能看到发生了什么 —— 黑盒变白盒。
 *
 * ## Slice 2：把窗口上下文原样透传
 *
 * 早间同步与课表窗口两类闹钟的 extras（周次 / 窗口序号 / 收口时刻）必须一路带到
 * `ProbeForegroundService.start(...)`。在这里丢掉它们，服务就只能退化成「猜一个周次」，
 * 而那个猜测的失败形态是「整节课静默不值守」—— 排程正确、唤醒正确，唯独参数没了。
 */
class ProbeAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val mode = intent?.getStringExtra(ProbeForegroundService.EXTRA_MODE)
            ?: ProbeForegroundService.MODE_PROBE
        val week = intent?.getIntExtra(ScheduleAlarmPlanner.EXTRA_WEEK, 0) ?: 0
        val windowIndex = intent?.getIntExtra(ScheduleAlarmPlanner.EXTRA_WINDOW_INDEX, -1) ?: -1
        val stopAtIso = intent?.getStringExtra(ScheduleAlarmPlanner.EXTRA_WINDOW_STOP_AT_ISO)
        Log.i(TAG, "精确闹钟触发，拉起前台服务（mode=" + mode + "）")
        // 时间线第一格：广播确实到了。没有这一条，「闹钟没响」与「响了但没起来」不可分。
        RecentRunLogStore.append(context, "闹钟准点触发，准备拉起前台服务（mode=" + mode + "）")
        try {
            ProbeForegroundService.start(
                context = context,
                mode = mode,
                week = week,
                windowIndex = windowIndex,
                stopAtIso = stopAtIso,
            )
        } catch (e: Exception) {
            // 后台启动限制在部分 ROM 上会以 ForegroundServiceStartNotAllowedException 出现。
            // 这不是崩溃 —— 但**绝不能只写一行日志**：用户看不到 logcat。
            val reason = e.javaClass.simpleName
            Log.w(TAG, "拉起前台服务被系统拒绝：" + reason)
            RecentRunLogStore.append(context, "闹钟触发但拉起前台服务被拒绝：" + reason)
            alertStartRefused(context, mode, reason)
            recordStartRefused(context, mode, reason)
        }
    }

    /**
     * 把「系统拒绝从后台拉起前台服务」写进运行时账本。
     *
     * 为什么要 goAsync + Dispatchers.IO：账本是真实磁盘 I/O，而 onReceive 返回后进程
     * 随时可能被回收 —— 不 goAsync 的话，这条最关键的阻塞项会写一半就没了。
     *
     * 为什么 finally 里无条件 finish()：少了它系统会一直等这个广播并最终 ANR。
     * 通知已经发过（[alertStartRefused]），所以即使账本写失败，用户仍然看得见原因。
     */
    private fun recordStartRefused(context: Context, mode: String, reason: String) {
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val handler = CoroutineExceptionHandler { _, error ->
            Log.w(TAG, "记录拉起失败账本写不进去：" + error.javaClass.simpleName)
        }
        scope.launch(handler) {
            try {
                val store = AppStateStoreProvider.get(appContext)
                RuntimeLedgerRecorder.onServiceStartRefused(
                    store = store,
                    mode = mode,
                    reason = reason,
                    nowEpochMillis = System.currentTimeMillis(),
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.w(TAG, "记录拉起失败账本写不进去：" + e.javaClass.simpleName)
            } finally {
                // 无条件 finish：异常路径下也不能让广播永远不结束。
                pendingResult.finish()
            }
        }
    }

    /**
     * 拉起失败的高优告警。
     *
     * 正文里必须出现**异常类名**：它决定了下一步该怎么办
     * （`ForegroundServiceStartNotAllowedException` = 系统后台限制；
     * `SecurityException` = 权限/清单问题）。只说「启动失败」等于没说。
     */
    private fun alertStartRefused(context: Context, mode: String, reason: String) {
        // 渠道必须先建：首装 / 用户删过渠道时 notify() 会被系统直接丢弃，而这条是
        // 「2 分钟后没动静」的唯一可见证据。（SIGN_RESULT_ALERT 是 IMPORTANCE_HIGH。）
        NotificationHelper.ensureChannels(context)
        NotificationHelper.notify(
            context,
            NotificationHelper.CHANNEL_SIGN_RESULT_ALERT,
            NotificationHelper.NOTIFICATION_ID_ALERT,
            startRefusedTitle(mode, reason),
            "闹钟准时到达，但系统拒绝从后台启动前台服务：" + reason +
                "。请打开应用，在「权限体检」里允许自启动与后台运行后重试。",
        )
    }

    /**
     * 按 mode 选告警标题。
     *
     * 点过的那个探活按钮出了问题，而真正坏掉的是「今天整天的值守」。
     * 判据与文案的唯一真源是 [ServiceRuntimeLogic.ServiceMode]，不在这里重写一份字符串表。
     */
    private fun startRefusedTitle(mode: String, reason: String): String {
        val whatStart = when (ServiceRuntimeLogic.ServiceMode.fromWire(mode)) {
            ServiceRuntimeLogic.ServiceMode.MORNING_SYNC,
            ServiceRuntimeLogic.ServiceMode.COURSE_WINDOW,
            -> "课表后台任务没能启动"
            ServiceRuntimeLogic.ServiceMode.LATE_CLOCK_IN -> "晚打卡后台任务没能启动"
            ServiceRuntimeLogic.ServiceMode.SEAT_BOOKING -> "座位预约后台任务没能启动"
            ServiceRuntimeLogic.ServiceMode.SEAT_ATTENDANCE -> "座位到点后台任务没能启动"
            // 探活 / 手动自动重登，以及未知 mode（拼错的值最可能来自一条手工命令）。
            else -> "锁屏探活没能启动"
        }
        return whatStart + "（" + reason + "）"
    }

    private companion object {
        const val TAG = "ProbeAlarmReceiver"
    }
}
