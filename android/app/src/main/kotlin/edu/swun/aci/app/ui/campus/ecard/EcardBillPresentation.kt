package edu.swun.aci.app.ui.campus.ecard

import edu.swun.aci.campus.ecard.EcardBillProblem
import edu.swun.aci.campus.ecard.EcardBillReadout
import edu.swun.aci.campus.ecard.EcardTransaction

/** The number of transactions is rendered only when the full bill is a verified fact. */
internal object EcardBillPresentation {
    fun countLabel(bill: EcardBillReadout): String = when (bill) {
        is EcardBillReadout.Loaded -> "${bill.transactions.size} 笔"
        is EcardBillReadout.Unavailable -> "未确认"
    }

    fun errorMessage(reason: EcardBillProblem): String = when (reason) {
        EcardBillProblem.MISSING_ENTRY -> "一卡通未提供账单入口，暂不能确认今日消费"
        EcardBillProblem.READ_FAILED -> "今日账单查询失败，余额仍为已查询的结果"
        EcardBillProblem.INVALID_DATA -> "今日账单数据不完整，暂不能确认消费记录"
        EcardBillProblem.SESSION_EXPIRED -> "校园登录需要重新验证，完成验证后重试"
    }

    /**
     * Server rows have no stable ID. Distinguish repeated identical transactions
     * (and hash collisions) without embedding school/merchant details in UI keys.
     */
    fun rowKeys(rows: List<EcardTransaction>): List<String> {
        val occurrences = mutableMapOf<Int, Int>()
        return rows.map { row ->
            val hash = row.hashCode()
            val occurrence = occurrences.getOrDefault(hash, 0)
            occurrences[hash] = occurrence + 1
            "$hash:$occurrence"
        }
    }
}
