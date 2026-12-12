package edu.swun.aci.signer

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 可替身的窗口 duty 接缝（#213）。
 *
 * [WindowDuty] 实现它，行为一字不改；整窗测试用假 duty 逐轮下发 [DutyStep]，
 * 于是「预热 → 轮询 → 收口」的节拍终于能在 JVM 里跑完，不必上真机。
 */
interface WindowDutyPort {
    val isClosed: Boolean
    val serverSignedIds: Set<String>

    /**
     * **当前活动最近一次探测**得到的服务端可签状态（#296），可能来自前几轮。
     *
     * null = 本轮没有发现活动、没探测，或响应里读不出状态；调用点必须回退本地推算。
     * 这只是**展示事实**：窗口循环不看它，不因 [ServerSignStatus.NOT_IN_TIME] 降频或提前收口。
     */
    val lastServerSignStatus: ServerSignStatus?
        get() = null

    /**
     * **当前活动最近一次探测**推出的绝对到期时刻（epoch 毫秒），可能来自前几轮；
     * 无活动 / 未读到为 null（#296）。
     *
     * 存绝对时刻而不是剩余秒：活动签到成功后事实仍跨轮保留，剩余秒会冻在第一次读到的值。
     */
    val lastActivityEndsAtEpochMillis: Long?
        get() = null

    suspend fun step(): DutyStep
    suspend fun close(): WindowDutyResult
}

/** 等待节拍：生产 adapter 调 `delay`，测试记录时长并推进假时钟。 */
fun interface Sleeper {
    suspend fun sleep(millis: Long)
}

/**
 * 窗口账本的五类写入（与现有 `RuntimeLedgerRecorder` 一一对应）。
 *
 * 为什么是端口而不是直接调用记录器：module 在 `:core-signer`，账本落地在 `:app`；
 * 这里只描述「记什么」，磁盘与界面留给 adapter。
 */
interface WindowLedger {

    suspend fun onWindowStarted(
        plannedSpanKey: String?,
        startedAt: LocalDateTime,
        stopAt: LocalDateTime,
        courseName: String?,
        roomName: String?,
        nowEpochMillis: Long,
    )

    suspend fun onWindowStep(
        nowEpochMillis: Long,
        courseName: String?,
        roomName: String?,
        healthWire: String?,
        signedCountInWindow: Int,
        /**
         * 当前活动最近一次探测的服务端可签状态（#296），可能来自前几轮；
         * null 表示没有活动 / 没探到。每轮都要写入（含 null），
         * 否则上一轮的旧状态会留在账本里冒充当前事实。
         */
        serverSignStatus: ServerSignStatus?,
        /** 本轮活动绝对到期时刻（epoch 毫秒，#296）；同上，每轮写。 */
        activityEndsAtEpochMillis: Long?,
    )

    suspend fun onWindowStopped(nowEpochMillis: Long)

    suspend fun onSessionLost(
        detail: String,
        sessionLossReason: String?,
        nowEpochMillis: Long,
        today: LocalDate,
    )

    suspend fun onRushiBlocked(nowEpochMillis: Long, today: LocalDate)
}

/** 唤醒锁：续期就是再次 `acquire`，不配对释放，沿用今天的语义。 */
fun interface WakeLock {
    fun acquire(timeoutMillis: Long)
}

/**
 * 通知事实端口（文案、渠道与通知 ID 留在 adapter）。
 *
 * module 只交事实：窗口预热时换前台文本、会话失效时切暂停阶段、收口时发摘要；
 * 漏签告警也只给「该发」这个结论。
 */
interface WindowNotifier {
    fun updateForegroundStatus(courseName: String, roomName: String?, lastPollAt: String)

    fun updateForegroundText(text: String)

    fun publishPhase(phase: String)

    fun resetNotifyContext()

    fun postMissedSignAlert()

    fun postClosingSummary(signedCount: Int, stoppedAt: LocalDateTime)

    /**
     * 失败事实可能已变（新失败 / 补签成功 / 活动过期）：宿主重读并刷新合并通知（#224）。
     *
     * 只影响通知，不影响窗口控制流。默认空实现：纯 JVM 的窗口测试不关心通知。
     */
    suspend fun refreshSignFailureNotification() {}
}

/** 桌面组件的刷新原因。 */
enum class WindowWidgetReason {
    /** 本轮自己提交成功。 */
    SIGNED,

    /** 服务端已签集合变多（本窗口写入了新的本地记忆）。 */
    SERVER_SIGNED_GREW,
}

/** 桌面组件刷新请求。 */
fun interface WidgetRefresh {
    fun request(reason: WindowWidgetReason)
}

/** 预热瑞数 / 业务会话；健康结果由宿主探针给出。 */
fun interface WindowWarmUp {
    suspend fun warmUp(): HealthResult
}

/** 自动值守总开关。 */
fun interface AutoDutyGate {
    suspend fun isEnabled(): Boolean
}

/** 抖动用的随机源（测试可固定）。 */
fun interface RandomUnit {
    fun next(): Double
}

/**
 * 一次窗口值守的收口结果。
 *
 * 预期内的中止是**值**，不抛异常：宿主据此写日志、发通知，而不是让崩溃栈替用户解释。
 */
data class WindowSessionResult(
    val signedCount: Int,
    val haltReason: String?,
    val activityDiscovered: Boolean,
    val signedSuccess: Boolean,
    val missedSignShouldAlert: Boolean,
    val stoppedAt: LocalDateTime,
    val plannedSpanKey: String?,
)

/**
 * 窗口值守会话（#211 / #213）：把「预热心跳 → 轮询循环 → 退出条件 → 续锁时点 →
 * 每轮账本 → 漏签判定 → 收口」收进一个 module。
 *
 * 行为冻结：日志行、账本字段、中止条件与「先收口、后销毁」的顺序都照 `runWindow` 原样搬。
 * module 不碰 Android、WebView 与通知实现；平台副作用全部经端口交给宿主。
 *
 * 计时算术不在这里重写：预热心跳、抖动间隔、唤醒锁时长、轮询起点、目标课程、
 * 教室名都调 [WindowTiming]，module 只负责组合。
 */
class WindowSession(
    private val clock: Clock,
    private val sleeper: Sleeper,
    private val ledger: WindowLedger,
    private val wakeLock: WakeLock,
    private val runLog: RunLog,
    private val notifier: WindowNotifier,
    private val widgets: WidgetRefresh,
    private val warmUp: WindowWarmUp,
    private val autoDuty: AutoDutyGate,
    private val randomUnit: RandomUnit,
) {

    /**
     * 跑完一个窗口。[plan] 已由宿主解析好，[duty] 已开始，[config] 已读取；
     * [manual] 为用户主动发起的手动测试，绕过自动值守开关。
     *
     * 收口在 [NonCancellable] 下执行：服务被取消（用户关总开关 / onTimeout）时，
     * 「窗口停止」账本、`duty.close()` 与收口摘要仍然必须发生 —— 它们是这个窗口
     * 对用户的唯一交代。module 不吞 [kotlinx.coroutines.CancellationException]。
     *
     * 通知上下文：**宿主必须在 `beginWindow` 之前复位**（`beginWindow` 会写入本节课程 /
     * 教室事实，复位放在它后面会把刚写入的事实清掉）；module 只在收口复位一次。
     */
    suspend fun run(
        plan: WindowStartPlan.Ready,
        duty: WindowDutyPort,
        config: SignerConfig,
        manual: Boolean,
    ): WindowSessionResult {
        val now = clock.currentLocalDateTime()
        wakeLock.acquire(WindowTiming.wakeLockTimeoutMillis(now, plan.stopAt))
        runLog.append(
            "进入可签时段值守：第 ${plan.week} 周，" + plan.courses.size + " 节课，收口 " +
                ClockText.hhmm(plan.stopAt),
        )

        // 心跳从这里开始：账本上的 pollingActive + 首条心跳是界面显示「轮询中」的全部依据。
        // 只有在**知道计划起点**时才反推 spanKey；不知道就留 null，交给判定层的
        // legacySpanMatches（收口时刻 + 实际启动时刻）兜住。
        val plannedSpanKey: String? = plan.spanKey
            ?: plan.wakeAt?.let { WindowSpan.spanKeyOf(it, plan.stopAt) }
        if (plannedSpanKey == null) {
            runLog.append(
                "进入值守：计划起点未知（时段标识留空），按收口 " + ClockText.hhmm(plan.stopAt) + " 判定",
            )
        }
        val firstTarget = WindowTiming.windowTargetCourse(plan.courses, now, config.windowPolicy())
        ledger.onWindowStarted(
            plannedSpanKey = plannedSpanKey,
            startedAt = now,
            stopAt = plan.stopAt,
            courseName = firstTarget?.kcm,
            roomName = WindowTiming.resolveRoomName(config.roomRegistry(), firstTarget?.jasmc),
            nowEpochMillis = clock.nowEpochMillis(),
        )

        var lastHalted = ""
        var closedResult: WindowSessionResult? = null
        // 空闲轮降噪（#22）：只收敛 runLog 写路径。账本心跳、轮询节拍、收口条件一律不动。
        // round = 本窗口已执行的轮询轮数；idleRounds = 其中 Idle 轮数；
        // lastWasIdle = 上一轮是否为 Idle，用于「连续 Idle 只保留每段第一行，
        // 健康线变了则打破静默追加一行」。
        var round = 0
        var idleRounds = 0
        var lastWasIdle = false
        try {
            var lastSigned = 0
            var lastHealthWire: String? = null

            // #153：预热准备期只保活、不轮询。排程把 wakeAt 定在「轮询起点 - 预热提前量」，
            // 因此进窗时刻可能早于正式轮询起点（默认 5 分钟）。这段里不能调
            // lesson/queryCurrentLesson：活动还没开，空转只会白打接口。但心跳必须按节拍刷 ——
            // 判定层只认心跳新旧，不刷就会被判成「服务已死」。
            val pollingStart = WindowTiming.windowPollingStart(plan.wakeAt, config.wakeLeadMinutes)
            if (pollingStart != null && now.isBefore(pollingStart)) {
                runLog.append("进入窗口预热期：预热就绪，等待正式轮询 " + ClockText.hhmm(pollingStart))
                notifier.updateForegroundText("窗口预热：等待 " + ClockText.hhmm(pollingStart) + " 开始轮询")
                val warm = warmUp.warmUp()
                runLog.append(
                    "窗口预热 " + warm.state.wire + if (warm.detail.isBlank()) "" else " · " + warm.detail,
                )
                while (true) {
                    val wakeNow = clock.currentLocalDateTime()
                    if (!wakeNow.isBefore(pollingStart)) break
                    if (!manual && !autoDuty.isEnabled()) {
                        runLog.append("自动值守已关闭，预热期直接结束本次窗口值守")
                        break
                    }
                    if (!wakeNow.isBefore(plan.stopAt)) break
                    // 保活心跳：写账本而不是只等待，否则 5 分钟预热足以让心跳判活超时。
                    val warmTarget = WindowTiming.windowTargetCourse(
                        plan.courses, wakeNow, config.windowPolicy(),
                    )
                    ledger.onWindowStep(
                        nowEpochMillis = clock.nowEpochMillis(),
                        courseName = warmTarget?.kcm,
                        roomName = WindowTiming.resolveRoomName(config.roomRegistry(), warmTarget?.jasmc),
                        healthWire = HealthState.OK.wire,
                        signedCountInWindow = 0,
                        // 预热期不探测：没有任何活动事实，必须显式写 null。
                        serverSignStatus = null,
                        activityEndsAtEpochMillis = null,
                    )
                    val remainingWarmUp = Duration.between(wakeNow, pollingStart).toMillis()
                    val delayMs = WindowTiming.warmUpHeartbeatDelayMillis(remainingWarmUp)
                    if (delayMs <= 0L) break
                    sleeper.sleep(delayMs)
                }
            }
            // 轮次计数：每轮都要能在「记录日志」页看见（#150 A1），Idle 轮也不例外。
            // 空闲轮降噪（#22）：连续 Idle 只保留每段第一行，其余只计入收口汇总，账本心跳不受影响。
            while (!duty.isClosed) {
                round += 1
                val loopNow = clock.currentLocalDateTime()
                if (!loopNow.isBefore(plan.stopAt)) break
                // 定时值守期间用户把总开关关掉：不等这一轮跑完，立刻收口。
                // manual = true 是用户自己点的手动测试，不受开关影响。
                if (!manual && !autoDuty.isEnabled()) {
                    runLog.append("自动值守已关闭，立即结束本次窗口值守")
                    break
                }
                val remaining = Duration.between(loopNow, plan.stopAt).toMillis()
                if (remaining < WindowTiming.MIN_POLL_DELAY_MILLIS) break

                val serverSignedBefore = duty.serverSignedIds.size
                val step = duty.step()
                // 先自增再写账本（#91 / D5）：旧顺序先写账本、后 +1，界面上的
                // 「本节已签 N 次」固定落后一轮（约一个 pollInterval）。
                if (step is DutyStep.Signed) lastSigned += 1
                // 上一轮的健康线：空闲行只在「连续暂无待签活动」里静默，
                // 健康变了必须打破静默，否则这段异常在屏内日志里完全没有痕迹。
                val previousHealthWire = lastHealthWire
                lastHealthWire = when (step) {
                    is DutyStep.SessionLost -> HealthState.SESSION_EXPIRED.wire
                    DutyStep.RushiBlocked -> HealthState.RUSHI_BLOCKED.wire
                    is DutyStep.PersistFailed -> HealthState.API_ERROR.wire
                    is DutyStep.Idle -> step.health.wire
                    else -> HealthState.OK.wire
                }
                // 心跳必须每轮都写：它是「服务还活着」的唯一证据（心跳超时规则的判据）。
                // 合并窗口内课程名必须跟着「此刻真的落在自己可签时段里」的那门课走（#108）。
                val liveTarget = WindowTiming.windowTargetCourse(
                    plan.courses, loopNow, config.windowPolicy(),
                )
                ledger.onWindowStep(
                    nowEpochMillis = clock.nowEpochMillis(),
                    courseName = liveTarget?.kcm,
                    roomName = WindowTiming.resolveRoomName(config.roomRegistry(), liveTarget?.jasmc),
                    healthWire = lastHealthWire,
                    signedCountInWindow = lastSigned,
                    // 只搬事实：窗口循环的退出条件与等待节拍都不读这两个值（ADR-0010）。
                    serverSignStatus = duty.lastServerSignStatus,
                    activityEndsAtEpochMillis = duty.lastActivityEndsAtEpochMillis,
                )
                when (step) {
                    is DutyStep.Signed -> {
                        lastWasIdle = false
                        runLog.append(
                            "签到了：${step.activityId}（本窗口第 $lastSigned 次）",
                        )
                    }
                    is DutyStep.Skipped -> {
                        lastWasIdle = false
                        runLog.append(
                            "跳过 ${step.activityId}：${step.reason}",
                        )
                    }
                    is DutyStep.SessionLost -> {
                        lastWasIdle = false
                        lastHalted = step.detail
                        notifier.publishPhase(Notifier.PHASE_PAUSED)
                        notifier.updateForegroundStatus(
                            plan.courses.firstOrNull()?.kcm.orEmpty(),
                            plan.courses.firstOrNull()?.jasmc,
                            ClockText.hhmmss(loopNow),
                        )
                        runLog.append("值守中止：业务会话失效 · ${step.detail}")
                        // 会话失效的具体原因必须落账本：界面据此给出**不同**的补救动作
                        // （去存凭据 / 去开开关 / 去人工登录 / 等下一轮）。
                        ledger.onSessionLost(
                            detail = step.detail,
                            sessionLossReason = step.reason.wire,
                            nowEpochMillis = clock.nowEpochMillis(),
                            today = loopNow.toLocalDate(),
                        )
                    }
                    is DutyStep.PersistFailed -> {
                        lastWasIdle = false
                        lastHalted = step.detail
                        runLog.append("值守中止：已签状态写不进本地 · ${step.detail}")
                    }
                    DutyStep.RushiBlocked -> {
                        lastWasIdle = false
                        lastHalted = "瑞数拦截未通过"
                        runLog.append("值守中止：瑞数拦截未通过")
                        ledger.onRushiBlocked(clock.nowEpochMillis(), loopNow.toLocalDate())
                    }
                    is DutyStep.Idle -> {
                        // 每轮发现查询也要留痕（Spec #155）：Idle 轮同样要能在记录日志页看见。
                        // 空闲轮降噪（#22）：连续 Idle 只保留每段第一行，后续轮次静默，
                        // 收口时统一汇总（总轮数与暂无待签活动轮数）。
                        // 健康变化打破静默：连续暂无待签活动里健康线变了
                        // （暂无待签活动·健康 ok → 异常，或反向），必须追加一行。
                        idleRounds += 1
                        if (!lastWasIdle || previousHealthWire != lastHealthWire) {
                            runLog.append(
                                "第 $round 轮探测（" + (liveTarget?.kcm ?: "本节") + "）：暂无待签活动 · 健康 " +
                                    (lastHealthWire ?: "ok"),
                            )
                        }
                        lastWasIdle = true
                    }
                }
                // 本轮自己提交成功，或服务端已签刚写入本地，桌面都要马上重画。
                val serverSignedGrew = duty.serverSignedIds.size > serverSignedBefore
                when {
                    step is DutyStep.Signed -> widgets.request(WindowWidgetReason.SIGNED)
                    serverSignedGrew -> widgets.request(WindowWidgetReason.SERVER_SIGNED_GREW)
                }
                // 每轮都让宿主重读失败事实：后台新失败要马上进通知栏，补签成功 /
                // 活动过期后计数也要跟着变（#224）。它只碰通知，不改变上面的控制流。
                notifier.refreshSignFailureNotification()

                if (duty.isClosed || lastHalted.isNotEmpty()) break

                // 长窗口续期点：入口只 acquire 过一次，上限 180 分钟。连堂超过 3 小时后半段
                // 没有续期点，锁会先于窗口过期。这里在剩余仍超过 10 分钟时按「剩余 + 余量」
                // 重新 acquire —— 它只是重新计时，不配对 release；短窗口天然跳过。
                if (remaining > WindowTiming.MIN_WAKE_LOCK_MILLIS) {
                    wakeLock.acquire(WindowTiming.wakeLockTimeoutMillis(loopNow, plan.stopAt))
                }

                val delayMs = WindowTiming.computeJitteredPollDelayMillis(
                    baseIntervalMillis = config.pollIntervalMillis,
                    jitterMillis = config.pollJitterMillis,
                    randomUnit = randomUnit.next(),
                    remainingWindowMillis = remaining,
                )
                if (delayMs < WindowTiming.MIN_POLL_DELAY_MILLIS) break
                sleeper.sleep(delayMs)
            }
        } finally {
            // 取消路径（用户关掉总开关 / onTimeout）也必须把 pollingActive 复位：
            // 留着 true 会让界面永远停在「轮询中」，而且下一次判定还会误报心跳超时。
            //
            // NonCancellable：服务被取消时，收口记录、duty.close() 与收口摘要仍然必须
            // 发出去 —— 它是这个窗口对用户的唯一交代，不能随取消一起消失。
            withContext(NonCancellable) {
                ledger.onWindowStopped(clock.nowEpochMillis())
                val closeResult = duty.close()
                val missedSign = MissedSignPolicy.shouldAlert(
                    MissedSignQuery(
                        autoDutyOn = autoDuty.isEnabled(),
                        scheduleSynced = true,
                        activityDiscovered = closeResult.activityDiscovered,
                        windowClosed = lastHalted.isEmpty(),
                        signedSuccess = closeResult.signedSuccess,
                    ),
                )
                if (missedSign) notifier.postMissedSignAlert()
                notifier.resetNotifyContext()
                val stoppedAt = clock.currentLocalDateTime()
                notifier.postClosingSummary(closeResult.signedActivityIds.size, stoppedAt)
                // 空闲轮降噪收口行（#22）：总轮数与暂无待签活动轮数只在这里出现一次，
                // 写法只用已有词汇，不新增面向用户的术语；无轮询轮次时不写。
                if (round > 0) {
                    runLog.append(
                        "本窗口值守会话共探测 $round 轮，其中暂无待签活动 $idleRounds 轮",
                    )
                }
                closedResult = WindowSessionResult(
                    signedCount = closeResult.signedActivityIds.size,
                    haltReason = lastHalted.ifEmpty { null },
                    activityDiscovered = closeResult.activityDiscovered,
                    signedSuccess = closeResult.signedSuccess,
                    missedSignShouldAlert = missedSign,
                    stoppedAt = stoppedAt,
                    plannedSpanKey = plannedSpanKey,
                )
            }
        }
        return checkNotNull(closedResult) { "窗口值守收口没有产生结果" }
    }
}
