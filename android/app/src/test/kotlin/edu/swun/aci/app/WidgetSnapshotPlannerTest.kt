package edu.swun.aci.app

import edu.swun.aci.app.widget.WidgetKind
import edu.swun.aci.app.widget.WidgetLesson
import edu.swun.aci.app.widget.WidgetSnapshotPlanner
import edu.swun.aci.app.widget.WidgetSurface
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.SignRecord
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 桌面组件这一屏怎么从「今天的课 + 已签记录」算出来。
 *
 * 不读安装包课表，也不猜。已签只认 [SignRecord] 的课程名和日期。
 */
class WidgetSnapshotPlannerTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val today: LocalDate = LocalDate.of(2026, 12, 2)

    private val math = WidgetLesson(
        name = "高等数学",
        room = "BX-202",
        startMinutes = 510,
        endMinutes = 555,
        startLabel = "08:30",
        periodLabel = "第1节",
    )

    private val linear = WidgetLesson(
        name = "线性代数",
        room = "BX-203",
        startMinutes = 625,
        endMinutes = 670,
        startLabel = "10:25",
        periodLabel = "第3节",
    )

    @Test
    fun `没登录时两款组件都是未登录空态，即使手里有课`() {
        for (surface in WidgetSurface.entries) {
            val snap = build(surface, authenticated = false, lessons = listOf(math), nowMinutes = 12 * 60)
            assertEquals(WidgetKind.NO_DATA, snap.status.kind)
            assertEquals("还没登录", snap.status.title)
            assertTrue(snap.today.isEmpty())
            assertEquals("", snap.rightHeader)
            assertTrue(snap.spoken.contains("还没登录"))
            assertFalse(snap.spoken.contains("漏签"))
            assertFalse(snap.spoken.contains("高等数学"))
        }
    }

    @Test
    fun `登录了但没同步课表时是未同步空态`() {
        for (surface in WidgetSurface.entries) {
            val snap = build(surface, scheduleSynced = false, lessons = listOf(math))
            assertEquals(WidgetKind.NO_DATA, snap.status.kind)
            assertEquals("还没同步课表", snap.status.title)
            assertTrue(snap.today.isEmpty())
            assertTrue(snap.spoken.contains("还没同步课表"))
        }
    }

    @Test
    fun `自动值守关闭时签到版进入已关闭空态，纯课表版仍显示今天的课`() {
        val sign = build(WidgetSurface.SIGN, dutyEnabled = false, nowMinutes = 12 * 60)
        assertEquals(WidgetKind.SERVICE_OFF, sign.status.kind)
        assertEquals("自动值守已关闭", sign.status.title)
        assertTrue(sign.today.isEmpty())
        assertTrue(sign.spoken.contains("不会替你签到"))
        assertFalse(sign.spoken.contains("漏签"))

        val plain = build(WidgetSurface.PLAIN, dutyEnabled = false, nowMinutes = 8 * 60)
        assertEquals(WidgetKind.BEFORE_WINDOW, plain.status.kind)
        assertEquals(1, plain.today.size)
        assertEquals("高等数学", plain.today[0].name)
        assertFalse(plain.spoken.contains("漏签"))
    }

    @Test
    fun `同步过但今天没课是今天无课，不是未同步`() {
        val snap = build(WidgetSurface.SIGN, lessons = emptyList())
        assertEquals(WidgetKind.NO_CLASS, snap.status.kind)
        assertEquals("今天没有课", snap.status.title)
        assertEquals("好好休息一下吧", snap.status.subTitle)
        assertTrue(snap.spoken.contains("好好休息一下吧"))
    }

    @Test
    fun `可签时段内还没签显示进行中`() {
        val snap = build(WidgetSurface.SIGN, nowMinutes = 8 * 60 + 25)
        assertEquals(WidgetKind.IN_WINDOW, snap.status.kind)
        assertEquals("正在签", snap.status.label)
        assertEquals("高等数学", snap.status.title)
        assertFalse(snap.today[0].signed)
        assertEquals("进行中", WidgetSnapshotPlanner.rowWord(WidgetSurface.SIGN, snap.today[0]))
        assertTrue(snap.spoken.contains("进行中"))
        assertFalse(snap.spoken.contains("漏签"))
    }

    @Test
    fun `可签时段还没开显示待签`() {
        val snap = build(WidgetSurface.SIGN, nowMinutes = 8 * 60)
        assertEquals(WidgetKind.BEFORE_WINDOW, snap.status.kind)
        assertEquals("20", snap.status.bigNumber)
        assertEquals("待签", WidgetSnapshotPlanner.rowWord(WidgetSurface.SIGN, snap.today[0]))
        assertFalse(snap.spoken.contains("漏签"))
    }

    @Test
    fun `时段过了又没有已签记录才是漏签`() {
        val snap = build(WidgetSurface.SIGN, nowMinutes = 12 * 60)
        assertEquals(WidgetKind.REQUIRED, snap.status.kind)
        assertFalse(snap.today[0].signed)
        assertEquals("漏签", WidgetSnapshotPlanner.rowWord(WidgetSurface.SIGN, snap.today[0]))
        assertEquals("今天有 1 节没有签上", snap.status.subTitle)
    }

    @Test
    fun `已签记录对上课程名后立刻显示已签，不再标漏签`() {
        val snap = build(
            WidgetSurface.SIGN,
            nowMinutes = 12 * 60,
            signed = mapOf("高等数学" to "08:40"),
        )
        assertEquals(WidgetKind.SIGNED, snap.status.kind)
        assertEquals("已签", snap.status.label)
        assertEquals("08:40", snap.status.bigNumber)
        assertTrue(snap.today[0].signed)
        assertEquals(1, snap.signedCount)
        assertTrue(snap.spoken.contains("已签"))
        assertFalse(snap.spoken.contains("漏签"))
    }

    @Test
    fun `同一天里签过的课和没签的课各算各的`() {
        val signed = WidgetSnapshotPlanner.marksFrom(
            listOf(record("高等数学", 8, 40), record("别的日子", 9, 0, today.minusDays(1))),
            today,
            zone,
        )
        assertEquals(mapOf("高等数学" to "08:40"), signed)
        val snap = build(
            WidgetSurface.SIGN,
            lessons = listOf(math, linear),
            nowMinutes = 12 * 60,
            signed = signed,
        )
        assertTrue(snap.today[0].signed)
        assertFalse(snap.today[1].signed)
        assertEquals("漏签", WidgetSnapshotPlanner.rowWord(WidgetSurface.SIGN, snap.today[1]))
        assertTrue(snap.spoken.contains("高等数学"))
        assertTrue(snap.spoken.contains("线性代数"))
        assertTrue(snap.spoken.contains("已签"))
        assertTrue(snap.spoken.contains("漏签"))
        assertEquals("今天有 1 节没有签上", snap.status.subTitle)
    }

    @Test
    fun `节次来自民大节次表，不读任何打包课表`() {
        val lessons = WidgetSnapshotPlanner.lessonsFromItems(
            listOf(
                CourseScheduleItem(
                    kcm = "高等数学",
                    jasmc = "BX-202",
                    skxq = 3,
                    ksjc = "1",
                    jsjc = "1",
                ),
            ),
        )
        assertEquals(1, lessons.size)
        assertEquals(510, lessons[0].startMinutes)
        assertEquals(555, lessons[0].endMinutes)
        assertEquals("08:30", lessons[0].startLabel)
        assertEquals("第 1 节", lessons[0].periodLabel)
        val row = WidgetSnapshotPlanner.build(
            surface = WidgetSurface.SIGN,
            authenticated = true,
            scheduleSynced = true,
            dutyEnabled = true,
            lessons = lessons,
            signedAtByCourse = emptyMap(),
            nowMinutes = 8 * 60,
        ).today.single()
        assertEquals("第 1 节", row.period)
    }

    @Test
    fun `空白课程名和昨天的记录都不算今天已签`() {
        val marks = WidgetSnapshotPlanner.marksFrom(
            listOf(
                record("  ", 8, 40),
                record("高等数学", 8, 40, today.minusDays(1)),
            ),
            today,
            zone,
        )
        assertTrue(marks.isEmpty())
    }

    private fun build(
        surface: WidgetSurface,
        authenticated: Boolean = true,
        scheduleSynced: Boolean = true,
        dutyEnabled: Boolean = true,
        lessons: List<WidgetLesson> = listOf(math),
        nowMinutes: Int = 8 * 60,
        signed: Map<String, String> = emptyMap(),
    ) = WidgetSnapshotPlanner.build(
        surface = surface,
        authenticated = authenticated,
        scheduleSynced = scheduleSynced,
        dutyEnabled = dutyEnabled,
        lessons = lessons,
        signedAtByCourse = signed,
        nowMinutes = nowMinutes,
    )

    private fun record(name: String, hour: Int, minute: Int, date: LocalDate = today): SignRecord {
        val at = LocalDateTime.of(date.year, date.monthValue, date.dayOfMonth, hour, minute)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()
        return SignRecord(activityId = "act-" + name + hour, signedAtEpochMillis = at, courseName = name)
    }
}
