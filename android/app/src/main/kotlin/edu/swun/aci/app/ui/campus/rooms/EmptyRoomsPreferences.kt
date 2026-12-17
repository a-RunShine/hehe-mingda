package edu.swun.aci.app.ui.campus.rooms

import edu.swun.aci.app.ui.app.UiPreferences
import edu.swun.aci.campus.rooms.Campus
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 一间收藏 / 最近使用的教室。带校区，避免不同校区同名楼同号教室互相串。 */
@Serializable
data class EmptyRoomsRoomRef(
    val campus: Campus,
    val building: String,
    val room: String,
) {
    /** 该教室所在楼层由图位推算的标签；未知时为空。收藏卡与定位用它。 */
    fun floorLabel(): String = floorLabelOfRoom(room)
}

/** 整栋收藏教学楼。 */
@Serializable
data class EmptyRoomsBuildingRef(
    val campus: Campus,
    val building: String,
)

/** 空闲教室的收藏与最近使用（设备偏好；退出登录 / 换号保留）。 */
data class EmptyRoomsFavorites(
    val rooms: List<EmptyRoomsRoomRef> = emptyList(),
    val buildings: List<EmptyRoomsBuildingRef> = emptyList(),
    val recents: List<EmptyRoomsRoomRef> = emptyList(),
) {
    fun isFavoriteRoom(campus: Campus, building: String, room: String): Boolean =
        rooms.any { it.campus == campus && it.building == building && it.room == room }

    fun isFavoriteBuilding(campus: Campus, building: String): Boolean =
        buildings.any { it.campus == campus && it.building == building }

    /** 收藏教室 / 教学楼切换；新收藏排在最前。 */
    fun toggleRoom(ref: EmptyRoomsRoomRef): EmptyRoomsFavorites {
        val exists = rooms.any { it == ref }
        return copy(rooms = if (exists) rooms.filter { it != ref } else listOf(ref) + rooms)
    }

    fun toggleBuilding(ref: EmptyRoomsBuildingRef): EmptyRoomsFavorites {
        val exists = buildings.any { it == ref }
        return copy(buildings = if (exists) buildings.filter { it != ref } else listOf(ref) + buildings)
    }

    /** 最近使用：去重后放在最前，最多 [RECENT_LIMIT] 条。 */
    fun pushRecent(ref: EmptyRoomsRoomRef): EmptyRoomsFavorites =
        copy(recents = (listOf(ref) + recents.filter { it != ref }).take(RECENT_LIMIT))

    companion object {
        const val RECENT_LIMIT: Int = 5
        val EMPTY: EmptyRoomsFavorites = EmptyRoomsFavorites()
    }
}

/**
 * 收藏偏好的 JSON 编解码（纯 Kotlin，JVM 单测直接断言）。
 *
 * 编码失败或数据损坏时回退空列表：收藏丢了最多少几个快捷入口，不能让页面崩。
 */
object EmptyRoomsPreferencesCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Serializable
    private data class RoomDto(val campus: String, val building: String, val room: String)

    @Serializable
    private data class BuildingDto(val campus: String, val building: String)

    @Serializable
    private data class FavoritesDto(
        val rooms: List<RoomDto> = emptyList(),
        val buildings: List<BuildingDto> = emptyList(),
        val recents: List<RoomDto> = emptyList(),
    )

    fun decode(raw: String): EmptyRoomsFavorites {
        if (raw.isBlank()) return EmptyRoomsFavorites.EMPTY
        return try {
            val dto = json.decodeFromString<FavoritesDto>(raw)
            EmptyRoomsFavorites(
                rooms = dto.rooms.mapNotNull(::toRoomRef).distinct(),
                buildings = dto.buildings.mapNotNull(::toBuildingRef).distinct(),
                recents = dto.recents.mapNotNull(::toRoomRef).distinct().take(EmptyRoomsFavorites.RECENT_LIMIT),
            )
        } catch (_: Exception) {
            EmptyRoomsFavorites.EMPTY
        }
    }

    fun encode(value: EmptyRoomsFavorites): String {
        if (value.rooms.isEmpty() && value.buildings.isEmpty() && value.recents.isEmpty()) return ""
        return try {
            json.encodeToString(
                FavoritesDto(
                    rooms = value.rooms.map { RoomDto(it.campus.name, it.building, it.room) },
                    buildings = value.buildings.map { BuildingDto(it.campus.name, it.building) },
                    recents = value.recents.take(EmptyRoomsFavorites.RECENT_LIMIT)
                        .map { RoomDto(it.campus.name, it.building, it.room) },
                ),
            )
        } catch (_: Exception) {
            ""
        }
    }

    private fun toRoomRef(dto: RoomDto): EmptyRoomsRoomRef? {
        val campus = dto.campus.toCampusOrNull() ?: return null
        if (dto.building.isBlank() || dto.room.isBlank()) return null
        return EmptyRoomsRoomRef(campus, dto.building, dto.room)
    }

    private fun toBuildingRef(dto: BuildingDto): EmptyRoomsBuildingRef? {
        val campus = dto.campus.toCampusOrNull() ?: return null
        if (dto.building.isBlank()) return null
        return EmptyRoomsBuildingRef(campus, dto.building)
    }

    private fun String.toCampusOrNull(): Campus? =
        Campus.entries.firstOrNull { it.name.equals(this, ignoreCase = true) }
}

/**
 * 收藏偏好的薄封装：读写 [UiPreferences] 的 JSON 字符串。
 *
 * 数据是设备偏好，退出登录 / 换号时不清（`clearIdentity` 不碰这个键）。
 */
class EmptyRoomsFavoriteStore(private val prefs: UiPreferences) {

    fun load(): EmptyRoomsFavorites =
        EmptyRoomsPreferencesCodec.decode(prefs.emptyRoomsFavorites)

    fun save(value: EmptyRoomsFavorites) {
        prefs.emptyRoomsFavorites = EmptyRoomsPreferencesCodec.encode(value)
    }
}
