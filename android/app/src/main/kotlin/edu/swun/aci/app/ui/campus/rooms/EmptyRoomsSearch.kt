package edu.swun.aci.app.ui.campus.rooms

import edu.swun.aci.campus.rooms.EmptyRoomBuilding
import edu.swun.aci.campus.rooms.EmptyRoomFloor

/**
 * 空闲教室页的纯 Kotlin 搜索、本地筛选与排序逻辑（不依赖 Android / Compose）。
 *
 * 只搜当前已加载的 board，不发网络请求。搜索规则：
 * - 归一化去掉空白 / 连字符 / 间隔点并转小写，`BC 203`、`bc-203`、`BC203` 等价；
 * - 楼栋简称先从该栋教室号前缀提取（`BX-101` → `BX`），提取不到时只用楼名，不猜；
 * - 支持楼栋（`博才楼` / `BC`）、楼层区域（`2F` / `BC 2F` / `博才楼 2F`）、教室（`203` / `BC 203`）；
 * - `?` 层不参与楼层区域搜索。
 */
fun normalizeRoomQuery(raw: String): String =
    raw.trim().lowercase().replace(Regex("[\\s\\-_·・.．,，、/\\\\]"), "")

/** 界面显示用的短教室号：去掉与楼栋简称重复的前缀（`BC-203` → `203`）；没有简称时原样返回。 */
fun shortRoomName(room: String, code: String?): String {
    val trimmed = room.trim()
    if (code.isNullOrBlank()) return trimmed
    val prefix = Regex("^" + Regex.escape(code) + "[-_\\s]?", RegexOption.IGNORE_CASE)
    val core = prefix.replace(trimmed, "")
    return core.ifBlank { trimmed }
}

/** 与 core-campus 的楼层推算同口径：取末尾三位数字的首位 + `F`；认不出归 `?`。 */
fun floorLabelOfRoom(roomName: String): String {
    val match = Regex("""(\d{3})$""").find(roomName.trim()) ?: return "?"
    return match.groupValues[1].first() + "F"
}

/** 楼栋简称：从该栋教室号前缀提取（如 `BX-101` → `BX`），提取不到返回 null，不猜。 */
object EmptyRoomsCodes {
    private val PREFIX = Regex("""^([A-Za-z]{1,6})[-_\s]?\d""")

    fun codeOf(building: EmptyRoomBuilding): String? {
        val counts = LinkedHashMap<String, Int>()
        for (floor in building.floors) {
            for (room in floor.rooms) {
                val prefix = PREFIX.find(room.trim())?.groupValues?.get(1)?.uppercase() ?: continue
                counts[prefix] = (counts[prefix] ?: 0) + 1
            }
        }
        return counts.maxByOrNull { it.value }?.key
    }
}

/** 教学楼命中的一条。 */
data class EmptyRoomsBuildingHit(
    val building: EmptyRoomBuilding,
    val code: String?,
)

/** 楼层区域命中的一条：楼层号 + 该层空教室。 */
data class EmptyRoomsRegionHit(
    val building: EmptyRoomBuilding,
    val code: String?,
    val floor: String,
    val rooms: List<String>,
)

/** 教室命中的一条；[score] 越高越靠前，100 分为完全命中（「最匹配」）。 */
data class EmptyRoomsRoomHit(
    val building: EmptyRoomBuilding,
    val code: String?,
    val floor: String,
    val room: String,
    val score: Int,
) {
    val isBest: Boolean get() = score >= SCORE_EXACT

    companion object {
        const val SCORE_EXACT = 100
    }
}

/** 搜索结果分三组：教学楼 / 楼层区域 / 教室。 */
data class EmptyRoomsSearchResult(
    val query: String,
    val buildings: List<EmptyRoomsBuildingHit>,
    val regions: List<EmptyRoomsRegionHit>,
    val rooms: List<EmptyRoomsRoomHit>,
) {
    val total: Int get() = buildings.size + regions.size + rooms.size
    val isEmpty: Boolean get() = total == 0

    /** 第一条完全命中的教室：标「最匹配」。 */
    val bestRoom: EmptyRoomsRoomHit? get() = rooms.firstOrNull()?.takeIf { it.isBest }
}

/** 搜索匹配入口：`raw` 为原始输入，空白时返回空结果。 */
fun searchEmptyRooms(buildings: List<EmptyRoomBuilding>, raw: String): EmptyRoomsSearchResult {
    val query = normalizeRoomQuery(raw)
    if (query.isEmpty()) return EmptyRoomsSearchResult(raw.trim(), emptyList(), emptyList(), emptyList())

    val buildingHits = mutableListOf<Pair<Int, EmptyRoomsBuildingHit>>()
    val regionHits = mutableListOf<EmptyRoomsRegionHit>()
    val roomHits = mutableListOf<Triple<Int, Int, EmptyRoomsRoomHit>>()

    buildings.forEachIndexed { buildingIndex, building ->
        val code = EmptyRoomsCodes.codeOf(building)
        val codeNorm = code?.lowercase()?.takeIf { it.length >= 2 }
        val nameNorm = normalizeRoomQuery(building.name)

        val containsCode = codeNorm != null && query.contains(codeNorm)
        val containsName = nameNorm.isNotEmpty() && query.contains(nameNorm)
        val fullHit = containsCode || containsName
        val partialHit = !fullHit && (
            (nameNorm.isNotEmpty() && nameNorm.contains(query)) ||
                (codeNorm != null && query.length >= 2 && codeNorm.contains(query))
            )
        val exactBuilding = query == nameNorm || (codeNorm != null && query == codeNorm)
        val residual = when {
            containsCode -> query.replaceFirst(codeNorm!!, "")
            containsName -> query.replaceFirst(nameNorm, "")
            else -> ""
        }
        val buildingScore = when {
            !(fullHit || partialHit) -> 0
            exactBuilding -> 100
            fullHit -> 80
            else -> 60
        }
        if (buildingScore > 0) {
            buildingHits.add(buildingIndex to EmptyRoomsBuildingHit(building, code))
        }

        building.floors.forEachIndexed { floorIndex, floor ->
            val floorNorm = normalizeRoomQuery(floor.label)
            if (floorNorm.isNotEmpty() && floorNorm != "?") {
                val codeFloor = codeNorm?.let { it + floorNorm }
                val nameFloor = if (nameNorm.isNotEmpty()) nameNorm + floorNorm else null
                val floorHit =
                    (fullHit && residual == floorNorm) ||
                        query == floorNorm ||
                        (codeFloor != null && (query == codeFloor ||
                            (codeFloor.startsWith(query) && query.length > codeNorm!!.length))) ||
                        (nameFloor != null && (query == nameFloor ||
                            (nameFloor.startsWith(query) && query.length > nameNorm.length))) ||
                        (fullHit && residual.isNotEmpty() && floorNorm.startsWith(residual))
                if (floorHit) {
                    regionHits.add(EmptyRoomsRegionHit(building, code, floor.label, floor.rooms))
                }
            }

            floor.rooms.forEach { room ->
                val roomNorm = normalizeRoomQuery(room)
                val core = roomCore(roomNorm, codeNorm)
                val codeRoom = codeNorm?.let { it + core }
                val nameRoom = if (nameNorm.isNotEmpty()) nameNorm + core else null
                val score = when {
                    codeRoom != null && query == codeRoom -> 100
                    nameRoom != null && query == nameRoom -> 100
                    query == core || query == roomNorm -> 100
                    fullHit && residual.isNotEmpty() && residual.all { it.isDigit() } &&
                        core.startsWith(residual) -> 80
                    !exactBuilding && !partialHit && query.length >= 2 &&
                        ((codeRoom != null && codeRoom.startsWith(query)) ||
                            (nameRoom != null && nameRoom.startsWith(query))) -> 75
                    !exactBuilding && !partialHit && query.length >= 3 &&
                        ((codeRoom != null && codeRoom.contains(query)) ||
                            (nameRoom != null && nameRoom.contains(query))) -> 60
                    query.all { it.isDigit() } && query.length >= 2 && core.endsWith(query) -> 40
                    else -> 0
                }
                if (score > 0) {
                    roomHits.add(
                        Triple(
                            buildingIndex,
                            floorIndex,
                            EmptyRoomsRoomHit(building, code, floor.label, room, score),
                        ),
                    )
                }
            }
        }
    }

    return EmptyRoomsSearchResult(
        query = raw.trim(),
        buildings = buildingHits.sortedBy { it.first }.map { it.second },
        regions = regionHits,
        rooms = roomHits
            .sortedWith(
                compareByDescending<Triple<Int, Int, EmptyRoomsRoomHit>> { it.third.score }
                    .thenBy { it.first }
                    .thenBy { it.second }
                    .thenComparator { a, b -> naturalCompareRooms(a.third.room, b.third.room) },
            )
            .map { it.third },
    )
}

private fun roomCore(normalizedRoom: String, codeNorm: String?): String {
    if (codeNorm == null) return normalizedRoom
    return if (normalizedRoom.startsWith(codeNorm) && normalizedRoom.length > codeNorm.length) {
        normalizedRoom.removePrefix(codeNorm)
    } else {
        normalizedRoom
    }
}

/** 与 core-campus 的自然序同口径：数字段按数值比，非数字段按字符串比。 */
internal fun naturalCompareRooms(a: String, b: String): Int {
    val left = Regex("""\d+|\D+""").findAll(a).map { it.value }.toList()
    val right = Regex("""\d+|\D+""").findAll(b).map { it.value }.toList()
    for (i in 0 until minOf(left.size, right.size)) {
        val x = left[i]
        val y = right[i]
        val numeric = x.all { it.isDigit() } && y.all { it.isDigit() }
        val compared = if (numeric) x.toLong().compareTo(y.toLong()) else x.compareTo(y)
        if (compared != 0) return compared
    }
    return left.size.compareTo(right.size)
}

/** 本地筛选：按教学楼 / 楼层过滤当前 board，不重载、不动缓存。 */
data class EmptyRoomsLocalFilter(
    val buildings: Set<String> = emptySet(),
    val floors: Set<String> = emptySet(),
) {
    val isActive: Boolean get() = buildings.isNotEmpty() || floors.isNotEmpty()
    val activeCount: Int get() = buildings.size + floors.size

    /** 过滤后每栋仍保留原有顺序；过滤后没有任何教室的楼栋不出现。 */
    fun apply(source: List<EmptyRoomBuilding>): List<EmptyRoomBuilding> {
        if (!isActive) return source
        return source.mapNotNull { building ->
            if (buildings.isNotEmpty() && building.name !in buildings) return@mapNotNull null
            val kept = if (floors.isEmpty()) building.floors else building.floors.filter { it.label in floors }
            if (kept.isEmpty()) null else building.copy(floors = kept)
        }
    }

    companion object {
        /** 当前 board 里可选的楼层标签（去重、保持出现顺序，不含 `?`）。 */
        fun floorOptions(source: List<EmptyRoomBuilding>): List<String> {
            val out = LinkedHashSet<String>()
            for (building in source) {
                for (floor in building.floors) {
                    if (floor.label != "?") out.add(floor.label)
                }
            }
            return out.toList()
        }
    }
}

/**
 * 把本地筛选应用到已呈现的 Content 上。
 *
 * 返回 null 表示筛选后 0 间：与「当前节次 0 间」（[EmptyRoomsView.Empty]）是不同的空态。
 */
fun EmptyRoomsLocalFilter.reduceContent(content: EmptyRoomsView.Content): EmptyRoomsView.Content? {
    if (!isActive) return content
    val kept = apply(content.buildings)
    val total = kept.sumOf { it.roomCount }
    if (total == 0) return null
    return content.copy(total = total, buildings = kept)
}

/** 首页楼栋宫格的顺序：已收藏整栋教学楼置顶，其余保持 board 原顺序。 */
fun orderBuildingsForHome(
    buildings: List<EmptyRoomBuilding>,
    favoriteBuildings: Set<String>,
): List<EmptyRoomBuilding> =
    buildings.sortedWith(compareBy { if (it.name in favoriteBuildings) 0 else 1 })

/** 在当前 board 里找一间教室所在的楼层；找不到返回 null（收藏教室此节次不空）。 */
fun findRoomFloor(board: List<EmptyRoomBuilding>, building: String, room: String): String? =
    board.firstOrNull { it.name == building }?.floors?.firstOrNull { room in it.rooms }?.label

/** 在楼层列表里按标签找楼层；找不到返回第一层（空楼栋返回 null）。 */
fun pickLocateFloor(floors: List<EmptyRoomFloor>, preferred: String?): String? =
    floors.firstOrNull { it.label == preferred }?.label ?: floors.firstOrNull()?.label
