package edu.swun.aci.campus.ecard

data class EcardSummary(
    val balanceFen: Long,
    val fetchedAtMillis: Long,
    val statusText: String? = null,
)

data class EcardTransaction(
    val area: String,
    val clientNo: String,
    val consumeAmountFen: Long,
    val consumeTime: String,
    val operateTypeName: String,
    val tradeBranchName: String,
)

data class EcardMenuEntry(
    val id: String,
    val name: String,
    val url: String,
)

data class EcardPaymentCode(
    val code: String,
    val fetchedAtMillis: Long,
    val expiresAtMillis: Long,
    val isDemo: Boolean = false,
) {
    fun remainingSeconds(nowMillis: Long): Int {
        val diff = expiresAtMillis - nowMillis
        if (diff <= 0L) return 0
        return ((diff + 999L) / 1000L).toInt().coerceIn(0, TTL_SECONDS)
    }

    fun isExpired(nowMillis: Long): Boolean = nowMillis >= expiresAtMillis

    override fun toString(): String =
        "EcardPaymentCode(len=${code.length}, isDemo=$isDemo, expiresAtMillis=$expiresAtMillis)"

    companion object {
        const val TTL_SECONDS = 60
        const val TTL_MILLIS = TTL_SECONDS * 1_000L
        const val RESUME_REFRESH_THRESHOLD_SECONDS = 5
    }
}

/** An empty result is known only after a complete, successfully read bill. */
sealed interface EcardBillReadout {
    data class Loaded(val transactions: List<EcardTransaction>) : EcardBillReadout
    data class Unavailable(val reason: EcardBillProblem) : EcardBillReadout
}

enum class EcardBillProblem { MISSING_ENTRY, READ_FAILED, INVALID_DATA, SESSION_EXPIRED }

sealed interface EcardUiState {
    data object Idle : EcardUiState
    data object Loading : EcardUiState
    data class Ready(
        val summary: EcardSummary,
        val bill: EcardBillReadout,
    ) : EcardUiState
    data class Error(val message: String) : EcardUiState
}

sealed interface EcardPaymentCodeState {
    data object Idle : EcardPaymentCodeState
    data object Loading : EcardPaymentCodeState
    data class Ready(
        val paymentCode: EcardPaymentCode,
        val remainingSeconds: Int = EcardPaymentCode.TTL_SECONDS,
        val isRefreshing: Boolean = false,
        val refreshError: String? = null,
    ) : EcardPaymentCodeState {
        override fun toString(): String =
            "EcardPaymentCodeState.Ready(remainingSeconds=$remainingSeconds, isRefreshing=$isRefreshing, hasError=${refreshError != null})"
    }
    data class Expired(
        val message: String = DEFAULT_EXPIRED_MESSAGE,
    ) : EcardPaymentCodeState
    data class Error(val message: String) : EcardPaymentCodeState

    companion object {
        const val DEFAULT_EXPIRED_MESSAGE = "付款码已过期，点击重新获取"
        const val DEFAULT_REFRESH_ERROR_MESSAGE = "刷新失败，点码重试"
    }
}

object EcardPaymentCodePolicy {
    fun onTick(
        state: EcardPaymentCodeState,
        nowMillis: Long,
    ): EcardPaymentCodeState {
        if (state !is EcardPaymentCodeState.Ready) return state
        val remaining = state.paymentCode.remainingSeconds(nowMillis)
        return if (remaining <= 0) {
            EcardPaymentCodeState.Expired()
        } else if (remaining != state.remainingSeconds) {
            state.copy(remainingSeconds = remaining)
        } else {
            state
        }
    }

    fun onRefreshStarted(
        state: EcardPaymentCodeState,
        nowMillis: Long,
    ): EcardPaymentCodeState =
        if (state is EcardPaymentCodeState.Ready && !state.paymentCode.isExpired(nowMillis)) {
            state.copy(isRefreshing = true, refreshError = null)
        } else {
            EcardPaymentCodeState.Loading
        }

    fun onRefreshFailed(
        state: EcardPaymentCodeState,
        nowMillis: Long,
        errorMessage: String,
    ): EcardPaymentCodeState {
        val safeMessage = errorMessage.trim().ifEmpty { EcardPaymentCodeState.DEFAULT_REFRESH_ERROR_MESSAGE }
        if (state is EcardPaymentCodeState.Ready) {
            val remaining = state.paymentCode.remainingSeconds(nowMillis)
            return if (remaining > 0) {
                state.copy(
                    remainingSeconds = remaining,
                    isRefreshing = false,
                    refreshError = EcardPaymentCodeState.DEFAULT_REFRESH_ERROR_MESSAGE,
                )
            } else {
                EcardPaymentCodeState.Expired()
            }
        }
        return if (state is EcardPaymentCodeState.Expired) {
            state
        } else {
            EcardPaymentCodeState.Error(safeMessage)
        }
    }

    fun shouldRefreshOnResume(
        state: EcardPaymentCodeState,
        nowMillis: Long,
    ): Boolean = when (state) {
        EcardPaymentCodeState.Idle,
        is EcardPaymentCodeState.Expired,
        is EcardPaymentCodeState.Error,
        -> true
        EcardPaymentCodeState.Loading -> false
        is EcardPaymentCodeState.Ready ->
            state.paymentCode.remainingSeconds(nowMillis) <= EcardPaymentCode.RESUME_REFRESH_THRESHOLD_SECONDS
    }
}
