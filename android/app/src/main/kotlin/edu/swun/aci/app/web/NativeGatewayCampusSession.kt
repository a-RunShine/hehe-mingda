package edu.swun.aci.app.web

import android.content.Context
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite
import edu.swun.aci.signer.session.HumanReason
import edu.swun.aci.signer.session.RequestBody
import edu.swun.aci.signer.session.SiteReadiness
import edu.swun.aci.signer.session.SiteRequest
import edu.swun.aci.signer.session.SiteResponse
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Android 端和合民大原生网关（`app.swun.edu.cn`）会话适配器（#366）：
 *  - 请求头带 `token`；
 *  - 请求体按无盐 MD5（`appKey=GiITvn&param=...&secure=0&time=...`）签名；
 *  - 错误细节统一经 [RedactedSummary.scrub] 脱敏。
 */
class NativeGatewayCampusSession(
    private val tokenProvider: () -> String?,
    private val baseUrl: String = GATEWAY_BASE_URL,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    private val ssoBridge: suspend (forceRefresh: Boolean) -> Boolean = { _ -> false },
    private val tokenClearer: () -> Unit = {},
) : CampusSession {

    constructor(context: Context) : this(
        tokenProvider = {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_TOKEN, null)
        },
        ssoBridge = { forceRefresh -> CampusSsoBridge(context).ensureNativeGatewayToken(forceRefresh) },
        tokenClearer = { clearToken(context) },
    )

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun ensure(site: CampusSite): SiteReadiness {
        if (site != CampusSite.NATIVE_GATEWAY) {
            return SiteReadiness.NeedsHuman(
                HumanReason.SESSION_EXPIRED,
                "当前适配器仅支持 NATIVE_GATEWAY 站点",
            )
        }
        var token = tokenProvider()?.trim().orEmpty()
        if (token.isEmpty()) {
            try {
                ssoBridge(false)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                return SiteReadiness.NeedsHuman(
                    HumanReason.SESSION_EXPIRED,
                    "原生网关桥接失败：${RedactedSummary.scrub(e.javaClass.simpleName)}",
                )
            }
            token = tokenProvider()?.trim().orEmpty()
        }
        if (token.isEmpty()) {
            return SiteReadiness.NeedsHuman(
                HumanReason.SESSION_EXPIRED,
                "尚未取得原生网关会话，请先登录后再试。",
            )
        }
        return SiteReadiness.Ready
    }

    override suspend fun call(site: CampusSite, request: SiteRequest): SiteResponse {
        if (site != CampusSite.NATIVE_GATEWAY) {
            return SiteResponse.SessionExpired("仅支持 NATIVE_GATEWAY 站点")
        }
        val token = tokenProvider()?.trim().orEmpty()
        if (token.isEmpty()) {
            return SiteResponse.SessionExpired("原生网关会话为空")
        }

        val first = performCall(request, token)
        runCatching { android.util.Log.i("NativeSession", "call path=${request.path} type=${first.javaClass.simpleName}") }
        // 会话失效说明落盘的 token 已过期：清掉它，对幂等请求强制重桥接一次再重试。
        if (first !is SiteResponse.SessionExpired || !request.idempotent) return first
        return retryWithFreshToken(request, first)
    }

    /**
     * 清掉过期 token、强制重桥接一次并重试。
     *
     * 桥接失败或重试后仍失效时保留首次的 `SessionExpired`，不把「重建失败」伪装成别的原因。
     */
    private suspend fun retryWithFreshToken(
        request: SiteRequest,
        first: SiteResponse.SessionExpired,
    ): SiteResponse {
        tokenClearer()
        val bridged = try {
            ssoBridge(true)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            false
        }
        if (!bridged) return first
        val refreshed = tokenProvider()?.trim().orEmpty()
        if (refreshed.isEmpty()) return first
        return performCall(request, refreshed)
    }

    /** 清理本机保存的原生网关 token（登出或会话确认失效时由上层调用）。 */
    fun clearSession() = tokenClearer()

    private suspend fun performCall(request: SiteRequest, token: String): SiteResponse {
        val paramJson = when (val reqBody = request.body) {
            RequestBody.None -> "{}"
            is RequestBody.Json -> reqBody.text.ifBlank { "{}" }
            is RequestBody.Form -> buildJsonObject {
                for ((k, v) in reqBody.fields) put(k, v)
            }.toString()
        }
        val timeMs = nowMillis()
        val envelope = signedEnvelope(param = paramJson, time = timeMs)

        return withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                val targetUrl = if (request.path.startsWith("http")) {
                    request.path
                } else {
                    baseUrl + request.path
                }
                conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    instanceFollowRedirects = false
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("token", token)
                    doOutput = true
                }
                conn.outputStream.use { it.write(envelope.toByteArray(Charsets.UTF_8)) }

                val code = conn.responseCode
                if (code == 401 || code == 403) {
                    return@withContext SiteResponse.SessionExpired("原生网关登录已过期，请重新登录。")
                }
                if (code == 412) {
                    return@withContext SiteResponse.ShieldBlocked("原生网关返回 412")
                }
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (code !in 200..299) {
                    return@withContext SiteResponse.TransportFailed(RedactedSummary.scrub("HTTP $code"))
                }
                val parsed: JsonObject? = runCatching {
                    json.parseToJsonElement(raw).jsonObject
                }.getOrNull()
                val bizCode = (parsed?.get("code") as? JsonPrimitive)?.intOrNull
                if (bizCode == 401 || bizCode == -401) {
                    return@withContext SiteResponse.SessionExpired("原生网关业务会话失效")
                }
                SiteResponse.Ok(status = code, json = parsed, raw = raw)
            } catch (c: CancellationException) {
                throw c
            } catch (e: IOException) {
                SiteResponse.TransportFailed(RedactedSummary.scrub(e.javaClass.simpleName))
            } catch (e: Exception) {
                SiteResponse.TransportFailed(RedactedSummary.scrub(e.javaClass.simpleName))
            } finally {
                conn?.disconnect()
            }
        }
    }

    companion object {
        const val APP_KEY: String = "GiITvn"
        const val SECURE_FLAG: String = "0"
        private const val GATEWAY_BASE_URL = "https://app.swun.edu.cn"
        const val PREFS_NAME = "swun_aci_native_token"
        const val KEY_TOKEN = "token"

        fun computeSign(
            appKey: String = APP_KEY,
            param: String,
            secure: String = SECURE_FLAG,
            time: Long,
        ): String {
            val raw = "appKey=$appKey&param=$param&secure=$secure&time=$time"
            val digest = MessageDigest.getInstance("MD5").digest(raw.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        /**
         * 构造原生网关的签名信封。建桥处与 [performCall] 共用同一份字段顺序，
         * 避免两边各写一份后悄悄漂移。
         */
        fun signedEnvelope(param: String, time: Long): String = buildJsonObject {
            put("appKey", APP_KEY)
            put("param", param)
            put("time", time)
            put("secure", SECURE_FLAG)
            put("sign", computeSign(param = param, time = time))
        }.toString()

        /** 清理本机保存的原生网关 token（登出时由上层调用）。 */
        fun clearToken(context: Context) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_TOKEN)
                .apply()
        }
    }
}
