package edu.swun.aci.app

import edu.swun.aci.app.data.DutyBlockerKind
import edu.swun.aci.app.data.DutyRuntimeLedger
import edu.swun.aci.app.data.dutyBlocker
import edu.swun.aci.app.probe.DutyInput
import edu.swun.aci.app.probe.DutyLocalWarning
import edu.swun.aci.app.probe.DutyRemediationAction
import edu.swun.aci.app.probe.DutyStatus
import edu.swun.aci.app.probe.DutyStatusEngine
import edu.swun.aci.app.probe.DutyWarningKind
import edu.swun.aci.app.ui.PioneerTab
import edu.swun.aci.app.ui.actionForBlocker
import edu.swun.aci.app.ui.actionLabel
import edu.swun.aci.app.ui.blockerCardsOf
import edu.swun.aci.app.ui.buildDutyStatusCard
import edu.swun.aci.app.ui.NotifyScreen
import edu.swun.aci.app.ui.PermissionAction
import edu.swun.aci.app.ui.permissionCard
import edu.swun.aci.app.ui.deepLinkTargetFromIntent
import edu.swun.aci.app.ui.notifyScreenFor
import edu.swun.aci.app.ui.dutyStatusDetail
import edu.swun.aci.app.ui.dutyStatusHeadline
import edu.swun.aci.app.ui.ValidationOutcome
import edu.swun.aci.app.ui.WindowControlState
import edu.swun.aci.app.ui.applyConfigEdit
import edu.swun.aci.app.ui.applyPickedRoomPoint
import edu.swun.aci.app.ui.bindingGranularityNote
import edu.swun.aci.app.ui.debugRoomLabel
import edu.swun.aci.app.ui.roomConfirmRows
import edu.swun.aci.app.ui.roomConfirmStatusLabel
import edu.swun.aci.app.ui.roomConfirmSummary
import edu.swun.aci.app.ui.formatDailyEventLine
import edu.swun.aci.app.ui.formatSignRecordLine
import edu.swun.aci.app.ui.formatSpanSummary
import edu.swun.aci.app.ui.inspectWindowControl
import edu.swun.aci.app.ui.tabForDeepLink
import edu.swun.aci.signer.BuildingRegistry
import edu.swun.aci.signer.CampusMap
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.DailyEvent
import edu.swun.aci.signer.DailyScheduleSnapshot
import edu.swun.aci.signer.FallbackRule
import edu.swun.aci.signer.LocationBinding
import edu.swun.aci.signer.LocationBindingKind
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.RoomRegistry
import edu.swun.aci.signer.RoomRule
import edu.swun.aci.signer.RoomVerdictSource
import edu.swun.aci.signer.SemesterSchedule
import edu.swun.aci.signer.SignRecord
import edu.swun.aci.signer.SignerConfig
import edu.swun.aci.signer.SpanCourse
import edu.swun.aci.signer.WindowSpan
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** PioneerUiLogic 的分支与边界契约：把差 1 秒、负数、坏数字钉在 JVM 上。 */
class PioneerUiLogicTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val today = LocalDate.of(2026, 11, 28)
    private fun at(hour: Int, minute: Int): LocalDateTime = LocalDateTime.of(today, LocalTime.of(hour, minute))

    private fun span(wakeHour: Int, wakeMin: Int, stopHour: Int, stopMin: Int): WindowSpan =
        WindowSpan(
            wakeAt = at(wakeHour, wakeMin),
            stopAt = at(stopHour, stopMin),
            courses = listOf(
                SpanCourse("线性代数Ⅰ", "K1", "J1", "08:00", "09:35", "BS-241", "BS"),
            ),
        )

    private fun snapshot(vararg spans: WindowSpan, date: LocalDate = today): DailyScheduleSnapshot =
        DailyScheduleSnapshot(
            date = date,
            term = "2026-2027-1",
            week = 13,
            todayCourses = listOf(
                CourseScheduleItem(kcm = "线性代数Ⅰ", jasmc = "BS-241", kssj = "08:00", jssj = "09:35"),
            ),
            spans = spans.toList(),
        )

    @Test
    fun `四个Tab的标签固定`() {
        assertEquals("今日控制", PioneerTab.TODAY.label)
        assertEquals("教室配置", PioneerTab.ROOMS_CONFIG.label)
        assertEquals("记录日志", PioneerTab.RECORDS.label)
        assertEquals("登录探活", PioneerTab.AUTH_PROBE.label)
    }

    @Test
    fun `深链映射教室与今日且未知回落今日`() {
        assertEquals(PioneerTab.ROOMS_CONFIG, tabForDeepLink("room_picker"))
        assertEquals(PioneerTab.TODAY, tabForDeepLink("settings"))
        assertEquals(NotifyScreen.SETTINGS, notifyScreenFor("settings", null))
        assertEquals(NotifyScreen.LOGIN, notifyScreenFor("settings", "credentials"))
        assertEquals(NotifyScreen.PERMISSIONS, notifyScreenFor("settings", "permissions"))
        assertEquals(NotifyScreen.ROOMS, notifyScreenFor("room_picker", "BS-355"))
        assertEquals(PioneerTab.TODAY, tabForDeepLink("today"))
        assertEquals(PioneerTab.TODAY, tabForDeepLink(null))
        assertEquals(PioneerTab.TODAY, tabForDeepLink("unknown"))
    }

    @Test
    fun `空快照返回None`() {
        assertEquals(WindowControlState.None, inspectWindowControl(null, at(8, 0)))
    }

    @Test
    fun `正在窗内返回Active含边界`() {
        val snap = snapshot(span(7, 55, 9, 45))
        assertEquals(WindowControlState.Active(snap.spans[0]), inspectWindowControl(snap, at(7, 55)))
        assertEquals(WindowControlState.Active(snap.spans[0]), inspectWindowControl(snap, at(8, 30)))
        assertEquals(WindowControlState.None, inspectWindowControl(snap, at(9, 45)))
    }

    @Test
    fun `多个时段选正在进行的那个`() {
        val first = span(7, 0, 8, 0)
        val second = WindowSpan(
            wakeAt = at(9, 55), stopAt = at(11, 30),
            courses = listOf(SpanCourse("英语", "K2", "J2", "10:00", "11:25", "M-101", "M_H")),
        )
        val snap = snapshot(first, second)
        assertEquals(WindowControlState.Active(first), inspectWindowControl(snap, at(7, 30)))
        assertEquals(WindowControlState.Active(second), inspectWindowControl(snap, at(10, 0)))
    }

    @Test
    fun `未来时段返回最近一条Upcoming`() {
        val near = span(9, 55, 11, 30)
        val far = WindowSpan(
            wakeAt = at(13, 55), stopAt = at(15, 30),
            courses = listOf(SpanCourse("物理", "K3", "J3", "14:00", "15:25", "BX-201", "BW_BX")),
        )
        val snap = snapshot(far, near)
        val outcome = inspectWindowControl(snap, at(8, 0))
        assertTrue(outcome is WindowControlState.Upcoming)
        assertEquals(near, (outcome as WindowControlState.Upcoming).span)
    }

    @Test
    fun `时间不符的快照返回None`() {
        val old = snapshot(span(7, 55, 9, 45), date = today.minusDays(2))
        assertEquals(WindowControlState.None, inspectWindowControl(old, at(8, 0)))
        val future = snapshot(span(7, 55, 9, 45), date = today.plusDays(1))
        assertEquals(WindowControlState.None, inspectWindowControl(future, at(8, 0)))
    }

    @Test
    fun `昨日快照仍在进行算Active`() {
        val yesterday = today.minusDays(1)
        val span = WindowSpan(
            wakeAt = LocalDateTime.of(yesterday, LocalTime.of(23, 50)),
            stopAt = LocalDateTime.of(today, LocalTime.of(0, 30)),
            courses = listOf(SpanCourse("夜课", "K4", "J4", "23:55", "00:25", "BS-101", "BS")),
        )
        val snap = snapshot(span, date = yesterday)
        val now = LocalDateTime.of(today, LocalTime.of(0, 5))
        assertEquals(WindowControlState.Active(span), inspectWindowControl(snap, now))
    }

    @Test
    fun `过期昨日快照返回None`() {
        val yesterday = today.minusDays(1)
        val expired = WindowSpan(
            wakeAt = LocalDateTime.of(yesterday, LocalTime.of(7, 55)),
            stopAt = LocalDateTime.of(yesterday, LocalTime.of(9, 45)),
            courses = listOf(SpanCourse("线性代数Ⅰ", "K1", "J1", "08:00", "09:35", "BS-241", "BS")),
        )
        val snap = snapshot(expired, date = yesterday)
        assertEquals(WindowControlState.None, inspectWindowControl(snap, at(8, 0)))
    }

    @Test
    fun `地图选点经纬度与精度边界`() {
        // 手填坐标的入口已撤（8f7b696），这里的边界校验改由地图选点承接。
        val base = sampleConfig()
        assertTrue(applyPickedRoomPoint(base, "B-201", -90.0, -180.0, 1) is ValidationOutcome.Valid)
        assertTrue(applyPickedRoomPoint(base, "B-201", 90.0, 180.0, 1) is ValidationOutcome.Valid)
        assertTrue(applyPickedRoomPoint(base, "B-201", 90.1, 0.0, 1) is ValidationOutcome.Invalid)
        assertTrue(applyPickedRoomPoint(base, "B-201", -90.1, 0.0, 1) is ValidationOutcome.Invalid)
        assertTrue(applyPickedRoomPoint(base, "B-201", 0.0, 180.1, 1) is ValidationOutcome.Invalid)
        assertTrue(applyPickedRoomPoint(base, "B-201", 0.0, -180.1, 1) is ValidationOutcome.Invalid)
        assertTrue(applyPickedRoomPoint(base, "B-201", Double.NaN, 103.9, 1) is ValidationOutcome.Invalid)
        assertTrue(applyPickedRoomPoint(base, "B-201", 30.5, Double.POSITIVE_INFINITY, 1) is ValidationOutcome.Invalid)
        assertTrue(applyPickedRoomPoint(base, "B-201", 0.0, 0.0, 0) is ValidationOutcome.Invalid)
        assertTrue(applyPickedRoomPoint(base, "B-201", 0.0, 0.0, -1) is ValidationOutcome.Invalid)
    }

    private fun validConfigArgs(
        base: SignerConfig = SignerConfig(),
        duty: Boolean = true,
        morning: String = "07:30",
        silent: Boolean = true,
        autoRelogin: Boolean = false,
        types: Set<String> = setOf("GENERAL", "NUMBER", "SCAN"),
        allowFallback: Boolean = false,
        fbLat: String = "30.568142",
        fbLng: String = "103.969406",
        fbAcc: String = "30",
        before: String = "10",
        after: String = "5",
        wakeLead: String = "5",
        mergeGap: String = "10",
        pollMs: String = "8000",
        jitterMs: String = "3000",
    ): ValidationOutcome<SignerConfig> = applyConfigEdit(
        base, duty, morning, silent, autoRelogin, types, allowFallback,
        fbLat, fbLng, fbAcc, before, after, wakeLead, mergeGap, pollMs, jitterMs,
    )

    @Test
    fun `合法参数产出更新后的配置`() {
        val base = SignerConfig()
        val outcome = validConfigArgs(base, duty = false, morning = " 06:45 ", types = setOf("SCAN"))
        assertTrue(outcome is ValidationOutcome.Valid)
        val cfg = (outcome as ValidationOutcome.Valid).value
        assertFalse(cfg.dutyEnabled)
        assertEquals("06:45", cfg.morningSyncLocalTime)
        assertEquals(setOf("SCAN"), cfg.acceptTypes)
        assertEquals(8000L, cfg.pollIntervalMillis)
        assertEquals(FallbackRule(false, 30.568142, 103.969406, 30), cfg.fallback)
    }

    @Test
    fun `HHmm非法与时段负数都拒绝`() {
        assertTrue(validConfigArgs(morning = "7") is ValidationOutcome.Invalid)
        assertTrue(validConfigArgs(morning = "07:30:00") is ValidationOutcome.Invalid)
        assertTrue(validConfigArgs(morning = "25:00") is ValidationOutcome.Invalid)
        assertTrue(validConfigArgs(morning = "07:60") is ValidationOutcome.Invalid)
        assertTrue(validConfigArgs(morning = "abc") is ValidationOutcome.Invalid)
        assertTrue(validConfigArgs(before = "-1") is ValidationOutcome.Invalid)
        assertTrue(validConfigArgs(after = "-1") is ValidationOutcome.Invalid)
        assertTrue(validConfigArgs(wakeLead = "-1") is ValidationOutcome.Invalid)
        assertTrue(validConfigArgs(mergeGap = "-1") is ValidationOutcome.Invalid)
        assertTrue(validConfigArgs(before = "x") is ValidationOutcome.Invalid)
    }

    @Test
    fun `轮询间隔与抖动边界`() {
        assertTrue(validConfigArgs(pollMs = "999") is ValidationOutcome.Invalid)
        assertTrue(validConfigArgs(pollMs = "1000") is ValidationOutcome.Valid)
        assertTrue(validConfigArgs(jitterMs = "-1") is ValidationOutcome.Invalid)
        assertTrue(validConfigArgs(jitterMs = "0") is ValidationOutcome.Valid)
        assertTrue(validConfigArgs(pollMs = "nope") is ValidationOutcome.Invalid)
    }

    @Test
    fun `兜底数字始终解析坏数字不静默变零`() {
        assertTrue(validConfigArgs(fbLat = "oops") is ValidationOutcome.Invalid)
        assertTrue(validConfigArgs(fbLng = "oops") is ValidationOutcome.Invalid)
        assertTrue(validConfigArgs(fbAcc = "oops") is ValidationOutcome.Invalid)
    }

    @Test
    fun `兜底坐标范围在开关打开时校验且关闭时不强校验`() {
        val base = SignerConfig(fallback = FallbackRule(enabled = true))
        assertTrue(validConfigArgs(base, fbLat = "91", allowFallback = true) is ValidationOutcome.Invalid)
        assertTrue(validConfigArgs(base, fbLng = "181", allowFallback = true) is ValidationOutcome.Invalid)
        assertTrue(validConfigArgs(base, fbAcc = "0", allowFallback = true) is ValidationOutcome.Invalid)
        // 关闭总开关不需要坐标合法（规则不会生效），但原本启用的规则保持启用不动。
        // 只有「打开开关」才改变 fallback.enabled（见下一条测试）。
        assertTrue(validConfigArgs(base, fbLat = "91", allowFallback = false) is ValidationOutcome.Valid)
    }

    @Test
    fun `关闭的兜底规则在开关打开时拒绝坏坐标并真正启用`() {
        val base = SignerConfig(fallback = FallbackRule(enabled = false))
        assertFalse(base.fallback.enabled)

        assertTrue(validConfigArgs(base, fbLat = "91", allowFallback = true) is ValidationOutcome.Invalid)
        assertTrue(validConfigArgs(base, fbLng = "181", allowFallback = true) is ValidationOutcome.Invalid)
        assertTrue(validConfigArgs(base, fbAcc = "0", allowFallback = true) is ValidationOutcome.Invalid)

        val outcome = validConfigArgs(
            base, allowFallback = true, fbLat = " 30.5 ", fbLng = "103.9", fbAcc = "25",
        )
        assertTrue(outcome is ValidationOutcome.Valid)
        val rule = (outcome as ValidationOutcome.Valid).value.fallback
        assertTrue(rule.enabled)
        assertEquals(30.5, rule.latitude, 0.0)
        assertEquals(103.9, rule.longitude, 0.0)
        assertEquals(25, rule.accuracy)
    }

    @Test
    fun `时段摘要显示状态与教室`() {
        val span = span(7, 55, 9, 45)
        val registry = RoomRegistry.builtIn()
        assertTrue(formatSpanSummary(span, registry, at(8, 0)).contains("进行中"))
        assertTrue(formatSpanSummary(span, registry, at(7, 0)).contains("待开始"))
        assertTrue(formatSpanSummary(span, registry, at(10, 0)).contains("已结束"))
        assertTrue(formatSpanSummary(span, registry, at(8, 0)).contains("BS"))
    }

    @Test
    fun `记录与事件摘要经脱敏去除身份`() {
        val record = SignRecord(
            activityId = "act-1",
            signedAtEpochMillis = LocalDateTime.of(today, LocalTime.of(8, 30, 12)).atZone(zone).toInstant().toEpochMilli(),
            courseName = "线性代数Ⅰ", signType = "NUMBER", roomName = "BS",
        )
        val line = formatSignRecordLine(record)
        assertTrue(line.contains("NUMBER"))
        assertTrue(line.contains("BS"))

        val event = DailyEvent(
            atEpochMillis = Instant.parse("2026-11-28T01:02:03Z").toEpochMilli(),
            kind = "sign_success",
            detail = "姓名 张三 学号 202400000001 报名 xm=李四 xh=202400000002",
        )
        val eventLine = formatDailyEventLine(event)
        assertTrue(eventLine.contains("[sign_success]"))
        assertFalse(eventLine.contains("202400000001"))
        assertFalse(eventLine.contains("李四"))
        assertTrue(eventLine.contains(RedactedSummary.ID_PLACEHOLDER))
        assertTrue(eventLine.contains(RedactedSummary.NAME_PLACEHOLDER))
    }

    // ------------------------------------------------------------------
    // 值守状态卡片（#91 / P3）
    // ------------------------------------------------------------------

    private fun blocker(kind: DutyBlockerKind, reason: String? = null) = dutyBlocker(
        kind = kind,
        detail = "测试用详情",
        atEpochMillis = at(8, 0).atZone(zone).toInstant().toEpochMilli(),
        snapshotDate = today.toString(),
        sessionLossReason = reason,
    )

    private fun blocked(vararg kinds: DutyBlockerKind): DutyStatus.Blocked {
        var ledger = DutyRuntimeLedger.coldStart()
        kinds.forEach { ledger = ledger.withBlocker(blocker(it)) }
        return DutyStatusEngine.evaluate(
            DutyInput(
                config = SignerConfig(dutyEnabled = true),
                snapshot = null,
                runtime = ledger,
                exactAlarmGranted = true,
                notificationPermissionGranted = true,
                batteryOptimizationIgnored = true,
                isServiceLiveInProcess = false,
                now = at(8, 0),
                nowEpochMillis = at(8, 0).atZone(zone).toInstant().toEpochMilli(),
            ),
        ) as DutyStatus.Blocked
    }

    @Test
    fun `五态各有非空且互不相同的标题`() {
        val statuses = listOf(
            DutyStatus.Disabled,
            DutyStatus.Syncing,
            DutyStatus.WarmingUp("预热已就绪，10:15 开始轮询"),
            DutyStatus.WaitingWindow("等待可签时段 07:45 开始"),
            DutyStatus.Polling("线性代数Ⅰ", "BS", "08:00:05", "ok", 1),
            blocked(DutyBlockerKind.SYNC_FAILED),
        )
        val headlines = statuses.map { dutyStatusHeadline(it) }
        assertEquals(
            listOf("已关闭", "同步中", "窗口预热就绪", "等待窗口中", "轮询中", "异常受阻"),
            headlines,
        )
        assertEquals("标题不能重复", headlines.size, headlines.toSet().size)
        // 红证明：五态各自都要有非空细节，且阻塞态不能退化成「一切正常」。
        statuses.forEach { assertTrue(it.toString(), dutyStatusDetail(it).isNotBlank()) }
    }

    @Test
    fun `轮询中细节带已签次数与防二次点名`() {
        val signed = DutyStatus.Polling("线性代数Ⅰ", "BS", "08:00:05", "ok", 2)
        val text = dutyStatusDetail(signed)
        assertTrue(text, text.contains("线性代数Ⅰ"))
        assertTrue(text, text.contains("BS"))
        assertTrue(text, text.contains("08:00:05"))
        assertTrue(text, text.contains("本节已签 2 次"))
        // 红证明：没签过时那句话必须消失，否则用户以为已经签完了。
        val fresh = signed.copy(signedCountInWindow = 0)
        assertFalse(dutyStatusDetail(fresh).contains("已签"))
    }

    @Test
    fun `十个补救动作全部有按钮文案且互不相同`() {
        val labels = DutyRemediationAction.entries.map { actionLabel(it) }
        assertEquals(DutyRemediationAction.entries.size, labels.size)
        assertEquals("10 个动作的文案不能重复", labels.size, labels.toSet().size)
        labels.forEach { assertTrue(it.isNotBlank()) }
    }

    @Test
    fun `RETRY_SYNC_NOW 只挂在同步失败上`() {
        val withRetry = DutyBlockerKind.entries.filter {
            actionForBlocker(blocker(it)) == DutyRemediationAction.RETRY_SYNC_NOW
        }
        assertEquals(listOf(DutyBlockerKind.SYNC_FAILED), withRetry)
        // 红证明：非同步类阻塞必须真的拿到「别的」动作（不是全返回 null 的恒真断言）。
        assertEquals(
            DutyRemediationAction.OPEN_EXACT_ALARM_SETTINGS,
            actionForBlocker(blocker(DutyBlockerKind.EXACT_ALARM_DENIED)),
        )
    }

    @Test
    fun `阻塞卡片按优先级排序且主次都不丢`() {
        val status = blocked(DutyBlockerKind.SYNC_FAILED, DutyBlockerKind.EXACT_ALARM_DENIED,
            DutyBlockerKind.SESSION_EXPIRED)
        val cards = blockerCardsOf(status)
        assertEquals(
            listOf(DutyBlockerKind.SESSION_EXPIRED, DutyBlockerKind.EXACT_ALARM_DENIED,
                DutyBlockerKind.SYNC_FAILED),
            cards.map { it.kind },
        )
        cards.forEach {
            assertTrue(it.cause.isNotBlank())
            assertTrue(it.steps.isNotEmpty())
        }
    }

    @Test
    fun `卡片模型把阻塞项与局部告警分开`() {
        val pendingRoom = DutyLocalWarning(
            kind = DutyWarningKind.PENDING_ROOM,
            message = "「线性代数Ⅰ」的教室是待配教室",
            action = DutyRemediationAction.OPEN_ROOM_CONFIG,
            roomName = "NEW",
        )
        val model = buildDutyStatusCard(
            status = blocked(DutyBlockerKind.EXACT_ALARM_DENIED),
            warnings = listOf(pendingRoom),
        )
        assertTrue(model.blocked)
        assertEquals(DutyBlockerKind.EXACT_ALARM_DENIED, model.primaryBlocker?.kind)
        assertEquals(1, model.warnings.size)
        assertEquals("NEW", model.warnings.single().roomName)
        // 红证明：等待窗口/已关闭不是阻塞态，卡片上不许出现阻塞项。
        val waiting = buildDutyStatusCard(
            DutyStatus.WaitingWindow("等待可签时段 07:45 开始"),
            emptyList(),
        )
        assertFalse(waiting.blocked)
        assertTrue(waiting.blockerCards.isEmpty())
        assertFalse(buildDutyStatusCard(DutyStatus.Disabled, emptyList()).blocked)
    }

    @Test
    fun `深链解析把教室通知预选到教室配置页`() {
        val room = deepLinkTargetFromIntent("room_picker", "NEW")
        assertEquals(PioneerTab.ROOMS_CONFIG, room.tab)
        assertEquals("NEW", room.roomName)
        assertNull(room.section)

        val settings = deepLinkTargetFromIntent("settings", "account")
        assertEquals(PioneerTab.AUTH_PROBE, settings.tab)
        assertEquals(NotifyScreen.LOGIN, settings.screen)
        assertEquals("account", settings.section)
        assertNull(settings.roomName)
        val permissions = deepLinkTargetFromIntent("settings", "permissions")
        assertEquals(NotifyScreen.PERMISSIONS, permissions.screen)
        assertEquals(PioneerTab.TODAY, permissions.tab)

        assertEquals(PioneerTab.TODAY, deepLinkTargetFromIntent("today", null).tab)
        assertEquals(PioneerTab.TODAY, deepLinkTargetFromIntent(null, null).tab)
        assertEquals(PioneerTab.TODAY, deepLinkTargetFromIntent("unknown", "x").tab)
        // 红证明：room_picker 缺参数时不许编一个教室出来（那会把用户带到空编辑器）。
        assertNull(deepLinkTargetFromIntent("room_picker", "  ").roomName)
    }

    // ------------------------------------------------------------ 教室位置确认（#98 后续）

    @Test
    fun `首页调试文案六态逐字不变_改为读RoomVerdict`() {
        val builtIn = SignerConfig.builtIn().roomRegistry()
        assertEquals(
            "教室 BX-210（楼栋估算 博学楼）",
            debugRoomLabel(builtIn.verdict("BX-210", allowFallback = false)),
        )
        assertEquals(
            "教室 BX-210（楼栋估算 博学楼）",
            debugRoomLabel(builtIn.verdict("BX-210", allowFallback = true)),
        )

        val gym = (
            applyPickedRoomPoint(SignerConfig.builtIn(), "体育馆", 30.5685, 103.9685)
                as ValidationOutcome.Valid
            ).value
        assertEquals("教室 体育馆", debugRoomLabel(gym.roomRegistry().verdict("体育馆", allowFallback = false)))

        val legacy = SignerConfig.builtIn()
            .copy(rooms = listOf(RoomRule.Configured(jasmc = "ASLX1108", latitude = 30.1, longitude = 103.1)))
            .roomRegistry()
        assertEquals(
            "教室 ASLX1108 · 未匹配，拒签",
            debugRoomLabel(legacy.verdict("ASLX1108", allowFallback = false)),
        )

        val pending = SignerConfig.builtIn()
            .copy(rooms = listOf(RoomRule.Pending("TY-101")))
            .roomRegistry()
        assertEquals(
            "待配教室 TY-101（拒绝盲签）",
            debugRoomLabel(pending.verdict("TY-101", allowFallback = false)),
        )

        val fallback = SignerConfig.builtIn()
            .copy(
                allowFallback = true,
                fallback = FallbackRule(enabled = true, latitude = 30.1, longitude = 103.1, accuracy = 25),
            )
            .roomRegistry()
        assertEquals(
            "未匹配教室 · 走兜底坐标",
            debugRoomLabel(fallback.verdict("NEW-999", allowFallback = true)),
        )
        assertEquals(
            "未匹配教室（拒绝盲签）",
            debugRoomLabel(fallback.verdict("NEW-999", allowFallback = false)),
        )
    }

    @Test
    fun `确认清单列出全部教室且默认全部待确认`() {
        val config = sampleConfig()
        val rows = roomConfirmRows(config, null)
        assertEquals(config.rooms.size, rows.size)
        assertTrue("新装一间都没确认", rows.none { it.confirmed })
        val bx = rows.first { it.roomName == "BX-202" }
        // 未确认的已知楼栋按楼栋估算展示（#152）：旧片区坐标不再冒充这间教室的点。
        assertEquals("楼栋估算 · 博学楼", bx.sourceLabel)
        assertEquals("博学楼", bx.buildingName)
        assertTrue("已知楼栋开箱即用，列表也要说能签", bx.allowed)
    }

    @Test
    fun `旧配置的 rooms 与 confirmedRooms 仍可读_只读清单照常显示绑定`() {
        // #207：确认写入入口已删除，但旧数据必须继续可读。#161 之前的落盘形态是
        // rooms 里放单间坐标、confirmedRooms 记已核对；这里直接构造这种旧配置，
        // 断言清单仍能显示它们——已确认的走手动绑定语义放行，未确认的仍拒签。
        val legacy = SignerConfig.builtIn().copy(
            rooms = listOf(
                RoomRule.Configured(
                    jasmc = "体育馆",
                    latitude = 30.568925772078593,
                    longitude = 103.96617015586484,
                    accuracy = 30,
                    verified = true,
                ),
                RoomRule.Configured(
                    jasmc = "ASLX1109",
                    latitude = 30.5658,
                    longitude = 103.9701,
                    accuracy = 30,
                    verified = false,
                ),
            ),
            confirmedRooms = setOf("体育馆"),
        )

        val rows = roomConfirmRows(legacy, null)
        val gym = rows.first { it.roomName == "体育馆" }
        assertEquals("手动绑定 · 已实测", gym.sourceLabel)
        assertTrue("旧的已确认绑定必须仍然可签", gym.allowed)
        assertEquals(
            "30.568925772078593/103.96617015586484 ±30m",
            gym.coordText,
        )

        val code = rows.first { it.roomName == "ASLX1109" }
        assertEquals("教室表 · 未实测", code.sourceLabel)
        assertFalse("旧的未确认条目继续保持拒签", code.allowed)

        // 旧字段仍原样保留在配置里，读取不会迁移或清空它们。
        assertEquals(setOf("体育馆"), legacy.confirmedRooms)
        assertEquals(2, legacy.rooms.size)
    }

    @Test
    fun `只读清单并入 manualBindings_粒度坐标验证状态与可签都可见`() {
        // #161 起地图选点是唯一的绑定入口，落盘的是 manualBindings。只读清单必须能看见它，
        // 否则新用户点完图后「地点清单（调试）」仍是空表（#203 评审 A3）。
        val exactPicked = (
            applyPickedRoomPoint(SignerConfig.builtIn(), "体育馆", 30.5685, 103.9685)
                as ValidationOutcome.Valid
            ).value
        val picked = (
            applyPickedRoomPoint(exactPicked, "TY-101", 30.5691, 103.9615) as ValidationOutcome.Valid
            ).value

        val rows = roomConfirmRows(picked, null)
        assertEquals(2, rows.size)

        val exact = rows.first { it.roomName == "体育馆" }
        assertTrue("清单里必须有这条 manualBinding", exact.isBindingRule)
        assertEquals("手动绑定", exact.sourceLabel)
        assertEquals("仅原名 体育馆", exact.binding?.let { bindingGranularityNote(it) })
        assertEquals("30.5685/103.9685 ±30m", exact.coordText)
        assertTrue("手动绑定当前可签", exact.allowed)
        assertEquals("可签", roomConfirmStatusLabel(exact))

        val prefix = rows.first { it.roomName == "TY" }
        assertTrue(prefix.isBindingRule)
        assertEquals("手动绑定", prefix.sourceLabel)
        assertEquals("整栋前缀 TY", prefix.binding?.let { bindingGranularityNote(it) })
        assertEquals("30.5691/103.9615 ±30m", prefix.coordText)
        assertTrue(prefix.allowed)
    }

    @Test
    fun `只读清单表头按可签拒签计数_不再使用已标记未标记`() {
        val config = SignerConfig.builtIn()
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                CourseScheduleItem(kcm = "课A", jasmc = "BX-210"),
                CourseScheduleItem(kcm = "课B", jasmc = "TY-101"),
            ),
        )
        val rows = roomConfirmRows(config, schedule)
        assertEquals("共 2 间，可签 1 间，拒签 1 间。", roomConfirmSummary(rows))
        assertEquals("可签", roomConfirmStatusLabel(rows.first { it.roomName == "BX-210" }))
        assertEquals("拒签", roomConfirmStatusLabel(rows.first { it.roomName == "TY-101" }))
    }

    @Test
    fun `地图选点拒绝内置15栋且不修改原配置`() {
        // #161 新口径（ADR-0007）：内置 15 栋/场馆永远走系统预设教学楼坐标，选点保存接口
        // 必须明确拒绝任何内置地点（含字母前缀教室与中文场馆/别名），不写 manualBindings 也不写旧单间覆盖。
        val base = sampleConfig()
        for (builtIn in listOf("BX-210", "M-222", "ZY-301", "BX-310", "bx-310", "BS-241", "群言堂", "田径场（南区）", "敬文园")) {
            val outcome = applyPickedRoomPoint(base, builtIn, 30.5648, 103.9686)
            assertTrue("$builtIn 属于内置 15 栋，选点保存必须拒绝，实际 $outcome", outcome is ValidationOutcome.Invalid)
            val invalid = outcome as ValidationOutcome.Invalid
            assertTrue("拒绝文案必须说明原因：" + invalid.message, invalid.message.isNotBlank())
        }
        assertTrue(base.manualBindings.isEmpty())
        assertEquals(
            RoomVerdictSource.BUILDING_PREFIX,
            base.roomRegistry().verdict("M-222", allowFallback = false).source,
        )
        assertFalse(base.roomRegistry().isConfirmed("BX-202"))
    }

    // ------------------------------------------------------------ 已知楼栋默认直签（#152）

    @Test
    fun `已知楼栋在确认清单里直接标成可签_真正未知的才要选点`() {
        val config = SignerConfig.builtIn()
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                CourseScheduleItem(kcm = "课A", jasmc = "BX-210"),
                CourseScheduleItem(kcm = "课B", jasmc = "TY-101"),
            ),
        )
        val rows = roomConfirmRows(config, schedule)
        val bx = rows.first { it.roomName == "BX-210" }
        assertTrue("已知楼栋开箱即用", bx.allowed)
        assertEquals("楼栋估算 · 博学楼", bx.sourceLabel)
        assertFalse("用户确实没点过图，但要如实说能签", bx.confirmed)
        val ty = rows.first { it.roomName == "TY-101" }
        assertFalse("未知地点仍然不可签", ty.allowed)
        assertEquals("未知楼栋 · 需选点", ty.sourceLabel)
        assertEquals("待地图选点", ty.coordText)
    }

    @Test
    fun `手动绑定在确认清单里标成手动绑定而不是教室表`() {
        val gymPicked = (
            applyPickedRoomPoint(
                SignerConfig.builtIn(),
                "体育馆",
                30.5685,
                103.9685,
                buildingName = "风雨球场",
            ) as ValidationOutcome.Valid
            ).value
        val picked = (
            applyPickedRoomPoint(gymPicked, "TY-101", 30.5691, 103.9615) as ValidationOutcome.Valid
            ).value
        val gym = picked.roomRegistry().verdict("体育馆", allowFallback = false)
        val ty = picked.roomRegistry().verdict("TY-203", allowFallback = false)
        assertEquals(RoomVerdictSource.MANUAL_BINDING, gym.source)
        assertEquals(RoomVerdictSource.MANUAL_BINDING, ty.source)
        assertTrue(gym.canSign && ty.canSign)
        val rows = roomConfirmRows(
            picked,
            SemesterSchedule(
                theorySchedule = listOf(
                    CourseScheduleItem(kcm = "体育", jasmc = "体育馆"),
                    CourseScheduleItem(kcm = "新课", jasmc = "TY-101"),
                ),
            ),
        )
        assertEquals("手动绑定", rows.first { it.roomName == "体育馆" }.sourceLabel)
        assertEquals("手动绑定", rows.first { it.roomName == "TY-101" }.sourceLabel)
    }

    @Test
    fun `内置15栋不再被单间坐标覆盖_选点BX210与ZY301与M222与BX310一律拒绝`() {
        // #152 曾允许 BX-210 / M-222 / ZY-301 / BX-310 单间选点覆盖楼栋估算；
        // #161 收口为禁止对内置 15 栋写入手动绑定或旧单间覆盖，仍由预设楼栋坐标放行。
        val base = SignerConfig.builtIn()
        for (builtInRoom in listOf("BX-210", "M-222", "ZY-301", "BX-310")) {
            val picked = applyPickedRoomPoint(base, builtInRoom, 30.5661000, 103.9718000)
            assertTrue("$builtInRoom 属于内置 15 栋，必须返回 Invalid，实际 $picked", picked is ValidationOutcome.Invalid)
        }
        assertTrue(base.manualBindings.isEmpty())
        assertTrue(base.rooms.isEmpty())
        val verdict = base.roomRegistry().verdict("BX-210", allowFallback = false)
        assertEquals("内置博学楼仍直接走预设楼栋坐标，实际 " + verdict, RoomVerdictSource.BUILDING_PREFIX, verdict.source)
        val bx = BuildingRegistry.all.first { it.name == "博学楼" }
        assertEquals(bx.submitLatitude, verdict.coords!!.latitude, 1e-12)
        assertTrue(base.roomRegistry().verdict("BS-241", allowFallback = false).canSign)
    }

    // ------------------------------------------------------------ 地图选点落盘（#161 手动绑定）

    @Test
    fun `地图选点给体育馆写EXACT_NAME绑定并直接放行_支持再次选点覆盖`() {
        val base = sampleConfig()
        // 体育馆不在内置 15 栋里，无绑定前只能拒签。
        assertFalse(
            base.roomRegistry().verdict("体育馆", allowFallback = false).canSign,
        )
        val gymPoint = CampusMap.points.first { it.name == "体育馆" }
        val gymWgs = CampusMap.coordsOf(gymPoint)
        val picked = applyPickedRoomPoint(base, "体育馆", gymWgs.latitude, gymWgs.longitude)
        assertTrue(picked is ValidationOutcome.Valid)
        val next = (picked as ValidationOutcome.Valid).value
        // #161：写入 manualBindings，不再往 rooms/confirmedRooms 写入单间记录。
        assertEquals(base.rooms.size, next.rooms.size)
        assertEquals(base.confirmedRooms, next.confirmedRooms)
        assertEquals(1, next.manualBindings.size)
        val binding = next.manualBindings.single()
        assertEquals(LocationBindingKind.EXACT_NAME, binding.kind)
        assertEquals("体育馆", binding.key)
        assertEquals("体育馆", binding.buildingName)
        assertEquals(gymWgs.latitude, binding.latitude, 0.0)
        assertEquals(gymWgs.longitude, binding.longitude, 0.0)
        assertFalse("地图标注点不是实签点，不能标成已实测", binding.verified)
        val verdict = next.roomRegistry().verdict("体育馆", allowFallback = false)
        assertTrue(verdict.canSign)
        assertEquals(RoomVerdictSource.MANUAL_BINDING, verdict.source)
        assertEquals(gymWgs.latitude, verdict.coords!!.latitude, 0.0)
        // 仅原名规则不外推到相似名称。
        assertFalse(next.roomRegistry().verdict("体育馆副馆", allowFallback = false).canSign)

        // 改选为「风雨球场」位置：同 (EXACT_NAME, "体育馆") 原地覆盖，不产生重复条目。
        val fieldWgs = CampusMap.coordsOf(CampusMap.points.first { it.name == "风雨球场" })
        val repicked = applyPickedRoomPoint(next, " 体育馆 ", fieldWgs.latitude, fieldWgs.longitude, accuracy = 20)
        assertTrue(repicked is ValidationOutcome.Valid)
        val updated = (repicked as ValidationOutcome.Valid).value
        assertEquals(1, updated.manualBindings.size)
        val overwritten = updated.manualBindings.single()
        assertEquals(LocationBindingKind.EXACT_NAME, overwritten.kind)
        assertEquals("体育馆", overwritten.key)
        assertEquals("风雨球场", overwritten.buildingName)
        assertEquals(fieldWgs.latitude, overwritten.latitude, 0.0)
        assertEquals(fieldWgs.longitude, overwritten.longitude, 0.0)
        assertEquals(20, overwritten.accuracy)
        assertFalse(overwritten.verified)
    }

    @Test
    fun `地图选点对TY101写PREFIX绑定使TY203同步命中_再次选TY203覆盖原TY绑定且清verified`() {
        val seed = SignerConfig.builtIn().copy(
            manualBindings = listOf(
                LocationBinding(
                    kind = LocationBindingKind.PREFIX,
                    key = "TY",
                    buildingName = "体育馆",
                    latitude = 30.5691,
                    longitude = 103.9615,
                    accuracy = 30,
                    verified = true,
                ),
            ),
        )
        // 先验证从空配置对 TY-101 选点会产出 PREFIX:TY。
        val firstPick = applyPickedRoomPoint(SignerConfig.builtIn(), "TY-101", 30.5691, 103.9615)
        assertTrue(firstPick is ValidationOutcome.Valid)
        val firstCfg = (firstPick as ValidationOutcome.Valid).value
        assertEquals(1, firstCfg.manualBindings.size)
        assertEquals(LocationBindingKind.PREFIX, firstCfg.manualBindings.single().kind)
        assertEquals("TY", firstCfg.manualBindings.single().normalizedKey)
        assertTrue(firstCfg.roomRegistry().verdict("TY-203", allowFallback = false).canSign)
        assertTrue(firstCfg.roomRegistry().verdict("ty 305", allowFallback = false).canSign)
        // 无分隔符或不同前缀不误命中。
        assertFalse(firstCfg.roomRegistry().verdict("TY203", allowFallback = false).canSign)

        // 再选 ty 203（小写 + 空格）：按 (PREFIX, TY) 覆盖 seed 的已实测绑定，且 verified 回落 false。
        val secondPick = applyPickedRoomPoint(seed, "ty 203", 30.5684, 103.9708, accuracy = 25, buildingName = "博才楼")
        assertTrue(secondPick is ValidationOutcome.Valid)
        val secondCfg = (secondPick as ValidationOutcome.Valid).value
        assertEquals(1, secondCfg.manualBindings.size)
        val updated = secondCfg.manualBindings.single()
        assertEquals(LocationBindingKind.PREFIX, updated.kind)
        assertEquals("TY", updated.normalizedKey)
        assertEquals("博才楼", updated.buildingName)
        assertEquals(30.5684, updated.latitude, 0.0)
        assertEquals(103.9708, updated.longitude, 0.0)
        assertEquals(25, updated.accuracy)
        assertFalse("坐标已被改写，旧的实测标记必须回落为 false", updated.verified)
        val resolved = secondCfg.roomRegistry().verdict("TY-101", allowFallback = false)
        assertEquals(RoomVerdictSource.MANUAL_BINDING, resolved.source)
        assertEquals(30.5684, resolved.coords!!.latitude, 0.0)
    }

    @Test
    fun `地图选点拒绝越界坐标与空名_允许无分隔符教室代码写EXACT_NAME`() {
        val base = sampleConfig()
        assertTrue(applyPickedRoomPoint(base, "体育馆", 91.0, 103.96) is ValidationOutcome.Invalid)
        assertTrue(applyPickedRoomPoint(base, "体育馆", 30.56, 181.0) is ValidationOutcome.Invalid)
        assertTrue(applyPickedRoomPoint(base, "  ", 30.56, 103.96) is ValidationOutcome.Invalid)
        assertTrue(applyPickedRoomPoint(base, "　\u00a0", 30.56, 103.96) is ValidationOutcome.Invalid)
        assertTrue(applyPickedRoomPoint(base, "体育馆", 30.56, 103.96, accuracy = 0) is ValidationOutcome.Invalid)

        // #161 / ADR-0007：ASLX1310 / ASLX1109 等无分隔符教室代码不再拒绝，改为写入 EXACT_NAME 绑定。
        val codeOutcome = applyPickedRoomPoint(base, "aslx1109", 30.5684, 103.9708)
        assertTrue("无分隔符教室代码应可走 EXACT_NAME 手动绑定，实际 $codeOutcome", codeOutcome is ValidationOutcome.Valid)
        val next = (codeOutcome as ValidationOutcome.Valid).value
        val binding = next.manualBindings.single()
        assertEquals(LocationBindingKind.EXACT_NAME, binding.kind)
        assertEquals("ASLX1109", binding.normalizedKey)
        assertTrue(next.roomRegistry().verdict("ASLX1109", allowFallback = false).canSign)
        assertFalse(next.roomRegistry().verdict("ASLX1108", allowFallback = false).canSign)
    }

    @Test
    fun `地图选点不影响其它教室的确认状态且不篡改原配置`() {
        val base = sampleConfig()
        val next = (applyPickedRoomPoint(base, "风雨球场", 30.5685395, 103.9685658) as ValidationOutcome.Valid).value
        assertTrue(next.roomRegistry().verdict("风雨球场", allowFallback = false).canSign)
        assertFalse(next.roomRegistry().isConfirmed("BX-202"))
        assertFalse(next.roomRegistry().isConfirmed("M-222"))
        // 原配置不可变；且返回 Invalid 绝不修改 base。
        assertTrue(base.manualBindings.isEmpty())
        assertTrue(applyPickedRoomPoint(next, "BX-210", 30.5, 103.9) is ValidationOutcome.Invalid)
        assertEquals(1, next.manualBindings.size)
    }

    // -----------------------------------------------------------------------
    // 权限卡（#297）：自启动行只能引导，不能出现无法验证的「已开启 / 已关闭」。
    // Android 没有读取自启动是否已授予的接口，所以这一行的徽标必须与任何输入无关。
    // -----------------------------------------------------------------------

    /** 三个可判定权限的全部 8 种组合。 */
    private fun forEachPermissionInput(block: (Boolean, Boolean, Boolean) -> Unit) {
        for (notification in listOf(false, true)) {
            for (exact in listOf(false, true)) {
                for (battery in listOf(false, true)) block(notification, exact, battery)
            }
        }
    }

    @Test
    fun `权限卡四行的标题说明与动作顺序逐字不变`() {
        val card = permissionCard(
            notificationGranted = false,
            exactAlarmGranted = false,
            batteryOptimizationIgnored = false,
        )
        assertEquals(
            listOf("通知允许", "精确闹钟", "电池优化白名单", "应用自启动"),
            card.rows.map { it.title },
        )
        assertEquals(
            listOf(
                "漏签、签到结果要推通知。",
                "到点准时唤醒，不被系统推迟。",
                "后台整夜运行不被杀。",
                "开机、被杀后能自己回来（系统不给读，只能手动放行）。",
            ),
            card.rows.map { it.subtitle },
        )
        assertEquals(
            listOf(
                PermissionAction.NOTIFICATION,
                PermissionAction.EXACT_ALARM,
                PermissionAction.BATTERY_OPTIMIZATION,
                PermissionAction.AUTOSTART,
            ),
            card.rows.map { it.action },
        )
        assertEquals(
            listOf("去允许", "去允许", "去允许", "去设置"),
            card.rows.map { it.badgeText },
        )
    }

    @Test
    fun `前三项徽标跟随真实授权状态`() {
        val card = permissionCard(
            notificationGranted = true,
            exactAlarmGranted = false,
            batteryOptimizationIgnored = true,
        )
        assertEquals(listOf("已允许", "去允许", "已允许", "去设置"), card.rows.map { it.badgeText })
        assertEquals(listOf(true, false, true, false), card.rows.map { it.granted })
        assertEquals(2, card.grantedCount)
    }

    @Test
    fun `自启动行在任何输入下都不产出已允许已开启已关闭`() {
        val forbidden = listOf("已允许", "已开启", "已关闭")
        forEachPermissionInput { notification, exact, battery ->
            val row = permissionCard(notification, exact, battery)
                .rows.single { it.action == PermissionAction.AUTOSTART }
            assertEquals("去设置", row.badgeText)
            assertFalse(row.granted)
            forbidden.forEach { word ->
                assertFalse(
                    "自启动徽标不得出现「" + word + "」，实际是「" + row.badgeText + "」",
                    row.badgeText.contains(word),
                )
            }
        }
    }

    @Test
    fun `可判定计数只统计前三项且分母恒为三`() {
        forEachPermissionInput { notification, exact, battery ->
            val card = permissionCard(notification, exact, battery)
            assertEquals(3, card.grantableCount)
            assertEquals(listOf(notification, exact, battery).count { it }, card.grantedCount)
        }
    }

    /**
     * 有内容的测试配置。
     *
     * 生产侧内置教室表已于 2026-12-01 删除（`SignerConfig.builtIn()` 现在没有教室、也没有
     * 兜底点），但「表里有教室时怎么匹配、怎么确认、怎么拒签」仍然要测，所以夹具在这里
     * 自建一张表。坐标沿用删除前的原值，断言的数字不用改。
     */
    private fun sampleConfig(): SignerConfig {
        fun room(name: String, lat: Double, lng: Double, verified: Boolean, jasdm: String = "") =
            RoomRule.Configured(
                jasmc = name,
                jasdm = jasdm,
                latitude = lat,
                longitude = lng,
                accuracy = 30,
                verified = verified,
            )

        val bs = listOf("BS-217", "BS-224", "BS-226", "BS-241", "BS-329", "BS-355")
            .map { room(it, 30.567822, 103.97127, verified = true) }
        val bw = listOf("BW-102", "BW-201", "BW-210", "BW-411")
            .map { room(it, 30.568142, 103.969406, verified = true) }
        val bxPlain = listOf("BX-109", "BX-112", "BX-201", "BX-202", "BX-210", "BX-309")
            .map { room(it, 30.568142, 103.969406, verified = true) }
        val mh = listOf("M-205", "M-207", "M-222", "H-204", "H-302")
            .map { room(it, 30.56483, 103.96864, verified = false) }

        return SignerConfig.builtIn().copy(
            rooms = bs + bw + bxPlain +
                room("BS-225", 30.567822, 103.97127, verified = true, jasdm = "BSJK0021") +
                room("BX-310", 30.568142, 103.969406, verified = true, jasdm = "ASLX1310") +
                mh +
                room("群言堂", 30.564713, 103.969864, verified = false) +
                room("同辉堂", 30.564713, 103.969864, verified = false),
            fallback = FallbackRule(
                enabled = true,
                latitude = 30.568142,
                longitude = 103.969406,
                accuracy = 30,
            ),
        )
    }
}
