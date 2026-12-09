package edu.swun.aci.app.ui

import edu.swun.aci.signer.BuildingRegistry
import edu.swun.aci.signer.LocationBindingKind
import edu.swun.aci.signer.LocationRuleSpec
import edu.swun.aci.signer.RoomRegistry
import edu.swun.aci.signer.RoomVerdict
import edu.swun.aci.signer.RoomVerdictSource
import edu.swun.aci.signer.SemesterLocationScan
import edu.swun.aci.signer.SignCoordinates
import edu.swun.aci.signer.SignerConfig

/**
 * 「我的 › 教学楼位置」和课程进度抽屉的纯投影（#162）。
 *
 * 数据只来自 [RoomRegistry.scanSemesterLocations] 与 [RoomRegistry.verdict]。
 * 这里不读旧的单间表，也不产生 Android 类型，JVM 单测可以直接断言两段列表、
 * 入口副标题、课程三态和地图选点提示。
 */

/** 意外地点胶囊的颜色：未匹配琥珀，已手动绑定淡绿。 */
enum class LocationRowTone {
    AMBER,
    GREEN,
}

/** 置顶「意外地点」里的一条。点它会打开这一个原名的地图选点。 */
data class UnexpectedLocationRow(
    val originalName: String,
    val tone: LocationRowTone,
    /** 手动绑定的粒度说明，例如「整栋前缀 TY」「仅原名 体育馆」。未匹配为空。 */
    val note: String,
    val courseCount: Int,
    val detail: String,
)

/**
 * 下方只读楼栋。只包含本学期课表实际用到的内置教学楼，按楼去重。
 * [clickable] 恒为 false：没有箭头，也不能再选点。
 */
data class MatchedBuildingRow(
    val buildingName: String,
    val locations: List<String>,
    val courseCount: Int,
    val detail: String,
    val clickable: Boolean = false,
    val overridden: Boolean = false,
    val coords: SignCoordinates? = null,
)

/** 教学楼位置页的两段。某一段为空时对应卡片不占高度。 */
data class BuildingLocationProjection(
    val unexpected: List<UnexpectedLocationRow>,
    val matchedBuildings: List<MatchedBuildingRow>,
) {
    val showUnexpectedCard: Boolean get() = unexpected.isNotEmpty()
    val showMatchedCard: Boolean get() = matchedBuildings.isNotEmpty()
}

/** 课程进度抽屉里一间教室的三态。手动绑定可签，不能再当成「没坐标」。 */
enum class CourseRoomKind {
    BUILT_IN,
    MANUAL_BOUND,
    UNMATCHED,
}

data class CourseRoomPresentation(
    val kind: CourseRoomKind,
    val buildingName: String,
    /** 为 false 时进度抽屉走原有的「签不了」时间轴。 */
    val signable: Boolean,
    /** null 表示不画选点按钮。内置楼栋必须是 null。 */
    val pickButtonLabel: String?,
    /** 徽标下方的一行；空串表示不画。 */
    val statusText: String,
    /** 内置 15 栋为 false，地图选点不得打开。 */
    val editable: Boolean,
    /**
     * 未匹配地点这一次选点会记住的范围，例如「整栋前缀 TY」「仅原名 体育馆」。
     * 其它状态为空：内置楼栋没有选点，手动绑定的范围写在 [statusText] 里。
     */
    val bindingNote: String = "",
)

/** 地图选点抽屉的标题和提示。两者都要说出这次会记住什么。 */
data class MapPickerCopy(
    val title: String,
    val hint: String,
)

fun projectBuildingLocationPage(scan: SemesterLocationScan?): BuildingLocationProjection {
    if (scan == null) return BuildingLocationProjection(emptyList(), emptyList())
    val unexpected = ArrayList<UnexpectedLocationRow>()
    for (row in scan.unmatched) {
        unexpected.add(
            UnexpectedLocationRow(
                originalName = row.originalName,
                tone = LocationRowTone.AMBER,
                note = "",
                courseCount = row.courseCount,
                detail = locationDetail("", row.courseCount),
            ),
        )
    }
    for (row in scan.manualMatched) {
        val note = bindingGranularityNote(row.rule)
        unexpected.add(
            UnexpectedLocationRow(
                originalName = row.originalName,
                tone = LocationRowTone.GREEN,
                note = note,
                courseCount = row.courseCount,
                detail = locationDetail(note, row.courseCount),
            ),
        )
    }
    val matched = scan.matchedBuildings.map { building ->
        MatchedBuildingRow(
            buildingName = building.building.name,
            locations = building.locations,
            courseCount = building.courseCount,
            detail = matchedBuildingDetail(building.locations, building.courseCount),
            clickable = false,
            overridden = building.overridden,
            coords = building.coords,
        )
    }
    return BuildingLocationProjection(unexpected, matched)
}

/**
 * 课程进度抽屉里一间教室的三态（#206）。
 *
 * 输入是 [RoomRegistry.verdict] 的那一份判定；这里只按来源/可签性/展示名拼文案，
 * 不再自己重走一遍解析。`verdict == null` 与空地点判定等价（无选点按钮）。
 *
 * 调用方一律用 `allowFallback = false`：兜底是签到链的判断，位置页展示的是
 * 「这个地点绑没绑」，不能因为兜底开关把未匹配画成可签（与 [RoomRegistry.verdict] 口径一致）。
 */
fun courseRoomPresentation(verdict: RoomVerdict?): CourseRoomPresentation {
    if (verdict == null) {
        return CourseRoomPresentation(
            kind = CourseRoomKind.UNMATCHED,
            buildingName = "",
            signable = false,
            pickButtonLabel = null,
            statusText = "",
            editable = false,
        )
    }
    return when (verdict.source) {
        RoomVerdictSource.BUILDING_PREFIX -> CourseRoomPresentation(
            kind = CourseRoomKind.BUILT_IN,
            buildingName = verdict.buildingName.orEmpty(),
            signable = verdict.canSign,
            pickButtonLabel = null,
            statusText = "已自动匹配 · " + verdict.buildingName.orEmpty(),
            editable = false,
        )
        RoomVerdictSource.BUILT_IN_OVERRIDE -> CourseRoomPresentation(
            kind = CourseRoomKind.BUILT_IN,
            buildingName = verdict.buildingName.orEmpty(),
            signable = verdict.canSign,
            pickButtonLabel = null,
            statusText = "手动改点 · " + verdict.buildingName.orEmpty(),
            editable = false,
        )
        RoomVerdictSource.MANUAL_BINDING -> {
            val note = bindingNoteOf(verdict)
            val place = verdict.buildingName.orEmpty().trim()
            val status = if (place.isEmpty()) {
                "已手动绑定 · " + note
            } else {
                "已手动绑定 · " + place + " · " + note
            }
            CourseRoomPresentation(
                kind = CourseRoomKind.MANUAL_BOUND,
                buildingName = place,
                signable = verdict.canSign,
                pickButtonLabel = "更换绑定",
                statusText = status,
                editable = true,
            )
        }
        RoomVerdictSource.ROOM_TABLE,
        RoomVerdictSource.FALLBACK,
        RoomVerdictSource.UNMATCHED,
        -> {
            // 优先用判定自带的规则；旧未确认单间（ROOM_TABLE）与空地点没有建议时
            // 回退 bindingRuleOf，与 [RoomVerdict.suggestion] 同口径。
            val rule = presentationRuleOf(verdict)
            if (rule == null) {
                CourseRoomPresentation(
                    kind = CourseRoomKind.UNMATCHED,
                    buildingName = verdict.buildingName.orEmpty(),
                    signable = verdict.canSign,
                    pickButtonLabel = null,
                    statusText = "",
                    editable = false,
                )
            } else {
                CourseRoomPresentation(
                    kind = CourseRoomKind.UNMATCHED,
                    buildingName = verdict.buildingName.orEmpty(),
                    signable = verdict.canSign,
                    pickButtonLabel = "去地图选点",
                    statusText = "",
                    editable = true,
                    bindingNote = bindingGranularityNote(rule),
                )
            }
        }
    }
}

/**
 * 手动绑定那行状态里的粒度说明。
 *
 * 优先用 [RoomVerdict.binding]（判定命中的那条规则）。迁移会把已确认的旧单间写成
 * `EXACT_NAME:TY-101`，按名字形状重猜会错误放大成 `PREFIX:TY`（#206）。
 */
private fun bindingNoteOf(verdict: RoomVerdict): String {
    val rule = presentationRuleOf(verdict)
    return if (rule == null) "" else bindingGranularityNote(rule)
}

/**
 * 展示用的绑定粒度规则。
 *
 * 先读判定自带的 [RoomVerdict.binding]（MANUAL_BINDING 命中哪条就是哪条），再读
 * [RoomVerdict.suggestion]（未匹配置），最后才按名字回退 [RoomRegistry.bindingRuleOf]。
 * 迁移写下的 `EXACT_NAME:TY-101` 必须显示「仅原名 TY-101」，不能重猜成整栋前缀（#206）。
 */
private fun presentationRuleOf(verdict: RoomVerdict): LocationRuleSpec? =
    verdict.binding ?: verdict.suggestion ?: RoomRegistry.bindingRuleOf(verdict.rawLocation)

/** 课程进度抽屉选点按钮下的那一行。未匹配说清「还没绑定」，手动绑定说清可以再改。 */
fun coursePickFooter(kind: CourseRoomKind): String = when (kind) {
    CourseRoomKind.MANUAL_BOUND -> "已记住的位置会用于这个地点以后的课。点错了可以再选一次。"
    CourseRoomKind.UNMATCHED -> "签不上是因为这个地点还没有绑定，和网络、账号都无关。"
    CourseRoomKind.BUILT_IN -> ""
}

fun bindingGranularityNote(rule: LocationRuleSpec): String = when (rule.kind) {
    LocationBindingKind.PREFIX -> "整栋前缀 " + rule.key
    LocationBindingKind.EXACT_NAME -> "仅原名 " + rule.key
    LocationBindingKind.BUILDING -> "整栋覆盖 " + rule.key
}

/**
 * 地图选点标题与提示。
 * `TY-101` 会写出「本次会记住整栋前缀 TY」；`体育馆` / `ASLX1109` 会写出「本次只记住原名 …」。
 */
fun mapPickerCopy(roomName: String): MapPickerCopy {
    val rule = RoomRegistry.bindingRuleOf(roomName)
    if (rule == null) {
        val name = roomName.trim()
        return MapPickerCopy(
            title = "给 " + name + " 选所在楼栋",
            hint = "点上面的楼栋标签，地图会移过去；选好后确认一次。",
        )
    }
    val memory = when (rule.kind) {
        LocationBindingKind.PREFIX -> "本次会记住整栋前缀 " + rule.key
        LocationBindingKind.EXACT_NAME -> "本次只记住原名 " + rule.key
        LocationBindingKind.BUILDING -> "本次会覆盖整栋 " + rule.key
    }
    val short = when (rule.kind) {
        LocationBindingKind.PREFIX -> "整栋前缀 " + rule.key
        LocationBindingKind.EXACT_NAME -> "仅原名 " + rule.key
        LocationBindingKind.BUILDING -> "整栋覆盖 " + rule.key
    }
    return MapPickerCopy(
        title = "给 " + rule.sampleLocation + " 选所在楼栋（" + short + "）",
        hint = memory + "。点上面的楼栋标签，地图会移过去；选好后确认一次。",
    )
}

/**
 * 打开地图时的初始坐标。只认 [SignerConfig.manualBindings] 里对得上的那条。
 * 旧单间表里的坐标不参与；内置 15 栋不可编辑，返回 null。
 */
fun mapPickerInitial(config: SignerConfig, roomName: String): SignCoordinates? {
    val rule = RoomRegistry.bindingRuleOf(roomName) ?: return null
    if (BuildingRegistry.match(rule.sampleLocation) != null) return null
    val wanted = when (rule.kind) {
        LocationBindingKind.PREFIX -> rule.key.trim().uppercase()
        LocationBindingKind.EXACT_NAME -> BuildingRegistry.normalizeName(rule.key)
        LocationBindingKind.BUILDING -> BuildingRegistry.match(rule.key)?.name ?: rule.key.trim()
    }
    val binding = config.manualBindings.firstOrNull {
        it.kind == rule.kind && it.normalizedKey == wanted
    } ?: return null
    return binding.coords()
}

private fun locationDetail(note: String, courseCount: Int): String {
    val count = "本学期 " + courseCount + " 节"
    return if (note.isBlank()) count else note + " · " + count
}

private fun matchedBuildingDetail(locations: List<String>, courseCount: Int): String {
    val places = locations.joinToString("、")
    val count = courseCount.toString() + " 节"
    return if (places.isBlank()) count else places + " · " + count
}
