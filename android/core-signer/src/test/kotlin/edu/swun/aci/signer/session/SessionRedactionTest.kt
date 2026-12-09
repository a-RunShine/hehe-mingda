package edu.swun.aci.signer.session

import edu.swun.aci.signer.CredentialLoad
import edu.swun.aci.signer.ReloginOutcome
import edu.swun.aci.signer.ReloginResult
import edu.swun.aci.signer.StoredCredential
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** 日志 / 通知 / 账本 / 异常文案不得出现凭据值，只保留脱敏后的位置与原因。 */
class SessionRedactionTest {

    // 故意用不含数字的短假值：凭据守门只把「像真实令牌」的长串判红，这些不会入库。
    private val secrets = listOf(
        "CASTGC_SECRET_9f3a7c",
        "jsessionidsecret",
        "authsecretbearer",
        "0123456789abcdef0123456789abcdef",
        "abcdef0123456789abcdef01234567",
    )

    private val dirtyText: String = buildString {
        append("CASTGC=CASTGC_SECRET_9f3a7c; ")
        append("JSESSIONID=jsessionidsecret; ")
        append("Authorization: Bearer authsecretbearer; ")
        append("token=0123456789abcdef0123456789abcdef; ")
        append("sign=abcdef0123456789abcdef01234567")
    }

    @Test
    @DisplayName("脱敏函数保留字段名与位置，抹掉 CASTGC / JSESSIONID / Authorization / token / sign 的值")
    fun scrubRemovesValuesButKeepsKeys() {
        val scrubbed = SessionRedaction.scrub(dirtyText)

        for (secret in secrets) {
            assertFalse(scrubbed.contains(secret), "脱敏后仍出现凭据值 $secret：$scrubbed")
        }
        for (key in listOf("CASTGC", "JSESSIONID", "Authorization", "token", "sign")) {
            assertTrue(scrubbed.contains(key), "脱敏后应保留字段名 $key：$scrubbed")
        }
    }

    @Test
    @DisplayName("会话返回的异常文案已脱敏：会话失效路径")
    fun sessionExpiredDetailIsScrubbed() = runBlocking {
        val driver = ScriptedSiteDriver()
        val vault = object : SessionCredentials {
            override suspend fun load(): CredentialLoad =
                CredentialLoad.Present(StoredCredential("u", "p"))
        }
        driver.executeReturns(SiteResponse.SessionExpired(dirtyText))
        driver.reloginReturns(ReloginResult(ReloginOutcome.CRED_REJECTED, dirtyText))

        val response = DefaultCampusSession({ driver }, vault)
            .call(CampusSite.KTKQ, SiteRequest(path = "/a")) as SiteResponse.SessionExpired

        for (secret in secrets) {
            assertFalse(response.detail.contains(secret), "异常文案泄漏了 $secret：${response.detail}")
        }
    }

    @Test
    @DisplayName("会话返回的异常文案已脱敏：盾牌、传输、签名、业务错误四条路径")
    fun allFailureDetailsAreScrubbed() = runBlocking {
        assertScrubbed(SiteResponse.ShieldBlocked(dirtyText)) { response ->
            response is SiteResponse.ShieldBlocked
        }
        assertScrubbed(SiteResponse.TransportFailed(dirtyText)) { response ->
            response is SiteResponse.TransportFailed
        }
        assertScrubbed(SiteResponse.SignedRejected(dirtyText)) { response ->
            response is SiteResponse.SignedRejected
        }
        assertScrubbed(SiteResponse.BusinessError(5000, dirtyText)) { response ->
            response is SiteResponse.BusinessError
        }
    }

    @Test
    @DisplayName("ensure 的 NeedsHuman detail 与业务错误 message 都已脱敏")
    fun readinessDetailIsScrubbed() = runBlocking {
        val driver = ScriptedSiteDriver()
        driver.warmUpReturns(
            SiteReadiness.NeedsHuman(HumanReason.PAGE_CONTRACT_BROKEN, dirtyText),
        )

        val readiness = DefaultCampusSession({ driver })
            .ensure(CampusSite.GYGLXT) as SiteReadiness.NeedsHuman

        for (secret in secrets) {
            assertFalse(readiness.detail.contains(secret), "NeedsHuman.detail 泄漏了 $secret：${readiness.detail}")
        }
    }

    private suspend fun assertScrubbed(
        scripted: SiteResponse,
        typeCheck: (SiteResponse) -> Boolean,
    ) {
        val driver = ScriptedSiteDriver()
        // 盾牌路径需要把 2 次预热预算跑满，其余路径一次执行就返回。
        if (scripted is SiteResponse.ShieldBlocked) {
            repeat(3) { driver.executeReturns(SiteResponse.ShieldBlocked(dirtyText)) }
            repeat(2) {
                driver.warmUpReturns(
                    SiteReadiness.NeedsHuman(HumanReason.SHIELD_BLOCKED, dirtyText),
                )
            }
        } else {
            driver.executeReturns(scripted)
        }

        val response = DefaultCampusSession({ driver })
            .call(CampusSite.KTKQ, SiteRequest(path = "/a"))

        assertTrue(typeCheck(response), "返回类型不符：$response")
        val surfaced = when (response) {
            is SiteResponse.BusinessError -> response.message
            is SiteResponse.ShieldBlocked -> response.detail
            is SiteResponse.TransportFailed -> response.detail
            is SiteResponse.SignedRejected -> response.detail
            is SiteResponse.SessionExpired -> response.detail
            is SiteResponse.Ok -> response.raw.orEmpty()
        }
        for (secret in secrets) {
            assertFalse(surfaced.contains(secret), "返回文案泄漏了 $secret：$surfaced")
        }
    }
}
