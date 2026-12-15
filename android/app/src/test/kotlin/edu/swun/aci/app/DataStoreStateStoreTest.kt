package edu.swun.aci.app

import androidx.datastore.core.CorruptionException
import edu.swun.aci.app.data.CredentialLoadSource
import edu.swun.aci.app.data.DataStoreStateStore
import edu.swun.aci.app.data.DutyBlockerKind
import edu.swun.aci.app.data.DutyRuntimeLedger
import edu.swun.aci.app.data.DutyRuntimeNotifier
import edu.swun.aci.app.data.FileStorageProvider
import edu.swun.aci.app.data.PlannedWindowRecord
import edu.swun.aci.app.data.StorageProvider
import edu.swun.aci.app.data.SyncFailure
import edu.swun.aci.app.data.WindowRuntimeState
import edu.swun.aci.app.data.dutyBlocker
import edu.swun.aci.app.probe.RuntimeLedgerRecorder
import androidx.datastore.core.Serializer
import androidx.datastore.core.Storage
import androidx.datastore.core.StorageConnection
import androidx.datastore.core.WriteScope
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.jsonObject
import edu.swun.aci.app.ui.ValidationOutcome
import edu.swun.aci.app.ui.applyPickedRoomPoint
import edu.swun.aci.signer.AlertKind
import edu.swun.aci.signer.AttendanceOrchestrator
import edu.swun.aci.signer.BuildingRegistry
import edu.swun.aci.signer.CampusMap
import edu.swun.aci.signer.Clock
import edu.swun.aci.signer.CoordTransform
import edu.swun.aci.signer.LocationBinding
import edu.swun.aci.signer.CookieClearOutcome
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.CredentialLoad
import edu.swun.aci.signer.DailyEvent
import edu.swun.aci.signer.DailyScheduleSnapshot
import edu.swun.aci.signer.DeepLinkTarget
import edu.swun.aci.signer.DutyStep
import edu.swun.aci.signer.FallbackRule
import edu.swun.aci.signer.LocationBindingKind
import edu.swun.aci.signer.MorningSyncOutcome
import edu.swun.aci.signer.Notifier
import edu.swun.aci.signer.PageTransport
import edu.swun.aci.signer.RawProbeResponse
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.ReloginResult
import edu.swun.aci.signer.RoomRegistry
import edu.swun.aci.signer.RoomRule
import edu.swun.aci.signer.RoomVerdictSource
import edu.swun.aci.signer.SemesterSchedule
import edu.swun.aci.signer.SignFailure
import edu.swun.aci.signer.SignFailureReason
import edu.swun.aci.signer.SignFailureSource
import edu.swun.aci.signer.SignFailureStatus
import edu.swun.aci.signer.loadSignFailuresExpiringOverdue
import edu.swun.aci.signer.SignRecord
import edu.swun.aci.signer.SignerConfig
import edu.swun.aci.signer.SpanCourse
import edu.swun.aci.signer.StoredCredential
import edu.swun.aci.signer.WindowSpan
import java.time.ZoneOffset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [DataStoreStateStore] 的 JVM 契约测试。
 *
 * 这里跑的是**真的** `androidx.datastore.core.DataStoreFactory.create`（不是内存替身），
 * 所以「文件不存在走默认值」「文件在但坏了必须抛」这两种状态才能被真正区分开 ——
 * 用替身测这两条等于没测（CODING_STANDARDS 第 3 条）。
 *
 * 每个用例都用新的 [TemporaryFolder] 目录，并且显式 `close()` 后再开新实例：
 * DataStore 对同一个文件只允许一个活动实例，这条限制本身就是「重开进程」的等价物。
 */
class DataStoreStateStoreTest {

    @get:Rule
    val temp: TemporaryFolder = TemporaryFolder()

    private val cst: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 内存凭据源：生产走 Keystore + Tink，这里只需要「读到什么 / 有没有被清掉」。 */
    private class FakeCredentials(var value: CredentialLoad = CredentialLoad.Absent) : CredentialLoadSource {
        var clearCalls: Int = 0

        override fun load(): CredentialLoad = value

        override fun clear() {
            clearCalls += 1
            value = CredentialLoad.Absent
        }
    }

    private fun open(
        dir: File = temp.newFolder("state"),
        credentials: FakeCredentials = FakeCredentials(),
    ): DataStoreStateStore = DataStoreStateStore(dir, credentials, cst)

    /** 开一个 store 跑完就关：DataStore 对同一文件只允许一个活动实例。 */
    private suspend fun <T> using(
        dir: File,
        credentials: FakeCredentials = FakeCredentials(),
        block: suspend (DataStoreStateStore) -> T,
    ): T {
        val store = open(dir, credentials)
        return try {
            block(store)
        } finally {
            store.close()
        }
    }

    /** 断言这段调用真的抛了 [CorruptionException]（而不是安静地给了默认值）。 */
    private suspend fun assertCorrupt(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CorruptionException) {
            return
        } catch (e: Exception) {
            fail(what + "：抛的是 " + e.javaClass.name + "（" + e.message + "），不是 CorruptionException")
            return
        }
        fail(what + "：没有抛 CorruptionException —— 损坏被静默降级成了默认值")
    }

    private fun customConfig(): SignerConfig = SignerConfig(
        rooms = listOf(
            RoomRule.Configured(
                jasmc = "A-101", jasdm = "ASLA0101",
                latitude = 30.1, longitude = 103.1, accuracy = 25, verified = true,
            ),
            RoomRule.Pending(jasmc = "P-201"),
        ),
        fallback = FallbackRule(enabled = false, latitude = 30.2, longitude = 103.2, accuracy = 40),
        acceptTypes = setOf("NUMBER"),
        beforeMinutes = 12,
        afterMinutes = 7,
        wakeLeadMinutes = 3,
        mergeGapMinutes = 9,
        pollIntervalMillis = 12_345L,
        pollJitterMillis = 678L,
        morningSyncLocalTime = "06:45",
        silentWhenNoClass = false,
        autoReloginEnabled = true,
        maxSignRetries = 7,
        allowFallback = true,
    )

    private fun snapshotOf(date: LocalDate): DailyScheduleSnapshot = DailyScheduleSnapshot(
        date = date,
        term = "2026-2027-1",
        week = 13,
        todayCourses = listOf(
            CourseScheduleItem(
                kcm = "线性代数Ⅰ", kbid = "KB1", jxbid = "JX1", kssj = "08:00", jssj = "09:35",
                jasmc = "BS-241", jasdm = null, skxq = 4, ksjc = "0102", jsjc = "0304",
                kch = "MATH1", kxh = "01", zcmc = "1-16周", skzc = "1", jxblx = "1",
            ),
        ),
        spans = listOf(
            WindowSpan(
                wakeAt = LocalDateTime.of(date, java.time.LocalTime.of(7, 45)),
                stopAt = LocalDateTime.of(date, java.time.LocalTime.of(9, 45)),
                courses = listOf(
                    SpanCourse(
                        kcm = "线性代数Ⅰ", kbid = "KB1", jxbid = "JX1",
                        kssj = "08:00", jssj = "09:35", jasmc = "BS-241", room = "BS",
                    ),
                ),
            ),
        ),
    )

    private fun recordOf(activityId: String, date: LocalDate, course: String = "线性代数Ⅰ"): SignRecord =
        SignRecord(
            activityId = activityId,
            signedAtEpochMillis = date.atTime(8, 30).atZone(cst).toInstant().toEpochMilli(),
            courseName = course,
            signType = "NUMBER",
            roomName = "BS",
        )

    // ---------------------------------------------------------------------
    // 冷启动
    // ---------------------------------------------------------------------

    @Test
    fun `首次运行走内置默认值_而不是损坏`() = runBlocking {
        val dir = temp.newFolder("cold")
        val store = open(dir)
        try {
            assertEquals(SignerConfig.builtIn(), store.loadConfig())
            assertNull(store.loadDailySchedule(LocalDate.of(2026, 11, 26)))
            assertFalse(store.isActivitySigned("act-1"))
            // 首次运行还不该生成设备标识：只有真正要提交时才有必要生成。
            assertEquals(CredentialLoad.Absent, store.loadCredential())
        } finally {
            store.close()
        }
    }

    // ---------------------------------------------------------------------
    // 跨实例持久化
    // ---------------------------------------------------------------------

    @Test
    fun `自定义与待配教室以及全部偏好跨重启保留`() = runBlocking {
        val dir = temp.newFolder("roundtrip")
        val config = customConfig()
        using(dir) { it.saveConfig(config) }

        val reopened = open(dir)
        try {
            assertEquals(config, reopened.loadConfig())
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `内置教室表已删除_冷启动没有任何教室也没有兜底点`() = runBlocking {
        val dir = temp.newFolder("no-builtin")
        val reopened = open(dir)
        try {
            val loaded = reopened.loadConfig()
            // 2026-12-01：内置 25 间教室整张删除，出厂不携带任何坐标。
            assertTrue("出厂教室表必须为空，实际 " + loaded.rooms.map { it.jasmc }, loaded.rooms.isEmpty())
            assertTrue("出厂也不该带兜底点", !loaded.fallback.enabled)
            assertTrue(loaded.confirmedRooms.isEmpty())
            // 没有教室表条目，但命中已知楼栋 -> 楼栋估算直签（#152），不是盲签：
            // 坐标来自 BuildingRegistry 的 15 个地图原始点位（WGS-84，不再纠偏）。
            val verdict = loaded.roomRegistry().verdict("BX-202", allowFallback = false)
            assertEquals("已知楼栋应直签，实际 " + verdict, RoomVerdictSource.BUILDING_PREFIX, verdict.source)
            assertTrue(
                "必须是博学楼的坐标，且不进教室表",
                verdict.buildingName == "博学楼",
            )
            assertTrue("楼栋估算不该写进教室表", loaded.rooms.isEmpty())
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `排期快照按日期取回_其它日期返回 null`() = runBlocking {
        val dir = temp.newFolder("snapshot")
        val day = LocalDate.of(2026, 11, 26)
        val snapshot = snapshotOf(day)
        using(dir) { it.saveDailySchedule(snapshot) }

        val reopened = open(dir)
        try {
            assertEquals(snapshot, reopened.loadDailySchedule(day))
            assertNull(reopened.loadDailySchedule(day.plusDays(1)))
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `已签去重跨重启保留_并且按 activityId 永久保留`() = runBlocking {
        val dir = temp.newFolder("dedup")
        val first = LocalDate.of(2026, 11, 26)
        val second = LocalDate.of(2026, 11, 27)
        val records = listOf(recordOf("act-1", first), recordOf("act-2", second))
        using(dir) { store ->
            records.forEach { store.markActivitySigned(it) }
        }

        val reopened = open(dir)
        try {
            assertTrue(reopened.isActivitySigned("act-1"))
            assertTrue("跨天的已签记录也必须能挡住重复提交", reopened.isActivitySigned("act-2"))
            assertFalse(reopened.isActivitySigned("act-3"))
            // 同一天再记一次同一个活动是幂等的。
            reopened.markActivitySigned(recordOf("act-1", first))
            assertTrue(reopened.isActivitySigned("act-1"))
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `旧版autoReloginDisabled为true的v2配置仍能干净读出_且不再挡住自动重登`() = runBlocking {
        // #91 删掉了那两个熔断读写方法，但字段
        // 必须留在 schema 里：老设备的 signer-config.json 里确实写着 true，而
        // STORE_JSON 是 ignoreUnknownKeys = false —— 删键等于让升级后的第一次读取
        // 直接抛 CorruptionException（一次版本升级变成一次清数据）。
        val dir = temp.newFolder("relogin-legacy")
        using(dir) { it.saveConfig(customConfig()) }
        val file = File(dir, DataStoreStateStore.CONFIG_FILE)
        val json = kotlinx.serialization.json.Json.parseToJsonElement(file.readText()).jsonObject
        file.writeText(
            kotlinx.serialization.json.JsonObject(json + ("autoReloginDisabled" to kotlinx.serialization.json.JsonPrimitive(true))).toString(),
        )

        val reopened = open(dir)
        try {
            val loaded = reopened.loadConfig()
            assertEquals(customConfig(), loaded)
            assertTrue("自动重登开关是用户自己的设置，与废弃字段无关", loaded.autoReloginEnabled)
            // 再保存一次：废弃字段被写回 false，文件仍然可读。
            reopened.saveConfig(loaded)
            assertEquals(loaded, reopened.loadConfig())
            val raw = file.readText()
            assertTrue("落盘时必须把废弃字段写回 false：$raw", raw.contains("\"autoReloginDisabled\":false"))
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `旧版v1配置里autoReloginDisabled为true仍能干净迁移_且默认关闭自动值守`() = runBlocking {
        val dir = temp.newFolder("relogin-legacy-v1")
        val config = customConfig()
        writeLegacyV1(dir, config)
        val file = File(dir, DataStoreStateStore.CONFIG_FILE)
        val json = kotlinx.serialization.json.Json.parseToJsonElement(file.readText()).jsonObject
        file.writeText(
            kotlinx.serialization.json.JsonObject(json + ("autoReloginDisabled" to kotlinx.serialization.json.JsonPrimitive(true))).toString(),
        )

        val reopened = open(dir)
        try {
            val loaded = reopened.loadConfig()
            assertFalse("v1 迁移后自动值守必须默认关闭", loaded.dutyEnabled)
            assertMigrationDropsRooms(loaded, config)
            assertTrue("v1 里的 autoReloginEnabled 逐字保留", loaded.autoReloginEnabled)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `设备标识只生成一次_每个新实例读到同一个值`() = runBlocking {
        val dir = temp.newFolder("device")
        val generated = using(dir) { it.getOrCreateDeviceId() }

        val reopened = open(dir)
        try {
            assertEquals(generated, reopened.getOrCreateDeviceId())
            // MAC 形态（提交体里 mac 字段要的就是它），且首字节是本地管理单播地址。
            assertTrue("设备标识不是 MAC 形态：$generated", generated.matches(Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}")))
            val firstOctet = generated.substring(0, 2).toInt(16)
            assertEquals("首字节必须是本地管理地址（0x02 位）", 0x02, firstOctet and 0x02)
        } finally {
            reopened.close()
        }
    }

    // ---------------------------------------------------------------------
    // 日事件与当日汇总
    // ---------------------------------------------------------------------

    @Test
    fun `日事件按天分桶_汇总只取当天`() = runBlocking {
        val dir = temp.newFolder("events")
        val day = LocalDate.of(2026, 11, 26)
        val nextDay = day.plusDays(1)
        using(dir) { store ->
            store.appendDailyEvent(
                DailyEvent(atEpochMillis = day.atTime(8, 0).atZone(cst).toInstant().toEpochMilli(), kind = "probe", detail = "第一轮"),
            )
            store.appendDailyEvent(
                DailyEvent(atEpochMillis = day.atTime(8, 5).atZone(cst).toInstant().toEpochMilli(), kind = "sign", detail = "已签"),
            )
            store.appendDailyEvent(
                DailyEvent(atEpochMillis = nextDay.atTime(8, 0).atZone(cst).toInstant().toEpochMilli(), kind = "probe", detail = "次日"),
            )
            store.markActivitySigned(recordOf("act-today", day))
            store.markActivitySigned(recordOf("act-tomorrow", nextDay))
        }

        val reopened = open(dir)
        try {
            val summary = reopened.loadDailySummary(day)
            assertEquals(day, summary.date)
            assertEquals(listOf("第一轮", "已签"), summary.events.map { it.detail })
            assertEquals(listOf("act-today"), summary.signedActivityIds)
            // 红证明：日期过滤真的在起作用，不是把全部事件原样返回。
            assertEquals(listOf("次日"), reopened.loadDailySummary(nextDay).events.map { it.detail })
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `loadDailySignRecords 只取当天完整记录并按签署时刻排序`() = runBlocking {
        val dir = temp.newFolder("sign-records")
        val day = LocalDate.of(2026, 11, 26)
        val nextDay = day.plusDays(1)
        val later = recordOf("act-later", day, "线性代数Ⅰ").copy(
            signedAtEpochMillis = day.atTime(9, 40).atZone(cst).toInstant().toEpochMilli(),
        )
        val earlier = recordOf("act-earlier", day, "英语").copy(
            signedAtEpochMillis = day.atTime(8, 10).atZone(cst).toInstant().toEpochMilli(),
        )
        using(dir) { store ->
            store.markActivitySigned(later)
            store.markActivitySigned(earlier)
            store.markActivitySigned(recordOf("act-next", nextDay))
        }
        val reopened = open(dir)
        try {
            val records = reopened.loadDailySignRecords(day)
            assertEquals(listOf("act-earlier", "act-later"), records.map { it.activityId })
            assertEquals("英语", records[0].courseName)
            assertEquals("NUMBER", records[0].signType)
            assertEquals("BS", records[1].roomName)
            assertEquals(listOf("act-next"), reopened.loadDailySignRecords(nextDay).map { it.activityId })
            assertTrue(reopened.loadDailySignRecords(day.plusDays(2)).isEmpty())
            assertEquals(listOf("act-earlier", "act-later"), reopened.loadDailySummary(day).signedActivityIds)
        } finally {
            reopened.close()
        }
    }
    @Test
    fun `日事件 detail 在写入口就被脱敏`() = runBlocking {
        val dir = temp.newFolder("events-redact")
        val day = LocalDate.of(2026, 11, 26)
        val dirty = "服务端原文 {\"data\":{\"xm\":\"测试丙同学\",\"xh\":\"202476543210\"}}"
        using(dir) { store ->
            store.appendDailyEvent(
                DailyEvent(
                    atEpochMillis = day.atTime(9, 0).atZone(cst).toInstant().toEpochMilli(),
                    kind = "probe",
                    detail = dirty,
                ),
            )
        }

        val reopened = open(dir)
        try {
            val detail = reopened.loadDailySummary(day).events.single().detail
            assertFalse("日事件泄露了姓名：$detail", detail.contains("测试丙同学"))
            assertFalse("日事件泄露了学号：$detail", detail.contains("202476543210"))
            assertTrue("应保留占位符以证明打码发生过", detail.contains(RedactedSummary.NAME_PLACEHOLDER))
        } finally {
            reopened.close()
        }
    }

    // ---------------------------------------------------------------------
    // CODING_STANDARDS §3 红证明：文件在但读不出来必须抛
    // ---------------------------------------------------------------------

    @Test
    fun `配置损坏时每一次读取都抛 CorruptionException`() = runBlocking {
        val dir = temp.newFolder("corrupt-config")
        using(dir) { it.saveConfig(customConfig()) }

        File(dir, DataStoreStateStore.CONFIG_FILE).writeText("{ 这不是 JSON")
        val store = open(dir)
        try {
            assertCorrupt("loadConfig") { store.loadConfig() }
            assertCorrupt("saveConfig") { store.saveConfig(customConfig()) }
            assertCorrupt("getOrCreateDeviceId") { store.getOrCreateDeviceId() }
        } finally {
            store.close()
        }
    }

    @Test
    fun `快照与去重文件损坏时读取都抛 CorruptionException`() = runBlocking {
        val dir = temp.newFolder("corrupt-daily")
        val day = LocalDate.of(2026, 11, 26)
        using(dir) { store ->
            store.saveDailySchedule(snapshotOf(day))
            store.markActivitySigned(recordOf("act-1", day))
        }

        File(dir, DataStoreStateStore.DAILY_FILE).writeText("{ 这不是 JSON")
        val store = open(dir)
        try {
            assertCorrupt("isActivitySigned") { store.isActivitySigned("act-1") }
            assertCorrupt("markActivitySigned") { store.markActivitySigned(recordOf("act-2", day)) }
            assertCorrupt("loadDailySchedule") { store.loadDailySchedule(day) }
        } finally {
            store.close()
        }
    }

    @Test
    fun `损坏断言自证会红_喂一个不抛的调用它必须失败`() = runBlocking {
        // CODING_STANDARDS 第 1 条：上面三条「必须抛」的断言要能自证不是恒真。
        // 一组**完好**的持久化读取不会抛 CorruptionException；如果 assertCorrupt 对这种
        // 调用也说「通过」，那三条红证明就都是假的。所以这里要求它抛出 AssertionError。
        val dir = temp.newFolder("self-proof")
        val config = customConfig()
        using(dir) { it.saveConfig(config) }

        val store = open(dir)
        try {
            assertEquals(config, store.loadConfig())
            try {
                assertCorrupt("完好文件") { store.loadConfig() }
            } catch (e: AssertionError) {
                return@runBlocking
            }
            fail("assertCorrupt 对一份完好的配置文件也判「通过」：那些红证明是恒真的")
        } finally {
            store.close()
        }
    }

    @Test
    fun `日事件文件损坏不影响配置与去重`() = runBlocking {
        val dir = temp.newFolder("corrupt-events")
        val day = LocalDate.of(2026, 11, 26)
        val config = customConfig()
        using(dir) { store ->
            store.saveConfig(config)
            store.markActivitySigned(recordOf("act-1", day))
            store.appendDailyEvent(DailyEvent(atEpochMillis = day.atStartOfDay(cst).toInstant().toEpochMilli(), kind = "probe"))
        }

        File(dir, DataStoreStateStore.EVENTS_FILE).writeText("{ 这不是 JSON")
        val store = open(dir)
        try {
            // 三个文件物理分开的意义就在这里：日志坏了不许拦住安全关键的两份状态。
            assertEquals(config, store.loadConfig())
            assertTrue(store.isActivitySigned("act-1"))
            assertCorrupt("loadDailySummary") { store.loadDailySummary(day) }
        } finally {
            store.close()
        }
    }

    // ---------------------------------------------------------------------
    // 凭据
    // ---------------------------------------------------------------------

    @Test
    fun `凭据被判无效会清掉密文并留下可追溯的日事件`() = runBlocking {
        val dir = temp.newFolder("cred")
        val credentials = FakeCredentials(CredentialLoad.Present(StoredCredential("202400000001", "pw")))
        val store = open(dir, credentials)
        try {
            store.onCredentialsInvalidated("cred_rejected")
            assertEquals(1, credentials.clearCalls)
            assertEquals(CredentialLoad.Absent, store.loadCredential())
            val events = store.loadDailySummary(LocalDate.now(cst)).events
            assertTrue("清理动作必须留下痕迹", events.any { it.kind == DataStoreStateStore.EVENT_CRED_INVALIDATED })
        } finally {
            store.close()
        }
    }

    @Test
    fun `凭据三态被原样透传_不把损坏伪装成没存过`() = runBlocking {
        val dir = temp.newFolder("cred-states")
        val present = CredentialLoad.Present(StoredCredential("202400000001", "pw"))
        val corrupt = CredentialLoad.Corrupt("keystore-invalidated")

        using(dir, FakeCredentials(CredentialLoad.Absent)) {
            assertEquals(CredentialLoad.Absent, it.loadCredential())
        }
        using(dir, FakeCredentials(present)) {
            val loaded = it.loadCredential()
            assertTrue(loaded is CredentialLoad.Present)
            assertEquals("202400000001", (loaded as CredentialLoad.Present).credential.username)
        }
        using(dir, FakeCredentials(corrupt)) {
            val loaded = it.loadCredential()
            assertTrue("损坏必须保持在 Corrupt 分支：$loaded", loaded is CredentialLoad.Corrupt)
            assertEquals("keystore-invalidated", (loaded as CredentialLoad.Corrupt).reason)
        }
    }

    // ---------------------------------------------------------------------
    // P1：自动值守总开关 + v1 -> v2 严格迁移
    // ---------------------------------------------------------------------

    @Test
    fun `冷启动自动值守默认关闭_显式开启后跨重启保留`() = runBlocking {
        val dir = temp.newFolder("duty")
        val store = open(dir)
        try {
            // 冷启动默认关闭（2026-11-30 / #91）：值守会真的替用户提交签到，
            // 新装或清数据后必须由用户显式开启，不能因为「忘了关」而背着他自动签到。
            assertFalse("冷启动自动值守必须默认关闭", store.loadConfig().dutyEnabled)
            assertEquals(SignerConfig.builtIn(), store.loadConfig())
            store.saveConfig(customConfig().copy(dutyEnabled = true))
        } finally {
            store.close()
        }

        val reopened = open(dir)
        try {
            assertTrue("用户显式开启后必须跨重启保留", reopened.loadConfig().dutyEnabled)
            assertEquals("教室与其它偏好也必须原样读回", customConfig().copy(dutyEnabled = true), reopened.loadConfig())
        } finally {
            reopened.close()
        }
    }

    /**
     * 造一份合法的**片区时代**配置文件（#98 之前）。
     *
     * 从真实落盘文件派生：把 rooms 换成旧 regions，其余 14 个严格字段逐字保留；
     * [withVersion] = false 时再删掉 schemaVersion / dutyEnabled，就是 v1。
     */
    private suspend fun writeLegacyRegions(dir: File, config: SignerConfig = customConfig(), withVersion: Boolean) {
        using(dir) { it.saveConfig(config) }
        val file = File(dir, DataStoreStateStore.CONFIG_FILE)
        val json = Json.parseToJsonElement(file.readText()).jsonObject
        val configObj = json.getValue("config").jsonObject
        val legacyConfig = JsonObject(
            configObj.filterKeys {
                it != "rooms" && it != "confirmedRooms" && it != "onlyClass" && it != "notifyOnResult" &&
                    it != "manualBindings"
            } + ("regions" to legacyRegionsJson()),
        )
        val envelope = JsonObject(
            json.toMap() + ("config" to legacyConfig) +
                ("schemaVersion" to JsonPrimitive(2)),
        )
        val out = if (withVersion) envelope else JsonObject(
            envelope.filterKeys { it != "schemaVersion" && it != "dutyEnabled" },
        )
        file.writeText(out.toString())
    }

    /** 旧片区表：BX/BW 有坐标，BS 是待配片区。迁移后前者逐间继承坐标，后者逐间变待配。 */
    private fun legacyRegionsJson(): kotlinx.serialization.json.JsonArray = kotlinx.serialization.json.buildJsonArray {
        add(kotlinx.serialization.json.buildJsonObject {
            put("type", kotlinx.serialization.json.JsonPrimitive("configured"))
            put("id", kotlinx.serialization.json.JsonPrimitive("BX_ALL"))
            put("name", kotlinx.serialization.json.JsonPrimitive("BX 片区"))
            put("match", kotlinx.serialization.json.buildJsonArray {
                add(kotlinx.serialization.json.JsonPrimitive("BX"))
                add(kotlinx.serialization.json.JsonPrimitive("BW"))
            })
            put("latitude", kotlinx.serialization.json.JsonPrimitive(30.1))
            put("longitude", kotlinx.serialization.json.JsonPrimitive(103.1))
            put("accuracy", kotlinx.serialization.json.JsonPrimitive(25))
            put("verified", kotlinx.serialization.json.JsonPrimitive(true))
        })
        add(kotlinx.serialization.json.buildJsonObject {
            put("type", kotlinx.serialization.json.JsonPrimitive("pending"))
            put("id", kotlinx.serialization.json.JsonPrimitive("BS_PENDING"))
            put("name", kotlinx.serialization.json.JsonPrimitive("BS 待配"))
            put("match", kotlinx.serialization.json.buildJsonArray {
                add(kotlinx.serialization.json.JsonPrimitive("BS"))
            })
        })
    }

    private suspend fun writeLegacyV1(dir: File, config: SignerConfig = customConfig()) =
        writeLegacyRegions(dir, config, withVersion = false)

    /**
     * 造一份 v3 文件：教室表已经有了，但还没有 confirmedRooms 这个键。
     *
     * 同样从真实落盘文件派生，只删掉 v4 新增的键并把版本改回 3。
     */
    private suspend fun writeLegacyV3(dir: File, config: SignerConfig = customConfig()) {
        using(dir) { it.saveConfig(config) }
        val file = File(dir, DataStoreStateStore.CONFIG_FILE)
        val json = Json.parseToJsonElement(file.readText()).jsonObject
        val configObj = json.getValue("config").jsonObject
        val envelope = JsonObject(
            json.toMap() +
                ("config" to JsonObject(
                    configObj.filterKeys {
                        it != "confirmedRooms" && it != "onlyClass" && it != "notifyOnResult" &&
                            it != "manualBindings"
                    },
                )) +
                ("schemaVersion" to JsonPrimitive(3)),
        )
        file.writeText(envelope.toString())
    }

    /**
     * 造一份 v4 文件：教室表与确认清单都在，只是 schemaVersion 还是 4。
     *
     * v4 教室里混着内置旧片区默认坐标和用户自己点的坐标。升上来时只清掉
     * 与四个旧片区默认点全等的条目，再按 #161 丢掉内置 15 栋与未确认项、
     * 把已确认的非内置房间转为 EXACT_NAME 手动绑定。
     */
    private suspend fun writeLegacyV4(dir: File, config: SignerConfig = customConfig()) {
        using(dir) { it.saveConfig(config) }
        val file = File(dir, DataStoreStateStore.CONFIG_FILE)
        val json = Json.parseToJsonElement(file.readText()).jsonObject
        val envelope = JsonObject(
            json.toMap() +
                ("config" to JsonObject(
                    json.getValue("config").jsonObject
                        .filterKeys { it != "onlyClass" && it != "notifyOnResult" && it != "manualBindings" },
                )) +
                ("schemaVersion" to JsonPrimitive(4)),
        )
        file.writeText(envelope.toString())
    }

    /** 造一份 v5 文件：没有 onlyClass / notifyOnResult / manualBindings，schemaVersion = 5。 */
    private suspend fun writeLegacyV5(dir: File, config: SignerConfig = customConfig()) {
        using(dir) { it.saveConfig(config) }
        val file = File(dir, DataStoreStateStore.CONFIG_FILE)
        val json = Json.parseToJsonElement(file.readText()).jsonObject
        val envelope = JsonObject(
            json.toMap() +
                ("config" to JsonObject(
                    json.getValue("config").jsonObject
                        .filterKeys { it != "onlyClass" && it != "notifyOnResult" && it != "manualBindings" },
                )) +
                ("schemaVersion" to JsonPrimitive(5)),
        )
        file.writeText(envelope.toString())
    }

    /** 造一份 v6 文件：含 onlyClass / notifyOnResult，但还没有 manualBindings，schemaVersion = 6。 */
    private suspend fun writeLegacyV6(dir: File, config: SignerConfig = customConfig()) {
        using(dir) { it.saveConfig(config) }
        val file = File(dir, DataStoreStateStore.CONFIG_FILE)
        val json = Json.parseToJsonElement(file.readText()).jsonObject
        val envelope = JsonObject(
            json.toMap() +
                ("config" to JsonObject(
                    json.getValue("config").jsonObject
                        .filterKeys { it != "manualBindings" },
                )) +
                ("schemaVersion" to JsonPrimitive(6)),
        )
        file.writeText(envelope.toString())
    }

    /** 造一份 v7 文件：字段齐全（含 manualBindings），只是 schemaVersion 还是 7。 */
    private suspend fun writeLegacyV7(dir: File, config: SignerConfig) {
        using(dir) { it.saveConfig(config) }
        val file = File(dir, DataStoreStateStore.CONFIG_FILE)
        val json = Json.parseToJsonElement(file.readText()).jsonObject
        val envelope = JsonObject(json.toMap() + ("schemaVersion" to JsonPrimitive(7)))
        file.writeText(envelope.toString())
    }

    /**
     * 迁移后的公共断言（2026-12-01 语义）：**教室表一律清空**，其它偏好逐字保留。
     *
     * v1/v2 的片区坐标与 v3 的内置表坐标都来自旧 4 片区（偏 57~327m），
     * 内置表删除后它们不再有资格充当位置；升级用户同步课表后在图上重新点。
     */
    private fun assertMigrationDropsRooms(loaded: SignerConfig, source: SignerConfig) {
        assertTrue("迁移后教室表必须为空，实际 " + loaded.rooms.map { it.jasmc }, loaded.rooms.isEmpty())
        assertTrue("迁移不该自动确认任何教室", loaded.confirmedRooms.isEmpty())
        assertEquals(source.acceptTypes, loaded.acceptTypes)
        assertEquals(source.beforeMinutes, loaded.beforeMinutes)
        assertEquals(source.afterMinutes, loaded.afterMinutes)
        assertEquals(source.pollIntervalMillis, loaded.pollIntervalMillis)
        assertEquals(source.pollJitterMillis, loaded.pollJitterMillis)
        assertEquals(source.allowFallback, loaded.allowFallback)
        // 兜底坐标（点 + 精度）是「教室都没配上」时的最后一根线，迁移不能把它丢了。
        assertEquals(source.fallback, loaded.fallback)
    }

    @Test
    fun `合法v1配置无版本字段也能干净迁移_默认关闭自动值守`() = runBlocking {
        val dir = temp.newFolder("legacy-v1")
        val config = customConfig()
        writeLegacyV1(dir, config)

        val store = open(dir)
        try {
            val loaded = store.loadConfig()
            // v1 文件里**没有** dutyEnabled 这个字段：「没写过」不能解释成「用户开过」。
            assertFalse("v1 迁移后自动值守必须默认关闭", loaded.dutyEnabled)
            assertMigrationDropsRooms(loaded, config)
        } finally {
            store.close()
        }
    }

    @Test
    fun `旧v2片区配置迁移成教室表_值守开关原样带走`() = runBlocking {
        val dir = temp.newFolder("legacy-v2-rooms")
        val config = customConfig().copy(dutyEnabled = true)
        writeLegacyRegions(dir, config, withVersion = true)

        val store = open(dir)
        try {
            val loaded = store.loadConfig()
            assertTrue("v2 里用户开过值守，升级不能把它悄悄关掉", loaded.dutyEnabled)
            assertMigrationDropsRooms(loaded, config)
            // 迁移结果必须能原样写回再读出（v3 教室表自洽）。
            // 注：本机 DataStore 落盘 rename 在 Windows 上有既有环境问题（见基线红项），
            // 所以这里只断言内存往返，不去断言磁盘字节。
            store.saveConfig(loaded)
            assertEquals(loaded, store.loadConfig())
        } finally {
            store.close()
        }
    }

    @Test
    fun `旧v3教室配置迁移到v5_教室表清空_值守开关原样带走`() = runBlocking {
        val dir = temp.newFolder("legacy-v3-confirm")
        // v3 的教室表是内置表（旧片区坐标），升级后一律清空。
        val config = customConfig().copy(dutyEnabled = true)
        writeLegacyV3(dir, config)

        val store = open(dir)
        try {
            val loaded = store.loadConfig()
            assertTrue("v3 的教室表来自内置表，必须清空", loaded.rooms.isEmpty())
            assertEquals(config.acceptTypes, loaded.acceptTypes)
            assertTrue("v3 里用户开过值守，升级不能把它悄悄关掉", loaded.dutyEnabled)
            assertTrue(loaded.confirmedRooms.isEmpty())
            // 空表 + 已知楼栋：走楼栋估算直签（#152），不再要求逐间地图确认。
            assertEquals(
                RoomVerdictSource.BUILDING_PREFIX,
                loaded.roomRegistry().verdict("BX-109", allowFallback = true).source,
            )
            store.saveConfig(loaded)
            assertEquals(loaded, store.loadConfig())
        } finally {
            store.close()
        }
    }

    /**
     * v4 -> v5/v6：**只**清掉严格命中旧片区默认坐标的条目，用户自选坐标必须原样保留。
     *
     * #129 的验收面。v4 时代教室里混着两类东西：
     *  - 内置表展开出来的 25 间，坐标是 4 个旧片区点之一（偏 57~327 m）—— 清掉；
     *  - 用户在地图上亲手点选 / 逐间确认的条目 —— 一个都不能丢。
     * 旧实现一刀切 `rooms = emptyList()`，等于把用户点过的坐标也删了（评审 P1）。
     */
    @Test
    fun `旧v4迁移清废弃片区默认坐标与内置15栋_已确认非内置地点转EXACT_NAME手动绑定`() = runBlocking {
        val dir = temp.newFolder("legacy-v4-lossless")
        fun room(name: String, lat: Double, lng: Double) = RoomRule.Configured(
            jasmc = name,
            latitude = lat,
            longitude = lng,
            accuracy = 30,
            verified = true,
        )
        val userPicked = listOf(
            // 用户在地图上点出来的两个非内置点，与 4 个旧片区默认值都不重合。
            room("体育馆", 30.568925772078593, 103.96617015586484),
            room("风雨球场", 30.5693013, 103.9685215),
        )
        val legacyDefaults = listOf(
            room("BS-217", 30.567822, 103.97127),
            room("BW-102", 30.568142, 103.969406),
            room("M-205", 30.56483, 103.96864),
            room("群言堂", 30.564713, 103.969864),
        )
        val pending = RoomRule.Pending(jasmc = "TY-101")
        val config = customConfig().copy(dutyEnabled = true).copy(
            rooms = userPicked + legacyDefaults + pending,
            confirmedRooms = setOf(
                "体育馆", "风雨球场", // 非内置已确认：迁移为 EXACT_NAME 手动绑定
                "BS-217", "M-205", // 内置楼栋与旧默认点的确认：必须一起清掉
            ),
        )
        writeLegacyV4(dir, config)

        val store = open(dir)
        try {
            val loaded = store.loadConfig()
            // #161：旧单间表与确认清单全部收口；Pending 与内置 15 栋丢弃，已确认非内置转成 EXACT_NAME。
            assertTrue("迁移后不应保留历史 rooms：" + loaded.rooms, loaded.rooms.isEmpty())
            assertTrue("迁移后不应保留历史 confirmedRooms：" + loaded.confirmedRooms, loaded.confirmedRooms.isEmpty())
            assertEquals(listOf("体育馆", "风雨球场"), loaded.manualBindings.map { it.normalizedKey }.sorted())
            assertTrue(loaded.manualBindings.all { it.kind == LocationBindingKind.EXACT_NAME })
            val keptGym = loaded.manualBindings.first { it.normalizedKey == "体育馆" }
            assertEquals("用户自选纬度必须逐位保留", 30.568925772078593, keptGym.latitude, 0.0)
            assertEquals("用户自选经度必须逐位保留", 103.96617015586484, keptGym.longitude, 0.0)
            assertTrue(loaded.roomRegistry().verdict("体育馆", allowFallback = false).canSign)
            // 非坐标类偏好逐字保留。
            assertEquals(config.acceptTypes, loaded.acceptTypes)
            assertEquals(config.pollIntervalMillis, loaded.pollIntervalMillis)
            assertEquals(config.fallback, loaded.fallback)
            assertTrue("值守开关原样带走", loaded.dutyEnabled)
            // 迁移结果必须能原样写回再读出（幂等，schemaVersion = 8）。
            store.saveConfig(loaded)
            assertEquals(loaded, store.loadConfig())
        } finally {
            store.close()
        }
    }

    @Test
    fun `红证明_v4迁移不是清空一切_偏1m的非内置已确认坐标保留而内置或精确默认点清掉`() = runBlocking {
        // 同一条迁移里放两条非内置已确认坐标，只差 1e-5 度（约 1 m）：一条算用户点选、一条算旧默认点；
        // 再加一条偏 1 m 但属于内置 15 栋的 BS-217：它仍必须被内置 15 栋清理规则丢掉。
        val dir = temp.newFolder("legacy-v4-boundary")
        val keep = RoomRule.Configured(
            jasmc = "体育馆", latitude = 30.567822 + 1e-5, longitude = 103.97127,
            accuracy = 30, verified = true,
        )
        val dropDefault = RoomRule.Configured(
            jasmc = "风雨球场", latitude = 30.567822, longitude = 103.97127,
            accuracy = 30, verified = true,
        )
        val dropBuiltin = RoomRule.Configured(
            jasmc = "BS-217", latitude = 30.567822 + 1e-5, longitude = 103.97127,
            accuracy = 30, verified = true,
        )
        val config = customConfig().copy(
            rooms = listOf(keep, dropDefault, dropBuiltin),
            confirmedRooms = setOf("体育馆", "风雨球场", "BS-217"),
        )
        writeLegacyV4(dir, config)

        val store = open(dir)
        try {
            val loaded = store.loadConfig()
            assertEquals(
                "偏 1 m 的非内置已确认坐标保留为 EXACT_NAME，精确命中默认点及内置 15 栋均清掉",
                listOf("体育馆"),
                loaded.manualBindings.map { it.normalizedKey },
            )
            assertTrue(loaded.rooms.isEmpty())
            assertTrue(loaded.confirmedRooms.isEmpty())
        } finally {
            store.close()
        }
    }

    @Test
    fun `坏掉的v4文件必须显式抛错_不许静默重置成空教室`() = runBlocking {
        val dir = temp.newFolder("legacy-v4-corrupt")
        writeLegacyV4(dir, customConfig())
        val file = File(dir, DataStoreStateStore.CONFIG_FILE)
        file.writeText("{ \"schemaVersion\": 4, \"config\": { 😵 }")

        val store = open(dir)
        try {
            assertCorrupt("损坏的 v4") { store.loadConfig() }
        } finally {
            store.close()
        }
    }

    @Test
    fun `红证明_截断的v1文件必须抛CorruptionException`() = runBlocking {
        val dir = temp.newFolder("legacy-v1-truncated")
        writeLegacyV1(dir)
        val file = File(dir, DataStoreStateStore.CONFIG_FILE)
        // 去掉一个严格字段（allowFallback）：等价于一个写坏/截断的 v1 文件，
        // 因为 SignerConfigDto 所有字段都没有默认值，必须当场炸。
        val raw = file.readText()
        // 逐字截断到一半：JSON 已经不完整，必须在解析阶段就炸，不能退化成默认值。
        file.writeText(raw.substring(0, raw.length / 2))

        val store = open(dir)
        try {
            assertCorrupt("截断的 v1") { store.loadConfig() }
        } finally {
            store.close()
        }

        // 另一半红证明：JSON 完整但缺一个严格字段（等价于字段被截断）。
        val dir2 = temp.newFolder("legacy-v1-missing-field")
        writeLegacyV1(dir2)
        val file2 = File(dir2, DataStoreStateStore.CONFIG_FILE)
        val json = kotlinx.serialization.json.Json.parseToJsonElement(file2.readText()).jsonObject
        val configObj = json.getValue("config").jsonObject
        val trimmedConfig = kotlinx.serialization.json.JsonObject(configObj.filterKeys { it != "allowFallback" })
        val broken = kotlinx.serialization.json.JsonObject(json.toMap() + ("config" to trimmedConfig))
        file2.writeText(broken.toString())
        val store2 = open(dir2)
        try {
            assertCorrupt("v1 严格字段缺失") { store2.loadConfig() }
        } finally {
            store2.close()
        }
    }

    @Test
    fun `红证明_v2缺dutyEnabled必须抛CorruptionException`() = runBlocking {
        val dir = temp.newFolder("v2-missing-duty")
        using(dir) { it.saveConfig(customConfig()) }
        val file = File(dir, DataStoreStateStore.CONFIG_FILE)
        val json = kotlinx.serialization.json.Json.parseToJsonElement(file.readText()).jsonObject
        val broken = kotlinx.serialization.json.JsonObject(
            json.filterKeys { it != "dutyEnabled" },
        )
        // 保留 schemaVersion=2，故意删掉 dutyEnabled：严格解码必须炸。
        file.writeText(broken.toString())

        val store = open(dir)
        try {
            assertCorrupt("v2 缺 dutyEnabled") { store.loadConfig() }
        } finally {
            store.close()
        }
    }

    @Test
    fun `loadLatestSnapshot忽略日期_但loadDailySchedule仍按日期精确过滤`() = runBlocking {
        val dir = temp.newFolder("latest-snapshot")
        val day = LocalDate.of(2026, 11, 26)
        val snapshot = snapshotOf(day)
        using(dir) { it.saveDailySchedule(snapshot) }

        val reopened = open(dir)
        try {
            assertEquals(snapshot, reopened.loadLatestSnapshot())
            assertNull(reopened.loadDailySchedule(day.plusDays(1)))
            assertEquals(snapshot, reopened.loadDailySchedule(day))
        } finally {
            reopened.close()
        }
    }

    // ---------------------------------------------------------------------
    // 排期快照存在性
    // ---------------------------------------------------------------------

    @Test
    fun `写入快照后跨重启仍可按当天取回同一份内容`() = runBlocking {
        val dir = temp.newFolder("snapshot-detail")
        val day = LocalDate.of(2026, 11, 26)
        using(dir) { it.saveDailySchedule(snapshotOf(day)) }

        val reopened = open(dir)
        try {
            val loaded = reopened.loadDailySchedule(day)
            assertNotNull(loaded)
            requireNotNull(loaded)
            assertEquals("2026-2027-1", loaded.term)
            assertEquals(13, loaded.week)
            assertEquals(1, loaded.todayCourses.size)
            assertEquals("BS-241", loaded.todayCourses.single().jasmc)
            assertEquals(1, loaded.spans.size)
            assertEquals("BS", loaded.spans.single().courses.single().room)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `scopeJob_join 抢先返回而 StorageConnection_close 尚在收尾时_store_close 仍必须等到连接关闭`() {
        val dir = temp.newFolder("close-completion-barrier")
        val day = LocalDate.of(2026, 11, 26)
        val writeEntered = CountDownLatch(1)
        val allowWriteExit = CountDownLatch(1)
        val closeEntered = CountDownLatch(1)
        val allowCloseFinish = CountDownLatch(1)
        val storageProvider = object : StorageProvider {
            override fun <T : Any> create(serializer: Serializer<T>, produceFile: () -> File): Storage<T> {
                val base = FileStorageProvider.create(serializer, produceFile)
                return object : Storage<T> {
                    override fun createConnection(): StorageConnection<T> {
                        val delegate = base.createConnection()
                        return object : StorageConnection<T> by delegate {
                            override suspend fun writeScope(block: suspend WriteScope<T>.() -> Unit) {
                                delegate.writeScope {
                                    writeEntered.countDown()
                                    assertTrue(allowWriteExit.await(5, TimeUnit.SECONDS))
                                    block()
                                }
                            }

                            override fun close() {
                                closeEntered.countDown()
                                assertTrue(allowCloseFinish.await(5, TimeUnit.SECONDS))
                                delegate.close()
                            }
                        }
                    }
                }
            }
        }

        val store = DataStoreStateStore(dir, FakeCredentials(), cst, storageProvider)
        val writerDone = CountDownLatch(1)
        val writerThread = Thread {
            try {
                runBlocking {
                    runCatching { store.markActivitySigned(recordOf("act-race", day)) }
                }
            } finally {
                writerDone.countDown()
            }
        }
        writerThread.start()
        assertTrue("writeScope 应在 5s 内进入", writeEntered.await(5, TimeUnit.SECONDS))

        // 第一个 close 发起 cancel() 并在 join() 等待；随后放行 writeScope，
        // 使 Dispatchers.IO 在 finalizeFinishingState CAS _state 为完成态后进入 connection.close() 并暂停。
        val firstCloseDone = CountDownLatch(1)
        val firstCloseThread = Thread {
            try {
                store.close()
            } finally {
                firstCloseDone.countDown()
            }
        }
        firstCloseThread.start()
        Thread.sleep(30)
        allowWriteExit.countDown()
        assertTrue("worker 线程应在 5s 内进入 connection.close()", closeEntered.await(5, TimeUnit.SECONDS))

        // 此时 scopeJob 已是终态 (!is Incomplete)，纯 scopeJob.join() 会立即返回；
        // store.close() 必须继续卡在连接关闭屏障上，直到 delegate.close() 释放 activeFiles。
        val secondCloseReturnedEarly = AtomicBoolean(false)
        val secondCloseThread = Thread {
            store.close()
            secondCloseReturnedEarly.set(true)
        }
        secondCloseThread.start()
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (System.nanoTime() < deadlineNanos &&
            secondCloseThread.isAlive &&
            secondCloseThread.state != Thread.State.WAITING
        ) {
            Thread.sleep(5)
        }
        Thread.sleep(30)
        val returnedEarlyBeforeDelegateClose = secondCloseReturnedEarly.get()
        allowCloseFinish.countDown()

        assertTrue(firstCloseDone.await(5, TimeUnit.SECONDS))
        assertTrue(writerDone.await(5, TimeUnit.SECONDS))
        secondCloseThread.join(5_000)
        assertFalse("store.close() 在 StorageConnection.close() 完成前绝不能抢先返回", returnedEarlyBeforeDelegateClose)

        runBlocking {
            val reopened = open(dir)
            try {
                // 若前面抢跑返回，这里会直接抛 FileStorage.kt:52 IllegalStateException
                reopened.isActivitySigned("act-race")
            } finally {
                reopened.close()
            }
        }
    }

    @Test
    fun `高频 close 后立即同目录重开不触发 DataStore 多实例竞争`() = runBlocking {
        val threadCount = 16
        val pool = java.util.concurrent.Executors.newFixedThreadPool(threadCount)
        try {
            val dirs = (0 until threadCount).map { temp.newFolder("close-reopen-race-$it") }
            val day = LocalDate.of(2026, 11, 26)
            val futures = dirs.mapIndexed { w, dir ->
                pool.submit(java.util.concurrent.Callable {
                    runBlocking {
                        repeat(100) { idx ->
                            using(dir) { store ->
                                store.markActivitySigned(recordOf("act-$w-$idx", day))
                            }
                        }
                        using(dir) { store ->
                            assertTrue(store.isActivitySigned("act-$w-0"))
                            assertTrue(store.isActivitySigned("act-$w-99"))
                        }
                    }
                })
            }
            futures.forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `运行时账本跨重启往返_阻塞项与心跳原样保留且文本已脱敏`() = runBlocking {
        val dir = temp.newFolder("runtime-roundtrip")
        val day = LocalDate.of(2026, 11, 26)
        val nowMillis = day.atTime(8, 30).atZone(cst).toInstant().toEpochMilli()
        val dirty = "服务端原文 {\"data\":{\"xm\":\"测试丁同学\"}}"
        using(dir) { store ->
            store.updateDutyRuntime { ledger ->
                ledger.copy(
                    sync = ledger.sync.copy(
                        lastSyncEpochMillis = nowMillis,
                        lastSyncDate = day.toString(),
                        lastAutoSyncAttemptEpochMillis = nowMillis,
                        syncInProgress = false,
                        lastSyncFailure = SyncFailure(
                            healthState = "api_error",
                            sessionLossReason = null,
                            detail = dirty,
                            atEpochMillis = nowMillis,
                        ),
                    ),
                    alarmSync = ledger.alarmSync.copy(
                        scheduledDate = day.toString(),
                        scheduledAtEpochMillis = nowMillis,
                        morningSyncAtMillis = nowMillis,
                        morningSyncScheduled = true,
                        exactAlarmGranted = false,
                        failedWindowAlarms = 1,
                        plannedWindows = listOf(
                            PlannedWindowRecord(
                                wakeAtIso = day.atTime(7, 45).toString(),
                                stopAtIso = day.atTime(9, 45).toString(),
                                triggerAtMillis = nowMillis,
                                courseNames = listOf("线性代数Ⅰ"),
                                spanKey = "2026-11-26T07:45:00~2026-11-26T09:45:00",
                            ),
                        ),
                    ),
                ).withBlocker(
                    dutyBlocker(
                        kind = DutyBlockerKind.SESSION_EXPIRED,
                        detail = dirty,
                        atEpochMillis = nowMillis,
                        snapshotDate = day.toString(),
                        sessionLossReason = "cred_rejected",
                    ),
                ).copy(
                    windowRuntime = WindowRuntimeState(
                        pollingActive = true,
                        plannedSpanKey = "2026-11-26T07:45:00~2026-11-26T09:45:00",
                        windowStartedAtIso = day.atTime(7, 45).toString(),
                        windowStopAtIso = day.atTime(9, 45).toString(),
                        currentCourseName = "线性代数Ⅰ",
                        currentRoomName = "BS",
                        lastPollAtText = "08:31:05",
                        lastHealthWire = "ok",
                        signedCountInWindow = 2,
                        lastHeartbeatEpochMillis = nowMillis,
                        lastServerSignStatus = "NOT_IN_TIME",
                        activityEndsAtEpochMillis = nowMillis + 540_000L,
                    ),
                )
            }
        }

        val reopened = open(dir)
        try {
            val ledger = reopened.loadDutyRuntime()
            assertEquals(nowMillis, ledger.sync.lastSyncEpochMillis)
            assertEquals(day.toString(), ledger.sync.lastSyncDate)
            assertEquals("api_error", ledger.sync.lastSyncFailure?.healthState)
            // 落盘与读回两侧都过脱敏：姓名不许出现在任何一条记录里。
            val failureDetail = ledger.sync.lastSyncFailure?.detail.orEmpty()
            assertFalse("账本泄露了姓名：$failureDetail", failureDetail.contains("测试丁同学"))
            assertTrue("应保留占位符以证明打码发生过", failureDetail.contains(RedactedSummary.NAME_PLACEHOLDER))
            val blocker = ledger.blocker(DutyBlockerKind.SESSION_EXPIRED)
            assertNotNull(blocker)
            assertEquals("cred_rejected", blocker?.sessionLossReason)
            assertFalse("阻塞项详情泄露了姓名", blocker?.detail.orEmpty().contains("测试丁同学"))
            // 精确闹钟未授予时排程不能自称成功（红证明见 ScheduleAlarmPlannerTest）。
            assertFalse(ledger.alarmSync.exactAlarmGranted)
            assertEquals(1, ledger.alarmSync.failedWindowAlarms)
            assertEquals(1, ledger.alarmSync.plannedWindows.size)
            assertEquals(listOf("线性代数Ⅰ"), ledger.alarmSync.plannedWindows.single().courseNames)
            assertTrue(ledger.windowRuntime.pollingActive)
            assertEquals(2, ledger.windowRuntime.signedCountInWindow)
            assertEquals("ok", ledger.windowRuntime.lastHealthWire)
            assertEquals(nowMillis, ledger.windowRuntime.lastHeartbeatEpochMillis)
            // #296：服务端可签状态与活动到期时刻必须原样往返。
            assertEquals("NOT_IN_TIME", ledger.windowRuntime.lastServerSignStatus)
            assertEquals(nowMillis + 540_000L, ledger.windowRuntime.activityEndsAtEpochMillis)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `onWindowStep 的 null 事实必须覆盖上一轮_不能沿用旧值`() = runBlocking {
        // #296：没有活动的轮次必须把账本写回 null，否则首页会拿上一轮的状态冒充。
        val dir = temp.newFolder("runtime-step-clears-facts")
        val day = LocalDate.of(2026, 11, 26)
        val nowMillis = day.atTime(8, 31).atZone(cst).toInstant().toEpochMilli()
        using(dir) { store ->
            store.updateDutyRuntime { ledger ->
                ledger.copy(
                    windowRuntime = WindowRuntimeState(
                        pollingActive = true,
                        windowStartedAtIso = day.atTime(8, 0).toString(),
                        windowStopAtIso = day.atTime(9, 45).toString(),
                        currentCourseName = "线性代数Ⅰ",
                        lastHeartbeatEpochMillis = nowMillis,
                        lastServerSignStatus = "NOT_IN_TIME",
                        activityEndsAtEpochMillis = nowMillis + 540_000L,
                    ),
                )
            }

            RuntimeLedgerRecorder.onWindowStep(
                store = store,
                nowEpochMillis = nowMillis + 8_000L,
                courseName = null,
                roomName = null,
                healthWire = "ok",
                signedCountInWindow = 0,
            )

            val ledger = store.loadDutyRuntime()
            assertNull("没活动的轮次必须清掉服务端状态", ledger.windowRuntime.lastServerSignStatus)
            assertNull("没活动的轮次必须清掉活动到期时刻", ledger.windowRuntime.activityEndsAtEpochMillis)
        }
    }

    @Test
    fun `运行时账本损坏时抛 CorruptionException_不影响配置与去重`() = runBlocking {
        val dir = temp.newFolder("corrupt-runtime")
        val day = LocalDate.of(2026, 11, 26)
        val config = customConfig()
        using(dir) { store ->
            store.saveConfig(config)
            store.markActivitySigned(recordOf("act-1", day))
            store.updateDutyRuntime { it }
        }

        File(dir, DataStoreStateStore.RUNTIME_FILE).writeText("{ 这不是 JSON")
        val store = open(dir)
        try {
            assertCorrupt("loadDutyRuntime") { store.loadDutyRuntime() }
            assertCorrupt("updateDutyRuntime") { store.updateDutyRuntime { it } }
            // 第四个物理文件的意义：账本坏掉不许连带把安全关键的两份状态一起废掉。
            assertEquals(config, store.loadConfig())
            assertTrue(store.isActivitySigned("act-1"))
        } finally {
            store.close()
        }
    }

    // ---------------------------------------------------------------------
    // 阻塞项清除：只在真实的修复信号发生时（#91 / P3）
    // ---------------------------------------------------------------------

    private suspend fun storeWithBlocker(
        dir: File,
        kind: DutyBlockerKind,
        reason: String? = null,
        extra: List<DutyBlockerKind> = emptyList(),
    ): DataStoreStateStore {
        val store = open(dir)
        store.updateDutyRuntime { ledger ->
            var next = ledger.withBlocker(
                dutyBlocker(
                    kind = kind,
                    detail = "测试用详情",
                    atEpochMillis = 1_000L,
                    snapshotDate = "2026-11-30",
                    sessionLossReason = reason,
                ),
            )
            extra.forEach { next = next.withBlocker(dutyBlocker(it, "无关阻塞", 2_000L)) }
            next
        }
        return store
    }

    @Test
    fun `保存凭据会清掉按原因可解的会话阻塞_但不动无关阻塞`() = runBlocking {
        for (reason in listOf("no_credential", "auto_relogin_off", "credential_corrupt", "cred_rejected")) {
            val dir = temp.newFolder("cred-clear-" + reason)
            val store = storeWithBlocker(
                dir, DutyBlockerKind.SESSION_EXPIRED, reason,
                extra = listOf(DutyBlockerKind.CORRUPT_STATE, DutyBlockerKind.EXACT_ALARM_DENIED),
            )
            try {
                RuntimeLedgerRecorder.onCredentialsSaved(store)
                val ledger = store.loadDutyRuntime()
                assertFalse(
                    "保存新凭据后「" + reason + "」这条会话阻塞必须消失（前置条件已解决）",
                    ledger.hasBlocker(DutyBlockerKind.SESSION_EXPIRED),
                )
                // 反向边界：与保存凭据没有因果关系的阻塞项绝不能被顺手抹掉。
                assertTrue(ledger.hasBlocker(DutyBlockerKind.CORRUPT_STATE))
                assertTrue(ledger.hasBlocker(DutyBlockerKind.EXACT_ALARM_DENIED))
            } finally {
                store.close()
            }
        }
    }

    @Test
    fun `保存凭据不动瞬时原因的会话阻塞_也不编造成功`() = runBlocking {
        val dir = temp.newFolder("cred-clear-transient")
        val store = storeWithBlocker(dir, DutyBlockerKind.SESSION_EXPIRED, "transient")
        try {
            RuntimeLedgerRecorder.onCredentialsSaved(store)
            // 红证明：transient / cookie_residual 这类不是「没凭据」造成的，保存凭据
            // 不该把它们清掉 —— 清了会让界面先说「已恢复」、下一轮同步立刻又失败。
            assertTrue(store.loadDutyRuntime().hasBlocker(DutyBlockerKind.SESSION_EXPIRED))
        } finally {
            store.close()
        }
    }

    @Test
    fun `保存凭据不动同步失败_也不清无关阻塞`() = runBlocking {
        // 红证明：CAS 拒绝现在落成 SESSION_EXPIRED + cred_rejected（上面的用例覆盖），
        // 而「同步失败」与凭据毫无因果关系 —— 保存凭据顺手清掉它，界面会先说好了、
        // 下一次同步立刻又失败。
        val dir = temp.newFolder("cred-clear-rejected")
        val store = storeWithBlocker(
            dir, DutyBlockerKind.SESSION_EXPIRED, "cred_rejected",
            extra = listOf(DutyBlockerKind.SYNC_FAILED),
        )
        try {
            RuntimeLedgerRecorder.onCredentialsSaved(store)
            val ledger = store.loadDutyRuntime()
            assertFalse(ledger.hasBlocker(DutyBlockerKind.SESSION_EXPIRED))
            assertTrue("同步失败是另一件事，不该被保存凭据顺手清掉", ledger.hasBlocker(DutyBlockerKind.SYNC_FAILED))
        } finally {
            store.close()
        }
    }

    @Test
    fun `打开自动重登只清auto_relogin_off这一种会话阻塞`() = runBlocking {
        val resolvedDir = temp.newFolder("auto-relogin-on")
        val resolved = storeWithBlocker(resolvedDir, DutyBlockerKind.SESSION_EXPIRED, "auto_relogin_off")
        try {
            RuntimeLedgerRecorder.onAutoReloginEnabled(resolved)
            assertFalse(resolved.loadDutyRuntime().hasBlocker(DutyBlockerKind.SESSION_EXPIRED))
        } finally {
            resolved.close()
        }
        // 红证明：光打开开关不能解除「根本没存凭据」与「凭据被拒」。
        for (reason in listOf("no_credential", "cred_rejected", "credential_corrupt")) {
            val dir = temp.newFolder("auto-relogin-stay-" + reason)
            val store = storeWithBlocker(dir, DutyBlockerKind.SESSION_EXPIRED, reason)
            try {
                RuntimeLedgerRecorder.onAutoReloginEnabled(store)
                assertTrue(
                    reason + " 不该被「打开自动重登」清掉",
                    store.loadDutyRuntime().hasBlocker(DutyBlockerKind.SESSION_EXPIRED),
                )
            } finally {
                store.close()
            }
        }
    }

    @Test
    fun `老账本里已删除的cred_rejected阻塞项读回为会话失效_而不是损坏`() {
        // #91 / D4：CRED_REJECTED 这个枚举已删（它从来没有写入点）。老账本里如果还留着
        // 这条 wire，读回来必须是等价降级 —— 当成损坏会让用户被迫清数据，代价远大于
        // 「这条阻塞项现在显示成会话失效」。
        assertEquals(
            DutyBlockerKind.SESSION_EXPIRED,
            DutyBlockerKind.requireWire("cred_rejected"),
        )
        // 红证明：真正未知的 wire 仍然必须抛，不许兜底成某一种（CODING_STANDARDS §3）。
        try {
            DutyBlockerKind.requireWire("no_such_blocker")
            fail("未知 wire 必须抛，而不是静默降级")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("no_such_blocker"))
        }
        // 其余 wire 原样往返。
        for (kind in DutyBlockerKind.entries) {
            assertEquals(kind, DutyBlockerKind.requireWire(kind.wire))
        }
    }

    @Test
    fun `运行时账本缺文件走冷启动初值_而不是损坏`() = runBlocking {
        val dir = temp.newFolder("runtime-cold")
        val store = open(dir)
        try {
            val ledger = store.loadDutyRuntime()
            assertEquals(DutyRuntimeLedger.coldStart(), ledger)
            assertTrue(ledger.blockers.isEmpty())
            assertFalse(ledger.windowRuntime.pollingActive)
            // 冷启动账本必须能被正常读取，且进程内推送同步拿到同一份。
            assertEquals(ledger, store.syncDutyRuntimeNotifier())
            assertEquals(ledger, store.dutyRuntimeLive.value)
        } finally {
            store.close()
        }
    }

    @Test
    fun `写入账本会同步推送进程内 StateFlow`() = runBlocking {
        val dir = temp.newFolder("runtime-notify")
        val notifier = DutyRuntimeNotifier()
        val store = DataStoreStateStore(dir, FakeCredentials(), cst, FileStorageProvider, notifier)
        try {
            assertEquals(DutyRuntimeLedger.coldStart(), notifier.ledger.value)
            val updated = store.updateDutyRuntime { ledger ->
                ledger.copy(sync = ledger.sync.copy(syncInProgress = true))
            }
            assertTrue(updated.sync.syncInProgress)
            assertTrue("写入必须同时推给进程内订阅者，否则界面要轮询", notifier.ledger.value.sync.syncInProgress)
        } finally {
            store.close()
        }
    }

    @Test
    fun `老账本没有 spanKey 与 plannedSpanKey 时仍能读回_读出为 null`() = runBlocking {
        // #151：0.1.2 及以前写下的 signer-runtime.json 没有这两个键。
        // 它们必须有默认值 —— 否则升级用户的账本会被判成「损坏」，一升级就丢全部运行时事实。
        val dir = temp.newFolder("runtime-legacy-span-key")
        val day = LocalDate.of(2026, 11, 26)
        val nowMillis = day.atTime(8, 30).atZone(cst).toInstant().toEpochMilli()
        using(dir) { store ->
            store.updateDutyRuntime { ledger ->
                ledger.copy(
                    alarmSync = ledger.alarmSync.copy(
                        scheduledDate = day.toString(),
                        scheduledAtEpochMillis = nowMillis,
                        morningSyncScheduled = true,
                        exactAlarmGranted = true,
                        plannedWindows = listOf(
                            PlannedWindowRecord(
                                wakeAtIso = day.atTime(7, 45).toString(),
                                stopAtIso = day.atTime(9, 45).toString(),
                                triggerAtMillis = nowMillis,
                                courseNames = listOf("线性代数Ⅰ"),
                                spanKey = "2026-11-26T07:45:00~2026-11-26T09:45:00",
                            ),
                        ),
                    ),
                    windowRuntime = WindowRuntimeState(
                        pollingActive = true,
                        plannedSpanKey = "2026-11-26T07:45:00~2026-11-26T09:45:00",
                        windowStartedAtIso = day.atTime(8, 0).toString(),
                        windowStopAtIso = day.atTime(9, 45).toString(),
                        currentCourseName = "线性代数Ⅰ",
                        lastHeartbeatEpochMillis = nowMillis,
                        lastServerSignStatus = "IS_ALLOW",
                        activityEndsAtEpochMillis = nowMillis + 300_000L,
                    ),
                )
            }
        }
        // 把两个新键从落盘文件里删掉，模拟老版本写下的账本。
        val file = File(dir, DataStoreStateStore.RUNTIME_FILE)
        // 结构化摘键：直接做字符串替换会留下悬空逗号，#151 要测的是「缺键可读」，不是「坏文件可读」。
        fun strip(element: kotlinx.serialization.json.JsonElement): kotlinx.serialization.json.JsonElement =
            when (element) {
                is kotlinx.serialization.json.JsonObject -> kotlinx.serialization.json.JsonObject(
                    element.mapValues { (_, value) -> strip(value) }
                        .filterKeys {
                            it != "plannedSpanKey" && it != "spanKey" &&
                                it != "lastServerSignStatus" && it != "activityEndsAtEpochMillis"
                        },
                )
                is kotlinx.serialization.json.JsonArray ->
                    kotlinx.serialization.json.JsonArray(element.map { strip(it) })
                else -> element
            }
        val legacy = strip(
            kotlinx.serialization.json.Json.parseToJsonElement(file.readText()),
        ).toString()
        assertFalse("坏样本没构造出来：plannedSpanKey 还留在文件里", legacy.contains("plannedSpanKey"))
        assertFalse("坏样本没构造出来：spanKey 还留在文件里", legacy.contains("spanKey"))
        assertFalse("坏样本没构造出来：lastServerSignStatus 还留在文件里", legacy.contains("lastServerSignStatus"))
        assertFalse("坏样本没构造出来：activityEndsAtEpochMillis 还留在文件里", legacy.contains("activityEndsAtEpochMillis"))
        file.writeText(legacy)

        val reopened = open(dir)
        try {
            val ledger = reopened.loadDutyRuntime()
            assertTrue(ledger.windowRuntime.pollingActive)
            assertNull("老账本没有 plannedSpanKey，必须读出 null 而不是损坏", ledger.windowRuntime.plannedSpanKey)
            assertNull("老账本没有服务端状态，必须读出 null（回退本地推算）", ledger.windowRuntime.lastServerSignStatus)
            assertNull("老账本没有活动到期时刻，必须读出 null", ledger.windowRuntime.activityEndsAtEpochMillis)
            assertEquals(
                "实际启动时刻仍必须原样读回（它才是排障用的那一栏）",
                day.atTime(8, 0).toString(),
                ledger.windowRuntime.windowStartedAtIso,
            )
            assertEquals(1, ledger.alarmSync.plannedWindows.size)
            assertNull(ledger.alarmSync.plannedWindows.single().spanKey)
        } finally {
            reopened.close()
        }
    }

    // ---------------------------------------------------------------------
    // #161：manualBindings 真实磁盘往返、签到闭环与 v6 -> v7 迁移
    // ---------------------------------------------------------------------

    private class FakeSignerTransport : PageTransport {
        val responses = mutableMapOf<String, MutableList<RawProbeResponse>>()
        val calls = mutableListOf<Triple<String, String, String?>>()

        fun respondOk(path: String, body: String) {
            // 替换而不是追加：同一窗口里会重复读取，下一节课必须看到新的活动。
            responses[path] = mutableListOf(
                RawProbeResponse(200, Json.parseToJsonElement(body) as JsonObject),
            )
        }

        fun respondSigning(activityId: String) {
            respondOk(
                PATH_CURRENT_LESSON,
                """{"code":200,"data":{"activityList":[{"activityId":"$activityId","isEnd":false}]}}""",
            )
            respondOk(PATH_QUERY_SIGNIN_DETAIL, """{"code":200,"data":{"signStatus":0}}""")
            respondOk(PATH_SIGNIN_DETAIL, """{"code":200,"data":{"signinType":"GENERAL","leftSeconds":600}}""")
            respondOk(PATH_SIGN, """{"code":200}""")
        }

        override suspend fun fetch(path: String, method: String, bodyJson: String?): RawProbeResponse {
            calls.add(Triple(path, method, bodyJson))
            val queue = responses.entries
                .filter { (key, _) -> path == key || path.startsWith(key) }
                .maxByOrNull { (key, _) -> key.length }
                ?.value
                ?: return RawProbeResponse(404, null, raw = "no fixture for " + path)
            return if (queue.size > 1) queue.removeAt(0) else queue.first()
        }

        override suspend fun reloadJwcIndex(): Boolean = true
        override suspend fun clearAuthSessionPreservingRushi(): CookieClearOutcome = CookieClearOutcome.Clean
        override suspend fun attemptSingleCasRenewLogin(username: String, password: String): ReloginResult =
            ReloginResult.success()

        fun signBodies(): List<JsonObject> = calls
            .filter { it.first.startsWith(PATH_SIGN) }
            .mapNotNull { call -> call.third?.let { Json.parseToJsonElement(it) as? JsonObject } }
    }

    private class FixedTestClock(
        private var current: LocalDateTime = LocalDateTime.of(2026, 11, 26, 8, 40),
    ) : Clock {
        private val offset = ZoneOffset.ofHours(8)
        fun set(local: LocalDateTime) {
            current = local
        }

        override fun nowEpochMillis(): Long = current.atZone(offset).toInstant().toEpochMilli()
        override fun currentLocalDateTime(): LocalDateTime = current
    }

    private class NoopTestNotifier : Notifier {
        override fun updateForegroundStatus(courseName: String, roomName: String?, lastPollAt: String) = Unit
        override fun clearForegroundStatus() = Unit
        override fun postScheduleSummary(title: String, body: String, silent: Boolean) = Unit
        override fun postHighPriorityAlert(kind: AlertKind, title: String, body: String, deepLink: DeepLinkTarget?) = Unit
    }

    private fun setupOrchestratorSchedule(transport: FakeSignerTransport, scheduleJson: String) {
        transport.respondOk(PATH_USER_INFO, """{"code":200,"data":{"xm":"测试同学","xh":"202400000001"}}""")
        transport.respondOk(PATH_SCHOOL_TIME, """{"code":200,"data":{"todayWeekNum":13,"xnxqdm":"2026-2027-1"}}""")
        transport.respondOk(PATH_QUERY_SCHEDULE, scheduleJson)
        transport.respondOk(PATH_QUERY_COURSE_INFO, """{"code":200,"data":[]}""")
    }

    /**
     * 编排器实际请求的教务路径。端点表在 core-signer 里是 internal，app 测试不能引用，
     * 这里只重复路径字符串，用来给假传输层对上请求。
     */
    private companion object {
        const val PATH_USER_INFO = "/jwmobile/biz/user/info"
        const val PATH_SCHOOL_TIME = "schedule/school/time"
        const val PATH_QUERY_SCHEDULE = "schedule/querySchedule"
        const val PATH_QUERY_COURSE_INFO = "schedule/queryCourseInfo"
        const val PATH_CURRENT_LESSON = "lesson/queryCurrentLesson"
        const val PATH_SIGNIN_DETAIL = "signin/detail"
        const val PATH_QUERY_SIGNIN_DETAIL = "signin/querySigninDetail"
        const val PATH_SIGN = "signin/sign"
    }

    @Test
    fun `手动绑定保存后关闭重开仍保留_能覆盖且可由编排器按绑定坐标直签`() = runBlocking {
        val dir = temp.newFolder("manual-binding-roundtrip")
        val gymWgs = CampusMap.coordsOf(CampusMap.points.first { it.name == "体育馆" })
        val fieldWgs = CampusMap.coordsOf(CampusMap.points.first { it.name == "风雨球场" })

        var cfg = SignerConfig.builtIn().copy(dutyEnabled = true, allowFallback = false)
        cfg = (applyPickedRoomPoint(cfg, "TY-101", 30.5691, 103.9615, accuracy = 30, buildingName = "博才楼") as ValidationOutcome.Valid).value
        cfg = (applyPickedRoomPoint(cfg, "体育馆", gymWgs.latitude, gymWgs.longitude, accuracy = 25) as ValidationOutcome.Valid).value
        cfg = (applyPickedRoomPoint(cfg, "ASLX1109", 30.5684, 103.9708, accuracy = 20) as ValidationOutcome.Valid).value
        // 再选 TY-203 覆盖 TY 前缀规则；不应产生重复条目。
        cfg = (applyPickedRoomPoint(cfg, "TY-203", fieldWgs.latitude, fieldWgs.longitude, accuracy = 18) as ValidationOutcome.Valid).value

        using(dir) { it.saveConfig(cfg) }

        val rawJson = Json.parseToJsonElement(File(dir, DataStoreStateStore.CONFIG_FILE).readText()).jsonObject
        assertEquals(8, rawJson.getValue("schemaVersion").toString().toInt())
        assertEquals(3, rawJson.getValue("config").jsonObject.getValue("manualBindings").jsonArray.size)

        val reopened = open(dir)
        try {
            val loaded = reopened.loadConfig()
            assertEquals(3, loaded.manualBindings.size)
            assertEquals(
                listOf(LocationBindingKind.PREFIX to "TY", LocationBindingKind.EXACT_NAME to "体育馆", LocationBindingKind.EXACT_NAME to "ASLX1109"),
                loaded.manualBindings.map { it.kind to it.normalizedKey },
            )
            val tyBinding = loaded.manualBindings.first { it.normalizedKey == "TY" }
            assertEquals("风雨球场", tyBinding.buildingName)
            assertEquals(fieldWgs.latitude, tyBinding.latitude, 0.0)
            assertEquals(fieldWgs.longitude, tyBinding.longitude, 0.0)
            assertEquals(18, tyBinding.accuracy)
            assertFalse(tyBinding.verified)

            val gymBinding = loaded.manualBindings.first { it.normalizedKey == "体育馆" }
            assertEquals("体育馆", gymBinding.buildingName)

            // 判定校验：TY-101 / TY-203 / 体育馆 / ASLX1109 放行，ASLX1108 仍未匹配。
            val registry = loaded.roomRegistry()
            assertEquals(RoomVerdictSource.MANUAL_BINDING, registry.verdict("TY-101", allowFallback = false).source)
            assertEquals(RoomVerdictSource.MANUAL_BINDING, registry.verdict("TY 305", allowFallback = false).source)
            assertEquals(RoomVerdictSource.UNMATCHED, registry.verdict("ASLX1108", allowFallback = false).source)

            // 闭环：用重开后的 DataStoreStateStore 跑 AttendanceOrchestrator 实签模拟。
            val transport = FakeSignerTransport()
            setupOrchestratorSchedule(
                transport,
                """{"code":200,"data":{"theorySchedule":[
                    {"kcm":"新楼实验","kbid":"KB-TY","jxbid":"JXB-TY","kssj":"08:30","jssj":"10:05","jasmc":"TY-203","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"},
                    {"kcm":"体育课","kbid":"KB-GYM","jxbid":"JXB-GYM","kssj":"10:25","jssj":"12:00","jasmc":"体育馆","skxq":4,"ksjc":"3","jsjc":"4","zcmc":"1-16周"},
                    {"kcm":"代码课","kbid":"KB-A9","jxbid":"JXB-A9","kssj":"14:00","jssj":"15:35","jasmc":"ASLX1109","skxq":4,"ksjc":"5","jsjc":"6","zcmc":"1-16周"},
                    {"kcm":"未绑课","kbid":"KB-A8","jxbid":"JXB-A8","kssj":"16:00","jssj":"17:35","jasmc":"ASLX1108","skxq":4,"ksjc":"7","jsjc":"8","zcmc":"1-16周"}
                ],"changeSchedule":[]}}""",
            )
            val clock = FixedTestClock(LocalDateTime.of(2026, 11, 26, 8, 40))
            val orchestrator = AttendanceOrchestrator(transport, clock, reopened, NoopTestNotifier())
            assertTrue(orchestrator.morningSync() is MorningSyncOutcome.Success)

            transport.respondSigning("act_ty203")
            assertTrue(orchestrator.beginWindow(13, emptyList()).step() is DutyStep.Signed)

            clock.set(LocalDateTime.of(2026, 11, 26, 10, 35))
            transport.respondSigning("act_gym")
            assertTrue(orchestrator.beginWindow(13, emptyList()).step() is DutyStep.Signed)

            clock.set(LocalDateTime.of(2026, 11, 26, 14, 10))
            transport.respondSigning("act_aslx1109")
            assertTrue(orchestrator.beginWindow(13, emptyList()).step() is DutyStep.Signed)

            clock.set(LocalDateTime.of(2026, 11, 26, 16, 10))
            transport.respondSigning("act_aslx1108")
            assertTrue(orchestrator.beginWindow(13, emptyList()).step() is DutyStep.Skipped)

            val signs = transport.signBodies()
            assertEquals(3, signs.size)
            assertEquals(fieldWgs.latitude, signs[0].getValue("latitude").toString().toDouble(), 1e-9)
            assertEquals(gymWgs.latitude, signs[1].getValue("latitude").toString().toDouble(), 1e-9)
            assertEquals(30.5684, signs[2].getValue("latitude").toString().toDouble(), 1e-9)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `读旧版v6配置时清理内置15栋BS241单间覆盖并迁移非内置已确认房间为EXACT_NAME`() = runBlocking {
        val dir = temp.newFolder("legacy-v6-migration")
        val bs = BuildingRegistry.all.first { it.name == "博识楼" }
        val legacyConfig = customConfig().copy(
            dutyEnabled = true,
            // customConfig 只放行 NUMBER；这条闭环要签 GENERAL，白名单跟着放行。
            acceptTypes = setOf("GENERAL", "NUMBER", "SCAN"),
            onlyClass = false,
            notifyOnResult = false,
            allowFallback = false,
            rooms = listOf(
                // 内置 15 栋的历史单间覆盖 + 确认：升级必须清掉。
                RoomRule.Configured("BS-241", latitude = 30.1111, longitude = 103.1111, accuracy = 20, verified = true),
                RoomRule.Configured("群言堂", latitude = 30.2222, longitude = 103.2222, accuracy = 20, verified = true),
                // 非内置已确认房间：保留为 EXACT_NAME，不得放大成 PREFIX。
                RoomRule.Configured("TY-101", latitude = 30.5691, longitude = 103.9615, accuracy = 30, verified = true),
                RoomRule.Configured("体育馆", latitude = 30.5684, longitude = 103.9708, accuracy = 25, verified = false),
                // 非内置未确认 + Pending：升级丢弃。
                RoomRule.Configured("博才楼", latitude = 30.5659, longitude = 103.9727, accuracy = 30, verified = false),
                RoomRule.Pending("风雨球场"),
            ),
            confirmedRooms = setOf("BS-241", "群言堂", "TY-101", "体育馆", "M-205"),
        )
        writeLegacyV6(dir, legacyConfig)

        val reopened = open(dir)
        try {
            val loaded = reopened.loadConfig()
            assertTrue("升级后历史 rooms 应已收口清空，实际 " + loaded.rooms, loaded.rooms.isEmpty())
            assertTrue("升级后历史 confirmedRooms 应已收口清空，实际 " + loaded.confirmedRooms, loaded.confirmedRooms.isEmpty())
            assertFalse("v6 的 onlyClass=false 必须原样保留", loaded.onlyClass)
            assertFalse("v6 的 notifyOnResult=false 必须原样保留", loaded.notifyOnResult)
            assertTrue(loaded.dutyEnabled)

            assertEquals(
                listOf(LocationBindingKind.EXACT_NAME to "TY-101", LocationBindingKind.EXACT_NAME to "体育馆"),
                loaded.manualBindings.map { it.kind to it.normalizedKey },
            )
            val tyExact = loaded.manualBindings.first { it.normalizedKey == "TY-101" }
            assertEquals(30.5691, tyExact.latitude, 0.0)
            assertTrue(tyExact.verified)
            // #206：判定必须原样带上迁移写下的 EXACT_NAME:TY-101，位置页据此显示「仅原名 TY-101」，
            // 不能按名字形状重猜成「整栋前缀 TY」。
            val tyVerdict = loaded.roomRegistry().verdict("TY-101", allowFallback = false)
            assertEquals(LocationBindingKind.EXACT_NAME, tyVerdict.binding?.kind)
            assertEquals("TY-101", tyVerdict.binding?.key)

            // BS-241 回归内置博识楼预设点，而非旧的 30.1111；TY-101 命中而 TY-203 不命中；博才楼与风雨球场保持未匹配。
            val registry = loaded.roomRegistry()
            val bsVerdict = registry.verdict("BS-241", allowFallback = false)
            assertEquals(RoomVerdictSource.BUILDING_PREFIX, bsVerdict.source)
            assertEquals("博识楼", bsVerdict.buildingName)
            assertEquals(bs.submitLatitude, bsVerdict.coords!!.latitude, 1e-12)
            assertEquals(bs.submitLongitude, bsVerdict.coords!!.longitude, 1e-12)

            assertTrue(registry.verdict("TY-101", allowFallback = false).canSign)
            assertFalse("旧单间 TY-101 不得擅自放大成整栋 TY 前缀规则", registry.verdict("TY-203", allowFallback = false).canSign)
            assertTrue(registry.verdict("体育馆", allowFallback = false).canSign)
            assertFalse(registry.verdict("博才楼", allowFallback = false).canSign)
            assertFalse(registry.verdict("风雨球场", allowFallback = false).canSign)

            // 闭环：AttendanceOrchestrator 用重开后的配置签 BS-241 必须发博识楼内置坐标。
            val transport = FakeSignerTransport()
            setupOrchestratorSchedule(
                transport,
                """{"code":200,"data":{"theorySchedule":[
                    {"kcm":"线代","kbid":"KB-BS","jxbid":"JXB-BS","kssj":"08:30","jssj":"10:05","jasmc":"BS-241","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"},
                    {"kcm":"旧单间","kbid":"KB-TY1","jxbid":"JXB-TY1","kssj":"10:25","jssj":"12:00","jasmc":"TY-101","skxq":4,"ksjc":"3","jsjc":"4","zcmc":"1-16周"},
                    {"kcm":"同楼未绑","kbid":"KB-TY2","jxbid":"JXB-TY2","kssj":"14:00","jssj":"15:35","jasmc":"TY-203","skxq":4,"ksjc":"5","jsjc":"6","zcmc":"1-16周"}
                ],"changeSchedule":[]}}""",
            )
            val clock = FixedTestClock(LocalDateTime.of(2026, 11, 26, 8, 40))
            val orchestrator = AttendanceOrchestrator(transport, clock, reopened, NoopTestNotifier())
            assertTrue(orchestrator.morningSync() is MorningSyncOutcome.Success)

            transport.respondSigning("act_bs241")
            assertTrue(orchestrator.beginWindow(13, emptyList()).step() is DutyStep.Signed)
            clock.set(LocalDateTime.of(2026, 11, 26, 10, 35))
            transport.respondSigning("act_ty101")
            assertTrue(orchestrator.beginWindow(13, emptyList()).step() is DutyStep.Signed)
            clock.set(LocalDateTime.of(2026, 11, 26, 14, 10))
            transport.respondSigning("act_ty203")
            assertTrue(orchestrator.beginWindow(13, emptyList()).step() is DutyStep.Skipped)

            val signs = transport.signBodies()
            assertEquals(2, signs.size)
            assertEquals(bs.submitLatitude, signs[0].getValue("latitude").toString().toDouble(), 1e-9)
            assertEquals(30.5691, signs[1].getValue("latitude").toString().toDouble(), 1e-9)

            // 再写回磁盘应落成 schemaVersion = 8、含 manualBindings、无 BS-241。
            reopened.saveConfig(loaded)
            val persisted = File(dir, DataStoreStateStore.CONFIG_FILE).readText()
            val obj = Json.parseToJsonElement(persisted).jsonObject
            assertEquals(8, obj.getValue("schemaVersion").toString().toInt())
            assertTrue(obj.getValue("config").jsonObject.containsKey("manualBindings"))
            assertFalse("BS-241 不应再留在落盘配置中", persisted.contains("BS-241"))
            assertEquals(loaded, reopened.loadConfig())
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `旧v7手动选点从纠偏值还原为地图原始点_用户自选点原样保留`() = runBlocking {
        val dir = temp.newFolder("legacy-v7-datum")
        val field = CampusMap.points.first { it.name == "风雨球场" }
        val gym = CampusMap.points.first { it.name == "体育馆" }
        // 已发布版本写下的值：标注点被 gcjToWgs 纠偏一次。
        val legacyCorrected = CoordTransform.gcjToWgs(field.latitude, field.longitude)
        // 用户自己挑的任意点（不匹配任何标注点的纠偏值）。
        val pickedLat = 30.5693013
        val pickedLon = 103.9685215
        val legacyConfig = customConfig().copy(
            manualBindings = listOf(
                LocationBinding(
                    kind = LocationBindingKind.PREFIX,
                    key = "TY",
                    buildingName = "风雨球场",
                    latitude = legacyCorrected.latitude,
                    longitude = legacyCorrected.longitude,
                    accuracy = 30,
                ),
                LocationBinding(
                    kind = LocationBindingKind.EXACT_NAME,
                    key = "体育馆",
                    latitude = pickedLat,
                    longitude = pickedLon,
                    accuracy = 20,
                ),
                LocationBinding(
                    kind = LocationBindingKind.EXACT_NAME,
                    key = "ASLX1109",
                    latitude = gym.latitude,
                    longitude = gym.longitude,
                    accuracy = 25,
                ),
            ),
        )
        writeLegacyV7(dir, legacyConfig)

        val store = open(dir)
        try {
            val loaded = store.loadConfig()
            assertEquals(3, loaded.manualBindings.size)

            // 红证明：旧纠偏值本身确实偏 300 米以上；不做迁移就会继续把用户签到位置推出去。
            val drift = CampusMap.distanceMeters(
                field.latitude, field.longitude,
                legacyCorrected.latitude, legacyCorrected.longitude,
            )
            assertTrue("旧纠偏值应偏离原始点 300 m 以上，实际 " + drift, drift > 300.0)

            val ty = loaded.manualBindings.first { it.normalizedKey == "TY" }
            assertEquals("旧纠偏纬度没有还原", field.latitude, ty.latitude, 0.0)
            assertEquals("旧纠偏经度没有还原", field.longitude, ty.longitude, 0.0)

            val picked = loaded.manualBindings.first { it.normalizedKey == "体育馆" }
            assertEquals("用户自选纬度被改掉了", pickedLat, picked.latitude, 0.0)
            assertEquals("用户自选经度被改掉了", pickedLon, picked.longitude, 0.0)

            val alreadyRaw = loaded.manualBindings.first { it.normalizedKey == "ASLX1109" }
            assertEquals("已经是原始点的纬度被改掉了", gym.latitude, alreadyRaw.latitude, 0.0)
            assertEquals("已经是原始点的经度被改掉了", gym.longitude, alreadyRaw.longitude, 0.0)

            // 幂等 + 落盘版本：改一个普通字段触发真实保存，落盘为 schema 8；
            // 再读一遍走 v8 路径，坐标仍是原始点，不会二次改写。
            val changed = loaded.copy(pollIntervalMillis = loaded.pollIntervalMillis + 1)
            store.saveConfig(changed)
            assertEquals(changed, store.loadConfig())
            val obj = Json.parseToJsonElement(
                File(dir, DataStoreStateStore.CONFIG_FILE).readText(),
            ).jsonObject
            assertEquals(8, obj.getValue("schemaVersion").toString().toInt())
            val reloaded = store.loadConfig()
            assertEquals(
                "v8 再读一遍坐标不应继续变化",
                field.latitude,
                reloaded.manualBindings.first { it.normalizedKey == "TY" }.latitude,
                0.0,
            )
        } finally {
            store.close()
        }
    }

    @Test
    fun `旧v6迁移出的手动绑定坐标同样还原为地图原始点`() = runBlocking {
        val dir = temp.newFolder("legacy-v6-datum")
        val field = CampusMap.points.first { it.name == "风雨球场" }
        val legacyCorrected = CoordTransform.gcjToWgs(field.latitude, field.longitude)
        val legacyConfig = customConfig().copy(
            rooms = listOf(
                RoomRule.Configured(
                    jasmc = "体育馆",
                    latitude = legacyCorrected.latitude,
                    longitude = legacyCorrected.longitude,
                    accuracy = 30,
                    verified = true,
                ),
            ),
            confirmedRooms = setOf("体育馆"),
        )
        writeLegacyV6(dir, legacyConfig)

        val store = open(dir)
        try {
            val loaded = store.loadConfig()
            val binding = loaded.manualBindings.single()
            assertEquals("体育馆", binding.normalizedKey)
            assertEquals("v6 迁移出的旧纠偏纬度没有还原", field.latitude, binding.latitude, 0.0)
            assertEquals("v6 迁移出的旧纠偏经度没有还原", field.longitude, binding.longitude, 0.0)
        } finally {
            store.close()
        }
    }

    @Test
    fun `旧v5配置迁移补齐v6开关并按同一口径迁移非内置已确认房间`() = runBlocking {
        val dir = temp.newFolder("legacy-v5-migration")
        val legacyConfig = customConfig().copy(
            dutyEnabled = true,
            rooms = listOf(
                RoomRule.Configured("BS-241", latitude = 30.1111, longitude = 103.1111, accuracy = 20, verified = true),
                RoomRule.Configured("ASLX1109", latitude = 30.5684, longitude = 103.9708, accuracy = 25, verified = false),
            ),
            confirmedRooms = setOf("BS-241", "ASLX1109"),
        )
        writeLegacyV5(dir, legacyConfig)

        val reopened = open(dir)
        try {
            val loaded = reopened.loadConfig()
            assertTrue(loaded.onlyClass)
            assertTrue(loaded.notifyOnResult)
            assertTrue(loaded.rooms.isEmpty())
            assertEquals(1, loaded.manualBindings.size)
            assertEquals(LocationBindingKind.EXACT_NAME, loaded.manualBindings.single().kind)
            assertEquals("ASLX1109", loaded.manualBindings.single().normalizedKey)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `红证明_当前v8缺manualBindings或含坏绑定字段或v7与v6缺字段仍抛CorruptionException`() = runBlocking {
        // 1) 当前 v8 缺少 manualBindings -> 严格解码必须炸（不能静默补 emptyList）。
        val dirMissingManual = temp.newFolder("v7-missing-manual")
        using(dirMissingManual) { it.saveConfig(customConfig()) }
        val file1 = File(dirMissingManual, DataStoreStateStore.CONFIG_FILE)
        val doc1 = Json.parseToJsonElement(file1.readText()).jsonObject
        val cfg1 = doc1.getValue("config").jsonObject
        file1.writeText(
            JsonObject(doc1.toMap() + ("config" to JsonObject(cfg1.filterKeys { it != "manualBindings" }))).toString(),
        )
        val store1 = open(dirMissingManual)
        try {
            assertCorrupt("v8 缺少 manualBindings") { store1.loadConfig() }
        } finally {
            store1.close()
        }

        // 2) 当前 v8 含非法绑定类型 -> 必须抛 CorruptionException。
        val dirBadKind = temp.newFolder("v7-bad-kind")
        using(dirBadKind) { it.saveConfig(customConfig()) }
        val file2 = File(dirBadKind, DataStoreStateStore.CONFIG_FILE)
        val doc2 = Json.parseToJsonElement(file2.readText()).jsonObject
        val cfg2 = doc2.getValue("config").jsonObject
        val badBinding = buildJsonArray {
            add(
                buildJsonObject {
                    put("kind", JsonPrimitive("FUZZY"))
                    put("key", JsonPrimitive("TY"))
                    put("buildingName", JsonPrimitive("体育馆"))
                    put("latitude", JsonPrimitive(30.56))
                    put("longitude", JsonPrimitive(103.96))
                    put("accuracy", JsonPrimitive(30))
                    put("verified", JsonPrimitive(false))
                },
            )
        }
        file2.writeText(
            JsonObject(doc2.toMap() + ("config" to JsonObject(cfg2.toMap() + ("manualBindings" to badBinding)))).toString(),
        )
        val store2 = open(dirBadKind)
        try {
            assertCorrupt("v8 含未知绑定粒度") { store2.loadConfig() }
        } finally {
            store2.close()
        }

        // 3) v6 缺字段 -> 仍抛 CorruptionException。
        val dirBadV6 = temp.newFolder("v6-missing-only-class")
        writeLegacyV6(dirBadV6)
        val file3 = File(dirBadV6, DataStoreStateStore.CONFIG_FILE)
        val doc3 = Json.parseToJsonElement(file3.readText()).jsonObject
        val cfg3 = doc3.getValue("config").jsonObject
        file3.writeText(
            JsonObject(doc3.toMap() + ("config" to JsonObject(cfg3.filterKeys { it != "onlyClass" }))).toString(),
        )
        val store3 = open(dirBadV6)
        try {
            assertCorrupt("v6 缺 onlyClass") { store3.loadConfig() }
        } finally {
            store3.close()
        }

        // 4) 损坏的 v7 JSON -> 必须抛 CorruptionException。
        val dirCorruptV7 = temp.newFolder("v7-corrupt-json")
        val file4 = File(dirCorruptV7, DataStoreStateStore.CONFIG_FILE)
        file4.writeText("{ \"schemaVersion\": 7, \"config\": { 😵 }")
        val store4 = open(dirCorruptV7)
        try {
            assertCorrupt("损坏的 v7 JSON") { store4.loadConfig() }
        } finally {
            store4.close()
        }
    }

    // ---------------------------------------------------------------------
    // 签到失败事实（#221）：记录 / 幂等更新 / 解决 / 过期 / 按日读取 / 重启保持
    // ---------------------------------------------------------------------

    private fun failureOf(
        activityId: String,
        date: LocalDate,
        reason: SignFailureReason = SignFailureReason.UNKNOWN_SERVER_REASON,
        status: SignFailureStatus = SignFailureStatus.OPEN,
        source: SignFailureSource = SignFailureSource.AUTO,
        hour: Int = 9,
        expiresAt: LocalDateTime = date.atTime(23, 0),
        prompted: Boolean = false,
        detail: String = "status=500 code=500",
    ): SignFailure = SignFailure(
        activityId = activityId,
        courseName = "线性代数Ⅰ",
        roomName = "BS-241",
        courseTime = "08:30-10:05",
        occurredAtEpochMillis = date.atTime(hour, 0).atZone(cst).toInstant().toEpochMilli(),
        expiresAtEpochMillis = expiresAt.atZone(cst).toInstant().toEpochMilli(),
        reason = reason,
        detail = detail,
        status = status,
        prompted = prompted,
        source = source,
    )

    private fun nowOf(date: LocalDate): Long =
        date.atTime(18, 0).atZone(cst).toInstant().toEpochMilli()

    @Test
    fun `签到失败按本地自然日读回_同一活动重复记录幂等更新`() = runBlocking {
        val dir = temp.newFolder("sign-failure-upsert")
        val day = LocalDate.of(2026, 12, 3)

        using(dir) { store ->
            store.recordSignFailure(failureOf("act-1", day, detail = "status=500 code=500"))
            store.recordSignFailure(failureOf("act-2", day, hour = 10))
        }

        val reopened = open(dir)
        try {
            val firstPass = reopened.loadSignFailures(day, nowOf(day))
            assertEquals(listOf("act-1", "act-2"), firstPass.map { it.activityId })

            // 同一活动重复记录：只更新同一条，不新增行。
            reopened.recordSignFailure(
                failureOf(
                    "act-1",
                    day,
                    reason = SignFailureReason.OUT_OF_SCOPE,
                    detail = "status=502 code=502",
                ),
            )
            val updated = reopened.loadSignFailures(day, nowOf(day))
            assertEquals("重复记录同一活动不该新增行：" + updated.map { it.activityId }, 2, updated.size)
            val act1 = updated.single { it.activityId == "act-1" }
            assertEquals("描述字段必须取最新一次", "status=502 code=502", act1.detail)
            assertEquals(SignFailureReason.OUT_OF_SCOPE, act1.reason)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `失败标记解决与过期跨重启保留_当天已解决的记录仍可读回`() = runBlocking {
        val dir = temp.newFolder("sign-failure-status")
        val day = LocalDate.of(2026, 12, 3)

        using(dir) { store ->
            store.recordSignFailure(failureOf("resolved", day))
            store.recordSignFailure(failureOf("expired", day, hour = 10))
            store.markSignFailureResolved("resolved")
            store.markSignFailureExpired("expired")
            // 未知活动的标记必须幂等无操作，不能凭空造一条记录。
            store.markSignFailureResolved("missing")
            store.markSignFailureExpired("missing")
        }

        val reopened = open(dir)
        try {
            val loaded = reopened.loadSignFailures(day, nowOf(day))
            assertEquals("未知活动的标记不得新增记录：" + loaded.map { it.activityId }, 2, loaded.size)
            assertEquals(SignFailureStatus.RESOLVED, loaded.single { it.activityId == "resolved" }.status)
            assertEquals(SignFailureStatus.EXPIRED, loaded.single { it.activityId == "expired" }.status)
            // 当天记录全部读回；「只显示 OPEN」是投影层的职责，不在这里提前丢。
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `记录新失败时清掉更早日期且已终结的历史_保留跨天仍 OPEN 的记录`() = runBlocking {
        val dir = temp.newFolder("sign-failure-prune")
        val old = LocalDate.of(2026, 11, 1)
        val today = LocalDate.of(2026, 12, 3)

        using(dir) { store ->
            store.recordSignFailure(failureOf("old-closed", old, expiresAt = old.atTime(23, 0)))
            store.markSignFailureResolved("old-closed")
            // 更早日期但仍 OPEN 的记录跨天有效，不能被清理。
            store.recordSignFailure(
                failureOf("old-open", old, expiresAt = today.atTime(23, 0)),
            )
            store.recordSignFailure(failureOf("today", today))
        }

        val reopened = open(dir)
        try {
            val oldDay = reopened.loadSignFailures(old, nowOf(old)).map { it.activityId }
            assertEquals(
                "更早日期且已解决的记录应被清理，跨天 OPEN 的失败保留",
                listOf("old-open"),
                oldDay,
            )
            assertEquals(
                "跨天仍 OPEN 的失败今天也应读回",
                listOf("old-open", "today"),
                reopened.loadSignFailures(today, nowOf(today)).map { it.activityId },
            )
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `已弹过窗跨重启保持_重复记录不会把它改回未弹`() = runBlocking {
        val dir = temp.newFolder("sign-failure-prompted")
        val day = LocalDate.of(2026, 12, 3)

        using(dir) { store ->
            store.recordSignFailure(failureOf("act-1", day))
            store.markSignFailurePrompted("act-1")
            store.markSignFailurePrompted("missing") // 幂等无操作
        }

        val reopened = open(dir)
        try {
            assertTrue(
                "重启后 prompted 必须还是 true，不能重复弹窗",
                reopened.loadSignFailures(day, nowOf(day)).single().prompted,
            )
            // 同一活动的重试记录不能把已弹过窗重置。
            reopened.recordSignFailure(failureOf("act-1", day, detail = "status=503 code=503"))
            assertTrue(reopened.loadSignFailures(day, nowOf(day)).single().prompted)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `按日期读取_跨天只保留OPEN且未过期_手动测试永不出现`() = runBlocking {
        val dir = temp.newFolder("sign-failure-cross-day")
        val day = LocalDate.of(2026, 12, 3)
        val yesterday = day.minusDays(1)

        using(dir) { store ->
            store.recordSignFailure(failureOf("today-auto", day))
            store.recordSignFailure(failureOf("today-manual", day, hour = 10, source = SignFailureSource.MANUAL_TEST))
            store.recordSignFailure(
                failureOf("cross-open", yesterday, hour = 23, expiresAt = day.atTime(23, 0)),
            )
            store.recordSignFailure(
                failureOf("cross-expired", yesterday, hour = 22, expiresAt = yesterday.atTime(23, 59)),
            )
            store.recordSignFailure(
                failureOf(
                    "cross-resolved",
                    yesterday,
                    hour = 21,
                    status = SignFailureStatus.RESOLVED,
                    expiresAt = day.atTime(23, 0),
                ),
            )
        }

        // 红证明的一半：手动测试的记录是**真的落盘了**，不是根本没写进去。
        val raw = File(dir, DataStoreStateStore.FAILURES_FILE).readText()
        assertTrue("坏样本没构造出来：MANUAL_TEST 没有落盘", raw.contains("MANUAL_TEST"))

        val reopened = open(dir)
        try {
            val visible = reopened.loadSignFailures(day, nowOf(day))
            assertEquals(
                "只应留下当天记录与跨天仍 OPEN 未过期的记录：" + visible.map { it.activityId },
                listOf("cross-open", "today-auto"),
                visible.map { it.activityId },
            )
            assertTrue(visible.none { it.source == SignFailureSource.MANUAL_TEST })
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `读取时把到点的失败落成EXPIRED_跨重启仍是终态`() = runBlocking {
        val dir = temp.newFolder("sign-failure-expire-on-read")
        val day = LocalDate.of(2026, 12, 3)
        val now = nowOf(day)

        using(dir) { store ->
            // 18:00 时：一条 17:00 就结束、一条 23:00 才结束。
            store.recordSignFailure(failureOf("due", day, expiresAt = day.atTime(17, 0)))
            store.recordSignFailure(failureOf("alive", day, hour = 10, expiresAt = day.atTime(23, 0)))
        }

        val reopened = open(dir)
        try {
            val first = reopened.loadSignFailuresExpiringOverdue(day, now)
            assertEquals(SignFailureStatus.EXPIRED, first.single { it.activityId == "due" }.status)
            assertEquals(SignFailureStatus.OPEN, first.single { it.activityId == "alive" }.status)

            // 真的落盘了：再读一次不依赖上一次调用的内存副作用。
            val statuses = reopened.loadSignFailures(day, now).associate { it.activityId to it.status }
            assertEquals(SignFailureStatus.EXPIRED, statuses["due"])
            assertEquals(SignFailureStatus.OPEN, statuses["alive"])
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `未知原因状态来源不崩_落到明确分支而不是把文件判成损坏`() = runBlocking {
        val dir = temp.newFolder("sign-failure-unknown-wire")
        val day = LocalDate.of(2026, 12, 3)

        using(dir) { store -> store.recordSignFailure(failureOf("act-1", day)) }

        // 模拟未来版本写下的三个没见过的 wire 值（降级安装 / 后续新增原因）。
        val file = File(dir, DataStoreStateStore.FAILURES_FILE)
        val rewritten = file.readText()
            .replace("\"UNKNOWN_SERVER_REASON\"", "\"SOMETHING_NEW\"")
            .replace("\"OPEN\"", "\"PAUSED\"")
            .replace("\"AUTO\"", "\"SOMETHING_ELSE\"")
        assertTrue("坏样本没构造出来：未知原因没写进去", rewritten.contains("SOMETHING_NEW"))
        file.writeText(rewritten)

        val reopened = open(dir)
        try {
            val loaded = reopened.loadSignFailures(day, nowOf(day)).single()
            assertEquals(SignFailureReason.UNKNOWN_SERVER_REASON, loaded.reason)
            assertEquals(SignFailureStatus.OPEN, loaded.status)
            assertEquals(SignFailureSource.AUTO, loaded.source)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `清除注入只删debug前缀_真实失败保留`() = runBlocking {
        val dir = temp.newFolder("sign-failure-clear-injected")
        val day = LocalDate.of(2026, 12, 3)
        using(dir) { store ->
            store.recordSignFailure(failureOf("real-act", day))
            store.recordSignFailure(
                failureOf("real-resolved", day, hour = 10, status = SignFailureStatus.RESOLVED),
            )
            store.recordInjectedSignFailure(
                failureOf(DataStoreStateStore.DEBUG_INJECT_ACTIVITY_PREFIX + "out_of_scope", day),
            )
            store.recordInjectedSignFailure(
                failureOf(DataStoreStateStore.DEBUG_INJECT_ACTIVITY_PREFIX + "unknown_server_reason", day),
            )
        }

        val reopened = open(dir)
        try {
            assertEquals(2, reopened.clearInjectedSignFailures())
            val remaining = reopened.loadSignFailures(day, nowOf(day)).map { it.activityId }.sorted()
            // 两条真实失败都还在（一条 OPEN、一条已解决）；注入的 debug-inject- 记录全没了。
            assertEquals(listOf("real-act", "real-resolved"), remaining)
            assertTrue(
                remaining.none { it.startsWith(DataStoreStateStore.DEBUG_INJECT_ACTIVITY_PREFIX) },
            )
            // 幂等：没有可删的记录时不写盘、返回 0。
            assertEquals(0, reopened.clearInjectedSignFailures())
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `注入写入拒绝不带保留前缀的ID`() = runBlocking {
        val dir = temp.newFolder("sign-failure-injected-prefix")
        val day = LocalDate.of(2026, 12, 3)
        using(dir) { store ->
            val error = runCatching {
                store.recordInjectedSignFailure(failureOf("real-act", day))
            }.exceptionOrNull()
            assertTrue("不带保留前缀的 ID 被写进去了", error is IllegalArgumentException)
            assertTrue(store.loadSignFailures(day, nowOf(day)).isEmpty())
        }
    }

    @Test
    fun `失败文件损坏时抛CorruptionException_不影响配置与已签去重`() = runBlocking {
        val dir = temp.newFolder("corrupt-sign-failure")
        val day = LocalDate.of(2026, 12, 3)
        val config = customConfig()
        using(dir) { store ->
            store.saveConfig(config)
            store.markActivitySigned(recordOf("act-1", day))
            store.recordSignFailure(failureOf("act-failure", day))
        }

        File(dir, DataStoreStateStore.FAILURES_FILE).writeText("{ 这不是 JSON")
        val store = open(dir)
        try {
            assertCorrupt("loadSignFailures") { store.loadSignFailures(day, nowOf(day)) }
            assertCorrupt("recordSignFailure") { store.recordSignFailure(failureOf("act-2", day)) }
            // 第五个物理文件的意义：失败事实坏了不许连带废掉配置与已签去重。
            assertEquals(config, store.loadConfig())
            assertTrue(store.isActivitySigned("act-1"))
        } finally {
            store.close()
        }
    }

    @Test
    fun `markActivitySigned落盘后立刻递增signedRevisionLive通知首页刷新`() = runBlocking {
        val dir = temp.newFolder("signed-revision-live")
        val day = LocalDate.of(2026, 12, 3)
        using(dir) { store ->
            val before = store.signedRevisionLive.value
            store.markActivitySigned(recordOf("act-live-1", day))
            assertEquals(before + 1L, store.signedRevisionLive.value)
            store.markActivitySigned(recordOf("act-live-2", day))
            assertEquals(before + 2L, store.signedRevisionLive.value)
        }
    }

}
