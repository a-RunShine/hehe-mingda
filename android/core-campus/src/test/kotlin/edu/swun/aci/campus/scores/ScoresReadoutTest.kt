package edu.swun.aci.campus.scores

import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * `ScoresReadout.scores` 的四态与缓存新鲜度（#353）。
 *
 * 四态是四件不同的事，不能合并：
 * - `Fresh`：TTL 内，直接展示；
 * - `Stale`：有旧数据但超过 TTL，展示旧值并标注「数据较旧」；
 * - `Missing(NO_DATA)`：从没同步过，空态 + 重新同步；
 * - `Failed(SESSION/TRANSPORT)`：拉取失败，验证卡或重试，不伪装成空成绩。
 *
 * 红证明：
 * - 把 `Missing` 改成 `Fresh(空 board)` → 「没有缓存且源无数据」测试红；
 * - 把 `Stale` 当 `Fresh` → 「缓存过期且拉取失败」与新鲜度测试红。
 *
 * 全部用例都不读墙钟：`now` 由 [ScoreQuery] 传入，缓存时间戳由测试直接给出。
 */
class ScoresReadoutTest {

    private val term = ScoreTerm("2026-2027-1", "2026-2027 第一学期")
    private val other = ScoreTerm("2025-2026-2", "2025-2026 第二学期")
    private val ttl = 60_000L

    private val published = ScoreBoard.of(
        term = term,
        published = true,
        courses = listOf(ScoreCourse("高等数学 A", "必修", 5.0, 92.0)),
    )

    private class ScriptedSource(var result: ScoreFetch) : ScoreSource {
        var calls = 0
        override suspend fun load(term: ScoreTerm): ScoreFetch {
            calls++
            return result
        }
    }

    private class MemoryCache : ScoreCache {
        val entries = mutableMapOf<String, CachedScores>()
        var saves = 0
        override suspend fun load(term: ScoreTerm): CachedScores? = entries[term.id]
        override suspend fun save(term: ScoreTerm, cached: CachedScores) {
            saves++
            entries[term.id] = cached
        }
    }

    private class CorruptCache : ScoreCache {
        var saves = 0
        override suspend fun load(term: ScoreTerm): CachedScores? =
            throw ScoreCacheCorruptException("成绩缓存损坏")

        override suspend fun save(term: ScoreTerm, cached: CachedScores) {
            saves++
        }
    }

    private fun readout(source: ScoreSource, cache: ScoreCache) =
        ScoresReadout(source = source, cache = cache, ttlMillis = ttl)

    @Test
    fun `没有缓存且源无数据时返回 Missing 而不是空成绩`() = runBlocking {
        val result = readout(
            ScriptedSource(ScoreFetch.NoData),
            MemoryCache(),
        ).scores(ScoreQuery(term, nowEpochMillis = 1_000_000))

        assertInstanceOf(Readout.Missing::class.java, result)
        assertEquals(ReadoutReason.NO_DATA, (result as Readout.Missing).reason)
    }

    @Test
    fun `没有缓存且传输失败时返回 Failed 而不是空成绩`() = runBlocking {
        val transport = readout(
            ScriptedSource(ScoreFetch.TransportFailed("连接超时")),
            MemoryCache(),
        ).scores(ScoreQuery(term, nowEpochMillis = 1_000_000))
        assertEquals(ReadoutReason.TRANSPORT, (transport as Readout.Failed).reason)

        val session = readout(
            ScriptedSource(ScoreFetch.SessionExpired("会话失效")),
            MemoryCache(),
        ).scores(ScoreQuery(term, nowEpochMillis = 1_000_000))
        assertEquals(ReadoutReason.SESSION, (session as Readout.Failed).reason)
    }

    @Test
    fun `未出分是正常状态_返回 Fresh 的空概览`() = runBlocking {
        val source = ScriptedSource(ScoreFetch.Ok(published = false, courses = emptyList()))
        val result = readout(source, MemoryCache())
            .scores(ScoreQuery(term, nowEpochMillis = 1_000_000))

        val fresh = assertInstanceOf(Readout.Fresh::class.java, result)
        val board = fresh.value as ScoreBoard
        assertEquals(false, board.published)
        assertEquals(null, board.average)
    }

    @Test
    fun `TTL 内的缓存直接返回 Fresh 且不再请求源`() = runBlocking {
        val cache = MemoryCache()
        cache.entries[term.id] = CachedScores(published, fetchedAtEpochMillis = 1_000_000)
        val source = ScriptedSource(ScoreFetch.TransportFailed("不该被调用"))

        val result = readout(source, cache)
            .scores(ScoreQuery(term, nowEpochMillis = 1_000_000 + ttl))

        assertInstanceOf(Readout.Fresh::class.java, result)
        assertEquals(0, source.calls)
    }

    @Test
    fun `缓存过期且拉取失败时返回 Stale 并带上年龄`() = runBlocking {
        val cache = MemoryCache()
        cache.entries[term.id] = CachedScores(published, fetchedAtEpochMillis = 1_000_000)
        val now = 1_000_000 + ttl + 30_000

        val result = readout(
            ScriptedSource(ScoreFetch.TransportFailed("连接超时")),
            cache,
        ).scores(ScoreQuery(term, nowEpochMillis = now))

        val stale = assertInstanceOf(Readout.Stale::class.java, result)
        assertEquals(published, stale.value)
        assertEquals(ttl + 30_000L, stale.age.toMillis())
    }

    @Test
    fun `缓存过期但拉取成功时换成新数据并写回缓存`() = runBlocking {
        val cache = MemoryCache()
        cache.entries[term.id] = CachedScores(published, fetchedAtEpochMillis = 1_000_000)
        val freshBoard = ScoreBoard.of(
            term,
            published = true,
            courses = listOf(ScoreCourse("数据结构", "必修", 4.0, 95.0)),
        )
        val source = ScriptedSource(
            ScoreFetch.Ok(published = true, courses = freshBoard.courses),
        )
        val now = 1_000_000 + ttl + 1

        val result = readout(source, cache).scores(ScoreQuery(term, nowEpochMillis = now))

        val value = assertInstanceOf(Readout.Fresh::class.java, result).value as ScoreBoard
        assertEquals(95.0, value.average)
        assertEquals(now, cache.entries.getValue(term.id).fetchedAtEpochMillis)
        assertEquals(1, cache.saves)
    }

    @Test
    fun `没有缓冲时成功拉取会写缓存`() = runBlocking {
        val cache = MemoryCache()
        val source = ScriptedSource(
            ScoreFetch.Ok(
                published = true,
                courses = listOf(ScoreCourse("高等数学 A", "必修", 5.0, 92.0)),
            ),
        )

        readout(source, cache).scores(ScoreQuery(term, nowEpochMillis = 42_000))

        assertEquals(42_000L, cache.entries.getValue(term.id).fetchedAtEpochMillis)
    }

    @Test
    fun `缓存损坏且源无数据时显式报损坏_不静默回退成空成绩`() = runBlocking {
        val result = readout(
            ScriptedSource(ScoreFetch.NoData),
            CorruptCache(),
        ).scores(ScoreQuery(term, nowEpochMillis = 1_000_000))

        val missing = assertInstanceOf(Readout.Missing::class.java, result)
        assertEquals(ReadoutReason.CORRUPT, missing.reason)
    }

    @Test
    fun `缓存损坏但拉取成功时重建缓存`() = runBlocking {
        val cache = CorruptCache()
        val source = ScriptedSource(
            ScoreFetch.Ok(
                published = true,
                courses = listOf(ScoreCourse("高等数学 A", "必修", 5.0, 92.0)),
            ),
        )

        val result = readout(source, cache).scores(ScoreQuery(term, nowEpochMillis = 7_000))

        assertInstanceOf(Readout.Fresh::class.java, result)
        assertEquals(1, cache.saves)
    }

    @Test
    fun `缓存损坏且拉取失败时按失败原因处理`() = runBlocking {
        val result = readout(
            ScriptedSource(ScoreFetch.TransportFailed("连接超时")),
            CorruptCache(),
        ).scores(ScoreQuery(term, nowEpochMillis = 1_000_000))

        assertEquals(ReadoutReason.TRANSPORT, (result as Readout.Failed).reason)
    }

    @Test
    fun `不同学期各自缓存互不影响`() = runBlocking {
        val cache = MemoryCache()
        cache.entries[other.id] = CachedScores(
            ScoreBoard.of(other, published = false, courses = emptyList()),
            fetchedAtEpochMillis = 1_000_000,
        )
        val source = ScriptedSource(
            ScoreFetch.Ok(
                published = true,
                courses = listOf(ScoreCourse("数据结构", "必修", 4.0, 95.0)),
            ),
        )

        readout(source, cache).scores(ScoreQuery(term, nowEpochMillis = 1_000_000))

        assertTrue(cache.entries.containsKey(other.id))
        assertEquals(2, cache.entries.size)
    }
}
