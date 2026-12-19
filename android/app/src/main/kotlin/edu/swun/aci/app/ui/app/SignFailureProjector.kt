package edu.swun.aci.app.ui.app

import edu.swun.aci.signer.SignFailure
import edu.swun.aci.signer.SignFailureLifecycle
import edu.swun.aci.signer.SignFailureReason
import edu.swun.aci.signer.SignFailureSource
import edu.swun.aci.signer.SignFailureStatus

/**
 * 签到失败提醒的纯投影（#220 第 5 节 / #222）。
 *
 * 输入是已经判定完的事实：今天的失败列表、当前时刻、值守是否被阻塞、是否前台。
 * 这里只做过滤、排序、计数、文案与按钮映射；Compose 只负责渲染和分发动作，
 * 不再自己判断「该不该显示」「该说什么」。
 *
 * 过滤口径（#220 第 4 / 10 节）：只显示 `OPEN` 且 `now < expiresAt` 的记录；
 * `RESOLVED` / `EXPIRED` / `MANUAL_TEST` 一律不出现，也不计入「N 节课」。
 *
 * 阻塞口径（#220 第 6 节）：值守被阻塞时失败层整体隐藏；阻塞解除后同一份事实
 * 重新出现。阻塞只影响**首页大卡**，不影响 [SignFailureListState] 这份列表事实
 * （后续通知入口从同一份事实投影，不另写一套）。
 *
 * `ACTIVITY_EXPIRED` 的可见性口径是「过期不打扰」：写入时有效期已经到点，而这里
 * 只显示 `OPEN && now < expiresAt`，所以它永远不会出现在卡片 / 列表 / 通知里。
 * [reasonSummary] / [reasonText] / [primaryButton] 仍保留这个分支只是为了 `when`
 * 穷尽；如果以后决定「告诉用户活动已结束」，要改的是过滤规则，不是只把按钮打开。
 */
object SignFailureProjector {

    fun project(facts: SignFailureFacts): SignFailureProjection {
        // 同一活动只留最新一条（存储层已幂等，这里再兜一次，投影的计数不依赖调用方）。
        val visible = facts.failures
            .asSequence()
            .filter { it.source != SignFailureSource.MANUAL_TEST }
            .filter { it.isOpenAt(facts.nowEpochMillis) }
            .groupBy { it.activityId }
            .map { (_, duplicates) -> duplicates.maxByOrNull { it.occurredAtEpochMillis }!! }
            .toList()

        // 列表按上课时间从早到晚（courseTime 的起始时刻）；最急一条另按最早到期选，
        // 两者不是同一个排序，别把「先上完的课」当成「最先结束的活动」。
        val rows = visible
            .sortedWith(
                compareBy(
                    { courseStartMinutes(it.courseTime) ?: Int.MAX_VALUE },
                    { it.occurredAtEpochMillis },
                ),
            )
            .map { rowOf(it) }
        val mostUrgent = visible
            .sortedWith(compareBy({ it.expiresAtEpochMillis }, { it.occurredAtEpochMillis }))
            .firstOrNull()
            ?.let { rowOf(it) }

        val shown = rows.isNotEmpty() && !facts.dutyBlocked

        val home = HomeSignFailureState(
            visible = shown,
            highlighted = shown,
            count = rows.size,
            headline = when {
                !shown -> null
                rows.size == 1 -> "1 节课没签上 · " + rows.single().reasonSummary
                else -> rows.size.toString() + " 节课没签上"
            },
            detailLine = when {
                !shown || rows.size <= 1 -> null
                mostUrgent == null -> null
                mostUrgent.courseName.isBlank() ->
                    "最急：" + mostUrgent.reasonSummary
                else ->
                    "最急：" + mostUrgent.courseName + " · " + mostUrgent.reasonSummary
            },
            summaryReason = if (shown && rows.size == 1) mostUrgent?.reasonSummary else null,
            mostUrgent = mostUrgent,
            showHandle = shown,
        )

        return SignFailureProjection(
            home = home,
            dialog = if (shown && mostUrgent != null) dialogOf(mostUrgent) else null,
            list = SignFailureListState(
                title = if (rows.isEmpty()) "" else "今天 " + rows.size + " 节课没签上",
                // 角标带条数（#231 第 10 节）：列表增删时与标题一起交叉淡入。
                kicker = if (rows.isEmpty()) "签到失败" else "签到失败 · " + rows.size + " 条",
                count = rows.size,
                rows = rows,
            ),
        )
    }

    /** 列表排序键：课程时间里的起始时刻（`08:30-10:05` → 510 分钟）；解析不了排到最后。 */
    internal fun courseStartMinutes(courseTime: String): Int? {
        val match = Regex("""^\s*(\d{1,2}):(\d{2})""").find(courseTime) ?: return null
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return hour * 60 + minute
    }

    private fun rowOf(failure: SignFailure): SignFailureRow {
        val primary = primaryButton(
            reason = failure.reason,
            short = true,
            roomNameIsBlank = failure.roomName.isBlank(),
        )
        return SignFailureRow(
            activityId = failure.activityId,
            reason = failure.reason,
            courseName = failure.courseName.trim(),
            roomName = failure.roomName.trim(),
            courseTime = failure.courseTime.trim(),
            reasonSummary = reasonSummary(failure.reason),
            reasonText = reasonText(failure.reason),
            detail = failure.detail.trim(),
            occurredAtEpochMillis = failure.occurredAtEpochMillis,
            expiresAtEpochMillis = failure.expiresAtEpochMillis,
            primaryLabel = primary?.label,
            primaryAction = primary?.action,
        )
    }

    /** 单条详情。首页大卡被阻塞时仍可由课表入口按同一行事实打开（#223）。 */
    internal fun dialogOf(row: SignFailureRow): SignFailureDialogState {
        // 单条卡片的按钮比列表行更长（#220 第 8 节）；主动作仍按原因映射。
        val primary = primaryButton(row.reason, short = false, roomNameIsBlank = row.roomName.isBlank())
        val secondary = secondaryButton(row.reason)
        return SignFailureDialogState(
            activityId = row.activityId,
            title = "签到失败",
            courseName = row.courseName,
            courseTime = row.courseTime,
            roomName = row.roomName,
            reasonText = row.reasonText,
            detail = row.detail,
            primaryLabel = primary?.label,
            primaryAction = primary?.action,
            secondaryLabel = secondary?.label,
            secondaryAction = secondary?.action,
        )
    }

    /** 原因到按钮的映射（#220 第 8 节）；[short] 为 true 时用列表里的短按钮文案。 */
    private fun primaryButton(
        reason: SignFailureReason,
        short: Boolean,
        roomNameIsBlank: Boolean = false,
    ): SignFailureButton = when (reason) {
        SignFailureReason.OUT_OF_SCOPE ->
            SignFailureButton(if (short) "去签到" else "赶紧去教室签到吧！", SignFailureAction.OPEN_JWC)
        SignFailureReason.UNCONFIGURED_ROOM ->
            // 教室名为空时没有可绑定的名字，选点地图必然空手返回；改为去签到。
            if (roomNameIsBlank) {
                SignFailureButton(if (short) "去签到" else "赶紧去教室签到吧！", SignFailureAction.OPEN_JWC)
            } else {
                SignFailureButton("去选点", SignFailureAction.OPEN_ROOM_PICKER)
            }
        SignFailureReason.UNSUPPORTED_SIGN_TYPE ->
            SignFailureButton("去设置", SignFailureAction.OPEN_SETTINGS)
        SignFailureReason.UNKNOWN_STATUS ->
            SignFailureButton("立即重试值守", SignFailureAction.RETRY_DUTY)
        SignFailureReason.ACTIVITY_EXPIRED ->
            SignFailureButton("知道了", SignFailureAction.DISMISS)
        SignFailureReason.UNKNOWN_SERVER_REASON ->
            SignFailureButton(if (short) "去签到" else "赶紧去教室签到吧！", SignFailureAction.OPEN_JWC)
    }

    /** 单条卡片的次按钮；活动已结束时只给一个「知道了」，不再挂帮不上忙的按钮。 */
    private fun secondaryButton(reason: SignFailureReason): SignFailureButton? = when (reason) {
        SignFailureReason.OUT_OF_SCOPE,
        SignFailureReason.UNCONFIGURED_ROOM,
        SignFailureReason.UNSUPPORTED_SIGN_TYPE,
        -> SignFailureButton("知道了", SignFailureAction.DISMISS)
        SignFailureReason.UNKNOWN_STATUS ->
            SignFailureButton("赶紧去教室签到吧！", SignFailureAction.OPEN_JWC)
        SignFailureReason.ACTIVITY_EXPIRED -> null
        SignFailureReason.UNKNOWN_SERVER_REASON ->
            SignFailureButton("立即重试值守", SignFailureAction.RETRY_DUTY)
    }

    /** 状态行用的短原因：一行字说清「为什么没签上」。 */
    fun reasonSummary(reason: SignFailureReason): String = when (reason) {
        SignFailureReason.OUT_OF_SCOPE -> "位置不在范围"
        SignFailureReason.UNCONFIGURED_ROOM -> "地点没绑定"
        SignFailureReason.UNSUPPORTED_SIGN_TYPE -> "签到方式不支持"
        SignFailureReason.UNKNOWN_STATUS -> "无法确认状态"
        SignFailureReason.ACTIVITY_EXPIRED -> "活动已过期"
        SignFailureReason.UNKNOWN_SERVER_REASON -> "教务没说原因"
    }

    /** 卡片里的白话原因（#220 第 8 节）。技术细节只放在「详情」展开区。 */
    fun reasonText(reason: SignFailureReason): String = when (reason) {
        SignFailureReason.OUT_OF_SCOPE -> "教务认为提交的位置不在签到范围内"
        SignFailureReason.UNCONFIGURED_ROOM -> "这间教室还没绑定位置"
        SignFailureReason.UNSUPPORTED_SIGN_TYPE -> "老师发起的签到方式你还没允许"
        SignFailureReason.UNKNOWN_STATUS -> "没法确认这次签上没"
        SignFailureReason.ACTIVITY_EXPIRED -> "这次签到已经结束了"
        SignFailureReason.UNKNOWN_SERVER_REASON -> "教务没说明原因"
    }

    private const val SECONDARY_LABEL = "知道了"
}

/** 投影输入：由界面层把判定层的事实原样搬进来，不在投影里读墙钟或存储。 */
data class SignFailureFacts(
    val failures: List<SignFailure> = emptyList(),
    val nowEpochMillis: Long,
    val dutyBlocked: Boolean = false,
    /** 只影响通知（#224）；本票的卡片与列表不因前后台而变。 */
    val isForeground: Boolean = true,
)

/** 首页值守大卡要显示的失败层；[highlighted] 已经是「未解决且未阻塞」的最终结论。 */
data class HomeSignFailureState(
    val visible: Boolean = false,
    val highlighted: Boolean = false,
    val count: Int = 0,
    val headline: String? = null,
    val detailLine: String? = null,
    val summaryReason: String? = null,
    val mostUrgent: SignFailureRow? = null,
    val showHandle: Boolean = false,
)

/** 单条详情（#222 / #223）。[secondaryLabel] 为空表示这张卡只有主动作 + 关闭。 */
data class SignFailureDialogState(
    val activityId: String,
    val title: String,
    val courseName: String,
    val courseTime: String,
    val roomName: String,
    val reasonText: String,
    val detail: String,
    val primaryLabel: String?,
    val primaryAction: SignFailureAction?,
    val secondaryLabel: String?,
    val secondaryAction: SignFailureAction?,
)

/**
 * 多条失败的列表（#223）：每行课程、时间、教室、原因与主动作，底部「都知道了」。
 *
 * [title]、[dismissLabel] 与 [resolvedMessage] 都由投影给出，界面层不另写一套文案。
 */
data class SignFailureListState(
    val title: String = "",
    val kicker: String = "签到失败",
    val dismissLabel: String = "都知道了",
    val resolvedMessage: String = "已补签成功",
    val count: Int = 0,
    val rows: List<SignFailureRow> = emptyList(),
)

/**
 * 列表浮窗开着时，事实变化后该怎么处置（#223）。
 *
 * 抽成纯规则是为了能直接测「全部解决就关窗」：某一条补签成功或过期只是
 * [SignFailureListTransition.UPDATE]（投影里它已经被过滤掉）；行变空时再区分
 * 是补签成功（[ALL_RESOLVED]）还是活动到期 / 跨天过滤（[ALL_EXPIRED]）。
 * 用户自己点关闭不会走到这里。
 */
enum class SignFailureListTransition {
    /** 卡片没开着：不做事。 */
    IGNORE,

    /** 还有未解决失败：用最新投影就地刷新内容。 */
    UPDATE,

    /** 有记录从 OPEN 变成 RESOLVED：关窗并短暂提示「已补签成功」。 */
    ALL_RESOLVED,

    /** 行变空只是因为活动过期 / 到期过滤：静默关窗，不说「已补签成功」。 */
    ALL_EXPIRED,
}

object SignFailureListPolicy {

    /**
     * [resolvedSinceShown] 由调用方按「上一次展示的行里，是否有记录现在是 RESOLVED」
     * 给出；过期与跨天清空不算补签成功，和 [SignFailureResolutionNoticePolicy] 同一口径。
     */
    fun transition(
        open: Boolean,
        rows: List<SignFailureRow>,
        resolvedSinceShown: Boolean,
    ): SignFailureListTransition = when {
        !open -> SignFailureListTransition.IGNORE
        rows.isNotEmpty() -> SignFailureListTransition.UPDATE
        resolvedSinceShown -> SignFailureListTransition.ALL_RESOLVED
        else -> SignFailureListTransition.ALL_EXPIRED
    }
}

/**
 * 自动弹窗规则（#225 第 6 条）。
 *
 * 新失败（`AUTO`、`OPEN`、未过期、`prompted == false`）要主动弹；已经弹过的失败
 * 在重启 App 后不再弹。大卡被阻塞时暂缓，阻塞解除后同一份事实重新参与。
 *
 * 阻塞判断直接从调用方已有的 `DutyStatus` 结果传入，不另造一套。
 */
/**
 * 下一条待处理失败的到期时刻（毫秒）；没有还能过期的记录时返回 null。
 *
 * 签到失败投影只在事实变化或跨越到期边界时才会变：根部据此安排下一次重算，
 * 不再每秒读一次墙钟（见 AppRoot 的 `signFailureNow` 边界 ticker）。
 * 只算 `OPEN` 且未过期、非手动测试的记录，和 [SignFailureProjector.project] 的过滤口径一致。
 */
fun nextSignFailureExpiry(failures: List<SignFailure>, nowEpochMillis: Long): Long? = failures
    .asSequence()
    .filter { it.source != SignFailureSource.MANUAL_TEST }
    .filter { it.isOpenAt(nowEpochMillis) }
    .minOfOrNull { it.expiresAtEpochMillis }

object SignFailurePromptPolicy {

    fun pendingActivityIds(
        failures: List<SignFailure>,
        nowEpochMillis: Long,
        dutyBlocked: Boolean,
    ): List<String> = if (dutyBlocked) {
        emptyList()
    } else {
        SignFailureLifecycle.promptableActivityIds(failures, nowEpochMillis)
    }
}

/**
 * 补签成功的短暂提示（#225）：「上一次可见的失败里，有一条现在变成了 `RESOLVED`」。
 *
 * 只在事实层面判断，过期（`EXPIRED` 或时间到点）与跨天清空不算补签成功，
 * 因此不会在 0 点或活动结束时误报「已补签成功」。
 */
object SignFailureResolutionNoticePolicy {

    fun resolvedSince(previousActivityIds: Set<String>, facts: List<SignFailure>): Boolean =
        previousActivityIds.isNotEmpty() &&
            facts.any { it.activityId in previousActivityIds && it.status == SignFailureStatus.RESOLVED }
}

/**
 * 投影后的一行失败事实：界面只读这些字段，不再自己挑文案或按钮。
 *
 * [occurredAtEpochMillis] 不参与文案，只做「这一行自己是否变过」的判据：
 * 同一活动再次失败、文字却完全一样时，列表仍能靠它识别出「原行更新」而脉冲（#240）。
 */
data class SignFailureRow(
    val activityId: String,
    val reason: SignFailureReason,
    val courseName: String,
    val roomName: String,
    val courseTime: String,
    val reasonSummary: String,
    val reasonText: String,
    val detail: String,
    val occurredAtEpochMillis: Long,
    val expiresAtEpochMillis: Long,
    val primaryLabel: String?,
    val primaryAction: SignFailureAction?,
)

/** 卡片 / 列表按钮要做的事。界面只按这个分发，不按文案猜。 */
enum class SignFailureAction {
    /** 打开现有教务首页 WebView，由用户自己进入签到页。 */
    OPEN_JWC,

    /** 去「教学楼位置」地图，给这间教室选点。 */
    OPEN_ROOM_PICKER,

    /** 去守候设置，调整允许的签到方式。 */
    OPEN_SETTINGS,

    /** 复用现有「窗内拉起值守」，不新增签到提交路径。 */
    RETRY_DUTY,

    /** 只关闭卡片，不改变失败事实。 */
    DISMISS,
}

data class SignFailureProjection(
    val home: HomeSignFailureState,
    val dialog: SignFailureDialogState?,
    val list: SignFailureListState,
)

private data class SignFailureButton(val label: String, val action: SignFailureAction)
