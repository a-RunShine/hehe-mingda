package edu.swun.aci.campus.rooms

import java.time.LocalDate
import java.time.LocalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 空闲教室 board 的外部 seam：输入是来源记录，输出是「教学楼 → 楼层 → 教室」。
 *
 * 页面不再分组、排序或推算楼层；这些行为只在这里钉一次。
 */
class EmptyRoomBoardTest {

    private val date = LocalDate.of(2026, 12, 8)

    private fun boardOf(vararg records: EmptyRoomRecord): EmptyRoomBoard =
        EmptyRoomBoard.of(
            campus = Campus.AIRPORT,
            date = date,
            slot = SlotRange(1, 2),
            records = records.toList(),
        )

    @Test
    @DisplayName("按教学楼 → 楼层分组，房间去重并排序")
    fun groupsByBuildingThenFloorAndDedupesRooms() {
        val board = boardOf(
            EmptyRoomRecord("博学楼", "A 区", "305"),
            EmptyRoomRecord("博学楼", "A 区", "201"),
            EmptyRoomRecord("明德楼", "C 区", "202"),
            EmptyRoomRecord("博学楼", "A 区", "201"),
            EmptyRoomRecord("博学楼", "A 区", "210"),
        )

        assertEquals(listOf("博学楼", "明德楼"), board.buildings.map { it.name })
        val boxue = board.buildings.first()
        assertEquals("A 区", boxue.area)
        assertEquals(listOf("2F", "3F"), boxue.floors.map { it.label })
        assertEquals(listOf("201", "210"), boxue.floors[0].rooms)
        assertEquals(listOf("305"), boxue.floors[1].rooms)
        assertEquals(3, boxue.roomCount)
        assertEquals(4, board.roomCount)
        assertFalse(board.isEmpty)
    }

    @Test
    @DisplayName("楼层从教室号末三位推断：B203 / M-222 / 1203 都在 2F")
    fun derivesFloorFromTrailingRoomNumber() {
        val board = boardOf(
            EmptyRoomRecord("博学楼", "A 区", "B203"),
            EmptyRoomRecord("明德楼", "C 区", "M-222"),
            EmptyRoomRecord("慧智楼", "东区", "1203"),
        )

        val labels = board.buildings.flatMap { building -> building.floors.map { it.label } }
        assertEquals(listOf("2F"), labels.distinct())
    }

    @Test
    @DisplayName("没有数字的教室名归到「?」层，不猜成 1F")
    fun unknownFloorIsNotGuessed() {
        val board = boardOf(EmptyRoomRecord("体育馆", "", "篮球场"))

        assertEquals(listOf("?"), board.buildings.single().floors.map { it.label })
    }

    @Test
    @DisplayName("空记录是空 board，不是 null，也不伪造楼栋")
    fun emptyRecordsProduceEmptyBoard() {
        val board = boardOf()

        assertTrue(board.buildings.isEmpty())
        assertEquals(0, board.roomCount)
        assertTrue(board.isEmpty)
    }

    @Test
    @DisplayName("楼层数字按数值升序：2F / 3F / 9F，不是字典序")
    fun floorsSortNumerically() {
        val board = boardOf(
            EmptyRoomRecord("博学楼", "A 区", "901"),
            EmptyRoomRecord("博学楼", "A 区", "301"),
            EmptyRoomRecord("博学楼", "A 区", "201"),
        )

        assertEquals(listOf("2F", "3F", "9F"), board.buildings.single().floors.map { it.label })
    }
}

class SlotRangeTest {

    @Test
    @DisplayName("六个两节联排与三个半天段完整覆盖 1–12 节")
    fun presetsCoverAllTwelveSlots() {
        assertEquals((1..12).toList(), SlotRange.pairs.flatMap { range -> (range.first..range.last).toList() })
        assertEquals((1..12).toList(), SlotRange.halfDays.flatMap { range -> (range.first..range.last).toList() })
        assertEquals(6, SlotRange.pairs.size)
        assertEquals(3, SlotRange.halfDays.size)
    }

    @Test
    @DisplayName("默认节次按传入时间推算，不读墙钟")
    fun currentPairFollowsProvidedTime() {
        assertEquals(SlotRange(1, 2), SlotRange.currentPairAt(LocalTime.of(7, 0)))
        assertEquals(SlotRange(1, 2), SlotRange.currentPairAt(LocalTime.of(9, 59)))
        assertEquals(SlotRange(3, 4), SlotRange.currentPairAt(LocalTime.of(10, 0)))
        assertEquals(SlotRange(5, 6), SlotRange.currentPairAt(LocalTime.of(14, 0)))
        assertEquals(SlotRange(7, 8), SlotRange.currentPairAt(LocalTime.of(16, 0)))
        assertEquals(SlotRange(9, 10), SlotRange.currentPairAt(LocalTime.of(19, 0)))
        assertEquals(SlotRange(11, 12), SlotRange.currentPairAt(LocalTime.of(21, 0)))
        assertEquals(SlotRange(11, 12), SlotRange.currentPairAt(LocalTime.of(23, 59)))
    }

    @Test
    @DisplayName("单个节次也在 1–12 内，越界直接拒绝")
    fun singleSlotRangeValidatesBounds() {
        assertEquals(1, SlotRange.single(3).count)
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            SlotRange.single(13)
        }
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            SlotRange(4, 3)
        }
    }
}
