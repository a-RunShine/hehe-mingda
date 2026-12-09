package edu.swun.aci.app

import androidx.datastore.core.CorruptionException
import edu.swun.aci.app.data.SemesterCache
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.SemesterSchedule
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 整学期课表缓存的契约（JVM 单测，不需要设备）。
 *
 * 钉两类事：一是字段往返（DTO 少一个字段时，内存对象看起来一切正常，
 * 只有写过再读回来才会露馅）；二是「文件在哪、坏了算什么」由缓存模块自己决定，
 * 调用方只交出根目录。
 */
class SemesterCacheTest {

    @get:Rule
    val temp = TemporaryFolder()

    /** 磁盘上的固定位置是升级兼容契约：老用户已同步的课表必须在升级后仍被读到。 */
    private val cacheRelativePath = "signer_state/signer-semester.json"

    private fun course(
        name: String,
        teacher: String = "",
        day: Int = 1,
        start: String = "1",
        end: String = "2",
    ) = CourseScheduleItem(
        kcm = name,
        kbid = "KB-" + name.hashCode(),
        jxbid = "JXB-" + name.hashCode(),
        kssj = "08:30",
        jssj = "10:05",
        jasmc = "BX-202",
        skxq = day,
        ksjc = start,
        jsjc = end,
        kch = "56050565",
        kxh = "01",
        zcmc = "1-16周",
        skzc = "1111111111111111",
        jxblx = "1",
        jsxm = teacher,
    )

    @Test
    fun `从未同步过时读出为空`() {
        val cache = SemesterCache(temp.newFolder("root"))
        assertNull(cache.load())
    }

    @Test
    fun `同一根目录下写后新实例能读回`() {
        val root = temp.newFolder("root")
        SemesterCache(root).save(
            SemesterSchedule(theorySchedule = listOf(course("高等数学", teacher = "张三"))),
            term = "2026-2027-1",
            week = 13,
            nowEpochMillis = 1_700_000_000_000L,
        )

        val loaded = SemesterCache(root).load()
        assertNotNull(loaded)
        assertEquals("2026-2027-1", loaded!!.term)
        assertEquals(13, loaded.week)
        assertEquals("张三", loaded.schedule.theorySchedule.single().jsxm)
    }

    @Test
    fun `缓存落在状态目录下的固定文件名`() {
        val root = temp.newFolder("root")
        SemesterCache(root).save(
            SemesterSchedule(theorySchedule = listOf(course("高等数学"))),
            term = "2026-2027-1",
            week = 13,
            nowEpochMillis = 1_700_000_000_000L,
        )

        assertTrue(File(root, cacheRelativePath).isFile)
    }

    @Test
    fun `正常写不残留临时文件`() {
        val root = temp.newFolder("root")
        SemesterCache(root).save(
            SemesterSchedule(theorySchedule = listOf(course("高等数学"))),
            term = "2026-2027-1",
            week = 13,
            nowEpochMillis = 1_700_000_000_000L,
        )

        assertNoTempFiles(root)
    }

    @Test
    fun `文件损坏时显式失败`() {
        val root = temp.newFolder("root")
        val file = File(root, cacheRelativePath)
        file.parentFile!!.mkdirs()
        file.writeText("{ 这不是一份课表")

        assertThrows(CorruptionException::class.java) { SemesterCache(root).load() }
    }

    @Test
    fun `rename失败时退回覆盖写且能读回`() {
        val root = temp.newFolder("root")
        SemesterCache(root) { _, _ -> false }.save(
            SemesterSchedule(theorySchedule = listOf(course("高等数学", teacher = "张三"))),
            term = "2026-2027-1",
            week = 13,
            nowEpochMillis = 1_700_000_000_000L,
            teacherEnrichmentAttempted = true,
        )

        val loaded = SemesterCache(root).load()
        assertNotNull(loaded)
        assertEquals("张三", loaded!!.schedule.theorySchedule.single().jsxm)
        assertEquals(true, loaded.teacherEnrichmentAttempted)
        assertNoTempFiles(root)
    }

    @Test
    fun `回退写也失败时不留下临时文件`() {
        val root = temp.newFolder("root")
        // 用目录占住缓存文件名：rename 被注入成失败后，覆盖写也写不进去。
        File(root, cacheRelativePath).mkdirs()

        assertThrows(IOException::class.java) {
            SemesterCache(root) { _, _ -> false }.save(
                SemesterSchedule(theorySchedule = listOf(course("高等数学"))),
                term = "2026-2027-1",
                week = 13,
                nowEpochMillis = 1_700_000_000_000L,
            )
        }
        assertNoTempFiles(root)
    }

    /** 临时文件是原子写的中间产物，写完就罢，不该留在磁盘上。 */
    private fun assertNoTempFiles(root: File) {
        val leftovers = File(root, "signer_state").list()!!.filter { it.endsWith(".tmp") }
        assertEquals(emptyList<String>(), leftovers)
    }

    @Test
    fun `教师姓名经缓存写读往返不丢`() {
        val cache = SemesterCache(temp.newFolder("root"))
        cache.save(
            SemesterSchedule(theorySchedule = listOf(course("高等数学", teacher = "张三"))),
            term = "2026-2027-1",
            week = 13,
            nowEpochMillis = 1_700_000_000_000L,
        )

        val loaded = cache.load()
        assertNotNull(loaded)
        assertEquals("张三", loaded!!.schedule.theorySchedule.single().jsxm)
    }

    @Test
    fun `缺教师字段时平稳留空且整份缓存仍可读`() {
        val cache = SemesterCache(temp.newFolder("root"))
        cache.save(
            SemesterSchedule(
                theorySchedule = listOf(course("线性代数", teacher = "")),
                changeSchedule = listOf(course("体育", teacher = "李四", day = 4)),
            ),
            term = "2026-2027-1",
            week = 13,
            nowEpochMillis = 1_700_000_000_000L,
        )

        val loaded = cache.load()!!
        assertEquals("", loaded.schedule.theorySchedule.single().jsxm)
        assertEquals("李四", loaded.schedule.changeSchedule.single().jsxm)
    }

    @Test
    fun `旧缓存没有jsxm键也能读出来`() {
        val root = temp.newFolder("root")
        val file = File(root, cacheRelativePath)
        file.parentFile!!.mkdirs()
        file.writeText(
            """
            {"term":"2026-2027-1","week":13,"syncedAtEpochMillis":1700000000000,
             "theory":[{"kcm":"旧数据","kbid":"KB1","jxbid":"JXB1","kssj":"08:30","jssj":"09:15",
                        "jasmc":"BX-202","jasdm":null,"skxq":1,"ksjc":"1","jsjc":"2",
                        "kch":"56050565","kxh":"01","zcmc":"1-16周","skzc":"1111111111111111",
                        "jxblx":"1"}],
             "change":[]}
            """.trimIndent(),
        )

        val loaded = SemesterCache(root).load()
        assertNotNull("旧缓存不该被判成损坏", loaded)
        assertEquals("旧数据", loaded!!.schedule.theorySchedule.single().kcm)
        assertEquals("", loaded.schedule.theorySchedule.single().jsxm)
        assertEquals(false, loaded.teacherEnrichmentAttempted)
    }

    @Test
    fun `问过教师的标记能写读往返`() {
        val cache = SemesterCache(temp.newFolder("root"))
        cache.save(
            SemesterSchedule(theorySchedule = listOf(course("高等数学"))),
            term = "2026-2027-1",
            week = 13,
            nowEpochMillis = 1_700_000_000_000L,
            teacherEnrichmentAttempted = true,
        )

        val loaded = cache.load()
        assertNotNull(loaded)
        assertEquals(true, loaded!!.teacherEnrichmentAttempted)
    }
}
