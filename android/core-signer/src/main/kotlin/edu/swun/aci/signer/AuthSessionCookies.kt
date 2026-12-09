package edu.swun.aci.signer

/**
 * 选择性清理的 Cookie 名单 —— **严格 6 个**，与 `cloud/login.py:_AUTH_SESSION_COOKIE_NAMES`
 * （v0.0.3 / PR #67）逐字一致。
 *
 * 为什么是**白名单**而不是「排除瑞数」的黑名单：瑞数通行证 cookie 的名字随会话下发、
 * 随时会变（仓库口径里一律写成 `[COOKIE_NAME]` 占位符，不写实名）。任何「除了 X 之外的
 * 都清」的写法都注定在某次改名后把通行证一起清掉 —— 而空 profile 会被瑞数直接以
 * 400 空体拦截，于是「本来重新登录一次就好」变成死局（ADR-0004）。
 *
 * 所以本模块只回答一个问题：**这个名字是否在那 6 个之内**。不在，就一个字都别动。
 * 全工程严禁调用 `CookieManager.removeAllCookies()`。
 */
object AuthSessionCookies {

    /** 业务会话与 CAS 票据 cookie：清理只清这些。 */
    val NAMES: List<String> = listOf(
        "Authorization",
        "JSESSIONID",
        "route",
        "routes",
        "CASTGC",
        "happyVoyage",
    )

    /**
     * localStorage 里需要一并清掉的键。
     *
     * `EM_TOKEN` 是教务前端自己存的一份业务令牌。只清 cookie 却留着它，自动重登后
     * 前端仍会带着旧令牌请求 —— 「清干净了」这个前提就不成立。
     */
    const val LOCAL_STORAGE_EM_TOKEN: String = "EM_TOKEN"

    /** 期望的名单长度（单测与运行时自检共用，避免「名单悄悄变长」）。 */
    const val EXPECTED_SIZE: Int = 6

    /** 这个名字是否属于「业务会话 / CAS 票据」这一组（true = 可以清）。 */
    fun isAuthSessionCookie(name: String?): Boolean = name != null && NAMES.contains(name)

    /**
     * 这个名字是否**可以安全清理**。当前就是 [isAuthSessionCookie] 的别名，
     * 但保留独立名字是因为调用点的语义是「可以清吗」，不是「是不是这一类」。
     */
    fun mayClear(name: String?): Boolean = isAuthSessionCookie(name)

    init {
        require(NAMES.size == EXPECTED_SIZE) {
            "业务 Cookie 名单必须严格 $EXPECTED_SIZE 个，实际 ${NAMES.size}"
        }
        require(NAMES.toSet().size == NAMES.size) { "业务 Cookie 名单里不能有重复项" }
    }
}
