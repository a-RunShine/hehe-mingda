package edu.swun.aci.app.ui.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 外观设置的三档解析与存储映射（#312）。
 *
 * 纯 JVM：不碰 Android、不碰 Compose。真值表覆盖「3 档设置 × 2 种系统深浅」，
 * 外加持久化字符串的往返与非法值回退。
 */
class AppearanceTest {

    @Test
    fun `三档设置乘两种系统状态共六种组合`() {
        // appearance × systemDark → 实际外观
        val truth = listOf(
            Triple(Appearance.LIGHT, false, ResolvedAppearance.LIGHT),
            Triple(Appearance.LIGHT, true, ResolvedAppearance.LIGHT),
            Triple(Appearance.DARK, false, ResolvedAppearance.DARK),
            Triple(Appearance.DARK, true, ResolvedAppearance.DARK),
            Triple(Appearance.SYSTEM, false, ResolvedAppearance.LIGHT),
            Triple(Appearance.SYSTEM, true, ResolvedAppearance.DARK),
        )
        truth.forEach { (appearance, systemDark, expected) ->
            assertEquals(
                "$appearance × systemDark=$systemDark",
                expected,
                resolveAppearance(appearance, systemDark),
            )
        }
    }

    @Test
    fun `存储字符串是稳定的小写三值`() {
        assertEquals("light", Appearance.LIGHT.wire)
        assertEquals("dark", Appearance.DARK.wire)
        assertEquals("system", Appearance.SYSTEM.wire)
    }

    @Test
    fun `持久化字符串往返`() {
        Appearance.entries.forEach { appearance ->
            assertEquals(appearance, Appearance.fromWire(appearance.wire))
        }
    }

    @Test
    fun `缺失或非法值回退跟随系统`() {
        assertEquals(Appearance.SYSTEM, Appearance.fromWire(null))
        assertEquals(Appearance.SYSTEM, Appearance.fromWire(""))
        assertEquals(Appearance.SYSTEM, Appearance.fromWire("LIGHT"))
        assertEquals(Appearance.SYSTEM, Appearance.fromWire("auto"))
        assertEquals(Appearance.SYSTEM, Appearance.fromWire("系统"))
    }

    @Test
    fun `三档都有给用户看的中文名`() {
        assertEquals("浅色", Appearance.LIGHT.label)
        assertEquals("深色", Appearance.DARK.label)
        assertEquals("跟随系统", Appearance.SYSTEM.label)
    }

    @Test
    fun `系统深浅只按uiMode夜间位判断`() {
        // 0x20 = UI_MODE_NIGHT_YES，0x10 = UI_MODE_NIGHT_NO，0x00 = 未指定。
        assertEquals(true, resolveSystemDark(0x20))
        assertEquals(false, resolveSystemDark(0x10))
        assertEquals(false, resolveSystemDark(0x00))
        // 其它位（如 UI_MODE_TYPE_CAR = 0x03）不能把夜间位带偏。
        assertEquals(true, resolveSystemDark(0x23))
        assertEquals(false, resolveSystemDark(0x13))
    }

    @Test
    fun `默认是跟随系统`() {
        // 老版本没有 appearance 键：读到 null，必须落在 SYSTEM，而不是某个固定深浅。
        assertEquals(Appearance.SYSTEM, Appearance.fromWire(null))
        assertEquals(ResolvedAppearance.LIGHT, resolveAppearance(Appearance.fromWire(null), false))
        assertEquals(ResolvedAppearance.DARK, resolveAppearance(Appearance.fromWire(null), true))
    }
}
