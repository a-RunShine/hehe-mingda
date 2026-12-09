package edu.swun.aci.signer

import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * 登录落地：一次登录提交的固定顺序与回滚，收在一个不依赖 Android 的 module 里。
 *
 * 顺序：清业务会话 → 早间同步 → 整学期拉取 → 首登准入 → 存凭据 →
 * 暂存提交 → 课表缓存。任何未提交的退出路径都走同一条 [finishUncommitted]：
 * 回滚凭据、清业务会话，再把结果交给宿主。
 *
 * 存凭据失败**不一定是**退出：没有旧凭据、或旧凭据就是同一个账号时继续提交，
 * 只把自动重登标记为不可用；只有旧凭据属于另一个账号才中止，避免自动重登串号
 * （ADR-0011）。
 *
 * 提交的唯一分界是整学期缓存保存成功之后的 `committed = true`；之后不再回滚。
 * 离屏 WebView 的创建与销毁仍归宿主，事务只拿 [PageTransport] 与 [SessionScrubber]。
 */
class LoginTransaction(
    private val transport: PageTransport,
    private val clock: Clock,
    private val stateStore: StateStore,
    private val notifier: Notifier,
    private val vault: CredentialVault,
    private val semesterCache: SemesterCachePort,
    private val runLog: RunLog,
    private val progress: LoginProgress,
    private val scrubber: SessionScrubber,
    private val commitHook: LoginCommitHook = LoginCommitHook {},
) {

    /** 事务内部的事实状态；宿主看不到、也改不了。 */
    private var credentialReplaced = false
    private var stagingCommitted = false
    private var priorCredential: StoredCredential? = null

    suspend fun run(
        mode: SubmitMode,
        username: String,
        password: String,
        maxWeek: Int,
    ): LoginTransactionResult {
        credentialReplaced = false
        stagingCommitted = false
        priorCredential = null

        progress.onPhase(LoginPhase.AUTHENTICATING)

        // 1. 解析清理计划，并断言事务只清业务会话。
        val hygiene = SessionHygiene.plan(SessionHygiene.Reason.forSubmitMode(mode))
        check(hygiene.preserveRushiGate && !hygiene.removeAllCookies && hygiene.clearAuthSessionCookies)
        check(!hygiene.clearDerivedCaches && !hygiene.clearStoredCredential)

        // 2. 同步前清业务会话；没清干净就中止，什么都不写。
        // 这次清理不在主 try 内：取消时直接重抛，不再走未提交回滚（旧实现里
        // 取消发生在进入同步之前，不会有第二次清会话）；其它异常按旧 helper 记成残留。
        val cleared = try {
            scrubber.clearAuthSessionPreservingRushi()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            CookieClearOutcome.Residual(
                names = emptySet(),
                locations = listOf("清理业务会话失败：" + e.javaClass.simpleName),
            )
        }
        when (cleared) {
            is CookieClearOutcome.Residual -> {
                runLog.append("登录前业务会话没有清干净：" + CookieResidualText.detail(cleared))
                return LoginTransactionResult.Failed(
                    failure = cookieResidualFailure(cleared),
                    route = LoginPolicy.routeAfterFailure(mode, LoginFailureKind.COOKIE_RESIDUAL),
                    wroteAnything = false,
                )
            }
            CookieClearOutcome.Clean -> check(LoginPolicy.allowsSync(cleared))
        }

        try {
            // 3. 早间同步跑在暂存层上，提交前碰不到真实存储。
            // 阻塞读（DataStore / 文件）放 IO，与旧前台实现一致。
            val initialConfig = withContext(Dispatchers.IO) {
                stateStore.loadConfig().copy(autoReloginEnabled = true)
            }
            val staging = StagingStateStore(
                stateStore,
                StoredCredential(username, password),
                initialConfig,
            )
            val orchestrator = AttendanceOrchestrator(transport, clock, staging, notifier)

            val outcome = when (val synced = orchestrator.morningSync()) {
                is MorningSyncOutcome.Success -> synced
                is MorningSyncOutcome.Failed -> {
                    val failure = LoginFailureMapper.of(synced)
                    return finishUncommitted(
                        mode = mode,
                        failure = failure,
                        failureLog = "前台登录同步失败（" + failure.kind.wire + "）：" + failure.title,
                    )
                }
            }

            // 4. 整学期：缓存基线、按需拉取、落盘计划与首登准入。
            val cached = withContext(Dispatchers.IO) {
                when (val loaded = semesterCache.load()) {
                    is SemesterCacheLoad.Present -> loaded.snapshot
                    SemesterCacheLoad.Absent,
                    is SemesterCacheLoad.Corrupt,
                    -> null
                }
            }
            val baseline = LoginPolicy.baselineSnapshotForSync(mode, cached)
            val nowMillis = clock.nowEpochMillis()
            val needsFull = SemesterRefreshPolicy.needsFullFetch(baseline, outcome.term, nowMillis)
            if (LoginPolicy.verifyingLogin(mode) && needsFull) {
                progress.onPhase(LoginPhase.FETCHING_SEMESTER)
            }

            var fetchInterrupted: String? = null
            val full = if (needsFull) {
                try {
                    SemesterSync.fetch(transport, outcome.term, maxWeek)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    fetchInterrupted = SemesterRefreshPolicy.interruptedLog(e.javaClass.simpleName)
                    null
                }
            } else {
                null
            }
            val plan = SemesterRefreshPolicy.plan(
                cached = baseline,
                term = outcome.term,
                weekly = outcome.schedule,
                full = full,
                fetchAttempted = needsFull,
            )
            val ready = if (LoginPolicy.verifyingLogin(mode)) {
                LoginPolicy.firstLoginReady(
                    morningSucceeded = true,
                    semesterFetchAttempted = needsFull,
                    semesterInterrupted = fetchInterrupted != null || (needsFull && full == null),
                    semesterFailedWeeks = full?.failedWeeks,
                )
            } else {
                true
            }

            // 5. 准入不通过：不写凭据、不提交。
            if (!ready) {
                val kind = LoginPolicy.unreadySemesterKind(
                    full?.weekFailures?.map { it.state }.orEmpty(),
                )
                val hint = if (mode == SubmitMode.SWITCH_ACCOUNT) {
                    "原账号的凭据和课表都还在。课表拉全之前不会换成新账号。"
                } else {
                    "课表拉全之前不会进入首页，这次输入也还没写入本机。"
                }
                val failure = if (kind == LoginFailureKind.RUSHI_BLOCKED) {
                    LoginFailureMapper.of(
                        MorningSyncOutcome.Failed(
                            state = HealthState.RUSHI_BLOCKED,
                            detail = fetchInterrupted ?: plan.note,
                        ),
                    )
                } else {
                    LoginFailure(
                        kind = kind,
                        title = "课表还没拉完",
                        message = "本学期课表没有完整落盘，请稍后重试",
                        hint = hint,
                        needsReentry = false,
                    )
                }
                return finishUncommitted(
                    mode = mode,
                    failure = failure,
                    failureLog = "首登未放行：" + (fetchInterrupted ?: plan.note),
                )
            }

            // 6. 存凭据。先读旧值：未提交出口要用它回滚，保存失败时还要用它判断
            //    「继续登录」会不会串到旧账号。首登的回滚目标仍按旧语义留空 ——
            //    首登没通过时，新写进去的凭据要清掉，不能拿一份未验证的旧值冒充。
            val prior = withContext(Dispatchers.IO) {
                (vault.load() as? CredentialLoad.Present)?.credential
            }
            priorCredential = if (mode != SubmitMode.FIRST_LOGIN) prior else null
            val saved = withContext(Dispatchers.IO) { vault.save(username, password) }
            if (!saved) {
                // 旧凭据属于另一个账号时不能继续：这次登录会提交新账号的会话与课表，
                // 而自动重登仍会拿旧账号的密码，等于悄悄把用户换回去。
                if (prior != null && prior.username != username) {
                    val failure = LoginFailure(
                        kind = LoginFailureKind.CREDENTIAL_CORRUPT,
                        title = "",
                        message = "本机加密存储不可用，新账号的密码没能保存；" +
                            "为了不自动登回旧账号，这次换号没有完成",
                        hint = "",
                        needsReentry = true,
                    )
                    return finishUncommitted(mode, failure, failureMessageOnly = true)
                }
                // 没有旧凭据、或旧凭据就是同一个账号：这次登录照常提交，
                // 只是暂时没有自动重登。宿主必须把这件事如实显示出来。
                runLog.append("登录成功但凭据未保存：自动重登暂不可用")
            } else {
                credentialReplaced = true
            }

            // 7. 暂存提交，再保存整学期缓存；缓存落盘是提交分界。
            // commitTo 与紧随的 loadConfig 放在同一个 IO 块里，顺序不变。
            val config = withContext(Dispatchers.IO) {
                staging.commitTo(stateStore)
                stagingCommitted = true
                stateStore.loadConfig()
            }

            withContext(Dispatchers.IO) {
                semesterCache.save(
                    plan = plan.schedule,
                    term = outcome.term,
                    week = outcome.week,
                    nowEpochMillis = nowMillis,
                    teacherEnrichmentAttempted = plan.teacherEnrichmentAttempted,
                )
            }

            // 换号清理属于提交序列：写在这里，抛异常时 committed 仍为 false，走统一回滚。
            commitHook.beforeCommit()

            return LoginTransactionResult.Committed(
                term = outcome.term,
                week = outcome.week,
                date = outcome.date,
                planNote = plan.note,
                fetchInterrupted = fetchInterrupted,
                config = config,
                credentialSaved = saved,
            )
        } catch (cancelled: CancellationException) {
            finishUncommitted(mode, failure = null, cause = cancelled, logResidual = false)
            throw cancelled
        } catch (e: Exception) {
            return finishUncommitted(mode, failure = null, cause = e)
        }
    }

    /**
     * 所有未提交出口的唯一通道：回滚凭据 → 清业务会话 → 归类结果。
     *
     * 回滚失败优先决定结果类型：即使清会话也有残留，仍返回
     * [LoginTransactionResult.RolledBack]（`restoreFailed = true`），只把 reason 换成
     * Cookie 残留文案，保证宿主既撤销已验证登录、又显示旧实现的提示。
     * 回滚在 [NonCancellable] + IO 下完成，清会话只加 [NonCancellable]，取消路径也能收干净。
     */
    private suspend fun finishUncommitted(
        mode: SubmitMode,
        failure: LoginFailure?,
        cause: Throwable? = null,
        failureLog: String? = null,
        logResidual: Boolean = true,
        failureMessageOnly: Boolean = false,
    ): LoginTransactionResult {
        var restoreFailed = false
        var scrub: CookieClearOutcome = CookieClearOutcome.Clean

        // 凭据回滚是阻塞 IO，放在 NonCancellable + IO；清会话仍只加 NonCancellable，
        // probe 自己会切到 Main，不能挪进 IO。
        withContext(NonCancellable + Dispatchers.IO) {
            if (credentialReplaced) {
                val prior = priorCredential
                if (prior == null) {
                    vault.clear()
                } else if (!vault.save(prior.username, prior.password)) {
                    vault.clear()
                    restoreFailed = true
                }
            }
        }
        withContext(NonCancellable) {
            scrub = try {
                scrubber.clearAuthSessionPreservingRushi()
            } catch (e: Exception) {
                CookieClearOutcome.Residual(
                    names = emptySet(),
                    locations = listOf("清理业务会话失败：" + e.javaClass.simpleName),
                )
            }
        }

        if (restoreFailed) {
            runLog.append("回滚旧凭据没有写回去，已清掉本机密码，请重新登录")
            val reason = if (scrub is CookieClearOutcome.Residual) {
                if (logResidual) {
                    runLog.append("未提交退出时业务会话 Cookie 仍有残留：" + CookieResidualText.detail(scrub))
                }
                cookieResidualFailure(scrub)
            } else {
                LoginFailure(
                    kind = LoginFailureKind.CREDENTIAL_CORRUPT,
                    title = "本机凭据没有保住",
                    message = "这次登录没完成，本机密码已清掉，请重新登录",
                    hint = "旧密码没能写回去，不能继续当作已验证。",
                    needsReentry = true,
                )
            }
            return LoginTransactionResult.RolledBack(
                reason = reason,
                restoreFailed = true,
                cookieOutcome = scrub,
                cause = cause,
            )
        }
        if (scrub is CookieClearOutcome.Residual) {
            if (logResidual) {
                runLog.append("未提交退出时业务会话 Cookie 仍有残留：" + CookieResidualText.detail(scrub))
            }
            return LoginTransactionResult.Failed(
                failure = cookieResidualFailure(scrub),
                route = LoginPolicy.routeAfterFailure(mode, LoginFailureKind.COOKIE_RESIDUAL),
                wroteAnything = stagingCommitted,
            )
        }
        if (credentialReplaced) {
            return LoginTransactionResult.RolledBack(
                reason = failure ?: LoginFailureMapper.unexpected(cause!!.javaClass.simpleName),
                restoreFailed = false,
                cookieOutcome = scrub,
                cause = cause,
            )
        }
        if (failure != null) {
            // 与旧实现一致：只有真正走到失败出口才写这一行；Cookie 残留会提前返回，
            // 那时宿主看到的是残留文案，不再多一条同步失败 / 首登未放行。
            if (failureLog != null) {
                runLog.append(failureLog)
            }
            return LoginTransactionResult.Failed(
                failure = failure,
                route = LoginPolicy.routeAfterFailure(mode, failure.kind),
                wroteAnything = stagingCommitted,
                messageOnly = failureMessageOnly,
            )
        }
        return LoginTransactionResult.Unexpected(cause!!)
    }

    private fun cookieResidualFailure(residual: CookieClearOutcome.Residual): LoginFailure {
        val where = residual.locations.joinToString("、").ifBlank {
            residual.names.sorted().joinToString("、")
        }
        return LoginFailureMapper.of(
            MorningSyncOutcome.Failed(
                state = HealthState.SESSION_EXPIRED,
                detail = where.ifBlank { "清理业务会话没有完成" },
                sessionLossReason = SessionLossReason.COOKIE_RESIDUAL,
            ),
        )
    }
}

/** 登录落地一次提交的结果。只带事实与既有失败分类，界面句子仍归宿主。 */
sealed class LoginTransactionResult {

    /** 已提交：暂存与整学期缓存都写完了，之后不再回滚。 */
    data class Committed(
        val term: String,
        val week: Int,
        val date: LocalDate,
        val planNote: String,
        val fetchInterrupted: String?,
        val config: SignerConfig,
        /**
         * 账密是否真的写进了本机加密存储。
         *
         * false = 这次登录算数，但自动重登在保存成功之前不可用；宿主要把这句话
         * 如实告诉用户，不能静默当成「一切正常」。
         */
        val credentialSaved: Boolean,
    ) : LoginTransactionResult()

    /** 未提交，且没有替换过凭据（或已回滚回旧值）：带既有失败分类与界面路由。 */
    data class Failed(
        val failure: LoginFailure,
        val route: SyncFailureRoute,
        /** 暂存是否已经提交（提交过就不是「什么都没写」）。 */
        val wroteAnything: Boolean,
        /** 界面只显示一行 message（凭据保存失败的 `title` / `hint` 本来就是空的）。 */
        val messageOnly: Boolean = false,
    ) : LoginTransactionResult()

    /** 替换过凭据但没提交：已尝试写回旧值（[restoreFailed] 表示写回失败）。 */
    data class RolledBack(
        val reason: LoginFailure,
        val restoreFailed: Boolean,
        val cookieOutcome: CookieClearOutcome,
        val cause: Throwable? = null,
    ) : LoginTransactionResult()

    /** 非预期异常或本地状态损坏；宿主用 [cause] 区分损坏并记日志。 */
    data class Unexpected(val cause: Throwable) : LoginTransactionResult()
}
