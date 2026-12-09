package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 通知与日志里的 `HH:mm:ss`（真机上「通知到底刷新没有」的唯一判据）。
 *
 * 这些断言用**固定时间戳**，所以不依赖机器时区、也不会跨零点抖动。
 */
class ClockTextTest {

    /** 东八区偏移，与现场一致。 */
    private val cst = 8 * 3_600_000

    @Test
    @DisplayName("按偏移格式化，秒始终两位")
    fun formatsWithOffset() {
        // 1970-01-01T00:00:00Z -> 东八区 08:00:00
        assertEquals("08:00:00", ClockText.format(0L, cst))
        // 再加 12:34:56 = 45296 秒
        assertEquals("20:34:56", ClockText.format(45_296_000L, cst))
    }

    @Test
    @DisplayName("零填充：9 点 5 分 3 秒必须写成 09:05:03")
    fun padsEveryField() {
        val millis = 9 * 3_600_000L + 5 * 60_000L + 3_000L
        assertEquals("09:05:03", ClockText.format(millis, 0))
    }

    @Test
    @DisplayName("跨日回绕：一天的毫秒数回到 00:00:00")
    fun wrapsAtDayBoundary() {
        assertEquals("00:00:00", ClockText.format(86_400_000L, 0))
        assertEquals("23:59:59", ClockText.format(86_399_000L, 0))
    }

    @Test
    @DisplayName("负时间戳不抛异常（floorMod 而不是 %）")
    fun handlesNegativeEpoch() {
        // -1000ms 在 UTC 是 1969-12-31T23:59:59
        assertEquals("23:59:59", ClockText.format(-1_000L, 0))
    }

    @Test
    @DisplayName("两个不同时刻必须给出不同的文本 —— 否则用户看不出通知在刷新")
    fun differentInstantsDiffer() {
        assertNotEqualsText(ClockText.format(1_000L, cst), ClockText.format(2_000L, cst))
        assertEquals("08:00:01", ClockText.format(1_000L, cst))
        assertEquals("08:00:02", ClockText.format(2_000L, cst))
    }

    @Test
    @DisplayName("预约延迟的人类可读形态")
    fun describesDelay() {
        assertEquals("已到点", ClockText.describeDelay(1_000L, 2_000L))
        assertEquals("30 秒后", ClockText.describeDelay(30_000L, 0L))
        assertEquals("2 分钟后", ClockText.describeDelay(120_000L, 0L))
        assertEquals("1 分 30 秒后", ClockText.describeDelay(90_000L, 0L))
        // 不足 1 秒也算 1 秒：不能让「马上就到」显示成 0 秒后
        assertEquals("1 秒后", ClockText.describeDelay(500L, 0L))
    }

    private fun assertNotEqualsText(a: String, b: String) {
        if (a == b) throw AssertionError("两个不同时刻给出了同样的文本：$a")
    }
}
