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
 * 官方网页取件桥：**#12 / #14 的接缝，本票不实现、不消费**。
 *
 * #11 的聚合页仍通过根部的 `PickupCodeScreen` 打开官方 WebView。到 #12 时，这里
 * 提供实时身份码投影状态来替换「打开网页」卡片；#14 通过 [extractPendingParcels]
 * 从官方待取页提取包裹，再交给协调器的导入规则（去重、手动已取不变）。
 *
 * 图片以编码后的字节表示（由 Android 侧决定 PNG/WebP），纯核心不依赖
 * `android.graphics.Bitmap`，也不做 OCR 或重画条码。
 */
interface OfficialPickupWebBridge {
    val identityCode: StateFlow<OfficialIdentityCodeState>

    suspend fun extractPendingParcels(): OfficialParcelExtraction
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
