package edu.swun.aci.campus.ecard

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EcardReaderTest {

    private class FakeEcardSource(
        var menuResult: Result<List<EcardMenuEntry>> = Result.success(
            listOf(
                EcardMenuEntry("1", "余额信息", "https://ykth5.swun.edu.cn/menu/menu.do?menu=data"),
                EcardMenuEntry("2", "账单查询", "https://ykth5.swun.edu.cn/menu/menu.do?menu=bill"),
                EcardMenuEntry("3", "付款码", "https://ykth5.swun.edu.cn/menu/menu.do?menu=qrcode"),
            ),
        ),
        var balanceResult: Result<EcardSummary> = Result.success(
            EcardSummary(balanceFen = 1234L, fetchedAtMillis = 100L, statusText = "正常"),
        ),
        var transactionsResult: Result<List<EcardTransaction>> = Result.success(
            listOf(
                EcardTransaction(
                    area = "演示食堂",
                    clientNo = "101",
                    consumeAmountFen = 850L,
                    consumeTime = "2026-12-20 12:00:00",
                    operateTypeName = "消费",
                    tradeBranchName = "演示窗口",
                ),
            ),
        ),
        var paymentCodeResult: Result<EcardPaymentCode> = Result.success(
            EcardPaymentCode(
                code = "1122334455667788990011",
                fetchedAtMillis = 1_000L,
                expiresAtMillis = 61_000L,
            ),
        ),
        var balanceCallCount: Int = 0,
        var menuCallCount: Int = 0,
        var paymentCallCount: Int = 0,
        var gate: CompletableDeferred<Unit>? = null,
    ) : EcardSource {
        override suspend fun fetchMenu(): Result<List<EcardMenuEntry>> {
            menuCallCount++
            val result = menuResult
            gate?.await()
            return result
        }

        override suspend fun fetchBalance(menuUrl: String): Result<EcardSummary> {
            balanceCallCount++
            return balanceResult
        }

        override suspend fun fetchTransactions(menuUrl: String): Result<List<EcardTransaction>> =
            transactionsResult

        override suspend fun fetchPaymentCode(menuUrl: String): Result<EcardPaymentCode> {
            paymentCallCount++
            return paymentCodeResult
        }
    }

    @Test
    fun `refresh transitions from idle to ready`() = runBlocking {
        val reader = EcardReader(FakeEcardSource())
        assertEquals(EcardUiState.Idle, reader.state.value)

        reader.refresh()
        val state = reader.state.value
        assertTrue(state is EcardUiState.Ready)
        val ready = state as EcardUiState.Ready
        assertEquals(1234L, ready.summary.balanceFen)
        assertEquals("正常", ready.summary.statusText)
        val bill = ready.bill as EcardBillReadout.Loaded
        assertEquals(1, bill.transactions.size)
        assertEquals(850L, bill.transactions[0].consumeAmountFen)
    }

    @Test
    fun `missing bill entry is not a known empty bill`() = runBlocking {
        val source = FakeEcardSource(menuResult = Result.success(
            listOf(EcardMenuEntry("1", "余额信息", "https://example.com/menu?menu=data")),
        ))
        val reader = EcardReader(source)
        reader.refresh()
        val ready = reader.state.value as EcardUiState.Ready
        assertEquals(1234L, ready.summary.balanceFen)
        assertEquals(EcardBillReadout.Unavailable(EcardBillProblem.MISSING_ENTRY), ready.bill)
    }

    @Test
    fun `failed bill query retains the verified balance and reports unknown bill`() = runBlocking {
        val reader = EcardReader(FakeEcardSource(
            transactionsResult = Result.failure(IllegalStateException("FIXTURE_UNTRUSTED_SERVER_DETAIL")),
        ))
        reader.refresh()
        val ready = reader.state.value as EcardUiState.Ready
        assertEquals(1234L, ready.summary.balanceFen)
        assertEquals(EcardBillReadout.Unavailable(EcardBillProblem.READ_FAILED), ready.bill)
    }

    @Test
    fun `malformed bill response retains balance but never claims no transactions`() = runBlocking {
        val invalidBill = EcardBillParser.parse("""{"bill": [{"consumeAmount": "not-a-number"}]}""")
        val reader = EcardReader(FakeEcardSource(transactionsResult = invalidBill))
        reader.refresh()
        val ready = reader.state.value as EcardUiState.Ready
        assertEquals(1234L, ready.summary.balanceFen)
        assertEquals(EcardBillReadout.Unavailable(EcardBillProblem.INVALID_DATA), ready.bill)
    }

    @Test
    fun `successfully read empty bill is known zero transactions`() = runBlocking {
        val reader = EcardReader(FakeEcardSource(transactionsResult = Result.success(emptyList())))
        reader.refresh()
        val ready = reader.state.value as EcardUiState.Ready
        assertEquals(EcardBillReadout.Loaded(emptyList()), ready.bill)
    }

    @Test
    fun `raw upstream failure details are not shown and expired session remains actionable`() = runBlocking {
        val source = FakeEcardSource(menuResult = Result.failure(IllegalStateException("FIXTURE_UNTRUSTED_SERVER_DETAIL")))
        val reader = EcardReader(source)
        reader.refresh()
        val error = reader.state.value as EcardUiState.Error
        assertEquals("获取一卡通菜单失败", error.message)
        source.menuResult = Result.failure(IllegalStateException("原生网关登录已过期"))
        reader.refresh()
        assertTrue((reader.state.value as EcardUiState.Error).message.contains("重新验证"))
    }

    @Test
    fun `refresh reports error when menu or balance fails`() = runBlocking {
        val menuFail = EcardReader(FakeEcardSource(menuResult = Result.failure(RuntimeException("网络异常"))))
        menuFail.refresh()
        assertTrue(menuFail.state.value is EcardUiState.Error)

        val balanceFail = EcardReader(FakeEcardSource(balanceResult = Result.failure(RuntimeException("解析失败"))))
        balanceFail.refresh()
        assertTrue(balanceFail.state.value is EcardUiState.Error)
    }

    @Test
    fun `reset discards in-flight refresh result`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val reader = EcardReader(FakeEcardSource(gate = gate))

        val job = async { reader.refresh() }
        // Wait until Loading state is entered
        while (reader.state.value != EcardUiState.Loading) {
            kotlinx.coroutines.yield()
        }

        reader.reset()
        assertEquals(EcardUiState.Idle, reader.state.value)

        gate.complete(Unit)
        job.await()
        assertEquals(EcardUiState.Idle, reader.state.value)
    }

    @Test
    fun `reset prevents a late old menu from populating a new account payment session`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val source = FakeEcardSource(gate = gate)
        val reader = EcardReader(source, nowMillis = { 1_000L })
        val old = async { reader.refreshPaymentCode() }
        while (source.menuCallCount == 0) kotlinx.coroutines.yield()
        reader.reset()
        source.gate = null
        source.menuResult = Result.success(emptyList())
        gate.complete(Unit)
        old.await()
        assertEquals(EcardPaymentCodeState.Idle, reader.paymentCodeState.value)
        reader.refreshPaymentCode()
        assertTrue(reader.paymentCodeState.value is EcardPaymentCodeState.Error)
        assertEquals(2, source.menuCallCount)
        assertEquals(0, source.paymentCallCount)
    }

    @Test
    fun `refreshPaymentCode is independent from balance and cleared on reset`() = runBlocking {
        var now = 1_000L
        val source = FakeEcardSource()
        val reader = EcardReader(source, nowMillis = { now })

        reader.refreshPaymentCode()
        assertEquals(0, source.balanceCallCount)
        assertTrue(reader.paymentCodeState.value is EcardPaymentCodeState.Ready)

        now = 61_000L
        reader.tickPaymentCode()
        assertTrue(reader.paymentCodeState.value is EcardPaymentCodeState.Expired)

        reader.reset()
        assertEquals(EcardPaymentCodeState.Idle, reader.paymentCodeState.value)
        assertEquals(EcardUiState.Idle, reader.state.value)
    }
}
