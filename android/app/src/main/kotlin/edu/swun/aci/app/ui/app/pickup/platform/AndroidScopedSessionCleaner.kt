package edu.swun.aci.app.ui.app.pickup.platform

import android.net.Uri
import android.webkit.CookieManager
import edu.swun.aci.app.ui.app.pickup.PickupCodePolicy
import edu.swun.aci.app.ui.app.pickup.ScopedSessionClearResult
import edu.swun.aci.app.ui.app.pickup.ScopedSessionCleaner

/**
 * 只清理淘宝 / 菜鸟 / 天猫 / 支付宝 / 阿里巴巴作用域的 Cookie。
 *
 * 先 `getCookie` 拿名字，再 `setCookie` 一份过期串；**禁止**
 * `CookieManager.removeAllCookies()`，否则校园教务的登录通行证会一起消失
 * （ADR-0004）。域名判断复用 [PickupCodePolicy] 的纯函数，平台层不再写第二份。
 */
class AndroidScopedSessionCleaner(
    private val cookieManager: CookieManager = CookieManager.getInstance(),
) : ScopedSessionCleaner {

    override suspend fun clearPickupSessions(): ScopedSessionClearResult = try {
        PickupCookieCleaner.clear(cookieManager)
        ScopedSessionClearResult.Cleared
    } catch (e: Exception) {
        ScopedSessionClearResult.Failed(e.javaClass.simpleName)
    }
}

/** WebView 原型页与「快递驿站」聚合页共用同一份作用域清理逻辑。 */
object PickupCookieCleaner {

    fun clear(cookieManager: CookieManager) {
        for (url in PickupCodePolicy.cookieProbeUrls()) {
            val host = Uri.parse(url).host
            // 双保险：探测清单被误改时，非取件域名也走不到 setCookie。
            if (!PickupCodePolicy.isPickupCookieHost(host)) continue
            val cookies = cookieManager.getCookie(url).orEmpty()
            if (cookies.isBlank()) continue
            val domain = PickupCodePolicy.registrableDomain(host)
            for (pair in cookies.split(';')) {
                val name = pair.substringBefore('=').trim()
                if (name.isEmpty()) continue
                cookieManager.setCookie(url, PickupCodePolicy.expiredCookie(name))
                if (domain != null) {
                    cookieManager.setCookie(url, PickupCodePolicy.expiredCookie(name, domain))
                    cookieManager.setCookie(url, PickupCodePolicy.expiredCookie(name, ".$domain"))
                }
            }
        }
        cookieManager.flush()
    }
}
