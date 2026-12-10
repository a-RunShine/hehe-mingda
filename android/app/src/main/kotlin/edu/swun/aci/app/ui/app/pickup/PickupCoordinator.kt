package edu.swun.aci.app.ui.app.pickup

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 列表里一条包裹的展示状态；明文只由协调器在「已展开」时给出。 */
data class PickupItem(
    val id: String,
    val platform: ParcelPlatform,
    val displayCode: String,
    val masked: Boolean,
    val station: String?,
    val courier: String?,
    val status: ParcelStatus,
)

/** 页面唯一可读的状态：两项计数 + 列表 + 存储损坏标记。 */
data class PickupState(
    val items: List<PickupItem> = emptyList(),
    val pendingCount: Int = 0,
    val pickedUpCount: Int = 0,
    val corrupt: Boolean = false,
)

sealed interface PickupImportOutcome {
    data class Imported(val added: Int, val duplicates: Int) : PickupImportOutcome

    data object EmptyText : PickupImportOutcome

    data object Unrecognized : PickupImportOutcome

    data class StoreFailed(val reason: String) : PickupImportOutcome
}

enum class PickupMarkOutcome {
    MARKED,
    ALREADY_PICKED_UP,
    NOT_FOUND,
    STORE_FAILED,
}

sealed interface PickupClearOutcome {
    data class Cleared(val sessions: ScopedSessionClearResult) : PickupClearOutcome

    data class RecordsFailed(
        val reason: String,
        val sessions: ScopedSessionClearResult,
    ) : PickupClearOutcome
}

/**
 * 快递驿站页唯一依赖的高层接口。
 *
 * 页面只读 [state]、只调下面这几个动作，不直接碰存储、Cookie 或解析器。
 * 因而 #12（实时条码投影）、#13（系统分享 / 剪贴板）与 #14（淘宝待取页自动
 * 提取）都能在适配器或协调器后面接入，而不用重写页面。
 */
interface PickupCoordinator {
    val state: StateFlow<PickupState>

    /** 官方身份码页的实时投影状态；卡片只读它决定展示条码还是降级提示。 */
    val officialIdentity: StateFlow<OfficialIdentityCodeState>

    suspend fun load(): PickupState

    suspend fun importNotification(text: String): PickupImportOutcome

    suspend fun toggleReveal(id: String): PickupState

    suspend fun markPickedUp(id: String): PickupMarkOutcome

    suspend fun clearAll(): PickupClearOutcome

    /** 点击身份码卡片：进全屏大码页，还是回官方网页。 */
    fun identityTap(): PickupIdentityTap

    /** 宿主页面切后台；`atMillis` 用同一个单调时钟，回前台时算离开时长。 */
    fun onHostPaused(atMillis: Long)

    /** 宿主页面回前台；返回是否因离开超过 60 秒而触发了官方网页重载。 */
    fun onHostResumed(atMillis: Long): Boolean

    /** 离开「快递驿站」页：释放并销毁官方 WebView。 */
    fun release()
}

/**
 * 协调器的纯 Kotlin 实现。
 *
 * 几条硬规则：
 *  - 导入只新增，绝不因为「这次没出现」把任何记录自动改成已取；
 *  - 重复导入同平台同取件码只计重复，不改已有状态；
 *  - 已取只能由用户手动标记；
 *  - 存储写入失败时不改内存状态，避免界面显示一条其实没落盘的记录；
 *  - 一键清空先删本地记录，再清作用域 Cookie，两步结果分别报告。
 */
class DefaultPickupCoordinator(
    private val store: ParcelStore,
    private val sessionCleaner: ScopedSessionCleaner,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val officialBridge: OfficialPickupWebBridge? = null,
) : PickupCoordinator {

    private val mutex = Mutex()
    private val _state = MutableStateFlow(PickupState())
    override val state: StateFlow<PickupState> = _state.asStateFlow()

    /** 没有桥梁（例如只接存储的旧路径）时，卡片一律回落到官方网页。 */
    private val missingBridgeState = MutableStateFlow<OfficialIdentityCodeState>(
        OfficialIdentityCodeState.ProjectionFailed("官方网页桥梁未接入"),
    )
    override val officialIdentity: StateFlow<OfficialIdentityCodeState> =
        officialBridge?.identityCode ?: missingBridgeState.asStateFlow()

    private var pausedAtMillis: Long? = null

    private var records: List<ParcelRecord> = emptyList()
    private var corrupt: Boolean = false

    /** 展开明文只是当前会话的显示状态，不落盘；重开页面重新默认打码。 */
    private val revealed = mutableSetOf<String>()

    override suspend fun load(): PickupState = mutex.withLock {
        reloadLocked()
        _state.value
    }

    override suspend fun importNotification(text: String): PickupImportOutcome = mutex.withLock {
        when (val parsed = ParcelNotificationParser.parse(text)) {
            PickupParseResult.Empty -> PickupImportOutcome.EmptyText
            PickupParseResult.Unrecognized -> PickupImportOutcome.Unrecognized
            is PickupParseResult.Parsed -> mergeLocked(parsed.parcels)
        }
    }

    override suspend fun toggleReveal(id: String): PickupState = mutex.withLock {
        if (records.none { it.id == id }) return@withLock _state.value
        if (!revealed.add(id)) revealed.remove(id)
        publishLocked()
        _state.value
    }

    override suspend fun markPickedUp(id: String): PickupMarkOutcome = mutex.withLock {
        val target = records.firstOrNull { it.id == id } ?: return@withLock PickupMarkOutcome.NOT_FOUND
        if (target.status == ParcelStatus.PICKED_UP) {
            return@withLock PickupMarkOutcome.ALREADY_PICKED_UP
        }
        val updated = target.copy(
            status = ParcelStatus.PICKED_UP,
            updatedAtMillis = now(),
        )
        val candidate = records.map { if (it.id == id) updated else it }
        when (store.save(candidate)) {
            is ParcelSaveResult.Failed -> PickupMarkOutcome.STORE_FAILED
            ParcelSaveResult.Saved -> {
                records = candidate
                publishLocked()
                PickupMarkOutcome.MARKED
            }
        }
    }

    override fun identityTap(): PickupIdentityTap =
        PickupCodePolicy.identityTapDecision(officialIdentity.value)

    override fun onHostPaused(atMillis: Long) {
        pausedAtMillis = atMillis
        officialBridge?.onHostPaused()
    }

    override fun onHostResumed(atMillis: Long): Boolean {
        officialBridge?.onHostResumed()
        val shouldReload = PickupCodePolicy.shouldReloadOnResume(pausedAtMillis, atMillis)
        pausedAtMillis = null
        if (shouldReload) officialBridge?.reload()
        return shouldReload
    }

    override fun release() {
        officialBridge?.release()
    }

    override suspend fun clearAll(): PickupClearOutcome = mutex.withLock {
        val cleared = try {
            store.clear()
        } catch (e: Exception) {
            ParcelClearResult.Failed(e.javaClass.simpleName)
        }
        return@withLock when (cleared) {
            is ParcelClearResult.Failed -> PickupClearOutcome.RecordsFailed(
                reason = cleared.reason,
                sessions = clearSessionsSafely(),
            )

            ParcelClearResult.Cleared -> {
                records = emptyList()
                revealed.clear()
                corrupt = false
                publishLocked()
                PickupClearOutcome.Cleared(clearSessionsSafely())
            }
        }
    }

    private suspend fun reloadLocked() {
        val loaded = try {
            store.load()
        } catch (e: Exception) {
            ParcelLoad.Corrupt(e.javaClass.simpleName)
        }
        when (loaded) {
            is ParcelLoad.Loaded -> {
                records = loaded.records
                corrupt = false
            }

            ParcelLoad.Absent -> {
                records = emptyList()
                corrupt = false
            }

            is ParcelLoad.Corrupt -> {
                records = emptyList()
                corrupt = true
            }
        }
        publishLocked()
    }

    private suspend fun mergeLocked(parcels: List<ParsedParcel>): PickupImportOutcome {
        val existing = records.map { it.id }.toMutableSet()
        val additions = mutableListOf<ParcelRecord>()
        var duplicates = 0
        for (parcel in parcels) {
            val key = ParcelRecord.key(parcel.platform, parcel.pickupCode)
            if (!existing.add(key)) {
                duplicates += 1
                continue
            }
            additions += ParcelRecord.create(
                platform = parcel.platform,
                pickupCode = parcel.pickupCode,
                station = parcel.station,
                courier = parcel.courier,
                atMillis = now(),
            )
        }
        if (additions.isEmpty()) {
            return PickupImportOutcome.Imported(added = 0, duplicates = duplicates)
        }

        val candidate = records + additions
        return when (val saved = store.save(candidate)) {
            is ParcelSaveResult.Failed -> PickupImportOutcome.StoreFailed(saved.reason)
            ParcelSaveResult.Saved -> {
                records = candidate
                corrupt = false
                publishLocked()
                PickupImportOutcome.Imported(added = additions.size, duplicates = duplicates)
            }
        }
    }

    private suspend fun clearSessionsSafely(): ScopedSessionClearResult =
        try {
            sessionCleaner.clearPickupSessions()
        } catch (e: Exception) {
            ScopedSessionClearResult.Failed(e.javaClass.simpleName)
        }

    private fun publishLocked() {
        val ordered = records.sortedWith(
            compareBy<ParcelRecord> { if (it.status == ParcelStatus.PENDING) 0 else 1 }
                .thenByDescending { it.updatedAtMillis }
                .thenBy { it.id },
        )
        _state.value = PickupState(
            items = ordered.map { record ->
                val masked = record.id !in revealed
                PickupItem(
                    id = record.id,
                    platform = record.platform,
                    displayCode = if (masked) {
                        ParcelCodes.mask(record.pickupCode)
                    } else {
                        ParcelCodes.normalize(record.pickupCode)
                    },
                    masked = masked,
                    station = record.station,
                    courier = record.courier,
                    status = record.status,
                )
            },
            pendingCount = records.count { it.status == ParcelStatus.PENDING },
            pickedUpCount = records.count { it.status == ParcelStatus.PICKED_UP },
            corrupt = corrupt,
        )
    }
}
