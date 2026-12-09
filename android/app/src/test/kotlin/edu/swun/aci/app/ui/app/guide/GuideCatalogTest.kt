package edu.swun.aci.app.ui.app.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 文案集中在 [GuideCatalog]：残留小字的三种形态与步骤顺序都从这里断言。 */
class GuideCatalogTest {

    @Test
    fun 当前四步都已接入播放() {
        assertEquals(
            listOf(GuideStep.INTRO, GuideStep.LOCATION, GuideStep.PERMISSIONS, GuideStep.DUTY),
            GuideCatalog.playableSteps,
        )
    }

    @Test
    fun 值守步的文案是第四步且指向首页值守卡() {
        val copy = GuideCatalog.copyOf(GuideStep.DUTY)
        assertEquals("第 4 / 4 步 · 自动值守", copy.stepLabel)
        assertEquals("自动值守", copy.shortLabel)
        assertEquals("打开自动值守", copy.title)
        assertEquals("打开后，首页值守卡会显示今天的运行状态。", copy.body)
    }

    @Test
    fun 权限步的文案与权限页三行对应且自启动写明可稍后设置() {
        val copy = GuideCatalog.copyOf(GuideStep.PERMISSIONS)
        assertEquals("第 3 / 4 步 · 权限检查", copy.stepLabel)
        assertEquals("权限检查", copy.shortLabel)
        assertEquals("三项系统权限，缺一项都可能漏签", copy.title)
        assertTrue(copy.body.contains("通知、精确闹钟、电池优化白名单"))
        assertTrue(copy.body.contains("应用自启动可以稍后手动设置"))
    }

    @Test
    fun 没有残留时不显示小字() {
        assertNull(GuideCatalog.residualText(GuideResidual.None))
    }

    @Test
    fun 只剩一步时点名那一步() {
        assertEquals(
            "功能引导未完成 · 还差「教学楼位置」›",
            GuideCatalog.residualText(GuideResidual.SingleStep(GuideStep.LOCATION)),
        )
    }

    @Test
    fun 还剩多步时只报数量() {
        assertEquals(
            "功能引导未完成 · 还差 2 步 ›",
            GuideCatalog.residualText(GuideResidual.MultipleSteps(2)),
        )
    }
}
