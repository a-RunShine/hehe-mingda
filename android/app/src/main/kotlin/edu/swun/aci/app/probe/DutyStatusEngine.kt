package edu.swun.aci.app.probe

import edu.swun.aci.app.data.DutyBlocker
import edu.swun.aci.app.data.DutyBlockerKind
import edu.swun.aci.app.data.DutyRuntimeLedger
import edu.swun.aci.app.data.WindowRuntimeState
import edu.swun.aci.app.data.dutyBlocker
import edu.swun.aci.signer.ClockText
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.DailyScheduleSnapshot
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.RoomRejectReason
import edu.swun.aci.signer.ServerSignStatus
import edu.swun.aci.signer.SessionLossReason
import edu.swun.aci.signer.SignerConfig
import edu.swun.aci.signer.WindowSpan
import java.time.LocalDateTime

/**
 * 值守状态（DutyStatus）的**六种**互斥取值与「现在该给用户看什么」的**纯**判定。
 *
 * 为什么必须是一层纯逻辑：界面原来把「现在是什么状态」散在 Composable 的 if 里，
 * 于是「断线了但看起来正常」这类错误只能靠真机肉眼发现。收到这里之后：
 *  - 六种取值（已关闭 / 同步中 / 等待窗口中 / 窗口预热就绪 / 轮询中 / 异常受阻）互斥且穷尽，
 *    新增一种时编译期就红；
 *  - 心跳超时、30 秒补同步冷却这些**边界**能在 JVM 单测里被钉住（不用等真机）；
 *  - 界面层退化成「照着 DutyStatus 渲染」。
 *
 * 本文件**不依赖任何 Android 类**：配置、快照、账本、时刻全部由调用方传入。
 * 用户可见的文案不在这里 —— 见同包的 [DutyGuidanceCatalog]。
 */

/** 一条可执行的补救动作。落盘 / 深链都认 [wire]，改名等于让老账本读不回来。 */
enum class DutyRemediationAction(val wire: String) {
    /** 去系统设置里允许「闹钟和提醒」（精确闹钟），否则窗口闹钟不会准点响。 */
    OPEN_EXACT_ALARM_SETTINGS("open_exact_alarm_settings"),

    /** 打开登录页人工完成一次登录（CAS 拒绝 / 需要人机校验时）。 */
    OPEN_LOGIN_WEBVIEW("open_login_webview"),

    /** 去「凭据与自动重登」设置页保存 / 重新保存本地凭据。 */
    OPEN_CREDENTIAL_SETTINGS("open_credential_settings"),

    /** 打开教务首页做一次同上下文预热（瑞数通行证没拿到时）。 */
    OPEN_JWC_HOME("open_jwc_home"),

    /** 去应用详情页允许自启动（部分 ROM 的后台限制会让服务起不来）。 */
    OPEN_APP_DETAILS_AUTOSTART("open_app_details_autostart"),

    /** 去系统设置里把本应用排除出电池优化。 */
    OPEN_BATTERY_OPTIMIZATION("open_battery_optimization"),

    /** 去系统设置里允许通知（否则所有告警都发不出来）。 */
    OPEN_NOTIFICATION_SETTINGS("open_notification_settings"),

    /** 重试一次同步（**只**给同步失败的阻塞项用）。 */
    RETRY_SYNC_NOW("retry_sync_now"),

    /** 查看本地状态损坏的细节（此时唯一的正解往往就是清数据重来）。 */
    VIEW_CORRUPT_DETAIL("view_corrupt_detail"),

    /** 去教室配置页给某个教室补坐标（判断依据见 [DutyLocalWarning.roomName]）。 */
    OPEN_ROOM_CONFIG("open_room_config"),

    /**
     * 立刻把当前可签时段的值守拉起来（#151）。
     *
     * 只挂在「已经在窗内、但服务没在跑 / 心跳停了」这一条异常上。正常等待与正常轮询
     * 都不许出现这颗按钮 —— 否则用户会以为自动值守需要人一直点。
     */
    START_WINDOW_DUTY_NOW("start_window_duty_now"),
    ;
}

/**
 * 一个阻塞项对用户说的话：一句平白的「为什么」，加上可以照着做的步骤。
 *
 * 为什么把「原因」与「步骤」分开存：两者面向的读者不同 —— 原因要在状态卡片上一眼看完，
 * 步骤要能一条条点着做。拼成一段长文本后，两种情况都做不好。
 */
data class DutyGuidance(
    val cause: String,
    val steps: List<String>,
    val action: DutyRemediationAction?,
) {
    init {
        // 空步骤的引导等于没有引导：界面会显示一张只有「怎么了」没有「怎么办」的卡片。
        require(steps.isNotEmpty()) { "补救引导必须至少有一条步骤" }
    }
}

/**
 * 阻塞项的优先级：**越靠前越先修**。
 *
 * 判据不是「严重程度」，而是「修好它才能修下一个」：
 *  - 状态坏了，其它一切读数都不可信；
 *  - 会话 / 凭据坏了，就算闹钟准点响也签不上；
 *  - 精确闹钟没权限，会话修好了也不会被叫醒；
 *  - 服务起不来 / 心跳断了，排在闹钟之后（它是运行期故障，不是配置故障）；
 *    心跳断了再按进程在不在分成「探测卡住」与「服务中断」；
 *  - 瑞数与同步失败最后（它们多数会自己恢复）。
 */
val DUTY_BLOCKER_PRIORITY: List<DutyBlockerKind> = listOf(
    DutyBlockerKind.CORRUPT_STATE,
    DutyBlockerKind.SESSION_EXPIRED,
    DutyBlockerKind.EXACT_ALARM_DENIED,
    DutyBlockerKind.SERVICE_START_REFUSED,
    DutyBlockerKind.PROBE_STALLED,
    DutyBlockerKind.SERVICE_INTERRUPTED,
    DutyBlockerKind.RUSHI_BLOCKED,
    DutyBlockerKind.SYNC_FAILED,
)

/** 一条阻塞项 + 它的引导。 */
data class DutyBlockerView(
    val blocker: DutyBlocker,
    val guidance: DutyGuidance,
)

/**
 * 值守状态。互斥取值，与 GLOSSARY「值守状态」条目一一对应。
 *
 * #153 新增 [WarmingUp]：服务已经在窗内保活、但还没到正式轮询起点。它以前会被误判成
 * [Polling]（心跳新鲜、账本说在轮询），于是首页在整个预热期都写着「轮询中」，
 * 用户以为已经探测了 5 分钟却一个活动都没发现。
 */
sealed class DutyStatus {

    /** 已关闭：总开关是关的，什么都不该跑。 */
    data object Disabled : DutyStatus()

    /**
     * 异常受阻：有阻塞项。[primary] 是最高优先级的那个，[secondary] 按优先级降序余下全部。
     * 每个都带自己的引导 —— 用户修完第一条，卡片上还有第二条。
     */
    data class Blocked(
        val primary: DutyBlockerView,
        val secondary: List<DutyBlockerView>,
    ) : DutyStatus()

    /** 同步中：正在拉课表 / 重排闹钟。 */
    data object Syncing : DutyStatus()

    /**
     * 轮询中：正处在可签时段、账本记着的窗口与当前时段一致、且服务真的活着。
     *
     * [signedCountInWindow] 是本节窗口内已签次数。**只给计数，不给格式化文案**：
     * 同一条事实存两份（原始计数 + 已格式化文案）迟早会不一致，而届时两处都自洽。
     * 文案由 [edu.swun.aci.app.ui.pollingDetail] 负责。
     */
    data class Polling(
        val courseName: String,
        val roomName: String?,
        val lastPollAtText: String?,
        val lastHealthWire: String?,
        val signedCountInWindow: Int,
    ) : DutyStatus()

    /**
     * 窗口预热就绪：已经进了**可签时段**（`wakeAt <= now < pollingStart`），服务活着、
     * 心跳新鲜，但正式轮询还没开始（#153）。
     *
     * [detail] 是给用户的一句话（「预热已就绪，10:15 开始轮询」）；倒计时由首页
     * 按窗口自己算，不在这里存格式化结果。
     */
    data class WarmingUp(val detail: String) : DutyStatus()

    /** 等待窗口中：开着值守、**闹钟确实被系统受理过**，等下一个时段 / 下一次同步。 */
    data class WaitingWindow(val detail: String) : DutyStatus()
}

/** 本地告警的类别（不阻塞值守，但必须让人看见）。 */
enum class DutyWarningKind(val wire: String) {
    NOTIFICATION_PERMISSION_MISSING("notification_permission_missing"),
    BATTERY_OPTIMIZATION_NOT_IGNORED("battery_optimization_not_ignored"),
    PENDING_ROOM("pending_room"),
    /**
     * 真正无法定位的地点（#152）：既命不中任何已知楼栋，又没在教室表里确认过，
     * 或者本身是 **教室代码** 形态。这类课程一律拒签，并必须升到首页明示。
     */
    UNKNOWN_ROOM("unknown_room"),
    COURSE_MISSING_JXBID("course_missing_jxbid"),
    COURSE_TIME_UNPARSABLE("course_time_unparsable"),

    /**
     * 整学期课表缓存已越过兜底护栏（#154）：超过 14 天没联网，或日历已过学期末。
     *
     * 它**不是**阻塞项：本地兜底排班已经停了，但「今天的实时快照」路径仍然正常。
     * 之所以必须让用户看见，是因为这条缓存曾经让排班照常工作，现在断了，
     * 而用户看到的只是「今天什么都没发生」。
     */
    SEMESTER_CACHE_EXPIRED("semester_cache_expired"),
    ;

    companion object {
        fun fromWire(wire: String?): DutyWarningKind? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * 一条本地告警。[roomName] 只在教室类告警上有值，供深链直接跳过去。
 *
 * 为什么告警不能升格成阻塞项：它们每一项都只是「少了一层保险」——
 * 通知权限没了仍然能值守（只是看不到结果），电池优化没关只是可能被杀，
 * 待配教室只影响那一门课。把它们塞进 [DutyStatus.Blocked] 会让用户以为全停了。
 */
data class DutyLocalWarning(
    val kind: DutyWarningKind,
    val message: String,
    val action: DutyRemediationAction?,
    val roomName: String? = null,
)

/**
 * 「整学期缓存过期」这条提醒的全部事实（#154）。
 *
 * [message] 由 [ServiceRuntimeLogic.expiredCacheMessage] 生成（原因不同说法不同）；
 * [action] 固定是重新同步，但单独给字段是为了让界面不必自己判。
 */
data class SemesterCacheExpiryNotice(
    val expiry: edu.swun.aci.signer.FallbackExpiry,
    val ageDays: Long,
    val rawWeek: Int,
    val maxWeek: Int,
    val message: String,
    val action: DutyRemediationAction? = DutyRemediationAction.RETRY_SYNC_NOW,
)

/**
 * 判定所需的一切输入。全部由调用方传入 —— 本层**不读墙钟、不读 Android**。
 *
 * [now] 与 [nowEpochMillis] 必须是同一个时刻的两种表示：前者用于窗口比较，
 * 后者用于心跳比较。让调用方一起传，是为了让「跨零点」这类边界在单测里可复现。
 */
data class DutyInput(
    val config: SignerConfig,
    val snapshot: DailyScheduleSnapshot?,
    val runtime: DutyRuntimeLedger,
    val exactAlarmGranted: Boolean,
    val notificationPermissionGranted: Boolean,
    val batteryOptimizationIgnored: Boolean,
    val isServiceLiveInProcess: Boolean,
    val now: LocalDateTime,
    val nowEpochMillis: Long,
    /**
     * 整学期缓存过期的提醒（#154）。null = 缓存没过期，或今天的实时快照已经覆盖了它。
     *
     * 为什么必须显式传入而不是判定层自己读磁盘：判定层是纯函数，读不到磁盘；
     * 而「首页诚不诚实」恰恰取决于这条事实有没有被接进来。
     */
    val semesterCacheExpiry: SemesterCacheExpiryNotice? = null,
)

/**
 * 回到前台 / 开机后该做的**一件事**。
 *
 * 为什么是一个动作而不是一串：这个决定要在回到前台的瞬间快速落地，
 * 返回值越窄，越不可能出现「顺手又拉了一次网络同步」这种副作用。
 */
sealed class ForegroundEntryAction {

    /** 总开关关着：把闹钟与兜底任务都撤掉。 */
    data object EnsureSchedulesCancelled : ForegroundEntryAction()

    /** 已有一次同步在跑 / 冷却期内：什么都不做，等它。 */
    data object WaitExistingSync : ForegroundEntryAction()

    /** 只重排本地闹钟（AlarmManager），**不碰教务接口**。 */
    data object RescheduleLocalAlarmsOnly : ForegroundEntryAction()

    /**
     * 记下「精确闹钟被拒」这个阻塞项。
     *
     * 两个字段都是**判定层的结论**，壳层只按它们落地，不再自己去查账本 —— 那正是一个
     * 只活在 Activity 里、JVM 单测碰不到的决策分支（CODING_STANDARDS 第 8 条）：
     *  - [reschedule]：对账算出的「本地闹钟该不该重排」；
     *  - [shouldPersistBlocker]：账本里还没有这条阻塞项，这次要把它写下去。
     */
    data class RecordExactAlarmDenied(
        val reschedule: Boolean,
        val shouldPersistBlocker: Boolean,
    ) : ForegroundEntryAction() {

        /** 这一次要不要真的去排一次：需要重排，或者需要把阻塞项写进账本。壳层只看这一个字段。 */
        val shouldScheduleNow: Boolean get() = reschedule || shouldPersistBlocker
    }

    /** 停在阻塞项上：等用户处理，不自动重试。 */
    data class StayOnBlocker(val kind: DutyBlockerKind) : ForegroundEntryAction()

    /** 触发一次自动早间同步（含 07:30 之后的情况）。 */
    data object TriggerAutoMorningSync : ForegroundEntryAction()

    /**
     * 此刻已经落在某个有效窗口内，但服务不在进程里 / 心跳没在跑这一段
     * —— 立刻把窗口值守拉起（#151）。
     *
     * 为什么必须是一个独立动作而不是复用 [RescheduleLocalAlarmsOnly]：重排闹钟要等
     * AlarmManager 到点（旧实现是延迟 2 秒的一条补醒），而这一刻课已经在上了，
     * 再绕一圈就是 #149 的现场。壳层拿到它就应当直接 startForegroundService。
     */
    data object StartActiveWindowNow : ForegroundEntryAction()
}

/**
 * 首页 hero 需要的**运行事实**（#153 / #150 Spec C2）。
 *
 * 为什么由判定层给出而不是界面自己说：hero 只拿得到「活 / 轮询中」两个布尔，
 * 却要在「窗内 + 服务已死」时降级成红色告警。旧实现只在主阻塞项是
 * `SERVICE_INTERRUPTED` 时才交出 `live = false`，于是账本里只要另有
 * `SYNC_FAILED` / `RUSHI_BLOCKED` / `EXACT_ALARM_DENIED`，hero 就会在服务已死时
 * 照样显示绿色「正在轮询值守」。
 *
 * 现在判据只有一条：**此刻在窗内、却没有这一段的轮询证据 → 一律 `live = false`**，
 * 与账本里有没有别的阻塞项无关。
 */
data class HeroRuntimeFacts(
    val live: Boolean,
    val polling: Boolean,
    val currentCourseName: String? = null,
    val lastPollAtText: String? = null,
    val lastHealthWire: String? = null,
    val signedCountInWindow: Int = 0,
    /** 最近一次服务端可签状态（#296）；null = 没活动 / 探测失败，hero 回退本地推算。 */
    val lastServerSignStatus: ServerSignStatus? = null,
    /** 当前活动剩余秒（#296）；由账本里的绝对到期时刻减当前时刻得到，null = 没有可展示的活动。 */
    val activityLeftSeconds: Int? = null,
)

object DutyStatusEngine {

    /** 心跳判活的下限：轮询间隔再短，也不该在 1 分钟内就判死。 */
    const val MIN_HEARTBEAT_FRESH_MILLIS: Long = 60_000L

    /** 心跳宽限：两个轮询周期 + 30 秒（留给一轮慢请求与一次 GC）。 */
    const val HEARTBEAT_GRACE_MILLIS: Long = 30_000L

    /** 自动补同步的冷却：同一次「回到前台」在 30 秒内不重复打接口。 */
    const val RESUME_AUTO_SYNC_COOLDOWN_MILLIS: Long = 30_000L

    /** 心跳多旧就算「服务已经不在」。[pollIntervalMillis] 来自配置。 */
    fun heartbeatTimeoutMillis(pollIntervalMillis: Long): Long =
        maxOf(MIN_HEARTBEAT_FRESH_MILLIS, 2 * pollIntervalMillis + HEARTBEAT_GRACE_MILLIS)

    /** 窗口内的心跳是否还新鲜（now - 上次心跳 <= 超时阈值）。 */
    fun isHeartbeatFresh(
        window: WindowRuntimeState,
        pollIntervalMillis: Long,
        nowEpochMillis: Long,
    ): Boolean {
        if (window.lastHeartbeatEpochMillis <= 0L) return false
        val age = nowEpochMillis - window.lastHeartbeatEpochMillis
        return age <= heartbeatTimeoutMillis(pollIntervalMillis)
    }

    /**
     * Q9：账本说「正在轮询」、窗口也还没收口，但心跳已经超时。
     *
     * 这里只回答「心跳是不是停了」。进程还在与进程已经不在，卡片和处置不同，
     * 由 [withDetectedInterruption] 分成 [DutyBlockerKind.PROBE_STALLED] 与
     * [DutyBlockerKind.SERVICE_INTERRUPTED]。2026-12-01 的现场是服务对象活着、
     * 协程从 08:40 起不再写心跳，11:00 仍写「轮询中 · 健康 ok」。
     */
    fun heartbeatStalled(input: DutyInput): Boolean {
        if (!input.runtime.windowRuntime.pollingActive) return false
        val stopAt = parseDateTime(input.runtime.windowRuntime.windowStopAtIso) ?: return false
        if (input.now.isAfter(stopAt)) return false
        return !isHeartbeatFresh(
            input.runtime.windowRuntime,
            input.config.pollIntervalMillis,
            input.nowEpochMillis,
        )
    }

    /** 阻塞项 -> 引导。措辞只有一个来源：[DutyGuidanceCatalog]。 */
    fun guidanceFor(blocker: DutyBlocker): DutyGuidance = DutyGuidanceCatalog.guidanceFor(blocker)

    /**
     * 「本节已签 N 次，继续防二次点名」—— 只在签过之后出现。
     *
     * 这是**唯一**的格式化点：判定层只输出 [DutyStatus.Polling.signedCountInWindow] 这个
     * 原始计数，界面层调这里拿文案（#91 / S7：同一条事实不存两份）。
     */
    fun signedCountLabel(signedCount: Int): String? =
        if (signedCount >= 1) "本节已签 " + signedCount + " 次，继续防二次点名" else null

    /**
     * 判定当前值守状态。**六种取值互斥**，判定顺序就是优先级：
     * 状态损坏 -> 已关闭 -> 同步中 -> 窗内失守 / 其它阻塞 -> 轮询中 -> 窗口预热就绪 -> 等待窗口。
     *
     * 「轮询中」与「等待窗口中」都必须拿出证据（#91 的存在理由）：
     *  - 轮询中 = 账本说正在轮询 + 账本窗口区间与当前可签时段一致 + 服务活着；
     *  - 等待中 = 今天这次排程真的被系统受理（见 [alarmEvidenceHolds]）。
     * 任一证据缺失时宁可报「异常受阻」，也不猜一个看起来正常的中间态。
     */
    fun evaluate(input: DutyInput): DutyStatus {
        if (!input.config.dutyEnabled) return DutyStatus.Disabled

        val ledger = withDetectedInterruption(input)
        // 状态损坏排在最前：这时候「同步中」「轮询中」都是不可信的读数。
        if (ledger.hasBlocker(DutyBlockerKind.CORRUPT_STATE)) {
            return blockedOf(ledger)
        }

        if (ledger.sync.syncInProgress) return DutyStatus.Syncing

        val active = activeSpan(input.snapshot, input.now)
        // #149 / #151：已经在窗内却没有轮询证据 —— 这是「失守」，不是「等待」。
        // 必须在这一步就出告警，绝不许顺着走到 waitingDetail 把当前时段过滤掉、
        // 改成渲染下一节（如晚课）的等待文案。
        // #150 Spec C2：即使账本里已有别的阻塞项，也必须把
        // SERVICE_INTERRUPTED 补进清单 —— 否则它会被一条无关的配置阻塞项盖住，
        // 用户看不到「课正在上，值守没在跑」（Spec C2）。
        // 排序仍交给 [blockedOf] 走 [DUTY_BLOCKER_PRIORITY]：优先级更高的阻塞项
        // （状态损坏 / 会话 / 精确闹钟）仍是主位，SERVICE_INTERRUPTED 出现在 secondary。
        if (active != null && !pollingEvidenceHolds(input, ledger, active)) {
            return blockedOf(withInWindowAlert(input, ledger, active))
        }
        if (ledger.blockers.isNotEmpty()) return blockedOf(ledger)

        // #153：窗内、服务活着，但还没到正式轮询起点 —— 这是「预热就绪」，不是「轮询中」。
        // 必须排在 Polling 之前：预热期同样有 pollingActive 与新鲜心跳，否则永远判成轮询中。
        if (active != null && pollingEvidenceHolds(input, ledger, active)) {
            // 轮询起点只有一个实现（[ServiceRuntimeLogic.windowPollingStart]），判定层与壳层同源。
            val pollingStart = ServiceRuntimeLogic.windowPollingStart(
                active.wakeAt, input.config.wakeLeadMinutes,
            )
            if (pollingStart != null && input.now.isBefore(pollingStart)) {
                return DutyStatus.WarmingUp(
                    "预热已就绪，" + ClockText.hhmm(pollingStart) + " 开始轮询",
                )
            }
            val window = ledger.windowRuntime
            return DutyStatus.Polling(
                courseName = window.currentCourseName.orEmpty(),
                roomName = window.currentRoomName,
                lastPollAtText = window.lastPollAtText,
                lastHealthWire = window.lastHealthWire,
                signedCountInWindow = window.signedCountInWindow,
            )
        }
        val snapshot = input.snapshot
        if (snapshot == null || !alarmEvidenceHolds(input, ledger, snapshot)) {
            // 没有「今天真的被受理过闹钟」的证据：不许渲染「等待窗口中」。
            return blockedForMissingAlarmEvidence(input, ledger)
        }
        return DutyStatus.WaitingWindow(waitingDetail(input, snapshot))
    }

    /**
     * hero 的运行事实：null = 没有相反的证据，hero 按正常时间线投影。
     *
     * 只给三件事：轮询中（带事实）、预热就绪（活但不轮询）、窗内失守（既不活也不轮询）。
     * [status] 允许调用方把已经算过的判定传回来，避免同一帧重复 `evaluate` 两遍。
     */
    fun heroRuntime(
        input: DutyInput,
        status: DutyStatus = evaluate(input),
    ): HeroRuntimeFacts? {
        val ledger = withDetectedInterruption(input)
        // 心跳已经停了就不再是「活得健康」：进程对象还在也一样。
        // 这条必须排在 pollingEvidenceHolds 之前——后者把进程内实例当作证据之一，
        // 于是 2026-12-01 那种「服务对象活着、协程卡住」的现场会在首页继续显示
        // 「健康 ok」。状态判定已经报 PROBE_STALLED，hero 不能与它分叉。
        if (heartbeatStalled(input)) {
            return HeroRuntimeFacts(live = false, polling = false)
        }
        val active = activeSpan(input.snapshot, input.now)
        // 窗内**以轮询证据为准**，不看 status 是哪一种 Blocked：账本里可能还躺着
        // SYNC_FAILED / RUSHI_BLOCKED / EXACT_ALARM_DENIED，那些都不该让 hero 在服务已死时变绿。
        if (active != null) {
            if (!pollingEvidenceHolds(input, ledger, active)) {
                // 窗内失守：hero 必须变红并挂「立即开始值守」。
                return HeroRuntimeFacts(live = false, polling = false)
            }
            val pollingStart = ServiceRuntimeLogic.windowPollingStart(
                active.wakeAt, input.config.wakeLeadMinutes,
            )
            if (pollingStart != null && input.now.isBefore(pollingStart)) {
                // 服务活着、只是还没到正式轮询起点：预热就绪，不能算「窗内失守」。
                return HeroRuntimeFacts(live = true, polling = false)
            }
            val window = ledger.windowRuntime
            // 活动到期后，状态与剩余秒一起失效：状态是瞬时判定，不能拿几分钟前的快照
            // 继续写「可签」。endsAt 为 null（只探到状态、没读到 detail）时状态仍保留。
            val endsAt = window.activityEndsAtEpochMillis
            val activityExpired = endsAt != null && endsAt <= input.nowEpochMillis
            return HeroRuntimeFacts(
                live = true,
                polling = true,
                currentCourseName = window.currentCourseName,
                lastPollAtText = window.lastPollAtText,
                lastHealthWire = window.lastHealthWire,
                signedCountInWindow = window.signedCountInWindow,
                lastServerSignStatus = if (activityExpired) {
                    null
                } else {
                    ServerSignStatus.fromWire(window.lastServerSignStatus)
                },
                // 账本存绝对到期时刻：每次投影用 end - now 重算剩余秒，到期后为 null。
                // 这样跨轮次保留的事实不会冻结，也不受「读 detail → 写心跳」这段耗时影响。
                activityLeftSeconds = if (activityExpired) {
                    null
                } else {
                    endsAt?.let { ((it - input.nowEpochMillis).coerceAtLeast(0L) / 1_000L).toInt() }
                },
            )
        }
        return when (status) {
            is DutyStatus.Polling -> HeroRuntimeFacts(
                live = true,
                polling = true,
                currentCourseName = status.courseName,
                lastPollAtText = status.lastPollAtText,
                lastHealthWire = status.lastHealthWire,
                signedCountInWindow = status.signedCountInWindow,
            )
            is DutyStatus.WarmingUp -> HeroRuntimeFacts(live = true, polling = false)
            else -> null
        }
    }

    /**
     * 非阻塞的本地告警清单。顺序固定，便于界面稳定渲染。
     *
     * 这里刻意**没有**「不支持的签到方式」这一条（#91 / D3，选的是「本次不接通」）：
     * 同步链路只回传课程、不回传今日出现过的签到方式，两条生产路径都把 todaySignTypes
     * 写死成空集合，于是那条告警与 [DutyWarningKind.UNSUPPORTED_SIGN_TYPE] 都是永远不会
     * 触发的死代码。留着它会让维护者以为「这类活动会被拦下并提示」，而实际没有任何提示。
     * 真机上「不支持的方式」仍由 :core-signer 的 [edu.swun.aci.signer.AlertKind.UNSUPPORTED_SIGN_TYPE]
     * 在提交时逐条告警 —— 那条路径是活的，本条只是重复给它做一块永远不亮的面板。
     */
    fun localWarnings(input: DutyInput): List<DutyLocalWarning> {
        val warnings = ArrayList<DutyLocalWarning>()
        if (!input.notificationPermissionGranted) {
            warnings += DutyLocalWarning(
                kind = DutyWarningKind.NOTIFICATION_PERMISSION_MISSING,
                message = "没有通知权限：签到结果与异常告警都发不出来，你只能进应用才看得到。",
                action = DutyRemediationAction.OPEN_NOTIFICATION_SETTINGS,
            )
        }
        if (!input.batteryOptimizationIgnored) {
            warnings += DutyLocalWarning(
                kind = DutyWarningKind.BATTERY_OPTIMIZATION_NOT_IGNORED,
                message = "本应用还在电池优化名单里：锁屏后可能被系统杀掉，窗口没人值守。",
                action = DutyRemediationAction.OPEN_BATTERY_OPTIMIZATION,
            )
        }
        // 整学期缓存过期（#154）：本地兜底排班已经停了，必须让人看见 —— 否则
        // 「今天什么都没发生」会被理解成「今天没课」。放在课程类告警之前：它是全局事实。
        input.semesterCacheExpiry?.let { notice ->
            warnings += DutyLocalWarning(
                kind = DutyWarningKind.SEMESTER_CACHE_EXPIRED,
                message = notice.message + "请联网同步一次本学期课表。",
                action = notice.action,
            )
        }
        val registry = input.config.roomRegistry()
        for (course in input.snapshot?.todayCourses.orEmpty()) {
            // 与签到链读同一份判定（#205）：一门课最多一条地点告警，按拒签原因分类。
            val verdict = registry.verdict(course.jasmc, input.config.allowFallback)
            when (verdict.rejectReason) {
                // 可签（内置楼栋 / 手动绑定 / 兜底）一律不告警：它们是开箱即用的正常路径，
                // 报出来只会让「已知楼栋」和「真正未知」在用户眼里变成同一件事（#152）。
                null -> Unit
                RoomRejectReason.PENDING_ROOM -> warnings += DutyLocalWarning(
                    kind = DutyWarningKind.PENDING_ROOM,
                    message = "「" + course.kcm + "」的教室「" + course.jasmc + "」是待配教室，这节课不会被盲签。",
                    action = DutyRemediationAction.OPEN_ROOM_CONFIG,
                    roomName = verdict.displayName,
                )
                RoomRejectReason.UNCONFIRMED_LEGACY -> warnings += DutyLocalWarning(
                    kind = DutyWarningKind.UNKNOWN_ROOM,
                    message = "「" + course.kcm + "」的教室「" + verdict.displayName + "」位置还没确认，" +
                        "这节课不会被盲签。请在地图上点选它的位置。",
                    action = DutyRemediationAction.OPEN_ROOM_CONFIG,
                    roomName = verdict.displayName,
                )
                RoomRejectReason.UNMATCHED -> warnings += DutyLocalWarning(
                    kind = DutyWarningKind.UNKNOWN_ROOM,
                    message = "「" + course.kcm + "」的地点「" + course.jasmc + "」认不出是哪栋楼，" +
                        "这节课不会被盲签。请在地图上点选它的位置。",
                    action = DutyRemediationAction.OPEN_ROOM_CONFIG,
                    roomName = verdict.rawLocation.ifEmpty { null },
                )
            }
            if (course.jxbid.isBlank()) {
                warnings += DutyLocalWarning(
                    kind = DutyWarningKind.COURSE_MISSING_JXBID,
                    message = "「" + course.kcm + "」缺少教学班标识，这节课的签到会被跳过。",
                    action = null,
                )
            }
            if (!courseTimeParsable(course)) {
                warnings += DutyLocalWarning(
                    kind = DutyWarningKind.COURSE_TIME_UNPARSABLE,
                    message = "「" + course.kcm + "」的上下课时间读不出来，算不出可签时段。",
                    action = null,
                )
            }
        }
        return warnings.map { it.copy(message = RedactedSummary.scrub(it.message)) }
    }

    /**
     * 回到前台 / 开机后该做什么。
     *
     * 三条硬规则，各对应一个曾经的错误：
     *  1. 有今日快照时**绝不**顺手拉一次网络：重排本地闹钟就够，回到前台不该转圈；
     *  2. activeSnapshot == null 时**不管现在几点**都要能触发补同步（07:30 之后回到前台
     *     同样是「今天还没同步」，旧实现会因为「已过早间同步时刻」而静默什么都不做）；
     *  3. 拿到不可自愈的阻塞项时**停在原地**，不在回到前台时循环重试（那是
     *     「回到前台就把密码错误计数再撞一次」的来源）。
     */
    fun decideForegroundEntryAction(input: DutyInput): ForegroundEntryAction {
        if (!input.config.dutyEnabled) return ForegroundEntryAction.EnsureSchedulesCancelled
        val ledger = withDetectedInterruption(input)
        if (ledger.sync.syncInProgress) return ForegroundEntryAction.WaitExistingSync

        val snapshot = input.snapshot
        if (snapshot != null) {
            // #151：人已经在窗内、服务却没在跑这一段 —— 直接拉起，不再等一次 2 秒闹钟。
            // 这一条必须排在「精确闹钟被拒」之前：课正在上，拉起窗口比修权限更紧急。
            val active = activeSpan(snapshot, input.now)
            if (active != null && !pollingEvidenceHolds(input, ledger, active)) {
                return ForegroundEntryAction.StartActiveWindowNow
            }
            val needsReschedule = ScheduleReconciler.alarmsNeedReschedule(
                alarmSync = ledger.alarmSync,
                snapshot = snapshot,
                exactAlarmGranted = input.exactAlarmGranted,
                today = input.now.toLocalDate(),
                now = input.now,
            )
            if (!input.exactAlarmGranted) {
                // 两个结论都在这里给，壳层不再自己算（CODING_STANDARDS 第 8 条）：
                //  - reschedule：对账要求重排本地闹钟；
                //  - shouldPersistBlocker：账本里还没有这条阻塞项，这次要把它写下去
                //    （排程结果就是写入点，见 RuntimeLedgerRecorder.onScheduleSync）。
                return ForegroundEntryAction.RecordExactAlarmDenied(
                    reschedule = needsReschedule,
                    shouldPersistBlocker =
                        !ledger.hasBlocker(DutyBlockerKind.EXACT_ALARM_DENIED),
                )
            }
            return if (needsReschedule) {
                ForegroundEntryAction.RescheduleLocalAlarmsOnly
            } else {
                ForegroundEntryAction.WaitExistingSync
            }
        }

        // 没有今日快照：先看有没有「必须人来处理」的阻塞项。
        blockerForNoSnapshot(ledger)?.let { return ForegroundEntryAction.StayOnBlocker(it) }

        val lastAttempt = ledger.sync.lastAutoSyncAttemptEpochMillis
        val cooledDown = lastAttempt == null ||
            input.nowEpochMillis - lastAttempt >= RESUME_AUTO_SYNC_COOLDOWN_MILLIS
        return if (cooledDown) {
            ForegroundEntryAction.TriggerAutoMorningSync
        } else {
            ForegroundEntryAction.WaitExistingSync
        }
    }

    // ------------------------------------------------------------ 内部

    /**
     * 心跳超时 -> 把进程在 / 不在对应的阻塞项补进账本视图（不写盘，只用于本次判定）。
     *
     * 进程还在是 [DutyBlockerKind.PROBE_STALLED]：探测没返回，要关掉再打开自动值守。
     * 进程已经不在是 [DutyBlockerKind.SERVICE_INTERRUPTED]：去自启动和电池策略。
     * 两条如果共用一张「服务已经不在运行」的卡片，进程还在时用户会被带到改不了这一轮的设置页。
     */
    private fun withDetectedInterruption(input: DutyInput): DutyRuntimeLedger {
        if (!heartbeatStalled(input)) return input.runtime
        val kind = if (input.isServiceLiveInProcess) {
            DutyBlockerKind.PROBE_STALLED
        } else {
            DutyBlockerKind.SERVICE_INTERRUPTED
        }
        if (input.runtime.hasBlocker(kind)) return input.runtime
        val prefix = if (kind == DutyBlockerKind.PROBE_STALLED) "进程还在，但" else ""
        val detail = prefix + "窗口内的心跳已超时（阈值 " +
            heartbeatTimeoutMillis(input.config.pollIntervalMillis) + "ms）"
        return input.runtime.withBlocker(
            dutyBlocker(
                kind = kind,
                detail = detail,
                atEpochMillis = input.nowEpochMillis,
                snapshotDate = input.snapshot?.date?.toString(),
            ),
        )
    }

    private fun blockedOf(ledger: DutyRuntimeLedger): DutyStatus.Blocked {
        val order = DUTY_BLOCKER_PRIORITY.withIndex().associate { (index, kind) -> kind to index }
        val views = ledger.blockers
            .map { DutyBlockerView(it, DutyGuidanceCatalog.guidanceFor(it)) }
            .sortedWith(
                compareBy({ order[it.blocker.kind] ?: Int.MAX_VALUE }, { it.blocker.occurredAtEpochMillis }),
            )
        val first = views.first()
        return DutyStatus.Blocked(primary = first, secondary = views.drop(1))
    }

    private fun activeSpan(snapshot: DailyScheduleSnapshot?, now: LocalDateTime): WindowSpan? =
        snapshot?.spans?.firstOrNull { !now.isBefore(it.wakeAt) && now.isBefore(it.stopAt) }

    /** 服务活着 = 进程内有实例，或心跳足够新。两者其一即可（进程被杀后靠心跳兜住）。 */
    private fun pollingIsLive(input: DutyInput, window: WindowRuntimeState): Boolean =
        input.isServiceLiveInProcess ||
            isHeartbeatFresh(window, input.config.pollIntervalMillis, input.nowEpochMillis)

    /**
     * 「轮询中」的三条证据，缺一不可（#91 / H1，口径 #151 收窄）：
     *  1. 账本说这个窗口正在轮询（[WindowRuntimeState.pollingActive]）——「进程里恰好有
     *     一个服务」不等于「这个窗口在轮询」，手动探活 / 手动早间同步同样会让服务活着；
     *  2. 账本记的**计划时段标识**与当前可签时段一致（[WindowRuntimeState.plannedSpanKey]
     *     对 [WindowSpan.spanKey]），否则课程名会取自上一次窗口的残留；
     *  3. 服务真的活着（进程内实例或心跳新鲜）。心跳已停但进程还在时，
     *     [withDetectedInterruption] 已先补 [DutyBlockerKind.PROBE_STALLED]；
     *     这条证据只负责「账本这一段在轮询」，不再单独决定能不能显示轮询中。
     *
     * 第 2 条以前是「实际墙钟逐字符等于计划整分 wakeAt」（#149 的根因）：服务哪怕晚进窗
     * 几毫秒，这条永远为假，界面就永远判不出「轮询中」并退化成等待下一段。
     *
     * 兼容：0.1.2 及以前的账本没有 plannedSpanKey（读出为 null），此时退回按
     * 「收口时刻一致 + 实际启动时刻落在本段内」比对 —— 比旧的字符串相等宽松，
     * 仍然能拒绝「上一段的残留课程」。
     */
    private fun pollingEvidenceHolds(
        input: DutyInput,
        ledger: DutyRuntimeLedger,
        active: WindowSpan,
    ): Boolean {
        val window = ledger.windowRuntime
        if (!window.pollingActive) return false
        val sameSpan = when (val key = window.plannedSpanKey) {
            null -> legacySpanMatches(window, active)
            else -> key == active.spanKey
        }
        if (!sameSpan) return false
        return pollingIsLive(input, window)
    }

    /** 老账本（没有 plannedSpanKey）的退路：收口对齐，且实际启动时刻落在本段内。 */
    private fun legacySpanMatches(window: WindowRuntimeState, active: WindowSpan): Boolean {
        if (window.windowStopAtIso != active.stopAt.toString()) return false
        val started = parseDateTime(window.windowStartedAtIso) ?: return false
        return !started.isBefore(active.wakeAt) && started.isBefore(active.stopAt)
    }

    /**
     * 已经在窗内、却没有「这一段在轮询」的证据 -> 补一条 [DutyBlockerKind.SERVICE_INTERRUPTED]。
     *
     * 只补进本次判定的视图（不写盘）：真正的落盘仍由服务启停负责。文案点名**当前**
     * 时段，绝不提下一节 —— 窗内失守时把用户引向「18:45 才开始」正是 #149 的错句。
     */
    private fun withInWindowAlert(
        input: DutyInput,
        ledger: DutyRuntimeLedger,
        active: WindowSpan?,
    ): DutyRuntimeLedger {
        if (active == null) return ledger
        if (pollingEvidenceHolds(input, ledger, active)) return ledger
        if (ledger.hasBlocker(DutyBlockerKind.SERVICE_INTERRUPTED)) return ledger
        return ledger.withBlocker(
            dutyBlocker(
                kind = DutyBlockerKind.SERVICE_INTERRUPTED,
                detail = "当前可签时段（" + ClockText.hhmm(active.wakeAt) + "–" +
                    ClockText.hhmm(active.stopAt) + "，共 " + active.courses.size +
                    " 节课）内值守没有在运行：心跳已停或服务未启动",
                atEpochMillis = input.nowEpochMillis,
                snapshotDate = input.snapshot?.date?.toString(),
            ),
        )
    }

    /**
     * 「等待窗口中」的证据：今天这一次排程**真的被系统受理过**（#91 / H2）。
     *
     * 复用 [ScheduleReconciler.alarmsNeedReschedule]（它已经覆盖：精确闹钟权限、
     * 排程日期是今天、早间同步排上了、没有窗口被拒、计划条数与当前快照一致），
     * 再补两条判定层自己拿着的证据：系统级 [DutyInput.exactAlarmGranted] 与账本里
     * 排程那一刻系统的回复 [edu.swun.aci.app.data.AlarmSyncState.exactAlarmGranted]。
     *
     * 为什么不能只看「账本里有 plannedWindows」：计划写进账本不等于系统收下了。
     */
    private fun alarmEvidenceHolds(
        input: DutyInput,
        ledger: DutyRuntimeLedger,
        snapshot: DailyScheduleSnapshot,
    ): Boolean {
        return ScheduleReconciler.scheduleAcceptedToday(
            alarmSync = ledger.alarmSync,
            exactAlarmGranted = input.exactAlarmGranted,
            today = input.now.toLocalDate(),
        )
    }

    /**
     * 等待的证据不全时，按**缺的那条**给出阻塞项（而不是造一个「未验证」的正常态）。
     *
     * 只补进本次判定的视图，不写盘：真正的落盘由排程 / 同步结果负责
     * （[RuntimeLedgerRecorder.onScheduleSync] 等），判定层不制造账本事实。
     */
    private fun blockedForMissingAlarmEvidence(
        input: DutyInput,
        ledger: DutyRuntimeLedger,
    ): DutyStatus.Blocked {
        // 三种缺证据的情形各自说清原因（CODING_STANDARDS 第 2 条：原因不同、处置不同）。
        val noSnapshot = input.snapshot == null
        val alarmMissing = !input.exactAlarmGranted || !ledger.alarmSync.exactAlarmGranted
        val kind = if (alarmMissing && !noSnapshot) {
            DutyBlockerKind.EXACT_ALARM_DENIED
        } else {
            DutyBlockerKind.SYNC_FAILED
        }
        val detail = when {
            noSnapshot -> "今天还没有课表快照：一次同步都还没成功，闹钟无从排起"
            alarmMissing -> "系统没有受理今天的精确闹钟：到点不会被唤醒"
            else -> "今天还没有一次被系统受理的排程（排程日期 " +
                (ledger.alarmSync.scheduledDate ?: "未记录") + "）"
        }
        val blocker = dutyBlocker(
            kind = kind,
            detail = detail,
            atEpochMillis = input.nowEpochMillis,
            snapshotDate = input.snapshot?.date?.toString(),
        )
        return DutyStatus.Blocked(
            primary = DutyBlockerView(blocker, DutyGuidanceCatalog.guidanceFor(blocker)),
            secondary = emptyList(),
        )
    }

    /**
     * 等待窗口的文案。四种真实情形各自说清「接下来什么时候有动作」：
     * 有下一个时段 / 今日无课 / 今日时段都结束了 / 今天还没同步过。
     */
    private fun waitingDetail(input: DutyInput, snapshot: DailyScheduleSnapshot): String {
        val nextSync = input.config.morningSyncLocalTime
        if (snapshot.todayCourses.isEmpty() && snapshot.spans.isEmpty()) {
            return "今日无课 · 等待下次 " + nextSync + " 自动同步"
        }
        val upcoming = snapshot.spans
            .filter { input.now.isBefore(it.wakeAt) }
            .minByOrNull { it.wakeAt }
        if (upcoming != null) {
            return "等待可签时段 " + ClockText.hhmm(upcoming.wakeAt) + " 开始 · 共 " +
                upcoming.courses.size + " 节课"
        }
        return "今日可签时段已结束 · 等待下次 " + nextSync + " 自动同步"
    }

    /**
     * 没有今日快照时，哪些阻塞项必须让用户先处理（不在前台恢复时自动重试）。
     *
     * [SessionLossReason.fromWire] 的 null 在这里**明确**为「旧账本，原因丢了」：它
     * 不能自证「等下一轮就会好」，按必须人工处理；[DutyGuidanceCatalog] 里 null 走
     * 「去人工登录」的同一口径。两边说的必须是同一个处置（CODING_STANDARDS 第 2 条）。
     */
    private fun blockerForNoSnapshot(ledger: DutyRuntimeLedger): DutyBlockerKind? {
        ledger.blocker(DutyBlockerKind.CORRUPT_STATE)?.let { return DutyBlockerKind.CORRUPT_STATE }
        val session = ledger.blocker(DutyBlockerKind.SESSION_EXPIRED) ?: return null
        val needsHuman = when (SessionLossReason.fromWire(session.sessionLossReason)) {
            SessionLossReason.NO_CREDENTIAL,
            SessionLossReason.AUTO_RELOGIN_OFF,
            SessionLossReason.CREDENTIAL_CORRUPT,
            SessionLossReason.CRED_REJECTED,
            // 旧账本：原因不明，按必须人工处理（与 DutyGuidanceCatalog 同口径）。
            null,
            -> true
            SessionLossReason.COOKIE_RESIDUAL,
            SessionLossReason.TRANSIENT,
            -> false
        }
        return if (needsHuman) DutyBlockerKind.SESSION_EXPIRED else null
    }

    private fun parseDateTime(iso: String?): LocalDateTime? =
        iso?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }

    private fun parseHhmm(value: String?): Pair<Int, Int>? {
        val parts = value?.trim().orEmpty().split(":")
        if (parts.size < 2) return null
        val hour = parts[0].trim().toIntOrNull() ?: return null
        val minute = parts[1].trim().toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return hour to minute
    }

    /** 课表时间是否解析得出来（供界面判断「这门课算不算得出时段」）。 */
    fun courseTimeParsable(course: CourseScheduleItem): Boolean =
        parseHhmm(course.kssj) != null && parseHhmm(course.jssj) != null
}
