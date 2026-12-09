package edu.swun.aci.app.clockin

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import edu.swun.aci.app.notify.NotificationHelper
import edu.swun.aci.clockin.ClockInNotifier
import edu.swun.aci.clockin.ClockInOutcome
import edu.swun.aci.clockin.ClockInStore
import java.time.LocalDate

/**
 * 晚打卡通知适配器：成功默认静默、「待核对 / 失败」各一条告警、需人工处理走高优先级。
 *
 * 同一天同一原因只出现一次（去重键写在晚打卡自己的存储里，不占用课堂通知的账）。
 * 文案只搬事实：待核对不写「成功」，失败不写「没打卡」。
 */
class AndroidClockInNotifier(
    context: Context,
    private val store: ClockInStore,
) : ClockInNotifier {

    private val appContext = context.applicationContext

    override suspend fun notifyOutcome(
        date: LocalDate,
        outcome: ClockInOutcome,
        pointName: String,
    ) {
        val config = try {
            store.loadConfig()
        } catch (error: Exception) {
            // 配置读不出来按默认（成功静默）处理，绝不因为通知偏好把结果吞掉。
            edu.swun.aci.clockin.ClockInConfig()
        }
        val plan = when (outcome) {
            is ClockInOutcome.Submitted -> {
                if (!config.notifyOnSuccess) return
                Notice(
                    reason = "verified",
                    channel = NotificationHelper.CHANNEL_SIGN_RESULT,
                    id = ID_VERIFIED,
                    title = "晚打卡已完成",
                    text = buildString {
                        append("记录已核对")
                        if (pointName.isNotBlank()) append(" · ").append(pointName)
                    },
                    silent = true,
                )
            }
            is ClockInOutcome.SubmittedUnverified -> Notice(
                reason = "unverified",
                channel = NotificationHelper.CHANNEL_SIGN_RESULT_ALERT,
                id = ID_UNVERIFIED,
                title = "晚打卡已提交，待核对",
                text = outcome.detail.ifBlank { "回包成功，但还没有核验到当天记录" },
                silent = false,
            )
            is ClockInOutcome.NeedsHuman -> Notice(
                reason = "needs_human",
                channel = NotificationHelper.CHANNEL_SIGN_RESULT_ALERT,
                id = ID_NEEDS_HUMAN,
                title = "晚打卡需要处理",
                text = outcome.detail.ifBlank { "请打开应用完成验证或到官方入口处理" },
                actionLabel = "去验证",
                silent = false,
            )
            is ClockInOutcome.Failed -> Notice(
                reason = "failed",
                channel = NotificationHelper.CHANNEL_SIGN_RESULT_ALERT,
                id = ID_FAILED,
                title = "晚打卡没有完成",
                text = outcome.detail.ifBlank { "提交失败，请打开应用查看" },
                silent = false,
            )
            ClockInOutcome.OutsideFence -> Notice(
                reason = "outside_fence",
                channel = NotificationHelper.CHANNEL_SIGN_RESULT_ALERT,
                id = ID_NEEDS_HUMAN,
                title = "晚打卡提交点不在校内",
                text = "请打开应用把提交点换到校园围栏内",
                actionLabel = "去换点",
                silent = false,
            )
            else -> return
        }
        if (store.loadNotified(date).contains(plan.reason)) return
        NotificationHelper.ensureChannels(appContext)
        val open = openDetailIntent(appContext)
        NotificationHelper.notify(
            context = appContext,
            channelId = plan.channel,
            notificationId = plan.id,
            title = plan.title,
            text = plan.text,
            silent = plan.silent,
            onlyAlertOnce = true,
            contentIntent = open,
            actionLabel = plan.actionLabel,
            actionIntent = open.takeIf { plan.actionLabel != null },
        )
        store.markNotified(date, plan.reason)
    }

    /**
     * 点按通知（或「去验证 / 去换点」动作）回到应用。
     *
     * 首页根部读取 [EXTRA_OPEN_LATE_CLOCK_IN] 后打开同一张晚打卡详情弹层，
     * 这里不伪造一个不存在的页面。
     */
    private fun openDetailIntent(context: Context): PendingIntent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: return null
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        launch.putExtra(EXTRA_OPEN_LATE_CLOCK_IN, true)
        return PendingIntent.getActivity(
            context,
            REQUEST_CODE_OPEN,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private data class Notice(
        val reason: String,
        val channel: String,
        val id: Int,
        val title: String,
        val text: String,
        val actionLabel: String? = null,
        val silent: Boolean,
    )

    companion object {
        /** 首页 / 通知层读取的「打开晚打卡详情」标记。 */
        const val EXTRA_OPEN_LATE_CLOCK_IN: String = "edu.swun.aci.app.extra.OPEN_LATE_CLOCK_IN"

        private const val REQUEST_CODE_OPEN = 2601
        private const val ID_VERIFIED = 1601
        private const val ID_UNVERIFIED = 1602
        private const val ID_FAILED = 1603
        private const val ID_NEEDS_HUMAN = 1604
    }
}
