package edu.swun.aci.signer

/**
 * 登录相关的纯策略：提交模式、首登准入、缓存基线、清理放行与失败路由。
 *
 * 这些判断原来住在界面层的 `VerifiedLoginGate` 里，但它们只依赖 core 的模型。
 * 放进这里之后，[LoginTransaction] 能在纯 JVM 上执行整段登录顺序，
 * 界面层只剩薄委托（依赖首页失败模型的 `ledgerHomeFailure` 仍留在 App）。
 */
object LoginPolicy {

    /**
     * 进首页只看已验证登录（VerifiedLogin）。
     *
     * 本机凭据（StoredCredential）是 **自动重登** 的前提，不是进首页的前提：
     * 保存凭据失败时，用户仍应能凭这次已校验的登录使用课表，只是暂时没有自动重登
     * （ADR-0011）。缺凭据的事实由宿主单独提示，不能再把整次登录作废。
     */
    fun admitsHome(loginVerified: Boolean): Boolean = loginVerified

    /**
     * 首登放行条件：当日快照成功，并且整学期同步确实跑完、没有失败周。
     *
     * 教师详情失败不在这里挡：那是静默降级，不该把人留在登录页。
     * 请求中断或根本没拉整学期，则不算成功。
     */
    fun firstLoginReady(
        morningSucceeded: Boolean,
        semesterFetchAttempted: Boolean,
        semesterInterrupted: Boolean,
        semesterFailedWeeks: Int?,
    ): Boolean {
        if (!morningSucceeded || !semesterFetchAttempted || semesterInterrupted) return false
        val failed = semesterFailedWeeks ?: return false
        return failed == 0
    }

    /**
     * 这一次提交是首登、换成另一个账号，还是同一个账号再验一次。
     *
     * 没验证过一律当首登，哪怕输入框里的账号和上次记下的一样：上次并没有放行。
     */
    fun submitMode(wasVerified: Boolean, username: String, savedUsername: String): SubmitMode =
        when {
            !wasVerified -> SubmitMode.FIRST_LOGIN
            username != savedUsername -> SubmitMode.SWITCH_ACCOUNT
            else -> SubmitMode.SAME_ACCOUNT_REAUTH
        }

    /** 首登和换号在成功前都不能进首页。同一账号再验失败时，非密码问题留在首页。 */
    fun verifyingLogin(mode: SubmitMode): Boolean = mode != SubmitMode.SAME_ACCOUNT_REAUTH

    /**
     * 整学期策略能看见的旧缓存。
     *
     * 首登和换号成功前必须当没有缓存：看见上一份，就会把旧账号的课表并进新账号。
     * 同一账号再验才把 [cached] 原样交回去。
     */
    fun baselineSnapshotForSync(
        mode: SubmitMode,
        cached: CachedSemesterSnapshot?,
    ): CachedSemesterSnapshot? = if (verifyingLogin(mode)) null else cached

    /**
     * 清业务会话没得到 [CookieClearOutcome.Clean] 时，不允许接着跑同步。
     * 异常没有结果，和残留一样拦住。
     */
    fun allowsSync(outcome: CookieClearOutcome?): Boolean = outcome is CookieClearOutcome.Clean

    /**
     * 清理失败时不能把 VerifiedLogin 置真。
     * 本来已经验证过的保持原值，本来没有的保持假。
     */
    fun loginVerifiedAfterBlockedClear(wasVerified: Boolean): Boolean = wasVerified

    /**
     * 整学期没放行时，失败周里只要有瑞数拦截，种类就保持瑞数拦截。
     * 这样登录页才会给出官方校验入口。没有失败周时按接口异常。
     */
    fun unreadySemesterKind(weekStates: List<HealthState>): LoginFailureKind =
        if (weekStates.any { it == HealthState.RUSHI_BLOCKED }) {
            LoginFailureKind.RUSHI_BLOCKED
        } else {
            LoginFailureKind.API_ERROR
        }

    /**
     * 同步失败后去哪。
     *
     * 首登：任何失败都留在独立登录页，并且不把 VerifiedLogin 置真。
     * 换号：任何失败都留在登录层，原来的验证和课表不动。
     * 同一账号再验：密码、缺凭据、密文损坏回到登录层；其余留在首页失败卡片。
     */
    fun routeAfterFailure(mode: SubmitMode, kind: LoginFailureKind): SyncFailureRoute = when (mode) {
        SubmitMode.FIRST_LOGIN -> SyncFailureRoute.STAY_ON_LOGIN_UNVERIFIED
        SubmitMode.SWITCH_ACCOUNT -> SyncFailureRoute.REENTER_LOGIN_KEEP_VERIFIED
        SubmitMode.SAME_ACCOUNT_REAUTH -> when (kind) {
            LoginFailureKind.WRONG_CREDENTIALS,
            LoginFailureKind.NO_CREDENTIAL,
            LoginFailureKind.CREDENTIAL_CORRUPT,
            -> SyncFailureRoute.REENTER_LOGIN_KEEP_VERIFIED
            else -> SyncFailureRoute.STAY_ON_HOME_WITH_CARD
        }
    }
}

/** 这一次登录提交的三种模式。 */
enum class SubmitMode {
    FIRST_LOGIN,
    SWITCH_ACCOUNT,
    SAME_ACCOUNT_REAUTH,
}

/** 失败后界面应该回到哪一页。 */
enum class SyncFailureRoute {
    STAY_ON_LOGIN_UNVERIFIED,
    REENTER_LOGIN_KEEP_VERIFIED,
    STAY_ON_HOME_WITH_CARD,
}
