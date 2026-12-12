package edu.swun.aci.signer

import java.time.LocalDate

/** 早间同步结果（显式区分成功与失败，通知文案统一归属 [Notifier]）。 */
sealed class MorningSyncOutcome {

    /** 同步完成。没有课时 [classDay] 为 false，[silent] 由配置决定。 */
    data class Success(
        val schedule: SemesterSchedule,
        val todayCourses: List<CourseScheduleItem>,
        val spans: List<WindowSpan>,
        val pendingRooms: List<String>,
        val term: String,
        val week: Int,
        val classDay: Boolean,
        val silent: Boolean,
        val date: LocalDate,
    ) : MorningSyncOutcome()

    /**
     * 同步失败。调用点必须高优告警；绝不能当成「今天没课」。
     *
     * [sessionLossReason] 只在 [state] 为 [HealthState.SESSION_EXPIRED] 时有值：同样是
     * 「会话没了」，处置可能是「去打开自动重登」「去存凭据」「去修 Keystore」「等网络」
     * 四种之一（CODING_STANDARDS 第 2 条）。非会话失败为 null。
     */
    data class Failed(
        val state: HealthState,
        val detail: String,
        val sessionLossReason: SessionLossReason? = null,
    ) : MorningSyncOutcome()
}

/**
 * 业务会话丢失的**原因分类**。
 *
 * 为什么不是一句 detail 字符串：调用方要回答的问题不是「发生了什么」，而是「现在该做什么」。
 * 六种原因的处置互不相同 —— 开开关 / 去存凭据 / 重新保存凭据 / 人机校验后自动重登 /
 * 清 cookie 后手动登录 / 等下一轮。压成同一个字符串正是 CODING_STANDARDS 第 2 条
 * 点名的那类设计错误。
 */
enum class SessionLossReason(val wire: String) {
    /** 自动重登未启用（或历史上被停用）：用户去设置页打开即可。 */
    AUTO_RELOGIN_OFF("auto_relogin_off"),

    /** 从未保存过凭据：去设置页保存，不涉及任何数据损坏。 */
    NO_CREDENTIAL("no_credential"),

    /** 本地密文解不开（换机 / 主密钥失效）：必须重新保存一份新凭据，废密文已清。 */
    CREDENTIAL_CORRUPT("credential_corrupt"),

    /** CAS 明确拒绝或需要人机校验：凭据**仍保留**，本轮不再重复提交。 */
    CRED_REJECTED("cred_rejected"),

    /** 认证票据清不干净，带着旧 CASTGC 提交会形成死循环：本轮主动中止。 */
    COOKIE_RESIDUAL("cookie_residual"),

    /** 瞬时故障（网络、未建好的 WebView、本轮预算已用尽）：等下一轮即可。 */
    TRANSIENT("transient"),
    ;

    companion object {
        /**
         * wire -> 枚举。未知值返回 null，**由调用方显式处置**。
         *
         * 为什么返回 null 而不是兜底成 [TRANSIENT]：`DutyBlocker.sessionLossReason` 是
         * 落盘字段，旧账本里可能留着本版本不认识的 wire。把它读成「瞬时故障，等下一轮」
         * 正是 CODING_STANDARDS 第 3 条禁止的静默降级 —— 用户会被建议「什么都不用做」，
         * 而真实原因很可能是「他需要去重新保存凭据」。返回 null 之后，判定层必须显式
         * 把这条读不懂的账本升级成阻塞项（见 DutyStatusEngine.blockerForNoSnapshot）。
         */
        fun fromWire(wire: String?): SessionLossReason? =
            entries.firstOrNull { it.wire == wire }
    }
}

/** 窗口值守单轮结局；[shouldHaltWindow] 为 true 时调用方立即停止窗口并收口。 */
sealed class DutyStep {

    /** 这一轮还能不能继续等下一轮。true = 调用方必须立即收口（break 出循环并 close()）。 */
    abstract val shouldHaltWindow: Boolean

    /**
     * 这一轮什么都没发生（没活动 / 全部课都不在可签时段内）。
     *
     * [health] 是本轮探针健康，默认 [HealthState.OK]。
     * 值守侧只拿它决定空闲行要不要打破静默（连续暂无待签活动里健康变了就追加一行），
     * 不参与轮询节拍与收口判定（[shouldHaltWindow] 恒为 false）。
     */
    data class Idle(
        val health: HealthState = HealthState.OK,
    ) : DutyStep() {
        override val shouldHaltWindow: Boolean get() = false
    }

    /** 这一轮签成了一个活动。 */
    data class Signed(val activityId: String) : DutyStep() {
        override val shouldHaltWindow: Boolean get() = false
    }

    /** 发现活动但没能提交（配置/数据缺陷、去重未知、提交失败）。[reason] 已脱敏。 */
    data class Skipped(val activityId: String, val reason: String) : DutyStep() {
        override val shouldHaltWindow: Boolean get() = false
    }

    /**
     * 业务会话失效，且本轮恢复失败（或压根没开自动重登）。
     *
     * [reason] 默认 [SessionLossReason.TRANSIENT]，使既有调用点不改也能编译；新代码必须显式给值。
     */
    data class SessionLost(
        val detail: String,
        val reason: SessionLossReason = SessionLossReason.TRANSIENT,
    ) : DutyStep() {
        override val shouldHaltWindow: Boolean get() = true
    }

    /** 瑞数拦截，预热重试后仍不通过。 */
    data object RushiBlocked : DutyStep() {
        override val shouldHaltWindow: Boolean get() = true
    }

    /** 已签状态落盘失败：服务端可能签上了，本地没记住 —— 必须停下本轮。 */
    data class PersistFailed(val detail: String) : DutyStep() {
        override val shouldHaltWindow: Boolean get() = true
    }
}

/** 一次窗口值守的收口统计（[WindowDuty.close] 幂等返回同一结果）。 */
data class WindowDutyResult(
    val signedActivityIds: List<String>,
    val skippedReasons: List<String>,
    /** 本窗口里教务确实返回过活动。老师没发签时为 false，不能据此报漏签。 */
    val activityDiscovered: Boolean = false,
    /** 发现到的活动全部有成功记录（本窗口新签上，或进来之前就已经签过）。 */
    val signedSuccess: Boolean = false,
)
