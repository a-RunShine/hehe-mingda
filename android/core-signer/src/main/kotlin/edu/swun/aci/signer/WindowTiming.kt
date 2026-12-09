package edu.swun.aci.signer

import java.time.Duration
import java.time.LocalDateTime

/**
 * 窗口值守的**纯计时与选课**函数（#213 从 `:app` 的 `ServiceRuntimeLogic` 搬入）。
 *
 * 为什么单独成对象：这些函数是窗口值守会话的算术单元，本身不读墙钟、不碰 Android，
 * 因此能在 JVM 单测里覆盖边缘（差 1 秒、跨零点、随机数越界），也是 module 组合的原料。
 * 宿主 `ServiceRuntimeLogic` 保留同名委托包装，调用点与旧测试不必改。
 */
object WindowTiming {

    /** 轮询下限：1 秒。比它更密的轮询只会打服务端，不会更早发现活动。 */
    const val MIN_POLL_DELAY_MILLIS: Long = 1_000L

    /**
     * 预热准备期的心跳间隔（#153）：进窗但还没到轮询起点时，按这个节拍刷账本心跳。
     *
     * 为什么必须有：判定层判活只看心跳新旧（`MIN_HEARTBEAT_FRESH_MILLIS = 60s`）。
     * 预热期不轮询、也就没人写心跳，5 分钟后判定层会把「正在预热」判成「服务已死」，
     * 首页于是挂出「异常未运行」的告警 —— 而服务其实好好地在保活。
     */
    const val WARMUP_HEARTBEAT_MILLIS: Long = 30_000L

    /** 唤醒锁在窗口结束后的余量：收口动作（close / 通知）也需要 CPU 醒着。 */
    const val WAKE_LOCK_MARGIN_MILLIS: Long = 60_000L

    /** 唤醒锁下限 10 分钟：短窗口也不该在轮询中途被系统回收。 */
    const val MIN_WAKE_LOCK_MILLIS: Long = 10 * 60_000L

    /** 唤醒锁上限 180 分钟：覆盖「两节连上」的整段长课，同时防止异常数据把锁拖到无穷。 */
    const val MAX_WAKE_LOCK_MILLIS: Long = 180 * 60_000L

    /**
     * 这一段的**正式轮询起点**（#153）：`wakeAt + wakeLeadMinutes`。
     *
     * 排程侧把 `wakeAt` 定成「可签时段起点 - 预热提前量」，因此反推回来就是
     * `courseStart - beforeMinutes`（如 10:15）。前台据此在预热期只保活、不轮询。
     * [wakeAt] 为 null（闹钟没带、快照也对不上）时返回 null = 「不知道预热期多长」，
     * 调用方按「已到轮询起点」处理，绝不多等。
     */
    fun windowPollingStart(wakeAt: LocalDateTime?, wakeLeadMinutes: Int): LocalDateTime? =
        wakeAt?.plusMinutes(wakeLeadMinutes.coerceAtLeast(0).toLong())

    /**
     * 预热期下一次心跳该等多久：不超过预热剩余时间，也不超过 [WARMUP_HEARTBEAT_MILLIS]。
     *
     * 剩余已到/为负时返回 0，调用方据此结束预热、进入轮询。
     */
    fun warmUpHeartbeatDelayMillis(remainingWarmUpMillis: Long): Long =
        remainingWarmUpMillis.coerceIn(0L, WARMUP_HEARTBEAT_MILLIS)

    /**
     * 合并窗口里此刻该写进账本的课程（#151 / #108）。
     *
     * 三层回退，每一层都有明确语义：
     *  1. 此刻真的落在自己可签时段内的课（正常轮询态）；
     *  2. 否则取「自己的可签时段还没收口」的第一门课 —— 覆盖预热期与两门课之间的空档。
     *     这一层是 #108 的收尾：空档里旧实现会写回第一门课，而它早已下课；
     *  3. 仍没有（全部收口）才退回 courses.firstOrNull()。
     */
    fun windowTargetCourse(
        courses: List<CourseScheduleItem>,
        now: LocalDateTime,
        policy: WindowPolicy = WindowPolicy.DEFAULT,
    ): CourseScheduleItem? = CourseSchedulePlanner.currentCourse(courses, now, policy)
        ?: courses.firstOrNull { course ->
            CourseSchedulePlanner.computeWindow(course, now, policy)?.stop?.isAfter(now) == true
        }
        ?: courses.firstOrNull()

    /**
     * 账本里 currentRoomName 该写什么（#152 之后，#205 起读唯一判定值）。
     *
     * [RoomRegistry.verdict] 是位置事实的唯一出口（兜底一律不允许，与账本口径一致）：
     *  - 可签且不是兜底（内置楼栋 / 手动绑定）-> 用判定给出的展示名；
     *  - 其余（待配 / 旧单间未确认 / 无法定位）-> 退回收拾过的课表原文。
     *
     * 这样「列表说待定位、账本却写着楼栋名」这类分叉不会再靠真机发现。
     */
    fun resolveRoomName(registry: RoomRegistry, jasmc: String?): String? {
        val verdict = registry.verdict(jasmc, allowFallback = false)
        return if (verdict.canSign && verdict.source != RoomVerdictSource.FALLBACK) {
            verdict.displayName
        } else {
            verdict.rawLocation.ifEmpty { null }
        }
    }

    /**
     * 下一次轮询的间隔：在 `[base - jitter, base + jitter]` 上均匀取值，并夹到
     * `>= 1 秒`、且不超过本窗口剩余时间。
     *
     * 为什么必须夹上界：不夹的话最后一次 delay 会跨过 `stopAt`，窗口明明该收口了
     * 却还睡着 —— 用户看到的是「到点了还挂着前台服务」。剩余不足 1 秒时直接返回
     * 剩余值（含 0），由调用方据此停止循环。
     *
     * @param randomUnit 调用方给的 [0,1) 随机数；0 -> base - jitter，1 -> base + jitter
     */
    fun computeJitteredPollDelayMillis(
        baseIntervalMillis: Long,
        jitterMillis: Long,
        randomUnit: Double,
        remainingWindowMillis: Long = Long.MAX_VALUE,
    ): Long {
        if (remainingWindowMillis < MIN_POLL_DELAY_MILLIS) {
            return remainingWindowMillis.coerceAtLeast(0L)
        }
        val unit = if (randomUnit.isNaN()) 0.5 else randomUnit.coerceIn(0.0, 1.0)
        val jitter = jitterMillis.coerceAtLeast(0L)
        val offset = ((unit * 2.0) - 1.0) * jitter
        val raw = baseIntervalMillis + offset.toLong()
        return raw.coerceAtLeast(MIN_POLL_DELAY_MILLIS).coerceAtMost(remainingWindowMillis)
    }

    /**
     * 窗口值守需要的唤醒锁时长：窗口长度 + 1 分钟余量，夹在 10~180 分钟之间。
     *
     * 上限不是保守，是必须：两节连上的窗口可以长到 3 小时以上，没有上限时
     * `WakeLock.acquire(超长)` 会让电池在整段时间里被持续消耗；下限则保证
     * 短窗口不会在轮询中途被系统回收。
     */
    fun wakeLockTimeoutMillis(now: LocalDateTime, stopAt: LocalDateTime): Long {
        val needed = Duration.between(now, stopAt).toMillis() + WAKE_LOCK_MARGIN_MILLIS
        return needed.coerceIn(MIN_WAKE_LOCK_MILLIS, MAX_WAKE_LOCK_MILLIS)
    }
}
