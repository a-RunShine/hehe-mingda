package edu.swun.aci.signer

import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 登录落地事务在端口接缝上的行为契约。
 *
 * 断言只落在「哪些写入发生了、顺序如何、返回哪种结果」上，不看事务内部标记。
 * 早间同步夹具直接复用 [AttendanceOrchestrationTest.Harness.classDay]。
 */
class LoginTransactionTest {

    // ------------------------------------------------------------ 1. 首登成功

    @Test
    @DisplayName("首登成功：先清会话，再写凭据、提交暂存、保存整学期缓存，返回 Committed")
    fun firstLoginSuccessCommitsEverythingInOrder() = runBlocking {
        val f = Fixture()

        val committed = f.run(SubmitMode.FIRST_LOGIN) as LoginTransactionResult.Committed

        assertEquals("2026-2027-1", committed.term)
        assertEquals(13, committed.week)
        assertEquals(LocalDate.of(2026, 11, 26), committed.date)
        assertEquals(listOf(LoginPhase.AUTHENTICATING, LoginPhase.FETCHING_SEMESTER), f.progress.phases)
        assertEquals(listOf(StoredCredential("new-user", "new-pass")), f.vault.saved)
        assertEquals(0, f.vault.clearCalls)

        val cached = f.cache.saved.single()
        assertEquals("2026-2027-1", cached.term)
        assertEquals(13, cached.week)
        assertEquals(3, cached.schedule.items().size)
        assertTrue(f.store.inner.snapshots.containsKey(LocalDate.of(2026, 11, 26)), "暂存快照要提交")
        assertTrue(f.store.inner.loadConfig().autoReloginEnabled, "提交后的配置要打开自动重登")

        assertBefore(f.journal, "scrub", "vault.save:new-user")
        assertBefore(f.journal, "vault.save:new-user", "store.saveConfig")
        assertBefore(f.journal, "store.saveConfig", "cache.save")
        assertEquals(1, f.scrubber.calls)
        assertTrue(f.runLog.lines.isEmpty(), "成功路径不写失败日志：" + f.runLog.lines)
    }

    // ------------------------------------------------------------ 2. 首登整学期不完整

    @Test
    @DisplayName("首登但整学期没拉全：不写凭据、不提交，返回 Failed")
    fun firstLoginIncompleteSemesterWritesNothing() = runBlocking {
        val f = Fixture()
        f.harness.transport.respond(
            SignerEndpoints.QUERY_SCHEDULE,
            f.harness.transport.ok(SCHEDULE_JSON),
            RawProbeResponse(412, null, raw = "<html>412</html>"),
        )

        val failed = f.run(SubmitMode.FIRST_LOGIN) as LoginTransactionResult.Failed

        assertEquals(LoginFailureKind.RUSHI_BLOCKED, failed.failure.kind)
        assertEquals(SyncFailureRoute.STAY_ON_LOGIN_UNVERIFIED, failed.route)
        assertFalse(failed.wroteAnything)
        assertFalse(failed.messageOnly, "首登未放行要显示完整失败卡片，不是只显示一行 message")
        assertTrue(f.vault.saved.isEmpty(), "首登未放行不能写凭据")
        assertTrue(f.cache.saved.isEmpty(), "首登未放行不能保存整学期缓存")
        assertTrue(f.store.journal.none { it == "store.saveConfig" }, "首登未放行不能提交暂存")
        assertTrue(f.runLog.lines.any { it.startsWith("首登未放行：") }, f.runLog.lines.toString())
    }

    // ------------------------------------------------------------ 3. CAS 拒绝 / 页面契约破裂

    @Test
    @DisplayName("CAS 拒绝或页面契约破裂：映射成既有失败分类，旧凭据与缓存原样")
    fun casRejectionKeepsOldCredential() = runBlocking {
        for (relogin in listOf(ReloginOutcome.CRED_REJECTED, ReloginOutcome.PAGE_CONTRACT_BROKEN)) {
            val f = Fixture()
            val old = StoredCredential("old-user", "old-pass")
            f.vault.loadResult = CredentialLoad.Present(old)
            f.vault.stored = old
            f.harness.transport.respond(SignerEndpoints.USER_INFO, RawProbeResponse(302, null, raw = ""))
            f.harness.transport.reloginResult = ReloginResult(relogin, "CAS 页面提示凭据错误")

            val failed = f.run(SubmitMode.SAME_ACCOUNT_REAUTH) as LoginTransactionResult.Failed

            assertEquals(LoginFailureKind.WRONG_CREDENTIALS, failed.failure.kind, relogin.name)
            assertEquals(SyncFailureRoute.REENTER_LOGIN_KEEP_VERIFIED, failed.route, relogin.name)
            assertEquals(1, f.harness.transport.reloginCount, "本窗口只允许 1 次 CAS 表单提交")
            assertEquals(0, f.vault.saveCalls, "凭据被拒不能覆盖本机密码")
            assertEquals(0, f.vault.clearCalls, "凭据被拒不能清掉本机密码")
            assertTrue(f.cache.saved.isEmpty())
            assertTrue(
                f.runLog.lines.any {
                    it.startsWith("前台登录同步失败（wrong_credentials）：")
                },
                f.runLog.lines.toString(),
            )
        }
    }

    // ------------------------------------------------------------ 4. 同步前 Cookie 残留

    @Test
    @DisplayName("同步前业务会话残留：不写任何东西，返回 Failed(COOKIE_RESIDUAL)")
    fun cookieResidualAbortsBeforeAnything() = runBlocking {
        val f = Fixture()
        f.scrubber.outcome = CookieClearOutcome.Residual(
            names = setOf("CASTGC"),
            locations = listOf("ktkq.swun.edu.cn"),
        )

        val failed = f.run(SubmitMode.FIRST_LOGIN) as LoginTransactionResult.Failed

        assertEquals(LoginFailureKind.COOKIE_RESIDUAL, failed.failure.kind)
        assertEquals(SyncFailureRoute.STAY_ON_LOGIN_UNVERIFIED, failed.route)
        assertFalse(failed.wroteAnything)
        assertEquals(0, f.vault.saveCalls)
        assertEquals(0, f.cache.loadCalls, "残留时连缓存都不读")
        assertTrue(f.harness.transport.calls.isEmpty(), "残留时不能打教务网络")
        assertEquals(listOf(LoginPhase.AUTHENTICATING), f.progress.phases)
        assertEquals(
            listOf("登录前业务会话没有清干净：CASTGC（ktkq.swun.edu.cn）"),
            f.runLog.lines,
        )
    }

    // ------------------------------------------------------------ 5. 换号成功

    @Test
    @DisplayName("换号成功：旧凭据只在提交前被替换，旧缓存不清、已验证状态不归事务管")
    fun switchAccountSuccessReplacesCredentialOnlyAtCommit() = runBlocking {
        val f = Fixture()
        val old = StoredCredential("old-user", "old-pass")
        f.vault.loadResult = CredentialLoad.Present(old)
        f.vault.stored = old

        val committed = f.run(SubmitMode.SWITCH_ACCOUNT)

        assertTrue(committed is LoginTransactionResult.Committed)
        assertEquals(listOf(StoredCredential("new-user", "new-pass")), f.vault.saved)
        assertEquals(StoredCredential("new-user", "new-pass"), f.vault.stored)
        assertEquals(0, f.vault.clearCalls)
        assertEquals(0, f.cache.clearCalls, "事务不清旧课表缓存")
        assertEquals(1, f.cache.saved.size)
        assertBefore(f.journal, "vault.load", "vault.save:new-user")
        assertBefore(f.journal, "vault.save:new-user", "store.saveConfig")
    }

    // ------------------------------------------------------------ 6. 换号失败

    @Test
    @DisplayName("换号失败（提交暂存后保存缓存抛错）：旧凭据写回，旧课表缓存不动")
    fun switchAccountFailureRestoresOldCredential() = runBlocking {
        val f = Fixture()
        val old = StoredCredential("old-user", "old-pass")
        f.vault.loadResult = CredentialLoad.Present(old)
        f.vault.stored = old
        f.cache.failOnSave = IllegalStateException("disk full")

        val rolledBack = f.run(SubmitMode.SWITCH_ACCOUNT) as LoginTransactionResult.RolledBack

        assertEquals(listOf(StoredCredential("new-user", "new-pass"), old), f.vault.saved)
        assertEquals(old, f.vault.stored)
        assertEquals(0, f.vault.clearCalls)
        assertTrue(rolledBack.cause is IllegalStateException, "cause 要透出原始异常")
        assertEquals(LoginFailureKind.API_ERROR, rolledBack.reason.kind)
        assertTrue(f.cache.saved.isEmpty())
        assertEquals(0, f.cache.clearCalls, "旧课表缓存不能被清")
        assertEquals(2, f.scrubber.calls, "未提交退出必须再清一次会话")
    }

    // ------------------------------------------------------------ 7 / 14. 凭据保存失败

    @Test
    @DisplayName("换号时新凭据保存失败、旧凭据属于别人：不提交，避免自动重登回旧账号")
    fun switchCredentialSaveFailureWithDifferentPriorAborts() = runBlocking {
        val f = Fixture()
        val old = StoredCredential("old-user", "old-pass")
        f.vault.loadResult = CredentialLoad.Present(old)
        f.vault.stored = old
        f.vault.failOnSaveCalls = setOf(1)

        val failed = f.run(SubmitMode.SWITCH_ACCOUNT) as LoginTransactionResult.Failed

        assertEquals(LoginFailureKind.CREDENTIAL_CORRUPT, failed.failure.kind)
        assertEquals(
            "本机加密存储不可用，新账号的密码没能保存；为了不自动登回旧账号，这次换号没有完成",
            failed.failure.message,
        )
        assertTrue(failed.failure.needsReentry)
        assertEquals(SyncFailureRoute.REENTER_LOGIN_KEEP_VERIFIED, failed.route)
        assertFalse(failed.wroteAnything)
        assertTrue(failed.messageOnly, "凭据保存失败只显示一行 message，由结果显式说明")
        assertEquals(old, f.vault.stored, "旧凭据必须原样保留")
        assertEquals(0, f.vault.clearCalls)
        assertTrue(f.store.journal.none { it == "store.saveConfig" }, "凭据没写进去就不能提交暂存")
        assertTrue(f.cache.saved.isEmpty())
        assertEquals(2, f.scrubber.calls, "未提交退出必须再清一次会话")
    }

    @Test
    @DisplayName("首登时凭据保存失败：登录与课表照常提交，只标记自动重登不可用")
    fun firstLoginCredentialSaveFailureStillCommits() = runBlocking {
        val f = Fixture()
        f.vault.failOnSaveCalls = setOf(1)

        val committed = f.run(SubmitMode.FIRST_LOGIN) as LoginTransactionResult.Committed

        assertFalse(committed.credentialSaved, "必须把「没存下来」如实交给宿主")
        assertNull(f.vault.stored)
        assertTrue(f.vault.saved.isEmpty())
        assertEquals(0, f.vault.clearCalls, "保存从未成功，没有旧值可清")
        assertEquals(1, f.scrubber.calls, "提交路径不能再清一次会话")
        assertEquals(3, f.cache.saved.single().schedule.items().size, "课表缓存要照常落盘")
        assertTrue(f.store.inner.snapshots.containsKey(LocalDate.of(2026, 11, 26)), "暂存要提交")
        assertTrue(f.store.inner.loadConfig().autoReloginEnabled, "提交后的配置仍要打开自动重登")
        assertTrue(
            f.runLog.lines.any { it.contains("凭据未保存") },
            "必须留下可追的日志：" + f.runLog.lines,
        )
    }

    @Test
    @DisplayName("首登但本机还留着别人的凭据、新凭据又存不下：不提交，避免自动重登串号")
    fun firstLoginCredentialSaveFailureWithDifferentPriorAborts() = runBlocking {
        val f = Fixture()
        val old = StoredCredential("old-user", "old-pass")
        f.vault.loadResult = CredentialLoad.Present(old)
        f.vault.stored = old
        f.vault.failOnSaveCalls = setOf(1)

        val failed = f.run(SubmitMode.FIRST_LOGIN) as LoginTransactionResult.Failed

        assertEquals(LoginFailureKind.CREDENTIAL_CORRUPT, failed.failure.kind)
        assertEquals(SyncFailureRoute.STAY_ON_LOGIN_UNVERIFIED, failed.route)
        assertEquals(old, f.vault.stored)
        assertTrue(f.cache.saved.isEmpty())
    }

    @Test
    @DisplayName("同账号再验时凭据保存失败：登录照常算数，旧凭据保留")
    fun sameAccountReauthCredentialSaveFailureStillCommits() = runBlocking {
        val f = Fixture()
        val old = StoredCredential("new-user", "old-pass")
        f.vault.loadResult = CredentialLoad.Present(old)
        f.vault.stored = old
        f.vault.failOnSaveCalls = setOf(1)

        val committed = f.run(SubmitMode.SAME_ACCOUNT_REAUTH) as LoginTransactionResult.Committed

        assertFalse(committed.credentialSaved)
        assertEquals(old, f.vault.stored, "同账号的旧凭据不能因为一次保存失败被清掉")
        assertEquals(0, f.vault.clearCalls)
    }

    // ------------------------------------------------------------ 8. 提交前异常回滚

    @Test
    @DisplayName("替换凭据后、提交暂存时抛异常：写回旧凭据并返回 RolledBack")
    fun failureDuringCommitRestoresPriorCredential() = runBlocking {
        val f = Fixture()
        val old = StoredCredential("old-user", "old-pass")
        f.vault.loadResult = CredentialLoad.Present(old)
        f.vault.stored = old
        f.store.failConfigSave = true

        val rolledBack = f.run(SubmitMode.SWITCH_ACCOUNT) as LoginTransactionResult.RolledBack

        assertFalse(rolledBack.restoreFailed)
        assertEquals(old, f.vault.stored)
        assertEquals(listOf(StoredCredential("new-user", "new-pass"), old), f.vault.saved)
        assertEquals(CookieClearOutcome.Clean, rolledBack.cookieOutcome)
        assertEquals(2, f.scrubber.calls)
    }

    // ------------------------------------------------------------ 9. 回滚写回失败

    @Test
    @DisplayName("回滚时旧凭据写不回去：清空凭据库，返回 RolledBack(restoreFailed)")
    fun failedRestoreClearsVault() = runBlocking {
        val f = Fixture()
        val old = StoredCredential("old-user", "old-pass")
        f.vault.loadResult = CredentialLoad.Present(old)
        f.vault.stored = old
        f.vault.failOnSaveCalls = setOf(2)
        f.store.failConfigSave = true

        val rolledBack = f.run(SubmitMode.SWITCH_ACCOUNT) as LoginTransactionResult.RolledBack

        assertTrue(rolledBack.restoreFailed)
        assertEquals(LoginFailureKind.CREDENTIAL_CORRUPT, rolledBack.reason.kind)
        assertEquals(1, f.vault.clearCalls)
        assertNull(f.vault.stored)
        assertTrue(
            f.runLog.lines.contains("回滚旧凭据没有写回去，已清掉本机密码，请重新登录"),
            f.runLog.lines.toString(),
        )
    }

    @Test
    @DisplayName("回滚写回失败且清会话有残留：仍返回 RolledBack，reason 用 Cookie 残留文案，两条日志都在")
    fun restoreFailureWithCookieResidualKeepsRolledBackFact() = runBlocking {
        val f = Fixture()
        val old = StoredCredential("old-user", "old-pass")
        f.vault.loadResult = CredentialLoad.Present(old)
        f.vault.stored = old
        f.vault.failOnSaveCalls = setOf(2)
        f.store.failConfigSave = true
        val residual = CookieClearOutcome.Residual(
            names = setOf("CASTGC"),
            locations = listOf("ktkq.swun.edu.cn"),
        )
        // 第一次是同步前清理（成功），第二次是未提交退出的清理（残留）。
        f.scrubber.outcomes = listOf(CookieClearOutcome.Clean, residual)

        val rolledBack = f.run(SubmitMode.SWITCH_ACCOUNT) as LoginTransactionResult.RolledBack

        assertTrue(rolledBack.restoreFailed, "回滚失败的事实不能被 Cookie 残留吞掉")
        assertEquals(residual, rolledBack.cookieOutcome)
        assertEquals(LoginFailureKind.COOKIE_RESIDUAL, rolledBack.reason.kind)
        assertEquals(1, f.vault.clearCalls)
        assertEquals(
            listOf(
                "回滚旧凭据没有写回去，已清掉本机密码，请重新登录",
                "未提交退出时业务会话 Cookie 仍有残留：CASTGC（ktkq.swun.edu.cn）",
            ),
            f.runLog.lines,
        )
    }

    // ------------------------------------------------------------ 10. 同账号再验的路由

    @Test
    @DisplayName("同账号再验：密码类失败回登录页，非密码失败留在首页卡片")
    fun sameAccountReauthRoutesByFailureKind() = runBlocking {
        val password = Fixture()
        password.harness.transport.respond(SignerEndpoints.USER_INFO, RawProbeResponse(302, null, raw = ""))
        password.harness.transport.reloginResult =
            ReloginResult(ReloginOutcome.CRED_REJECTED, "CAS 页面提示凭据错误")
        val passwordFailed =
            password.run(SubmitMode.SAME_ACCOUNT_REAUTH) as LoginTransactionResult.Failed
        assertEquals(LoginFailureKind.WRONG_CREDENTIALS, passwordFailed.failure.kind)
        assertEquals(SyncFailureRoute.REENTER_LOGIN_KEEP_VERIFIED, passwordFailed.route)
        assertFalse(
            password.progress.phases.contains(LoginPhase.FETCHING_SEMESTER),
            "同账号再验不进入整学期阶段",
        )

        val nonPassword = Fixture()
        nonPassword.harness.transport.respond(
            SignerEndpoints.USER_INFO,
            RawProbeResponse(412, null, raw = "<html>412</html>"),
        )
        val blocked =
            nonPassword.run(SubmitMode.SAME_ACCOUNT_REAUTH) as LoginTransactionResult.Failed
        assertEquals(LoginFailureKind.RUSHI_BLOCKED, blocked.failure.kind)
        assertEquals(SyncFailureRoute.STAY_ON_HOME_WITH_CARD, blocked.route)
    }

    // ------------------------------------------------------------ 11. 自动重登预算

    @Test
    @DisplayName("会话失效触发的自动重登：整段登录仍最多提交 1 次 CAS 表单")
    fun autoReloginStaysWithinSingleSubmissionBudget() = runBlocking {
        val f = Fixture()
        f.harness.transport.respond(
            SignerEndpoints.USER_INFO,
            RawProbeResponse(302, null, raw = ""),
            f.harness.transport.ok(userInfoJson()),
        )
        f.harness.transport.reloginResult = ReloginResult.success()

        val committed = f.run(SubmitMode.FIRST_LOGIN)

        assertTrue(committed is LoginTransactionResult.Committed)
        assertEquals(1, f.harness.transport.reloginCount, "只允许 1 次 CAS 表单提交")
        assertEquals(1, f.harness.transport.clearCount)
        assertEquals(1, f.scrubber.calls, "事务自己的清会话与传输层自动重登清票据分开")
    }

    // ------------------------------------------------------------ 12. 取消

    @Test
    @DisplayName("整学期拉取期间取消：清会话后继续抛 CancellationException，不写凭据")
    fun cancellationDuringSemesterFetchStillScrubs() {
        val f = Fixture()
        var scheduleCalls = 0
        f.harness.transport.fetchHook = { path, _ ->
            if (path == SignerEndpoints.QUERY_SCHEDULE) {
                scheduleCalls += 1
                if (scheduleCalls == 2) throw CancellationException("整学期拉取被取消")
            }
        }

        assertThrows(CancellationException::class.java) {
            runBlocking { f.run(SubmitMode.FIRST_LOGIN) }
        }

        assertEquals(2, f.scrubber.calls, "取消路径也要再清一次会话")
        assertEquals(0, f.vault.saveCalls)
        assertTrue(f.cache.saved.isEmpty())
        assertTrue(f.store.journal.none { it == "store.saveConfig" })
        assertTrue(f.runLog.lines.isEmpty(), f.runLog.lines.toString())
    }

    @Test
    @DisplayName("替换凭据后、保存缓存时取消：回滚旧凭据并继续抛 CancellationException")
    fun cancellationAfterCredentialReplacedRollsBack() {
        val f = Fixture()
        val old = StoredCredential("old-user", "old-pass")
        f.vault.loadResult = CredentialLoad.Present(old)
        f.vault.stored = old
        f.cache.failOnSave = CancellationException("保存缓存时被取消")

        assertThrows(CancellationException::class.java) {
            runBlocking { f.run(SubmitMode.SWITCH_ACCOUNT) }
        }

        assertEquals(old, f.vault.stored, "取消必须把旧凭据写回去")
        assertEquals(listOf(StoredCredential("new-user", "new-pass"), old), f.vault.saved)
        assertEquals(2, f.scrubber.calls)
    }

    @Test
    @DisplayName("同步前清理被取消：直接重抛，不再清第二次，不写任何日志")
    fun initialScrubCancellationRethrowsWithoutSecondClear() {
        val f = Fixture()
        f.scrubber.exceptionOnCall = mapOf(1 to CancellationException("登录前清理被取消"))

        assertThrows(CancellationException::class.java) {
            runBlocking { f.run(SubmitMode.FIRST_LOGIN) }
        }

        assertEquals(1, f.scrubber.calls, "取消路径不能再清一次业务会话")
        assertEquals(0, f.vault.saveCalls)
        assertTrue(f.harness.transport.calls.isEmpty(), "取消时不能打教务网络")
        assertTrue(f.runLog.lines.isEmpty(), f.runLog.lines.toString())
    }

    @Test
    @DisplayName("替换凭据后取消且清会话有残留：回滚旧凭据，但不写残留日志")
    fun cancellationWithResidualSkipsResidualLog() {
        val f = Fixture()
        val old = StoredCredential("old-user", "old-pass")
        f.vault.loadResult = CredentialLoad.Present(old)
        f.vault.stored = old
        f.cache.failOnSave = CancellationException("保存缓存时被取消")
        f.scrubber.outcomes = listOf(
            CookieClearOutcome.Clean,
            CookieClearOutcome.Residual(names = setOf("CASTGC"), locations = listOf("ktkq.swun.edu.cn")),
        )

        assertThrows(CancellationException::class.java) {
            runBlocking { f.run(SubmitMode.SWITCH_ACCOUNT) }
        }

        assertEquals(old, f.vault.stored, "取消必须把旧凭据写回去")
        assertEquals(2, f.scrubber.calls)
        assertTrue(f.runLog.lines.isEmpty(), "取消路径不执行 finally 之后的残留日志：" + f.runLog.lines)
    }

    // ------------------------------------------------------------ 12b. 失败日志与残留互斥

    @Test
    @DisplayName("早间同步失败且退出清理有残留：只写残留日志，不写同步失败日志")
    fun morningFailureWithResidualWritesOnlyResidualLog() = runBlocking {
        val f = Fixture()
        f.harness.transport.respond(SignerEndpoints.USER_INFO, RawProbeResponse(302, null, raw = ""))
        f.harness.transport.reloginResult =
            ReloginResult(ReloginOutcome.CRED_REJECTED, "CAS 页面提示凭据错误")
        f.scrubber.outcomes = listOf(
            CookieClearOutcome.Clean,
            CookieClearOutcome.Residual(names = setOf("CASTGC"), locations = listOf("ktkq.swun.edu.cn")),
        )

        val failed = f.run(SubmitMode.SAME_ACCOUNT_REAUTH) as LoginTransactionResult.Failed

        assertEquals(LoginFailureKind.COOKIE_RESIDUAL, failed.failure.kind)
        assertEquals(
            listOf("未提交退出时业务会话 Cookie 仍有残留：CASTGC（ktkq.swun.edu.cn）"),
            f.runLog.lines,
        )
    }

    @Test
    @DisplayName("首登未放行且退出清理有残留：只写残留日志，不写首登未放行日志")
    fun firstLoginNotReadyWithResidualWritesOnlyResidualLog() = runBlocking {
        val f = Fixture()
        f.harness.transport.respond(
            SignerEndpoints.QUERY_SCHEDULE,
            f.harness.transport.ok(SCHEDULE_JSON),
            RawProbeResponse(412, null, raw = "<html>412</html>"),
        )
        f.scrubber.outcomes = listOf(
            CookieClearOutcome.Clean,
            CookieClearOutcome.Residual(names = setOf("CASTGC"), locations = listOf("ktkq.swun.edu.cn")),
        )

        val failed = f.run(SubmitMode.FIRST_LOGIN) as LoginTransactionResult.Failed

        assertEquals(LoginFailureKind.COOKIE_RESIDUAL, failed.failure.kind)
        assertEquals(
            listOf("未提交退出时业务会话 Cookie 仍有残留：CASTGC（ktkq.swun.edu.cn）"),
            f.runLog.lines,
        )
    }

    // ------------------------------------------------------------ 12c. 换号清理提交钩子

    @Test
    @DisplayName("换号提交钩子：在保存整学期缓存之后、返回 Committed 之前只调一次")
    fun switchAccountCommitHookRunsOnceAfterCacheSave() = runBlocking {
        val journal = mutableListOf<String>()
        var hookCalls = 0
        val f = Fixture(
            journal = journal,
            commitHook = LoginCommitHook {
                hookCalls += 1
                journal.add("commitHook")
            },
        )

        val committed = f.run(SubmitMode.SWITCH_ACCOUNT)

        assertTrue(committed is LoginTransactionResult.Committed)
        assertEquals(1, hookCalls)
        assertBefore(f.journal, "cache.save", "commitHook")
    }

    @Test
    @DisplayName("换号提交钩子抛异常：回滚旧凭据并返回 RolledBack，不返回 Committed")
    fun commitHookFailureRollsBackOldCredential() = runBlocking {
        val f = Fixture(commitHook = LoginCommitHook { throw IllegalStateException("清理失败（测试注入）") })
        val old = StoredCredential("old-user", "old-pass")
        f.vault.loadResult = CredentialLoad.Present(old)
        f.vault.stored = old

        val result = f.run(SubmitMode.SWITCH_ACCOUNT)

        assertTrue(result is LoginTransactionResult.RolledBack, "钩子失败仍属未提交，不能返回 Committed")
        assertEquals(listOf(StoredCredential("new-user", "new-pass"), old), f.vault.saved)
        assertEquals(old, f.vault.stored)
        assertEquals(2, f.scrubber.calls)
    }

    // ------------------------------------------------------------ 13. 非预期异常与提交分界

    @Test
    @DisplayName("提交前本地状态抛异常：返回 Unexpected，并完成回滚与清会话")
    fun stateStoreFailureBeforeCommitIsUnexpected() = runBlocking {
        val f = Fixture()
        f.store.failLoadConfig = true

        val unexpected = f.run(SubmitMode.FIRST_LOGIN) as LoginTransactionResult.Unexpected

        assertTrue(unexpected.cause is IllegalStateException, "cause 要透出原始异常")
        assertEquals(2, f.scrubber.calls)
        assertTrue(f.vault.saved.isEmpty())
        assertTrue(f.store.journal.none { it == "store.saveConfig" })
    }

    @Test
    @DisplayName("提交分界在保存整学期缓存之后：成功返回 Committed，不再回滚或清会话")
    fun commitBoundaryIsAfterSemesterCacheSave() = runBlocking {
        val f = Fixture()

        val committed = f.run(SubmitMode.FIRST_LOGIN)

        assertTrue(committed is LoginTransactionResult.Committed)
        assertEquals("cache.save", f.journal.last(), "缓存保存是提交前的最后一个写入")
        assertEquals(1, f.scrubber.calls, "提交之后不再清会话")
        assertEquals(1, f.vault.saveCalls, "提交之后不再回滚凭据")
        assertEquals(0, f.vault.clearCalls)
    }

    // ------------------------------------------------------------ 夹具

    private class Fixture(
        val harness: AttendanceOrchestrationTest.Harness = AttendanceOrchestrationTest.Harness.classDay(),
        val journal: MutableList<String> = mutableListOf(),
        commitHook: LoginCommitHook = LoginCommitHook {},
    ) {
        val store = JournalStore(harness.store, journal)
        val vault = FakeCredentialVault(journal = journal)
        val cache = FakeSemesterCache(journal = journal)
        val runLog = RecordingRunLog()
        val progress = RecordingLoginProgress()
        val scrubber = FakeSessionScrubber(journal = journal)
        val transaction = LoginTransaction(
            transport = harness.transport,
            clock = harness.clock,
            stateStore = store,
            notifier = harness.notifier,
            vault = vault,
            semesterCache = cache,
            runLog = runLog,
            progress = progress,
            scrubber = scrubber,
            commitHook = commitHook,
        )

        suspend fun run(
            mode: SubmitMode,
            username: String = "new-user",
            password: String = "new-pass",
            maxWeek: Int = 1,
        ): LoginTransactionResult = transaction.run(mode, username, password, maxWeek)
    }

    /** 把内层存储的写入顺序记进共享 journal，并可注入配置读取/写入失败。 */
    private class JournalStore(
        val inner: InMemoryStateStore,
        val journal: MutableList<String>,
    ) : StateStore by inner {

        var failLoadConfig: Boolean = false
        var failConfigSave: Boolean = false

        override suspend fun loadConfig(): SignerConfig {
            journal.add("store.loadConfig")
            if (failLoadConfig) throw IllegalStateException("配置读不出来（测试注入）")
            return inner.loadConfig()
        }

        override suspend fun saveConfig(config: SignerConfig) {
            journal.add("store.saveConfig")
            if (failConfigSave) throw IllegalStateException("配置写不进去（测试注入）")
            inner.saveConfig(config)
        }

        override suspend fun saveDailySchedule(snapshot: DailyScheduleSnapshot) {
            journal.add("store.saveSchedule")
            inner.saveDailySchedule(snapshot)
        }

        override suspend fun markActivitySigned(record: SignRecord) {
            journal.add("store.markSigned")
            inner.markActivitySigned(record)
        }

        override suspend fun appendDailyEvent(event: DailyEvent) {
            journal.add("store.event")
            inner.appendDailyEvent(event)
        }
    }

    private companion object {

        fun assertBefore(journal: List<String>, first: String, second: String) {
            val firstAt = journal.indexOf(first)
            val secondAt = journal.indexOf(second)
            assertTrue(firstAt >= 0, "缺少调用：" + first + "，实际：" + journal)
            assertTrue(secondAt >= 0, "缺少调用：" + second + "，实际：" + journal)
            assertTrue(firstAt < secondAt, first + " 应早于 " + second + "，实际：" + journal)
        }

        const val SCHEDULE_JSON = """{"code":200,"data":{"theorySchedule":[
            {"kcm":"高等数学","kbid":"KB-1","jxbid":"JXB-1","kssj":"08:30","jssj":"10:05",
             "jasmc":"BX-109","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"}
        ],"changeSchedule":[]}}"""
    }
}
