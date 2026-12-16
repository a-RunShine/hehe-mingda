package edu.swun.aci.signer

/** 瑞数预热（每次拦截局部最多 2 次）与自动重登（跨轮共享预算）的统一恢复协调器。 */
internal class SessionRecoveryCoordinator(
    private val transport: PageTransport,
    private val stateStore: StateStore,
    private val notifier: Notifier,
    private val clock: Clock,
    private val config: () -> SignerConfig,
) {

    /** 本协调器实例最多允许的表单提交次数（一次同步 / 一个窗口 = 1）。 */
    private val budget = RecoveryBudget(maxSubmissions = 1)

    /** 恢复结局：要么可以继续，要么必须把终止态透给调用点。 */
    sealed class Outcome {
        /** 已恢复（或本来就没问题），调用点可以继续这一轮。 */
        data object Recovered : Outcome()

        /** 交给调用点的终止态。 */
        data class Halted(val step: DutyStep) : Outcome()
    }

    /** 按健康状态执行恢复链，返回可继续或须终止窗口的结局。 */
    suspend fun recover(health: HealthResult): Outcome = when (health.state) {
        HealthState.RUSHI_BLOCKED -> recoverRushi(health)
        HealthState.SESSION_EXPIRED -> recoverSession(health)
        else -> Outcome.Recovered
    }

    /** 瑞数预热：局部计数最多 [MAX_RUSHI_RETRIES] 次，成功即归零。 */
    private suspend fun recoverRushi(health: HealthResult): Outcome {
        var attempt = 0
        while (attempt < MAX_RUSHI_RETRIES) {
            attempt += 1
            appendEvent("rushi_warmup_retry", "attempt=" + attempt)
            if (!transport.reloadJwcIndex()) continue
            val probe = transport.fetch(SignerEndpoints.USER_INFO)
            // redirected 说明页面正被瑞数换掉，重载后重问但不计弱网。
            if (probe.redirected) continue
            val classified = ProbeClassifier.classify(probe.toProbeResponse(requireUser = true))
            if (classified.state == HealthState.OK) return Outcome.Recovered
            // 瑞数已通但会话过期时直接转交自动重登。
            if (classified.state == HealthState.SESSION_EXPIRED) return recoverSession(classified)
        }
        notifier.publishNotifyContext(attempts = attempt)
        notifier.postHighPriorityAlert(
            kind = AlertKind.RUSHI_BLOCKED,
            title = "教务安全校验没通过 · 自动值守已暂停",
            body = RedactedSummary.scrub(
                "本轮已尝试 " + attempt + " 次仍未通过（" + health.detail +
                    "）。请解锁手机打开应用一次，恢复后会自动继续。",
            ),
            deepLink = DeepLinkTarget.Today,
        )
        return Outcome.Halted(DutyStep.RushiBlocked)
    }

    /**
     * 业务会话失效恢复：手动模式仅告警；自动重登先验凭据与清票据，窗口内仅提交 1 次。
     *
     * 2026-11-30 / `#91` 起，CAS 拒绝 / 页面契约破裂 / 超时都**不再**做持久化熔断，也**不再**
     * 删掉本地密文：移动端的弱网与验证码会让一次失败看起来像「密码永久作废」，
     * 代价是用户第二天整天没有值守。控制重试的手段改为 `RecoveryBudget(1)` ——
     * 每次早间同步 / 每个窗口最多 1 次提交，紧循环仍然被挡住。
     */
    private suspend fun recoverSession(health: HealthResult): Outcome {
        // 只看用户自己的开关（#91）：旧版持久化的 "autoReloginDisabled": true 仍在
        // signer-config.json 里，但它不再参与判定 —— 升级用户一开应用就该被解除阻塞，
        // 而不是被一条历史熔断标志永久挡在自动重登之外。
        val cfg = config()
        val auto = cfg.autoReloginEnabled
        if (!auto) {
            notifier.postHighPriorityAlert(
                kind = AlertKind.SESSION_EXPIRED,
                title = "登录已失效 · 需要重新登录",
                body = RedactedSummary.scrub(
                    "自动重登没有打开。请打开应用重新登录一次，登录后会自动继续值守。（" + health.detail + "）",
                ),
                deepLink = DeepLinkTarget.Settings("account"),
            )
            return halted(SessionLossReason.AUTO_RELOGIN_OFF, health.detail)
        }
        val credential: StoredCredential = when (val loaded = stateStore.loadCredential()) {
            is CredentialLoad.Absent -> {
                notifier.postHighPriorityAlert(
                    kind = AlertKind.SESSION_EXPIRED,
                    title = "登录已失效 · 需要重新登录",
                    body = RedactedSummary.scrub("本机还没有保存账号密码，没法自动重新登录。请先在设置里保存一次。"),
                    deepLink = DeepLinkTarget.Settings("account"),
                )
                return halted(SessionLossReason.NO_CREDENTIAL, health.detail)
            }
            is CredentialLoad.Corrupt -> {
                // 唯一允许清密文的场景：密文本身解不开（换机 / Keystore 主密钥失效）。
                // 注意**不**写持久化熔断标志：那份标志会挡住用户重存后的自动重登。
                stateStore.onCredentialsInvalidated(ReloginOutcome.CREDENTIAL_CORRUPT.wire)
                notifier.postHighPriorityAlert(
                    kind = AlertKind.CRED_REJECTED,
                    title = "本地加密凭据已损坏，请重新保存",
                    body = RedactedSummary.scrub(
                        "本地加密凭据解不开（" + loaded.reason + "），已清掉这份废密文。" +
                            "这不是密码错误 —— 请重新保存一次凭据，保存后自动重登立刻恢复。",
                    ),
                    deepLink = DeepLinkTarget.Settings("account"),
                )
                return halted(SessionLossReason.CREDENTIAL_CORRUPT, loaded.reason)
            }
            is CredentialLoad.Present -> loaded.credential
        }
        // 确认凭据有效后再扣减 CAS 表单提交预算。
        if (!budget.tryConsume()) {
            appendEvent("auto_relogin_budget_exhausted", "本窗口已提交过 1 次表单")
            return halted(
                SessionLossReason.TRANSIENT,
                "自动重登本次运行已用尽（最多 1 次提交）",
            )
        }
        val clearOutcome = transport.clearAuthSessionPreservingRushi()
        if (clearOutcome is CookieClearOutcome.Residual) {
            // 旧票据未清干净时中止，避免带着旧 CASTGC 重复提交。
            val names = clearOutcome.names.sorted().joinToString("、")
            appendEvent("cookie_residual", "residual=" + names)
            notifier.postHighPriorityAlert(
                kind = AlertKind.SESSION_EXPIRED,
                title = "旧登录信息没清干净，已停止自动重新登录",
                body = RedactedSummary.scrub(
                    "下列登录信息清不掉：" + names + "。这次不再自动提交，请你手动登录一次。",
                ),
                deepLink = DeepLinkTarget.Settings("account"),
            )
            return halted(SessionLossReason.COOKIE_RESIDUAL, "选择性清 Cookie 残留：" + names)
        }
        val result = transport.attemptSingleCasRenewLogin(credential.username, credential.password)
        if (result.ok) {
            appendEvent("auto_relogin", "ok")
            return Outcome.Recovered
        }
        if (result.outcome == ReloginOutcome.CREDENTIAL_CORRUPT) {
            // 同 CredentialLoad.Corrupt：清废密文，但不停用后续自动重登。
            stateStore.onCredentialsInvalidated(ReloginOutcome.CREDENTIAL_CORRUPT.wire)
            notifier.postHighPriorityAlert(
                kind = AlertKind.CRED_REJECTED,
                title = "本地加密凭据已损坏，请重新保存",
                body = RedactedSummary.scrub(
                    result.detail + "。已清掉这份解不开的密文，请重新保存一次凭据。",
                ),
                deepLink = DeepLinkTarget.Settings("account"),
            )
            return halted(SessionLossReason.CREDENTIAL_CORRUPT, result.detail)
        }
        // 被拒 / 页面契约破裂 / 超时：保留本地加密凭据，只报一次可执行的高优告警。
        notifier.postHighPriorityAlert(
            kind = AlertKind.CRED_REJECTED,
            title = "自动重新登录没成功（本机账号密码已保留）",
            body = RedactedSummary.scrub(
                "教务这次没有放行登录，或者需要人机校验（" + result.outcome.wire + "：" + result.detail + "）。" +
                    "本机保存的账号密码已保留，本次只尝试了 1 次；" +
                    "下一轮会自动再试，如果一直不行，请打开应用确认密码或手动登录一次。",
            ),
            deepLink = DeepLinkTarget.Settings("account"),
        )
        return halted(result.outcome.toSessionLossReason(), result.detail)
    }

    /** 统一的会话终止出口：脱敏 detail 并挂上可处置的原因分类。 */
    private fun halted(reason: SessionLossReason, detail: String): Outcome.Halted =
        Outcome.Halted(DutyStep.SessionLost(RedactedSummary.scrub(detail), reason))

    private suspend fun appendEvent(kind: String, detail: String) {
        safeAppendDailyEvent(stateStore, DailyEvent(clock.nowEpochMillis(), kind, detail))
    }

    companion object {
        /** 瑞数预热最多 2 次（ADR-0004）。局部计数，每次拦截独立。 */
        const val MAX_RUSHI_RETRIES: Int = 2
    }
}

/** 每次同步 / 窗口的自动重登提交预算（默认最多 1 次）。 */
internal class RecoveryBudget(private val maxSubmissions: Int) {

    private var used: Int = 0

    val remaining: Int get() = (maxSubmissions - used).coerceAtLeast(0)

    /** 取一次额度；返回 false 表示已经用尽，调用点**不得**再提交。 */
    fun tryConsume(): Boolean {
        if (used >= maxSubmissions) return false
        used += 1
        return true
    }
}
