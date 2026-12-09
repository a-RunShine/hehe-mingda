package edu.swun.aci.signer.session

import edu.swun.aci.signer.CookieClearOutcome
import edu.swun.aci.signer.CredentialLoad
import edu.swun.aci.signer.RecoveryBudget
import kotlinx.coroutines.CancellationException

/**
 * `CampusSession` 的参考实现骨架：恢复策略、预算与错误分类都在这里，平台细节在
 * [SiteDriver] 适配器里。
 *
 * 实例生命周期 = 一次同步 / 一个窗口 / 一次晚打卡运行。自动重登预算跟着实例走，
 * 下一轮运行重新开始。
 */
internal class DefaultCampusSession(
    private val driverFor: (CampusSite) -> SiteDriver,
    private val credentials: SessionCredentials = SessionCredentials { CredentialLoad.Absent },
) : CampusSession {

    private val readySites = mutableSetOf<CampusSite>()

    /** 每个站点每轮运行最多 1 次 CAS 表单提交。 */
    private val reloginBudgets = mutableMapOf<CampusSite, RecoveryBudget>()

    override suspend fun ensure(site: CampusSite): SiteReadiness {
        if (site in readySites) return SiteReadiness.Ready
        val readiness = when (val warmed = safeWarmUp(driverFor(site))) {
            SiteReadiness.Ready -> SiteReadiness.Ready
            is SiteReadiness.NeedsHuman ->
                warmed.copy(detail = SessionRedaction.scrub(warmed.detail))
        }
        if (readiness == SiteReadiness.Ready) readySites += site
        return readiness
    }

    override suspend fun call(site: CampusSite, request: SiteRequest): SiteResponse {
        val driver = driverFor(site)
        var response: SiteResponse? = null

        val readiness = ensure(site)
        if (readiness is SiteReadiness.NeedsHuman) {
            when (readiness.reason) {
                HumanReason.SHIELD_BLOCKED ->
                    response = SiteResponse.ShieldBlocked(readiness.detail)

                HumanReason.SESSION_EXPIRED -> {
                    val attempt = attemptRelogin(site, driver)
                    if (attempt is ReloginAttempt.Failed) {
                        return surface(SiteResponse.SessionExpired(attempt.detail))
                    }
                }

                else -> return surface(readiness.toResponse())
            }
        }

        if (response == null) response = safeExecute(driver, request)

        // 瑞数拦截：同一页面上下文最多预热 2 次，之后原样返回，不进入登录。
        var warmUps = 0
        while (response is SiteResponse.ShieldBlocked && warmUps < MAX_WARM_UPS) {
            warmUps += 1
            val warmed = safeWarmUp(driver)
            if (warmed is SiteReadiness.NeedsHuman && warmed.reason != HumanReason.SHIELD_BLOCKED) {
                if (warmed.reason != HumanReason.SESSION_EXPIRED) {
                    return surface(warmed.toResponse())
                }
                val attempt = attemptRelogin(site, driver)
                if (attempt is ReloginAttempt.Failed) {
                    return surface(SiteResponse.SessionExpired(attempt.detail))
                }
            } else if (warmed == SiteReadiness.Ready) {
                readySites += site
            }
            response = safeExecute(driver, request)
        }
        if (response is SiteResponse.ShieldBlocked) return surface(response)

        // 会话失效：最多 1 次表单提交；被拒后保留密文，不持久化熔断。
        if (response is SiteResponse.SessionExpired) {
            readySites -= site
            val attempt = attemptRelogin(site, driver)
            if (attempt is ReloginAttempt.Failed) {
                return surface(SiteResponse.SessionExpired(attempt.detail))
            }
            response = safeExecute(driver, request)
        }
        return surface(response)
    }

    /** 所有对外返回值的统一出口：保留类型与业务载荷，抹掉文案里的凭据值。 */
    private fun surface(response: SiteResponse): SiteResponse = when (response) {
        is SiteResponse.Ok -> response
        is SiteResponse.BusinessError ->
            response.copy(message = SessionRedaction.scrub(response.message))
        is SiteResponse.ShieldBlocked ->
            response.copy(detail = SessionRedaction.scrub(response.detail))
        is SiteResponse.SessionExpired ->
            response.copy(detail = SessionRedaction.scrub(response.detail))
        is SiteResponse.TransportFailed ->
            response.copy(detail = SessionRedaction.scrub(response.detail))
        is SiteResponse.SignedRejected ->
            response.copy(detail = SessionRedaction.scrub(response.detail))
    }

    private suspend fun attemptRelogin(site: CampusSite, driver: SiteDriver): ReloginAttempt {
        val loaded = try {
            credentials.load()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return ReloginAttempt.Failed("credential_read_failed")
        }
        val credential = when (loaded) {
            is CredentialLoad.Present -> loaded.credential
            CredentialLoad.Absent -> return ReloginAttempt.Failed("no_credential")
            is CredentialLoad.Corrupt -> return ReloginAttempt.Failed("credential_corrupt")
        }

        val budget = reloginBudgets.getOrPut(site) { RecoveryBudget(maxSubmissions = 1) }
        if (budget.remaining == 0) return ReloginAttempt.Failed("relogin_budget_exhausted")

        val cleared = try {
            driver.clearAuthCookies()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return ReloginAttempt.Failed("cookie_clear_failed")
        }
        if (cleared is CookieClearOutcome.Residual) {
            val where = cleared.locations.joinToString("、")
                .ifBlank { cleared.names.sorted().joinToString("、") }
            return ReloginAttempt.Failed(
                if (where.isBlank()) "cookie_residual" else "cookie_residual: " + where,
            )
        }
        if (!budget.tryConsume()) return ReloginAttempt.Failed("relogin_budget_exhausted")

        val result = try {
            driver.relogin(credential)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return ReloginAttempt.Failed("relogin_failed")
        }
        if (!result.ok) {
            val detail = result.outcome.wire +
                if (result.detail.isBlank()) "" else ": " + result.detail
            return ReloginAttempt.Failed(detail)
        }
        readySites += site
        return ReloginAttempt.Recovered
    }

    private suspend fun safeExecute(
        driver: SiteDriver,
        request: SiteRequest,
    ): SiteResponse = try {
        driver.execute(request)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        SiteResponse.TransportFailed(error.javaClass.simpleName)
    }

    private fun SiteReadiness.NeedsHuman.toResponse(): SiteResponse = when (reason) {
        HumanReason.SHIELD_BLOCKED -> SiteResponse.ShieldBlocked(detail)
        HumanReason.NO_CREDENTIAL,
        HumanReason.CREDENTIAL_CORRUPT,
        HumanReason.CREDENTIAL_REJECTED,
        HumanReason.SESSION_EXPIRED,
        HumanReason.PAGE_CONTRACT_BROKEN,
        -> SiteResponse.SessionExpired(detail)
    }

    private suspend fun safeWarmUp(driver: SiteDriver): SiteReadiness = try {
        driver.warmUp()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        SiteReadiness.NeedsHuman(
            HumanReason.PAGE_CONTRACT_BROKEN,
            error.javaClass.simpleName,
        )
    }

    private sealed class ReloginAttempt {
        data object Recovered : ReloginAttempt()
        data class Failed(val detail: String) : ReloginAttempt()
    }

    companion object {
        /** 同一页面上下文里的瑞数预热上限（ADR-0004）。 */
        const val MAX_WARM_UPS: Int = 2
    }
}
