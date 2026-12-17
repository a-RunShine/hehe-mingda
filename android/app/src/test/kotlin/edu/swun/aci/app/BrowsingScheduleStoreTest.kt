package edu.swun.aci.app

import androidx.datastore.core.CorruptionException
import edu.swun.aci.app.data.BrowsingScheduleStore
import edu.swun.aci.app.data.SemesterCache
import edu.swun.aci.app.data.SemesterSyncWeekFailure
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.SemesterSchedule
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 浏览学期缓存的契约（Spec #53 第一期）：
 * 物理分仓、按学期原子写、损坏显式失败、清空全部，以及**绝不触碰**在读学期缓存。
 */
class BrowsingScheduleStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun course(name: String, teacher: String = "张三") = CourseScheduleItem(
        kcm = name,
        kbid = "KB-" + name.hashCode(),
        jxbid = "JXB-" + name.hashCode(),
        kssj = "08:30",
        jssj = "10:05",
        jasmc = "BX-202",
        skxq = 1,
        ksjc = "1",
        jsjc = "2",
        kch = "56050565",
        kxh = "01",
        zcmc = "1-16周",
        skzc = "1111111111111111",
        jxblx = "1",
        jsxm = teacher,
    )

    private fun schedule(vararg names: String) = SemesterSchedule(theorySchedule = names.map { course(it) })

    @Test
    fun `没缓存过的学期读出为空`() {
        val store = BrowsingScheduleStore(temp.newFolder("root"))
        assertNull(store.load("2026-2027-2"))
    }

    @Test
    fun `按学期写后新实例能读回且失败周明细保留`() {
        val root = temp.newFolder("root")
        val failures = listOf(SemesterSyncWeekFailure(3, "api_error", "第 3 周接口异常"))
        BrowsingScheduleStore(root).save(
            schedule = schedule("高等数学"),
            term = "2026-2027-2",
            maxWeek = 20,
            nowEpochMillis = 1_700_000_000_000L,
            weekFailures = failures,
        )

        val loaded = BrowsingScheduleStore(root).load("2026-2027-2")
        assertNotNull(loaded)
        assertEquals("2026-2027-2", loaded!!.term)
        assertEquals(20, loaded.maxWeek)
        assertEquals(1, loaded.schedule.theorySchedule.size)
        assertEquals(failures, loaded.weekFailures)
    }

    @Test
    fun `浏览学期缓存落在独立目录且与在读学期互不影响`() {
        val root = temp.newFolder("root")
        val active = SemesterCache(root)
        active.save(schedule("在读学期的课"), term = "2026-2027-1", week = 16, nowEpochMillis = 100L)

        val browsing = BrowsingScheduleStore(root)
        browsing.save(schedule("下学期的课"), term = "2026-2027-2", maxWeek = 20, nowEpochMillis = 200L)
        // 修改/清空浏览学期：在读学期缓存原样可读
        browsing.save(schedule("改过的"), term = "2026-2027-2", maxWeek = 20, nowEpochMillis = 300L)
        browsing.clearAll()

        assertTrue(File(root, "signer_state/signer-semester.json").isFile)
        val activeReloaded = SemesterCache(root).load()
        assertNotNull(activeReloaded)
        assertEquals("2026-2027-1", activeReloaded!!.term)
        assertEquals("在读学期的课", activeReloaded.schedule.theorySchedule.single().kcm)
        assertNull(browsing.load("2026-2027-2"))
    }

    @Test
    fun `写入浏览学期不残留临时文件`() {
        val root = temp.newFolder("root")
        BrowsingScheduleStore(root).save(
            schedule = schedule("高等数学"),
            term = "2026-2027-2",
            maxWeek = 20,
            nowEpochMillis = 1L,
        )
        val dir = File(root, "signer_state/browsing-semesters")
        val leftovers = dir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
        assertTrue(leftovers.isEmpty())
    }

    @Test
    fun `rename失败时退回覆盖写且能读回`() {
        val root = temp.newFolder("root")
        BrowsingScheduleStore(root) { _, _ -> false }.save(
            schedule = schedule("高等数学"),
            term = "2026-2027-2",
            maxWeek = 20,
            nowEpochMillis = 1L,
        )
        val loaded = BrowsingScheduleStore(root).load("2026-2027-2")
        assertNotNull(loaded)
        assertEquals("高等数学", loaded!!.schedule.theorySchedule.single().kcm)
    }

    @Test
    fun `文件损坏时显式失败而不是返回空`() {
        val root = temp.newFolder("root")
        val dir = File(root, "signer_state/browsing-semesters")
        dir.mkdirs()
        File(dir, "2026-2027-2.json").writeText("{ 这不是课表")

        assertThrows(CorruptionException::class.java) {
            BrowsingScheduleStore(root).load("2026-2027-2")
        }
    }

    @Test
    fun `cachedTerms 列出已缓存学期并跳过损坏文件`() {
        val root = temp.newFolder("root")
        val store = BrowsingScheduleStore(root)
        store.save(schedule("A"), term = "2026-2027-2", maxWeek = 20, nowEpochMillis = 1L)
        store.save(schedule("B"), term = "2025-2026-2", maxWeek = 20, nowEpochMillis = 1L)
        File(root, "signer_state/browsing-semesters/broken.json").writeText("not json")

        assertEquals(listOf("2025-2026-2", "2026-2027-2"), store.cachedTerms())
    }

    @Test
    fun `clearAll 清空全部浏览学期且容忍目录不存在`() {
        val root = temp.newFolder("root")
        val store = BrowsingScheduleStore(root)
        store.save(schedule("A"), term = "2026-2027-2", maxWeek = 20, nowEpochMillis = 1L)
        store.save(schedule("B"), term = "2025-2026-2", maxWeek = 20, nowEpochMillis = 1L)

        store.clearAll()
        assertEquals(emptyList<String>(), store.cachedTerms())
        assertNull(store.load("2026-2027-2"))

        BrowsingScheduleStore(temp.newFolder("missing")).clearAll()
    }

    @Test
    fun `学期代码规范化为安全文件名`() {
        assertEquals("2026-2027-2", BrowsingScheduleStore.safeTerm("2026-2027-2"))
        assertEquals("2026_2027_2", BrowsingScheduleStore.safeTerm("2026/2027 2"))
    }
}
