package edu.swun.aci.app.data

import edu.swun.aci.signer.RedactedSummary

/**
 * 自动值守运行时账本：跨进程、跨闹钟都要重建的那份「现在到底到哪一步了」。
 *
 * 为什么单独落盘而不是留在服务实例内存里：早间同步由 WorkManager / 闹钟驱动，
 * 窗口值守由另一条闹钟拉起，进程随时可能被杀。留在内存里的状态在冷启动后等于没有，
 * 而界面需要显示「上次同步什么时候 / 排了几条闹钟 / 现在是不是在轮询」。
 *
 * 这是一个**纯数据**对象：不依赖 Android 的 `Context`，所以 DutyStatus 判定与 JVM
 * 单测可以直接构造它。所有自由文本在写入与读出两侧都过 [RedactedSummary.scrub]。
 */
data class DutyRuntimeLedger(
    val sync: SyncState = SyncState(),
    val alarmSync: AlarmSyncState = AlarmSyncState(),
    val blockers: List<DutyBlocker> = emptyList(),
    val windowRuntime: WindowRuntimeState = WindowRuntimeState(),
) {

    /** 目前是否记着某类阻塞项。 */
    fun hasBlocker(kind: DutyBlockerKind): Boolean = blockers.any { it.kind == kind }

    /** 取某类阻塞项的记录（没有则 null）。 */
    fun blocker(kind: DutyBlockerKind): DutyBlocker? = blockers.firstOrNull { it.kind == kind }

    /**
     * 记录一条阻塞项。同 kind 只保留最新一条（旧记录被替换），避免同一故障在账本里
     * 越堆越多 —— 界面只需要知道「现在卡在哪」。
     */
    fun withBlocker(blocker: DutyBlocker): DutyRuntimeLedger = copy(
        blockers = blockers.filterNot { it.kind == blocker.kind } + blocker,
    )

    /** 清除若干类阻塞项（只由**已验证的真实信号**调用，见 DutyStatusEngine 的注释）。 */
    fun withoutBlockers(vararg kinds: DutyBlockerKind): DutyRuntimeLedger {
        if (kinds.isEmpty()) return this
        val dropped = kinds.toSet()
        return copy(blockers = blockers.filterNot { it.kind in dropped })
    }

    /** 清空全部阻塞项（总开关关闭 / 用户主动停止值守时）。 */
    fun clearedBlockers(): DutyRuntimeLedger = copy(blockers = emptyList())

    companion object {
        /** 冷启动初值：什么都没发生过。它不是「损坏」，缺文件才是正常状态。 */
        fun coldStart(): DutyRuntimeLedger = DutyRuntimeLedger()
    }
}

/** 最近一次同步的结局。 */
data class SyncState(
    val lastSyncEpochMillis: Long? = null,
    val lastSyncDate: String? = null,
    val lastAutoSyncAttemptEpochMillis: Long? = null,
    val syncInProgress: Boolean = false,
    val lastSyncFailure: SyncFailure? = null,
)

/** 同步失败的事实（不含任何凭据或身份字段）。 */
data class SyncFailure(
    val healthState: String,
    val sessionLossReason: String?,
    val detail: String,
    val atEpochMillis: Long,
)

/** 最近一次闹钟排程的结局。 */
data class AlarmSyncState(
    val scheduledDate: String? = null,
    val scheduledAtEpochMillis: Long? = null,
    val morningSyncAtMillis: Long? = null,
    val morningSyncScheduled: Boolean = false,
    val exactAlarmGranted: Boolean = false,
    val failedWindowAlarms: Int = 0,
    val plannedWindows: List<PlannedWindowRecord> = emptyList(),
)

/**
 * 一条已排定的窗口闹钟（够界面展示与「今天排的还对不对」核对即可）。
 *
 * [spanKey] 是**计划时段的确定性标识**（#151）：核对「今天排的还是不是这一份」只认它，
 * 不再依赖墙钟字符串；旧账本没有这个键时为 null，此时退回按起止比对。
 */
data class PlannedWindowRecord(
    val wakeAtIso: String,
    val stopAtIso: String,
    val triggerAtMillis: Long,
    val courseNames: List<String>,
    val spanKey: String? = null,
)

/**
 * 一条**受阻**的原因。类型而不是字符串：不同 kind 的处置动作完全不同
 * （去开精确闹钟权限 / 去登录 / 去存凭据 / 等下一轮），压成一个字符串就无法生成引导。
 */
data class DutyBlocker(
    val kind: DutyBlockerKind,
    val detail: String,
    val occurredAtEpochMillis: Long,
    val snapshotDate: String? = null,
    val sessionLossReason: String? = null,
)

/** 阻塞项的互斥类型。`wire` 是落盘值，改名等于让老账本读不回来。 */
enum class DutyBlockerKind(val wire: String) {
    /** 系统没给精确闹钟权限（或排程被拒）：到点不会醒。 */
    EXACT_ALARM_DENIED("exact_alarm_denied"),

    /** 业务会话失效（且本轮自动恢复没成功）。 */
    SESSION_EXPIRED("session_expired"),

    /** 瑞数通行证没拿到：需要同上下文预热重试。 */
    RUSHI_BLOCKED("rushi_blocked"),

    /** 同步失败（接口 / 数据 / 弱网）。 */
    SYNC_FAILED("sync_failed"),

    /** 系统拒绝从后台拉起前台服务（厂商后台限制）。 */
    SERVICE_START_REFUSED("service_start_refused"),

    /** 窗口本该在轮询，但心跳超时：服务被杀或没被唤醒。 */
    SERVICE_INTERRUPTED("service_interrupted"),

    /**
     * 窗口本该在轮询，进程对象还在但心跳超时：这一轮探测没有返回。
     *
     * 与 [SERVICE_INTERRUPTED] 分开，是因为处置不同：进程还在时去改自启动和电池
     * 策略不会让卡住的这一轮继续；要先关掉自动值守再打开。
     */
    PROBE_STALLED("probe_stalled"),

    /** 本地状态文件损坏。 */
    CORRUPT_STATE("corrupt_state"),
    ;

    companion object {
        /**
         * 已删除的 wire 值 -> 现在的等价取值。**只放真实的迁移映射**。
         *
         * `cred_rejected` 在 #91 / D4 里被删掉了：CAS 拒绝实际一直落成
         * `SESSION_EXPIRED + cred_rejected`，那个独立枚举从来没有写入点。老账本里
         * 如果还留着这条，读回来必须**等价降级**，不能当成损坏（CODING_STANDARDS 第 3 条：
         * 「文件在但读不出来」才该抛错；这里文件是好的，只是版本旧了）。
         */
        private val LEGACY_WIRE_ALIASES: Map<String, DutyBlockerKind> = mapOf(
            "cred_rejected" to SESSION_EXPIRED,
        )

        /** wire -> 枚举；未知值返回 null，由调用方显式处置（绝不兜底成某一种）。 */
        fun fromWire(wire: String?): DutyBlockerKind? {
            entries.firstOrNull { it.wire == wire }?.let { return it }
            return wire?.let { LEGACY_WIRE_ALIASES[it] }
        }

        /** 落盘形态的严格解析：未知值直接抛，不静默降级。 */
        fun requireWire(wire: String?): DutyBlockerKind =
            fromWire(wire) ?: throw IllegalArgumentException("未知的阻塞项类型：" + wire)
    }
}

/**
 * 当前窗口的心跳。`lastHeartbeatEpochMillis` 是判「服务还在不在」的唯一依据：
 * 进程活着但心跳不更新 = 协程卡死，与进程被杀同样需要提示。
 *
 * ## #151：两份独立事实，判定只认第一份
 *
 * - [plannedSpanKey]：**计划时段的确定性标识**（见 [edu.swun.aci.signer.WindowSpan.spanKey]）。
 *   「在跑的这一段是不是当前这一段」只按它比对；跨进程冷启动也能重建。
 * - [windowStartedAtIso]：服务**实际**进窗的墙钟时刻，只用于排障，不参与判定。
 *
 * 旧实现只有一个实际墙钟字段，判定层却要求它逐字符等于计划的整分 `wakeAt` ——
 * 服务晚进窗几毫秒，界面就永远判不出「轮询中」（#149）。
 */
data class WindowRuntimeState(
    val pollingActive: Boolean = false,
    val plannedSpanKey: String? = null,
    val windowStartedAtIso: String? = null,
    val windowStopAtIso: String? = null,
    val currentCourseName: String? = null,
    val currentRoomName: String? = null,
    val lastPollAtText: String? = null,
    val lastHealthWire: String? = null,
    val signedCountInWindow: Int = 0,
    val lastHeartbeatEpochMillis: Long = 0L,
    /**
     * **当前活动最近一次探测**的 `checkAllowSign` 服务端可签状态 wire（#296），如 `NOT_IN_TIME`，
     * 可能来自前几轮。null = 没有活动 / 探测失败；旧账本缺这个键时同样读成 null。
     */
    val lastServerSignStatus: String? = null,
    /**
     * **当前活动最近一次探测**推出的绝对到期时刻（epoch 毫秒，#296）。
     * 存绝对时刻而不是剩余秒：活动签到成功后事实仍跨轮保留，剩余秒会冻在第一次读到的值。
     * 无活动 / 未读到为 null。
     */
    val activityEndsAtEpochMillis: Long? = null,
)

/** 记一条阻塞项的快捷构造：所有文本都在这里过一遍脱敏，调用点不必各自记得。 */
fun dutyBlocker(
    kind: DutyBlockerKind,
    detail: String,
    atEpochMillis: Long,
    snapshotDate: String? = null,
    sessionLossReason: String? = null,
): DutyBlocker = DutyBlocker(
    kind = kind,
    detail = RedactedSummary.scrub(detail),
    occurredAtEpochMillis = atEpochMillis,
    snapshotDate = snapshotDate,
    sessionLossReason = sessionLossReason,
)
