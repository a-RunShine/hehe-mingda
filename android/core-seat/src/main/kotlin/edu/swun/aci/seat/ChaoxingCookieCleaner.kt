package edu.swun.aci.seat

/** 平台 Cookie 容器的最小端口：测试用内存实现，生产用 `CookieManager` 适配。 */
interface ChaoxingCookieJar {
    /** 返回该 URL 对应的 Cookie 头（原始串，可能包含多个 name=value）。 */
    fun cookieHeader(url: String): String?

    /** 写入一条立刻过期的 Set-Cookie。 */
    fun expire(expiry: ChaoxingCookieExpiry)

    fun flush()
}

sealed interface ChaoxingClearOutcome {
    /** 白名单内的超星 Cookie 已全部清掉，回读无残留。 */
    data object Clean : ChaoxingClearOutcome

    /** 清理后仍能读到白名单内的 Cookie（只记名字与位置，不记值）。 */
    data class Residual(val names: Set<String>) : ChaoxingClearOutcome

    /** 平台层抛错。 */
    data class Failed(val reason: String) : ChaoxingClearOutcome
}

/**
 * 按超星独立白名单清理会话：只枚举超星 URL、只过期白名单名字、只回读超星域。
 *
 * 没有「清全部」的入口，也不碰任何其它站点 Cookie。
 */
internal object ChaoxingCookieCleaner {

    fun clear(jar: ChaoxingCookieJar): ChaoxingClearOutcome {
        return try {
            val observed = linkedSetOf<String>()
            for (url in ChaoxingCookies.ENUMERATION_URLS) {
                val host = runCatching { java.net.URI(url).host }.getOrNull()
                if (!ChaoxingCookies.isAllowedHost(host)) continue
                observed += ChaoxingCookies.observedNames(jar.cookieHeader(url))
            }
            ChaoxingCookies.expiries(observed).forEach(jar::expire)
            jar.flush()

            val residual = linkedSetOf<String>()
            for (url in ChaoxingCookies.ENUMERATION_URLS) {
                val host = runCatching { java.net.URI(url).host }.getOrNull()
                if (!ChaoxingCookies.isAllowedHost(host)) continue
                val names = ChaoxingCookies.observedNames(jar.cookieHeader(url))
                residual += names.filter { ChaoxingCookies.isAuthCookie(it) }
            }
            if (residual.isEmpty()) ChaoxingClearOutcome.Clean else ChaoxingClearOutcome.Residual(residual)
        } catch (e: Exception) {
            ChaoxingClearOutcome.Failed(e.javaClass.simpleName)
        }
    }

    /** 是否在超星域上看到任意 Cookie（会话是否存在的粗判；最终以实际接口探测为准）。 */
    fun hasAnyCookie(jar: ChaoxingCookieJar): Boolean =
        ChaoxingCookies.ENUMERATION_URLS.any { url ->
            val host = runCatching { java.net.URI(url).host }.getOrNull()
            ChaoxingCookies.isAllowedHost(host) && !jar.cookieHeader(url).isNullOrBlank()
        }
}
