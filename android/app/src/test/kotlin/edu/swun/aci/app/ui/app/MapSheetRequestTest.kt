package edu.swun.aci.app.ui.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 地图选点迁移到底部弹层后的**排队身份**（#237）。
 *
 * 同一间教室反复打开地图（例如保存失败后继续选）必须是同一个对象，弹出时就地更新；
 * 换一间教室才是另一个对象，不能把上一间的弹层当成自己的来更新。这两条只靠
 * 对象标识决定，所以抽成纯函数在 JVM 上钉死，不必等真机看两层弹窗叠在一起。
 */
class MapSheetRequestTest {

    @Test
    fun `同一间教室的地图请求对象标识稳定`() {
        assertEquals(mapPickerObjectId("BX-310"), mapPickerObjectId("BX-310"))
    }

    @Test
    fun `不同教室是不同的对象_排队时不会互相覆盖`() {
        assertNotEquals(mapPickerObjectId("BX-310"), mapPickerObjectId("MD-202"))
    }

    @Test
    fun `对象标识带地图前缀_不会和课程档案撞车`() {
        assertTrue(mapPickerObjectId("BX-310").startsWith("map-picker:"))
    }
}
