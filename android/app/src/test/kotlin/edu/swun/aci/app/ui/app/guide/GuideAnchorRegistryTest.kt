package edu.swun.aci.app.ui.app.guide

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 同一个步骤的两处目标（「我的」入口行与教学楼二级页正文）都要注册时，
 * 引导取后挂载的那一处；二级页离开后回落到入口行。
 */
class GuideAnchorRegistryTest {

    private val entryRow = Rect(0f, 300f, 1000f, 360f)
    private val subPage = Rect(0f, 120f, 1000f, 900f)

    @Test
    fun 未注册时返回空() {
        assertNull(GuideAnchorRegistry().bounds(GuideStep.LOCATION.id))
    }

    @Test
    fun 后挂载的二级页压过入口行() {
        val registry = GuideAnchorRegistry()
        val entry = registry.newRegistration()
        val page = registry.newRegistration()

        registry.put(GuideStep.LOCATION.id, entry, entryRow)
        registry.put(GuideStep.LOCATION.id, page, subPage)

        assertEquals(subPage, registry.bounds(GuideStep.LOCATION.id))
    }

    @Test
    fun 入口行重新量到坐标不会抢回二级页的洞() {
        val registry = GuideAnchorRegistry()
        val entry = registry.newRegistration()
        val page = registry.newRegistration()
        registry.put(GuideStep.LOCATION.id, entry, entryRow)
        registry.put(GuideStep.LOCATION.id, page, subPage)

        // 入口行滚动 / 重新布局时会上报新坐标，但它仍是先挂载的那一处。
        registry.put(GuideStep.LOCATION.id, entry, Rect(0f, 280f, 1000f, 340f))

        assertEquals(subPage, registry.bounds(GuideStep.LOCATION.id))
    }

    @Test
    fun 二级页离开后回落到入口行() {
        val registry = GuideAnchorRegistry()
        val entry = registry.newRegistration()
        val page = registry.newRegistration()
        registry.put(GuideStep.LOCATION.id, entry, entryRow)
        registry.put(GuideStep.LOCATION.id, page, subPage)

        registry.remove(GuideStep.LOCATION.id, page)

        assertEquals(entryRow, registry.bounds(GuideStep.LOCATION.id))
    }

    @Test
    fun 两处都离开后不再留下旧坐标() {
        val registry = GuideAnchorRegistry()
        val entry = registry.newRegistration()
        val page = registry.newRegistration()
        registry.put(GuideStep.LOCATION.id, entry, entryRow)
        registry.put(GuideStep.LOCATION.id, page, subPage)

        registry.remove(GuideStep.LOCATION.id, page)
        registry.remove(GuideStep.LOCATION.id, entry)

        assertNull(registry.bounds(GuideStep.LOCATION.id))
    }
}
