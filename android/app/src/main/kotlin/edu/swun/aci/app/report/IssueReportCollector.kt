package edu.swun.aci.app.report

import android.content.Context
import edu.swun.aci.app.web.RecentRunLogStore
import edu.swun.aci.app.data.DataStoreStateStore
import edu.swun.aci.app.ui.app.buildDeviceInfoSummary
import edu.swun.aci.signer.RoomRule
import edu.swun.aci.signer.SignerConfig
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 采集问题上报所需的脱敏诊断上下文（#346）。
 *
 * 从 [MainActivity] 拆出：IO 采集、运行时摘要与可选位置上下文组装集中在此，
 * 避免 Activity 承载业务数据采集细节。
 */
object IssueReportCollector {

    suspend fun collect(
        context: Context,
        stateStore: DataStoreStateStore,
        config: SignerConfig,
        errorType: String,
        errorDetail: String,
        optionalRoomName: String? = null,
        optionalCoordsText: String? = null,
    ): IssueReportBuilder.IssueReportInput {
        val today = LocalDate.now()
        val nowMs = System.currentTimeMillis()
        val logs = RecentRunLogStore.read(context)
            .takeLast(IssueReportBuilder.MAX_RECENT_LOGS)
            .map { "${it.clock} ${it.text}" }
        val events = runCatching {
            withContext(Dispatchers.IO) {
                stateStore.loadDailySummary(today).events.map { "${it.kind}: ${it.detail}" }
            }
        }.getOrDefault(emptyList())
        val rawFailures = runCatching {
            withContext(Dispatchers.IO) {
                stateStore.loadSignFailures(today, nowMs)
            }
        }.getOrDefault(emptyList())
        val failures = rawFailures.map { "${it.courseName} (${it.reason}): ${it.detail}" }
        val ledger = runCatching {
            withContext(Dispatchers.IO) { stateStore.loadDutyRuntime() }
        }.getOrNull()
        val runtimeSummary = buildString {
            append("dutyEnabled=${config.dutyEnabled}, ")
            append("lastSyncDate=${ledger?.sync?.lastSyncDate ?: "none"}, ")
            append("pollingActive=${ledger?.windowRuntime?.pollingActive ?: false}")
        }
        val (androidVer, model) = buildDeviceInfoSummary()
        val appVer = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        }.getOrDefault("")

        val resolvedRoom = optionalRoomName?.takeIf { it.isNotBlank() }
            ?: rawFailures.lastOrNull { it.roomName.isNotBlank() }?.roomName
        val resolvedCoords = optionalCoordsText?.takeIf { it.isNotBlank() }
            ?: resolveCoordsForRoom(config, resolvedRoom)

        return IssueReportBuilder.IssueReportInput(
            appVersion = appVer,
            androidVersion = androidVer,
            deviceModel = model,
            errorType = errorType,
            errorDetail = errorDetail,
            recentRunLogs = logs,
            dailyEvents = events,
            signFailures = failures,
            runtimeSummary = runtimeSummary,
            optionalRoomName = resolvedRoom,
            optionalCoordsText = resolvedCoords,
            includeLocationInfo = false,
        )
    }

    private fun resolveCoordsForRoom(config: SignerConfig, roomName: String?): String? {
        if (roomName.isNullOrBlank()) return null
        val binding = config.manualBindings.firstOrNull {
            roomName.contains(it.key, ignoreCase = true)
        }
        if (binding != null) {
            return "${binding.latitude}, ${binding.longitude}"
        }
        val roomRule = config.rooms
            .filterIsInstance<RoomRule.Configured>()
            .firstOrNull { roomName.contains(it.jasmc, ignoreCase = true) }
        if (roomRule != null) {
            return "${roomRule.latitude}, ${roomRule.longitude}"
        }
        return null
    }
}
