package edu.swun.aci.app.ui.app

/**
 * 「我的」页入口投影（#245 / #314 / #41）。
 *
 * 输入是已经判定完的事实（含「是否调试包」），输出是入口的分组、顺序、可见性与每行
 * 的「写什么字、用什么颜色」。页面只按投影绘制，不再自己判断版本、拼副标题或猜色调。
 *
 * 正式包一级页固定 9 项（教务账号、自动值守、图书馆座位、权限检查、课表配置、学期洞察、桌面小组件、外观、关于）；
 * 教学楼位置、记录日志收进「高级 / 排障」折叠入口；测试模拟与快递驿站只在调试包出现。
 *
 * 这一页只在验证登录后可达（`VerifiedLoginGate.admitsHome` + `AppRoot` 的
 * `!loggedIn -> LoginEntryLayer`），所以这里没有「未登录」这一档。
 */
object MeRowProjector {

    /** 正式包一级页的固定顺序：一屏看清 8 个常用入口，桌面小组件留在常用区。 */
    val PRIMARY_ORDER: List<MeRowId> = listOf(
        MeRowId.ACCOUNT,
        MeRowId.DUTY,
        MeRowId.SEAT,
        MeRowId.PERMS,
        MeRowId.TIMETABLE,
        MeRowId.SEMESTER_INSIGHT,
        MeRowId.WIDGETS,
        MeRowId.APPEARANCE,
        MeRowId.ABOUT,
    )

    /** 「高级 / 排障」折叠入口里的 2 项，默认收起。 */
    val ADVANCED_ORDER: List<MeRowId> = listOf(
        MeRowId.ROOMS,
        MeRowId.LOG,
    )

    /** 仅调试包可见的 2 项。 */
    val DEBUG_ORDER: List<MeRowId> = listOf(
        MeRowId.SIM,
        MeRowId.PICKUP,
    )

    /**
     * 弹层标题下那行计数：0 个时不显示（原型 `countLine` 的 hidden 行为）。
     * 入口行与弹层共用 [widgetValue]，这里只管「要不要多一行」。
     */
    fun widgetCountLine(count: Int): String? = if (count > 0) "已添加 " + count + " 个" else null

    fun project(facts: MeFacts): MeProjection = MeProjection(
        connection = connectionOf(facts),
        primary = PRIMARY_ORDER.map { id -> row(id, facts) },
        advanced = ADVANCED_ORDER.map { id -> row(id, facts) },
        debug = if (facts.debugBuild) DEBUG_ORDER.map { id -> row(id, facts) } else emptyList(),
    )

    private fun row(id: MeRowId, facts: MeFacts) = MeRow(
        id = id,
        title = id.title,
        value = valueOf(id, facts),
    )

    private fun connectionOf(facts: MeFacts): MeConnection = when {
        facts.syncing -> MeConnection(text = "同步中", tone = MeValueTone.LIVE)
        !facts.dutyEnabled -> MeConnection(text = "已关闭", tone = MeValueTone.NORMAL)
        else -> MeConnection(text = "已连接", tone = MeValueTone.OK)
    }

    private fun valueOf(id: MeRowId, facts: MeFacts): MeRowValue = when (id) {
        MeRowId.DUTY -> if (facts.dutyEnabled) {
            MeRowValue("进行中", MeValueTone.OK)
        } else {
            MeRowValue("已关闭", MeValueTone.WARN)
        }

        MeRowId.PERMS -> MeRowValue(
            text = facts.permGranted.toString() + "/3",
            tone = if (facts.permGranted < 3) MeValueTone.WARN else MeValueTone.NORMAL,
        )

        MeRowId.SIM -> MeRowValue.EMPTY

        MeRowId.ROOMS -> when (val rooms = facts.rooms) {
            MeRoomsFact.Unknown -> MeRowValue.EMPTY
            is MeRoomsFact.Scanned -> when {
                rooms.unmatched > 0 -> MeRowValue(rooms.unmatched.toString() + " 处未匹配", MeValueTone.WARN)
                rooms.matched > 0 -> MeRowValue(rooms.matched.toString() + " 栋", MeValueTone.NORMAL)
                else -> MeRowValue("暂无", MeValueTone.NORMAL)
            }
        }

        MeRowId.ACCOUNT -> if (facts.syncing) {
            MeRowValue("正在同步…", MeValueTone.NORMAL)
        } else {
            MeRowValue(syncValue(facts.lastSyncText), MeValueTone.NORMAL)
        }

        MeRowId.TIMETABLE ->
            if (facts.maxWeek > 0) MeRowValue(facts.maxWeek.toString() + " 周", MeValueTone.NORMAL) else MeRowValue.EMPTY

        MeRowId.SEMESTER_INSIGHT -> MeRowValue.EMPTY

        MeRowId.LOG -> MeRowValue.EMPTY

        MeRowId.WIDGETS -> widgetCountLine(facts.widgetCount)
            ?.let { MeRowValue(it, MeValueTone.OK) }
            ?: MeRowValue("未添加", MeValueTone.NORMAL)

        MeRowId.APPEARANCE -> MeRowValue(facts.appearance.label, MeValueTone.NORMAL)

        MeRowId.ABOUT ->
            if (facts.hasUpdate) MeRowValue("有新版本", MeValueTone.WARN) else MeRowValue.EMPTY

        MeRowId.PICKUP -> MeRowValue("仅调试包", MeValueTone.NORMAL)

        MeRowId.SEAT -> when (facts.seat) {
            MeSeatFact.CONNECTED -> MeRowValue("已登录", MeValueTone.OK)
            MeSeatFact.EXPIRED -> MeRowValue("已过期", MeValueTone.WARN)
            MeSeatFact.NOT_LOGGED_IN -> MeRowValue("未登录", MeValueTone.NORMAL)
            MeSeatFact.UNKNOWN -> MeRowValue.EMPTY
        }
    }

    /**
     * `MainActivity` 存的是「上次同步 MM-dd HH:mm」这类整句，行里只要时间本身。
     * 前缀去掉后原样保留；没有前缀的（「尚未同步」「课表缓存损坏…」）也原样显示。
     */
    fun syncValue(text: String): String =
        if (text.startsWith(SYNC_PREFIX)) text.removePrefix(SYNC_PREFIX).trim() else text

    private const val SYNC_PREFIX = "上次同步"
}

enum class MeRowId(val title: String) {
    DUTY("自动值守"),
    SEAT("图书馆座位"),
    PERMS("权限检查"),
    SIM("测试模拟"),
    ROOMS("教学楼位置"),
    ACCOUNT("教务账号"),
    TIMETABLE("课表配置"),
    SEMESTER_INSIGHT("学期洞察"),
    LOG("记录日志"),
    WIDGETS("桌面小组件"),
    APPEARANCE("外观"),
    ABOUT("关于"),
    PICKUP("快递驿站（仅调试包）"),
}

/** 「图书馆座位」入口右侧的超星会话事实（最终状态以实际只读探测为准）。 */
enum class MeSeatFact { UNKNOWN, NOT_LOGGED_IN, CONNECTED, EXPIRED }

/** 值的语气：绿=正常、琥珀=需要处理、蓝=正在发生、灰=没有状态。 */
enum class MeValueTone { NORMAL, OK, WARN, LIVE }

/** 教学楼匹配情况：还没扫过 / 扫过的两项计数。 */
sealed interface MeRoomsFact {
    data object Unknown : MeRoomsFact

    data class Scanned(val matched: Int, val unmatched: Int) : MeRoomsFact
}

data class MeFacts(
    val syncing: Boolean = false,
    val dutyEnabled: Boolean = true,
    val permGranted: Int = 0,
    val rooms: MeRoomsFact = MeRoomsFact.Unknown,
    val lastSyncText: String = "",
    val maxWeek: Int = 0,
    val widgetCount: Int = 0,
    val appearance: Appearance = Appearance.SYSTEM,
    /** 调试包才展示测试模拟与快递驿站。 */
    val debugBuild: Boolean = false,
    /** 已知有新版本时，「关于」一行右侧显示克制的「有新版本」提示。 */
    val hasUpdate: Boolean = false,
    /** 「图书馆座位」入口右侧的登录状态；未知时不写占位文案。 */
    val seat: MeSeatFact = MeSeatFact.UNKNOWN,
)

data class MeRowValue(val text: String, val tone: MeValueTone) {
    companion object {
        /** 没有状态的行不写占位说明，只留标题与箭头。 */
        val EMPTY = MeRowValue("", MeValueTone.NORMAL)
    }
}

data class MeRow(val id: MeRowId, val title: String, val value: MeRowValue)

data class MeConnection(val text: String, val tone: MeValueTone)

data class MeProjection(
    val connection: MeConnection,
    val primary: List<MeRow>,
    val advanced: List<MeRow>,
    val debug: List<MeRow>,
)
