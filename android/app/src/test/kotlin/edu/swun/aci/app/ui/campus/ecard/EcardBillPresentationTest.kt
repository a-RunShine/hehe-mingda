package edu.swun.aci.app.ui.campus.ecard

import edu.swun.aci.campus.ecard.EcardBillProblem
import edu.swun.aci.campus.ecard.EcardBillReadout
import edu.swun.aci.campus.ecard.EcardTransaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EcardBillPresentationTest {
    private val row = EcardTransaction("演示", "terminal-fixture", 1234L, "12:00", "消费", "测试窗口")

    @Test fun unknownIsNeverLabeledAsZeroAndOnlyVerifiedCountsAreShown() {
        assertEquals("0 笔", EcardBillPresentation.countLabel(EcardBillReadout.Loaded(emptyList())))
        assertEquals("2 笔", EcardBillPresentation.countLabel(EcardBillReadout.Loaded(listOf(row, row))))
        for (reason in EcardBillProblem.entries) {
            assertEquals("未确认", EcardBillPresentation.countLabel(EcardBillReadout.Unavailable(reason)))
            assertTrue(EcardBillPresentation.errorMessage(reason).isNotBlank())
        }
    }

    @Test fun duplicateAndHashCollidingRowsStillGetUniqueKeys() {
        val first = row.copy(area = "Aa")
        val collision = row.copy(area = "BB")
        assertEquals(first.hashCode(), collision.hashCode())
        val records = listOf(first, first, collision, row)
        val keys = EcardBillPresentation.rowKeys(records)
        assertEquals(records.size, keys.toSet().size)
        val unrelated = row.copy(consumeAmountFen = 999)
        assertEquals(keys, EcardBillPresentation.rowKeys(listOf(unrelated) + records).drop(1))
    }
}
