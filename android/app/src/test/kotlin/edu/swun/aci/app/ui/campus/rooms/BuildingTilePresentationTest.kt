package edu.swun.aci.app.ui.campus.rooms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 「按楼栋直达」楼栋卡片（`BuildingTile`）的纯展示规则单测。 */
class BuildingTilePresentationTest {

    @Test
    fun 短楼名保持最大字号() {
        assertEquals(17f, BuildingTilePresentation.titleFontSizeSp("博才楼"))
        assertEquals(17f, BuildingTilePresentation.titleFontSizeSp("BX"), 0f)
        assertEquals(17f, BuildingTilePresentation.titleFontSizeSp("12345"), 0f)
    }

    @Test
    fun 较长代码逐级缩字号且单调不增() {
        val short = BuildingTilePresentation.titleFontSizeSp("BC203")
        val six = BuildingTilePresentation.titleFontSizeSp("BC2031")
        val eight = BuildingTilePresentation.titleFontSizeSp("XSBGT001")
        val long = BuildingTilePresentation.titleFontSizeSp("BQSNYDZX001")
        assert(six < short) { "6 字符应比 5 字符小" }
        assert(eight < six) { "8 字符应比 6 字符小" }
        assert(long <= eight) { "更长代码不应放大字号" }
        assertEquals(15f, six, 0f)
        assertEquals(13f, eight, 0f)
        assertEquals(11.5f, long, 0f)
    }

    @Test
    fun 空标题回落到默认字号() {
        assertEquals(17f, BuildingTilePresentation.titleFontSizeSp(""), 0f)
    }

    @Test
    fun 楼层文案仅多层展示() {
        assertNull(BuildingTilePresentation.floorsLabel(0))
        assertNull(BuildingTilePresentation.floorsLabel(1))
        assertEquals("2 层", BuildingTilePresentation.floorsLabel(2))
        assertEquals("12 层", BuildingTilePresentation.floorsLabel(12))
    }

    @Test
    fun 空余度比例按最大楼栋归一化并夹在零到一() {
        assertEquals(0f, BuildingTilePresentation.emptyRatio(0, 0), 0f)
        assertEquals(0f, BuildingTilePresentation.emptyRatio(0, 50), 0f)
        assertEquals(0f, BuildingTilePresentation.emptyRatio(5, 0), 0f)
        assertEquals(0f, BuildingTilePresentation.emptyRatio(-3, 10), 0f)
        assertEquals(1f, BuildingTilePresentation.emptyRatio(50, 50), 0f)
        assertEquals(0.5f, BuildingTilePresentation.emptyRatio(25, 50), 0.0001f)
        assertEquals(1f, BuildingTilePresentation.emptyRatio(80, 50), 0f)
        assertEquals(0.001f, BuildingTilePresentation.emptyRatio(1, 1000), 0.0001f)
    }
}
