package edu.swun.aci.campus.ecard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EcardPaymentCodeTest {

    @Test
    fun `menu parser dynamically finds payment code entry by name or url`() {
        val byName = listOf(
            EcardMenuEntry("1", "余额信息", "https://ykth5.swun.edu.cn/menu/menu.do?menu=data"),
            EcardMenuEntry("2", "校园付款码", "https://ykth5.swun.edu.cn/menu/menu.do?menu=custom_pay"),
        )
        assertEquals("2", EcardMenuParser.findPaymentCodeEntry(byName)?.id)

        val byUrl = listOf(
            EcardMenuEntry("1", "余额信息", "https://ykth5.swun.edu.cn/menu/menu.do?menu=data"),
            EcardMenuEntry("3", "其他入口", "https://ykth5.swun.edu.cn/menu/menu.do?menu=qrcode"),
        )
        assertEquals("3", EcardMenuParser.findPaymentCodeEntry(byUrl)?.id)

        val none = listOf(
            EcardMenuEntry("1", "余额信息", "https://ykth5.swun.edu.cn/menu/menu.do?menu=data"),
            EcardMenuEntry("2", "账单查询", "https://ykth5.swun.edu.cn/menu/menu.do?menu=bill"),
        )
        assertNull(EcardMenuParser.findPaymentCodeEntry(none))
    }

    @Test
    fun `payment code parser trims valid 22-char response and redacts toString`() {
        val raw = "  9988776655443322110099\r\n"
        val result = EcardPaymentCodeParser.parse(raw, fetchedAtMillis = 1_000L)
        assertTrue(result.isSuccess)
        val parsed = result.getOrThrow()
        assertEquals("9988776655443322110099", parsed.code)
        assertEquals(61_000L, parsed.expiresAtMillis)
        assertFalse(parsed.toString().contains("9988776655443322110099"))
    }

    @Test
    fun `payment code parser unwraps outer quotes and accepts common code chars`() {
        val quoted = EcardPaymentCodeParser.parse("\"12345678901234567890\"", fetchedAtMillis = 1_000L)
        assertTrue(quoted.isSuccess)
        assertEquals("12345678901234567890", quoted.getOrThrow().code)

        val singleQuoted = EcardPaymentCodeParser.parse(" '12345678901234567890' ", fetchedAtMillis = 1_000L)
        assertTrue(singleQuoted.isSuccess)
        assertEquals("12345678901234567890", singleQuoted.getOrThrow().code)

        val encoded = EcardPaymentCodeParser.parse("abc+def/ghi=jkl:mno|pqr", fetchedAtMillis = 1_000L)
        assertTrue(encoded.isSuccess)
        assertEquals("abc+def/ghi=jkl:mno|pqr", encoded.getOrThrow().code)
    }

    @Test
    fun `payment code parser rejects blank html json short and invalid chars`() {
        assertTrue(EcardPaymentCodeParser.parse("", 1L).isFailure)
        assertTrue(EcardPaymentCodeParser.parse("   ", 1L).isFailure)
        assertTrue(EcardPaymentCodeParser.parse("<!DOCTYPE html><html>err</html>", 1L).isFailure)
        assertTrue(EcardPaymentCodeParser.parse("<html><body>403</body></html>", 1L).isFailure)
        assertTrue(EcardPaymentCodeParser.parse("""{"code":500,"msg":"fail"}""", 1L).isFailure)
        assertTrue(EcardPaymentCodeParser.parse("""[1,2,3,4,5,6]""", 1L).isFailure)
        assertTrue(EcardPaymentCodeParser.parse("系统繁忙，请稍后再试", 1L).isFailure)
        assertTrue(EcardPaymentCodeParser.parse(""""{"code":500}"""", 1L).isFailure)
        assertTrue(EcardPaymentCodeParser.parse("12345678\"90123456", 1L).isFailure)
        assertTrue(EcardPaymentCodeParser.parse("12345", 1L).isFailure)
        assertTrue(EcardPaymentCodeParser.parse("1".repeat(65), 1L).isFailure)
        assertTrue(EcardPaymentCodeParser.parse("123456 78901234567890", 1L).isFailure)
        assertTrue(EcardPaymentCodeParser.parse("123456\n78901234567890", 1L).isFailure)
        assertTrue(EcardPaymentCodeParser.parse("1234567890!@#$%", 1L).isFailure)
    }

    @Test
    fun `policy keeps unexpired code on refresh failure and hides code on expiry`() {
        val code = EcardPaymentCode(
            code = "1122334455667788990011",
            fetchedAtMillis = 0L,
            expiresAtMillis = 60_000L,
        )
        val ready = EcardPaymentCodeState.Ready(
            paymentCode = code,
            remainingSeconds = 60,
        )

        val ticked = EcardPaymentCodePolicy.onTick(ready, nowMillis = 20_000L) as EcardPaymentCodeState.Ready
        assertEquals(40, ticked.remainingSeconds)

        val failedWhileValid = EcardPaymentCodePolicy.onRefreshFailed(
            state = ticked,
            nowMillis = 25_000L,
            errorMessage = "网络超时",
        ) as EcardPaymentCodeState.Ready
        assertEquals("1122334455667788990011", failedWhileValid.paymentCode.code)
        assertEquals(35, failedWhileValid.remainingSeconds)
        assertEquals(EcardPaymentCodeState.DEFAULT_REFRESH_ERROR_MESSAGE, failedWhileValid.refreshError)
        assertFalse(failedWhileValid.isRefreshing)

        val expired = EcardPaymentCodePolicy.onTick(failedWhileValid, nowMillis = 60_000L)
        assertTrue(expired is EcardPaymentCodeState.Expired)

        val failedAfterExpiry = EcardPaymentCodePolicy.onRefreshFailed(
            state = failedWhileValid,
            nowMillis = 61_000L,
            errorMessage = "网络超时",
        )
        assertTrue(failedAfterExpiry is EcardPaymentCodeState.Expired)
    }

    @Test
    fun `shouldRefreshOnResume triggers at or below 5 seconds`() {
        val code = EcardPaymentCode(
            code = "1122334455667788990011",
            fetchedAtMillis = 0L,
            expiresAtMillis = 60_000L,
        )
        val ready = EcardPaymentCodeState.Ready(paymentCode = code, remainingSeconds = 60)

        assertFalse(EcardPaymentCodePolicy.shouldRefreshOnResume(ready, nowMillis = 54_000L))
        assertTrue(EcardPaymentCodePolicy.shouldRefreshOnResume(ready, nowMillis = 55_000L))
        assertTrue(EcardPaymentCodePolicy.shouldRefreshOnResume(ready, nowMillis = 60_000L))
        assertTrue(EcardPaymentCodePolicy.shouldRefreshOnResume(EcardPaymentCodeState.Idle, nowMillis = 0L))
        assertTrue(EcardPaymentCodePolicy.shouldRefreshOnResume(EcardPaymentCodeState.Expired(), nowMillis = 0L))
        assertTrue(EcardPaymentCodePolicy.shouldRefreshOnResume(EcardPaymentCodeState.Error("x"), nowMillis = 0L))
        assertFalse(EcardPaymentCodePolicy.shouldRefreshOnResume(EcardPaymentCodeState.Loading, nowMillis = 0L))
        assertNotNull(code.toString())
    }
}
