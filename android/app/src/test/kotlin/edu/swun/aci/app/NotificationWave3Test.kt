package edu.swun.aci.app

import edu.swun.aci.app.notify.AlertRouting
import edu.swun.aci.app.notify.PermissionGap
import edu.swun.aci.app.notify.RoomTodoPosts
import edu.swun.aci.app.notify.CatalogCoverage
import edu.swun.aci.app.notify.DigestPosts
import edu.swun.aci.app.notify.ForegroundStatusText
import edu.swun.aci.app.notify.FunBroadcasts
import edu.swun.aci.app.notify.FunInput
import edu.swun.aci.signer.MissedSignPolicy
import edu.swun.aci.signer.MissedSignQuery
import edu.swun.aci.app.notify.NotificationCatalog
import edu.swun.aci.app.notify.NotificationHelper
import edu.swun.aci.app.notify.NotificationDispatcher
import edu.swun.aci.app.notify.NotifyChannel
import edu.swun.aci.app.notify.NotifyFacts
import edu.swun.aci.app.notify.NotifyFactsHolder
import edu.swun.aci.app.notify.NotifyGroup
import edu.swun.aci.app.notify.NotifyLink
import edu.swun.aci.app.notify.ResidentTrack
import edu.swun.aci.app.notify.TuitionGate
import edu.swun.aci.app.ui.NotifyScreen
import edu.swun.aci.app.ui.notifyScreenFor
import edu.swun.aci.signer.AlertKind
import edu.swun.aci.signer.BuildingRegistry
import edu.swun.aci.signer.CampusMap
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.DeepLinkTarget
import edu.swun.aci.signer.Notifier
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.SemesterSchedule
import java.io.File
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #130：37 条目录、漏签响铃、占位符、稳定 ID、学费闸门、深链。
 *
 * 0.1.0 通知设计稿已随原型归档到 git 标签 `prototype-0.1.0`，不再从
 * `notify.html` 读文案；目录本身成为唯一现行口径。
 */
class NotificationWave3Test {

    @Test
    fun `目录是 1_7_2 的五通道三十七条`() {
        assertEquals("1.7.2", NotificationCatalog.DESIGN_VERSION)
        assertEquals(37, NotificationCatalog.ALL.size)
        assertEquals(5, NotifyChannel.entries.size)
        val ids = NotificationCatalog.ALL.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(3, NotificationCatalog.of(NotifyGroup.RESIDENT).size)
        assertEquals(5, NotificationCatalog.of(NotifyGroup.RESULT).size)
        assertEquals(8, NotificationCatalog.of(NotifyGroup.BLOCK).size)
        assertEquals(8, NotificationCatalog.of(NotifyGroup.ADVICE).size)
        assertEquals(4, NotificationCatalog.of(NotifyGroup.INFO).size)
        assertEquals(9, NotificationCatalog.of(NotifyGroup.FUN).size)
        assertEquals("block_rushi_blocked", ids[ids.indexOf("block_page_unknown") + 1])
    }

    @Test
    fun `文案不含术语表禁用词`() {
        val blob = NotificationCatalog.ALL.joinToString("\n") { it.title + "\n" + it.body } +
            "\n" + NotifyChannel.entries.joinToString("\n") { it.displayName + it.channelDescription } +
            "\n" + NotificationHelper.FOREGROUND_TITLE + "\n" +
            ForegroundStatusText.format("高数", "BS-355", "08:30:05")
        val bannedSession = "登" + "录态"
        val bannedWindow = "签到" + "窗" + "口"
        val bareRelogin = "重" + "登"
        assertFalse(blob.contains(bannedSession))
        assertFalse(blob.contains(bannedWindow))
        assertFalse(Regex("(?<!(?:自动|手动))" + bareRelogin).containsMatchIn(blob))
    }

    @Test
    fun `过程态通知全部合并到同一条静默常驻状态条`() {
        val processIds = listOf(
            "guard_next",
            "guard_signing",
            "guard_paused",
            "info_guard_started",
            "info_schedule_synced",
            "info_relogin_ok",
        )
        for (id in processIds) {
            val spec = NotificationCatalog.byId(id)!!
            assertTrue("$id 应属于过程态", NotificationCatalog.isProcessState(spec))
            assertFalse("过程态 $id 不应独立发通知", NotificationCatalog.postsIndependently(spec))
            assertEquals(
                "过程态 $id 必须落到常驻状态条的固定 ID",
                NotificationHelper.NOTIFICATION_ID_FG_SERVICE,
                NotificationCatalog.postingNotificationId(spec),
            )
            val channel = NotificationCatalog.postingChannel(spec)
            assertEquals("过程态 $id 必须走静默常驻渠道", NotifyChannel.RESIDENT, channel)
            assertFalse(channel.audible)
            assertFalse(channel.vibrates)
            assertFalse("过程态 $id 不能响铃", NotificationCatalog.rings(spec))
        }
        // 结果与异常仍然各自独立发，不受过程态合并影响。
        val independentIds = listOf(
            "result_missed",
            "result_confirmed",
            "block_room_unconfirmed",
            "block_rushi_blocked",
            "advice_permissions",
            "info_daily_digest",
        )
        for (id in independentIds) {
            val spec = NotificationCatalog.byId(id)!!
            assertTrue("$id 应独立发通知", NotificationCatalog.postsIndependently(spec))
            assertTrue(
                "$id 的投递 ID 不能占用常驻状态条 ID",
                NotificationCatalog.postingNotificationId(spec) != NotificationHelper.NOTIFICATION_ID_FG_SERVICE,
            )
        }
    }

    @Test
    fun `结果与异常通知按严重度决定响铃_签到成功受开关控制`() {
        // 异常与需人工介入：始终单独提醒并响铃。
        for (id in listOf("block_room_unconfirmed", "block_rushi_blocked", "block_session_stolen", "advice_permissions")) {
            val spec = NotificationCatalog.byId(id)!!
            assertTrue("$id 必须响铃提醒", NotificationCatalog.rings(spec))
            assertEquals(NotifyChannel.GUARD_ACTION, NotificationCatalog.postingChannel(spec))
        }
        // 漏签走静音结果渠道，不响铃但独立成条。
        val missed = NotificationCatalog.byId("result_missed")!!
        assertFalse(NotificationCatalog.rings(missed))
        assertEquals(NotifyChannel.SIGN_RESULT, NotificationCatalog.postingChannel(missed))
        assertTrue(NotificationCatalog.postsIndependently(missed))
        // 签到成功：静音结果渠道；是否发送由「签上后通知我」在生产者处控制（见 ActivitySignExecutor）。
        val success = NotificationCatalog.byId("result_confirmed")!!
        assertFalse(NotificationCatalog.rings(success))
        assertEquals(NotifyChannel.SIGN_RESULT, NotificationCatalog.postingChannel(success))
    }

    @Test
    fun `面向用户的通知文案不含工程黑话`() {
        val userFacing = NotificationCatalog.ALL.joinToString("\n") { it.title + "\n" + it.body } +
            "\n" + NotifyChannel.entries.joinToString("\n") { it.displayName + " " + it.channelDescription } +
            "\n" + NotificationHelper.FOREGROUND_TITLE
        val banned = listOf(
            "SCAN",
            "GENERAL",
            "NUMBER",
            "探活值守中",
            "开始轮询",
            "轮询",
            "预热",
            "考勤状态待同步",
            "业务会话",
            "可签时段",
            "瑞数校验",
            "瑞数",
            "探活",
            "CAS",
            "Cookie",
        )
        for (word in banned) {
            assertFalse("面向用户的文案仍含工程黑话「$word」：\n$userFacing", userFacing.contains(word))
        }
    }

    @Test
    fun `漏签目录不再响铃_只留失败合并通知响一次`() {
        val missed = NotificationCatalog.byId("result_missed")!!
        assertFalse(missed.forcePush)
        assertEquals(NotifyGroup.RESULT, missed.group)
        val channel = NotificationCatalog.postingChannel(missed)
        assertEquals(NotifyChannel.SIGN_RESULT, channel)
        assertFalse(channel.audible)
        assertFalse(channel.vibrates)
        assertFalse(NotificationCatalog.rings(missed))
        assertFalse(NotifyChannel.SIGN_RESULT.audible)
        assertFalse(NotifyChannel.SIGN_RESULT.vibrates)
        assertFalse(NotificationCatalog.rings(NotificationCatalog.byId("result_confirmed")!!))
    }

    @Test
    fun `稳定 ID 按条目标识写死不随插入平移`() {
        val expected = mapOf(
            "guard_next" to 1001,
            "guard_signing" to 1001,
            "guard_paused" to 1001,
            "result_checking" to 1201,
            "result_confirmed" to 1202,
            "result_retrying" to 1203,
            "result_offline" to 1204,
            "result_missed" to 1205,
            "block_window_closing" to 1301,
            "block_verify_failed" to 1302,
            "block_page_unknown" to 1303,
            "block_rushi_blocked" to 1304,
            "block_session_stolen" to 1305,
            "block_room_unconfirmed" to 1306,
            "block_region_rejected" to 1307,
            "block_credential_rejected" to 1308,
            "advice_room_changed" to 1311,
            "advice_room_todo" to 1312,
            "advice_method_not_allowed" to 1313,
            "advice_permissions" to 1314,
            "advice_battery" to 1315,
            "advice_watchdog_recovered" to 1316,
            "advice_schedule_weekly" to 1317,
            "advice_schedule_makeup" to 1318,
            "info_guard_started" to 1401,
            "info_schedule_synced" to 1402,
            "info_relogin_ok" to 1403,
            "info_daily_digest" to 1404,
            "fun_peak_today" to 1501,
            "fun_daily_bar" to 1502,
            "fun_early_class_tax" to 1503,
            "fun_term_progress" to 1504,
            "fun_top_course" to 1505,
            "fun_same_building" to 1506,
            "fun_multi_building" to 1507,
            "fun_weekend_free" to 1508,
            "fun_streak" to 1509,
        )
        assertEquals(expected.keys, NotificationCatalog.ALL.map { it.id }.toSet())
        for (spec in NotificationCatalog.ALL) {
            assertEquals(expected.getValue(spec.id), NotificationCatalog.notificationId(spec))
        }
        val independent = NotificationCatalog.ALL
            .filter { NotificationCatalog.postsIndependently(it) }
            .map { NotificationCatalog.notificationId(it) }
        assertEquals(independent.size, independent.toSet().size)
        assertFalse(NotificationCatalog.postsIndependently(NotificationCatalog.byId("guard_next")!!))
    }

    @Test
    fun `每条占位符都能被事实填满且缺一项就不发`() {
        val full = NotifyFacts(
            course = "高数",
            room = "BS-355",
            time = "10:25",
            method = "数字",
            allowed = "数字、扫码",
            attempts = 3,
            retry = 2,
            week = 12,
            day = "周三",
            battery = 12,
            minutes = 26,
            count = 3,
            names = "精确闹钟",
            done = 3,
            total = 3,
            note = "第 13 周",
            building = "博识楼",
            distance = 400,
            legs = "BS-241 → BS-355",
            legParts = "180 + 220",
            cost = "30",
            amount = "70",
            percent = 5,
            rest = "40",
            left = 19,
            leftSlices = 133,
            slices = 7,
            share = "42%",
            reason = "位置",
            tuitionReady = true,
        )
        for (spec in NotificationCatalog.ALL) {
            val missing = NotificationCatalog.placeholders(spec) - full.vars().keys
            assertTrue(spec.id + " 缺 " + missing, missing.isEmpty())
            assertTrue(
                spec.id + " 用了未登记占位符",
                NotificationCatalog.placeholders(spec).all { it in NotificationCatalog.ALLOWED_VARS },
            )
            val rendered = NotificationCatalog.render(spec, full.vars())
            assertNotNull(spec.id, rendered)
            assertFalse(rendered!!.title.contains("{"))
            assertFalse(rendered.body.contains("{"))
        }
        val room = NotificationCatalog.byId("block_room_unconfirmed")!!
        assertNull(NotificationCatalog.render(room, NotifyFacts().vars()))
        val filled = NotificationCatalog.render(room, NotifyFacts(room = "BS-355").vars())
        assertNotNull(filled)
        assertTrue(filled!!.body.contains("BS-355"))
    }

    @Test
    fun `渲染会打码学号`() {
        val spec = NotificationCatalog.byId("result_confirmed")!!
        val rendered = NotificationCatalog.render(
            spec,
            NotifyFacts(course = "高等数学 202476543210").vars(),
        )!!
        assertFalse(rendered.body.contains("202476543210"))
        assertTrue(rendered.body.contains(RedactedSummary.ID_PLACEHOLDER))
    }

    @Test
    fun `重置后上一节课的教室不会漏到下一条`() {
        NotifyFactsHolder.current = NotifyFacts(course = "上一门", room = "BS-1", time = "08:30")
        NotifyFactsHolder.reset()
        assertNull(
            NotificationCatalog.render(
                NotificationCatalog.byId("result_missed")!!,
                NotifyFactsHolder.current.vars(),
            ),
        )
        assertEquals(Notifier.PHASE_NEXT, NotifyFactsHolder.phase)
    }

    @Test
    fun `未开值守未同步或老师没发签都不报漏签`() {
        val open = MissedSignQuery(
            autoDutyOn = true,
            scheduleSynced = true,
            activityDiscovered = true,
            windowClosed = true,
            signedSuccess = false,
        )
        assertTrue(MissedSignPolicy.shouldAlert(open))
        assertFalse(MissedSignPolicy.shouldAlert(open.copy(autoDutyOn = false)))
        assertFalse(MissedSignPolicy.shouldAlert(open.copy(scheduleSynced = false)))
        assertFalse(MissedSignPolicy.shouldAlert(open.copy(activityDiscovered = false)))
        assertFalse(MissedSignPolicy.shouldAlert(open.copy(signedSuccess = true)))
        assertFalse(MissedSignPolicy.shouldAlert(open.copy(windowClosed = false)))
        assertTrue(
            MissedSignPolicy.shouldAlert(
                open.copy(windowClosed = false, activityClosed = true),
            ),
        )
    }

    @Test
    fun `没保存学费时趣味播报一条都不发`() {
        val schedule = mondaySchedule()
        assertFalse(TuitionGate.ready(configured = false, annualFee = 6000))
        assertFalse(TuitionGate.ready(configured = true, annualFee = 0))
        assertTrue(TuitionGate.ready(configured = true, annualFee = 1400))
        assertTrue(
            FunBroadcasts.posts(
                FunInput(schedule, week = 1, todayIndex = 1, annualFee = 6000, tuitionReady = false),
            ).isEmpty(),
        )
        assertTrue(
            FunBroadcasts.posts(
                FunInput(schedule, week = 1, todayIndex = 1, annualFee = 0, tuitionReady = true),
            ).isEmpty(),
        )
    }

    @Test
    fun `学费播报的金额来自洞察计算`() {
        val posts = FunBroadcasts.posts(
            FunInput(
                schedule = mondaySchedule(),
                week = 1,
                todayIndex = 1,
                annualFee = 1400,
                tuitionReady = true,
                streakCount = 12,
            ),
        ).toMap()
        assertEquals("70", posts.getValue("fun_term_progress").amount)
        assertEquals(5, posts.getValue("fun_term_progress").percent)
        assertEquals("30", posts.getValue("fun_peak_today").cost)
        assertEquals("42%", posts.getValue("fun_peak_today").share)
        assertEquals("40", posts.getValue("fun_peak_today").rest)
        assertEquals("600", posts.getValue("fun_top_course").cost)
        assertEquals("博识楼", posts.getValue("fun_same_building").building)
        assertEquals("120", posts.getValue("fun_streak").cost)
        assertFalse(posts.values.joinToString().contains("12800"))
        assertFalse(posts.containsKey("fun_weekend_free"))
    }

    @Test
    fun `明天换楼的距离用楼栋坐标而不是设计稿里的示例数`() {
        val posts = FunBroadcasts.posts(
            FunInput(
                schedule = mondayPlusTuesday(),
                week = 1,
                todayIndex = 1,
                annualFee = 1400,
                tuitionReady = true,
            ),
        ).toMap()
        val item = posts.getValue("fun_multi_building")
        val bw = BuildingRegistry.match("BW-102")!!
        val ming = BuildingRegistry.match("M-205")!!
        val bx = BuildingRegistry.match("BX-201")!!
        val meters = CampusMap.distanceMeters(bw.latitude, bw.longitude, ming.latitude, ming.longitude).roundToInt() +
            CampusMap.distanceMeters(ming.latitude, ming.longitude, bx.latitude, bx.longitude).roundToInt()
        val distance = item.distance
        assertNotNull(distance)
        assertEquals(meters, distance)
        assertEquals(3, item.count)
        assertTrue(distance!! > 0)
    }

    @Test
    fun `周六才发周末不花钱`() {
        val posts = FunBroadcasts.posts(
            FunInput(
                schedule = mondaySchedule(),
                week = 1,
                todayIndex = 6,
                annualFee = 1400,
                tuitionReady = true,
            ),
        ).toMap()
        assertEquals(3, posts.getValue("fun_weekend_free").count)
        assertEquals(7, posts.getValue("fun_weekend_free").slices)
    }

    @Test
    fun `拒绝自动签才换目录文案，仍会提交的坐标警告留原话`() {
        val roomVars = NotifyFacts(room = "BS-355").vars()
        val refused = AlertRouting.chooseCopy(
            AlertKind.UNCONFIGURED_ROOM,
            "教室位置还没确认，已拒绝签到",
            "教室 BS-355 的位置尚未经你确认，已拒绝盲签。",
            roomVars,
        )
        assertEquals("block_room_unconfirmed", refused.catalogId)
        assertTrue(refused.body.contains("不自动签"))
        val unverified = "教室 M-222 的坐标未经实测（verified=false），本次用 1.0,2.0 (accuracy=30) 提交。"
        val warning = AlertRouting.chooseCopy(
            AlertKind.COORD_WARNING,
            "使用了未实测的教室坐标",
            unverified,
            roomVars,
        )
        assertNull(warning.catalogId)
        assertEquals(unverified, warning.body)
        assertTrue(warning.body.contains("本次用"))
        val fallback = "教室 ASLM0222 未命中任何教室，本次使用兜底坐标 1.0,2.0 (accuracy=30) 提交。"
        val fallbackCopy = AlertRouting.chooseCopy(
            AlertKind.COORD_WARNING,
            "使用了兜底坐标",
            fallback,
            roomVars,
        )
        assertNull(fallbackCopy.catalogId)
        assertEquals(fallback, fallbackCopy.body)
        assertTrue(fallbackCopy.body.contains("本次使用兜底坐标"))
        assertTrue(fallbackCopy.body.contains("提交"))
        assertFalse(fallbackCopy.body.contains("不自动签"))
    }

    @Test
    fun `成功和会话凭据告警保留调用方原文并走对应渠道`() {
        val successBody = "高等数学 · 二维码 · 教室 BS-355 · 考勤状态待同步"
        val success = AlertRouting.chooseCopy(
            AlertKind.SIGN_SUCCESS,
            "签到成功",
            successBody,
            NotifyFacts(course = "高等数学").vars(),
        )
        assertNull(success.catalogId)
        assertEquals("签到成功", success.title)
        assertEquals(successBody, success.body)
        assertFalse(success.title.contains("回查通过"))
        assertFalse(success.body.contains("教务与服务端都确认了"))
        val successPost = AlertRouting.fallbackPost(AlertKind.SIGN_SUCCESS)
        assertEquals(NotificationHelper.CHANNEL_SIGN_RESULT, successPost.channelId)
        assertTrue(successPost.silent)

        val credBody = "CAS 拒绝了这次登录。本地加密凭据已保留，本次只提交了 1 次。"
        val cred = AlertRouting.chooseCopy(
            AlertKind.CRED_REJECTED,
            "自动重登未成功（本地凭据已保留）",
            credBody,
            emptyMap(),
        )
        assertNull(cred.catalogId)
        assertEquals("自动重登未成功（本地凭据已保留）", cred.title)
        assertEquals(credBody, cred.body)
        assertFalse(cred.body.contains("密码不对"))
        val credPost = AlertRouting.fallbackPost(AlertKind.CRED_REJECTED)
        assertEquals(NotificationHelper.CHANNEL_SIGN_RESULT_ALERT, credPost.channelId)
        assertFalse(credPost.silent)

        val sessionBody = "业务会话失效，且未开启自动重登。"
        val session = AlertRouting.chooseCopy(
            AlertKind.SESSION_EXPIRED,
            "自动重登已关闭",
            sessionBody,
            emptyMap(),
        )
        assertNull(session.catalogId)
        assertEquals("自动重登已关闭", session.title)
        assertEquals(sessionBody, session.body)
        assertFalse(session.body.contains("别处登录"))
        val sessionPost = AlertRouting.fallbackPost(AlertKind.SESSION_EXPIRED)
        assertEquals(NotificationHelper.CHANNEL_SIGN_RESULT_ALERT, sessionPost.channelId)
        assertFalse(sessionPost.silent)

        assertEquals(NotifyScreen.LOGIN, notifyScreenFor("settings", "account"))
        assertEquals(
            "没有独立的回查信号，提交成功不能说成回查通过",
            CatalogCoverage.DORMANT["result_confirmed"],
        )
        assertTrue(CatalogCoverage.DORMANT["block_session_stolen"]!!.isNotBlank())
        assertTrue(CatalogCoverage.DORMANT["block_credential_rejected"]!!.isNotBlank())
        assertFalse(CatalogCoverage.LIVE.contains("result_confirmed"))
        assertFalse(CatalogCoverage.LIVE.contains("block_session_stolen"))
        assertFalse(CatalogCoverage.LIVE.contains("block_credential_rejected"))
        assertFalse(CatalogCoverage.LIVE.contains("fun_peak_today"))
        assertTrue(CatalogCoverage.DORMANT["fun_peak_today"]!!.isNotBlank())
    }

    @Test
    fun `十三以下不把通知运行时权限当成没开`() {
        assertTrue(NotificationHelper.allowsPostNotifications(26, runtimeGranted = false, notificationsEnabled = true))
        assertTrue(NotificationHelper.allowsPostNotifications(32, runtimeGranted = false, notificationsEnabled = true))
        assertFalse(NotificationHelper.allowsPostNotifications(26, runtimeGranted = false, notificationsEnabled = false))
        assertFalse(NotificationHelper.allowsPostNotifications(33, runtimeGranted = false, notificationsEnabled = true))
        assertTrue(NotificationHelper.allowsPostNotifications(33, runtimeGranted = true, notificationsEnabled = true))
        assertFalse(NotificationHelper.allowsPostNotifications(33, runtimeGranted = true, notificationsEnabled = false))
        assertNull(
            PermissionGap.missing(
                notificationsGranted = NotificationHelper.allowsPostNotifications(
                    26,
                    runtimeGranted = false,
                    notificationsEnabled = true,
                ),
                exactAlarmGranted = true,
                batteryWhitelist = true,
            ),
        )
    }

    @Test
    fun `瑞数拦截把预热次数填进目录`() {
        val rendered = NotificationCatalog.render(
            NotificationCatalog.byId("block_rushi_blocked")!!,
            NotifyFacts(attempts = 2).vars(),
        )
        assertNotNull(rendered)
        assertTrue(rendered!!.body.contains("2"))
        assertFalse(rendered.body.contains("{"))
    }

    @Test
    fun `待配教室和三项权限有数据才发`() {
        val todos = RoomTodoPosts.posts(
            pendingRooms = listOf("BS-355", "BX-1"),
            today = listOf(course("接口", 1, 9, 11, "BS-355", "19:00")),
        )
        assertEquals(1, todos.size)
        assertEquals("advice_room_todo", todos.single().first)
        assertEquals("BS-355", todos.single().second.room)
        assertEquals("19:00", todos.single().second.time)
        assertEquals("接口", todos.single().second.course)
        val cappedTodos = RoomTodoPosts.posts(
            pendingRooms = listOf("BS-355", "BX-1"),
            today = listOf(
                course("接口", 1, 9, 11, "BS-355", "19:00"),
                course("高数", 1, 1, 2, "BX-1", "08:30"),
            ),
        )
        assertEquals(1, cappedTodos.size)
        assertEquals("BS-355", cappedTodos.single().second.room)
        val gap = PermissionGap.missing(
            notificationsGranted = false,
            exactAlarmGranted = true,
            batteryWhitelist = false,
        )
        assertEquals(2, gap!!.count)
        assertEquals("通知权限、电池优化白名单", gap.names)
        assertFalse(gap.names!!.contains("自启动"))
        assertNull(
            PermissionGap.missing(
                notificationsGranted = true,
                exactAlarmGranted = true,
                batteryWhitelist = true,
            ),
        )
    }

    @Test
    fun `凭据和权限不进教室页`() {
        assertEquals(
            DeepLinkTarget.Settings("credentials"),
            NotificationDispatcher.targetFor(NotifyLink.CREDENTIALS, null),
        )
        assertEquals(
            DeepLinkTarget.Settings("permissions"),
            NotificationDispatcher.targetFor(NotifyLink.PERMISSIONS, null),
        )
        assertEquals(NotifyScreen.LOGIN, notifyScreenFor("settings", "credentials"))
        assertEquals(NotifyScreen.PERMISSIONS, notifyScreenFor("settings", "permissions"))
        assertEquals(NotifyScreen.ROOMS, notifyScreenFor("room_picker", "BS-355"))
        assertEquals(NotifyScreen.SETTINGS, notifyScreenFor("settings", "advanced"))
        val room = NotificationDispatcher.targetFor(NotifyLink.ROOM, "BS-355")
        assertTrue(room is DeepLinkTarget.RoomPicker)
        assertNull(NotificationDispatcher.targetFor(NotifyLink.ROOM, "  "))
    }

    @Test
    fun `每条要么有生产者要么写明为什么先不发`() {
        val all = NotificationCatalog.ALL.map { it.id }.toSet()
        assertEquals(all, CatalogCoverage.LIVE + CatalogCoverage.DORMANT.keys)
        assertTrue(CatalogCoverage.LIVE.intersect(CatalogCoverage.DORMANT.keys).isEmpty())
        for ((id, reason) in CatalogCoverage.DORMANT) {
            assertTrue(id + " 的说明是空的", reason.isNotBlank())
        }
        val routed = AlertKind.entries.mapNotNull { AlertRouting.catalogIdFor(it) }.toSet()
        assertTrue(routed.all { it in CatalogCoverage.LIVE })
        assertTrue(routed.none { it in CatalogCoverage.DORMANT })
        val producersSrc = File(
            locateRepo(),
            "android/app/src/main/kotlin/edu/swun/aci/app/notify/NotifyProducers.kt",
        ).readText().replace(Regex("object CatalogCoverage \\{[\\s\\S]*?\\n}"), "")
        val runtimeSources = listOf(
            "android/app/src/main/kotlin/edu/swun/aci/app/notify/AlertRouting.kt",
            "android/app/src/main/kotlin/edu/swun/aci/app/notify/AndroidNotifier.kt",
            "android/app/src/main/kotlin/edu/swun/aci/app/probe/ProbeForegroundService.kt",
        ).joinToString("\n") { File(locateRepo(), it).readText() }
        val producerObjects = Regex("""object\s+(\w+)\s*\{([\s\S]*?)\n\}""")
            .findAll(producersSrc)
            .map { it.groupValues[1] to it.groupValues[2] }
            .toList()
        for (id in CatalogCoverage.LIVE) {
            val direct = runtimeSources.contains("\"" + id + "\"")
            val viaLiveProducer = producerObjects.any { (name, body) ->
                body.contains("\"" + id + "\"") && runtimeSources.contains("$name.")
            }
            assertTrue("$id 没有在任何运行时入口或可达生产者里被发送", direct || viaLiveProducer)
        }
        assertEquals("guard_paused", ResidentTrack.pick(Notifier.PHASE_PAUSED))
        assertEquals("guard_signing", ResidentTrack.pick(Notifier.PHASE_SIGNING))
        assertEquals("guard_next", ResidentTrack.pick(Notifier.PHASE_NEXT))
        val paused = ResidentTrack.line(Notifier.PHASE_PAUSED, NotifyFacts(), "", null, "")
        assertTrue(paused.contains("自动值守已暂停"))
    }

    @Test
    fun `没课不发值守已启动`() {
        assertNull(DigestPosts.guardStarted(emptyList()))
        val facts = DigestPosts.guardStarted(
            listOf(course("高数", 1, 1, 2, "BS-241", "08:30")),
        )
        assertEquals(1, facts!!.count)
        assertEquals("08:30", facts.time)
    }

    private fun mondaySchedule(): SemesterSchedule = SemesterSchedule(
        theorySchedule = listOf(
            course("高数", 1, 1, 2, "BS-241", "08:30"),
            course("实验", 1, 3, 4, "BS-224", "10:25"),
            course("接口", 1, 9, 11, "BS-355", "19:00"),
        ),
    )

    private fun mondayPlusTuesday(): SemesterSchedule = SemesterSchedule(
        theorySchedule = mondaySchedule().theorySchedule + listOf(
            course("线代", 2, 1, 2, "BW-102", "08:30"),
            course("高数", 2, 3, 4, "M-205", "10:25"),
            course("资源", 2, 9, 9, "BX-201", "19:00"),
        ),
    )

    private fun course(
        name: String,
        day: Int,
        start: Int,
        end: Int,
        room: String,
        time: String,
    ) = CourseScheduleItem(
        kcm = name,
        kbid = "KB",
        jxbid = "JXB",
        kssj = time,
        jssj = "09:15",
        jasmc = room,
        skxq = day,
        ksjc = start.toString(),
        jsjc = end.toString(),
        zcmc = "1-20",
    )

    private fun locateRepo(): File {
        val userDir = System.getProperty("user.dir") ?: error("没有工作目录")
        var current = File(userDir).absoluteFile
        while (true) {
            if (File(current, "android/settings.gradle.kts").isFile &&
                File(current, "android/app/build.gradle.kts").isFile
            ) {
                return current
            }
            current = current.parentFile ?: error("找不到仓库根目录")
        }
    }
}
