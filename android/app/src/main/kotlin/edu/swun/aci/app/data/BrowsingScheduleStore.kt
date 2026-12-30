package edu.swun.aci.app.data

import android.content.Context
import androidx.datastore.core.CorruptionException
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.SemesterSchedule
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 浏览学期课表缓存（Spec #53 第一期，方案 A 物理分仓）。
 *
 * 为什么单独一个目录而不是塞进 [SemesterCache]：`signer-semester.json` 只属于
 * 「在读 / 值守学期」，自动值守兜底、首页今日课表、桌面小组件、学期洞察与校历圆点
 * 都从那里读。把浏览学期写进同一份文件，任何一次写入异常或并发竞争都可能带偏值守。
 * 物理分仓后，浏览学期按学期代码各落一个文件，单个学期损坏只影响它自己。
 *
 * 写入策略与 [SemesterCache] 同源：临时文件 + 原子重命名（失败退回覆盖写并清临时文件）。
 * 文件存在但读不出来时抛 [CorruptionException]，不静默当成「没缓存」。
 */
class BrowsingScheduleStore internal constructor(
    rootDir: File,
    private val rename: (File, File) -> Boolean = File::renameTo,
) {

    /** 生产入口：与其它状态同根（`filesDir/signer_state/browsing-semesters/`）。 */
    constructor(context: Context) : this(context.applicationContext.filesDir)

    private val dir: File = File(rootDir, DataStoreStateStore.DIR_NAME).resolve(DIR_NAME)

    @Serializable
    private data class Envelope(
        val term: String,
        val maxWeek: Int,
        val syncedAtEpochMillis: Long,
        val theory: List<CourseScheduleItemDto>,
        val change: List<CourseScheduleItemDto>,
        /** 上次拉取里失败周的明细（周次 + 四态 + 脱敏说明），供界面如实提示。 */
        val weekFailures: List<WeekFailureDto> = emptyList(),
        val fromAcademicSystem: Boolean = false,
    )

    @Serializable
    private data class WeekFailureDto(
        val week: Int,
        val stateWire: String,
        val detail: String,
    )

    private val json = Json { ignoreUnknownKeys = false; encodeDefaults = true }

    /** 写入某个浏览学期的整学期课表；`term` 会先规范化成安全文件名。 */
    fun save(
        schedule: SemesterSchedule,
        term: String,
        maxWeek: Int,
        nowEpochMillis: Long,
        weekFailures: List<SemesterSyncWeekFailure> = emptyList(),
        fromAcademicSystem: Boolean = false,
    ) {
        val key = safeTerm(term)
        dir.mkdirs()
        val file = File(dir, "$key.json")
        val envelope = Envelope(
            term = term,
            maxWeek = maxWeek,
            syncedAtEpochMillis = nowEpochMillis,
            theory = schedule.theorySchedule.map { CourseScheduleItemDto.from(it) },
            change = schedule.changeSchedule.map { CourseScheduleItemDto.from(it) },
            fromAcademicSystem = fromAcademicSystem,
            weekFailures = weekFailures.map {
                WeekFailureDto(it.week, it.stateWire, it.detail)
            },
        )
        val text = json.encodeToString(Envelope.serializer(), envelope)
        val tmp = File(dir, "$key.json.tmp")
        tmp.writeText(text)
        if (!rename(tmp, file)) {
            try {
                file.writeText(text)
            } finally {
                tmp.delete()
            }
        }
    }

    /** 没缓存返回 null；文件在但读不出来抛 [CorruptionException]。 */
    fun load(term: String): CachedBrowsing? {
        val file = File(dir, "${safeTerm(term)}.json")
        if (!file.isFile) return null
        val envelope = try {
            json.decodeFromString(Envelope.serializer(), file.readText())
        } catch (e: Exception) {
            throw CorruptionException("浏览学期课表缓存损坏（$term），请重新拉取", e)
        }
        return CachedBrowsing(
            term = envelope.term,
            maxWeek = envelope.maxWeek,
            syncedAtEpochMillis = envelope.syncedAtEpochMillis,
            schedule = SemesterSchedule(
                theorySchedule = envelope.theory.map { it.toDomain() },
                changeSchedule = envelope.change.map { it.toDomain() },
            ),
            fromAcademicSystem = envelope.fromAcademicSystem,
            weekFailures = envelope.weekFailures.map {
                SemesterSyncWeekFailure(it.week, it.stateWire, it.detail)
            },
        )
    }

    /** 已缓存过的浏览学期原值（排序后返回；损坏的文件跳过，不阻断其它学期）。 */
    fun cachedTerms(): List<String> {
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles()
            .orEmpty()
            .filter { it.isFile && it.name.endsWith(".json") }
            .mapNotNull { f ->
                runCatching {
                    val env = json.decodeFromString(Envelope.serializer(), f.readText())
                    env.term.takeIf { it.isNotBlank() }
                }.getOrNull()
            }
            .distinct()
            .sorted()
    }

    /** 清空全部浏览学期缓存（退出登录 / 切换账号时调用）。 */
    fun clearAll() {
        if (!dir.exists()) return
        dir.listFiles()?.forEach { it.deleteRecursively() }
    }

    data class CachedBrowsing(
        val term: String,
        val maxWeek: Int,
        val syncedAtEpochMillis: Long,
        val schedule: SemesterSchedule,
        val weekFailures: List<SemesterSyncWeekFailure> = emptyList(),
        val fromAcademicSystem: Boolean = false,
    )

    companion object {
        private const val DIR_NAME = "browsing-semesters"

        /** 学期代码 → 安全文件名：与按学期分文件的成绩缓存同一口径。 */
        fun safeTerm(term: String): String =
            term.trim().replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "_" }
    }
}

/** 浏览学期拉取里某一周的失败明细（纯数据，避免 app 层直接依赖 core-signer 的枚举线格式）。 */
data class SemesterSyncWeekFailure(
    val week: Int,
    val stateWire: String,
    val detail: String,
)
