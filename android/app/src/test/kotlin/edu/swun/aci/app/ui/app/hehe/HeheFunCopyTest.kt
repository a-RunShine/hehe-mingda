package edu.swun.aci.app.ui.app.hehe

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 民大时段小语录的纯 JVM 契约：边界、文案约束与轮换。 */
class HeheFunCopyTest {

    @Test
    fun `七时段边界按民大作息精确切分`() {
        assertEquals(HeheTimeSlot.LATE_NIGHT, HeheFunCopy.slotFor(LocalTime.of(5, 59)))
        assertEquals(HeheTimeSlot.EARLY_MORNING, HeheFunCopy.slotFor(LocalTime.of(6, 0)))
        assertEquals(HeheTimeSlot.EARLY_MORNING, HeheFunCopy.slotFor(LocalTime.of(8, 29)))
        assertEquals(HeheTimeSlot.MORNING, HeheFunCopy.slotFor(LocalTime.of(8, 30)))
        assertEquals(HeheTimeSlot.MORNING, HeheFunCopy.slotFor(LocalTime.of(11, 29)))
        assertEquals(HeheTimeSlot.NOON, HeheFunCopy.slotFor(LocalTime.of(11, 30)))
        assertEquals(HeheTimeSlot.NOON, HeheFunCopy.slotFor(LocalTime.of(13, 59)))
        assertEquals(HeheTimeSlot.AFTERNOON, HeheFunCopy.slotFor(LocalTime.of(14, 0)))
        assertEquals(HeheTimeSlot.AFTERNOON, HeheFunCopy.slotFor(LocalTime.of(17, 59)))
        assertEquals(HeheTimeSlot.EVENING, HeheFunCopy.slotFor(LocalTime.of(18, 0)))
        assertEquals(HeheTimeSlot.EVENING, HeheFunCopy.slotFor(LocalTime.of(20, 59)))
        assertEquals(HeheTimeSlot.LATE_CHECKIN, HeheFunCopy.slotFor(LocalTime.of(21, 0)))
        assertEquals(HeheTimeSlot.LATE_CHECKIN, HeheFunCopy.slotFor(LocalTime.of(22, 29)))
        assertEquals(HeheTimeSlot.LATE_NIGHT, HeheFunCopy.slotFor(LocalTime.of(22, 30)))
    }

    @Test
    fun `每个时段都有多条接地气短句且不含箭头符号与夸大承诺`() {
        val bannedSymbols = listOf("⌄", "▾", "‹", "›", "▼", "▲")
        val bannedPromises = listOf("官方应用", "永久免拍照", "永远免拍照", "保证打卡成功")
        HeheTimeSlot.entries.forEach { slot ->
            val lines = HeheFunCopy.linesFor(slot)
            assertTrue("${slot} 至少要 2 条语录", lines.size in 2..3)
            lines.forEach { line ->
                assertTrue("${slot} 的语录不能为空", line.isNotBlank())
                bannedSymbols.forEach { assertFalse("${slot} 含禁用符号 $it", line.contains(it)) }
                bannedPromises.forEach { assertFalse("${slot} 含夸大承诺 $it", line.contains(it)) }
            }
        }
    }

    @Test
    fun `按时间取语录并支持负索引与循环下一句`() {
        val time = LocalTime.of(21, 30)
        val lines = HeheFunCopy.linesFor(HeheTimeSlot.LATE_CHECKIN)
        assertEquals(lines[0], HeheFunCopy.greetingFor(time, 0))
        assertEquals(lines[0], HeheFunCopy.greetingFor(time, lines.size))
        assertEquals(lines[lines.size - 1], HeheFunCopy.greetingFor(time, -1))

        var index = 0
        val visited = mutableListOf(HeheFunCopy.greetingFor(time, index))
        repeat(lines.size) {
            index = HeheFunCopy.nextGreetingIndex(time, index)
            visited += HeheFunCopy.greetingFor(time, index)
        }
        assertEquals(lines.size, visited.distinct().size)
        assertEquals(0, index)
    }

    @Test
    fun `重新对表同一时段保留索引跨时段归零`() {
        val sameSlot = HeheFunCopy.greetingCursorFor(
            previousSlot = HeheTimeSlot.LATE_CHECKIN,
            currentTime = LocalTime.of(21, 45),
            currentIndex = 2,
        )
        assertEquals(HeheTimeSlot.LATE_CHECKIN, sameSlot.slot)
        assertEquals(2, sameSlot.index)

        val crossed = HeheFunCopy.greetingCursorFor(
            previousSlot = HeheTimeSlot.LATE_CHECKIN,
            currentTime = LocalTime.of(22, 30),
            currentIndex = 2,
        )
        assertEquals(HeheTimeSlot.LATE_NIGHT, crossed.slot)
        assertEquals(0, crossed.index)

        val morning = HeheFunCopy.greetingCursorFor(
            previousSlot = HeheTimeSlot.LATE_NIGHT,
            currentTime = LocalTime.of(8, 30),
            currentIndex = 1,
        )
        assertEquals(HeheTimeSlot.MORNING, morning.slot)
        assertEquals(0, morning.index)
    }

    @Test
    fun `大一判定只认与当前学年起始年一致的标准本科学号`() {
        assertTrue(HeheCampusRule.isLikelyFreshman("202612345678", "2026–2027学年 第1学期"))
        assertTrue(HeheCampusRule.isLikelyFreshman("20260001", "2026-2027 第2学期"))
        assertFalse(HeheCampusRule.isLikelyFreshman("202512345678", "2026–2027学年 第1学期"))
        assertFalse(HeheCampusRule.isLikelyFreshman("", "2026–2027学年 第1学期"))
        assertFalse(HeheCampusRule.isLikelyFreshman("demo_user", "2026–2027学年 第1学期"))
        assertFalse(HeheCampusRule.isLikelyFreshman("S20261234", "2026–2027学年 第1学期"))
        assertFalse(HeheCampusRule.isLikelyFreshman("202612345678", "未知学期"))
    }

    @Test
    fun `早八判定按第一节或08_30开始时间识别`() {
        assertTrue(HeheCampusRule.isMorningEightThirty(1, "10:00"))
        assertTrue(HeheCampusRule.isMorningEightThirty(2, "08:30"))
        assertTrue(HeheCampusRule.isMorningEightThirty(2, "8:30"))
        assertFalse(HeheCampusRule.isMorningEightThirty(2, "09:20"))
        assertTrue(HeheCampusRule.hasMorningEightThirty(listOf(3 to "10:20", 1 to "08:30")))
        assertFalse(HeheCampusRule.hasMorningEightThirty(listOf(3 to "10:20", 5 to "14:00")))
    }

    @Test
    fun `熄灯时间按周日到周四23_30与周五周六00_00区分`() {
        assertEquals("23:30", HeheCampusRule.lightsOutLabel(DayOfWeek.SUNDAY))
        assertEquals("23:30", HeheCampusRule.lightsOutLabel(DayOfWeek.MONDAY))
        assertEquals("23:30", HeheCampusRule.lightsOutLabel(DayOfWeek.THURSDAY))
        assertEquals("00:00", HeheCampusRule.lightsOutLabel(DayOfWeek.FRIDAY))
        assertEquals("00:00", HeheCampusRule.lightsOutLabel(DayOfWeek.SATURDAY))
    }

    @Test
    fun `首页早八与早自习及熄灯小字按时段与星期精确返回`() {
        // 2026-12-21 是周一，2026-12-25 是周五，2026-12-26 是周六
        val monday = LocalDate.of(2026, 12, 21)
        val friday = LocalDate.of(2026, 12, 25)
        val saturday = LocalDate.of(2026, 12, 26)
        val sunday = LocalDate.of(2026, 12, 27)

        // 06:00-07:29 工作日大一 → 早自习
        assertEquals(
            "7:30 早自习要来喽，再赖五分钟真来不及了",
            HeheFunCopy.homeMorningQuip(
                LocalDateTime.of(monday, LocalTime.of(7, 10)),
                hasEarlyClassToday = true,
                hasEarlyClassTomorrow = false,
                isFreshman = true,
            ),
        )
        // 周末大一 → 不提醒早自习
        assertEquals(
            "今天不用赶早八，呵呵躺平",
            HeheFunCopy.homeMorningQuip(
                LocalDateTime.of(saturday, LocalTime.of(7, 10)),
                hasEarlyClassToday = false,
                hasEarlyClassTomorrow = false,
                isFreshman = true,
            ),
        )
        // 06:00-08:29 有早八
        assertEquals(
            "8:30 早八要来喽，豆浆油条拿着跑",
            HeheFunCopy.homeMorningQuip(
                LocalDateTime.of(monday, LocalTime.of(8, 0)),
                hasEarlyClassToday = true,
                hasEarlyClassTomorrow = false,
                isFreshman = false,
            ),
        )
        // 21:00-23:59 周日到周四晚，明天有早八 → 11 点半熄灯
        assertEquals(
            "明天 8:30 早八要来喽，十一点半熄灯前老实躺平",
            HeheFunCopy.homeMorningQuip(
                LocalDateTime.of(sunday, LocalTime.of(21, 30)),
                hasEarlyClassToday = false,
                hasEarlyClassTomorrow = true,
                isFreshman = false,
            ),
        )
        // 21:00-23:59 周五晚，明天有早八 → 12 点熄灯
        assertEquals(
            "明天 8:30 早八要来喽，今晚十二点熄灯别熬过头",
            HeheFunCopy.homeMorningQuip(
                LocalDateTime.of(friday, LocalTime.of(21, 30)),
                hasEarlyClassToday = false,
                hasEarlyClassTomorrow = true,
                isFreshman = false,
            ),
        )
        // 23:00-23:59 无次日早八：周日到周四 vs 周五周六
        assertEquals(
            "十一点半马上熄灯了，手机充上电没",
            HeheFunCopy.homeMorningQuip(
                LocalDateTime.of(monday, LocalTime.of(23, 15)),
                hasEarlyClassToday = false,
                hasEarlyClassTomorrow = false,
                isFreshman = false,
            ),
        )
        assertEquals(
            "今晚十二点才熄灯，多白嫖半小时",
            HeheFunCopy.homeMorningQuip(
                LocalDateTime.of(saturday, LocalTime.of(23, 15)),
                hasEarlyClassToday = false,
                hasEarlyClassTomorrow = false,
                isFreshman = false,
            ),
        )
        // 其他时段返回 null
        assertNull(
            HeheFunCopy.homeMorningQuip(
                LocalDateTime.of(monday, LocalTime.of(14, 0)),
                hasEarlyClassToday = true,
                hasEarlyClassTomorrow = true,
                isFreshman = true,
            ),
        )
    }

    @Test
    fun `每日课表探头小脸最多挑一节且按早八_午饭前_晚课优先`() {
        // 早八优先于午饭前和晚课
        val allThree = listOf(
            Triple(3, "10:25", false),
            Triple(1, "08:30", false),
            Triple(9, "19:00", false),
        )
        val early = HeheFunCopy.pickTodayCoursePeek(allThree)
        assertEquals(1, early?.courseIndex)
        assertEquals(HeheExpression.RAISED_BROW, early?.expression)
        assertEquals("8:30 早八要来喽，挺住", early?.bubbleText)

        // 早八上完切换文案
        val earlyDone = HeheFunCopy.pickTodayCoursePeek(listOf(Triple(1, "08:30", true)))
        assertEquals(HeheExpression.SMIRK, earlyDone?.expression)
        assertEquals("早八撑过去了，呵呵", earlyDone?.bubbleText)

        // 无早八时挑 3-4 节午饭前最后一节
        val lunch = HeheFunCopy.pickTodayCoursePeek(
            listOf(Triple(3, "10:25", false), Triple(9, "19:00", false)),
        )
        assertEquals(0, lunch?.courseIndex)
        assertEquals(HeheExpression.PEEK_RIGHT, lunch?.expression)
        assertEquals("下课冲 5 食堂热拌菜", lunch?.bubbleText)

        // 只有晚课时挑晚课
        val evening = HeheFunCopy.pickTodayCoursePeek(listOf(Triple(9, "19:00", false)))
        assertEquals(0, evening?.courseIndex)
        assertEquals(HeheExpression.CHILL_SMIRK, evening?.expression)
        assertEquals("晚课撑完早点回寝室", evening?.bubbleText)

        // 普通下午课不显示
        assertNull(HeheFunCopy.pickTodayCoursePeek(listOf(Triple(5, "14:00", false))))
    }
}
