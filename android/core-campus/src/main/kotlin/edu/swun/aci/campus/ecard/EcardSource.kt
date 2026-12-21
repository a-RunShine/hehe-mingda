package edu.swun.aci.campus.ecard

interface EcardSource {
    suspend fun fetchMenu(): Result<List<EcardMenuEntry>>
    suspend fun fetchBalance(menuUrl: String): Result<EcardSummary>
    suspend fun fetchTransactions(menuUrl: String): Result<List<EcardTransaction>>
    suspend fun fetchPaymentCode(menuUrl: String): Result<EcardPaymentCode>
}
