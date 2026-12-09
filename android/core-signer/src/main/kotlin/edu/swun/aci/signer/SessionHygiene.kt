package edu.swun.aci.signer

/**
 * 退出、换号、下一次登录提交前，要清什么、要留什么。
 *
 * 业务会话（AuthSession）的 Cookie 要清，瑞数通行证（RushiGate）要留。
 * 全清 Cookie 会把通行证一起废掉，下一轮请求直接被拦。
 */
object SessionHygiene {

    enum class Reason {
        PRE_LOGIN,
        SWITCH_ACCOUNT,
        LOGOUT,
        ;

        companion object {
            /** 登录提交这一轮该用哪份计划：换号单独一套，其余（含同账号再验）都按登录前处理。 */
            fun forSubmitMode(mode: SubmitMode): Reason = when (mode) {
                SubmitMode.SWITCH_ACCOUNT -> SWITCH_ACCOUNT
                SubmitMode.FIRST_LOGIN,
                SubmitMode.SAME_ACCOUNT_REAUTH,
                -> PRE_LOGIN
            }
        }
    }

    data class Plan(
        val clearStoredCredential: Boolean,
        val clearDerivedCaches: Boolean,
        val clearAuthSessionCookies: Boolean,
        val preserveRushiGate: Boolean,
        val removeAllCookies: Boolean,
        /**
         * 这一步结束时 VerifiedLogin 应处的值。
         * 首登仍是假。换号在新账号成功之前保持真，不能提前撤掉原来的验证。
         */
        val verifiedLogin: Boolean,
    )

    fun plan(reason: Reason): Plan = when (reason) {
        Reason.LOGOUT -> Plan(
            clearStoredCredential = true,
            clearDerivedCaches = true,
            clearAuthSessionCookies = true,
            preserveRushiGate = true,
            removeAllCookies = false,
            verifiedLogin = false,
        )
        // 登录提交只清业务会话。课表缓存和凭据要等这一轮真正成功再换，失败时原样留下。
        Reason.PRE_LOGIN -> Plan(
            clearStoredCredential = false,
            clearDerivedCaches = false,
            clearAuthSessionCookies = true,
            preserveRushiGate = true,
            removeAllCookies = false,
            verifiedLogin = false,
        )
        Reason.SWITCH_ACCOUNT -> Plan(
            clearStoredCredential = false,
            clearDerivedCaches = false,
            clearAuthSessionCookies = true,
            preserveRushiGate = true,
            removeAllCookies = false,
            verifiedLogin = true,
        )
    }
}
