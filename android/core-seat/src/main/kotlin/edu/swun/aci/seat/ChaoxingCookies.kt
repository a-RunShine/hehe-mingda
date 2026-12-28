package edu.swun.aci.seat

/**
 * 超星（office.chaoxing.com）独立的 Cookie 作用域与白名单。
 *
 * 为什么单独一份：现有校园会话的 6 个认证 Cookie 名单（`AuthSessionCookies`）只对
 * ktkq / authserver 成立，`CampusSite` 四站枚举也不包含超星。把超星塞进四站枚举会
 * 让「清哪个站点」的边界重新混在一起；把它的 Cookie 名混进现有 6 个名单则直接违反
 * ADR-0012。这里只登记 office / passport 超星域上的认证 Cookie，退出登录或换号时
 * 只按这份白名单清超星，不碰 CASTGC、瑞数通行证、教务或其它校园会话。
 *
 * 全工程仍严禁 `CookieManager.removeAllCookies()`；清理只对白名单内名字生成
 * 「立刻过期」的 Set-Cookie 值，并且只在超星 host 上执行。
 */
data class ChaoxingCookieExpiry(
    val name: String,
    val url: String,
    val path: String,
    val domainScope: String,
) {
    /** 写回 `CookieManager` 的 Set-Cookie 值：名字保留、值清空、立刻过期。 */
    fun headerValue(): String = buildString {
        append(name).append("=; Max-Age=0; path=").append(path)
        if (domainScope.isNotEmpty()) append("; Domain=").append(domainScope)
        append("; Secure")
    }
}

object ChaoxingCookies {

    /** 超星选座与数据接口的 origin。 */
    const val ORIGIN: String = "https://office.chaoxing.com"
    const val HOST: String = "office.chaoxing.com"
    const val PASSPORT_HOST: String = "passport2.chaoxing.com"

    /** 超星域上需要清理的认证 Cookie 名（独立白名单，不含任何校园站点票据）。 */
    val AUTH_COOKIE_NAMES: Set<String> = setOf(
        "JSESSIONID",
        "route",
        "cx_p_token",
        "p_auth_token",
        "UID",
        "_uid",
        "uf",
        "vc",
        "vc2",
        "vc3",
        "fid",
        "DSSTASH_LOG",
    )

    /** 枚举 Cookie 的 URL（覆盖根路径、选座页与数据接口路径）。 */
    val ENUMERATION_URLS: List<String> = listOf(
        "$ORIGIN/",
        "$ORIGIN/front/apps/seat/select?id=${SeatRules.FIRST_ROOM_ID}",
        "$ORIGIN/data/apps/seat/room/info",
        "$ORIGIN/data/apps/seat/seat/getusedtimes",
        "https://$PASSPORT_HOST/",
    )

    /** 允许清理的 host（只可能是超星域）。 */
    val ALLOWED_HOSTS: Set<String> = setOf(HOST, PASSPORT_HOST)

    /** 清理时覆盖的 Path；Cookie 可能只在子路径下发。 */
    val CLEAR_PATHS: List<String> = listOf(
        "/",
        "/front",
        "/front/apps/seat",
        "/data",
        "/data/apps/seat",
    )

    /** host-only 与父域两种形态都要覆盖，否则同名 Cookie 可能残留。 */
    val DOMAIN_SCOPES: List<String> = listOf("", ".chaoxing.com")

    fun isAuthCookie(name: String?): Boolean = name != null && name in AUTH_COOKIE_NAMES

    fun isAllowedHost(host: String?): Boolean = host != null && host.lowercase() in ALLOWED_HOSTS

    /** 从 `CookieManager.getCookie(url)` 的原始串里取 Cookie 名（不保留值）。 */
    fun observedNames(cookieHeader: String?): Set<String> {
        if (cookieHeader.isNullOrBlank()) return emptySet()
        return cookieHeader.split(';')
            .mapNotNull { part ->
                val eq = part.indexOf('=')
                if (eq <= 0) return@mapNotNull null
                part.substring(0, eq).trim().takeIf { it.isNotEmpty() }
            }
            .toSet()
    }

    /**
     * 生成清理动作：只认白名单内的名字，只对超星 URL 生成过期头。
     * 不在白名单里的 Cookie（以及任何其它域名的会话）连一个过期头都不会收到。
     */
    fun expiries(observedNames: Set<String>): List<ChaoxingCookieExpiry> {
        val names = observedNames.filter { isAuthCookie(it) }.sorted()
        return names.flatMap { name ->
            ENUMERATION_URLS.flatMap { url ->
                val host = runCatching { java.net.URI(url).host }.getOrNull()
                if (!isAllowedHost(host)) return@flatMap emptyList()
                CLEAR_PATHS.flatMap { path ->
                    DOMAIN_SCOPES.map { domain ->
                        ChaoxingCookieExpiry(name = name, url = url, path = path, domainScope = domain)
                    }
                }
            }
        }
    }
}
