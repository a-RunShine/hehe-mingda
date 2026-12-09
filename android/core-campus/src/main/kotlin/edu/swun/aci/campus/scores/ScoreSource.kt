package edu.swun.aci.campus.scores

/**
 * 成绩来源的返回语义。和 [ScoreCourse] 的 `score == null` 一样，
 * 「没出分」与「没取到 / 取失败」是两件事：
 * - [Ok] 表示接口正常响应，`published = false` 或课程分数为空都是正常未出分；
 * - [NoData] 表示没有可用的成绩数据（载荷不完整、学期未知），不是空成绩；
 * - [SessionExpired] / [TransportFailed] 是失败，上层要给验证或重试。
 */
sealed class ScoreFetch {
    data class Ok(val published: Boolean, val courses: List<ScoreCourse>) : ScoreFetch()

    data object NoData : ScoreFetch()

    data class SessionExpired(val detail: String) : ScoreFetch()

    data class TransportFailed(val detail: String) : ScoreFetch()
}

/** 成绩来源端口。生产实现走 [edu.swun.aci.signer.session.CampusSession]，测试用固定载荷。 */
fun interface ScoreSource {
    suspend fun load(term: ScoreTerm): ScoreFetch
}

/** 一条缓存成绩：board 本身 + 写入时间。时间由调用方给出，本模块不读墙钟。 */
data class CachedScores(
    val board: ScoreBoard,
    val fetchedAtEpochMillis: Long,
)

/** 成绩缓存端口。按学期分开存，读写都要显式处理「没有」与「损坏」。 */
interface ScoreCache {
    suspend fun load(term: ScoreTerm): CachedScores?

    suspend fun save(term: ScoreTerm, cached: CachedScores)
}

/**
 * 缓存存在但读不出来。与「没有缓存」是两件事：前者不能被静默回退成「首次运行」，
 * 否则损坏会表现为空成绩。
 */
class ScoreCacheCorruptException(message: String, cause: Throwable? = null) : Exception(message, cause)
