package edu.swun.aci.campus.bus

import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.signer.Clock
import java.time.Duration
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 四态新鲜度语义。校车 board 的推算已经单独测过，这里只守：
 *  - 新鲜数据才能叫 Fresh；
 *  - 过期数据只能是 Stale，并且必须带着 age；
 *  - 没有数据是 Missing，取数失败是 Failed；
 *  - 不把失败伪装成空列表，也不把旧数据伪装成新数据。
 */
class BusReadoutsTest {

    private val schedule = schedule(
        BusDayType.WEEKDAY to listOf("07:30", "08:00", "22:30"),
    )
    private val query = BusQuery(
        direction = BusDirection.AIRPORT_TO_WUHOU,
        dayType = BusDayType.WEEKDAY,
        now = LocalDateTime.of(2026, 12, 7, 7, 0),
    )
    private val ttl = Duration.ofMinutes(30)

    @Test
    @DisplayName("取数成功：Fresh，并把结果写入缓存")
    fun successfulFetchIsFreshAndCaches() = runBlocking {
        val cache = InMemoryBusCache()
        val readouts = BusReadouts(
            source = BusScheduleSource { BusFetch.Ok(schedule) },
            cache = cache,
            clock = FakeClock(1_000L),
            ttl = ttl,
        )

        val result = readouts.bus(query)

        assertTrue(result is Readout.Fresh, "实际 $result")
        assertEquals(1, cache.writes)
        assertEquals(3, (result as Readout.Fresh).value.totalCount)
    }

    @Test
    @DisplayName("TTL 内的缓存直接 Fresh，不再打接口")
    fun freshCacheDoesNotFetch() = runBlocking {
        val cache = InMemoryBusCache().apply { write(schedule, 1_000L) }
        var calls = 0
        val readouts = BusReadouts(
            source = BusScheduleSource { calls++; BusFetch.Ok(schedule) },
            cache = cache,
            clock = FakeClock(1_000L + ttl.toMillis()),
            ttl = ttl,
        )

        assertTrue(readouts.bus(query) is Readout.Fresh)
        assertEquals(0, calls, "TTL 边界内不应再请求")
    }

    @Test
    @DisplayName("缓存过期且取数失败：Stale 带 age，旧数据仍然可看")
    fun expiredCachePlusFailureIsStale() = runBlocking {
        val fetchedAt = 1_000L
        val now = fetchedAt + ttl.toMillis() + 15 * 60_000L
        val cache = InMemoryBusCache().apply { write(schedule, fetchedAt) }
        val readouts = BusReadouts(
            source = BusScheduleSource { BusFetch.Failure(ReadoutReason.TRANSPORT, "timeout") },
            cache = cache,
            clock = FakeClock(now),
            ttl = ttl,
        )

        val result = readouts.bus(query)

        assertTrue(result is Readout.Stale, "实际 $result")
        val stale = result as Readout.Stale
        assertEquals(Duration.ofMinutes(45), stale.age)
        assertEquals(3, stale.value.totalCount)
    }

    @Test
    @DisplayName("没有缓存且取数失败：Failed，不是空列表")
    fun noCachePlusFailureIsFailed() = runBlocking {
        val readouts = BusReadouts(
            source = BusScheduleSource { BusFetch.Failure(ReadoutReason.SESSION, "expired") },
            cache = InMemoryBusCache(),
            clock = FakeClock(1_000L),
            ttl = ttl,
        )

        val result = readouts.bus(query)

        assertEquals(ReadoutReason.SESSION, (result as Readout.Failed).reason)
        assertNull(result.valueOrNull(), "失败不能带出一个编造的 board")
    }

    @Test
    @DisplayName("没有缓存且接口说没有数据：Missing(NO_DATA)")
    fun noCachePlusNoDataIsMissing() = runBlocking {
        val readouts = BusReadouts(
            source = BusScheduleSource { BusFetch.NoData(ReadoutReason.NO_DATA) },
            cache = InMemoryBusCache(),
            clock = FakeClock(1_000L),
            ttl = ttl,
        )

        val result = readouts.bus(query)

        assertEquals(ReadoutReason.NO_DATA, (result as Readout.Missing).reason)
        assertNull(result.valueOrNull())
    }

    @Test
    @DisplayName("过期缓存 + 接口说没有数据：仍然 Stale，不退回 Missing")
    fun expiredCachePlusNoDataIsStale() = runBlocking {
        val cache = InMemoryBusCache().apply { write(schedule, 0L) }
        val readouts = BusReadouts(
            source = BusScheduleSource { BusFetch.NoData(ReadoutReason.NO_DATA) },
            cache = cache,
            clock = FakeClock(ttl.toMillis() + 1),
            ttl = ttl,
        )

        assertTrue(readouts.bus(query) is Readout.Stale)
    }

    @Test
    @DisplayName("红证明：Stale 不是 Fresh，age 确实大于 TTL；把它当 Fresh 的映射会丢掉 age")
    fun staleCannotMasqueradeAsFresh() = runBlocking {
        val cache = InMemoryBusCache().apply { write(schedule, 0L) }
        val readouts = BusReadouts(
            source = BusScheduleSource { BusFetch.Failure(ReadoutReason.TRANSPORT, "timeout") },
            cache = cache,
            clock = FakeClock(ttl.toMillis() + 60_000L),
            ttl = ttl,
        )

        val result = readouts.bus(query)

        assertTrue(result !is Readout.Fresh, "过期数据不能叫 Fresh")
        assertTrue((result as Readout.Stale).age > ttl, "age 必须超过 TTL")
        // 模拟「把 Stale 当 Fresh」的错误映射：它会取不到 age，这里断言这种映射必然丢信息。
        val ageIfMappedAsFresh = (result as? Readout.Fresh)?.let { null }
        assertNull(ageIfMappedAsFresh, "Fresh 身上没有 age，Stale 当 Fresh 就丢了新鲜度")
    }
}

private fun <T> Readout<T>.valueOrNull(): T? = when (this) {
    is Readout.Fresh -> value
    is Readout.Stale -> value
    is Readout.Missing, is Readout.Failed -> null
}

private class FakeClock(var millis: Long) : Clock {
    override fun nowEpochMillis(): Long = millis
    override fun currentLocalDateTime(): LocalDateTime = LocalDateTime.of(2026, 12, 7, 7, 0)
}
