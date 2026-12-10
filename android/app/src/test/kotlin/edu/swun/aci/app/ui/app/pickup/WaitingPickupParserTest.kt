package edu.swun.aci.app.ui.app.pickup

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 淘宝校园待取页快照的纯 Kotlin 解析（#14）。
 *
 * 真实页面 DOM 选择器与「有真实待取件」时的稳定性属于真机验证门（ADR 0017）；
 * 这一层只钉住提取规则：标签取码、平台保留、去重、空页判定、改版诚实失败，
 * 以及次要营销/弹窗超时标记的容错。
 */
class WaitingPickupParserTest {

    @Serializable
    private data class Wire(
        val cards: List<String> = emptyList(),
        val body: String = "",
    )

    private fun snapshot(cards: List<String> = emptyList(), body: String = ""): String =
        Json.encodeToString(Wire.serializer(), Wire(cards = cards, body = body))

    @Test
    fun `解析卡片里的取件码并保留淘宝平台与驿站快递公司`() {
        val result = PickupOfficialConfig.parseWaitingSnapshot(
            snapshot(cards = listOf("顺丰 南苑快递驿站 取件码：1-2-3456")),
        )
        assertTrue(result is WaitingPickupSnapshot.Parsed)
        val parsed = result as WaitingPickupSnapshot.Parsed
        assertEquals(1, parsed.parcels.size)
        val parcel = parsed.parcels.single()
        assertEquals(ParcelPlatform.TAOBAO, parcel.platform)
        assertEquals("1-2-3456", parcel.pickupCode)
        assertEquals("南苑快递驿站", parcel.station)
        assertEquals("顺丰", parcel.courier)
        assertFalse(parsed.noiseIgnored)
    }

    @Test
    fun `同一取件码在卡片与正文里重复出现只保留一条`() {
        val result = PickupOfficialConfig.parseWaitingSnapshot(
            snapshot(
                cards = listOf("取件码：0000", "取件码：0000"),
                body = "待取 取件码：0000",
            ),
        )
        val parsed = result as WaitingPickupSnapshot.Parsed
        assertEquals(1, parsed.parcels.size)
        assertEquals("0000", parsed.parcels.single().pickupCode)
    }

    @Test
    fun `一个标签后面跟多个取件码会一起提取`() {
        val result = PickupOfficialConfig.parseWaitingSnapshot(
            snapshot(body = "南区驿站 取件码：1-2-3456、7-8-9012"),
        )
        val parsed = result as WaitingPickupSnapshot.Parsed
        assertEquals(listOf("1-2-3456", "7-8-9012"), parsed.parcels.map { it.pickupCode })
    }

    @Test
    fun `次要弹窗超时标记只作为噪声提示_不影响主列表解析`() {
        val result = PickupOfficialConfig.parseWaitingSnapshot(
            snapshot(
                cards = listOf("取件码：0000 请到南区驿站取件"),
                body = "待取 包裹 取件码：0000 TIMEOUT::接口超时 mtopjsonp4 is not defined",
            ),
        )
        val parsed = result as WaitingPickupSnapshot.Parsed
        assertEquals(1, parsed.parcels.size)
        assertTrue(parsed.noiseIgnored)
    }

    @Test
    fun `空待取页给出有效空列表而不是失败`() {
        val result = PickupOfficialConfig.parseWaitingSnapshot(
            snapshot(body = "待取 0 暂无待取包裹，已全部取完"),
        )
        assertTrue(result is WaitingPickupSnapshot.Empty)
        assertFalse((result as WaitingPickupSnapshot.Empty).noiseIgnored)
    }

    @Test
    fun `空待取页伴随次要噪声时仍是有效空列表`() {
        val result = PickupOfficialConfig.parseWaitingSnapshot(
            snapshot(body = "待取 暂无待取包裹 query.user.growth 超时"),
        )
        assertTrue(result is WaitingPickupSnapshot.Empty)
        assertTrue((result as WaitingPickupSnapshot.Empty).noiseIgnored)
    }

    @Test
    fun `页面只剩取件码标签却没有可识别码时诚实失败`() {
        val result = PickupOfficialConfig.parseWaitingSnapshot(
            snapshot(body = "待取 包裹 取件码"),
        )
        assertEquals(
            WaitingPickupSnapshot.Failed("waiting-page-markup-mismatch"),
            result,
        )
    }

    @Test
    fun `空白正文与坏 JSON 都明确失败`() {
        assertEquals(
            WaitingPickupSnapshot.Failed("waiting-page-empty"),
            PickupOfficialConfig.parseWaitingSnapshot(snapshot(body = "")),
        )
        assertEquals(
            WaitingPickupSnapshot.Failed("waiting-snapshot-decode-failed"),
            PickupOfficialConfig.parseWaitingSnapshot("not-json"),
        )
    }

    @Test
    fun `长订单号不会被当成取件码`() {
        val result = PickupOfficialConfig.parseWaitingSnapshot(
            snapshot(cards = listOf("订单号 12345678901234 已发货")),
        )
        assertEquals(
            WaitingPickupSnapshot.Failed("waiting-page-markup-mismatch"),
            result,
        )
    }

    @Test
    fun `噪声探测命中官方次要弹窗标记且不误伤普通文案`() {
        assertTrue(PickupOfficialConfig.containsSecondaryNoise("mtopjsonp5 is not defined"))
        assertTrue(PickupOfficialConfig.containsSecondaryNoise("getNextPickUpPopup 超时"))
        assertTrue(PickupOfficialConfig.containsSecondaryNoise("TIMEOUT::接口超时"))
        assertFalse(PickupOfficialConfig.containsSecondaryNoise("取件码：0000 请到驿站取件"))
    }

    @Test
    fun `只有通用页面关键词而无明确空态文案时_不是立即有效的空列表`() {
        // 首个 1.2s 探针经常只读到页面骨架（待取/包裹/快递/驿站）：
        // 此时不能下结论，只能标记「需攒够稳定性」，由桥梁继续轮询。
        val result = PickupOfficialConfig.parseWaitingSnapshot(
            snapshot(body = "待取 包裹 快递 驿站 取件"),
        )
        assertTrue(result is WaitingPickupSnapshot.Empty)
        val empty = result as WaitingPickupSnapshot.Empty
        assertFalse(empty.noiseIgnored)
        assertFalse(empty.explicit)
    }

    @Test
    fun `命中明确空态文案时_立即有效空列表`() {
        for (copy in listOf("暂无待取", "未查到包裹", "当前没有待取", "没有待取")) {
            val result = PickupOfficialConfig.parseWaitingSnapshot(
                snapshot(body = "待取 包裹 $copy"),
            )
            assertTrue(copy, result is WaitingPickupSnapshot.Empty)
            assertTrue(copy, (result as WaitingPickupSnapshot.Empty).explicit)
        }
    }

    @Test
    fun `历史分区里的取件码不计入待取`() {
        val result = PickupOfficialConfig.parseWaitingSnapshot(
            snapshot(body = "待取 南区驿站 取件码：1-2-3456\n已签收 取件码：9-9-9999"),
        )
        val parsed = result as WaitingPickupSnapshot.Parsed
        assertEquals(listOf("1-2-3456"), parsed.parcels.map { it.pickupCode })
    }

    @Test
    fun `已签收数量角标不吞掉后面的待取码`() {
        // 页眉「已签收5」是计数角标，不是历史分区标题：后面的待取码必须照常提取。
        val result = PickupOfficialConfig.parseWaitingSnapshot(
            snapshot(body = "待取2 已签收5 南区驿站 取件码：1-2-3456"),
        )
        val parsed = result as WaitingPickupSnapshot.Parsed
        assertEquals(listOf("1-2-3456"), parsed.parcels.map { it.pickupCode })
    }

    @Test
    fun `命中历史分区的卡片整块跳过`() {
        val result = PickupOfficialConfig.parseWaitingSnapshot(
            snapshot(
                cards = listOf("已签收 取件码：9-9-9999", "南区驿站 取件码：1-2-3456"),
                body = "待取 包裹",
            ),
        )
        val parsed = result as WaitingPickupSnapshot.Parsed
        assertEquals(listOf("1-2-3456"), parsed.parcels.map { it.pickupCode })
    }

    @Test
    fun `推断空要攒够连续次数与最小等待才下结论`() {
        assertFalse(PickupOfficialConfig.shouldConcludeEmpty(probes = 1, elapsedMillis = 10_000L))
        assertFalse(PickupOfficialConfig.shouldConcludeEmpty(probes = 2, elapsedMillis = 5_999L))
        assertTrue(PickupOfficialConfig.shouldConcludeEmpty(probes = 2, elapsedMillis = 6_000L))
        assertTrue(PickupOfficialConfig.shouldConcludeEmpty(probes = 3, elapsedMillis = 20_000L))
    }

    @Test
    fun `跨域矩形载荷只收合法的五元组`() {
        val rect = PickupOfficialConfig.parseBarcodeRect("10,20,300,120,3")
        assertEquals(BarcodeRect(10.0, 20.0, 300.0, 120.0, 3.0), rect)
        for (bad in listOf("", "1,2,3", "a,b,c,d,e", "0,0,0,10,2", "0,0,10,10,0", "0,0,10,10,16")) {
            assertEquals(bad, null, PickupOfficialConfig.parseBarcodeRect(bad))
        }
    }

    @Test
    fun `同步失败原因给出中文前缀并附原代号`() {
        assertEquals(
            "官方待取页加载超时（waiting-page-timeout）",
            PickupOfficialConfig.waitingFailureHint("waiting-page-timeout"),
        )
        assertEquals(
            "官方网页渲染进程意外退出",
            PickupOfficialConfig.waitingFailureHint("官方网页渲染进程意外退出"),
        )
        assertEquals(
            "官方待取页提取失败（weird-code）",
            PickupOfficialConfig.waitingFailureHint("weird-code"),
        )
    }
}
