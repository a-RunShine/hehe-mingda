package edu.swun.aci.app.data

import edu.swun.aci.signer.BuildingRegistry
import edu.swun.aci.signer.CampusMap
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.DailyEvent
import edu.swun.aci.signer.DailyScheduleSnapshot
import edu.swun.aci.signer.FallbackRule
import edu.swun.aci.signer.LocationBinding
import edu.swun.aci.signer.LocationBindingKind
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.RoomRegistry
import edu.swun.aci.signer.RoomRule
import edu.swun.aci.signer.SignCoordinates
import edu.swun.aci.signer.SignFailure
import edu.swun.aci.signer.SignFailureReason
import edu.swun.aci.signer.SignFailureSource
import edu.swun.aci.signer.SignFailureStatus
import edu.swun.aci.signer.SignRecord
import edu.swun.aci.signer.SignerConfig
import edu.swun.aci.signer.SpanCourse
import edu.swun.aci.signer.WindowSpan
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 落盘 DTO 与领域模型的**唯一**映射层。
 *
 * 为什么另起一套 DTO 而不是给 `core-signer` 的模型加 `@Serializable`：
 * 领域模型是为判定服务的（sealed 教室、`LocalDateTime` 窗口），JSON 形态是为演进服务的；
 * 两者绑在一起后，任何一次字段改名都会同时打破判定契约与已落盘数据。
 */
@Serializable
internal sealed class RoomRuleDto {

    /** 教室名（v4 迁移按它对齐确认清单，所以提到基类上）。 */
    abstract val jasmc: String

    abstract fun toDomain(): RoomRule

    @Serializable
    @SerialName("configured")
    internal data class Configured(
        override val jasmc: String,
        val jasdm: String,
        val latitude: Double,
        val longitude: Double,
        val accuracy: Int,
        val verified: Boolean,
    ) : RoomRuleDto() {
        override fun toDomain(): RoomRule = RoomRule.Configured(
            jasmc = jasmc,
            jasdm = jasdm,
            latitude = latitude,
            longitude = longitude,
            accuracy = accuracy,
            verified = verified,
        )
    }

    @Serializable
    @SerialName("pending")
    internal data class Pending(
        override val jasmc: String,
    ) : RoomRuleDto() {
        override fun toDomain(): RoomRule = RoomRule.Pending(jasmc = jasmc)
    }

    internal companion object {
        fun from(rule: RoomRule): RoomRuleDto = when (rule) {
            is RoomRule.Configured -> Configured(
                jasmc = rule.jasmc,
                jasdm = rule.jasdm,
                latitude = rule.latitude,
                longitude = rule.longitude,
                accuracy = rule.accuracy,
                verified = rule.verified,
            )
            is RoomRule.Pending -> Pending(jasmc = rule.jasmc)
        }
    }
}

/**
 * v1/v2 的片区落盘形态（**只读**，#98 之后不再写出）。
 *
 * 老设备 signer-config.json 里确实是这个形状；删掉它等于把一次升级变成一次清数据 ——
 * 所以类型留着，能**读出来**。但它的数值不再参与任何判定：坐标不进教室表（见上文
 * 「旧片区表 -> 教室表：已废弃」），匹配前缀也不再是定位手段。
 */
@Serializable
internal sealed class LegacyRegionRuleDto {

    @Serializable
    @SerialName("configured")
    internal data class Configured(
        val id: String,
        val name: String,
        val match: List<String>,
        val latitude: Double,
        val longitude: Double,
        val accuracy: Int,
        val verified: Boolean,
    ) : LegacyRegionRuleDto()

    @Serializable
    @SerialName("pending")
    internal data class Pending(
        val id: String,
        val name: String,
        val match: List<String>,
    ) : LegacyRegionRuleDto()
}

/*
 * 旧片区表 -> 教室表：**已废弃**（2026-12-01）。
 *
 * 曾经这里按最长前缀把旧片区坐标展开到内置的 25 间教室。内置表删除后，这条展开路径
 * 连输入都没有了：片区就 4 个点、且与楼体相差 57~327m。现在迁移一律产出空教室表，
 * 让用户同步课表后在地图上逐间点。老 DTO 仍保留（下面 [LegacyRegionRuleDto]），
 * 只为把老文件**读出来**，不是为了让它的数值继续生效。
 */

/** 手动绑定粒度的落盘枚举。未知值（例如 `FUZZY`）必须让严格解码失败，不能当成空规则。 */
@Serializable
internal enum class StoredLocationBindingKind {
    PREFIX,
    EXACT_NAME,
    BUILDING,
}

/**
 * 一条手动绑定的落盘形态（v7 引入，v8 起坐标统一为地图原始点）。
 *
 * 每个字段都没有默认值：当前版本缺 `manualBindings` 或缺其中任一字段，都是损坏，不是空绑定。
 *
 * v7 的 `manualBindings` 坐标来自已发布版本的地图选点，通常是「地图标注点纠偏一次」的值；
 * v6 及更早没有这个字段，坐标是迁移时从已确认单间收进来的。v8 读盘时经
 * [restoreStoredDatum] 还原能精确识别的标注点纠偏值。用户自选点、已经是原始点的值，
 * 以及 v0.1.x 里被 `interpretStoredRoom` 二次纠偏过的预发布点，都原样保留。
 */
@Serializable
internal data class LocationBindingDto(
    val kind: StoredLocationBindingKind,
    val key: String,
    val buildingName: String,
    val latitude: Double,
    val longitude: Double,
    val accuracy: Int,
    val verified: Boolean,
) {
    /**
     * 把旧版本落盘的坐标还原到地图原始基准（#188）。
     *
     * 只有能精确识别为「某个标注点纠偏一次」的值才会被改写；其它坐标逐位保留。
     * 幂等，可以安全地在每次读盘时调用。
     */
    fun restoreStoredDatum(): LocationBindingDto {
        val restored = CampusMap.restoreStoredPick(SignCoordinates(latitude, longitude, accuracy))
        if (restored.latitude == latitude && restored.longitude == longitude) return this
        return copy(latitude = restored.latitude, longitude = restored.longitude)
    }

    fun toDomain(): LocationBinding = LocationBinding(
        kind = when (kind) {
            StoredLocationBindingKind.PREFIX -> LocationBindingKind.PREFIX
            StoredLocationBindingKind.EXACT_NAME -> LocationBindingKind.EXACT_NAME
            StoredLocationBindingKind.BUILDING -> LocationBindingKind.BUILDING
        },
        key = key,
        buildingName = buildingName,
        latitude = latitude,
        longitude = longitude,
        accuracy = accuracy,
        verified = verified,
    )

    internal companion object {
        fun from(binding: LocationBinding): LocationBindingDto = LocationBindingDto(
            kind = when (binding.kind) {
                LocationBindingKind.PREFIX -> StoredLocationBindingKind.PREFIX
                LocationBindingKind.EXACT_NAME -> StoredLocationBindingKind.EXACT_NAME
                LocationBindingKind.BUILDING -> StoredLocationBindingKind.BUILDING
            },
            key = binding.key,
            buildingName = binding.buildingName,
            latitude = binding.latitude,
            longitude = binding.longitude,
            accuracy = binding.accuracy,
            verified = binding.verified,
        )
    }
}

/** 兜底坐标的落盘形态。 */
@Serializable
internal data class FallbackRuleDto(
    val enabled: Boolean,
    val latitude: Double,
    val longitude: Double,
    val accuracy: Int,
) {
    fun toDomain(): FallbackRule = FallbackRule(
        enabled = enabled,
        latitude = latitude,
        longitude = longitude,
        accuracy = accuracy,
    )

    internal companion object {
        fun from(rule: FallbackRule): FallbackRuleDto = FallbackRuleDto(
            enabled = rule.enabled,
            latitude = rule.latitude,
            longitude = rule.longitude,
            accuracy = rule.accuracy,
        )
    }
}

/**
 * `SignerConfig` 的落盘形态。
 *
 * 每个字段都**没有默认值**：键缺失必须当损坏处理。给了默认值以后，一个被截断的
 * 配置文件会安静地变成「空教室 + 默认白名单」，正好是标准第 3 条要拦的形态。
 */
@Serializable
internal data class SignerConfigDto(
    val rooms: List<RoomRuleDto>,
    val fallback: FallbackRuleDto,
    val acceptTypes: List<String>,
    val beforeMinutes: Int,
    val afterMinutes: Int,
    val wakeLeadMinutes: Int,
    val mergeGapMinutes: Int,
    val pollIntervalMillis: Long,
    val pollJitterMillis: Long,
    val morningSyncLocalTime: String,
    val silentWhenNoClass: Boolean,
    val autoReloginEnabled: Boolean,
    val maxSignRetries: Int,
    val allowFallback: Boolean,
    /** 用户已确认位置的教室名（v4 新增）。空列表 = 一间都没确认，全部拒签。 */
    val confirmedRooms: List<String>,
    /** v6：「只在有课时运行」。缺字段按损坏处理（下面有显式迁移补默认）。 */
    val onlyClass: Boolean,
    /** v6：「签上后通知我」。 */
    val notifyOnResult: Boolean,
    /** v7：非内置地点的手动绑定。缺字段按损坏处理，不能静默补空列表。 */
    val manualBindings: List<LocationBindingDto>,
) {
    fun toDomain(): SignerConfig = SignerConfig(
        rooms = rooms.map { it.toDomain() },
        fallback = fallback.toDomain(),
        acceptTypes = acceptTypes.toSet(),
        beforeMinutes = beforeMinutes,
        afterMinutes = afterMinutes,
        wakeLeadMinutes = wakeLeadMinutes,
        mergeGapMinutes = mergeGapMinutes,
        pollIntervalMillis = pollIntervalMillis,
        pollJitterMillis = pollJitterMillis,
        morningSyncLocalTime = morningSyncLocalTime,
        silentWhenNoClass = silentWhenNoClass,
        onlyClass = onlyClass,
        notifyOnResult = notifyOnResult,
        autoReloginEnabled = autoReloginEnabled,
        maxSignRetries = maxSignRetries,
        allowFallback = allowFallback,
        confirmedRooms = confirmedRooms.toSet(),
        manualBindings = manualBindings.map { it.toDomain() },
    )

    /**
     * 把 v6 及更早的单间表收口成手动绑定（#161）。
     *
     * 已确认、且不属于内置 15 栋的 [RoomRuleDto.Configured] 变成 EXACT_NAME，
     * 键是规范化原名，不放大成前缀。未确认的单间、Pending、以及内置 15 栋的历史覆盖都丢掉。
     * [dropDeprecatedRegionDefaults] 只给 v4：坐标恰好等于四个旧片区默认点的条目先剔除，
     * 即使用户确认过也不留。
     */
    fun migrateConfirmedRoomsToManualBindings(dropDeprecatedRegionDefaults: Boolean): SignerConfigDto {
        val confirmed = confirmedRooms.map { RoomRegistry.normalizeKey(it) }.filter { it.isNotEmpty() }.toSet()
        val bindings = ArrayList<LocationBindingDto>()
        val seen = HashSet<String>()
        for (room in rooms) {
            if (room !is RoomRuleDto.Configured) continue
            if (
                dropDeprecatedRegionDefaults &&
                RoomRegistry.matchesDeprecatedRegionDefault(room.latitude, room.longitude)
            ) {
                continue
            }
            val confirmKey = RoomRegistry.normalizeKey(room.jasmc)
            if (confirmKey.isEmpty() || confirmKey !in confirmed) continue
            if (BuildingRegistry.match(room.jasmc) != null) continue
            val normalized = BuildingRegistry.normalizeName(room.jasmc)
            if (normalized.isEmpty() || !seen.add(normalized)) continue
            bindings.add(
                LocationBindingDto(
                    kind = StoredLocationBindingKind.EXACT_NAME,
                    key = normalized,
                    buildingName = room.jasmc.trim(),
                    latitude = room.latitude,
                    longitude = room.longitude,
                    accuracy = room.accuracy,
                    verified = room.verified,
                ),
            )
        }
        return copy(
            rooms = emptyList(),
            confirmedRooms = emptyList(),
            manualBindings = bindings,
        )
    }

    /**
     * #188：把所有手动绑定的坐标从旧版「纠偏后」基准还原成地图原始点。
     *
     * 只还原能精确识别出来的旧纠偏值；用户自选点与已经是原始点的值逐位保留。
     * 幂等：v8 及之后再次读盘不会继续改写。
     */
    fun restoreStoredDatumInBindings(): SignerConfigDto =
        copy(manualBindings = manualBindings.map { it.restoreStoredDatum() })

    internal companion object {
        fun from(config: SignerConfig): SignerConfigDto = SignerConfigDto(
            rooms = config.rooms.map { RoomRuleDto.from(it) },
            fallback = FallbackRuleDto.from(config.fallback),
            acceptTypes = config.acceptTypes.toList(),
            beforeMinutes = config.beforeMinutes,
            afterMinutes = config.afterMinutes,
            wakeLeadMinutes = config.wakeLeadMinutes,
            mergeGapMinutes = config.mergeGapMinutes,
            pollIntervalMillis = config.pollIntervalMillis,
            pollJitterMillis = config.pollJitterMillis,
            morningSyncLocalTime = config.morningSyncLocalTime,
            silentWhenNoClass = config.silentWhenNoClass,
            onlyClass = config.onlyClass,
            notifyOnResult = config.notifyOnResult,
            autoReloginEnabled = config.autoReloginEnabled,
            maxSignRetries = config.maxSignRetries,
            allowFallback = config.allowFallback,
            confirmedRooms = config.confirmedRooms.sorted(),
            manualBindings = config.manualBindings.map { LocationBindingDto.from(it) },
        )
    }
}

/**
 * v5 的配置本体（**只读**）：字段与 v6 完全相同，只是没有 `onlyClass` / `notifyOnResult`。
 *
 * 这两个开关是「我的 › 自动值守」原型里那 8 项的第 2、4 项，v5 之前根本没有落点，
 * 迁移时补 `true`（= 保持升级前行为：无课按 silentWhenNoClass 静默、签到结果照常通知）。
 */
@Serializable
internal data class LegacySignerConfigDtoV5(
    val rooms: List<RoomRuleDto>,
    val fallback: FallbackRuleDto,
    val acceptTypes: List<String>,
    val beforeMinutes: Int,
    val afterMinutes: Int,
    val wakeLeadMinutes: Int,
    val mergeGapMinutes: Int,
    val pollIntervalMillis: Long,
    val pollJitterMillis: Long,
    val morningSyncLocalTime: String,
    val silentWhenNoClass: Boolean,
    val autoReloginEnabled: Boolean,
    val maxSignRetries: Int,
    val allowFallback: Boolean,
    val confirmedRooms: List<String>,
) {
    fun toCurrent(): SignerConfigDto = SignerConfigDto(
        rooms = rooms,
        fallback = fallback,
        acceptTypes = acceptTypes,
        beforeMinutes = beforeMinutes,
        afterMinutes = afterMinutes,
        wakeLeadMinutes = wakeLeadMinutes,
        mergeGapMinutes = mergeGapMinutes,
        pollIntervalMillis = pollIntervalMillis,
        pollJitterMillis = pollJitterMillis,
        morningSyncLocalTime = morningSyncLocalTime,
        silentWhenNoClass = silentWhenNoClass,
        onlyClass = true,
        notifyOnResult = true,
        autoReloginEnabled = autoReloginEnabled,
        maxSignRetries = maxSignRetries,
        allowFallback = allowFallback,
        confirmedRooms = confirmedRooms,
        manualBindings = emptyList(),
    )
}

/**
 * v1/v2 的配置本体（**只读**）：与 [SignerConfigDto] 唯一的差别是 `regions` 而不是 `rooms`。
 * 其余字段逐个保留、同样没有默认值 —— 老文件被截断仍必须在迁移前就炸。
 */
@Serializable
internal data class LegacySignerConfigDto(
    val regions: List<LegacyRegionRuleDto>,
    val fallback: FallbackRuleDto,
    val acceptTypes: List<String>,
    val beforeMinutes: Int,
    val afterMinutes: Int,
    val wakeLeadMinutes: Int,
    val mergeGapMinutes: Int,
    val pollIntervalMillis: Long,
    val pollJitterMillis: Long,
    val morningSyncLocalTime: String,
    val silentWhenNoClass: Boolean,
    val autoReloginEnabled: Boolean,
    val maxSignRetries: Int,
    val allowFallback: Boolean,
) {
    /** 片区展开成教室，其它偏好逐字保留；确认清单一律为空（老文件里没有这个概念）。 */
    fun toCurrent(): SignerConfigDto = SignerConfigDto(
        // 旧片区坐标一律不带走（2026-12-01）：内置教室表已删除，片区那 4 个点与真实楼体
        // 相差 57~327m，继承下来等于把已知错误的坐标包装成「已有位置」。
        // 升级后教室表为空，用户同步课表后在图上逐间点一次。
        rooms = emptyList(),
        fallback = fallback,
        acceptTypes = acceptTypes,
        beforeMinutes = beforeMinutes,
        afterMinutes = afterMinutes,
        wakeLeadMinutes = wakeLeadMinutes,
        mergeGapMinutes = mergeGapMinutes,
        pollIntervalMillis = pollIntervalMillis,
        pollJitterMillis = pollJitterMillis,
        morningSyncLocalTime = morningSyncLocalTime,
        silentWhenNoClass = silentWhenNoClass,
        onlyClass = true,
        notifyOnResult = true,
        autoReloginEnabled = autoReloginEnabled,
        maxSignRetries = maxSignRetries,
        allowFallback = allowFallback,
        confirmedRooms = emptyList(),
        manualBindings = emptyList(),
    )
}

/**
 * v3 的配置本体（**只读**）：教室表已经有了，但还没有「确认位置」这件事。
 *
 * 与 [SignerConfigDto] 唯一的差别是没有 `confirmedRooms`。同样每个字段都没有默认值。
 */
@Serializable
internal data class LegacySignerConfigDtoV3(
    val rooms: List<RoomRuleDto>,
    val fallback: FallbackRuleDto,
    val acceptTypes: List<String>,
    val beforeMinutes: Int,
    val afterMinutes: Int,
    val wakeLeadMinutes: Int,
    val mergeGapMinutes: Int,
    val pollIntervalMillis: Long,
    val pollJitterMillis: Long,
    val morningSyncLocalTime: String,
    val silentWhenNoClass: Boolean,
    val autoReloginEnabled: Boolean,
    val maxSignRetries: Int,
    val allowFallback: Boolean,
) {
    /**
     * 教室表清空，**确认清单置空**，其它偏好原样带走。
     *
     * v3 时代的教室表就是内置那 25 间（坐标是旧片区的点，偏 57~327m）。内置表删掉后
     * 这些条目没有保留价值：留着它们，用户会在清单里看到一批「有坐标」的教室，
     * 而那些坐标本来就不对。升级后同步课表 -> 图中逐间点选，是唯一干净的路径。
     */
    fun toCurrent(): SignerConfigDto = SignerConfigDto(
        rooms = emptyList(),
        fallback = fallback,
        acceptTypes = acceptTypes,
        beforeMinutes = beforeMinutes,
        afterMinutes = afterMinutes,
        wakeLeadMinutes = wakeLeadMinutes,
        mergeGapMinutes = mergeGapMinutes,
        pollIntervalMillis = pollIntervalMillis,
        pollJitterMillis = pollJitterMillis,
        morningSyncLocalTime = morningSyncLocalTime,
        silentWhenNoClass = silentWhenNoClass,
        onlyClass = true,
        notifyOnResult = true,
        autoReloginEnabled = autoReloginEnabled,
        maxSignRetries = maxSignRetries,
        allowFallback = allowFallback,
        confirmedRooms = emptyList(),
        manualBindings = emptyList(),
    )
}

/**
 * v1 配置文件的完整内容（无 schemaVersion / dutyEnabled）。
 *
 * 每个字段都**没有默认值**：老文件被截断时必须在迁移前就抛 CorruptionException，
 * 不能先补一个默认再当成合法 v1（CODING_STANDARDS §3）。
 */
@Serializable
internal data class LegacyConfigEnvelopeV1(
    val config: LegacySignerConfigDto,
    /**
     * 已废弃的持久化熔断标志（#91 删除其读写方法）。
     *
     * 字段**必须留着**：STORE_JSON 是 ignoreUnknownKeys = false，老设备的
     * signer-config.json 里确实写着 "autoReloginDisabled": true，删掉这个键会让
     * 升级后的第一次读取直接抛 CorruptionException（把一次版本升级变成一次清数据）。
     * 但它的值**不再参与任何判定**：读出后一律按 false 处理，见 ConfigEnvelope.fromV1。
     */
    val autoReloginDisabled: Boolean,
    val deviceId: String? = null,
)

/** v2 配置文件的完整内容（片区表时代，#98 之前）。读出来后展开成 v3 教室表。 */
@Serializable
internal data class LegacyConfigEnvelopeV2(
    val schemaVersion: Int,
    val dutyEnabled: Boolean,
    val config: LegacySignerConfigDto,
    val autoReloginDisabled: Boolean,
    val deviceId: String? = null,
)

/** v3 配置文件的完整内容（教室表时代，还没有确认清单）。读出来后补空的 confirmedRooms。 */
@Serializable
internal data class LegacyConfigEnvelopeV3(
    val schemaVersion: Int,
    val dutyEnabled: Boolean,
    val config: LegacySignerConfigDtoV3,
    val autoReloginDisabled: Boolean,
    val deviceId: String? = null,
)

/** v4 的信封（**只读**）：与 v5 唯一的差别是教室表里还带着内置那 25 间的旧片区坐标。 */
@Serializable
internal data class LegacyConfigEnvelopeV4(
    val schemaVersion: Int,
    val dutyEnabled: Boolean,
    val config: LegacySignerConfigDtoV5,
    val autoReloginDisabled: Boolean,
    val deviceId: String? = null,
)

/** v5 的信封（**只读**）：教室表已经干净，但还没有「只在有课时运行 / 签上后通知我」两个开关。 */
@Serializable
internal data class LegacyConfigEnvelopeV5(
    val schemaVersion: Int,
    val dutyEnabled: Boolean,
    val config: LegacySignerConfigDtoV5,
    val autoReloginDisabled: Boolean,
    val deviceId: String? = null,
)

/**
 * v6 的配置本体（**只读**）：有确认清单和两个值守开关，还没有 `manualBindings`。
 * 每个字段都没有默认值，缺键仍是损坏。
 */
@Serializable
internal data class LegacySignerConfigDtoV6(
    val rooms: List<RoomRuleDto>,
    val fallback: FallbackRuleDto,
    val acceptTypes: List<String>,
    val beforeMinutes: Int,
    val afterMinutes: Int,
    val wakeLeadMinutes: Int,
    val mergeGapMinutes: Int,
    val pollIntervalMillis: Long,
    val pollJitterMillis: Long,
    val morningSyncLocalTime: String,
    val silentWhenNoClass: Boolean,
    val autoReloginEnabled: Boolean,
    val maxSignRetries: Int,
    val allowFallback: Boolean,
    val confirmedRooms: List<String>,
    val onlyClass: Boolean,
    val notifyOnResult: Boolean,
) {
    fun toCurrent(): SignerConfigDto = SignerConfigDto(
        rooms = rooms,
        fallback = fallback,
        acceptTypes = acceptTypes,
        beforeMinutes = beforeMinutes,
        afterMinutes = afterMinutes,
        wakeLeadMinutes = wakeLeadMinutes,
        mergeGapMinutes = mergeGapMinutes,
        pollIntervalMillis = pollIntervalMillis,
        pollJitterMillis = pollJitterMillis,
        morningSyncLocalTime = morningSyncLocalTime,
        silentWhenNoClass = silentWhenNoClass,
        onlyClass = onlyClass,
        notifyOnResult = notifyOnResult,
        autoReloginEnabled = autoReloginEnabled,
        maxSignRetries = maxSignRetries,
        allowFallback = allowFallback,
        confirmedRooms = confirmedRooms,
        manualBindings = emptyList(),
    )
}

/** v6 的信封（**只读**）：当前版本的前一版。读出来后把已确认的非内置单间收成手动绑定。 */
@Serializable
internal data class LegacyConfigEnvelopeV6(
    val schemaVersion: Int,
    val dutyEnabled: Boolean,
    val config: LegacySignerConfigDtoV6,
    val autoReloginDisabled: Boolean,
    val deviceId: String? = null,
)

/** 配置文件的完整内容：用户配置 + 自动值守总开关 + 跨闹钟必须重建的运行态。 */
@Serializable
internal data class ConfigEnvelope(
    val schemaVersion: Int,
    val dutyEnabled: Boolean,
    val config: SignerConfigDto,
    /**
     * 兼容字段，**只写 false**。
     *
     * 与 LegacyConfigEnvelopeV1.autoReloginDisabled 同理：键必须留在 schema 里
     * （严格序列化不容许多余/缺失键），但 #91 之后它不再有任何语义 ——
     * 自动重登只看 SignerConfigDto.autoReloginEnabled。任何一次落盘都会把它写回
     * false，于是老设备上那条 true 会在第一次保存时被无害地抹平。
     */
    val autoReloginDisabled: Boolean,
    val deviceId: String? = null,
) {
    internal companion object {
        /**
         * 首次运行的初值：内置教室 + 自动值守**关闭** + 熔断未触发 + 尚未生成设备标识。
         *
         * `dutyEnabled` 必须是 false（2026-11-30 / `#91`）：值守会真的替用户提交签到，
         * 新装或清数据后必须由用户显式开启。P1 只改了 `SignerConfig.builtIn()`，
         * 这里当时还是 true，于是「首次运行 == builtIn()」这条断言红着。
         */
        fun coldStart(): ConfigEnvelope = ConfigEnvelope(
            schemaVersion = 8,
            dutyEnabled = false,
            config = SignerConfigDto.from(SignerConfig.builtIn()),
            autoReloginDisabled = false,
            deviceId = null,
        )

        /**
         * v1 -> v3 的显式迁移：补版本与总开关，并把片区表展开成教室表（#98）。
         *
         * 迁移出来的 `dutyEnabled` 同样是 false：v1 文件里**没有**这个字段，
         * 「没写过」不能解释成「用户开过」。除定位表外，v1 的偏好一个字都不改。
         */
        fun fromV1(v1: LegacyConfigEnvelopeV1): ConfigEnvelope = ConfigEnvelope(
            schemaVersion = 8,
            dutyEnabled = false,
            config = v1.config.toCurrent(),
            // 老文件里的 true 一律不带走（#91）：那条标志已被否决，升级用户要立刻解除阻塞。
            autoReloginDisabled = false,
            deviceId = v1.deviceId,
        )

        /**
         * v2 -> v3：只把片区表换成教室表，**值守总开关原样带走**。
         *
         * 与 v1 不同，v2 文件里写过 dutyEnabled —— 用户开过就是开过，
         * 一次定位模型升级不该把他的值守悄悄关掉。
         */
        fun fromV2(v2: LegacyConfigEnvelopeV2): ConfigEnvelope = ConfigEnvelope(
            schemaVersion = 8,
            dutyEnabled = v2.dutyEnabled,
            config = v2.config.toCurrent(),
            autoReloginDisabled = false,
            deviceId = v2.deviceId,
        )

        /**
         * v3 -> v5：教室表**清空**（那批是内置表的旧片区坐标），确认清单为空，值守总开关原样带走。
         *
         * 升级后教室配置页是空的，用户同步课表后在图上逐间点选即恢复签到。
         */
        fun fromV3(v3: LegacyConfigEnvelopeV3): ConfigEnvelope = ConfigEnvelope(
            schemaVersion = 8,
            dutyEnabled = v3.dutyEnabled,
            config = v3.config.toCurrent(),
            autoReloginDisabled = false,
            deviceId = v3.deviceId,
        )

        /**
         * v4 -> v7：先丢掉与四个旧片区默认点全等的坐标（#129），再按 #161 把
         * 已确认的非内置单间收成 EXACT_NAME 手动绑定。内置 15 栋、未确认项和 Pending 不留。
         *
         * 判据用 [RoomRegistry.matchesDeprecatedRegionDefault]：1e-6 度（约 0.1 m）内全等才算旧默认点。
         * 偏 1 米的非内置已确认坐标仍要留下，不能跟内置楼栋一起清掉。
         *
         * v4 是预发布数据，写入时坐标就是地图原始点，所以**不**做 #188 的基准面还原。
         */
        fun fromV4(v4: LegacyConfigEnvelopeV4): ConfigEnvelope = ConfigEnvelope(
            schemaVersion = 8,
            dutyEnabled = v4.dutyEnabled,
            config = v4.config.toCurrent().migrateConfirmedRoomsToManualBindings(
                dropDeprecatedRegionDefaults = true,
            ),
            autoReloginDisabled = false,
            deviceId = v4.deviceId,
        )

        /**
         * v5 -> v8：补两个值守开关的默认值，再按 #161 收口单间表。
         *
         * 默认 `true` 就是「什么都不变」：无课日仍按 silentWhenNoClass 静默、签到结果照旧通知。
         * v5 同样是预发布数据（坐标写入时就是原始点），不做 #188 的基准面还原。
         */
        fun fromV5(v5: LegacyConfigEnvelopeV5): ConfigEnvelope = ConfigEnvelope(
            schemaVersion = 8,
            dutyEnabled = v5.dutyEnabled,
            config = v5.config.toCurrent().migrateConfirmedRoomsToManualBindings(
                dropDeprecatedRegionDefaults = false,
            ),
            autoReloginDisabled = false,
            deviceId = v5.deviceId,
        )

        /**
         * v6 -> v8：两个值守开关原样带走，单间表按 #161 收成手动绑定，
         * 再把能精确识别的旧版标注点纠偏值还原成地图原始点（#188）。
         */
        fun fromV6(v6: LegacyConfigEnvelopeV6): ConfigEnvelope = ConfigEnvelope(
            schemaVersion = 8,
            dutyEnabled = v6.dutyEnabled,
            config = v6.config.toCurrent()
                .migrateConfirmedRoomsToManualBindings(dropDeprecatedRegionDefaults = false)
                .restoreStoredDatumInBindings(),
            autoReloginDisabled = false,
            deviceId = v6.deviceId,
        )

        /**
         * v7 -> v8：手动选点基准面统一（#188）。
         *
         * v7 的手动绑定通常来自已发布版本的地图选点（标注点纠偏一次），也可能带着更早
         * 预发布阶段留下的原始点、或在 v0.1.x 里被 `interpretStoredRoom` 二次纠偏过的
         * 非标注点值。这里只还原能精确识别出来的标注点纠偏值；其余值逐位保留。
         * v4/v5 及更早是预发布数据，不经过这一步。
         */
        fun fromV7(v7: ConfigEnvelope): ConfigEnvelope = ConfigEnvelope(
            schemaVersion = 8,
            dutyEnabled = v7.dutyEnabled,
            config = v7.config.restoreStoredDatumInBindings(),
            autoReloginDisabled = false,
            deviceId = v7.deviceId,
        )
    }
}

/** 课表项的落盘形态（`jasdm` / `zcmc` / `skzc` / `jxblx` 保留可空，缺字段与空串不同）。 */
@Serializable
internal data class CourseScheduleItemDto(
    val kcm: String,
    val kbid: String,
    val jxbid: String,
    val kssj: String,
    val jssj: String,
    val jasmc: String,
    val jasdm: String?,
    val skxq: Int,
    val ksjc: String,
    val jsjc: String,
    val kch: String,
    val kxh: String,
    val zcmc: String?,
    val skzc: String?,
    val jxblx: String?,
    /**
     * 任课教师姓名；老缓存里没有这个键时按空串读（[kotlinx.serialization.json.Json] 用
     * `ignoreUnknownKeys = false`，但缺省值 + 默认值让旧文件仍能解出来，不需要迁移）。
     */
    val jsxm: String = "",
) {
    fun toDomain(): CourseScheduleItem = CourseScheduleItem(
        kcm = kcm,
        kbid = kbid,
        jxbid = jxbid,
        kssj = kssj,
        jssj = jssj,
        jasmc = jasmc,
        jasdm = jasdm,
        skxq = skxq,
        ksjc = ksjc,
        jsjc = jsjc,
        kch = kch,
        kxh = kxh,
        zcmc = zcmc,
        skzc = skzc,
        jxblx = jxblx,
        jsxm = jsxm,
    )

    internal companion object {
        fun from(item: CourseScheduleItem): CourseScheduleItemDto = CourseScheduleItemDto(
            kcm = item.kcm,
            kbid = item.kbid,
            jxbid = item.jxbid,
            kssj = item.kssj,
            jssj = item.jssj,
            jasmc = item.jasmc,
            jasdm = item.jasdm,
            skxq = item.skxq,
            ksjc = item.ksjc,
            jsjc = item.jsjc,
            kch = item.kch,
            kxh = item.kxh,
            zcmc = item.zcmc,
            skzc = item.skzc,
            jxblx = item.jxblx,
            jsxm = item.jsxm,
        )
    }
}

/** 窗口段内课程的落盘形态（不含任何身份字段）。 */
@Serializable
internal data class SpanCourseDto(
    val kcm: String,
    val kbid: String,
    val jxbid: String,
    val kssj: String,
    val jssj: String,
    val jasmc: String,
    /** 落盘键沿用 "region"：signer-state.json 无版本号，改键会让老设备当天快照判损坏。 */
    @SerialName("region") val room: String?,
) {
    fun toDomain(): SpanCourse = SpanCourse(
        kcm = kcm,
        kbid = kbid,
        jxbid = jxbid,
        kssj = kssj,
        jssj = jssj,
        jasmc = jasmc,
        room = room,
    )

    internal companion object {
        fun from(course: SpanCourse): SpanCourseDto = SpanCourseDto(
            kcm = course.kcm,
            kbid = course.kbid,
            jxbid = course.jxbid,
            kssj = course.kssj,
            jssj = course.jssj,
            jasmc = course.jasmc,
            room = course.room,
        )
    }
}

/** 值守窗口段的落盘形态。 */
@Serializable
internal data class WindowSpanDto(
    val wakeAt: String,
    val stopAt: String,
    val courses: List<SpanCourseDto>,
) {
    fun toDomain(): WindowSpan = WindowSpan(
        wakeAt = LocalDateTime.parse(wakeAt, DateTimeFormatter.ISO_LOCAL_DATE_TIME),
        stopAt = LocalDateTime.parse(stopAt, DateTimeFormatter.ISO_LOCAL_DATE_TIME),
        courses = courses.map { it.toDomain() },
    )

    internal companion object {
        fun from(span: WindowSpan): WindowSpanDto = WindowSpanDto(
            wakeAt = span.wakeAt.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
            stopAt = span.stopAt.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
            courses = span.courses.map { SpanCourseDto.from(it) },
        )
    }
}

/** 当日排期快照的落盘形态；日期固定 `YYYY-MM-DD`，跨主机可读。 */
@Serializable
internal data class DailyScheduleSnapshotDto(
    val date: String,
    val term: String,
    val week: Int,
    val todayCourses: List<CourseScheduleItemDto>,
    val spans: List<WindowSpanDto>,
) {
    fun toDomain(): DailyScheduleSnapshot = DailyScheduleSnapshot(
        date = isoToDate(date),
        term = term,
        week = week,
        todayCourses = todayCourses.map { it.toDomain() },
        spans = spans.map { it.toDomain() },
    )

    internal companion object {
        fun from(snapshot: DailyScheduleSnapshot): DailyScheduleSnapshotDto = DailyScheduleSnapshotDto(
            date = dateToIso(snapshot.date),
            term = snapshot.term,
            week = snapshot.week,
            todayCourses = snapshot.todayCourses.map { CourseScheduleItemDto.from(it) },
            spans = snapshot.spans.map { WindowSpanDto.from(it) },
        )
    }
}

/** 一条已签记录的落盘形态：按 `activityId` 键存，跨窗口 / 跨天去重。 */
@Serializable
internal data class SignRecordDto(
    val activityId: String,
    val signedAtEpochMillis: Long,
    val courseName: String,
    val signType: String,
    /** 落盘键沿用 "regionId"，理由同 SpanCourseDto.room。 */
    @SerialName("regionId") val roomName: String,
) {
    fun toDomain(): SignRecord = SignRecord(
        activityId = activityId,
        signedAtEpochMillis = signedAtEpochMillis,
        courseName = courseName,
        signType = signType,
        roomName = roomName,
    )

    internal companion object {
        fun from(record: SignRecord): SignRecordDto = SignRecordDto(
            activityId = record.activityId,
            signedAtEpochMillis = record.signedAtEpochMillis,
            courseName = record.courseName,
            signType = record.signType,
            roomName = record.roomName,
        )
    }
}

/** 快照 + 已签去重共用一个文件：两者都必须在同一次写入里保持一致。 */
@Serializable
internal data class DailyStateEnvelope(
    val snapshot: DailyScheduleSnapshotDto?,
    val signed: Map<String, SignRecordDto>,
) {
    internal companion object {
        fun coldStart(): DailyStateEnvelope = DailyStateEnvelope(snapshot = null, signed = emptyMap())
    }
}

/** 一条日事件（detail 在写入与读出两侧都过 `RedactedSummary.scrub`）。 */
@Serializable
internal data class DailyEventDto(
    val atEpochMillis: Long,
    val kind: String,
    val detail: String,
) {
    fun toDomain(): DailyEvent = DailyEvent(
        atEpochMillis = atEpochMillis,
        kind = kind,
        detail = RedactedSummary.scrub(detail),
    )

    internal companion object {
        fun from(event: DailyEvent): DailyEventDto = DailyEventDto(
            atEpochMillis = event.atEpochMillis,
            kind = event.kind,
            detail = RedactedSummary.scrub(event.detail),
        )
    }
}

/** 日事件按 `YYYY-MM-DD` 分桶；只作展示，损坏也不阻断值守。 */
@Serializable
internal data class DailyEventsEnvelope(
    val days: Map<String, List<DailyEventDto>>,
) {
    internal companion object {
        fun coldStart(): DailyEventsEnvelope = DailyEventsEnvelope(days = emptyMap())
    }
}

// ---------------------------------------------------------------------------
// 签到失败事实（第五个物理文件 signer-failures.json）
// ---------------------------------------------------------------------------

/**
 * 一条签到失败事实的落盘形态。
 *
 * `reason` / `status` / `source` 落**字符串**而不是枚举：未来版本新增取值、或用户降级回
 * 旧版本时，未知值应落到 [SignFailureReason.UNKNOWN_SERVER_REASON] 等明确分支，
 * 而不是把整份文件判成损坏、连带把「已经弹过窗」的记忆一起丢掉。
 *
 * 每个字段都没有默认值：当前版本缺键就是损坏，不是「没有失败」。
 */
@Serializable
internal data class SignFailureDto(
    val activityId: String,
    val courseName: String,
    val roomName: String,
    val courseTime: String,
    val occurredAtEpochMillis: Long,
    val expiresAtEpochMillis: Long,
    val reason: String,
    val detail: String,
    val status: String,
    val prompted: Boolean,
    val source: String,
) {
    fun toDomain(): SignFailure = SignFailure(
        activityId = activityId,
        courseName = courseName,
        roomName = roomName,
        courseTime = courseTime,
        occurredAtEpochMillis = occurredAtEpochMillis,
        expiresAtEpochMillis = expiresAtEpochMillis,
        reason = SignFailureReason.fromWire(reason),
        detail = RedactedSummary.scrub(detail),
        status = SignFailureStatus.fromWire(status),
        prompted = prompted,
        source = SignFailureSource.fromWire(source),
    )

    internal companion object {
        fun from(failure: SignFailure): SignFailureDto = SignFailureDto(
            activityId = failure.activityId,
            courseName = failure.courseName,
            roomName = failure.roomName,
            courseTime = failure.courseTime,
            occurredAtEpochMillis = failure.occurredAtEpochMillis,
            expiresAtEpochMillis = failure.expiresAtEpochMillis,
            reason = failure.reason.wire,
            detail = RedactedSummary.scrub(failure.detail),
            status = failure.status.wire,
            prompted = failure.prompted,
            source = failure.source.wire,
        )
    }
}

/** 失败事实按 `activityId` 唯一；同一活动重复记录在存储层合并成一条。 */
@Serializable
internal data class SignFailureEnvelope(
    val failures: Map<String, SignFailureDto>,
) {
    internal companion object {
        fun coldStart(): SignFailureEnvelope = SignFailureEnvelope(failures = emptyMap())
    }
}

// ---------------------------------------------------------------------------
// 运行时账本（第四个物理文件 signer-runtime.json）
// ---------------------------------------------------------------------------

/**
 * 运行时账本的落盘形态。
 *
 * 与配置/快照一样：**所有字段没有默认值**。缺键当作损坏 —— 给默认值以后，一个被截断的
 * 账本会安静地变成「没有阻塞项、没有排程」，而这正是界面显示「一切正常」而实际
 * 一条闹钟都没排上的形态（CODING_STANDARDS §3）。
 */
@Serializable
internal data class DutyRuntimeEnvelope(
    val sync: SyncStateDto,
    val alarmSync: AlarmSyncStateDto,
    val blockers: List<DutyBlockerDto>,
    val windowRuntime: WindowRuntimeStateDto,
) {
    fun toDomain(): DutyRuntimeLedger = DutyRuntimeLedger(
        sync = sync.toDomain(),
        alarmSync = alarmSync.toDomain(),
        blockers = blockers.map { it.toDomain() },
        windowRuntime = windowRuntime.toDomain(),
    )

    internal companion object {
        fun coldStart(): DutyRuntimeEnvelope = DutyRuntimeEnvelope(
            sync = SyncStateDto(
                lastSyncEpochMillis = null,
                lastSyncDate = null,
                lastAutoSyncAttemptEpochMillis = null,
                syncInProgress = false,
                lastSyncFailure = null,
            ),
            alarmSync = AlarmSyncStateDto(
                scheduledDate = null,
                scheduledAtEpochMillis = null,
                morningSyncAtMillis = null,
                morningSyncScheduled = false,
                exactAlarmGranted = false,
                failedWindowAlarms = 0,
                plannedWindows = emptyList(),
            ),
            blockers = emptyList(),
            windowRuntime = WindowRuntimeStateDto(
                pollingActive = false,
                plannedSpanKey = null,
                windowStartedAtIso = null,
                windowStopAtIso = null,
                currentCourseName = null,
                currentRoomName = null,
                lastPollAtText = null,
                lastHealthWire = null,
                signedCountInWindow = 0,
                lastHeartbeatEpochMillis = 0L,
            ),
        )

        fun from(ledger: DutyRuntimeLedger): DutyRuntimeEnvelope = DutyRuntimeEnvelope(
            sync = SyncStateDto.from(ledger.sync),
            alarmSync = AlarmSyncStateDto.from(ledger.alarmSync),
            blockers = ledger.blockers.map { DutyBlockerDto.from(it) },
            windowRuntime = WindowRuntimeStateDto.from(ledger.windowRuntime),
        )
    }
}

/** [SyncState] 的落盘形态；文本细节读出时再脱敏一遍。 */
@Serializable
internal data class SyncStateDto(
    val lastSyncEpochMillis: Long?,
    val lastSyncDate: String?,
    val lastAutoSyncAttemptEpochMillis: Long?,
    val syncInProgress: Boolean,
    val lastSyncFailure: SyncFailureDto?,
) {
    fun toDomain(): SyncState = SyncState(
        lastSyncEpochMillis = lastSyncEpochMillis,
        lastSyncDate = lastSyncDate,
        lastAutoSyncAttemptEpochMillis = lastAutoSyncAttemptEpochMillis,
        syncInProgress = syncInProgress,
        lastSyncFailure = lastSyncFailure?.toDomain(),
    )

    internal companion object {
        fun from(state: SyncState): SyncStateDto = SyncStateDto(
            lastSyncEpochMillis = state.lastSyncEpochMillis,
            lastSyncDate = state.lastSyncDate,
            lastAutoSyncAttemptEpochMillis = state.lastAutoSyncAttemptEpochMillis,
            syncInProgress = state.syncInProgress,
            lastSyncFailure = state.lastSyncFailure?.let { SyncFailureDto.from(it) },
        )
    }
}

/** [SyncFailure] 的落盘形态。 */
@Serializable
internal data class SyncFailureDto(
    val healthState: String,
    val sessionLossReason: String?,
    val detail: String,
    val atEpochMillis: Long,
) {
    fun toDomain(): SyncFailure = SyncFailure(
        healthState = healthState,
        sessionLossReason = sessionLossReason,
        detail = RedactedSummary.scrub(detail),
        atEpochMillis = atEpochMillis,
    )

    internal companion object {
        fun from(failure: SyncFailure): SyncFailureDto = SyncFailureDto(
            healthState = failure.healthState,
            sessionLossReason = failure.sessionLossReason,
            detail = RedactedSummary.scrub(failure.detail),
            atEpochMillis = failure.atEpochMillis,
        )
    }
}

/** [AlarmSyncState] 的落盘形态。 */
@Serializable
internal data class AlarmSyncStateDto(
    val scheduledDate: String?,
    val scheduledAtEpochMillis: Long?,
    val morningSyncAtMillis: Long?,
    val morningSyncScheduled: Boolean,
    val exactAlarmGranted: Boolean,
    val failedWindowAlarms: Int,
    val plannedWindows: List<PlannedWindowDto>,
) {
    fun toDomain(): AlarmSyncState = AlarmSyncState(
        scheduledDate = scheduledDate,
        scheduledAtEpochMillis = scheduledAtEpochMillis,
        morningSyncAtMillis = morningSyncAtMillis,
        morningSyncScheduled = morningSyncScheduled,
        exactAlarmGranted = exactAlarmGranted,
        failedWindowAlarms = failedWindowAlarms,
        plannedWindows = plannedWindows.map { it.toDomain() },
    )

    internal companion object {
        fun from(state: AlarmSyncState): AlarmSyncStateDto = AlarmSyncStateDto(
            scheduledDate = state.scheduledDate,
            scheduledAtEpochMillis = state.scheduledAtEpochMillis,
            morningSyncAtMillis = state.morningSyncAtMillis,
            morningSyncScheduled = state.morningSyncScheduled,
            exactAlarmGranted = state.exactAlarmGranted,
            failedWindowAlarms = state.failedWindowAlarms,
            plannedWindows = state.plannedWindows.map { PlannedWindowDto.from(it) },
        )
    }
}

/** [PlannedWindowRecord] 的落盘形态。 */
@Serializable
internal data class PlannedWindowDto(
    val wakeAtIso: String,
    val stopAtIso: String,
    val triggerAtMillis: Long,
    val courseNames: List<String>,
    /**
     * #151 新增的计划时段标识。**有默认值**：老账本（0.1.2 及以前）没有这个键，
     * 它必须能读回来（否则升级用户会看到「账本损坏」），读出为 null 后判定层退回按起止比对。
     */
    val spanKey: String? = null,
) {
    fun toDomain(): PlannedWindowRecord = PlannedWindowRecord(
        wakeAtIso = wakeAtIso,
        stopAtIso = stopAtIso,
        triggerAtMillis = triggerAtMillis,
        courseNames = courseNames.map { RedactedSummary.scrub(it) },
        spanKey = spanKey,
    )

    internal companion object {
        fun from(record: PlannedWindowRecord): PlannedWindowDto = PlannedWindowDto(
            wakeAtIso = record.wakeAtIso,
            stopAtIso = record.stopAtIso,
            triggerAtMillis = record.triggerAtMillis,
            courseNames = record.courseNames.map { RedactedSummary.scrub(it) },
            spanKey = record.spanKey,
        )
    }
}

/** [DutyBlocker] 的落盘形态；`kind` 存 wire 值，未知值在读出时抛 CorruptionException。 */
@Serializable
internal data class DutyBlockerDto(
    val kind: String,
    val detail: String,
    val occurredAtEpochMillis: Long,
    val snapshotDate: String?,
    val sessionLossReason: String?,
) {
    fun toDomain(): DutyBlocker = DutyBlocker(
        kind = DutyBlockerKind.requireWire(kind),
        detail = RedactedSummary.scrub(detail),
        occurredAtEpochMillis = occurredAtEpochMillis,
        snapshotDate = snapshotDate,
        sessionLossReason = sessionLossReason,
    )

    internal companion object {
        fun from(blocker: DutyBlocker): DutyBlockerDto = DutyBlockerDto(
            kind = blocker.kind.wire,
            detail = RedactedSummary.scrub(blocker.detail),
            occurredAtEpochMillis = blocker.occurredAtEpochMillis,
            snapshotDate = blocker.snapshotDate,
            sessionLossReason = blocker.sessionLossReason,
        )
    }
}

/** [WindowRuntimeState] 的落盘形态。 */
@Serializable
internal data class WindowRuntimeStateDto(
    val pollingActive: Boolean,
    /**
     * #151 新增：计划时段的确定性标识。老账本没有这个键，故必须有默认值；
     * 读出为 null 时判定层退回按起止时刻比对（兼容 0.1.2 写下的账本）。
     */
    val plannedSpanKey: String? = null,
    /**
     * 服务**实际**进窗的墙钟时刻。名字沿用老键 "windowWakeAtIso"，但语义已改为
     * 「实际启动时刻」（只用于排障）—— 落盘键不能改名，改名等于让老账本读不回来。
     */
    @SerialName("windowWakeAtIso") val windowStartedAtIso: String?,
    val windowStopAtIso: String?,
    val currentCourseName: String?,
    /** 落盘键沿用 "currentRegionId"：signer-runtime.json 无版本号。 */
    @SerialName("currentRegionId") val currentRoomName: String?,
    val lastPollAtText: String?,
    val lastHealthWire: String?,
    val signedCountInWindow: Int,
    val lastHeartbeatEpochMillis: Long,
    /**
     * #296 新增：服务端可签状态与活动绝对到期时刻（epoch 毫秒）。旧账本没有这两个键，
     * 必须按默认值读成「没有事实」，让首页回退本地推算，而不是把老账本判成损坏。
     */
    val lastServerSignStatus: String? = null,
    val activityEndsAtEpochMillis: Long? = null,
) {
    fun toDomain(): WindowRuntimeState = WindowRuntimeState(
        pollingActive = pollingActive,
        plannedSpanKey = plannedSpanKey,
        windowStartedAtIso = windowStartedAtIso,
        windowStopAtIso = windowStopAtIso,
        currentCourseName = currentCourseName?.let { RedactedSummary.scrub(it) },
        currentRoomName = currentRoomName,
        lastPollAtText = lastPollAtText?.let { RedactedSummary.scrub(it) },
        lastHealthWire = lastHealthWire,
        signedCountInWindow = signedCountInWindow,
        lastHeartbeatEpochMillis = lastHeartbeatEpochMillis,
        lastServerSignStatus = lastServerSignStatus,
        activityEndsAtEpochMillis = activityEndsAtEpochMillis,
    )

    internal companion object {
        fun from(state: WindowRuntimeState): WindowRuntimeStateDto = WindowRuntimeStateDto(
            pollingActive = state.pollingActive,
            plannedSpanKey = state.plannedSpanKey,
            windowStartedAtIso = state.windowStartedAtIso,
            windowStopAtIso = state.windowStopAtIso,
            currentCourseName = state.currentCourseName?.let { RedactedSummary.scrub(it) },
            currentRoomName = state.currentRoomName,
            lastPollAtText = state.lastPollAtText?.let { RedactedSummary.scrub(it) },
            lastHealthWire = state.lastHealthWire,
            signedCountInWindow = state.signedCountInWindow,
            lastHeartbeatEpochMillis = state.lastHeartbeatEpochMillis,
            lastServerSignStatus = state.lastServerSignStatus,
            activityEndsAtEpochMillis = state.activityEndsAtEpochMillis,
        )
    }
}

/** `LocalDate` <-> `YYYY-MM-DD`。 */
internal fun dateToIso(date: LocalDate): String = date.format(DateTimeFormatter.ISO_LOCAL_DATE)

internal fun isoToDate(text: String): LocalDate = LocalDate.parse(text, DateTimeFormatter.ISO_LOCAL_DATE)
