package edu.swun.aci.app.ui.app.hehe

import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
