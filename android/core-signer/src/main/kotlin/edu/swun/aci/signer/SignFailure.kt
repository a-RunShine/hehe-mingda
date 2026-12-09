package edu.swun.aci.signer

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 一条需要用户处理的签到失败事实（#220 / #221）。
 *
 * 只描述「哪节课失败了、为什么、还能不能处理」，不含姓名、学号、会话凭据或设备标识；
 * [detail] 必须是已经脱敏的技术细节（例如 `status=500 code=500`）。
 *
 * [activityId] 是去重键：同一次签到活动的重复重试只更新同一条记录；
 * 教师重新发起的新活动是新记录。
 */
data class SignFailure(
    val activityId: String,
    val courseName: String,
    val roomName: String,
    val courseTime: String,
    val occurredAtEpochMillis: Long,
    /** 活动有效期结束；拿不到精确值时用可签时段结束兜底，并在 [detail] 注明。 */
    val expiresAtEpochMillis: Long,
    val reason: SignFailureReason,
    val detail: String = "",
    val status: SignFailureStatus = SignFailureStatus.OPEN,
    val prompted: Boolean = false,
    val source: SignFailureSource = SignFailureSource.AUTO,
) {
    /** 投影层只显示 `OPEN` 且尚未过期的记录；这里只回答判定本身。 */
    fun isOpenAt(nowEpochMillis: Long): Boolean =
        status == SignFailureStatus.OPEN && expiresAtEpochMillis > nowEpochMillis
}

/**
 * 六类签到失败原因（#220 第 1 节）。取值是稳定契约，落盘与投影都认 [wire]。
 *
 * 不属本规格的告警（弱网、登录失效、落盘失败、课表数据缺陷等）不会变成这里的原因。
 * 未知的 wire 值一律落到 [UNKNOWN_SERVER_REASON] —— 服务端或未来版本给出的新状态
 * 不能把一次失败变成崩溃，也不能凭空造一个原因。
 */
enum class SignFailureReason(val wire: String) {
    /** 位置不在范围：提交被拒且 `checkAllowSign` 明确返回 `NOT_IN_SCOPE`。 */
    OUT_OF_SCOPE("OUT_OF_SCOPE"),

    /** 地点没绑定：教室决策为未确认 / 兜底被禁 / 待配。 */
    UNCONFIGURED_ROOM("UNCONFIGURED_ROOM"),

    /** 签到方式不支持：不在白名单，或需要非空 code 却取不到。 */
    UNSUPPORTED_SIGN_TYPE("UNSUPPORTED_SIGN_TYPE"),

    /** 无法确认状态：去重查询拿不到健康响应或无法判定（fail closed）。 */
    UNKNOWN_STATUS("UNKNOWN_STATUS"),

    /** 活动已过期：`leftSeconds <= 0` 或活动已结束。 */
    ACTIVITY_EXPIRED("ACTIVITY_EXPIRED"),

    /** 教务没说明原因：提交被拒但拿不到明确的 `checkAllowSign` 状态。 */
    UNKNOWN_SERVER_REASON("UNKNOWN_SERVER_REASON"),
    ;

    companion object {
        fun fromWire(value: String?): SignFailureReason =
            entries.firstOrNull { it.wire == value } ?: UNKNOWN_SERVER_REASON
    }
}

/** 失败事实的生命周期。`RESOLVED` / `EXPIRED` 不再计入「N 节课」。 */
enum class SignFailureStatus(val wire: String) {
    OPEN("OPEN"),
    RESOLVED("RESOLVED"),
    EXPIRED("EXPIRED"),
    ;

    companion object {
        /**
         * 未知状态落到 [OPEN]：把一条真失败静默藏起来，比多显示一条更难发现。
         * 投影层仍会按 `OPEN` 且未过期的规则过滤。
         */
        fun fromWire(value: String?): SignFailureStatus =
            entries.firstOrNull { it.wire == value } ?: OPEN
    }
}

/** 失败事实的来源。手动测试不是真的漏签，永远不进入用户可见查询。 */
enum class SignFailureSource(val wire: String) {
    AUTO("AUTO"),
    MANUAL_TEST("MANUAL_TEST"),
    ;

    companion object {
        /** 未知来源按 [AUTO] 处理，同样遵循「不静默丢掉一条真实失败」。 */
        fun fromWire(value: String?): SignFailureSource =
            entries.firstOrNull { it.wire == value } ?: AUTO
    }
}

/**
 * 失败事实的纯规则：合并与可见查询。
 *
 * 两个真实实现（App 的 DataStore 存储、暂存层）与测试替身共用这一份规则，
 * 避免「同一活动幂等」「跨天保留」「手动测试过滤」在三个地方各写一遍然后慢慢漂移。
 */
object SignFailures {

    /**
     * 同一 [SignFailure.activityId] 的幂等合并。
     *
     * 描述字段取最新一次；已经弹过窗的保持 `prompted = true`（重试不重复弹）；
     * 已经是 `RESOLVED` / `EXPIRED` 的终态不被一次迟到的重试改回 `OPEN`。
     * 来源按「已有 AUTO 就保持 AUTO」合并：手动测试不得把一条真实失败从用户
     * 可见面（投影 / 通知都过滤 `MANUAL_TEST`）里抹掉。
     */
    fun merge(existing: SignFailure?, incoming: SignFailure): SignFailure {
        if (existing == null) return incoming
        val source = if (existing.source == SignFailureSource.AUTO) {
            SignFailureSource.AUTO
        } else {
            incoming.source
        }
        return incoming.copy(
            status = if (existing.status == SignFailureStatus.OPEN) incoming.status else existing.status,
            prompted = existing.prompted || incoming.prompted,
            source = source,
        )
    }

    /**
     * 用户可见的失败：某本地自然日的全部记录，加上更早日期里仍 `OPEN` 且未过期的记录。
     *
     * - [SignFailureSource.MANUAL_TEST] 永不返回；
     * - 「更早日期」按 [zoneId] 换算，跨 0 点但活动仍有效的记录保留到活动结束；
     * - 结果按发生时间升序，投影层再决定「最急一条」。
     */
    fun visible(
        failures: Collection<SignFailure>,
        date: LocalDate,
        nowEpochMillis: Long,
        zoneId: ZoneId,
    ): List<SignFailure> = failures
        .asSequence()
        .filter { it.source != SignFailureSource.MANUAL_TEST }
        .filter { failure ->
            val occurredDate = Instant.ofEpochMilli(failure.occurredAtEpochMillis)
                .atZone(zoneId)
                .toLocalDate()
            occurredDate == date || (occurredDate.isBefore(date) && failure.isOpenAt(nowEpochMillis))
        }
        .sortedBy { it.occurredAtEpochMillis }
        .toList()
}

/**
 * 失败事实的生命周期规则（#225）。
 *
 * 收口和「该不该自动弹」都是纯判断：输入事实与当前时刻，输出活动 ID。
 * 落盘动作仍由 [StateStore] 的显式方法完成，调用方负责吞掉展示层写失败，
 * 不让它反过来影响签到控制流。
 */
object SignFailureLifecycle {

    /**
     * 已经到点但仍是 `OPEN` 的活动：应被标记 `EXPIRED`。
     *
     * `now == expiresAt` 也算过期，与 [SignFailure.isOpenAt] 的开区间比较一致；
     * 已解决 / 已过期的记录不再重复标记（幂等）。
     */
    fun expiredActivityIds(
        failures: Collection<SignFailure>,
        nowEpochMillis: Long,
    ): List<String> = failures
        .asSequence()
        .filter { it.status == SignFailureStatus.OPEN }
        .filter { it.expiresAtEpochMillis <= nowEpochMillis }
        .map { it.activityId }
        .distinct()
        .sorted()
        .toList()

    /**
     * 还没向用户展示过、现在应该自动弹窗的活动（#225 第 6 条）。
     *
     * 只看事实本身：`AUTO`、`OPEN`、未过期、`prompted == false`。
     * 是否因为大卡阻塞而暂缓弹窗，由调用方按现有 `DutyStatus` 决定，不在这里另造一套阻塞判断。
     *
     * 同一活动只要有一条记录弹过就不再返回：正常存储已按 activityId 合并，
     * 这里兜住旧数据或并发写入留下的多条。
     */
    fun promptableActivityIds(
        failures: Collection<SignFailure>,
        nowEpochMillis: Long,
    ): List<String> = failures
        .asSequence()
        .filter { it.source == SignFailureSource.AUTO }
        .filter { it.isOpenAt(nowEpochMillis) }
        .groupBy { it.activityId }
        .mapNotNull { (activityId, records) ->
            if (records.any { it.prompted }) null else activityId
        }
        .sorted()
        .toList()
}

/**
 * 读取某天的用户可见失败，并把已经到点的 `OPEN` 记录落成 `EXPIRED`（#225）。
 *
 * 为什么单独做成扩展而不是让 [StateStore.loadSignFailures] 顺手改状态：
 * 读取保持只读契约；「到期」是一个需要持久化的显式动作，前台重读与后台轮询
 * 必须走同一份实现，不能各写一遍。
 */
suspend fun StateStore.loadSignFailuresExpiringOverdue(
    date: LocalDate,
    nowEpochMillis: Long,
): List<SignFailure> {
    val loaded = loadSignFailures(date, nowEpochMillis)
    val expired = SignFailureLifecycle.expiredActivityIds(loaded, nowEpochMillis)
    if (expired.isEmpty()) return loaded
    for (activityId in expired) markSignFailureExpired(activityId)
    return loadSignFailures(date, nowEpochMillis)
}
