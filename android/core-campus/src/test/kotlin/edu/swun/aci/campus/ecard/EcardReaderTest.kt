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
        var gate: CompletableDeferred<Unit>? = null,
    ) : EcardSource {
        override suspend fun fetchMenu(): Result<List<EcardMenuEntry>> {
            gate?.await()
            return menuResult
        }

        override suspend fun fetchBalance(menuUrl: String): Result<EcardSummary> = balanceResult

        override suspend fun fetchTransactions(menuUrl: String): Result<List<EcardTransaction>> =
            transactionsResult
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
        assertEquals(1, ready.transactions.size)
        assertEquals(850L, ready.transactions[0].consumeAmountFen)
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
}
