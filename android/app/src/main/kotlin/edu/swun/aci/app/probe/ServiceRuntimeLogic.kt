package edu.swun.aci.app.probe

import edu.swun.aci.app.data.WindowRuntimeState
import edu.swun.aci.app.notify.NotificationDeepLinks
import edu.swun.aci.clockin.LateCheckInSchedule
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.DailyScheduleSnapshot
import edu.swun.aci.signer.HealthState
import edu.swun.aci.signer.RoomRegistry
import edu.swun.aci.signer.WindowPolicy
import edu.swun.aci.signer.WindowSpan
import edu.swun.aci.signer.WindowStartPlan
import edu.swun.aci.signer.WindowTiming
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 壳层里**唯一允许存在的判断**：它们全是纯函数，因此能在 JVM 单测里覆盖边缘
 * （差 1 秒、跨零点、周次为 0、闹钟晚到），不需要 Robolectric 也不需要真机。
 *
 * 为什么这些不留在 [ProbeForegroundService] / [BootReceiver] 里：壳层（Service /
 * BroadcastReceiver / Worker）只该做事件转交与系统副作用落地。判断一旦写进壳层，
 * 就再也进不了单测 —— 而那正是「本地全绿、真机漏签」的来源。
 */
object ServiceRuntimeLogic {

    // 计时口径的唯一实现已搬到 :core-signer 的 [WindowTiming]（#213），这里保留同名
    // 委托包装：调用点、屏内文案与旧单测都不用改，也不会出现两份算术。

    /** 轮询下限：1 秒。 */
    const val MIN_POLL_DELAY_MILLIS: Long = WindowTiming.MIN_POLL_DELAY_MILLIS

    /** 预热准备期的心跳间隔（#153）。 */
    const val WARMUP_HEARTBEAT_MILLIS: Long = WindowTiming.WARMUP_HEARTBEAT_MILLIS

    /** 没有窗口收口时刻时的兜底值守时长（分钟）。 */
    const val FALLBACK_WINDOW_MINUTES: Long = 5L

    /** 唤醒锁在窗口结束后的余量。 */
    const val WAKE_LOCK_MARGIN_MILLIS: Long = WindowTiming.WAKE_LOCK_MARGIN_MILLIS

    /** 唤醒锁下限 10 分钟。 */
    const val MIN_WAKE_LOCK_MILLIS: Long = WindowTiming.MIN_WAKE_LOCK_MILLIS

    /** 唤醒锁上限 180 分钟。 */
    const val MAX_WAKE_LOCK_MILLIS: Long = WindowTiming.MAX_WAKE_LOCK_MILLIS

    /** 早间同步失败后允许 WorkManager 再重试的次数上限。 */
    const val MAX_MORNING_SYNC_RETRY_ATTEMPTS: Int = 2

    /**
     * 把闹钟 extras 与本地快照解析成一次窗口值守的启动参数。
     *
     * 三条规则，每一条都对应一个真实故障：
     *  1. 周次：闹钟 extra 优先（它由排程时的快照写入），否则回退到快照里的周次；
     *     仍然 `<= 0` 就显式跳过 —— **绝不**用 `beginWindow(0)` 去撞 `require`。
     *  2. 收口时刻：闹钟 extra 里带着 ISO 文本（排程时就知道），解析失败才回退到
     *     「今天尚未结束的最后一个时段」。选择最大的 `stopAt` 是有意的：拿不到确切
     *     收口时刻时宁可多轮询，也不能提前收工漏签后面的课。
     *  3. 收口时刻必须晚于 now，否则这节已经结束 —— 再跑只会空转并白占前台服务。
     */
    fun resolveWindowStartParams(
        extraWeek: Int,
        extraStopAtIso: String?,
        snapshot: DailyScheduleSnapshot?,
        now: LocalDateTime,
    ): WindowStartPlan {
        if (snapshot == null) {
            return WindowStartPlan.Unavailable("本地没有今日课表快照：无法确定值守窗口")
        }
        val effectiveWeek = if (extraWeek > 0) extraWeek else snapshot.week
        if (effectiveWeek <= 0) {
            return WindowStartPlan.Unavailable("课表周次非法（" + effectiveWeek + "）：跳过本次值守")
        }
        val parsed = extraStopAtIso?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
        // 没有闹钟带的收口时刻时，**先取此刻真正落在里面的那一段**（#150 Spec C3）：
        // 取 maxOf(stopAt) 会拿到当天最后一段，与首页正在展示的当前段不是同一段。
        val activeSpan = snapshot.spans.firstOrNull {
            !now.isBefore(it.wakeAt) && now.isBefore(it.stopAt)
        }
        val plannedStop = parsed
            ?: activeSpan?.stopAt
            ?: snapshot.spans.filter { !now.isAfter(it.stopAt) }.maxOfOrNull { it.stopAt }
            ?: now.plusMinutes(FALLBACK_WINDOW_MINUTES)
        if (!plannedStop.isAfter(now)) {
            return WindowStartPlan.Unavailable("签到时间已结束")
        }
        // 找回这一段自己的计划起点与确定性标识：账本靠 spanKey 认「是不是同一段」。
        val span = snapshot.spans.firstOrNull { it.stopAt == plannedStop }
            ?: snapshot.spans.filter { !now.isBefore(it.wakeAt) && now.isBefore(it.stopAt) }.firstOrNull()
        return WindowStartPlan.Ready(
            week = effectiveWeek,
            courses = snapshot.todayCourses,
            stopAt = plannedStop,
            wakeAt = span?.wakeAt,
            spanKey = span?.spanKey,
        )
    }

    /** 这一段的正式轮询起点（#153），委托 [WindowTiming]。 */
    fun windowPollingStart(wakeAt: LocalDateTime?, wakeLeadMinutes: Int): LocalDateTime? =
        WindowTiming.windowPollingStart(wakeAt, wakeLeadMinutes)

    /** 预热期下一次心跳该等多久，委托 [WindowTiming]。 */
    fun warmUpHeartbeatDelayMillis(remainingWarmUpMillis: Long): Long =
        WindowTiming.warmUpHeartbeatDelayMillis(remainingWarmUpMillis)

    /** 合并窗口里此刻该写进账本的课程（#151 / #108），委托 [WindowTiming]。 */
    fun windowTargetCourse(
        courses: List<CourseScheduleItem>,
        now: LocalDateTime,
        policy: WindowPolicy = WindowPolicy.DEFAULT,
    ): CourseScheduleItem? = WindowTiming.windowTargetCourse(courses, now, policy)

    /**
     * 账本里 currentRoomName 该写什么（#152 之后，#205 起读唯一判定值），委托 [WindowTiming]。
     *
     * 语义见 [WindowTiming.resolveRoomName]：可签且非兜底用展示名，其余退回课表原文。
     */
    fun resolveRoomName(registry: RoomRegistry, jasmc: String?): String? =
        WindowTiming.resolveRoomName(registry, jasmc)

    /** 下一次轮询的间隔（含抖动与剩余时间夹取），委托 [WindowTiming]。 */
    fun computeJitteredPollDelayMillis(
        baseIntervalMillis: Long,
        jitterMillis: Long,
        randomUnit: Double,
        remainingWindowMillis: Long = Long.MAX_VALUE,
    ): Long = WindowTiming.computeJitteredPollDelayMillis(
        baseIntervalMillis = baseIntervalMillis,
        jitterMillis = jitterMillis,
        randomUnit = randomUnit,
        remainingWindowMillis = remainingWindowMillis,
    )

    /** 窗口值守需要的唤醒锁时长，委托 [WindowTiming]。 */
    fun wakeLockTimeoutMillis(now: LocalDateTime, stopAt: LocalDateTime): Long =
        WindowTiming.wakeLockTimeoutMillis(now, stopAt)

    /**
     * 一次 [ScheduleSyncResult] 失败时的**完整**告警正文。
     *
     * 里，写成 `a + if (ok) "x" else "y" + "尾句"` —— Kotlin 里 `+` 的优先级高于
     * if-else，`+ "尾句"` 只挂在 **else 分支**上。于是「早间同步排上了、窗口闹钟被拒」
     * 这条最常见的失败路径，正文里恰好丢掉了唯一可操作的指引。
     *
     * 现在两个分支共用同一条尾句，并由 JVM 单测把两种输入都钉住：
     * `morningSyncScheduled = false` 与 `morningSyncScheduled = true, failedWindowAlarms > 0`
     * 都必须包含「这些时段不会被唤醒，请允许「闹钟和提醒」…」。
     */
    fun formatScheduleFailureDetail(
        where: String,
        windowAlarmCount: Int,
        failedWindowAlarms: Int,
        morningSyncScheduled: Boolean,
    ): String {
        val morningText = if (morningSyncScheduled) {
            "早间同步已排定。"
        } else {
            "早间同步也没排上。"
        }
        return where + "：窗口闹钟 " + windowAlarmCount + " 条里有 " + failedWindowAlarms +
            " 条被系统拒绝，" + morningText +
            "这些时段不会被唤醒，请允许「闹钟和提醒」后回到应用手动同步一次。"
    }

    /**
     * 今天能拿到的排期来源，按**优先级**排好（#154）。
     *
     * 为什么必须是一个显式的 sealed 值：`null` 同时表示「还没同步」「缓存过期」
     * 「今天真没课」三件事，调用方只能猜。三种来源的处置完全不同 ——
     *  - [Live]：当日实时同步快照，最权威；
     *  - [Fallback]：整学期缓存派生（14 天 / 周次双护栏已过），可以照常排闹钟；
     *  - [Expired]：缓存越界，**必须停排 + 清窗口闹钟 + 提示联网同步**；
     *  - [Missing]：本地什么都没有，只能等一次联网同步。
     */
    sealed class SnapshotSource {

        /** 当日实时快照（或跨零点仍有效的昨日快照）。 */
        data class Live(val snapshot: DailyScheduleSnapshot) : SnapshotSource()

        /** 整学期缓存兜底派生的当日快照。 */
        data class Fallback(
            val snapshot: DailyScheduleSnapshot,
            val ageDays: Long,
            val rawWeek: Int,
        ) : SnapshotSource()

        /** 缓存过期：调用方必须停排、清窗口闹钟，并在首页诚实提示联网同步。 */
        data class Expired(
            val expiry: edu.swun.aci.signer.FallbackExpiry,
            val ageDays: Long,
            val rawWeek: Int,
            val maxWeek: Int,
        ) : SnapshotSource()

        /** 连整学期缓存都没有（首装 / 清过数据）。 */
        data object Missing : SnapshotSource()
    }

    /**
     * 快照优先级：**当日实时快照 -> 有效的整学期缓存兜底 -> 过期 / 缺失**。
     *
     * 跨零点仍然先看昨日快照是否还没收口：那是「实时事实」的延续，比推算的兜底更可信。
     * 兜底结果由 [edu.swun.aci.signer.SemesterFallbackPlanner.derive] 算好传进来 ——
     * 本函数只做**优先级判定**，不碰磁盘也不读时钟。
     */
    fun resolveSnapshotSource(
        todaySnapshot: DailyScheduleSnapshot?,
        yesterdaySnapshot: DailyScheduleSnapshot?,
        fallback: edu.swun.aci.signer.FallbackScheduleOutcome,
        now: LocalDateTime,
    ): SnapshotSource {
        val live = selectActiveSnapshot(todaySnapshot, yesterdaySnapshot, now)
        if (live != null) return SnapshotSource.Live(live)
        return when (fallback) {
            is edu.swun.aci.signer.FallbackScheduleOutcome.Valid -> SnapshotSource.Fallback(
                snapshot = fallback.snapshot,
                ageDays = fallback.ageDays,
                rawWeek = fallback.rawWeek,
            )
            is edu.swun.aci.signer.FallbackScheduleOutcome.Expired -> SnapshotSource.Expired(
                expiry = fallback.expiry,
                ageDays = fallback.ageDays,
                rawWeek = fallback.rawWeek,
                maxWeek = fallback.maxWeek,
            )
            edu.swun.aci.signer.FallbackScheduleOutcome.Missing -> SnapshotSource.Missing
        }
    }

    /**
     * 缓存过期时给用户看的**一句诚实的话**（首页横幅正文用）。
     *
     * 三种过期原因说法不同：年龄过了说「太久没联网」，周次过了说「学期已经结束」，
     * 两者同时过就说清「两条都越界」—— 用户据此决定「现在同步一次」还是「等开学」。
     */
    fun expiredCacheMessage(
        expiry: edu.swun.aci.signer.FallbackExpiry,
        ageDays: Long,
        rawWeek: Int,
        maxWeek: Int,
    ): String = when (expiry) {
        edu.swun.aci.signer.FallbackExpiry.AGE_EXCEEDED ->
            "本地课表已 " + ageDays + " 天没联网更新（上限 " +
                edu.swun.aci.signer.FallbackGuardrails.MAX_AGE_DAYS +
                " 天），本地兜底排班已停止。"
        edu.swun.aci.signer.FallbackExpiry.WEEK_EXCEEDED ->
            "按日历今天已是第 " + rawWeek + " 周，超过本学期 " + maxWeek +
                " 周，本地兜底排班已停止。"
        edu.swun.aci.signer.FallbackExpiry.AGE_AND_WEEK_EXCEEDED ->
            "本地课表已 " + ageDays + " 天没联网更新，且按日历已是第 " + rawWeek +
                " 周（本学期 " + maxWeek + " 周），本地兜底排班已停止。"
    }

    /**
     * 跨零点时该用哪一份本地快照。
     *
     * 场景：一节课 23:50~次日 00:30。00:05 进程被杀后重启，[java.time.LocalDateTime.now]
     * 跳过 —— 这节课的后半段整段失守，而日志只会说「没有今日课表」。
     *
     * 判据只有两条：
     *  1. 今日快照存在就用它（它是本次同步的最新事实）；
     *  2. 否则用昨日的，**且**必须仍落在昨日的某个时段内（`now < span.stopAt`）。
     *     过期昨日的快照是垃圾数据，拿它排闹钟只会排到过去。
     */
    fun selectActiveSnapshot(
        todaySnapshot: DailyScheduleSnapshot?,
        yesterdaySnapshot: DailyScheduleSnapshot?,
        now: LocalDateTime,
    ): DailyScheduleSnapshot? {
        if (todaySnapshot != null) return todaySnapshot
        val yesterday = yesterdaySnapshot ?: return null
        return yesterday.takeIf { snapshot -> snapshot.spans.any { now.isBefore(it.stopAt) } }
    }

    /**
     * 这次启动该不该入队。
     *
     * Slice 2 的两种排程命令（早间同步 / 课表窗口）**永不丢弃**：它们由精确闹钟驱动，
     * 丢了就是漏签或漏同步，而且用户看不到任何异常。Slice 0 的两种手工命令
     * （探活 / 自动重登）才是可去重的 —— 同一个 mode 已经在跑或已在队列里时，
     * 再来一次只是重复产生同样的请求。
     */
    fun shouldEnqueueOrDeduplicate(
        runningMode: String?,
        queuedModes: Collection<String>,
        incomingMode: String,
    ): Boolean {
        if (incomingMode == ScheduleAlarmPlanner.MODE_MORNING_SYNC ||
            incomingMode == ScheduleAlarmPlanner.MODE_COURSE_WINDOW ||
            incomingMode == ScheduleAlarmPlanner.MODE_WINDOW_WATCHDOG
        ) {
            return true
        }
        if (runningMode == incomingMode) return false
        return incomingMode !in queuedModes
    }

    /**
     * 关闭自动值守时，要不要给前台服务发那条「立刻停止定时值守」的 Intent。
     *
     * 新装默认关闭的首次启动会因此把服务拉起来、闪一条常驻通知，再在 onStartCommand
     * 里自停，与「关了就是什么都不跑」的对外口径相反（#91 / D1）。
     *
     * 手动测试不在判据里：队列里有手动命令时服务一定在运行，[isRunningInProcess] 已经
     * 覆盖；而停止 Intent 本身不会误杀正在跑的手动测试（见 stopScheduledDutyNow）。
     */
    fun shouldSendStopServiceIntent(
        isRunningInProcess: Boolean,
        hasQueuedScheduledCommands: Boolean,
    ): Boolean = isRunningInProcess || hasQueuedScheduledCommands

    /**
     * 定时唤醒是否应因自动值守总开关关闭而跳过。
     *
     * 只拦由闹钟驱动的早间同步 / 课表窗口；Slice 0 的探活 / 自动重登命令，以及
     * 界面主动发起的手动测试（`manual = true`）必须照常运行 —— 关掉自动值守
     * 不等于关掉「手动测一下」。
     */
    fun shouldSkipForDisabledAutoDuty(
        dutyEnabled: Boolean,
        manual: Boolean,
        mode: ServiceMode,
    ): Boolean = !dutyEnabled && !manual &&
        (
            mode == ServiceMode.MORNING_SYNC ||
                mode == ServiceMode.COURSE_WINDOW ||
                mode == ServiceMode.WINDOW_WATCHDOG
            )

    /**
     * 唤醒锁还该不该再 `acquire` 一次。
     *
     * 拿了锁，随后窗口命令按「窗口长度 + 余量」（40~180 分钟）再申请，却被这句**吞掉**。
     * 一节课 ≥ 40 分钟，10 分钟后锁过期，锁屏下协程 `delay` 不再保证唤醒 —— 漏签，
     * 而日志里一个字都没有（CODING_STANDARDS 第 3 条：降级必须响亮）。
     *
     * 判据只在两种输入上返回 false：
     *  - 锁没拿着（必须拿）；
     *  - 拿着，且**已申请的到期时刻已经覆盖**这一次的请求（再 acquire 只是把同一段时间
     *    重新计时，没意义）。
     * 其余情况都要重新 acquire —— `acquire(timeout)` 会以新的超时重新计时并把到期时刻
     * 往后推，这正是长窗口不被截断的那条路径。
     *
     * @param isHeld 当前是否真的持有锁
     * @param currentExpiryMs 当前锁的到期时刻（单调时钟，如 `SystemClock.elapsedRealtime()`）；
     *   锁没拿着时传 0
     * @param requestedExpiryMs 这一次请求想覆盖到的到期时刻
     */
    fun shouldExtendWakeLock(
        isHeld: Boolean,
        currentExpiryMs: Long,
        requestedExpiryMs: Long,
    ): Boolean {
        if (!isHeld) return true
        return requestedExpiryMs > currentExpiryMs
    }

    /**
     * 四条启动命令的**唯一**描述表。
     *
     * 为什么用枚举而不是散在壳层的 `when (mode)`：`execute` / `describeMode` /
     * `shouldEnqueueOrDeduplicate` 原先各写一份字符串分支，新增一个 mode 时编译器
     * 一句话都不会说 —— 而「新增的 mode 没接上」的表现是「闹钟响了，什么也没发生」。
     * 收成一处之后，未知 mode 只会得到 `null`，调用方被迫显式处置。
     */
    enum class ServiceMode(val wire: String, val label: String) {
        PROBE(ProbeForegroundService.MODE_PROBE, "锁屏检查"),
        RELOGIN(ProbeForegroundService.MODE_RELOGIN, "手动测试选择性清 Cookie + 自动重登"),
        MORNING_SYNC(ScheduleAlarmPlanner.MODE_MORNING_SYNC, "早间同步课表"),
        COURSE_WINDOW(ScheduleAlarmPlanner.MODE_COURSE_WINDOW, "课表窗口值守"),
        WINDOW_WATCHDOG(ScheduleAlarmPlanner.MODE_WINDOW_WATCHDOG, "窗口心跳看门狗"),

        /** 晚打卡值守：与课堂窗口并列，不走 `runCourseWindow`。 */
        LATE_CLOCK_IN(
            edu.swun.aci.app.clockin.LateCheckInAlarmPlanner.MODE_LATE_CLOCK_IN,
            "晚打卡值守",
        ),

        /** 图书馆座位 18:00 自动预约：与课堂 / 晚打卡并列的独立模式。 */
        SEAT_BOOKING(
            edu.swun.aci.app.seat.SeatAlarmPlanner.MODE_SEAT_BOOKING,
            "图书馆座位自动预约",
        ),

        /** 图书馆座位到点任务（签到 / 签退）：阶段 3 业务接通后自动生效。 */
        SEAT_ATTENDANCE(
            edu.swun.aci.app.seat.SeatAlarmPlanner.MODE_SEAT_ATTENDANCE,
            "图书馆座位到点任务",
        ),
        ;

        companion object {
            /** wire -> 枚举；未知（拼错 / 未来版本写入的值）返回 null，**绝不兜底成探活**。 */
            fun fromWire(wire: String?): ServiceMode? =
                entries.firstOrNull { it.wire == wire }
        }
    }

    /**
     * 这条命令该不该跑探活轮次。
     *
     * 静默跑一遍探活：用户以为在下课表值守，实际在 15 秒一轮地打接口。
     */
    fun runsProbeRounds(mode: ServiceMode?): Boolean = mode == ServiceMode.PROBE

    /**
     * 这条命令是不是晚打卡值守。
     *
     * 晚打卡有自己的独立开关：[isScheduledMode] 永远把它排除在外 —— 关闭课堂总开关
     * 不误停晚打卡轮询，关闭晚打卡开关也不影响课堂值守（见 `stopLateClockInNow`）。
     */
    fun isLateClockInMode(wire: String?): Boolean =
        ServiceMode.fromWire(wire) == ServiceMode.LATE_CLOCK_IN

    /** 这条命令是不是座位自动预约；它不受课堂自动值守总开关控制。 */
    fun isSeatBookingMode(wire: String?): Boolean =
        ServiceMode.fromWire(wire) == ServiceMode.SEAT_BOOKING

    fun isSeatAttendanceMode(wire: String?): Boolean =
        ServiceMode.fromWire(wire) == ServiceMode.SEAT_ATTENDANCE

    /**
     * 窗口内打开晚打卡开关时是否应立刻启动轮询。
     *
     * 判据：开关开着 **且** 此刻落在 21:30～23:50 轮询窗口内。窗口外只排下一次 21:30。
     */
    fun shouldStartLateClockInNow(enabled: Boolean, now: LocalDateTime): Boolean =
        enabled && LateCheckInSchedule.isInPollingWindow(now.toLocalTime())

    /** 开机重排时对晚打卡的本地决策（不碰网络，只读本地账本结论）。 */
    sealed class LateClockInBootAction {
        /** 开关关闭：调用方负责 cancel，什么都不排。 */
        data object Skip : LateClockInBootAction()

        /** 窗内且当天未收工：1 分钟后拉起一次轮询补打。 */
        data object BootRetry : LateClockInBootAction()

        /** 已收工 / 已过窗口 / 窗外：只排下一次 21:30。 */
        data object ScheduleNext : LateClockInBootAction()
    }

    fun decideLateClockInBoot(
        enabled: Boolean,
        now: LocalDateTime,
        doneToday: Boolean,
    ): LateClockInBootAction = when {
        !enabled -> LateClockInBootAction.Skip
        !LateCheckInSchedule.isInPollingWindow(now.toLocalTime()) ->
            LateClockInBootAction.ScheduleNext
        doneToday -> LateClockInBootAction.ScheduleNext
        else -> LateClockInBootAction.BootRetry
    }

    /**
     * 这条命令是不是「定时唤醒」驱动的（早间同步 / 课表窗口）。
     *
     * 判据只有两条，与 [shouldSkipForDisabledAutoDuty] 同源：只有这两种会被总开关拦住、
     * 也只有这两种在用户关闭值守时必须立刻取消。手动测试、探活与晚打卡永远不在其中。
     */
    fun isScheduledMode(wire: String?): Boolean {
        val mode = ServiceMode.fromWire(wire) ?: return false
        return mode == ServiceMode.MORNING_SYNC ||
            mode == ServiceMode.COURSE_WINDOW ||
            mode == ServiceMode.WINDOW_WATCHDOG
    }

    /** 停止定时值守时该不该从队列里移除这条命令：只移除定时命令，手动测试保留。 */
    fun shouldRemoveOnStopScheduled(mode: String?, manual: Boolean): Boolean =
        !manual && isScheduledMode(mode)

    /** 停止晚打卡轮询时该不该从队列里移除这条命令：只移除定时晚打卡，手动测试保留。 */
    fun shouldRemoveOnStopLateClockIn(mode: String?, manual: Boolean): Boolean =
        !manual && isLateClockInMode(mode)

    /**
     * 晚打卡轮询的收口时刻：优先用当天缓存时段的结束，缺失时退回 23:50 兜底。
     * 唤醒锁按这个截止时刻申请与续期，覆盖最长约 140 分钟的轮询。
     */
    fun lateClockInDeadline(now: LocalDateTime, cachedWindowEnd: java.time.LocalTime?): LocalDateTime =
        LateCheckInSchedule.deadlineFor(now.toLocalDate(), cachedWindowEnd)

    /** 屏内日志 / 通知里对 mode 的可读描述。未知 mode 必须写得出它到底是什么。 */
    fun describeMode(wire: String?): String =
        ServiceMode.fromWire(wire)?.label ?: ("未知命令（mode=" + (wire ?: "null") + "）")

    /**
     * 未知 mode 的显式处置文案。**空串 = 这条命令是已知的**。
     */
    fun unknownModeReason(wire: String?): String {
        if (ServiceMode.fromWire(wire) != null) return ""
        return "收到无法识别的命令（mode=" + (wire ?: "null") + "）：已跳过，绝不冒充探活或值守"
    }

    /**
     * 未匹配地点深链的提示文案。
     *
     * 选点在「我的 › 教学楼位置」。不要再把人送到已经退役的逐间确认页。
     */
    fun roomPickerPrompt(roomName: String): String =
        "来自通知：地点「" + roomName + "」还没有手动绑定，这节课不会被盲签。" +
            "请到「我的 › 教学楼位置」点「地图选点」。"

    /**
     * 通知点按深链的**纯**解释结果。与 `DeepLinkTarget` 一一对应，但不依赖 Android。
     */
    sealed class DeepLinkOutcome {
        data object Today : DeepLinkOutcome()
        data class Settings(val section: String) : DeepLinkOutcome()
        data class RoomPicker(val roomName: String) : DeepLinkOutcome()
    }

    /**
     * 解析通知里带过来的两个 extra。
     *
     * 返回 null = 不是一条可识别的深链（含参数缺失）。这时**什么都不做**，
     * 让应用停在原来的页面 —— 把坏参数当成「今日页」会让人以为点错了通知。
     */
    fun parseDeepLinkIntent(kind: String?, arg: String?): DeepLinkOutcome? = when (kind) {
        NotificationDeepLinks.KIND_TODAY -> DeepLinkOutcome.Today
        NotificationDeepLinks.KIND_SETTINGS -> DeepLinkOutcome.Settings(arg.orEmpty())
        NotificationDeepLinks.KIND_REGION_PICKER ->
            arg?.takeIf { it.isNotBlank() }?.let { DeepLinkOutcome.RoomPicker(it) }
        else -> null
    }

    /**
     * 早间同步**已经失败**之后，整学期缓存兜底该怎么处置（#150 A1）。
     *
     * 为什么必须是一个纯值：兜底分支以前写在 [MorningSyncWorker] 里，而且写在
     * `orchestrator.morningSync()` **之前** —— 于是「今天还没有实时快照」这个每天
     * 07:30 的正常起点会直接 `Result.success()` 返回，联网同步再也不会跑。
     * 现在三种结局各自成一个值，壳层只按值落地：
     *  - [ArmFallbackAlarms]：缓存可用，照常排今天的闹钟；今天已有交代，但瞬时故障
     *    仍允许 WorkManager 重试（[retry]）；
     *  - [CancelExpiredCache]：缓存越界，**停排 + 清窗口闹钟 + 告警**，且不可重试；
     *  - [MissingFailure]：本地什么都没有，按原有失败处置（[retry] 由健康态决定）。
     */
    sealed class MorningFallbackDecision {

        data class ArmFallbackAlarms(
            val snapshot: DailyScheduleSnapshot,
            val ageDays: Long,
            val rawWeek: Int,
            val retry: Boolean,
        ) : MorningFallbackDecision()

        data class CancelExpiredCache(
            val expiry: edu.swun.aci.signer.FallbackExpiry,
            val ageDays: Long,
            val rawWeek: Int,
            val maxWeek: Int,
            val retry: Boolean,
        ) : MorningFallbackDecision()

        data class MissingFailure(val retry: Boolean) : MorningFallbackDecision()
    }

    fun decideMorningFallbackSync(
        outcome: edu.swun.aci.signer.FallbackScheduleOutcome,
        retry: Boolean,
    ): MorningFallbackDecision = when (outcome) {
        is edu.swun.aci.signer.FallbackScheduleOutcome.Valid -> MorningFallbackDecision.ArmFallbackAlarms(
            snapshot = outcome.snapshot,
            ageDays = outcome.ageDays,
            rawWeek = outcome.rawWeek,
            retry = retry,
        )
        is edu.swun.aci.signer.FallbackScheduleOutcome.Expired -> MorningFallbackDecision.CancelExpiredCache(
            expiry = outcome.expiry,
            ageDays = outcome.ageDays,
            rawWeek = outcome.rawWeek,
            maxWeek = outcome.maxWeek,
            // 过期是配置事实：重试一万次结果一样，绝不能靠 WorkManager 自愈。
            retry = false,
        )
        edu.swun.aci.signer.FallbackScheduleOutcome.Missing -> MorningFallbackDecision.MissingFailure(retry)
    }

    /**
     * 早间同步失败后要不要让 WorkManager 重试。
     *
     * 只在**瞬时**故障（`WEAK_NETWORK` 弱网 / `API_ERROR` 接口抽风）且还没用完重试
     * 预算时重试。业务会话失效与瑞数拦截重试一万次结果一样（前者要人重新保存凭据，
     * 后者要同上下文预热），无限重试只会把电量与请求额度一起烧掉。
     *
     * 弱网在健康四态里没有独立取值（`HealthState` 只有 ok / rushi_blocked /
     * session_expired / api_error，由契约测试钉死）；探活层的连续断连会归入
     * `api_error` 并另发 `AlertKind.WEAK_NETWORK` 告警。因此这里的判据就是
     * 「api_error 才算可重试」。
     */
    fun shouldRetryMorningSyncWork(healthState: HealthState, runAttemptCount: Int): Boolean {
        if (runAttemptCount >= MAX_MORNING_SYNC_RETRY_ATTEMPTS) return false
        return healthState == HealthState.API_ERROR
    }

    /**
     * 窗口看门狗闹钟触发后的唯一处置决策（纯函数，#342）。
     */
    sealed class WatchdogDecision {
        /** 服务已不在或心跳已停，且仍在当前可签时段内：立刻重启窗口并续排下一跳看门狗。 */
        data class RestartWindow(val week: Int, val stopAt: LocalDateTime) : WatchdogDecision()

        /** 当前窗口仍在健康轮询：不打断，只续排下一跳看门狗。 */
        data class KeepAliveAndReschedule(val week: Int, val stopAt: LocalDateTime) : WatchdogDecision()

        /** 已出窗或总开关已关：取消看门狗并退出。 */
        data class CancelAndStop(val reason: String) : WatchdogDecision()
    }

    /**
     * 判定窗口看门狗闹钟到点时该做什么（#342）。
     */
    fun evaluateWindowWatchdog(
        dutyEnabled: Boolean,
        snapshot: DailyScheduleSnapshot?,
        now: LocalDateTime,
        nowEpochMillis: Long,
        pollIntervalMillis: Long,
        windowRuntime: WindowRuntimeState,
        isServiceLiveInProcess: Boolean,
        activeServiceMode: String?,
    ): WatchdogDecision {
        if (!dutyEnabled) return WatchdogDecision.CancelAndStop("自动值守已关闭")
        val snap = snapshot ?: return WatchdogDecision.CancelAndStop("本地无有效课表快照")
        val activeSpan = ScheduleAlarmPlanner.activeWindowSpans(snap.spans, now).firstOrNull()
            ?: return WatchdogDecision.CancelAndStop("当前不在签到时间内")

        val isCourseWindowRunning = isServiceLiveInProcess &&
            activeServiceMode == ScheduleAlarmPlanner.MODE_COURSE_WINDOW
        val heartbeatFresh = DutyStatusEngine.isHeartbeatFresh(
            window = windowRuntime,
            pollIntervalMillis = pollIntervalMillis,
            nowEpochMillis = nowEpochMillis,
        )
        val sameSpan = windowRuntime.plannedSpanKey == null ||
            windowRuntime.plannedSpanKey == activeSpan.spanKey
        return if (isCourseWindowRunning && windowRuntime.pollingActive && heartbeatFresh && sameSpan) {
            WatchdogDecision.KeepAliveAndReschedule(snap.week, activeSpan.stopAt)
        } else {
            WatchdogDecision.RestartWindow(snap.week, activeSpan.stopAt)
        }
    }

    /**
     * 辅助命令（自动重登 / 锁屏探活）结束后，如果当前正落在可签时段内且窗口未在跑，
     * 返回应该立刻拉起的那一段；否则返回 null（#342）。
     */
    fun findActiveWindowToResumeAfterAuxiliaryRun(
        dutyEnabled: Boolean,
        snapshot: DailyScheduleSnapshot?,
        now: LocalDateTime,
        isCourseWindowRunning: Boolean,
        hasQueuedCourseWindow: Boolean,
    ): WindowSpan? {
        if (!dutyEnabled || isCourseWindowRunning || hasQueuedCourseWindow) return null
        val snap = snapshot ?: return null
        return ScheduleAlarmPlanner.activeWindowSpans(snap.spans, now).firstOrNull()
    }

    /** 课堂值守窗口是否正在跑（#342；两处调用点共用同一判据，避免各写一遍）。 */
    fun isCourseWindowRunning(isRunningInProcess: Boolean, activeServiceMode: String?): Boolean =
        isRunningInProcess && activeServiceMode == ScheduleAlarmPlanner.MODE_COURSE_WINDOW

    /**
     * 协调协程退出时该怎么收口（#342 H2 窗口重启竞态）。
     *
     * 窗口内看门狗判定 `RestartWindow` 时，会先把代际 +1 再取消旧协调协程。旧协程的
     * `finally` 必须据此分辨「我是最后一代，可以复位状态并 stopSelf」还是「我已被一次
     * 重启取代，绝不能动共享状态或停服务」—— 否则旧协程会在新窗口刚拉起后清空
     * `activeServiceMode`、销毁共享 probe 甚至 `stopSelf`，把新窗口一起反杀。
     */
    enum class CoordinatorExitAction {
        /** 当前代：复位共享状态并 `stopSelfCleanly()`。 */
        CLEAN_STOP,

        /** 已被重启取代：不复位共享状态、不 stopSelf，交给重启流程拉起新窗口。 */
        DEFER_TO_RESTART,
    }

    fun decideCoordinatorExit(
        coordinatorGeneration: Int,
        currentGeneration: Int,
    ): CoordinatorExitAction =
        if (coordinatorGeneration == currentGeneration) {
            CoordinatorExitAction.CLEAN_STOP
        } else {
            CoordinatorExitAction.DEFER_TO_RESTART
        }

    /** 记入 `signer-events` 的早间同步诊断事件名（#342，界面「记录」页可回看）。 */
    object MorningSyncEventKind {
        /** 错过了计划时刻、本次正在补跑。 */
        const val MISSED: String = "morning_sync_missed"

        /** 已有今日快照，按缓存重排窗口闹钟。 */
        const val REARMED: String = "morning_sync_rearmed"

        /** 课堂值守窗口正在跑，本轮兜底整体跳过（不打断窗口）。 */
        const val SKIPPED_WINDOW: String = "morning_sync_skipped_window"
    }

    /**
     * 早间同步兜底在「要不要拉接口」之前的分派（#342 H1/M3）。
     *
     * 判断顺序本身就是契约：**先看有没有今日快照，再看窗口是否在跑，最后才谈补跑**。
     * 把分派收成这个纯函数后，跳过分支在结构上不可能再落一条「补跑」事件。
     */
    sealed class MorningSyncRouting {
        /** 已有今日快照：按缓存重排窗口闹钟，不拉接口。 */
        object ReArmFromCache : MorningSyncRouting()

        /** 课堂值守窗口正在跑：整轮跳过，避免打断。 */
        object SkipActiveWindow : MorningSyncRouting()

        /** 正常执行实时同步；[writeMissedEvent] 为真时先记一条「错过计划时刻」。 */
        data class RunLiveSync(val writeMissedEvent: Boolean) : MorningSyncRouting()
    }

    fun routeMorningSyncFallback(
        hasCachedSnapshot: Boolean,
        isActiveCourseWindow: Boolean,
        missedScheduledTime: Boolean,
    ): MorningSyncRouting = when {
        hasCachedSnapshot -> MorningSyncRouting.ReArmFromCache
        isActiveCourseWindow -> MorningSyncRouting.SkipActiveWindow
        else -> MorningSyncRouting.RunLiveSync(writeMissedEvent = missedScheduledTime)
    }

    /**
     * 判断今天的早间同步是否已经错过了计划时刻且今天尚未成功同步（#342）。
     */
    fun shouldTriggerMissedMorningSync(
        dutyEnabled: Boolean,
        syncTimeText: String,
        todaySnapshotDate: LocalDate?,
        lastMorningSyncDate: String?,
        now: LocalDateTime,
    ): Boolean {
        if (!dutyEnabled) return false
        val today = now.toLocalDate()
        if (todaySnapshotDate == today) return false
        if (lastMorningSyncDate == today.toString()) return false
        val syncTime = ScheduleAlarmPlanner.parseLocalTimeOrFallback(syncTimeText)
        return !now.toLocalTime().isBefore(syncTime)
    }
}
