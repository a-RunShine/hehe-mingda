package edu.swun.aci.app.update

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 清单获取端口：生产走 GitHub，测试注入固定夹具，界面与逻辑都不依赖网络实现。 */
fun interface UpdateManifestPort {
    /**
     * 拉取并解析 `latest.json`。
     *
     * 任何失败（超时、非 200、空响应、解析失败）都返回 null，不抛异常。
     */
    fun fetch(): UpdateManifest?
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
)

/**
 * 检查更新的唯一状态机（#361）。
 *
 * - 冷启动受 24 小时节流；手动检查绕过节流，但同一时刻只允许一个请求在跑；
 * - 发现新版本按 `versionCode` 比较；自动弹窗受 7 天「以后再说」冷却，手动检查不受；
 * - 失败只把状态记为 [UpdateCheckPhase.FAILED]，不抛异常，也不碰签到 / 值守状态。
 */
class UpdateChecker(
    private val port: UpdateManifestPort,
    private val store: UpdateCheckStore,
    private val currentVersionCode: Int,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    private val inFlight = AtomicBoolean(false)

    var state: UpdateUiState by mutableStateOf(initialState())
        private set

    /** 冷启动入口：节流内不发请求，但把已记录的新版本与待弹状态恢复到界面。 */
    suspend fun checkOnColdStart() {
        val now = nowMillis()
        if (!UpdateCheckPolicy.isColdStartDue(now, store.lastCheckAtMillis)) {
            restoreKnownState(now)
            return
        }
        runCheck(manual = false)
    }

    /** 手动检查：绕过节流，但仍与冷启动检查互斥。 */
    suspend fun checkManually() {
        runCheck(manual = true)
    }

    /** 宿主展示对话框之前调用，保证同一个版本只弹一次。 */
    fun consumePrompt() {
        if (state.prompt != null) state = state.copy(prompt = null)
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
        )
    }

    private fun restoreKnownState(nowMillis: Long) {
        val available = store.availableManifest?.takeIf {
            UpdateCheckPolicy.isNewer(it.versionCode, currentVersionCode)
        }
        val prompt = available?.takeIf {
            !UpdateCheckPolicy.isSnoozed(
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
        )
    }

    private suspend fun runCheck(manual: Boolean) {
        if (!inFlight.compareAndSet(false, true)) return
        state = state.copy(phase = UpdateCheckPhase.CHECKING)
        try {
            val fetched = fetchSilently()
            val now = nowMillis()
            store.lastCheckAtMillis = now
            if (fetched == null) {
                state = state.copy(phase = UpdateCheckPhase.FAILED)
                return
            }
            val available = fetched.takeIf {
                UpdateCheckPolicy.isNewer(it.versionCode, currentVersionCode)
            }
            store.availableManifest = available
            if (available == null) {
                state = UpdateUiState(
                    phase = UpdateCheckPhase.UP_TO_DATE,
                    available = null,
                    prompt = null,
                )
                return
            }
            val prompt = if (manual || !UpdateCheckPolicy.isSnoozed(
                    now,
                    available.versionCode,
                    store.snoozedVersionCode,
                    store.snoozedAtMillis,
                )
            ) {
                available
            } else {
                null
            }
            state = UpdateUiState(
                phase = UpdateCheckPhase.AVAILABLE,
                available = available,
                prompt = prompt,
            )
        } finally {
            inFlight.set(false)
        }
    }

    /** 端口按契约不抛异常；这里再兜一层，保证任何实现都不会把失败传进界面。 */
    private suspend fun fetchSilently(): UpdateManifest? = try {
        withContext(ioDispatcher) { port.fetch() }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}
