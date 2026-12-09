package edu.swun.aci.app

import edu.swun.aci.app.notify.NotificationDeepLinks
import edu.swun.aci.app.probe.ScheduleAlarmPlanner
import edu.swun.aci.app.probe.ServiceRuntimeLogic
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.DailyScheduleSnapshot
import edu.swun.aci.signer.HealthState
import edu.swun.aci.signer.SpanCourse
import edu.swun.aci.signer.WindowSpan
import edu.swun.aci.signer.WindowStartPlan
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ServiceRuntimeLogic] 的 JVM 契约测试。
 *
 * 为什么这些能离开真机跑：窗口启动参数、轮询抖动、唤醒锁时长、入队去重、深链解析
 * 全都是**纯函数**（不读系统时间、不碰 Context）。把它们留在 Service / Receiver 里
 * 就只能靠真机点一遍，而「周次 0 直接抛 IllegalArgumentException」这类形态
 * 在真机上的表现只是「这节课什么都没发生」。
 *
 * 每条断言都对应一个真实故障形态，注释里写明它拦的是什么。
 */
class ServiceRuntimeLogicTest {

    private val now: LocalDateTime = LocalDateTime.of(2026, 11, 26, 8, 0)

    private fun course(name: String = "线性代数Ⅰ", kssj: String = "08:00", jssj: String = "09:35") =
        CourseScheduleItem(
            kcm = name,
            kbid = "KB1",
            jxbid = "JX1",
            kssj = kssj,
            jssj = jssj,
            jasmc = "BS-241",
            skxq = 4,
        )

    private fun snapshot(
        week: Int = 13,
        spans: List<WindowSpan> = listOf(
            WindowSpan(
                wakeAt = now.minusMinutes(15),
                stopAt = now.plusMinutes(100),
                courses = emptyList(),
            ),
        ),
        courses: List<CourseScheduleItem> = listOf(course()),
    ): DailyScheduleSnapshot = DailyScheduleSnapshot(
        date = LocalDate.of(2026, 11, 26),
        term = "2026-2027-1",
        week = week,
        todayCourses = courses,
        spans = spans,
    )

    // ---------------------------------------------------------------- 窗口参数

    @Test
    fun `没有快照时显式不可用_而不是拿周次 0 去撞 require`() {
        val plan = ServiceRuntimeLogic.resolveWindowStartParams(0, null, null, now)
        assertTrue(plan is WindowStartPlan.Unavailable)
        // 红证明的另一半：这个原因必须写得出「为什么」，否则屏内日志里只有一句“跳过”。
        assertTrue((plan as WindowStartPlan.Unavailable).reason.isNotBlank())
    }

    @Test
    fun `闹钟 extra 的周次优先于快照周次`() {
        val plan = ServiceRuntimeLogic.resolveWindowStartParams(15, null, snapshot(week = 13), now)
        assertTrue(plan is WindowStartPlan.Ready)
        assertEquals(15, (plan as WindowStartPlan.Ready).week)
        assertEquals(listOf(course()), plan.courses)
    }

    @Test
    fun `extra 周次缺失时回退到快照周次`() {
        val plan = ServiceRuntimeLogic.resolveWindowStartParams(0, null, snapshot(week = 13), now)
        assertEquals(13, (plan as WindowStartPlan.Ready).week)
    }

    @Test
    fun `两处周次都非法时不可用`() {
        val plan = ServiceRuntimeLogic.resolveWindowStartParams(0, null, snapshot(week = 0), now)
        assertTrue("周次 0 必须被挡住，绝不能传给 beginWindow", plan is WindowStartPlan.Unavailable)
    }

    @Test
    fun `收口时刻优先取闹钟 extra 的 ISO 文本`() {
        val stop = now.plusMinutes(30)
        val plan = ServiceRuntimeLogic.resolveWindowStartParams(13, stop.toString(), snapshot(), now)
        assertEquals(stop, (plan as WindowStartPlan.Ready).stopAt)
    }

    @Test
    fun `闹钟没带收口时刻时优先用当前活跃时段_而不是最晚的一段`() {
        // #150 Spec C3：整学期兜底那天没有 extraStopAtIso，若取 maxOf(stopAt)，
        // 服务会按**当天最后一段**取参数，与首页正在展示的当前段不是同一段。
        val activeStop = now.plusMinutes(30)
        val later = now.plusHours(3)
        val s = snapshot(
            spans = listOf(
                WindowSpan(wakeAt = now.minusMinutes(5), stopAt = activeStop, courses = emptyList()),
                WindowSpan(wakeAt = now.plusHours(1), stopAt = later, courses = emptyList()),
            ),
        )
        val plan = ServiceRuntimeLogic.resolveWindowStartParams(13, null, s, now)
        assertEquals(activeStop, (plan as WindowStartPlan.Ready).stopAt)
        // 红证明：同一份快照，把 now 挪到两个时段之外，才轮到「最晚的未结束时段」。
        val outside = now.minusHours(2)
        val fallbackPlan = ServiceRuntimeLogic.resolveWindowStartParams(13, null, s, outside)
        assertEquals(later, (fallbackPlan as WindowStartPlan.Ready).stopAt)
    }

    @Test
    fun `没有任何活跃时段时仍取最晚的未结束时段`() {
        val later = now.plusHours(3)
        val s = snapshot(
            spans = listOf(
                // 第一段已经收口（stopAt 早于 now），第二段还没开始：now 落在两段之间的空档。
                WindowSpan(wakeAt = now.minusHours(2), stopAt = now.minusMinutes(10), courses = emptyList()),
                WindowSpan(wakeAt = now.plusHours(1), stopAt = later, courses = emptyList()),
            ),
        )
        // ISO 解析失败 + now 落在所有时段之外 -> 只能退到「最晚的未结束时段」。
        val plan = ServiceRuntimeLogic.resolveWindowStartParams(13, "不是时间", s, now)
        assertEquals(later, (plan as WindowStartPlan.Ready).stopAt)
    }

    @Test
    fun `没有任何未结束时段时兜底为五分钟后收口`() {
        val plan = ServiceRuntimeLogic.resolveWindowStartParams(
            13,
            null,
            snapshot(spans = emptyList()),
            now,
        )
        assertEquals(now.plusMinutes(5), (plan as WindowStartPlan.Ready).stopAt)
    }

    @Test
    fun `收口时刻不晚于现在时显式不可用`() {
        val plan = ServiceRuntimeLogic.resolveWindowStartParams(
            13,
            now.minusSeconds(1).toString(),
            snapshot(),
            now,
        )
        assertTrue(plan is WindowStartPlan.Unavailable)
        assertEquals("可签时段已结束", (plan as WindowStartPlan.Unavailable).reason)
    }

    // ---------------------------------------------------------------- 轮询抖动

    @Test
    fun `抖动在下界时取基础间隔减抖动`() {
        assertEquals(
            5_000L,
            ServiceRuntimeLogic.computeJitteredPollDelayMillis(8_000L, 3_000L, 0.0),
        )
    }

    @Test
    fun `基础间隔小于抖动时被抬到一秒下限`() {
        // 1_000 - 3_000 会是负数；不夹下限就会 delay 一个非法值（协程直接抛）。
        assertEquals(
            ServiceRuntimeLogic.MIN_POLL_DELAY_MILLIS,
            ServiceRuntimeLogic.computeJitteredPollDelayMillis(1_000L, 3_000L, 0.0),
        )
    }

    @Test
    fun `抖动在中点时正好是基础间隔`() {
        assertEquals(
            8_000L,
            ServiceRuntimeLogic.computeJitteredPollDelayMillis(8_000L, 3_000L, 0.5),
        )
    }

    @Test
    fun `抖动在上界时取上限`() {
        assertEquals(
            10_994L,
            ServiceRuntimeLogic.computeJitteredPollDelayMillis(8_000L, 3_000L, 0.999),
        )
    }

    @Test
    fun `剩余不足一秒时返回剩余值_不跨过收口时刻`() {
        // 这一条拦的是「该收口了却还睡着」：不夹上界时最后一次 delay 会越过 stopAt。
        assertEquals(400L, ServiceRuntimeLogic.computeJitteredPollDelayMillis(8_000L, 3_000L, 0.5, 400L))
        assertEquals(0L, ServiceRuntimeLogic.computeJitteredPollDelayMillis(8_000L, 3_000L, 0.5, 0L))
        assertEquals(0L, ServiceRuntimeLogic.computeJitteredPollDelayMillis(8_000L, 3_000L, 0.5, -1L))
    }

    @Test
    fun `剩余窗口小于基础间隔时以剩余窗口为上界`() {
        val delayMs = ServiceRuntimeLogic.computeJitteredPollDelayMillis(8_000L, 3_000L, 0.5, 4_000L)
        assertEquals(4_000L, delayMs)
    }

    @Test
    fun `抖动输入被夹到合法区间_负抖动与 NaN 都不产生非法值`() {
        assertEquals(
            5_000L,
            ServiceRuntimeLogic.computeJitteredPollDelayMillis(5_000L, -100L, Double.NaN),
        )
        // 越界的 randomUnit 被夹到 1.0（等于上界），而不是产生一个更大的延迟。
        assertEquals(
            6_000L,
            ServiceRuntimeLogic.computeJitteredPollDelayMillis(5_000L, 1_000L, 2.0),
        )
    }

    // ---------------------------------------------------------------- 唤醒锁

    @Test
    fun `唤醒锁取窗口时长加一分钟余量`() {
        val stopAt = now.plusMinutes(30)
        assertEquals(31 * 60_000L, ServiceRuntimeLogic.wakeLockTimeoutMillis(now, stopAt))
    }

    @Test
    fun `短窗口的唤醒锁被抬到十分钟下限`() {
        assertEquals(
            10 * 60_000L,
            ServiceRuntimeLogic.wakeLockTimeoutMillis(now, now.plusMinutes(1)),
        )
    }

    @Test
    fun `连上两节的长窗口被夹到三小时上限`() {
        assertEquals(
            180 * 60_000L,
            ServiceRuntimeLogic.wakeLockTimeoutMillis(now, now.plusHours(5)),
        )
    }

    // ---------------------------------------------------------------- 排程失败正文

    @Test
    fun `早间同步排上了_窗口被拒时正文仍带可操作指引`() {
        // 这一条是回归：旧写法 `a + if (ok) "x" else "y" + "尾句"` 里
        // `+` 的优先级高于 if-else，"尾句" 只挂到 else 分支上 —— 于是这条最常见的
        // 失败路径（早间同步 OK、窗口闹钟被拒）恰好丢掉了唯一可操作的那句指引。
        val text = ServiceRuntimeLogic.formatScheduleFailureDetail(
            where = "早间同步",
            windowAlarmCount = 4,
            failedWindowAlarms = 2,
            morningSyncScheduled = true,
        )
        assertTrue("早间同步排上时必须仍然给出操作指引：$text", text.contains("这些时段不会被唤醒"))
        assertTrue(text.contains("「闹钟和提醒」"))
        assertTrue("必须说明早间同步已排定，否则用户会以为连早间同步也没了", text.contains("早间同步已排定"))
        assertTrue(text.contains("4 条"))
        assertTrue(text.contains("2 条被系统拒绝"))
    }

    @Test
    fun `早间同步也没排上时正文同样带可操作指引`() {
        val text = ServiceRuntimeLogic.formatScheduleFailureDetail(
            where = "开机重注册",
            windowAlarmCount = 3,
            failedWindowAlarms = 3,
            morningSyncScheduled = false,
        )
        assertTrue(text.contains("这些时段不会被唤醒"))
        assertTrue(text.contains("「闹钟和提醒」"))
        assertTrue(text.contains("早间同步也没排上"))
    }

    @Test
    fun `两种分支的尾句完全一致_只有中间那句不同`() {
        // 把「尾句必须两个分支都有」写成结构断言：删掉任一分支里的尾句都会红。
        val ok = ServiceRuntimeLogic.formatScheduleFailureDetail("x", 1, 1, true)
        val notOk = ServiceRuntimeLogic.formatScheduleFailureDetail("x", 1, 1, false)
        val tail = "这些时段不会被唤醒，请允许「闹钟和提醒」后回应用手动同步一次。"
        assertTrue(ok.endsWith(tail))
        assertTrue(notOk.endsWith(tail))
        assertTrue(ok != notOk)
    }

    // ---------------------------------------------------------------- 跨零点快照

    @Test
    fun `今日快照存在时永远优先用它`() {
        val today = snapshot()
        val yesterday = snapshot(
            spans = listOf(
                WindowSpan(wakeAt = now.minusHours(9), stopAt = now.plusHours(5), courses = emptyList()),
            ),
        )
        assertEquals(today, ServiceRuntimeLogic.selectActiveSnapshot(today, yesterday, now))
    }

    @Test
    fun `跨零点续跑_昨日快照仍在窗口内时被采用`() {
        // 现场：23:50~次日 00:30 的课，00:05 重启时「今天」已换日，今日快照为 null。
        val afterMidnight = LocalDateTime.of(2026, 11, 27, 0, 5)
        val yesterday = snapshot(
            spans = listOf(
                WindowSpan(
                    wakeAt = LocalDateTime.of(2026, 11, 26, 23, 45),
                    stopAt = LocalDateTime.of(2026, 11, 27, 0, 35),
                    courses = emptyList(),
                ),
            ),
        )
        val picked = ServiceRuntimeLogic.selectActiveSnapshot(null, yesterday, afterMidnight)
        assertEquals("跨零点后半段必须继续用昨日快照值守", yesterday, picked)
    }

    @Test
    fun `过期的昨日快照必须被丢弃`() {
        // 反例：昨天的窗口早就收口了，拿它排闹钟只会排到过去。
        val afterMidnight = LocalDateTime.of(2026, 11, 27, 0, 5)
        val stale = snapshot(
            spans = listOf(
                WindowSpan(
                    wakeAt = LocalDateTime.of(2026, 11, 26, 8, 0),
                    stopAt = LocalDateTime.of(2026, 11, 26, 9, 35),
                    courses = emptyList(),
                ),
            ),
        )
        assertNull(ServiceRuntimeLogic.selectActiveSnapshot(null, stale, afterMidnight))
    }

    @Test
    fun `两份快照都没有时返回 null`() {
        assertNull(ServiceRuntimeLogic.selectActiveSnapshot(null, null, now))
    }

    @Test
    fun `昨日快照只要有一个时段未收口就可用`() {
        // 多个 span 时判据是 any：早间那节早收口了，晚上那节还开着就不能丢。
        val evening = LocalDateTime.of(2026, 11, 26, 22, 0)
        val yesterday = snapshot(
            spans = listOf(
                WindowSpan(LocalDateTime.of(2026, 11, 26, 8, 0), LocalDateTime.of(2026, 11, 26, 9, 35), emptyList()),
                WindowSpan(LocalDateTime.of(2026, 11, 26, 21, 40), LocalDateTime.of(2026, 11, 27, 0, 35), emptyList()),
            ),
        )
        assertEquals(yesterday, ServiceRuntimeLogic.selectActiveSnapshot(null, yesterday, evening))
    }

    // ---------------------------------------------------------------- 入队去重

    @Test
    fun `早间同步与课表窗口永不丢弃`() {
        // 这两条由精确闹钟驱动；丢掉后一条的表现是「这节课整段没人值守」。
        assertTrue(
            ServiceRuntimeLogic.shouldEnqueueOrDeduplicate(
                runningMode = ScheduleAlarmPlanner.MODE_MORNING_SYNC,
                queuedModes = listOf(ScheduleAlarmPlanner.MODE_MORNING_SYNC),
                incomingMode = ScheduleAlarmPlanner.MODE_COURSE_WINDOW,
            ),
        )
        assertTrue(
            ServiceRuntimeLogic.shouldEnqueueOrDeduplicate(
                runningMode = "probe",
                queuedModes = emptyList(),
                incomingMode = ScheduleAlarmPlanner.MODE_MORNING_SYNC,
            ),
        )
    }

    @Test
    fun `同一条手工命令正在跑时去重`() {
        assertFalse(
            ServiceRuntimeLogic.shouldEnqueueOrDeduplicate(
                runningMode = "probe",
                queuedModes = emptyList(),
                incomingMode = "probe",
            ),
        )
        assertFalse(
            ServiceRuntimeLogic.shouldEnqueueOrDeduplicate(
                runningMode = "relogin",
                queuedModes = emptyList(),
                incomingMode = "relogin",
            ),
        )
    }

    @Test
    fun `同一条手工命令已在队列里时去重`() {
        assertFalse(
            ServiceRuntimeLogic.shouldEnqueueOrDeduplicate(
                runningMode = null,
                queuedModes = listOf("probe"),
                incomingMode = "probe",
            ),
        )
    }

    @Test
    fun `不同的手工命令照常入队_去重不能退化成一律拒绝`() {
        // 红证明：把实现换成「总是 false」时上面几条仍会通过，这一条必须红。
        assertTrue(
            ServiceRuntimeLogic.shouldEnqueueOrDeduplicate(
                runningMode = "probe",
                queuedModes = emptyList(),
                incomingMode = "relogin",
            ),
        )
    }

    // ---------------------------------------------------------------- 自动值守总开关

    @Test
    fun `关闭自动值守只拦定时的早间同步与课表窗口`() {
        assertTrue(
            ServiceRuntimeLogic.shouldSkipForDisabledAutoDuty(
                dutyEnabled = false, manual = false, mode = ServiceRuntimeLogic.ServiceMode.MORNING_SYNC,
            ),
        )
        assertTrue(
            ServiceRuntimeLogic.shouldSkipForDisabledAutoDuty(
                dutyEnabled = false, manual = false, mode = ServiceRuntimeLogic.ServiceMode.COURSE_WINDOW,
            ),
        )
        // Slice 0 的两条手工命令绝不能被总开关误伤。
        assertFalse(
            ServiceRuntimeLogic.shouldSkipForDisabledAutoDuty(false, false, ServiceRuntimeLogic.ServiceMode.PROBE),
        )
        assertFalse(
            ServiceRuntimeLogic.shouldSkipForDisabledAutoDuty(false, false, ServiceRuntimeLogic.ServiceMode.RELOGIN),
        )
    }

    @Test
    fun `手动测试在关闭自动值守时仍照常运行`() {
        assertFalse(
            ServiceRuntimeLogic.shouldSkipForDisabledAutoDuty(false, true, ServiceRuntimeLogic.ServiceMode.MORNING_SYNC),
        )
        assertFalse(
            ServiceRuntimeLogic.shouldSkipForDisabledAutoDuty(false, true, ServiceRuntimeLogic.ServiceMode.COURSE_WINDOW),
        )
        // 红证明：总开关开启时，定时命令绝不能被跳过。
        assertFalse(
            ServiceRuntimeLogic.shouldSkipForDisabledAutoDuty(true, false, ServiceRuntimeLogic.ServiceMode.MORNING_SYNC),
        )
        assertFalse(
            ServiceRuntimeLogic.shouldSkipForDisabledAutoDuty(true, false, ServiceRuntimeLogic.ServiceMode.COURSE_WINDOW),
        )
    }

    // ---------------------------------------------------------------- 深链

    @Test
    fun `深链解析覆盖三个目标分支`() {
        assertTrue(
            ServiceRuntimeLogic.parseDeepLinkIntent(NotificationDeepLinks.KIND_TODAY, null) is
                ServiceRuntimeLogic.DeepLinkOutcome.Today,
        )
        val settings = ServiceRuntimeLogic.parseDeepLinkIntent(
            NotificationDeepLinks.KIND_SETTINGS,
            "credential",
        )
        assertEquals(
            "credential",
            (settings as ServiceRuntimeLogic.DeepLinkOutcome.Settings).section,
        )
        val room = ServiceRuntimeLogic.parseDeepLinkIntent(
            NotificationDeepLinks.KIND_REGION_PICKER,
            "BS",
        )
        assertEquals("BS", (room as ServiceRuntimeLogic.DeepLinkOutcome.RoomPicker).roomName)
    }

    @Test
    fun `无法识别的深链返回 null_不冒充今日页`() {
        assertNull(ServiceRuntimeLogic.parseDeepLinkIntent(null, null))
        assertNull(ServiceRuntimeLogic.parseDeepLinkIntent("unknown", "x"))
        // 教室选点没有 roomName 时点进去只会到一个空页面，因此也算无法识别。
        assertNull(ServiceRuntimeLogic.parseDeepLinkIntent(NotificationDeepLinks.KIND_REGION_PICKER, null))
        assertNull(ServiceRuntimeLogic.parseDeepLinkIntent(NotificationDeepLinks.KIND_REGION_PICKER, "  "))
    }

    @Test
    fun `设置深链缺少 section 时保留空串而不是崩溃`() {
        val outcome = ServiceRuntimeLogic.parseDeepLinkIntent(NotificationDeepLinks.KIND_SETTINGS, null)
        assertEquals("", (outcome as ServiceRuntimeLogic.DeepLinkOutcome.Settings).section)
    }

    // ---------------------------------------------------------------- 早间同步重试

    @Test
    fun `只有接口类瞬时故障才让 WorkManager 重试`() {
        assertTrue(ServiceRuntimeLogic.shouldRetryMorningSyncWork(HealthState.API_ERROR, 0))
        assertTrue(ServiceRuntimeLogic.shouldRetryMorningSyncWork(HealthState.API_ERROR, 1))
        // 用完预算就不再重试（否则后台会一直烧电与请求额度）。
        assertFalse(ServiceRuntimeLogic.shouldRetryMorningSyncWork(HealthState.API_ERROR, 2))
        // 业务会话失效与瑞数拦截重试一万次结果一样，必须交给人工。
        assertFalse(ServiceRuntimeLogic.shouldRetryMorningSyncWork(HealthState.SESSION_EXPIRED, 0))
        assertFalse(ServiceRuntimeLogic.shouldRetryMorningSyncWork(HealthState.RUSHI_BLOCKED, 0))
        assertFalse(ServiceRuntimeLogic.shouldRetryMorningSyncWork(HealthState.OK, 0))
    }

    // ---------------------------------------------------------------- 唤醒锁续期

    @Test
    fun `锁没拿着时必须去拿`() {
        assertTrue(ServiceRuntimeLogic.shouldExtendWakeLock(false, 0L, 1_000L))
        // 红证明的另一半：即使「请求的到期时刻」比记录的更早，没拿着也得拿。
        assertTrue(ServiceRuntimeLogic.shouldExtendWakeLock(false, 1_000L, 500L))
    }

    @Test
    fun `长窗口必须延长已被十分钟默认值占住的锁`() {
        // 现场：onStartCommand 按 10 分钟拿了锁（到期 600_000），窗口命令要求 40 分钟
        // （到期 2_400_000）。旧实现 isHeld 直接 return，10 分钟后锁过期 = 漏签。
        assertTrue(
            "更长窗口必须重新 acquire",
            ServiceRuntimeLogic.shouldExtendWakeLock(
                isHeld = true,
                currentExpiryMs = 600_000L,
                requestedExpiryMs = 2_400_000L,
            ),
        )
    }

    @Test
    fun `已覆盖的到期时刻不再重复 acquire`() {
        assertFalse(ServiceRuntimeLogic.shouldExtendWakeLock(true, 2_400_000L, 2_400_000L))
        // 请求更短也不该缩短已经拿到的锁：缩短会让长窗口在收口前失去 CPU 锁。
        assertFalse(ServiceRuntimeLogic.shouldExtendWakeLock(true, 2_400_000L, 600_000L))
    }

    @Test
    fun `到期时刻相等视为已覆盖_不做无意义重拿`() {
        assertFalse(ServiceRuntimeLogic.shouldExtendWakeLock(true, 5L, 5L))
        assertTrue(ServiceRuntimeLogic.shouldExtendWakeLock(true, 5L, 6L))
    }

    // ---------------------------------------------------------------- mode 描述表

    @Test
    fun `四条命令都能按 wire 反问出枚举`() {
        assertEquals(ServiceRuntimeLogic.ServiceMode.PROBE, ServiceRuntimeLogic.ServiceMode.fromWire("probe"))
        assertEquals(
            ServiceRuntimeLogic.ServiceMode.RELOGIN,
            ServiceRuntimeLogic.ServiceMode.fromWire("relogin"),
        )
        assertEquals(
            ServiceRuntimeLogic.ServiceMode.MORNING_SYNC,
            ServiceRuntimeLogic.ServiceMode.fromWire(ScheduleAlarmPlanner.MODE_MORNING_SYNC),
        )
        assertEquals(
            ServiceRuntimeLogic.ServiceMode.COURSE_WINDOW,
            ServiceRuntimeLogic.ServiceMode.fromWire(ScheduleAlarmPlanner.MODE_COURSE_WINDOW),
        )
    }

    @Test
    fun `未知 mode 不兜底成探活_而是显式拒绝`() {
        // 红证明：旧实现的 `else -> runProbeRounds()` 会把拼错的 mode 静默当探活跑一遍。
        assertNull(ServiceRuntimeLogic.ServiceMode.fromWire("probe_typo"))
        assertNull(ServiceRuntimeLogic.ServiceMode.fromWire(null))
        assertFalse(ServiceRuntimeLogic.runsProbeRounds(null))
        assertFalse(ServiceRuntimeLogic.runsProbeRounds(ServiceRuntimeLogic.ServiceMode.MORNING_SYNC))
        assertTrue(ServiceRuntimeLogic.runsProbeRounds(ServiceRuntimeLogic.ServiceMode.PROBE))
    }

    @Test
    fun `未知 mode 的处置文案说得出它到底是什么`() {
        assertTrue("已知 mode 不该报错", ServiceRuntimeLogic.unknownModeReason("probe").isEmpty())
        val reason = ServiceRuntimeLogic.unknownModeReason("probe_typo")
        assertTrue("必须带上原始值，否则日志里查不到是谁发来的", reason.contains("probe_typo"))
        assertTrue(reason.contains("跳过"))
        // 描述文案同样不能把未知 mode 冒充成探活。
        assertTrue(ServiceRuntimeLogic.describeMode("probe_typo").contains("probe_typo"))
        assertEquals("锁屏探活", ServiceRuntimeLogic.describeMode("probe"))
    }

    @Test
    fun `未匹配地点文案指向我的教学楼位置`() {
        val text = ServiceRuntimeLogic.roomPickerPrompt("BX")
        assertTrue(text.contains("BX"))
        assertTrue(text.contains("我的 › 教学楼位置"))
        assertTrue("必须指到真正能选点的地方", text.contains("地图选点"))
        assertTrue(text.contains("不会被盲签"))
        assertFalse(text.contains("教室位置确认"))
        assertFalse("选点页已经做了，不能再写「Slice 3 提供」", text.contains("Slice 3"))
    }

    @Test
    fun `窗口内的课程原样带到开始参数里`() {
        val courses = listOf(course("高等数学"), course("大学英语"))
        val plan = ServiceRuntimeLogic.resolveWindowStartParams(
            13,
            now.plusMinutes(30).toString(),
            snapshot(courses = courses),
            now,
        )
        assertEquals(courses, (plan as WindowStartPlan.Ready).courses)
    }

    // ------------------------------------------------------------------
    // #91 / D1：关闭总开关时不该拉起前台服务
    // ------------------------------------------------------------------

    @Test
    fun `关闭值守时只有在确实有东西在跑才发停止Intent`() {
        // 新装默认关闭的首次启动：服务没在跑、队列也空 —— 这条 Intent 的唯一作用
        // 就是把服务拉起来、闪一条常驻通知、再自停。
        assertFalse(
            ServiceRuntimeLogic.shouldSendStopServiceIntent(
                isRunningInProcess = false,
                hasQueuedScheduledCommands = false,
            ),
        )
        // 红证明的另一半：两种「确实有东西」的情形都必须发。
        assertTrue(
            ServiceRuntimeLogic.shouldSendStopServiceIntent(
                isRunningInProcess = true,
                hasQueuedScheduledCommands = false,
            ),
        )
        assertTrue(
            ServiceRuntimeLogic.shouldSendStopServiceIntent(
                isRunningInProcess = false,
                hasQueuedScheduledCommands = true,
            ),
        )
    }

    @Test
    fun `快照里的时段不被复制到开始参数里_课程只来自今日课表`() {
        // 开始参数只需要 week / courses / stopAt 三件东西；把 spans 也塞进去会让
        // 调用点多出一条「到底该用 spans 还是 courses」的歧义。
        val spanCourses = listOf(
            SpanCourse(
                kcm = "线性代数Ⅰ", kbid = "KB1", jxbid = "JX1",
                kssj = "08:00", jssj = "09:35", jasmc = "BS-241", room = "BS",
            ),
        )
        val plan = ServiceRuntimeLogic.resolveWindowStartParams(
            13,
            null,
            snapshot(
                spans = listOf(WindowSpan(now.minusMinutes(9), now.plusMinutes(90), spanCourses)),
            ),
            now,
        )
        assertEquals(listOf(course()), (plan as WindowStartPlan.Ready).courses)
    }

    // ------------------------------------------------------------------
    // #151：合并窗口的课程推进与账本教室名
    // ------------------------------------------------------------------

    @Test
    fun `合并窗口空档里取还没收口的下一门课_而不是已下课的第一门`() {
        val first = course("线性代数Ⅰ", kssj = "08:00", jssj = "08:45")
        val second = course("高等数学", kssj = "09:05", jssj = "09:50")
        val courses = listOf(first, second)
        // 08:00 命中第一门；08:55（第一门 08:50 收口、第二门 08:55 才开）落在空档里。
        assertEquals(
            "线性代数Ⅰ",
            ServiceRuntimeLogic.windowTargetCourse(courses, LocalDateTime.of(2026, 11, 26, 8, 0))?.kcm,
        )
        assertEquals(
            "高等数学",
            ServiceRuntimeLogic.windowTargetCourse(courses, LocalDateTime.of(2026, 11, 26, 8, 55))?.kcm,
        )
        // 红证明：把两门都推到收口之后，才允许退回第一门（不是无条件取 first）。
        assertEquals(
            "线性代数Ⅰ",
            ServiceRuntimeLogic.windowTargetCourse(courses, LocalDateTime.of(2026, 11, 26, 23, 0))?.kcm,
        )
    }

    @Test
    fun `账本教室名在楼栋估算时也要有值`() {
        // #152 之后 RoomRegistry.match 只认已配置单间；BX-210 属于已知楼栋博学楼，
        // 面板上仍然必须显示教室名，而不是一片空白。
        val registry = edu.swun.aci.signer.RoomRegistry.builtIn()
        assertEquals("BX-210", ServiceRuntimeLogic.resolveRoomName(registry, "BX-210"))
        // 红证明：拿不到任何判定时退回课表原文（不是 null 也不是空串）。
        assertEquals("ASLX1109", ServiceRuntimeLogic.resolveRoomName(registry, "ASLX1109"))
        assertNull(ServiceRuntimeLogic.resolveRoomName(registry, "  "))
    }

    @Test
    fun `账本教室名：手动绑定取展示名，旧未确认与未匹配取课表原名`() {
        // #205：账本名也读同一份 RoomVerdict。可签且非兜底用 displayName，
        // 其余（旧单间未确认 / 无法定位）仍退回课表原名，行为与改读旧决定时一致。
        val registry = edu.swun.aci.signer.RoomRegistry.of(
            rooms = listOf(
                edu.swun.aci.signer.RoomRule.Configured(
                    jasmc = "ASLX1108",
                    latitude = 30.5683,
                    longitude = 103.9707,
                    accuracy = 30,
                    verified = false,
                ),
            ),
            manualBindings = listOf(
                edu.swun.aci.signer.LocationBinding(
                    kind = edu.swun.aci.signer.LocationBindingKind.EXACT_NAME,
                    key = "ASLX1109",
                    buildingName = "博识楼",
                    latitude = 30.5684,
                    longitude = 103.9708,
                    accuracy = 30,
                    verified = true,
                ),
            ),
        )
        assertEquals("ASLX1109", ServiceRuntimeLogic.resolveRoomName(registry, "ASLX1109"))
        assertEquals("ASLX1108", ServiceRuntimeLogic.resolveRoomName(registry, "ASLX1108"))
        assertEquals("TY-101", ServiceRuntimeLogic.resolveRoomName(registry, "TY-101"))
    }

    // ---------------------------------------------------------------- 预热准备期（#153）

    @Test
    fun `轮询起点等于预热起点加上提前量`() {
        // 10:25 上课、提前 10 分钟 -> 轮询 10:15；唤醒提前 5 分钟 -> warmAt 10:10。
        val wakeAt = LocalDateTime.of(2026, 11, 26, 10, 10)
        assertEquals(
            LocalDateTime.of(2026, 11, 26, 10, 15),
            ServiceRuntimeLogic.windowPollingStart(wakeAt, wakeLeadMinutes = 5),
        )
        // 没有预热提前量时轮询起点就是 wakeAt 本身。
        assertEquals(wakeAt, ServiceRuntimeLogic.windowPollingStart(wakeAt, wakeLeadMinutes = 0))
        // 闹钟没带 wakeAt：返回 null，调用方按「已到轮询起点」处理，绝不多等一段。
        assertNull(ServiceRuntimeLogic.windowPollingStart(null, wakeLeadMinutes = 5))
    }

    @Test
    fun `预热期心跳间隔不超过保活上限也不越过轮询起点`() {
        // 剩余 5 分钟：按 30 秒节拍保活（远小于心跳判活阈值 60 秒）。
        assertEquals(
            ServiceRuntimeLogic.WARMUP_HEARTBEAT_MILLIS,
            ServiceRuntimeLogic.warmUpHeartbeatDelayMillis(5 * 60_000L),
        )
        // 剩余不足一个节拍：只睡到轮询起点，不做多余等待。
        assertEquals(12_000L, ServiceRuntimeLogic.warmUpHeartbeatDelayMillis(12_000L))
        // 已经到点：返回 0，调用方据此结束预热。
        assertEquals(0L, ServiceRuntimeLogic.warmUpHeartbeatDelayMillis(0L))
        assertEquals(0L, ServiceRuntimeLogic.warmUpHeartbeatDelayMillis(-1_000L))
        // 红证明：保活上限必须小于心跳判活下限，否则预热期会被误判成服务已死。
        assertTrue(
            ServiceRuntimeLogic.WARMUP_HEARTBEAT_MILLIS <
                edu.swun.aci.app.probe.DutyStatusEngine.MIN_HEARTBEAT_FRESH_MILLIS,
        )
    }
    // ------------------------------------------------------------------
    // #154：快照优先级（实时 -> 整学期缓存兜底 -> 过期 / 缺失）
    // ------------------------------------------------------------------

    private fun fallbackOutcome(): edu.swun.aci.signer.FallbackScheduleOutcome =
        edu.swun.aci.signer.FallbackScheduleOutcome.Valid(
            snapshot = DailyScheduleSnapshot(
                date = LocalDate.of(2026, 11, 26),
                term = "2026-2027-1",
                week = 14,
                todayCourses = listOf(course("缓存里的课", "10:25", "12:00")),
                spans = listOf(WindowSpan(now.plusMinutes(5), now.plusMinutes(95), emptyList())),
            ),
            ageDays = 14,
            rawWeek = 14,
        )

    @Test
    fun `有当日实时快照时优先用它_兜底不参与`() {
        val live = snapshot(week = 13)
        val source = ServiceRuntimeLogic.resolveSnapshotSource(
            todaySnapshot = live,
            yesterdaySnapshot = null,
            fallback = fallbackOutcome(),
            now = now,
        )
        assertTrue(source is ServiceRuntimeLogic.SnapshotSource.Live)
        assertEquals(live, (source as ServiceRuntimeLogic.SnapshotSource.Live).snapshot)
    }

    @Test
    fun `没有实时快照时用整学期缓存兜底_并带上年龄与周次`() {
        val source = ServiceRuntimeLogic.resolveSnapshotSource(
            todaySnapshot = null,
            yesterdaySnapshot = null,
            fallback = fallbackOutcome(),
            now = now,
        )
        val fb = source as ServiceRuntimeLogic.SnapshotSource.Fallback
        assertEquals(14, fb.rawWeek)
        assertEquals(14L, fb.ageDays)
        assertEquals(14, fb.snapshot.week)
    }

    @Test
    fun `跨零点仍有效的昨日快照优先于兜底推算`() {
        // 23:50~次日 00:30 的课：00:05 时今日快照为空，昨日快照仍没收口 -> 用实时事实。
        val yesterday = DailyScheduleSnapshot(
            date = LocalDate.of(2026, 11, 25),
            term = "2026-2027-1",
            week = 13,
            todayCourses = emptyList(),
            spans = listOf(WindowSpan(now.minusHours(1), now.plusMinutes(25), emptyList())),
        )
        val source = ServiceRuntimeLogic.resolveSnapshotSource(
            todaySnapshot = null,
            yesterdaySnapshot = yesterday,
            fallback = fallbackOutcome(),
            now = now,
        )
        assertTrue(source is ServiceRuntimeLogic.SnapshotSource.Live)
    }

    @Test
    fun `缓存过期时给出 Expired_而不是 null 也不是兜底快照`() {
        val expired = edu.swun.aci.signer.FallbackScheduleOutcome.Expired(
            expiry = edu.swun.aci.signer.FallbackExpiry.AGE_EXCEEDED,
            ageDays = 15,
            rawWeek = 14,
            maxWeek = 20,
        )
        val source = ServiceRuntimeLogic.resolveSnapshotSource(null, null, expired, now)
        val got = source as ServiceRuntimeLogic.SnapshotSource.Expired
        assertEquals(edu.swun.aci.signer.FallbackExpiry.AGE_EXCEEDED, got.expiry)
        assertEquals(15L, got.ageDays)
        // 红证明：Expired 绝不能被当成「有可用快照」。
        assertFalse(source is ServiceRuntimeLogic.SnapshotSource.Fallback)
    }

    @Test
    fun `没有缓存时是 Missing_与 Expired 严格区分`() {
        val source = ServiceRuntimeLogic.resolveSnapshotSource(
            null, null, edu.swun.aci.signer.FallbackScheduleOutcome.Missing, now,
        )
        assertEquals(ServiceRuntimeLogic.SnapshotSource.Missing, source)
    }

    @Test
    fun `过期提示按原因说清是年龄、周次还是两者`() {
        val age = ServiceRuntimeLogic.expiredCacheMessage(
            edu.swun.aci.signer.FallbackExpiry.AGE_EXCEEDED, 15, 14, 20,
        )
        val week = ServiceRuntimeLogic.expiredCacheMessage(
            edu.swun.aci.signer.FallbackExpiry.WEEK_EXCEEDED, 3, 21, 20,
        )
        val both = ServiceRuntimeLogic.expiredCacheMessage(
            edu.swun.aci.signer.FallbackExpiry.AGE_AND_WEEK_EXCEEDED, 40, 24, 20,
        )
        assertTrue(age, age.contains("15 天"))
        assertTrue(week, week.contains("第 21 周"))
        assertTrue(both, both.contains("40 天") && both.contains("第 24 周"))
        // JUnit4 的 assertTrue 是 (message, condition)，顺序不能反。
        assertTrue("三种原因的文案不能是全同一句", age != week && week != both)
    }

    // ------------------------------------------------------------------
    // #150 A1：早间同步先联网、失败才用整学期兜底
    // ------------------------------------------------------------------

    @Test
    fun `兜底 Valid 时仍要保留联网同步后的重试语义_先排今天的闹钟`() {
        val valid = fallbackOutcome() as edu.swun.aci.signer.FallbackScheduleOutcome.Valid
        val decision = ServiceRuntimeLogic.decideMorningFallbackSync(valid, retry = true)
        val armed = decision as ServiceRuntimeLogic.MorningFallbackDecision.ArmFallbackAlarms
        assertEquals(valid.snapshot, armed.snapshot)
        // 今天的闹钟已经排上：即便还要重试，也绝不能把这次当成彻底失败。
        assertTrue("兜底排上了闹钟，仍应允许 WorkManager 重试", armed.retry)
    }

    @Test
    fun `兜底 Expired 时必须停排清闹钟并告警_不允许重试`() {
        val expired = edu.swun.aci.signer.FallbackScheduleOutcome.Expired(
            expiry = edu.swun.aci.signer.FallbackExpiry.AGE_EXCEEDED,
            ageDays = 15,
            rawWeek = 14,
            maxWeek = 20,
        )
        val decision = ServiceRuntimeLogic.decideMorningFallbackSync(expired, retry = true)
        val cancelled = decision as ServiceRuntimeLogic.MorningFallbackDecision.CancelExpiredCache
        assertEquals(edu.swun.aci.signer.FallbackExpiry.AGE_EXCEEDED, cancelled.expiry)
        // 红证明：过期是**不可自愈**的配置事实，重试一万次结果一样。
        assertFalse("过期缓存不能靠重试自愈", cancelled.retry)
    }

    @Test
    fun `兜底 Missing 时走原有失败处置_保留重试判断`() {
        val decision = ServiceRuntimeLogic.decideMorningFallbackSync(
            edu.swun.aci.signer.FallbackScheduleOutcome.Missing,
            retry = false,
        )
        val failed = decision as ServiceRuntimeLogic.MorningFallbackDecision.MissingFailure
        assertFalse(failed.retry)
        val retryable = ServiceRuntimeLogic.decideMorningFallbackSync(
            edu.swun.aci.signer.FallbackScheduleOutcome.Missing,
            retry = true,
        ) as ServiceRuntimeLogic.MorningFallbackDecision.MissingFailure
        assertTrue(retryable.retry)
    }

    // ------------------------------------------------------------------
    // #342 H2：窗口重启竞态 —— 过期协调协程收口不得反杀新窗口
    // ------------------------------------------------------------------

    @Test
    fun `协调协程收口_当前代才允许停服务_过期代必须交给重启流程`() {
        assertEquals(
            ServiceRuntimeLogic.CoordinatorExitAction.CLEAN_STOP,
            ServiceRuntimeLogic.decideCoordinatorExit(coordinatorGeneration = 3, currentGeneration = 3),
        )
        assertEquals(
            ServiceRuntimeLogic.CoordinatorExitAction.DEFER_TO_RESTART,
            ServiceRuntimeLogic.decideCoordinatorExit(coordinatorGeneration = 3, currentGeneration = 4),
        )
        // 红证明：旧实现没有代际判断，被取消的旧协程一律 stopSelfCleanly，
        // 于是新窗口刚拉起就被旧收口停掉（H2）。两代不同却被判成 CLEAN_STOP 就是回归。
        assertTrue(
            "过期代绝不能按当前代收口",
            ServiceRuntimeLogic.decideCoordinatorExit(0, 1) !=
                ServiceRuntimeLogic.CoordinatorExitAction.CLEAN_STOP,
        )
    }

    // ------------------------------------------------------------------
    // #342 H1/M3：早间同步分派顺序与诊断事件
    // ------------------------------------------------------------------

    @Test
    fun `早间同步_窗口运行中必须整轮跳过且不得先落补跑事件`() {
        // 有今日快照时按缓存重排（re-arm），不受窗口运行影响。
        assertEquals(
            ServiceRuntimeLogic.MorningSyncRouting.ReArmFromCache,
            ServiceRuntimeLogic.routeMorningSyncFallback(
                hasCachedSnapshot = true,
                isActiveCourseWindow = true,
                missedScheduledTime = true,
            ),
        )
        // 没有快照且窗口在跑：即便也「错过计划时刻」，也只能是跳过，绝不能再补跑。
        assertEquals(
            ServiceRuntimeLogic.MorningSyncRouting.SkipActiveWindow,
            ServiceRuntimeLogic.routeMorningSyncFallback(
                hasCachedSnapshot = false,
                isActiveCourseWindow = true,
                missedScheduledTime = true,
            ),
        )
        // 红证明：H1 的根因是「先判错过、后判窗口」。顺序一旦反过来，
        // 这个用例会退化成 RunLiveSync，于是日志先写「正在补跑」再写「跳过」。
        assertEquals(
            ServiceRuntimeLogic.MorningSyncRouting.RunLiveSync(writeMissedEvent = true),
            ServiceRuntimeLogic.routeMorningSyncFallback(
                hasCachedSnapshot = false,
                isActiveCourseWindow = false,
                missedScheduledTime = true,
            ),
        )
    }

    @Test
    fun `早间同步_未错过计划时刻时实时同步不写补跑事件`() {
        assertEquals(
            ServiceRuntimeLogic.MorningSyncRouting.RunLiveSync(writeMissedEvent = false),
            ServiceRuntimeLogic.routeMorningSyncFallback(
                hasCachedSnapshot = false,
                isActiveCourseWindow = false,
                missedScheduledTime = false,
            ),
        )
    }

    @Test
    fun `早间同步诊断事件名_补跑_重排_跳过三类互不相同`() {
        val kinds = setOf(
            ServiceRuntimeLogic.MorningSyncEventKind.MISSED,
            ServiceRuntimeLogic.MorningSyncEventKind.REARMED,
            ServiceRuntimeLogic.MorningSyncEventKind.SKIPPED_WINDOW,
        )
        // M3 要求 re-arm 与 skip 也各有一条可回看的事件，不能与 missed 撞名。
        assertEquals("三类诊断事件必须各自可区分", 3, kinds.size)
        assertEquals("morning_sync_missed", ServiceRuntimeLogic.MorningSyncEventKind.MISSED)
        assertEquals("morning_sync_rearmed", ServiceRuntimeLogic.MorningSyncEventKind.REARMED)
        assertEquals("morning_sync_skipped_window", ServiceRuntimeLogic.MorningSyncEventKind.SKIPPED_WINDOW)
    }

    @Test
    fun `窗口值守判据_只有服务在跑且模式是课表窗口才算`() {
        assertTrue(
            ServiceRuntimeLogic.isCourseWindowRunning(
                isRunningInProcess = true,
                activeServiceMode = ScheduleAlarmPlanner.MODE_COURSE_WINDOW,
            ),
        )
        assertFalse(
            "服务没在跑时，残留的 mode 不算窗口值守",
            ServiceRuntimeLogic.isCourseWindowRunning(
                isRunningInProcess = false,
                activeServiceMode = ScheduleAlarmPlanner.MODE_COURSE_WINDOW,
            ),
        )
        assertFalse(
            ServiceRuntimeLogic.isCourseWindowRunning(
                isRunningInProcess = true,
                activeServiceMode = ScheduleAlarmPlanner.MODE_MORNING_SYNC,
            ),
        )
    }
}
