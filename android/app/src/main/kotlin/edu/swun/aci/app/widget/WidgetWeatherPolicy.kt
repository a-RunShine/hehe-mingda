package edu.swun.aci.app.widget

/**
 * 天气缓存和组件心跳不是同一件事。
 *
 * 心跳 15 分钟一次，只为了让倒计时往前走。天气如果也按 15 分钟过期，
 * 每次心跳都会打一次外网。缓存放宽到 3 小时；省电或 Doze 时即使过期也不拉。
 */
object WidgetWeatherPolicy {

    const val HEARTBEAT_MS: Long = WidgetAlarmCodes.INTERVAL_MS
    const val CACHE_TTL_MS: Long = 3L * 60L * 60L * 1000L

    fun isFresh(nowMillis: Long, cachedAtMillis: Long?): Boolean {
        if (cachedAtMillis == null) return false
        return nowMillis - cachedAtMillis < CACHE_TTL_MS
    }

    /** 省电或 Doze 时不拉；缓存还在有效期内也不拉。 */
    fun shouldFetch(nowMillis: Long, cachedAtMillis: Long?, powerConstrained: Boolean): Boolean {
        if (powerConstrained) return false
        return !isFresh(nowMillis, cachedAtMillis)
    }
}
