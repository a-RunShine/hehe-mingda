package edu.swun.aci.app.notify

import android.content.Context
import edu.swun.aci.app.BuildConfig
import edu.swun.aci.app.data.AcceptanceLog
import edu.swun.aci.signer.DeepLinkTarget
import edu.swun.aci.signer.SignFailure
import edu.swun.aci.signer.SignFailureReason
import edu.swun.aci.signer.SignFailureSource
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 签到失败通知的**纯**路由（#224）。
 *
 * 为什么把它和 Android 壳分开：合并、计数、静音、是否重复响、跨天重置，全是
 * 「给定事实应该发哪条通知」的判断；写进 `NotificationHelper` 就只能靠真机点通知
 * 验证。这里输入事实与上一状态，输出一条命令，JVM 单测覆盖全部分支；
 * [SignFailureNotificationCenter] 只负责把命令落到系统通知上。
 */
object SignFailureNotificationPolicy {

    /** 多条失败时的正文（#220 第 9 节）。 */
    const val MULTI_BODY = "点开查看每节课的原因和补签入口"

    /**
     * 当前应发的通知。[state] 是上一次真正落到系统里的结果，[facts] 是本次事实。
     *
     * 规则：
     *  - 没有未解决失败 → 总是取消（对不存在的 ID 调用 cancel 是 no-op，进程重启后
     *    也能撤掉昨天留下的通知，不依赖进程内 `posted`）；
     *  - 同一天只占一条通知，内容变化就地更新；
     *  - 前台静音，后台且今天还没响过时响一次；之后同一条更新不再响；
     *  - 跨天重置计数；新一天的第一条在后台可以重新响。
     */
    fun route(
        state: SignFailureNotifyState,
        facts: SignFailureNotifyFacts,
    ): SignFailureNotifyCommand {
        val day = Instant.ofEpochMilli(facts.nowEpochMillis).atZone(facts.zoneId).toLocalDate()
        val rows = visible(facts)
        if (rows.isEmpty()) {
            // 无条件取消：对不存在的 ID 调用 cancel 是廉价的 no-op，但只靠进程内
            // `posted` 会漏掉「昨天的通知还在、进程已被系统回收」这种常态。
            return cancelled(day)
        }

        val sameDay = state.posted && state.day == day
        val alertedBefore = sameDay && state.alerted
        val alert = !facts.isForeground && !alertedBefore
        val count = rows.size
        val title = titleOf(rows)
        val body = if (count == 1) singleBody(rows.single()) else MULTI_BODY
        val next = SignFailureNotifyState(
            posted = true,
            day = day,
            alerted = alertedBefore || alert,
            title = title,
            body = body,
            count = count,
        )
        val action = when {
            !sameDay -> SignFailureNotifyAction.POST
            alert || state.title != title || state.body != body || state.count != count ->
                SignFailureNotifyAction.UPDATE
            else -> SignFailureNotifyAction.NONE
        }
        return SignFailureNotifyCommand(
            action = action,
            notificationId = NotificationHelper.NOTIFICATION_ID_SIGN_FAILURE,
            // 前台/静音更新走只进通知栏的渠道；需要响的那一次才走高优告警渠道。
            channelId = if (alert) {
                NotificationHelper.CHANNEL_SIGN_RESULT_ALERT
            } else {
                NotificationHelper.CHANNEL_SIGN_RESULT
            },
            title = title,
            body = body,
            silent = !alert,
            alert = alert,
            count = count,
            next = next,
        )
    }

    /** 只数 `OPEN` 且未过期、非手动测试的失败；同一活动重复重试算一条。 */
    internal fun visible(facts: SignFailureNotifyFacts): List<SignFailure> = facts.failures
        .asSequence()
        .filter { it.source != SignFailureSource.MANUAL_TEST }
        .filter { it.isOpenAt(facts.nowEpochMillis) }
        .groupBy { it.activityId }
        .map { (_, duplicates) -> duplicates.maxByOrNull { it.occurredAtEpochMillis }!! }
        .sortedBy { it.occurredAtEpochMillis }
        .toList()

    private fun titleOf(rows: List<SignFailure>): String = if (rows.size == 1) {
        SignFailureNotificationCopy.titleFor(rows.single().reason)
    } else {
        "今天 " + rows.size + " 节课没签上"
    }

    private fun singleBody(failure: SignFailure): String {
        val parts = listOf(failure.courseName, failure.courseTime, failure.roomName)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return if (parts.isEmpty()) MULTI_BODY else parts.joinToString(" · ")
    }

    private fun cancelled(day: LocalDate): SignFailureNotifyCommand = SignFailureNotifyCommand(
        action = SignFailureNotifyAction.CANCEL,
        notificationId = NotificationHelper.NOTIFICATION_ID_SIGN_FAILURE,
        channelId = NotificationHelper.CHANNEL_SIGN_RESULT,
        title = "",
        body = "",
        silent = true,
        alert = false,
        count = 0,
        next = SignFailureNotifyState(day = day),
    )
}

/**
 * 单条失败的通知标题（#220 第 9 节：用原因对应的现有通知文案）。
 *
 * 目录里语义正好对得上的两条直接取目录原文，避免同一句文案存两份；其余四类
 * 目录里没有能不加变量就渲染的条目（`advice_method_not_allowed` 缺 `{method}`，
 * 回查/过期也没有对应文案），按目录风格在这里补齐，而不是散落到业务层。
 */
object SignFailureNotificationCopy {

    fun titleFor(reason: SignFailureReason): String = when (reason) {
        SignFailureReason.OUT_OF_SCOPE ->
            catalogTitle("block_region_rejected", "签到被拒 · 位置不在签到范围内")
        SignFailureReason.UNCONFIGURED_ROOM ->
            catalogTitle("block_room_unconfirmed", "地点未匹配 · 已拒绝自动签")
        SignFailureReason.UNSUPPORTED_SIGN_TYPE -> "签到方式不支持 · 没自动签"
        SignFailureReason.UNKNOWN_STATUS -> "没法确认这次签上没 · 请手动核对"
        SignFailureReason.ACTIVITY_EXPIRED -> "这次签到已经结束了"
        SignFailureReason.UNKNOWN_SERVER_REASON -> "签到被拒 · 教务没说明原因"
    }

    private fun catalogTitle(id: String, fallback: String): String =
        NotificationCatalog.byId(id)?.title?.takeIf { it.isNotBlank() } ?: fallback
}

/** 通知策略的输入：事实列表、当前时刻与前后台。 */
data class SignFailureNotifyFacts(
    val failures: List<SignFailure>,
    val nowEpochMillis: Long,
    val isForeground: Boolean,
    val zoneId: ZoneId = ZoneId.systemDefault(),
)

/**
 * 上一次真正落到系统里的那条通知。
 *
 * [alerted] 只在内存里：进程被杀后重新计一次「第一条」是可以接受的（宁可多响一次，
 * 也不能因为重启而把一整天的失败静默掉）；跨天存储清理属于 #225，不在这里做。
 */
data class SignFailureNotifyState(
    val posted: Boolean = false,
    val day: LocalDate? = null,
    val alerted: Boolean = false,
    val title: String = "",
    val body: String = "",
    val count: Int = 0,
)

enum class SignFailureNotifyAction {
    /** 没有变化：不碰通知栏。 */
    NONE,

    /** 第一次发 / 跨天替换：用固定 ID 投递。 */
    POST,

    /** 同一天内容变化或需要补响一次：更新同一个 ID。 */
    UPDATE,

    /** 没有未解决失败：撤掉通知。 */
    CANCEL,
}

/** 一条落到通知栏的命令；[next] 是执行后要记住的状态。 */
data class SignFailureNotifyCommand(
    val action: SignFailureNotifyAction,
    val notificationId: Int,
    val channelId: String,
    val title: String,
    val body: String,
    val silent: Boolean,
    val alert: Boolean,
    val count: Int,
    val next: SignFailureNotifyState,
) {
    companion object {
        fun idle(day: LocalDate): SignFailureNotifyCommand = SignFailureNotifyCommand(
            action = SignFailureNotifyAction.NONE,
            notificationId = NotificationHelper.NOTIFICATION_ID_SIGN_FAILURE,
            channelId = NotificationHelper.CHANNEL_SIGN_RESULT,
            title = "",
            body = "",
            silent = true,
            alert = false,
            count = 0,
            next = SignFailureNotifyState(day = day),
        )
    }
}

/**
 * App 是否在前台。服务与 Activity 在同一个进程里，Activity 的 STARTED/STOPPED
 * 就是通知「静音 / 响」的唯一依据。默认 false：进程只被服务拉起时按后台处理。
 */
object AppForegroundState {
    @Volatile
    var isForeground: Boolean = false
}

/**
 * 把失败事实落到系统通知栏的唯一入口（#224）。
 *
 * 所有触发点（提交失败、窗口轮询、前台重读）都调这里；合并与静音判断只在
 * [SignFailureNotificationPolicy] 里做一份，避免「后台发出去了、前台又发一条」。
 */
object SignFailureNotificationCenter {

    private var state = SignFailureNotifyState()

    @Synchronized
    fun reconcile(
        context: Context,
        failures: List<SignFailure>,
        nowEpochMillis: Long,
        isForeground: Boolean,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ) {
        val command = SignFailureNotificationPolicy.route(
            state = state,
            facts = SignFailureNotifyFacts(
                failures = failures,
                nowEpochMillis = nowEpochMillis,
                isForeground = isForeground,
                zoneId = zoneId,
            ),
        )
        state = command.next
        when (command.action) {
            SignFailureNotifyAction.NONE -> Unit
            SignFailureNotifyAction.CANCEL ->
                NotificationHelper.cancelSignFailureNotification(context)
            SignFailureNotifyAction.POST,
            SignFailureNotifyAction.UPDATE,
            -> {
                NotificationHelper.notify(
                    context = context,
                    channelId = command.channelId,
                    notificationId = command.notificationId,
                    title = command.title,
                    text = command.body,
                    silent = command.silent,
                    // 要响的那一次不加「只响一次」；其余更新都加，保证同一条不会再响。
                    onlyAlertOnce = !command.alert,
                    contentIntent = NotificationDeepLinks.buildContentIntent(
                        context,
                        DeepLinkTarget.SignFailures,
                        NotificationDeepLinks.REQUEST_CODE_SIGN_FAILURES,
                    ),
                )
                // #264：权限与渠道都可用才记「已投递」；release 在 `BuildConfig.DEBUG` 处短路，
                // 不为验收日志多做一次权限 / 渠道 binder 调用（评审 P2-1 / P2-7）。
                if (BuildConfig.DEBUG && NotificationHelper.isChannelDeliverable(context, command.channelId)) {
                    AcceptanceLog.event("notification_posted", "count=" + command.count + " action=" + command.action.name.lowercase())
                }
            }
        }
    }
}
