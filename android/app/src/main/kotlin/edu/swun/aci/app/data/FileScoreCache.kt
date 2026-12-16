package edu.swun.aci.app.data

import android.content.Context
import edu.swun.aci.campus.scores.CachedScores
import edu.swun.aci.campus.scores.ScoreBoard
import edu.swun.aci.campus.scores.ScoreCache
import edu.swun.aci.campus.scores.ScoreCacheCorruptException
import edu.swun.aci.campus.scores.ScoreCourse
import edu.swun.aci.campus.scores.ScoreTerm
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 持久化成绩缓存（#366）：按学期分开落盘；文件损坏抛出 [ScoreCacheCorruptException]
 * 而不是装成「还没出分」。
 */
class FileScoreCache(
    private val cacheDir: File,
) : ScoreCache {

    constructor(context: Context) : this(File(context.filesDir, "campus-scores-cache"))

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = false }

    @Serializable
    private data class CourseDto(
        val name: String,
        val category: String,
        val credit: Double,
        val score: Double?,
    )

    @Serializable
    private data class EntryDto(
        val termId: String,
        val termName: String,
        val published: Boolean,
        val fetchedAtEpochMillis: Long,
        val courses: List<CourseDto>,
    )

    override suspend fun load(term: ScoreTerm): CachedScores? = synchronized(lock) {
        val file = fileFor(term)
        if (!file.isFile) return null
        return try {
            val dto = json.decodeFromString<EntryDto>(file.readText(Charsets.UTF_8))
            val courses = dto.courses.map {
                ScoreCourse(
                    name = it.name,
                    category = it.category,
                    credits = it.credit,
                    score = it.score,
                )
            }
            CachedScores(
                board = ScoreBoard.of(
                    term = ScoreTerm(dto.termId, dto.termName),
                    published = dto.published,
                    courses = courses,
                ),
                fetchedAtEpochMillis = dto.fetchedAtEpochMillis,
            )
        } catch (e: Exception) {
            throw ScoreCacheCorruptException("成绩缓存损坏：${e.javaClass.simpleName}")
        }
    }

    override suspend fun save(term: ScoreTerm, cached: CachedScores) = synchronized(lock) {
        if (!cacheDir.exists()) cacheDir.mkdirs()
        val dto = EntryDto(
            termId = term.id,
            termName = term.name,
            published = cached.board.published,
            fetchedAtEpochMillis = cached.fetchedAtEpochMillis,
            courses = cached.board.courses.map {
                CourseDto(
                    name = it.name,
                    category = it.category,
                    credit = it.credits,
                    score = it.score,
                )
            },
        )
        fileFor(term).writeText(json.encodeToString(dto), Charsets.UTF_8)
    }

    /** 清空全部学期的成绩缓存（退出登录 / 切换账号时调用，避免看到上一账号的成绩）。 */
    fun clearAll() = synchronized(lock) {
        if (!cacheDir.exists()) return@synchronized
        cacheDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    private fun fileFor(term: ScoreTerm): File {
        val safeId = term.id.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return File(cacheDir, "$safeId.json")
    }
}
