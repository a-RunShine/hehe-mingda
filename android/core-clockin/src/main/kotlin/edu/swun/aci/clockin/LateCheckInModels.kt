package edu.swun.aci.clockin

import edu.swun.aci.campus.fence.CampusFence
import edu.swun.aci.campus.fence.GcjPoint
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** 当天晚打卡时段。结束时刻由服务端按日下发，绝不写死。 */
data class ClockInWindow(val start: LocalTime, val end: LocalTime) {

    /** 当前时刻是否落在时段内（闭区间）；null 视为不在。 */
    fun contains(now: LocalDateTime): Boolean {
        val time = now.toLocalTime()
        return !time.isBefore(start) && !time.isAfter(end)
    }
}

/** 一个提交点：`gcj02` 坐标 + 用户能看懂的名字。 */
data class ClockInPoint(
    val latitude: Double,
    val longitude: Double,
    val name: String,
) {
    fun toGcj(): GcjPoint = GcjPoint(latitude, longitude)

    companion object {
        /** 开箱即用的安全中心点。 */
        val DEFAULT: ClockInPoint = ClockInPoint(
            latitude = CampusFence.SAFE_CENTER.latitude,
            longitude = CampusFence.SAFE_CENTER.longitude,
            name = CampusFence.DEFAULT_POINT_NAME,
        )
    }
}

/** 时段查询失败（与「今天没有时段」区分）。适配器用它把失败从 `null` 里分出来。 */
class ClockInWindowUnavailable(message: String) : Exception(message)

/** 会话已失效（例如接口返回 HTTP 401 或业务 code == 401），需要重新登录或换取会话。 */
class ClockInSessionExpired(message: String) : Exception(message)

/**
 * 账本键存在但解析失败（JSON 损坏 / 字段缺失 / 枚举名变了）。
 *
 * **不能把它当成「今天还没写过账本」**：损坏的账本可能对应一次已经落上的提交，
 * 直接重提等于冒第二次提交的风险。见 CODING_STANDARDS 第 3 条。
 */
class ClockInLedgerCorrupt(message: String, cause: Throwable? = null) : Exception(message, cause)

/** 计划不可用的原因。每一种对应一种调用方动作，不用异常代替。 */
enum class ClockInUnavailable {
    /** 今天不用打（`isNeedClock = false`）。 */
    NOT_NEEDED,

    /** 今天已经打过（`isClock = true`）。 */
    ALREADY_DONE,

    /** 时段查询失败（超时 / 接口错）。不猜时间。 */
    WINDOW_NOT_PUBLISHED,

    /** 服务端明确表示今天没有晚打卡时段（周末 / 节假日）。 */
    WINDOW_ABSENT,

    /** 当前已过时段。 */
    WINDOW_CLOSED,

    /** 会话不可用（登录失效、盾牌、凭据）。 */
    SESSION_UNAVAILABLE,

    /** 未知失败。 */
    UNKNOWN,
}

/** 调度器用来决定「何时唤醒」的计划；[Ready] 只是提示，不是提交授权。 */
sealed class ClockInPlan {
    data class Ready(
        val date: LocalDate,
        val window: ClockInWindow,
        /**
         * 恒等于时段开始（ADR-0018 取消随机延迟）。
         *
         * 保留字段只为兼容旧调用方构造；调度不再读写随机种子。
         */
        val targetAt: LocalDateTime,
        val point: ClockInPoint,
    ) : ClockInPlan()

    data class Unavailable(val reason: ClockInUnavailable) : ClockInPlan()
}

/** 需要人介入的原因。业务拒绝单独一档，避免被当成「会话失效」反复走自动重登。 */
enum class ClockInHumanReason {
    NO_CREDENTIAL,
    CREDENTIAL_CORRUPT,
    CREDENTIAL_REJECTED,
    SHIELD_BLOCKED,
    SESSION_EXPIRED,
    PAGE_CONTRACT_BROKEN,
    BUSINESS_REJECTED,

    /** 提交点落在围栏外：不是会话问题，动作是「先换点」。 */
    OUTSIDE_FENCE_PLACEHOLDER,

    /** 本地账本损坏：先核验，绝不再提交。 */
    LEDGER_CORRUPT,
    UNKNOWN,
}

/** 一次晚打卡的结局。预期失败全部是返回值，不抛异常。 */
sealed class ClockInOutcome {
    data object NotNeeded : ClockInOutcome()
    data object AlreadyDone : ClockInOutcome()
    data object OutsideWindow : ClockInOutcome()
    data object OutsideFence : ClockInOutcome()

    /** 提交成功且已核验。核验不到请用 [SubmittedUnverified]，不要伪装成这个值。 */
    data class Submitted(val record: ClockInRecord?) : ClockInOutcome()

    /** 回包成功但核验不到记录：显示「已提交，待核对」，不重提。 */
    data class SubmittedUnverified(val detail: String) : ClockInOutcome()

    data class NeedsHuman(val reason: ClockInHumanReason, val detail: String) : ClockInOutcome()

    data class Failed(val detail: String) : ClockInOutcome()
}

/** 核验到的一条当天记录。**不含身份字段**：只回答「什么时候、哪个点」。 */
data class ClockInRecord(
    val clockAt: LocalDateTime? = null,
    val pointName: String? = null,
)

/** 提交前的状态事实：只有这两项同时满足才允许提交。 */
data class ClockInStatusFacts(
    val isNeedClock: Boolean,
    val isClock: Boolean,
)

/** 账本阶段。`ATTEMPTING` 必须在发出请求之前持久化。 */
enum class ClockInPhase {
    ATTEMPTING,
    SUBMITTED,
    VERIFIED,
    FAILED,
}

/** 账本结果。与阶段分开：`SUBMITTED` 阶段的结果是「待核对」。 */
enum class ClockInResult {
    PENDING,
    SUCCESS,
    SUBMITTED_UNVERIFIED,
    BUSINESS_REJECTED,
    TRANSPORT_FAILED,
    NEEDS_HUMAN,
    NOT_ATTEMPTED,
}

/**
 * 晚打卡账本的一条记录。
 *
 * 至少包含票里要求的 `date`、`attemptAt`、`point`、`phase`、`result`、`verifiedAt`。
 * **不记录 Cookie / Authorization / token / 密码 / 完整学号**：`detail` 在写入前统一
 * 过 [ClockInRedaction.scrub]，存储层也只写这些结构化字段。
 */
data class ClockInLedgerEntry(
    val date: LocalDate,
    val attemptAt: LocalDateTime?,
    val point: ClockInPoint,
    val phase: ClockInPhase,
    val result: ClockInResult,
    val verifiedAt: LocalDateTime? = null,
    val detail: String = "",
)

/** 一次触发请求的结局。 */
sealed class ClockInTriggerResult {
    /** HTTP 200 且业务 `code == 0`。 */
    data object Accepted : ClockInTriggerResult()

    /** 业务 `code != 0`：只告警人工，绝不调用异常打卡接口。 */
    data class BusinessRejected(val code: Int, val message: String) : ClockInTriggerResult()

    /** 会话 / 盾牌 / 页面契约 / 凭据：需要人介入，不做业务重试。 */
    data class Rejected(
        val reason: ClockInHumanReason,
        val detail: String,
    ) : ClockInTriggerResult()

    /** 传输失败：不重试提交，下一轮先查状态。 */
    data class TransportFailed(val detail: String) : ClockInTriggerResult()
}

/** 晚打卡配置。与 `SignerConfig` 完全分开，不触发课堂配置的 v9 迁移。 */
data class ClockInConfig(
    /** 默认关闭：用户必须亲手打开。 */
    val enabled: Boolean = false,
    /**
     * 历史遗留的随机延迟上限（分钟）。
     *
     * ADR-0018 已取消随机延迟：调度不再读取它。保留字段只为兼容读取旧版本存下的
     * 配置（5 / 10 / 15），读到旧值不报错、不迁移、不生效。
     */
    val maxDelayMinutes: Int = 0,
    /** 成功且核验通过是否也发通知；默认静默。 */
    val notifyOnSuccess: Boolean = false,
) {
    fun normalized(): ClockInConfig = copy(
        maxDelayMinutes = maxDelayMinutes.coerceIn(0, MAX_DELAY_MINUTES),
    )

    companion object {
        const val DEFAULT_MAX_DELAY_MINUTES: Int = 10
        const val MAX_DELAY_MINUTES: Int = 60
    }
}

/**
 * 提交载荷的纯数据模型（明文部分）。
 *
 * 模块**不构造 AES 密文、不读密钥**：真正的加密与 token 注入留在页面上下文适配器。
 * 这里只钉住两条会安静出错的契约：`type` 必须是 `gcj02`，`imgUrl` 当前留空。
 * 文案只能说「当前这一步不要求拍照」，不能承诺「永远不用拍照」。
 */
data class ClockInSubmitPayload(
    val clockTime: String,
    val latitude: Double,
    val longitude: Double,
    val personId: String?,
    val location: String = LOCATION_TEXT,
    val type: String = CampusFence.DATUM,
    val imgUrl: String? = null,
) {
    companion object {
        /** 实测服务端接受「定位成功」这四个字作为描述字段；它不是坐标依据。 */
        const val LOCATION_TEXT: String = "定位成功"
    }
}

/** 账本与日志的脱敏：值一律打码，字段名保留，方便排查又不泄露凭据。 */
object ClockInRedaction {

    private val PATTERNS = listOf(
        Regex("(?i)(token|authorization|cookie|password|passwd|totpSecret|jsessionid)\\s*[=:]\\s*\\S+"),
        Regex("(?i)(personId|userId|学号)\\s*[=:]\\s*\\d{4,}"),
    )

    fun scrub(text: String): String {
        if (text.isEmpty()) return text
        var out = text
        for (pattern in PATTERNS) {
            out = pattern.replace(out) { match ->
                val key = match.groupValues[1]
                key + "=<redacted>"
            }
        }
        return out
    }
}

/** 首页右半卡 / 详情弹层的五态。未核验不得映射成 [DONE]。 */
enum class LateCheckInUiState {
    NOT_YET,
    READY,
    DONE,
    CLOSED,
    VERIFY_REQUIRED,
}

/** 投影给界面的一组事实；文案只在这里拼一次。 */
data class LateCheckInCard(
    val state: LateCheckInUiState,
    val title: String,
    val subtitle: String,
    val detail: String,
    val pointName: String,
    val actionLabel: String?,
    val windowText: String?,
)
