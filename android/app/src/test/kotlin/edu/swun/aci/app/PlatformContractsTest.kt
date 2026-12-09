package edu.swun.aci.app

import edu.swun.aci.app.notify.NotificationHelper
import edu.swun.aci.app.probe.PlatformContracts
import edu.swun.aci.signer.AuthSessionCookies
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android 平台适配器的对外契约（JVM 单测，免真机）。
 *
 * 为什么这些能离开 Android 跑：渠道 ID、重要性数值、可清 cookie 集合、JS 转义
 * 全都是**纯数据/纯函数**。把它们留在 Activity 里就只能靠真机点一遍，而那正是
 * 「本地全绿、真机全废」的典型来源。
 *
 * **通知渠道直接测 [NotificationHelper]，不测任何副本。** 旧版在
 * `PlatformContracts` 里抄了第二份渠道表，测试断言的是副本 —— 把
 * `NotificationHelper.CHANNEL_* ` 改名时测试全绿，而真机上 `notify()`
 * 落到了一个不存在的渠道里（评审 H6）。这一份现在只有一条路径：真源本身。
 */
class PlatformContractsTest {

    @Test
    fun `五档通知渠道 ID 齐全且不重复`() {
        assertEquals(5, NotificationHelper.CHANNEL_IDS.size)
        assertEquals(
            listOf(
                "fg_service_status",
                "schedule_summary",
                "sign_result_alert",
                "sign_result",
                "course_fun",
            ),
            NotificationHelper.CHANNEL_IDS,
        )
        assertEquals(
            NotificationHelper.CHANNEL_IDS.size,
            NotificationHelper.CHANNEL_IDS.toSet().size,
        )
        // 常量与列表必须同源：改名只改一处，两处不相等时这条会红。
        assertEquals(NotificationHelper.CHANNEL_FG_SERVICE_STATUS, NotificationHelper.CHANNEL_IDS[0])
        assertEquals(NotificationHelper.CHANNEL_SCHEDULE_SUMMARY, NotificationHelper.CHANNEL_IDS[1])
        assertEquals(NotificationHelper.CHANNEL_SIGN_RESULT_ALERT, NotificationHelper.CHANNEL_IDS[2])
        assertEquals(NotificationHelper.CHANNEL_SIGN_RESULT, NotificationHelper.CHANNEL_IDS[3])
        assertEquals(NotificationHelper.CHANNEL_COURSE_FUN, NotificationHelper.CHANNEL_IDS[4])
    }

    @Test
    fun `渠道重要性分别是 LOW_DEFAULT_HIGH`() {
        // 2 = IMPORTANCE_LOW / 3 = IMPORTANCE_DEFAULT / 4 = IMPORTANCE_HIGH
        assertEquals(2, NotificationHelper.IMPORTANCE_FG_SERVICE_STATUS)
        assertEquals(3, NotificationHelper.IMPORTANCE_SCHEDULE_SUMMARY)
        assertEquals(4, NotificationHelper.IMPORTANCE_SIGN_RESULT_ALERT)
        assertEquals(
            2,
            NotificationHelper.CHANNEL_IMPORTANCE[NotificationHelper.CHANNEL_FG_SERVICE_STATUS],
        )
        assertEquals(
            3,
            NotificationHelper.CHANNEL_IMPORTANCE[NotificationHelper.CHANNEL_SCHEDULE_SUMMARY],
        )
        assertEquals(
            4,
            NotificationHelper.CHANNEL_IMPORTANCE[NotificationHelper.CHANNEL_SIGN_RESULT_ALERT],
        )
        // 每个渠道都必须有重要性，漏一个 = 系统按默认档（可能响铃）处理
        for (id in NotificationHelper.CHANNEL_IDS) {
            assertTrue("渠道 $id 没有声明重要性", NotificationHelper.CHANNEL_IMPORTANCE.containsKey(id))
        }
        assertEquals(
            NotificationHelper.CHANNEL_IDS.size,
            NotificationHelper.CHANNEL_IMPORTANCE.size,
        )
    }

    @Test
    fun `常驻条明显低于告警档`() {
        val fg = NotificationHelper.CHANNEL_IMPORTANCE.getValue(NotificationHelper.CHANNEL_FG_SERVICE_STATUS)
        val summary =
            NotificationHelper.CHANNEL_IMPORTANCE.getValue(NotificationHelper.CHANNEL_SCHEDULE_SUMMARY)
        val alert = NotificationHelper.CHANNEL_IMPORTANCE.getValue(NotificationHelper.CHANNEL_SIGN_RESULT_ALERT)
        assertTrue("值守常驻条必须比摘要更安静，否则天天响铃导致用户关通知", fg < summary)
        assertTrue("签到结果告警必须最高，否则人醒不过来", summary < alert)
    }

    @Test
    fun `业务 Cookie 清理集合严格等于白名单六个`() {
        // 直接测唯一真源：不再经过 PlatformContracts 的转发层。
        assertEquals(6, AuthSessionCookies.NAMES.size)
        assertEquals(
            listOf("Authorization", "JSESSIONID", "route", "routes", "CASTGC", "happyVoyage"),
            AuthSessionCookies.NAMES,
        )
        assertTrue(AuthSessionCookies.mayClear("Authorization"))
        assertTrue(AuthSessionCookies.mayClear("CASTGC"))
    }

    @Test
    fun `清理集合不含瑞数通行证`() {
        // 只做形态断言：瑞数 cookie 名随会话下发、会变，所以不写实名，
        // 只断言「白名单里每一项都是固定业务名（纯字母，不含数字）」。
        for (name in AuthSessionCookies.NAMES) {
            assertTrue("业务 Cookie 名必须是非空纯字母：$name", name.isNotEmpty() && name.all { it.isLetter() })
        }
    }

    @Test
    fun `白名单之外的名字一个都不许清`() {
        for (name in listOf("EM_TOKEN", "DEVICE_ID", "unknown_cookie", "TEST_COOKIE_NAME", "")) {
            assertFalse("误清 $name 会打断瑞数上下文", AuthSessionCookies.mayClear(name))
        }
        for (name in AuthSessionCookies.NAMES) {
            assertTrue("应允许清业务 Cookie $name", AuthSessionCookies.mayClear(name))
        }
        assertFalse(AuthSessionCookies.mayClear(null))
    }

    @Test
    fun `前台服务类型是 specialUse 而不是 dataSync`() {
        // dataSync 在 API 35 有 24 小时累计 6 小时硬上限，超时抛致命异常。
        assertEquals("specialUse", PlatformContracts.FOREGROUND_SERVICE_TYPE)
        assertTrue(
            PlatformContracts.SPECIAL_USE_SUBTYPE_PROPERTY.endsWith("PROPERTY_SPECIAL_USE_FGS_SUBTYPE"),
        )
        assertEquals("swun-aci:probe", PlatformContracts.WAKE_LOCK_TAG)
    }

    @Test
    fun `探测节拍是四轮每轮十五秒`() {
        assertEquals(4, PlatformContracts.PROBE_ROUNDS)
        assertEquals(15_000L, PlatformContracts.PROBE_INTERVAL_MS)
        // 总时长上限：四轮之间三次间隔 = 45 秒，远小于前台服务的 10 分钟唤醒锁
        assertTrue(PlatformContracts.PROBE_INTERVAL_MS * (PlatformContracts.PROBE_ROUNDS - 1) < 60_000L)
        assertEquals(2 * 60_000L, PlatformContracts.SCHEDULE_TEST_DELAY_MS)
    }

    @Test
    fun `两种探活模式用不同的 requestCode_不互相覆盖`() {
        // AlarmManager 的 FLAG_UPDATE_CURRENT 语义是「同 requestCode + 同 intent = 更新」。
        // 探活与自动重登共用 2001 时，后一次排程会直接把前一次顶掉。
        val probe = edu.swun.aci.app.probe.ProbeScheduler.requestCodeFor(
            edu.swun.aci.app.probe.ProbeForegroundService.MODE_PROBE,
        )
        val relogin = edu.swun.aci.app.probe.ProbeScheduler.requestCodeFor(
            edu.swun.aci.app.probe.ProbeForegroundService.MODE_RELOGIN,
        )
        assertTrue("两种模式的 requestCode 不能相同：$probe", probe != relogin)
        // 红证明：未知 mode 不能退化成「随机一个数字」而与已有模式撞车
        val unknown = edu.swun.aci.app.probe.ProbeScheduler.requestCodeFor("nope")
        assertEquals(probe, unknown)
    }
}
