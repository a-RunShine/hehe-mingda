package edu.swun.aci.app.data

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.FileStorage
import androidx.datastore.core.Serializer
import androidx.datastore.core.Storage
import androidx.datastore.core.StorageConnection
import edu.swun.aci.app.cred.CredentialVault
import edu.swun.aci.signer.CredentialLoad
import edu.swun.aci.signer.DailyEvent
import edu.swun.aci.signer.DailyScheduleSnapshot
import edu.swun.aci.signer.DailySummary
import edu.swun.aci.signer.SignFailure
import edu.swun.aci.signer.SignFailureStatus
import edu.swun.aci.signer.SignFailures
import edu.swun.aci.signer.SignRecord
import edu.swun.aci.signer.SignerConfig
import edu.swun.aci.signer.StateStore
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * 读取本地凭据的两个动作（读三态 + 清除）。
 *
 * 为什么是接口而不是直接吃 [CredentialVault]：后者构造就要 Android Keystore，
 * JVM 单测跑不起来；而「凭据被拒后必须清掉」这条行为必须在 JVM 上被钉住。
 * 于是这里存在生产（Tink 密文）与测试（内存）两套真实实现 —— 满足接缝纪律。
 */
internal interface CredentialLoadSource {
    fun load(): CredentialLoad
    fun clear()
}

/** 底层 Storage 构造接缝：生产走 [FileStorageProvider]，测试可观测真实 [StorageConnection.close] 时序。 */
internal interface StorageProvider {
    fun <T : Any> create(serializer: Serializer<T>, produceFile: () -> File): Storage<T>
}

internal object FileStorageProvider : StorageProvider {
    override fun <T : Any> create(serializer: Serializer<T>, produceFile: () -> File): Storage<T> =
        FileStorage(serializer = serializer, produceFile = produceFile)
}

/** 生产适配：把 [CredentialVault] 接到 [CredentialLoadSource] 端口上。 */
private class VaultCredentialSource(private val vault: CredentialVault) : CredentialLoadSource {
    override fun load(): CredentialLoad = vault.load()
    override fun clear() = vault.clear()
}

/**
 * 进程内的运行时账本广播器：写入落盘的同时更新一个 [StateFlow]。
 *
 * 为什么需要它：界面要反映服务侧的实时变化（同步开始 / 进入轮询 / 新增阻塞项）。
 * 若只能靠「每次读 DataStore」，P3 就得轮询或者手动刷新 —— 两者都会让界面与实际
 * 不同步。DataStore 的 Flow 本身是异步的，而这个 StateFlow 是**写入方主动推**的，
 * 界面拿到的是「刚写完的那份」。
 *
 * 单例由 [shared] 提供；单测各自 new 一个，避免用例之间互相污染。
 */
class DutyRuntimeNotifier {

    private val state = MutableStateFlow(DutyRuntimeLedger.coldStart())
    private val signedRevisionState = MutableStateFlow(0L)

    val ledger: StateFlow<DutyRuntimeLedger> = state.asStateFlow()

    /** 已签去重表版本号：后台或前台签上一节课后立刻递增，首页无需等 onResume。 */
    val signedRevision: StateFlow<Long> = signedRevisionState.asStateFlow()

    fun publish(value: DutyRuntimeLedger) {
        state.value = value
    }

    fun notifySigned() {
        signedRevisionState.update { it + 1L }
    }

    companion object {
        /** 进程内唯一实例：服务 / Worker / Receiver / Activity 在同一个进程里。 */
        val shared: DutyRuntimeNotifier = DutyRuntimeNotifier()
    }
}

/**
 * Jetpack DataStore 落地的 [StateStore]。
 *
 * 五个**物理分开**的文件，因为五者的故障代价不同（CODING_STANDARDS 第 3 条）：
 *  1. [CONFIG_FILE]：用户配置 + 自动重登熔断标志 + 设备标识。读不出来 = 不能带着空教室跑。
 *  2. [DAILY_FILE]：当日排期快照 + 已签去重表。读不出来 = 可能对同一个签到活动重复提交。
 *  3. [EVENTS_FILE]：日事件，只供「记录」Tab 回看。
 *  4. [RUNTIME_FILE]：自动值守运行时账本（同步进度 / 排程结果 / 阻塞项 / 窗口心跳）。
 *     它坏了只会让界面显示「不知道现在到哪一步」，**不能**连带把去重表或配置一起废掉。
 *  5. [FAILURES_FILE]：签到失败事实（含「已经弹过窗」的记忆）。它坏了只影响失败提醒，
 *     **不能**连带把已签去重表或配置一起废掉 —— 那会让同一活动被重复提交。
 *
 * 分开之后，日志文件坏掉只影响日志，不会连带把去重表变成空集。
 *
 * **损坏一律抛 [CorruptionException]**：五个 store 都不传 corruptionHandler（默认 null），
 * DataStore 会把它原样抛给调用方，而不是换成默认值。缺文件才是正常状态 ——
 * 那时走 Serializer 的 defaultValue。
 *
 * [RUNTIME_FILE] / [FAILURES_FILE] 与另外三个走**完全同一套** [createStore] 包装：这样
 * [close] 也会等它们的 [StorageConnection] 收口，单测「关掉再开」才能证明数据真的落盘了。
 *
 * 测试构造器直接吃目录：用真实的 DataStoreFactory.create，不需要 Robolectric。
 * 每个实例自带 [scope]，[close] 之后同一个目录才能再开一个实例（DataStore 对同一
 * 文件只允许一个活动实例）。
 */
class DataStoreStateStore internal constructor(
    private val storeDir: File,
    private val credentials: CredentialLoadSource,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val storageProvider: StorageProvider = FileStorageProvider,
    private val runtimeNotifier: DutyRuntimeNotifier = DutyRuntimeNotifier.shared,
) : StateStore, Closeable {

    /** 生产入口：状态落在 filesDir/signer_state，凭据仍走 Keystore + Tink。 */
    constructor(context: Context, vault: CredentialVault) : this(
        storeDir = File(context.filesDir, DIR_NAME),
        credentials = VaultCredentialSource(vault),
        zoneId = ZoneId.systemDefault(),
    )

    private val scopeJob: Job = SupervisorJob()

    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + scopeJob)

    private val connectionLock = Any()

    private val connectionLatches = mutableListOf<CountDownLatch>()

    private val configStore: DataStore<ConfigEnvelope> by lazy {
        createStore(CONFIG_FILE, ConfigEnvelope.coldStart())
    }

    private val dailyStore: DataStore<DailyStateEnvelope> by lazy {
        createStore(DAILY_FILE, DailyStateEnvelope.coldStart())
    }

    private val eventsStore: DataStore<DailyEventsEnvelope> by lazy {
        createStore(EVENTS_FILE, DailyEventsEnvelope.coldStart())
    }

    /** 运行时账本：第四个物理文件，走同一套 [createStore] 包装与严格序列化。 */
    private val runtimeStore: DataStore<DutyRuntimeEnvelope> by lazy {
        createStore(RUNTIME_FILE, DutyRuntimeEnvelope.coldStart())
    }

    /** 签到失败事实：第五个物理文件，单独存坏也不会牵连已签去重。 */
    private val failuresStore: DataStore<SignFailureEnvelope> by lazy {
        createStore(FAILURES_FILE, SignFailureEnvelope.coldStart())
    }

    private fun <T : Any> createStore(name: String, initial: T): DataStore<T> {
        val delegate = storageProvider.create(StoreSerializer(name, initial)) { File(storeDir, name) }
        val trackedStorage = object : Storage<T> {
            override fun createConnection(): StorageConnection<T> {
                val connection = delegate.createConnection()
                val closedLatch = CountDownLatch(1)
                synchronized(connectionLock) {
                    connectionLatches += closedLatch
                }
                return object : StorageConnection<T> by connection {
                    override fun close() {
                        try {
                            connection.close()
                        } finally {
                            closedLatch.countDown()
                        }
                    }
                }
            }
        }
        return DataStoreFactory.create(
            storage = trackedStorage,
            scope = scope,
        )
    }

    /** 自动值守总开关在 envelope 上，领域配置由 DTO 与开关共同拼出。 */
    override suspend fun loadConfig(): SignerConfig = configStore.data.first().let { envelope ->
        envelope.config.toDomain().copy(dutyEnabled = envelope.dutyEnabled)
    }

    override suspend fun saveConfig(config: SignerConfig) {
        configStore.updateData {
            it.copy(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                dutyEnabled = config.dutyEnabled,
                config = SignerConfigDto.from(config),
                // 废弃字段（#91）：键必须留在 schema 里兼容老文件，值每次都写成 false。
                autoReloginDisabled = false,
            )
        }
    }

    override suspend fun saveDailySchedule(snapshot: DailyScheduleSnapshot) {
        dailyStore.updateData {
            it.copy(snapshot = DailyScheduleSnapshotDto.from(snapshot))
        }
    }

    /**
     * 丢掉派生的当日课表快照。已签记录留在原文件里，避免同一活动被再提交一次。
     */
    suspend fun clearTodaySnapshot() {
        dailyStore.updateData { it.copy(snapshot = null) }
    }

    override suspend fun loadDailySchedule(date: LocalDate): DailyScheduleSnapshot? =
        dailyStore.data.first().snapshot?.toDomain()?.takeIf { it.date == date }

    /**
     * 读回最后一份落盘快照，**不按日期过滤**（只读，供 Pioneer UI 展示状态）。
     *
     * [loadDailySchedule] 的精确日期契约保持不变：调用方要靠它区分「今天没同步」与
     * 「有旧快照」，不能被这个便捷方法悄悄放宽。
     */
    suspend fun loadLatestSnapshot(): DailyScheduleSnapshot? =
        dailyStore.data.first().snapshot?.toDomain()

    override suspend fun isActivitySigned(activityId: String): Boolean =
        dailyStore.data.first().signed.containsKey(activityId)

    /**
     * 记下一条已签记录。**按 activityId 永久保留**：跨窗口、跨天的重复提交都靠它挡住，
     * 清掉等于把「已签」记忆清零。
     */
    override suspend fun markActivitySigned(record: SignRecord) {
        dailyStore.updateData {
            it.copy(signed = it.signed + (record.activityId to SignRecordDto.from(record)))
        }
        runtimeNotifier.notifySigned()
    }

    // ------------------------------------------------------------ 运行时账本

    /** 读一次账本。缺文件 = 冷启动初值（正常状态）；文件在但读不出来 = CorruptionException。 */
    suspend fun loadDutyRuntime(): DutyRuntimeLedger = runtimeStore.data.first().toDomain()

    /**
     * 读改写账本：把 [transform] 的结果落盘，并**同时**推给进程内的 [runtimeNotifier]。
     *
     * 为什么更新与推送必须成对：只落盘不推送，界面要等下一次 DataStore 发射才更新；
     * 只推送不落盘，进程被杀后界面与真相分叉。两件事写在同一个地方，调用点漏不掉。
     */
    suspend fun updateDutyRuntime(
        transform: (DutyRuntimeLedger) -> DutyRuntimeLedger,
    ): DutyRuntimeLedger {
        val updated = runtimeStore.updateData { transform(it.toDomain()).let(DutyRuntimeEnvelope::from) }
        val ledger = updated.toDomain()
        runtimeNotifier.publish(ledger)
        return ledger
    }

    /** 进程内实时账本（冷启动时为初值，读一次 [loadDutyRuntime] 之后就是真相）。 */
    val dutyRuntimeLive: StateFlow<DutyRuntimeLedger> get() = runtimeNotifier.ledger

    /** 进程内已签记录版本号：签上课程立刻推送，供首页及时更新已签计数与「已完成」态。 */
    val signedRevisionLive: StateFlow<Long> get() = runtimeNotifier.signedRevision

    /** 把进程内推送对齐到落盘值。冷启动的第一件事。 */
    suspend fun syncDutyRuntimeNotifier(): DutyRuntimeLedger {
        val ledger = loadDutyRuntime()
        runtimeNotifier.publish(ledger)
        return ledger
    }

    /**
     * 凭据被判无效：清掉密文，并尽力记一条日事件。
     *
     * 清凭据是这条路径上唯一不可省的动作，所以先做；随后的日志写入失败不影响它 ——
     * 事件库只作展示，让它拦住「必须清掉的废密文」是本末倒置。
     */
    override suspend fun onCredentialsInvalidated(reason: String) {
        credentials.clear()
        try {
            appendDailyEvent(
                DailyEvent(
                    atEpochMillis = System.currentTimeMillis(),
                    kind = EVENT_CRED_INVALIDATED,
                    detail = reason,
                ),
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 见上：事件库坏了不是这里该处理的问题。
        }
    }

    override suspend fun loadCredential(): CredentialLoad = credentials.load()

    /**
     * 设备标识：第一次生成后写进配置库，之后每个实例都读到同一个值。
     *
     * 生成与读改写放进同一次 updateData，并发调用不会各自生成一个。
     */
    override suspend fun getOrCreateDeviceId(): String {
        val envelope = configStore.updateData { current ->
            if (current.deviceId.isNullOrBlank()) current.copy(deviceId = newDeviceId()) else current
        }
        return requireNotNull(envelope.deviceId) { "设备标识写入后仍为空" }
    }

    override suspend fun appendDailyEvent(event: DailyEvent) {
        val day = dateToIso(localDateOf(event.atEpochMillis))
        eventsStore.updateData { current ->
            val existing = current.days[day].orEmpty()
            current.copy(days = current.days + (day to (existing + DailyEventDto.from(event))))
        }
    }

    /** 某天的事件 + 当天记下的已签活动（按 [zoneId] 把时间戳换算成日期）。 */
    override suspend fun loadDailySummary(date: LocalDate): DailySummary {
        val key = dateToIso(date)
        val events = eventsStore.data.first().days[key].orEmpty().map { it.toDomain() }
        val signed = dailyStore.data.first().signed.values
            .filter { localDateOf(it.signedAtEpochMillis) == date }
            .map { it.activityId }
            .sorted()
        return DailySummary(date = date, events = events, signedActivityIds = signed)
    }

    // ------------------------------------------------------------ 签到失败事实

    /**
     * 记录一条失败：按 activityId 幂等更新，合并规则见 [SignFailures.merge]。
     *
     * 手动测试来源照常落盘（保留给排查），但 [loadSignFailures] 永远不把它返回给用户可见查询。
     */
    override suspend fun recordSignFailure(failure: SignFailure) {
        writeSignFailure(failure, resetExisting = false)
    }

    /**
     * 只写保留前缀的 debug 注入失败（#253）。
     *
     * 复用 [recordSignFailure] 的幂等合并（[SignFailures.merge]），但拒绝任何不带
     * [DEBUG_INJECT_ACTIVITY_PREFIX] 的 ID —— 注入入口在结构上无法覆盖真实失败。
     *
     * 注入写入时会重置同 ID 的既有注入记录。否则第一次
     * 「模拟补签成功 / 模拟活动过期」之后，[SignFailures.merge] 会保留终态与
     * `prompted=true`，第二次注入就再也回不到可见的 `OPEN`。删除只作用于这个
     * 保留前缀，真实失败不受影响。
     *
     * release 构建不会调用到这里（入口由 `BuildConfig.DEBUG` 守卫）。
     */
    suspend fun recordInjectedSignFailure(failure: SignFailure) {
        require(failure.activityId.startsWith(DEBUG_INJECT_ACTIVITY_PREFIX)) {
            "注入失败必须使用保留前缀 $DEBUG_INJECT_ACTIVITY_PREFIX"
        }
        writeSignFailure(failure, resetExisting = true)
    }

    private suspend fun writeSignFailure(failure: SignFailure, resetExisting: Boolean) {
        failuresStore.updateData { current ->
            val base = if (resetExisting && current.failures.containsKey(failure.activityId)) {
                current.copy(failures = current.failures - failure.activityId)
            } else {
                current
            }
            // 清理策略：更早日期且已经终结（RESOLVED / EXPIRED）的记录不再有任何读取用途，
            // 留着只会让这个第五个物理文件随学期只增不减。OPEN 记录保留到活动结束，
            // 跨天仍有效的失败不能被清掉。
            val today = localDateOf(failure.occurredAtEpochMillis)
            val retained = base.failures.filterValues { dto ->
                val existing = dto.toDomain()
                existing.status == SignFailureStatus.OPEN ||
                    !localDateOf(existing.occurredAtEpochMillis).isBefore(today)
            }
            val merged = SignFailures.merge(retained[failure.activityId]?.toDomain(), failure)
            base.copy(failures = retained + (failure.activityId to SignFailureDto.from(merged)))
        }
    }

    /**
     * 只删除注入失败，真实失败一律保留（#253「清除注入」）。
     *
     * 幂等：没有可删的记录时返回 0，且不写盘。
     */
    suspend fun clearInjectedSignFailures(): Int {
        var removed = 0
        failuresStore.updateData { current ->
            val injected = current.failures.keys
                .filter { it.startsWith(DEBUG_INJECT_ACTIVITY_PREFIX) }
            removed = injected.size
            if (injected.isEmpty()) {
                current
            } else {
                current.copy(failures = current.failures - injected.toSet())
            }
        }
        return removed
    }

    override suspend fun markSignFailureResolved(activityId: String) {
        updateFailureStatus(activityId, SignFailureStatus.RESOLVED)
    }

    override suspend fun markSignFailureExpired(activityId: String) {
        updateFailureStatus(activityId, SignFailureStatus.EXPIRED)
    }

    /**
     * debug 注入专用（#253）：把一条注入事实标成已解决，返回是否真的发生变更。
     *
     * 拒绝非保留前缀的 ID，避免调试动作碰到真实失败。
     */
    suspend fun markInjectedSignFailureResolved(activityId: String): Boolean {
        if (!activityId.startsWith(DEBUG_INJECT_ACTIVITY_PREFIX)) return false
        return updateFailureStatus(activityId, SignFailureStatus.RESOLVED)
    }

    /**
     * debug 注入专用（#253）：把一条仍 `OPEN` 的注入事实标成已过期，返回是否真的变更。
     *
     * 只处理 `OPEN`，与生产侧的 [loadSignFailuresExpiringOverdue] 口径一致；已经
     * RESOLVED 的记录不会被翻成 EXPIRED，界面上的条数才对得上。
     */
    suspend fun markInjectedSignFailureExpired(activityId: String): Boolean {
        if (!activityId.startsWith(DEBUG_INJECT_ACTIVITY_PREFIX)) return false
        val existing = signFailureById(activityId) ?: return false
        if (existing.status != SignFailureStatus.OPEN) return false
        return updateFailureStatus(activityId, SignFailureStatus.EXPIRED)
    }

    /**
     * 读回单条失败事实（含 RESOLVED / EXPIRED 等不可见状态）。
     *
     * 只给 debug 注入确认「写进去的事实现在是什么状态」用（#253），不参与用户可见查询。
     */
    suspend fun signFailureById(activityId: String): SignFailure? =
        failuresStore.data.first().failures[activityId]?.toDomain()

    override suspend fun markSignFailurePrompted(activityId: String) {
        failuresStore.updateData { current ->
            val existing = current.failures[activityId] ?: return@updateData current
            current.copy(
                failures = current.failures +
                    (activityId to SignFailureDto.from(existing.toDomain().copy(prompted = true))),
            )
        }
    }

    /** 当天全部失败 + 更早日期里仍 OPEN 且未过期的记录；手动测试来源永不返回。 */
    override suspend fun loadSignFailures(date: LocalDate, nowEpochMillis: Long): List<SignFailure> =
        SignFailures.visible(
            failuresStore.data.first().failures.values.map { it.toDomain() },
            date = date,
            nowEpochMillis = nowEpochMillis,
            zoneId = zoneId,
        )

    /** 变更状态；返回是否真的写入（记录不存在或已经是该状态时返回 false）。 */
    private suspend fun updateFailureStatus(activityId: String, status: SignFailureStatus): Boolean {
        var changed = false
        failuresStore.updateData { current ->
            val existing = current.failures[activityId] ?: return@updateData current
            if (existing.toDomain().status == status) return@updateData current
            changed = true
            current.copy(
                failures = current.failures +
                    (activityId to SignFailureDto.from(existing.toDomain().copy(status = status))),
            )
        }
        return changed
    }

/**
     * 只读：某一天的全部已签记录，按签署时刻升序（供「记录日志」Tab 回看）。
     *
     * 不经过 [loadDailySummary]：后者只回传 activityId 列表，界面要显示的课程名、
     * 签到方式与教室都在完整记录里。过滤按 [zoneId] 换算成日期，与事件汇总同口径。
     */
    suspend fun loadDailySignRecords(date: LocalDate): List<SignRecord> =
        dailyStore.data.first().signed.values
            .filter { localDateOf(it.signedAtEpochMillis) == date }
            .sortedBy { it.signedAtEpochMillis }
            .map { it.toDomain() }

    /**
     * 全部已签记录（跨天），供课程档案统计「这门课这学期签到了几次」。
     *
     * 只读一份 DataStore；按天逐次读会为了 20 周打出 20 次磁盘读，而这里的量级是几十条。
     * 返回值的日期维度**不在这里展开**：调用方按自己的时区把时间戳换算成日期，
     * 与 [loadDailySummary] 同口径。
     */
    suspend fun loadAllSignRecords(): List<SignRecord> =
        dailyStore.data.first().signed.values
            .sortedBy { it.signedAtEpochMillis }
            .map { it.toDomain() }


    /**
     * 释放这个目录上的 DataStore 实例。
     *
     * 只调 `scope.cancel(); scopeJob.join()` 不足以保证 `FileStorage.activeFiles` 已释放（四个文件共用同一条屏障）：
     * kotlinx-coroutines `JobSupport.finalizeFinishingState` 会先把 `_state` CAS 成终态再跑
     * `invokeOnCompletion`（即 DataStore 写 actor 调 `StorageConnection.close()`），
     * `join()` 快路径可能在这两步之间抢先返回。因此必须再等所有已打开连接的 `close()` 收口。
     * 生产进程内不需要调用；单测靠它「关掉再开一个新实例」来证明数据真的落盘了。
     */
    override fun close() {
        scope.cancel()
        runBlocking { scopeJob.join() }
        while (true) {
            val pending = synchronized(connectionLock) {
                connectionLatches.filter { it.count > 0 }
            }
            if (pending.isEmpty()) break
            pending.forEach { it.await() }
        }
    }

    private fun localDateOf(epochMillis: Long): LocalDate =
        Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalDate()

    /** MAC 形态的设备标识；首字节置本地管理位，避免与真实网卡撞号。 */
    private fun newDeviceId(): String {
        val bytes = ByteArray(6)
        SECURE_RANDOM.nextBytes(bytes)
        bytes[0] = (((bytes[0].toInt() and 0xFF) and 0xFC) or 0x02).toByte()
        return bytes.joinToString(":") { String.format("%02X", it.toInt() and 0xFF) }
    }

    /**
     * 落盘序列化器：**缺文件走 [defaultValue]，有文件但读不出来一律抛 [CorruptionException]**。
     *
     * 关键区别是 defaultValue 只在文件不存在时被 DataStore 使用；一旦文件在盘上，
     * [readFrom] 的任何失败都必须冒出来。把解析失败吞成 defaultValue 就正好取消了这个区别。
     */
    private class StoreSerializer<T : Any>(
        private val storeName: String,
        initial: T,
    ) : Serializer<T> {

        override val defaultValue: T = initial

        override suspend fun readFrom(input: InputStream): T {
            val text = try {
                input.readBytes().toString(Charsets.UTF_8)
            } catch (e: Exception) {
                throw CorruptionException("读取 " + storeName + " 失败", e)
            }
            return try {
                if (defaultValue is ConfigEnvelope) {
                    // v1 到 v8 分流：先看根对象有没有版本字段，再**严格**解码对应版本。
                    // 绝不给 schemaVersion / dutyEnabled 默认值 —— 缺字段必须炸。
                    val obj = STORE_JSON.parseToJsonElement(text).jsonObject
                    val envelope = if (obj.containsKey("schemaVersion") || obj.containsKey("dutyEnabled")) {
                        when (val version = obj["schemaVersion"]?.toString()?.toIntOrNull()) {
                            CURRENT_SCHEMA_VERSION ->
                                STORE_JSON.decodeFromJsonElement(ConfigEnvelope.serializer(), obj)
                            // #98：v2 是片区表时代，读出来后展开成教室表，值守开关原样带走。
                            2 -> ConfigEnvelope.fromV2(
                                STORE_JSON.decodeFromJsonElement(LegacyConfigEnvelopeV2.serializer(), obj),
                            )
                            // v3 是「有教室表但没有确认清单」的时代：补空清单，全部回到待确认。
                            3 -> ConfigEnvelope.fromV3(
                                STORE_JSON.decodeFromJsonElement(LegacyConfigEnvelopeV3.serializer(), obj),
                            )
                            // v4：先清旧片区默认点，再把已确认的非内置单间收成手动绑定。
                            4 -> ConfigEnvelope.fromV4(
                                STORE_JSON.decodeFromJsonElement(LegacyConfigEnvelopeV4.serializer(), obj),
                            )
                            // v5 少了「只在有课时运行 / 签上后通知我」两个开关：补 true，再收口单间表。
                            5 -> ConfigEnvelope.fromV5(
                                STORE_JSON.decodeFromJsonElement(LegacyConfigEnvelopeV5.serializer(), obj),
                            )
                            // v6 还没有 manualBindings：已确认的非内置单间收成 EXACT_NAME，内置 15 栋覆盖丢掉。
                            6 -> ConfigEnvelope.fromV6(
                                STORE_JSON.decodeFromJsonElement(LegacyConfigEnvelopeV6.serializer(), obj),
                            )
                            // v7 有 manualBindings，但坐标可能仍是旧版「标注点纠偏一次」的值（#188）。
                            7 -> ConfigEnvelope.fromV7(
                                STORE_JSON.decodeFromJsonElement(ConfigEnvelope.serializer(), obj),
                            )
                            else -> error("不支持的配置 schemaVersion：" + version)
                        }
                    } else {
                        ConfigEnvelope.fromV1(
                            STORE_JSON.decodeFromJsonElement(LegacyConfigEnvelopeV1.serializer(), obj),
                        )
                    }
                    @Suppress("UNCHECKED_CAST")
                    envelope as T
                } else {
                    STORE_JSON.decodeFromString(deserializer(), text)
                }
            } catch (e: Exception) {
                throw CorruptionException(storeName + " 内容无法解析（已损坏或被截断）", e)
            }
        }

        @Suppress("UNCHECKED_CAST")
        private fun deserializer(): kotlinx.serialization.DeserializationStrategy<T> =
            when (defaultValue) {
                is ConfigEnvelope -> ConfigEnvelope.serializer()
                is DailyStateEnvelope -> DailyStateEnvelope.serializer()
                is DailyEventsEnvelope -> DailyEventsEnvelope.serializer()
                is DutyRuntimeEnvelope -> DutyRuntimeEnvelope.serializer()
                is SignFailureEnvelope -> SignFailureEnvelope.serializer()
                else -> error("未注册的存储类型：" + defaultValue::class.qualifiedName)
            } as kotlinx.serialization.DeserializationStrategy<T>

        override suspend fun writeTo(t: T, output: OutputStream) {
            val encoded = when (t) {
                is ConfigEnvelope -> STORE_JSON.encodeToString(ConfigEnvelope.serializer(), t)
                is DailyStateEnvelope -> STORE_JSON.encodeToString(DailyStateEnvelope.serializer(), t)
                is DailyEventsEnvelope -> STORE_JSON.encodeToString(DailyEventsEnvelope.serializer(), t)
                is DutyRuntimeEnvelope -> STORE_JSON.encodeToString(DutyRuntimeEnvelope.serializer(), t)
                is SignFailureEnvelope -> STORE_JSON.encodeToString(SignFailureEnvelope.serializer(), t)
                else -> error("未注册的存储类型：" + t::class.qualifiedName)
            }
            output.write(encoded.toByteArray(Charsets.UTF_8))
            output.flush()
        }
    }

    companion object {
        /** 状态目录名（相对 filesDir）。 */
        const val DIR_NAME: String = "signer_state"

        const val CONFIG_FILE: String = "signer-config.json"

        /**
         * 当前配置文件的显式 schema 版本；写入时由 [saveConfig] 盖上。
         *
         * v3 = 教室表（#98）；v4 = 教室表 + 确认清单。
         * v5 = 还没有「只在有课时运行 / 签上后通知我」。
         * v6 = 有这两个开关，但还没有手动绑定。
         * v7 = manualBindings。旧版本读入时清掉内置 15 栋的历史单间覆盖，
         * 已确认的非内置单间收成 EXACT_NAME 手动绑定。
         * v8 = 当前版本：手动选点基准面统一（#188）。v6/v7 落盘中能精确识别的
         * 「标注点纠偏一次」坐标在读盘时还原成地图原始点；其余坐标原样保留。
         */
        const val CURRENT_SCHEMA_VERSION: Int = 8
        const val DAILY_FILE: String = "signer-daily.json"
        const val EVENTS_FILE: String = "signer-events.json"

        /** 运行时账本的**第四个物理文件**：与配置 / 快照 / 日志分开放。 */
        const val RUNTIME_FILE: String = "signer-runtime.json"

        /** 签到失败事实的**第五个物理文件**：它坏了只影响失败提醒，不牵连已签去重。 */
        const val FAILURES_FILE: String = "signer-failures.json"

        /**
         * debug 注入失败的 activityId 保留前缀（#253）。
         *
         * 真实活动的 activityId 由教务下发，不会带这个前缀；「清除注入」也只删它。
         */
        const val DEBUG_INJECT_ACTIVITY_PREFIX: String = "debug-inject-"

        /** 凭据被判无效时写进日事件的类型。 */
        const val EVENT_CRED_INVALIDATED: String = "cred_invalidated"

        /** 严格模式：多余键与缺失非空键都当损坏，避免 schema 漂移被静默容忍。 */
        private val STORE_JSON = Json {
            ignoreUnknownKeys = false
            encodeDefaults = true
        }

        private val SECURE_RANDOM = SecureRandom()
    }
}
