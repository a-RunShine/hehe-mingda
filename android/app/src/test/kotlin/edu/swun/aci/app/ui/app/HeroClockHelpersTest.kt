package edu.swun.aci.app.ui.app

import edu.swun.aci.signer.LoginFailureKind
import edu.swun.aci.signer.ServerSignStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

/**
 * 首页倒计时 / 课表表头日期的纯函数契约。
 *
 * 这三件事都在 Composable 里算错过：首帧从 0 闪、进行中的课说成上完了、
 * 翻周后表头日期仍停在本周。判定必须能在 JVM 上钉死。
 */
class HeroClockHelpersTest {

    private fun course(
        name: String,
        startSection: Int,
        endSection: Int,
        startTime: String,
        endTime: String,
    ) = TodayCourse(
        name = name,
        room = "BS-355",
        teacher = "张智",
        startSection = startSection,
        endSection = endSection,
        startTime = startTime,
        endTime = endTime,
    )

    private val morning = course("数字逻辑", 1, 2, "08:30", "10:05")
    private val midday = course("组成原理", 3, 4, "10:25", "12:00")
    private val evening = course("接口开发", 9, 11, "19:00", "21:25")

    private fun honesty(
        count: Int,
        hasSemester: Boolean = true,
        syncing: Boolean = false,
        failure: LoginFailureKind? = null,
    ) = HomeHonesty(
        syncing = syncing,
        hasSemester = hasSemester,
        todayCourseCount = count,
        syncFailure = failure,
    )

    private fun sec(h: Int, m: Int, s: Int = 0): Int = h * 3600 + m * 60 + s

    // ------------------------------------------------------------ secondsOfDay

    @Test
    fun `午夜是 0 秒`() {
        assertEquals(0, secondsOfDay(LocalTime.MIDNIGHT))
    }

    @Test
    fun `正午是 43200 秒`() {
        assertEquals(12 * 3600, secondsOfDay(LocalTime.NOON))
    }

    @Test
    fun `一天最后一秒是 86399`() {
        assertEquals(23 * 3600 + 59 * 60 + 59, secondsOfDay(LocalTime.of(23, 59, 59)))
    }

    // ------------------------------------------------------------ weekMonday

    @Test
    fun `当前周的周一就是本周周一`() {
        val today = LocalDate.of(2026, 12, 2)
        assertEquals(
            LocalDate.of(2026, 11, 30),
            weekMonday(today, todayIndex = 3, currentWeek = 14, displayWeek = 14),
        )
    }

    @Test
    fun `上一周跨月回到十一月`() {
        val today = LocalDate.of(2026, 12, 2)
        assertEquals(
            LocalDate.of(2026, 11, 23),
            weekMonday(today, todayIndex = 3, currentWeek = 14, displayWeek = 13),
        )
    }

    @Test
    fun `下一周的周一往前推七天`() {
        val today = LocalDate.of(2026, 12, 2)
        assertEquals(
            LocalDate.of(2026, 12, 7),
            weekMonday(today, todayIndex = 3, currentWeek = 14, displayWeek = 15),
        )
    }

    @Test
    fun `月初星期二看上一周仍落在上个月`() {
        val today = LocalDate.of(2026, 12, 1)
        assertEquals(
            LocalDate.of(2026, 11, 23),
            weekMonday(today, todayIndex = 2, currentWeek = 14, displayWeek = 13),
        )
    }
    // ------------------------------------------------------------ resolveHeroCourseDisplay
    //
    // #153：hero 的四态必须与**可签时段**同源（默认提前 10 分钟进窗、提前 5 分钟预热）。
    // 下面每个断言都对应验收里的一个时刻，数字全部手算：
    //   10:25~12:00 的课 -> 预热 10:10 / 轮询 10:15 / 关窗 12:05
    //   19:00~21:25 的课 -> 预热 18:45 / 轮询 18:50 / 关窗 21:30

    private fun dutyRuntime(
        live: Boolean = true,
        polling: Boolean = true,
        courseName: String? = null,
        lastPollAtText: String? = null,
        health: String? = null,
        signed: Int = 0,
        serverStatus: ServerSignStatus? = null,
        activityLeftSeconds: Int? = null,
    ) = HeroDutyRuntime(
        live = live,
        polling = polling,
        currentCourseName = courseName,
        lastPollAtText = lastPollAtText,
        lastHealthWire = health,
        signedCountInWindow = signed,
        lastServerSignStatus = serverStatus,
        activityLeftSeconds = activityLeftSeconds,
    )

    @Test
    fun `未到预热时倒计时指向轮询起点并标注预热与完整窗口`() {
        val display = resolveHeroCourseDisplay(
            listOf(midday, evening),
            nowSec = sec(9, 50),
            dutyEnabled = true,
            honesty = honesty(2),
        )
        // 09:50 -> 10:15 是 25 分钟；不许再指向上课铃 10:25。
        assertEquals("0:25:00", display.cdText)
        assertEquals("后开始轮询", display.suffix)
        assertEquals("10:15", display.highlight)
        assertTrue(display.rest.orEmpty(), display.rest.orEmpty().contains("10:10 开始预热"))
        // 副行括号里必须是**可签时段**的起止（轮询起点 10:15），不是唤醒时刻 10:10。
        assertTrue(display.rest.orEmpty(), display.rest.orEmpty().contains("10:15~12:05"))
        // 红证明的另一半：唤醒时刻不能冒充窗口起点（那正是 #150 Spec C4）。
        assertFalse(display.rest.orEmpty(), display.rest.orEmpty().contains("10:10~12:05"))
        assertTrue(display.rest.orEmpty(), display.rest.orEmpty().contains("组成原理"))
        assertNull(display.phaseMessage)
        assertEquals(HeroStatusTone.IDLE, display.tone)
    }

    @Test
    fun `未到预热时绝不显示晚课等待文案`() {
        val display = resolveHeroCourseDisplay(
            listOf(midday, evening),
            nowSec = sec(9, 50),
            dutyEnabled = true,
            honesty = honesty(2),
        )
        val text = display.cdText + display.suffix + display.highlight.orEmpty() + display.rest.orEmpty()
        assertFalse("上午的窗口就在前面，文案却提到了晚课：$text", text.contains("18:45"))
        assertFalse("文案提到了晚课开课时刻：$text", text.contains("19:00"))
    }

    @Test
    fun `预热就绪期倒数到轮询起点并挂窗口预热就绪`() {
        val display = resolveHeroCourseDisplay(
            listOf(midday, evening),
            nowSec = sec(10, 13),
            dutyEnabled = true,
            honesty = honesty(2),
        )
        assertEquals("0:02:00", display.cdText)
        assertEquals("后开始轮询", display.suffix)
        assertEquals("10:15", display.highlight)
        assertEquals("窗口预热就绪", display.pillText)
        assertEquals(HeroStatusTone.WARM, display.tone)
        assertTrue(display.rest.orEmpty(), display.rest.orEmpty().contains("窗口预热就绪"))
        assertTrue(display.detailLine.orEmpty(), display.detailLine.orEmpty().contains("预热"))
    }

    @Test
    fun `轮询中倒数到关窗并带最近探测与已签次数`() {
        val display = resolveHeroCourseDisplay(
            listOf(midday, evening),
            nowSec = sec(10, 16),
            dutyEnabled = true,
            honesty = honesty(2),
            dutyRuntime = dutyRuntime(
                courseName = "组成原理",
                lastPollAtText = "10:15:40",
                health = "ok",
                signed = 1,
            ),
        )
        // 10:16 -> 12:05 是 1 小时 49 分；关窗时刻是 12:05 而不是下课铃 12:00。
        assertEquals("1:49:00", display.cdText)
        assertEquals("后关窗", display.suffix)
        assertEquals("12:05", display.highlight)
        assertEquals("正在轮询值守", display.pillText)
        assertEquals(HeroStatusTone.LIVE, display.tone)
        assertEquals(null, display.actionLabel)
        val detail = display.detailLine.orEmpty()
        assertTrue(detail, detail.contains("最近探测 10:15:40"))
        assertTrue(detail, detail.contains("本节已签 1 次"))
    }

    // ------------------------------------------------------------ 服务端可签状态（#296）
    //
    // 有活动时：大数字倒数**活动剩余时间**，胶囊显示服务端结论。
    // 没有活动（或探测失败）：沿用上面的本地可签时段倒计时，不显示空白或假状态。

    @Test
    fun `有活动时倒数活动剩余时间并显示服务端不在时间`() {
        val display = resolveHeroCourseDisplay(
            listOf(midday),
            nowSec = sec(10, 16),
            dutyEnabled = true,
            honesty = honesty(1),
            dutyRuntime = dutyRuntime(
                lastPollAtText = "10:15:40",
                serverStatus = ServerSignStatus.NOT_IN_TIME,
                activityLeftSeconds = 600,
            ),
        )
        assertEquals("0:10:00", display.cdText)
        assertEquals("后活动结束", display.suffix)
        assertEquals("不在时间", display.pillText)
        assertEquals(HeroStatusTone.WARM, display.tone)
        assertNull("服务端说不在时间不是失守，不该挂补救按钮", display.actionLabel)
        assertTrue(display.rest.orEmpty(), display.rest.orEmpty().contains("组成原理"))
        assertTrue(display.detailLine.orEmpty(), display.detailLine.orEmpty().contains("最近探测 10:15:40"))
    }

    @Test
    fun `服务端可签时胶囊显示可签_大数字仍是活动剩余时间`() {
        val display = resolveHeroCourseDisplay(
            listOf(midday),
            nowSec = sec(10, 16),
            dutyEnabled = true,
            honesty = honesty(1),
            dutyRuntime = dutyRuntime(
                serverStatus = ServerSignStatus.ALLOW,
                activityLeftSeconds = 300,
            ),
        )
        assertEquals("0:05:00", display.cdText)
        assertEquals("后活动结束", display.suffix)
        assertEquals("可签", display.pillText)
        assertEquals(HeroStatusTone.LIVE, display.tone)
    }

    @Test
    fun `服务端不在范围与超限各有各的文案`() {
        fun pill(status: ServerSignStatus): String? = resolveHeroCourseDisplay(
            listOf(midday),
            nowSec = sec(10, 16),
            dutyEnabled = true,
            honesty = honesty(1),
            dutyRuntime = dutyRuntime(serverStatus = status, activityLeftSeconds = 300),
        ).pillText

        assertEquals("不在范围", pill(ServerSignStatus.NOT_IN_SCOPE))
        assertEquals("超限", pill(ServerSignStatus.LIMIT_OVER))
    }

    @Test
    fun `探测失败时回退本地可签时段倒计时_不显示假状态`() {
        val display = resolveHeroCourseDisplay(
            listOf(midday),
            nowSec = sec(10, 16),
            dutyEnabled = true,
            honesty = honesty(1),
            dutyRuntime = dutyRuntime(courseName = "组成原理"),
        )
        // 没有活动事实时必须与 #153 完全一致：倒数关窗、胶囊仍是「正在轮询值守」。
        assertEquals("1:49:00", display.cdText)
        assertEquals("后关窗", display.suffix)
        assertEquals("12:05", display.highlight)
        assertEquals("正在轮询值守", display.pillText)
        assertEquals(HeroStatusTone.LIVE, display.tone)
    }

    @Test
    fun `只有服务端状态没有剩余秒时_保留本地倒计时但胶囊如实显示状态`() {
        val display = resolveHeroCourseDisplay(
            listOf(midday),
            nowSec = sec(10, 16),
            dutyEnabled = true,
            honesty = honesty(1),
            dutyRuntime = dutyRuntime(serverStatus = ServerSignStatus.NOT_IN_SCOPE),
        )
        assertEquals("1:49:00", display.cdText)
        assertEquals("后关窗", display.suffix)
        assertEquals("不在范围", display.pillText)
    }

    @Test
    fun `窗内失守时告警并透出一键立即开始值守_不顺延到晚课`() {
        val display = resolveHeroCourseDisplay(
            listOf(midday, evening),
            nowSec = sec(10, 16),
            dutyEnabled = true,
            honesty = honesty(2),
            dutyRuntime = dutyRuntime(live = false, polling = false),
        )
        assertEquals("值守异常未运行", display.pillText)
        assertEquals(HeroStatusTone.WARN, display.tone)
        assertEquals("立即开始值守", display.actionLabel)
        val text = display.cdText + display.suffix + display.highlight.orEmpty() + display.rest.orEmpty() +
            display.phaseMessage.orEmpty()
        assertFalse("窗内失守时文案跳到了晚课：$text", text.contains("18:45"))
        assertFalse("窗内失守时文案提到了晚课：$text", text.contains("19:00"))
        assertTrue(display.rest.orEmpty(), display.rest.orEmpty().contains("组成原理"))
    }

    @Test
    fun `窗内失守在预热期也要报异常而不是假装预热就绪`() {
        val display = resolveHeroCourseDisplay(
            listOf(midday),
            nowSec = sec(10, 13),
            dutyEnabled = true,
            honesty = honesty(1),
            dutyRuntime = dutyRuntime(live = false, polling = false),
        )
        assertEquals("立即开始值守", display.actionLabel)
        assertEquals(HeroStatusTone.WARN, display.tone)
    }

    @Test
    fun `连堂窗口内课程名随当前节次推进`() {
        val consecutive = listOf(
            course("数字逻辑", 3, 4, "10:25", "12:00"),
            course("数字逻辑实验", 5, 5, "14:00", "14:45"),
        )
        val atFirst = resolveHeroCourseDisplay(
            consecutive, nowSec = sec(10, 30), dutyEnabled = true, honesty = honesty(2),
        )
        assertTrue(atFirst.rest.orEmpty(), atFirst.rest.orEmpty().contains("数字逻辑"))
        val atSecond = resolveHeroCourseDisplay(
            consecutive, nowSec = sec(14, 10), dutyEnabled = true, honesty = honesty(2),
        )
        assertTrue(atSecond.rest.orEmpty(), atSecond.rest.orEmpty().contains("数字逻辑实验"))
        // 两段窗口之间有空档，各自独立：倒计时指向第二段自己的关窗时刻 14:50。
        assertEquals("14:50", atSecond.highlight)
    }

    @Test
    fun `课中倒计时到关窗而不是下课铃`() {
        val display = resolveHeroCourseDisplay(
            listOf(morning),
            nowSec = sec(9, 0),
            dutyEnabled = true,
            honesty = honesty(1),
            dutyRuntime = dutyRuntime(courseName = "数字逻辑"),
        )
        // 09:00 -> 10:10（10:05 下课 + 5 分钟收口）
        assertEquals("1:10:00", display.cdText)
        assertEquals("后关窗", display.suffix)
        assertEquals("10:10", display.highlight)
    }

    @Test
    fun `关窗后走诚实空态`() {
        val display = resolveHeroCourseDisplay(
            listOf(morning),
            nowSec = sec(10, 10),
            dutyEnabled = true,
            honesty = honesty(1),
        )
        assertEquals("今日", display.cdText)
        assertEquals("的课上完了", display.suffix)
        assertEquals("今天的课都上完了。", display.phaseMessage)
        assertNull(display.highlight)
    }

    @Test
    fun `晚课进行中倒计时到它的关窗时刻`() {
        val display = resolveHeroCourseDisplay(
            listOf(morning, evening),
            nowSec = sec(19, 30),
            dutyEnabled = true,
            honesty = honesty(2),
            dutyRuntime = dutyRuntime(courseName = "接口开发"),
        )
        // 19:30 -> 21:30（21:25 下课 + 5 分钟收口）
        assertEquals("2:00:00", display.cdText)
        assertEquals("后关窗", display.suffix)
        assertEquals("21:30", display.highlight)
        assertTrue(display.rest.orEmpty(), display.rest.orEmpty().contains("接口开发"))
        assertNull(display.phaseMessage)
    }

    @Test
    fun `最后一节关窗后走诚实空态`() {
        val display = resolveHeroCourseDisplay(
            listOf(evening),
            nowSec = sec(21, 30),
            dutyEnabled = true,
            honesty = honesty(1),
        )
        assertEquals("今日", display.cdText)
        assertEquals("的课上完了", display.suffix)
        assertEquals("今天的课都上完了。", display.phaseMessage)
    }

    @Test
    fun `关掉值守时仍按课表铃声说人话`() {
        val beforeClass = resolveHeroCourseDisplay(
            listOf(evening),
            nowSec = sec(18, 0),
            dutyEnabled = false,
            honesty = honesty(1),
        )
        assertEquals("1:00:00", beforeClass.cdText)
        assertEquals("后上课", beforeClass.suffix)
        assertEquals("19:00", beforeClass.highlight)
        assertNull("关掉值守不该说自己预热就绪", beforeClass.pillText)

        val inClass = resolveHeroCourseDisplay(
            listOf(morning),
            nowSec = sec(9, 0),
            dutyEnabled = false,
            honesty = honesty(1),
        )
        assertEquals("1:05:00", inClass.cdText)
        assertEquals("后下课", inClass.suffix)
        assertEquals("10:05", inClass.highlight)
    }

    @Test
    fun `两节之间的空档指向下一段的轮询起点`() {
        val display = resolveHeroCourseDisplay(
            listOf(morning, midday),
            nowSec = sec(10, 10),
            dutyEnabled = true,
            honesty = honesty(2),
        )
        // 上午段 10:10 收口，10:10 这一刻下一段还没到预热（10:10 正好是预热起点）。
        assertEquals("0:05:00", display.cdText)
        assertEquals("后开始轮询", display.suffix)
        assertEquals("10:15", display.highlight)
    }

    @Test
    fun `从未同步过不说无课`() {
        val display = resolveHeroCourseDisplay(
            emptyList(),
            nowSec = sec(19, 0),
            dutyEnabled = true,
            honesty = honesty(0, hasSemester = false),
        )
        assertEquals("今日", display.cdText)
        assertEquals("还没同步", display.suffix)
        assertEquals("还没有同步过课表，先到「我的」登录一次。", display.phaseMessage)
    }

    @Test
    fun `今天确实没课才说无课`() {
        val display = resolveHeroCourseDisplay(
            emptyList(),
            nowSec = sec(12, 0),
            dutyEnabled = false,
            honesty = honesty(0, hasSemester = true),
        )
        assertEquals("今日", display.cdText)
        assertEquals("无课", display.suffix)
        assertEquals("今天没有课，好好休息。", display.phaseMessage)
    }

    @Test
    fun `同步中与同步失败各说各的`() {
        val syncing = resolveHeroCourseDisplay(
            emptyList(),
            nowSec = 0,
            dutyEnabled = true,
            honesty = honesty(0, hasSemester = false, syncing = true),
        )
        assertEquals("正在同步", syncing.suffix)
        assertEquals("正在同步课表，稍等一下。", syncing.phaseMessage)

        val failed = resolveHeroCourseDisplay(
            emptyList(),
            nowSec = 0,
            dutyEnabled = true,
            honesty = honesty(0, hasSemester = false, failure = LoginFailureKind.API_ERROR),
        )
        assertEquals("同步失败", failed.suffix)
        assertEquals("上次同步失败，下面的课表可能不是最新的。", failed.phaseMessage)
    }

    // ------------------------------------------------------------ 进度条

    @Test
    fun `进度条在轮询起点点亮而不是等上课铃`() {
        val courses = listOf(midday, evening)
        // 10:14 还没到 10:15：两段都还是灰的。
        assertEquals(
            listOf(HeroCourseSegmentState.IDLE, HeroCourseSegmentState.IDLE),
            heroCourseSegments(courses, nowSec = sec(10, 14), dutyEnabled = true),
        )
        // 10:15 进入可签时段立刻点亮（此时还没上课）。
        assertEquals(
            listOf(HeroCourseSegmentState.LIVE, HeroCourseSegmentState.IDLE),
            heroCourseSegments(courses, nowSec = sec(10, 15), dutyEnabled = true),
        )
        // 12:05 该段收口后才算完成；12:04 仍是进行中。
        assertEquals(
            listOf(HeroCourseSegmentState.LIVE, HeroCourseSegmentState.IDLE),
            heroCourseSegments(courses, nowSec = sec(12, 4), dutyEnabled = true),
        )
        assertEquals(
            listOf(HeroCourseSegmentState.DONE, HeroCourseSegmentState.IDLE),
            heroCourseSegments(courses, nowSec = sec(12, 5), dutyEnabled = true),
        )
    }

    @Test
    fun `关掉值守时进度条全部是灰的`() {
        assertEquals(
            listOf(HeroCourseSegmentState.IDLE, HeroCourseSegmentState.IDLE),
            heroCourseSegments(listOf(midday, evening), nowSec = sec(10, 30), dutyEnabled = false),
        )
    }

    @Test
    fun `进度条按自己的收口时刻逐个转完成`() {
        val early = course("早课", 1, 2, "08:30", "10:05")
        val late = course("晚课", 9, 11, "19:00", "21:25")
        val states = heroCourseSegments(listOf(early, late), nowSec = sec(21, 0), dutyEnabled = true)
        assertEquals(
            listOf(HeroCourseSegmentState.DONE, HeroCourseSegmentState.LIVE),
            states,
        )
        val done = heroCourseSegments(listOf(early, late), nowSec = sec(21, 30), dutyEnabled = true)
        assertEquals(
            listOf(HeroCourseSegmentState.DONE, HeroCourseSegmentState.DONE),
            done,
        )
    }

    @Test
    fun `预热就绪期副行也写可签时段起止而不是唤醒时刻`() {
        val display = resolveHeroCourseDisplay(
            listOf(midday),
            nowSec = sec(10, 13),
            dutyEnabled = true,
            honesty = honesty(1),
        )
        val rest = display.rest.orEmpty()
        assertTrue(rest, rest.contains("10:15~12:05"))
        assertFalse(rest, rest.contains("10:10~12:05"))
    }
}
