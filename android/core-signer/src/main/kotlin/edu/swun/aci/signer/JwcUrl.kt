package edu.swun.aci.signer

import java.net.URI
import java.net.URISyntaxException

/**
 * 教务域判定与 URL 脱敏展示。与 `tools/signer.py:is_jwc_url` /
 * `cloud/login.py:_safe_origin_label` 逐条对齐。
 */
object JwcUrl {

    /** 教务系统主机名。精确相等，**不是** contains。 */
    const val JWC_HOST: String = "ktkq.swun.edu.cn"

    /** 教务移动端入口（前台 WebView 登录页与离屏探针落地页都用它）。 */
    const val JWC_MOBILE_ENTRY: String = "https://" + JWC_HOST + "/jwmobile/index"

    /**
     * URL 是否**真正**落在教务域。
     *
     * 为什么不能用 `"ktkq.swun.edu.cn" in url`：CAS 登录页会把原始目标地址塞进
     * `?service=https%3A%2F%2Fktkq.swun.edu.cn...`，于是「还停在 CAS 登录页」会被
     * 误判成「已经跳回教务系统」——业务会话其实没建立。判据只能是 hostname 精确相等。
     *
     * 畸形 URL 一律返回 false（Python 侧捕获 ValueError 返回 False）：本函数在健康
     * 判定与 CAS 落地判定两条路径上被调用，抛出去会把一次可读的 session_expired
     * 变成未捕获崩溃。
     */
    fun isJwcUrl(url: String?): Boolean {
        val host = hostOf(url) ?: return false
        return host.equals(JWC_HOST, ignoreCase = true)
    }

    /** 空 URL / `about:blank` 这类「还没开始导航」的占位，不能当成加载完成。 */
    fun isNavigable(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return !url.startsWith("about:", ignoreCase = true) &&
            !url.startsWith("data:", ignoreCase = true)
    }

    /**
     * 脱敏 URL 展示：只保留 `scheme://netloc`。
     *
     * 为什么必须脱敏：CAS 回跳 URL 里带 `ticket=ST-...`，直接打进日志就是把凭据写进
     * 了日志。与 `cloud/login.py:_safe_origin_label` 同一口径。
     */
    fun safeOriginLabel(url: String?): String {
        if (url.isNullOrEmpty()) return "<empty>"
        val uri = try {
            URI(url)
        } catch (e: URISyntaxException) {
            return "<invalid-url>"
        }
        val scheme = uri.scheme.orEmpty()
        val authority = uri.rawAuthority.orEmpty()
        return if (scheme.isNotEmpty() && authority.isNotEmpty()) {
            "$scheme://$authority"
        } else {
            val head = url.split("?", limit = 2).first()
            head.take(80).ifEmpty { "<empty>" }
        }
    }

    /**
     * 取 URL 的 hostname（畸形输入返回 null，不抛异常）。
     *
     * 公开它是为了让离屏探针能在 `onPageFinished` 里做**代际收敛**：
     * 只有「这一轮导航期望的 host」才算加载完成，中途的 302/412 跳转页不算。
     */
    fun hostOf(url: String?): String? {
        if (url.isNullOrEmpty()) return null
        return try {
            // URI(...).host 对畸形输入返回 null 而不是抛异常；个别写法会抛
            // URISyntaxException（未闭合的 IPv6 括号），统一按「不是教务域」处理。
            URI(url).host
        } catch (e: URISyntaxException) {
            null
        }
    }
}
