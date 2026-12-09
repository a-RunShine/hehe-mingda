package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** 登录纯策略在 :core-signer 内的直接契约（App 侧的薄委托另有 LoginSessionPolicyTest 守着）。 */
class LoginPolicyTest {

    @Test
    @DisplayName("进首页只看已验证登录；本机凭据只决定自动重登")
    fun admitsHomeNeedsVerifiedLoginOnly() {
        assertFalse(LoginPolicy.admitsHome(loginVerified = false))
        assertTrue(LoginPolicy.admitsHome(loginVerified = true))
    }

    @Test
    @DisplayName("首登只有整学期确实拉全、没有中断且零失败周才放行")
    fun firstLoginReadyNeedsCompleteSemester() {
        assertFalse(
            LoginPolicy.firstLoginReady(
                morningSucceeded = false,
                semesterFetchAttempted = true,
                semesterInterrupted = false,
                semesterFailedWeeks = 0,
            ),
        )
        assertFalse(
            LoginPolicy.firstLoginReady(
                morningSucceeded = true,
                semesterFetchAttempted = false,
                semesterInterrupted = false,
                semesterFailedWeeks = 0,
            ),
        )
        assertFalse(
            LoginPolicy.firstLoginReady(
                morningSucceeded = true,
                semesterFetchAttempted = true,
                semesterInterrupted = true,
                semesterFailedWeeks = 0,
            ),
        )
        assertFalse(
            LoginPolicy.firstLoginReady(
                morningSucceeded = true,
                semesterFetchAttempted = true,
                semesterInterrupted = false,
                semesterFailedWeeks = 2,
            ),
        )
        assertFalse(
            LoginPolicy.firstLoginReady(
                morningSucceeded = true,
                semesterFetchAttempted = true,
                semesterInterrupted = false,
                semesterFailedWeeks = null,
            ),
        )
        assertTrue(
            LoginPolicy.firstLoginReady(
                morningSucceeded = true,
                semesterFetchAttempted = true,
                semesterInterrupted = false,
                semesterFailedWeeks = 0,
            ),
            "教师详情失败不挡放行，只有失败周与中断挡",
        )
    }

    @Test
    @DisplayName("提交模式与缓存基线：首登/换号在放行前当没有缓存")
    fun submitModeAndBaseline() {
        assertEquals(
            SubmitMode.FIRST_LOGIN,
            LoginPolicy.submitMode(wasVerified = false, username = "b", savedUsername = "a"),
        )
        assertEquals(
            SubmitMode.SWITCH_ACCOUNT,
            LoginPolicy.submitMode(wasVerified = true, username = "b", savedUsername = "a"),
        )
        assertEquals(
            SubmitMode.SAME_ACCOUNT_REAUTH,
            LoginPolicy.submitMode(wasVerified = true, username = "a", savedUsername = "a"),
        )
        assertTrue(LoginPolicy.verifyingLogin(SubmitMode.FIRST_LOGIN))
        assertTrue(LoginPolicy.verifyingLogin(SubmitMode.SWITCH_ACCOUNT))
        assertFalse(LoginPolicy.verifyingLogin(SubmitMode.SAME_ACCOUNT_REAUTH))

        val cached = CachedSemesterSnapshot(
            term = "2026-2027-1",
            syncedAtEpochMillis = 1L,
            schedule = SemesterSchedule(),
            teacherEnrichmentAttempted = true,
        )
        assertNull(LoginPolicy.baselineSnapshotForSync(SubmitMode.FIRST_LOGIN, cached))
        assertNull(LoginPolicy.baselineSnapshotForSync(SubmitMode.SWITCH_ACCOUNT, cached))
        assertEquals(cached, LoginPolicy.baselineSnapshotForSync(SubmitMode.SAME_ACCOUNT_REAUTH, cached))
    }

    @Test
    @DisplayName("失败路由：首登留未验证登录页；换号回登录层；同账号按失败种类分流")
    fun routeAfterFailure() {
        for (kind in LoginFailureKind.entries) {
            assertEquals(
                SyncFailureRoute.STAY_ON_LOGIN_UNVERIFIED,
                LoginPolicy.routeAfterFailure(SubmitMode.FIRST_LOGIN, kind),
            )
            assertEquals(
                SyncFailureRoute.REENTER_LOGIN_KEEP_VERIFIED,
                LoginPolicy.routeAfterFailure(SubmitMode.SWITCH_ACCOUNT, kind),
            )
        }
        for (kind in listOf(
            LoginFailureKind.WRONG_CREDENTIALS,
            LoginFailureKind.NO_CREDENTIAL,
            LoginFailureKind.CREDENTIAL_CORRUPT,
        )) {
            assertEquals(
                SyncFailureRoute.REENTER_LOGIN_KEEP_VERIFIED,
                LoginPolicy.routeAfterFailure(SubmitMode.SAME_ACCOUNT_REAUTH, kind),
                kind.wire,
            )
        }
        for (kind in listOf(
            LoginFailureKind.RUSHI_BLOCKED,
            LoginFailureKind.API_ERROR,
            LoginFailureKind.TRANSIENT,
            LoginFailureKind.COOKIE_RESIDUAL,
            LoginFailureKind.INTERNAL_INCONSISTENT,
        )) {
            assertEquals(
                SyncFailureRoute.STAY_ON_HOME_WITH_CARD,
                LoginPolicy.routeAfterFailure(SubmitMode.SAME_ACCOUNT_REAUTH, kind),
                kind.wire,
            )
        }
    }

    @Test
    @DisplayName("Cookie 清理放行与未放行时已验证登录保持原值")
    fun cookieClearGate() {
        assertTrue(LoginPolicy.allowsSync(CookieClearOutcome.Clean))
        assertFalse(
            LoginPolicy.allowsSync(
                CookieClearOutcome.Residual(names = setOf("CASTGC"), locations = listOf("ktkq/")),
            ),
        )
        assertFalse(LoginPolicy.allowsSync(null))
        assertFalse(LoginPolicy.loginVerifiedAfterBlockedClear(wasVerified = false))
        assertTrue(LoginPolicy.loginVerifiedAfterBlockedClear(wasVerified = true))
    }

    @Test
    @DisplayName("整学期未放行时，失败周里有瑞数拦截就保留瑞数分类")
    fun unreadySemesterKindKeepsRushi() {
        assertEquals(
            LoginFailureKind.RUSHI_BLOCKED,
            LoginPolicy.unreadySemesterKind(listOf(HealthState.API_ERROR, HealthState.RUSHI_BLOCKED)),
        )
        assertEquals(
            LoginFailureKind.API_ERROR,
            LoginPolicy.unreadySemesterKind(listOf(HealthState.API_ERROR)),
        )
        assertEquals(LoginFailureKind.API_ERROR, LoginPolicy.unreadySemesterKind(emptyList()))
    }

    @Test
    @DisplayName("登录提交只清业务会话：换号/登录前不清凭据与派生缓存，也绝不全清 Cookie")
    fun submitHygieneKeepsCredentialAndRushi() {
        for (reason in listOf(SessionHygiene.Reason.PRE_LOGIN, SessionHygiene.Reason.SWITCH_ACCOUNT)) {
            val plan = SessionHygiene.plan(reason)
            assertFalse(plan.clearStoredCredential, reason.name)
            assertFalse(plan.clearDerivedCaches, reason.name)
            assertTrue(plan.clearAuthSessionCookies, reason.name)
            assertTrue(plan.preserveRushiGate, reason.name)
            assertFalse(plan.removeAllCookies, reason.name)
        }
        assertEquals(
            SessionHygiene.Reason.SWITCH_ACCOUNT,
            SessionHygiene.Reason.forSubmitMode(SubmitMode.SWITCH_ACCOUNT),
        )
        assertEquals(
            SessionHygiene.Reason.PRE_LOGIN,
            SessionHygiene.Reason.forSubmitMode(SubmitMode.FIRST_LOGIN),
        )
        assertEquals(
            SessionHygiene.Reason.PRE_LOGIN,
            SessionHygiene.Reason.forSubmitMode(SubmitMode.SAME_ACCOUNT_REAUTH),
        )
        val logout = SessionHygiene.plan(SessionHygiene.Reason.LOGOUT)
        assertTrue(logout.clearStoredCredential)
        assertTrue(logout.clearDerivedCaches)
        assertFalse(logout.removeAllCookies)
        assertFalse(logout.verifiedLogin)
    }
}
