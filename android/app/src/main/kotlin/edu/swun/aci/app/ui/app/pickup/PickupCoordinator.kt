package edu.swun.aci.app.ui.app.pickup

import kotlinx.coroutines.CancellationException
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

    /** 外部分享 / 粘贴文本超过上限：不解析、不写任何记录。 */
    data object InputTooLong : PickupImportOutcome

    data class StoreFailed(val reason: String) : PickupImportOutcome
}

/**
 * 前台读取剪贴板后的判定。
 *
 * 页面只在用户显式点「读取剪贴板」时调用一次，不做后台轮询、不申请额外权限。
 * 四个失败 / 空态分开表达，界面才能给出不同原因，而不是笼统说「没有内容」。
 */
sealed interface PickupClipboardInspection {
    /** 有新的可导入取件码；只有这些码需要弹一次导入提示。 */
    data class Actionable(val parcels: List<ParsedParcel>) : PickupClipboardInspection

    /** 识别出的码都已存在，或本会话已经忽略过：不再重复提示。 */
    data class AlreadyKnown(val recognized: Int) : PickupClipboardInspection

    data object Empty : PickupClipboardInspection

    data object Unrecognized : PickupClipboardInspection

    data object TooLong : PickupClipboardInspection
}

/**
 * 前台读取剪贴板这一步的结果。
 *
 * 「读失败」（没权限 / 被系统拒绝）和「剪贴板里没文字」必须分开：
 * 读失败却说「剪贴板里没有文字」，等于把可重试的错误伪装成空态。
 * 读取到的内容不写日志、不落盘，只在内存里过一遍。
 */
sealed interface ClipboardReadResult {
    data class Text(val text: String) : ClipboardReadResult

    data object Empty : ClipboardReadResult

    data object Failed : ClipboardReadResult

    companion object {
        fun ofText(raw: String?): ClipboardReadResult =
            if (raw.isNullOrBlank()) Empty else Text(raw)
    }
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
 * 手动「同步」官方待取页的结果。
 *
 * [Synced] 表示页面确实读到了（允许提取到 0 条）；
 * [missingPendingCount] 告诉界面有多少条本机待取记录这次没出现在官方列表里——
 * 它们**仍然保持待取**，绝不自动改成已取；
 * [secondaryWarning] 只表示官方页的次要营销 / 弹窗请求超时，属于非致命提示。
 */
sealed interface PickupSyncOutcome {
    data class Synced(
        val added: Int,
        val duplicates: Int,
        val totalExtracted: Int,
        val missingPendingCount: Int,
        val secondaryWarning: Boolean,
    ) : PickupSyncOutcome

    data object LoginRequired : PickupSyncOutcome

    data object ChallengeRequired : PickupSyncOutcome

    data class Failed(val reason: String) : PickupSyncOutcome

    data class StoreFailed(val reason: String) : PickupSyncOutcome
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

    /**
     * 手动同步官方待取页：刷新网页、提取待取包裹并去重合并到本机记录。
     *
     * 只新增，不删除、不改状态：提取为空或某条旧待取记录这次没出现时，
     * 旧记录保持 [ParcelStatus.PENDING]，由用户自己决定是否标为已取。
     */
    suspend fun sync(): PickupSyncOutcome

    /** 系统分享（ACTION_SEND text/plain）导入；与手动粘贴共用同一套解析与去重。 */
    suspend fun importSharedText(text: String): PickupImportOutcome

    /** 页面在前台读取剪贴板后调用一次：只判定要不要提示，不直接写记录。 */
    suspend fun inspectClipboard(text: String): PickupClipboardInspection

    /** 用户忽略这次剪贴板提示：本会话内同一批码不再重复提示。 */
    suspend fun dismissClipboard(parcels: List<ParsedParcel>)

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

    /**
     * 是否至少从存储读过一次。
     *
     * 系统分享可能先于页面 `load()` 到达；不先读回旧记录就直接合并，会把已存的
     * 包裹记录整体覆盖成「只有这一条」。导入 / 剪贴板判定因此都先补一次加载。
     */
    private var hasLoaded: Boolean = false

    /** 展开明文只是当前会话的显示状态，不落盘；重开页面重新默认打码。 */
    private val revealed = mutableSetOf<String>()

    /** 本会话里用户忽略过的剪贴板取件码（同平台同码），不落盘。 */
    private val dismissedClipboard = mutableSetOf<String>()

    override suspend fun load(): PickupState = mutex.withLock {
        reloadLocked()
        _state.value
    }

    override suspend fun importNotification(text: String): PickupImportOutcome = mutex.withLock {
        ensureLoadedLocked()
        importTextLocked(text)
    }

    override suspend fun importSharedText(text: String): PickupImportOutcome = mutex.withLock {
        ensureLoadedLocked()
        importTextLocked(text)
    }

    override suspend fun sync(): PickupSyncOutcome = mutex.withLock {
        ensureLoadedLocked()
        val bridge = officialBridge
            ?: return@withLock PickupSyncOutcome.Failed("官方网页桥梁未接入")
        val extraction = try {
            bridge.extractPendingParcels()
        } catch (e: Exception) {
            // 离开页面会取消同步协程：取消必须向上传，不能吞成一次失败结果。
            if (e is CancellationException) throw e
            OfficialParcelExtraction.Failed(e.javaClass.simpleName)
        }
        when (extraction) {
            OfficialParcelExtraction.LoginRequired -> PickupSyncOutcome.LoginRequired
            OfficialParcelExtraction.ChallengeRequired -> PickupSyncOutcome.ChallengeRequired
            is OfficialParcelExtraction.Failed -> PickupSyncOutcome.Failed(extraction.reason)
            is OfficialParcelExtraction.Extracted ->
                mergeSyncedLocked(extraction.parcels, extraction.secondaryNoiseIgnored)
        }
    }

    override suspend fun inspectClipboard(text: String): PickupClipboardInspection = mutex.withLock {
        ensureLoadedLocked()
        if (text.length > ParcelNotificationParser.MAX_TEXT_LENGTH) {
            return@withLock PickupClipboardInspection.TooLong
        }
        when (val parsed = ParcelNotificationParser.parse(text)) {
            PickupParseResult.Empty -> PickupClipboardInspection.Empty
            PickupParseResult.Unrecognized -> PickupClipboardInspection.Unrecognized
            is PickupParseResult.Parsed -> {
                val existing = records.map { it.id }.toSet()
                val actionable = parsed.parcels.filter { parcel ->
                    val key = ParcelRecord.key(parcel.platform, parcel.pickupCode)
                    key !in existing && key !in dismissedClipboard
                }
                if (actionable.isEmpty()) {
                    PickupClipboardInspection.AlreadyKnown(parsed.parcels.size)
                } else {
                    PickupClipboardInspection.Actionable(actionable)
                }
            }
        }
    }

    override suspend fun dismissClipboard(parcels: List<ParsedParcel>): Unit = mutex.withLock {
        for (parcel in parcels) {
            dismissedClipboard += ParcelRecord.key(parcel.platform, parcel.pickupCode)
        }
    }

    /** 两种导入入口共用：先挡住超长文本，再解析与合并。 */
    private suspend fun importTextLocked(text: String): PickupImportOutcome {
        if (text.length > ParcelNotificationParser.MAX_TEXT_LENGTH) {
            return PickupImportOutcome.InputTooLong
        }
        return when (val parsed = ParcelNotificationParser.parse(text)) {
            PickupParseResult.Empty -> PickupImportOutcome.EmptyText
            PickupParseResult.Unrecognized -> PickupImportOutcome.Unrecognized
            is PickupParseResult.Parsed -> mergeLocked(parsed.parcels)
        }
    }

    /** 导入 / 剪贴板判定前保证记录已经读回；只补一次。 */
    private suspend fun ensureLoadedLocked() {
        if (!hasLoaded) reloadLocked()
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
            if (e is CancellationException) throw e
            ParcelClearResult.Failed(e.javaClass.simpleName)
        }
        // 身份码等同取件凭据：Cookie 清掉之后必须把官方投影也复位，否则卡片上
        // 还留着上一手的条码，看起来像没清掉。
        return@withLock when (cleared) {
            is ParcelClearResult.Failed -> {
                val sessions = clearSessionsSafely()
                officialBridge?.reload()
                PickupClearOutcome.RecordsFailed(
                    reason = cleared.reason,
                    sessions = sessions,
                )
            }

            ParcelClearResult.Cleared -> {
                records = emptyList()
                revealed.clear()
                dismissedClipboard.clear()
                corrupt = false
                publishLocked()
                val sessions = clearSessionsSafely()
                officialBridge?.reload()
                PickupClearOutcome.Cleared(sessions)
            }
        }
    }

    private suspend fun reloadLocked() {
        val loaded = try {
            store.load()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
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
        hasLoaded = true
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

    /**
     * 同步结果合并：只新增，绝不把任何记录改成 [ParcelStatus.PICKED_UP]。
     *
     * 提取为空或旧记录消失都只体现在 [PickupSyncOutcome.Synced.missingPendingCount]
     * 上，由界面如实提示用户手动确认；这条约束是 #14 的核心行为，别在这里加
     * 「没出现就标记已取」的便利逻辑。
     */
    private suspend fun mergeSyncedLocked(
        parcels: List<ParsedParcel>,
        secondaryNoiseIgnored: Boolean,
    ): PickupSyncOutcome {
        val extractedKeys = parcels
            .map { ParcelRecord.key(it.platform, it.pickupCode) }
            .toSet()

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

        val missingPendingCount = records.count {
            it.status == ParcelStatus.PENDING && it.id !in extractedKeys
        }

        if (additions.isEmpty()) {
            return PickupSyncOutcome.Synced(
                added = 0,
                duplicates = duplicates,
                totalExtracted = parcels.size,
                missingPendingCount = missingPendingCount,
                secondaryWarning = secondaryNoiseIgnored,
            )
        }

        val candidate = records + additions
        return when (val saved = store.save(candidate)) {
            is ParcelSaveResult.Failed -> PickupSyncOutcome.StoreFailed(saved.reason)
            ParcelSaveResult.Saved -> {
                records = candidate
                corrupt = false
                publishLocked()
                PickupSyncOutcome.Synced(
                    added = additions.size,
                    duplicates = duplicates,
                    totalExtracted = parcels.size,
                    missingPendingCount = missingPendingCount,
                    secondaryWarning = secondaryNoiseIgnored,
                )
            }
        }
    }

    private suspend fun clearSessionsSafely(): ScopedSessionClearResult =
        try {
            sessionCleaner.clearPickupSessions()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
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
