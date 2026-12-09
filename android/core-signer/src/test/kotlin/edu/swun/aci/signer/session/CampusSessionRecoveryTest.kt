package edu.swun.aci.signer.session

import edu.swun.aci.signer.CookieClearOutcome
import edu.swun.aci.signer.CredentialLoad
import edu.swun.aci.signer.ReloginOutcome
import edu.swun.aci.signer.ReloginResult
import edu.swun.aci.signer.StoredCredential
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** `CampusSession` 的恢复预算与分站点隔离。 */
class CampusSessionRecoveryTest {

    @Test
    @DisplayName("SessionExpired：每个站点每轮最多 1 次表单提交，成功后重问一次")
    fun sessionExpiredReloginsOncePerSite() = runBlocking {
        val driver = ScriptedSiteDriver()
        val credential = StoredCredential("209900000001", "secret")
        val vault = FakeVault(CredentialLoad.Present(credential))
        val session = DefaultCampusSession({ driver }, vault)

        // 两次 ensure 不消耗登录预算。
        session.ensure(CampusSite.KTKQ)
        session.ensure(CampusSite.KTKQ)

        driver.executeReturns(SiteResponse.SessionExpired("expired"))
        driver.executeReturns(SiteResponse.Ok(status = 200, json = null, raw = "{}"))

        val response = session.call(CampusSite.KTKQ, SiteRequest(path = "/biz/user/info"))

        assertTrue(response is SiteResponse.Ok, "自动重登成功后应重问一次并返回 Ok，实际 $response")
        assertEquals(1, driver.clearCalls, "提交表单前先按站点白名单清 Cookie")
        assertEquals(listOf(credential), driver.reloginCalls, "只提交一次，且用本机凭据")
        assertEquals(2, driver.executeCalls.size, "原请求 + 自动重登后的重问")
    }

    @Test
    @DisplayName("同一轮里第二次 SessionExpired 不再提交表单")
    fun secondSessionExpiryDoesNotReloginAgain() = runBlocking {
        val driver = ScriptedSiteDriver()
        val vault = FakeVault(CredentialLoad.Present(StoredCredential("u", "p")))
        val session = DefaultCampusSession({ driver }, vault)

        driver.executeReturns(SiteResponse.SessionExpired("expired"))
        driver.executeReturns(SiteResponse.SessionExpired("still expired"))
        driver.executeReturns(SiteResponse.SessionExpired("expired again"))

        val first = session.call(CampusSite.KTKQ, SiteRequest(path = "/a"))
        val second = session.call(CampusSite.KTKQ, SiteRequest(path = "/b"))

        assertTrue(first is SiteResponse.SessionExpired, "第一次自动重登后仍失效：$first")
        assertTrue(second is SiteResponse.SessionExpired, "预算用尽后直接返回：$second")
        assertEquals(1, driver.reloginCalls.size, "每个站点每轮最多 1 次表单提交")
    }

    @Test
    @DisplayName("自动重登被拒：保留本机加密凭据，不清密文，不持久化熔断")
    fun rejectedReloginKeepsCredential() = runBlocking {
        val driver = ScriptedSiteDriver()
        val stored = StoredCredential("u", "p")
        val vault = FakeVault(CredentialLoad.Present(stored))
        val session = DefaultCampusSession({ driver }, vault)

        driver.executeReturns(SiteResponse.SessionExpired("expired"))
        driver.reloginReturns(ReloginResult(ReloginOutcome.CRED_REJECTED, "rejected"))

        val response = session.call(CampusSite.KTKQ, SiteRequest(path = "/a"))

        assertTrue(response is SiteResponse.SessionExpired, "被拒后不当作成功：$response")
        assertEquals(CredentialLoad.Present(stored), vault.credential, "本机密文必须原样保留")
        assertEquals(1, driver.reloginCalls.size)
    }

    @Test
    @DisplayName("被拒只限本轮：下一轮运行仍会尝试自动重登，没有持久化熔断")
    fun rejectionDoesNotPersistCircuitBreaker() = runBlocking {
        val stored = StoredCredential("u", "p")
        val vault = FakeVault(CredentialLoad.Present(stored))

        val firstRun = ScriptedSiteDriver()
        firstRun.executeReturns(SiteResponse.SessionExpired("expired"))
        firstRun.reloginReturns(ReloginResult(ReloginOutcome.CRED_REJECTED, "rejected"))
        DefaultCampusSession({ firstRun }, vault)
            .call(CampusSite.KTKQ, SiteRequest(path = "/a"))

        val secondRun = ScriptedSiteDriver()
        secondRun.executeReturns(SiteResponse.SessionExpired("expired"))
        secondRun.executeReturns(SiteResponse.Ok(status = 200, json = null, raw = "{}"))
        val second = DefaultCampusSession({ secondRun }, vault)
            .call(CampusSite.KTKQ, SiteRequest(path = "/a"))

        assertTrue(second is SiteResponse.Ok, "下一轮应重新尝试并恢复：$second")
        assertEquals(1, secondRun.reloginCalls.size, "预算按轮重置，不是持久化熔断")
        assertEquals(CredentialLoad.Present(stored), vault.credential)
    }

    @Test
    @DisplayName("Cookie 没清干净：不提交登录表单，直接返回会话失效")
    fun cookieResidualSkipsRelogin() = runBlocking {
        val driver = ScriptedSiteDriver()
        val vault = FakeVault(CredentialLoad.Present(StoredCredential("u", "p")))
        val session = DefaultCampusSession({ driver }, vault)

        driver.executeReturns(SiteResponse.SessionExpired("expired"))
        driver.clearReturns(
            CookieClearOutcome.Residual(
                names = setOf("CASTGC"),
                locations = listOf("CASTGC@ktkq.swun.edu.cn/jwmobile"),
            ),
        )

        val response = session.call(CampusSite.KTKQ, SiteRequest(path = "/a"))

        assertTrue(response is SiteResponse.SessionExpired, "残留时不能当作恢复成功：$response")
        assertEquals(0, driver.reloginCalls.size, "旧票据没清干净时不得提交新表单")
    }

    @Test
    @DisplayName("预算按站点隔离：A 用尽不影响 B")
    fun reloginBudgetIsPerSite() = runBlocking {
        val ktkq = ScriptedSiteDriver()
        val gyglxt = ScriptedSiteDriver()
        val drivers = mapOf(CampusSite.KTKQ to ktkq, CampusSite.GYGLXT to gyglxt)
        val vault = FakeVault(CredentialLoad.Present(StoredCredential("u", "p")))
        val session = DefaultCampusSession({ drivers.getValue(it) }, vault)

        repeat(2) { ktkq.executeReturns(SiteResponse.SessionExpired("expired")) }
        gyglxt.executeReturns(SiteResponse.SessionExpired("expired"))
        gyglxt.executeReturns(SiteResponse.Ok(status = 200, json = null, raw = "{}"))

        session.call(CampusSite.KTKQ, SiteRequest(path = "/a"))
        val gyglxtResponse = session.call(CampusSite.GYGLXT, SiteRequest(path = "/b"))

        assertTrue(gyglxtResponse is SiteResponse.Ok, "B 站点仍有自己的 1 次预算：$gyglxtResponse")
        assertEquals(1, ktkq.reloginCalls.size)
        assertEquals(1, gyglxt.reloginCalls.size)
    }

    private class FakeVault(var credential: CredentialLoad) : SessionCredentials {
        override suspend fun load(): CredentialLoad = credential
    }
}
