package edu.swun.aci.app.data

import android.content.Context
import edu.swun.aci.campus.rooms.CachedEmptyRoomBoard
import edu.swun.aci.campus.rooms.Campus
import edu.swun.aci.campus.rooms.EmptyRoomBoard
import edu.swun.aci.campus.rooms.EmptyRoomBuilding
import edu.swun.aci.campus.rooms.EmptyRoomCache
import edu.swun.aci.campus.rooms.EmptyRoomFloor
import edu.swun.aci.campus.rooms.EmptyRoomKey
import edu.swun.aci.campus.rooms.SlotRange
import java.io.File
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 持久化空闲教室缓存（#365）：按 `(校区, 日期, 节次)` 分文件落盘，
 * App 重启后 TTL 内直接命中，不重新打 JWXT 接口；损坏文件返回 null 不崩溃。
 */
class FileEmptyRoomCache(
    private val cacheDir: File,
) : EmptyRoomCache {

    constructor(context: Context) : this(File(context.filesDir, "empty-rooms-cache"))

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = false }

    @Serializable
    private data class FloorDto(
        val label: String,
        val rooms: List<String>,
    )

    @Serializable
    private data class BuildingDto(
        val name: String,
        val area: String,
        val floors: List<FloorDto>,
    )

    @Serializable
    private data class CacheEntryDto(
        val campus: String,
        val dateIso: String,
        val slotFirst: Int,
        val slotLast: Int,
        val storedAtEpochMillis: Long,
        val buildings: List<BuildingDto>,
    )

    override fun read(key: EmptyRoomKey): CachedEmptyRoomBoard? = synchronized(lock) {
        val file = fileFor(key)
        if (!file.isFile) return null
        return try {
            val dto = json.decodeFromString<CacheEntryDto>(file.readText(Charsets.UTF_8))
            val campus = Campus.valueOf(dto.campus)
            val date = LocalDate.parse(dto.dateIso)
            val slot = SlotRange(dto.slotFirst, dto.slotLast)
            if (campus != key.campus || date != key.date || slot != key.slot) return null
            val board = EmptyRoomBoard(
                campus = campus,
                date = date,
                slot = slot,
                buildings = dto.buildings.map { b ->
                    EmptyRoomBuilding(
                        name = b.name,
                        area = b.area,
                        floors = b.floors.map { f -> EmptyRoomFloor(f.label, f.rooms) },
                    )
                },
            )
            CachedEmptyRoomBoard(board = board, storedAt = Instant.ofEpochMilli(dto.storedAtEpochMillis))
        } catch (_: Exception) {
            null
        }
    }

    override fun write(key: EmptyRoomKey, board: EmptyRoomBoard, at: Instant) = synchronized(lock) {
        if (!cacheDir.exists()) {
            cacheDir.mkdirs()
        }
        val dto = CacheEntryDto(
            campus = key.campus.name,
            dateIso = key.date.toString(),
            slotFirst = key.slot.first,
            slotLast = key.slot.last,
            storedAtEpochMillis = at.toEpochMilli(),
            buildings = board.buildings.map { b ->
                BuildingDto(
                    name = b.name,
                    area = b.area,
                    floors = b.floors.map { f -> FloorDto(f.label, f.rooms) },
                )
            },
        )
        val target = fileFor(key)
        val tmp = File(cacheDir, target.name + ".tmp")
        tmp.writeText(json.encodeToString(dto), Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
            tmp.delete()
        }
    }

    private fun fileFor(key: EmptyRoomKey): File {
        val name = "${key.campus.name}_${key.date}_${key.slot.first}_${key.slot.last}.json"
        return File(cacheDir, name)
    }
}
