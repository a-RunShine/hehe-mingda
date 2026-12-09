package edu.swun.aci.signer

import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 登录这一轮的写入必须先停在暂存层。没调用 [StagingStateStore.commitTo] 时，
 * 外面的存储保持原样；提交之后按配置、快照、已签、日事件的顺序落下去。
 */
class StagingStateStoreTest {

    @Test
    fun uncommittedMutationsDoNotLeakIntoInner() = runBlocking {
        val inner = RecordingStateStore()
        val day = LocalDate.of(2026, 12, 3)
        val staging = StagingStateStore(
            inner,
            StoredCredential("new-user", "secret"),
            initialStagedConfig = SignerConfig(autoReloginEnabled = true),
        )
        staging.saveConfig(SignerConfig(autoReloginEnabled = true, dutyEnabled = true))
        staging.saveDailySchedule(snapshot(day))
        staging.markActivitySigned(SignRecord(activityId = "act-1", signedAtEpochMillis = 5L))
        staging.appendDailyEvent(DailyEvent(atEpochMillis = 6L, kind = "sync", detail = "ok"))
        staging.onCredentialsInvalidated("密码不对")

        assertEquals(0, inner.configSaves)
        assertEquals(0, inner.scheduleSaves)
        assertFalse(inner.signed.containsKey("act-1"))
        assertTrue(inner.signed.containsKey("already"))
        assertEquals(0, inner.events.size)
        assertEquals(0, inner.invalidations.size)
        assertFalse(inner.config.autoReloginEnabled)
        assertFalse(inner.config.dutyEnabled)
        assertNull(inner.snapshots[day])
        assertFalse(inner.isActivitySigned("act-1"))

        assertTrue(staging.loadConfig().autoReloginEnabled)
        assertTrue(staging.loadConfig().dutyEnabled)
        assertEquals(0, inner.configLoads)
        assertEquals(snapshot(day), staging.loadDailySchedule(day))
        assertEquals(inner.snapshots[innerDay], staging.loadDailySchedule(innerDay))
        assertTrue(staging.isActivitySigned("act-1"))
        assertTrue(staging.isActivitySigned("already"))
        assertEquals("密码不对", staging.invalidatedReason)
        assertEquals("new-user", (staging.loadCredential() as CredentialLoad.Present).credential.username)
    }

    @Test
    fun failureWritesStayInStagingUntilCommit() = runBlocking {
        val inner = RecordingStateStore()
        val day = LocalDate.of(2026, 12, 3)
        val now = day.atTime(18, 0).atZone(ZoneOffset.ofHours(8)).toInstant().toEpochMilli()
        val staging = StagingStateStore(
            inner,
            StoredCredential("new-user", "secret"),
            zoneId = ZoneOffset.ofHours(8),
        )

        staging.recordSignFailure(failureOf("act-f", day))
        staging.markSignFailurePrompted("act-f")

        assertTrue(inner.failures.isEmpty(), "没提交的一轮不能碰外面的失败事实")
        val staged = staging.loadSignFailures(day, now)
        assertEquals(1, staged.size, staged.toString())
        assertTrue(staged.single().prompted, "暂存层的标记也要能读回")

        staging.commitTo(inner)

        val committed = inner.failures.getValue("act-f")
        assertTrue(committed.prompted, "提交后 prompted 必须原样落地")
        assertEquals(SignFailureStatus.OPEN, committed.status)
    }

    @Test
    fun commitToReplaysBufferedWritesInOrder() = runBlocking {
        val inner = RecordingStateStore()
        val day = LocalDate.of(2026, 12, 3)
        val staging = StagingStateStore(
            inner,
            StoredCredential("new-user", "secret"),
            initialStagedConfig = SignerConfig(autoReloginEnabled = true),
        )
        staging.saveDailySchedule(snapshot(day))
        staging.markActivitySigned(SignRecord(activityId = "act-1", signedAtEpochMillis = 5L))
        staging.markActivitySigned(SignRecord(activityId = "act-2", signedAtEpochMillis = 6L))
        staging.appendDailyEvent(DailyEvent(atEpochMillis = 7L, kind = "sync", detail = "ok"))

        staging.commitTo(inner)

        assertEquals(listOf("config", "snapshot", "signed", "signed", "event"), inner.order)
        assertEquals(1, inner.configSaves)
        assertTrue(inner.loadConfig().autoReloginEnabled)
        assertEquals(snapshot(day), inner.loadDailySchedule(day))
        assertTrue(inner.isActivitySigned("act-1"))
        assertTrue(inner.isActivitySigned("act-2"))
        assertEquals(listOf("sync"), inner.events.map { it.kind })
        assertEquals(0, inner.invalidations.size)
    }

    private val innerDay: LocalDate = LocalDate.of(2026, 12, 2)

    private fun failureOf(activityId: String, date: LocalDate) = SignFailure(
        activityId = activityId,
        courseName = "线性代数Ⅰ",
        roomName = "BS-241",
        courseTime = "08:30-10:05",
        occurredAtEpochMillis = date.atTime(9, 0).atZone(ZoneOffset.ofHours(8)).toInstant().toEpochMilli(),
        expiresAtEpochMillis = date.atTime(23, 0).atZone(ZoneOffset.ofHours(8)).toInstant().toEpochMilli(),
        reason = SignFailureReason.UNKNOWN_SERVER_REASON,
        detail = "status=500 code=500",
    )

    private fun snapshot(date: LocalDate) = DailyScheduleSnapshot(
        date = date,
        term = "2026-2027-1",
        week = 15,
        todayCourses = emptyList(),
        spans = emptyList(),
    )

    private class RecordingStateStore : StateStore {
        var config = SignerConfig()
        val signed = linkedMapOf<String, SignRecord>()
        val events = mutableListOf<DailyEvent>()
        val failures = linkedMapOf<String, SignFailure>()
        val snapshots = linkedMapOf<LocalDate, DailyScheduleSnapshot>()
        val invalidations = mutableListOf<String>()
        val order = mutableListOf<String>()
        var configSaves = 0
        var configLoads = 0
        var scheduleSaves = 0

        init {
            snapshots[LocalDate.of(2026, 12, 2)] = DailyScheduleSnapshot(
                date = LocalDate.of(2026, 12, 2),
                term = "2026-2027-1",
                week = 14,
                todayCourses = emptyList(),
                spans = emptyList(),
            )
            signed["already"] = SignRecord(activityId = "already", signedAtEpochMillis = 1L)
        }

        override suspend fun loadConfig(): SignerConfig {
            configLoads += 1
            return config
        }

        override suspend fun saveConfig(config: SignerConfig) {
            configSaves += 1
            order.add("config")
            this.config = config
        }

        override suspend fun saveDailySchedule(snapshot: DailyScheduleSnapshot) {
            scheduleSaves += 1
            order.add("snapshot")
            snapshots[snapshot.date] = snapshot
        }

        override suspend fun loadDailySchedule(date: LocalDate): DailyScheduleSnapshot? = snapshots[date]

        override suspend fun isActivitySigned(activityId: String): Boolean = signed.containsKey(activityId)

        override suspend fun markActivitySigned(record: SignRecord) {
            order.add("signed")
            signed[record.activityId] = record
        }

        override suspend fun onCredentialsInvalidated(reason: String) {
            order.add("invalidated")
            invalidations.add(reason)
        }

        override suspend fun loadCredential(): CredentialLoad = CredentialLoad.Absent

        override suspend fun getOrCreateDeviceId(): String = "device"

        override suspend fun appendDailyEvent(event: DailyEvent) {
            order.add("event")
            events.add(event)
        }

        override suspend fun loadDailySummary(date: LocalDate): DailySummary =
            DailySummary(date = date, events = events.toList(), signedActivityIds = signed.keys.toList())

        override suspend fun recordSignFailure(failure: SignFailure) {
            order.add("failure")
            failures[failure.activityId] = SignFailures.merge(failures[failure.activityId], failure)
        }

        override suspend fun markSignFailureResolved(activityId: String) {
            order.add("failure_resolved")
            failures[activityId]?.let { failures[activityId] = it.copy(status = SignFailureStatus.RESOLVED) }
        }

        override suspend fun markSignFailureExpired(activityId: String) {
            order.add("failure_expired")
            failures[activityId]?.let { failures[activityId] = it.copy(status = SignFailureStatus.EXPIRED) }
        }

        override suspend fun markSignFailurePrompted(activityId: String) {
            order.add("failure_prompted")
            failures[activityId]?.let { failures[activityId] = it.copy(prompted = true) }
        }

        override suspend fun loadSignFailures(date: LocalDate, nowEpochMillis: Long): List<SignFailure> =
            SignFailures.visible(failures.values, date, nowEpochMillis, ZoneOffset.ofHours(8))
    }
}
