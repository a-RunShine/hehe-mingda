package edu.swun.aci.app.ui.clockin

import edu.swun.aci.app.clockin.LateCheckInRuntime
import edu.swun.aci.clockin.ClockInConfig
import edu.swun.aci.clockin.ClockInPoint
import edu.swun.aci.clockin.ClockInStore
import edu.swun.aci.clockin.ClockInUnavailable
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * 晚打卡弹层动作使用的进程级作用域。
 *
 * 弹层内容会随弹窗替换 / 关闭退出组合，`rememberCoroutineScope()` 也会被取消；
 * 用户已经确认的落盘与排程不能因此变成空操作，所以动作统一投到这里（主线程立即执行）。
 */
object LateCheckInUiScope {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
}

/** 弹层动作的失败环节：保存失败与排程失败分开报，不压成一句笼统错误。 */
enum class LateCheckInActionFailure {
    SAVE_CONFIG,
    SCHEDULE,
    SAVE_POINT,
}

data class LateCheckInActionResult(
    val config: ClockInConfig,
    val message: String,
    val failure: LateCheckInActionFailure? = null,
)

sealed interface LateCheckInPointResult {
    data object Saved : LateCheckInPointResult
    data class Failed(val message: String) : LateCheckInPointResult
}

/**
 * 晚打卡弹层的落盘动作。
 *
 * 这些调用必须在弹层被阻塞弹窗替换后仍然完成，所以不能拿弹层内容自己的
 * `rememberCoroutineScope` 来启动；调用方传入长存活作用域。
 */
class LateCheckInSheetActions(
    private val store: () -> ClockInStore,
    private val syncSchedule: suspend (
        now: LocalDateTime,
        zoneId: ZoneId,
        startNowIfDue: Boolean,
    ) -> LateCheckInRuntime.SyncReport,
    private val cancelAlarm: () -> Unit,
    private val now: () -> LocalDateTime = { LocalDateTime.now() },
    private val zoneId: () -> ZoneId = { ZoneId.systemDefault() },
) {
    suspend fun setAutoDuty(config: ClockInConfig, enabled: Boolean): LateCheckInActionResult {
        if (!enabled) {
            return try {
                store().saveConfig(config.copy(enabled = false))
                cancelAlarm()
                LateCheckInActionResult(
                    config = config.copy(enabled = false),
                    message = "已关闭自动值守，只保留手动打卡入口",
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LateCheckInActionResult(
                    config = config,
                    message = "关闭自动值守保存失败：" + error.javaClass.simpleName,
                    failure = LateCheckInActionFailure.SAVE_CONFIG,
                )
            }
        }
        val next = config.copy(enabled = true)
        try {
            store().saveConfig(next)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return LateCheckInActionResult(
                config = config,
                message = "开启自动值守保存失败：" + error.javaClass.simpleName,
                failure = LateCheckInActionFailure.SAVE_CONFIG,
            )
        }
        return try {
            val report = syncSchedule(now(), zoneId(), true)
            LateCheckInActionResult(config = next, message = messageFor(report))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            LateCheckInActionResult(
                config = next,
                message = "自动值守已保存，但排程失败：" + error.javaClass.simpleName,
                failure = LateCheckInActionFailure.SCHEDULE,
            )
        }
    }

    suspend fun setNotifyOnSuccess(config: ClockInConfig, enabled: Boolean): LateCheckInActionResult {
        val next = config.copy(notifyOnSuccess = enabled)
        return try {
            store().saveConfig(next)
            LateCheckInActionResult(config = next, message = "")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            LateCheckInActionResult(
                config = config,
                message = "通知偏好保存失败：" + error.javaClass.simpleName,
                failure = LateCheckInActionFailure.SAVE_CONFIG,
            )
        }
    }

    suspend fun savePoint(point: ClockInPoint): LateCheckInPointResult =
        try {
            store().savePoint(point)
            LateCheckInPointResult.Saved
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            LateCheckInPointResult.Failed("提交点保存失败：" + error.javaClass.simpleName)
        }

    companion object {
        fun messageFor(report: LateCheckInRuntime.SyncReport): String = when (report) {
            LateCheckInRuntime.SyncReport.Disabled -> "开关还没生效"
            is LateCheckInRuntime.SyncReport.Scheduled ->
                if (report.exactAlarmGranted) {
                    "已排定 " + report.nextStartAt.toLocalTime() + " 自动开始轮询"
                } else {
                    "已排定 " + report.nextStartAt.toLocalTime() +
                        " 自动开始轮询，但未授精确闹钟权限，可能延迟"
                }
            is LateCheckInRuntime.SyncReport.StartedNow ->
                if (report.exactAlarmGranted) {
                    "正在执行今天的晚打卡"
                } else {
                    "正在执行今天的晚打卡，但未授精确闹钟权限，明天可能延迟"
                }
            is LateCheckInRuntime.SyncReport.Unavailable ->
                if (report.reason == ClockInUnavailable.WINDOW_ABSENT) {
                    "今天没有晚打卡时段"
                } else {
                    "时段还没取到，稍后自动重试"
                }
        }
    }
}
