package edu.swun.aci.campus.ecard

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class EcardReader(
    private val source: EcardSource,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {
    private val _state = MutableStateFlow<EcardUiState>(EcardUiState.Idle)
    val state: StateFlow<EcardUiState> = _state.asStateFlow()

    private val _paymentCodeState = MutableStateFlow<EcardPaymentCodeState>(EcardPaymentCodeState.Idle)
    val paymentCodeState: StateFlow<EcardPaymentCodeState> = _paymentCodeState.asStateFlow()

    @Volatile
    private var generation: Long = 0L

    @Volatile
    private var paymentCodeGeneration: Long = 0L

    @Volatile
    private var cachedMenu: List<EcardMenuEntry>? = null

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
            cachedMenu = menu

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

    suspend fun refreshPaymentCode() {
        val currentGen = ++paymentCodeGeneration
        val startNow = nowMillis()
        _paymentCodeState.value = EcardPaymentCodePolicy.onRefreshStarted(
            state = _paymentCodeState.value,
            nowMillis = startNow,
        )

        try {
            val menu = cachedMenu ?: source.fetchMenu().getOrElse { error ->
                if (paymentCodeGeneration == currentGen) {
                    _paymentCodeState.value = EcardPaymentCodePolicy.onRefreshFailed(
                        state = _paymentCodeState.value,
                        nowMillis = nowMillis(),
                        errorMessage = scrubMessage(error, "获取一卡通菜单失败"),
                    )
                }
                return
            }.also { cachedMenu = it }
            if (paymentCodeGeneration != currentGen) return

            val paymentEntry = EcardMenuParser.findPaymentCodeEntry(menu)
            if (paymentEntry == null) {
                if (paymentCodeGeneration == currentGen) {
                    _paymentCodeState.value = EcardPaymentCodePolicy.onRefreshFailed(
                        state = _paymentCodeState.value,
                        nowMillis = nowMillis(),
                        errorMessage = "未找到一卡通付款码入口",
                    )
                }
                return
            }

            val code = source.fetchPaymentCode(paymentEntry.url).getOrElse { error ->
                if (paymentCodeGeneration == currentGen) {
                    _paymentCodeState.value = EcardPaymentCodePolicy.onRefreshFailed(
                        state = _paymentCodeState.value,
                        nowMillis = nowMillis(),
                        errorMessage = scrubMessage(error, "获取付款码失败"),
                    )
                }
                return
            }
            if (paymentCodeGeneration != currentGen) return

            val afterNow = nowMillis()
            _paymentCodeState.value = if (code.isExpired(afterNow)) {
                EcardPaymentCodeState.Expired()
            } else {
                EcardPaymentCodeState.Ready(
                    paymentCode = code,
                    remainingSeconds = code.remainingSeconds(afterNow),
                    isRefreshing = false,
                    refreshError = null,
                )
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            if (paymentCodeGeneration == currentGen) {
                _paymentCodeState.value = EcardPaymentCodePolicy.onRefreshFailed(
                    state = _paymentCodeState.value,
                    nowMillis = nowMillis(),
                    errorMessage = scrubMessage(e, "获取付款码失败"),
                )
            }
        }
    }

    fun tickPaymentCode() {
        _paymentCodeState.value = EcardPaymentCodePolicy.onTick(
            state = _paymentCodeState.value,
            nowMillis = nowMillis(),
        )
    }

    fun shouldRefreshPaymentCodeOnResume(): Boolean =
        EcardPaymentCodePolicy.shouldRefreshOnResume(
            state = _paymentCodeState.value,
            nowMillis = nowMillis(),
        )

    fun clearPaymentCode() {
        paymentCodeGeneration++
        _paymentCodeState.value = EcardPaymentCodeState.Idle
    }

    fun seedDemo(
        summary: EcardSummary,
        transactions: List<EcardTransaction>,
        paymentCode: EcardPaymentCode,
    ) {
        generation++
        paymentCodeGeneration++
        cachedMenu = null
        _state.value = EcardUiState.Ready(
            summary = summary,
            transactions = transactions,
        )
        _paymentCodeState.value = EcardPaymentCodeState.Ready(
            paymentCode = paymentCode,
            remainingSeconds = paymentCode.remainingSeconds(nowMillis()),
            isRefreshing = false,
            refreshError = null,
        )
    }

    fun reset() {
        generation++
        paymentCodeGeneration++
        cachedMenu = null
        _state.value = EcardUiState.Idle
        _paymentCodeState.value = EcardPaymentCodeState.Idle
    }

    private fun scrubMessage(error: Throwable, fallback: String): String {
        val raw = error.message?.trim().orEmpty()
        if (raw.isEmpty()) return fallback
        return raw.replace(Regex("""\s+"""), " ").take(80)
    }
}
