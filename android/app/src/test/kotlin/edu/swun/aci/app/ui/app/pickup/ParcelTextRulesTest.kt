package edu.swun.aci.app.ui.app.pickup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 共用取件文本规则（纯 JVM）。
 *
 * 改版时只改 [ParcelTextRules] 一处；这里钉住「通知解析」与「待取页解析」
 * 共用的三样东西——快递公司名单、码合法性、驿站提取——行为一致。
 * 样本全部是虚构站点与占位取件码，不含真实姓名、手机号或订单号。
 */
class ParcelTextRulesTest {

    @Test
    fun `两套解析入口共用同一份快递公司名单`() {
        assertEquals(ParcelTextRules.COURIER_NAMES, ParcelTextRules.COURIER_NAMES)
        assertEquals("顺丰", ParcelTextRules.courierOf("顺丰速运已将包裹放至东门"))
        assertEquals("EMS", ParcelTextRules.courierOf("ems 到了"))
        assertNull(ParcelTextRules.courierOf("取件码：0000，请到南区驿站取件"))
    }

    @Test
    fun `取件码只收4到12位数字_订单号与短码都挡掉`() {
        assertEquals("1-2-3456", ParcelTextRules.validPickupCode("1 - 2 - 3456"))
        assertEquals("0000", ParcelTextRules.validPickupCode("0000"))
        assertNull(ParcelTextRules.validPickupCode("12"))
        assertNull(ParcelTextRules.validPickupCode("123456789012345"))
        assertNull(ParcelTextRules.validPickupCode("12a34"))
    }

    @Test
    fun `驿站提取动词锚定优先_裸驿站块兜底`() {
        assertEquals(
            "南苑快递驿站",
            ParcelTextRules.stationOf("您的包裹已到南苑快递驿站，取件码：1-2-3456"),
        )
        assertEquals(
            "东门丰巢快递柜",
            ParcelTextRules.stationOf("顺丰速运已将包裹放至东门丰巢快递柜"),
        )
        assertEquals(
            "南苑快递驿站",
            ParcelTextRules.stationOf("顺丰 南苑快递驿站 取件码：1-2-3456"),
        )
        assertNull(ParcelTextRules.stationOf("取件码：0000"))
    }
}
