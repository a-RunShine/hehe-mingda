package edu.swun.aci.app.ui

import edu.swun.aci.app.data.DutyBlocker
import edu.swun.aci.app.data.DutyBlockerKind
import edu.swun.aci.app.notify.NotificationDeepLinks
import edu.swun.aci.app.probe.DutyLocalWarning
import edu.swun.aci.app.probe.DutyRemediationAction
import edu.swun.aci.app.probe.DutyStatus
import edu.swun.aci.app.probe.DutyStatusEngine
import edu.swun.aci.app.probe.DutyWarningKind
import edu.swun.aci.signer.BuildingRegistry
import edu.swun.aci.signer.CampusMap
import edu.swun.aci.signer.DailyEvent
import edu.swun.aci.signer.DailyScheduleSnapshot
import edu.swun.aci.signer.LocationBinding
import edu.swun.aci.signer.LocationRuleSpec
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.RoomRegistry
import edu.swun.aci.signer.RoomRejectReason
import edu.swun.aci.signer.RoomVerdict
import edu.swun.aci.signer.RoomVerdictSource
import edu.swun.aci.signer.SemesterSchedule
import edu.swun.aci.signer.SignCoordinates
import edu.swun.aci.signer.SignRecord
import edu.swun.aci.signer.SignerConfig
import edu.swun.aci.signer.WindowSpan
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 先锋验收面板的纯 JVM 状态与校验逻辑。
 *
 * 为什么独立成一层：界面里的每个判断——现在能不能值守、填的坐标合法吗、这条记录怎么显示——
 * 过去写在 Composable 里，JVM 单测碰不到。收到这里之后边界（差 1 秒、跨零点、负数、
 * 损坏数字）都能被钉住，真机只剩组装与系统副作用。
 */
enum class PioneerTab(val label: String) {
    TODAY("今日控制"),
    ROOMS_CONFIG("教室配置"),
    RECORDS("记录日志"),
    AUTH_PROBE("登录探活"),
}

/** 此刻对可签时段的操作权限；Active 才允许手工进入该时段的守值。 */
sealed class WindowControlState {
    data class Active(val span: WindowSpan) : WindowControlState()
    data class Upcoming(val span: WindowSpan) : WindowControlState()
    data object None : WindowControlState()
}

/**
 * 判定现在是否在某个可签时段内，或最近一个尚未开始的时段。
 *
 * 跨零点：快照日期可以是今天，也可以是昨天的快照（它的 span 仍在进行中）。
 * 在窗内的判据是 wakeAt <= now < stopAt，与 ScheduleAlarmPlanner 的
 * 「窗口还没收口」口径一致；Upcoming 取 wakeAt 最小且严格晚于 now 的那条。
 */
fun inspectWindowControl(snapshot: DailyScheduleSnapshot?, now: LocalDateTime): WindowControlState {
    if (snapshot == null) return WindowControlState.None
    val today = now.toLocalDate()
    // 昨日快照只有当某条 span 还没收口时仍算「进行中」；过期的昨日快照是垃圾数据。
    val usable = snapshot.date == today.minusDays(1) && snapshot.spans.any { now.isBefore(it.stopAt) }
    if (snapshot.date != today && !usable) return WindowControlState.None

    val active = snapshot.spans.firstOrNull { !now.isBefore(it.wakeAt) && now.isBefore(it.stopAt) }
    if (active != null) return WindowControlState.Active(active)
    val upcoming = snapshot.spans.filter { now.isBefore(it.wakeAt) }.minByOrNull { it.wakeAt }
    return if (upcoming != null) WindowControlState.Upcoming(upcoming) else WindowControlState.None
}

/** 校验结果：失败必须带一句人话，而不是静默把坏数字改成 0。 */
sealed class ValidationOutcome<out T> {
    data class Valid<T>(val value: T) : ValidationOutcome<T>()
    data class Invalid(val message: String) : ValidationOutcome<Nothing>()
}

/**
 * 确认清单上的一行（教室配置页用）。
 *
 * [coordText] 为「待地图选点」时表示连楼栋都查不到。能否签一律看 [allowed]；
 * [confirmed] 只是旧确认数据的读取兼容，不再决定拒签，也不再作为界面主状态。
 */
data class RoomConfirmRow(
    val roomName: String,
    val buildingName: String?,
    val coordText: String,
    val sourceLabel: String,
    val confirmed: Boolean,
    val verified: Boolean,
    /**
     * 现在能不能签（#152）。
     *
     * 已知楼栋即使没点过图也是 true（[RoomVerdict.canSign] 的透传）。界面据此
     * 决定「待定位」是个待办还是一条既成事实，不再自己重算一遍规则。
     */
    val allowed: Boolean = false,
    /**
     * 命中的手动绑定规则（仅手动绑定行非空）。
     *
     * 展示粒度必须读它：迁移产出的 `EXACT_NAME:TY-101` 不能按名字形状重猜成
     * `PREFIX:TY`（#206）。
     */
    val binding: LocationRuleSpec? = null,
    /** 这一行是「手动绑定规则本身」，而不是被这条规则命中的某间课表教室。 */
    val isBindingRule: Boolean = false,
)

/**
 * 课表里全部教室的确认清单。
 *
 * 课表还没同步出来时退回教室表本身。行数据直接来自 [RoomRegistry.verdict]（#206）：
 * 来源标签、能否签、展示名都取自同一个 [RoomVerdict]，界面不再重算。
 *
 * 当前唯一的绑定来源是 [SignerConfig.manualBindings]（地图选点）。它不一定出现在
 * 课表里（例如用户先点了图、还没同步到那门课），所以这里无条件并入，并按绑定身份
 * 去重：同一条规则如果已经由课表行展示（`verdict.binding`），就不再单列。
 */
fun roomConfirmRows(config: SignerConfig, schedule: SemesterSchedule?): List<RoomConfirmRow> {
    val registry = config.roomRegistry()
    val verdicts = if (schedule != null && schedule.items().isNotEmpty()) {
        registry.scanRoomVerdicts(schedule)
    } else {
        config.rooms.map { registry.verdict(it.jasmc, allowFallback = false) }
            .distinctBy { RoomRegistry.normalizeKey(it.displayName) }
            .sortedBy { it.displayName }
    }
    val verdictRows = verdicts.map { verdict ->
        RoomConfirmRow(
            roomName = verdict.displayName,
            buildingName = verdict.buildingName,
            coordText = coordsTextOf(verdict.coords),
            sourceLabel = sourceLabelOf(verdict),
            confirmed = verdict.confirmed,
            verified = verdict.verified,
            allowed = verdict.canSign,
            binding = verdict.binding,
        )
    }
    val representedBindings = verdictRows.mapNotNull { it.binding?.bindingKey }.toSet()
    val bindingRows = config.manualBindings
        .distinctBy { it.kind to it.normalizedKey }
        .mapNotNull { binding ->
            if (binding.normalizedKey.isEmpty()) return@mapNotNull null
            val rule = LocationRuleSpec(binding.kind, binding.key, binding.key)
            if (rule.bindingKey in representedBindings) return@mapNotNull null
            RoomConfirmRow(
                roomName = binding.key,
                buildingName = binding.buildingName.ifBlank { null },
                coordText = coordsTextOf(binding.coords()),
                sourceLabel = if (binding.verified) "手动绑定 · 已实测" else "手动绑定",
                confirmed = true,
                verified = binding.verified,
                allowed = true,
                binding = rule,
                isBindingRule = true,
            )
        }
    return (verdictRows + bindingRows).sortedBy { it.roomName }
}

/** 只读清单的坐标文案；没有坐标时如实写「待地图选点」。 */
private fun coordsTextOf(coords: SignCoordinates?): String =
    coords?.let { it.latitude.toString() + "/" + it.longitude + " ±" + it.accuracy + "m" }
        ?: "待地图选点"

private fun sourceLabelOf(verdict: RoomVerdict): String = when (verdict.source) {
    RoomVerdictSource.ROOM_TABLE -> if (verdict.verified) "教室表 · 已实测" else "教室表 · 未实测"
    RoomVerdictSource.MANUAL_BINDING -> if (verdict.verified) "手动绑定 · 已实测" else "手动绑定"
    RoomVerdictSource.BUILDING_PREFIX -> "楼栋估算 · " + (verdict.buildingName ?: "未知楼栋")
    RoomVerdictSource.BUILT_IN_OVERRIDE -> "手动改点 · " + (verdict.buildingName ?: "未知楼栋")
    RoomVerdictSource.FALLBACK, RoomVerdictSource.UNMATCHED -> "未知楼栋 · 需选点"
}

/**
 * 「地点清单（调试）」表头统计。
 *
 * 按 [RoomConfirmRow.allowed] 数「可签 / 拒签」。旧文案「已标记 / 未标记」来自
 * #207 已删除的确认动作，继续显示会把可签的内置楼栋画成待办（CODING_STANDARDS #4）。
 */
fun roomConfirmSummary(rows: List<RoomConfirmRow>): String {
    val signable = rows.count { it.allowed }
    return "共 " + rows.size + " 间，可签 " + signable + " 间，拒签 " + (rows.size - signable) + " 间。"
}

/** 每行的主状态：能否签。 */
fun roomConfirmStatusLabel(row: RoomConfirmRow): String = if (row.allowed) "可签" else "拒签"

/**
 * 首页调试清单里一条课表的来源/可签文案（#206）。
 *
 * 六个分支从旧 `decide()` 的六种子类型改成读 [RoomVerdict] 的
 * `source` + `rejectReason`；文案逐字保留，便于用单测证明「只是换了数据来源」。
 */
fun debugRoomLabel(verdict: RoomVerdict): String = when (verdict.source) {
    RoomVerdictSource.BUILDING_PREFIX -> "教室 " + verdict.displayName +
        "（楼栋估算 " + (verdict.buildingName ?: "未知楼栋") + "）"
    RoomVerdictSource.BUILT_IN_OVERRIDE -> "教室 " + verdict.displayName +
        "（手动改点 " + (verdict.buildingName ?: "未知楼栋") + "）"
    RoomVerdictSource.MANUAL_BINDING -> "教室 " + verdict.displayName
    RoomVerdictSource.ROOM_TABLE -> "教室 " + verdict.displayName +
        (verdict.buildingName?.let { "（推测" + it + "）" }.orEmpty()) + " · 未匹配，拒签"
    RoomVerdictSource.FALLBACK -> "未匹配教室 · 走兜底坐标"
    RoomVerdictSource.UNMATCHED -> when (verdict.rejectReason) {
        RoomRejectReason.PENDING_ROOM -> "待配教室 " + verdict.displayName + "（拒绝盲签）"
        else -> "未匹配教室（拒绝盲签）"
    }
}

/**
 * 地图选点落盘：按 [RoomRegistry.bindingRuleOf] 写成一条手动绑定（#161）。
 *
 * `TY-101` / `TY 203` 记整栋前缀 `TY`；`体育馆`、`ASLX1109` 这类没有分隔符的地点只记规范化原名。
 * 同一 `(kind, normalizedKey)` 再次选点就地覆盖，不新增第二条。内置 15 栋直接拒绝，
 * 不写手动绑定，也不再往旧的单间表里塞覆盖坐标。
 *
 * 返回 [ValidationOutcome.Invalid] 时不改 [config]。落盘后 `verified` 一律是 false：
 * 图上点的是楼在航拍图上的位置，坐标一改，旧的「已实测」就不再描述这个点。
 */
fun applyPickedRoomPoint(
    config: SignerConfig,
    roomName: String,
    latitude: Double,
    longitude: Double,
    accuracy: Int = 30,
    buildingName: String = "",
): ValidationOutcome<SignerConfig> {
    val rule = RoomRegistry.bindingRuleOf(roomName)
        ?: return ValidationOutcome.Invalid("教室名不能为空。")
    if (!latitude.isFinite() || latitude < -90.0 || latitude > 90.0) {
        return ValidationOutcome.Invalid("纬度必须在 -90 ~ 90 之间。")
    }
    if (!longitude.isFinite() || longitude < -180.0 || longitude > 180.0) {
        return ValidationOutcome.Invalid("经度必须在 -180 ~ 180 之间。")
    }
    if (accuracy <= 0) return ValidationOutcome.Invalid("精度必须大于 0 米。")
    if (BuildingRegistry.match(rule.sampleLocation) != null) {
        return ValidationOutcome.Invalid(
            "「" + rule.sampleLocation + "」属于内置教学楼，已自动匹配，不能手动改坐标。",
        )
    }
    val label = buildingName.trim().ifEmpty {
        CampusMap.nearestBuilding(SignCoordinates(latitude, longitude, accuracy))?.first?.name.orEmpty()
    }
    val binding = LocationBinding(
        kind = rule.kind,
        key = rule.key,
        buildingName = label,
        latitude = latitude,
        longitude = longitude,
        accuracy = accuracy,
        verified = false,
    )
    val bindings = config.manualBindings.toMutableList()
    val index = bindings.indexOfFirst {
        it.kind == binding.kind && it.normalizedKey == binding.normalizedKey
    }
    if (index >= 0) {
        bindings[index] = binding
    } else {
        bindings.add(binding)
    }
    return ValidationOutcome.Valid(config.copy(manualBindings = bindings.toList()))
}

/** HH:mm 解析：与 ScheduleAlarmPlanner.parseLocalTime 同口径，但不依赖 Android。 */
internal fun parseHhmm(text: String): Pair<Int, Int>? {
    val parts = text.trim().split(":")
    if (parts.size != 2) return null
    val hour = parts[0].trim().toIntOrNull() ?: return null
    val minute = parts[1].trim().toIntOrNull() ?: return null
    if (hour !in 0..23 || minute !in 0..59) return null
    return hour to minute
}

/** 解析整数文本；失败返回 null，由调用方决定怎么报错。 */
private fun intOrNull(text: String): Int? = text.trim().toIntOrNull()

/** 解析长整数文本；失败返回 null。 */
private fun longOrNull(text: String): Long? = text.trim().toLongOrNull()

/**
 * 保存「全部参数」表单：一次性校验策略、调度数字与兜底坐标，全合法才产出新配置。
 *
 * 为什么每个数字都必须独立解析并且任何一项坏都不返回：把坏数字当 0 是静默损坏的
 * 典型形态——用户以为改了轮询间隔，实际它悄悄变成 0，然后整条值守链每毫秒打一次接口。
 */
fun applyConfigEdit(
    base: SignerConfig,
    dutyEnabled: Boolean,
    morningSyncText: String,
    silentWhenNoClass: Boolean,
    autoReloginEnabled: Boolean,
    acceptTypes: Set<String>,
    allowFallback: Boolean,
    fallbackLatText: String,
    fallbackLngText: String,
    fallbackAccText: String,
    beforeMinText: String,
    afterMinText: String,
    wakeLeadMinText: String,
    mergeGapMinText: String,
    pollIntervalMsText: String,
    pollJitterMsText: String,
    /** 「只在有课时运行」：原型第 2 项，v6 起有真实落点。 */
    onlyClass: Boolean = true,
    /** 「签上后通知我」：原型第 4 项，v6 起有真实落点。 */
    notifyOnResult: Boolean = true,
): ValidationOutcome<SignerConfig> {
    if (parseHhmm(morningSyncText) == null) {
        return ValidationOutcome.Invalid("早间同步时刻必须是 HH:mm（24 小时制）。")
    }
    val before = intOrNull(beforeMinText) ?: return ValidationOutcome.Invalid("课前分钟必须是整数。")
    val after = intOrNull(afterMinText) ?: return ValidationOutcome.Invalid("课后分钟必须是整数。")
    val wakeLead = intOrNull(wakeLeadMinText) ?: return ValidationOutcome.Invalid("唤醒提前量必须是整数。")
    val mergeGap = intOrNull(mergeGapMinText) ?: return ValidationOutcome.Invalid("合并间隔必须是整数。")
    if (before < 0 || after < 0 || wakeLead < 0 || mergeGap < 0) {
        return ValidationOutcome.Invalid("时段分钟不能为负数。")
    }
    val pollInterval = longOrNull(pollIntervalMsText)
        ?: return ValidationOutcome.Invalid("轮询间隔必须是整数毫秒。")
    val pollJitter = longOrNull(pollJitterMsText)
        ?: return ValidationOutcome.Invalid("轮询抖动必须是整数毫秒。")
    if (pollInterval < 1_000L) return ValidationOutcome.Invalid("轮询间隔不得小于 1000 毫秒。")
    if (pollJitter < 0L) return ValidationOutcome.Invalid("轮询抖动不能为负数。")

    // 兜底坐标的数字无论开关是否打开都解析：Switch 一开就生效的坐标
    // 不能在关着的时候悄悄是坏数据。
    val fallbackLat = fallbackLatText.trim().toDoubleOrNull()
        ?: return ValidationOutcome.Invalid("兜底纬度必须是数字。")
    val fallbackLng = fallbackLngText.trim().toDoubleOrNull()
        ?: return ValidationOutcome.Invalid("兜底经度必须是数字。")
    val fallbackAcc = fallbackAccText.trim().toIntOrNull()
        ?: return ValidationOutcome.Invalid("兜底精度必须是整数。")
    // 开关打开时无论 base.fallback.enabled 当前是什么，都要验证并真正启用：
    // 否则从「关闭」切成「打开」只是改了 allowFallback，FallbackRule 仍是 disabled，
    // 开关在运行时是惰性的；越界坐标也会被静默写进配置（spec review minor）。
    if (allowFallback) {
        if (fallbackLat < -90.0 || fallbackLat > 90.0) {
            return ValidationOutcome.Invalid("兜底纬度必须在 -90 ~ 90 之间。")
        }
        if (fallbackLng < -180.0 || fallbackLng > 180.0) {
            return ValidationOutcome.Invalid("兜底经度必须在 -180 ~ 180 之间。")
        }
        if (fallbackAcc <= 0) return ValidationOutcome.Invalid("兜底精度必须大于 0 米。")
    }

    return ValidationOutcome.Valid(
        base.copy(
            dutyEnabled = dutyEnabled,
            morningSyncLocalTime = morningSyncText.trim(),
            silentWhenNoClass = silentWhenNoClass,
            onlyClass = onlyClass,
            notifyOnResult = notifyOnResult,
            autoReloginEnabled = autoReloginEnabled,
            acceptTypes = acceptTypes,
            allowFallback = allowFallback,
            fallback = base.fallback.copy(
                enabled = allowFallback || base.fallback.enabled,
                latitude = fallbackLat, longitude = fallbackLng, accuracy = fallbackAcc,
            ),
            beforeMinutes = before,
            afterMinutes = after,
            wakeLeadMinutes = wakeLead,
            mergeGapMinutes = mergeGap,
            pollIntervalMillis = pollInterval,
            pollJitterMillis = pollJitter,
        ),
    )
}

private val LINE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

/** 把一条可签时段压成一行脱敏摘要；教室用 jasmc，不显示任何身份字段。 */
fun formatSpanSummary(span: WindowSpan, registry: RoomRegistry, now: LocalDateTime): String {
    val state = if (!now.isBefore(span.wakeAt) && now.isBefore(span.stopAt)) "进行中"
    else if (now.isBefore(span.wakeAt)) "待开始"
    else "已结束"
    val roomNames = span.courses.mapNotNull { course ->
        registry.match(course.jasmc)?.jasmc ?: course.room
    }.distinct().joinToString("/")
    return RedactedSummary.scrub(
        "可签时段 " + state + " " + span.wakeAt.format(LINE_TIME) + "~" +
            span.stopAt.format(LINE_TIME) + " · 教室 " + (roomNames.ifEmpty { "未匹配" }),
    )
}

/** 一条已签记录的一行展示（全部经 RedactedSummary.scrub 过滤）。 */
fun formatSignRecordLine(record: SignRecord): String = RedactedSummary.scrub(
    record.courseName + " · " + record.signType + " · 教室 " + record.roomName +
        " · " + Instant.ofEpochMilli(record.signedAtEpochMillis)
        .atZone(ZoneId.systemDefault()).toLocalTime().format(LINE_TIME),
)

/** 一条日事件的一行展示（全部经 RedactedSummary.scrub 过滤）。 */
fun formatDailyEventLine(event: DailyEvent): String = RedactedSummary.scrub(
    Instant.ofEpochMilli(event.atEpochMillis).atZone(ZoneId.systemDefault())
        .toLocalTime().format(LINE_TIME) +
        " [" + event.kind + "] " + event.detail,
)
// ---------------------------------------------------------------------------
// 值守状态（DutyStatus）卡片与异常解决引导的纯展示层（#91 / P3）
// ---------------------------------------------------------------------------
//
// 为什么这一层要单独成纯函数：卡片上有五态文案、主/次阻塞项排序、每类阻塞的
// 一键动作、以及局部告警条。它们过去会散在 Composable 的 if 里，于是「哪个动作
// 挂在哪张卡上」「哪句话在哪种状态下不该出现」只能靠真机肉眼检查。
// 收到这里之后，这些边界全部能在 JVM 单测里被钉死。

/**
 * 一张阻塞项卡片：给用户看的那一份（原因 / 步骤 / 一键动作）。
 *
 * [kind] 原样带上是刻意的：对话框与日志需要它（[DutyRemediationAction.VIEW_CORRUPT_DETAIL]），
 * 而界面只需要 [cause] / [steps] / [action]。
 */
data class DutyBlockerCard(
    val kind: DutyBlockerKind,
    val cause: String,
    val steps: List<String>,
    val action: DutyRemediationAction?,
)

/** 一条局部告警条：文案 + 一键动作（教室类还带 roomName 供深链预选）。 */
data class DutyWarningBanner(
    val kind: DutyWarningKind,
    val message: String,
    val action: DutyRemediationAction?,
    val roomName: String?,
)

/**
 * 「今日控制」页的值守状态卡片模型。
 *
 * [statusHeadline] 是五态里左上角那句短标题；[statusDetail] 是紧随其后的一句细节
 * （等待窗口说「下一个时段几点」，轮询中说「本节已签 N 次」）。
 * 阻塞态的 [blockerCards] 非空；[warnings] 与阻塞态**互不替代**：一条待配教室
 * 不该让整张卡变成红色，它只是下面那行提醒。
 */
data class DutyStatusCardModel(
    /** 类型化状态：界面要判断「现在是什么态」时必须读它，不能拿中文文案反推。 */
    val status: DutyStatus,
    val statusHeadline: String,
    val statusDetail: String,
    val blockerCards: List<DutyBlockerCard>,
    val warnings: List<DutyWarningBanner>,
) {
    /** 卡片是否该用「异常受阻」的样式（红色 + 需要人处理）。 */
    val blocked: Boolean get() = blockerCards.isNotEmpty()

    /** 主阻塞项：卡片上排第一的那条（也是唯一带一键动作的那条）。 */
    val primaryBlocker: DutyBlockerCard? get() = blockerCards.firstOrNull()
}

/** 各状态的左上角标题。穷尽的 when：新增一种状态时编译期就红。 */
fun dutyStatusHeadline(status: DutyStatus): String = when (status) {
    DutyStatus.Disabled -> "已关闭"
    DutyStatus.Syncing -> "同步中"
    is DutyStatus.WarmingUp -> "窗口预热就绪"
    is DutyStatus.WaitingWindow -> "等待窗口中"
    is DutyStatus.Polling -> "轮询中"
    is DutyStatus.Blocked -> "异常受阻"
}

/**
 * 各状态的一句话细节。
 *
 * 阻塞态刻意**不**在这里生成（它走 [DutyBlockerCard]）：把「为什么卡住」压成一句
 * 摘要会让用户只能看到症状、看不到步骤。
 */
fun dutyStatusDetail(status: DutyStatus): String = when (status) {
    DutyStatus.Disabled -> "自动值守当前关闭：不会自动同步课表，也不会自动签到。"
    DutyStatus.Syncing -> "正在后台同步今日课表并重排今日剩余时段。"
    is DutyStatus.WarmingUp -> status.detail
    is DutyStatus.WaitingWindow -> status.detail
    is DutyStatus.Polling -> pollingDetail(status)
    is DutyStatus.Blocked -> "有 " + (1 + status.secondary.size) + " 项需要处理，先从下面第一条开始。"
}

/** 轮询中的细节文案（含「本节已签 N 次，继续防二次点名」）。 */
fun pollingDetail(status: DutyStatus.Polling): String {
    val course = status.courseName.ifBlank { "本节课程" }
    val room = status.roomName?.let { " · 教室 " + it }.orEmpty()
    val lastPoll = status.lastPollAtText?.let { " · 最近探测 " + it }.orEmpty()
    val health = status.lastHealthWire?.let { " · 健康 " + it }.orEmpty()
    // 计数只存在判定层一份；「本节已签 N 次」这句文案在这里格式化。
    val signed = DutyStatusEngine.signedCountLabel(status.signedCountInWindow)
        ?.let { " · " + it }
        .orEmpty()
    return "正在值守「" + course + "」" + room + lastPoll + health + signed
}

/**
 * 每个补救动作的按钮文案。
 *
 * 与 [DutyStatusEngine.guidanceFor] 的单条引导是**同一套**判据，但这里额外承担
 * 「10 个枚举值全部被路由」这件事：when 是穷尽的，新增一个 [DutyRemediationAction]
 * 时编译器会在这里报错，而不是等到真机上点了没反应。
 */
fun actionLabel(action: DutyRemediationAction): String = when (action) {
    DutyRemediationAction.OPEN_EXACT_ALARM_SETTINGS -> "去允许「闹钟和提醒」"
    DutyRemediationAction.OPEN_LOGIN_WEBVIEW -> "打开教务登录页"
    DutyRemediationAction.OPEN_CREDENTIAL_SETTINGS -> "去保存凭据 / 自动重登"
    DutyRemediationAction.OPEN_JWC_HOME -> "打开教务首页预热"
    DutyRemediationAction.OPEN_APP_DETAILS_AUTOSTART -> "去应用详情放行自启动"
    DutyRemediationAction.OPEN_BATTERY_OPTIMIZATION -> "加入电池优化白名单"
    DutyRemediationAction.OPEN_NOTIFICATION_SETTINGS -> "去允许发送通知"
    DutyRemediationAction.RETRY_SYNC_NOW -> "立即重试同步"
    DutyRemediationAction.VIEW_CORRUPT_DETAIL -> "查看损坏细节"
    DutyRemediationAction.OPEN_ROOM_CONFIG -> "去配教室坐标"
    DutyRemediationAction.START_WINDOW_DUTY_NOW -> "立即开始值守"
}

/** 只有同步类失败才配得上「立即重试同步」。 */
fun isSyncFailure(kind: DutyBlockerKind): Boolean = kind == DutyBlockerKind.SYNC_FAILED

/**
 * [DutyRemediationAction.RETRY_SYNC_NOW] **只允许**挂在「同步失败」这类阻塞项上。
 *
 * 为什么是个显式规则而不是约定：在「精确闹钟被拒」「凭据被拒」的卡片上放一颗
 * 「立即重试同步」的按钮，等于让用户用同一个动作把同一次失败再撞一遍 ——
 * 而且它看起来很像「已经修好了」。这条在 PioneerUiLogicTest 里有红证明。
 */
fun actionForBlocker(blocker: DutyBlocker): DutyRemediationAction? {
    val action = DutyStatusEngine.guidanceFor(blocker).action
    return if (action == DutyRemediationAction.RETRY_SYNC_NOW && !isSyncFailure(blocker.kind)) {
        null
    } else {
        action
    }
}

/** 把阻塞项整理成界面上的卡片列表（主项在前，次序由判定层给定）。 */
fun blockerCardsOf(status: DutyStatus.Blocked): List<DutyBlockerCard> {
    val views = listOf(status.primary) + status.secondary
    return views.map { view ->
        DutyBlockerCard(
            kind = view.blocker.kind,
            cause = view.guidance.cause,
            steps = view.guidance.steps,
            action = actionForBlocker(view.blocker),
        )
    }
}

/** 局部告警 -> 界面横幅（保持判定层给的顺序，界面不做二次排序）。 */
fun warningBannersOf(warnings: List<DutyLocalWarning>): List<DutyWarningBanner> = warnings.map {
    DutyWarningBanner(
        kind = it.kind,
        message = it.message,
        action = it.action,
        roomName = it.roomName,
    )
}

/**
 * 组装整张卡片模型。
 *
 * [warnings] 在阻塞态下也照常展示：一张「精确闹钟被拒」的卡片旁边仍然该提醒
 * 「你没有给通知权限」，两件事互不相干。
 */
fun buildDutyStatusCard(
    status: DutyStatus,
    warnings: List<DutyLocalWarning>,
): DutyStatusCardModel = DutyStatusCardModel(
    status = status,
    statusHeadline = dutyStatusHeadline(status),
    statusDetail = dutyStatusDetail(status),
    blockerCards = if (status is DutyStatus.Blocked) blockerCardsOf(status) else emptyList(),
    warnings = warningBannersOf(warnings),
)

// ---------------------------------------------------------------------------
// 权限卡模型（#297 / #189 Phase 1）
// ---------------------------------------------------------------------------
//
// 权限检查页的四行过去由 Composable 各自拼徽标，于是「应用自启动」这一行随时可能被
// 加上一个系统读不回来的「已开启 / 已关闭」。收到这里之后，四行的标题、说明、动作与
// 徽标只有一个来源，界面只做渲染与动作分发，自启动行的不变量也能在 JVM 上守门。

/** 权限卡一行对应的系统设置动作；界面按它分发跳转，不自己判断。 */
enum class PermissionAction {
    NOTIFICATION,
    EXACT_ALARM,
    BATTERY_OPTIMIZATION,
    AUTOSTART,
}

/**
 * 权限卡一行：[title] / [subtitle] 是用户看到的文案，[action] 是点击去向，
 * [badgeText] + [granted] 是右侧徽标的文字与样式（true 走「已允许」的绿样式）。
 */
data class PermissionRowModel(
    val action: PermissionAction,
    val title: String,
    val subtitle: String,
    val badgeText: String,
    val granted: Boolean,
)

/**
 * 权限卡整体：四行 + 「已允许（可判定 N 项）」的分子分母。
 *
 * [grantedCount] / [grantableCount] 只统计系统能读回真实状态的前三项；自启动那一行
 * 即使被误标成已授予也不会进分子（#297）。
 */
data class PermissionCardModel(
    val rows: List<PermissionRowModel>,
    val grantedCount: Int,
    val grantableCount: Int,
)

/**
 * 权限卡四行的唯一来源。
 *
 * 「应用自启动」的徽标恒为「去设置」、`granted` 恒为 false，与任何输入无关：
 * Android 没有查询自启动是否已授予的接口，界面给不出可验证的「已开启 / 已关闭」。
 * 这条不变量由 `PioneerUiLogicTest.自启动行在任何输入下都不产出已允许已开启已关闭`
 * 守门，任何人把它改成假状态都会让那条测试变红。
 */
fun permissionCard(
    notificationGranted: Boolean,
    exactAlarmGranted: Boolean,
    batteryOptimizationIgnored: Boolean,
): PermissionCardModel {
    val rows = listOf(
        PermissionRowModel(
            action = PermissionAction.NOTIFICATION,
            title = "通知允许",
            subtitle = "漏签、签到结果要推通知。",
            badgeText = if (notificationGranted) "已允许" else "去允许",
            granted = notificationGranted,
        ),
        PermissionRowModel(
            action = PermissionAction.EXACT_ALARM,
            title = "精确闹钟",
            subtitle = "到点准时唤醒，不被系统推迟。",
            badgeText = if (exactAlarmGranted) "已允许" else "去允许",
            granted = exactAlarmGranted,
        ),
        PermissionRowModel(
            action = PermissionAction.BATTERY_OPTIMIZATION,
            title = "电池优化白名单",
            subtitle = "后台整夜运行不被杀。",
            badgeText = if (batteryOptimizationIgnored) "已允许" else "去允许",
            granted = batteryOptimizationIgnored,
        ),
        PermissionRowModel(
            action = PermissionAction.AUTOSTART,
            title = "应用自启动",
            subtitle = "开机、被杀后能自己回来（系统不给读，只能手动放行）。",
            badgeText = "去设置",
            granted = false,
        ),
    )
    val grantable = rows.filter { it.action != PermissionAction.AUTOSTART }
    return PermissionCardModel(
        rows = rows,
        grantedCount = grantable.count { it.granted },
        grantableCount = grantable.size,
    )
}

/**
 * 通知点开后，三页壳要去的那一屏。
 * 凭据去登录，权限去权限检查，教室才去教室页。不要把前两类送进教室配置。
 */
enum class NotifyScreen {
    TODAY,
    LOGIN,
    PERMISSIONS,
    SETTINGS,
    ROOMS,

    /** 签到失败合并通知点进来：回首页并直接展开失败浮窗（#224）。 */
    SIGN_FAILURES,
}

fun notifyScreenFor(kind: String?, arg: String?): NotifyScreen = when (kind) {
    NotificationDeepLinks.KIND_REGION_PICKER -> NotifyScreen.ROOMS
    NotificationDeepLinks.KIND_SIGN_FAILURES -> NotifyScreen.SIGN_FAILURES
    NotificationDeepLinks.KIND_SETTINGS -> when (arg?.trim()) {
        "permissions" -> NotifyScreen.PERMISSIONS
        "credentials", "account" -> NotifyScreen.LOGIN
        "rooms" -> NotifyScreen.ROOMS
        else -> NotifyScreen.SETTINGS
    }
    else -> NotifyScreen.TODAY
}

/**
 * 通知深链落到哪个 Tab，以及要预选哪条教室。
 *
 * [kind] / [arg] 与 NotificationDeepLinks 的常量逐字对齐。单独成一个数据类，是为了让
 * 「点待配教室通知 -> 直接进教室配置页且载入那一条」这件事能在 JVM 上被断言。
 */
data class DutyDeepLinkTarget(
    val tab: PioneerTab,
    val roomName: String?,
    val section: String?,
    val screen: NotifyScreen = NotifyScreen.TODAY,
    /** 回首页后是否要自动展开失败浮窗（#224 的签到失败通知）。 */
    val openSignFailures: Boolean = false,
)

/**
 * 深链 kind -> 该落到哪个 Tab。
 *
 * 委托给 [deepLinkTargetFromIntent]：同一张 kind->Tab 表原来存了两份，两处各自演进时
 * 「通知点进去落在哪一页」会在测试与生产之间分叉。现在只有一份。
 */
fun tabForDeepLink(kind: String?): PioneerTab = deepLinkTargetFromIntent(kind, null).tab

/** 深链目标解析。未知 kind 回落今日页；[tabForDeepLink] 委托到这里。 */
fun deepLinkTargetFromIntent(kind: String?, arg: String?): DutyDeepLinkTarget {
    val screen = notifyScreenFor(kind, arg)
    val section = arg?.takeIf { it.isNotBlank() }
    return when (screen) {
        NotifyScreen.ROOMS -> DutyDeepLinkTarget(
            tab = PioneerTab.ROOMS_CONFIG,
            roomName = if (kind == NotificationDeepLinks.KIND_REGION_PICKER) section else null,
            section = if (kind == NotificationDeepLinks.KIND_SETTINGS) section else null,
            screen = screen,
        )
        NotifyScreen.LOGIN -> DutyDeepLinkTarget(
            tab = PioneerTab.AUTH_PROBE,
            roomName = null,
            section = section,
            screen = screen,
        )
        NotifyScreen.SIGN_FAILURES -> DutyDeepLinkTarget(
            tab = PioneerTab.TODAY,
            roomName = null,
            section = null,
            screen = screen,
            openSignFailures = true,
        )
        NotifyScreen.PERMISSIONS,
        NotifyScreen.SETTINGS,
        NotifyScreen.TODAY,
        -> DutyDeepLinkTarget(
            tab = PioneerTab.TODAY,
            roomName = null,
            section = if (screen == NotifyScreen.TODAY) null else section,
            screen = screen,
        )
    }
}
