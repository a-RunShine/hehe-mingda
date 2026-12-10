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

    @Test
    fun `顿号或连词分隔的多个取件码全部解析`() {
        val byPause = parsed("【菜鸟驿站】包裹已放至北区快递驿站，取件码：1-2-3456、7-8-9012，请及时取件。")
        assertEquals(listOf("1-2-3456", "7-8-9012"), byPause.map { it.pickupCode })
        assertEquals("北区快递驿站", byPause.first().station)

        val byConjunction = parsed("取件码 0000 和 0001，请到南门驿站领取。")
        assertEquals(listOf("0000", "0001"), byConjunction.map { it.pickupCode })
    }

    @Test
    fun `常见标签变体与半角全角冒号都能识别`() {
        assertEquals(
            "0000",
            parsed("您的包裹取件码为0000，请到南区驿站。").single().pickupCode,
        )
        assertEquals("1234", parsed("取件码:1234").single().pickupCode)
        assertEquals("12-3-4567", parsed("取货码：12-3-4567").single().pickupCode)
        assertEquals("5678", parsed("提货码 5678").single().pickupCode)
    }

    @Test
    fun `多个取件码标签分别出现时逐条解析`() {
        val parcels = parsed("取件码：0000。另一件取件码：0001。")
        assertEquals(listOf("0000", "0001"), parcels.map { it.pickupCode })
    }

    @Test
    fun `驿站前缀与快递公司变体可以缺省`() {
        val withStation = parsed("德邦快递已将包裹放在西区服务站，取件码：0000。").single()
        assertEquals("西区服务站", withStation.station)
        assertEquals("德邦", withStation.courier)

        val bare = parsed("取件码：0000").single()
        assertEquals(null, bare.station)
        assertEquals(null, bare.courier)
    }

    @Test
    fun `超长文本只解析前段_不会卡死也不会抛异常`() {
        val huge = "取件码：0000，请到南区驿站取件。" + "无关填充文字".repeat(200_000)
        val result = ParcelNotificationParser.parse(huge)
        assertTrue(result is PickupParseResult.Parsed)
        assertEquals("0000", (result as PickupParseResult.Parsed).parcels.single().pickupCode)
    }

    @Test
    fun `超长的非取件文本干净返回Unrecognized`() {
        val huge = "订单号 12345678901234 已发货。".repeat(100_000)
        assertEquals(PickupParseResult.Unrecognized, ParcelNotificationParser.parse(huge))
    }

    @Test
    fun `带日期的通知不会把日期当成取件码`() {
        assertEquals(
            listOf("0000"),
            parsed("取件码：0000，请于 2026-12-10 前领取。").map { it.pickupCode },
        )
    }
}
