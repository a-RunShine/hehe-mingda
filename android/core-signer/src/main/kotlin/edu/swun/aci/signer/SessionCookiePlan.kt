package edu.swun.aci.signer

/**
 * 选择性清业务 Cookie 的**执行计划**：枚举哪些 URL、按哪些 Path / Domain 写过期、
 * 以及「清完之后怎么算清干净」。
 *
 * 为什么单独成一处：真机上 `CookieManager.setCookie` 的匹配键是
 * **name + domain + path 三者同时相等**，任一不等就是「写入一个同名同域但不同 Path
 * 的过期 cookie」，原 cookie 原样存活。而原 cookie 到底落在哪个 domain/path，
 * 只能靠「枚举全部入口 + 按所有常见组合各写一次过期」来覆盖。这份组合表要能被
 * JVM 单测直接断言，否则它只能靠一次真机试验来证明——而真机上它看起来总是成功。
 *
 * 全工程仍然严禁 `removeAllCookies()`：清理范围被 [AuthSessionCookies.NAMES]
 * 这 6 个名字锁死，瑞数通行证一个字节都不动。
 */
object SessionCookiePlan {

    /**
     * 枚举 cookie 时必须覆盖的入口。
     *
     * 为什么是 4 个而不是 1 个：`getCookie` 只返回**该 URL 视角可见**的 cookie。
     * `CASTGC` / `routes` / `happyVoyage` 落在 `authserver.swun.edu.cn`，
     * 只问教务入口永远看不到它们，于是「6 个全清」在循环体里就退化成 3 个。
     */
    val ENUMERATION_URLS: List<String> = listOf(
        "https://ktkq.swun.edu.cn/",
        "https://ktkq.swun.edu.cn/jwmobile/index",
        "https://ktkq.swun.edu.cn/jwmobile/auth/index",
        "https://ktkq.swun.edu.cn/jwmobile/biz/user/info",
        "https://authserver.swun.edu.cn/",
        "https://authserver.swun.edu.cn/authserver/login",
    )

    /** 写过期时用的 URL（决定 host）。与 [ENUMERATION_URLS] 的两个 host 一一对应。 */
    val CLEAR_TARGET_URLS: List<String> = listOf(
        "https://ktkq.swun.edu.cn/",
        "https://authserver.swun.edu.cn/",
    )

    /**
     * 原 cookie 可能落在这几种 Path 上。
     *
     * 为什么同时列 `/jwmobile` 与 `/jwmobile/`（带尾斜杠）、`/authserver` 与 `/authserver/`
     * （2026-11-27 真机 22:18:46 实测残留 `route,Authorization`）：
     * 在 Chromium cookie 键 `(name, domain, path)` 里，`/jwmobile` 与 `/jwmobile/`
     * 是**两条不同的路径**；而 `getCookie(".../jwmobile/index")` 会同时命中这两者。
     * 只按不带斜杠清，带上尾斜杠的 `route` / `Authorization` 会原样存活并被回读捕获。
     */
    val CLEAR_PATHS: List<String> = listOf(
        "/",
        "/jwmobile",
        "/jwmobile/",
        "/jwmobile/index",
        "/jwmobile/auth",
        "/jwmobile/auth/",
        "/jwmobile/biz",
        "/jwmobile/biz/",
        "/authserver",
        "/authserver/",
        "/authserver/login",
    )

    /**
     * Domain 形态：`""` = host-only（不写 Domain 属性），`".swun.edu.cn"` = 域级。
     *
     * 只写 URL 不写 Domain 得到的是 host-only cookie；若原 cookie 是域级（例如
     * `Domain=ktkq.swun.edu.cn` 在 Chromium 里存为 `.ktkq.swun.edu.cn`），
     * host-only 与 `.swun.edu.cn` 都匹配不到它。所以还要按目标站点补全同主机的显式 Domain。
     */
    val DOMAIN_SCOPES: List<String> = listOf("", ".swun.edu.cn")

    /** 为指定清理目标 URL 生成需要覆盖的全部 Domain 形态（host-only / 根域 / 当前主机名）。 */
    fun domainScopesFor(targetUrl: String): List<String> {
        val host = JwcUrl.hostOf(targetUrl)
        return if (host.isNullOrEmpty()) DOMAIN_SCOPES else DOMAIN_SCOPES + host
    }

    /** 过期时刻的固定写法：1970-01-01，与系统时钟无关（不能用「当前时间 - 1 天」）。 */
    const val EXPIRY_DATE: String = "Thu, 01 Jan 1970 00:00:00 GMT"

    /**
     * 生成一条「同名但立刻过期」的 Set-Cookie 值。
     *
     * @param domainScope `""` 表示 host-only（不追加 Domain 属性）
     */
    fun expiryCookieValue(name: String, path: String, domainScope: String): String {
        val base = name + "=; Max-Age=0; Expires=" + EXPIRY_DATE + "; Path=" + path
        return if (domainScope.isEmpty()) base else base + "; Domain=" + domainScope
    }

    /** 从 `getCookie` 的返回头里解析出 cookie 名集合（值是脏的，只要名字）。 */
    fun cookieNames(header: String?): Set<String> {
        if (header.isNullOrBlank()) return emptySet()
        return header.split(";")
            .mapNotNull { part ->
                val index = part.indexOf('=')
                if (index <= 0) null else part.substring(0, index).trim().ifEmpty { null }
            }
            .toSet()
    }

    /**
     * 回读验证：回读头里仍然出现的、属于白名单的名字。
     *
     * 返回**非空**即「没清干净」，调用方必须显式失败/告警，绝不能静默当成功。
     * 这正是旧实现的病灶：`flush()` 返回、日志无事，但 `CASTGC` 还在。
     */
    fun residualNames(headers: List<String?>, expected: Collection<String>): Set<String> {
        val wanted = expected.toSet()
        val seen = headers.flatMap { cookieNames(it) }.toSet()
        return seen.intersect(wanted)
    }

    /**
     * 脱敏后的残留定位（`cookie名@域+路径`）：只带结构位置，绝不带 Cookie 值。
     *
     * 2026-11-27 真机出现 `残留 route,Authorization` 时，只看名字不知道它们挂在
     * `ktkq` 还是 `authserver`、`/` 还是 `/jwmobile/index`；带上纯位置标签即可直接定位。
     */
    fun residualLocations(
        urls: List<String>,
        headers: List<String?>,
        expected: Collection<String>,
    ): List<String> {
        val wanted = expected.toSet()
        val out = LinkedHashSet<String>()
        urls.zip(headers).forEach { (url, header) ->
            val location = JwcUrl.safeOriginLabel(url) + WebDiagnostics.pathLabel(url)
            for (name in cookieNames(header)) {
                if (name in wanted) out += name + "@" + location
            }
        }
        return out.toList()
    }

    /**
     * 是否允许清 `localStorage.EM_TOKEN`：**只有当前页真在教务域才清**。
     *
     * 与 `cloud/login.py:499-502` 同口径：停在 CAS 页时 `EM_TOKEN` 属于另一个 origin，
     * 在这个上下文里删它既无效也掩盖了「还没跳回教务域」这个事实。
     */
    fun shouldClearLocalStorage(currentUrl: String?): Boolean = JwcUrl.isJwcUrl(currentUrl)

    /**
     * 把 Cookie 回读和 `EM_TOKEN` 的删除结果合成一次清理结局。
     *
     * 不在教务域，或者 `removeItem` 没有回传 `ok`，都不能报 [CookieClearOutcome.Clean]。
     * 这两种情况都把 [AuthSessionCookies.LOCAL_STORAGE_EM_TOKEN] 算进残留，并带上不含查询串的位置说明。
     * Cookie 名单里的残留照旧并进去。
     */
    fun finishClearOutcome(
        onJwcOrigin: Boolean,
        localStorageCleared: Boolean,
        cookieResidual: Set<String>,
        cookieLocations: List<String>,
        originLabel: String,
    ): CookieClearOutcome {
        if (onJwcOrigin && localStorageCleared && cookieResidual.isEmpty()) {
            return CookieClearOutcome.Clean
        }
        val names = LinkedHashSet<String>()
        names.addAll(cookieResidual)
        val locations = ArrayList<String>(cookieLocations)
        if (!onJwcOrigin || !localStorageCleared) {
            names.add(AuthSessionCookies.LOCAL_STORAGE_EM_TOKEN)
            val reason = if (!onJwcOrigin) "不在教务域" else "removeItem未确认"
            val where = originLabel.ifBlank { "<empty>" }
            locations.add(AuthSessionCookies.LOCAL_STORAGE_EM_TOKEN + "@" + where + "(" + reason + ")")
        }
        return CookieClearOutcome.Residual(names, locations)
    }
}

/** 选择性清 Cookie 的结果。绝不把「有残留」表示成成功。 */
sealed class CookieClearOutcome {
    data object Clean : CookieClearOutcome()
    data class Residual(
        val names: Set<String>,
        val locations: List<String> = emptyList(),
    ) : CookieClearOutcome()
}
