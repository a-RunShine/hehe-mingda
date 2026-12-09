package edu.swun.aci.app.data

import android.content.Context
import androidx.datastore.core.CorruptionException
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.SemesterSchedule
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 整学期课表的只读缓存（Slice 1）：课表页 / 首页洞察需要**整学期**，
 * 而 `signer-daily.json` 里只有当日快照。
 *
 * 为什么另起一个文件而不是给 DailyStateEnvelope 加字段：那边是严格 schema，
 * 加字段会逼着做一次迁移；而整学期缓存坏了最多是重新同步一次，
 * 不参与签到判定与去重，损坏只抛 [CorruptionException] 让界面提示重同步。
 *
 * **位置由本模块自己决定**：调用方只交出应用的 files 根目录（或直接交出 Context），
 * 不再拼 `signer_state/signer-semester.json`。这样改目录时不用追着四个调用点改，
 * 也不会出现某处漏改、读成另一个文件却静默当成「未同步」。
 *
 * 写入用「临时文件 + rename」：进程被杀也不会留下半截 JSON。
 * rename 失败（少见，例如跨卷）时退回覆盖写 —— 仍比留着旧数据强。
 */
class SemesterCache internal constructor(
    rootDir: File,
    private val rename: (File, File) -> Boolean = File::renameTo,
) {

    /** 生产入口：缓存与 DataStore 同目录（`filesDir/signer_state`）。 */
    constructor(context: Context) : this(context.applicationContext.filesDir)

    private val file: File = File(rootDir, DataStoreStateStore.DIR_NAME).resolve(FILE_NAME)

    @Serializable
    private data class Envelope(
        val term: String,
        val week: Int,
        val syncedAtEpochMillis: Long,
        val theory: List<CourseScheduleItemDto>,
        val change: List<CourseScheduleItemDto>,
        /**
         * 这学期是否已经问过 `queryScheduleDetail`。
         * 旧文件没有这个键时按 false 读：还没问过，缺教师才值得重拉一次。
         * 问过且服务端就是没给姓名时写成 true，避免每次前台同步都重拉整学期。
         */
        val teacherEnrichmentAttempted: Boolean = false,
    )

    private val json = Json { ignoreUnknownKeys = false; encodeDefaults = true }

    fun save(
        schedule: SemesterSchedule,
        term: String,
        week: Int,
        nowEpochMillis: Long,
        teacherEnrichmentAttempted: Boolean = false,
    ) {
        file.parentFile?.mkdirs()
        val envelope = Envelope(
            term = term,
            week = week,
            syncedAtEpochMillis = nowEpochMillis,
            theory = schedule.theorySchedule.map { CourseScheduleItemDto.from(it) },
            change = schedule.changeSchedule.map { CourseScheduleItemDto.from(it) },
            teacherEnrichmentAttempted = teacherEnrichmentAttempted,
        )
        val text = json.encodeToString(Envelope.serializer(), envelope)
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        if (!rename(tmp, file)) {
            // 覆盖写本身也可能失败（例如目标被别的进程占着）。失败照样清掉临时文件，
            // 否则下一次读到的可能是一个没人认领的半截 JSON。
            try {
                file.writeText(text)
            } finally {
                tmp.delete()
            }
        }
    }

    /** 没同步过返回 null（正常首装）；文件在但读不出来抛 CorruptionException。 */
    fun load(): CachedSemester? {
        if (!file.exists()) return null
        val envelope = try {
            json.decodeFromString(Envelope.serializer(), file.readText())
        } catch (e: Exception) {
            throw CorruptionException("整学期课表缓存损坏，请重新同步", e)
        }
        return CachedSemester(
            term = envelope.term,
            week = envelope.week,
            syncedAtEpochMillis = envelope.syncedAtEpochMillis,
            schedule = SemesterSchedule(
                theorySchedule = envelope.theory.map { it.toDomain() },
                changeSchedule = envelope.change.map { it.toDomain() },
            ),
            teacherEnrichmentAttempted = envelope.teacherEnrichmentAttempted,
        )
    }

    fun clear() {
        file.delete()
        File(file.parentFile, file.name + ".tmp").delete()
    }

    data class CachedSemester(
        val term: String,
        val week: Int,
        val syncedAtEpochMillis: Long,
        val schedule: SemesterSchedule,
        val teacherEnrichmentAttempted: Boolean = false,
    )

    companion object {
        /** 文件名属于模块内部实现：调用方只交根目录，不该知道它叫什么。 */
        private const val FILE_NAME = "signer-semester.json"
    }
}
