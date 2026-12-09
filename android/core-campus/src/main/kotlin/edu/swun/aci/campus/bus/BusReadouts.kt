package edu.swun.aci.campus.bus

import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.signer.Clock
import java.time.Duration

/** 校车时刻的来源结局。预期失败返回值，不抛异常。 */
sealed class BusFetch {
    data class Ok(val schedule: BusSchedule) : BusFetch()

    /** 来源明确说没有数据（还没同步 / 当天未发布）；这不是传输失败。 */
    data class NoData(val reason: ReadoutReason = ReadoutReason.NO_DATA) : BusFetch()

    data class Failure(val reason: ReadoutReason, val detail: String) : BusFetch()
}

/** 取校车时刻的窄接口；真实网关适配器在 `:app` 里实现。 */
fun interface BusScheduleSource {
    suspend fun fetch(): BusFetch
}

data class BusCacheEntry(
    val schedule: BusSchedule,
    val fetchedAtEpochMillis: Long,
)

/** 校车时刻缓存端口。读写失败按显式失败处理，不静默兜底。 */
interface BusCache {
    fun read(): BusCacheEntry?

    fun write(schedule: BusSchedule, fetchedAtEpochMillis: Long)
}

/** 进程内缓存：给测试与「还没接真实持久层」的适配器用。 */
class InMemoryBusCache : BusCache {
    private var entry: BusCacheEntry? = null

    var writes: Int = 0
        private set

    override fun read(): BusCacheEntry? = entry

    override fun write(schedule: BusSchedule, fetchedAtEpochMillis: Long) {
        entry = BusCacheEntry(schedule, fetchedAtEpochMillis)
        writes += 1
    }
}

/**
 * 校车只读接缝：取数 + 缓存 + 本地推算 + 新鲜度四态。
 *
 * 页面只拿 `Readout<BusBoard>`，不自己判断数据新旧，也不自己算下一班。
 */
class BusReadouts(
    private val source: BusScheduleSource,
    private val cache: BusCache,
    private val clock: Clock,
    private val ttl: Duration = Duration.ofMinutes(30),
) {

    suspend fun bus(query: BusQuery): Readout<BusBoard> {
        val now = clock.nowEpochMillis()
        val cached = cache.read()

        if (cached != null && ageMillis(cached, now) <= ttl.toMillis()) {
            return Readout.Fresh(project(cached.schedule, query))
        }

        return when (val fetch = source.fetch()) {
            is BusFetch.Ok -> {
                cache.write(fetch.schedule, now)
                Readout.Fresh(project(fetch.schedule, query))
            }

            is BusFetch.NoData ->
                if (cached != null) stale(cached, now, query) else Readout.Missing(fetch.reason)

            is BusFetch.Failure ->
                if (cached != null) stale(cached, now, query) else Readout.Failed(fetch.reason)
        }
    }

    private fun project(schedule: BusSchedule, query: BusQuery): BusBoard =
        BusBoardProjector.project(schedule, query.direction, query.dayType, query.now)

    private fun stale(cached: BusCacheEntry, now: Long, query: BusQuery): Readout.Stale<BusBoard> =
        Readout.Stale(
            value = project(cached.schedule, query),
            age = Duration.ofMillis(ageMillis(cached, now)),
        )

    private fun ageMillis(cached: BusCacheEntry, now: Long): Long =
        (now - cached.fetchedAtEpochMillis).coerceAtLeast(0L)
}
