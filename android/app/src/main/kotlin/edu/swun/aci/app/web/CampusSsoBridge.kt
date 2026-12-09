package edu.swun.aci.app.web

import android.content.Context
import android.webkit.CookieManager
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * 校园只读站点统一单点登录桥接（#365 / #366）：
 *  - 当用户已完成统一身份认证（`CookieManager` 已有 `authserver.swun.edu.cn` 的 `CASTGC`），
 *    自动换取 `jwxt.swun.edu.cn` 的 `JSESSIONID` 与 `app.swun.edu.cn` 的原生网关 `token`；
 *  - 换取失败或 `CASTGC` 失效时返回 `false`，交由上层保持诚实的 `SESSION_EXPIRED` 提示，不吞异常崩溃。
 */
class CampusSsoBridge(
    private val cookieProvider: (String) -> String? = { url ->
        runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
    },
    private val cookieSetter: (String, String) -> Unit = { url, cookie ->
        runCatching {
            val cm = CookieManager.getInstance()
            cm.setCookie(url, cookie)
            cm.flush()
        }
    },
    private val tokenProvider: () -> String? = { null },
    private val tokenSaver: (String) -> Unit = {},
    private val httpExecutor: suspend (HttpStep) -> HttpResult = ::defaultHttpExecutor,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {

    constructor(context: Context) : this(
        tokenProvider = {
            context.getSharedPreferences(NativeGatewayCampusSession.PREFS_NAME, Context.MODE_PRIVATE)
                .getString(NativeGatewayCampusSession.KEY_TOKEN, null)
        },
        tokenSaver = { token ->
            context.getSharedPreferences(NativeGatewayCampusSession.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(NativeGatewayCampusSession.KEY_TOKEN, token)
                .apply()
        },
    )

    data class HttpStep(
        val url: String,
        val method: String = "GET",
        val headers: Map<String, String> = emptyMap(),
        val body: String? = null,
    )

    data class HttpResult(
        val statusCode: Int,
        val location: String? = null,
        val setCookies: List<String> = emptyList(),
        val body: String = "",
    )

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 利用 CAS `CASTGC` 自动换取 `jwxt.swun.edu.cn` 的 `JSESSIONID`。
     *
     * @param forceRefresh 为 `true` 时忽略已落盘的 `JSESSIONID`，按 `CASTGC` 重新换取一次。
     *   会话过期后由 [JwxtCampusSession] 在收到 `SessionExpired` 时调用，避免「拿着过期
     *   凭据永远不再重建」。
     */
    suspend fun ensureJwxtSession(forceRefresh: Boolean = false): Boolean {
        if (!forceRefresh) {
            val existing = cookieProvider(JWXT_COOKIE_URL).orEmpty()
            if (existing.contains("JSESSIONID=", ignoreCase = true)) return true
        }

        val casCookie = cookieProvider(CAS_COOKIE_URL).orEmpty()
        if (!casCookie.contains("CASTGC=", ignoreCase = true)) return false

        return try {
            var obtainedJsession = false
            followRedirects(
                entryUrl = JWXT_CAS_ENTRY_URL,
                casCookie = casCookie,
                onHop = { hop ->
                    if (hop.host.endsWith("jwxt.swun.edu.cn")) {
                        for (pair in hop.cookiePairs) {
                            cookieSetter(JWXT_COOKIE_URL, pair)
                            if (pair.startsWith("JSESSIONID=", ignoreCase = true)) {
                                obtainedJsession = true
                            }
                        }
                    }
                },
            )
            obtainedJsession || cookieProvider(JWXT_COOKIE_URL).orEmpty().contains("JSESSIONID=", ignoreCase = true)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 利用 CAS `CASTGC` 换取 `app.swun.edu.cn` ticket，并调用原生网关登录接口写入 `token`。
     *
     * @param forceRefresh 为 `true` 时忽略已落盘的 `token`，重新走一遍 CAS 登录换取。
     */
    suspend fun ensureNativeGatewayToken(forceRefresh: Boolean = false): Boolean {
        if (!forceRefresh) {
            val existing = tokenProvider()?.trim().orEmpty()
            if (existing.isNotEmpty()) return true
        }

        val casCookie = cookieProvider(CAS_COOKIE_URL).orEmpty()
        if (!casCookie.contains("CASTGC=", ignoreCase = true)) return false

        return try {
            var ticket: String? = extractTicket(NATIVE_CAS_ENTRY_URL)
            if (ticket == null) {
                followRedirects(
                    entryUrl = NATIVE_CAS_ENTRY_URL,
                    casCookie = casCookie,
                    onHop = { hop -> ticket = ticket ?: hop.nextUrl?.let(::extractTicket) },
                    stopWhen = { ticket != null },
                )
            }
            if (ticket.isNullOrBlank()) return false

            val paramJson = buildJsonObject { put("ticket", ticket) }.toString()
            val timeMs = nowMillis()
            val envelope = NativeGatewayCampusSession.signedEnvelope(param = paramJson, time = timeMs)

            val loginResult = httpExecutor(
                HttpStep(
                    url = NATIVE_LOGIN_URL,
                    method = "POST",
                    headers = mapOf(
                        "Content-Type" to "application/json; charset=UTF-8",
                        "Accept" to "application/json",
                    ),
                    body = envelope,
                ),
            )
            if (loginResult.statusCode !in 200..299 || loginResult.body.isBlank()) return false
            val root = runCatching { json.parseToJsonElement(loginResult.body).jsonObject }.getOrNull()
                ?: return false
            val token = extractNativeToken(root) ?: return false
            tokenSaver(token)
            true
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            false
        }
    }

    private fun extractTicket(url: String): String? {
        val match = TICKET_RE.find(url) ?: return null
        return match.groupValues[1].takeIf { it.isNotBlank() }
    }

    private fun extractNativeToken(root: JsonObject): String? {
        val data = root["data"] as? JsonObject
        val candidates = listOf(
            root.str("mobileToken"),
            root.str("appToken"),
            root.str("token"),
            data?.str("mobileToken"),
            data?.str("appToken"),
            data?.str("token"),
        )
        return candidates.firstOrNull { !it.isNullOrBlank() }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    /** 一跳重定向的结果：请求 URL、所属 host、响应、可落盘的 Cookie 键值对、下一跳 URL。 */
    private data class Hop(
        val url: String,
        val host: String,
        val result: HttpResult,
        val cookiePairs: List<String>,
        val nextUrl: String?,
    )

    /**
     * 从 [entryUrl] 开始跟随 3xx 重定向，维护一份进程内 CookieJar（第一跳先种入 CAS Cookie）。
     *
     * 两个 `ensure*` 方法原先是两份逐行相同的循环，差别只在「拿到响应后做什么」，
     * 抽到这里后由 [onHop] 承接：JWXT 把 jwxt 域的 Set-Cookie 同步给 `CookieManager`，
     * 原生网关从重定向 URL 里抽 ticket。[stopWhen] 让调用方在拿到需要的东西后提前收手。
     */
    private suspend fun followRedirects(
        entryUrl: String,
        casCookie: String,
        onHop: (Hop) -> Unit = {},
        stopWhen: (Hop) -> Boolean = { false },
    ): List<Hop> {
        val jar = linkedMapOf<String, LinkedHashMap<String, String>>()
        seedCookieHeader(jar, CAS_HOST, casCookie)

        val hops = mutableListOf<Hop>()
        var currentUrl = entryUrl
        for (hop in 0 until MAX_REDIRECTS) {
            val host = runCatching { URL(currentUrl).host.lowercase() }.getOrNull() ?: break
            val headers = buildMap {
                cookieHeaderFor(jar, host)?.let { put("Cookie", it) }
            }
            val result = httpExecutor(HttpStep(url = currentUrl, method = "GET", headers = headers))
            val pairs = mutableListOf<String>()
            for (rawSetCookie in result.setCookies) {
                val pair = rawSetCookie.substringBefore(';').trim()
                if (pair.isNotEmpty()) {
                    addCookiePair(jar, host, pair)
                    pairs += pair
                }
            }
            val nextUrl = if (result.statusCode in 300..399 && !result.location.isNullOrBlank()) {
                URL(URL(currentUrl), result.location).toString()
            } else {
                null
            }
            val hopResult = Hop(currentUrl, host, result, pairs, nextUrl)
            hops += hopResult
            onHop(hopResult)
            if (nextUrl == null || stopWhen(hopResult)) break
            currentUrl = nextUrl
        }
        return hops
    }

    private fun seedCookieHeader(
        jar: MutableMap<String, LinkedHashMap<String, String>>,
        host: String,
        header: String,
    ) {
        header.split(';').map { it.trim() }.filter { it.contains('=') }.forEach { pair ->
            addCookiePair(jar, host, pair)
        }
    }

    private fun addCookiePair(
        jar: MutableMap<String, LinkedHashMap<String, String>>,
        host: String,
        pair: String,
    ) {
        val eq = pair.indexOf('=')
        if (eq <= 0) return
        val name = pair.substring(0, eq).trim()
        val value = pair.substring(eq + 1).trim()
        if (name.isEmpty()) return
        jar.getOrPut(host) { linkedMapOf() }[name] = value
    }

    private fun cookieHeaderFor(
        jar: Map<String, LinkedHashMap<String, String>>,
        host: String,
    ): String? {
        val map = jar[host] ?: return null
        if (map.isEmpty()) return null
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    companion object {
        private const val CAS_HOST = "authserver.swun.edu.cn"
        const val CAS_COOKIE_URL = "https://authserver.swun.edu.cn"
        const val JWXT_COOKIE_URL = "https://jwxt.swun.edu.cn/jwglxt/"
        const val JWXT_CAS_ENTRY_URL =
            "https://authserver.swun.edu.cn/authserver/login?service=https%3A%2F%2Fjwxt.swun.edu.cn%2Fsso%2Fjziotlogin"
        const val NATIVE_CAS_ENTRY_URL =
            "https://authserver.swun.edu.cn/authserver/login?service=https%3A%2F%2Fapp.swun.edu.cn%2Fwma%2Fwma_login.html"
        const val NATIVE_LOGIN_URL = "https://app.swun.edu.cn/casCampusWma/wisWma/187/login"
        private const val MAX_REDIRECTS = 8
        private val TICKET_RE = Regex("""[?&]ticket=([^&#]+)""")

        private suspend fun defaultHttpExecutor(step: HttpStep): HttpResult = withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(step.url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    instanceFollowRedirects = false
                    requestMethod = step.method
                    for ((k, v) in step.headers) {
                        setRequestProperty(k, v)
                    }
                    if (step.body != null) {
                        doOutput = true
                    }
                }
                if (step.body != null) {
                    conn.outputStream.use { it.write(step.body.toByteArray(Charsets.UTF_8)) }
                }
                val code = conn.responseCode
                val location = conn.getHeaderField("Location")
                val setCookies = conn.headerFields.entries
                    .firstOrNull { it.key.equals("Set-Cookie", ignoreCase = true) }
                    ?.value
                    .orEmpty()
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                HttpResult(statusCode = code, location = location, setCookies = setCookies, body = body)
            } catch (c: CancellationException) {
                throw c
            } catch (_: IOException) {
                HttpResult(statusCode = 0)
            } finally {
                conn?.disconnect()
            }
        }
    }
}
