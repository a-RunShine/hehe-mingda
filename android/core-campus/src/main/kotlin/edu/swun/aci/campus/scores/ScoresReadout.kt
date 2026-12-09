package edu.swun.aci.campus.scores

import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import java.time.Duration

/**
 * 成绩只读能力：取数 → 解析后的 board → 缓存 → 四态。
 *
 * 先读缓存：TTL 内直接给 [Readout.Fresh]，不请求网络；超过 TTL 才回源。
 *
 * - 回源成功：换成新 board、写回缓存、返回 [Readout.Fresh]；
 * - 回源返回「没有数据」：有旧数据给 [Readout.Stale]，没有就是 [Readout.Missing]；
 * - 回源失败（会话 / 网络）：有旧数据给 [Readout.Stale]，没有就是 [Readout.Failed]。
 *
 * 有旧数据时不把失败伪装成空：宁可让用户看到「数据较旧」。
 * 不读墙钟：`now` 由 [ScoreQuery] 传入。
 */
class ScoresReadout(
    private val source: ScoreSource,
    private val cache: ScoreCache,
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
) {

    suspend fun scores(query: ScoreQuery): Readout<ScoreBoard> {
        var corrupt = false
        val cached = try {
            cache.load(query.term)
        } catch (_: ScoreCacheCorruptException) {
            corrupt = true
            null
        }
        val ageMillis = cached?.let { (query.nowEpochMillis - it.fetchedAtEpochMillis).coerceAtLeast(0L) }
        if (cached != null && ageMillis != null && ageMillis <= ttlMillis) {
            return Readout.Fresh(cached.board)
        }

        return when (val fetched = source.load(query.term)) {
            is ScoreFetch.Ok -> {
                val board = ScoreBoard.of(
                    term = query.term,
                    published = fetched.published,
                    courses = fetched.courses,
                )
                cache.save(query.term, CachedScores(board, query.nowEpochMillis))
                Readout.Fresh(board)
            }
            ScoreFetch.NoData -> staleOrNull(cached, ageMillis)
                ?: Readout.Missing(if (corrupt) ReadoutReason.CORRUPT else ReadoutReason.NO_DATA)
            is ScoreFetch.SessionExpired -> staleOrNull(cached, ageMillis)
                ?: Readout.Failed(ReadoutReason.SESSION)
            is ScoreFetch.TransportFailed -> staleOrNull(cached, ageMillis)
                ?: Readout.Failed(ReadoutReason.TRANSPORT)
        }
    }

    private fun staleOrNull(cached: CachedScores?, ageMillis: Long?): Readout.Stale<ScoreBoard>? =
        if (cached != null && ageMillis != null) {
            Readout.Stale(cached.board, Duration.ofMillis(ageMillis))
        } else {
            null
        }

    companion object {
        /** 成绩变化不频繁；15 分钟内重复进入页面不重复打接口。 */
        const val DEFAULT_TTL_MILLIS: Long = 15 * 60 * 1000L
    }
}
