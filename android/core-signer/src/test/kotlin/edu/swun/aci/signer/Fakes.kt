package edu.swun.aci.signer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

/** 4 个接缝的内存测试替身，供行为契约测试验证可观察输出。 */
class FakeClock(
    var epochMillis: Long = DEFAULT_EPOCH_MILLIS,
    var localDateTime: LocalDateTime = DEFAULT_LOCAL_DATETIME,
) : Clock {

    override fun nowEpochMillis(): Long = epochMillis

    override fun currentLocalDateTime(): LocalDateTime = localDateTime

    /** 把「墙上时间」与「本地时刻」一起推进（两者必须同步，否则窗口与计时会打架）。 */
    fun advanceMillis(delta: Long) {
        epochMillis += delta
        localDateTime = localDateTime.plusNanos(delta * 1_000_000L)
    }

    fun advanceMinutes(minutes: Long) = advanceMillis(minutes * 60_000L)

    fun setLocal(local: LocalDateTime) {
        localDateTime = local
        epochMillis = local.atZone(CST).toInstant().toEpochMilli()
    }

    companion object {
        /** 东八区。所有「本地时刻 <-> epoch」的换算都只认它。 */
        val CST: ZoneOffset = ZoneOffset.ofHours(8)

        /** 2026-11-26 18:00 +08:00（周四，第 13 周）的**真实**毫秒值。 */
        val DEFAULT_LOCAL_DATETIME: LocalDateTime = LocalDateTime.of(2026, 11, 26, 18, 0, 0)

        /** 与 [DEFAULT_LOCAL_DATETIME] 对应的东八区毫秒值，须在 init 中保持一致。 */
        val DEFAULT_EPOCH_MILLIS: Long =
            DEFAULT_LOCAL_DATETIME.atZone(CST).toInstant().toEpochMilli()

        init {
            val recomputed = DEFAULT_LOCAL_DATETIME.atZone(CST).toInstant().toEpochMilli()
            check(DEFAULT_EPOCH_MILLIS == recomputed) {
                "FakeClock 的两个默认值不同步：" + DEFAULT_EPOCH_MILLIS + " != " + recomputed
            }
        }
    }
}

/** 一次被记录的 fetch 调用。 */
data class RecordedCall(val path: String, val method: String, val bodyJson: String?) {

    /** 请求体的结构化形态（按字段断言，不钉 JSON 字节）。 */
    val bodyJsonObject: JsonObject?
        get() = bodyJson?.let { Json.parseToJsonElement(it) as? JsonObject }

    fun bodyField(key: String): String? =
        (bodyJsonObject?.get(key) as? kotlinx.serialization.json.JsonPrimitive)?.content
}

/** 内存页面传输替身：按精确路径优先、其次最长前缀返回预置响应序列（末尾一条常驻）。 */
class FakePageTransport(
    private val responses: MutableMap<String, MutableList<RawProbeResponse>> = mutableMapOf(),
) : PageTransport {

    val calls: MutableList<RecordedCall> = mutableListOf()
    var reloadCount: Int = 0
    var reloadSucceeds: Boolean = true
    var clearCount: Int = 0
    var clearOutcome: CookieClearOutcome = CookieClearOutcome.Clean
    var reloginResult: ReloginResult = ReloginResult.success()
    var reloginCount: Int = 0
    var lastReloginUsername: String? = null
    var offline: Boolean = false

    /** 每次 fetch 之前回调（1-based 调用序号）；用于在指定请求上注入取消等。 */
    var fetchHook: ((path: String, callIndex: Int) -> Unit)? = null

    /** 预置某个路径的响应序列（按顺序消费，最后一条常驻）。 */
    fun respond(path: String, vararg sequence: RawProbeResponse) {
        responses[path] = sequence.toMutableList()
    }

    fun respondOk(path: String, body: String) {
        respond(path, ok(body))
    }

    /** 一次正常的 200 响应（供 respond(...) 序列使用）。 */
    fun ok(body: String): RawProbeResponse = RawProbeResponse(
        200,
        Json.parseToJsonElement(body) as JsonObject,
    )

    /** 模拟传输层失败（弱网）。 */
    fun respondTransportError(path: String) {
        respond(path, RawProbeResponse(-1, null, raw = "EXC: net::ERR_INTERNET_DISCONNECTED"))
    }

    /** 记录一次响应：精确匹配优先，其次最长前缀匹配。 */
    private fun dispatch(path: String): MutableList<RawProbeResponse>? {
        responses[path]?.let { return it }
        return responses.entries
            .filter { (key, _) -> path.startsWith(key) }
            .maxByOrNull { (key, _) -> key.length }
            ?.value
    }

    override suspend fun fetch(path: String, method: String, bodyJson: String?): RawProbeResponse {
        calls.add(RecordedCall(path, method, bodyJson))
        fetchHook?.invoke(path, calls.size)
        if (offline) {
            return RawProbeResponse(-1, null, raw = "EXC: offline", exc = "offline")
        }
        val queue = dispatch(path)
            ?: return RawProbeResponse(404, null, raw = "no fixture for " + path)
        return if (queue.size > 1) queue.removeAt(0) else queue.first()
    }

    override suspend fun reloadJwcIndex(): Boolean {
        reloadCount += 1
        return reloadSucceeds
    }

    override suspend fun clearAuthSessionPreservingRushi(): CookieClearOutcome {
        clearCount += 1
        return clearOutcome
    }

    override suspend fun attemptSingleCasRenewLogin(username: String, password: String): ReloginResult {
        reloginCount += 1
        lastReloginUsername = username
        return reloginResult
    }

    fun callsTo(path: String): List<RecordedCall> = calls.filter { it.path.startsWith(path) }
}

/** 内存状态存储替身（支持分别注入落盘与日事件失败）。 */
class InMemoryStateStore(
    var config: SignerConfig = SignerConfig.builtIn().withRoomsConfirmed(),
) : StateStore {

    val signed: MutableMap<String, SignRecord> = mutableMapOf()
    val failures: MutableMap<String, SignFailure> = linkedMapOf()
    val events: MutableList<DailyEvent> = mutableListOf()
    val snapshots: MutableMap<LocalDate, DailyScheduleSnapshot> = mutableMapOf()
    var credentialInvalidations: MutableList<String> = mutableListOf()
    var credential: CredentialLoad = CredentialLoad.Absent
    var deviceId: String? = null
    var deviceIdCalls: Int = 0
    var failOnMarkSigned: Boolean = false
    /** 模拟「快照写不进去」（磁盘满 / DataStore 损坏）：[saveDailySchedule] 抛异常。 */
    var failOnSaveSchedule: Boolean = false
    var saveScheduleCalls: Int = 0
    var failOnAppendEvent: Boolean = false
    var markSignedCalls: Int = 0
    var recordFailureCalls: Int = 0
    var failOnRecordFailure: Boolean = false
    var configSaves: Int = 0

    override suspend fun loadConfig(): SignerConfig = config

    override suspend fun saveConfig(config: SignerConfig) {
        configSaves += 1
        this.config = config
    }

    override suspend fun saveDailySchedule(snapshot: DailyScheduleSnapshot) {
        saveScheduleCalls += 1
        if (failOnSaveSchedule) throw IllegalStateException("排期快照写入失败（测试注入）")
        snapshots[snapshot.date] = snapshot
    }

    override suspend fun loadDailySchedule(date: LocalDate): DailyScheduleSnapshot? = snapshots[date]

    override suspend fun isActivitySigned(activityId: String): Boolean = signed.containsKey(activityId)

    override suspend fun markActivitySigned(record: SignRecord) {
        markSignedCalls += 1
        if (failOnMarkSigned) throw IllegalStateException("状态落盘失败（测试注入）")
        signed[record.activityId] = record
    }

    override suspend fun onCredentialsInvalidated(reason: String) {
        credentialInvalidations.add(reason)
    }

    override suspend fun loadCredential(): CredentialLoad = credential

    override suspend fun getOrCreateDeviceId(): String {
        deviceIdCalls += 1
        return deviceId ?: ("dev_test_" + (deviceIdCalls)).also { deviceId = it }
    }

    override suspend fun appendDailyEvent(event: DailyEvent) {
        if (failOnAppendEvent) throw IllegalStateException("日事件写入失败（测试注入）")
        events.add(event)
    }

    override suspend fun loadDailySummary(date: LocalDate): DailySummary =
        DailySummary(date = date, events = events.toList(), signedActivityIds = signed.keys.toList())

    override suspend fun recordSignFailure(failure: SignFailure) {
        recordFailureCalls += 1
        if (failOnRecordFailure) throw IllegalStateException("失败事实写入失败（测试注入）")
        failures[failure.activityId] = SignFailures.merge(failures[failure.activityId], failure)
    }

    override suspend fun markSignFailureResolved(activityId: String) {
        failures[activityId]?.let { failures[activityId] = it.copy(status = SignFailureStatus.RESOLVED) }
    }

    override suspend fun markSignFailureExpired(activityId: String) {
        failures[activityId]?.let { failures[activityId] = it.copy(status = SignFailureStatus.EXPIRED) }
    }

    override suspend fun markSignFailurePrompted(activityId: String) {
        failures[activityId]?.let { failures[activityId] = it.copy(prompted = true) }
    }

    override suspend fun loadSignFailures(date: LocalDate, nowEpochMillis: Long): List<SignFailure> =
        SignFailures.visible(failures.values, date, nowEpochMillis, FakeClock.CST)

    fun eventsOf(kind: String): List<DailyEvent> = events.filter { it.kind == kind }
}

/** 一条被记录的通知（已脱敏的标题/正文原样保留，供「身份不泄漏」断言用）。 */
data class RecordedNotification(
    val channel: Channel,
    val kind: AlertKind?,
    val title: String,
    val body: String,
    val silent: Boolean = false,
    val deepLink: DeepLinkTarget? = null,
) {
    enum class Channel { FOREGROUND, SCHEDULE_SUMMARY, HIGH_PRIORITY }
}

/** 记录型通知实现。三档渠道分开记，断言时按档位过滤。 */
class RecordingNotifier : Notifier {

    val notifications: MutableList<RecordedNotification> = mutableListOf()
    var foregroundStatus: Pair<String, String?>? = null
    var lastForegroundAt: String? = null
    var foregroundUpdates: Int = 0
    var foregroundClears: Int = 0
    var publishedAttempts: Int? = null

    override fun publishNotifyContext(
        course: String?,
        room: String?,
        time: String?,
        method: String?,
        allowed: String?,
        attempts: Int?,
        phase: String?,
        reset: Boolean,
    ) {
        if (attempts != null) publishedAttempts = attempts
    }

    override fun updateForegroundStatus(courseName: String, roomName: String?, lastPollAt: String) {
        foregroundStatus = courseName to roomName
        lastForegroundAt = lastPollAt
        foregroundUpdates += 1
        notifications.add(
            RecordedNotification(
                channel = RecordedNotification.Channel.FOREGROUND,
                kind = null,
                title = courseName,
                body = lastPollAt,
            ),
        )
    }

    override fun clearForegroundStatus() {
        foregroundStatus = null
        foregroundClears += 1
    }

    override fun postScheduleSummary(title: String, body: String, silent: Boolean) {
        notifications.add(
            RecordedNotification(
                channel = RecordedNotification.Channel.SCHEDULE_SUMMARY,
                kind = null,
                title = title,
                body = body,
                silent = silent,
            ),
        )
    }

    override fun postHighPriorityAlert(kind: AlertKind, title: String, body: String, deepLink: DeepLinkTarget?) {
        notifications.add(
            RecordedNotification(
                channel = RecordedNotification.Channel.HIGH_PRIORITY,
                kind = kind,
                title = title,
                body = body,
                deepLink = deepLink,
            ),
        )
    }

    fun alerts(kind: AlertKind): List<RecordedNotification> =
        notifications.filter { it.channel == RecordedNotification.Channel.HIGH_PRIORITY && it.kind == kind }

    fun summaries(): List<RecordedNotification> =
        notifications.filter { it.channel == RecordedNotification.Channel.SCHEDULE_SUMMARY }

    /** 所有通知的自由文本（标题 + 正文），供「身份不泄漏」断言逐条扫描。 */
    fun allText(): List<String> = notifications.flatMap { listOf(it.title, it.body) }
}

/** 合成身份值：只用于证明它们**不会**出现在任何文案里。 */
const val FAKE_STUDENT_ID: String = "209900000001"
const val FAKE_NAME: String = "测试姓名"
const val FAKE_PASSWORD: String = "test-only-password"

/** 用户信息响应里故意带上姓名与学号：脱敏必须发生在下游。 */
fun userInfoJson(): String =
    """{"code":200,"data":{"usertype":"90001","xh":"$FAKE_STUDENT_ID","xm":"$FAKE_NAME"}}"""

/** lesson/queryCurrentLesson 的一条活动。 */
fun activityJson(activityId: String, isEnd: Boolean, createTime: String = "2026-11-26T09:00:00+08:00"): String =
    """{"code":200,"data":{"activityList":[
        {"activityId":"$activityId","isEnd":$isEnd,"createTime":"$createTime"}
    ]}}"""

/**
 * 测试专用：把配置里现有教室全部标成「已确认」。
 *
 * 生产默认是一间都没确认（全部拒签），而绝大多数编排 / 提交用例考的是签到链路本身，
 * 不是确认闸门 —— 闸门另有专门用例（RoomScanContractTest）。
 * 只确认**已有**教室：扫描新并入的教室仍然待确认，待配相关用例不受影响。
 */
/**
 * 测试配置：默认塞进 [SampleRooms] 的教室表并把它们全部标成已确认。
 *
 * 生产侧的内置教室表已删除（[RoomRegistry.builtIn] 现在返回空表），但「有教室且都确认过」
 * 这条链路仍要测，所以夹具默认从 [SampleRooms] 取；只想要空表就 `SignerConfig.builtIn()`
 * 再加 `copy(rooms = emptyList())`。
 */
fun SignerConfig.withRoomsConfirmed(rooms: List<RoomRule> = SampleRooms.rooms): SignerConfig =
    copy(
        rooms = rooms,
        confirmedRooms = rooms.map { it.jasmc }.toSet(),
        // 夹具的兜底点与删除前的内置表一致（开着的旧 BW/BX 点），
        // 「允许兜底时必须签」这类用例依赖它存在。
        fallback = FallbackRule(
            enabled = true,
            latitude = 30.568142,
            longitude = 103.969406,
            accuracy = 30,
        ),
    )

// ---------------------------------------------------------------- 登录落地测试替身

/** 凭据库替身：可注入三态、指定第几次 save 失败，并把写入顺序记进共享 journal。 */
class FakeCredentialVault(
    var loadResult: CredentialLoad = CredentialLoad.Absent,
    /** 1-based：这些次序的 save 调用返回 false（模拟本机加密存储不可用）。 */
    var failOnSaveCalls: Set<Int> = emptySet(),
    private val journal: MutableList<String>? = null,
) : CredentialVault {

    var stored: StoredCredential? = null
    var saveCalls: Int = 0
    var clearCalls: Int = 0
    val saved: MutableList<StoredCredential> = mutableListOf()

    override fun load(): CredentialLoad {
        journal?.add("vault.load")
        return loadResult
    }

    override fun save(username: String, password: String): Boolean {
        saveCalls += 1
        journal?.add("vault.save:" + username)
        if (saveCalls in failOnSaveCalls) return false
        val credential = StoredCredential(username, password)
        stored = credential
        saved.add(credential)
        return true
    }

    override fun clear() {
        clearCalls += 1
        journal?.add("vault.clear")
        stored = null
    }

    override fun hasCredential(): Boolean = stored != null
}

/** 整学期缓存替身：三态读取、记录 save/clear，可注入 save 抛出（含取消）。 */
class FakeSemesterCache(
    var loadResult: SemesterCacheLoad = SemesterCacheLoad.Absent,
    private val journal: MutableList<String>? = null,
) : SemesterCachePort {

    data class SaveCall(
        val schedule: SemesterSchedule,
        val term: String,
        val week: Int,
        val nowEpochMillis: Long,
        val teacherEnrichmentAttempted: Boolean,
    )

    val saved: MutableList<SaveCall> = mutableListOf()
    var clearCalls: Int = 0
    var loadCalls: Int = 0
    var failOnSave: Throwable? = null

    override suspend fun load(): SemesterCacheLoad {
        loadCalls += 1
        journal?.add("cache.load")
        return loadResult
    }

    override suspend fun save(
        plan: SemesterSchedule,
        term: String,
        week: Int,
        nowEpochMillis: Long,
        teacherEnrichmentAttempted: Boolean,
    ) {
        journal?.add("cache.save")
        failOnSave?.let { throw it }
        saved.add(SaveCall(plan, term, week, nowEpochMillis, teacherEnrichmentAttempted))
    }

    override suspend fun clear() {
        clearCalls += 1
        journal?.add("cache.clear")
    }
}

/** 运行日志替身。 */
class RecordingRunLog : RunLog {
    val lines: MutableList<String> = mutableListOf()
    override fun append(text: String) {
        lines.add(text)
    }
}

/** 登录阶段替身。 */
class RecordingLoginProgress : LoginProgress {
    val phases: MutableList<LoginPhase> = mutableListOf()
    override fun onPhase(phase: LoginPhase) {
        phases.add(phase)
    }
}

/** 清业务会话替身：可返回残留，也可在指定次序抛异常。 */
class FakeSessionScrubber(
    var outcome: CookieClearOutcome = CookieClearOutcome.Clean,
    private val journal: MutableList<String>? = null,
) : SessionScrubber {

    var calls: Int = 0
    var throwOnCall: Int? = null

    /** 按调用次序抛出的任意异常（1-based）；用来验证取消不会被当成普通失败。 */
    var exceptionOnCall: Map<Int, Throwable> = emptyMap()

    /** 按调用次序返回的结局（1-based）；用完后回落到 [outcome]。 */
    var outcomes: List<CookieClearOutcome> = emptyList()

    override suspend fun clearAuthSessionPreservingRushi(): CookieClearOutcome {
        calls += 1
        journal?.add("scrub")
        exceptionOnCall[calls]?.let { throw it }
        if (throwOnCall == calls) throw IllegalStateException("清业务会话失败（测试注入）")
        return outcomes.getOrNull(calls - 1) ?: outcome
    }
}
