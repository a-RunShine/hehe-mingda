package edu.swun.aci.app.ui.app

import edu.swun.aci.app.data.DutyBlockerKind
import edu.swun.aci.app.probe.DutyRemediationAction
import edu.swun.aci.app.probe.DutyWarningKind
import edu.swun.aci.signer.LocationBindingKind
import edu.swun.aci.signer.LocationRuleSpec
import edu.swun.aci.signer.LoginFailureKind
import edu.swun.aci.signer.UnmatchedLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首页统一警告投影（#163）。
 *
 * 只断言投影出口：顺序、0/1/多条展示、单条未匹配的动作、删一条之后的补位。
 * 今天的地点告警如果被当成整学期结果，空课表那一组会红。
 */
class HomeWarningProjectorTest {

    private fun project(facts: HomeWarningFacts) = HomeWarningProjector.project(facts)

    private fun place(name: String) = UnmatchedLocation(
        originalName = name,
        suggestedRule = LocationRuleSpec(LocationBindingKind.EXACT_NAME, name),
    )

    private fun blocker(kind: DutyBlockerKind, action: DutyRemediationAction?) = HomeBlockerFact(
        kind = kind,
        detail = kind.wire,
        action = action,
    )

    private fun signal(kind: DutyWarningKind, message: String, action: DutyRemediationAction? = null) =
        HomeLocalSignal(kind = kind, message = message, action = action)

    private fun banner(kind: LoginFailureKind, title: String) = HomeFailureBanner(
        kind = kind,
        title = title,
        message = "说明",
        hint = "下一步",
    )

    @Test
    fun `没有任何警告时槽位隐藏`() {
        val hidden = project(HomeWarningFacts())
        assertEquals(HomeWarningSlotMode.HIDDEN, hidden.display.mode)
        assertEquals(0, hidden.display.total)
        assertNull(hidden.display.title)
        assertNull(hidden.display.actionLine)
        assertNull(hidden.display.sheetTitle)
        assertNull(hidden.display.severity)
        assertTrue(hidden.entries.isEmpty())
        assertEquals(hidden, project(HomeWarningFacts()))
    }

    @Test
    fun `只有一处未匹配时直接去位置页且不弹清单`() {
        val single = project(HomeWarningFacts(unmatchedLocations = listOf(place("体育馆"))))
        assertEquals(HomeWarningSlotMode.SINGLE, single.display.mode)
        assertEquals("体育馆", single.display.title)
        assertEquals("去处理 ›", single.display.actionLine)
        assertNull(single.display.sheetTitle)
        assertEquals(HomeWarningSeverity.ADVISORY, single.display.severity)
        assertEquals(1, single.display.total)
        val entry = single.entries.single()
        assertEquals(HomeWarningAction.OPEN_LOCATIONS, entry.action)
        assertEquals("体育馆", entry.roomName)
        assertEquals("未匹配地点", entry.detail)
        assertEquals(HomeWarningSeverity.ADVISORY, entry.severity)
    }

    @Test
    fun `红故障严格排在琥珀之前且同一输入只有一份结果`() {
        val facts = HomeWarningFacts(
            syncFailure = banner(LoginFailureKind.API_ERROR, "教务接口异常"),
            blockers = listOf(
                blocker(DutyBlockerKind.SYNC_FAILED, DutyRemediationAction.RETRY_SYNC_NOW),
                blocker(DutyBlockerKind.SERVICE_INTERRUPTED, DutyRemediationAction.START_WINDOW_DUTY_NOW),
                blocker(DutyBlockerKind.EXACT_ALARM_DENIED, DutyRemediationAction.OPEN_EXACT_ALARM_SETTINGS),
                blocker(DutyBlockerKind.CORRUPT_STATE, DutyRemediationAction.VIEW_CORRUPT_DETAIL),
                blocker(DutyBlockerKind.SESSION_EXPIRED, DutyRemediationAction.OPEN_CREDENTIAL_SETTINGS),
                blocker(DutyBlockerKind.SERVICE_START_REFUSED, DutyRemediationAction.OPEN_APP_DETAILS_AUTOSTART),
                blocker(DutyBlockerKind.RUSHI_BLOCKED, DutyRemediationAction.OPEN_JWC_HOME),
            ),
            localSignals = listOf(
                signal(DutyWarningKind.NOTIFICATION_PERMISSION_MISSING, "没有通知", DutyRemediationAction.OPEN_NOTIFICATION_SETTINGS),
                signal(DutyWarningKind.UNKNOWN_ROOM, "今天的体育馆", DutyRemediationAction.OPEN_ROOM_CONFIG),
                signal(DutyWarningKind.BATTERY_OPTIMIZATION_NOT_IGNORED, "还在省电名单", DutyRemediationAction.OPEN_BATTERY_OPTIMIZATION),
                signal(DutyWarningKind.SEMESTER_CACHE_EXPIRED, "已经过期", DutyRemediationAction.RETRY_SYNC_NOW),
                signal(DutyWarningKind.COURSE_MISSING_JXBID, "缺教学班"),
            ),
            unmatchedLocations = listOf(place("博才楼"), place("体育馆")),
        )
        val once = project(facts)
        val twice = project(facts)
        assertEquals(once, twice)
        assertEquals(
            project(facts.copy(blockers = facts.blockers.reversed())).entries.map { it.title },
            once.entries.map { it.title },
        )
        assertEquals(
            listOf(
                "本地状态损坏",
                "登录已失效",
                "精确闹钟被拒",
                "本地课表过期",
                "服务无法启动",
                "窗内服务中断",
                "需要人机校验",
                "同步失败",
                "2 处地点待选",
                "电池优化未忽略",
                "通知权限未开",
            ),
            once.entries.map { it.title },
        )
        val firstAdvisory = once.entries.indexOfFirst { it.severity == HomeWarningSeverity.ADVISORY }
        assertTrue(firstAdvisory > 0)
        assertTrue(once.entries.take(firstAdvisory).all { it.severity == HomeWarningSeverity.HARD })
        assertTrue(once.entries.drop(firstAdvisory).all { it.severity == HomeWarningSeverity.ADVISORY })
        assertEquals(once.entries.first().title, once.display.title)
        assertEquals(once.entries.first().severity, once.display.severity)
        assertEquals(HomeWarningSlotMode.MULTIPLE, once.display.mode)
        assertEquals(once.entries.size, once.display.total)
        assertEquals("去处理 › · 共 ${once.entries.size} 项", once.display.actionLine)
        assertEquals("待处理提醒 · 共 ${once.entries.size} 项", once.display.sheetTitle)
        val sync = once.entries.first { it.title == "同步失败" }
        assertEquals(HomeWarningAction.REMEDIATE, sync.action)
        assertEquals(DutyRemediationAction.RETRY_SYNC_NOW, sync.remediation)
        val locations = once.entries.filter { it.action == HomeWarningAction.OPEN_LOCATIONS }
        assertEquals(1, locations.size)
        assertEquals("2 处地点待选", locations.single().title)
        assertEquals("博才楼、体育馆", locations.single().detail)
        assertNull(locations.single().roomName)
        assertEquals(HomeWarningAction.REFRESH_SEMESTER, once.entries.first { it.title == "本地课表过期" }.action)
    }

    @Test
    fun `同一 id 的告警只保留第一次出现`() {
        val projection = project(
            HomeWarningFacts(
                blockers = listOf(
                    blocker(DutyBlockerKind.SYNC_FAILED, DutyRemediationAction.RETRY_SYNC_NOW),
                    blocker(DutyBlockerKind.SYNC_FAILED, DutyRemediationAction.RETRY_SYNC_NOW),
                ),
            ),
        )
        assertEquals(1, projection.entries.size)
        assertEquals(1, projection.display.total)
        assertEquals(HomeWarningSlotMode.SINGLE, projection.display.mode)
    }

    @Test
    fun `探测卡住是硬故障_并排在窗内服务中断之前`() {
        val projection = project(
            HomeWarningFacts(
                blockers = listOf(
                    blocker(DutyBlockerKind.SERVICE_INTERRUPTED, DutyRemediationAction.START_WINDOW_DUTY_NOW),
                    blocker(DutyBlockerKind.PROBE_STALLED, null),
                ),
            ),
        )
        assertEquals("探测已卡住", projection.display.title)
        assertEquals(HomeWarningSeverity.HARD, projection.display.severity)
        assertEquals(
            listOf("探测已卡住", "窗内服务中断"),
            projection.entries.map { it.title },
        )
        assertNull(projection.entries[0].remediation)
        assertEquals(
            DutyRemediationAction.START_WINDOW_DUTY_NOW,
            projection.entries[1].remediation,
        )
    }

    @Test
    fun `两处未匹配收成一条地点待选且只计一项`() {
        val grouped = project(
            HomeWarningFacts(unmatchedLocations = listOf(place("博才楼"), place("体育馆"))),
        )
        assertEquals(1, grouped.display.total)
        assertEquals(1, grouped.entries.size)
        assertEquals(HomeWarningSlotMode.SINGLE, grouped.display.mode)
        assertEquals("2 处地点待选", grouped.display.title)
        assertNull(grouped.display.sheetTitle)
        val entry = grouped.entries.single()
        assertEquals("2 处地点待选", entry.title)
        assertEquals("博才楼、体育馆", entry.detail)
        assertNull(entry.roomName)
        assertEquals(HomeWarningAction.OPEN_LOCATIONS, entry.action)
        assertEquals(HomeWarningSeverity.ADVISORY, entry.severity)

        val withBattery = project(
            HomeWarningFacts(
                unmatchedLocations = listOf(place("博才楼"), place("体育馆")),
                localSignals = listOf(
                    signal(
                        DutyWarningKind.BATTERY_OPTIMIZATION_NOT_IGNORED,
                        "还在省电名单",
                        DutyRemediationAction.OPEN_BATTERY_OPTIMIZATION,
                    ),
                ),
            ),
        )
        assertEquals(2, withBattery.display.total)
        assertEquals(listOf("2 处地点待选", "电池优化未忽略"), withBattery.entries.map { it.title })
        assertEquals(HomeWarningSlotMode.MULTIPLE, withBattery.display.mode)
        assertEquals("去处理 › · 共 2 项", withBattery.display.actionLine)
        assertNull(withBattery.entries[0].roomName)
    }

    @Test
    fun `今天的地点告警不能代替整学期未匹配`() {
        val todayOnly = project(
            HomeWarningFacts(
                localSignals = listOf(
                    signal(DutyWarningKind.UNKNOWN_ROOM, "今天的体育馆", DutyRemediationAction.OPEN_ROOM_CONFIG),
                    signal(DutyWarningKind.PENDING_ROOM, "待配", DutyRemediationAction.OPEN_ROOM_CONFIG),
                    signal(DutyWarningKind.COURSE_TIME_UNPARSABLE, "时间读不出"),
                ),
            ),
        )
        assertTrue(todayOnly.entries.isEmpty())
        assertEquals(HomeWarningSlotMode.HIDDEN, todayOnly.display.mode)

        val semester = project(
            HomeWarningFacts(
                unmatchedLocations = listOf(place("体育馆")),
                localSignals = listOf(
                    signal(DutyWarningKind.UNKNOWN_ROOM, "这条不该决定首页", DutyRemediationAction.OPEN_ROOM_CONFIG),
                ),
            ),
        )
        assertEquals(listOf("体育馆"), semester.entries.map { it.title })
        assertEquals(HomeWarningAction.OPEN_LOCATIONS, semester.entries.single().action)
    }

    @Test
    fun `没有对应阻塞项时同步失败和凭据失败各自占一条红槽`() {
        val sync = project(HomeWarningFacts(syncFailure = banner(LoginFailureKind.API_ERROR, "教务接口异常")))
        assertEquals("教务接口异常", sync.entries.single().title)
        assertEquals(HomeWarningSeverity.HARD, sync.entries.single().severity)
        assertEquals(HomeWarningAction.FIX_SYNC_FAILURE, sync.entries.single().action)
        assertEquals(HomeWarningSlotMode.SINGLE, sync.display.mode)

        val credential = project(
            HomeWarningFacts(syncFailure = banner(LoginFailureKind.CREDENTIAL_CORRUPT, "本机凭据失效")),
        )
        assertEquals("本机凭据失效", credential.entries.single().title)
        assertEquals(HomeWarningAction.FIX_SYNC_FAILURE, credential.entries.single().action)
        assertEquals(HomeWarningSeverity.HARD, credential.display.severity)
    }

    @Test
    fun `逐条移除后计数递减_下一条补位_清空后隐藏`() {
        val full = project(
            HomeWarningFacts(
                blockers = listOf(
                    blocker(DutyBlockerKind.EXACT_ALARM_DENIED, DutyRemediationAction.OPEN_EXACT_ALARM_SETTINGS),
                    blocker(DutyBlockerKind.SERVICE_INTERRUPTED, DutyRemediationAction.START_WINDOW_DUTY_NOW),
                ),
                localSignals = listOf(
                    signal(
                        DutyWarningKind.BATTERY_OPTIMIZATION_NOT_IGNORED,
                        "还在省电名单",
                        DutyRemediationAction.OPEN_BATTERY_OPTIMIZATION,
                    ),
                ),
                unmatchedLocations = listOf(place("体育馆")),
            ),
        )
        assertEquals(HomeWarningSlotMode.MULTIPLE, full.display.mode)
        assertEquals(4, full.display.total)
        assertEquals("精确闹钟被拒", full.display.title)
        assertEquals("去处理 › · 共 4 项", full.display.actionLine)
        assertEquals("待处理提醒 · 共 4 项", full.display.sheetTitle)
        assertEquals(full, HomeWarningProjector.without(full, "不存在的id"))

        val afterAlarm = HomeWarningProjector.without(full, full.entries[0].id)
        assertEquals(3, afterAlarm.display.total)
        assertEquals("窗内服务中断", afterAlarm.display.title)
        assertEquals(HomeWarningSlotMode.MULTIPLE, afterAlarm.display.mode)
        assertEquals("去处理 › · 共 3 项", afterAlarm.display.actionLine)

        val afterService = HomeWarningProjector.without(afterAlarm, afterAlarm.entries[0].id)
        assertEquals(2, afterService.display.total)
        assertEquals("体育馆", afterService.display.title)
        assertEquals(HomeWarningSeverity.ADVISORY, afterService.display.severity)
        assertEquals(HomeWarningSlotMode.MULTIPLE, afterService.display.mode)

        val onlyBattery = HomeWarningProjector.without(afterService, afterService.entries[0].id)
        assertEquals(HomeWarningSlotMode.SINGLE, onlyBattery.display.mode)
        assertEquals(1, onlyBattery.display.total)
        assertEquals("电池优化未忽略", onlyBattery.display.title)
        assertEquals("去处理 ›", onlyBattery.display.actionLine)
        assertNull(onlyBattery.display.sheetTitle)

        val clear = HomeWarningProjector.without(onlyBattery, onlyBattery.entries[0].id)
        assertEquals(HomeWarningSlotMode.HIDDEN, clear.display.mode)
        assertEquals(0, clear.display.total)
        assertNull(clear.display.title)
        assertNull(clear.display.actionLine)
        assertTrue(clear.entries.isEmpty())
    }
}
