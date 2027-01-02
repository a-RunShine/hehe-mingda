package edu.swun.aci.app.update

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 拉取清单失败的简短分类，用来给关于页「检查更新」行一句可读的结果。 */
enum class UpdateFetchFailure {
    /** 连接或读取超时。 */
    TIMEOUT,
    /** 连不上网 / 域名解析失败 / 连接被拒。 */
    NETWORK,
    /** HTTP 状态码不是 200。 */
    HTTP_STATUS,
    /** 响应过大、空响应或清单解析失败。 */
    PARSE,
}

/** 端口调用的结果：成功带清单，失败带简短原因，不抛异常。 */
sealed interface UpdateFetchResult {
    data class Success(val manifest: UpdateManifest) : UpdateFetchResult
    data class Failure(val reason: UpdateFetchFailure) : UpdateFetchResult
}

/** 清单获取端口：生产走 GitHub，测试注入固定夹具，界面与逻辑都不依赖网络实现。 */
fun interface UpdateManifestPort {
    /**
     * 拉取并解析 `latest.json`。
     *
     * 任何失败（超时、网络、非 200、空响应、解析失败）都以 [UpdateFetchResult.Failure]
     * 返回，不抛异常。
     */
    fun fetch(): UpdateFetchResult
}

/** 检查更新在轻量偏好容器里的四个记录；接口化是为了单测用内存实现。 */
interface UpdateCheckStore {
    var lastCheckAtMillis: Long?
    var availableManifest: UpdateManifest?
    var snoozedVersionCode: Int?
    var snoozedAtMillis: Long?
}

/** 关于页 / 冷启动共用的检查状态。 */
enum class UpdateCheckPhase {
    IDLE,
    CHECKING,
    UP_TO_DATE,
    AVAILABLE,
    FAILED,
}

data class UpdateUiState(
    val phase: UpdateCheckPhase = UpdateCheckPhase.IDLE,
    /** 最近一次已知的新版本；可跨重启保留，用于关于页「有新版本」。 */
    val available: UpdateManifest? = null,
    /** 本次需要弹的一次性对话框；宿主消费后由 [UpdateChecker.consumePrompt] 清空。 */
    val prompt: UpdateManifest? = null,
    /** 最近一次失败的简短原因；只在 [UpdateCheckPhase.FAILED] 时有意义。 */
    val failure: UpdateFetchFailure? = null,
    /** 最近一次成功检查的时间；用于「已是最新 · N 分钟前检查」这类相对时间。 */
    val lastCheckAtMillis: Long? = null,
)

/**
 * 检查更新的唯一状态机（#361）。
 *
 * - 冷启动受 15 分钟节流；手动检查绕过节流，但同一时刻只允许一个请求在跑；
 * - 只有拿到有效响应才记录 `lastCheckAtMillis`；失败保留旧值，避免一次网络抖动锁死 15 分钟；
 * - 冷启动请求在跑时用户点手动检查：不重复发请求，而是把这次挂起的检查升级为手动语义，
 *   请求结束后照常弹框（包括已「以后再说」的版本）；
 * - 发现新版本按 `versionCode` 比较；自动弹窗受 7 天「以后再说」冷却，手动检查不受；
 * - 失败只把状态记为 [UpdateCheckPhase.FAILED] 并保留原因与已知新版本，不抛异常，
 *   也不碰签到 / 值守状态。
 */
class UpdateChecker(
    private val port: UpdateManifestPort,
    private val store: UpdateCheckStore,
    private val currentVersionCode: Int,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    private val lock = Any()
    private var inFlight = false
    private var manualRequested = false
    private var promptedVersionCode: Int? = null

    var state: UpdateUiState by mutableStateOf(initialState())
        private set

    /** 冷启动入口：节流内不发请求，但把已记录的新版本与待弹状态恢复到界面。 */
    suspend fun checkOnColdStart() {
        val now = nowMillis()
        if (!UpdateCheckPolicy.isColdStartDue(now, store.lastCheckAtMillis)) {
            if (synchronized(lock) { !inFlight }) restoreKnownState(now)
            return
        }
        val start: Boolean
        synchronized(lock) {
            start = !inFlight
            if (start) inFlight = true
        }
        if (start) runCheck(manual = false)
    }

    /** 手动检查：绕过节流，但仍与冷启动检查互斥。 */
    suspend fun checkManually() {
        val start: Boolean
        synchronized(lock) {
            // 挂起一次手动意图：正在跑的请求会读取它并按手动语义呈现结果。
            manualRequested = true
            start = !inFlight
            if (start) inFlight = true
        }
        if (start) runCheck(manual = true)
    }

    /** 宿主展示对话框之前调用，保证同一个版本只弹一次。 */
    fun consumePrompt() {
        val shown = state.prompt ?: return
        promptedVersionCode = shown.versionCode
        state = state.copy(prompt = null)
    }

    /** 「以后再说」/ 「去下载」之后记录该版本与时间，7 天内不再主动弹。 */
    fun snooze(manifest: UpdateManifest) {
        store.snoozedVersionCode = manifest.versionCode
        store.snoozedAtMillis = nowMillis()
        state = state.copy(prompt = null)
    }

    private fun initialState(): UpdateUiState {
        val known = store.availableManifest
        val available = known?.takeIf {
            UpdateCheckPolicy.isNewer(it.versionCode, currentVersionCode)
        }
        if (known != null && available == null) {
            store.availableManifest = null
        }
        return UpdateUiState(
            phase = if (available != null) UpdateCheckPhase.AVAILABLE else UpdateCheckPhase.IDLE,
            available = available,
            lastCheckAtMillis = store.lastCheckAtMillis,
        )
    }

    private fun restoreKnownState(nowMillis: Long) {
        val available = store.availableManifest?.takeIf {
            UpdateCheckPolicy.isNewer(it.versionCode, currentVersionCode)
        }
        val prompt = available?.takeIf {
            promptedVersionCode != it.versionCode && !UpdateCheckPolicy.isSnoozed(
                nowMillis,
                it.versionCode,
                store.snoozedVersionCode,
                store.snoozedAtMillis,
            )
        }
        state = state.copy(
            phase = if (available != null) UpdateCheckPhase.AVAILABLE else state.phase,
            available = available,
            prompt = prompt,
            lastCheckAtMillis = store.lastCheckAtMillis,
        )
    }

    private suspend fun runCheck(manual: Boolean) {
        try {
            state = state.copy(phase = UpdateCheckPhase.CHECKING, failure = null)
            val result = fetchSilently()
            val now = nowMillis()
            // 请求期间若用户点了手动检查，就地把这次结果升级为手动语义，不静默吞掉点击。
            val pendingManual = drainManualRequest()
            val treatAsManual = manual || pendingManual
            when (result) {
                is UpdateFetchResult.Failure -> {
                    // 失败不推进 lastCheckAtMillis：下次冷启动还会重试，不被一次抖动锁 15 分钟。
                    state = state.copy(
                        phase = UpdateCheckPhase.FAILED,
                        failure = result.reason,
                    )
                }

                is UpdateFetchResult.Success -> {
                    val fetched = result.manifest
                    store.lastCheckAtMillis = now
                    val available = fetched.takeIf {
                        UpdateCheckPolicy.isNewer(it.versionCode, currentVersionCode)
                    }
                    store.availableManifest = available
                    if (available == null) {
                        state = UpdateUiState(
                            phase = UpdateCheckPhase.UP_TO_DATE,
                            available = null,
                            prompt = null,
                            lastCheckAtMillis = now,
                        )
                    } else {
                        val prompt = if (treatAsManual || (promptedVersionCode != available.versionCode && !UpdateCheckPolicy.isSnoozed(
                                now,
                                available.versionCode,
                                store.snoozedVersionCode,
                                store.snoozedAtMillis,
                            ))
                        ) {
                            available
                        } else {
                            null
                        }
                        state = UpdateUiState(
                            phase = UpdateCheckPhase.AVAILABLE,
                            available = available,
                            prompt = prompt,
                            lastCheckAtMillis = now,
                        )
                    }
                }
            }
        } finally {
            synchronized(lock) {
                inFlight = false
                manualRequested = false
            }
        }
    }

    private fun drainManualRequest(): Boolean = synchronized(lock) {
        val pending = manualRequested
        manualRequested = false
        pending
    }

    /** 端口按契约不抛异常；这里再兜一层，保证任何实现都不会把失败传进界面。 */
    private suspend fun fetchSilently(): UpdateFetchResult = try {
        withContext(ioDispatcher) { port.fetch() }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        UpdateFetchResult.Failure(UpdateFetchFailure.NETWORK)
    }
}
