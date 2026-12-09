package edu.swun.aci.signer.session

import edu.swun.aci.signer.CookieClearOutcome
import edu.swun.aci.signer.ReloginResult
import edu.swun.aci.signer.StoredCredential

/**
 * 测试用站点驱动：脚本化每一次驱动调用，并记录调用次数与入参。
 *
 * 这是 `CampusSession` 的内部 seam。测试只压 `ensure` / `call` 的外部可观察结果，
 * 不碰真实 WebView、CookieManager 或 HTTP。
 */
internal class ScriptedSiteDriver : SiteDriver {

    var warmUpCalls: Int = 0
        private set
    val executeCalls: MutableList<SiteRequest> = mutableListOf()
    var clearCalls: Int = 0
        private set
    val reloginCalls: MutableList<StoredCredential> = mutableListOf()

    private val warmUps = ArrayDeque<Result<SiteReadiness>>()
    private val executes = ArrayDeque<Result<SiteResponse>>()
    private val clears = ArrayDeque<Result<CookieClearOutcome>>()
    private val relogins = ArrayDeque<Result<ReloginResult>>()

    fun warmUpReturns(readiness: SiteReadiness) {
        warmUps.addLast(Result.success(readiness))
    }

    fun warmUpThrows(error: Throwable) {
        warmUps.addLast(Result.failure(error))
    }

    fun executeReturns(response: SiteResponse) {
        executes.addLast(Result.success(response))
    }

    fun executeThrows(error: Throwable) {
        executes.addLast(Result.failure(error))
    }

    fun clearReturns(outcome: CookieClearOutcome) {
        clears.addLast(Result.success(outcome))
    }

    fun reloginReturns(result: ReloginResult) {
        relogins.addLast(Result.success(result))
    }

    fun reloginThrows(error: Throwable) {
        relogins.addLast(Result.failure(error))
    }

    override suspend fun warmUp(): SiteReadiness {
        warmUpCalls += 1
        return warmUps.removeFirstOrNull()?.getOrThrow() ?: SiteReadiness.Ready
    }

    override suspend fun execute(request: SiteRequest): SiteResponse {
        executeCalls += request
        return executes.removeFirstOrNull()?.getOrThrow()
            ?: SiteResponse.Ok(status = 200, json = null, raw = null)
    }

    override suspend fun clearAuthCookies(): CookieClearOutcome {
        clearCalls += 1
        return clears.removeFirstOrNull()?.getOrThrow() ?: CookieClearOutcome.Clean
    }

    override suspend fun relogin(credential: StoredCredential): ReloginResult {
        reloginCalls += credential
        return relogins.removeFirstOrNull()?.getOrThrow() ?: ReloginResult.success()
    }
}
