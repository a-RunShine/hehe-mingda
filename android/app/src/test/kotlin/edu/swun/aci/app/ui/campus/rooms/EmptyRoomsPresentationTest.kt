package edu.swun.aci.app.ui.campus.rooms

import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.rooms.Campus
import edu.swun.aci.campus.rooms.EmptyRoomBoard
import edu.swun.aci.campus.rooms.EmptyRoomBuilding
import edu.swun.aci.campus.rooms.EmptyRoomFloor
import edu.swun.aci.campus.rooms.EmptyRoomQuery
import edu.swun.aci.campus.rooms.EmptyRoomRecord
import edu.swun.aci.campus.rooms.SlotRange
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 页面层唯一的映射：`Readout<EmptyRoomBoard>` → 文案与动作。
 *
 * 这里不分组、不排序、不算新鲜度；新鲜度由 `CampusReadouts` 给，页面只决定怎么说。
 */
class EmptyRoomsPresentationTest {

    private val date = LocalDate.of(2026, 12, 8)
    private val query = EmptyRoomQuery(Campus.AIRPORT, date, SlotRange(1, 2))

    private fun board(vararg rooms: String): EmptyRoomBoard {
        val buildings = if (rooms.isEmpty()) {
            emptyList()
        } else {
            listOf(
                EmptyRoomBuilding(
                    name = "博学楼",
                    area = "A 区",
                    floors = listOf(EmptyRoomFloor("2F", rooms.toList())),
                ),
            )
        }
        return EmptyRoomBoard(Campus.AIRPORT, date, SlotRange(1, 2), buildings)
    }

    @Test
    fun fresh空列表给当前节次暂无和查看下一节() {
        val view = EmptyRoomsPresentation.present(Readout.Fresh(board()), query)

        val empty = view as EmptyRoomsView.Empty
        assertEquals("当前节次暂无空闲教室", empty.title)
        assertEquals("查看下一节", empty.actionLabel)
        assertEquals(RoomsAction.NEXT_SLOT, empty.action)
    }

    @Test
    fun missing还没同步不与空列表冒充() {
        val view = EmptyRoomsPresentation.present(Readout.Missing(ReadoutReason.NO_DATA), query)

        val notice = view as EmptyRoomsView.Notice
        assertEquals("还没同步", notice.title)
        assertEquals("重新同步", notice.actionLabel)
        assertEquals(RoomsAction.RELOAD, notice.action)
        assertNotEquals(
            "当前节次暂无空闲教室",
            notice.title,
            "把 Missing 映射成空列表会让这条测试变红",
        )
    }

    @Test
    fun corruptRemoteResponseIsNotAnEmptyBoard() {
        val notice = EmptyRoomsPresentation.present(Readout.Failed(ReadoutReason.CORRUPT), query) as EmptyRoomsView.Notice
        assertEquals("空教室数据不完整", notice.title)
        assertEquals(RoomsAction.RETRY, notice.action)
    }

    @Test
    fun stale空列表不冒充当前没有空闲教室() {
        val view = EmptyRoomsPresentation.present(
            Readout.Stale(board(), Duration.ofMinutes(30)),
            query,
        )

        val notice = view as EmptyRoomsView.Notice
        assertEquals("数据较旧", notice.title)
        assertEquals(RoomsAction.REFRESH, notice.action)
        assertNotEquals(
            "当前节次暂无空闲教室",
            notice.title,
            "把 Stale 当 Fresh 会让这条测试变红",
        )
    }

    @Test
    fun stale有数据保留列表并标注数据较旧() {
        val view = EmptyRoomsPresentation.present(
            Readout.Stale(board("201", "203"), Duration.ofMinutes(30)),
            query,
        )

        val content = view as EmptyRoomsView.Content
        assertEquals(2, content.total)
        assertEquals("博学楼", content.buildings.single().name)
        assertNotNull("过期数据必须标注数据较旧", content.staleNote)
        assertTrue(content.staleNote!!.contains("数据较旧"))
        assertEquals("刷新", content.refreshLabel)
    }

    @Test
    fun fresh有数据不显示新鲜度提示() {
        val content = EmptyRoomsPresentation.present(Readout.Fresh(board("201")), query)
            as EmptyRoomsView.Content

        assertEquals(1, content.total)
        assertNull(content.staleNote)
        assertNull(content.refreshLabel)
    }

    @Test
    fun failed会话失效给统一验证卡() {
        val notice = EmptyRoomsPresentation.present(
            Readout.Failed(ReadoutReason.SESSION),
            query,
        ) as EmptyRoomsView.Notice

        assertEquals("需要重新验证校园账号", notice.title)
        assertEquals("一键验证", notice.actionLabel)
        assertEquals(RoomsAction.VERIFY, notice.action)
    }

    @Test
    fun failed传输失败给重试而不是验证() {
        val notice = EmptyRoomsPresentation.present(
            Readout.Failed(ReadoutReason.TRANSPORT),
            query,
        ) as EmptyRoomsView.Notice

        assertEquals("读取失败", notice.title)
        assertEquals("重试", notice.actionLabel)
        assertEquals(RoomsAction.RETRY, notice.action)
    }

    @Test
    fun 四态文案与动作互不冒充() {
        val states = listOf(
            EmptyRoomsPresentation.present(Readout.Fresh(board()), query),
            EmptyRoomsPresentation.present(Readout.Stale(board(), Duration.ofMinutes(30)), query),
            EmptyRoomsPresentation.present(Readout.Missing(ReadoutReason.NO_DATA), query),
            EmptyRoomsPresentation.present(Readout.Failed(ReadoutReason.SESSION), query),
        )
        val labels = states.map { view ->
            when (view) {
                is EmptyRoomsView.Empty -> view.title + "/" + view.actionLabel
                is EmptyRoomsView.Notice -> view.title + "/" + view.actionLabel
                is EmptyRoomsView.Content -> "content"
                EmptyRoomsView.Loading -> "loading"
            }
        }

        assertEquals("四种状态不能共用同一套文案：$labels", labels.size, labels.distinct().size)
    }

    @Test
    fun 筛选模型三行九格覆盖全部节次() {
        val rows = EmptyRoomsFilters.rows
        assertEquals(3, rows.size)
        assertTrue(rows.all { it.size == 3 })
        val bands = rows.map { it.first() }
        assertTrue(bands.all { it.isBand })
        val pairs = rows.flatMap { it.drop(1) }
        assertEquals(6, pairs.size)
        assertEquals((1..12).toList(), pairs.flatMap { (it.range.first..it.range.last).toList() })
        assertEquals("上午 1–4 节", bands[0].label)
        assertEquals("1–2 节", pairs[0].label)
        assertEquals(listOf(0, 1, 2), bands.map { it.index })
        assertEquals(listOf(0, 1, 2, 3, 4, 5), pairs.map { it.index })
        pairs.forEach { assertEquals(SlotRange.pairs[it.index], it.range) }
        bands.forEach { assertEquals(SlotRange.halfDays[it.index], it.range) }
    }

    @Test
    fun 当前节次圆点跟随传入时间() {
        assertEquals(0, EmptyRoomsFilters.currentPairIndex(LocalTime.of(9, 0)))
        assertEquals(1, EmptyRoomsFilters.currentPairIndex(LocalTime.of(10, 0)))
        assertEquals(5, EmptyRoomsFilters.currentPairIndex(LocalTime.of(21, 30)))
    }

    @Test
    fun 摘要行按今天明天与节次拼文案() {
        assertEquals("今天 · 1–2 节", EmptyRoomsSummary.title(dayOffset = 0, slot = SlotRange(1, 2)))
        assertEquals("明天 · 下午 5–8 节", EmptyRoomsSummary.title(dayOffset = 1, slot = SlotRange(5, 8)))
        assertFalse(EmptyRoomsSummary.title(dayOffset = 0, slot = SlotRange(3, 4)).contains("空"))
    }
}
