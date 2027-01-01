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

            val bill = readBill(EcardMenuParser.findBillEntry(menu))
            if (generation != currentGen) return

            _state.value = EcardUiState.Ready(summary = summary, bill = bill)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            if (generation == currentGen) {
                _state.value = EcardUiState.Error(scrubMessage(e, "一卡通查询失败"))
            }
        }
    }

    private suspend fun readBill(entry: EcardMenuEntry?): EcardBillReadout {
        if (entry == null) return EcardBillReadout.Unavailable(EcardBillProblem.MISSING_ENTRY)
        val result = try {
            source.fetchTransactions(entry.url)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
        return result.fold(
            onSuccess = { EcardBillReadout.Loaded(it) },
            onFailure = { error ->
                if (error is CancellationException) throw error
                EcardBillReadout.Unavailable(when {
                    error is EcardBillFormatException -> EcardBillProblem.INVALID_DATA
                    needsSessionVerification(error) -> EcardBillProblem.SESSION_EXPIRED
                    else -> EcardBillProblem.READ_FAILED
                })
            },
        )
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
            }
            if (paymentCodeGeneration != currentGen) return
            cachedMenu = menu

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
            bill = EcardBillReadout.Loaded(transactions),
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

    private fun needsSessionVerification(error: Throwable): Boolean =
        error.message == "原生网关登录已过期" || error.message == "原生网关会话未就绪"

    /** Never display raw upstream details, which may contain account identifiers or tokens. */
    private fun scrubMessage(error: Throwable, fallback: String): String {
        if (error is CancellationException) throw error
        return when {
            needsSessionVerification(error) -> "校园登录需要重新验证，完成验证后重试"
            error.message == "原生网关访问受限" -> "校园接口访问受限，请稍后重试"
            error.message == "一卡通页面加载超时" -> "一卡通页面加载超时，请重试"
            error.message == "不支持的一卡通域名" -> "一卡通入口配置异常，暂时无法查询"
            else -> fallback
        }
    }
}
