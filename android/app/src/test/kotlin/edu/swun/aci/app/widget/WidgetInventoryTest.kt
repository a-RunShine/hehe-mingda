package edu.swun.aci.app.widget

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 库存快照（#252）：总数与按形态计数。
 *
 * 平台读取（[WidgetInventory.read]）不在这里测：它碰 `AppWidgetManager`，
 * 由真机/模拟器验；这里只钉住「同一形态放两次算两个」这条算术。
 */
class WidgetInventoryTest {

    private val forms = listOf(
        WidgetForm(SignSmallWidgetProvider::class.java, WidgetFamily.SIGN, large = false, previewRes = 0),
        WidgetForm(SignMediumWidgetProvider::class.java, WidgetFamily.SIGN, large = true, previewRes = 0),
        WidgetForm(PlainSmallWidgetProvider::class.java, WidgetFamily.PLAIN, large = false, previewRes = 0),
        WidgetForm(PlainMediumWidgetProvider::class.java, WidgetFamily.PLAIN, large = true, previewRes = 0),
    )

    @Test
    fun `总数是各形态相加_同一形态放两次算两个`() {
        val inventory = WidgetInventory.of(forms, listOf(1, 0, 2, 0), pinSupported = true)
        assertEquals(3, inventory.total)
        assertEquals(1, inventory.placedOf(forms[0]))
        assertEquals(0, inventory.placedOf(forms[1]))
        assertEquals(2, inventory.placedOf(forms[2]))
    }

    @Test
    fun `没放过的形态读出来是零_不是缺失`() {
        val inventory = WidgetInventory.of(forms, listOf(0, 0, 0, 0), pinSupported = false)
        assertEquals(0, inventory.total)
        assertEquals(0, inventory.placedOf(forms[3]))
        assertEquals(false, inventory.pinSupported)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `计数与形态数量对不上时直接失败`() {
        WidgetInventory.of(forms, listOf(0, 0), pinSupported = true)
    }

    @Test
    fun `乐观叠加只给系统里还是零的形态加一`() {
        val inventory = WidgetInventory.of(forms, listOf(0, 1, 0, 0), pinSupported = true)
        val shown = inventory.withPending(setOf(forms[0], forms[1]))

        assertEquals(1, shown.placedOf(forms[0]))
        // 已经在桌面上的形态不重复计数。
        assertEquals(1, shown.placedOf(forms[1]))
        assertEquals(2, shown.total)
        // 原快照不被改写。
        assertEquals(0, inventory.placedOf(forms[0]))
        assertEquals(1, inventory.total)
    }

    @Test
    fun `没有乐观值时原样返回同一份快照`() {
        val inventory = WidgetInventory.of(forms, listOf(0, 0, 0, 0), pinSupported = true)
        assertEquals(inventory, inventory.withPending(emptySet()))
    }

    @Test
    fun `系统回报后只留下还没落地的乐观值`() {
        val inventory = WidgetInventory.of(forms, listOf(1, 0, 0, 0), pinSupported = true)
        assertEquals(
            setOf(forms[1], forms[3]),
            inventory.unsettledPending(setOf(forms[0], forms[1], forms[3])),
        )
    }
}
