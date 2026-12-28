package edu.swun.aci.app.probe

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.datastore.core.CorruptionException
import edu.swun.aci.app.AppIdentity
import edu.swun.aci.app.cred.CredentialVault
import edu.swun.aci.app.data.AppStateStoreProvider
import edu.swun.aci.app.data.DataStoreStateStore
import edu.swun.aci.app.data.DutyBlockerKind
import edu.swun.aci.app.notify.AndroidNotifier
import edu.swun.aci.app.notify.DigestPosts
import edu.swun.aci.app.notify.PermissionGap
import edu.swun.aci.app.notify.RoomTodoPosts
import edu.swun.aci.app.notify.NotificationDispatcher
import edu.swun.aci.app.notify.NotifyFacts
import edu.swun.aci.app.notify.NotifyFactsHolder
import edu.swun.aci.app.notify.ResidentTrack
import edu.swun.aci.app.notify.NotificationHelper
import edu.swun.aci.app.web.AndroidPageTransport
import edu.swun.aci.app.web.OffscreenWebViewProbe
import edu.swun.aci.app.web.RecentRunLogStore
import edu.swun.aci.app.widget.WidgetRefreshSignals
import edu.swun.aci.app.widget.WidgetUpdater
import edu.swun.aci.signer.AlertKind
import edu.swun.aci.signer.AttendanceOrchestrator
import edu.swun.aci.signer.AutoDutyGate
import edu.swun.aci.signer.Clock
import edu.swun.aci.signer.ClockText
import edu.swun.aci.signer.CredentialLoad
import edu.swun.aci.signer.DeepLinkTarget
import edu.swun.aci.signer.HealthResult
import edu.swun.aci.signer.HealthState
import edu.swun.aci.signer.MorningSyncOutcome
import edu.swun.aci.signer.ProbeRound
import edu.swun.aci.signer.RandomUnit
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.ReloginOutcome
import edu.swun.aci.signer.ReloginResult
import edu.swun.aci.signer.RunLog
import edu.swun.aci.signer.ScheduleApply
import edu.swun.aci.signer.ServerSignStatus
import edu.swun.aci.signer.Sleeper
import edu.swun.aci.signer.WakeLock
import edu.swun.aci.signer.WindowLedger
import edu.swun.aci.signer.WindowNotifier
import edu.swun.aci.signer.WindowSession
import edu.swun.aci.signer.WindowSessionResult
import edu.swun.aci.signer.WindowStartPlan
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import edu.swun.aci.signer.WindowWarmUp
import edu.swun.aci.signer.WidgetRefresh
import edu.swun.aci.signer.loadSignFailuresExpiringOverdue
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 一条启动命令。早间同步与课表窗口由精确闹钟驱动，探活与自动重登由用户或恢复链驱动，
 * 四条都走同一个前台服务 —— 所以必须**排队**而不是互相顶掉。
 */
private data class ServiceCommand(
    val mode: String,
    val week: Int = 0,
    val windowIndex: Int = -1,
    val stopAtIso: String? = null,
    /** true = 界面主动发起的手动测试；自动值守关闭时也必须照常跑。 */
    val manual: Boolean = false,
)

/**
 * 锁屏探活 / 课表值守的前台服务。
 *
 * 用 `specialUse` 而不是 `dataSync`：Android 15（API 35）对 `dataSync` 有「24 小时累计
 * 6 小时」的硬上限，超时会回调 `onTimeout()`，没及时停就抛致命
 * `RemoteServiceException`。本场景是「精确闹钟唤醒后的限时值守」，正落在
 * `specialUse` 的合规路径里。
 *
 * 节拍完全由**协程 [delay]** 驱动（探活每 15 秒一轮共 4 轮；课表窗口按配置间隔抖动）。
 * 绝不用 JS 的 `setInterval`：锁屏时 Chromium 会把它压到分钟级，节奏就失控了。
 *
 * ## 为什么是「串行队列」而不是「忙就丢掉」
 *
 * Slice 0 的实现在 `runningJob` 还活着时直接 `return START_NOT_STICKY`：对两次手工探活
 * 来说没问题，但 Slice 2 的窗口闹钟是**精确时刻**的 —— 早间同步与首节课窗口可能只差
 * 几十秒。丢掉后一条的表现是「这节课整段没人值守」，而日志里一个字都没有。
 * 现在改为入队后由**单个协调协程**顺序消费，队列空了才收口（`stopSelfCleanly`）。
 *
 * 两条恢复路径的分工（Slice 0 契约原样保留）：
 *  - 探活轮次里遇 `SESSION_EXPIRED` -> **自动串联一次**选择性清 Cookie + `renew=true`
 *    单次自动重登（[RecoveryBudget]）；
 *  - 用户手动点「测试选择性清 Cookie + 自动重登」-> [MODE_RELOGIN] 直接跑一遍。
 * 两者共用同一个熔断出口，区别只在于谁启动的第一个动作。
 */
class ProbeForegroundService : Service() {

    private val serviceJob = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.Main + serviceJob)

    private val probe by lazy { OffscreenWebViewProbe(applicationContext) }
    private val vault by lazy { CredentialVault(applicationContext) }

    /** 生产时钟：早间同步与窗口值守读同一个「现在」。 */
    private val clock: Clock = Clock.system()

    /**
     * 状态存储走**进程单例**：BootReceiver / MorningSyncWorker / 本服务 / MainActivity
     * 在同一个进程里，各建一个 DataStore 会抛 `IllegalStateException`。
     * 这里**绝不**调用 `close()`（关掉之后同一进程再也建不出新实例）。
     */
    private val stateStore by lazy { AppStateStoreProvider.get(applicationContext) }

    /**
     * 学期总周数（用户在「我的 · 课表配置」改的）。跨周重算周次时用它夹上限（#126）。
     *
     * 读不到就退回 [ScheduleAlarmPlanner.DEFAULT_WEEK_CEILING]：排程不能因为一个
     * 偏好项缺失就整轮不排。
     */
    private val maxWeekCeiling: Int
        get() = try {
            edu.swun.aci.app.ui.app.UiPreferences(applicationContext)
                .maxWeek.coerceIn(1, edu.swun.aci.signer.TeachingWeek.MAX_TEACHING_WEEK)
        } catch (e: Exception) {
            ScheduleAlarmPlanner.DEFAULT_WEEK_CEILING
        }

    private val transport by lazy { AndroidPageTransport(probe) }

    /**
     * 常驻条刷新转交本服务：`startForeground` 只能调一次，之后一律 `notify` 更新。
     * 「第几次」的状态只有服务自己知道，所以编排层（不知道 Android）把它交回来。
     */
    private val notifier by lazy {
        AndroidNotifier(
            applicationContext,
            foregroundUpdater = { courseName, roomName, lastPollAt ->
                showForegroundText(
                    ResidentTrack.line(
                        NotifyFactsHolder.phase,
                        NotifyFactsHolder.current,
                        courseName,
                        roomName,
                        lastPollAt,
                    ),
                )
            },
            foregroundClearer = { NotificationHelper.cancelForeground(this) },
        )
    }

    private val orchestrator by lazy {
        AttendanceOrchestrator(transport, clock, stateStore, notifier)
    }

    /**
     * 窗口值守会话（#211 / #215）：预热心跳、轮询循环、退出判定、续锁与收口都在
     * `core-signer` 的 module 里跑，这里只把平台副作用落成 adapter。
     *
     * 每个 adapter 都对应旧 `runWindow` 里的一段 Android 调用；文案与顺序留在这一层，
     * 所以 module 在 JVM 里跑整窗测试时不需要 Robolectric，也碰不到 WebView。
     */
    private val windowSession: WindowSession by lazy {
        WindowSession(
            clock = clock,
            sleeper = Sleeper { millis -> delay(millis) },
            ledger = object : WindowLedger {
                override suspend fun onWindowStarted(
                    plannedSpanKey: String?,
                    startedAt: LocalDateTime,
                    stopAt: LocalDateTime,
                    courseName: String?,
                    roomName: String?,
                    nowEpochMillis: Long,
                ) {
                    recordLedger {
                        RuntimeLedgerRecorder.onWindowStarted(
                            store = it,
                            plannedSpanKey = plannedSpanKey,
                            startedAt = startedAt,
                            stopAt = stopAt,
                            courseName = courseName,
                            roomName = roomName,
                            nowEpochMillis = nowEpochMillis,
                        )
                    }
                }

                override suspend fun onWindowStep(
                    nowEpochMillis: Long,
                    courseName: String?,
                    roomName: String?,
                    healthWire: String?,
                    signedCountInWindow: Int,
                    serverSignStatus: ServerSignStatus?,
                    activityEndsAtEpochMillis: Long?,
                ) {
                    recordLedger {
                        RuntimeLedgerRecorder.onWindowStep(
                            store = it,
                            nowEpochMillis = nowEpochMillis,
                            courseName = courseName,
                            roomName = roomName,
                            healthWire = healthWire,
                            signedCountInWindow = signedCountInWindow,
                            serverSignStatus = serverSignStatus,
                            activityEndsAtEpochMillis = activityEndsAtEpochMillis,
                        )
                    }
                }

                override suspend fun onWindowStopped(nowEpochMillis: Long) {
                    recordLedger { RuntimeLedgerRecorder.onWindowStopped(it, nowEpochMillis) }
                }

                override suspend fun onSessionLost(
                    detail: String,
                    sessionLossReason: String?,
                    nowEpochMillis: Long,
                    today: LocalDate,
                ) {
                    recordLedger {
                        RuntimeLedgerRecorder.onSessionLost(
                            store = it,
                            detail = detail,
                            sessionLossReason = sessionLossReason,
                            nowEpochMillis = nowEpochMillis,
                            today = today,
                        )
                    }
                }

                override suspend fun onRushiBlocked(nowEpochMillis: Long, today: LocalDate) {
                    recordLedger {
                        RuntimeLedgerRecorder.onMorningSyncFailed(
                            it,
                            MorningSyncOutcome.Failed(
                                state = HealthState.RUSHI_BLOCKED,
                                detail = "窗口值守中瑞数拦截未通过",
                            ),
                            nowEpochMillis,
                            today,
                        )
                    }
                }
            },
            // 续期就是再次 acquire：服务这一层负责去重与单调时钟口径（shouldExtendWakeLock）。
            wakeLock = WakeLock { timeoutMillis -> acquireWakeLock(timeoutMillis) },
            runLog = RunLog { text -> RecentRunLogStore.append(this@ProbeForegroundService, text) },
            notifier = object : WindowNotifier {
                override fun updateForegroundStatus(
                    courseName: String,
                    roomName: String?,
                    lastPollAt: String,
                ) {
                    notifier.updateForegroundStatus(courseName, roomName, lastPollAt)
                }

                override fun updateForegroundText(text: String) {
                    // 常驻条正文的时间戳只在服务这一层追加，module 不拼它。
                    startInForeground(text)
                }

                override fun publishPhase(phase: String) {
                    notifier.publishNotifyContext(phase = phase)
                }

                override fun resetNotifyContext() {
                    notifier.publishNotifyContext(reset = true)
                }

                override fun postMissedSignAlert() {
                    NotificationDispatcher.post(
                        context = this@ProbeForegroundService,
                        id = "result_missed",
                        vars = NotifyFactsHolder.current.vars(),
                    )
                }

                override fun postClosingSummary(signedCount: Int, stoppedAt: LocalDateTime) {
                    RecentRunLogStore.append(
                        this@ProbeForegroundService,
                        "收口：本窗口签到 $signedCount 次，收口时刻 " + ClockText.hhmm(stoppedAt),
                    )
                }

                override suspend fun refreshSignFailureNotification() {
                    this@ProbeForegroundService.refreshSignFailureNotification()
                }
            },
            widgets = WidgetRefresh {
                WidgetUpdater.requestImmediate(
                    this@ProbeForegroundService,
                    WidgetRefreshSignals.SIGN_COMPLETED,
                )
            },
            warmUp = WindowWarmUp {
                probe.createAndWarmUp().also { warm ->
                    Log.i(TAG, "窗口预热结果：${warm.state.wire} ${warm.detail}")
                }
            },
            autoDuty = AutoDutyGate { isAutoDutyStillEnabled() },
            randomUnit = RandomUnit { Random.nextDouble() },
        )
    }

    /**
     * 排期落地：成功同步后的「排闹钟 -> 报告 -> 刷桌面小组件 -> 写运行日志」只有这一条路径。
     *
     * 三个 adapter 都只持有 application context；`maxWeek` 用 lambda 晚绑定，读用户偏好的
     * 时机与直连 `syncScheduleAlarms` 时保持一致（每次排程现场读，而不是服务创建时读死）。
     */
    private val scheduleApply by lazy {
        ScheduleApply(
            alarms = AndroidScheduleAlarmAdapter(this, maxWeek = { maxWeekCeiling }),
            reports = AndroidScheduleReportAdapter(this),
            widgets = AndroidWidgetRefreshAdapter(this),
        )
    }

    /** 单个非引用计数唤醒锁，重复 acquire 即续期，服务只持有一个。 */
    private var wakeLock: PowerManager.WakeLock? = null

    /** 到期时刻，单调时钟 elapsedRealtime 口径。 */
    @Volatile
    private var wakeLockExpiresAtElapsedRealtimeMs: Long = 0L

    /** 队列的**唯一**消费者协程；它退出即代表服务该收口。 */
    private var coordinatorJob: Job? = null

    /**
     * 当前正在执行的那一条命令自己的协程。
     *
     * 停止定时值守 / 晚打卡时只取消这一条，协调协程继续消费后面排队的命令
     * （例如用户手动测试或另一条独立值守），不会把整个队列消费循环一起终止。
     */
    private var runningJob: Job? = null

    /**
     * 协调协程的**代际号**（#342 H2）。
     *
     * 窗口心跳停滞需要重启时，先把代际 +1 再取消旧协调协程：旧协程收口时据此判断
     * 自己已被取代，从而**绝不清空共享 `activeServiceMode`、也绝不 `stopSelf`** ——
     * 否则它会把同一时刻刚拉起的新窗口一起反杀。只有仍等于当前代际的协程才允许收口停服务。
     */
    private var coordinatorGeneration = 0

    /** 按到达顺序排队的命令（全部在主线程访问，无需再加锁）。 */
    private val commands = ArrayDeque<ServiceCommand>()

    /** 当前正在执行的命令的 mode；null = 空闲。用于 Slice 0 的同 mode 去重。 */
    private var runningMode: String? = null

    /**
     * 当前正在执行的**整条命令**（不只是 mode）。
     *
     * 为什么要留着它：用户关掉自动值守时，必须能分辨「正在跑的那一条是定时唤醒还是
     * 手动测试」—— 手动测试（manual = true）不许被取消，那是用户自己点的按钮；
     * 定时唤醒必须立刻停，否则「关了还在跑」。
     */
    private var runningCommand: ServiceCommand? = null

    /**
     * `startForeground` 是否已经成功调过一次。
     *
     * 它存在的原因只有一个：**后续进度更新不能再调 `startForeground`**。
     * 真机上反复调用会被 ColorOS/MIUI 当成异常的连续进前台，于是切到后台后通知
     * 停止更新（服务其实还在跑）。所以这里必须显式记住状态，而不是「每次都调一次没关系」。
     */
    private var foregroundStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunningInProcess = true
        NotificationHelper.ensureChannels(this)
        startInForeground("正在唤醒离屏 WebView…")
        // 冷启动时先对齐进程内推送：界面订阅的是它，不读一次就会一直显示初值。
        scope.launch {
            try {
                stateStore.syncDutyRuntimeNotifier()
            } catch (e: CorruptionException) {
                // 账本坏了不是致命问题：界面上「不知道到哪一步」比「崩溃」好，告警交给别处。
                Log.w(TAG, "读取运行时账本失败（界面可能显示不出当前进度）")
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SCHEDULED_DUTY) {
            stopScheduledDutyNow()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP_LATE_CLOCK_IN) {
            stopLateClockInNow()
            return START_NOT_STICKY
        }
        val mode = intent?.getStringExtra(EXTRA_MODE) ?: MODE_PROBE
        if (mode == ScheduleAlarmPlanner.MODE_WINDOW_WATCHDOG &&
            activeServiceMode == MODE_COURSE_WINDOW &&
            coordinatorJob?.isActive == true
        ) {
            // #342：窗口正在跑时看门狗不能排进串行命令队列等整窗结束，必须立即并发巡检心跳并续排下一跳。
            scope.launch { handleLiveWatchdogCheck() }
            return START_NOT_STICKY
        }
        val command = ServiceCommand(
            mode = mode,
            week = intent?.getIntExtra(ScheduleAlarmPlanner.EXTRA_WEEK, 0) ?: 0,
            windowIndex = intent?.getIntExtra(ScheduleAlarmPlanner.EXTRA_WINDOW_INDEX, -1) ?: -1,
            stopAtIso = intent?.getStringExtra(ScheduleAlarmPlanner.EXTRA_WINDOW_STOP_AT_ISO),
            manual = intent?.getBooleanExtra(EXTRA_MANUAL, false) ?: false,
        )
        if (!ServiceRuntimeLogic.shouldEnqueueOrDeduplicate(
                runningMode = runningMode,
                queuedModes = commands.map { it.mode },
                incomingMode = mode,
            )
        ) {
            Log.i(TAG, "同一条命令已在执行或排队，去重（mode=" + mode + "）")
            return START_NOT_STICKY
        }
        commands.addLast(command)
        refreshQueuedScheduledFlag()
        acquireWakeLock()
        // 真机上用户看不到 logcat：每次唤醒都留一条屏内记录，解锁后「最近运行日志」里可见。
        RecentRunLogStore.append(this, "收到唤醒：" + ServiceRuntimeLogic.describeMode(mode))
        ensureCoordinator()
        return START_NOT_STICKY
    }

    /**
     * 队列消费：串行执行每条命令，**每条命令各自兜异常**，队列空了才收口。
     *
     * try 里，于是某一条命令抛异常时会直接跳出循环 —— 队列里后面那条
     * `MODE_COURSE_WINDOW` 就永远没人消费，而它正是这节课唯一的守值者。
     * 表现是「早间同步挂了，于是今天一节都没人值守」，日志里只有一句异常类名。
     *
     * 外层的 `finally` 只管收口（`stopSelfCleanly`）：正常排空与 `onTimeout`
     * 取消都从这里走，保证前台状态与 WebView 一定被释放。
     */
    private fun ensureCoordinator() {
        if (coordinatorJob?.isActive == true) return
        // 启动这一刻记下代际：之后若被窗口重启 +1，本协程收口时就知道自己已过期（#342 H2）。
        val generation = coordinatorGeneration
        coordinatorJob = scope.launch {
            try {
                while (true) {
                    // 本协程已被窗口重启取代：停止消费，队列交给新协调协程（#342 H2）。
                    if (generation != coordinatorGeneration) break
                    val command = commands.removeFirstOrNull() ?: break
                    refreshQueuedScheduledFlag()
                    runningMode = command.mode
                    runningCommand = command
                    activeServiceMode = command.mode
                    try {
                        val task = async { execute(command) }
                        runningJob = task
                        task.await()
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        // 单条命令被停止取消时只结束这一条，协调协程继续消费后面的排队命令；
                        // 只有协调协程本身被取消（代际已变 / onTimeout / 服务收口）才往外抛。
                        if (!isActive || generation != coordinatorGeneration) throw cancelled
                    } catch (e: Exception) {
                        // 一条命令失败**不能**连累后面排队的命令：记下来、响一声、继续下一条。
                        // 但「同步中」这个账本位必须复位：异常打断的早间同步如果不复位，
                        // 界面会永远停在「同步中」（#91 / S10 把这条路径接上了）。
                        if (ServiceRuntimeLogic.isScheduledMode(command.mode)) {
                            recordLedger {
                                RuntimeLedgerRecorder.onMorningSyncAborted(
                                    store = it,
                                    nowEpochMillis = System.currentTimeMillis(),
                                    detail = "值守命令异常结束（" +
                                        ServiceRuntimeLogic.describeMode(command.mode) + "）：" +
                                        e.javaClass.simpleName,
                                )
                            }
                        }
                        Log.e(TAG, "命令执行异常（mode=${command.mode}）：${e.javaClass.simpleName}: ${e.message}")
                        RecentRunLogStore.append(
                            this@ProbeForegroundService,
                            "命令执行异常（" + ServiceRuntimeLogic.describeMode(command.mode) + "）：" +
                                e.javaClass.simpleName,
                        )
                        alert(
                            "值守命令异常结束",
                            "离屏探针在「" + ServiceRuntimeLogic.describeMode(command.mode) +
                                "」时抛出异常（${e.javaClass.simpleName}），后续排队命令仍会继续执行。",
                        )
                    } finally {
                        // 过期协程不清共享状态：新窗口可能已经由重启流程拉起，
                        // 这里清空 activeServiceMode 会让它被误判成「没在跑」（#342 H2）。
                        if (generation == coordinatorGeneration) {
                            runningMode = null
                            runningCommand = null
                            activeServiceMode = null
                            runningJob = null
                        }
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } finally {
                when (ServiceRuntimeLogic.decideCoordinatorExit(generation, coordinatorGeneration)) {
                    ServiceRuntimeLogic.CoordinatorExitAction.CLEAN_STOP -> {
                        // 当前代：正常排空与 onTimeout 取消都在这里统一收口，绝不漏释放。
                        runningMode = null
                        runningCommand = null
                        activeServiceMode = null
                        stopSelfCleanly()
                    }
                    ServiceRuntimeLogic.CoordinatorExitAction.DEFER_TO_RESTART -> {
                        // 已被窗口重启取代：重启流程会在本协程收口后重新拉起新窗口，
                        // 这里绝不能复位新窗口状态或 stopSelf，否则会把它一起停掉（#342 H2）。
                        Log.i(TAG, "旧窗口协程收口：代际已过期，交给重启流程拉起新窗口")
                    }
                }
            }
        }
    }

    /**
     * 用户把自动值守关掉了：**立刻**停下正在跑的那一轮定时值守。
     *
     * 三步，顺序是硬的：
     *  1. 清空还在排队的定时命令 —— 不直接 `commands.clear()`，因为队列里可能混着
     *     用户刚点的手动测试（manual = true），那条必须继续跑；
     *  2. 正在执行的是**定时**命令 -> `runningJob.cancel()`。取消会让协程的
     *     `finally { withContext(NonCancellable) { duty.close() } }` 正常走完，
     *     收口摘要、常驻条清理、账本复位一样都不会丢；
     *  3. 正在执行的是**手动**命令 -> 什么都不做，等它自己跑完（用户点的时候就是
     *     「现在就测一次」，半路掐掉只会让人以为按钮坏了）。
     *
     * 最后无论走哪条路都把账本复位成「空闲」，否则界面会停在「轮询中」。
     */
    /** 把「队列里还有定时命令」同步给外部（关闭总开关时要据此决定是否发停止 Intent）。 */
    private fun refreshQueuedScheduledFlag() {
        hasQueuedScheduledCommands = commands.any { ServiceRuntimeLogic.isScheduledMode(it.mode) }
        hasQueuedLateClockInCommands = commands.any { ServiceRuntimeLogic.isLateClockInMode(it.mode) }
    }

    /**
     * 用户把晚打卡开关关掉了：**立刻**停下正在跑或排队的晚打卡轮询。
     *
     * 只碰晚打卡自己的命令：课堂值守（早间同步 / 课表窗口 / 看门狗）正在跑或排队时
     * 一律不动它；反之关闭课堂总开关也走不到这里（见 `stopScheduledDutyNow`）。
     * 手动发起的命令（manual = true）与定时路径一样保留：那是用户亲手点的测试，
     * 半路掐掉只会让人以为按钮坏了。
     */
    private fun stopLateClockInNow() {
        val removed = commands.count {
            ServiceRuntimeLogic.shouldRemoveOnStopLateClockIn(it.mode, it.manual)
        }
        commands.removeAll { ServiceRuntimeLogic.shouldRemoveOnStopLateClockIn(it.mode, it.manual) }
        refreshQueuedScheduledFlag()
        RecentRunLogStore.append(this, "收到「立即停止晚打卡轮询」：清空 " + removed + " 条排队中的晚打卡命令")
        val command = runningCommand
        if (command != null && !command.manual && ServiceRuntimeLogic.isLateClockInMode(command.mode)) {
            val job = runningJob
            RecentRunLogStore.append(this, "立刻取消正在执行的晚打卡轮询")
            if (job != null && job.isActive) {
                // 取消后由它自己的 finally 收口：release / stopSelf / 账本复位一样不少。
                job.cancel()
            }
        }
        if (commands.isEmpty() && runningJob?.isActive != true && coordinatorJob?.isActive != true) {
            stopSelfCleanly()
        }
    }

    private fun stopScheduledDutyNow() {
        val removed = commands.count {
            ServiceRuntimeLogic.shouldRemoveOnStopScheduled(it.mode, it.manual)
        }
        commands.removeAll { ServiceRuntimeLogic.shouldRemoveOnStopScheduled(it.mode, it.manual) }
        refreshQueuedScheduledFlag()
        RecentRunLogStore.append(this, "收到「立即停止定时值守」：清空 " + removed + " 条排队中的定时命令")
        val command = runningCommand
        if (command != null && !command.manual && ServiceRuntimeLogic.isScheduledMode(command.mode)) {
            val job = runningJob
            RecentRunLogStore.append(
                this,
                "立刻取消正在执行的定时值守（" + ServiceRuntimeLogic.describeMode(command.mode) + "）",
            )
            if (job != null && job.isActive) {
                // 取消后由它自己的 finally 收口：那里做了 release / stopSelf / 账本复位。
                job.cancel()
            }
        }
        if (commands.isEmpty() && runningJob?.isActive != true && coordinatorJob?.isActive != true) {
            stopSelfCleanly()
        }
    }

    /**
     * 按**共享的 mode 描述表**分派，未知 mode 显式拒绝。
     *
     * 版本写入的新值）会静默跑一遍探活，用户以为在下课表值守，实际在 15 秒一轮地打接口。
     */
    private suspend fun execute(command: ServiceCommand) {
        val mode = ServiceRuntimeLogic.ServiceMode.fromWire(command.mode)
        val unknown = ServiceRuntimeLogic.unknownModeReason(command.mode)
        if (mode == null) {
            Log.w(TAG, unknown)
            RecentRunLogStore.append(this, unknown)
            alert("无法识别的值守命令", unknown)
            return
        }
        // 每次值守命令开始时收敛一次失败通知（#224）：前一天留下的旧计数会在这里被
        // 替换或取消，不把昨天的「N 节课没签上」带到今天。
        refreshSignFailureNotification()
        when (mode) {
            ServiceRuntimeLogic.ServiceMode.RELOGIN -> runSelectiveClearAndRelogin()
            ServiceRuntimeLogic.ServiceMode.MORNING_SYNC -> runMorningSync(command.manual)
            ServiceRuntimeLogic.ServiceMode.COURSE_WINDOW -> runCourseWindow(command)
            ServiceRuntimeLogic.ServiceMode.WINDOW_WATCHDOG -> runWindowWatchdog(command)
            // 晚打卡与课堂窗口并列：走独立模块，不复用 runCourseWindow 的任何判定。
            ServiceRuntimeLogic.ServiceMode.LATE_CLOCK_IN -> runLateClockIn(command.manual)
            // 图书馆座位自动预约：规则、幂等与通知分类都在 :core-seat 深模块里。
            ServiceRuntimeLogic.ServiceMode.SEAT_BOOKING -> runSeatBooking(command.manual)
            // 图书馆座位到点任务（签到 / 签退）：只调用深模块 advanceAttendance，阶段 3 前返回 Idle。
            ServiceRuntimeLogic.ServiceMode.SEAT_ATTENDANCE -> runSeatAttendance()
            // 只有探活这一条走 runProbeRounds；上面已排除其余三种，这里是穷尽的。
            ServiceRuntimeLogic.ServiceMode.PROBE -> runProbeRounds()
        }
    }

    // Slice 0 探活

    /** 每 15 秒 1 轮、共 4 轮。第一轮之前先做一次同上下文预热。 */
    private suspend fun runProbeRounds() {
        startInForeground("网络检查：正在准备…")
        // 预热只回四态：它内部那次课表探针的结论属于「探活轮」那一行，避免同一件事写两遍。
        val warm = probe.createAndWarmUp()
        Log.i(TAG, "预热结果：${warm.state.wire} ${warm.detail}")
        RecentRunLogStore.append(
            this,
            "预热 ${warm.state.wire}" + if (warm.detail.isBlank()) "" else " · " + warm.detail,
        )

        // #72 §7：进入值守窗口要发一条 IMPORTANCE_DEFAULT 的唤醒摘要，
        // 让人知道「它开始跑了」而不是只有失败时才有声音。
        // 过程态不再单独发通知：原地刷新同一条静默常驻状态条。
        startInForeground("网络检查进行中：正在确认能不能连上教务")

        val rounds = mutableListOf<ProbeRound>()
        val started = System.currentTimeMillis()
        var sessionExpired = false
        for (index in 1..PlatformContracts.PROBE_ROUNDS) {
            if (index > 1) delay(PlatformContracts.PROBE_INTERVAL_MS)
            startInForeground("网络检查：第 $index/${PlatformContracts.PROBE_ROUNDS} 步")
            val roundStart = System.currentTimeMillis()
            // 用 probeDetailed：课表探针的结论（本周 N 条 / qs 失败原因）必须能落进
            // 「最近运行日志」。全屏页「今天有课却空白」正是靠这一行定位的。
            val report = probe.probeDetailed()
            val result = report.result
            rounds += ProbeRound(
                index = index,
                state = result.state,
                detail = result.detail,
                elapsedMs = System.currentTimeMillis() - roundStart,
            )
            Log.i(TAG, "第 $index 轮：${result.state.wire} ${result.detail}")
            // 屏内日志：四态 + 本机耗时 + 细节。解锁回来一眼能看出卡在哪一轮、花了多久。
            RecentRunLogStore.append(
                this,
                "第 $index/${PlatformContracts.PROBE_ROUNDS} 轮 ${result.state.wire} 耗时 " +
                    (System.currentTimeMillis() - roundStart) + "ms" +
                    if (result.detail.isBlank()) "" else " · " + result.detail,
            )
            // 课表探针单独一条：它回答的是另一个问题（接口/前端），不能挤进上一行。
            report.schedule?.let { schedule ->
                Log.i(TAG, "第 $index 轮课表探针：${schedule.state.wire} ${schedule.line}")
                RecentRunLogStore.append(this, "第 $index 轮 · " + schedule.line)
            }

            if (result.state == HealthState.SESSION_EXPIRED) {
                // 业务会话已经失效（而这不是瑞数拦截），后续轮次只会得到同样的结果：
                // 继续跑等于给服务端制造无意义的 401。立刻收口，转入单次恢复。
                Log.w(TAG, "业务会话失效，提前收口（不再继续后续轮次）")
                RecentRunLogStore.append(this, "登录已失效，提前结束检查（不再继续后续步骤）")
                sessionExpired = true
                break
            }
        }

        var recovery: HealthResult? = null
        if (sessionExpired) {
            val budget = RecoveryBudget()
            recovery = recoverOnceIfPossible(budget)
            rounds += ProbeRound(
                index = rounds.size + 1,
                state = recovery.state,
                detail = "自动重登恢复：" + recovery.detail,
                elapsedMs = 0L,
            )
        }

        val summary = RedactedSummary.summarize(rounds, System.currentTimeMillis() - started)
        RecentRunLogStore.append(this, "收口：" + summary)
        val firstAbnormal = rounds.firstOrNull { it.state != HealthState.OK }
        when {
            firstAbnormal == null ->
                startInForeground("网络检查完成：全部正常")
            // 恢复成功时不要冒充「有异常」：那会让人以为没救回来。
            recovery != null && recovery.state == HealthState.OK ->
                startInForeground("网络检查完成：登录曾过期，已自动重新登录")
            else ->
                alert("网络检查完成：发现了异常", summary)
        }
        resumeActiveWindowIfNeeded("锁屏探活")
    }

    /**
     * 探活遇 `SESSION_EXPIRED` 时的**单次**恢复：选择性清 Cookie + `renew=true` 自动重登。
     *
     * 严格最多 1 次（[RecoveryBudget]）：自动重登一次不成就说明凭据或页面契约有问题，
     * 再来一次只会多烧一次密码错误计数。
     */
    private suspend fun recoverOnceIfPossible(budget: RecoveryBudget): HealthResult {
        // 2026-11-30 / #91 起取消：一次弱网超时或一次验证码就把自动重登永久停用，
        // 代价是用户接下来整天没有值守，而他根本看不出「其实密码是对的」。
        // 不熔断不等于放开重试 —— RecoveryBudget 仍然把每轮提交压到 1 次。
        if (!isAutoReloginEnabled()) {
            recordReloginBlocker(
                detail = "登录已失效，而自动重新登录开关是关的",
                reason = "auto_relogin_off",
            )
            return HealthResult(
                HealthState.SESSION_EXPIRED,
                "登录已失效，且自动重新登录是关的：请打开开关或手动登录一次",
            )
        }
        if (!budget.tryConsume()) {
            return HealthResult(HealthState.SESSION_EXPIRED, "本次运行已用掉唯一一次自动重登预算")
        }
        startInForeground("登录已失效：正在自动重新登录…")
        val load = withContext(Dispatchers.IO) { vault.load() }
        handleCredentialLoad(load)?.let { return it }

        val result = probe.clearSessionAndRelogin(load)
        Log.i(TAG, "自动重登结果：${result.outcome.wire} ${result.detail}")
        RecentRunLogStore.append(
            this,
            "自动重登 ${result.outcome.wire}" + if (result.detail.isBlank()) "" else " · " + result.detail,
        )
        return reportRelogin(result)
    }

    /**
     * 自动恢复是否可用：**只读用户自己的开关**，不看历史熔断标志。
     *
     * 读不出来（损坏）时按「不可用」处理：拿坏配置去自动提交密码，风险比让人手动登录大。
     */
    private suspend fun isAutoReloginEnabled(): Boolean = try {
        stateStore.loadConfig().autoReloginEnabled
    } catch (e: CorruptionException) {
        Log.w(TAG, "读取自动重登开关失败（配置损坏），按不可用处理")
        false
    }

    /**
     * 记一条会话类阻塞项（含具体原因）。账本写失败不影响返回值 —— 见 [recordLedger]。
     */
    private suspend fun recordReloginBlocker(detail: String, reason: String?) {
        recordLedger {
            RuntimeLedgerRecorder.onSessionLost(
                store = it,
                detail = detail,
                sessionLossReason = reason,
                nowEpochMillis = System.currentTimeMillis(),
                today = clock.currentLocalDateTime().toLocalDate(),
            )
        }
    }

    /** 用户手动触发的「清业务 Cookie + 自动重登」。同样是单次。 */
    private suspend fun runSelectiveClearAndRelogin() {
        startInForeground("自动重新登录：正在准备…")
        probe.createAndWarmUp()
        startInForeground("自动重新登录：正在重新登录教务…")
        val load = withContext(Dispatchers.IO) { vault.load() }
        handleCredentialLoad(load)?.let { return }

        val result = probe.clearSessionAndRelogin(load)
        Log.i(TAG, "自动重登结果：${result.outcome.wire} ${result.detail}")
        RecentRunLogStore.append(
            this,
            "自动重登 ${result.outcome.wire}" + if (result.detail.isBlank()) "" else " · " + result.detail,
        )
        val outcome = reportRelogin(result)
        if (outcome.state == HealthState.OK) {
            resumeActiveWindowIfNeeded("自动重登")
        }
    }

    // 晚打卡

    /**
     * 晚打卡值守：前台服务内完整轮询（ADR-0018），每 1 分钟一轮直到收工或截止。
     *
     * 这里**不做任何提交判定**：铁律（每天查时段、Attempting、二次核验、
     * 非 0 只告警、传输失败先核验再补提）全部在 `:core-clockin` 里，壳层只转交
     * 进度（前台通知）与收口（通知 + 排下一次 21:30）。
     */
    private suspend fun runLateClockIn(manual: Boolean) {
        startInForeground("晚打卡进行中…")
        val now = clock.currentLocalDateTime()
        val cachedEnd = runCatching {
            edu.swun.aci.app.clockin.ClockInPreferencesStore(this)
                .cachedWindow(now.toLocalDate())
                ?.end
        }.getOrNull()
        val deadline = ServiceRuntimeLogic.lateClockInDeadline(now, cachedEnd)
        acquireWakeLock(ServiceRuntimeLogic.wakeLockTimeoutMillis(now, deadline))
        try {
            val report = edu.swun.aci.app.clockin.LateCheckInRuntime.runPolling(
                context = this,
                manual = manual,
            ) { progress ->
                startInForeground(progress)
                acquireWakeLock(
                    ServiceRuntimeLogic.wakeLockTimeoutMillis(clock.currentLocalDateTime(), deadline),
                )
            }
            RecentRunLogStore.append(this, "晚打卡：" + report.message)
            startInForeground("晚打卡：" + report.message)
        } finally {
            releaseWakeLock()
        }
    }

    /**
     * 图书馆座位 18:00 自动预约：壳层只负责前台通知、唤醒锁与进度，
     * 「查余座 → 选座 → 拆段 → 逐段提交 → 核验 → 账本 → 通知」全部在
     * `SeatRuntime.runScheduledBooking` → `DefaultSeatAutomation.runBooking`。
     */
    private suspend fun runSeatBooking(manual: Boolean) {
        startInForeground("图书馆座位自动预约准备中…")
        acquireWakeLock(SEAT_WAKE_LOCK_TIMEOUT_MS)
        try {
            val report = edu.swun.aci.app.seat.SeatRuntime.runScheduledBooking(
                context = this,
                manual = manual,
                onProgress = { progress -> startInForeground(progress) },
            )
            RecentRunLogStore.append(this, "座位预约：" + report.message)
            startInForeground("座位预约：" + report.message)
        } finally {
            releaseWakeLock()
        }
    }

    /**
     * 座位到点任务（签到 / 签退）：壳层只负责前台通知 / 唤醒锁，
     * 到点推进只调 `SeatRuntime.runScheduledAttendance` → `SeatAutomation.advanceAttendance`。
     */
    private suspend fun runSeatAttendance() {
        startInForeground("图书馆座位到点任务准备中…")
        acquireWakeLock(SEAT_ATTENDANCE_WAKE_LOCK_TIMEOUT_MS)
        try {
            val report = edu.swun.aci.app.seat.SeatRuntime.runScheduledAttendance(
                context = this,
                onProgress = { progress -> startInForeground(progress) },
            )
            RecentRunLogStore.append(this, "座位到点：" + report.message)
            startInForeground("座位到点：" + report.message)
        } finally {
            releaseWakeLock()
        }
    }

    // 早间同步

    /**
     * 早间同步：拉校历与当日课表 -> 落盘快照 -> 按快照重注册窗口闹钟。
     *
     * 自动值守关闭时只响应界面主动发起的手动测试：手动刷新完课表就干净退出，
     * 绝不重新排上任何闹钟（否则「关掉自动值守」在用户那边等于没关）。
     *
     * 本地损坏必须**大声**告警：快照读不出来时，「今天没课」与「排期丢了」在界面上
     * 长得一模一样 —— 前者什么都不用做，后者会漏签一整天。
     */
    private suspend fun runMorningSync(manual: Boolean) {
        // 配置先读：定时唤醒要在碰 WebView 之前就被总开关挡掉。
        val config = try {
            stateStore.loadConfig()
        } catch (e: CorruptionException) {
            return reportCorruption("早间同步（读配置）", e)
        }
        if (ServiceRuntimeLogic.shouldSkipForDisabledAutoDuty(
                config.dutyEnabled, manual, ServiceRuntimeLogic.ServiceMode.MORNING_SYNC,
            )
        ) {
            ScheduleAlarmPlanner.cancelAllScheduleAlarms(this)
            RecentRunLogStore.append(this, "自动值守已关闭，忽略定时早间同步唤醒")
            return
        }

        startInForeground("早间同步：正在拉取校历与当日课表…")
        RecentRunLogStore.append(this, "早间同步开始")
        recordLedger { RuntimeLedgerRecorder.onMorningSyncStarted(it, System.currentTimeMillis()) }

        val outcome = try {
            orchestrator.morningSync()
        } catch (e: CorruptionException) {
            recordLedger {
                RuntimeLedgerRecorder.onCorruptState(
                    it, "早间同步", e.message ?: "读取失败", System.currentTimeMillis(),
                )
            }
            return reportCorruption("早间同步", e)
        }

        when (outcome) {
            is MorningSyncOutcome.Success -> {
                recordLedger {
                    RuntimeLedgerRecorder.onMorningSyncSucceeded(
                        it, System.currentTimeMillis(), outcome.date,
                    )
                }
                val snapshot = try {
                    stateStore.loadDailySchedule(outcome.date)
                } catch (e: CorruptionException) {
                    recordLedger {
                        RuntimeLedgerRecorder.onCorruptState(
                            it, "早间同步（读快照）", e.message ?: "读取失败", System.currentTimeMillis(),
                        )
                    }
                    return reportCorruption("早间同步（读快照）", e)
                }
                if (snapshot == null) {
                    // 同步自称成功却读不到快照：这是持久化问题，不能当没发生。
                    notifier.postHighPriorityAlert(
                        kind = AlertKind.PERSIST_FAILED,
                        title = "排期快照读不回来",
                        body = RedactedSummary.scrub(
                            "早间同步报告成功，但本地读不到当日的课表快照；今日窗口闹钟可能排不上。",
                        ),
                        deepLink = DeepLinkTarget.Today,
                    )
                    RecentRunLogStore.append(this, "早间同步：成功后读不到当日快照（持久化异常）")
                    return
                }
                if (!config.dutyEnabled) {
                    // 手动测试刷新课表：只更新数据，不排任何后台闹钟。
                    // 小组件仍然要刷 —— 这次同步只改数据，小组件是用户唯一能看见的结果
                    // （与改动前一致：先刷组件，再撤销闹钟）。
                    WidgetUpdater.requestImmediate(this, WidgetRefreshSignals.SCHEDULE_SYNCED)
                    ScheduleAlarmPlanner.cancelAllScheduleAlarms(this)
                    RecentRunLogStore.append(this, "手动早间同步完成（自动值守已关闭，未注册后台闹钟）")
                    return
                }
                // 成功落地只走 ScheduleApply：排闹钟 -> 报告 -> 刷桌面小组件 -> 写运行日志。
                // 完成日志的口径只在 module 里有一份（「今日无课」/「全部排上」/「部分被拒」），
                // 宿主不再自己拼一遍，否则两处文案迟早会分叉。
                // 排钟被拒时报告 adapter 仍会发 SYNC_FAILED 高优告警；总开关已关闭的
                // 「主动没排」在这里之前就返回了，不会被当成排程失败。
                val result = scheduleApply.apply(
                    snapshot = snapshot,
                    config = config,
                    now = clock.currentLocalDateTime(),
                    zoneId = ZoneId.systemDefault(),
                    where = "早间同步",
                )
                Log.i(
                    TAG,
                    "早间同步落地：窗口闹钟 " + result.windowAlarmCount + " 条，跳过 " +
                        result.skippedSpanCount + " 条过期时段，全部排上=" + result.allScheduled,
                )
                postMorningCatalog(snapshot, config.morningSyncLocalTime, outcome.pendingRooms)
                // #151：同步完成时如果人已经在窗内，直接入队窗口值守，不再等一条 2 秒闹钟。
                // 这正是 #149 的现场：10:10:49 同步完成后落到 [10:10, 12:05) 内，
                val activeSpans = ScheduleAlarmPlanner.activeWindowSpans(
                    snapshot.spans,
                    clock.currentLocalDateTime(),
                )
                if (activeSpans.isNotEmpty()) {
                    val active = activeSpans.first()
                    RecentRunLogStore.append(
                        this,
                        "同步完成时已经可以签到了：直接开始自动签到（结束 " +
                            ClockText.hhmm(active.stopAt) + "）",
                    )
                    try {
                        start(
                            this,
                            MODE_COURSE_WINDOW,
                            week = outcome.week,
                            stopAtIso = active.stopAt.toString(),
                        )
                    } catch (e: Exception) {
                        // 系统拒绝后台启动：落一条可解释的阻塞项，别让用户只看到「没动静」。
                        recordLedger {
                            RuntimeLedgerRecorder.onServiceStartRefused(
                                store = it,
                                mode = MODE_COURSE_WINDOW,
                                reason = e.javaClass.simpleName,
                                nowEpochMillis = System.currentTimeMillis(),
                            )
                        }
                    }
                }
            }
            is MorningSyncOutcome.Failed -> {
                // 失败也要落账本：界面要能显示「上次同步失败的原因」，而不是一片空白。
                recordLedger {
                    RuntimeLedgerRecorder.onMorningSyncFailed(
                        it,
                        outcome,
                        System.currentTimeMillis(),
                        clock.currentLocalDateTime().toLocalDate(),
                    )
                }
                if (!config.dutyEnabled) {
                    ScheduleAlarmPlanner.cancelAllScheduleAlarms(this)
                    RecentRunLogStore.append(this, "手动早间同步失败（自动值守已关闭，未注册后台闹钟）")
                    return
                }
                // 失败也要把明天的早间同步排上，否则会一天接一天地空转。
                val now = clock.currentLocalDateTime()
                // 共享出口负责「排不上就喊」——这里不能静默地以为明天一定会醒。
                val tomorrowOk = RuntimeNotifications.scheduleNextMorningSync(
                    this,
                    config,
                    now,
                    ZoneId.systemDefault(),
                )
                Log.w(
                    TAG,
                    "早间同步失败（${outcome.state.wire}）：${outcome.detail}，" +
                        if (tomorrowOk) "已排下次早间同步" else "下次早间同步也没排上（已告警）",
                )
                // 屏内日志**不能**无条件写「已排下次早间同步」：tomorrowOk == false 时
                // RuntimeNotifications.scheduleNextMorningSync 已经发过 SYNC_FAILED 高优告警，
                // 这里再写一句成功，用户看到的两条证据会互相矛盾。
                RecentRunLogStore.append(
                    this,
                    "早间同步失败（${outcome.state.wire}）：${outcome.detail}；" +
                        if (tomorrowOk) {
                            "已排下次早间同步"
                        } else {
                            "下次早间同步也没排上（已告警，请允许「闹钟和提醒」）"
                        },
                )
                if (outcome.state == HealthState.API_ERROR && config.dutyEnabled) {
                    // 弱网 / 接口抽风：交给 WorkManager 等网络恢复后补跑一次。
                    // 另外三种失败重试一万次结果一样（要人去开权限 / 存凭据 / 等瑞数），
                    // 所以这里必须按 state 分流，不能一律 retry（CODING_STANDARDS 第 2 条）。
                    MorningSyncWorker.enqueue(this)
                    RecentRunLogStore.append(this, "接口异常：已入队补同步，等网络恢复后自动重试")
                }
            }
        }
    }

    // 课表窗口值守

    /**
     * 进入一个可签时段值守到收口。
     *
     * 三个「不做什么」都是刻意的：
     *  1. 周次 `<= 0` 时**不调用** `beginWindow(0)`（它内部 `require(week > 0)` 会抛），
     *     而是把原因写进屏内日志后干净退出；
     *  2. 收口时刻已过时不跑空循环；
     *  3. 无论循环怎么退出，`duty.close()` 一定在 `finally` 里执行 —— 收口摘要与
     *     常驻条清理是这个窗口对用户的唯一交代。
     */
    /** 加载当前可用的课表快照（今日实时 / 跨零点昨日 / 整学期兜底），供窗口值守与看门狗共用。 */
    private suspend fun loadActiveSnapshotForWindow(
        config: edu.swun.aci.signer.SignerConfig,
        now: LocalDateTime,
        notifyOnExpired: Boolean,
    ): edu.swun.aci.signer.DailyScheduleSnapshot? {
        val todaySnapshot = try {
            stateStore.loadDailySchedule(now.toLocalDate())
        } catch (e: CorruptionException) {
            reportCorruption("课表窗口值守", e)
            return null
        }
        val yesterdaySnapshot = if (todaySnapshot != null) {
            null
        } else {
            try {
                stateStore.loadDailySchedule(now.toLocalDate().minusDays(1))
            } catch (e: CorruptionException) {
                reportCorruption("课表窗口值守（昨日快照）", e)
                return null
            }
        }
        val fallback = try {
            SemesterFallbackSource.derive(
                context = this,
                today = now.toLocalDate(),
                now = now,
                config = config,
                maxWeek = maxWeekCeiling,
                zoneId = ZoneId.systemDefault(),
            )
        } catch (e: CorruptionException) {
            reportCorruption("课表窗口值守（整学期缓存）", e)
            return null
        }
        return when (
            val source = ServiceRuntimeLogic.resolveSnapshotSource(
                todaySnapshot = todaySnapshot,
                yesterdaySnapshot = yesterdaySnapshot,
                fallback = fallback,
                now = now,
            )
        ) {
            is ServiceRuntimeLogic.SnapshotSource.Live -> source.snapshot
            is ServiceRuntimeLogic.SnapshotSource.Fallback -> {
                if (notifyOnExpired) {
                    RecentRunLogStore.append(
                        this,
                        "窗口值守：今日无实时快照，改用整学期缓存兜底（同步于 " + source.ageDays +
                            " 天前，第 " + source.rawWeek + " 周）",
                    )
                }
                source.snapshot
            }
            is ServiceRuntimeLogic.SnapshotSource.Expired -> {
                if (notifyOnExpired) {
                    ScheduleAlarmPlanner.cancelWindowAlarms(this)
                    val notice = SemesterFallbackSource.toExpiryNotice(fallback)
                    val detail = notice?.message ?: ""
                    RecentRunLogStore.append(this, "跳过值守：本地课表已过期（" + detail + "）")
                    RuntimeNotifications.reportScheduleFailed(
                        context = this,
                        title = "本地课表已过期，本次窗口未值守",
                        body = detail + "请打开应用联网同步一次本学期课表。",
                    )
                }
                null
            }
            ServiceRuntimeLogic.SnapshotSource.Missing -> null
        }
    }

    /** 窗口运行期间看门狗的并发心跳检查（不进串行队列，#342）。 */
    private suspend fun handleLiveWatchdogCheck() {
        val config = try {
            stateStore.loadConfig()
        } catch (e: CorruptionException) {
            // 与 runWindowWatchdog 保持一致：窗口正在跑、配置却读不出来，正是最该上报的时刻，
            // 不能静默当成「无决策」（CODING_STANDARDS §3）。
            return reportCorruption("窗口看门狗（读配置）", e)
        }
        val now = clock.currentLocalDateTime()
        val snapshot = loadActiveSnapshotForWindow(config, now, notifyOnExpired = false)
        val ledger = try {
            stateStore.loadDutyRuntime()
        } catch (_: CorruptionException) {
            null
        }
        when (
            val decision = ServiceRuntimeLogic.evaluateWindowWatchdog(
                dutyEnabled = config.dutyEnabled,
                snapshot = snapshot,
                now = now,
                nowEpochMillis = System.currentTimeMillis(),
                pollIntervalMillis = config.pollIntervalMillis,
                windowRuntime = ledger?.windowRuntime ?: edu.swun.aci.app.data.WindowRuntimeState(),
                isServiceLiveInProcess = isRunningInProcess,
                activeServiceMode = activeServiceMode,
            )
        ) {
            is ServiceRuntimeLogic.WatchdogDecision.CancelAndStop -> {
                ScheduleAlarmPlanner.cancelWindowWatchdog(this)
            }
            is ServiceRuntimeLogic.WatchdogDecision.KeepAliveAndReschedule -> {
                ScheduleAlarmPlanner.scheduleWindowWatchdog(
                    context = this,
                    week = decision.week,
                    stopAt = decision.stopAt,
                    now = now,
                    zoneId = ZoneId.systemDefault(),
                )
            }
            is ServiceRuntimeLogic.WatchdogDecision.RestartWindow -> {
                // 协程卡死 / 心跳超时：取消卡住的运行任务并重新排队拉起窗口。
                ScheduleAlarmPlanner.scheduleWindowWatchdog(
                    context = this,
                    week = decision.week,
                    stopAt = decision.stopAt,
                    now = now,
                    zoneId = ZoneId.systemDefault(),
                )
                RecentRunLogStore.append(
                    this,
                    "窗口看门狗检测到心跳停滞，正在重启窗口值守（收口 ${ClockText.hhmm(decision.stopAt)}）",
                )
                // 不能在同一帧里 cancel 完立刻 start：旧协程的 finally 会在新窗口起来后
                // 清空 activeServiceMode / stopSelf，反杀刚拉起的窗口（#342 H2）。
                restartCourseWindow(week = decision.week, stopAt = decision.stopAt)
            }
        }
    }

    /**
     * 心跳停滞时干净地重启窗口值守（#342 H2）。
     *
     * 顺序是硬的：
     *  1. 先把代际 +1 —— 旧协调协程的 `finally` 据此知道自己是过期的一代；
     *  2. 取消旧协程并**等它真正收口**（`runWindow` 的 NonCancellable 收尾要关会话、
     *     销毁 WebView；不等它跑完就拉起新窗口，会让旧协程的 `probe.destroy()` 打到新窗口）；
     *  3. 收口后（或等待超时后）再重新入队一条窗口命令。
     *
     * 旧协程若卡在不可取消段、等待超时，照常入队即可：它收口时代际已过期，
     * 不会复位新窗口状态或 `stopSelf`，两者不会互相清除。
     */
    private suspend fun restartCourseWindow(week: Int, stopAt: LocalDateTime) {
        val old = coordinatorJob
        if (old != null && old.isActive) {
            coordinatorGeneration += 1
            old.cancel()
            val joined = withTimeoutOrNull(WINDOW_RESTART_CLOSE_TIMEOUT_MS) { old.join() }
            if (joined == null) {
                Log.w(TAG, "旧窗口协程在 ${WINDOW_RESTART_CLOSE_TIMEOUT_MS}ms 内未收口，仍入队新窗口（其收口不会 stopSelf）")
            }
        }
        try {
            start(
                this,
                MODE_COURSE_WINDOW,
                week = week,
                stopAtIso = stopAt.toString(),
            )
        } catch (e: Exception) {
            // 入队失败不能再让服务停在一个「有前台通知、却没有协调协程」的悬空态。
            Log.e(TAG, "重启窗口失败：${e.javaClass.simpleName}")
            RecentRunLogStore.append(this, "重启窗口失败：${e.javaClass.simpleName}")
            recordLedger {
                RuntimeLedgerRecorder.onServiceStartRefused(
                    store = it,
                    mode = MODE_COURSE_WINDOW,
                    reason = e.javaClass.simpleName,
                    nowEpochMillis = System.currentTimeMillis(),
                )
            }
            stopSelfCleanly()
        }
    }

    /** 窗口看门狗闹钟触发：若仍在可签时段内且窗口已停止/心跳超时，则拉起恢复；出窗则取消看门狗（#342）。 */
    private suspend fun runWindowWatchdog(command: ServiceCommand) {
        val config = try {
            stateStore.loadConfig()
        } catch (e: CorruptionException) {
            return reportCorruption("窗口看门狗（读配置）", e)
        }
        val now = clock.currentLocalDateTime()
        val snapshot = loadActiveSnapshotForWindow(config, now, notifyOnExpired = false)
        val ledger = try {
            stateStore.loadDutyRuntime()
        } catch (_: CorruptionException) {
            null
        }
        val decision = ServiceRuntimeLogic.evaluateWindowWatchdog(
            dutyEnabled = config.dutyEnabled,
            snapshot = snapshot,
            now = now,
            nowEpochMillis = System.currentTimeMillis(),
            pollIntervalMillis = config.pollIntervalMillis,
            windowRuntime = ledger?.windowRuntime ?: edu.swun.aci.app.data.WindowRuntimeState(),
            isServiceLiveInProcess = isRunningInProcess,
            activeServiceMode = activeServiceMode,
        )
        when (decision) {
            is ServiceRuntimeLogic.WatchdogDecision.CancelAndStop -> {
                ScheduleAlarmPlanner.cancelWindowWatchdog(this)
                RecentRunLogStore.append(this, "窗口看门狗收口：${decision.reason}")
            }
            is ServiceRuntimeLogic.WatchdogDecision.KeepAliveAndReschedule -> {
                ScheduleAlarmPlanner.scheduleWindowWatchdog(
                    context = this,
                    week = decision.week,
                    stopAt = decision.stopAt,
                    now = now,
                    zoneId = ZoneId.systemDefault(),
                )
            }
            is ServiceRuntimeLogic.WatchdogDecision.RestartWindow -> {
                ScheduleAlarmPlanner.scheduleWindowWatchdog(
                    context = this,
                    week = decision.week,
                    stopAt = decision.stopAt,
                    now = now,
                    zoneId = ZoneId.systemDefault(),
                )
                RecentRunLogStore.append(
                    this,
                    "窗口看门狗检测到值守中断，自动拉起恢复（收口 ${ClockText.hhmm(decision.stopAt)}）",
                )
                runCourseWindow(
                    command.copy(
                        mode = MODE_COURSE_WINDOW,
                        week = decision.week,
                        stopAtIso = decision.stopAt.toString(),
                    ),
                )
            }
        }
    }

    /** 辅助命令（探活 / 自动重登）结束后，若人已在可签时段内且窗口未在跑，直接拉起（#342）。 */
    private suspend fun resumeActiveWindowIfNeeded(sourceLabel: String) {
        val config = try {
            stateStore.loadConfig()
        } catch (_: CorruptionException) {
            return
        }
        val now = clock.currentLocalDateTime()
        val snapshot = loadActiveSnapshotForWindow(config, now, notifyOnExpired = false) ?: return
        val span = ServiceRuntimeLogic.findActiveWindowToResumeAfterAuxiliaryRun(
            dutyEnabled = config.dutyEnabled,
            snapshot = snapshot,
            now = now,
            isCourseWindowRunning = activeServiceMode == MODE_COURSE_WINDOW,
            hasQueuedCourseWindow = commands.any { it.mode == MODE_COURSE_WINDOW },
        ) ?: return
        RecentRunLogStore.append(
            this,
            sourceLabel + "完成后仍在签到时间内，自动开始签到（结束 " + ClockText.hhmm(span.stopAt) + "）",
        )
        try {
            start(
                this,
                MODE_COURSE_WINDOW,
                week = snapshot.week,
                stopAtIso = span.stopAt.toString(),
            )
        } catch (e: Exception) {
            recordLedger {
                RuntimeLedgerRecorder.onServiceStartRefused(
                    store = it,
                    mode = MODE_COURSE_WINDOW,
                    reason = e.javaClass.simpleName,
                    nowEpochMillis = System.currentTimeMillis(),
                )
            }
        }
    }

    private suspend fun runCourseWindow(command: ServiceCommand) {
        val config = try {
            stateStore.loadConfig()
        } catch (e: CorruptionException) {
            return reportCorruption("课表窗口值守（读配置）", e)
        }
        if (ServiceRuntimeLogic.shouldSkipForDisabledAutoDuty(
                config.dutyEnabled, command.manual, ServiceRuntimeLogic.ServiceMode.COURSE_WINDOW,
            )
        ) {
            ScheduleAlarmPlanner.cancelAllScheduleAlarms(this)
            RecentRunLogStore.append(this, "自动值守已关闭，忽略窗口定时唤醒")
            return
        }
        startInForeground("课表窗口：正在读取当日排期…")
        val now = clock.currentLocalDateTime()
        val snapshot = loadActiveSnapshotForWindow(config, now, notifyOnExpired = true)

        val plan = ServiceRuntimeLogic.resolveWindowStartParams(
            extraWeek = command.week,
            extraStopAtIso = command.stopAtIso,
            snapshot = snapshot,
            now = now,
        )
        when (plan) {
            is WindowStartPlan.Unavailable -> {
                Log.i(TAG, "跳过值守：${plan.reason}")
                RecentRunLogStore.append(this, "跳过值守：${plan.reason}")
                return
            }
            is WindowStartPlan.Ready -> runWindow(plan, manual = command.manual)
        }
    }

    /**
     * 进入一个可签时段值守到收口。
     *
     * 宿主只做三件平台事：读配置、建 `WindowDuty`、在会话返回后释放 WebView。
     * 预热心跳、轮询循环、退出判定、续锁与收口顺序都由 [windowSession] 里的 module 执行，
     * 所以这里不再有 `duty.close()`、`delay` 循环或账本写入。
     *
     * 「先收口、后销毁」不变：`windowSession.run(...)` 在自己的 `NonCancellable` 路径里
     * 调完 `duty.close()` 才返回，本函数的 `finally` 才 `probe.destroy()`。
     */
    private suspend fun runWindow(plan: WindowStartPlan.Ready, manual: Boolean = false) {
        val config = try {
            stateStore.loadConfig()
        } catch (e: CorruptionException) {
            return reportCorruption("课表窗口（读配置）", e)
        }

        notifier.publishNotifyContext(reset = true)
        val duty = try {
            orchestrator.beginWindow(plan.week, plan.courses, manual = manual)
        } catch (e: IllegalArgumentException) {
            // 理论上到不了这里（周次已由 resolveWindowStartParams 挡住），
            // 但真到了也必须是可读的原因，而不是一条崩溃栈。
            Log.e(TAG, "进入窗口失败：${e.message}")
            RecentRunLogStore.append(this, "进入窗口失败：${e.message}")
            return
        }

        if (config.dutyEnabled) {
            ScheduleAlarmPlanner.scheduleWindowWatchdog(
                context = this,
                week = plan.week,
                stopAt = plan.stopAt,
                now = clock.currentLocalDateTime(),
                zoneId = ZoneId.systemDefault(),
            )
        }
        var normalWindowExit = false
        try {
            val result: WindowSessionResult = windowSession.run(plan, duty, config, manual)
            normalWindowExit = true
            // 与旧 runWindow 一致：提前收口在 logcat 留一行，屏内日志已由会话写过。
            if (result.haltReason != null) {
                Log.w(TAG, "窗口提前收口：${result.haltReason}")
            }
        } finally {
            if (normalWindowExit || !clock.currentLocalDateTime().isBefore(plan.stopAt)) {
                ScheduleAlarmPlanner.cancelWindowWatchdog(this)
            }
            // 于是「早间同步 + 三个连续课时」排队时 WebView 会跨窗口常驻 3~4 小时，
            // 低端机上直接被系统连渲染器一起回收。
            // 现在销毁是安全的：AndroidPageTransport.ensureCreated() 会在下一条命令
            // 真正需要时按需重建并重新预热（瑞数握手随之重来，那是必要代价）。
            // NonCancellable：服务被取消时也必须在会话收口之后销毁。
            withContext(NonCancellable) {
                withContext(Dispatchers.Main) { probe.destroy() }
            }
        }
    }

    private fun postMorningCatalog(
        snapshot: edu.swun.aci.signer.DailyScheduleSnapshot,
        nextSync: String,
        pendingRooms: List<String>,
    ) {
        val guard = DigestPosts.guardStarted(snapshot.todayCourses)
        if (guard != null) {
            NotificationDispatcher.post(this, "info_guard_started", guard.vars())
        } else {
            DigestPosts.scheduleSynced(snapshot.week, snapshot.spans.size, nextSync)?.let { facts ->
                NotificationDispatcher.post(this, "info_schedule_synced", facts.vars())
            }
        }
        for ((id, facts) in RoomTodoPosts.posts(pendingRooms, snapshot.todayCourses)) {
            NotificationDispatcher.post(this, id, facts.vars())
        }
        PermissionGap.missing(
            notificationsGranted = NotificationHelper.hasPostNotificationPermission(this),
            exactAlarmGranted = ProbeScheduler.canScheduleExactAlarms(this),
            batteryWhitelist = isBatteryWhitelist(),
        )?.let { facts ->
            NotificationDispatcher.post(this, "advice_permissions", facts.vars())
        }
    }

    private fun isBatteryWhitelist(): Boolean {
        val power = getSystemService(POWER_SERVICE) as? android.os.PowerManager
        return power?.isIgnoringBatteryOptimizations(packageName) == true
    }

    /**
     * 本地状态损坏的统一出口：大声告警 + 留痕，绝不静默降级成「今天没课」。
     *
     * 具体处置收在 [RuntimeNotifications]（三个壳层共用一份），这里只传「在哪一步坏掉」。
     * 为什么必须共用：BootReceiver 那份曾经绕过 `ensureChannels` 并共用 1003 通知 ID，
     * 于是首装未开过 App 时这条唯一的告警会被系统直接丢弃。
     */
    private fun reportCorruption(where: String, error: CorruptionException) {
        RuntimeNotifications.reportCorruption(
            context = this,
            where = where,
            error = error,
            title = "本地状态损坏，值守中止",
        )
    }

    /**
     * 凭据读不出来时的统一出口。
     *
     * `Absent` 与 `Corrupt` 的处置**必须不同**（CODING_STANDARDS 第 2 / 3 条）：
     *  - 没存过 -> 提示去保存，什么都不删；
     *  - 读不出来（换机 / Keystore 主密钥失效）-> **高优告警 + 清掉废密文**，
     *    绝不伪装成「服务端拒绝了你的密码」。
     *
     * 返回 null = 可以继续（[CredentialLoad.Present]）。
     */
    private suspend fun handleCredentialLoad(load: CredentialLoad): HealthResult? = when (load) {
        is CredentialLoad.Present -> null
        is CredentialLoad.Absent -> {
            recordReloginBlocker("还没有保存账号密码", "no_credential")
            alert(
                "还没有保存账号密码",
                "自动重新登录需要本机保存一份账号密码。请打开应用填写并点「加密保存」。",
            )
            HealthResult(HealthState.SESSION_EXPIRED, "还没有保存账号密码")
        }
        is CredentialLoad.Corrupt -> {
            // 密文解不开是**唯一**仍然清凭据的场景：重试一万次结果一样，留着只会一直弹告警。
            // 但**不**设置任何熔断标志：用户重存一份就能立刻恢复。
            vault.clear()
            recordReloginBlocker("本机保存的账号密码用不了了，请重新保存", "credential_corrupt")
            alert(
                "本机保存的账号密码用不了了，请重新保存",
                "本机保存的账号密码读不出来（${load.reason}），已经清掉这份用不了的信息。"
                    + "这不是密码错误，请重新保存一次。",
            )
            HealthResult(HealthState.SESSION_EXPIRED, "本机保存的账号密码用不了了，请重新保存")
        }
    }

    /**
     * 自动重登结果的统一出口。
     *
     * 2026-11-30 / #91 起 Android 侧**不再**在被拒 / 页契约破裂时清凭据或持久化停用
     * 自动重登：一次超时、一次验证码都不该让用户接下来一整天没有值守，而他看不出
     * 「密码其实是对的」。这里只做两件事：落一条可解释的阻塞项 + 发一条说清
     * 「凭据已保留、本轮只提交了 1 次」的告警。
     *
     * 仍然清密文的只有 CREDENTIAL_CORRUPT（密文本身解不开，重试一万次结果一样），
     * 且**不**设置任何熔断标志 —— 用户重存一份就能立刻恢复。
     *
     * 成功分支必须做**落地重试**（warmUpPostReloginAndProbe）：CAS 刚跳回教务域时
     * 既可能遇瑞数二次刷新，也可能换票还没完成，单次 probe 会把这种正常过渡
     * 报成异常。
     */
    private suspend fun reportRelogin(result: ReloginResult): HealthResult {
        val outcome = reportReloginOutcome(result)
        // 只有 CAS 那一步真的成功了才值得复探：失败分支各自已经给过处置。
        if (result.ok) return finishReloginVerification()
        return outcome
    }

    /** 自动重登结果按类别分流；成功时不复探（由 [reportRelogin] 统一接管）。 */
    private suspend fun reportReloginOutcome(result: ReloginResult): HealthResult = when {
        result.outcome.isCircuitBreaker -> {
            recordReloginBlocker(
                detail = result.detail,
                reason = result.outcome.toSessionLossReason().wire,
            )
            alert(
                "自动重新登录没完成：本机保存的账号密码还在",
                result.detail + "\n这次只尝试了 1 次登录，已经停下；" +
                    "请打开登录页手动登录一次（可能需要滑块或验证码）。",
            )
            HealthResult(HealthState.SESSION_EXPIRED, result.detail)
        }
        result.outcome == ReloginOutcome.COOKIE_RESIDUAL -> {
            recordReloginBlocker(result.detail, result.outcome.toSessionLossReason().wire)
            alert("旧登录信息没有清干净", result.detail)
            HealthResult(HealthState.API_ERROR, result.detail)
        }
        result.outcome == ReloginOutcome.CREDENTIAL_CORRUPT -> {
            withContext(Dispatchers.IO) { vault.clear() }
            recordReloginBlocker(result.detail, result.outcome.toSessionLossReason().wire)
            alert("本机保存的账号密码用不了了，请重新保存", result.detail)
            HealthResult(HealthState.SESSION_EXPIRED, result.detail)
        }
        result.outcome == ReloginOutcome.NO_CREDENTIAL -> {
            recordReloginBlocker(result.detail, result.outcome.toSessionLossReason().wire)
            alert("还没有保存账号密码", result.detail)
            HealthResult(HealthState.SESSION_EXPIRED, result.detail)
        }
        !result.ok -> {
            recordReloginBlocker(result.detail, result.outcome.toSessionLossReason().wire)
            alert("自动重新登录没成功", result.detail)
            HealthResult(HealthState.API_ERROR, result.detail)
        }
        else -> HealthResult(HealthState.OK, result.detail)
    }

    /**
     * 自动重登动作完成后的复探。
     *
     * CAS 跳回教务域后，既可能遇瑞数二次刷新，也可能前端会话初始化晚于首次加载。
     * 复探走 warmUpPostReloginAndProbe，在零追加 CAS 提交的前提下按同上下文重载并等落地。
     *
     * 复探成功 = 会话真的回来了：这是**唯一**清除会话 / 瑞数 / 凭据类阻塞项的时机
     * （清除动作统一收在 RuntimeLedgerRecorder.onJwcLoginCompleted，没有第二条路径）。
     */
    private suspend fun finishReloginVerification(): HealthResult {
        val report = probe.warmUpPostReloginAndProbe()
        val verify = report.result
        RecentRunLogStore.append(
            this,
            "自动重登后复探 ${verify.state.wire}" + if (verify.detail.isBlank()) "" else " · " + verify.detail,
        )
        report.schedule?.let { schedule ->
            Log.i(TAG, "自动重登后课表探针：${schedule.state.wire} ${schedule.line}")
            RecentRunLogStore.append(this, "自动重登后 · " + schedule.line)
        }
        if (verify.state == HealthState.OK) {
            recordLedger { RuntimeLedgerRecorder.onJwcLoginCompleted(it) }
            val posted = NotificationDispatcher.post(
                context = this,
                id = "info_relogin_ok",
                vars = NotifyFacts().vars(),
            )
            if (!posted) {
                alert("自动重新登录成功", "已经完成一次自动重新登录，检查正常。")
            }
        } else {
            alert(
                "自动重新登录后检查异常",
                "已经尝试自动重新登录，但检查没有恢复：${verify.detail}",
            )
        }
        return verify
    }

    /**
     * 账本写入的统一包装：**绝不**让账本故障升级成值守故障。
     *
     * 为什么就在当前协程里挂起写完，而不是再 launch 一条：调用点已经在协程里，而且下一个
     * 判定可能立刻就要读这份账本（心跳就是这么用的）。另起一条协程会让写入乱序。
     *
     * 为什么捕获而不抛：账本只服务展示与判定，写不进去最坏的结果是界面显示旧值，
     * 而抛出去会中断整轮值守 —— 那是「为了报告状态而放弃值守」。
     */
    private suspend fun recordLedger(block: suspend (DataStoreStateStore) -> Unit) {
        try {
            block(stateStore)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.w(TAG, "写运行时账本失败：" + e.javaClass.simpleName)
        }
    }

    /**
     * 定时值守期间总开关还是否开着。
     *
     * 读失败（配置损坏）时按**关闭**处理：拿坏配置继续替用户提交签到，代价比停下来大。
     * 损坏本身会有别的出口大声告警，这里不需要再喊一次。
     */
    private suspend fun isAutoDutyStillEnabled(): Boolean = try {
        stateStore.loadConfig().dutyEnabled
    } catch (e: CorruptionException) {
        false
    }

    /**
     * 重读失败事实并刷新合并通知（#224）。
     *
     * 读不到就跳过：通知是展示层，不能因为存储读失败把异常带回值守控制流。
     * 前台 / 后台由 `AppForegroundState` 决定，这里只搬事实。
     */
    private suspend fun refreshSignFailureNotification() {
        try {
            val now = clock.nowEpochMillis()
            // #225：后台每轮也把到点的 OPEN 记录落成 EXPIRED，通知计数才能跟着收口。
            val failures = stateStore.loadSignFailuresExpiringOverdue(
                clock.currentLocalDateTime().toLocalDate(),
                now,
            )
            notifier.updateSignFailureNotification(failures, now)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 通知刷新失败不影响本轮值守。
        }
    }

    // 通知 / 锁

    /**
     * 常驻条的唯一写入口：首次走 `startForeground`，之后一律 `notify` 同 ID 覆盖。
     *
     * 为什么只有这一处：ColorOS / MIUI 会对「后台反复进前台」做限制，真机反馈的
     * 「切出软件界面后探活通知不再更新」正是它 —— 服务还活着、轮次还在推进，而通知
     * 冻在第 1 轮。`notify` 不受这个限制。
     */
    private fun showForegroundText(text: String) {
        if (foregroundStarted) {
            // 已在前台：只更新正文，绝不再调 startForeground（厂商 ROM 会限制）。
            NotificationHelper.updateForegroundProgress(this, TITLE_FG, text)
            return
        }
        val notification: Notification = NotificationHelper.buildForegroundNotification(
            this,
            TITLE_FG,
            text,
        )
        foregroundStarted = true
        // 三参数 startForeground 的 type 必须与清单里声明的类型一致，而且只有在
        // API 34+ 才有 SPECIAL_USE 这个值。在 API 26~33 上传入 0x40000000 会被系统
        // 判成「type 不是清单声明的子集」并抛 IllegalArgumentException —— 那是运行时崩溃，
        // 不是编译错误，本地看不见。所以按版本分支。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NotificationHelper.NOTIFICATION_ID_FG_SERVICE,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NotificationHelper.NOTIFICATION_ID_FG_SERVICE, notification)
        }
    }

    /**
     * 带 `HH:mm:ss` 时间戳的进度更新。
     *
     * 没有时间戳时，用户无法区分「在刷新」与「卡住了」，而这恰恰是他们在锁屏状态下
     * 唯一能看到的证据。时间戳只在**这一层**追加：`AndroidNotifier` 转交回来的
     * 常驻条正文已经由 `ForegroundStatusText.format` 拼好，不能再盖一个时间。
     */
    private fun startInForeground(text: String) {
        val stamped = text + " · " + ClockText.format(System.currentTimeMillis(), timezoneOffsetMillis())
        showForegroundText(stamped)
    }

    /** 高优告警：需要人立刻知道（熔断、损坏、未清干净）。 */
    private fun alert(title: String, body: String) {
        NotificationHelper.notify(
            this,
            NotificationHelper.CHANNEL_SIGN_RESULT_ALERT,
            NotificationHelper.NOTIFICATION_ID_ALERT,
            title,
            body,
        )
    }

    /**
     * 过程态摘要不再占独立通知：原地刷新同一条静默常驻状态条。
     * 保留函数名，避免调用点各自改写渠道与 ID。
     */
    @Suppress("unused")
    private fun notifyScheduleSummary(title: String, body: String) {
        NotificationHelper.updateForegroundProgress(this, TITLE_FG, RedactedSummary.scrub(title + " · " + body))
    }

    /** 当前时区偏移（毫秒）。格式化在 :core-signer 的纯函数里，取时区留在这一层。 */
    private fun timezoneOffsetMillis(): Int =
        java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis())

    /**
     * 拿唤醒锁。[timeoutMillis] 由纯函数算好（窗口长度 + 余量，夹在 10~180 分钟）。
     *
     * 三条硬约束，各对应一个真实故障：
     *  1. **绝不** `if (isHeld) return`：`onStartCommand` 已按 10 分钟默认值拿过锁，
     *     窗口命令要求的 40~180 分钟会被这一句直接吞掉，10 分钟后锁过期、
     *     锁屏下 `delay` 不再保证唤醒 = 整节课漏值守（评审 BLOCKER）。
     *  2. 到期时刻用**单调时钟**记录，判据由纯函数
     *     [ServiceRuntimeLogic.shouldExtendWakeLock] 给出（可 JVM 单测）。
     *  3. 非引用计数：重复 `acquire(timeout)` 只是重新计时并延后到期，不需要配对 release。
     */
    private fun acquireWakeLock(timeoutMillis: Long = WAKE_LOCK_TIMEOUT_MS) {
        val manager = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val nowElapsed = SystemClock.elapsedRealtime()
        val candidateExpiresAt = nowElapsed + timeoutMillis.coerceAtLeast(1L)
        val existing = wakeLock
        val held = existing?.isHeld == true
        if (!ServiceRuntimeLogic.shouldExtendWakeLock(held, wakeLockExpiresAtElapsedRealtimeMs, candidateExpiresAt)) {
            // 已经是同一个（或更晚的）到期时刻：再 acquire 只是重复动作。
            return
        }
        val lock = existing ?: manager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            PlatformContracts.WAKE_LOCK_TAG,
        ).apply {
            setReferenceCounted(false)
            wakeLock = this
        }
        try {
            // 非引用计数的 acquire(timeout) 以**新的超时**重新计时：这就是长窗口续期。
            lock.acquire(timeoutMillis.coerceAtLeast(1L))
            wakeLockExpiresAtElapsedRealtimeMs = candidateExpiresAt
        } catch (e: Exception) {
            // SecurityException（WAKE_LOCK 权限被撤）/ 系统拒绝：锁没拿到必须喊一声，
            // 否则后面「窗口内 delay 不醒」会被归因成网络或 ROM 省电。
            Log.w(TAG, "获取唤醒锁失败：${e.javaClass.simpleName}")
            RecentRunLogStore.append(this, "获取唤醒锁失败：${e.javaClass.simpleName}（锁屏后可能不被唤醒）")
        }
    }

    /** 停服务时把离屏 WebView 一起释放：它是本进程最贵的一坨内存。 */
    private fun stopSelfCleanly() {
        RecentRunLogStore.append(this, "值守结束，释放离屏 WebView")
        probe.destroy()
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        foregroundStarted = false
        stopSelf()
    }

    /**
     * 前台服务超时（Android 15 对 specialUse 也可能有累计时长限制）。
     *
     * 系统给的时间已经用完了：继续跑会被判成异常，所以直接主动收口。
     * 必须先把队列清空 —— 否则协调协程的 `finally` 还会再叫一次 stop。
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "前台服务超时（startId=" + startId + ", type=" + fgsType + "）：主动收口")
        try {
            commands.clear()
            refreshQueuedScheduledFlag()
            runningMode = null
            runningJob = null
            val job = coordinatorJob
            coordinatorJob = null
            if (job != null && job.isActive) {
                // 取消后由它自己的 finally 收口：那里已经做了 release / stopSelf，
                // 这里再叫一遍会重复释放 WebView 并多写一条日志。
                job.cancel()
            } else {
                stopSelfCleanly()
            }
        } catch (e: Exception) {
            Log.w(TAG, "超时收口失败：" + e.javaClass.simpleName)
        }
    }

    /**
     * 释放唤醒锁。**幂等**，可以被 `finally` 与 [onDestroy] 各调一次。
     *
     * 为什么 onDestroy 也要调：协程的 `finally` 只在协程正常结束时走。服务被系统
     * 直接 kill、或 `stopSelf` 与协程取消同时发生时，`onDestroy` 是唯一会跑到的
     * 地方 —— 那里不兜底，唤醒锁只能等超时，期间电池一直在被吃。
     */
    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (e: Exception) {
            Log.w(TAG, "释放唤醒锁失败：${e.javaClass.simpleName}")
        }
        wakeLock = null
        // 到期时刻必须一起清零：留着旧值会让下一次 acquire 误判成「已经覆盖了」。
        wakeLockExpiresAtElapsedRealtimeMs = 0L
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val current = runningCommand
        val isCourseWindow = activeServiceMode == MODE_COURSE_WINDOW || current?.mode == MODE_COURSE_WINDOW
        if (isCourseWindow && current != null) {
            val stopAt = current.stopAtIso?.let { runCatching { java.time.LocalDateTime.parse(it) }.getOrNull() }
            val now = clock.currentLocalDateTime()
            if (stopAt != null && now.isBefore(stopAt)) {
                ScheduleAlarmPlanner.scheduleWindowWatchdog(
                    context = this,
                    week = current.week,
                    stopAt = stopAt,
                    now = now,
                    zoneId = ZoneId.systemDefault(),
                    intervalMinutes = 1L,
                )
            }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        isRunningInProcess = false
        activeServiceMode = null
        hasQueuedScheduledCommands = false
        hasQueuedLateClockInCommands = false
        serviceJob.cancel()
        scope.cancel()
        probe.destroy()
        releaseWakeLock()
        super.onDestroy()
    }

    /**
     * 「本次运行最多恢复一次」的预算。
     *
     * 为什么需要一个显式的计数器而不是靠流程保证：自动重登的入口现在有两个
     * （探活遇 SESSION_EXPIRED、用户手动点按钮），将来还会有第三个。
     * 把它做成一个能拒绝第二次的对象，比在每个入口写一遍「只跑一次」可靠。
     */
    private class RecoveryBudget(private val limit: Int = 1) {
        private var used = 0

        fun tryConsume(): Boolean {
            if (used >= limit) return false
            used++
            return true
        }
    }

    companion object {
        const val TAG = "ProbeForegroundService"

        /**
         * 进程内是否有一个本服务的实例在跑。
         *
         * 为什么是 `@Volatile` 的伴生变量而不是静态布尔：DutyStatus 判定要回答
         * 「服务还活着吗」，而进程被杀时这个值会随进程一起消失 —— 那正是我们想要的语义。
         * 心跳兜的是「进程活着但协程卡死」，两者互补。
         */
        @Volatile
        var isRunningInProcess: Boolean = false
            private set

        private val activeServiceModeState = MutableStateFlow<String?>(null)

        /** 正在执行的命令 mode 实时流；首页与晚打卡详情订阅后立即反映轮询启停。 */
        val activeServiceModeFlow: StateFlow<String?> = activeServiceModeState.asStateFlow()

        /** 正在执行的命令 mode；null = 空闲。供界面显示「现在在跑什么」。 */
        var activeServiceMode: String?
            get() = activeServiceModeState.value
            private set(value) {
                activeServiceModeState.value = value
            }

        /**
         * 队列里是否还有**定时**命令在等（早间同步 / 课表窗口）。
         *
         * 关闭总开关时必须知道「还有没有东西要停」：只判 [isRunningInProcess] 不够 ——
         * 服务可能刚被闹钟拉起、命令还排在队列里没开始执行（#91 / D1）。
         */
        @Volatile
        var hasQueuedScheduledCommands: Boolean = false
            private set

        /**
         * 队列里是否还有晚打卡命令在等。
         *
         * 关闭晚打卡开关时只看它：课堂值守跑着的时候也不能误发课堂的停止 Intent，
         * 反过来也一样（见 [stopLateClockIn]）。
         */
        @Volatile
        var hasQueuedLateClockInCommands: Boolean = false
            private set


        /** 「立即停止晚打卡轮询」的动作。它只停晚打卡，**不**碰课堂值守。 */
        const val ACTION_STOP_LATE_CLOCK_IN = "edu.swun.aci.app.action.STOP_LATE_CLOCK_IN"


        /** 「立即停止定时值守」的动作。它只停定时唤醒，**不**碰手动测试。 */
        const val ACTION_STOP_SCHEDULED_DUTY = "edu.swun.aci.app.action.STOP_SCHEDULED_DUTY"

        /**
         * 由 [RuntimeNotifications.disableAutoDutyScheduling] 调用：立刻停下正在跑的定时值守。
         *
         * 为什么走 startService 而不是直接调实例方法：调用点（开机接收器 / Worker /
         * 界面）拿不到服务实例；而服务可能压根没在跑 —— 那种情况下这条 Intent 的
         * 唯一作用就是让系统把服务拉起来、再在 [onStartCommand] 里立即收口。
         * 失败（系统限制后台启动）只记日志：闹钟与 WorkManager 已经撤了，没有后续动作。
         */
        fun stopScheduledDuty(context: Context) {
            // 没有在跑的服务、也没有排队的定时命令：这条 Intent 唯一的作用就是把服务
            // 拉起来再自停，还会闪一条常驻通知。关闭态下它什么都不该做（#91 / D1）。
            if (!ServiceRuntimeLogic.shouldSendStopServiceIntent(
                    isRunningInProcess = isRunningInProcess,
                    hasQueuedScheduledCommands = hasQueuedScheduledCommands,
                )
            ) {
                return
            }
            val intent = Intent(context.applicationContext, ProbeForegroundService::class.java)
                .setAction(ACTION_STOP_SCHEDULED_DUTY)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.applicationContext.startForegroundService(intent)
                } else {
                    context.applicationContext.startService(intent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "通知服务停止定时值守失败：" + e.javaClass.simpleName)
            }
        }

        /**
         * 由晚打卡开关关闭时调用：立刻停下正在跑或排队的晚打卡轮询。
         *
         * 判据只看晚打卡自己（[isRunningInProcess] + [activeServiceMode] +
         * [hasQueuedLateClockInCommands]）：课堂值守跑着的时候不能把它一起停掉。
         */
        fun stopLateClockIn(context: Context) {
            val runningLate = isRunningInProcess && activeServiceMode == MODE_LATE_CLOCK_IN
            if (!runningLate && !hasQueuedLateClockInCommands) {
                return
            }
            val intent = Intent(context.applicationContext, ProbeForegroundService::class.java)
                .setAction(ACTION_STOP_LATE_CLOCK_IN)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.applicationContext.startForegroundService(intent)
                } else {
                    context.applicationContext.startService(intent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "通知服务停止晚打卡轮询失败：" + e.javaClass.simpleName)
            }
        }

        /**
         * 常驻通知的标题：更新与首次创建必须是同一个，否则用户会看到两条。
         * 显示名只从 [AppIdentity.DISPLAY_NAME] 来，不在这里另写一份字面量。
         */
        internal const val TITLE_FG = AppIdentity.DISPLAY_NAME + " · 自动值守中"
        const val EXTRA_MODE = "extra_mode"
        /** 界面主动发起的手动测试标记：自动值守关闭时只有带它的命令仍允许运行。 */
        const val EXTRA_MANUAL = "extra_manual"
        const val MODE_PROBE = "probe"
        const val MODE_RELOGIN = "relogin"

        /** Slice 2 的两条排程命令：由精确闹钟驱动，**永不丢弃**。 */
        const val MODE_MORNING_SYNC: String = ScheduleAlarmPlanner.MODE_MORNING_SYNC
        const val MODE_COURSE_WINDOW: String = ScheduleAlarmPlanner.MODE_COURSE_WINDOW

        /** 晚打卡：与课堂窗口并列的独立命令。 */
        const val MODE_LATE_CLOCK_IN: String =
            edu.swun.aci.app.clockin.LateCheckInAlarmPlanner.MODE_LATE_CLOCK_IN

        /** 图书馆座位 18:00 自动预约：独立命令，不受课堂总开关控制。 */
        const val MODE_SEAT_BOOKING: String =
            edu.swun.aci.app.seat.SeatAlarmPlanner.MODE_SEAT_BOOKING

        /** 图书馆座位到点任务（签到 / 签退）：独立命令，不复用预约排队。 */
        const val MODE_SEAT_ATTENDANCE: String =
            edu.swun.aci.app.seat.SeatAlarmPlanner.MODE_SEAT_ATTENDANCE

        /** 探活轮次的唤醒锁上限（4 轮 × 15 秒远小于它，只是兜底）。 */
        private const val WAKE_LOCK_TIMEOUT_MS = 10 * 60_000L

        /** 座位预约一轮（最多 3 分钟查询重试 + 最多 4 段提交）的唤醒锁上限。 */
        private const val SEAT_WAKE_LOCK_TIMEOUT_MS = 8 * 60_000L

        /** 座位到点任务（单次签到 / 签退推进）的唤醒锁上限。 */
        private const val SEAT_ATTENDANCE_WAKE_LOCK_TIMEOUT_MS = 3 * 60_000L

        /**
         * 窗口重启时等旧协程收口的上限（#342 H2）。
         *
         * 旧收口要关会话、销毁 WebView，正常远小于它；超时只说明旧协程卡在不可取消段，
         * 此时照常入队新窗口（旧协程收口时代际已过期，不会再 stopSelf）。
         */
        private const val WINDOW_RESTART_CLOSE_TIMEOUT_MS = 15_000L

        /**
         * 由闹钟接收器调用。始终走 `startForegroundService`（Android 8+）。
         *
         * 保持 Slice 0 的三参形态（`start(context, mode)`）向后兼容，新增的三个参数
         * 都有默认值 —— 老调用点一行都不用改，新调用点按需带上窗口上下文。
         */
        fun start(
            context: Context,
            mode: String = MODE_PROBE,
            week: Int = 0,
            windowIndex: Int = -1,
            stopAtIso: String? = null,
            manual: Boolean = false,
        ) {
            val intent = Intent(context, ProbeForegroundService::class.java)
                .putExtra(EXTRA_MODE, mode)
                .putExtra(ScheduleAlarmPlanner.EXTRA_WEEK, week)
                .putExtra(ScheduleAlarmPlanner.EXTRA_WINDOW_INDEX, windowIndex)
                .putExtra(EXTRA_MANUAL, manual)
            if (stopAtIso != null) {
                intent.putExtra(ScheduleAlarmPlanner.EXTRA_WINDOW_STOP_AT_ISO, stopAtIso)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
