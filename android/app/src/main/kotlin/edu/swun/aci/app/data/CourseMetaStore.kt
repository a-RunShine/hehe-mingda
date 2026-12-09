package edu.swun.aci.app.data

import edu.swun.aci.signer.CourseMeta
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 课程元数据（真实学分 / 学时）的本地缓存。
 *
 * 数据只来自教务 `schedule/queryCourseInfo` 的真响应（`xf` / `xs`），
 * **不含教师姓名** —— 那个接口没有这个字段，见 [CourseMeta] 的说明。
 * 缓存坏了不参与签到判定：只退回「按节数近似学分」，所以损坏只当空处理。
 */
class CourseMetaStore(private val file: File) {

    @Serializable
    private data class Item(
        val kch: String,
        val kcm: String,
        val xf: Double,
        val xs: Int,
    )

    @Serializable
    private data class Envelope(
        val term: String,
        val fetchedAtEpochMillis: Long,
        val items: List<Item>,
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun save(term: String, metas: List<CourseMeta>, nowEpochMillis: Long) {
        file.parentFile?.mkdirs()
        val envelope = Envelope(
            term = term,
            fetchedAtEpochMillis = nowEpochMillis,
            items = metas.map { Item(it.kch, it.kcm, it.credits, it.hours) },
        )
        val text = json.encodeToString(Envelope.serializer(), envelope)
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.writeText(text)
            tmp.delete()
        }
    }

    fun clear() {
        file.delete()
        File(file.parentFile, file.name + ".tmp").delete()
    }

    /** 读缓存；没有或坏了都返回空列表（学分缺失就退回近似，不该阻断界面）。 */
    fun load(): List<CourseMeta> {
        if (!file.exists()) return emptyList()
        return try {
            json.decodeFromString(Envelope.serializer(), file.readText())
                .items
                .map { CourseMeta(it.kch, it.kcm, it.xf, it.xs) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** 缓存里的学期码，用来判断「这是不是本学期的学分」。 */
    fun cachedTerm(): String = try {
        if (!file.exists()) "" else json.decodeFromString(Envelope.serializer(), file.readText()).term
    } catch (e: Exception) {
        ""
    }

    companion object {
        const val FILE_NAME = "course-meta.json"
    }
}
