package edu.swun.aci.campus.rooms

import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * `CampusReadouts.emptyRooms` 的外部 seam：四态、缓存新鲜度与空列表语义。
 *
 * 来源和缓存都是端口；测试只注入脚本化来源与内存缓存，不碰网络、不读墙钟。
 */
class CampusReadoutsTest {

    private val now = Instant.parse("2026-12-08T02:00:00Z")
    private val date = LocalDate.of(2026, 12, 8)
    private val ttl = Duration.ofMinutes(10)

    private fun query(
        campus: Campus = Campus.AIRPORT,
        slot: SlotRange = SlotRange(1, 2),
        forceRefresh: Boolean = false,
    ) = EmptyRoomQuery(campus, date, slot, forceRefresh)

    private fun readout(
        source: EmptyRoomSource,
        cache: EmptyRoomCache = MemoryEmptyRoomCache(),
    ) = CachedEmptyRoomsReadout(source = source, cache = cache, ttl = ttl)

    @Test
    @DisplayName("来源成功但一间空教室都没有：Fresh(empty)，不是 Missing")
    fun emptyResultIsFreshNotMissing() = runBlocking {
        val source = ScriptedEmptyRoomSource(EmptyRoomFetch.Ok(emptyList()))

        val result = readout(source).emptyRooms(query(), now)

        val fresh = assertInstanceOf(Readout.Fresh::class.java, result)
        assertTrue((fresh.value as EmptyRoomBoard).isEmpty, "空 board 必须是 Fresh(empty)")
    }

    @Test
    @DisplayName("当前节次没有空闲教室时返回空列表，由页面给「查看下一节」")
    fun currentSlotWithoutRoomsReturnsEmptyBoard() = runBlocking {
        val source = ScriptedEmptyRoomSource(EmptyRoomFetch.Ok(emptyList()))

        val result = readout(source).emptyRooms(query(slot = SlotRange(11, 12)), now)

        val board = assertInstanceOf(Readout.Fresh::class.java, result).value as EmptyRoomBoard
        assertEquals(SlotRange(11, 12), board.slot)
        assertEquals(0, board.roomCount)
    }

    @Test
    @DisplayName("来源成功有空教室：Fresh(board)，并写进缓存")
    fun successfulFetchWritesCache() = runBlocking {
        val source = ScriptedEmptyRoomSource(
            EmptyRoomFetch.Ok(listOf(EmptyRoomRecord("博学楼", "A 区", "201"))),
        )
        val cache = MemoryEmptyRoomCache()

        val result = readout(source, cache).emptyRooms(query(), now)

        val board = assertInstanceOf(Readout.Fresh::class.java, result).value as EmptyRoomBoard
        assertEquals(1, board.roomCount)
        assertEquals(board, cache.read(EmptyRoomKey(Campus.AIRPORT, date, SlotRange(1, 2)))?.board)
    }

    @Test
    @DisplayName("从没同步过：Missing(NO_DATA)，不能冒充空列表")
    fun notSyncedIsMissing() = runBlocking {
        val result = readout(ScriptedEmptyRoomSource(EmptyRoomFetch.NotSynced)).emptyRooms(query(), now)

        val missing = assertInstanceOf(Readout.Missing::class.java, result)
        assertEquals(ReadoutReason.NO_DATA, missing.reason)
    }

    @Test
    @DisplayName("会话失效：Failed(SESSION)，不能伪装成空列表")
    fun sessionExpiredIsFailedSession() = runBlocking {
        val result = readout(ScriptedEmptyRoomSource(EmptyRoomFetch.SessionExpired))
            .emptyRooms(query(), now)

        val failed = assertInstanceOf(Readout.Failed::class.java, result)
        assertEquals(ReadoutReason.SESSION, failed.reason)
    }

    @Test
    @DisplayName("网络/解析失败：Failed(TRANSPORT)，不能伪装成空列表")
    fun transportFailureIsFailedTransport() = runBlocking {
        val result = readout(ScriptedEmptyRoomSource(EmptyRoomFetch.TransportFailed()))
            .emptyRooms(query(), now)

        val failed = assertInstanceOf(Readout.Failed::class.java, result)
        assertEquals(ReadoutReason.TRANSPORT, failed.reason)
    }

    @Test
    @DisplayName("缓存还在 TTL 内：Fresh，且不重新请求来源")
    fun freshCacheDoesNotHitSource() = runBlocking {
        val cache = MemoryEmptyRoomCache()
        val cached = EmptyRoomBoard.of(
            Campus.AIRPORT, date, SlotRange(1, 2),
            listOf(EmptyRoomRecord("博学楼", "A 区", "201")),
        )
        cache.write(EmptyRoomKey(Campus.AIRPORT, date, SlotRange(1, 2)), cached, now.minusSeconds(60))
        val source = ScriptedEmptyRoomSource(EmptyRoomFetch.TransportFailed())

        val result = readout(source, cache).emptyRooms(query(), now)

        assertEquals(cached, assertInstanceOf(Readout.Fresh::class.java, result).value)
        assertEquals(0, source.calls, "TTL 内不该再打来源")
    }

    @Test
    @DisplayName("缓存超过 TTL：Stale(board, age)，不把旧数据当新数据")
    fun expiredCacheIsStaleWithAge() = runBlocking {
        val cache = MemoryEmptyRoomCache()
        val cached = EmptyRoomBoard.of(
            Campus.AIRPORT, date, SlotRange(1, 2),
            listOf(EmptyRoomRecord("博学楼", "A 区", "201")),
        )
        cache.write(EmptyRoomKey(Campus.AIRPORT, date, SlotRange(1, 2)), cached, now.minus(Duration.ofMinutes(30)))
        val source = ScriptedEmptyRoomSource(EmptyRoomFetch.TransportFailed())

        val result = readout(source, cache).emptyRooms(query(), now)

        val stale = assertInstanceOf(Readout.Stale::class.java, result)
        assertEquals(cached, stale.value)
        assertEquals(Duration.ofMinutes(30), stale.age)
        assertEquals(0, source.calls, "过期数据先按 Stale 返回，刷新由用户动作触发")
    }

    @Test
    @DisplayName("强制刷新绕过旧缓存，成功后覆盖成 Fresh")
    fun forceRefreshBypassesCache() = runBlocking {
        val cache = MemoryEmptyRoomCache()
        val old = EmptyRoomBoard.of(Campus.AIRPORT, date, SlotRange(1, 2), emptyList())
        cache.write(EmptyRoomKey(Campus.AIRPORT, date, SlotRange(1, 2)), old, now.minus(Duration.ofMinutes(30)))
        val source = ScriptedEmptyRoomSource(
            EmptyRoomFetch.Ok(listOf(EmptyRoomRecord("明德楼", "C 区", "202"))),
        )

        val result = readout(source, cache).emptyRooms(query(forceRefresh = true), now)

        val board = assertInstanceOf(Readout.Fresh::class.java, result).value as EmptyRoomBoard
        assertEquals(1, board.roomCount)
        assertEquals(1, source.calls)
    }

    @Test
    @DisplayName("缓存按校区 / 日期 / 节次分键，别的条件不串数据")
    fun cacheIsKeyedByCampusDateAndSlot() = runBlocking {
        val cache = MemoryEmptyRoomCache()
        cache.write(
            EmptyRoomKey(Campus.AIRPORT, date, SlotRange(1, 2)),
            EmptyRoomBoard.of(Campus.AIRPORT, date, SlotRange(1, 2), emptyList()),
            now,
        )
        val source = ScriptedEmptyRoomSource(
            EmptyRoomFetch.Ok(listOf(EmptyRoomRecord("慧智楼", "东区", "101"))),
        )

        val result = readout(source, cache)
            .emptyRooms(query(campus = Campus.WUHOU, slot = SlotRange(3, 4)), now)

        assertEquals(1, source.calls, "换了校区与节次就不能命中旧缓存")
        assertEquals(1, (assertInstanceOf(Readout.Fresh::class.java, result).value as EmptyRoomBoard).roomCount)
    }

    @Test
    @DisplayName("强制刷新失败时保留旧缓存，返回 Failed 而不是假 Fresh")
    fun failedRefreshReturnsFailedAndKeepsCache() = runBlocking {
        val cache = MemoryEmptyRoomCache()
        val key = EmptyRoomKey(Campus.AIRPORT, date, SlotRange(1, 2))
        cache.write(key, EmptyRoomBoard.of(Campus.AIRPORT, date, SlotRange(1, 2), emptyList()), now.minusSeconds(30))
        val source = ScriptedEmptyRoomSource(EmptyRoomFetch.TransportFailed())

        val result = readout(source, cache).emptyRooms(query(forceRefresh = true), now)

        assertEquals(ReadoutReason.TRANSPORT, assertInstanceOf(Readout.Failed::class.java, result).reason)
        assertTrue(cache.read(key) != null, "刷新失败不能顺手清掉可用缓存")
    }
}

/** 脚本化来源：按顺序返回结果，并记录调用次数。 */
private class ScriptedEmptyRoomSource(vararg results: EmptyRoomFetch) : EmptyRoomSource {
    private val queue = ArrayDeque(results.toList())
    var calls: Int = 0
        private set

    override suspend fun fetch(query: EmptyRoomQuery): EmptyRoomFetch {
        calls++
        return if (queue.size > 1) queue.removeFirst() else queue.first()
    }
}
