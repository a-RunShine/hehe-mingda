package edu.swun.aci.app.web

import android.webkit.CookieManager
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite
import edu.swun.aci.signer.session.HumanReason
import edu.swun.aci.signer.session.Method
import edu.swun.aci.signer.session.RequestBody
import edu.swun.aci.signer.session.SiteReadiness
import edu.swun.aci.signer.session.SiteRequest
import edu.swun.aci.signer.session.SiteResponse
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Android 端 JWXT 只读会话适配器（#365）：复用 WebView 里的 `jwxt.swun.edu.cn` 会话 Cookie，
 * 通过 [HttpURLConnection] 发起教务只读查询；未登录或会话过期时返回
 * [SiteReadiness.NeedsHuman] / [SiteResponse.SessionExpired]，错误细节统一经 [RedactedSummary.scrub] 脱敏。
 */
class JwxtCampusSession(
    private val cookieProvider: (String) -> String? = { url ->
        runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
    },
    private val baseUrl: String = JWXT_BASE_URL,
    private val ssoBridge: suspend () -> Boolean = { CampusSsoBridge().ensureJwxtSession() },
) : CampusSession {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun ensure(site: CampusSite): SiteReadiness {
        if (site != CampusSite.JWXT) {
            return SiteReadiness.NeedsHuman(
                HumanReason.SESSION_EXPIRED,
                "当前会话适配器仅支持 JWXT 站点",
            )
        }
        var cookie = cookieProvider(JWXT_COOKIE_URL).orEmpty()
        if (cookie.isBlank() || !cookie.contains("JSESSIONID=", ignoreCase = true)) {
            ssoBridge()
            cookie = cookieProvider(JWXT_COOKIE_URL).orEmpty()
        }
        if (cookie.isBlank() || !cookie.contains("JSESSIONID=", ignoreCase = true)) {
            return SiteReadiness.NeedsHuman(
                HumanReason.SESSION_EXPIRED,
                "尚未取得教务系统会话，请先登录教务后再刷新空闲教室。",
            )
        }
        return SiteReadiness.Ready
    }

    override suspend fun call(site: CampusSite, request: SiteRequest): SiteResponse {
        if (site != CampusSite.JWXT) {
            return SiteResponse.SessionExpired("仅支持 JWXT 站点")
        }
        val cookie = cookieProvider(JWXT_COOKIE_URL).orEmpty()
        if (cookie.isBlank()) {
            return SiteResponse.SessionExpired("教务会话已空")
        }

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
                    requestMethod = if (request.method == Method.POST) "POST" else "GET"
                    setRequestProperty("Cookie", cookie)
                    setRequestProperty("Accept", "application/json, text/javascript, */*; q=0.01")
                    setRequestProperty("X-Requested-With", "XMLHttpRequest")
                }

                if (request.method == Method.POST) {
                    val payloadBytes = when (val reqBody = request.body) {
                        RequestBody.None -> ByteArray(0)
                        is RequestBody.Form -> {
                            conn.setRequestProperty(
                                "Content-Type",
                                "application/x-www-form-urlencoded; charset=UTF-8",
                            )
                            reqBody.fields.entries.joinToString("&") { (k, v) ->
                                URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
                            }.toByteArray(Charsets.UTF_8)
                        }
                        is RequestBody.Json -> {
                            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                            reqBody.text.toByteArray(Charsets.UTF_8)
                        }
                    }
                    conn.doOutput = true
                    conn.outputStream.use { it.write(payloadBytes) }
                }

                val code = conn.responseCode
                val location = conn.getHeaderField("Location").orEmpty()
                if (code in 300..399 || location.contains("authserver") || location.contains("ticketlogin")) {
                    return@withContext SiteResponse.SessionExpired("教务登录已过期，请重新登录。")
                }
                if (code == 412) {
                    return@withContext SiteResponse.ShieldBlocked("教务网关返回 412")
                }
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (code !in 200..299) {
                    return@withContext SiteResponse.TransportFailed(RedactedSummary.scrub("HTTP $code"))
                }
                if (raw.trimStart().startsWith("<")) {
                    return@withContext SiteResponse.SessionExpired("教务会话失效（返回登录页）")
                }
                val parsed: JsonObject? = runCatching {
                    json.parseToJsonElement(raw).jsonObject
                }.getOrNull()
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
        private const val JWXT_BASE_URL = "https://jwxt.swun.edu.cn"
        private const val JWXT_COOKIE_URL = "https://jwxt.swun.edu.cn/jwglxt/"
    }
}
