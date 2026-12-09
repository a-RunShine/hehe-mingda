package edu.swun.aci.app

import edu.swun.aci.app.notify.NotificationCatalog
import edu.swun.aci.app.notify.NotificationDeepLinks
import edu.swun.aci.app.notify.NotificationHelper
import edu.swun.aci.app.notify.SignFailureNotificationCopy
import edu.swun.aci.app.notify.SignFailureNotificationPolicy
import edu.swun.aci.app.notify.SignFailureNotifyAction
import edu.swun.aci.app.notify.SignFailureNotifyFacts
import edu.swun.aci.app.notify.SignFailureNotifyState
import edu.swun.aci.app.ui.PioneerTab
import edu.swun.aci.app.ui.deepLinkTargetFromIntent
import edu.swun.aci.app.ui.notifyScreenFor
import edu.swun.aci.signer.DeepLinkTarget
import edu.swun.aci.signer.SignFailure
import edu.swun.aci.signer.SignFailureReason
import edu.swun.aci.signer.SignFailureSource
import edu.swun.aci.signer.SignFailureStatus
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 签到失败通知的纯路由（#224）：单条 / 多条 / 合并 / 前后台 / 更新不重复响 /
 * 取消 / 跨天 / 深链。
 *
 * 不碰 Android：渠道 ID、是否静音、是否响、通知 ID 与标题正文全是 [SignFailureNotificationPolicy]
 * 的输出，能在 JVM 上逐条断言；壳层只负责把命令投到 NotificationManager。
 */
class SignFailureNotificationTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = LocalDateTime.of(2026, 12, 5, 9, 0).atZone(zone).toInstant().toEpochMilli()

    private fun failure(
        activityId: String = "ACT-1",
        reason: SignFailureReason = SignFailureReason.OUT_OF_SCOPE,
        course: String = "计算机组成原理(02)",
        room: String = "QYT_THT",
        time: String = "08:30-10:05",
        occurredAt: Long = now - 60_000,
        expiresAt: Long = now + 600_000,
        status: SignFailureStatus = SignFailureStatus.OPEN,
        source: SignFailureSource = SignFailureSource.AUTO,
    ) = SignFailure(
        activityId = activityId,
        courseName = course,
        roomName = room,
        courseTime = time,
        occurredAtEpochMillis = occurredAt,
        expiresAtEpochMillis = expiresAt,
        reason = reason,
        status = status,
        source = source,
    )

    private fun facts(
        failures: List<SignFailure>,
        foreground: Boolean = false,
        at: Long = now,
    ) = SignFailureNotifyFacts(
        failures = failures,
        nowEpochMillis = at,
        isForeground = foreground,
        zoneId = zone,
    )

    private fun decide(
        state: SignFailureNotifyState,
        failures: List<SignFailure>,
        foreground: Boolean = false,
        at: Long = now,
    ) = SignFailureNotificationPolicy.route(state, facts(failures, foreground, at))

    // ------------------------------------------------------------ 单条 / 多条

    @Test
    fun `单条用原因标题且正文带课程时间教室`() {
        val command = decide(SignFailureNotifyState(), listOf(failure()))
        assertEquals(SignFailureNotifyAction.POST, command.action)
        assertEquals(1, command.count)
        assertEquals(
            NotificationCatalog.byId("block_region_rejected")?.title,
            command.title,
        )
        assertEquals("计算机组成原理(02) · 08:30-10:05 · QYT_THT", command.body)
        assertEquals(NotificationHelper.NOTIFICATION_ID_SIGN_FAILURE, command.notificationId)
    }

    @Test
    fun `多条用今天N节课没签上并给出列表入口`() {
        val command = decide(
            SignFailureNotifyState(),
            listOf(
                failure(activityId = "A", course = "高等数学"),
                failure(activityId = "B", course = "大学物理"),
            ),
        )
        assertEquals(2, command.count)
        assertEquals("今天 2 节课没签上", command.title)
        assertEquals(SignFailureNotificationPolicy.MULTI_BODY, command.body)
    }

    @Test
    fun `同一活动重复重试只算一条`() {
        val command = decide(
            SignFailureNotifyState(),
            listOf(
                failure(activityId = "A", occurredAt = now - 120_000),
                failure(activityId = "A", occurredAt = now - 10_000, reason = SignFailureReason.UNKNOWN_STATUS),
            ),
        )
        assertEquals(1, command.count)
        // 同一活动取最新一条的原因。
        assertEquals(SignFailureNotificationCopy.titleFor(SignFailureReason.UNKNOWN_STATUS), command.title)
        assertTrue(command.body.startsWith("计算机组成原理(02)"))
    }

    @Test
    fun `已解决与已过期不计入数量`() {
        val command = decide(
            SignFailureNotifyState(),
            listOf(
                failure(activityId = "A"),
                failure(activityId = "B", status = SignFailureStatus.RESOLVED),
                failure(activityId = "C", expiresAt = now),
            ),
        )
        assertEquals(1, command.count)
        assertEquals(SignFailureNotifyAction.POST, command.action)
    }

    @Test
    fun `手动测试不进入通知`() {
        val command = decide(
            SignFailureNotifyState(),
            listOf(failure(source = SignFailureSource.MANUAL_TEST)),
        )
        // 没有可见失败时一律撤销（对不存在的 ID 是 no-op）：手动测试不产生提醒。
        assertEquals(SignFailureNotifyAction.CANCEL, command.action)
        assertEquals(0, command.count)
    }

    // ------------------------------------------------------------ 前后台与重复响

    @Test
    fun `前台静音只进通知栏`() {
        val command = decide(SignFailureNotifyState(), listOf(failure()), foreground = true)
        assertTrue(command.silent)
        assertFalse(command.alert)
        assertEquals(NotificationHelper.CHANNEL_SIGN_RESULT, command.channelId)
        assertEquals(NotificationHelper.NOTIFICATION_ID_SIGN_FAILURE, command.notificationId)
    }

    @Test
    fun `后台第一条走高优渠道响一次`() {
        val command = decide(SignFailureNotifyState(), listOf(failure()), foreground = false)
        assertFalse(command.silent)
        assertTrue(command.alert)
        assertEquals(NotificationHelper.CHANNEL_SIGN_RESULT_ALERT, command.channelId)
        assertTrue(command.next.alerted)
    }

    @Test
    fun `后台后续更新同一条不再响`() {
        val first = decide(SignFailureNotifyState(), listOf(failure(activityId = "A")))
        assertTrue(first.alert)
        val second = decide(
            first.next,
            listOf(failure(activityId = "A"), failure(activityId = "B", course = "大学物理")),
        )
        assertEquals(SignFailureNotifyAction.UPDATE, second.action)
        assertTrue(second.silent)
        assertFalse(second.alert)
        assertEquals(NotificationHelper.NOTIFICATION_ID_SIGN_FAILURE, second.notificationId)
        assertTrue(second.next.alerted)
    }

    @Test
    fun `内容没变且无需补响时不碰通知栏`() {
        val first = decide(SignFailureNotifyState(), listOf(failure()), foreground = true)
        val second = decide(first.next, listOf(failure()), foreground = true)
        assertEquals(SignFailureNotifyAction.NONE, second.action)
    }

    @Test
    fun `前台没响过后转后台仍会响一次`() {
        val foreground = decide(SignFailureNotifyState(), listOf(failure()), foreground = true)
        assertFalse(foreground.next.alerted)
        val background = decide(foreground.next, listOf(failure()), foreground = false)
        assertEquals(SignFailureNotifyAction.UPDATE, background.action)
        assertTrue(background.alert)
        assertFalse(background.silent)
        assertTrue(background.next.alerted)
    }

    // ------------------------------------------------------------ 取消与跨天

    @Test
    fun `全部解决后取消通知`() {
        val first = decide(SignFailureNotifyState(), listOf(failure()))
        val gone = decide(first.next, emptyList())
        assertEquals(SignFailureNotifyAction.CANCEL, gone.action)
        assertEquals(NotificationHelper.NOTIFICATION_ID_SIGN_FAILURE, gone.notificationId)
        assertFalse(gone.next.posted)
    }

    @Test
    fun `空列表总是撤销_哪怕本进程没发过`() {
        // 进程被系统回收后 posted=false，但昨天的通知还在通知栏里：
        // 对不存在的 ID 调 cancel 是 no-op，所以空列表必须无条件撤。
        val command = decide(SignFailureNotifyState(), emptyList())
        assertEquals(SignFailureNotifyAction.CANCEL, command.action)
        assertEquals(NotificationHelper.NOTIFICATION_ID_SIGN_FAILURE, command.notificationId)
        assertEquals(0, command.count)
    }

    @Test
    fun `跨天不把昨天的计数带到今天`() {
        val yesterday = LocalDateTime.of(2026, 12, 4, 20, 0).atZone(zone).toLocalDate()
        val stale = SignFailureNotifyState(
            posted = true,
            day = yesterday,
            alerted = true,
            title = "今天 5 节课没签上",
            body = SignFailureNotificationPolicy.MULTI_BODY,
            count = 5,
        )
        val command = decide(
            stale,
            listOf(failure(activityId = "TODAY", occurredAt = now - 60_000)),
            foreground = false,
        )
        assertEquals(SignFailureNotifyAction.POST, command.action)
        assertEquals(1, command.count)
        assertEquals(SignFailureNotificationCopy.titleFor(SignFailureReason.OUT_OF_SCOPE), command.title)
        // 新的一天第一条在后台可以重新响。
        assertTrue(command.alert)
    }

    @Test
    fun `跨天且今天没有失败时取消昨天那条`() {
        val yesterday = LocalDateTime.of(2026, 12, 4, 20, 0).atZone(zone).toLocalDate()
        val stale = SignFailureNotifyState(posted = true, day = yesterday, alerted = true, count = 3)
        val command = decide(stale, emptyList(), foreground = true)
        assertEquals(SignFailureNotifyAction.CANCEL, command.action)
        assertEquals(0, command.count)
    }

    // ------------------------------------------------------------ 深链

    @Test
    fun `失败列表深链有独立的 kind 与 requestCode`() {
        val spec = NotificationDeepLinks.specFor(DeepLinkTarget.SignFailures)
        assertEquals(NotificationDeepLinks.KIND_SIGN_FAILURES, spec.kind)
        assertEquals(NotificationDeepLinks.REQUEST_CODE_SIGN_FAILURES, spec.requestCode)
        assertEquals("swun-aci://deeplink/sign-failures", spec.dataUri)
        assertNotEquals(
            NotificationDeepLinks.specFor(DeepLinkTarget.Today).requestCode,
            spec.requestCode,
        )
    }

    @Test
    fun `失败列表深链回首页并要求展开浮窗`() {
        assertEquals(
            edu.swun.aci.app.ui.NotifyScreen.SIGN_FAILURES,
            notifyScreenFor(NotificationDeepLinks.KIND_SIGN_FAILURES, null),
        )
        val target = deepLinkTargetFromIntent(NotificationDeepLinks.KIND_SIGN_FAILURES, null)
        assertEquals(PioneerTab.TODAY, target.tab)
        assertTrue(target.openSignFailures)
        // 其它深链不得误触发失败浮窗。
        assertFalse(deepLinkTargetFromIntent(NotificationDeepLinks.KIND_TODAY, null).openSignFailures)
    }

    @Test
    fun `失败通知 ID 不与常驻摘要与告警冲突`() {
        val id = NotificationHelper.NOTIFICATION_ID_SIGN_FAILURE
        assertFalse(
            id in setOf(
                NotificationHelper.NOTIFICATION_ID_FG_SERVICE,
                NotificationHelper.NOTIFICATION_ID_SUMMARY,
                NotificationHelper.NOTIFICATION_ID_ALERT,
                NotificationHelper.NOTIFICATION_ID_SUMMARY_SILENT,
            ),
        )
        assertTrue(id < NotificationHelper.NOTIFICATION_ID_ALERT_BASE)
    }

    @Test
    fun `六类原因都有非空标题且目录语义对得上的两条直接取目录`() {
        SignFailureReason.entries.forEach { reason ->
            assertTrue(
                "原因 " + reason.wire + " 没有通知标题",
                SignFailureNotificationCopy.titleFor(reason).isNotBlank(),
            )
        }
        assertEquals(
            NotificationCatalog.byId("block_region_rejected")?.title,
            SignFailureNotificationCopy.titleFor(SignFailureReason.OUT_OF_SCOPE),
        )
        assertEquals(
            NotificationCatalog.byId("block_room_unconfirmed")?.title,
            SignFailureNotificationCopy.titleFor(SignFailureReason.UNCONFIGURED_ROOM),
        )
    }
}
