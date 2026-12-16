package edu.swun.aci.app.notify

import android.content.Context
import edu.swun.aci.signer.DeepLinkTarget

/** 目录条目变成通知栏里的一条。渠道、是否出声、点按去哪，都在这里决定。 */
object NotificationDispatcher {

    fun targetFor(link: NotifyLink, roomForLink: String?): DeepLinkTarget? = when (link) {
        NotifyLink.NONE -> null
        NotifyLink.TODAY -> DeepLinkTarget.Today
        NotifyLink.CREDENTIALS -> DeepLinkTarget.Settings("credentials")
        NotifyLink.PERMISSIONS -> DeepLinkTarget.Settings("permissions")
        NotifyLink.ROOM -> roomForLink?.takeIf { it.isNotBlank() }?.let { DeepLinkTarget.RoomPicker(it) }
    }

    fun post(
        context: Context,
        id: String,
        vars: Map<String, String?>,
        roomForLink: String? = null,
    ): Boolean {
        val spec = NotificationCatalog.byId(id) ?: return false
        val rendered = NotificationCatalog.render(spec, vars) ?: return false
        if (!NotificationCatalog.postsIndependently(spec)) {
            // 过程态不再发独立通知：原地刷新同一条静默常驻状态条。
            NotificationHelper.updateForegroundProgress(
                context = context,
                title = NotificationHelper.FOREGROUND_TITLE,
                text = rendered.title + " · " + rendered.body,
            )
            return true
        }
        val linkRoom = roomForLink ?: vars["room"]
        NotificationHelper.notify(
            context = context,
            channelId = NotificationCatalog.postingChannel(spec).channelId,
            notificationId = NotificationCatalog.postingNotificationId(spec),
            title = rendered.title,
            text = rendered.body,
            silent = !NotificationCatalog.rings(spec),
            contentIntent = targetFor(spec.link, linkRoom)?.let { target ->
                NotificationDeepLinks.buildContentIntent(
                    context,
                    target,
                    NotificationDeepLinks.requestCodeFor(target),
                )
            },
        )
        return true
    }
}
