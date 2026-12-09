package edu.swun.aci.signer

import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 教学周随日历推进的重算契约（#126）。
 *
 * 为什么必须有它：整学期缓存里的 `week` 是**同步那天**的值。跨周之后界面与排程
 * 如果继续用它，周一打开看到的是上周的课；而单测里最容易漏的恰好是「周日 → 周一」
 * 这一格 —— 它在真机上只出现一次，出现了也没人知道该怪谁。
 */
class TeachingWeekTest {

    private fun date(text: String): LocalDate = LocalDate.parse(text)

    @Test
    @DisplayName("同一天内周次不变")
    fun sameDayKeepsWeek() {
        assertEquals(5, TeachingWeek.resolve(date("2026-11-25"), 5, date("2026-11-25"), 20))
    }

    @Test
    @DisplayName("周日 → 周一加一周")
    fun sundayToMondayAddsOneWeek() {
        // 2026-11-29 是周日，2026-11-30 是周一。
        assertEquals(6, TeachingWeek.resolve(date("2026-11-29"), 5, date("2026-11-30"), 20))
    }

    @Test
    @DisplayName("同周内跨天不加周：周三 → 周日仍是同一教学周")
    fun withinSameWeekDoesNotAdvance() {
        assertEquals(5, TeachingWeek.resolve(date("2026-12-02"), 5, date("2026-12-06"), 20))
    }

    @Test
    @DisplayName("跨两周加两周")
    fun twoWeeksLaterAddsTwo() {
        assertEquals(7, TeachingWeek.resolve(date("2026-11-30"), 5, date("2026-12-14"), 20))
    }

    @Test
    @DisplayName("上限夹在学期总周数，学期结束后不会显示第 25 周")
    fun clampsToMaxWeek() {
        assertEquals(20, TeachingWeek.resolve(date("2026-11-30"), 19, date("2027-02-01"), 20))
    }

    @Test
    @DisplayName("学期总周数非法时按硬上限处理，不返回 0 或负数")
    fun invalidMaxWeekFallsBackToCeiling() {
        assertEquals(TeachingWeek.MAX_TEACHING_WEEK, TeachingWeek.resolve(date("2026-11-30"), 29, date("2027-06-01"), 0))
        assertEquals(1, TeachingWeek.resolve(date("2026-11-30"), 1, date("2026-11-30"), 0))
    }

    @Test
    @DisplayName("时钟被改早时不倒退周次：往回推只保留原值")
    fun neverRewindsWhenClockGoesBackwards() {
        assertEquals(6, TeachingWeek.resolve(date("2026-12-07"), 6, date("2026-11-30"), 20))
    }

    @Test
    @DisplayName("同步当天的周次本身越界时先夹进合法区间")
    fun clampsSyncedWeek() {
        assertEquals(1, TeachingWeek.resolve(date("2026-11-30"), 0, date("2026-11-30"), 20))
        assertEquals(20, TeachingWeek.resolve(date("2026-11-30"), 99, date("2026-11-30"), 20))
    }

    @Test
    @DisplayName("知道学期第一周周一时的兜底推算：第 1 周周一是第 1 周")
    fun termStartMondayIsWeekOne() {
        assertEquals(1, TeachingWeek.resolveFromTermStart(date("2026-09-07"), date("2026-09-09"), 20))
    }

    @Test
    @DisplayName("学期第一周推算：跨 3 个整周就是第 4 周")
    fun termStartPlusThreeWeeksIsWeekFour() {
        assertEquals(4, TeachingWeek.resolveFromTermStart(date("2026-09-07"), date("2026-09-28"), 20))
    }

    @Test
    @DisplayName("学期开始前不返回 0 周")
    fun beforeTermStartIsWeekOne() {
        assertEquals(1, TeachingWeek.resolveFromTermStart(date("2026-09-07"), date("2026-08-01"), 20))
    }

    @Test
    @DisplayName("纯函数：同一输入两次结果一致")
    fun pureFunction() {
        val a = TeachingWeek.resolve(date("2026-11-29"), 5, date("2026-12-07"), 20)
        val b = TeachingWeek.resolve(date("2026-11-29"), 5, date("2026-12-07"), 20)
        assertEquals(a, b)
    }

    @Test
    @DisplayName("冷启动：读缓存后再问今天第几周，第 5 周只推进到 7，不会变成 9")
    fun coldStartLoadThenCurrentDoesNotDoubleAdvance() {
        val syncedOn = date("2026-11-30")
        val today = date("2026-12-14")
        val loaded = TeachingWeek.load(syncedOn, 5, today, 20)
        assertEquals(5, loaded.syncedWeek)
        assertEquals(7, loaded.resolvedWeek)
        assertEquals(7, TeachingWeek.current(loaded, today, 20))
        // 旧接线把已经推进过的展示周再喂回去，才会得到 9。
        assertEquals(9, TeachingWeek.resolve(syncedOn, loaded.resolvedWeek, today, 20))
    }
}
