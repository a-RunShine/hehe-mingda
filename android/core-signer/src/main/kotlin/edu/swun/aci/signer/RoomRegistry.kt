package edu.swun.aci.signer

/**
 * 教学楼位置与教室规则（#160：收口为教学楼粒度，15 栋内置永远优先）。
 *
 * 演进脉络：
 * - #98 曾要求「每一间教室都必须在地图上逐间确认」，理由是先前的字母前缀猜楼会让一间
 *   从未登记过的 "BX-999" 静默套用别人的坐标；
 * - #150 / #152 将校内已知楼栋（[BuildingRegistry.all] 15 个点位）改为开箱即用，但仍保留
 *   「单间覆盖优先」并过滤无分隔符代码；
 * - #160 进一步收口到教学楼粒度：**命中内置 15 栋永远优先返回楼栋 WGS-84 坐标**，彻底忽略
 *   历史单间坐标/确认记录；未命中内置 15 栋时再按手动规则解析（带分隔符提取整栋字母前缀，
 *   纯中文与无分隔符代码 `ASLX1109` 按规范化原名精确匹配）。
 */
sealed class RoomRule {

    /** 教室名，与课表 jasmc 同口径（如 "BX-202"、"群言堂"）。 */
    abstract val jasmc: String

    /** 一间已经录入坐标、可以用来签到的教室。 */
    data class Configured(
        override val jasmc: String,
        /** 教室代码，可选；只有显式走 [RoomSource.JASDM] 通道时才参与匹配。 */
        val jasdm: String = "",
        val latitude: Double,
        val longitude: Double,
        val accuracy: Int = 30,
        val verified: Boolean = false,
    ) : RoomRule() {
        fun coords(): SignCoordinates = SignCoordinates(latitude, longitude, accuracy)
    }

    /** 待配教室（无坐标；命中时须拒绝盲签并引导地图选点）。 */
    data class Pending(override val jasmc: String) : RoomRule()
}

/** 一次签到提交要用的坐标（含服务端校验的 accuracy）。 */
data class SignCoordinates(val latitude: Double, val longitude: Double, val accuracy: Int = 30)

/** 兜底坐标配置。 */
data class FallbackRule(
    val enabled: Boolean = false,
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val accuracy: Int = 30,
) {
    fun coords(): SignCoordinates = SignCoordinates(latitude, longitude, accuracy)
}

/** 查表通道：默认只认教室名；教室代码必须由调用方显式声明。 */
enum class RoomSource { JASMC, JASDM }

/** 用户手动绑定规则的匹配粒度（#160）。 */
enum class LocationBindingKind {
    /** 整栋前缀规则：由「连续 ASCII 字母 + (`-` 或空白) + 后续字符」提取，匹配同前缀全部教室。 */
    PREFIX,

    /** 仅原名规则：完整规范化原名（[BuildingRegistry.normalizeName]），含纯中文与无分隔符教室代码。 */
    EXACT_NAME,

    /** 内置楼栋的用户手动坐标覆盖（#345）：key 为楼栋规范名（如「博闻楼」「群言堂」）。 */
    BUILDING,
}

/** 课表地点对应的建议/命中绑定规则描述（#160）。 */
data class LocationRuleSpec(
    val kind: LocationBindingKind,
    val key: String,
    val sampleLocation: String = key,
) {
    /** 跨粒度的稳定去重键（区分 `PREFIX:TY` 与 `EXACT_NAME:TY`）。 */
    val bindingKey: String get() = kind.name + ":" + key
}

/**
 * 用户为非内置 15 栋教学楼/场馆手动绑定的规则（#160）。
 *
 * 与历史单间 [RoomRule.Configured] 的区别：支持按 [LocationBindingKind.PREFIX] 整栋前缀
 * 或 [LocationBindingKind.EXACT_NAME] 仅规范化原名生效；命中内置 15 栋时一律不参与判定。
 */
data class LocationBinding(
    val kind: LocationBindingKind,
    val key: String,
    val buildingName: String = "",
    val latitude: Double,
    val longitude: Double,
    val accuracy: Int = 30,
    val verified: Boolean = false,
) {
    fun coords(): SignCoordinates = SignCoordinates(latitude, longitude, accuracy)

    /** 统一归一化后的比较键。 */
    val normalizedKey: String
        get() = when (kind) {
            LocationBindingKind.PREFIX -> key.trim().uppercase()
            LocationBindingKind.EXACT_NAME -> BuildingRegistry.normalizeName(key)
            LocationBindingKind.BUILDING -> BuildingRegistry.match(key)?.name ?: key.trim()
        }
}

/** 整学期扫描中一条未匹配地点（#160）。 */
data class UnmatchedLocation(
    val originalName: String,
    val suggestedRule: LocationRuleSpec,
    val courseCount: Int = 1,
)

/** 整学期扫描中一栋被课表实际用到的内置预设教学楼（去重汇总，#160）。 */
data class MatchedBuilding(
    val building: Building,
    val locations: List<String>,
    val courseCount: Int = 1,
    val overridden: Boolean = false,
    val coords: SignCoordinates = building.coords(),
)

/** 整学期扫描中一条已由手动规则绑定的意外地点（#160）。 */
data class ManualMatchedLocation(
    val originalName: String,
    val rule: LocationRuleSpec,
    val buildingName: String,
    val coords: SignCoordinates,
    val courseCount: Int = 1,
)

/** 整学期地点扫描结果：与今天周几、当前周次、自动值守开关均无关（#160）。 */
data class SemesterLocationScan(
    val unmatched: List<UnmatchedLocation>,
    val matchedBuildings: List<MatchedBuilding>,
    val manualMatched: List<ManualMatchedLocation> = emptyList(),
) {
    val hasUnmatched: Boolean get() = unmatched.isNotEmpty()
}

/**
 * 位置判定的来源（#204）。
 *
 * [BUILDING_PREFIX] 沿用旧名，指内置 15 栋/场馆，避免 UI 文案跟着改。
 *
 * 本枚举取代旧的 `RoomLocationSource`：旧枚举被多处穷举 `when` 消费，直接加值会
 * 让所有调用点编译失败，因此重建为独立枚举并一次收口（#203 / GLOSSARY「位置判定」）。
 */
enum class RoomVerdictSource {
    /** 内置 15 栋/场馆（[BuildingRegistry]）。 */
    BUILDING_PREFIX,

    /** 内置 15 栋/场馆上的用户手动坐标覆盖（#345）。 */
    BUILT_IN_OVERRIDE,

    /** 用户在地图上保存的前缀/原名手动绑定。 */
    MANUAL_BINDING,

    /** 旧教室表里的非内置单间（未迁移/未确认）。 */
    ROOM_TABLE,

    /** 未命中任何地点，但兜底开启且被允许。 */
    FALLBACK,

    /** 未命中任何地点，且没有可用兜底。 */
    UNMATCHED,
}

/** 位置判定拒绝签到的原因（#204）；[RoomVerdict.canSign] 为 true 时为 null。 */
enum class RoomRejectReason {
    /** 未匹配任何来源，且兜底关闭或未被允许。 */
    UNMATCHED,

    /** 命中的是待配教室（用户还没在地图上选点）。 */
    PENDING_ROOM,

    /** 旧教室表里的单间有坐标，但没有确认记录（#98 遗留状态）。 */
    UNCONFIRMED_LEGACY,
}

/**
 * 一次地点判定的完整答案（#204）。
 *
 * 这是位置事实的唯一值：来源、坐标、能否签、拒签原因、展示名与绑定建议一次给全。
 * 六个判定分支只存在于 [RoomRegistry.verdict] 一处。字段口径见 #203。
 *
 * - [coords] 是**将要提交的坐标**；旧未确认教室也保留配置坐标供展示，但 [canSign] 为 false。
 * - [confirmed] 只用于旧数据展示；手动绑定视为已确认，内置/兜底/未匹配置 false。
 * - [suggestion] 仅在对不上任何地点（拒签原因为 [RoomRejectReason.UNMATCHED] 或
 *   [RoomRejectReason.PENDING_ROOM]）时给出建议绑定粒度，其余为 null。
 * - [binding] 只有 [RoomVerdictSource.MANUAL_BINDING] 非空，原样带上命中的规则
 *   （前缀或仅原名）。界面展示绑定粒度必须读它：同一个名字可能是迁移产出的
 *   `EXACT_NAME:TY-101`，不能按名字形状重猜成 `PREFIX:TY`（#206）。
 */
data class RoomVerdict(
    val rawLocation: String,
    val displayName: String,
    val source: RoomVerdictSource,
    val buildingName: String?,
    val coords: SignCoordinates?,
    val canSign: Boolean,
    val verified: Boolean,
    val confirmed: Boolean,
    val rejectReason: RoomRejectReason?,
    val suggestion: LocationRuleSpec?,
    val binding: LocationRuleSpec? = null,
)

/**
 * 教学楼位置与教室注册表（#160）。
 *
 * 判定优先级（由高到低）：
 * 1. 内置 15 栋/场馆（[BuildingRegistry]）：中文名 / 别名 / 精确字母前缀命中即直签楼栋坐标；
 * 2. 用户手动规则（[manualBindings]）：先查整栋前缀规则，再查规范化原名规则；
 * 3. 兼容未迁移的非内置单间配置与确认记录（[rooms] / [confirmedRooms]）；
 * 4. 其余未匹配地点 -> 待配 / 兜底 / 拒绝盲签。
 */
class RoomRegistry private constructor(
    val rooms: List<RoomRule>,
    val fallback: FallbackRule,
    /** 用户已确认位置的教室名（大写键）。空集合 = 一间都没确认，全部拒签。 */
    val confirmedRooms: Set<String> = emptySet(),
    /** 非内置地点的手动绑定规则（前缀或规范化原名，#160）。 */
    val manualBindings: List<LocationBinding> = emptyList(),
) {

    /**
     * 单个地点的教学楼粒度解析结果（与兜底开关无关，#160）。
     *
     * 只是 [verdict] 与整学期扫描的**私有实现细节**：嵌套在 [RoomRegistry] 内且为
     * `private`，不对外导出，也不再有公开函数返回它。外部只能读 [RoomVerdict]。
     */
    private sealed class LocationResolution {
        /** 命中内置 15 栋/场馆：若有用户坐标覆盖则优先用覆盖值，否则用内置默认点。 */
        data class BuiltInBuilding(
            val rawLocation: String,
            val building: Building,
            val coords: SignCoordinates,
            val overridden: Boolean = false,
            val verified: Boolean = false,
        ) : LocationResolution()

        /** 未命中内置 15 栋，但命中用户手动规则（或未迁出的非内置已确认单间）。 */
        data class ManualBound(
            val rawLocation: String,
            val rule: LocationRuleSpec,
            val buildingName: String,
            val coords: SignCoordinates,
            val verified: Boolean = false,
        ) : LocationResolution()

        /** 未命中内置 15 栋，也未命中任何可用手动规则。 */
        data class Unmatched(
            val rawLocation: String,
            val suggestedRule: LocationRuleSpec,
        ) : LocationResolution()
    }

    private val normalizedConfirmedRooms: Set<String> =
        confirmedRooms.map { BuildingRegistry.normalizeName(it) }.filter { it.isNotEmpty() }.toSet()

    private val prefixBindings: Map<String, LocationBinding> =
        manualBindings
            .filter { it.kind == LocationBindingKind.PREFIX && it.normalizedKey.isNotEmpty() }
            .associateBy { it.normalizedKey }

    private val exactBindings: Map<String, LocationBinding> =
        manualBindings
            .filter { it.kind == LocationBindingKind.EXACT_NAME && it.normalizedKey.isNotEmpty() }
            .associateBy { it.normalizedKey }

    private val buildingOverrides: Map<String, LocationBinding> =
        manualBindings
            .filter { it.kind == LocationBindingKind.BUILDING && it.normalizedKey.isNotEmpty() }
            .associateBy { it.normalizedKey }

    /**
     * 按 #160 教学楼粒度解析地点（不涉及兜底开关）：
     * 1. 内置 15 栋/场馆（中文名 / 别名 / 精确字母前缀）永远优先；
     * 2. 非内置地点先查手动前缀规则（连续字母 + `-`/空白 + 后续字符），再查手动原名规则；
     * 3. 兼容未迁移的非内置已确认单间 [RoomRule.Configured]；
     * 4. 其余均返回 [LocationResolution.Unmatched] 并携带建议绑定粒度。
     *
     * `private`：判定只通过 [verdict] 对外表达，本类型不是公开 API。
     */
    private fun resolve(location: String?): LocationResolution? {
        val text = trimLocation(location)
        if (text.isEmpty()) return null
        val building = BuildingRegistry.match(text)
        if (building != null) {
            val override = buildingOverrides[building.name]
            return if (override != null) {
                LocationResolution.BuiltInBuilding(
                    rawLocation = text,
                    building = building,
                    coords = override.coords(),
                    overridden = true,
                    verified = override.verified,
                )
            } else {
                LocationResolution.BuiltInBuilding(
                    rawLocation = text,
                    building = building,
                    coords = building.coords(),
                )
            }
        }
        val prefix = canonicalPrefixOf(text)
        if (prefix != null) {
            prefixBindings[prefix]?.let { bound ->
                return LocationResolution.ManualBound(
                    rawLocation = text,
                    rule = LocationRuleSpec(LocationBindingKind.PREFIX, prefix, text),
                    buildingName = bound.buildingName,
                    coords = bound.coords(),
                    verified = bound.verified,
                )
            }
        }
        val normalized = BuildingRegistry.normalizeName(text)
        exactBindings[normalized]?.let { bound ->
            return LocationResolution.ManualBound(
                rawLocation = text,
                rule = LocationRuleSpec(LocationBindingKind.EXACT_NAME, normalized, text),
                buildingName = bound.buildingName,
                coords = bound.coords(),
                verified = bound.verified,
            )
        }
        val legacyRule = bestMatch(text, RoomSource.JASMC)
        if (legacyRule is RoomRule.Configured && isConfirmed(legacyRule.jasmc)) {
            return LocationResolution.ManualBound(
                rawLocation = text,
                rule = LocationRuleSpec(
                    LocationBindingKind.EXACT_NAME,
                    BuildingRegistry.normalizeName(legacyRule.jasmc),
                    text,
                ),
                buildingName = "",
                coords = legacyRule.coords(),
                verified = legacyRule.verified,
            )
        }
        val suggested = bindingRuleOf(text) ?: return null
        return LocationResolution.Unmatched(rawLocation = text, suggestedRule = suggested)
    }

    /** 这间教室的位置用户确认过没有。 */
    fun isConfirmed(roomName: String?): Boolean =
        BuildingRegistry.normalizeName(roomName) in normalizedConfirmedRooms

    /** 按 jasmc（或显式 jasdm）匹配**可用的**已登记教室；未命中返回 null。 */
    fun match(location: String?, source: RoomSource = RoomSource.JASMC): RoomRule.Configured? =
        bestMatch(location, source) as? RoomRule.Configured

    private fun bestMatch(location: String?, source: RoomSource): RoomRule? {
        val text = location?.trim().orEmpty()
        if (text.isEmpty()) return null
        val key = text.uppercase()
        val normalized = BuildingRegistry.normalizeName(text)
        return when (source) {
            // 名称通道（#160）：不再过滤 ASLX1109 这类无分隔符代码，按完整规范化原名全等匹配。
            RoomSource.JASMC -> {
                val hits = rooms.filter { BuildingRegistry.normalizeName(it.jasmc) == normalized }
                // 同名两条时已配置优先：用户刚在地图上点完坐标，就该立刻能签。
                hits.firstOrNull { it is RoomRule.Configured } ?: hits.firstOrNull()
            }
            // 代码通道：同样是全等，且只认已登记的非空 jasdm。
            RoomSource.JASDM -> rooms.firstOrNull {
                it is RoomRule.Configured && it.jasdm.trim().isNotEmpty() &&
                    it.jasdm.trim().uppercase() == key
            }
        }
    }

    /**
     * 一次地点判定的唯一实现（#204）：六个分支只在这里出现。
     *
     * 判定口径与 #160 完全一致（越靠前越优先）：
     * 1. 命中内置 15 栋/场馆 -> [RoomVerdictSource.BUILDING_PREFIX]（永远优先，忽略历史单间覆盖）；
     * 2. 命中手动规则（前缀或规范化原名）或非内置已确认单间 -> [RoomVerdictSource.MANUAL_BINDING]；
     * 3. 非内置未确认单间 -> [RoomVerdictSource.ROOM_TABLE] + [RoomRejectReason.UNCONFIRMED_LEGACY]（拒签）；
     * 4. 待配教室 -> [RoomRejectReason.PENDING_ROOM]；
     * 5. 其余 -> 兜底（[RoomVerdictSource.FALLBACK]）或拒绝盲签（[RoomRejectReason.UNMATCHED]）。
     *
     * @param allowFallback 用户是否允许兜底（设置页开关，默认关闭 = 拒绝盲签）
     */
    fun verdict(location: String?, allowFallback: Boolean): RoomVerdict {
        val text = trimLocation(location)
        when (val resolution = resolve(text)) {
            is LocationResolution.BuiltInBuilding -> return RoomVerdict(
                rawLocation = text,
                displayName = text,
                source = if (resolution.overridden) RoomVerdictSource.BUILT_IN_OVERRIDE else RoomVerdictSource.BUILDING_PREFIX,
                buildingName = resolution.building.name,
                coords = resolution.coords,
                canSign = true,
                verified = resolution.verified,
                confirmed = resolution.overridden,
                rejectReason = null,
                suggestion = null,
                binding = if (resolution.overridden) {
                    LocationRuleSpec(LocationBindingKind.BUILDING, resolution.building.name, text)
                } else {
                    null
                },
            )
            is LocationResolution.ManualBound -> return RoomVerdict(
                rawLocation = text,
                displayName = text,
                source = RoomVerdictSource.MANUAL_BINDING,
                buildingName = resolution.buildingName.ifBlank { null },
                coords = resolution.coords,
                canSign = true,
                verified = resolution.verified,
                confirmed = true,
                rejectReason = null,
                suggestion = null,
                binding = resolution.rule,
            )
            is LocationResolution.Unmatched -> {
                val rule = bestMatch(text, RoomSource.JASMC)
                if (rule is RoomRule.Configured) {
                    return RoomVerdict(
                        rawLocation = text,
                        displayName = rule.jasmc,
                        source = RoomVerdictSource.ROOM_TABLE,
                        buildingName = null,
                        coords = rule.coords(),
                        canSign = false,
                        verified = rule.verified,
                        confirmed = isConfirmed(rule.jasmc),
                        rejectReason = RoomRejectReason.UNCONFIRMED_LEGACY,
                        suggestion = null,
                    )
                }
                if (rule is RoomRule.Pending) {
                    return RoomVerdict(
                        rawLocation = text,
                        displayName = rule.jasmc,
                        source = RoomVerdictSource.UNMATCHED,
                        buildingName = null,
                        coords = null,
                        canSign = false,
                        verified = false,
                        confirmed = false,
                        rejectReason = RoomRejectReason.PENDING_ROOM,
                        suggestion = bindingRuleOf(text),
                    )
                }
            }
            null -> Unit
        }
        if (fallback.enabled && allowFallback) {
            return RoomVerdict(
                rawLocation = text,
                displayName = text,
                source = RoomVerdictSource.FALLBACK,
                buildingName = null,
                coords = fallback.coords(),
                canSign = true,
                verified = false,
                confirmed = false,
                rejectReason = null,
                suggestion = null,
            )
        }
        return RoomVerdict(
            rawLocation = text,
            displayName = text,
            source = RoomVerdictSource.UNMATCHED,
            buildingName = null,
            coords = null,
            canSign = false,
            verified = false,
            confirmed = false,
            rejectReason = RoomRejectReason.UNMATCHED,
            suggestion = bindingRuleOf(text),
        )
    }

    /**
     * 课表里每一间教室的位置判定（#206：界面只读投影）。
     *
     * 按输入地点名去重、按展示名排序，直接返回 [verdict] 的原始结果：
     * 界面不必再把旧类型翻译一遍，判定与真实签到同源。
     */
    fun scanRoomVerdicts(schedule: SemesterSchedule): List<RoomVerdict> {
        val byKey = LinkedHashMap<String, RoomVerdict>()
        for (item in schedule.items()) {
            val name = trimLocation(item.jasmc)
            if (name.isEmpty()) continue
            val key = normalizeKey(name)
            if (byKey.containsKey(key)) continue
            byKey[key] = verdict(name, allowFallback = false)
        }
        return byKey.values.sortedBy { it.displayName }
    }

    /**
     * 整学期地点扫描（#160）：扫描理论课表与调课课表中的全部排课地点，
     * 独立于今天是星期几、当前第几周与自动值守开关。
     *
     * 返回：
     * - [SemesterLocationScan.unmatched]：未匹配地点及建议绑定粒度（前缀或原名）；
     * - [SemesterLocationScan.matchedBuildings]：本学期实际用到的内置 15 栋按楼去重汇总；
     * - [SemesterLocationScan.manualMatched]：已由用户手动规则承接的非内置地点。
     */
    fun scanSemesterLocations(schedule: SemesterSchedule): SemesterLocationScan {
        class BuildingAcc(
            val building: Building,
            val overridden: Boolean,
            val coords: SignCoordinates,
        ) {
            val locationKeys = HashSet<String>()
            val locations = ArrayList<String>()
            var courseCount = 0
        }

        class UnmatchedAcc(val originalName: String, val suggestedRule: LocationRuleSpec) {
            var courseCount = 0
        }

        class ManualAcc(
            val originalName: String,
            val rule: LocationRuleSpec,
            val buildingName: String,
            val coords: SignCoordinates,
        ) {
            var courseCount = 0
        }

        val buildings = LinkedHashMap<String, BuildingAcc>()
        val unmatched = LinkedHashMap<String, UnmatchedAcc>()
        val manual = LinkedHashMap<String, ManualAcc>()

        for (item in schedule.items()) {
            val resolution = resolve(item.jasmc) ?: continue
            val normLocation = BuildingRegistry.normalizeName(item.jasmc)
            when (resolution) {
                is LocationResolution.BuiltInBuilding -> {
                    val acc = buildings.getOrPut(resolution.building.name) {
                        BuildingAcc(resolution.building, resolution.overridden, resolution.coords)
                    }
                    acc.courseCount += 1
                    if (acc.locationKeys.add(normLocation)) {
                        acc.locations.add(resolution.rawLocation)
                    }
                }
                is LocationResolution.ManualBound -> {
                    val dedupKey = resolution.rule.bindingKey + "\u0001" + normLocation
                    val acc = manual.getOrPut(dedupKey) {
                        ManualAcc(
                            originalName = resolution.rawLocation,
                            rule = resolution.rule,
                            buildingName = resolution.buildingName,
                            coords = resolution.coords,
                        )
                    }
                    acc.courseCount += 1
                }
                is LocationResolution.Unmatched -> {
                    val dedupKey = resolution.suggestedRule.bindingKey + "\u0001" + normLocation
                    val acc = unmatched.getOrPut(dedupKey) {
                        UnmatchedAcc(
                            originalName = resolution.rawLocation,
                            suggestedRule = resolution.suggestedRule,
                        )
                    }
                    acc.courseCount += 1
                }
            }
        }

        val buildingOrder = BuildingRegistry.all.withIndex().associate { (index, b) -> b.name to index }
        val sortedBuildings = buildings.values
            .sortedBy { buildingOrder[it.building.name] ?: Int.MAX_VALUE }
            .map { MatchedBuilding(it.building, it.locations.toList(), it.courseCount, it.overridden, it.coords) }
        val sortedUnmatched = unmatched.values
            .sortedBy { it.originalName }
            .map { UnmatchedLocation(it.originalName, it.suggestedRule, it.courseCount) }
        val sortedManual = manual.values
            .sortedBy { it.originalName }
            .map { ManualMatchedLocation(it.originalName, it.rule, it.buildingName, it.coords, it.courseCount) }

        return SemesterLocationScan(
            unmatched = sortedUnmatched,
            matchedBuildings = sortedBuildings,
            manualMatched = sortedManual,
        )
    }

    /**
     * 扫描课表里所有未匹配的地点（保留 week 过滤给早间同步使用；整学期扫描请走 [scanSemesterLocations]）。
     */
    fun scanPendingRooms(schedule: SemesterSchedule, week: Int? = null): List<String> {
        val pending = LinkedHashSet<String>()
        for (item in schedule.items()) {
            if (week != null && week !in WeekResolver.resolve(item).weeks) continue
            // 待配地点名就是去空白后的原名；仅空白跳过（#160 不再过滤无分隔符教室代码）。
            val name = trimLocation(item.jasmc)
            if (name.isEmpty()) continue
            val resolution = resolve(name)
            if (resolution !is LocationResolution.Unmatched) continue
            if (bestMatch(name, RoomSource.JASMC) != null) continue
            pending.add(name)
        }
        return pending.filter { it.isNotEmpty() }.sorted()
    }

    companion object {

        /** 教室代码形态：连续字母紧跟连续数字，中间没有分隔符。 */
        private val JASDM_SHAPE = Regex("^[A-Z]{2,}\\d{2,}$")

        /** 这个值长得像教室代码 jasdm 吗？是的话不能当教室名参与匹配。 */
        fun looksLikeJasdm(location: String?): Boolean {
            val text = location?.trim().orEmpty()
            if (text.isEmpty()) return false
            return JASDM_SHAPE.matches(text.uppercase())
        }

        private fun isWhitespaceChar(ch: Char): Boolean =
            ch.isWhitespace() || ch == '\u00a0' || ch == '　'

        private fun trimLocation(location: String?): String =
            location?.trim { isWhitespaceChar(it) }.orEmpty()

        /**
         * 从「连续 ASCII 字母 + (`-` 或空白) + 后续非空字符」提取规范化大写前缀（如 `TY-101` / `TY 203` -> `"TY"`）。
         * 无分隔符代码（`ASLX1109`）、纯中文（`体育馆`）或分隔符后无后续字符（`TY-`）均返回 null。
         */
        fun canonicalPrefixOf(location: String?): String? {
            val text = trimLocation(location)
            if (text.isEmpty()) return null
            val letters = text.takeWhile { it in 'A'..'Z' || it in 'a'..'z' }
            if (letters.isEmpty() || letters.length == text.length) return null
            val sep = text[letters.length]
            if (sep != '-' && !isWhitespaceChar(sep)) return null
            var restStart = letters.length + 1
            while (restStart < text.length && isWhitespaceChar(text[restStart])) {
                restStart += 1
            }
            if (restStart >= text.length) return null
            return letters.uppercase()
        }

        /** 推导非内置地点应采用的手动绑定规则粒度（前缀规则 vs 仅原名规则）；空白返回 null。 */
        fun bindingRuleOf(location: String?): LocationRuleSpec? {
            val text = trimLocation(location)
            if (text.isEmpty()) return null
            val prefix = canonicalPrefixOf(text)
            if (prefix != null) {
                return LocationRuleSpec(
                    kind = LocationBindingKind.PREFIX,
                    key = prefix,
                    sampleLocation = text,
                )
            }
            val normalized = BuildingRegistry.normalizeName(text)
            if (normalized.isEmpty()) return null
            return LocationRuleSpec(
                kind = LocationBindingKind.EXACT_NAME,
                key = normalized,
                sampleLocation = text,
            )
        }

        /** 教室名归一化键：去空白 + 转大写（教务大小写不稳，`bx-202` 与 `BX-202` 是同一间）。 */
        fun normalizeKey(roomName: String?): String = roomName?.trim().orEmpty().uppercase()

        /** 显式构造：配置来自 StateStore，不在代码里写死名单。 */
        fun of(
            rooms: List<RoomRule>,
            fallback: FallbackRule = FallbackRule(),
            confirmedRooms: Set<String> = emptySet(),
            manualBindings: List<LocationBinding> = emptyList(),
        ): RoomRegistry = RoomRegistry(
            rooms = rooms.toList(),
            fallback = fallback,
            confirmedRooms = confirmedRooms.map { normalizeKey(it) }.filter { it.isNotEmpty() }.toSet(),
            manualBindings = manualBindings.toList(),
        )

        /**
         * 出厂配置：**教室表为空**。
         *
         * 2026-12-01 用户拍板：「不需要这张表了，把这张表彻底删除」。
         * 被删掉的是 25 间写死教室 —— 它们的坐标不是这 25 间教室的坐标，而是旧 4 片区的
         * 4 个点原样复制，与楼体实际位置差 57~327m（博识楼 294m、博学楼 327m）。
         * 带着这种点「看起来有坐标」，比空表更危险：空表会拒签，错点会签到。
         *
         * 现在唯一的位置来源是课表 + 地图选点：同步出课表 -> 确认清单列出每一间 ->
         * 用户在地图上点 -> 落成教室条目并确认。出厂没有任何坐标，也就没有任何可盲签的点。
         */
        fun builtIn(): RoomRegistry = of(rooms = emptyList(), fallback = FallbackRule())

        /**
         * 已废弃的 4 个旧片区默认坐标，按文件里的字面量保存。
         *
         * 收在这里只为一件事：v4 -> v5/v6 迁移要**只**清掉「坐标恰好等于这些字面量」的条目，
         * 用户自己在地图上点过的坐标必须原样保留。数值来源是 `config/sign_config.json`
         * 的 4 个片区，与删除前内置教室表逐位一致。
         *
         * 不要把四个点都当成待纠偏的 GCJ，也不要都改写成 WGS。`BW_BX`、`BS` 与实签点同向，
         * 已经是 WGS-84；`M_H`、`QYT_THT` 没有这组证据，再走 `gcjToWgs` 会偏出约 400 米。
         * 删除旧条目靠的是字面量全等，运行时不会按这张表去转换。
         */
        val deprecatedRegionDefaults: List<Pair<Double, Double>> = listOf(
            30.568142 to 103.969406, // BW_BX（也是 fallback）
            30.567822 to 103.97127, // BS
            30.56483 to 103.96864, // M_H
            30.564713 to 103.969864, // QYT_THT
        )

        /** 判定经纬度是否「就是这个旧默认点」：容差 1e-6 度（约 0.1 m），远小于人手点选的不确定性。 */
        fun matchesDeprecatedRegionDefault(
            latitude: Double,
            longitude: Double,
            tolerance: Double = 1e-6,
        ): Boolean = deprecatedRegionDefaults.any { (lat, lon) ->
            kotlin.math.abs(lat - latitude) <= tolerance && kotlin.math.abs(lon - longitude) <= tolerance
        }
    }
}

/** 一个学期的课表：理论课表 + 调课课表。扫描与「今天有哪几门课」都以它为入口。 */
data class SemesterSchedule(
    val theorySchedule: List<CourseScheduleItem> = emptyList(),
    val changeSchedule: List<CourseScheduleItem> = emptyList(),
) {
    fun items(): List<CourseScheduleItem> = theorySchedule + changeSchedule
}
