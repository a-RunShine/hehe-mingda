package edu.swun.aci.app

import edu.swun.aci.app.data.FileEmptyRoomCache
import edu.swun.aci.campus.rooms.Campus
import edu.swun.aci.campus.rooms.EmptyRoomBoard
import edu.swun.aci.campus.rooms.EmptyRoomKey
import edu.swun.aci.campus.rooms.EmptyRoomRecord
import edu.swun.aci.campus.rooms.SlotRange
import java.io.File
import java.time.Instant
import java.time.LocalDate
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * #365 持久化空闲教室缓存测试：跨实例（模拟 App 重启）读写、键隔离与损坏文件容错。
 */
class FileEmptyRoomCacheTest {

    @Test
    fun `persists across cache instances and isolates keys and tolerates corrupt files`() {
        val dir = createTempDirectory("empty-room-cache-test").toFile()
        try {
            val key1 = EmptyRoomKey(Campus.AIRPORT, LocalDate.of(2026, 12, 9), SlotRange(1, 2))
            val key2 = EmptyRoomKey(Campus.WUHOU, LocalDate.of(2026, 12, 9), SlotRange(1, 2))
            val board = EmptyRoomBoard.of(
                campus = Campus.AIRPORT,
                date = key1.date,
                slot = key1.slot,
                records = listOf(EmptyRoomRecord("博学楼", "航空港", "101")),
            )
            val at = Instant.parse("2026-12-09T02:00:00Z")

            val writer = FileEmptyRoomCache(dir)
            writer.write(key1, board, at)

            val readerAfterRestart = FileEmptyRoomCache(dir)
            val loaded = readerAfterRestart.read(key1)
            assertNotNull(loaded)
            assertEquals(1, loaded!!.board.roomCount)
            assertEquals(at, loaded.storedAt)
            assertNull(readerAfterRestart.read(key2))

            // 损坏文件返回 null，不崩溃
            File(dir, "WUHOU_2026-12-09_1_2.json").writeText("{corrupt json")
            assertNull(readerAfterRestart.read(key2))
        } finally {
            dir.deleteRecursively()
        }
    }
}
