package edu.swun.aci.app.seat

import android.webkit.CookieManager
import edu.swun.aci.seat.ChaoxingCookieExpiry
import edu.swun.aci.seat.ChaoxingCookieJar
import edu.swun.aci.seat.ChaoxingCookies

/**
 * 超星 Cookie 容器的真实适配器：把纯 JVM 的清理计划落到 `CookieManager`。
 *
 * 严禁调用 `CookieManager.removeAllCookies()`；只对超星白名单名字、只在超星 host 上
 * 写立刻过期的 Set-Cookie。清理逻辑本身在 `:core-seat` 的 `ChaoxingSession` 里。
 */
class AndroidChaoxingCookieJar(
    private val cookieManager: CookieManager = CookieManager.getInstance(),
) : ChaoxingCookieJar {

    override fun cookieHeader(url: String): String? =
        runCatching { cookieManager.getCookie(url) }.getOrNull()

    override fun expire(expiry: ChaoxingCookieExpiry) {
        val host = runCatching { java.net.URI(expiry.url).host }.getOrNull()
        if (!ChaoxingCookies.isAllowedHost(host)) return
        cookieManager.setCookie(expiry.url, expiry.headerValue())
    }

    override fun flush() {
        cookieManager.flush()
    }
}
