package edu.swun.aci.app

import edu.swun.aci.app.ui.app.IssueReportEditPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 问题上报弹窗切换「附带定位坐标与教室名」时的覆盖策略：
 * 只有用户还没编辑、也没载入离线报告时才自动重建预览文本。
 */
class IssueReportDialogPolicyTest {

    @Test
    fun `未编辑且未载入时切换复选框自动重建预览`() {
        assertTrue(IssueReportEditPolicy.shouldRebuildPreview(userEdited = false, loadedFromPending = false))
    }

    @Test
    fun `手动编辑过之后切换复选框不覆盖预览`() {
        assertFalse(IssueReportEditPolicy.shouldRebuildPreview(userEdited = true, loadedFromPending = false))
    }

    @Test
    fun `载入离线报告之后切换复选框不覆盖预览`() {
        assertFalse(IssueReportEditPolicy.shouldRebuildPreview(userEdited = false, loadedFromPending = true))
    }
}
