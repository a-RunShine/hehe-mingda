package edu.swun.aci.signer

import kotlinx.serialization.json.JsonObject
import java.time.LocalDate

/** 单次页面 fetch 原始回传；[redirected] 表示瑞数二次导航，重载重问不计入弱网。 */
data class RawProbeResponse(
    val status: Int,
    val body: JsonObject?,
    val raw: String? = null,
    val exc: String? = null,
    val redirected: Boolean = false,
) {
    /** 转成健康分类器认识的形态（body 的顶层对象即 Python 侧的 json）。 */
    fun toProbeResponse(requireUser: Boolean = false): ProbeResponse = ProbeResponse(
        status = status,
        json = body?.let { obj -> JsonPlain.toPlainMap(obj) },
        raw = raw,
        exc = exc,
        requireUser = requireUser,
    )
}

/** 外部接缝 1/4：页面传输（唯一接触 WebView 的端口）。 */
interface PageTransport {

    suspend fun fetch(path: String, method: String = "GET", bodyJson: String? = null): RawProbeResponse

    /** 单次重载教务首页预热瑞数；不得内置重试循环，避免与协调器预算叠加。 */
    suspend fun reloadJwcIndex(): Boolean

    /** 选择性清业务与 CAS 票据 Cookie（保留瑞数通行证）。 */
    suspend fun clearAuthSessionPreservingRushi(): CookieClearOutcome

    /** 用受控凭据做唯一一次 CAS 表单提交（renew=true）。 */
    suspend fun attemptSingleCasRenewLogin(username: String, password: String): ReloginResult

    companion object {
        /** 传输层异常状态哨兵（与 Python 的 `-1` 一致）。 */
        const val TRANSPORT_FAILURE_STATUS: Int = -1
    }
}

/** 外部接缝 2/4：时钟。 */
interface Clock {
    fun nowEpochMillis(): Long
    fun currentLocalDateTime(): java.time.LocalDateTime

    companion object {
        /** 生产实现：唯一一处允许读系统时间的地方。 */
        fun system(): Clock = object : Clock {
            override fun nowEpochMillis(): Long = System.currentTimeMillis()
            override fun currentLocalDateTime(): java.time.LocalDateTime =
                java.time.LocalDateTime.now()
        }
    }
}

/** 一条已签记录。**不含任何身份字段**：只回答「哪个活动、什么时候、什么方式、哪教室域」。 */
data class SignRecord(
    val activityId: String,
    val signedAtEpochMillis: Long,
    val courseName: String = "",
    val signType: String = "",
    val roomName: String = "",
)

/** 每日事件的一条记录（追加写入，供「记录」Tab 回看）。 */
data class DailyEvent(
    val atEpochMillis: Long,
    val kind: String,
    val detail: String = "",
)

/** 某一天的汇总：事件列表 + 已签活动。 */
data class DailySummary(
    val date: LocalDate,
    val events: List<DailyEvent> = emptyList(),
    val signedActivityIds: List<String> = emptyList(),
)

/** 早间同步落盘的当日排期快照，作为跨进程冷唤醒唯一排期来源。 */
data class DailyScheduleSnapshot(
    val date: LocalDate,
    val term: String,
    val week: Int,
    val todayCourses: List<CourseScheduleItem>,
    val spans: List<WindowSpan>,
)

/** 外部接缝 3/4：状态存储（配置/快照与去重须显式失败，日事件仅作展示）。 */
interface StateStore {

    suspend fun loadConfig(): SignerConfig

    suspend fun saveConfig(config: SignerConfig)

    /** 写入当日排期快照（早间同步成功时调用一次）。 */
    suspend fun saveDailySchedule(snapshot: DailyScheduleSnapshot)

    /** 读取某一天的排期快照；没有快照返回 null（首次运行是正常状态）。 */
    suspend fun loadDailySchedule(date: LocalDate): DailyScheduleSnapshot?

    suspend fun isActivitySigned(activityId: String): Boolean

    suspend fun markActivitySigned(record: SignRecord)

    /** 凭据被判无效（被拒 / 解不开）：宿主必须清掉密文并提示重新保存。 */
    suspend fun onCredentialsInvalidated(reason: String)

    /** 读取本地凭据的三态结果，区分未存过、可用与密文损坏。 */
    suspend fun loadCredential(): CredentialLoad

    /** 稳定的设备标识：第一次生成后持久复用（不得每次提交都换）。 */
    suspend fun getOrCreateDeviceId(): String

    suspend fun appendDailyEvent(event: DailyEvent)

    suspend fun loadDailySummary(date: LocalDate): DailySummary

    // ------------------------------------------------------------ 签到失败事实

    /**
     * 记录一条签到失败：同一 [SignFailure.activityId] 幂等更新，不新增重复行。
     * 合并规则（已弹过窗保持、终态不回到 OPEN）由 [SignFailures.merge] 统一实现。
     */
    suspend fun recordSignFailure(failure: SignFailure)

    /** 补签成功：把该活动的失败标记为 `RESOLVED`。未知活动幂等无操作。 */
    suspend fun markSignFailureResolved(activityId: String)

    /** 活动结束：把该活动的失败标记为 `EXPIRED`。未知活动幂等无操作。 */
    suspend fun markSignFailureExpired(activityId: String)

    /** 弹窗实际展示后置真；持久化后重启 App 不再重复弹同一条失败。 */
    suspend fun markSignFailurePrompted(activityId: String)

    /**
     * 读取某本地自然日的用户可见失败：当天记录 + 更早日期里仍 `OPEN` 且未过期的记录。
     * `MANUAL_TEST` 来源永不返回；跨天判定需要显式传入 [nowEpochMillis]，避免存储层偷偷读墙钟。
     */
    suspend fun loadSignFailures(date: LocalDate, nowEpochMillis: Long): List<SignFailure>
}

/** 通知高优告警的类别。**枚举而不是字符串**：渠道、点按跳转与文案都挂在它上面。 */
enum class AlertKind(val wire: String) {
    SIGN_SUCCESS("sign_success"),
    SESSION_EXPIRED("session_expired"),
    RUSHI_BLOCKED("rushi_blocked"),
    CRED_REJECTED("cred_rejected"),
    WEAK_NETWORK("weak_network"),
    UNCONFIGURED_ROOM("unconfigured_room"),
    UNSUPPORTED_SIGN_TYPE("unsupported_sign_type"),
    DEDUP_UNKNOWN("dedup_unknown"),

    /** 已签状态写不进本地：服务端可能已经签上，而这一条跨进程记忆丢了。 */
    PERSIST_FAILED("persist_failed"),

    /** 课表数据永久性缺陷（例如 jasmc == jasdm）：下一轮拿到的还是同一对值，重试没用。 */
    DATA_DEFECT("data_defect"),

    /** 早间同步失败（接口 / 数据异常）：今天可能排不出任何窗口，必须让人看一眼。 */
    SYNC_FAILED("sync_failed"),

    /** 恢复链后仍无法获取健康的 `signin/detail`（与方式不支持区分）。 */
    DETAIL_UNAVAILABLE("detail_unavailable"),

    /**
     * 坐标没实测，或这一轮用了兜底点，但提交仍会继续。
     * 不能套「已拒绝自动签」那句目录文案。
     */
    COORD_WARNING("coord_warning"),
}

/** 高优告警点按后要跳到哪里。null = 不跳转，只停留在通知栏。 */
sealed class DeepLinkTarget {
    /** 地图选点页，预选某个待配教室。 */
    data class RoomPicker(val roomName: String) : DeepLinkTarget()

    /** 设置页（重新保存凭据 / 打开自动重登）。 */
    data class Settings(val section: String) : DeepLinkTarget()

    /** 今日页（需要人看一眼当前状态）。 */
    data object Today : DeepLinkTarget()

    /**
     * 签到失败列表（#224）：打开 App 并直接展开那张失败浮窗。
     *
     * 与 [Today] 分开而不是复用今日页：失败列表要的是一个「已经打开」的动作，
     * 而不是只把首页切到前台 —— 后者用户还得自己找到红卡再点「去处理」。
     */
    data object SignFailures : DeepLinkTarget()
}

/**
 * 运行日志端口：前台值守与登录落地共用，只追加一行已脱敏文本。
 *
 * 放在共享接缝文件里而不是任一个 module 内，避免两个 module 各定义一份同名接口。
 */
fun interface RunLog {
    fun append(text: String)
}

/** 外部接缝 4/4：通知（入参均为已脱敏文本；文案唯一归属此层）。 */
interface Notifier {

    fun updateForegroundStatus(courseName: String, roomName: String?, lastPollAt: String)

    fun clearForegroundStatus()

    fun postScheduleSummary(title: String, body: String, silent: Boolean)

    fun postHighPriorityAlert(
        kind: AlertKind,
        title: String,
        body: String,
        deepLink: DeepLinkTarget? = null,
    )

    /**
     * 把「今天还没解决的签到失败」交给通知层，由平台实现合并成一条通知（#224）。
     *
     * 传空列表表示当前没有未解决失败，平台应撤掉那条通知。这里只搬事实，不做过滤、
     * 计数或静音判断 —— 那些是 `SignFailureNotificationPolicy` 的纯规则，跑在 JVM 单测里。
     *
     * 缺省空实现：纯 JVM 的假通知器不关心合并通知。
     */
    fun updateSignFailureNotification(failures: List<SignFailure>, nowEpochMillis: Long) {}

    /**
     * 把这一轮已知的课程事实交给通知层填占位符。
     *
     * 缺省空实现：纯 JVM 的假通知器不用关心文案。`reset = true` 先清空再写入，
     * 避免上一节课的教室名漏到下一节。未确认教室也要把教室名写进来——拒签告警
     * 需要的 `{room}` 恰恰是「还没配上」的那间。
     */
    fun publishNotifyContext(
        course: String? = null,
        room: String? = null,
        time: String? = null,
        method: String? = null,
        allowed: String? = null,
        attempts: Int? = null,
        phase: String? = null,
        reset: Boolean = false,
    ) {}

    companion object {
        const val PHASE_NEXT = "next"
        const val PHASE_SIGNING = "signing"
        const val PHASE_PAUSED = "paused"
    }
}
