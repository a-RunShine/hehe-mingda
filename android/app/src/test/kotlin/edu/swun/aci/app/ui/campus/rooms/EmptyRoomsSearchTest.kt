package edu.swun.aci.app.ui.campus.rooms

import edu.swun.aci.campus.rooms.Campus
import edu.swun.aci.campus.rooms.EmptyRoomBuilding
import edu.swun.aci.campus.rooms.EmptyRoomFloor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 搜索匹配 / 本地筛选 / 收藏排序 / 空态与偏好编解码的纯 Kotlin 单测。 */
class EmptyRoomsSearchTest {

    private fun building(
        name: String,
        vararg floors: Pair<String, List<String>>,
        area: String = "A 区",
    ): EmptyRoomBuilding = EmptyRoomBuilding(
        name = name,
        area = area,
        floors = floors.map { (label, rooms) -> EmptyRoomFloor(label, rooms) },
    )

    private val bc = building(
        "博才楼",
        "1F" to listOf("BC-101", "BC-102"),
        "2F" to listOf("BC-201", "BC-202", "BC-203", "BC-210"),
        "?" to listOf("BC-999A"),
    )
    private val bx = building(
        "博学楼",
        "1F" to listOf("BX-101"),
        "2F" to listOf("BX-201", "BX-203"),
    )
    private val plain = building(
        "综合楼",
        "2F" to listOf("201", "203"),
    )
    private val board = listOf(bc, bx, plain)

    @Test
    fun 归一化去空白连字符大小写() {
        assertEquals("bc203", normalizeRoomQuery("  BC 203 "))
        assertEquals("bc203", normalizeRoomQuery("bc-203"))
        assertEquals("博才楼2f", normalizeRoomQuery("博才楼 · 2F"))
    }

    @Test
    fun 楼栋简称从教室号前缀提取_提取不到返回空() {
        assertEquals("BC", EmptyRoomsCodes.codeOf(bc))
        assertEquals("BX", EmptyRoomsCodes.codeOf(bx))
        assertNull(EmptyRoomsCodes.codeOf(plain))
    }

    @Test
    fun 搜索教室号精确命中标最匹配() {
        val result = searchEmptyRooms(board, "BC 203")

        assertEquals("bc203", normalizeRoomQuery(result.query))
        val best = result.bestRoom
        assertNotNull(best)
        assertEquals("博才楼", best!!.building.name)
        assertEquals("BC-203", best.room)
        assertEquals("2F", best.floor)
        assertTrue(result.buildings.any { it.building.name == "博才楼" })
    }

    @Test
    fun 搜索楼名出教学楼与楼层区域() {
        val result = searchEmptyRooms(board, "博才楼")

        assertEquals("博才楼", result.buildings.single().building.name)
        assertEquals("BC", result.buildings.single().code)
        assertNull(result.bestRoom)
    }

    @Test
    fun 搜索楼层区域不含问号层() {
        val result = searchEmptyRooms(board, "2F")

        val regions = result.regions.map { it.building.name to it.floor }
        assertEquals(listOf("博才楼" to "2F", "博学楼" to "2F", "综合楼" to "2F"), regions)
        assertTrue(regions.none { it.second == "?" })
    }

    @Test
    fun 搜索楼栋简称加楼层命中对应楼层区域() {
        val result = searchEmptyRooms(board, "BC 2F")

        assertEquals(listOf("博才楼" to "2F"), result.regions.map { it.building.name to it.floor })
        assertTrue(result.regions.single().rooms.contains("BC-203"))
    }

    @Test
    fun 搜索纯教室号跨楼匹配并排序() {
        val result = searchEmptyRooms(board, "203")

        val rooms = result.rooms.map { it.building.name to it.room }
        assertTrue(rooms.contains("博才楼" to "BC-203"))
        assertTrue(rooms.contains("博学楼" to "BX-203"))
        assertTrue(rooms.contains("综合楼" to "203"))
        // 纯号命中按楼栋顺序稳定排，第一条完全命中标最匹配
        assertEquals("博才楼" to "BC-203", rooms.first())
        assertTrue(result.bestRoom != null)
        assertEquals(100, result.rooms.first().score)
    }

    @Test
    fun 搜索不存在的词返回空结果() {
        val result = searchEmptyRooms(board, "zzzz")
        assertTrue(result.isEmpty)
        assertEquals(0, result.total)
    }

    @Test
    fun 没有简称的楼只用楼名搜索不硬猜() {
        val result = searchEmptyRooms(board, "综合")
        assertTrue(result.buildings.any { it.building.name == "综合楼" })
        assertFalse(result.buildings.any { it.building.name == "博才楼" })
    }

    @Test
    fun 本地筛选按教学楼和楼层过滤() {
        val filter = EmptyRoomsLocalFilter(buildings = setOf("博才楼"), floors = setOf("2F"))
        val kept = filter.apply(board)

        assertEquals(1, kept.size)
        assertEquals("博才楼", kept.single().name)
        assertEquals(listOf("2F"), kept.single().floors.map { it.label })

        val content = EmptyRoomsView.Content(
            total = board.sumOf { it.roomCount },
            buildings = board,
            staleNote = null,
            refreshLabel = null,
        )
        val reduced = filter.reduceContent(content)!!
        assertEquals(4, reduced.total)
        assertEquals("博才楼", reduced.buildings.single().name)
    }

    @Test
    fun 筛选后零间返回空以区别于当前节次空() {
        val filter = EmptyRoomsLocalFilter(floors = setOf("9F"))
        val content = EmptyRoomsView.Content(1, board, null, null)
        assertNull(filter.reduceContent(content))
        assertTrue(filter.isActive)
        assertEquals(1, filter.activeCount)
    }

    @Test
    fun 未筛选时不过滤() {
        val content = EmptyRoomsView.Content(1, board, null, null)
        assertFalse(EmptyRoomsLocalFilter().isActive)
        assertEquals(content, EmptyRoomsLocalFilter().reduceContent(content))
    }

    @Test
    fun 楼层选项去重且不含问号层() {
        assertEquals(listOf("1F", "2F"), EmptyRoomsLocalFilter.floorOptions(board))
    }

    @Test
    fun 收藏楼栋置顶其余保持原顺序() {
        val ordered = orderBuildingsForHome(board, setOf("博学楼"))
        assertEquals(listOf("博学楼", "博才楼", "综合楼"), ordered.map { it.name })
    }

    @Test
    fun 收藏教室不在当前board时找不到楼层() {
        assertNull(findRoomFloor(board, "博才楼", "BC-888"))
        assertEquals("2F", findRoomFloor(board, "博才楼", "BC-203"))
        assertNull(findRoomFloor(board, "不存在楼", "203"))
    }

    @Test
    fun 定位楼层优先目标楼层否则回落第一层() {
        assertEquals("2F", pickLocateFloor(bc.floors, "2F"))
        assertEquals("1F", pickLocateFloor(bc.floors, "9F"))
        assertEquals("1F", pickLocateFloor(bc.floors, null))
        assertNull(pickLocateFloor(emptyList(), "2F"))
    }

    @Test
    fun 收藏切换收藏置顶取消收藏_最近使用去重且最多五条() {
        val air = Campus.AIRPORT
        var favs = EmptyRoomsFavorites.EMPTY
        val a = EmptyRoomsRoomRef(air, "博才楼", "203")
        val b = EmptyRoomsRoomRef(air, "博才楼", "201")
        val c = EmptyRoomsRoomRef(Campus.WUHOU, "博才楼", "203")

        favs = favs.toggleRoom(a).toggleRoom(b)
        assertEquals(listOf(b, a), favs.rooms)
        assertTrue(favs.isFavoriteRoom(air, "博才楼", "203"))
        assertFalse(favs.isFavoriteRoom(Campus.WUHOU, "博才楼", "203"))
        favs = favs.toggleRoom(a)
        assertFalse(favs.isFavoriteRoom(air, "博才楼", "203"))

        favs = favs.toggleBuilding(EmptyRoomsBuildingRef(air, "博才楼"))
        assertTrue(favs.isFavoriteBuilding(air, "博才楼"))
        assertFalse(favs.isFavoriteBuilding(Campus.WUHOU, "博才楼"))

        val recents = (1..7).map { EmptyRoomsRoomRef(air, "博才楼", "20$it") }
        recents.forEach { favs = favs.pushRecent(it) }
        assertEquals(5, favs.recents.size)
        assertEquals("207", favs.recents.first().room)
        favs = favs.pushRecent(recents[3])
        assertEquals(5, favs.recents.size)
        assertEquals(1, favs.recents.count { it.room == "204" })
        assertEquals(c, EmptyRoomsRoomRef(Campus.WUHOU, "博才楼", "203"))
    }

    @Test
    fun 偏好编解码往返_损坏回退空列表() {
        val favs = EmptyRoomsFavorites.EMPTY
            .toggleRoom(EmptyRoomsRoomRef(Campus.AIRPORT, "博才楼", "BC-203"))
            .toggleBuilding(EmptyRoomsBuildingRef(Campus.WUHOU, "博学楼"))
            .pushRecent(EmptyRoomsRoomRef(Campus.AIRPORT, "博才楼", "BC-203"))

        val raw = EmptyRoomsPreferencesCodec.encode(favs)
        assertEquals(favs, EmptyRoomsPreferencesCodec.decode(raw))
        assertEquals(EmptyRoomsFavorites.EMPTY, EmptyRoomsPreferencesCodec.decode("{坏数据"))
        assertEquals(EmptyRoomsFavorites.EMPTY, EmptyRoomsPreferencesCodec.decode(""))
        assertEquals("", EmptyRoomsPreferencesCodec.encode(EmptyRoomsFavorites.EMPTY))
    }

    @Test
    fun 旧数据含未知校区项被丢弃而不是整体崩() {
        val raw = """{"rooms":[{"campus":"NOPE","building":"x","room":"1"},{"campus":"AIRPORT","building":"博才楼","room":"203"}],"buildings":[],"recents":[]}"""
        val decoded = EmptyRoomsPreferencesCodec.decode(raw)
        assertEquals(1, decoded.rooms.size)
        assertEquals("203", decoded.rooms.single().room)
    }

    @Test
    fun 收藏教室楼层标签从教室号推算() {
        assertEquals("2F", EmptyRoomsRoomRef(Campus.AIRPORT, "博才楼", "BC-203").floorLabel())
        assertEquals("9F", EmptyRoomsRoomRef(Campus.AIRPORT, "博才楼", "A999").floorLabel())
        assertEquals("?", EmptyRoomsRoomRef(Campus.AIRPORT, "博才楼", "301A").floorLabel())
    }
}
