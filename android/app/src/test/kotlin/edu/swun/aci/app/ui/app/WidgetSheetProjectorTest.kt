package edu.swun.aci.app.ui.app

import edu.swun.aci.app.widget.PlainMediumWidgetProvider
import edu.swun.aci.app.widget.PlainSmallWidgetProvider
import edu.swun.aci.app.widget.SignMediumWidgetProvider
import edu.swun.aci.app.widget.SignSmallWidgetProvider
import edu.swun.aci.app.widget.WidgetFamily
import edu.swun.aci.app.widget.WidgetForm
import edu.swun.aci.app.widget.WidgetInventory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 弹层投影（#252）：分组、行名、按形态的「已添加」与顶部计数。
 *
 * 只断言投影出口，不碰 Compose；系统库存由 `WidgetInventory.of` 直接摆出来。
 */
class WidgetSheetProjectorTest {

    private val forms = listOf(
        WidgetForm(SignSmallWidgetProvider::class.java, WidgetFamily.SIGN, large = false, previewRes = 0),
        WidgetForm(SignMediumWidgetProvider::class.java, WidgetFamily.SIGN, large = true, previewRes = 0),
        WidgetForm(PlainSmallWidgetProvider::class.java, WidgetFamily.PLAIN, large = false, previewRes = 0),
        WidgetForm(PlainMediumWidgetProvider::class.java, WidgetFamily.PLAIN, large = true, previewRes = 0),
    )

    private fun inventory(vararg counts: Int, pinSupported: Boolean = true) =
        WidgetInventory.of(forms, counts.toList(), pinSupported)

    private fun project(vararg counts: Int) = WidgetSheetProjector.project(inventory(*counts))

    @Test
    fun `按签到课表分两组_行名只写大小`() {
        val model = project(0, 0, 0, 0)
        assertEquals(listOf("签到", "课表"), model.groups.map { it.title })
        assertEquals(listOf("小", "大"), model.groups[0].rows.map { it.name })
        assertEquals(listOf("小", "大"), model.groups[1].rows.map { it.name })
        assertEquals(
            listOf("签到 · 小", "签到 · 大", "课表 · 小", "课表 · 大"),
            model.groups.flatMap { it.rows }.map { it.fullName },
        )
        assertEquals(false, model.groups[0].rows[0].added)
        assertNull(model.countLine)
    }

    @Test
    fun `一种形态已添加只影响它自己_计数报总数`() {
        val model = project(1, 0, 0, 2)
        val rows = model.groups.flatMap { it.rows }
        assertEquals(listOf(true, false, false, true), rows.map { it.added })
        assertEquals("已添加 3 个", model.countLine)
    }

    @Test
    fun `同一形态放两次算两个_但行状态仍只是一行`() {
        val model = project(2, 0, 0, 0)
        assertEquals("已添加 2 个", model.countLine)
        assertEquals(listOf(true, false), model.groups[0].rows.map { it.added })
    }

    @Test
    fun `空库存时两组都不出现_也不报计数`() {
        val empty = WidgetSheetProjector.project(WidgetInventory.of(emptyList(), emptyList(), false))
        assertTrue(empty.groups.isEmpty())
        assertNull(empty.countLine)
    }

    @Test
    fun `只有签到版时课表组不出空壳`() {
        val onlySign = forms.filter { it.family == WidgetFamily.SIGN }
        val model = WidgetSheetProjector.project(WidgetInventory.of(onlySign, listOf(0, 0), true))
        assertEquals(listOf("签到"), model.groups.map { it.title })
    }

    @Test
    fun `系统是否支持固定不影响投影`() {
        val unsupported = WidgetSheetProjector.project(inventory(0, 0, 0, 0, pinSupported = false))
        assertEquals(project(0, 0, 0, 0), unsupported)
    }
}
