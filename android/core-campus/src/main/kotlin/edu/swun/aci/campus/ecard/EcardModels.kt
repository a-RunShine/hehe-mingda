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

sealed interface EcardUiState {
    data object Idle : EcardUiState
    data object Loading : EcardUiState
    data class Ready(
        val summary: EcardSummary,
        val transactions: List<EcardTransaction>,
    ) : EcardUiState
    data class Error(val message: String) : EcardUiState
}
