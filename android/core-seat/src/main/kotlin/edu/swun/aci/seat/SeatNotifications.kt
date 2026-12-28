package edu.swun.aci.seat

import java.time.LocalDate

/** 通知分类：决定 Android 侧走安静结果渠道还是高优告警渠道。 */
enum class SeatNotificationPriority {
    QUIET_RESULT,
    HIGH_ALERT,
}

enum class SeatNotificationKind {
    SUCCESS,
    PARTIAL,
    FAILED,
    NO_SEAT,
    PENDING_VERIFY,
    SESSION_EXPIRED,
    RISK_BLOCKED,
    QUERY_FAILED,
    LEDGER_CORRUPT,
    PREFERENCES_CORRUPT,
    INVALID_PREFERENCES,
}

/**
 * 一条座位预约通知：文案由核心编排生成（含日期、座位号、成功段、未覆盖段与下一步动作），
 * Android 适配层只负责把 [priority] 映射到现有安静 / 高优渠道，不再自己拼规则。
 */
data class SeatNotification(
    val kind: SeatNotificationKind,
    val priority: SeatNotificationPriority,
    val date: LocalDate?,
    val seat: String?,
    val title: String,
    val body: String,
    val reservedTimes: List<String> = emptyList(),
    val uncoveredTimes: List<String> = emptyList(),
    val nextAction: String? = null,
)

/** 核心定义的小通知端口；生产由 App 侧映射到现有通知渠道，测试用记录假实现。 */
fun interface SeatNotifier {
    suspend fun notify(notification: SeatNotification)
}

/** 通知文案构建：只给结构化结果，不包含 Cookie / 账号 / 学号等敏感信息。 */
internal object SeatNotificationComposer {

    fun success(record: SeatLedgerRecord): SeatNotification {
        val dateText = dateText(record.date)
        val seat = record.seat.orEmpty()
        val reserved = reservedTimes(record)
        val body = buildString {
            append(dateText).append(" · ").append(seat).append(" 号 · ")
            append("已预约 ").append(reserved.joinToString("、").ifBlank { "（无）" }).append("。")
            append("无需操作。")
        }
        return SeatNotification(
            kind = SeatNotificationKind.SUCCESS,
            priority = SeatNotificationPriority.QUIET_RESULT,
            date = record.date,
            seat = seat,
            title = "图书馆座位已预约 · $seat 号",
            body = body,
            reservedTimes = reserved,
            uncoveredTimes = emptyList(),
            nextAction = "无需操作",
        )
    }

    fun partial(record: SeatLedgerRecord): SeatNotification {
        val dateText = dateText(record.date)
        val seat = record.seat.orEmpty()
        val reserved = reservedTimes(record)
        val uncovered = uncoveredTimes(record)
        val details = failureReasons(record)
        val action = "未覆盖时段请自行安排"
        val body = buildString {
            append(dateText).append(" · ").append(seat).append(" 号：")
            append("成功 ").append(reserved.joinToString("、").ifBlank { "（无）" }).append("；")
            append("未覆盖 ").append(uncovered.joinToString("、").ifBlank { "（无）" }).append("。")
            if (details.isNotBlank()) append("原因：").append(details).append("。")
            append(action).append("。")
        }
        return SeatNotification(
            kind = SeatNotificationKind.PARTIAL,
            priority = SeatNotificationPriority.HIGH_ALERT,
            date = record.date,
            seat = seat,
            title = "图书馆座位只预约到部分时段",
            body = body,
            reservedTimes = reserved,
            uncoveredTimes = uncovered,
            nextAction = action,
        )
    }

    fun failed(record: SeatLedgerRecord): SeatNotification {
        val dateText = dateText(record.date)
        val seat = record.seat.orEmpty()
        val uncovered = uncoveredTimes(record)
        val details = failureReasons(record)
        val action = "请打开「图书馆座位」查看余座或调整候选座位"
        val body = buildString {
            append(dateText).append(" 没有抢到座位。")
            if (seat.isNotBlank()) append("座位 ").append(seat).append(" 号：")
            append("未覆盖 ").append(uncovered.joinToString("、").ifBlank { "（无）" }).append("。")
            if (details.isNotBlank()) append("原因：").append(details).append("。")
            append(action).append("。")
        }
        return SeatNotification(
            kind = SeatNotificationKind.FAILED,
            priority = SeatNotificationPriority.HIGH_ALERT,
            date = record.date,
            seat = seat.ifBlank { null },
            title = "图书馆座位没抢到 · $dateText",
            body = body,
            reservedTimes = emptyList(),
            uncoveredTimes = uncovered,
            nextAction = action,
        )
    }

    fun noSeat(date: LocalDate, reason: NoSeatReason, studyPeriod: StudyPeriod): SeatNotification {
        val dateText = dateText(date)
        val action = "可以换一个学习时段或调整候选座位"
        val periodText = "${studyPeriod.startText}–${studyPeriod.endText}"
        return SeatNotification(
            kind = SeatNotificationKind.NO_SEAT,
            priority = SeatNotificationPriority.HIGH_ALERT,
            date = date,
            seat = null,
            title = "图书馆座位没抢到 · $dateText",
            body = "$dateText 没有可用座位：${reason.message}。$action。",
            uncoveredTimes = listOf(periodText),
            nextAction = action,
        )
    }

    fun pendingVerify(date: LocalDate, seat: String, times: List<String>, detail: String): SeatNotification {
        val dateText = dateText(date)
        val action = "请打开超星确认是否预约成功"
        val body = buildString {
            append(dateText).append(" ").append(seat).append(" 号 ")
            append(times.joinToString("、").ifBlank { "预约" }).append(" 的提交结果没法确认。")
            if (detail.isNotBlank()) append(detail).append("。")
            append(action).append("。")
        }
        return SeatNotification(
            kind = SeatNotificationKind.PENDING_VERIFY,
            priority = SeatNotificationPriority.HIGH_ALERT,
            date = date,
            seat = seat,
            title = "图书馆座位预约结果待核验 · $seat 号",
            body = body,
            uncoveredTimes = times,
            nextAction = action,
        )
    }

    fun sessionExpired(date: LocalDate?, keptTimes: List<String>): SeatNotification {
        val action = "请打开「图书馆座位」重新登录超星"
        val body = buildString {
            if (date != null) append(dateText(date)).append(" 自动预约没有完成：")
            append("超星登录已过期。")
            if (keptTimes.isNotEmpty()) {
                append("已成功保留：").append(keptTimes.joinToString("、")).append("。")
            }
            append(action).append("。")
        }
        return SeatNotification(
            kind = SeatNotificationKind.SESSION_EXPIRED,
            priority = SeatNotificationPriority.HIGH_ALERT,
            date = date,
            seat = null,
            title = "超星登录已过期 · 请重新登录",
            body = body,
            reservedTimes = keptTimes,
            nextAction = action,
        )
    }

    fun riskBlocked(date: LocalDate, seat: String, keptTimes: List<String>, detail: String): SeatNotification {
        val action = "请打开超星手动处理验证后再说"
        val body = buildString {
            append(dateText(date)).append(" 自动预约在安全验证处停止。")
            if (detail.isNotBlank()) append(detail).append("。")
            if (keptTimes.isNotEmpty()) {
                append("已成功保留：").append(keptTimes.joinToString("、")).append("。")
            }
            append(action).append("。")
        }
        return SeatNotification(
            kind = SeatNotificationKind.RISK_BLOCKED,
            priority = SeatNotificationPriority.HIGH_ALERT,
            date = date,
            seat = seat,
            title = "座位预约被安全验证拦截 · 已停止本轮",
            body = body,
            reservedTimes = keptTimes,
            nextAction = action,
        )
    }

    fun queryFailed(date: LocalDate, message: String): SeatNotification {
        val action = "请检查网络或稍后在页面手动查看余座"
        return SeatNotification(
            kind = SeatNotificationKind.QUERY_FAILED,
            priority = SeatNotificationPriority.HIGH_ALERT,
            date = date,
            seat = null,
            title = "图书馆座位查询余座失败",
            body = "${dateText(date)} 查询余座失败：$message。$action。",
            nextAction = action,
        )
    }

    fun ledgerCorrupt(date: LocalDate?, reason: String): SeatNotification {
        val action = "请打开「图书馆座位」查看，损坏期间不会自动提交"
        return SeatNotification(
            kind = SeatNotificationKind.LEDGER_CORRUPT,
            priority = SeatNotificationPriority.HIGH_ALERT,
            date = date,
            seat = null,
            title = "预约账本损坏 · 已停止自动预约",
            body = "本机预约账本损坏（$reason），为避免重复提交已停止自动预约。$action。",
            nextAction = action,
        )
    }

    fun preferencesCorrupt(reason: String): SeatNotification {
        val action = "请打开「图书馆座位」重置或修复偏好"
        return SeatNotification(
            kind = SeatNotificationKind.PREFERENCES_CORRUPT,
            priority = SeatNotificationPriority.HIGH_ALERT,
            date = null,
            seat = null,
            title = "座位偏好损坏 · 已停止自动预约",
            body = "座位偏好文件损坏（$reason），已停止自动预约。$action。",
            nextAction = action,
        )
    }

    fun invalidPreferences(date: LocalDate, message: String): SeatNotification {
        val action = "请打开「图书馆座位」调整偏好"
        return SeatNotification(
            kind = SeatNotificationKind.INVALID_PREFERENCES,
            priority = SeatNotificationPriority.HIGH_ALERT,
            date = date,
            seat = null,
            title = "座位偏好需要调整 · 未执行自动预约",
            body = "${dateText(date)} 自动预约没有执行：$message。$action。",
            nextAction = action,
        )
    }

    fun reservedTimes(record: SeatLedgerRecord): List<String> =
        record.segments.filter { it.status == SegmentStatus.RESERVED }.map { it.timeRangeText }

    fun uncoveredTimes(record: SeatLedgerRecord): List<String> =
        record.uncovered.map { it.timeRangeText }

    fun failureReasons(record: SeatLedgerRecord): String =
        record.segments
            .filter { it.status == SegmentStatus.FAILED }
            .mapNotNull { it.failureReason?.takeIf { reason -> reason.isNotBlank() } }
            .distinct()
            .joinToString("；")

    private fun dateText(date: LocalDate): String =
        "${date.monthValue} 月 ${date.dayOfMonth} 日"
}
