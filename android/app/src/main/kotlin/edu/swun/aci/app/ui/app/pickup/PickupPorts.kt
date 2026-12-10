package edu.swun.aci.app.ui.app.pickup

import kotlinx.coroutines.flow.StateFlow

/**
 * 协调器背后的三个适配器接缝。
 *
 * 纯 Kotlin 只认这三个接口：加密存储、作用域会话清理、以及可选的解密能力。
 * Android 侧的 Keystore / CookieManager 实现都在 `pickup.platform`，
 * 因而协调器与解析器能在 JVM 单测里完整跑通（见 ADR 0017）。
 */

/** 本机加密包裹记录的读写端口。 */
interface ParcelStore {
    suspend fun load(): ParcelLoad

    suspend fun save(records: List<ParcelRecord>): ParcelSaveResult

    suspend fun clear(): ParcelClearResult
}

/**
 * 读取结果必须区分「没存过」与「存过但解不开」。
 * 把损坏伪装成空列表，用户会在不知情的情况下丢掉全部历史已取记录。
 */
sealed interface ParcelLoad {
    data class Loaded(val records: List<ParcelRecord>) : ParcelLoad

    data object Absent : ParcelLoad

    data class Corrupt(val reason: String) : ParcelLoad
}

sealed interface ParcelSaveResult {
    data object Saved : ParcelSaveResult

    data class Failed(val reason: String) : ParcelSaveResult
}

sealed interface ParcelClearResult {
    data object Cleared : ParcelClearResult

    data class Failed(val reason: String) : ParcelClearResult
}

/**
 * 字节级加解密端口。
 *
 * 生产实现用 Android Keystore 保管主密钥 + Tink AEAD；JVM 单测可以用可逆替身
 * 验证存储适配器的「写入 / 读回 / 损坏 / 清空」，而不需要 Android 运行时。
 */
interface ParcelCipher {
    fun encrypt(plain: ByteArray): ByteArray

    fun decrypt(sealed: ByteArray): ByteArray
}

/**
 * 只清理淘宝 / 菜鸟 / 天猫 / 支付宝 / 阿里巴巴作用域的会话端口。
 *
 * 实现**禁止**调用 `CookieManager.removeAllCookies()`：那会连带清掉校园教务的
 * 登录通行证。具体域名判断由 [PickupCodePolicy] 的纯函数提供。
 */
interface ScopedSessionCleaner {
    suspend fun clearPickupSessions(): ScopedSessionClearResult
}

sealed interface ScopedSessionClearResult {
    data object Cleared : ScopedSessionClearResult

    data class Failed(val reason: String) : ScopedSessionClearResult
}

/**
 * 官方网页取件桥：#12 用它把官方身份码页的条码投影到卡片；#14 再补待取件提取。
 *
 * [identityCode] 由受控 WebView 按官方页面自身的刷新周期更新；图片以编码后的字节
 * 表示（由 Android 侧决定 PNG/WebP），纯核心不依赖 `android.graphics.Bitmap`，
 * 也不做 OCR 或重画条码。
 *
 * 生命周期动作都由协调器转发，页面只读状态：暂停 / 回前台 / 重载 / 销毁。
 */
interface OfficialPickupWebBridge {
    val identityCode: StateFlow<OfficialIdentityCodeState>

    /** 让官方 WebView 重新加载（回前台超过 60 秒、或用户主动刷新）。 */
    fun reload()

    /** 宿主页面切到后台：暂停这一个 WebView，不调用全局 `pauseTimers()`。 */
    fun onHostPaused() = Unit

    /** 宿主页面回到前台：恢复 WebView；是否重载由协调器按 60 秒阈值决定。 */
    fun onHostResumed() = Unit

    /** 离开「快递驿站」页：停止加载并销毁 WebView 渲染实例。 */
    fun release() = Unit

    /**
     * 从官方待取页提取包裹：**#14 的接缝，本票保持干净占位**。
     *
     * 返回明确失败而不是空列表，避免调用方把「还没实现」误当成「没有待取件」。
     */
    suspend fun extractPendingParcels(): OfficialParcelExtraction =
        OfficialParcelExtraction.Failed("待取件自动提取由 #14 接入")
}

sealed interface OfficialIdentityCodeState {
    data object Loading : OfficialIdentityCodeState

    /** 官方条码图片已就绪；原样投影，不重画、不做 OCR。 */
    data class Ready(val imageBytes: ByteArray) : OfficialIdentityCodeState

    data object LoginRequired : OfficialIdentityCodeState

    data object ChallengeRequired : OfficialIdentityCodeState

    data class ProjectionFailed(val reason: String) : OfficialIdentityCodeState
}

sealed interface OfficialParcelExtraction {
    data class Extracted(val parcels: List<ParsedParcel>) : OfficialParcelExtraction

    data object LoginRequired : OfficialParcelExtraction

    data class Failed(val reason: String) : OfficialParcelExtraction
}
