package edu.swun.aci.signer.session

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** `CampusSession` 外部 seam：`ensure(site)` / `call(site, request)`。 */
class CampusSessionTest {

    @Test
    @DisplayName("ensure 幂等：成功后再次调用不重载页面，也不消耗登录预算")
    fun ensureIsIdempotent() = runBlocking {
        val driver = ScriptedSiteDriver()
        val session = DefaultCampusSession({ driver })

        assertEquals(SiteReadiness.Ready, session.ensure(CampusSite.KTKQ))
        assertEquals(SiteReadiness.Ready, session.ensure(CampusSite.KTKQ))

        assertEquals(1, driver.warmUpCalls, "第二次 ensure 不该再预热页面")
    }

    @Test
    @DisplayName("ShieldBlocked：同一页面上下文最多预热 2 次，之后原样返回，不进入登录")
    fun shieldBlockedWarmsUpAtMostTwice() = runBlocking {
        val driver = ScriptedSiteDriver()
        driver.warmUpReturns(SiteReadiness.Ready)
        driver.executeReturns(SiteResponse.ShieldBlocked("blocked"))
        driver.warmUpReturns(SiteReadiness.NeedsHuman(HumanReason.SHIELD_BLOCKED, "still blocked"))
        driver.warmUpReturns(SiteReadiness.NeedsHuman(HumanReason.SHIELD_BLOCKED, "still blocked"))
        driver.executeReturns(SiteResponse.ShieldBlocked("blocked"))
        driver.executeReturns(SiteResponse.ShieldBlocked("blocked"))

        val session = DefaultCampusSession({ driver })
        val response = session.call(CampusSite.KTKQ, SiteRequest(path = "/biz/probe"))

        assertTrue(response is SiteResponse.ShieldBlocked, "预热预算用尽后应原样返回 ShieldBlocked，实际 $response")
        assertEquals(3, driver.warmUpCalls, "1 次 ensure + 最多 2 次预热")
        assertEquals(3, driver.executeCalls.size, "每次预热后重问一次，共 3 次")
        assertEquals(0, driver.reloginCalls.size, "被盾牌拦截时不得进入登录")
    }

    @Test
    @DisplayName("ensure 就发现盾牌：call 仍只预热 2 次，且不执行原请求之外的重试")
    fun shieldAtEnsureStillUsesTwoWarmUps() = runBlocking {
        val driver = ScriptedSiteDriver()
        repeat(3) {
            driver.warmUpReturns(
                SiteReadiness.NeedsHuman(HumanReason.SHIELD_BLOCKED, "blocked"),
            )
        }
        repeat(2) { driver.executeReturns(SiteResponse.ShieldBlocked("blocked")) }

        val response = DefaultCampusSession({ driver })
            .call(CampusSite.GYGLXT, SiteRequest(path = "/clockIn/status"))

        assertTrue(response is SiteResponse.ShieldBlocked, "实际 $response")
        assertEquals(3, driver.warmUpCalls, "1 次 ensure + 2 次预热")
        assertEquals(2, driver.executeCalls.size, "每次预热后重问一次")
        assertEquals(0, driver.reloginCalls.size)
    }
}
