package edu.swun.aci.app

import edu.swun.aci.app.cred.KeysetRecovery
import edu.swun.aci.app.data.SyncFailure
import edu.swun.aci.app.ui.app.LoginEntryPresentation
import edu.swun.aci.signer.SessionHygiene
import edu.swun.aci.app.ui.app.VerifiedLoginGate
import edu.swun.aci.signer.CachedSemesterSnapshot
import edu.swun.aci.signer.CookieClearOutcome
import edu.swun.aci.signer.HealthState
import edu.swun.aci.signer.LoginFailureKind
import edu.swun.aci.signer.LoginFailureMapper
import edu.swun.aci.signer.LoginPolicy
import edu.swun.aci.signer.SubmitMode
import edu.swun.aci.signer.SyncFailureRoute
import edu.swun.aci.signer.MorningSyncOutcome
import edu.swun.aci.signer.SemesterSchedule
import edu.swun.aci.signer.SessionLossReason
import java.io.IOException
import java.security.GeneralSecurityException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首登准入、登录页失败展示、会话清理和 Keyset 自愈。
 *
 * [CredentialVault.save] 把加密交给 [KeysetRecovery.run]：主密钥坏了清掉重建，只重试一次。
 */
class LoginSessionPolicyTest {

    @Test
    fun homeNeedsVerifiedLoginOnly() {
        assertFalse(LoginPolicy.admitsHome(loginVerified = false))
        assertTrue(LoginPolicy.admitsHome(loginVerified = true))
    }

    @Test
    fun firstLoginStaysClosedWhenCasSemesterOrInterruptFails() {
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
    }

    @Test
    fun firstLoginOpensWhenSemesterLandsEvenIfTeacherDetailsFail() {
        assertTrue(
            LoginPolicy.firstLoginReady(
                morningSucceeded = true,
                semesterFetchAttempted = true,
                semesterInterrupted = false,
                semesterFailedWeeks = 0,
            ),
        )
    }

    @Test
    fun logoutResetsVerificationAndExplicitLoginDoesNotEnterHome() {
        for (kind in LoginFailureKind.entries) {
            assertEquals(
                SyncFailureRoute.STAY_ON_LOGIN_UNVERIFIED,
                LoginPolicy.routeAfterFailure(SubmitMode.FIRST_LOGIN, kind),
            )
        }
        val logout = SessionHygiene.plan(SessionHygiene.Reason.LOGOUT)
        assertFalse(logout.verifiedLogin)
        assertTrue(logout.clearStoredCredential)
    }

    @Test
    fun verifiedUserKeepsHomeCardUnlessPasswordMismatches() {
        for (kind in listOf(
            LoginFailureKind.WRONG_CREDENTIALS,
            LoginFailureKind.NO_CREDENTIAL,
            LoginFailureKind.CREDENTIAL_CORRUPT,
        )) {
            assertEquals(
                kind.wire,
                SyncFailureRoute.REENTER_LOGIN_KEEP_VERIFIED,
                LoginPolicy.routeAfterFailure(SubmitMode.SAME_ACCOUNT_REAUTH, kind),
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
                kind.wire,
                SyncFailureRoute.STAY_ON_HOME_WITH_CARD,
                LoginPolicy.routeAfterFailure(SubmitMode.SAME_ACCOUNT_REAUTH, kind),
            )
        }
    }

    @Test
    fun submitModesKeepSwitchOnLoginSheetAndSameAccountNonPasswordOnHome() {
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
        assertNull(LoginPolicy.baselineSnapshotForSync(SubmitMode.SAME_ACCOUNT_REAUTH, null))
        assertEquals(
            cached,
            LoginPolicy.baselineSnapshotForSync(SubmitMode.SAME_ACCOUNT_REAUTH, cached),
        )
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
        assertEquals(
            SyncFailureRoute.STAY_ON_HOME_WITH_CARD,
            LoginPolicy.routeAfterFailure(SubmitMode.SAME_ACCOUNT_REAUTH, LoginFailureKind.API_ERROR),
        )
        assertEquals(
            SyncFailureRoute.STAY_ON_HOME_WITH_CARD,
            LoginPolicy.routeAfterFailure(SubmitMode.SAME_ACCOUNT_REAUTH, LoginFailureKind.RUSHI_BLOCKED),
        )
        assertEquals(
            SyncFailureRoute.REENTER_LOGIN_KEEP_VERIFIED,
            LoginPolicy.routeAfterFailure(
                SubmitMode.SAME_ACCOUNT_REAUTH,
                LoginFailureKind.WRONG_CREDENTIALS,
            ),
        )
    }

    @Test
    fun residualOrMissingClearBlocksSyncAndDoesNotVerify() {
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
    fun rushiWeekFailureKeepsOfficialVerificationEntry() {
        val kind = LoginPolicy.unreadySemesterKind(
            listOf(HealthState.API_ERROR, HealthState.RUSHI_BLOCKED),
        )
        assertEquals(LoginFailureKind.RUSHI_BLOCKED, kind)
        assertTrue(LoginEntryPresentation.showsOfficialVerification(kind))
        assertEquals(
            LoginFailureKind.API_ERROR,
            LoginPolicy.unreadySemesterKind(listOf(HealthState.API_ERROR)),
        )
        assertEquals(LoginFailureKind.API_ERROR, LoginPolicy.unreadySemesterKind(emptyList()))
        assertFalse(
            LoginEntryPresentation.showsOfficialVerification(
                LoginPolicy.unreadySemesterKind(emptyList()),
            ),
        )
    }

    @Test
    fun ledgerNonPasswordFailureBecomesHomeCard() {
        val card = VerifiedLoginGate.ledgerHomeFailure(
            SyncFailure(
                healthState = "api_error",
                sessionLossReason = null,
                detail = "接口 502",
                atEpochMillis = 1L,
            ),
        )
        assertEquals(LoginFailureKind.API_ERROR, card?.kind)
        assertEquals(
            SyncFailureRoute.STAY_ON_HOME_WITH_CARD,
            LoginPolicy.routeAfterFailure(SubmitMode.SAME_ACCOUNT_REAUTH, card!!.kind),
        )
        val rushi = VerifiedLoginGate.ledgerHomeFailure(
            SyncFailure(
                healthState = "rushi_blocked",
                sessionLossReason = null,
                detail = "412",
                atEpochMillis = 2L,
            ),
        )
        assertEquals(LoginFailureKind.RUSHI_BLOCKED, rushi?.kind)
        assertNull(
            VerifiedLoginGate.ledgerHomeFailure(
                SyncFailure(
                    healthState = "session_expired",
                    sessionLossReason = "cred_rejected",
                    detail = "密码不对",
                    atEpochMillis = 3L,
                ),
            ),
        )
        assertNull(VerifiedLoginGate.ledgerHomeFailure(null))
    }

    @Test
    fun officialEntryAppearsOnlyForRushiAndInputsStayUnmarked() {
        assertTrue(LoginEntryPresentation.showsOfficialVerification(LoginFailureKind.RUSHI_BLOCKED))
        assertFalse(LoginEntryPresentation.marksCredentialFields(LoginFailureKind.RUSHI_BLOCKED))
        assertEquals("前往官方页面完成验证", LoginEntryPresentation.OFFICIAL_ACTION)
        for (kind in listOf(
            null,
            LoginFailureKind.API_ERROR,
            LoginFailureKind.TRANSIENT,
            LoginFailureKind.WRONG_CREDENTIALS,
        )) {
            if (kind == LoginFailureKind.WRONG_CREDENTIALS) continue
            assertFalse(LoginEntryPresentation.showsOfficialVerification(kind))
            assertFalse(LoginEntryPresentation.marksCredentialFields(kind))
        }
        assertTrue(LoginEntryPresentation.marksCredentialFields(LoginFailureKind.WRONG_CREDENTIALS))
        assertFalse(LoginEntryPresentation.showsOfficialVerification(LoginFailureKind.WRONG_CREDENTIALS))
    }

    @Test
    fun scrubAvoidsDoubleOfficialAndMatchesOfficialButtonCopy() {
        val samples = buildList {
            for (state in HealthState.entries) {
                add(LoginFailureMapper.of(MorningSyncOutcome.Failed(state, "probe", null)))
            }
            for (reason in SessionLossReason.entries) {
                add(
                    LoginFailureMapper.of(
                        MorningSyncOutcome.Failed(HealthState.SESSION_EXPIRED, "probe", reason),
                    ),
                )
            }
        }
        for (failure in samples) {
            for (part in listOf(failure.title, failure.message, failure.hint)) {
                val scrubbed = LoginEntryPresentation.scrub(part)
                assertFalse("出现叠字：$scrubbed", scrubbed.contains("官方官方"))
                assertFalse("还留着教务：$scrubbed", scrubbed.contains("教务"))
                assertFalse("还留着学号：$scrubbed", scrubbed.contains("学号"))
            }
        }
        val rushi = LoginFailureMapper.of(MorningSyncOutcome.Failed(HealthState.RUSHI_BLOCKED, "412", null))
        val scrubbedMessage = LoginEntryPresentation.scrub(rushi.message)
        assertTrue(scrubbedMessage, scrubbedMessage.contains(LoginEntryPresentation.OFFICIAL_ACTION))
    }

    @Test
    fun preLoginAndSwitchClearAuthSessionButKeepCredentialAndRushi() {
        val preLogin = SessionHygiene.plan(SessionHygiene.Reason.PRE_LOGIN)
        assertFalse(preLogin.clearStoredCredential)
        assertFalse(preLogin.clearDerivedCaches)
        assertTrue(preLogin.clearAuthSessionCookies)
        assertTrue(preLogin.preserveRushiGate)
        assertFalse(preLogin.removeAllCookies)
        assertFalse(preLogin.verifiedLogin)
        val switch = SessionHygiene.plan(SessionHygiene.Reason.SWITCH_ACCOUNT)
        assertFalse(switch.clearStoredCredential)
        assertFalse(switch.clearDerivedCaches)
        assertTrue(switch.clearAuthSessionCookies)
        assertTrue(switch.preserveRushiGate)
        assertFalse(switch.removeAllCookies)
        assertTrue(switch.verifiedLogin)
    }

    @Test
    fun logoutClearsCredentialAndAuthSessionWithoutRemovingEveryCookie() {
        val plan = SessionHygiene.plan(SessionHygiene.Reason.LOGOUT)
        assertTrue(plan.clearStoredCredential)
        assertTrue(plan.clearDerivedCaches)
        assertTrue(plan.clearAuthSessionCookies)
        assertTrue(plan.preserveRushiGate)
        assertFalse(plan.removeAllCookies)
    }

    @Test
    fun corruptKeysetRebuildsOnceThenSucceeds() {
        var resets = 0
        var calls = 0
        val sealed = KeysetRecovery().run(resetKeyset = { resets += 1 }) {
            calls += 1
            if (calls == 1) throw GeneralSecurityException("bad keyset")
            "sealed".toByteArray()
        }
        assertEquals("sealed", sealed.toString(Charsets.UTF_8))
        assertEquals(1, resets)
        assertEquals(2, calls)
    }

    @Test
    fun corruptKeysetSecondFailureIsReported() {
        var resets = 0
        try {
            KeysetRecovery().run(resetKeyset = { resets += 1 }) {
                throw GeneralSecurityException("still bad")
            }
            throw AssertionError("第二次失败应该原样抛出")
        } catch (e: GeneralSecurityException) {
            assertEquals("still bad", e.message)
            assertEquals(1, resets)
        }
    }

    @Test
    fun unrelatedSaveFailureDoesNotRebuildKeyset() {
        var resets = 0
        try {
            KeysetRecovery().run(resetKeyset = { resets += 1 }) {
                throw IllegalStateException("disk")
            }
            throw AssertionError("无关异常不该被吞掉")
        } catch (e: IllegalStateException) {
            assertEquals(0, resets)
        }
    }

    @Test
    fun keysetIoExceptionCountsAsCorruptAndPlainIoDoesNot() {
        assertTrue(KeysetRecovery.isCorruptKeyset(IOException("cannot read keyset")))
        assertFalse(KeysetRecovery.isCorruptKeyset(IOException("disk full")))
        assertTrue(
            KeysetRecovery.isCorruptKeyset(
                IllegalStateException("wrapped", GeneralSecurityException("keystore")),
            ),
        )
    }
}
