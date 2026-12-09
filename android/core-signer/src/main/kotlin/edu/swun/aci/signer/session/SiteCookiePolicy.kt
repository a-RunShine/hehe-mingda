package edu.swun.aci.signer.session

import edu.swun.aci.signer.AuthSessionCookies
import edu.swun.aci.signer.JwcUrl
import edu.swun.aci.signer.SessionCookiePlan
import edu.swun.aci.signer.WebDiagnostics

/**
 * 一个站点自己的 Cookie 域：认证 Cookie 名单 + 枚举 / 清理入口 + Path / Domain 形态。
 *
 * 为什么必须按站点分开：`AuthSessionCookies.NAMES` 严格 6 个，只对 ktkq / authserver
 * 成立；gyglxt 是另一套瑞数部署，Cookie 名与 Path 都可能不同。把课堂的名单套到
 * gyglxt 上，要么清掉它的瑞数通行证（下一次请求 400 空体），要么旧票据没清干净
 * （自动重登带着旧 `CASTGC` 循环）。
 */
data class SiteCookieScope(
    val site: CampusSite,
    val authCookieNames: Set<String>,
    val enumerationUrls: List<String>,
    val clearTargetUrls: List<String>,
    val clearPaths: List<String>,
    val domainScopes: List<String> = listOf("", ".swun.edu.cn"),
)

/** 一条「同名但立刻过期」的清理动作。名称与位置保留，值一律不出现。 */
data class CookieExpiry(
    val name: String,
    val url: String,
    val path: String,
    val domainScope: String,
) {
    /** 平台适配器写回 `CookieManager` 的 Set-Cookie 值。 */
    fun headerValue(): String =
        SessionCookiePlan.expiryCookieValue(name, path, domainScope)
}

/** 按站点登记的 Cookie 白名单与清理计划。没有「清全部」，也没有黑名单。 */
object SiteCookiePolicy {

    val KTKQ: SiteCookieScope = SiteCookieScope(
        site = CampusSite.KTKQ,
        authCookieNames = AuthSessionCookies.NAMES.toSet(),
        enumerationUrls = SessionCookiePlan.ENUMERATION_URLS,
        clearTargetUrls = SessionCookiePlan.CLEAR_TARGET_URLS,
        clearPaths = SessionCookiePlan.CLEAR_PATHS,
        domainScopes = SessionCookiePlan.DOMAIN_SCOPES,
    )

    /**
     * 公寓晚打卡站点的认证 Cookie。
     *
     * 这里的名单刻意是 gyglxt 自己的最小集合，而不是课堂的 6 个：它的瑞数通行证
     * 由页面握手种下，名字随会话变化，**不在这份名单里**。名单仍待真机确认，
     * 但方向是「只登记本站点明确要清的认证票据」。
     */
    val GYGLXT: SiteCookieScope = SiteCookieScope(
        site = CampusSite.GYGLXT,
        authCookieNames = setOf("CASTGC", "route", "routes"),
        enumerationUrls = listOf(
            "https://gyglxt.swun.edu.cn/",
            "https://gyglxt.swun.edu.cn/index",
        ),
        clearTargetUrls = listOf("https://gyglxt.swun.edu.cn/"),
        clearPaths = listOf("/"),
    )

    /** 教务只读接口：普通 Java Web 会话，没有瑞数。 */
    val JWXT: SiteCookieScope = SiteCookieScope(
        site = CampusSite.JWXT,
        authCookieNames = setOf("JSESSIONID", "route", "routes"),
        enumerationUrls = listOf(
            "https://jwxt.swun.edu.cn/",
            "https://jwxt.swun.edu.cn/jwglxt/",
        ),
        clearTargetUrls = listOf("https://jwxt.swun.edu.cn/"),
        clearPaths = listOf("/", "/jwglxt", "/jwglxt/"),
    )

    /** 原生网关走 appKey + 无盐 MD5，不依赖 Cookie，所以没有可清的认证 Cookie。 */
    val NATIVE_GATEWAY: SiteCookieScope = SiteCookieScope(
        site = CampusSite.NATIVE_GATEWAY,
        authCookieNames = emptySet(),
        enumerationUrls = listOf("https://app.swun.edu.cn/"),
        clearTargetUrls = listOf("https://app.swun.edu.cn/"),
        clearPaths = listOf("/"),
    )

    fun forSite(site: CampusSite): SiteCookieScope = when (site) {
        CampusSite.KTKQ -> KTKQ
        CampusSite.GYGLXT -> GYGLXT
        CampusSite.JWXT -> JWXT
        CampusSite.NATIVE_GATEWAY -> NATIVE_GATEWAY
    }

    /**
     * 生成清理动作：只认 [SiteCookieScope.authCookieNames] 里的名字。
     *
     * 不传「清什么」的开关，也不提供 `removeAllCookies` 的等价物；不属于本站点白名单
     * 的 Cookie（尤其瑞数通行证）连一个过期头都不会收到。
     */
    fun expiries(scope: SiteCookieScope, observedNames: Set<String>): List<CookieExpiry> {
        val names = observedNames.filter { it in scope.authCookieNames }.sorted()
        return names.flatMap { name ->
            scope.clearTargetUrls.flatMap { url ->
                scope.clearPaths.flatMap { path ->
                    scope.domainScopes.map { domain ->
                        CookieExpiry(name = name, url = url, path = path, domainScope = domain)
                    }
                }
            }
        }
    }
}

/** 平台 Cookie 容器的最小端口；测试用内存实现，生产用 `CookieManager` 适配。 */
interface SiteCookieJar {
    fun namesAt(url: String): Set<String>
    fun expire(expiry: CookieExpiry)
    fun flush()
}

/** 按站点执行清理，并回读确认没有残留。绝不把「有残留」表示成成功。 */
object SiteCookieCleaner {

    fun clear(scope: SiteCookieScope, jar: SiteCookieJar): edu.swun.aci.signer.CookieClearOutcome {
        val observed = LinkedHashSet<String>()
        scope.enumerationUrls.forEach { observed += jar.namesAt(it) }

        SiteCookiePolicy.expiries(scope, observed).forEach(jar::expire)
        jar.flush()

        val residual = LinkedHashSet<String>()
        val locations = LinkedHashSet<String>()
        scope.enumerationUrls.forEach { url ->
            val host = JwcUrl.hostOf(url) ?: "<invalid-url>"
            val path = WebDiagnostics.pathLabel(url)
            jar.namesAt(url).filter { it in scope.authCookieNames }.forEach { name ->
                residual += name
                locations += name + "@" + host + path
            }
        }
        return if (residual.isEmpty()) {
            edu.swun.aci.signer.CookieClearOutcome.Clean
        } else {
            edu.swun.aci.signer.CookieClearOutcome.Residual(
                names = residual,
                locations = locations.toList(),
            )
        }
    }
}
