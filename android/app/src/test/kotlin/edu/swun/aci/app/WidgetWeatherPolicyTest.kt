package edu.swun.aci.app

import edu.swun.aci.app.widget.WidgetWeatherPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 天气缓存要比 15 分钟心跳长，省电或 Doze 时不拉。
 *
 * 如果缓存被改回跟心跳一样长，第一条会红。
 * 如果省电时仍然去拉，第二条会红。
 */
class WidgetWeatherPolicyTest {

    private val now = 1_700_000_000_000L

    @Test
    fun `心跳刚过一轮时天气缓存仍然有效`() {
        assertTrue(WidgetWeatherPolicy.CACHE_TTL_MS > WidgetWeatherPolicy.HEARTBEAT_MS * 2)
        val cachedAt = now - WidgetWeatherPolicy.HEARTBEAT_MS
        assertTrue(WidgetWeatherPolicy.isFresh(now, cachedAt))
        assertFalse(WidgetWeatherPolicy.shouldFetch(now, cachedAt, powerConstrained = false))
    }

    @Test
    fun `超过三小时才需要再拉，省电时过期也不拉`() {
        val stale = now - WidgetWeatherPolicy.CACHE_TTL_MS
        assertFalse(WidgetWeatherPolicy.isFresh(now, stale))
        assertTrue(WidgetWeatherPolicy.shouldFetch(now, stale, powerConstrained = false))
        assertFalse(WidgetWeatherPolicy.shouldFetch(now, stale, powerConstrained = true))
        assertFalse(WidgetWeatherPolicy.shouldFetch(now, null, powerConstrained = true))
        assertTrue(WidgetWeatherPolicy.shouldFetch(now, null, powerConstrained = false))
    }
}
