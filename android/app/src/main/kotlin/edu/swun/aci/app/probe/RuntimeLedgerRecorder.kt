package edu.swun.aci.app.probe

import edu.swun.aci.app.data.DataStoreStateStore
import edu.swun.aci.app.data.DutyBlockerKind
import edu.swun.aci.app.data.DutyRuntimeLedger
import edu.swun.aci.app.data.PlannedWindowRecord
import edu.swun.aci.app.data.SyncFailure
import edu.swun.aci.app.data.WindowRuntimeState
import edu.swun.aci.app.data.dutyBlocker
import edu.swun.aci.signer.ClockText
import edu.swun.aci.signer.HealthState
import edu.swun.aci.signer.MorningSyncOutcome
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.ServerSignStatus
import edu.swun.aci.signer.SessionLossReason
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.TimeZone

/**
 * 运行时账本的**唯一**写入口：把「一次排程 / 一次同步 / 一个窗口」翻译成账本变更。
 *
 * 为什么不是每个壳层各自 updateDutyRuntime { ... }：三个壳层（服务 / 开机 / Worker）
 * 都要维护同一份账本，各写一份的后果是「同一个成功信号在 A 里清除了阻塞项、在 B 里
 * 忘了清」—— 表现是界面一直卡在一条早已修好的阻塞项上。收成一处之后，
 * **清除阻塞项只可能通过下面这几个具名信号发生**，别的路径写不出来。
 */
object RuntimeLedgerRecorder {

    /** 一次排程结束后同步账本：排上了清掉精确闹钟阻塞项，排不上记下它。 */
    suspend fun onScheduleSync(
        store: DataStoreStateStore,
        sync: ScheduleSyncResult,
        nowEpochMillis: Long,
        today: LocalDate,
    ): DutyRuntimeLedger = store.updateDutyRuntime { ledger ->
        val alarm = ledger.alarmSync.copy(
            scheduledDate = today.toString(),
            scheduledAtEpochMillis = nowEpochMillis,
            morningSyncAtMillis = sync.morningSyncAtMillis,
            morningSyncScheduled = sync.morningSyncScheduled,
            exactAlarmGranted = sync.exactAlarmGranted,
            failedWindowAlarms = sync.failedWindowAlarms,
            plannedWindows = sync.windowAlarms.map { planned ->
                PlannedWindowRecord(
                    wakeAtIso = planned.span.wakeAt.toString(),
                    stopAtIso = planned.span.stopAt.toString(),
                    triggerAtMillis = planned.triggerAtMillis,
                    courseNames = planned.span.courses.map { it.kcm }.distinct(),
                    spanKey = planned.span.spanKey,
                )
            },
        )
        val updated = ledger.copy(alarmSync = alarm)
        if (sync.allScheduled) {
            // 只有「真的全部排上」才算成功信号：这是唯一清除 EXACT_ALARM_DENIED 的地方。
            updated.withoutBlockers(DutyBlockerKind.EXACT_ALARM_DENIED)
        } else {
            updated.withBlocker(
                dutyBlocker(
                    kind = DutyBlockerKind.EXACT_ALARM_DENIED,
                    detail = ServiceRuntimeLogic.formatScheduleFailureDetail(
                        where = "课表闹钟排程",
                        windowAlarmCount = sync.windowAlarms.size,
                        failedWindowAlarms = sync.failedWindowAlarms,
                        morningSyncScheduled = sync.morningSyncScheduled,
                    ),
                    atEpochMillis = nowEpochMillis,
                    snapshotDate = today.toString(),
                ),
            )
        }
    }

    /** 早间同步开始：先置「同步中」，界面立刻能显示进度而不是转圈猜。 */
    suspend fun onMorningSyncStarted(
        store: DataStoreStateStore,
        nowEpochMillis: Long,
    ): DutyRuntimeLedger = store.updateDutyRuntime { ledger ->
        ledger.copy(
            sync = ledger.sync.copy(
                syncInProgress = true,
                lastAutoSyncAttemptEpochMillis = nowEpochMillis,
            ),
        )
    }

    /** 早间同步成功：落同步结果、清掉「同步类」阻塞项。 */
    suspend fun onMorningSyncSucceeded(
        store: DataStoreStateStore,
        nowEpochMillis: Long,
        today: LocalDate,
    ): DutyRuntimeLedger = store.updateDutyRuntime { ledger ->
        ledger.copy(
            sync = ledger.sync.copy(
                syncInProgress = false,
                lastSyncEpochMillis = nowEpochMillis,
                lastSyncDate = today.toString(),
                lastAutoSyncAttemptEpochMillis = nowEpochMillis,
                lastSyncFailure = null,
            ),
        ).withoutBlockers(
            DutyBlockerKind.SYNC_FAILED,
            DutyBlockerKind.SESSION_EXPIRED,
            DutyBlockerKind.RUSHI_BLOCKED,
            DutyBlockerKind.SERVICE_INTERRUPTED,
        )
    }

    /**
     * 早间同步失败：记下失败事实，并按**失败原因**落对应类型的阻塞项。
     *
     * 原因不同、处置不同（CODING_STANDARDS 第 2 条）：
     *  - 瑞数拦截 -> 去教务首页预热；
     *  - 业务会话失效 -> 看 sessionLossReason 决定去哪个设置页；
     *  - 其余（接口 / 弱网）-> 只是「同步失败」，可重试。
     */
    suspend fun onMorningSyncFailed(
        store: DataStoreStateStore,
        outcome: MorningSyncOutcome.Failed,
        nowEpochMillis: Long,
        today: LocalDate,
    ): DutyRuntimeLedger = store.updateDutyRuntime { ledger ->
        val failure = SyncFailure(
            healthState = outcome.state.wire,
            sessionLossReason = outcome.sessionLossReason?.wire,
            detail = RedactedSummary.scrub(outcome.detail),
            atEpochMillis = nowEpochMillis,
        )
        val base = ledger.copy(
            sync = ledger.sync.copy(
                syncInProgress = false,
                lastAutoSyncAttemptEpochMillis = nowEpochMillis,
                lastSyncFailure = failure,
            ),
        )
        val kind = when (outcome.state) {
            HealthState.RUSHI_BLOCKED -> DutyBlockerKind.RUSHI_BLOCKED
            HealthState.SESSION_EXPIRED -> DutyBlockerKind.SESSION_EXPIRED
            else -> DutyBlockerKind.SYNC_FAILED
        }
        base.withBlocker(
            dutyBlocker(
                kind = kind,
                detail = outcome.detail,
                atEpochMillis = nowEpochMillis,
                snapshotDate = today.toString(),
                sessionLossReason = outcome.sessionLossReason?.wire,
            ),
        )
    }

    /** 同步被中断：必须把 syncInProgress 复位，否则界面永远停在「同步中」。 */
    suspend fun onMorningSyncAborted(
        store: DataStoreStateStore,
        nowEpochMillis: Long,
        detail: String,
    ): DutyRuntimeLedger = store.updateDutyRuntime { ledger ->
        ledger.copy(sync = ledger.sync.copy(syncInProgress = false)).withBlocker(
            dutyBlocker(
                kind = DutyBlockerKind.SYNC_FAILED,
                detail = detail,
                atEpochMillis = nowEpochMillis,
            ),
        )
    }

    /**
     * 进入窗口、开始轮询：心跳从这里开始。
     *
     * [plannedSpanKey] 是**计划**时段的确定性标识，判定层只认它；[startedAt] 是服务
     * **实际**进窗的墙钟，只用于排障。两者必须分开传：旧实现把实际墙钟写进唯一的
     * 窗口字段，判定层再拿它跟计划整分 `wakeAt` 比字符串，晚几毫秒就永远判不中（#149）。
     *
     * 允许为 null（#150 P1 #2）：闹钟没带收口时刻、快照里也对不上任何一段时，
     * 与其编一个「永远不相等」的键，不如留空让判定层走 legacy 比对。
     */
    suspend fun onWindowStarted(
        store: DataStoreStateStore,
        plannedSpanKey: String?,
        startedAt: LocalDateTime,
        stopAt: LocalDateTime,
        courseName: String?,
        roomName: String?,
        nowEpochMillis: Long,
    ): DutyRuntimeLedger = store.updateDutyRuntime { ledger ->
        ledger.copy(
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                plannedSpanKey = plannedSpanKey,
                windowStartedAtIso = startedAt.toString(),
                windowStopAtIso = stopAt.toString(),
                currentCourseName = courseName,
                currentRoomName = roomName,
                lastPollAtText = hhmmss(nowEpochMillis),
                lastHealthWire = null,
                signedCountInWindow = 0,
                lastHeartbeatEpochMillis = nowEpochMillis,
                // #296：新窗口从「没有任何活动事实」开始，不让上一段的旧状态冒充。
                lastServerSignStatus = null,
                activityEndsAtEpochMillis = null,
            ),
            // 服务真的起来了：这正是清除「起不来 / 被打断」这两类阻塞项的时机。
        ).withoutBlockers(
            DutyBlockerKind.SERVICE_START_REFUSED,
            DutyBlockerKind.SERVICE_INTERRUPTED,
        )
    }

    /** 每轮探测之后刷新心跳与展示字段。**心跳必须每轮都刷**：它是判活的唯一依据。 */
    suspend fun onWindowStep(
        store: DataStoreStateStore,
        nowEpochMillis: Long,
        courseName: String?,
        roomName: String?,
        healthWire: String?,
        signedCountInWindow: Int,
        /** 本轮服务端可签状态（#296）；null 表示没有活动 / 探测失败，用它清掉上一轮旧事实。 */
        serverSignStatus: ServerSignStatus? = null,
        /** 本轮活动绝对到期时刻（epoch 毫秒，#296）；同上，每轮覆盖写。 */
        activityEndsAtEpochMillis: Long? = null,
    ): DutyRuntimeLedger = store.updateDutyRuntime { ledger ->
        ledger.copy(
            windowRuntime = ledger.windowRuntime.copy(
                currentCourseName = courseName ?: ledger.windowRuntime.currentCourseName,
                currentRoomName = roomName ?: ledger.windowRuntime.currentRoomName,
                lastPollAtText = hhmmss(nowEpochMillis),
                lastHealthWire = healthWire,
                signedCountInWindow = signedCountInWindow,
                lastHeartbeatEpochMillis = nowEpochMillis,
                lastServerSignStatus = serverSignStatus?.wire,
                activityEndsAtEpochMillis = activityEndsAtEpochMillis,
            ),
        )
    }

    /** 窗口收口（含取消路径）：pollingActive 必须复位，否则界面会一直显示「轮询中」。 */
    suspend fun onWindowStopped(
        store: DataStoreStateStore,
        nowEpochMillis: Long,
    ): DutyRuntimeLedger = store.updateDutyRuntime { ledger ->
        ledger.copy(
            windowRuntime = ledger.windowRuntime.copy(
                pollingActive = false,
                lastHeartbeatEpochMillis = nowEpochMillis,
                // 窗口收口后不再有「进行中的活动」：旧事实必须一起清掉。
                lastServerSignStatus = null,
                activityEndsAtEpochMillis = null,
            ),
        )
    }

    /** 系统拒绝从后台拉起前台服务：这条阻塞项只有用户改完权限后才会被清除。 */
    suspend fun onServiceStartRefused(
        store: DataStoreStateStore,
        mode: String,
        reason: String,
        nowEpochMillis: Long,
    ): DutyRuntimeLedger = store.updateDutyRuntime { ledger ->
        ledger.withBlocker(
            dutyBlocker(
                kind = DutyBlockerKind.SERVICE_START_REFUSED,
                detail = "闹钟触发但系统拒绝拉起值守服务（" +
                    ServiceRuntimeLogic.describeMode(mode) + "）：" + reason,
                atEpochMillis = nowEpochMillis,
            ),
        )
    }

    /** 本地状态损坏：这是不可自愈的阻塞项，必须让用户看见。 */
    suspend fun onCorruptState(
        store: DataStoreStateStore,
        where: String,
        detail: String,
        nowEpochMillis: Long,
    ): DutyRuntimeLedger = store.updateDutyRuntime { ledger ->
        ledger.withBlocker(
            dutyBlocker(
                kind = DutyBlockerKind.CORRUPT_STATE,
                detail = where + "：" + detail,
                atEpochMillis = nowEpochMillis,
            ),
        )
    }

    /**
     * 用户把总开关关掉：账本回到「什么都还没发生」，并把全部阻塞项清空。
     *
     * 只清阻塞项不够：pollingActive / syncInProgress 也必须复位，
     * 否则界面在关闭状态下还会显示「同步中」（界面照着这份账本渲染）。
     */
    suspend fun onDutyDisabled(
        store: DataStoreStateStore,
        nowEpochMillis: Long,
    ): DutyRuntimeLedger = store.updateDutyRuntime { ledger ->
        ledger.copy(
            sync = ledger.sync.copy(syncInProgress = false),
            windowRuntime = ledger.windowRuntime.copy(
                pollingActive = false,
                lastHeartbeatEpochMillis = nowEpochMillis,
                lastServerSignStatus = null,
                activityEndsAtEpochMillis = null,
            ),
        ).clearedBlockers()
    }

    /** 自动重登复探成功：清掉会话 / 瑞数 / 凭据类阻塞项（**唯一**的清除入口）。 */
    suspend fun onJwcLoginCompleted(
        store: DataStoreStateStore,
    ): DutyRuntimeLedger = store.updateDutyRuntime { ledger ->
        ledger.withoutBlockers(
            DutyBlockerKind.SESSION_EXPIRED,
            DutyBlockerKind.RUSHI_BLOCKED,
        )
    }

    /** 保存新凭据会消解掉的那些「会话失效」前置条件（见 [onCredentialsSaved]）。 */
    private val SESSION_REASONS_RESOLVED_BY_CREDENTIALS: Set<SessionLossReason> = setOf(
        SessionLossReason.NO_CREDENTIAL,
        SessionLossReason.AUTO_RELOGIN_OFF,
        SessionLossReason.CREDENTIAL_CORRUPT,
        SessionLossReason.CRED_REJECTED,
    )

    /**
     * 用户保存了新凭据：凭据类阻塞项应当立刻消失（是否成功由下一次同步验证）。
     *
     * 为什么按原因枚举而不是字符串：`no_credential` / `auto_relogin_off` /
     * `credential_corrupt` / `cred_rejected` 说的都是「本地没有可用的凭据」这一类
     * 前置条件 —— 用户刚亲手存了一份新凭据，这些前提已经不存在了，继续挂着只会让人
     * 对着一条早已修好的卡片发愁。用 [SessionLossReason.fromWire] 解析，未知 wire
     * （旧账本）一律**不清**：读不懂的账本不能假设它已经被修好。
     *
     * 反向的边界同样重要：CORRUPT_STATE / EXACT_ALARM_DENIED / SERVICE_* 与保存凭据
     * **没有因果关系**，绝不能顺手抹掉（账本的意义就是「只在真实修复信号发生时清除」）。
     */
    suspend fun onCredentialsSaved(
        store: DataStoreStateStore,
    ): DutyRuntimeLedger = store.updateDutyRuntime { ledger ->
        val resolvedByCredentials = ledger.blocker(DutyBlockerKind.SESSION_EXPIRED)
            ?.sessionLossReason
            ?.let { SessionLossReason.fromWire(it) }
            ?.let { it in SESSION_REASONS_RESOLVED_BY_CREDENTIALS } == true
        if (resolvedByCredentials) {
            ledger.withoutBlockers(DutyBlockerKind.SESSION_EXPIRED)
        } else {
            ledger
        }
    }

    /**
     * 用户在「教室配置」里把自动重登打开：只有 `auto_relogin_off` 这一种会话失效被解除。
     *
     * 为什么只认这一个原因：`no_credential` 说明本机压根没存凭据，光开开关不会让
     * 会话恢复；`cred_rejected` / `credential_corrupt` 要人重新登录或重存凭据。
     * 把这些也一起清掉，界面会先说「已恢复」、下一轮同步立刻又失败。
     */
    suspend fun onAutoReloginEnabled(
        store: DataStoreStateStore,
    ): DutyRuntimeLedger = store.updateDutyRuntime { ledger ->
        val autoReloginOff = SessionLossReason.fromWire(
            ledger.blocker(DutyBlockerKind.SESSION_EXPIRED)?.sessionLossReason,
        ) == SessionLossReason.AUTO_RELOGIN_OFF
        if (autoReloginOff) {
            ledger.withoutBlockers(DutyBlockerKind.SESSION_EXPIRED)
        } else {
            ledger
        }
    }

    /** 记一条「会话失效 + 具体原因」，供自动重登链在放弃时调用。 */
    suspend fun onSessionLost(
        store: DataStoreStateStore,
        detail: String,
        sessionLossReason: String?,
        nowEpochMillis: Long,
        today: LocalDate,
    ): DutyRuntimeLedger = store.updateDutyRuntime { ledger ->
        ledger.copy(sync = ledger.sync.copy(syncInProgress = false)).withBlocker(
            dutyBlocker(
                kind = DutyBlockerKind.SESSION_EXPIRED,
                detail = detail,
                atEpochMillis = nowEpochMillis,
                snapshotDate = today.toString(),
                sessionLossReason = sessionLossReason,
            ),
        )
    }

    /** 账本里的时间文案只存 HH:mm:ss；格式化本身在 :core-signer 的纯函数里。 */
    private fun hhmmss(epochMillis: Long): String =
        ClockText.format(epochMillis, TimeZone.getDefault().getOffset(epochMillis))
}
