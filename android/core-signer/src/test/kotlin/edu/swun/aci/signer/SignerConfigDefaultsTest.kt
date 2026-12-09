package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 课堂配置默认值的回归守门（#350）。
 *
 * 本票只加校园会话地基，不改课堂签到。晚打卡 / 只读工具的配置必须放在自己的文件里；
 * 这里逐字钉住 [SignerConfig] 的 19 个字段实际解析出来的默认值，改常量也算改配置。
 */
class SignerConfigDefaultsTest {

    @Test
    @DisplayName("课堂配置字段与默认值逐字不变（v8 schema）")
    fun defaultsStayUnchanged() {
        val config = SignerConfig()

        assertEquals(emptyList<RoomRule>(), config.rooms)
        assertEquals(FallbackRule(), config.fallback)
        assertEquals(setOf("GENERAL", "NUMBER", "SCAN"), config.acceptTypes)
        assertEquals(10, config.beforeMinutes)
        assertEquals(5, config.afterMinutes)
        assertEquals(5, config.wakeLeadMinutes)
        assertEquals(10, config.mergeGapMinutes)
        assertEquals(8_000L, config.pollIntervalMillis)
        assertEquals(3_000L, config.pollJitterMillis)
        assertEquals("07:30", config.morningSyncLocalTime)
        assertTrue(config.silentWhenNoClass)
        assertTrue(config.onlyClass)
        assertTrue(config.notifyOnResult)
        assertFalse(config.autoReloginEnabled)
        assertEquals(3, config.maxSignRetries)
        assertFalse(config.allowFallback)
        assertFalse(config.dutyEnabled)
        assertEquals(emptySet<String>(), config.confirmedRooms)
        assertEquals(emptyList<LocationBinding>(), config.manualBindings)
    }
}
