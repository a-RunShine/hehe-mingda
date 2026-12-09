package edu.swun.aci.app

import edu.swun.aci.app.notify.ForegroundStatusText
import edu.swun.aci.app.notify.NotificationDeepLinks
import edu.swun.aci.app.notify.NotificationHelper
import edu.swun.aci.app.notify.NotifyChannel
import edu.swun.aci.app.probe.ProbeForegroundService
import edu.swun.aci.app.probe.ProbeScheduler
import edu.swun.aci.app.probe.ScheduleAlarmPlanner
import edu.swun.aci.signer.AlertKind
import edu.swun.aci.signer.DeepLinkTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 三档通知的**纯**契约：深链映射、通知 ID 去重、常驻条文本。
 *
 * 这里完全不碰 Android：`PendingIntent` 之外的判断（哪个目标配哪个 requestCode / data URI、
 * 哪个 AlertKind 配哪个通知 ID）全是纯数据，一旦在壳层里手写就永远测不到 ——
 * 而它们写错的表现是「两条通知互相顶掉」，只有真机连点两次才看得见。
 */
class AndroidNotifierTest {

    // -------------------------------------------------------------------
    // 深链：目标 -> (kind, arg, requestCode, dataUri)
    // -------------------------------------------------------------------

    @Test
    fun `今日页深链的种类与 requestCode`() {
        val spec = NotificationDeepLinks.specFor(DeepLinkTarget.Today)
        assertEquals(NotificationDeepLinks.KIND_TODAY, spec.kind)
        assertNull(spec.argument)
        assertEquals(NotificationDeepLinks.REQUEST_CODE_TODAY, spec.requestCode)
        assertEquals("swun-aci://deeplink/today", spec.dataUri)
    }

    @Test
    fun `设置页深链带上分区参数`() {
        val spec = NotificationDeepLinks.specFor(DeepLinkTarget.Settings("credentials"))
        assertEquals(NotificationDeepLinks.KIND_SETTINGS, spec.kind)
        assertEquals("credentials", spec.argument)
        assertEquals(NotificationDeepLinks.REQUEST_CODE_SETTINGS, spec.requestCode)
        assertTrue(spec.dataUri.endsWith("/credentials"))
    }

    @Test
    fun `教室选点深链带上 roomName`() {
        val spec = NotificationDeepLinks.specFor(DeepLinkTarget.RoomPicker("QYT_THT"))
        assertEquals(NotificationDeepLinks.KIND_REGION_PICKER, spec.kind)
        assertEquals("QYT_THT", spec.argument)
        assertEquals(NotificationDeepLinks.REQUEST_CODE_REGION_PICKER, spec.requestCode)
        assertTrue(spec.dataUri.endsWith("/QYT_THT"))
    }

    @Test
    fun `同一目标种类换参数时 data 不同_不会互相顶掉`() {
        // PendingIntent 的 identity 只认 action + data + type + component，不看 extras。
        // 两条教室通知若 data 相同，点第二条会跳到第一条的教室。
        val a = NotificationDeepLinks.specFor(DeepLinkTarget.RoomPicker("QYT_THT"))
        val b = NotificationDeepLinks.specFor(DeepLinkTarget.RoomPicker("BX"))
        assertEquals(a.requestCode, b.requestCode)
        assertNotEquals(a.dataUri, b.dataUri)
    }

    @Test
    fun `三个目标种类的 requestCode 互不相同`() {
        val codes = listOf(
            DeepLinkTarget.Today,
            DeepLinkTarget.Settings("credentials"),
            DeepLinkTarget.RoomPicker("BX"),
        ).map { NotificationDeepLinks.requestCodeFor(it) }
        assertEquals(codes.size, codes.toSet().size)
        assertEquals(NotificationDeepLinks.requestCodeFor(DeepLinkTarget.Today), codes[0])
    }

    @Test
    fun `深链 requestCode 与探活及窗口闹钟都不撞车`() {
        val probe = ProbeScheduler.requestCodeFor(ProbeForegroundService.MODE_PROBE)
        val relogin = ProbeScheduler.requestCodeFor(ProbeForegroundService.MODE_RELOGIN)
        val reserved = mutableSetOf(probe, relogin, ScheduleAlarmPlanner.REQUEST_CODE_MORNING_SYNC)
        for (index in 0 until ScheduleAlarmPlanner.MAX_WINDOW_ALARMS) {
            reserved.add(ScheduleAlarmPlanner.requestCodeForWindow(index))
        }
        for (target in listOf(
            DeepLinkTarget.Today,
            DeepLinkTarget.Settings("s"),
            DeepLinkTarget.RoomPicker("r"),
        )) {
            val code = NotificationDeepLinks.requestCodeFor(target)
            assertFalse("深链 requestCode $code 与闹钟/探活冲突", reserved.contains(code))
        }
    }

    @Test
    fun `EXTRA 键名是稳定的对外契约`() {
        // 这些字符串被 MainActivity 侧读取，改名等于「点了没跳转」而编译期无感。
        assertEquals("edu.swun.aci.app.extra.TARGET_KIND", NotificationDeepLinks.EXTRA_TARGET_KIND)
        assertEquals("edu.swun.aci.app.extra.TARGET_ARG", NotificationDeepLinks.EXTRA_TARGET_ARG)
    }

    // -------------------------------------------------------------------
    // 通知 ID：摘要与告警必须各自独立
    // -------------------------------------------------------------------

    @Test
    fun `无课日静默摘要用独立通知 ID`() {
        assertNotEquals(
            NotificationHelper.summaryNotificationId(silent = true),
            NotificationHelper.summaryNotificationId(silent = false),
        )
        assertEquals(
            NotificationHelper.NOTIFICATION_ID_SUMMARY,
            NotificationHelper.summaryNotificationId(silent = false),
        )
    }

    @Test
    fun `每个 AlertKind 有自己的通知 ID_签到成功不会被待配教室顶掉`() {
        val ids = AlertKind.entries.map { NotificationHelper.alertNotificationId(it) }
        assertEquals("AlertKind 数量与 ID 数量必须一致", ids.size, ids.toSet().size)
        assertNotEquals(
            NotificationHelper.alertNotificationId(AlertKind.SIGN_SUCCESS),
            NotificationHelper.alertNotificationId(AlertKind.UNCONFIGURED_ROOM),
        )
        // 红证明：告警 ID 段不能压到摘要/常驻条的三个固定 ID 上。
        val fixed = setOf(
            NotificationHelper.NOTIFICATION_ID_FG_SERVICE,
            NotificationHelper.NOTIFICATION_ID_SUMMARY,
            NotificationHelper.NOTIFICATION_ID_SUMMARY_SILENT,
        )
        for (id in ids) assertFalse("告警 ID $id 与固定 ID 冲突", fixed.contains(id))
    }

    // -------------------------------------------------------------------
    // 常驻条文本
    // -------------------------------------------------------------------

    @Test
    fun `常驻条文本是课程_教室_最近轮询三段式`() {
        assertEquals(
            "高等数学 · BX · 最近轮询 08:30:05",
            ForegroundStatusText.format("高等数学", "BX", "08:30:05"),
        )
    }

    @Test
    fun `课程名或教室缺失时不留下悬空分隔符`() {
        val noCourse = ForegroundStatusText.format("", "BX", "08:30:05")
        assertTrue(noCourse.startsWith(ForegroundStatusText.NO_COURSE + " · BX"))
        val noRoom = ForegroundStatusText.format("高等数学", null, "08:30:05")
        assertTrue(noRoom.contains(ForegroundStatusText.NO_ROOM))
        val empty = ForegroundStatusText.format("  ", "", "  ")
        assertFalse("空输入不该留下两个连续分隔符", empty.contains(" ·  · "))
    }

    @Test
    fun `常驻条文本里不出现姓名与学号`() {
        val text = ForegroundStatusText.format(
            "高等数学 xm=\"测试丙同学\"",
            "BX",
            "08:30:05",
        )
        assertFalse("常驻条泄露姓名：$text", text.contains("测试丙同学"))
        assertTrue(text.contains(edu.swun.aci.signer.RedactedSummary.NAME_PLACEHOLDER))
    }

    @Test
    fun `常驻标题与渠道显示名都带应用名`() {
        // #358：四处显示名一致。渠道名在系统通知设置里单独出现，不带应用名就退回旧品牌观感。
        assertTrue(
            "常驻标题没有以应用名开头：${NotificationHelper.FOREGROUND_TITLE}",
            NotificationHelper.FOREGROUND_TITLE.startsWith(AppIdentity.DISPLAY_NAME),
        )
        NotifyChannel.entries.forEach { channel ->
            assertTrue(
                "渠道 ${channel.channelId} 的显示名没有应用名：${channel.systemDisplayName}",
                channel.systemDisplayName.startsWith(AppIdentity.DISPLAY_NAME),
            )
        }
    }

    @Test
    fun `常驻条标题只有一处真源_前台服务读的是同一句`() {
        // 更新与首次创建分处两个文件；两句不同就会在通知栏留下两条（一条冻住）。
        // 断言两个字符串相等（行为），而不是读源码找字面量：后者会逼实现保留重复字面量。
        assertEquals(
            "前台服务里的常驻条标题与 NotificationHelper.FOREGROUND_TITLE 漂移了",
            NotificationHelper.FOREGROUND_TITLE,
            ProbeForegroundService.TITLE_FG,
        )
    }
}
