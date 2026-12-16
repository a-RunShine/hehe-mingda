package edu.swun.aci.app.ui.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 账号状态页四字段投影（Spec #41）：姓名、学号、连接状态、上次同步时间反映真实状态。
 */
class AccountStatusProjectorTest {

    private fun facts(
        name: String = "张三",
        id: String = "20240001",
        syncing: Boolean = false,
        duty: Boolean = true,
        lastSync: String = "上次同步 12-04 13:07",
    ) = AccountStatusFacts(
        studentName = name,
        studentId = id,
        syncing = syncing,
        dutyEnabled = duty,
        lastSyncText = lastSync,
    )

    private fun AccountStatusProjection.field(label: String): AccountStatusField =
        fields.single { it.label == label }

    @Test
    fun `四字段顺序固定且展示投影值`() {
        val p = AccountStatusProjector.project(facts())
        assertEquals(
            listOf("当前绑定姓名", "学号", "连接状态", "上次同步课表时间"),
            p.fields.map { it.label },
        )
        assertEquals("张三", p.field("当前绑定姓名").value)
        assertEquals("20240001", p.field("学号").value)
        assertEquals("已连接", p.field("连接状态").value)
        assertEquals(MeValueTone.OK, p.field("连接状态").tone)
        assertEquals("12-04 13:07", p.field("上次同步课表时间").value)
    }

    @Test
    fun `同步中时状态写正在同步且时间行显示进度`() {
        val p = AccountStatusProjector.project(facts(syncing = true))
        assertTrue(p.syncing)
        assertEquals("正在同步…", p.field("连接状态").value)
        assertEquals(MeValueTone.LIVE, p.field("连接状态").tone)
        assertEquals("正在同步…", p.field("上次同步课表时间").value)
    }

    @Test
    fun `值守关闭时连接状态如实写已关闭`() {
        val p = AccountStatusProjector.project(facts(duty = false))
        assertEquals("自动值守已关闭", p.field("连接状态").value)
        assertEquals(MeValueTone.WARN, p.field("连接状态").tone)
    }

    @Test
    fun `未同步与缺姓名都如实展示不编造`() {
        val p = AccountStatusProjector.project(facts(name = "", lastSync = "尚未同步"))
        assertEquals("教务还没返回姓名", p.field("当前绑定姓名").value)
        assertEquals("尚未同步", p.field("上次同步课表时间").value)
    }
}
