package edu.swun.aci.signer

import java.time.LocalDate
import java.time.ZoneId

/**
 * 登录提交期间交给编排器的暂存层。
 *
 * 配置、当日快照、已签记录、签到失败事实和日事件都先留在内存里。调用方确认整段同步
 * 成功后，用 [commitTo] 按这个顺序写进目标存储。没提交的一轮不会碰到 [inner]。
 * [onCredentialsInvalidated] 只记在这里，失败不能清掉外面那份已经在用的凭据。
 */
class StagingStateStore(
    private val inner: StateStore,
    private val stagedCredential: StoredCredential,
    initialStagedConfig: SignerConfig? = null,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
) : StateStore {

    private var stagedConfig: SignerConfig? = initialStagedConfig

    var stagedSnapshot: DailyScheduleSnapshot? = null
        private set

    private val stagedSignedRecords = mutableListOf<SignRecord>()

    private val stagedDailyEvents = mutableListOf<DailyEvent>()

    /** 暂存层里按 activityId 合并后的失败事实；读回时覆盖 [inner] 的同名记录。 */
    private val stagedFailures = linkedMapOf<String, SignFailure>()

    /** 只标记、还没暂存过实体的终态，提交时按顺序回放到 [inner]。 */
    private val stagedFailureStatus = linkedMapOf<String, SignFailureStatus>()

    private val stagedFailurePrompted = linkedSetOf<String>()

    var invalidatedReason: String? = null
        private set

    override suspend fun loadConfig(): SignerConfig = stagedConfig ?: inner.loadConfig()

    override suspend fun saveConfig(config: SignerConfig) {
        stagedConfig = config
    }

    override suspend fun saveDailySchedule(snapshot: DailyScheduleSnapshot) {
        stagedSnapshot = snapshot
    }

    override suspend fun loadDailySchedule(date: LocalDate): DailyScheduleSnapshot? {
        val staged = stagedSnapshot
        if (staged != null && staged.date == date) return staged
        return inner.loadDailySchedule(date)
    }

    override suspend fun isActivitySigned(activityId: String): Boolean {
        if (stagedSignedRecords.any { it.activityId == activityId }) return true
        return inner.isActivitySigned(activityId)
    }

    override suspend fun markActivitySigned(record: SignRecord) {
        stagedSignedRecords.add(record)
    }

    override suspend fun onCredentialsInvalidated(reason: String) {
        // 只记在暂存层。不调用 inner，失败不能清掉外面那份已经在用的凭据。
        invalidatedReason = reason
    }

    override suspend fun loadCredential(): CredentialLoad =
        CredentialLoad.Present(stagedCredential)

    override suspend fun getOrCreateDeviceId(): String = inner.getOrCreateDeviceId()

    override suspend fun appendDailyEvent(event: DailyEvent) {
        stagedDailyEvents.add(event)
    }

    override suspend fun loadDailySummary(date: LocalDate): DailySummary =
        inner.loadDailySummary(date)

    override suspend fun recordSignFailure(failure: SignFailure) {
        stagedFailures[failure.activityId] = SignFailures.merge(stagedFailures[failure.activityId], failure)
    }

    override suspend fun markSignFailureResolved(activityId: String) {
        markFailure(activityId, SignFailureStatus.RESOLVED)
    }

    override suspend fun markSignFailureExpired(activityId: String) {
        markFailure(activityId, SignFailureStatus.EXPIRED)
    }

    override suspend fun markSignFailurePrompted(activityId: String) {
        val staged = stagedFailures[activityId]
        if (staged != null) {
            stagedFailures[activityId] = staged.copy(prompted = true)
        } else {
            stagedFailurePrompted.add(activityId)
        }
    }

    override suspend fun loadSignFailures(date: LocalDate, nowEpochMillis: Long): List<SignFailure> {
        val merged = inner.loadSignFailures(date, nowEpochMillis).associateBy { it.activityId }.toMutableMap()
        stagedFailures.forEach { (activityId, failure) -> merged[activityId] = failure }
        stagedFailureStatus.forEach { (activityId, status) ->
            merged[activityId]?.let { merged[activityId] = it.copy(status = status) }
        }
        stagedFailurePrompted.forEach { activityId ->
            merged[activityId]?.let { merged[activityId] = it.copy(prompted = true) }
        }
        return SignFailures.visible(merged.values, date, nowEpochMillis, zoneId)
    }

    /** 把这一轮缓冲的写入按配置、快照、已签、失败事实、日事件的顺序放进 [target]。 */
    suspend fun commitTo(target: StateStore) {
        stagedConfig?.let { target.saveConfig(it) }
        stagedSnapshot?.let { target.saveDailySchedule(it) }
        for (record in stagedSignedRecords.toList()) {
            target.markActivitySigned(record)
        }
        for (failure in stagedFailures.values.toList()) {
            target.recordSignFailure(failure)
        }
        for ((activityId, status) in stagedFailureStatus) {
            when (status) {
                SignFailureStatus.RESOLVED -> target.markSignFailureResolved(activityId)
                SignFailureStatus.EXPIRED -> target.markSignFailureExpired(activityId)
                SignFailureStatus.OPEN -> Unit
            }
        }
        for (activityId in stagedFailurePrompted) {
            target.markSignFailurePrompted(activityId)
        }
        for (event in stagedDailyEvents.toList()) {
            target.appendDailyEvent(event)
        }
    }

    private fun markFailure(activityId: String, status: SignFailureStatus) {
        val staged = stagedFailures[activityId]
        if (staged != null) {
            stagedFailures[activityId] = staged.copy(status = status)
        } else {
            stagedFailureStatus[activityId] = status
        }
    }
}
