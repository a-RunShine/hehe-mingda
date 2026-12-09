package edu.swun.aci.app.ui

import edu.swun.aci.signer.BuildingRegistry
import edu.swun.aci.signer.CampusMap
import edu.swun.aci.signer.LocationBinding
import edu.swun.aci.signer.LocationBindingKind
import edu.swun.aci.signer.RoomRegistry
import edu.swun.aci.signer.SignCoordinates
import edu.swun.aci.signer.SignerConfig
import kotlin.math.abs

/**
 * 手动输入坐标覆盖（#345）的纯逻辑：解析粘贴、校验范围/同点/500m 提示、保存与恢复默认。
 *
 * 规则：
 *  - 内置 15 栋写入 `LocationBindingKind.BUILDING`（key = 楼栋规范名）；
 *  - 非内置地点写入 `PREFIX` / `EXACT_NAME`（绝不产生 `BUILDING` 覆盖）；
 *  - 精度固定 30m；距当前点超过 500m 仅提示确认、不阻止保存。
 */
object CoordinateOverrideLogic {

    const val COORDINATE_ACCURACY_METERS: Int = 30
    const val DISTANCE_WARNING_THRESHOLD_METERS: Double = 500.0
    private const val SAME_POINT_EPSILON: Double = 1e-7

    sealed class CoordinateValidation {
        data class Invalid(val message: String) : CoordinateValidation()
        data class Valid(
            val latitude: Double,
            val longitude: Double,
            val distanceFromCurrentMeters: Double?,
            val requiresFarConfirmation: Boolean,
        ) : CoordinateValidation()
    }

    /** 解析粘贴的 `"lat,lon"` / `"lat，lon"` / `"lat lon"`；合法两段时返回 `(latText, lonText)`。 */
    fun parseLatLonPair(pasted: String): Pair<String, String>? {
        val trimmed = pasted.trim()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split(Regex("[,，\\s]+")).filter { it.isNotEmpty() }
        if (parts.size != 2) return null
        val lat = parts[0].toDoubleOrNull() ?: return null
        val lon = parts[1].toDoubleOrNull() ?: return null
        if (!lat.isFinite() || !lon.isFinite()) return null
        return parts[0] to parts[1]
    }

    /** 校验经纬度输入：空值、非数字、越界、与当前点相同报错；超过 500m 标出确认提示但不拦截。 */
    fun validateCoordinateInput(
        latText: String,
        lonText: String,
        currentCoords: SignCoordinates?,
    ): CoordinateValidation {
        val rawLat = latText.trim()
        val rawLon = lonText.trim()
        if (rawLat.isEmpty() || rawLon.isEmpty()) {
            return CoordinateValidation.Invalid("纬度和经度不能为空。")
        }
        val lat = rawLat.toDoubleOrNull()
        val lon = rawLon.toDoubleOrNull()
        if (lat == null || lon == null || !lat.isFinite() || !lon.isFinite()) {
            return CoordinateValidation.Invalid("请输入有效的数字坐标（例如 30.566380）。")
        }
        if (lat < -90.0 || lat > 90.0) {
            return CoordinateValidation.Invalid("纬度必须在 -90 ~ 90 之间。")
        }
        if (lon < -180.0 || lon > 180.0) {
            return CoordinateValidation.Invalid("经度必须在 -180 ~ 180 之间。")
        }
        if (currentCoords != null) {
            if (abs(lat - currentCoords.latitude) < SAME_POINT_EPSILON &&
                abs(lon - currentCoords.longitude) < SAME_POINT_EPSILON
            ) {
                return CoordinateValidation.Invalid("新坐标与当前坐标相同，无需重复保存。")
            }
            val dist = CampusMap.distanceMeters(
                currentCoords.latitude,
                currentCoords.longitude,
                lat,
                lon,
            )
            return CoordinateValidation.Valid(
                latitude = lat,
                longitude = lon,
                distanceFromCurrentMeters = dist,
                requiresFarConfirmation = dist > DISTANCE_WARNING_THRESHOLD_METERS,
            )
        }
        return CoordinateValidation.Valid(
            latitude = lat,
            longitude = lon,
            distanceFromCurrentMeters = null,
            requiresFarConfirmation = false,
        )
    }

    /** 保存手动输入坐标：内置楼栋存为 `BUILDING` 覆盖；非内置存为 `PREFIX` / `EXACT_NAME` 绑定。 */
    fun saveCoordinateOverride(
        config: SignerConfig,
        target: String,
        latitude: Double,
        longitude: Double,
        buildingName: String = "",
    ): ValidationOutcome<SignerConfig> {
        val trimmedTarget = target.trim()
        if (trimmedTarget.isEmpty()) {
            return ValidationOutcome.Invalid("地点名称不能为空。")
        }
        if (!latitude.isFinite() || latitude < -90.0 || latitude > 90.0) {
            return ValidationOutcome.Invalid("纬度必须在 -90 ~ 90 之间。")
        }
        if (!longitude.isFinite() || longitude < -180.0 || longitude > 180.0) {
            return ValidationOutcome.Invalid("经度必须在 -180 ~ 180 之间。")
        }

        val builtIn = BuildingRegistry.match(trimmedTarget)
        val binding = if (builtIn != null) {
            LocationBinding(
                kind = LocationBindingKind.BUILDING,
                key = builtIn.name,
                buildingName = builtIn.name,
                latitude = latitude,
                longitude = longitude,
                accuracy = COORDINATE_ACCURACY_METERS,
                verified = false,
            )
        } else {
            val rule = RoomRegistry.bindingRuleOf(trimmedTarget)
                ?: return ValidationOutcome.Invalid("地点名称不能为空。")
            val label = buildingName.trim().ifEmpty {
                CampusMap.nearestBuilding(
                    SignCoordinates(latitude, longitude, COORDINATE_ACCURACY_METERS),
                )?.first?.name.orEmpty()
            }
            LocationBinding(
                kind = rule.kind,
                key = rule.key,
                buildingName = label,
                latitude = latitude,
                longitude = longitude,
                accuracy = COORDINATE_ACCURACY_METERS,
                verified = false,
            )
        }

        val updated = config.manualBindings.toMutableList()
        val existingIndex = updated.indexOfFirst {
            it.kind == binding.kind && it.normalizedKey == binding.normalizedKey
        }
        if (existingIndex >= 0) {
            updated[existingIndex] = binding
        } else {
            updated.add(binding)
        }
        return ValidationOutcome.Valid(config.copy(manualBindings = updated.toList()))
    }

    /** 恢复默认 / 删除手动绑定：内置楼栋清掉 `BUILDING` 覆盖回到默认点；非内置清掉对应绑定回到未匹配。 */
    fun deleteCoordinateOverrideOrBinding(
        config: SignerConfig,
        target: String,
    ): SignerConfig {
        val trimmedTarget = target.trim()
        if (trimmedTarget.isEmpty()) return config
        val builtIn = BuildingRegistry.match(trimmedTarget)
        if (builtIn != null) {
            return config.copy(
                manualBindings = config.manualBindings.filterNot {
                    it.kind == LocationBindingKind.BUILDING && it.normalizedKey == builtIn.name
                },
            )
        }
        val rule = RoomRegistry.bindingRuleOf(trimmedTarget) ?: return config
        val targetNormalizedKey = when (rule.kind) {
            LocationBindingKind.PREFIX -> rule.key.trim().uppercase()
            LocationBindingKind.EXACT_NAME -> BuildingRegistry.normalizeName(rule.key)
            LocationBindingKind.BUILDING -> BuildingRegistry.match(rule.key)?.name ?: rule.key.trim()
        }
        return config.copy(
            manualBindings = config.manualBindings.filterNot {
                it.kind == rule.kind && it.normalizedKey == targetNormalizedKey
            },
        )
    }

    /** 查询地点当前的有效提交坐标（用于输入框预填、距离计算与同点校验）。 */
    fun currentCoordsForTarget(config: SignerConfig, target: String): SignCoordinates? {
        val trimmed = target.trim()
        if (trimmed.isEmpty()) return null
        return config.roomRegistry().verdict(trimmed, allowFallback = false).coords
    }

    /**
     * 地图点选楼栋标签后，解析应预填进手动输入弹层的当前提交点（#347）：
     *  - 内置楼栋：用户坐标覆盖（`BUILDING`）> 内置默认提交点（`Building.coords()`）；绝不返回 `buildings.js` 原始点；
     *  - 非内置地点：仅当已有用户手动绑定时预填该绑定坐标；未绑定返回 null。
     */
    fun resolveMapBuildingPrefill(
        config: SignerConfig,
        buildingOrLocation: String,
    ): SignCoordinates? {
        val trimmed = buildingOrLocation.trim()
        if (trimmed.isEmpty()) return null
        val builtIn = BuildingRegistry.match(trimmed)
        if (builtIn != null) {
            val override = config.manualBindings.firstOrNull {
                it.kind == LocationBindingKind.BUILDING && it.normalizedKey == builtIn.name
            }
            return override?.coords() ?: builtIn.coords()
        }
        val verdict = config.roomRegistry().verdict(trimmed, allowFallback = false)
        return if (verdict.canSign) verdict.coords else null
    }
}
