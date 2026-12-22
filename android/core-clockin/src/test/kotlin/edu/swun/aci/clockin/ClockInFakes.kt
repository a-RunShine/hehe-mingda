package edu.swun.aci.clockin

import edu.swun.aci.signer.Clock
import edu.swun.aci.signer.RunLog
import edu.swun.aci.signer.Sleeper
import edu.swun.aci.signer.session.SiteReadiness
import java.time.LocalDate
import java.time.LocalDateTime

/** 脚本化打卡网关：记录调用次数，并允许在「触发那一刻」检查持久化状态。 */
class ScriptedClockInGateway : ClockInGateway {

    var readiness: SiteReadiness = SiteReadiness.Ready
    var window: ClockInWindow? = ClockInWindow(
        start = java.time.LocalTime.of(21, 30),
        end = java.time.LocalTime.of(23, 25),
    )
    /** 非空时 [window] 抛出它，用来模拟「查询失败」而不是「今天没有时段」。 */
    var windowError: Exception? = null
    /**
     * 前 N 次时段查询强制失败（每次抛 [ClockInWindowUnavailable]），之后恢复正常。
     * 用来模拟「晚开窗 / 瞬时断网后恢复」：会话必须等到开窗才提交，而不是第一轮就放弃。
     */
    var windowFailFirstCalls: Int = 0
    /** 非空时 [status] 抛出它，用来模拟状态查询异常或会话失效。 */
    var statusError: Exception? = null
    var status: ClockInStatusFacts = ClockInStatusFacts(isNeedClock = true, isClock = false)
    var triggerResult: ClockInTriggerResult = ClockInTriggerResult.Accepted
    /** 非空时 [verifyRecord] 抛出它，用来模拟核验接口断网/超时。 */
    var verifyError: Exception? = null
    var verifyRecordValue: ClockInRecord? = ClockInRecord(
        clockAt = LocalDateTime.of(2026, 12, 8, 21, 32),
        pointName = "校园安全中心点",
    )

    var readinessCalls: Int = 0
    var windowCalls: Int = 0
    var statusCalls: Int = 0
    var triggerCalls: Int = 0
    var verifyCalls: Int = 0
    var lastPoint: ClockInPoint? = null
    var onTrigger: (suspend () -> Unit)? = null
    var onVerify: (suspend () -> Unit)? = null

    override suspend fun readiness(): SiteReadiness {
        readinessCalls += 1
        return readiness
    }

    override suspend fun window(today: LocalDate): ClockInWindow? {
        windowCalls += 1
        if (windowFailFirstCalls > 0) {
            windowFailFirstCalls -= 1
            throw ClockInWindowUnavailable("测试注入：前 N 次时段查询失败")
        }
        windowError?.let { throw it }
        return window
    }

    override suspend fun status(): ClockInStatusFacts {
        statusCalls += 1
        statusError?.let { throw it }
        return status
    }

    override suspend fun triggerCheckIn(point: ClockInPoint): ClockInTriggerResult {
        triggerCalls += 1
        lastPoint = point
        onTrigger?.invoke()
        return triggerResult
    }

    override suspend fun verifyRecord(today: LocalDate): ClockInRecord? {
        verifyCalls += 1
        onVerify?.invoke()
        verifyError?.let { throw it }
        return verifyRecordValue
    }
}

/** 内存账本 / 配置 / 种子 / 通知去重。进程重启测试只共享这个对象。 */
class InMemoryClockInStore : ClockInStore {

    var config: ClockInConfig = ClockInConfig()
    var point: ClockInPoint? = null
    val ledgers: MutableMap<LocalDate, ClockInLedgerEntry> = mutableMapOf()
    val notified: MutableMap<LocalDate, MutableSet<String>> = mutableMapOf()
    /** 模拟「账本键存在但解析失败」：读账本抛 [ClockInLedgerCorrupt]。 */
    var corruptLedger: Boolean = false

    override suspend fun loadConfig(): ClockInConfig = config

    override suspend fun saveConfig(config: ClockInConfig) {
        this.config = config
    }

    override suspend fun loadPoint(): ClockInPoint? = point

    override suspend fun savePoint(point: ClockInPoint) {
        this.point = point
    }

    override suspend fun loadLedger(date: LocalDate): ClockInLedgerEntry? {
        if (corruptLedger) throw ClockInLedgerCorrupt("测试注入：账本损坏")
        return ledgers[date]
    }

    override suspend fun saveLedger(entry: ClockInLedgerEntry) {
        ledgers[entry.date] = entry
    }

    override suspend fun loadNotified(date: LocalDate): Set<String> =
        notified[date].orEmpty().toSet()

    override suspend fun markNotified(date: LocalDate, reason: String) {
        notified.getOrPut(date) { mutableSetOf() }.add(reason)
    }
}

class MutableClock(var now: LocalDateTime) : Clock {
    override fun nowEpochMillis(): Long = now.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    override fun currentLocalDateTime(): LocalDateTime = now

    fun advance(millis: Long) {
        now = now.plusNanos(millis * 1_000_000L)
    }
}

/** 测试用休眠器：不真睡，把注入的时钟往前拨并计数。 */
class AdvancingSleeper(
    private val clock: MutableClock,
    private val stepAssert: (Long) -> Unit = {},
) : Sleeper {
    var sleeps: Int = 0
        private set

    override suspend fun sleep(millis: Long) {
        sleeps += 1
        stepAssert(millis)
        clock.advance(millis)
    }
}

object NoopSleeper : Sleeper {
    override suspend fun sleep(millis: Long) = Unit
}

class RecordingRunLog : RunLog {
    val lines: MutableList<String> = mutableListOf()
    override fun append(text: String) {
        lines += text
    }
}
