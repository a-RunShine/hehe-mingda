package edu.swun.aci.app.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import edu.swun.aci.app.AppIdentity
import edu.swun.aci.app.MainActivity
import edu.swun.aci.signer.AlertKind
import edu.swun.aci.signer.DeepLinkTarget
import edu.swun.aci.signer.RedactedSummary

/**
 * 三档本地通知渠道 —— **渠道 ID 与重要性的唯一真源**。
 *
 * 为什么必须分档：签到结果的优先级差异很大 —— 「窗内值守中」是背景信息，响铃会
 * 让人以为签上了；「签到成功 / 熔断告警」必须能把人从睡梦里叫醒。压成一档的后果
 * 是要么天天被无意义通知轰炸（用户关掉通知，于是正事也收不到），要么把正事静音掉。
 *
 * 渠道 ID 是**对外契约**：老用户的通知偏好按 ID 存在系统里，改名等于让用户重新设一遍。
 * 所以这份常量只在这里写一次 —— 另起一份「镜像表」的后果是：改了这里、测试断言的是
 * 那份镜像，两边都绿，而真机上 `notify()` 落到了一个不存在的渠道上。
 */
object NotificationHelper {

    /** 前台服务常驻条：静默，不出横幅、不响铃。 */
    const val CHANNEL_FG_SERVICE_STATUS = "fg_service_status"

    /** 日常调度摘要（早间概览 / 进窗 / 出窗收口）：常规提示。 */
    const val CHANNEL_SCHEDULE_SUMMARY = "schedule_summary"

    /** 签到结果与异常熔断：允许横幅与提示音。 */
    const val CHANNEL_SIGN_RESULT_ALERT = "sign_result_alert"

    /** 签到过程（已提交、重试、断网）：只进通知栏，不响铃。漏签不走这条。 */
    const val CHANNEL_SIGN_RESULT = "sign_result"

    /** 课表趣味播报：静音。没保存学年学费时一条都不发。 */
    const val CHANNEL_COURSE_FUN = "course_fun"

    /**
     * 常驻条标题 —— 唯一真源。
     *
     * 更新与首次创建必须是同一句，否则通知栏会出现两条（一条旧标题冻住、一条新的在动）。
     * `ProbeForegroundService.TITLE_FG` 由同一个 [AppIdentity.DISPLAY_NAME] 拼出来，
     * 单测断言两个字符串相等，而不是靠读源码里的字面量。
     */
    const val FOREGROUND_TITLE = AppIdentity.DISPLAY_NAME + " · 自动值守中"

    /** 前台服务常驻通知的固定 ID（同一 ID 反复更新，不会堆成一列）。 */
    const val NOTIFICATION_ID_FG_SERVICE = 1001
    const val NOTIFICATION_ID_SUMMARY = 1002
    const val NOTIFICATION_ID_ALERT = 1003

    /**
     * 无课日的静默摘要单独占一个 ID。
     *
     * 为什么不用 [NOTIFICATION_ID_SUMMARY]：「今天无课」与「今日课表已就绪」是同一天里
     * 前后脚发的两条，共用一个 ID 时后一条会把前一条覆盖掉。静默那条被覆盖看不出问题，
     * 但有课那条被覆盖就等于用户永远只看到「无课」。
     *
     * 数值写死而不是 `NOTIFICATION_ID_SUMMARY + 1`：+1 正好落在 [NOTIFICATION_ID_ALERT] 上，
     * 静默摘要与告警便共用了一个 ID。
     */
    const val NOTIFICATION_ID_SUMMARY_SILENT = 1004

    /**
     * 签到失败合并通知的固定 ID（#224）。
     *
     * 一天只占这一条，更新同一条不按课堆叠；跨天后仍复用同一个 ID，把昨天那条
     * 替换成今天的计数（没有失败就取消）。数值避开 1001–1004 与 1100 起的
     * 高优告警段，否则会顶掉常驻条或某类告警。
     */
    const val NOTIFICATION_ID_SIGN_FAILURE = 1005

    /** 图书馆座位预约结果（安静渠道）与需要处理告警（高优渠道）的独立通知 ID。 */
    const val NOTIFICATION_ID_SEAT_RESULT = 1010
    const val NOTIFICATION_ID_SEAT_ALERT = 1011

    /** 三档渠道的重要性。 */
    const val IMPORTANCE_FG_SERVICE_STATUS: Int = NotificationManager.IMPORTANCE_LOW
    const val IMPORTANCE_SCHEDULE_SUMMARY: Int = NotificationManager.IMPORTANCE_DEFAULT
    const val IMPORTANCE_SIGN_RESULT_ALERT: Int = NotificationManager.IMPORTANCE_HIGH

    /** 渠道 ID -> 重要性。**由上面的常量派生**，不再手写第二份。 */
    val CHANNEL_IMPORTANCE: Map<String, Int> = LinkedHashMap<String, Int>().apply {
        put(CHANNEL_FG_SERVICE_STATUS, IMPORTANCE_FG_SERVICE_STATUS)
        put(CHANNEL_SCHEDULE_SUMMARY, IMPORTANCE_SCHEDULE_SUMMARY)
        put(CHANNEL_SIGN_RESULT_ALERT, IMPORTANCE_SIGN_RESULT_ALERT)
        put(CHANNEL_SIGN_RESULT, IMPORTANCE_SCHEDULE_SUMMARY)
        put(CHANNEL_COURSE_FUN, IMPORTANCE_FG_SERVICE_STATUS)
    }

    /** 渠道 ID 列表（顺序即创建顺序，供单测与创建代码共享）。 */
    val CHANNEL_IDS: List<String> = CHANNEL_IMPORTANCE.keys.toList()

    /**
     * 渠道创建是幂等的：已存在时系统忽略声音和重要性。
     * 所以这里的静音只保证新安装；老安装上的渠道声音归用户持有。
     */
    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channels = NotifyChannel.entries.distinctBy { it.channelId }.map { spec ->
            NotificationChannel(spec.channelId, spec.systemDisplayName, spec.importance).apply {
                description = spec.channelDescription
                if (spec == NotifyChannel.RESIDENT) setShowBadge(false)
                if (!spec.audible) {
                    enableVibration(false)
                    setSound(null, null)
                } else if (spec.vibrates) {
                    enableVibration(true)
                }
            }
        }
        manager.createNotificationChannels(channels)
    }

    /**
     * 摘要通知的 ID：有课日与非静默摘要共用 [NOTIFICATION_ID_SUMMARY]，无课日静默那条
     * 单独一个 ID，两条不会互相覆盖。
     */
    fun summaryNotificationId(silent: Boolean): Int =
        if (silent) NOTIFICATION_ID_SUMMARY_SILENT else NOTIFICATION_ID_SUMMARY

    /**
     * 高优告警 ID 段的起点。
     *
     * 为什么另起一段而不是从 [NOTIFICATION_ID_ALERT] 顺延：1003 仍被壳层（闹钟接收器 /
     * 服务里不属于任何 [AlertKind] 的兜底告警）当作单条告警使用。两个来源共用 1003 时，
     * 「排程被拒」会把「签到成功」顶掉 —— 症状是用户只看到一条无关告警。
     */
    const val NOTIFICATION_ID_ALERT_BASE = 1100

    /**
     * 高优告警的 ID：**每个 [AlertKind] 各占一个**，而不是全部挤在 [NOTIFICATION_ID_ALERT]。
     *
     * 为什么：同一时段里 SIGN_SUCCESS 与 UNCONFIGURED_ROOM 可能前后脚到达，
     * 共用一个 ID 时后者会把「签到成功」那条直接顶掉 —— 用户以为没签上，回头手动再签一次。
     */
    fun alertNotificationId(kind: AlertKind): Int = NOTIFICATION_ID_ALERT_BASE + kind.ordinal

    /** 前台服务的常驻通知。内容只说「在值守 / 已完成几轮」，绝不含身份字段。 */
    fun buildForegroundNotification(context: Context, title: String, text: String): Notification =
        NotificationCompat.Builder(context, CHANNEL_FG_SERVICE_STATUS)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
            .setContentText(RedactedSummary.scrub(text))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()

    /**
     * **更新**前台服务那条常驻通知的正文（不重新 `startForeground`）。
     *
     * 为什么必须走这里而不是反复 `startForeground`：ColorOS / MIUI 这类 ROM 会对
     * 「后台反复进前台」做限制，表现是切出应用后通知不再更新，而服务本身还活着
     * （真机反馈的「切出软件界面后探活通知不再更新」就是它）。`startForeground` 只在
     * `onCreate` 调一次，之后一律用 `NotificationManager.notify` 同 ID 覆盖。
     *
     * 与 [notify] 的两点不同：
     *  1. `setOngoing(true)`：它必须仍然是那条不可滑掉的常驻条；
     *  2. 不做权限判断与 `autoCancel`：前台服务的通知属于服务生命周期，系统会随
     *     `stopForeground` 一起移除。
     */
    fun updateForegroundProgress(context: Context, title: String, text: String) {
        val safeText = RedactedSummary.scrub(text)
        val notification = NotificationCompat.Builder(context, CHANNEL_FG_SERVICE_STATUS)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(RedactedSummary.scrub(title))
            .setContentText(safeText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(safeText))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
        try {
            NotificationManagerCompat.from(context)
                .notify(NOTIFICATION_ID_FG_SERVICE, notification)
        } catch (e: SecurityException) {
            // 通知权限被撤销是正常状态，不该让探活崩掉。
        }
    }

    /**
     * 撤掉前台服务的常驻通知。
     *
     * 服务主动 `stopForeground` 之外，业务层「本轮值守结束」也要能明确收口 ——
     * 留下一条「值守中」的假象比没有通知更糟。
     */
    fun cancelForeground(context: Context) {
        try {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID_FG_SERVICE)
        } catch (e: SecurityException) {
            // 同上：权限被撤销时取消通知抛异常不代表业务出错。
        }
    }

    /**
     * 撤掉签到失败合并通知（#224）：当天失败全部解决 / 过期，或跨天重置后今天没有失败。
     *
     * 与 [cancelForeground] 一样吞掉权限异常：撤销通知权限后 `cancel` 仍可能抛
     * `SecurityException`，那不是业务错误。
     */
    fun cancelSignFailureNotification(context: Context) {
        try {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID_SIGN_FAILURE)
        } catch (e: SecurityException) {
            // 通知权限被撤销是正常状态。
        }
    }

    /**
     * 结果/摘要通知。
     *
     * **脱敏在这里发生，不指望调用方**：标题与正文都过一遍 [RedactedSummary.scrub]。
     * 这条链路的下游是服务端原始响应片段（`ProbeClassifier` 的 `raw.take(80)`），
     * 而 `user/info` 的响应体里就有姓名与学号 —— 通知栏、锁屏预览、通知历史
     * 都是能被别人看到的地方（#72 Story 31）。
     *
     * @param silent 无课日摘要等「知道了就行」的通知：不出横幅、不响铃
     * @param onlyAlertOnce 同一条通知只在**第一次**展示时响/震动；之后用同一个 ID
     *   更新时不再打扰用户（#224 的「第一条响，后续更新不再响」）。
     * @param contentIntent 点按跳转；null = 只留在通知栏
     */
    fun notify(
        context: Context,
        channelId: String,
        notificationId: Int,
        title: String,
        text: String,
        silent: Boolean = false,
        onlyAlertOnce: Boolean = false,
        contentIntent: PendingIntent? = null,
        /** 通知上的一个动作按钮（例如「去验证」）；与 [actionIntent] 同时给才画。 */
        actionLabel: String? = null,
        actionIntent: PendingIntent? = null,
    ) {
        if (channelId == CHANNEL_SIGN_RESULT_ALERT || channelId == CHANNEL_SCHEDULE_SUMMARY) {
            if (!hasPostNotificationPermission(context)) return
        }
        val safeTitle = RedactedSummary.scrub(title)
        val safeText = RedactedSummary.scrub(text)
        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(safeTitle)
            .setContentText(safeText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(safeText))
            .setSilent(silent)
            .setOnlyAlertOnce(onlyAlertOnce)
            .setAutoCancel(true)
            .apply {
                if (contentIntent != null) setContentIntent(contentIntent)
                if (actionLabel != null && actionIntent != null) {
                    addAction(0, actionLabel, actionIntent)
                }
            }
            .build()
        try {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        } catch (e: SecurityException) {
            // 用户撤销了通知权限：这是正常状态，不该让探活崩掉。
        }
    }

    /** `POST_NOTIFICATIONS` 从 Android 13 才是运行时权限。 */
    const val POST_NOTIFICATIONS_SDK: Int = 33

    /**
     * 能不能发通知。
     * 13 以下没有这项运行时权限，系统会把检查结果显示成没授予，不能据此判断。
     * 用户在系统里关掉通知时，[notificationsEnabled] 为 false，两个年代都算没开。
     */
    fun allowsPostNotifications(
        sdkInt: Int,
        runtimeGranted: Boolean,
        notificationsEnabled: Boolean,
    ): Boolean {
        if (!notificationsEnabled) return false
        if (sdkInt < POST_NOTIFICATIONS_SDK) return true
        return runtimeGranted
    }

    /** Android 13+ 需要运行时权限；低版本只看通知开关。 */
    fun hasPostNotificationPermission(context: Context): Boolean = allowsPostNotifications(
        sdkInt = Build.VERSION.SDK_INT,
        runtimeGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED,
        notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled(),
    )

    /**
     * 验收日志用（#264 评审 P2-1）：权限在，且这个渠道没被用户单独关掉。
     *
     * `areNotificationsEnabled()` 只看应用总开关；用户关掉某个渠道后它仍为 true，
     * 通知栏却什么都不会出现。渠道 importance 为 NONE 时同样不可见。
     */
    fun isChannelDeliverable(context: Context, channelId: String): Boolean {
        if (!hasPostNotificationPermission(context)) return false
        val channel = NotificationManagerCompat.from(context).getNotificationChannel(channelId)
            ?: return false
        return channel.importance != NotificationManager.IMPORTANCE_NONE
    }
}

/**
 * 一条点按跳转的**纯数据**描述：目标种类、参数、requestCode 与 data URI。
 *
 * 为什么把 spec 与 `PendingIntent` 分开：`PendingIntent.getActivity` 需要真实
 * `Context`，JVM 单测跑不了；而「哪个目标对应哪个 requestCode / URI」恰恰是
 * 最容易写错、也最该被断言的部分（写错的表现是两个通知互相顶掉，真机上才看得见）。
 */
data class DeepLinkSpec(
    val kind: String,
    val argument: String?,
    val requestCode: Int,
    val dataUri: String,
)

/**
 * 高优告警点按后的跳转契约。
 *
 * 与 [edu.swun.aci.signer.DeepLinkTarget] 一一对应：sealed class 里的每个分支都能
 * 映射成一条 [DeepLinkSpec]，两边不会漂移 —— 新增分支时这里的 `when` 编译期就红。
 */
object NotificationDeepLinks {

    const val EXTRA_TARGET_KIND = "edu.swun.aci.app.extra.TARGET_KIND"
    const val EXTRA_TARGET_ARG = "edu.swun.aci.app.extra.TARGET_ARG"

    const val KIND_TODAY = "today"
    const val KIND_SETTINGS = "settings"
    const val KIND_REGION_PICKER = "room_picker"

    /** 签到失败列表（#224）：点合并通知后直接展开失败浮窗。 */
    const val KIND_SIGN_FAILURES = "sign_failures"

    /** 基础 requestCode。必须避开 ProbeScheduler 的 2001/2002 与闹钟规划的 2100+。 */
    const val REQUEST_CODE_TODAY = 2200
    const val REQUEST_CODE_SETTINGS = 2201
    const val REQUEST_CODE_REGION_PICKER = 2202
    const val REQUEST_CODE_SIGN_FAILURES = 2203

    /** 目标 -> spec。纯函数，单测直接断言每一条分支。 */
    fun specFor(target: DeepLinkTarget): DeepLinkSpec = when (target) {
        DeepLinkTarget.Today -> DeepLinkSpec(
            kind = KIND_TODAY,
            argument = null,
            requestCode = REQUEST_CODE_TODAY,
            dataUri = "swun-aci://deeplink/today",
        )
        is DeepLinkTarget.Settings -> DeepLinkSpec(
            kind = KIND_SETTINGS,
            argument = target.section,
            requestCode = REQUEST_CODE_SETTINGS,
            dataUri = "swun-aci://deeplink/settings/" + target.section,
        )
        is DeepLinkTarget.RoomPicker -> DeepLinkSpec(
            kind = KIND_REGION_PICKER,
            argument = target.roomName,
            requestCode = REQUEST_CODE_REGION_PICKER,
            dataUri = "swun-aci://deeplink/room/" + target.roomName,
        )
        DeepLinkTarget.SignFailures -> DeepLinkSpec(
            kind = KIND_SIGN_FAILURES,
            argument = null,
            requestCode = REQUEST_CODE_SIGN_FAILURES,
            dataUri = "swun-aci://deeplink/sign-failures",
        )
    }

    /** 目标的 requestCode（[specFor] 的薄投影，供调用方不必关心 spec 全貌）。 */
    fun requestCodeFor(target: DeepLinkTarget): Int = specFor(target).requestCode

    /**
     * 构造点按跳转。
     *
     * `data` 参与 `PendingIntent` 的 identity：教室选点对不同 roomName 必须能各自保留
     * （同一 requestCode 只按 data 区分），否则「先点 A 教室再点 B 教室」都跳到 A。
     */
    fun buildContentIntent(context: Context, target: DeepLinkTarget, requestCode: Int): PendingIntent {
        val spec = specFor(target)
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .putExtra(EXTRA_TARGET_KIND, spec.kind)
            .putExtra(EXTRA_TARGET_ARG, spec.argument)
            .setData(Uri.parse(spec.dataUri))
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
