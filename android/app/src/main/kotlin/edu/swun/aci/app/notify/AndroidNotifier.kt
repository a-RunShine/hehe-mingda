package edu.swun.aci.app.notify

import android.content.Context
import edu.swun.aci.signer.AlertKind
import edu.swun.aci.signer.DeepLinkTarget
import edu.swun.aci.signer.Notifier
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.SignFailure

/**
 * 常驻条正文的**纯**格式化：`课程 · 教室 · 最近轮询 HH:mm:ss`。
 *
 * 为什么单独抽出来：服务层每次刷新都要拼这段文本，而它一旦在服务里手拼，
 * 「课程名缺失」与「教室未配置」这两个分支就只能靠真机肉眼看。纯函数可以在 JVM 上
 * 断言全部分支，且**脱敏就在出口**（课程名来自教务，可能是任何东西）。
 */
object ForegroundStatusText {

    /** 课程名缺失时的兜底：不写空串，否则通知栏会留下一个悬空的 ` · 教室`。 */
    const val NO_COURSE = "值守待命"

    /** 教室未配置时的兜底：与 [edu.swun.aci.signer.RoomVerdict] 的「待配教室」口径一致。 */
    const val NO_ROOM = "待配教室"

    /** 拼一行常驻条正文。每个分片都过 [RedactedSummary.scrub]，最后整行再过一遍。 */
    fun format(courseName: String, roomName: String?, lastPollAt: String): String {
        val course = scrub(courseName).takeIf { it.isNotBlank() } ?: NO_COURSE
        val room = scrub(roomName.orEmpty()).takeIf { it.isNotBlank() } ?: NO_ROOM
        val at = scrub(lastPollAt).takeIf { it.isNotBlank() } ?: "--:--:--"
        return RedactedSummary.scrub(course + " · " + room + " · 最近轮询 " + at)
    }

    private fun scrub(value: String): String = RedactedSummary.scrub(value).trim()
}

/**
 * [Notifier] 的 Android 实现：三档通知 + 点按跳转的唯一落地处。
 *
 * 为什么需要它而不是让调用点直接摸 `NotificationHelper`：编排层（:core-signer 的
 * `AttendanceOrchestrator`）只认 [Notifier] 端口，它跑在纯 JVM 上、拿不到 `Context`；
 * 而渠道选择、通知 ID 去重、深链构造全是平台判断。这层壳把它们挡在端口后面。
 *
 * 常驻条**不在这里直接写通知**，而是转交 [foregroundUpdater]：
 * `startForeground` 只能调一次、之后一律 `notify` 更新（ColorOS / MIUI 会限制反复进前台），
 * 这个「第几次」的状态只有服务自己知道。默认实现退化为直接更新通知，供没有服务在跑的场景使用。
 */
class AndroidNotifier(
    private val context: Context,
    private val foregroundUpdater: (courseName: String, roomName: String?, lastPollAt: String) -> Unit =
        { courseName, roomName, lastPollAt ->
            NotificationHelper.updateForegroundProgress(
                context,
                NotificationHelper.FOREGROUND_TITLE,
                ForegroundStatusText.format(courseName, roomName, lastPollAt),
            )
        },
    private val foregroundClearer: () -> Unit = {
        NotificationHelper.cancelForeground(context)
    },
    private val facts: () -> NotifyFacts = { NotifyFactsHolder.current },
) : Notifier {

    override fun publishNotifyContext(
        course: String?,
        room: String?,
        time: String?,
        method: String?,
        allowed: String?,
        attempts: Int?,
        phase: String?,
        reset: Boolean,
    ) {
        if (reset) NotifyFactsHolder.reset()
        val base = NotifyFactsHolder.current
        NotifyFactsHolder.current = base.copy(
            course = course?.takeIf { it.isNotBlank() } ?: base.course,
            room = room?.takeIf { it.isNotBlank() } ?: base.room,
            time = time?.takeIf { it.isNotBlank() } ?: base.time,
            method = method?.takeIf { it.isNotBlank() } ?: base.method,
            allowed = allowed?.takeIf { it.isNotBlank() } ?: base.allowed,
            attempts = attempts ?: base.attempts,
        )
        if (!phase.isNullOrBlank()) NotifyFactsHolder.phase = phase
    }

    /** 常驻条刷新：转交给服务层，由它决定「首次 startForeground」还是「之后 notify」。 */
    override fun updateForegroundStatus(courseName: String, roomName: String?, lastPollAt: String) {
        if (courseName.isNotBlank()) {
            publishNotifyContext(course = courseName)
        }
        if (!roomName.isNullOrBlank()) {
            publishNotifyContext(room = roomName)
        }
        foregroundUpdater(courseName, roomName, lastPollAt)
    }

    /** 收口：撤掉常驻条（是否连 `stopForeground` 一起做由注入的 clearer 决定）。 */
    override fun clearForegroundStatus() {
        foregroundClearer()
    }

    /**
     * 日常摘要（早间概览 / 进窗 / 出窗）。
     *
     * `silent = true`（无课日）走独立的通知 ID：否则它会与同日「课表已就绪」互相覆盖，
     * 而那两条的顺序并不固定。
     */
    override fun postScheduleSummary(title: String, body: String, silent: Boolean) {
        NotificationHelper.notify(
            context = context,
            channelId = NotificationHelper.CHANNEL_SCHEDULE_SUMMARY,
            notificationId = NotificationHelper.summaryNotificationId(silent),
            title = title,
            text = body,
            silent = silent,
            contentIntent = NotificationDeepLinks.buildContentIntent(
                context,
                DeepLinkTarget.Today,
                NotificationDeepLinks.REQUEST_CODE_TODAY,
            ),
        )
    }

    /**
     * 高优告警：每个 [AlertKind] 独立通知 ID，并挂上点按跳转。
     *
     * 共用一个 ID 的后果是「签到成功」被随后到达的「待配教室」顶掉 —— 用户看到的是
     * 一条待配教室提示，于是以为没签上，回头手动再签一次。
     */
    override fun postHighPriorityAlert(
        kind: AlertKind,
        title: String,
        body: String,
        deepLink: DeepLinkTarget?,
    ) {
        var known = facts()
        val roomLink = (deepLink as? DeepLinkTarget.RoomPicker)?.roomName
        if (known.room.isNullOrBlank() && !roomLink.isNullOrBlank()) {
            known = known.copy(room = roomLink)
        }
        val chosen = AlertRouting.chooseCopy(kind, title, body, known.vars())
        if (chosen.catalogId != null) {
            val posted = NotificationDispatcher.post(
                context = context,
                id = chosen.catalogId,
                vars = known.vars(),
                roomForLink = known.room,
            )
            if (posted) return
        }
        val fallback = AlertRouting.fallbackPost(kind)
        NotificationHelper.notify(
            context = context,
            channelId = fallback.channelId,
            notificationId = NotificationHelper.alertNotificationId(kind),
            title = chosen.title,
            text = chosen.body,
            silent = fallback.silent,
            contentIntent = deepLink?.let { target ->
                NotificationDeepLinks.buildContentIntent(
                    context,
                    target,
                    NotificationDeepLinks.requestCodeFor(target),
                )
            },
        )
    }

    /**
     * 签到失败合并通知（#224）：交给 [SignFailureNotificationCenter] 做一天一条的合并，
     * 前后台由 [AppForegroundState] 决定（前台静音 / 后台响）。
     */
    override fun updateSignFailureNotification(failures: List<SignFailure>, nowEpochMillis: Long) {
        SignFailureNotificationCenter.reconcile(
            context = context,
            failures = failures,
            nowEpochMillis = nowEpochMillis,
            isForeground = AppForegroundState.isForeground,
        )
    }
}
