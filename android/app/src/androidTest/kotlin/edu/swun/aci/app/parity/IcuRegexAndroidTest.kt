package edu.swun.aci.app.parity

import edu.swun.aci.app.notify.NotificationCatalog
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 在真机正则引擎上走一遍占位符替换。
 *
 * 桌面 JDK 允许 `}` 不转义，所以 JVM 单测绿了也说明不了安卓。
 */
class IcuRegexAndroidTest {

    @Test
    fun placeholdersCompileAndFillOnDevice() {
        val spec = NotificationCatalog.byId("result_missed")
        assertNotNull(spec)
        val names = NotificationCatalog.placeholders(spec!!)
        assertTrue(names.contains("course"))
        val rendered = NotificationCatalog.render(
            spec,
            mapOf("course" to "程序设计基础", "time" to "08:30"),
        )
        assertNotNull(rendered)
        assertTrue(rendered!!.title.contains("程序设计基础"))
        assertTrue(!rendered.title.contains("{course}"))
    }
}
