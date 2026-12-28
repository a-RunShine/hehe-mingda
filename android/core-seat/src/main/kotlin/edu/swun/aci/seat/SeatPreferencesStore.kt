package edu.swun.aci.seat

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 座位偏好的原始键值存储端口：生产用独立 SharedPreferences 文件，测试用内存实现。 */
interface SeatPreferencesPort {
    /** 返回原始 JSON；null 表示从未保存过（缺失），空串表示存了空内容（损坏）。 */
    fun readRaw(): String?
    fun writeRaw(raw: String)
    fun clear()
}

/** 偏好加载结果：严格区分「缺失」与「损坏」。 */
sealed interface SeatPreferencesLoad {
    /** 有合法的已保存偏好。 */
    data class Loaded(val preferences: SeatPreferences) : SeatPreferencesLoad

    /** 从未保存过：使用默认偏好，不是错误。 */
    data object Missing : SeatPreferencesLoad

    /** 文件存在但无法解析 / 校验失败：显式报错，不静默回退默认值。 */
    data class Corrupt(val reason: String) : SeatPreferencesLoad
}

sealed interface SeatPreferencesSaveResult {
    data object Saved : SeatPreferencesSaveResult
    data class Rejected(val errors: List<SeatPreferenceError>) : SeatPreferencesSaveResult
}

/**
 * 座位偏好编解码（模块内部实现）。
 *
 * 存储与 SignerConfig / DataStore 主配置完全分开；schema 版本显式写入，
 * 缺失（null）与损坏（空串 / 坏 JSON / 越界值 / 不支持的版本）走不同结果。
 */
internal object SeatPreferencesCodec {

    /** 当前写入版本：2 = 五区全局候选；3+ 不接受。1 = 旧南馆 2F-B 单区，读取时迁移。 */
    const val SCHEMA_VERSION: Int = 2
    const val LEGACY_SCHEMA_VERSION: Int = 1

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Serializable
    private data class CandidateDto(
        val roomId: Int,
        val seatNum: String,
    )

    @Serializable
    private data class SeatPreferencesDto(
        val schemaVersion: Int,
        val enabled: Boolean = false,
        val roomId: Int = SeatRules.FIRST_ROOM_ID,
        val roomName: String = SeatRules.FIRST_ROOM_NAME,
        val candidateSeats: List<String> = emptyList(),
        val studyStartMinute: Int = 8 * 60,
        val studyEndMinute: Int = 18 * 60,
        val candidates: List<CandidateDto>? = null,
    )

    fun decode(raw: String?): SeatPreferencesLoad {
        if (raw == null) return SeatPreferencesLoad.Missing
        if (raw.isBlank()) return SeatPreferencesLoad.Corrupt("偏好文件为空")
        val dto = try {
            json.decodeFromString<SeatPreferencesDto>(raw)
        } catch (_: Exception) {
            return SeatPreferencesLoad.Corrupt("偏好文件损坏，无法解析")
        }
        if (dto.schemaVersion != SCHEMA_VERSION && dto.schemaVersion != LEGACY_SCHEMA_VERSION) {
            return SeatPreferencesLoad.Corrupt("不支持的偏好版本：${dto.schemaVersion}")
        }
        if (dto.roomId <= 0 || dto.roomName.isBlank()) {
            return SeatPreferencesLoad.Corrupt("阅览室信息无效")
        }
        if (dto.candidateSeats.any { !SeatNumbers.isValid(it) }) {
            return SeatPreferencesLoad.Corrupt("候选座位号无效")
        }
        if (dto.candidateSeats.size != dto.candidateSeats.toSet().size) {
            return SeatPreferencesLoad.Corrupt("候选座位号重复")
        }
        val periodErrors = SeatPreferencesValidator.validateStudyPeriod(
            dto.studyStartMinute,
            dto.studyEndMinute,
        )
        if (periodErrors.isNotEmpty()) {
            return SeatPreferencesLoad.Corrupt("学习时段无效：" + periodErrors.joinToString("；") { it.message })
        }
        val period = StudyPeriod.ofOrNull(dto.studyStartMinute, dto.studyEndMinute)
            ?: return SeatPreferencesLoad.Corrupt("学习时段无效")

        val globalCandidates: List<SeatKey>
        if (dto.candidates != null) {
            val parsed = mutableListOf<SeatKey>()
            val seen = mutableSetOf<SeatKey>()
            for (item in dto.candidates) {
                val area = SeatAreas.byRoomIdOrNull(item.roomId)
                    ?: return SeatPreferencesLoad.Corrupt("候选座位区域无效：${item.roomId}")
                if (!SeatNumbers.isValidFor(area, item.seatNum)) {
                    return SeatPreferencesLoad.Corrupt("候选座位号无效：${item.seatNum}")
                }
                val key = SeatKey(item.roomId, item.seatNum)
                if (!seen.add(key)) return SeatPreferencesLoad.Corrupt("候选座位重复")
                parsed += key
            }
            globalCandidates = parsed
        } else if (dto.schemaVersion == LEGACY_SCHEMA_VERSION) {
            // 迁移旧南馆 2F-B 偏好：按原顺序映射成全局候选，座位号与顺位不变。
            val area = SeatAreas.byRoomIdOrNull(dto.roomId)
                ?: return SeatPreferencesLoad.Corrupt("阅览室信息无效")
            globalCandidates = dto.candidateSeats.map { seat ->
                if (!SeatNumbers.isValidFor(area, seat)) {
                    return SeatPreferencesLoad.Corrupt("候选座位号无效")
                }
                SeatKey(dto.roomId, seat)
            }
        } else {
            globalCandidates = emptyList()
        }

        return SeatPreferencesLoad.Loaded(
            SeatPreferences(
                enabled = dto.enabled,
                room = SeatRoom(dto.roomId, dto.roomName),
                candidateSeats = dto.candidateSeats,
                studyPeriod = period,
                candidates = globalCandidates,
            ),
        )
    }

    fun encode(preferences: SeatPreferences): String {
        val period = preferences.studyPeriod ?: StudyPeriod.DEFAULT
        return json.encodeToString(
            SeatPreferencesDto(
                schemaVersion = SCHEMA_VERSION,
                enabled = preferences.enabled,
                roomId = preferences.room.id,
                roomName = preferences.room.name,
                candidateSeats = preferences.candidateSeats,
                studyStartMinute = period.startMinute,
                studyEndMinute = period.endMinute,
                candidates = preferences.candidates.takeIf { it.isNotEmpty() }?.map {
                    CandidateDto(roomId = it.roomId, seatNum = it.seatNum)
                },
            ),
        )
    }
}

/** 偏好存储的模块内部实现；外部只通过 [SeatDesk] 读写。 */
internal class SeatPreferencesStore(private val port: SeatPreferencesPort) {

    fun load(): SeatPreferencesLoad = SeatPreferencesCodec.decode(port.readRaw())

    fun save(preferences: SeatPreferences): SeatPreferencesSaveResult {
        val errors = SeatPreferencesValidator.validate(preferences, requireCandidates = false)
        if (errors.isNotEmpty()) return SeatPreferencesSaveResult.Rejected(errors)
        port.writeRaw(SeatPreferencesCodec.encode(preferences))
        return SeatPreferencesSaveResult.Saved
    }

    /** 用户显式重置损坏的偏好：只清这一个文件。 */
    fun reset() {
        port.clear()
    }
}
