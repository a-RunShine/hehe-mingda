package edu.swun.aci.app.seat

import android.content.Context
import edu.swun.aci.app.notify.NotificationDeepLinks
import edu.swun.aci.app.notify.NotificationHelper
import edu.swun.aci.seat.SeatNotification
import edu.swun.aci.seat.SeatNotificationPriority
import edu.swun.aci.seat.SeatNotifier
import edu.swun.aci.signer.DeepLinkTarget

/** 座位通知到既有通知渠道 / ID 的纯映射（供 JVM 单测直接断言）。 */
object SeatNotificationMapping {

    fun channelFor(priority: SeatNotificationPriority): String = when (priority) {
        SeatNotificationPriority.QUIET_RESULT -> NotificationHelper.CHANNEL_SIGN_RESULT
        SeatNotificationPriority.HIGH_ALERT -> NotificationHelper.CHANNEL_SIGN_RESULT_ALERT
    }

    fun notificationIdFor(priority: SeatNotificationPriority): Int = when (priority) {
        SeatNotificationPriority.QUIET_RESULT -> NotificationHelper.NOTIFICATION_ID_SEAT_RESULT
        SeatNotificationPriority.HIGH_ALERT -> NotificationHelper.NOTIFICATION_ID_SEAT_ALERT
    }
}

/**
 * [SeatNotifier] 的 Android 适配层：把核心决定的安静 / 高优通知落到既有渠道，
 * 点按跳到「我的 → 图书馆座位」（复用 settings/seat 深链，不新增页面路由）。
 * 不新建渠道、不改通知目录条目；文案与分类全部来自核心。
 */
class AndroidSeatNotifier(context: Context) : SeatNotifier {

    private val appContext = context.applicationContext

    override suspend fun notify(notification: SeatNotification) {
        NotificationHelper.ensureChannels(appContext)
        val channel = SeatNotificationMapping.channelFor(notification.priority)
        val id = SeatNotificationMapping.notificationIdFor(notification.priority)
        val contentIntent = runCatching {
            NotificationDeepLinks.buildContentIntent(
                appContext,
                DeepLinkTarget.Settings(SEAT_DEEP_LINK_SECTION),
                NotificationDeepLinks.REQUEST_CODE_SETTINGS,
            )
        }.getOrNull()
        NotificationHelper.notify(
            context = appContext,
            channelId = channel,
            notificationId = id,
            title = notification.title,
            text = notification.body,
            contentIntent = contentIntent,
        )
    }

    companion object {
        const val SEAT_DEEP_LINK_SECTION: String = "seat"
    }
}
