package edu.swun.aci.app.ui.app.pickup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 快递通知文本解析（纯 JVM）。
 *
 * 样本全部是虚构站点与占位取件码（`0000` / `1-2-3456`），不含任何真实姓名、
 * 手机号、订单号或抓包内容。解析只认「取件码」标签后面的码，不从自由文本里猜数字。
 */
class ParcelNotificationParserTest {

    private fun parsed(text: String): List<ParsedParcel> =
        (ParcelNotificationParser.parse(text) as PickupParseResult.Parsed).parcels

    @Test
    fun `解析菜鸟驿站通知_提取取件码与驿站名并保留淘宝平台`() {
        val parcels = parsed("【菜鸟驿站】您的包裹已到南苑快递驿站，取件码：1-2-3456，请及时取件。")
        assertEquals(1, parcels.size)
        val parcel = parcels.single()
        assertEquals(ParcelPlatform.TAOBAO, parcel.platform)
        assertEquals("1-2-3456", parcel.pickupCode)
        assertEquals("南苑快递驿站", parcel.station)
    }

    @Test
    fun `解析淘宝通知_纯数字取件码与快递公司`() {
        val parcels = parsed("【淘宝】顺丰速运已将包裹放至东门丰巢快递柜，取件码 0000，请凭码取件。")
        val parcel = parcels.single()
        assertEquals("0000", parcel.pickupCode)
        assertEquals("东门丰巢快递柜", parcel.station)
        assertEquals("顺丰", parcel.courier)
    }

    @Test
    fun `一条通知里多个取件码全部解析`() {
        val parcels = parsed("取件码：1-2-3456；另一件取件码：7-8-9012，都在北区驿站。")
        assertEquals(listOf("1-2-3456", "7-8-9012"), parcels.map { it.pickupCode })
    }

    @Test
    fun `同一通知里重复的取件码只保留一条`() {
        val parcels = parsed("取件码：1-2-3456。请凭取件码 1-2-3456 取件。")
        assertEquals(1, parcels.size)
        assertEquals("1-2-3456", parcels.single().pickupCode)
    }

    @Test
    fun `空白文本返回Empty`() {
        assertEquals(PickupParseResult.Empty, ParcelNotificationParser.parse(""))
        assertEquals(PickupParseResult.Empty, ParcelNotificationParser.parse("   \n\t "))
    }

    @Test
    fun `没有取件码标签时不从自由文本猜数字`() {
        assertEquals(
            PickupParseResult.Unrecognized,
            ParcelNotificationParser.parse("订单号 12345678901234 已发货，请注意查收。"),
        )
        assertEquals(
            PickupParseResult.Unrecognized,
            ParcelNotificationParser.parse("联系电话 13800138000"),
        )
        assertEquals(
            PickupParseResult.Unrecognized,
            ParcelNotificationParser.parse("取件码：请查看短信"),
        )
    }

    @Test
    fun `取件码位数不在合理区间时不算识别成功`() {
        assertEquals(PickupParseResult.Unrecognized, ParcelNotificationParser.parse("取件码：12"))
        assertEquals(
            PickupParseResult.Unrecognized,
            ParcelNotificationParser.parse("取件码：123456789012345"),
        )
    }

    @Test
    fun `解析结果只带取件码与站点摘要_不带原文`() {
        val parcels = parsed("【菜鸟驿站】包裹已到西区驿站，取件码：0000。")
        val parcel = parcels.single()
        assertEquals("0000", parcel.pickupCode)
        // ParsedParcel 只有这几个字段；不允许把整段通知原文塞进记录。
        assertTrue(parcel.station == null || !parcel.station!!.contains("取件码"))
    }
}
