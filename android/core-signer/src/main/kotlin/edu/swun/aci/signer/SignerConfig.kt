package edu.swun.aci.signer

/** 签到器配置（对应 config/sign_config.json）；`acceptTypes` 为空时拒绝全部签到方式。 */
data class SignerConfig(
    val rooms: List<RoomRule> = emptyList(),
    val fallback: FallbackRule = FallbackRule(),
    val acceptTypes: Set<String> = setOf("GENERAL", "NUMBER", "SCAN"),
    val beforeMinutes: Int = CourseSchedulePlanner.DEFAULT_BEFORE_MINUTES,
    val afterMinutes: Int = CourseSchedulePlanner.DEFAULT_AFTER_MINUTES,
    val wakeLeadMinutes: Int = CourseSchedulePlanner.DEFAULT_WAKE_LEAD_MINUTES,
    val mergeGapMinutes: Int = CourseSchedulePlanner.DEFAULT_MERGE_GAP_MINUTES,
    val pollIntervalMillis: Long = 8_000L,
    val pollJitterMillis: Long = 3_000L,
    val morningSyncLocalTime: String = "07:30",
    val silentWhenNoClass: Boolean = true,
    /**
     * 「只在有课时运行」（原型 我的 › 自动值守 第 2 项）。
     *
     * true = 没课的日子不启动，无课日按 [silentWhenNoClass] 决定静不静默；
     * false = 无课日也照常起床做一次同步（`onlyClass` 只影响无课日的静默与唤醒意图，
     * 不会让没有窗口的日子去签一场不存在的到）。
     */
    val onlyClass: Boolean = true,
    /**
     * 「签上后通知我」（原型第 4 项）：true = 签到成功 / 失败都推一条通知；
     * false = 不推签到结果，**但异常告警照发**（拒签、凭据损坏、教室未确认），
     * 否则用户会在完全静音的界面里错过真正需要处理的事。
     */
    val notifyOnResult: Boolean = true,
    val autoReloginEnabled: Boolean = false,
    /** 未收到 HTTP 200+JSON+code 业务结论时的额外重试次数，重试间不 sleep。 */
    val maxSignRetries: Int = 3,
    /** 全局兜底坐标开关，默认关闭（未命中教室时拒绝盲签）。 */
    val allowFallback: Boolean = false,
    /**
     * 自动值守总开关：关闭时取消全部后续定时排程并拒绝对定时唤醒响应，
     * 仅保留界面主动发起的手动测试。
     *
     * 默认**关闭**（2026-11-30 / `#91`）：值守会真的替用户提交签到，新装或清数据后
     * 必须先由用户显式开启，不能因为「忘了关」而背着他自动签到。
     */
    val dutyEnabled: Boolean = false,
    /**
     * 用户已确认位置的教室名（#98 后续：首次同步课表后必须逐间确认）。
     *
     * 默认**空**：新装、清数据、恢复内置默认之后，一间都没确认，全部拒签。
     * 在教室配置页点「确认位置」或亲手保存坐标才会进这个集合。
     */
    val confirmedRooms: Set<String> = emptySet(),
    /** 非内置地点的手动绑定规则（前缀或规范化原名，#160）。 */
    val manualBindings: List<LocationBinding> = emptyList(),
) {

    /** 这份配置是否允许签这种签到方式（严格白名单，空集合 = 一类都不签）。 */
    fun accepts(signType: String?): Boolean {
        val wanted = (signType ?: "").trim().uppercase()
        val allowed = acceptTypes.map { it.trim().uppercase() }.toSet()
        return wanted in allowed
    }

    fun windowPolicy(): WindowPolicy = WindowPolicy(beforeMinutes, afterMinutes)

    fun roomRegistry(): RoomRegistry = RoomRegistry.of(rooms, fallback, confirmedRooms, manualBindings)

    /** 教室坐标与 verified 指纹，用于配置变更后重置告警节流。 */
    fun roomVersion(): String {
        val roomPart = rooms.joinToString("|") { rule ->
            when (rule) {
                is RoomRule.Configured -> listOf(
                    rule.jasmc,
                    rule.latitude.toString(),
                    rule.longitude.toString(),
                    rule.accuracy.toString(),
                    rule.verified.toString(),
                ).joinToString(",")
                is RoomRule.Pending -> listOf(rule.jasmc, "pending").joinToString(",")
            }
        }
        val fallbackPart = listOf(
            fallback.enabled.toString(),
            fallback.latitude.toString(),
            fallback.longitude.toString(),
            fallback.accuracy.toString(),
        ).joinToString(",")
        val manualPart = manualBindings.joinToString("|") { binding ->
            listOf(
                binding.kind.name,
                binding.normalizedKey,
                binding.buildingName,
                binding.latitude.toString(),
                binding.longitude.toString(),
                binding.accuracy.toString(),
                binding.verified.toString(),
            ).joinToString(",")
        }
        return roomPart + "#" + fallbackPart + "#" +
            confirmedRooms.map { RoomRegistry.normalizeKey(it) }.sorted().joinToString(",") +
            "#" + manualPart
    }

    companion object {
        /** 仓库内置默认配置。 */
        fun builtIn(): SignerConfig {
            val registry = RoomRegistry.builtIn()
            return SignerConfig(
                rooms = registry.rooms,
                fallback = registry.fallback,
                dutyEnabled = false,
            )
        }
    }
}
