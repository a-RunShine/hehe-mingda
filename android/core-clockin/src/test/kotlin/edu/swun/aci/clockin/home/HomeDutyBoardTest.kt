package edu.swun.aci.clockin.home

import edu.swun.aci.clockin.ClockInHumanReason
import edu.swun.aci.clockin.ClockInLedgerEntry
import edu.swun.aci.clockin.ClockInOutcome
import edu.swun.aci.clockin.ClockInPhase
import edu.swun.aci.clockin.ClockInPlan
import edu.swun.aci.clockin.ClockInPoint
import edu.swun.aci.clockin.ClockInResult
import edu.swun.aci.clockin.ClockInUnavailable
import edu.swun.aci.clockin.ClockInWindow
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 首页双值守看板的纯 JVM 契约（#356）。
 *
 * 全部从票面的不变式出发：两半独立、异常只进半卡、诚实空态、告警合并、底行高度固定。
 * 这里不碰 Android，也不读墙钟。
 */
class HomeDutyBoardTest {

    private val now: LocalDateTime = LocalDateTime.of(2026, 12, 8, 21, 40)

    private fun classroom(
        enabled: Boolean = true,
        status: ClassroomStatus = ClassroomStatus.WAITING,
        signedCount: Int = 0,
        totalCount: Int = 4,
        courseName: String? = null,
        nextCourseAt: LocalTime? = LocalTime.of(10, 25),
        coursesKnown: Boolean = true,
    ) = ClassroomDutyFacts(
        enabled = enabled,
        status = status,
        signedCount = signedCount,
        totalCount = totalCount,
        nextCourseAt = nextCourseAt,
        courseName = courseName,
        coursesKnown = coursesKnown,
    )

    private fun clockIn(
        enabled: Boolean = true,
        status: ClockInStatus = ClockInStatus.READY,
        windowStart: LocalTime? = LocalTime.of(21, 30),
        windowEnd: LocalTime? = LocalTime.of(23, 25),
        remaining: Duration? = Duration.ofMinutes(20),
        doneAt: LocalTime? = null,
        detail: String? = null,
        pollingActive: Boolean = false,
    ) = ClockInFacts(
        enabled = enabled,
        status = status,
        windowStart = windowStart,
        windowEnd = windowEnd,
        remaining = remaining,
        doneAt = doneAt,
        detail = detail,
        pollingActive = pollingActive,
    )

    private fun project(
        classroom: ClassroomDutyFacts = classroom(),
        clockIn: ClockInFacts = clockIn(),
        alerts: List<HomeAlertFact> = emptyList(),
        courses: List<HomeCourseFacts> = emptyList(),
    ) = HomeDutyBoard.project(
        HomeDutyFacts(
            classroom = classroom,
            clockIn = clockIn,
            alerts = alerts,
            todayCourses = courses,
            now = now,
        ),
    )

    // 两半独立

    @Test
    @DisplayName("课堂阻塞不改变晚打卡状态")
    fun 课堂阻塞不影响晚打卡() {
        val base = project(clockIn = clockIn(status = ClockInStatus.READY))
        val blocked = project(
            classroom = classroom(status = ClassroomStatus.BLOCKED, courseName = "高等数学"),
            clockIn = clockIn(status = ClockInStatus.READY),
        )
        assertEquals(base.clockIn.statusLabel, blocked.clockIn.statusLabel)
        assertEquals(base.clockIn.tone, blocked.clockIn.tone)
        assertEquals(DutyTone.BAD, blocked.classroom.tone)
    }

    @Test
    @DisplayName("晚打卡需验证不把课堂半卡标成异常")
    fun 晚打卡需验证不影响课堂() {
        val base = project(classroom = classroom(status = ClassroomStatus.POLLING))
        val verify = project(
            classroom = classroom(status = ClassroomStatus.POLLING),
            clockIn = clockIn(status = ClockInStatus.VERIFY_REQUIRED, detail = "登录过期 · 去验证"),
        )
        assertEquals(base.classroom.statusLabel, verify.classroom.statusLabel)
        assertEquals(base.classroom.tone, verify.classroom.tone)
        assertEquals(DutyTone.WARN, verify.clockIn.tone)
    }

    // 课堂九态

    @Test
    @DisplayName("课堂九态各有独立状态文案")
    fun 课堂九态映射() {
        val expected = mapOf(
            ClassroomStatus.OFF to "值守已关闭",
            ClassroomStatus.SYNCING to "同步中",
            ClassroomStatus.WAITING to "值守中",
            ClassroomStatus.WARMING to "准备中",
            ClassroomStatus.POLLING to "值守中",
            ClassroomStatus.BLOCKED to "没签上",
            ClassroomStatus.NO_CLASS to "今天无课",
            ClassroomStatus.DONE to "已完成",
            ClassroomStatus.SYNC_UNKNOWN to "同步未知",
        )
        expected.forEach { (status, label) ->
            val card = project(classroom = classroom(status = status)).classroom
            assertEquals(label, card.statusLabel, "状态 $status 的文案不对")
        }
    }

    @Test
    @DisplayName("课表未知时 NO_CLASS 必须退回同步未知，绝不冒充今天没课")
    fun 课表未知不说今天没课() {
        val card = project(
            classroom = classroom(status = ClassroomStatus.NO_CLASS, coursesKnown = false),
        ).classroom
        assertEquals("同步未知", card.statusLabel)
        assertNotEquals("今天无课", card.statusLabel)
    }

    @Test
    @DisplayName("课堂没签上时底行给出课程与可执行动作")
    fun 课堂异常底行() {
        val card = project(
            classroom = classroom(status = ClassroomStatus.BLOCKED, courseName = "高等数学"),
        ).classroom
        assertEquals("高等数学 · 去处理", card.bottomLine)
        assertEquals(HomeDutyBoard.ACTION_CLASSROOM_FIX, card.actionId)
    }

    // 晚打卡五态

    @Test
    @DisplayName("晚打卡五态各有独立状态文案")
    fun 晚打卡五态映射() {
        val expected = mapOf(
            ClockInStatus.NOT_YET to "未到时段",
            ClockInStatus.READY to "可以打卡",
            ClockInStatus.DONE to "已打卡",
            ClockInStatus.CLOSED to "已截止",
            ClockInStatus.VERIFY_REQUIRED to "需验证",
        )
        expected.forEach { (status, label) ->
            val card = project(clockIn = clockIn(status = status)).clockIn
            assertEquals(label, card.statusLabel, "状态 $status 的文案不对")
        }
    }

    @Test
    @DisplayName("SubmittedUnverified 映射为需验证，不是已完成")
    fun 未核验不是已完成() {
        val status = ClockInStatusMapper.of(lastOutcome = ClockInOutcome.SubmittedUnverified("回包成功但核验不到"))
        assertEquals(ClockInStatus.VERIFY_REQUIRED, status)
        assertNotEquals(ClockInStatus.DONE, status)
    }

    @Test
    @DisplayName("只有核验通过才是已完成")
    fun 核验通过才算完成() {
        assertEquals(ClockInStatus.DONE, ClockInStatusMapper.of(lastOutcome = ClockInOutcome.Submitted(null)))
        val ledger = ClockInLedgerEntry(
            date = LocalDate.of(2026, 12, 8),
            attemptAt = now.minusMinutes(3),
            point = ClockInPoint.DEFAULT,
            phase = ClockInPhase.VERIFIED,
            result = ClockInResult.SUCCESS,
            verifiedAt = now.minusMinutes(2),
        )
        assertEquals(ClockInStatus.DONE, ClockInStatusMapper.of(ledger = ledger))
    }

    @Test
    @DisplayName("晚打卡登录过期时底行写去验证")
    fun 晚打卡异常底行() {
        val card = project(
            clockIn = clockIn(status = ClockInStatus.VERIFY_REQUIRED, detail = "登录过期 · 去验证"),
        ).clockIn
        assertEquals("登录过期 · 去验证", card.bottomLine)
        assertEquals(DutyTone.WARN, card.tone)
        assertEquals(HomeDutyBoard.ACTION_CLOCK_IN_VERIFY, card.actionId)
    }

    @Test
    @DisplayName("关闭晚打卡时写已关闭，并显示今天的时段")
    fun 关闭态显示时段() {
        val card = project(
            clockIn = clockIn(
                enabled = false,
                status = ClockInStatus.NOT_YET,
                windowStart = LocalTime.of(21, 30),
                windowEnd = LocalTime.of(23, 25),
            ),
        ).clockIn
        assertEquals("已关闭", card.statusLabel)
        assertTrue(card.bottomLine.contains("21:30"), card.bottomLine)
        assertTrue(card.bottomLine.contains("23:25"), card.bottomLine)
    }

    @Test
    @DisplayName("关闭且没有时段缓存时如实写时段未取到")
    fun 关闭态无时段() {
        val card = project(
            clockIn = clockIn(
                enabled = false,
                status = ClockInStatus.NOT_YET,
                windowStart = null,
                windowEnd = null,
            ),
        ).clockIn
        assertEquals("已关闭", card.statusLabel)
        assertEquals("时段未取到", card.bottomLine)
    }

    @Test
    @DisplayName("关闭自动值守但今天已完成手动打卡：首页必须显示已打卡而非已关闭")
    fun 关闭态已完成手动打卡显示已打卡() {
        val card = project(
            clockIn = clockIn(
                enabled = false,
                status = ClockInStatus.DONE,
                doneAt = LocalTime.of(21, 35),
            ),
        ).clockIn
        assertEquals("已打卡", card.statusLabel)
        assertEquals("21:35 · 已核对", card.bottomLine)
        assertEquals(false, card.enabled)
    }

    @Test
    @DisplayName("未到时段给出动态时段，不写死时间")
    fun 未到时段给动态时段() {
        val card = project(
            clockIn = clockIn(
                status = ClockInStatus.NOT_YET,
                windowStart = LocalTime.of(21, 45),
                windowEnd = LocalTime.of(23, 10),
            ),
        ).clockIn
        assertTrue(card.bottomLine.contains("21:45"), card.bottomLine)
        assertTrue(card.bottomLine.contains("23:10"), card.bottomLine)
    }

    @Test
    @DisplayName("21:30 之前开着开关且无时段缓存：底行写 21:30 自动开始")
    fun 未到时段给2130自动开始() {
        val card = HomeDutyBoard.project(
            HomeDutyFacts(
                classroom = classroom(),
                clockIn = clockIn(
                    enabled = true,
                    status = ClockInStatus.NOT_YET,
                    windowStart = null,
                    windowEnd = null,
                ),
                now = LocalDateTime.of(2026, 12, 8, 20, 0),
            ),
        ).clockIn
        assertEquals("未到时段", card.statusLabel)
        assertEquals("21:30 自动开始", card.bottomLine)
    }

    @Test
    @DisplayName("开关关闭时无时段缓存：仍如实写时段未取到，不写 21:30")
    fun 关闭态无时段不写2130() {
        val card = HomeDutyBoard.project(
            HomeDutyFacts(
                classroom = classroom(),
                clockIn = clockIn(
                    enabled = false,
                    status = ClockInStatus.NOT_YET,
                    windowStart = null,
                    windowEnd = null,
                ),
                now = LocalDateTime.of(2026, 12, 8, 20, 0),
            ),
        ).clockIn
        assertEquals("已关闭", card.statusLabel)
        assertEquals("时段未取到", card.bottomLine)
    }

    @Test
    @DisplayName("后台轮询进行中：复用可打卡态，底行写正在轮询打卡")
    fun 轮询中复用可打卡态() {
        val card = project(
            clockIn = clockIn(status = ClockInStatus.READY, pollingActive = true),
        ).clockIn
        assertEquals("可以打卡", card.statusLabel)
        assertEquals("正在自动打卡…", card.bottomLine)
        // 五态视觉档位不变：不新增第六种状态色。
        assertEquals(DutyTone.NORMAL, card.tone)
    }

    @Test
    @DisplayName("轮询标记不改变已完成与需验证等既有状态优先级")
    fun 轮询标记不压过终态() {
        val done = project(
            clockIn = clockIn(status = ClockInStatus.DONE, pollingActive = true),
        ).clockIn
        assertEquals("已打卡", done.statusLabel)
        val verify = project(
            clockIn = clockIn(
                status = ClockInStatus.VERIFY_REQUIRED,
                detail = "登录过期 · 去验证",
                pollingActive = true,
            ),
        ).clockIn
        assertEquals("需验证", verify.statusLabel)
    }

    // 告警合并

    @Test
    @DisplayName("告警只取已排序结果的前两条，其余计数")
    fun 告警合并() {
        // 排序与去重在 HomeWarningProjector（`:app`）；看板收到的是已经排好、去重过的列表。
        val facts = listOf(
            HomeAlertFact("session", HomeAlertSeverity.HARD, "登录已失效", "去验证", "session"),
            HomeAlertFact("rushi", HomeAlertSeverity.HARD, "需要人机校验", "打开应用一次", "rushi"),
            HomeAlertFact("battery", HomeAlertSeverity.ADVISORY, "电池优化未忽略", "可能被停掉", "battery"),
            HomeAlertFact("cache", HomeAlertSeverity.ADVISORY, "本地课表过期", "请同步", "cache"),
        )
        val projection = project(alerts = facts)
        assertEquals(listOf("session", "rushi"), projection.alerts.map { it.id })
        assertEquals(HomeAlertSeverity.HARD, projection.alerts.first().severity)
        assertEquals(2, projection.alerts.size)
        assertEquals(2, projection.alertOverflow)
    }

    @Test
    @DisplayName("看板不再重排告警：输入顺序就是优先级")
    fun 告警不重排() {
        val projection = project(
            alerts = listOf(
                HomeAlertFact("battery", HomeAlertSeverity.ADVISORY, "电池优化未忽略", "可能被停掉", "battery"),
                HomeAlertFact("session", HomeAlertSeverity.HARD, "登录已失效", "去验证", "session"),
            ),
        )
        // 如果看板又写了一套「硬故障优先」，这里会变成 session 在前。
        assertEquals(listOf("battery", "session"), projection.alerts.map { it.id })
    }

    @Test
    @DisplayName("告警没有静默丢弃：可见 + 溢出等于去重后的总数")
    fun 告警不静默丢弃() {
        val facts = (1..4).map {
            HomeAlertFact("id$it", HomeAlertSeverity.ADVISORY, "提醒$it", "详情", "a$it")
        }
        val projection = project(alerts = facts)
        assertEquals(2, projection.alerts.size)
        assertEquals(2, projection.alertOverflow)
    }

    // 空态与布局

    @Test
    @DisplayName("今天无课时给出空态，但课表未知时不冒充没课")
    fun 空态诚实() {
        assertEquals(HomeEmptyState.NO_CLASS, project(classroom = classroom(coursesKnown = true)).emptyState)
        assertEquals(HomeEmptyState.SYNC_UNKNOWN, project(classroom = classroom(coursesKnown = false)).emptyState)
        assertNull(
            project(courses = listOf(HomeCourseFacts("高等数学", "BX-202", "甲老师", 1, 2, "08:00", "09:35"))).emptyState,
        )
    }

    @Test
    @DisplayName("正常 / 异常 / 空态切换时双栏卡、底行与图标坞的尺寸不变")
    fun 高度不随状态跳变() {
        val normal = project()
        val abnormal = project(
            classroom = classroom(status = ClassroomStatus.BLOCKED, courseName = "高等数学"),
            clockIn = clockIn(status = ClockInStatus.VERIFY_REQUIRED, detail = "登录过期 · 去验证"),
        )
        val empty = project(classroom = classroom(status = ClassroomStatus.NO_CLASS, coursesKnown = true))
        assertEquals(normal.layout, abnormal.layout)
        assertEquals(normal.layout, empty.layout)
        assertEquals(normal.classroom.heightDp, abnormal.classroom.heightDp)
        assertEquals(normal.clockIn.heightDp, empty.clockIn.heightDp)
    }

    @Test
    @DisplayName("360dp 下左右半卡底行都能一行放下（不折行、不截断）")
    fun 底行在360dp放得下() {
        // 360dp 屏：左右各 16 外边距、中缝 1dp，半卡内边距各 14dp。
        // 每半可用约 135dp；底行 11.5sp，中文按 1em、数字/符号按 0.6em 估宽。
        val availableEm = 135.0 / 11.5
        fun em(text: String): Double = text.sumOf { c -> if (c.code > 0x2E80) 1.0 else 0.6 }
        val cards = ClassroomStatus.entries.map { status ->
            project(classroom = classroom(status = status, courseName = "高等数学")).classroom
        } + ClockInStatus.entries.map { status ->
            project(
                clockIn = clockIn(
                    status = status,
                    windowStart = LocalTime.of(21, 30),
                    windowEnd = LocalTime.of(23, 25),
                    remaining = Duration.ofMinutes(20),
                    doneAt = LocalTime.of(21, 35),
                    detail = "登录过期 · 去验证",
                ),
            ).clockIn
        }
        cards.forEach { card ->
            assertTrue(
                em(card.bottomLine) <= availableEm,
                "${card.id}/${card.statusLabel} 的底行在 360dp 会折行或截断：" +
                    "${card.bottomLine}（${em(card.bottomLine)}em > ${availableEm}em）",
            )
        }
    }

    // 晚打卡状态映射

    @Test
    @DisplayName("计划与账本的五态映射完整")
    fun 计划映射() {
        val window = ClockInWindow(LocalTime.of(21, 30), LocalTime.of(23, 25))
        val plan = ClockInPlan.Ready(
            date = LocalDate.of(2026, 12, 8),
            window = window,
            targetAt = LocalDateTime.of(2026, 12, 8, 21, 35),
            point = ClockInPoint.DEFAULT,
        )
        assertEquals(
            ClockInStatus.NOT_YET,
            ClockInStatusMapper.of(plan = plan, now = LocalDateTime.of(2026, 12, 8, 20, 0)),
        )
        assertEquals(ClockInStatus.READY, ClockInStatusMapper.of(plan = plan, now = now))
        assertEquals(
            ClockInStatus.CLOSED,
            ClockInStatusMapper.of(plan = plan, now = LocalDateTime.of(2026, 12, 8, 23, 40)),
        )
        assertEquals(
            ClockInStatus.VERIFY_REQUIRED,
            ClockInStatusMapper.of(
                plan = ClockInPlan.Unavailable(ClockInUnavailable.SESSION_UNAVAILABLE),
                now = now,
            ),
        )
        assertEquals(
            ClockInStatus.VERIFY_REQUIRED,
            ClockInStatusMapper.of(
                lastOutcome = ClockInOutcome.NeedsHuman(ClockInHumanReason.SESSION_EXPIRED, "过期"),
                now = now,
            ),
        )
    }

    @Test
    @DisplayName("21:35 已过 21:30 且无时段：不显示矛盾的「未到时段 / 时段未取到」")
    fun 已过2130无时段不矛盾() {
        val at2135 = LocalDateTime.of(2026, 12, 22, 21, 35)
        val idleBoard = HomeDutyBoard.project(
            HomeDutyFacts(
                classroom = classroom(),
                clockIn = clockIn(
                    enabled = true,
                    status = ClockInStatus.NOT_YET,
                    windowStart = null,
                    windowEnd = null,
                    remaining = null,
                    pollingActive = false,
                ),
                alerts = emptyList(),
                todayCourses = emptyList(),
                now = at2135,
            ),
        )
        assertEquals("时段未取到", idleBoard.clockIn.statusLabel)
        assertEquals("点一下重试", idleBoard.clockIn.bottomLine)

        val pollingBoard = HomeDutyBoard.project(
            HomeDutyFacts(
                classroom = classroom(),
                clockIn = clockIn(
                    enabled = true,
                    status = ClockInStatus.NOT_YET,
                    windowStart = null,
                    windowEnd = null,
                    remaining = null,
                    pollingActive = true,
                ),
                alerts = emptyList(),
                todayCourses = emptyList(),
                now = at2135,
            ),
        )
        assertEquals("正在检查", pollingBoard.clockIn.statusLabel)
        assertEquals("正在自动打卡…", pollingBoard.clockIn.bottomLine)
    }
}
