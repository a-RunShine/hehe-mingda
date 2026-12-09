package edu.swun.aci.app.ui.glass

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 底栏玻璃材质怎么选：只看系统 API，不碰 Compose。
 *
 * API 33 起才有 AGSL RuntimeShader，底栏可以实时折射；
 * 本应用 minSdk 是 26，26–32 必须退回静态白玻璃，否则低版本会空窗或直接崩。
 * 预期值是规格里写死的分界（33），不是把实现再算一遍。
 */
class GlassRenderModeTest {

    @Test
    fun api26Through32UseStaticWhiteGlass() {
        for (sdk in 26..32) {
            assertEquals(
                "API $sdk 应退回静态白玻璃",
                GlassRenderMode.STATIC_WHITE,
                glassRenderMode(sdk),
            )
        }
    }

    @Test
    fun api33AndAboveUseLiquidGlass() {
        for (sdk in listOf(33, 34, 35, 36)) {
            assertEquals(
                "API $sdk 应使用实时折射",
                GlassRenderMode.LIQUID,
                glassRenderMode(sdk),
            )
        }
    }
}
