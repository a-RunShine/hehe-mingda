package edu.swun.aci.signer.session

import edu.swun.aci.signer.CredentialLoad
import kotlinx.serialization.json.JsonObject

/** 校园里的四套系统。每个站点有独立的认证、瑞数与 Cookie 域。 */
enum class CampusSite {
    KTKQ,
    GYGLXT,
    JWXT,
    NATIVE_GATEWAY,
}

/** 站点当前的可用性。`NeedsHuman` 只说明原因，处置文案归调用方与通知层。 */
sealed class SiteReadiness {
    data object Ready : SiteReadiness()
    data class NeedsHuman(val reason: HumanReason, val detail: String) : SiteReadiness()
}

/** 为什么必须让人介入。每一种对应一种不同的用户动作。 */
enum class HumanReason {
    NO_CREDENTIAL,
    CREDENTIAL_CORRUPT,
    CREDENTIAL_REJECTED,
    SHIELD_BLOCKED,
    SESSION_EXPIRED,
    PAGE_CONTRACT_BROKEN,
}

enum class Method {
    GET,
    POST,
}

/**
 * 一次站点请求。上层只说「哪个资源、什么方法、要不要签名」。
 *
 * [idempotent] = false 表示写操作：传输失败绝不重试，调用方必须先核验服务端状态。
 */
data class SiteRequest(
    val path: String,
    val method: Method = Method.GET,
    val body: RequestBody = RequestBody.None,
    val signing: Signing = Signing.NONE,
    val idempotent: Boolean = true,
)

/** 请求体。字段名与结构由调用方给出，认证头与签名由会话实现补上。 */
sealed class RequestBody {
    data object None : RequestBody()
    data class Json(val text: String) : RequestBody()
    data class Form(val fields: Map<String, String>) : RequestBody()
}

/** 需要会话实现补上的签名方式。`MD5_UNSALTED` 只用于原生网关。 */
enum class Signing {
    NONE,
    MD5_UNSALTED,
}

/**
 * 一次请求的结局。预期失败全部是返回值，不抛异常。
 *
 * [Ok] 的 `json` / `raw` 是业务载荷本身，可以包含业务字段；日志、通知、账本与异常
 * 文案只能使用 [ShieldBlocked] / [SessionExpired] / [TransportFailed] / [SignedRejected]
 * 的 `detail`，且这些 detail 在返回前已脱敏。
 */
sealed class SiteResponse {
    data class Ok(
        val status: Int,
        val json: JsonObject?,
        val raw: String?,
    ) : SiteResponse()

    data class BusinessError(val code: Int, val message: String) : SiteResponse()

    data class ShieldBlocked(val detail: String) : SiteResponse()

    data class SessionExpired(val detail: String) : SiteResponse()

    data class TransportFailed(val detail: String) : SiteResponse()

    data class SignedRejected(val detail: String) : SiteResponse()
}

/** 多系统校园会话：认证、过盾、业务 token、签名与分域 Cookie 全部藏在实现里。 */
interface CampusSession {

    /** 预热 / 确认该站点可用；幂等，成功后重复调用不重载页面、不重复登录。 */
    suspend fun ensure(site: CampusSite): SiteReadiness

    /**
     * 执行一次请求。预期失败返回 [SiteResponse] 的值，不抛异常；
     * 只有 [kotlinx.coroutines.CancellationException] 向上传播。
     */
    suspend fun call(site: CampusSite, request: SiteRequest): SiteResponse
}

/** 会话读取本机凭据的窄端口。会话永远不清凭据 —— 被拒后保留密文是硬约束。 */
fun interface SessionCredentials {
    suspend fun load(): CredentialLoad
}
