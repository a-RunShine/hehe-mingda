package edu.swun.aci.campus.ecard

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class EcardReader(
    private val source: EcardSource,
) {
    private val _state = MutableStateFlow<EcardUiState>(EcardUiState.Idle)
    val state: StateFlow<EcardUiState> = _state.asStateFlow()

    @Volatile
    private var generation: Long = 0L

    suspend fun refresh() {
        val currentGen = ++generation
        _state.value = EcardUiState.Loading

        try {
            val menu = source.fetchMenu().getOrElse { error ->
                if (generation == currentGen) {
                    _state.value = EcardUiState.Error(scrubMessage(error, "获取一卡通菜单失败"))
                }
                return
            }
            if (generation != currentGen) return

            val balanceEntry = EcardMenuParser.findBalanceEntry(menu)
            if (balanceEntry == null) {
                if (generation == currentGen) {
                    _state.value = EcardUiState.Error("未找到一卡通余额入口")
                }
                return
            }

            val summary = source.fetchBalance(balanceEntry.url).getOrElse { error ->
                if (generation == currentGen) {
                    _state.value = EcardUiState.Error(scrubMessage(error, "获取一卡通余额失败"))
                }
                return
            }
            if (generation != currentGen) return

            val billEntry = EcardMenuParser.findBillEntry(menu)
            val transactions = if (billEntry != null) {
                source.fetchTransactions(billEntry.url).getOrElse { error ->
                    if (generation == currentGen) {
                        _state.value = EcardUiState.Error(scrubMessage(error, "获取一卡通账单失败"))
                    }
                    return
                }
            } else {
                emptyList()
            }
            if (generation != currentGen) return

            _state.value = EcardUiState.Ready(
                summary = summary,
                transactions = transactions,
            )
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            if (generation == currentGen) {
                _state.value = EcardUiState.Error(scrubMessage(e, "一卡通查询失败"))
            }
        }
    }

    fun reset() {
        generation++
        _state.value = EcardUiState.Idle
    }

    private fun scrubMessage(error: Throwable, fallback: String): String {
        val raw = error.message?.trim().orEmpty()
        if (raw.isEmpty()) return fallback
        return raw.replace(Regex("""\s+"""), " ").take(80)
    }
}
