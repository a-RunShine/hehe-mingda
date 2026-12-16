package edu.swun.aci.app.ui.clockin

import edu.swun.aci.app.clockin.LateCheckInRuntime
import edu.swun.aci.app.ui.app.popup.PopupController
import edu.swun.aci.app.ui.app.popup.PopupPriority
import edu.swun.aci.clockin.ClockInConfig
import edu.swun.aci.clockin.ClockInLedgerEntry
import edu.swun.aci.clockin.ClockInPoint
import edu.swun.aci.clockin.ClockInStore
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LateCheckInSheetActionsTest {

    @Test
    fun enablingAutoDutySurvivesSheetReplacementByBlockingDialog() = runBlocking {
        val store = InMemoryClockInStore()
        var scheduledCount = 0
        val actions = LateCheckInSheetActions(
            store = { store },
            syncSchedule = { _, _, _ ->
                scheduledCount += 1
                LateCheckInRuntime.SyncReport.Scheduled(LocalDateTime.of(2026, 12, 15, 21, 30))
            },
            cancelAlarm = {},
            now = { LocalDateTime.of(2026, 12, 15, 18, 0) },
            zoneId = { ZoneId.of("Asia/Shanghai") },
        )

        val popups = PopupController()
        val sheetScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val persistentScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val done = CompletableDeferred<LateCheckInActionResult>()

        popups.show(lateCheckInSheetRequest(scope = persistentScope))
        val dialog = enableExplanation { confirmed ->
            if (confirmed) {
                persistentScope.launch {
                    done.complete(actions.setAutoDuty(ClockInConfig(enabled = false), enabled = true))
                }
            }
        }
        assertEquals(PopupPriority.BLOCKING, dialog.priority)

        // BLOCKING 弹窗顶掉原底部抽屉，抽屉的 rememberCoroutineScope 随即被取消。
        popups.show(dialog)
        assertEquals(dialog.objectId, popups.current?.objectId)
        sheetScope.cancel()

        assertTrue(popups.dispatchAction(dialog, confirm = true))
        val result = done.await()
        assertTrue(store.config.enabled)
        assertTrue(result.config.enabled)
        assertNull(result.failure)
        assertEquals(1, scheduledCount)
        persistentScope.cancel()
    }

    @Test
    fun setAutoDutySeparatesSaveFailureFromScheduleFailure() = runBlocking {
        val failingSaveStore = InMemoryClockInStore(failSaveConfig = true)
        val saveFailActions = LateCheckInSheetActions(
            store = { failingSaveStore },
            syncSchedule = { _, _, _ -> error("should not schedule when save failed") },
            cancelAlarm = {},
        )
        val saveFail = saveFailActions.setAutoDuty(ClockInConfig(enabled = false), enabled = true)
        assertFalse(saveFail.config.enabled)
        assertEquals(LateCheckInActionFailure.SAVE_CONFIG, saveFail.failure)

        val store = InMemoryClockInStore()
        val scheduleFailActions = LateCheckInSheetActions(
            store = { store },
            syncSchedule = { _, _, _ -> throw IOException("alarm error") },
            cancelAlarm = {},
        )
        val scheduleFail = scheduleFailActions.setAutoDuty(ClockInConfig(enabled = false), enabled = true)
        assertTrue(scheduleFail.config.enabled)
        assertTrue(store.config.enabled)
        assertEquals(LateCheckInActionFailure.SCHEDULE, scheduleFail.failure)
    }

    @Test
    fun disableAutoDutyCancelsAlarmAndUpdatesConfig() = runBlocking {
        val store = InMemoryClockInStore(config = ClockInConfig(enabled = true))
        var cancelled = 0
        val actions = LateCheckInSheetActions(
            store = { store },
            syncSchedule = { _, _, _ -> LateCheckInRuntime.SyncReport.Disabled },
            cancelAlarm = { cancelled += 1 },
        )

        val result = actions.setAutoDuty(store.config, enabled = false)
        assertFalse(result.config.enabled)
        assertFalse(store.config.enabled)
        assertEquals(1, cancelled)
        assertNull(result.failure)
    }

    @Test
    fun setNotifyOnSuccessAndSavePointPersistAndReportErrors() = runBlocking {
        val store = InMemoryClockInStore()
        val actions = LateCheckInSheetActions(
            store = { store },
            syncSchedule = { _, _, _ -> LateCheckInRuntime.SyncReport.Disabled },
            cancelAlarm = {},
        )

        val notifyResult = actions.setNotifyOnSuccess(ClockInConfig(notifyOnSuccess = false), enabled = true)
        assertTrue(notifyResult.config.notifyOnSuccess)
        assertTrue(store.config.notifyOnSuccess)
        assertNull(notifyResult.failure)

        val point = ClockInPoint(name = "明德楼", latitude = 30.5652, longitude = 103.9689)
        assertEquals(LateCheckInPointResult.Saved, actions.savePoint(point))
        assertEquals(point, store.point)
    }

    @Test
    fun `详情弹层请求把 onDismiss 透传为关闭回调`() {
        var dismissed = 0
        val request = lateCheckInSheetRequest(
            onDismiss = { dismissed += 1 },
            onVerify = {},
        )
        assertEquals(LATE_CHECK_IN_OBJECT_ID, request.objectId)
        request.onDismiss()
        assertEquals(1, dismissed)

        // 默认参数保持向后兼容：不传 onDismiss 也能安全关闭。
        val defaultRequest = lateCheckInSheetRequest()
        defaultRequest.onDismiss()
    }

    private class InMemoryClockInStore(
        var config: ClockInConfig = ClockInConfig(),
        var point: ClockInPoint? = null,
        private val failSaveConfig: Boolean = false,
    ) : ClockInStore {
        override suspend fun loadConfig(): ClockInConfig = config
        override suspend fun saveConfig(config: ClockInConfig) {
            if (failSaveConfig) throw IOException("disk full")
            this.config = config
        }

        override suspend fun loadPoint(): ClockInPoint? = point
        override suspend fun savePoint(point: ClockInPoint) {
            this.point = point
        }

        override suspend fun loadLedger(date: LocalDate): ClockInLedgerEntry? = null
        override suspend fun saveLedger(entry: ClockInLedgerEntry) {}
        override suspend fun loadNotified(date: LocalDate): Set<String> = emptySet()
        override suspend fun markNotified(date: LocalDate, reason: String) {}
    }
}
